package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.List;

/** One Sony stop request at a time. All calls, including the acknowledgement,
 * run on the camera owner's looper. A timeout never proves the shutter stopped. */
final class DirectShutter {
    interface Stop { void request(Runnable acknowledged) throws Exception; }

    private boolean running, stopping;
    private long generation;
    private Runnable inFlight;
    private final List<Runnable> waiters = new ArrayList<Runnable>();

    boolean running() { return running; }
    boolean stopping() { return stopping; }

    /** Completes the outstanding stop now, on the owner's looper, after the
     * caller proved Sony queued its acknowledgement. The queued Sony message,
     * when it is dispatched later, finds no outstanding request and is a no-op. */
    boolean acknowledge() {
        Runnable ack = inFlight;
        if (!stopping || ack == null) return false;
        ack.run();
        return true;
    }

    void started() {
        if (stopping) throw new IllegalStateException("DirectShutter stop is pending");
        running = true;
    }

    void stop(Stop driver, Runnable done) throws Exception {
        if (!running) {
            done.run();
            return;
        }
        waiters.add(done);
        if (stopping) return;
        stopping = true;
        final long token = ++generation;
        Runnable ack = new Runnable() { public void run() {
                if (!stopping || token != generation) return;
                running = false;
                stopping = false;
                inFlight = null;
                List<Runnable> completed = new ArrayList<Runnable>(waiters);
                waiters.clear();
                for (Runnable waiter : completed) waiter.run();
            }};
        inFlight = ack;
        try {
            driver.request(ack);
        } catch (Exception error) {
            waiters.clear();
            stopping = false;
            inFlight = null;
            throw error;
        }
    }
}
