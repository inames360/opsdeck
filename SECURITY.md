# Security Policy

## Supported versions

| Version | Supported |
|---|---|
| 1.0.x | Yes |
| 1.0.0-rc.x, 1.0.0-pre.x | No (upgrade to the latest release) |
| < 1.0 (v26.x date builds) | No |

## Reporting a vulnerability

Please **do not open a public issue** for security problems. Use GitHub's private vulnerability reporting
(*Security › Report a vulnerability*) on this repository. Include the app version, the steps to reproduce, and the
impact. You will get an acknowledgement within 7 days.

## What the app stores and how

- Credentials (SSH keys/passwords, Cloudflare/Tailscale tokens, OCI/GCP keys, VPN URIs, PIN hash) are stored only on the
  device, encrypted with an Android Keystore AES-GCM key (`KeystoreEncryptedPrefs`). If the Keystore is unavailable the
  app refuses to save new secrets (fail-closed) and shows a warning instead of writing them in plaintext.
- **No credential or infrastructure data is compiled into the public build.** A fresh install starts empty; everything
  comes from your own config import or what you add in the app.
- Config exports are secret-free by default. **Include encrypted secrets** encrypts them with PBKDF2-HMAC-SHA256
  (600,000 iterations, password of at least 10 characters) + AES-256-GCM, bound to the file's canonical SHA-256 checksum as GCM associated data. Keep exported files private anyway.
- The app PIN is stored as a salted PBKDF2-HMAC-SHA256 hash (120,000 iterations) with exponential lockout after failed attempts.
- SSH host keys are pinned on first use (TOFU); changed keys are blocked, also when a known server gets a new address. Strict mode refuses unknown hosts.
- `android:allowBackup="false"` and data-extraction rules exclude everything: Android cloud backup and device transfer
  never copy the app's data.
- App logs (logcat, the in-app error log and diagnostic exports) go through `LogRedactor`: private keys, proxy URI
  credentials, tokens, OCIDs, auth headers and password fields are removed, IPv4 addresses are cut to their first
  octet (`198.x.x.x`), and fully qualified host names are replaced by a short hash tag plus the top-level domain
  (`h1a2b.io`). Documentation domains such as `example.net` stay readable.
- `TlsCertificateInspector` (certificate expiry checks) is the only code that accepts any certificate during the TLS
  handshake, so it can read expired or self-signed certificates. It reads no response body and validates every chain
  against the platform trust store and hostname verifier before reporting it as trusted. All other HTTPS uses the
  platform defaults; cleartext HTTP is allowed only to `localhost` / `127.0.0.1`.

## Third-party services the app contacts

Besides the servers and cloud APIs you configure (your SSH hosts, Cloudflare, Tailscale, OCI, GCP), OpsDeck contacts:

- `cp.cloudflare.com` / `connectivitycheck.gstatic.com` (`generate_204`): VPN latency and failover probes.
- `speed.cloudflare.com`: the Cloudflare edge tester and speed tests you start.
- `ipwho.is`: city and ISP label for a fleet benchmark you start.
- AdBlock filter-list URLs (EasyList, OISD, StevenBlack and others) when the lists refresh, and the AdBlock DNS
  resolvers (`76.76.2.2`, `76.76.10.2`) while AdBlock DNS is on.

There is no analytics, crash reporting or telemetry service.

## For contributors

- Never commit keys, keystores, `opsdeck-config-*.json` exports, real IPs, or personal tokens.
  `.gitignore`, `PublicReleaseScanTest`, and `gitleaks` enforce this on every push and pull request. Use placeholder
  proxy credentials in tests (`00000000-0000-4000-8000-…` UUIDs); the scan rejects real-looking ones.
- Release signing keys live only in GitHub Actions secrets (`RELEASE_KEYSTORE_*`).
