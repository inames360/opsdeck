# Contributing to OpsDeck

Thank you for helping improve OpsDeck! This repository hosts the standalone open-source Android application (`com.opsdeck.app`).

## Prerequisites & Local Setup

1. **JDK & Android SDK**: JDK 25 (matching `gradle/gradle-daemon-jvm.properties`) and Android SDK 35 (`platforms;android-35`, `build-tools;35.0.0`).
2. **Xray-core library (`app/libs/libv2ray.aar`)**:
   - OpsDeck does **not** redistribute `libv2ray.aar` in git.
   - To build and run the full Xray-core VPN + AdBlock tunnel, download `libv2ray.aar` from [`2dust/AndroidLibXrayLite`](https://github.com/2dust/AndroidLibXrayLite) and place it at `app/libs/libv2ray.aar` (gitignored).
   - Unit tests and non-VPN features still compile and run when `libv2ray.aar` is absent, with VPN/AdBlock tunnel execution degrading gracefully.

## Repository Rules

- **Zero personal or secret data**: never commit real IPv4 addresses, personal domains, OCIDs, SSH keys, passwords, JWTs, API tokens, keystores, or personal `opsdeck-config*.json` files anywhere in the repository.
- **Public flavor only**: the public flavor (`com.opsdeck.app`) is the open-source target. It bundles no seed or sample data, so a fresh install starts empty and offers config import. The local `private` flavor (`app/src/private/`) is gitignored and never built by CI.
- **Placeholder proxy credentials in tests**: use UUIDs like `00000000-0000-4000-8000-000000000001` or `11111111-2222-3333-4444-555555555555`, and REALITY keys/short IDs like `AAAA…` / `0123abcd`. `PublicReleaseScanTest` rejects real-looking proxy UUIDs.
- **Version governance**: on every version bump keep `app/build.gradle.kts`, `README.md`, `ARCHITECTURE.md`, `CHANGELOG.md`, `PROJECT_CONTEXT.json` and `docs/config-format.md` in sync, plus the version check in `Pre93PublicReleaseCandidateAuditTest`.

## Build & Verification Commands

```bash
./gradlew :app:verifyQualityGate :core:common:testDebugUnitTest :core:ssh:testDebugUnitTest :core:vpn:testDebugUnitTest :app:compilePublicDebugAndroidTestKotlin :app:testPublicDebugUnitTest :app:lintPublicDebug --no-daemon
./gradlew :app:assemblePublicDebug --no-daemon
./gradlew :app:ciEmulatorPublicDebugAndroidTest --no-daemon   # optional, needs KVM: app and Xray tunnel on an emulator
```

## Code Quality Gate (`:app:verifyQualityGate`)

Every pull request must pass `:app:verifyQualityGate` with **0 violations** across `app/src/main/` and the `core/common`, `core/ssh` and `core/vpn` main sources:

- **Zero `!!` operators**: Use safe calls (`?.`), `?:`, `requireNotNull`, or explicit error handling.
- **Zero `GlobalScope` or `runBlocking` in `main/`**: Use structured concurrency (`viewModelScope`, `lifecycleScope`, `SupervisorJob`, or `suspend` functions).
- **Max 900 lines per main Kotlin file**: Keep files focused and modular.
- **Android Lint**: `:app:lintPublicDebug` runs with `abortOnError = true`.

## Privacy & Secret Hygiene

CI enforces `PublicReleaseScanTest` and `gitleaks` on every push and pull request:

- Never commit real IPv4 addresses, personal hostnames/domains, OCIDs, SSH private keys, JWTs, API tokens (`cfut_`, `tskey-`, `ghp_`, `AKIA`, `sk-`), keystores, or personal `opsdeck-config*.json` exports.
- Use RFC 5737 documentation IPs (`192.0.2.x`, `198.51.100.x`, `203.0.113.x`), RFC 6598 CGNAT (`100.64.x.x`), and RFC 2606 domains (`example.net`, `example.org`) in tests and sample configs.

## Pull Request Checklist

- [ ] `:app:verifyQualityGate` passes (0 violations, every main `.kt` file <= 900 LOC)
- [ ] `:core:common:testDebugUnitTest`, `:core:ssh:testDebugUnitTest` and `:core:vpn:testDebugUnitTest` pass
- [ ] `:app:compilePublicDebugAndroidTestKotlin` and `:app:testPublicDebugUnitTest` pass (including `PublicReleaseScanTest`)
- [ ] `:app:lintPublicDebug` passes with 0 errors
- [ ] Documentation and tests are updated for any behavior or schema changes
