#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
serial="${1:?Usage: test_legacy_emulator.sh EMULATOR_SERIAL}"
sdk="${ANDROID_SDK:-/opt/homebrew/share/android-commandlinetools}"
java_home="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
adb="${ADB:-$sdk/platform-tools/adb}"
if [[ "$("$adb" -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]]; then
    echo 'This runner only supports an Android emulator.' >&2; exit 1
fi
if [[ "$("$adb" -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')" != 10 ]]; then
    echo 'This runner requires API10.' >&2; exit 1
fi
# API10 AndroidRuntime overwrites -Xmx with this system property. Set it on
# the already-verified emulator only, and restore the old value on exit.
original_heap="$("$adb" -s "$serial" shell getprop dalvik.vm.heapsize | tr -d '\r')"
"$adb" -s "$serial" shell setprop dalvik.vm.heapsize 24m
trap '"$adb" -s "$serial" shell setprop dalvik.vm.heapsize "$original_heap"' EXIT
apk="$("$adb" -s "$serial" shell pm path io.github.englandlobster.lutcamera | tr -d '\r' | sed 's/^package://')"
if [[ ! "$apk" =~ ^/data/app/io\.github\.englandlobster\.lutcamera-[0-9]+\.apk$ ]]; then
    echo 'Install the matching app build and open the LUT library first.' >&2; exit 1
fi
mkdir -p out/legacy-smoke/classes out/legacy-smoke/dex
# Avoid stale classes from removed suites entering the runner DEX.
python3 - <<'PY_CLEAN'
from pathlib import Path
for path in Path('out/legacy-smoke/classes').rglob('*.class'):
    path.unlink()
PY_CLEAN
"$java_home/bin/javac" --release 7 -Xlint:-options \
    -cp "out/apk/classes:$sdk/platforms/android-36/android.jar" \
    -d out/legacy-smoke/classes android-tests/LegacyRuntimeSmoke.java android-tests/I18nTest.java android-tests/LanguageChoiceTest.java android-tests/SettingsCopyTest.java android-tests/CaptureOpenStepsTest.java android-tests/LiveViewReturnTest.java android-tests/AutoReviewEndTest.java android-tests/LightroomLookTest.java \
    android-tests/CaptureSurfaceGateTest.java android-tests/CaptureJpegQualityTest.java android-tests/CaptureStoreEventsTest.java android-tests/CapturePipelineTest.java android-tests/CapturePairCompletionTest.java android-tests/LegacyDcfPredictionTest.java android-tests/CaptureReceiptPipelineTest.java android-tests/CaptureMemoryMapTest.java android-tests/CaptureStoreRpcTest.java android-tests/IndexedStoreTest.java android-tests/PhotoIndexTest.java android-tests/CaptureStartupErrorTest.java android-tests/StorageFaultTest.java android-tests/LutScanNamesTest.java android-tests/DevelopingPreviewTest.java android-tests/JpegTailTest.java android-tests/ShutterConfirmationTest.java android-tests/ManualExposureTest.java android-tests/ViewfinderControlsTest.java android-tests/WhiteBalanceShiftTest.java android-tests/WhiteBalanceKelvinTest.java android-tests/ExposureOptionsTest.java android-tests/CaptureBaseLookTest.java android-tests/JpegPreviewTest.java android-tests/PhotoDeleteTargetTest.java android-tests/CaptureGeometryTest.java android-tests/LutScanIndexTest.java android-tests/LutLibraryTest.java android-tests/LutCategoryTest.java android-tests/LibraryHomeTest.java android-tests/UiMotionTest.java android-tests/PanelMotionTest.java android-tests/PhotoHudMotionTest.java android-tests/PhotoFormatTest.java android-tests/FilterStorePolicyTest.java android-tests/CapturePrescaleTest.java android-tests/ViewfinderGeometryTest.java android-tests/HistogramTest.java android-tests/HistogramGraphicsTest.java \
    android-tests/DiagnosticDispatchTest.java android-tests/DiagnosticBatchTest.java android-tests/ShutterAckWaitTest.java android-tests/ShutterKeyTraceTest.java android-tests/FocusTargetTest.java android-tests/FocusMagnifierTest.java android-tests/FocusModeTest.java android-tests/FocusMagnifierCameraTest.java android-tests/fixtures/com/sony/scalar/sysutil/ScalarInput.java android-tests/fixtures/com/sony/scalar/sysutil/ScalarProperties.java android-tests/fixtures/com/sony/scalar/hardware/CameraEx.java android-tests/FocusFeedbackTest.java android-tests/NativeSettingsTest.java android-tests/ZoomControlTest.java android-tests/ZoomGaugeTest.java android-tests/ReviewZoomTest.java android-tests/ReviewZoomMemoryTest.java
find out/legacy-smoke/classes -name '*.class' > out/legacy-smoke/classes.txt
"$java_home/bin/jar" cf out/legacy-smoke/app-classes.jar -C out/apk/classes .
"$java_home/bin/java" -cp "$sdk/build-tools/36.0.0/lib/d8.jar" com.android.tools.r8.D8 \
    --min-api 10 --lib "$sdk/platforms/android-36/android.jar" \
    --classpath out/legacy-smoke/app-classes.jar --output out/legacy-smoke/dex \
    @out/legacy-smoke/classes.txt
python3 - <<'PY'
import zipfile
with zipfile.ZipFile('out/legacy-smoke/runner.jar', 'w') as archive:
    archive.write('out/legacy-smoke/dex/classes.dex', 'classes.dex')
PY
"$adb" -s "$serial" push out/legacy-smoke/runner.jar /data/local/tmp/legacy-smoke.jar
"$adb" -s "$serial" push android-assets/PREVIEW.JPG /data/local/tmp/lut-reference.jpg
# Runtime selector tests use only synthetic files / pinned public app tables.
mkdir -p out/legacy-smoke/maps
python3 scripts/stage_capture_maps.py out/legacy-smoke/maps
"$adb" -s "$serial" push out/legacy-smoke/maps /data/local/tmp/lut-map-fixtures
# One guest shell avoids repeatedly forking the legacy adbd for every suite.
# Keep output on the guest as well, so a lost host channel is distinguishable.
python3 - "$apk" <<'PY_RUNNER'
from pathlib import Path
import sys
apk=sys.argv[1]
lines=['#!/system/bin/sh','set -e','export CLASSPATH=/data/local/tmp/legacy-smoke.jar:'+apk,
       'app_process -Xmx24m -Djava.library.path=/data/data/io.github.englandlobster.lutcamera/lib /system/bin io.github.englandlobster.lutcamera.LegacyRuntimeSmoke /mnt/sdcard/SONYLUT/LIBRARY /data/local/tmp/lut-reference.jpg']
for suite in ['I18nTest','LanguageChoiceTest','CaptureOpenStepsTest','LiveViewReturnTest','AutoReviewEndTest','LightroomLookTest','DiagnosticDispatchTest','DiagnosticBatchTest','CaptureSurfaceGateTest','CaptureJpegQualityTest','CaptureStoreEventsTest','CapturePipelineTest','CapturePairCompletionTest','LegacyDcfPredictionTest','CaptureReceiptPipelineTest','CaptureStoreRpcTest','IndexedStoreTest','PhotoIndexTest','CaptureStartupErrorTest','StorageFaultTest','DevelopingPreviewTest','JpegTailTest','ShutterConfirmationTest','ManualExposureTest','ViewfinderControlsTest','WhiteBalanceShiftTest','WhiteBalanceKelvinTest','ExposureOptionsTest','CaptureBaseLookTest','JpegPreviewTest','PhotoDeleteTargetTest','CaptureGeometryTest','PhotoFormatTest','FilterStorePolicyTest','CapturePrescaleTest','ViewfinderGeometryTest','LutScanIndexTest','LutCategoryTest','LibraryHomeTest','UiMotionTest','PanelMotionTest','HistogramTest','HistogramGraphicsTest','ShutterAckWaitTest','ShutterKeyTraceTest','FocusTargetTest','FocusMagnifierTest','FocusModeTest','FocusMagnifierCameraTest','FocusFeedbackTest','NativeSettingsTest','ZoomControlTest','ZoomGaugeTest','ReviewZoomTest']:
    lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.'+suite+' /data/local/tmp')
# FAVS.DAT / RECENT.DAT replacement on the emulator's vfat card, as on the camera SD card.
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.LutCategoryTest /mnt/sdcard')
# SETTINGS.INI written, replaced and interrupted, on the RAM disk and on vfat.
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.SettingsCopyTest /data/local/tmp')
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.SettingsCopyTest /mnt/sdcard')
# Lightroom sidecars written and replaced on vfat.
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.LightroomLookTest /mnt/sdcard')
# Card formatted / replaced under a live library: refused writes, no empty LIBRARY, on vfat.
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.LutLibraryTest /data/local/tmp')
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.LutLibraryTest /mnt/sdcard')
for action in ['--write-fence','--read-fence']:
    lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.CaptureStoreRpcTest '+action+' /data/local/tmp/lut-store-fence-test')
lines.append('app_process -Xmx24m -Djava.io.tmpdir=/data/local/tmp /system/bin io.github.englandlobster.lutcamera.CaptureMemoryMapTest /data/local/tmp/lut-map-fixtures')
# The real PhotoHud drawn frame by frame: capture overlay motion, 0 allocations, settled = motion off.
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.PhotoHudMotionTest /data/local/tmp/hud-motion')
# Playback zoom of portrait photos on the 24 MiB heap: 400 %, pan, page turns, no OOM or leak.
lines.append('app_process -Xmx24m /system/bin io.github.englandlobster.lutcamera.ReviewZoomMemoryTest /data/local/tmp')
lines.append('echo PASS_ALL_API10_SUITES')
Path('out/legacy-smoke/run.sh').write_text('\n'.join(lines)+'\n')
PY_RUNNER
"$adb" -s "$serial" push out/legacy-smoke/run.sh /data/local/tmp/legacy-smoke.sh
"$adb" -s "$serial" shell "sh /data/local/tmp/legacy-smoke.sh > /data/local/tmp/legacy-smoke-result.txt 2>&1; cat /data/local/tmp/legacy-smoke-result.txt" | tee out/legacy-smoke/result.txt
grep -q '^PASS_I18N' out/legacy-smoke/result.txt
grep -q '^PASS_DIAGNOSTIC_DISPATCH' out/legacy-smoke/result.txt
grep -q '^PASS_FOCUS_TARGET_GRAPHICS' out/legacy-smoke/result.txt
grep -q '^PASS_ALL_API10_SUITES' out/legacy-smoke/result.txt
