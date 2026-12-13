package io.github.englandlobster.lutcamera;

/**
 * Bounded wait for Sony's DirectShutter stop acknowledgement without needing
 * the owner's looper to run.
 *
 * <p>Sony CameraEx binds its EventHandler to the looper that called
 * {@code CameraEx.open} ({@code Looper.myLooper()} in the constructor), and
 * {@code postEventFromNative} only enqueues the acknowledgement there as
 * message {@code what=16} (the same id {@code stopDirectShutter} passes to
 * {@code native_setCallback}). Checked in {@code sony.cameraex.odex} of all 17
 * extracted firmware images (2026-12-12). Waiting for the callback to run on the
 * UI looper while that looper is blocked always times out (beta.3, Kuma); this
 * instead watches the queue, so a blocked onPause still sees the
 * acknowledgement as soon as Sony posts it, as Sony's own ExecutorCreator.halt
 * waits in onPause until the camera is released.
 */
final class ShutterAckWait {
    /** CameraEx.EventHandler message id of DirectShutterStoppedCallback. */
    static final int SONY_ACK_WHAT = 16;
    /** Same bound the asynchronous handback uses. */
    static final long BUDGET_MS = 1000;
    static final long STEP_MS = 4;

    enum Outcome { ACKNOWLEDGED, TIMED_OUT, UNAVAILABLE }

    interface Probe {
        /** True once Sony queued (or already delivered) the acknowledgement.
         * Throws when this firmware's queue cannot be inspected. */
        boolean acknowledged() throws Exception;
    }

    interface Clock {
        long now();
        void sleep(long ms);
    }

    private ShutterAckWait() {}

    static Outcome await(Probe probe, Clock clock, long startedAt, long budgetMs) {
        if (probe == null) return Outcome.UNAVAILABLE;
        long deadline = startedAt + budgetMs;
        while (true) {
            try {
                if (probe.acknowledged()) return Outcome.ACKNOWLEDGED;
            } catch (Exception unavailable) {
                return Outcome.UNAVAILABLE;
            }
            long now = clock.now();
            if (now >= deadline) return Outcome.TIMED_OUT;
            clock.sleep(Math.min(STEP_MS, deadline - now));
        }
    }

    /**
     * Ends an outstanding handback now. ACKNOWLEDGED completes the stop through
     * DirectShutter (which then releases the camera); anything else runs the
     * timeout path, which releases the camera with the release lock kept.
     * UNAVAILABLE during onPause is left asynchronous for onStop to settle.
     */
    static boolean settle(Outcome outcome, DirectShutter shutter, Runnable timeout, boolean last) {
        if (outcome == Outcome.ACKNOWLEDGED && shutter.acknowledge()) return true;
        if (outcome == Outcome.UNAVAILABLE && !last) return false;
        timeout.run();
        return true;
    }
}
