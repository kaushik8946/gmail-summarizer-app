# Verification report

> **Current status (16 December 2026).** Debug and release builds, `lintDebug` and `lintRelease` pass (0 errors, 0 warnings, 27 informational hints). **44 JVM tests pass** (domain contract 22, logging 7, connection feedback 7, saved content 6, TLS trust 2). Debug APK 35.2 MB; unsigned R8 release APK 8.8 MB. One live Gmail account was exercised on an Android 15 emulator: preview, real send, a scheduled send, the Delivery uncertain recheck, forced error states and stall recovery. The seven instrumented tests passed earlier but have **not been re-run** since the latest changes, and a second live account, Doze / reboot / OEM behaviour, TalkBack and release signing remain open. See section 16 of the implementation plan. The dated sections below are the original evidence and are kept as history; where they quote 17 / 19 tests, 45 warnings or a 27.6 MB APK, this note supersedes them.

## Baseline evidence — 14 December 2026

This report separates authored implementation/tests from executed evidence. Full acceptance from the plan has **not** been reached.

## Executed checks

| Check | Result |
|---|---|
| Kotlin PSI parsing with locally cached Kotlin 2.2.10 compiler | 27 source/test Kotlin files parsed; zero syntax errors (final source check) |
| Version catalog | Parsed with Python tomllib |
| Android source XML | 10 resources/manifest files parsed successfully |
| Initial escalated Gradle assemble | Not executed: auto-review service HTTP 403, unavailable `codex-auto-review` model |
| Retried escalated Gradle after explicit user approval | Same approval-service failure |
| Normal sandbox offline assemble/unit/lint | Blocked before Gradle initialization: read-only `/home/kaushik/.gradle/...zip.lck` |
| User-reported initial Gradle sync | Hilt 2.57.1 failed against AGP 9 (`Android BaseExtension not found`); updated to Hilt 2.59.2 / KSP2 2.3.6 |
| User terminal `assembleDebug testDebugUnitTest lintDebug` | **BUILD SUCCESSFUL**, 60 tasks executed in 4m 8s; reports inspected locally |
| JVM test XML | **17 tests, zero failures/errors/skips**, DomainContractTest |
| Debug lint XML | **Zero errors, 45 warnings**; two lifecycle checks skipped by obsolete library lint APIs |
| Room schema export | `android/app/schemas/dev.kaushik.gmailsummarizer.core.data.AppDatabase/1.json` generated |
| Debug APK | Present, 27,649,865 bytes (26.4 MiB); application ID `dev.kaushik.gmailsummarizer`, version 0.1.0, minimum API 26 |
| APK signature | `apksigner verify --verbose` succeeded; APK Signature Scheme v2, one signer |
| APK SHA-256 | `41dcc92998d02bdb55034d2e6f4c36133a00166620a67bcd64afb7e186f7ebbe` |
| adb device inventory | Blocked by sandbox socket permissions; no device validation |
| Official Android documentation retrieval | Network resolution unavailable in normal sandbox; escalation blocked before retrieval; links recorded in architecture notes |

The successful Gradle build supersedes the earlier source-only evidence and confirms Kotlin/KSP compilation and debug packaging. Instrumentation/device acceptance and the R8 release gate remain separate.

After inspecting the reports, the constructor qualifier was changed to `@param:ApplicationContext` to remove the Kotlin annotation-target warning, and TimeChangeReceiver now checks the incoming action before enqueuing work. Both post-build changes pass Kotlin syntax parsing but **have not been rebuilt**. The APK and reported 17 passing tests correspond to the version immediately before these two changes.

The 45 lint warnings include 27 dependency update notices, one Gradle update notice, seven unused resources, three URI style suggestions, one window-size suggestion, one resource-shrinking suggestion, one receiver-action warning (fixed in source), one obsolete lifecycle lint registry, and three trust-manager warnings inside the transitive Bouncy Castle bcpkix 1.72 JAR. The application configures platform TLS verification and does not instantiate those Bouncy Castle network helpers; the dependency findings are retained for review rather than suppressed. `UnsafeLifecycleWhenUsage` and `RepeatOnLifecycleWrongUsage` were skipped by the outdated library lint registry.

