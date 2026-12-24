#!/usr/bin/env bash
set -euo pipefail

URL="https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.12.22/libv2ray.aar"
SHA256="6dd2e2a0d7a07713790b96109020667594db920153c5a0e924a7dbfa166330e0"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
TARGET="${REPO_ROOT}/app/libs/libv2ray.aar"
TMP_TARGET="${TARGET}.tmp"

mkdir -p "$(dirname "${TARGET}")"

if [ -f "${TARGET}" ]; then
  ACTUAL_SHA256="$(sha256sum "${TARGET}" | awk '{print $1}')"
  if [ "${ACTUAL_SHA256}" = "${SHA256}" ]; then
    echo "libv2ray.aar already present with matching SHA-256 (${SHA256})."
    exit 0
  fi
  echo "Existing libv2ray.aar SHA-256 mismatch (${ACTUAL_SHA256}); re-fetching..."
fi

rm -f "${TMP_TARGET}"
echo "Fetching pinned libv2ray.aar (v26.12.22)..."
curl -fsSL "${URL}" -o "${TMP_TARGET}"

DOWNLOADED_SHA256="$(sha256sum "${TMP_TARGET}" | awk '{print $1}')"
if [ "${DOWNLOADED_SHA256}" != "${SHA256}" ]; then
  echo "ERROR: SHA-256 mismatch for downloaded libv2ray.aar (expected ${SHA256}, got ${DOWNLOADED_SHA256})." >&2
  rm -f "${TMP_TARGET}"
  exit 1
fi

mv -f "${TMP_TARGET}" "${TARGET}"
echo "Verified and installed ${TARGET} (${SHA256})."
