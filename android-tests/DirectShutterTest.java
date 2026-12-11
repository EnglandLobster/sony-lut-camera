package io.github.englandlobster.lutcamera;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public final class DirectShutterTest {
    private static final String BOOT = "a0000000-0000-0000-0000-000000000000";

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static final class Camera implements DirectShutter.Stop {
        Runnable callback;
        int requests;
        public void request(Runnable acknowledge) {
            requests++;
            callback = acknowledge;
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("shutter-ownership-").toFile();
        try {
            final CaptureRecoveryFence capture = new CaptureRecoveryFence(dir, BOOT, "capture");
            CaptureRecoveryFence library = new CaptureRecoveryFence(dir, BOOT, "reentry");
            final DirectShutter shutter = new DirectShutter();
            final Camera camera = new Camera();
            final StringBuilder order = new StringBuilder();
            shutter.stop(camera, new Runnable() { public void run() { order.append("idle "); } });
            check(camera.requests == 0 && "idle ".contentEquals(order), "already stopped completes without a Sony call");

            capture.acquire();
            shutter.started();
            shutter.stop(camera, new Runnable() { public void run() { order.append("gallery "); } });
            shutter.stop(camera, new Runnable() { public void run() {
                check(!shutter.running(), "unlock runs only after stop acknowledgement");
                order.append("unlock ");
                order.append("CameraEx.release ");
                try {
                    capture.released();
                } catch (IOException error) {
                    throw new AssertionError(error);
                }
                order.append("finish ");
            } });
            check(camera.requests == 1 && shutter.running() && "idle ".contentEquals(order), "share the outstanding stop");
            check(library.blocked(), "library cannot immediately reenter before release");
            try { library.acquire(); throw new AssertionError("second camera owner"); }
            catch(IOException expected) { /* current camera still owns the fence */ }

            Runnable first = camera.callback;
            first.run();
            check(!library.blocked() && "idle gallery unlock CameraEx.release finish ".contentEquals(order), "acknowledge, release, then return");
            library.acquire();
            library.released();

            shutter.started();
            shutter.stop(camera, new Runnable() { public void run() { order.append("second "); } });
            first.run();
            check(shutter.running(), "duplicate callback cannot acknowledge a later request");
            camera.callback.run();
            check(!shutter.running() && camera.requests == 2, "next request acknowledges independently");
        } finally {
            for (File file : dir.listFiles()) Files.delete(file.toPath());
            Files.delete(dir.toPath());
        }
        System.out.println("PASS direct shutter: idle, shared active stop, stale callback, release before immediate reentry");
    }
}
