#!/bin/sh
# Regenerate the README screenshots (assets/screenshots/) by
# rendering the app's real surfaces on the JVM with the built-in
# sample photo — the same scenes the in-app "Capture all sections"
# tour saves to Downloads on a phone. Needs JDK 17 + Android SDK,
# like any other build here. No emulator or device.
set -eu
cd "$(dirname "$0")/.."
OUT="$PWD/assets/screenshots"
mkdir -p "$OUT"
./gradlew :app:testDebugUnitTest \
  --tests "*ScreenshotTest" \
  -PphotocraftScreenshots=true \
  -PphotocraftScreenshotDir="$OUT"
ls -lh "$OUT"