The native-library strip notice did not fail assembly. Transitive AndroidX path/DataStore libraries were packaged without stripping; release size/symbol review remains pending.

## Repeatable tests and execution status

- **17 JVM tests passed:** code-point caps, explicit unlimited inheritance, category/cap validation, password order/leading zeros/custom keys/DOB formats/candidate budgets, HTTPS endpoint normalization, model unknown/duplicate/missing IDs and wrong field types, SSE completeness/errors/pings/Unicode, request privacy/single-pass substitution, HTML escaping/raw-source removal, DST gap/overlap scheduling, path traversal/XXE, byte budgets, plain OOXML and HTML extraction.
- **4 Android persistence/security tests, not run:** three accounts with separate coverage/no implicit password assignment; AES-GCM nonce freshness and authenticated record binding; uncertain coverage reservations; durable slot claims independent of history.
- **3 Android attachment compatibility tests, not run**, generating synthetic fixtures: plain/encrypted/wrong-password/no-text/corrupt PDF; Standard and Agile Office POIFS encryption; ZipCrypto and AES archives. These are release gates, not evidence they currently pass.

## Attachment matrix

| Format | Source adapter | Runtime / fixture status |
|---|---|---|
| UTF-8 TXT / CSV / MD, HTML cleanup | Bounded decoding / jsoup | HTML adapter JVM test passed; Android checks pending |
| Unencrypted DOCX / XLSX / PPTX XML | Bounded ZIP + secure SAX | DOCX JVM fixture passed; all Android checks pending |
| Standard / Agile Office | POI POIFS EncryptionInfo / Decryptor | **Experimental Android runtime gate**; representative DOCX tests authored, XLSX/PPTX fixture expansion pending |
| Plain / protected PDF | PDFBox Android | Fixture tests authored; device, memory, release validation pending |
| No-text / scanned PDF | Empty outcome, no OCR | Synthetic no-text fixture authored; actual scanned-page fixture pending |
| Ordinary / ZipCrypto / AES ZIP | zip4j streaming | Basic fixtures authored; device checks pending |
| Mixed-entry ZIP with different passwords | Streaming retries preserve previously extracted members | **Known gap:** a later member may remain inaccessible when an earlier encrypted member requires a different password; reported protected, not full parity |
| Unsupported encryption/type, corrupt data | Structured outcomes | Some library exceptions still map to Corrupt; finer encryption classification requires fixture validation |

## Remaining material gates and limitations

1. Debug dependency resolution, Kotlin/KSP compilation, APK generation, all 19 JVM tests and warnings-as-errors lint are complete for the lint-cleanup source. Run instrumentation tests, release lint and R8. Room schema v1 was generated; upgrade/migration fixtures remain future gates. No destructive migration fallback is used.
2. Official target-SDK background/Keystore/API documentation and dependency/security/license review. JavaMail Android 1.6.7 maintenance is a tracked limitation; an actively maintained Angus transport requires Android packaging validation before substitution. POI's Android runtime compatibility and all shrinker rules need proof.
3. Two live dedicated Gmail accounts and a real configured gateway: unread flags, PEEK, stable Gmail IDs, SMTP/STARTTLS, MIME alternatives, endpoint streaming, separate digests and failure isolation. The synthetic suite never sends real email.
4. Device process-death/race/offline/storage-full/acceptance-boundary tests for durable batches, Sending uncertainty, cancellation, stale preview conflicts, reservation release and account deletion. Source state transitions exist; these scenarios have not been certified.
5. Actual WorkManager status observation in UI (currently durable pipeline stages and next target are shown), notification UX, missed-window notices and more exhaustive recovery reconciliation after clock/zone/OEM changes. Current jobs are ordinary bounded workers; there is no long-running foreground mechanism or notification permission request.
6. PDF/Office synchronous library operations use bounded inputs and cooperative deadline checks, but a blocking call can outlast a check; strict process isolation and measured lower-memory behavior remain required. Mixed passwords in one archive need a better seekable extraction strategy. Do not claim full protected-attachment parity.
7. Compose UI automation, large-font/TalkBack/keyboard/device screenshot review, real theme/adaptive layout inspection, and all form validation paths. Bottom navigation is hidden in forms to protect unsaved changes; back prompts before discarding edits. Secret values remain ordinary transient Compose state and are cleared when leaving the editor.
8. Retention currently prunes eligible history on periodic reconciliation; account removal cancels pending delivery through persisted enable/cancel checks and retains shared profiles. Slot claims are deliberately retained with processing records until account deletion so history removal cannot re-trigger a daily slot. Rich seven-day diagnostic event history is not implemented; only sanitized run statuses/report counts are present.
9. A successful saved digest retry does not call the LLM again. Retryable summary/network failures are bounded; lost replies can still incur repeat API charges. No provider-price estimate or exactly-once billing claim is made.

