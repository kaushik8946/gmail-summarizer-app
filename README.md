# Gmail Summarizer for Android

A native Kotlin / Jetpack Compose app that turns your Gmail inbox into a daily digest, entirely on your phone. It reads mail over IMAP with a Google App Password (no OAuth, no backend), asks **your own** Anthropic-compatible LLM endpoint to summarize it, and emails the digest back to you over SMTP. Protected PDF, Office and ZIP attachments are opened locally using password patterns you define.

Implements [the supplied plan](ANDROID_APP_IMPLEMENTATION_PLAN.md). Android sources are in `android/app`; open this repository root in Android Studio. The Python reference was not present in this workspace and has not been modified.

## Demo

![Walkthrough: home, creating a digest, reading a digest, history, settings and dark mode](docs/demo/walkthrough.gif)

[Full-quality walkthrough video (38 s)](docs/demo/walkthrough.mp4)

The screenshots and recording use **synthetic accounts and mail** (`demo.alex@example.com`, `demo.work@example.com`) on a throwaway emulator, seeded through the app's own encrypted storage and rendered by the real digest renderer. No real mailbox, credential or LLM key appears in them.

| Home | Create a digest | Digest |
|:---:|:---:|:---:|
| <img src="docs/demo/home.png" width="240" alt="Home with two accounts and their latest runs"> | <img src="docs/demo/create-digest.png" width="240" alt="Run sheet: choose accounts, Preview or Send"> | <img src="docs/demo/digest.png" width="240" alt="Digest with overview, highlights and action items"> |
| Accounts, last delivery, schedule and the latest run at a glance. | Preview fetches mail and calls the LLM but sends nothing; Send also emails the result. | Overview, highlights, then every email grouped by category with amounts and deadlines. |

| Needs attention | Delivery uncertain | History |
|:---:|:---:|:---:|
| <img src="docs/demo/needs-attention.png" width="240" alt="Needs attention card with an Add a password profile shortcut"> | <img src="docs/demo/delivery-uncertain.png" width="240" alt="Delivery uncertain recovery card"> | <img src="docs/demo/history.png" width="240" alt="History grouped by day with filters"> |
| A locked attachment names the file and offers a one-tap fix. | An ambiguous send is never retried blindly; recheck Sent mail or decide yourself. | Runs grouped by day; filter by account, status and date. |

| Settings | Dark: Home | Dark: Digest |
|:---:|:---:|:---:|
| <img src="docs/demo/settings.png" width="240" alt="Settings list"> | <img src="docs/demo/home-dark.png" width="240" alt="Home in dark theme"> | <img src="docs/demo/digest-dark.png" width="240" alt="Digest in dark theme"> |
| Every option is a normal form; nothing needs a config file. | Light, dark or follow the system. | The same screens in the dark theme. |

## Status

**Debug and release builds, lint and 44 JVM tests pass. Live use on one real Gmail account has been exercised; full-release acceptance from the plan is still incomplete.**

| Check | Result |
|---|---|
| `assembleDebug`, `assembleRelease` (R8) | Pass. Debug APK 35.2 MB; unsigned release APK 8.8 MB. |
| JVM unit tests | **44 pass**, 0 fail (domain contract 22, logging 7, connection feedback 7, saved content 6, TLS trust 2). |
| Lint (`lintDebug`, `lintRelease`) | 0 errors, 0 warnings, 27 informational dependency-update hints. New warnings fail the build. |
| Real account, emulator (Android 15) | Preview, real send, scheduled send, delivery-uncertain recheck, error states and stall recovery exercised on one personal Gmail account. |
| Instrumented device tests (7) | Passed earlier in development. **Not re-run since the latest changes.** |
| Second live account, OEM / Doze / reboot behaviour | **Not yet verified.** |

See the [test report](android/docs/TEST_REPORT.md) and the [architecture / feasibility record](android/docs/ARCHITECTURE.md) for evidence, the attachment matrix and the remaining gates.

## Build

