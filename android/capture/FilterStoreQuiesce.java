package io.github.englandlobster.lutcamera;

/**
 * A queued store of a Sony image-filter output (ScaleImageFilter or
 * CropImageFilter result, M/S sizes and cross-aspect crops) is left alone until
 * Sony has written its file: no camera call (stopPreview, filter setup,
 * startPreview) runs while that store is still in flight.
 *
 * momo A6000 3.21 (PF 2.4) S/25, beta.7: in both camera reboots the native LUT
 * had mapped, graded and unmapped, and storeImage(scaled, release=true) had
 * returned (durable store_accepted). The next event, review_histogram, is
 * logged only after camera.stopPreview() returns, normally 50–100 ms later; it
 * was never produced, although a batch flush was already due 457/497 ms after
 * store_accepted. Every earlier S shot in those sessions issued stopPreview
 * while Sony was still writing the scaled file (store_recovered 500–900 ms
 * after the return). The developed L buffer is the sequence's own record, and
 * the same overlap there has no reported failure. Waiting removes only the
 * overlap of camera control with a filter-output store; the record, the file
 * and its size are unchanged.
 *
 * The wait ends when the file is confirmed, the legacy hand-off gave it to the
 * camera, a confirmation failed, the capture closed, or after {@link #LIMIT_MS}
 * (the legacy hand-off ceiling); the caller then continues exactly as before.
 */
final class FilterStoreQuiesce {
    static final long LIMIT_MS=CaptureStoreCompletion.HANDOFF_LIMIT_MS;
    static final long STEP_MS=50;

    interface Store {
        boolean written();
        boolean handedOff();
        boolean failed();
        boolean stopped();
    }
    interface Clock { long now(); }

    private FilterStoreQuiesce(){}

    /** Only a queued store of an image a Sony filter produced is held back. */
    static boolean required(boolean filterOutput,boolean queued){return filterOutput&&queued;}

    /** Outcome of a quiet period, for diagnostics. */
    static String state(Store store){
        if(store.written())return "written";
        if(store.handedOff())return "handed_off";
        if(store.failed())return "failed";
        if(store.stopped())return "stopped";
        return null;
    }

    /**
     * Waits on {@code lock} (notified by the confirmation thread) until the
     * store settles or {@code limitMs} passes. Returns the outcome; "timeout"
     * when the limit expired with the store still unconfirmed.
     */
    static String await(Object lock,Store store,long limitMs,Clock clock)throws InterruptedException {
        long deadline=clock.now()+Math.max(0,limitMs);
        synchronized(lock){
            while(true){
                String state=state(store);
                if(state!=null)return state;
                long left=deadline-clock.now();
                if(left<=0)return "timeout";
                lock.wait(Math.min(STEP_MS,left));
            }
        }
    }
}