Do not mark the plan's final checklist or feasibility gate complete based on this source delivery. No live credentials or documents were supplied, no real email was sent, and a debug-signed APK is available. A release build and device/live-account acceptance have not been completed.

## Subsequent lint cleanup — verified Gradle rerun

See [LINT.md](LINT.md) for the exact source fixes and exception policy. No dependency versions or wrapper checksum were changed. Dependency-update notices are informational; source/resource warnings were fixed; the known unused Bouncy Castle EST helpers and incompatible Lifecycle lint registry have narrowly scoped exceptions. New warnings fail lint. The two unavailable lifecycle checks remain an explicit coverage limitation.

Executed follow-up checks:

- Seven changed/new Kotlin files (including the two TLS regression tests) were type-checked and compiled with cached Kotlin 2.2.10, the Compose compiler, the exact resolved dependency paths and existing application classes from the successful build. Output was written under /tmp. This is a partial compilation, not a new Gradle/KSP/APK build.
- The existing DomainContractTest suite ran directly via JUnit against the changed Messages classes and existing built application/test classes: **17 passed**.
- All **28** Kotlin files pass PSI syntax parsing. The lint XML and remaining nine Android source XML files parse successfully.
- Two new TLS regression tests are compiled but **not executed**: untrusted certificate rejection and hostname mismatch rejection. They require local sockets. The full JVM suite is now 19 tests; the seven Android tests remain pending.
- Standalone lint CLI experiments using the old Gradle model produced no findings even for a positive control, so their empty output is **not accepted as verification** and does not replace a new Gradle lint run. The original 45-warning report remains unchanged as baseline evidence.
- A fresh Gradle escalation was again rejected before execution by the approval service (HTTP 403: unavailable codex-auto-review model). The user has been asked to rerun assembleDebug, testDebugUnitTest and lintDebug locally.

The earlier APK/checksum table is historical baseline evidence. The following verified rerun supersedes the pending status described above:

| Check | Final cleanup result |
|---|---|
| User-terminal debug assemble, JVM tests and lint | **BUILD SUCCESSFUL** in 1m 4s; 31 tasks executed, 29 up-to-date |
| DomainContractTest | **17 passed**, zero failures/errors/skips |
| TlsTrustTest | **2 passed**, zero failures/errors/skips |
| Debug lint report | **Zero warnings/errors**, 28 informational `Hint` findings for dependency/toolchain updates |
| Policy | Warnings treated as errors; documented dependency exceptions remain; unavailable Lifecycle checks are not restored |
| Rebuilt debug APK | 27,664,636 bytes; includes lint cleanup |
| Rebuilt APK SHA-256 | `c4dd399b80e6b7e30d79d68fff56810cfa79b79974eeef811d3a2d928348b5c1` |
| APK signature | Verified with apksigner; APK Signature Scheme v2, one signer |

Both TLS tests have now executed and passed. The seven Android instrumentation tests, live-account acceptance and release/R8 checks remain pending. No post-verification application code changes were made; this follow-up updates documentation only.


