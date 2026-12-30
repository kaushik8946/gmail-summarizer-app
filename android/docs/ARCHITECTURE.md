# Architecture decision record

> **Current status (16 December 2026).** The decisions below stand. Since this record was first written the build gained parallel mail reads that reuse one IMAP login per slice, parallel summary batches, an in-memory header cache (6 hours, never persisted), a per-email extraction budget, stalled-run recovery after 15 minutes, a redesigned Material 3 UI with dark theme, and `material-icons-extended`. 44 JVM tests pass and lint is clean. Android runtime gates are partly closed: one live account, one scheduled slot and several recovery paths were verified; Doze, reboot, OEM behaviour, a second account, TalkBack and Office decryption parity remain open. See section 16 of the implementation plan.

## Original record — 14 December 2026

Status: debug compilation/packaging, all 19 JVM tests and warnings-as-errors lint verified; Android runtime feasibility gates NOT yet passed.

The supplied workspace contained only an Android Studio starter and the implementation plan. No Python reference sources or production credentials were available. The documented behavior in the plan is the reference. Android sources live in android/app; the root Gradle wrapper remains the Android Studio entry point.

Use Kotlin/Compose, Hilt, Room with encrypted payloads, DataStore for non-content preferences, WorkManager, OkHttp Messages SSE, Android JavaMail, PDFBox Android, zip4j and POI POIFS decryption. Exact versions are pinned in gradle/libs.versions.toml. Debug dependency resolution/compilation is verified; runtime support must not be claimed until the device gates pass. Android JavaMail is chosen for its Android packaging; its older maintenance status is a tracked limitation pending Angus runtime evaluation. POI's desktop rendering APIs are never used; Standard/Agile decryption is an explicit Android runtime gate, not assumed parity.

The existing SDK 37 / AGP 9.5.3 / Gradle 9.6 starter is retained. Minimum SDK is 26. Review release compatibility against current official documentation before distribution.

Operational database columns (random IDs, run stage, timestamps, schedule slot identities and keyed provider identity hashes) remain plaintext. Accounts, profile settings, source metadata, source spool, validated batches and digest payloads are AES-GCM encrypted using an Android Keystore key, fresh random IV, and record-specific authenticated data. No per-use biometric requirement; background access begins after device unlock. Backup and transfer are disabled. Keys are not exported.

One unique global WorkManager chain serializes account units. A database lease protects cross-worker races; sending is claimed transactionally and never recovered by expiry alone. Work contains opaque IDs only. Successful LLM batches and encrypted source snapshots survive worker interruption; expired source snapshots are re-fetched. SMTP uncertainty reserves coverage until explicitly resolved. Preview delivery rechecks coverage and current account status.

## Blocking environment evidence

An escalated Gradle build was attempted and rejected before execution: the automatic approval service returned HTTP 403 because codex-auto-review is unavailable. The user authorized continuing; a second attempt encountered the same service error. These restrictions blocked the agent’s Gradle execution and official documentation retrieval. The user subsequently ran Gradle successfully in their terminal: the resulting debug APK, 17 passing JVM tests, Room schema and zero-error/45-warning lint report were inspected. Device integration, release compilation and screenshots remain unverified. Do not bypass the approval check.

## Required feasibility evidence before full release

- Dedicated-account IMAP PEEK flags, SMTP STARTTLS, stable Sent reconciliation and live Messages SSE.
- Plain/encrypted/wrong-password/scanned PDF; Standard and Agile Office; ordinary/ZipCrypto/AES and mixed/nested ZIP fixtures on Android and in an R8 release.
- Measure APK size and peak memory on a lower-memory device; library licenses/dependency vulnerability review.
- Doze/reboot/process death/offline/SMTP acceptance boundaries, API 26 and current target, plus OEM background behavior.

Official references to consult when network execution is restored:
https://developer.android.com/develop/background-work/background-tasks/persistent
https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running
https://developer.android.com/privacy-and-security/keystore
https://developer.android.com/develop/ui/compose
https://developers.google.com/identity/authorization
https://developers.google.com/workspace/gmail/api/auth/scopes

