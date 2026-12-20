# Reviewing Android Companion changes

View uses its own WebView, configuration and kiosk policy. There is no Companion fork, embedded Companion runtime, automatic source sync or requirement to keep repository histories aligned.

Start with [home-assistant/android releases](https://github.com/home-assistant/android/releases). The initial directory reference is [2026.11.1](https://github.com/home-assistant/android/tree/743db58e8749709c187d33b2192be9fcc149997b). This identifies useful paths. It does not imply that View includes that release or has audited every change in it.

## Repeatable review

1. Check stable releases monthly and review relevant security advisories promptly. Record the last reviewed tag and commit, then verify the candidate tag and commit. Use GitHub’s **Compare** view between the two tags, including changes outside the familiar paths.
2. Triage release notes and changed files for WebView lifecycle, redirect handling, sign-in, cookies, network changes, discovery, Android permissions, theme handling and related regression tests. Look under `app/src/main/kotlin/io/homeassistant/companion/android/webview/` and `common/src/main/kotlin/io/homeassistant/companion/android/common/data/`. Recheck paths after refactors.
3. Map the behavior to a View component. A redirect fix belongs in the address policy or WebView client. Connection setup belongs in discovery or the form. Leave Companion registration, sensors and notification infrastructure out unless separately approved. Do not introduce a native credential flow to follow a Companion-specific change.
4. Record **adopt**, **defer** or **skip** and the reason. Prefer an original implementation against the platform APIs. Before copying any upstream source or assets, review the exact revision’s license, file notices and dependency terms with the project owner. Preserve required attribution only after authorization. Never import proprietary kiosk code.
5. For an adopted change, add a failing regression case, implement the narrow fix, run the full checks and test both display modes. Review permission differences, origin isolation, session handling, offline recovery and rollback. Update the review record when complete.

### Suggested review record

| Field | Include |
| --- | --- |
| Compared revisions | Both tags and immutable commit links |
| Candidate | Upstream pull request, issue or advisory and affected behavior |
| Decision | Adopt, defer or skip, with rationale, permission impact and source provenance |
| Evidence | View change, regression tests, emulator or test device observations and remaining gaps |
| Follow-up | Next baseline and any deferred work |

Use synthetic examples. Omit private installations, credentials, customer URLs, screenshots of real dashboards and session data.
