# Diagnostic logging

All application diagnostic events use the exact Android Logcat tag **`GS_TRACE`**, which is distinct from the package name. No extra logging dependency or UI toggle is required. Events are enabled in debug and release builds. Vault operation spans use Debug; normal events use Info; failures use Warn.

Android Studio Logcat query:

```text
tag:GS_TRACE
```

ADB (include Debug to see Vault operation spans):

```sh
adb logcat -s GS_TRACE:D '*:S'
```

Filter by the **tag**, rather than searching for the application name in the message or package columns. To save a diagnostic session:

```sh
adb logcat -v threadtime -s GS_TRACE:D '*:S' > gs-trace.txt
```

Each line contains a random process `session` ID and a stable `key`, such as `GS.UI_SCREEN`, `GS.RUN_STAGE`, `GS.MAIL_READ`, `GS.LLM_HTTP`, or `GS.DELIVERY_RESULT`. Instrumented operations log `START` and `END` with the same `op` number and elapsed milliseconds. An escaping exception produces `FAILURE` or `CANCELLED` instead of `END`. `END` means the operation returned normally: a worker may have handled a failure or chosen a retry, so also inspect failure, stage and outcome events. Run events include a validated opaque run UUID when available. Operation numbers are unique within a process session; they are not WorkManager IDs and do not persist across restarts.

Example fields (illustrative):

```text
session=<process UUID> key=GS.RUN_STAGE phase=EVENT run=<run UUID> stage=Summarizing
session=<process UUID> key=GS.LLM_CALL op=18 phase=START
session=<process UUID> key=GS.LLM_HTTP phase=EVENT http_status=429
session=<process UUID> key=GS.LLM_CALL op=18 phase=FAILURE elapsed_ms=800 error=LLM_RATE
```

Coverage includes activity lifecycle and screen route templates; ViewModel operations, connection checks and encrypted-state loading; scheduling, workers, leases, retries, time changes and recovery; run stages, candidate/eligible counts, recursive splitting and merge fallback; IMAP, SMTP, delivery outcomes and Sent reconciliation; LLM calls and HTTP statuses; extraction outcomes, digest rendering, account/profile persistence, encrypted storage operations and preferences. Screen events fire when navigation changes, not on every Compose recomposition. Password candidate generation, SSE chunks and individual text parsing steps deliberately do not emit values or per-item traces.

The logger accepts fixed event enums, numeric metadata, stage/outcome enums and validated run UUIDs. Navigation accepts only a fixed set of route templates. Invalid IDs are redacted, unknown routes become `UNKNOWN`, and unknown application failure codes become `APP_FAILURE`. It never logs exception messages, causes or stack traces. Sink failures are contained so logging cannot interrupt processing. JavaMail wire debugging remains disabled; no OkHttp body/header interceptor is installed.

Credentials, profile fields, addresses, subjects, filenames, mail bodies, attachment text, prompt/model content, endpoint URLs, provider messages and cryptographic material are excluded. Logs contain operational timing/count/status metadata and should still be reviewed before sharing. There is no diagnostic upload or custom on-disk log retention; Android controls the Logcat buffers.

After installing the updated APK, reproduce the issue while capturing `GS_TRACE`. Rebuilding alone does not update the installed app.

Saved digest load failures use `GS.UI_DIGEST_LOAD_DECRYPTION`, `GS.UI_DIGEST_LOAD_FORMAT`, `GS.UI_DIGEST_LOAD_STORAGE`, or `GS.UI_DIGEST_LOAD_FAILURE`, with the opaque run UUID. Normal cancellation when progress refreshes the screen emits no content-error event. Filter these diagnostics in Android Studio with `tag:GS_TRACE message:GS.UI_DIGEST_LOAD`.
