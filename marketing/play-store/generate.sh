#!/bin/sh
set -eu

# Usage: marketing/play-store/generate.sh
#
# Regenerates the Play listing's graphics in this directory: the five phone
# screenshots (phone/), the store icon (icon-512.png) and the feature graphic
# (feature-graphic.png). They render on the JVM with Paparazzi
# (app/src/playStoreGraphics/), so no device or emulator is needed, and the
# same sources render the same bytes.

root=$(CDPATH='' cd -- "$(dirname -- "$0")/../.." && pwd)
cd "$root"

# --rerun so an unchanged build still renders, and the model download is
# skipped: nothing here runs pose analysis.
./gradlew --stacktrace \
  -Pturnip.playStoreGraphics \
  -Pturnip.skipModelDownload=true \
  :app:testDebugUnitTest --tests 'com.hoiekim.turnip.app.PlayStoreGraphics' --rerun

ls -l marketing/play-store/*.png marketing/play-store/phone/*.png
