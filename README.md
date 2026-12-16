# Gmail Summarizer for Android

Native Kotlin / Jetpack Compose implementation of [the supplied plan](ANDROID_APP_IMPLEMENTATION_PLAN.md). Android sources are in `android/app`; open this repository root in Android Studio. The Python reference was not present in this workspace and has not been modified.

**Status: debug build verified; full-release acceptance remains incomplete.** The user ran debug assembly, unit tests and lint successfully on 14 December 2026. All 19 JVM tests passed, the Room v1 schema was generated, and the debug APK signature was verified. Seven device tests and live-account/background acceptance remain pending. The lint cleanup is build-verified: zero warnings/errors and 28 informational dependency-update hints; see [the lint notes](android/docs/LINT.md) for the scoped exceptions. See [test report](android/docs/TEST_REPORT.md) and [architecture / feasibility record](android/docs/ARCHITECTURE.md).

## Build

Use the checked-in Gradle 9.6 wrapper, Android SDK 37 and the JDK 25 daemon toolchain configured by the existing starter. Android Studio can provision the toolchain. SDK location belongs in uncommitted `local.properties`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Built debug APK: [app-debug.apk](android/app/build/outputs/apk/debug/app-debug.apk) (27,664,636 bytes, approximately 26.4 MiB), including the verified lint cleanup.

```sh
./gradlew :app:connectedDebugAndroidTest
./gradlew :app:assembleRelease :app:lintRelease
```

The instrumentation suite uses synthetic data and no network credentials. The release APK is unsigned: configure a private release signing key through Android Studio's Generate Signed Bundle/APK flow or an uncommitted signing configuration. Never embed a developer signing key, Gmail password or LLM key in source/build files. Run the encrypted attachment suite on the R8 release before distribution; compiling it does not prove Android compatibility.

The starter's AGP 9.5.3 requires its newer Android plugin API. Hilt was updated from 2.57.1 to 2.59.2 after the reported `Android BaseExtension not found` error; KSP 2.3.6 uses the KSP2 path. The corrected debug build succeeded in the user’s terminal. The latest lint run completed with zero warnings/errors and 28 informational update hints. Two dependency lint checks remain unavailable under a documented compatibility exception, so this is not a full release audit. All versions are pinned in `gradle/libs.versions.toml`.

## Setup

1. Open the app and review the external LLM disclosure.
2. Settings → Accounts → **Add Gmail account**. Use a 16-letter Google App Password, with two-step verification enabled. Some Google Workspace / Advanced Protection policies prohibit App Passwords. Do not use a regular Google password. There is no OAuth sign-in in this release.
3. Add an LLM profile with an HTTPS Anthropic-compatible Messages endpoint, API key and model available to your gateway. Check the displayed effective `/v1/messages` endpoint. Effort can be None. The copied default model is not guaranteed to be available.
4. Assign that LLM profile to each Gmail account. Set its recipient and mailbox. Add and explicitly assign a local attachment password profile if needed; new accounts default to None.
5. Test saved connections. The SMTP test authenticates only; no test email is sent. LLM tests can incur a small API charge.
6. Create a preview. It fetches mail and calls the LLM, but sends nothing and records no delivered coverage. Review issues and tap **Send this saved digest** to email it without a second summary request.
7. Optionally enable a daily schedule for each account. It generates and sends automatically around the selected time. It starts disabled. A 48-hour window can improve catch-up; the copied default is 24 hours.

## Behavior and recovery

