# Lint cleanup and explicit exceptions

The original debug report had zero errors and 45 warnings. This cleanup fixes source/resource findings and keeps the tested dependency/toolchain pins. It does not claim that dependencies have been upgraded or that unavailable dependency lint checks have been restored.

## Source fixes

- Read actual Compose window width through `LocalWindowInfo.containerSize` and density for the adaptive rail threshold, instead of `Configuration.screenWidthDp`.
- Use `String.toUri()` at the three navigation sites.
- Remove the seven unreferenced starter color resources.
- Enable release resource shrinking alongside code shrinking.
- Check the received time/time-zone action before enqueuing reconciliation; the receiver is also non-exported.
- Qualify the constructor injection annotation with `@param:ApplicationContext` to keep its target explicit.

All cleanup changes were included in the successful user-terminal build on 14 December 2026. The updated lint XML, both test-suite XML reports and rebuilt APK were inspected afterward.

## Version update notifications

`GradleDependency`, `NewerVersionAvailable` and `AndroidGradlePluginVersion` are informational in app/lint.xml. This preserves visible update recommendations without treating every newly published dependency as an application defect. Current pins passed the initial debug build and 17 JVM tests. Kotlin, its Compose/serialization plugins, AGP, KSP, Gradle and the daemon JDK need coordinated validation before an upgrade. The wrapper's SHA-256 check remains intact.

This is a severity policy, **not** a dependency upgrade. It does not suppress deprecated-API, unsupported-SDK, vulnerable-code or other correctness/security checks. No baseline for the whole report was added. `warningsAsErrors = true` makes remaining/new warnings fail the Gradle lint task. Reports can still contain informational update notices.

## Bouncy Castle dependency finding

The three `TrustAllX509TrustManager` findings are in PDFBox Android's transitive `org.bouncycastle:bcpkix-jdk15to18:1.72`, in unused EST certificate-enrollment helpers:

- `org.bouncycastle.est.jcajce.JcaJceUtils$1`: empty client/server checks.
- `org.bouncycastle.est.jcajce.JcaJceUtils$2`: empty client check; its server check performs PKIX validation.

These locations were verified by inspecting the resolved JAR with `javap`. Production code does not call `org.bouncycastle.est`, configure custom trust managers, install an alternate HTTPS socket factory, or override hostname verification. Messages uses the default OkHttp TLS trust configuration with redirects disabled. JavaMail requires TLS/STARTTLS and hostname verification; no wildcard trust property is set. Bouncy Castle is used only through document encryption/decryption libraries.

Removing bcpkix or its whole parent dependency would risk PDF public-key/decryption class loading and is not a justified lint-only change. app/lint.xml therefore exempts **only** the exact cached bcpkix artifact/version, not application code or all security findings. Review the exception whenever PDFBox/Bouncy Castle changes, or if certificate-enrollment/network APIs are introduced. It is not a vulnerability/CVE assessment.

`TlsTrustTest` exercises the real Messages client builder against an untrusted synthetic TLS peer, and verifies hostname rejection when a synthetic certificate is explicitly trusted only inside the test. Both TLS tests passed in the user-terminal Gradle run. No real accounts or LLM credentials are used.

## Incompatible lifecycle lint registry

The resolved Lifecycle 2.9.4 lint registry calls `KtLightModifierList.getKotlinOrigin`, unavailable in this lint 9.5.3 environment. Lint omits `UnsafeLifecycleWhenUsage` and `RepeatOnLifecycleWrongUsage`. The exception matches only that registry and removed method signature. Other incompatible lint registries remain visible.

This exception does **not** make those two checks run. Restoring them is a toolchain/dependency compatibility upgrade; it remains explicitly tracked. The application uses `repeat`-safe lifecycle-aware Compose collection and does not use deprecated `launchWhen*` APIs. Review the exception when upgrading Lifecycle or lint.

## Verification

Previous baseline: debug APK build successful, 17 JVM tests passed; zero lint errors / 45 warnings.

Verified cleanup result from `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug`:

- Build successful in 1m 4s; 31 tasks executed and 29 up-to-date.
- **19 JVM tests passed**, including both TLS regression tests; zero failures, errors or skips.
- **Zero lint warnings/errors**, with warnings treated as errors.
- **28 informational hints** remain: dependency/toolchain update notices. No dependency upgrades are implied.
- Documented exceptions for unused dependency trust-manager helpers and the incompatible Lifecycle checker remain in effect. The latter still omits its two checks.


Run from the repository root:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

This runs 19 JVM tests (17 existing + two TLS regression tests). Device tests remain separate. Inspect `android/app/build/reports/lint-results-debug.html` and `android/app/build/reports/tests/testDebugUnitTest/index.html` after completion. Run release lint/assembly before distribution; resource shrinking has changed.
