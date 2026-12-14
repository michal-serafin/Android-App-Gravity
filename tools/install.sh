#!/usr/bin/env sh
# Gravity Launcher – one-step install from macOS/Linux over USB debugging.
# Usage: sh tools/install.sh [path/to/app.apk] [--no-setup] [--gestures]
# Sets Gravity as the default home. On Xiaomi/POCO/Redmi (or with --gestures) also turns on the optional gestures.
set -e
PKG=pl.gravity.launcher
SVC="$PKG/$PKG.GestureService"
APK=""
SETUP=1
GEST=0
for a in "$@"; do
  case "$a" in
    --no-setup) SETUP=0 ;;
    --gestures) GEST=1 ;;
    *) APK="$a" ;;
  esac
done
command -v adb >/dev/null 2>&1 || { echo 'adb not found. Install Android SDK Platform-Tools.'; exit 1; }
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -z "$APK" ]; then
  # najnowszy zbudowany plik: GravityLauncher-<wersja>-release.apk, potem -debug.apk
  for d in "$ROOT/app/build/outputs/apk/release" "$ROOT/app/build/outputs/apk/debug"; do
    c=$(ls -t "$d"/*.apk 2>/dev/null | head -n 1)
    [ -n "$c" ] && [ -f "$c" ] && APK="$c" && break
  done
fi
[ -f "$APK" ] || { echo 'APK not found. Pass a path or build first: ./gradlew assembleDebug'; exit 1; }
adb devices | grep -q "	device$" || { echo 'No phone connected (enable USB debugging and accept the prompt).'; exit 1; }

echo "Installing $APK ..."
adb install -r "$APK"
[ "$SETUP" = 1 ] || { echo Done.; exit 0; }

SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
MAKER=$(adb shell getprop ro.product.manufacturer; adb shell getprop ro.product.brand)
if [ "$GEST" = 1 ] || echo "$MAKER" | grep -qiE 'xiaomi|redmi|poco'; then
  echo 'Turning on Gravity gestures (this phone forces 3 buttons with other launchers)...'
  adb shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS || true
  adb shell appops set $PKG GET_USAGE_STATS allow || true
  CUR=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
  case "$CUR" in
    *"$SVC"*) ;;
    null|"") adb shell settings put secure enabled_accessibility_services "$SVC" ;;
    *) adb shell settings put secure enabled_accessibility_services "$CUR:$SVC" ;;
  esac
  adb shell settings put secure accessibility_enabled 1
fi
[ "$SDK" -ge 29 ] && adb shell cmd role add-role-holder android.app.role.HOME $PKG 0 || true
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null
echo 'Done. Xiaomi/POCO: also allow Autostart for Gravity in app info.'
