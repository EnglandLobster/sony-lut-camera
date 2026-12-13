package io.github.englandlobster.lutcamera;

/** Power-off / standby handback: the camera must be released before onPause
 * (or at the latest onStop) returns, without waiting on the blocked looper. */
public final class ShutterAckWaitTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    /** Fake clock; sleeping advances time, as a blocked UI thread would. */
    private static final class Clock implements ShutterAckWait.Clock {
        long now;
        int sleeps;
        public long now() { return now; }
        public void sleep(long ms) { check(ms > 0 && ms <= ShutterAckWait.STEP_MS, "bounded poll step"); now += ms; sleeps++; }
    }

    /** Sony's EventHandler queue: the acknowledgement is enqueued at a time,
     * never dispatched while the owner looper is blocked. */
    private static final class SonyQueue implements ShutterAckWait.Probe, DirectShutter.Stop {
        final Clock clock;
        long ackAt = Long.MAX_VALUE;
        Runnable dispatch;
        int requests;
        boolean broken;
        SonyQueue(Clock clock) { this.clock = clock; }
        public boolean acknowledged() throws Exception {
            if (broken) throw new NoSuchFieldException("mEventHandler");
            return clock.now >= ackAt;
        }
        public void request(Runnable acknowledged) { requests++; dispatch = acknowledged; }
    }

    /** The activity's handback in miniature: closed only after the stop is settled. */
    private static final class Session {
        final DirectShutter shutter = new DirectShutter();
        final StringBuilder log = new StringBuilder();
        boolean closed, awaiting, lockKept;
        final Runnable timeout = new Runnable() { public void run() {
            if (closed) return;
            lockKept = true; release("timeout");
        } };
        void release(String how) {
            check(!closed, "released once");
            closed = true; awaiting = false;
            log.append(how).append(" release ");
        }
        void begin(SonyQueue camera) throws Exception {
            shutter.started();
            awaiting = true;
            shutter.stop(camera, new Runnable() { public void run() {
                if (!closed) release("ack");
            } });
        }
        boolean settle(SonyQueue camera, Clock clock, long started, boolean last, boolean probe) {
            if (!awaiting || closed) return false;
            ShutterAckWait.Outcome outcome = ShutterAckWait.await(probe ? camera : null, clock, started, ShutterAckWait.BUDGET_MS);
            log.append(outcome).append(' ');
            return ShutterAckWait.settle(outcome, shutter, timeout, last);
        }
    }

    public static void main(String[] args) throws Exception {
        // Fast acknowledgement: already queued when onPause blocks.
        {
            Clock clock = new Clock(); SonyQueue camera = new SonyQueue(clock); Session s = new Session();
            s.begin(camera); camera.ackAt = 0;
            check(s.settle(camera, clock, 0, false, true), "fast ack settles in onPause");
            check(s.closed && !s.lockKept && clock.sleeps == 0 && !s.shutter.running(), "fast ack releases unlocked without sleeping");
            camera.dispatch.run(); // Sony's queued message, dispatched after onPause
            check("ACKNOWLEDGED ack release ".contentEquals(s.log), "late Sony dispatch is a no-op: " + s.log);
        }
        // Slow acknowledgement (momo ILCE-7: >= 185 ms, later than onStop):
        // the blocked onPause still sees it queued and releases before returning.
        {
            Clock clock = new Clock(); SonyQueue camera = new SonyQueue(clock); Session s = new Session();
            s.begin(camera); camera.ackAt = 199;
            check(s.settle(camera, clock, 0, false, true), "slow ack settles in onPause");
            check(s.closed && !s.lockKept && clock.now >= 199 && clock.now < 199 + ShutterAckWait.STEP_MS, "slow ack seen within one step");
            check(s.settle(camera, clock, 0, true, true) == false, "onStop has nothing left to do");
        }
        // No acknowledgement: bounded at 1 s from the stop request, then the
        // timeout path releases with the release lock kept (never unlocked live).
        {
            Clock clock = new Clock(); SonyQueue camera = new SonyQueue(clock); Session s = new Session();
            s.begin(camera); clock.now = 300; // the stop was requested 300 ms before onPause
            check(s.settle(camera, clock, 0, false, true), "timeout settles in onPause");
            check(s.closed && s.lockKept && clock.now == ShutterAckWait.BUDGET_MS, "budget counts from the stop request: " + clock.now);
            check(s.shutter.running(), "a timeout never proves the shutter stopped");
            camera.dispatch.run();
            check(s.log.toString().equals("TIMED_OUT timeout release "), "late Sony ack after timeout is ignored: " + s.log);
        }
        // Queue not inspectable on some firmware: onPause leaves the handback
        // asynchronous, onStop forces it before returning.
        {
            Clock clock = new Clock(); SonyQueue camera = new SonyQueue(clock); Session s = new Session();
            s.begin(camera); camera.broken = true;
            check(!s.settle(camera, clock, 0, false, true) && !s.closed, "unavailable probe defers to onStop");
            clock.now = 185;
            check(s.settle(camera, clock, 0, true, true) && s.closed && s.lockKept, "onStop releases before returning");
            camera.dispatch.run();
            check(s.log.toString().equals("UNAVAILABLE UNAVAILABLE timeout release "), "no CameraEx call after onStop: " + s.log);
        }
        // Acknowledgement delivered between onPause and onStop (probe absent):
        // the normal asynchronous path closes; onStop finds nothing pending.
        {
            Clock clock = new Clock(); SonyQueue camera = new SonyQueue(clock); Session s = new Session();
            s.begin(camera);
            check(!s.settle(camera, clock, 0, false, false), "no probe: defer");
            camera.dispatch.run();
            check(s.closed && !s.lockKept, "async ack closes");
            check(!s.settle(camera, clock, 0, true, false), "onStop no-op after async close");
        }
        // MENU exit (finishing): close starts while resumed and finish() waits
        // for the asynchronous acknowledgement; nothing blocks the UI looper.
        {
            Clock clock = new Clock(); SonyQueue camera = new SonyQueue(clock); Session s = new Session();
            s.begin(camera);
            check(!s.closed && clock.sleeps == 0, "MENU returns at once");
            camera.dispatch.run();
            check(s.closed && !s.lockKept && clock.sleeps == 0, "MENU closes on the acknowledgement");
            check(!s.settle(camera, clock, 0, false, true), "onPause after MENU close does not wait");
        }
        // acknowledge() without an outstanding stop does nothing.
        {
            DirectShutter shutter = new DirectShutter();
            check(!shutter.acknowledge(), "no stop outstanding");
        }
        System.out.println("ShutterAckWaitTest ok");
    }
}
