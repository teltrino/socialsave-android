#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

package=com.sahab.downloader
runner="$package.test/$package.DocumentationScreens"
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
main_apk=app/build/outputs/apk/debug/app-debug.apk

if [[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]]; then
  echo "Capture requires a disposable Android emulator." >&2
  exit 1
fi
if adb shell pm path "$package" | grep -q '^package:'; then
  echo "Capture requires a fresh emulator without Tellawy already installed." >&2
  exit 1
fi

adb shell wm size 1080x2400
adb shell wm density 240
adb shell wm size
adb shell wm density
adb shell settings put system font_scale 1.0
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb install -t "$main_apk"
adb install -t "$test_apk"

mkdir -p build/documentation-screens docs/screenshots
log=build/documentation-screens/instrumentation.log
if ! adb shell am instrument -w -r -e captureScreenshots 1 "$runner" | tee "$log" ||
   ! grep -Fq 'TELLAWY CAPTURE COMPLETE' "$log"; then
  for name in 01-download.png 02-queue.png 03-playlists.png 04-library.png 05-now-playing.png; do
    adb exec-out run-as "$package" cat "files/documentation-screens/$name" > "build/documentation-screens/$name" || true
  done
  adb logcat -d -s AndroidRuntime ActivityTaskManager MediaPlayer > build/documentation-screens/android.log
  exit 1
fi

for name in 01-download.png 02-queue.png 03-playlists.png 04-library.png 05-now-playing.png; do
  adb exec-out run-as "$package" cat "files/documentation-screens/$name" > "build/documentation-screens/$name"
  python3 - "build/documentation-screens/$name" <<'PY'
import pathlib
import struct
import sys

path = pathlib.Path(sys.argv[1])
data = path.read_bytes()
assert len(data) > 10000 and data.startswith(b"\x89PNG\r\n\x1a\n"), f"{path}: invalid PNG"
width, height = struct.unpack(">II", data[16:24])
assert 480 <= width <= 2160 and 800 <= height <= 3840 and width < height, f"{path}: {width}x{height}"
print(f"{path.name}: {width}x{height}")
PY
  cp "build/documentation-screens/$name" "docs/screenshots/$name"
done