## Mirroring change — 14 December 2026

At the user's explicit request, capture protection was removed from all account, LLM and attachment-password editors. The `PrivateScreen` helper and every `FLAG_SECURE` call were removed. All screens now permit mirroring/screenshots/recording. Mask/reveal controls and transient secret state are unchanged; explicitly revealed content is visible in captures.

Changed UI sources compile against the cached resolved dependencies and existing application classes. The last verified APK predates this change; rebuild/reinstall before checking on the connected phone. This small UI flag change adds no new tests; physical-device mirroring verification is pending.

## GS_TRACE logging follow-up

Added a centralized typed diagnostic logger and operation/event instrumentation across lifecycle, navigation, UI operations, scheduling/workers, run coordination, mail, LLM, attachment extraction, rendering, preferences and encrypted storage. The distinct tag is `GS_TRACE`; fixed keys, process sessions, operation IDs and optional validated run UUIDs support filtering/correlation. Messages, stack traces, credentials and source/model content are excluded. See `LOGGING.md`.

Verification for this follow-up is recorded separately from the earlier successful Gradle build. A full Gradle invocation was attempted but could not start because the wrapper lock in `~/.gradle` is read-only in this session. The installed APK and previous Gradle lint report do not yet verify these logging changes. Full Gradle build/test/lint and physical-device Logcat/mirroring checks remain pending.

Current-source checks passed using the cached Kotlin 2.2.10 compiler with Compose/serialization plugins and cached application dependencies: every logging-modified Kotlin source plus the logger and its tests compiled without diagnostics. JUnit then passed **24 tests**: seven `AppLogTest` cases and the 17 existing `DomainContractTest` cases. Logging tests cover stable keys/correlation, malicious identifiers/routes and exception content, safe application error codes, cancellation, broken sinks, typed outcomes and non-local return/exception preservation. The two socket-based TLS tests were not rerun in this restricted session; they remain part of the pending full Gradle test invocation (26 total JVM tests with the new tests).

## Toast and LLM connection feedback follow-up

Replaced transient Snackbar notices with app-level Toast delivery and added completion feedback to previously silent user actions. LLM profile tests now use the current draft settings and optional in-memory replacement key, are available before the first save, prevent duplicate submissions, and show progress plus a persistent, scoped success/error result. Editing settings marks old results as stale. Authentication/access rejection explicitly identifies the API key/access issue; missing-key, network and unexpected errors also produce visible results without exposing raw exceptions. Account/diagnostics test runs report aggregate pass/failure counts.

Full Gradle build/test/lint and physical-device Toast checks remain pending because this session cannot write the Gradle cache. Tests use synthetic outcomes and do not contact a live provider or validate a real API key.

Cached Kotlin 2.2.10 compilation with Compose/serialization plugins passed for all feedback-modified sources (including the editor/details Composables and updated gateway contract). JUnit passed **31 tests**: seven `ConnectionFeedbackTest`, seven `AppLogTest`, and 17 `DomainContractTest` cases. Feedback tests verify authentication rejection, missing credentials, network failure, success, sanitized unexpected/validation errors, cancellation propagation and aggregate results. Full Gradle should run 33 JVM tests including the two socket-based TLS tests; those two were not rerun here.

## Saved-content loading error fix

The details screen previously caught coroutine cancellation as a decryption error and never cleared that flag after a successful reload. Loading now publishes a fresh state, propagates cancellation, and checks coroutine activity before publishing late results. Missing content is separate from decryption, incompatible/damaged format, storage and other loading failures. Actual failures use fixed diagnostic keys without raw exception messages. A retry button reloads local saved content without restarting processing or calling the LLM. Resume-processing controls are withheld while loading or after a load failure; the saved content is preserved.

Cached Kotlin compilation with the Compose/serialization plugins passed for the modified sources, new loader and regression tests. Full Gradle build/test/lint was attempted: sandbox execution could not write the Gradle wrapper cache, and automatic approval review rejected the escalated command before execution because the review model was unavailable (HTTP 403). Full Gradle and physical-device verification remain pending; no replacement APK has been built by this session.

