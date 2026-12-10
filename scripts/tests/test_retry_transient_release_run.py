import importlib.util
import io
import json
import unittest
from pathlib import Path


SCRIPT = Path(__file__).parents[1] / "retry-transient-release-run.py"
SPEC = importlib.util.spec_from_file_location("retry_transient_release_run", SCRIPT)
assert SPEC and SPEC.loader
retry = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(retry)


class FakeApi:
    def __init__(self, runs, jobs, annotations=None):
        self.runs = list(runs)
        self.jobs = list(jobs)
        self.annotations = annotations or {}
        self.rerun_calls = 0
        self.run_calls = 0

    def get_run(self, run_id):
        self.run_calls += 1
        return self.runs.pop(0) if len(self.runs) > 1 else self.runs[0]

    def get_jobs(self, run_id):
        return self.jobs.pop(0) if len(self.jobs) > 1 else self.jobs[0]

    def get_annotations(self, job_id):
        return self.annotations.get(job_id, [])

    def rerun_failed_jobs(self, run_id):
        self.rerun_calls += 1


class StubResponse(io.BytesIO):
    def __init__(self, body, status=200):
        super().__init__(body)
        self.status = status

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.close()


class CapturingOpener:
    def __init__(self, body, status=200):
        self.body = body
        self.status = status
        self.requests = []

    def __call__(self, request, timeout):
        self.requests.append(request)
        return StubResponse(self.body, self.status)


def run(attempt, status="completed", conclusion="failure"):
    return {"run_attempt": attempt, "status": status, "conclusion": conclusion}


def job(job_id, name, conclusion, *, status="completed", steps=None):
    return {
        "id": job_id,
        "name": name,
        "status": status,
        "conclusion": conclusion,
        "steps": [] if steps is None else steps,
    }


