#!/usr/bin/env python3
"""Retry release workflow jobs that failed only because GitHub lost its runner.

The workflow that invokes this script is deliberately small and runs on an
Ubuntu runner.  All retry decisions live here so they can be unit tested and
so a real build failure remains fail-closed.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
from collections.abc import Callable, Mapping, Sequence
from typing import Any
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


RUNNER_INFRASTRUCTURE_MESSAGES = (
    "not acquired by runner",
    "lost communication with the server",
    "runner has received a shutdown signal",
    "runner lost communication",
)
REPO_PATTERN = re.compile(r"\A[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*\Z")
ACTIVE_RUN_STATUSES = frozenset({"queued", "in_progress", "requested", "waiting"})


class RetryControllerError(RuntimeError):
    """An API or input error that should fail the workflow step."""

    def __init__(self, message: str, *, status: int | None = None) -> None:
        super().__init__(message)
        self.status = status


def validate_repo(repo: str) -> str:
    """Return *repo* when it is a strict GitHub ``owner/name`` value."""

    if not REPO_PATTERN.fullmatch(repo):
        raise ValueError("repo must be a GitHub owner/name pair")
    return repo


def validate_run_id(run_id: int | str) -> int:
    """Return a positive integer Actions run id."""

    if isinstance(run_id, bool) or (isinstance(run_id, str) and not re.fullmatch(r"[1-9][0-9]*", run_id)):
        raise ValueError("run_id must be a positive integer")
    try:
        value = int(run_id)
    except (TypeError, ValueError) as exc:
        raise ValueError("run_id must be a positive integer") from exc
    if value <= 0:
        raise ValueError("run_id must be a positive integer")
    return value


def _job_id(job: Mapping[str, Any]) -> int | None:
    value = job.get("id")
    try:
        return int(value) if value is not None else None
    except (TypeError, ValueError):
        return None


def _job_label(job: Mapping[str, Any]) -> str:
    return str(job.get("name") or job.get("id") or "unknown job")


def _is_failed_or_cancelled(job: Mapping[str, Any]) -> bool:
    return job.get("conclusion") in ("failure", "cancelled")


def _is_skipped(job: Mapping[str, Any]) -> bool:
    return job.get("conclusion") == "skipped" or job.get("status") == "skipped"


def is_transient_runner_failure(job: dict, annotations: list[dict]) -> tuple[bool, str]:
    """Classify one failed job, failing closed for ordinary product failures."""

    conclusion = job.get("conclusion")
    steps = job.get("steps") or []
    if conclusion == "cancelled" and len(steps) == 0:
        return True, "cancelled before runner acquisition (no steps executed)"

    if conclusion in ("cancelled", "failure"):
        for annotation in annotations:
            message = str(annotation.get("message") or "")
            lowered = message.casefold()
            for marker in RUNNER_INFRASTRUCTURE_MESSAGES:
                if marker in lowered:
                    return True, f"runner infrastructure annotation: {marker}"

    if conclusion in ("failure", "cancelled"):
        return False, "no known runner infrastructure signal"
    return False, f"job conclusion is not retryable: {conclusion or 'missing'}"


def classify_run_for_retry(
    jobs: list[dict], annotations_by_job_id: dict[int, list[dict]]
) -> tuple[bool, list[str]]:
    """Return true only when every failed/cancelled job is runner-transient."""

    failed_jobs = [job for job in jobs if not _is_skipped(job) and _is_failed_or_cancelled(job)]
    if not failed_jobs:
        return False, ["no failed/cancelled jobs"]

    reasons: list[str] = []
    all_transient = True
    for job in failed_jobs:
        transient, reason = is_transient_runner_failure(
            job, annotations_by_job_id.get(_job_id(job) or -1, [])
        )
        reasons.append(f"{_job_label(job)}: {reason}")
        all_transient = all_transient and transient
    return all_transient, reasons


class GitHubActionsApi:
    """Small urllib-only client for the Actions endpoints used by the watcher."""

    def __init__(
        self,
        repo: str,
        token: str,
        *,
        opener: Callable[..., Any] = urlopen,
    ) -> None:
        self.repo = validate_repo(repo)
        if not token:
            raise ValueError("GH_TOKEN or GITHUB_TOKEN is required")
        self._token = token
        self._opener = opener

    def _request_json(self, method: str, path: str) -> Any:
        request = Request(
            f"https://api.github.com/repos/{self.repo}{path}",
            headers={
                "Accept": "application/vnd.github+json",
                "Authorization": f"Bearer {self._token}",
                "X-GitHub-Api-Version": "2022-11-28",
            },
            data=b"" if method == "POST" else None,
            method=method,
        )
        try:
            with self._opener(request, timeout=30) as response:
                status = getattr(response, "status", getattr(response, "code", "unknown"))
                raw = response.read().decode("utf-8").strip()
                try:
                    return json.loads(raw) if raw else None
                except json.JSONDecodeError as exc:
                    raise RetryControllerError(
                        f"GitHub Actions API returned invalid JSON: {method} {path} (HTTP {status})"
                    ) from exc
        except HTTPError as exc:
            raise RetryControllerError(
                f"GitHub Actions API request failed: {method} {path} (HTTP {exc.code})", status=exc.code
            ) from exc
        except (URLError, TimeoutError) as exc:
            raise RetryControllerError(f"GitHub Actions API request failed: {method} {path}") from exc

    def get_run(self, run_id: int) -> dict[str, Any]:
        payload = self._request_json("GET", f"/actions/runs/{run_id}")
        if not isinstance(payload, dict):
            raise RetryControllerError("GitHub returned an invalid workflow run payload")
        return payload

    def get_jobs(self, run_id: int) -> list[dict[str, Any]]:
        payload = self._request_json("GET", f"/actions/runs/{run_id}/jobs?filter=latest&per_page=100")
        jobs = payload.get("jobs") if isinstance(payload, dict) else None
        if not isinstance(jobs, list):
            raise RetryControllerError("GitHub returned an invalid workflow jobs payload")
        return [job for job in jobs if isinstance(job, dict)]

    def get_annotations(self, job_id: int) -> list[dict[str, Any]]:
        payload = self._request_json("GET", f"/check-runs/{job_id}/annotations?per_page=100")
        if not isinstance(payload, list):
            raise RetryControllerError("GitHub returned an invalid job annotations payload")
        return [annotation for annotation in payload if isinstance(annotation, dict)]

    def rerun_failed_jobs(self, run_id: int) -> None:
        self._request_json("POST", f"/actions/runs/{run_id}/rerun-failed-jobs")


def _annotations_for_jobs(api: GitHubActionsApi, run_id: int, jobs: Sequence[dict]) -> dict[int, list[dict]]:
    annotations: dict[int, list[dict]] = {}
    for job in jobs:
        if not _is_failed_or_cancelled(job):
            continue
        job_id = _job_id(job)
        if job_id is not None:
            try:
                annotations[job_id] = api.get_annotations(job_id)
            except RetryControllerError as exc:
                if exc.status not in (403, 404):
                    raise
                print(f"run {run_id}: warning: annotations unavailable for job {job_id}; continuing without them")
                annotations[job_id] = []
    return annotations


def _transient_target_names(jobs: Sequence[dict], annotations: Mapping[int, list[dict]]) -> set[str]:
    return {
        _job_label(job)
        for job in jobs
        if not _is_skipped(job)
        and _is_failed_or_cancelled(job)
        and is_transient_runner_failure(job, annotations.get(_job_id(job) or -1, []))[0]
    }


def _target_jobs_started_or_succeeded(jobs: Sequence[dict], target_names: set[str]) -> bool:
    targets = [job for job in jobs if _job_label(job) in target_names]
    if not targets or len(targets) != len(target_names):
        return False
    for job in targets:
        if job.get("conclusion") == "success":
            continue
        if job.get("status") == "in_progress" and len(job.get("steps") or []) > 0:
            continue
        return False
    return True


def _has_non_transient_failure(jobs: Sequence[dict], annotations: Mapping[int, list[dict]]) -> bool:
    for job in jobs:
        if _is_skipped(job) or not _is_failed_or_cancelled(job):
            continue
        transient, _ = is_transient_runner_failure(job, annotations.get(_job_id(job) or -1, []))
        if not transient:
            return True
    return False


def run_retry_controller(
    repo: str,
    run_id: int,
    *,
    max_retries: int = 3,
    backoff_schedule: Sequence[float] = (90, 120, 180),
    poll_interval: float = 30,
    poll_timeout: float = 1320,
    api: GitHubActionsApi | Any | None = None,
    sleep: Callable[[float], None] = time.sleep,
    monotonic: Callable[[], float] = time.monotonic,
) -> int:
    """Watch and retry transient release failures, returning a process status."""

    validate_repo(repo)
    validated_run_id = validate_run_id(run_id)
    if max_retries < 0:
        raise ValueError("max_retries must not be negative")
    if not backoff_schedule:
        raise ValueError("backoff_schedule must not be empty")
    if poll_interval < 0 or poll_timeout <= 0:
        raise ValueError("poll_interval must be non-negative and poll_timeout positive")
    if api is None:
        token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
        api = GitHubActionsApi(repo, token or "")

    current_run = api.get_run(validated_run_id)
    observed_attempt = int(current_run.get("run_attempt") or 1)
    max_total_attempts = max_retries + 1
    print(f"run {validated_run_id}: observed attempt {observed_attempt}")
    if observed_attempt >= max_total_attempts:
        print(f"run {validated_run_id}: exit: retry budget exhausted at attempt {observed_attempt}")
        return 0
    if current_run.get("status") in ACTIVE_RUN_STATUSES or current_run.get("conclusion") == "success":
        print(f"run {validated_run_id}: exit: run is active or already successful")
        return 0

    jobs = api.get_jobs(validated_run_id)
    annotations = _annotations_for_jobs(api, validated_run_id, jobs)
    should_retry, reasons = classify_run_for_retry(jobs, annotations)
    print(
        f"run {validated_run_id}: classification={'transient' if should_retry else 'not transient'}; "
        f"reasons={'; '.join(reasons)}"
    )
    if not should_retry:
        print(f"run {validated_run_id}: exit: no retry triggered")
        return 0
    target_names = _transient_target_names(jobs, annotations)
    remaining_retries = max(0, max_total_attempts - observed_attempt)

    for retry_index in range(remaining_retries):
        delay = float(backoff_schedule[min(retry_index, len(backoff_schedule) - 1)])
        print(f"run {validated_run_id}: backoff wait {delay:g}s before retry {retry_index + 1}/{remaining_retries}")
        sleep(delay)

        # Do not collide with a person or another controller that already
        # advanced this workflow run while the backoff timer was running.
        before_retry = api.get_run(validated_run_id)
        before_attempt = int(before_retry.get("run_attempt") or observed_attempt)
        if before_attempt != observed_attempt:
            print(f"run {validated_run_id}: exit: attempt advanced to {before_attempt} before rerun")
            return 0
        if before_retry.get("status") in ACTIVE_RUN_STATUSES or before_retry.get("conclusion") == "success":
            print(f"run {validated_run_id}: exit: run became active or successful before rerun")
            return 0

        api.rerun_failed_jobs(validated_run_id)
        print(f"run {validated_run_id}: rerun triggered for retry {retry_index + 1}/{remaining_retries}")
        deadline = monotonic() + poll_timeout
        while monotonic() < deadline:
            retried_run = api.get_run(validated_run_id)
            retried_attempt = int(retried_run.get("run_attempt") or observed_attempt)
            if retried_attempt <= observed_attempt:
                sleep(poll_interval)
                continue

            retried_jobs = api.get_jobs(validated_run_id)
            retried_annotations = _annotations_for_jobs(api, validated_run_id, retried_jobs)
            if _has_non_transient_failure(retried_jobs, retried_annotations):
                print(f"run {validated_run_id}: exit: non-transient failure observed after rerun")
                return 0

            retried_is_transient, retried_reasons = classify_run_for_retry(retried_jobs, retried_annotations)
            if retried_run.get("status") == "completed":
                if retried_is_transient:
                    target_names = _transient_target_names(retried_jobs, retried_annotations)
                    observed_attempt = retried_attempt
                    print(
                        f"run {validated_run_id}: attempt {retried_attempt} remains transient; "
                        f"refreshing targets ({', '.join(sorted(target_names)) or 'none'}); "
                        f"reasons={'; '.join(retried_reasons)}"
                    )
                    break
                print(f"run {validated_run_id}: exit: retry completed without a transient classification")
                return 0
            if _target_jobs_started_or_succeeded(retried_jobs, target_names):
                print(f"run {validated_run_id}: runner acquired or target jobs succeeded")
                return 0
            sleep(poll_interval)
        else:
            print(f"run {validated_run_id}: exit: polling timed out")
            return 0

    return 0


def _positive_int(value: str) -> int:
    parsed = int(value)
    if parsed <= 0:
        raise argparse.ArgumentTypeError("must be positive")
    return parsed


def _non_negative_float(value: str) -> float:
    parsed = float(value)
    if parsed < 0:
        raise argparse.ArgumentTypeError("must not be negative")
    return parsed


def _parse_backoff_schedule(value: str) -> tuple[float, ...]:
    try:
        parsed = tuple(float(part.strip()) for part in value.split(","))
    except ValueError as exc:
        raise argparse.ArgumentTypeError("backoff schedule must be comma-separated seconds") from exc
    if not parsed or any(seconds < 0 for seconds in parsed):
        raise argparse.ArgumentTypeError("backoff schedule must contain non-negative seconds")
    return parsed


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True, type=validate_repo)
    parser.add_argument("--run-id", required=True, type=_positive_int)
    parser.add_argument("--max-retries", type=_positive_int, default=3)
    parser.add_argument("--backoff-schedule", type=_parse_backoff_schedule, default=(90, 120, 180))
    parser.add_argument("--poll-interval", type=_non_negative_float, default=30)
    parser.add_argument("--poll-timeout", type=_positive_int, default=1320)
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if not token:
        print("GH_TOKEN or GITHUB_TOKEN is required", file=sys.stderr)
        return 2
    try:
        return run_retry_controller(
            args.repo,
            args.run_id,
            max_retries=args.max_retries,
            backoff_schedule=args.backoff_schedule,
            poll_interval=args.poll_interval,
            poll_timeout=args.poll_timeout,
            api=GitHubActionsApi(args.repo, token),
        )
    except (RetryControllerError, ValueError) as exc:
        print(str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
