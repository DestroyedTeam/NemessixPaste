# Recall shelf correction — 2026-09-05

## Scope

NemessixPaste compact edge shelf, not a new layout direction. Product-facing UI
uses NemessixPaste; existing upstream/third-party notices remain intact.
Original clipboard payload, whitespace and paste serialization are unchanged.

- Visible rich text/image/file/link previews no longer require selection.
- HTML/RTF excerpts load on IO, capped at 4096 preview characters, with static
  loading lines and an unavailable fallback. Shared rich parsing concurrency: 2.
- A cancellable sequential queue warms visible items first, then adjacent items;
  ten visible items produce a twenty-item range (minimum 8, maximum 40).
  HTML/RTF and image cache warming is local; no URL fetch is started by this queue.
  Hiding the native window cancels prefetch through the attention flow.
- Unselected/reduced-motion animated images retain a static preview.
- Recall requests real list focus; the first arrow selects another item.
  Click or Command/Ctrl+F enters search. Returning to the list disarms text input.
- Selected cards scroll by missing pixels rather than a whole-card overshoot;
  index zero explicitly resets the leading scroll offset.
- Toolbar has a named Settings gear, matching visual/hit-target dimensions,
  fewer redundant controls and a NemessixPaste label.

## Automated verification

Production configuration: `:app:ktlintCheck :app:desktopTest :app:createDistributable`.
Result: build successful; 1925 desktop tests, 0 failures/errors, 19 skipped.
`git diff --check` and `scripts/check-product-identity.py` passed.
Local macOS package installation uses the existing ad-hoc signing workflow;
no new certificate or keychain is created or unlocked by the signing script.

## Runtime verification boundary

The running app's Clipboard settings reported:
`Saved: Enabled · OS permission: Missing · Shortcut hook: Inactive`.
Do not count synthetic shortcut attempts as a successful recall test. Refresh
macOS Accessibility authorization for the final installed app before finishing:

- [ ] From a disposable editor, shortcut opens the shelf with card 1 fully visible.
- [ ] Unselected visible HTML/RTF/image previews resolve without a selection click.
- [ ] First Right/Down moves 1 → 2; rapid selection does not leave focus in search.
- [ ] Command+F focuses search; refining type/sort returns to list navigation.
- [ ] Settings gear opens Settings; Escape restores the preceding application.
- [ ] Test long-idle recall and both light/dark appearance on the installed build.

UI Quality OS release-check is not a pass: the old evidence uses the pre-rename
project id and a stale revision; release-authoritative fidelity capture is absent.
Automated Kotlin coverage is not a substitute for those runtime/visual checks.
