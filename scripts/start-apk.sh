#!/usr/bin/env bash
# Installs a release APK on an emulator and opens it. Only the release build is minified, and what R8 removes by
# mistake shows up nowhere else.
# Usage: scripts/start-apk.sh <apk>   (needs ANDROID_HOME, KVM and the Android command line tools)
set -euo pipefail
APK="$1"
PKG="com.opsdeck.app"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
IMAGE="system-images;android-35;aosp_atd;x86_64"
WORK="$(mktemp -d)"
export ANDROID_AVD_HOME="$WORK/avd"
mkdir -p "$ANDROID_AVD_HOME"
ADB="$SDK/platform-tools/adb"
BUILD_TOOLS="$SDK/build-tools/35.0.0"
emulator_pid=""

fail() {
  echo "::error::$1"
  "$ADB" logcat -d 2>/dev/null | grep -E "AndroidRuntime|FATAL|$PKG" | tail -80 || true
  exit 1
}
cleanup() {
  "$ADB" emu kill >/dev/null 2>&1 || true
  [ -n "$emulator_pid" ] && kill "$emulator_pid" 2>/dev/null || true
  rm -rf "$WORK"
}
trap cleanup EXIT

# Without the release key the APK is unsigned, and Android installs none like that. The key made here is thrown away
if ! "$BUILD_TOOLS/apksigner" verify "$APK" >/dev/null 2>&1; then
  keytool -genkeypair -keystore "$WORK/test.jks" -storepass throwaway -alias t -keyalg RSA -keysize 2048 -validity 2 -dname "CN=test" >/dev/null 2>&1
  "$BUILD_TOOLS/apksigner" sign --ks "$WORK/test.jks" --ks-pass pass:throwaway --out "$WORK/signed.apk" "$APK"
  APK="$WORK/signed.apk"
fi

(yes || true) | sdkmanager "platform-tools" "emulator" "$IMAGE" >/dev/null
echo no | avdmanager create avd --force -n start -k "$IMAGE" >/dev/null
"$SDK/emulator/emulator" -avd start -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 3072 >"$WORK/emulator.log" 2>&1 &
emulator_pid=$!
booted=""
for _ in $(seq 1 120); do
  kill -0 "$emulator_pid" 2>/dev/null || { tail -40 "$WORK/emulator.log"; fail "The emulator stopped"; }
  [ "$(timeout 10 "$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && { booted=1; break; }
  sleep 3
done
[ -n "$booted" ] || { tail -40 "$WORK/emulator.log"; fail "The emulator did not start in time"; }

"$ADB" install "$APK" >/dev/null || fail "The APK cannot be installed"
"$ADB" shell input keyevent 82 || true

# The second start finds the data that the first one saved
for start in first second; do
  "$ADB" logcat -c || true
  "$ADB" shell am start -W -n "$PKG/$PKG.MainActivity" || fail "The $start start failed"
  shown=""
  for _ in $(seq 1 30); do
    sleep 2
    pid="$("$ADB" shell pidof "$PKG" | tr -d '\r' || true)"
    [ -n "$pid" ] || fail "The app closed during the $start start"
    "$ADB" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || continue
    if "$ADB" shell cat /sdcard/ui.xml | grep -qE "text=\"[^\"]+\"[^>]*package=\"$PKG\""; then shown=1; break; fi
  done
  [ -n "$shown" ] || fail "The app showed nothing during the $start start"
  # Work that begins a little later: WorkManager, the stored settings, the check of the core
  sleep 15
  [ "$("$ADB" shell pidof "$PKG" | tr -d '\r' || true)" = "$pid" ] || fail "The app closed shortly after the $start start"
  if "$ADB" logcat -d | grep -q "FATAL EXCEPTION"; then fail "The app crashed during the $start start"; fi
  echo "The $start start works"
  "$ADB" shell am force-stop "$PKG"
done