JUnit passed **37 tests**: six new `SavedContentTest` cases plus the previous 31 feedback/logging/domain tests. New cases cover progress-update cancellation, recovery after a storage failure, absent content after a prior error, distinct failure categories with sanitized messages, cancellation identity, and preventing late content/errors from cancelled loads. The two socket-based TLS tests were not rerun; the full Gradle JVM suite now contains 39 tests.

## Failed scheduled days: backlog, retries and alerts — 29–30 December 2026

A scheduled day that fails, or that a late worker or a force-stop skipped, is saved as an encrypted `backlog` record and retried as its own run (one email per day, each with its own 24-hour window ending at that day's slot time). Per-account settings: retry on the same day (every 1–23 h until the next scheduled run) and retry on the next day. A day stops being retried automatically after five failures; the user can skip it or retry it. A Gmail problem raises a phone notification; Gmail working but the LLM failing raises a notification and an email to the account's own address. Manual runs and previews never enter the backlog.

Checked on the Medium_Phone emulator with synthetic mail and LLM fakes, an in-memory database and the real scheduler and run coordinator. The full Gradle `assembleDebug`, `testDebugUnitTest`, `lintDebug` and `lintRelease` all passed.

- **JVM tests:** 13 `BacklogTest` cases (failure classification, day windows, ordering, retry timing, the five-failure cap, gap detection, old records decoding with retries off) and the catch-up label case in `DigestRendererTest`.
- **Device tests:** 8 `BacklogFlowTest` cases. Three failed days plus a good fourth give four separate digests with non-overlapping windows; a Gmail failure alerts once and does not email; an LLM failure alerts once and emails once; a stuck day alerts once and can be skipped or retried; a repaired password restarts owed days only when a retry option is on; days with no trace are saved silently; manual runs and previews never enter the backlog; removing an account removes its backlog.
- **UI:** the retry settings, the disabled hours field, the 1–23 validation, the notification permission prompt and the notification tap (cold, warm and unknown account) were exercised on the emulator. The real database was unchanged afterwards (51 processed rows).

Not exercised: a real scheduled failure on a phone, WorkManager's timer for the same-day retry, and any run on the Samsung A55.

## Gmail tabs per account — 30 December 2026

Each account chooses which Gmail inbox tabs it reads (Primary, Social, Promotions, Updates, Forums), in Account settings under "Mail & summaries". All five are on by default, so existing accounts read everything as before. Mail Gmail has not put in any tab is always included, and the filter only applies to INBOX. Each email's tab is passed to the LLM as a one-line hint ("Gmail tab: Promotions"). If Gmail's tab search is unavailable, the run includes all mail and the digest says the filter was not applied.

Gmail facts, checked read-only on the real account on Medium_Phone (counts only, nothing logged about content):
- Gmail supports `X-GM-RAW` with `category:primary`, `social`, `promotions`, `updates` and `forums`. In the last 7 days: 207 mails; Primary 149, Social 7, Promotions 51, Updates 90, Forums 0; none in no tab.
- A mail can be in two tabs: 90 mails were in both Primary and Updates. Both tabs are kept and shown to the model.
- `X-GM-LABELS` does not report tabs over IMAP (no `CATEGORY_*` names), so each mail's tabs come from one search per tab.
- With the final code, a 48-hour window gave: all tabs 70 mails; Primary and Updates 51 (Promotions excluded, nothing in a chosen tab dropped); Promotions only 18. Choosing tabs for another mailbox applies no filter. The stored account was not changed.

Tests: 6 JVM cases in `TabSearchTest` (defaults and old records, query building, two-tab mails, the model hint, the notice) and 1 device case (a skipped filter still delivers with the notice, and one account's tabs never change another's). The full suite passed: build, unit tests, debug and release lint, and 18 device tests. The real database was unchanged afterwards (51 processed rows).