- Accounts have separate source mail, recipients, schedules, credentials, processing records and outbox coverage. All-account operations queue separate jobs; mail from different accounts is never put in the same summary request.
- IMAPS uses Gmail TLS, read-only folders and PEEK. Headers are filtered before eligible bodies/attachments are parsed. Gmail X-GM-MSGID identities are preferred, with mailbox/UIDVALIDITY/UID fallback; RFC Message-ID is not the sole dedup key. Own digests are excluded.
- Main Messages calls stream over verified HTTPS; redirects are disabled. Validated batch results checkpoint separately. Confirmed context overflow/output truncation splits recursively. Missing/invalid summaries become visible Uncategorized placeholders. Merge failures retain individual overviews/highlights.
- Ready-to-send results are saved before SMTP. Sending is claimed transactionally. Acceptance commits delivery and per-account coverage together. A crash/network loss after submission may produce **Delivery uncertain**, which reserves coverage and never automatically resends.
- In uncertain recovery, inspect Sent mail, run a read-only stable-ID reconciliation, mark as sent after checking, or explicitly authorize **Send again — may duplicate**. Not finding a Sent copy is not proof of non-delivery. SMTP cannot guarantee exactly-once delivery.
- WorkManager runs bounded checkpoint units using a shared queue and persistent lease. Calendar slots account for DST gaps/overlaps and persistent slot claims survive history deletion. Delayed old workers coalesce to the latest daily slot. Android Doze, OEM policies, network availability and force-stop can delay work; this is not an exact-time scheduler or always-on server.
- Preview send checks account enablement, cancellation, stale coverage and unresolved reservations. It retains the displayed recipient snapshot even if settings changed. Cancellation cannot recall a message already submitted.

## Privacy and local data

App-private Room payloads use Keystore AES-GCM with record-bound authenticated data and a fresh IV. Saved accounts, secrets, password profiles, source spool, batches and digest payloads are encrypted. IDs, stages, timestamps, schedule slot identifiers, and keyed provider identity hashes are operational plaintext metadata. Room itself is not an encrypted database. DataStore holds appearance, onboarding and retention preferences only.

No password/profile data is added to LLM prompts. The key is sent only in `x-api-key`; prompts contain the selected email/attachment text plus public processing instructions. Email content can itself contain personal data and is sent to your chosen service. No analytics or crash-content uploads are configured. All app screens allow mirroring, screenshots and screen recording, including secret editors. Passwords and keys stay masked until explicitly revealed; revealed values are visible in captures. Revealed secrets are not saved in instance state. Cloud backup/device transfer are excluded; losing the Keystore key requires re-entry/clearing unusable local data.

Source bodies are retained only in encrypted resumable spool, removed after digest preparation/cancellation and expired after 24 hours. Saved history retains summary data and source metadata, not raw bodies/attachment text. Default history retention is 30 days; processing references have independent retention. Explicit text/HTML exports use Android's document picker and contain summaries. Sanitized reports contain platform/version/status counts, no mail content or account addresses.

See [compatibility and remaining gates](android/docs/TEST_REPORT.md) before using production accounts. Live Google/gateway acceptance requires dedicated user-controlled test accounts; no real credentials are requested or committed.

## Lint

Source/resource warnings have been addressed, and new warnings fail the lint task. Dependency/toolchain update suggestions remain visible as informational findings while tested versions stay pinned. Two narrow dependency-check exceptions are documented in [LINT.md](android/docs/LINT.md); the known incompatible Lifecycle checker still omits its two checks. This is not a claim that every dependency was upgraded or every upstream check restored.

The full debug Gradle build, all 19 JVM tests (including both TLS rejection tests), and warnings-as-errors lint passed. The report contains zero warnings/errors and 28 informational dependency-update hints. Instrumentation and release/R8 validation remain separate gates.

## Diagnostic logs

Application logs use the distinct tag **`GS_TRACE`**. In Android Studio use `tag:GS_TRACE`, or run `adb logcat -s GS_TRACE:D '*:S'`. Stable event keys cover screen navigation, UI operations, background work, run stages, mail, LLM requests, extraction and storage. Operation IDs, run UUIDs and durations help correlate events; credentials and mail/model content are excluded. See [LOGGING.md](android/docs/LOGGING.md) for fields, coverage and capture commands.

## Connection feedback

User actions show Toast feedback for errors and completed saves, removals, exports and run controls. LLM profiles have a **Test connection** button for both new and existing profiles. It tests the displayed model/endpoint/settings and any newly entered API key; leaving the replacement key blank uses the saved key. The draft key is used in memory for the test and is saved only when you choose Save. Tests show progress, a completion Toast, and a persistent success/error result. Rejected keys/access, missing keys, network failures and other errors receive distinct feedback; editing the configuration marks the previous result as out of date. Account and diagnostics tests also show a completion summary.
