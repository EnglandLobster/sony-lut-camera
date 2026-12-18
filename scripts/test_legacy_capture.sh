#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
java_home="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
mkdir -p out/legacy-capture-tests
"$java_home/bin/javac" --release 7 -Xlint:-options -encoding UTF-8 -d out/legacy-capture-tests \
    android/ui/I18n.java \
    android/capture/CaptureSurfaceGate.java android/capture/CaptureStoreEvents.java \
    android/capture/CaptureGeometry.java android/capture/PhotoFormat.java android/capture/FilterStorePolicy.java android/capture/CaptureJpegQuality.java android/capture/PhotoFiles.java android/capture/ArwFile.java android/capture/PhotoIndex.java \
    android-tests/CaptureSurfaceGateTest.java android-tests/CaptureStoreEventsTest.java android-tests/PhotoIndexTest.java
for suite in CaptureSurfaceGateTest CaptureStoreEventsTest PhotoIndexTest; do
    "$java_home/bin/java" -cp out/legacy-capture-tests "io.github.englandlobster.lutcamera.$suite"
done

bash scripts/test_capture_pipeline.sh