Use the checked-in Gradle 9.6 wrapper, Android SDK 37 and the JDK 25 daemon toolchain configured by the starter. SDK location belongs in uncommitted `local.properties`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest   # device tests; synthetic data, uninstalls the app afterwards
./gradlew :app:assembleRelease :app:lintRelease
```

`connectedDebugAndroidTest` **uninstalls the app when it finishes, which erases that device's saved accounts**. Run it on a throwaway emulator.

The release APK is unsigned. Configure a private signing key through Android Studio's Generate Signed Bundle/APK flow or an uncommitted signing configuration; never put a keystore, Gmail password or LLM key in source or build files (`*.jks`, `*.keystore` and `.env*` are git-ignored). Run the encrypted-attachment suite on the R8 release before distributing it. Versions are pinned in `gradle/libs.versions.toml`; the starter's AGP 9.5.3 / Gradle 9.6 / SDK 37 / JDK 25 toolchain is intentionally retained. Compose icons come from `material-icons-extended`.

## Setup

1. Open the app and read the disclosure that mail content goes to your LLM service.
2. Settings → Accounts → **Add Gmail account**. Use a 16-letter Google App Password (two-step verification required). Some Workspace or Advanced Protection accounts forbid App Passwords. Never use your regular Google password. There is no OAuth sign-in in this release.
3. Add an LLM profile: an HTTPS Anthropic-compatible Messages endpoint, API key and model. Check the effective `/v1/messages` URL shown. Effort can be None; the default model name is not guaranteed to exist on your gateway.
4. Assign the LLM profile to each account and set its recipient and mailbox. Add an attachment password profile if you receive protected files; new accounts default to None. A profile's Templates box starts empty; filling a field (PAN, date of birth, name and so on) adds every case and format variant of it, and pairings with your other fields, which you can edit or delete.
5. Settings → Diagnostics → **Test all saved connections**. The SMTP test only logs in; no test email is sent. LLM tests can cost a small amount.
6. Home → **Create digest** → Preview. It fetches mail and calls the LLM but sends nothing and records nothing as delivered. Review it, then tap **Send this digest** to email the saved result without another LLM call.
7. Optionally turn on a daily schedule per account (Account settings → Daily schedule). It starts off, generates and emails automatically around the chosen time, and Android may delay it. A 48-hour lookback helps catch up after delays; the default is 24 hours.

## How it behaves

- **Accounts are isolated.** Separate credentials, recipients, mailboxes, schedules, processed records and run locks. Mail from different accounts never shares an LLM request. One failing account does not stop the others.
- **Reading mail.** IMAPS to Gmail with verified TLS, read-only folders and `PEEK`, so mail stays unread. Headers are filtered first; only eligible bodies and attachments are read. Gmail's `X-GM-MSGID` is the preferred identity, with mailbox/UIDVALIDITY/UID as fallback; the RFC Message-ID is never the sole key. Your own digests are skipped.
- **Fast on a phone.** Mail is read in rounds of up to 24 emails over 6 parallel connections, each reusing one login, and progress is checkpointed after every round. Summaries run as up to 4 parallel batches; a failed batch never discards its siblings' paid-for answers. Unsupported or oversized attachments are skipped before download. Mailbox envelopes seen in the last 6 hours are cached in memory only, so a repeat run lists in about 2.4 s instead of 6 s.
- **Summaries.** Anthropic-compatible Messages calls stream over verified HTTPS with redirects disabled. Confirmed context overflow or output truncation splits the batch recursively. Model output wrapped in code fences or prose is tolerated; missing or invalid entries become visible *Uncategorized* placeholders; a failed merge falls back to the concatenated overviews. The prompt includes the local date and zone so "today" is correct.
- **Needs attention** lists real problems only (a locked attachment, an unreadable file, a summary gap), each naming the email and file. Content-cap trimming is a single quiet notice with an **Adjust** link, repeated alerts collapse into "Subject (3 emails)", and a locked attachment with no password profile offers **Add a password profile**, which assigns it to the account when saved.
- **Delivery safety.** The digest is saved before SMTP, sending is claimed transactionally, and acceptance commits the delivery and per-account coverage together. If a connection drops after submission, the run becomes **Delivery uncertain**: its mail is held back from new digests and it is never resent automatically. You can recheck Sent mail (read-only, matches the stable Message-ID and app header), mark it sent, or explicitly choose **Send again**, which may duplicate. SMTP cannot guarantee exactly-once delivery.
- **Background work.** WorkManager runs bounded checkpoint units on one shared queue with a persistent lease. Daily slots handle DST gaps and overlaps. A delayed worker still runs only the latest slot; the days it skipped are saved to the backlog (see below), not replayed all at once. A run that stops making progress for 15 minutes is re-queued once, then marked Needs attention; a run caught mid-send becomes Delivery uncertain. Android Doze, OEM policies, network loss and force-stop can delay work. This is not an exact-time scheduler or an always-on server.
- **Accessibility.** Headings, progress and spinner descriptions, labelled reveal buttons, 48 dp minimum touch targets (audited on every reachable screen), light and dark themes, and a navigation rail on wide screens. TalkBack itself has not been run.
- **Failed days and the backlog.** A scheduled day that fails, or that a late worker skipped, is saved as a backlog entry (manual runs and previews are never saved). Each owed day is retried as its own run, oldest first, one at a time, with its own 24-hour window ending at that day's slot time, so three missed days make three digests. Per account, under Daily schedule: *Retry on the same day* (every 1–23 hours until the next scheduled run) and *Retry on the next day* (after the next scheduled run goes fine). With both off, the days wait and **Run backlog now** on Home runs them. A Gmail problem raises a phone notification; Gmail working but the LLM failing raises a notification and an email to the account's own address. Alerts carry the account, the day and the failure's safe message, never mail content, and there is one per day and kind. Notifications need the Android 13+ permission, requested when a retry option is turned on.
- **Error states.** A digest that cannot be read shows a specific message (damaged format, decryption, storage) with **Retry**. If encrypted app data cannot be opened at all, a full-screen *Storage needs attention* page offers **Retry** and a shortcut to app settings.

## Privacy and local data

Accounts, secrets, password profiles, the source spool, batches and digest payloads are stored in Room encrypted with Android Keystore AES-GCM, a fresh IV and record-bound authenticated data. IDs, stages, timestamps, slot identifiers and keyed provider-identity hashes are plaintext operational metadata. Room itself is not an encrypted database. DataStore holds only appearance, onboarding and retention preferences. Cloud backup and device transfer are disabled; if the Keystore key is lost, re-enter your credentials.

No password or profile data goes into LLM prompts. The API key is sent only in `x-api-key`. Prompts contain the selected email and attachment text plus public instructions, and that text can contain personal information; it is sent to the service you choose. No analytics, ads or crash-content uploads. Screens can be captured, including secret editors; secrets stay masked until you reveal them and are never saved in instance state.

Source bodies exist only in the encrypted spool, are removed after the digest is prepared or cancelled, and expire after 24 hours. History keeps summaries and metadata, not raw bodies. Default history retention is 30 days (7 / 30 / 90 selectable); processing records are kept separately until you reset them. Exports use Android's document picker and contain summaries. Sanitized reports contain version and status counts only.

## Diagnostic logs

Logs use the tag **`GS_TRACE`**: `adb logcat -s GS_TRACE:D '*:S'`. Stable event keys cover navigation, UI actions, background work, run stages, mail, LLM requests, extraction and storage, with operation IDs, run UUIDs and durations for correlation. Credentials and mail or model content are never logged. See [LOGGING.md](android/docs/LOGGING.md).

## Docs

| | |
|---|---|
| [Implementation plan](ANDROID_APP_IMPLEMENTATION_PLAN.md) | Product and engineering specification, with current status per section. |
| [Architecture](android/docs/ARCHITECTURE.md) | Decisions, pinned dependencies and the license review queue. |
| [Test report](android/docs/TEST_REPORT.md) | Executed evidence, attachment matrix and remaining gates. |
| [Lint notes](android/docs/LINT.md) | Warning policy and the two documented dependency exceptions. |
| [Logging](android/docs/LOGGING.md) | `GS_TRACE` fields, coverage and capture commands. |
