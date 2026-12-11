package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.List;

/** One Sony stop request at a time. All calls, including the acknowledgement,
 * run on the camera owner's looper. A timeout never proves the shutter stopped. */
final class DirectShutter {
    interface Stop { void request(Runnable acknowledged) throws Exception; }

    private boolean running, stopping;
    private long generation;
    private final List<Runnable> waiters = new ArrayList<Runnable>();

    boolean running() { return running; }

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
        try {
            driver.request(new Runnable() { public void run() {
                if (!stopping || token != generation) return;
                running = false;
                stopping = false;
                List<Runnable> completed = new ArrayList<Runnable>(waiters);
                waiters.clear();
                for (Runnable waiter : completed) waiter.run();
            }});
        } catch (Exception error) {
            waiters.clear();
            stopping = false;
            throw error;
        }
    }
}
