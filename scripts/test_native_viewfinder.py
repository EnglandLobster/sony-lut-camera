#!/usr/bin/env python3
"""Verify the product wiring that requires Sony's CameraEx at runtime."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]


class NativeViewfinderTest(unittest.TestCase):
    def test_viewfinder_starts_direct_shutter_before_it_reports_ready(self):
        activity = (ROOT / "android/capture/PreJpegProbeActivity.java").read_text()
        preview = activity.split("private void onPreviewStarted()", 1)[1].split("private void configureSequence()", 1)[0]
        self.assertIn("configureSequence();", preview)
        setup = activity.split("private void configureSequence()", 1)[1].split("private void registerCameraListeners()", 1)[0]
        start = setup.index("startDirectShutter();")
        unlock = setup.index('getMethod("setReleaseLock",boolean.class).invoke(sequence,false);', start)
        self.assertGreater(setup.index('event("ready"', unlock), start)
        keys = activity.split("boolean dispatchKeyEvent(", 1)[1]
        self.assertNotIn("camera.stopPreview()", keys)
        self.assertNotIn("camera.startPreview()", keys)

    def test_library_and_apk_have_no_live_color_path(self):
        library = (ROOT / "android/app/LibraryActivity.java").read_text()
        self.assertIn("previews.render(entry)", library)
        self.assertIn("launchCapture(entry);", library)
        self.assertFalse("取景方式" in library, "LibraryActivity still exposes a viewfinder color option")
        for path in (ROOT / "android").rglob("*.java"):
            source = path.read_text()
            for removed in ("PreviewFitting", "AutoPreviewGate", "setExtendedGammaTable", "PREVIEW.PRV", "VIEWA.CFG"):
                self.assertFalse(removed in source, f"{path.name} still references {removed}")
        self.assertNotIn("preview_fit.cpp", (ROOT / "native/CMakeLists.txt").read_text())
        self.assertNotIn("Native_fitPreview", (ROOT / "native/jni.cpp").read_text())


if __name__ == "__main__":
    unittest.main()