## Pinned dependency candidates and license review queue

These versions resolved and compiled in the successful debug build. This is not proof of device runtime compatibility or completed legal/security review. Preserve bundled license/notice resources; the app merges those resources rather than stripping them.

| Component | Version | Expected upstream license family to verify from resolved artifacts |
|---|---|---|
| AGP / Gradle | 9.5.3 / 9.6.0 | Apache 2.0 |
| Kotlin / serialization | 2.2.10 / 1.9.0 | Apache 2.0 |
| Compose BOM / Material 3 | 2026.02.01 | Apache 2.0 |
| Hilt / KSP2 | 2.59.2 / 2.3.6 | Apache 2.0 |
| Room / WorkManager / DataStore | 2.8.1 / 2.10.5 / 1.1.7 | Apache 2.0 |
| Navigation / lifecycle | 2.9.4 / 2.9.3 | Apache 2.0 |
| OkHttp | 4.12.0 | Apache 2.0 |
| JavaMail Android / activation | 1.6.7 | CDDL / GPL with Classpath Exception; verify redistribution obligations |
| jsoup | 1.21.2 | MIT |
| zip4j | 2.12.0 | Apache 2.0 |
| PDFBox Android | 2.0.27.0 | Apache 2.0 plus transitive notices |
| Apache POI core (POIFS only) | 5.4.1 | Apache 2.0 plus transitive notices |

Run `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` after dependency access is restored and review all transitive licenses, Android API dependencies, CVEs and R8 output. Existing Android Studio core/activity/test pins are retained from the starter; upgrades require a successful full build and regression checks. No native attachment dependency is intentionally introduced; inspect resolved AARs before asserting the final ABI matrix or APK size.

## Debug build evidence

On 14 December 2026, `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` succeeded in the user terminal. The debug APK is 27,649,865 bytes and passes APK v2 signature verification. All 17 JVM tests passed. See TEST_REPORT.md for the SHA-256, the 45 lint warnings, skipped dependency lint checks, and the two post-build warning fixes requiring a rebuild.

## Verified lint cleanup

A subsequent user-terminal debug build on 14 December 2026 completed in 1m 4s. All 19 JVM tests passed, including certificate/hostname rejection. Lint has zero warnings/errors and 28 informational version-update hints; scoped dependency exceptions and the two unavailable Lifecycle checks are documented in LINT.md. The rebuilt APK is 27,664,636 bytes and passes v2 signature verification. No dependency versions changed in this cleanup; Android runtime and release gates remain outstanding.

## Failed scheduled days (backlog) — 30 December 2026

Backlog entries are encrypted `secure_records` rows of kind `backlog` (id `backlog:<account>:<date>`), so the Room schema stays at version 1. Only runs that have a schedule slot and are not previews can create one; manual runs and previews are ignored by all backlog code.

- **Recording.** `RunWorker` reports a run that ends in `NeedsAttention` (a thrown failure, an SMTP rejection, a stalled run) to `Scheduler.onScheduledFailure`, which saves the day, alerts once per day and kind, and continues the retry cycle. `SlotWorker` saves days a late worker skipped, and `Scheduler.saveGapDays` saves days that left no trace, using the time the schedule was switched on.
- **Retrying.** A cycle marks owed days pending and runs the oldest one at a time. A failed run is resumed in place (keeping its window and paid-for summaries); a day that never ran gets a fresh run whose mail window ends at that day's slot time (`RunRequest.windowEnd`). Cycles start after the day's own run goes fine with "retry on the next day", every N hours with "retry on the same day" (`BacklogWorker`), after a password repair when a retry option is on, or from "Run backlog now". A day stops being retried after five failures.
- **Alerts.** `AlertSink` decides who is told: Gmail problems (`MAIL_*`, `SMTP_*`, `ACCOUNT_*`) get a phone notification; `LLM_*` failures get a notification and an email to the account's own address; a day that hits the cap gets its own notification. Text never contains mail content. Tapping a notification opens Home for that account.
- **Rules without Android.** `background/Backlog.kt` holds the pure rules so they are unit-tested.