class RetryTransientReleaseRunTests(unittest.TestCase):
    def test_github_api_uses_check_run_annotations_endpoint(self):
        opener = CapturingOpener(b"[]")
        api = retry.GitHubActionsApi("owner/repo", "secret", opener=opener)

        self.assertEqual(api.get_annotations(123), [])
        request = opener.requests[0]
        self.assertEqual(
            request.full_url,
            "https://api.github.com/repos/owner/repo/check-runs/123/annotations?per_page=100",
        )
        self.assertEqual(request.get_method(), "GET")

    def test_github_api_requests_all_latest_jobs(self):
        opener = CapturingOpener(json.dumps({"jobs": []}).encode())
        api = retry.GitHubActionsApi("owner/repo", "secret", opener=opener)

        self.assertEqual(api.get_jobs(456), [])
        self.assertEqual(
            opener.requests[0].full_url,
            "https://api.github.com/repos/owner/repo/actions/runs/456/jobs?filter=latest&per_page=100",
        )

    def test_github_api_post_sends_empty_body_and_accepts_empty_responses(self):
        for body in (b"", b"{}"):
            opener = CapturingOpener(body, status=201)
            api = retry.GitHubActionsApi("owner/repo", "secret", opener=opener)

            self.assertIsNone(api.rerun_failed_jobs(789))
            request = opener.requests[0]
            self.assertEqual(request.get_method(), "POST")
            self.assertEqual(request.data, b"")

    def test_exact_48387366507_runner_acquisition_failure_retries(self):
        initial_jobs = [
            job(1, "package (windows-x64, windows-2022)", "success", steps=[{"name": "build"}]),
            job(2, "package (linux-x64, ubuntu-24.04)", "success", steps=[{"name": "build"}]),
            job(3, "package (macos-arm64, macos-15)", "cancelled"),
            job(4, "publish-release", "skipped"),
        ]
        retry_jobs = [
            job(
                3,
                "package (macos-arm64, macos-15)",
                None,
                status="in_progress",
                steps=[{"name": "Checkout"}],
            )
        ]
        api = FakeApi(
            [run(1), run(1), run(2, "in_progress", None)],
            [initial_jobs, retry_jobs],
            {3: [{"message": "The job was not acquired by Runner of type hosted"}]},
        )
        self.assertEqual(
            retry.run_retry_controller(
                "owner/repo", 48387366507, api=api, backoff_schedule=(0,), poll_timeout=1, sleep=lambda _: None
            ),
            0,
        )
        self.assertEqual(api.rerun_calls, 1)

    def test_shutdown_and_lost_communication_annotations_are_transient(self):
        for message in (
            "Runner has received a shutdown signal",
            "The runner lost communication with the server",
        ):
            transient, reason = retry.is_transient_runner_failure(
                job(9, "package", "failure", steps=[{"name": "build"}]), [{"message": message}]
            )
            self.assertTrue(transient, message)
            self.assertIn("runner", reason)

    def test_genuine_code_failure_does_not_retry(self):
        jobs = [job(5, "package (linux-x64, ubuntu-24.04)", "failure", steps=[{"name": "test"}])]
        api = FakeApi([run(1)], [jobs])
        self.assertEqual(
            retry.run_retry_controller("owner/repo", 1, api=api, backoff_schedule=(0,), sleep=lambda _: None), 0
        )
        self.assertEqual(api.rerun_calls, 0)

    def test_mixed_transient_and_genuine_failure_is_fail_closed(self):
        jobs = [
            job(6, "package (macos-arm64, macos-15)", "cancelled"),
            job(7, "package (linux-x64, ubuntu-24.04)", "failure", steps=[{"name": "unit test"}]),
        ]
        annotations = {6: [{"message": "not acquired by runner"}]}
        can_retry, reasons = retry.classify_run_for_retry(jobs, annotations)
        self.assertFalse(can_retry)
        self.assertEqual(len(reasons), 2)
        api = FakeApi([run(1)], [jobs], annotations)
        retry.run_retry_controller("owner/repo", 1, api=api, backoff_schedule=(0,), sleep=lambda _: None)
        self.assertEqual(api.rerun_calls, 0)

    def test_started_retry_exits_without_second_rerun(self):
        initial = [job(8, "package (macos-arm64, macos-15)", "cancelled")]
        started = [job(8, "package (macos-arm64, macos-15)", None, status="in_progress", steps=[{"name": "build"}])]
        api = FakeApi(
            [run(1), run(1), run(2, "in_progress", None)],
            [initial, started],
            {8: [{"message": "not acquired by runner"}]},
        )
        retry.run_retry_controller("owner/repo", 2, api=api, backoff_schedule=(0,), poll_timeout=1, sleep=lambda _: None)
        self.assertEqual(api.rerun_calls, 1)

    def test_second_transient_attempt_triggers_final_retry(self):
        failed = [job(10, "package (macos-arm64, macos-15)", "cancelled")]
        api = FakeApi(
            [
                run(1),
                run(1),
                run(2),
                run(2),
                run(2),
                run(3, "in_progress", None),
            ],
            [failed, failed, [job(10, "package (macos-arm64, macos-15)", None, status="in_progress", steps=[{"name": "checkout"}])]],
            {10: [{"message": "not acquired by runner"}]},
        )
        retry.run_retry_controller("owner/repo", 3, max_retries=2, api=api, backoff_schedule=(0,), poll_timeout=1, sleep=lambda _: None)
        self.assertEqual(api.rerun_calls, 2)

    def test_human_manual_retry_is_not_double_triggered(self):
        initial = [job(11, "package (macos-arm64, macos-15)", "cancelled")]
        api = FakeApi(
            [run(1), run(2, "in_progress", None)],
            [initial],
            {11: [{"message": "not acquired by runner"}]},
        )
        retry.run_retry_controller("owner/repo", 4, api=api, backoff_schedule=(90,), sleep=lambda _: None)
        self.assertEqual(api.rerun_calls, 0)

    def test_attempt_above_limit_refuses_to_retry(self):
        api = FakeApi([run(4)], [])
        self.assertEqual(retry.run_retry_controller("owner/repo", 5, max_retries=3, api=api), 0)
        self.assertEqual(api.rerun_calls, 0)

    def test_attempt_two_has_only_two_remaining_retries(self):
        failed = [job(12, "package (macos-arm64, macos-15)", "cancelled")]
        api = FakeApi(
            [run(2), run(2), run(3), run(3), run(4)],
            [failed, failed, failed],
            {12: [{"message": "not acquired by runner"}]},
        )

        retry.run_retry_controller(
            "owner/repo", 6, max_retries=3, api=api, backoff_schedule=(0,), poll_timeout=1, sleep=lambda _: None
        )
        self.assertEqual(api.rerun_calls, 2)

    def test_newly_failed_job_refreshes_targets_between_attempts(self):
        initial = [job(13, "macos-arm64", "cancelled")]
        second_attempt = [
            job(13, "macos-arm64", "success", steps=[{"name": "build"}]),
            job(14, "publish-release", "cancelled"),
        ]
        third_attempt = [job(14, "publish-release", None, status="in_progress", steps=[{"name": "publish"}])]
        api = FakeApi(
            [run(1), run(1), run(2), run(2), run(3, "in_progress", None)],
            [initial, second_attempt, third_attempt],
            {13: [{"message": "not acquired by runner"}], 14: [{"message": "not acquired by runner"}]},
        )

        retry.run_retry_controller(
            "owner/repo", 7, max_retries=3, api=api, backoff_schedule=(0,), poll_timeout=1, sleep=lambda _: None
        )
        self.assertEqual(api.rerun_calls, 2)

    def test_missing_annotations_on_zero_step_cancelled_job_is_still_transient(self):
        class MissingAnnotationsApi(FakeApi):
            def get_annotations(self, job_id):
                raise retry.RetryControllerError("not found", status=404)

        api = MissingAnnotationsApi(
            [run(1), run(1), run(2, "in_progress", None)],
            [[job(15, "macos", "cancelled")], [job(15, "macos", None, status="in_progress", steps=[{"name": "checkout"}])]],
        )
        retry.run_retry_controller("owner/repo", 8, api=api, backoff_schedule=(0,), poll_timeout=1, sleep=lambda _: None)
        self.assertEqual(api.rerun_calls, 1)

    def test_validation_is_strict(self):
        with self.assertRaises(ValueError):
            retry.validate_repo("owner/repo/extra")
        with self.assertRaises(ValueError):
            retry.validate_run_id("0")


if __name__ == "__main__":
    unittest.main()
