# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Native Kotlin / Jetpack Compose Android app that fetches Gmail via IMAP (App Password, no OAuth), summarizes mail with a user-configured Anthropic-compatible Messages endpoint, and emails the digest via SMTP. Spec: `ANDROID_APP_IMPLEMENTATION_PLAN.md` (the reference behavior; no Python reference exists in the workspace). Status, privacy model, and recovery semantics are in `README.md`; deeper notes in `android/docs/` (`ARCHITECTURE.md`, `TEST_REPORT.md`, `LINT.md`, `LOGGING.md`).

## Layout quirk

The Gradle root is the repo root (open it in Android Studio), but the `:app` module lives in `android/app` (remapped in `settings.gradle.kts`). Package: `dev.kaushik.gmailsummarizer`. Versions are pinned in `gradle/libs.versions.toml`; the starter's AGP 9.5.3 / Gradle 9.6 / SDK 37 / JDK 25 toolchain, minSdk 26, is intentionally retained. `local.properties` (SDK path) is uncommitted.

## Commands

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug   # standard verification
./gradlew :app:testDebugUnitTest --tests "dev.kaushik.gmailsummarizer.core.DomainContractTest"   # single test class
./gradlew :app:connectedDebugAndroidTest                              # device tests (synthetic data)
./gradlew :app:assembleRelease :app:lintRelease                       # release is unsigned
```

Lint treats new warnings as errors; dependency-update hints are informational and two dependency checks are excluded by documented exception (see `android/docs/LINT.md`). Don't upgrade pinned versions without a full build plus regression run. Logs use tag `GS_TRACE` (`adb logcat -s GS_TRACE:D '*:S'`); never log credentials or mail/model content.

## Architecture

Under `android/app/src/main/java/dev/kaushik/gmailsummarizer/`:

- `core/domain` — `Ports.kt` defines interfaces; `RunCoordinator.kt` orchestrates a run through checkpointed stages (fetch → batch summarize → merge → save ready digest → send). Transport, LLM, and storage are injected via ports (Hilt `PortsModule`/`StorageModule` in `core/data/Dependencies.kt`).
- `core/mail` (`GmailTransport`: IMAPS read-only/PEEK, SMTP), `core/llm` (`MessagesGateway`: streaming SSE, recursive batch splitting on overflow/truncation), `core/attachments` (local PDF/Office/ZIP extraction and password candidates), `core/digest` (rendering), `core/security` (`Vault`: Keystore AES-GCM), `core/data` (Room + DataStore), `core/logging`.
- `background` — WorkManager: one unique global chain serializes per-account units, with a DB lease; `Scheduler` handles calendar slots (DST-aware, persistent slot claims).
- `ui` — Compose screens, `AppViewModel`, editors; Toast/persistent connection-test feedback in `ConnectionFeedback`.

Invariants that span files and must be preserved:
- Accounts are isolated: separate credentials, recipients, schedules, coverage; mail from different accounts never shares an LLM request.
- Room payloads (accounts, secrets, spool, batches, digests) are encrypted via `Vault` with record-bound AAD; IDs/stages/timestamps/identity hashes stay plaintext. Room itself is not encrypted. Backup/transfer disabled.
- Message dedup prefers Gmail `X-GM-MSGID`, falling back to mailbox/UIDVALIDITY/UID; RFC Message-ID is never the sole key.
- Digests are persisted before SMTP; sending is claimed transactionally; acceptance commits delivery and coverage together. Ambiguous SMTP outcomes become "Delivery uncertain", reserve coverage, and are never auto-resent.
- Source mail bodies live only in an encrypted spool (expires after 24h); history keeps summaries and metadata only.
- No passwords/profile data go into LLM prompts; API key only in `x-api-key`; HTTPS only, redirects disabled.

Tests: JVM tests in `src/test` (TLS trust, domain contract, saved content, connection feedback, logging); device tests in `src/androidTest` (isolation/crypto, attachment compatibility).
