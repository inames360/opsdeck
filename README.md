# OpsDeck (`com.opsdeck.app`)

**Version:** `1.1.0-rc.16` (`versionCode 10100116`, **release candidate**) · **License:** GPL-3.0 ([LICENSE](LICENSE), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)) · **Platform:** Android (`minSdk 24`, `compileSdk 35`, `targetSdk 35`) · **UI:** Jetpack Compose (Material 3) · **Architecture:** [ARCHITECTURE.md](ARCHITECTURE.md) · **Contributing:** [CONTRIBUTING.md](CONTRIBUTING.md)

OpsDeck is an open-source native Android app for people who run their own servers: an SSH/SFTP terminal, fleet monitoring and alerts, cloud re-IP and DNS tools, Tailscale API/ACL tools, AI-gateway health checks, and a built-in Xray-core (`libv2ray.aar`) VPN client. **Nothing about any infrastructure is compiled in and the public build ships no sample data**: nodes, keys, VPN profiles, cloud accounts and rules all come from your own portable `opsdeck-config` JSON file or are added in the app.

> **Release candidate.** `1.1.0-rc.16` is a candidate for 1.1.0. The latest final release is `1.0.0`. Export your configuration before upgrading.

## Quick Start

### 1. Add `libv2ray.aar` (optional, for the Xray VPN + AdBlock)

OpsDeck does not redistribute `libv2ray.aar` in git. To enable the built-in Xray-core VPN and AdBlock tunnel:

1. Download `libv2ray.aar` from [`2dust/AndroidLibXrayLite`](https://github.com/2dust/AndroidLibXrayLite) (or run `./scripts/fetch-libv2ray.sh`).
2. Place it at `app/libs/libv2ray.aar` (gitignored).

Without `libv2ray.aar`, everything except the VPN keeps working and the VPN/AdBlock UI degrades gracefully.

### 2. Build & Test (`publicDebug` / `publicRelease`)

```bash
# Unit tests (including PublicReleaseScanTest), quality gate, and debug APK
./gradlew :app:testPublicDebugUnitTest :app:verifyQualityGate :app:assemblePublicDebug --no-daemon

# Full verification (core:common + app unit tests, androidTest compile, lint, quality gate)
./gradlew :app:verifyQualityGate :core:common:testDebugUnitTest :core:ssh:testDebugUnitTest :core:vpn:testDebugUnitTest :app:compilePublicDebugAndroidTestKotlin :app:testPublicDebugUnitTest :app:lintPublicDebug --no-daemon

# R8 release APK
./gradlew :app:assemblePublicRelease --no-daemon
```

### 3. First Launch: Import or Add Your Servers

A fresh install starts empty (no nodes, VPN profiles or bookmarks). Either:

1. Open **Settings › Backup › Config Export & Import › Import** (or tap **Import Config** on the Dashboard banner), pick an `opsdeck-config` `.json` file (schema `v1` or `v2`, partial, encrypted or plaintext), review the per-section dry-run diff (**Merge**, **Replace** or **Skip**) and tap **Apply** (atomic, rolled back on failure); or
2. Add nodes one by one in **Nodes › Add**, and VPN profiles by pasting share links in the VPN screen.

## Key Features

### 1. SSH, SFTP & Terminal (`SshEngine`, `SftpExplorerSheet`, `TerminalEmulator`)
- **Session pooling & anti-lockout**: multiplexed JSch sessions with `MaxAuthTries = 1`, connection budgets, TOFU host-key pinning (`TofuHostKeyRepository`) and optional strict verification.
- **Terminal & SFTP**: dirty-row terminal rendering with frame coalescing, per-host startup commands, SFTP browsing, capped in-app text editing, upload/download/share, `mkdir`, rename and delete.
- **Tools tab (`Maintain · Speed · Terminal`)**: capability-filtered SSH diagnostics (Docker, Xray, Tailscale, firewall, certbot, Ollama/LiteLLM), upload/download benchmarks, `Ping all`, `Traceroute all`.

### 2. Fleet Monitoring & Cloud Tools
- **Delta telemetry & incident triage**: single-pass `/proc/stat` and `/proc/net/dev` probes, SQLite metrics history (`MetricsHistoryDatabase`), generic CPU/memory/disk/temperature thresholds, TLS expiry checks and WorkManager background sync.
- **AI gateway monitoring**: health and model checks for LiteLLM and Ollama backends you configure (no default hosts or models).
- **Cloud re-IP & DNS**: OCI (HTTP Signature v1) and GCP (service-account JWT) public-IP rotation with Cloudflare DNS updates and VPN profile URI rewrite; Tailscale API/ACL editing with `If-Match` ETag protection.

### 3. Built-In Xray-core VPN & AdBlock (`OpsDeckVpnService`, `XrayConfigBuilder`)
- **Protocols**: `vless://` (REALITY, XHTTP/TLS), `vmess://`, `trojan://`, `ss://`, with a structured editor and two-way URI sync.
- **Testers**: Cloudflare edge TLS probe and a REALITY SNI tester for candidate domains you enter.
- **Resilience & AdBlock**: `VpnHealthPolicy`, failover rules (country preference from the profile's explicit country code or flag emoji), per-app routing, Quick Settings tile, home-screen widget, and AdBlock (`dns.hosts` sinkholing + public filter lists).

## Configuration Format

All configuration lives in the versioned **`opsdeck-config`** JSON format — see [docs/config-format.md](docs/config-format.md) and [docs/schema/opsdeck-config.schema.json](docs/schema/opsdeck-config.schema.json).

- **Plain export** (default) contains zero passwords, keys, tokens or proxy URIs.
- **Encrypted export** (`secrets.encoding = "aes-256-gcm"`) derives an AES-256-GCM key via PBKDF2-HMAC-SHA256 (`100,000` iterations) bound to the canonical `sections` SHA-256 checksum as GCM associated data.

## CI & Releases

- **CI (`.github/workflows/android-ci.yml`)**: `gitleaks` secret scanning, `:core:common` + `public` flavor unit tests (including `PublicReleaseScanTest`), `:app:verifyQualityGate`, `:app:lintPublicDebug`, debug + R8 release builds, `scripts/check-apk.sh` APK verification, device tests and a start of the R8 release APK on an emulator (`scripts/start-apk.sh`). It runs on every PR, by hand on any branch, and as the first part of a release, using GitHub-hosted `ubuntu-latest` runners.
- **Releases (`.github/workflows/release.yml`)**: on pushes to `main` / `master`. It publishes only after all CI checks passed and the very APK to be published opened twice on an emulator. Started by hand on another branch, it is a rehearsal that publishes nothing. A final version such as `1.0.0` is published once under its own tag `v1.0.0` and never changed afterwards; a version with a suffix such as `1.1.0-rc.11` force-updates the rolling `OpsDeck-pre` pre-release. Both hold the public release APK (signed when `RELEASE_KEYSTORE_*` secrets exist, unsigned otherwise), a clean source archive (without `app/libs/libv2ray.aar`), `THIRD_PARTY_NOTICES.md`, `SHA256SUMS.txt` and changelog notes. The workflow never builds or uploads a private-flavor APK.

## Version Governance

Semantic versions from `1.0.0` on (`app/build.gradle.kts` `versionName` is the single source of truth; `AppVersion.BUILD_VERSION` reads it). Every version bump synchronizes `app/build.gradle.kts`, `README.md`, `ARCHITECTURE.md`, `CHANGELOG.md`, `PROJECT_CONTEXT.json`, and `docs/config-format.md`.

See [SECURITY.md](SECURITY.md) for reporting vulnerabilities.
