#!/usr/bin/env bash
# Fails if a PUBLIC APK contains anything from the private flavor.
# Usage: scripts/check-apk.sh <apk> [<apk> ...]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
status=0
tmp=""
trap '[ -n "${tmp:-}" ] && rm -rf "$tmp"' EXIT
for apk in "$@"; do
  echo "Checking $apk"
  tmp="$(mktemp -d)"
  unzip -q -o "$apk" -d "$tmp"
  # 1) No private-only files
  if find "$tmp" \( -name 'original-hardcoded-snapshot.json' -o -name 'denylist.txt' -o -name 'oci_defaults.json' \
       -o -path '*legacy-files*' -o -name '*.pem' -o -name '*.key' -o -name '*.jks' -o -name '*.keystore' \) | grep -q .; then
    echo "::error::$apk contains a private-flavor file"; status=1
  fi
  # 2) Public builds bundle NO seed: a fresh install starts empty
  if [ -f "$tmp/assets/seed-config.json" ]; then
    echo "::error::$apk bundles assets/seed-config.json (public builds must ship no data)"; status=1
  fi
  # 3) No plaintext private key material, JWTs, or provider tokens anywhere (assets, resources, dex)
  if grep -rlaE -- '-----BEGIN [A-Z ]*PRIVATE KEY-----.{0,8}[A-Za-z0-9+/=]{40}|cfut_[A-Za-z0-9]{30}|tskey-(api|auth|client)-[A-Za-z0-9]{8,}-[A-Za-z0-9]{16}|eyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}|(ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}|(AKIA|ASIA)[0-9A-Z]{16}|sk-(ant-|proj-)?[A-Za-z0-9_-]{24,}' "$tmp" >/dev/null 2>&1; then
    echo "::error::$apk contains key material, JWT, or a provider token"; status=1
  fi
  # 4) Deny-listed personal values (CI secret, one per line) — values are never printed
  if [ -n "${OPSDECK_DENYLIST:-}" ]; then
    while IFS= read -r token; do
      token="${token%%$'\r'}"
      [ ${#token} -ge 4 ] || continue
      case "$token" in \#*) continue ;; esac
      if grep -rqaF -- "$token" "$tmp"; then
        echo "::error::$apk contains a deny-listed personal value"; status=1
      fi
    done <<< "$OPSDECK_DENYLIST"
  fi
  rm -rf "$tmp"
done
[ $status -eq 0 ] && echo "APK check passed"
exit $status
