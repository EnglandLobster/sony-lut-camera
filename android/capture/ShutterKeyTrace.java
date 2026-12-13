package io.github.englandlobster.lutcamera;

/**
 * Bounded half/full-press edges in live view for the capture journal.
 *
 * <p>Read-only: the app never turns S1 into an autoFocus() call (on the
 * A7R II 4.01 that cancelled AF and lost focus after movie/return, see
 * references/sony/a7r2-film-camera) and never draws CLEAR as in focus. The
 * trace only shows when S1/S2 went down and up next to Sony's own
 * af_start/af_done, so one A7R II run explains a missing LOCK.
 *
 * <p>Sony key codes (Picture Effect+ AppRoot.USER_KEYCODE): S1_ON 516,
 * S1_OFF 772, S2_ON 518, S2_OFF 774; Android FOCUS/CAMERA as fallbacks.
 */
final class ShutterKeyTrace {
    interface Log { void log(String name, String detail); }
    static final int MAX_EDGES = 32;
    static final int KEYCODE_FOCUS = 80, KEYCODE_CAMERA = 27;

    private final Log log;
    private int edges;
    private boolean full, s1Down, s2Down;
    private long last = -1;

    ShutterKeyTrace(Log log) { this.log = log; }

    /** "S1_DOWN", "S1_UP", "S2_DOWN", "S2_UP", or null for other keys and repeats. */
    static String edge(int key, int scan, boolean down, int repeat) {
        if (down && repeat > 0) return null;
        if (is(key, scan, 772)) return down ? "S1_UP" : null;
        if (is(key, scan, 774)) return down ? "S2_UP" : null;
        if (is(key, scan, 516) || is(key, scan, 517) || key == KEYCODE_FOCUS) return down ? "S1_DOWN" : "S1_UP";
        if (is(key, scan, 518) || key == KEYCODE_CAMERA) return down ? "S2_DOWN" : "S2_UP";
        return null;
    }

    private static boolean is(int key, int scan, int code) { return key == code || scan == code; }

    /** @return true when the edge was logged */
    boolean key(int key, int scan, boolean down, int repeat, long now, String state, String focus) {
        String edge = edge(key, scan, down, repeat);
        if (edge == null) return false;
        // One logical edge per press: a key-up and Sony's OFF code both mean "up".
        boolean s1 = edge.startsWith("S1"), pressed = edge.endsWith("DOWN");
        if (s1 ? s1Down == pressed : s2Down == pressed) return false;
        if (s1) s1Down = pressed; else s2Down = pressed;
        if (full) return false;
        if (edges >= MAX_EDGES) {
            full = true;
            log.log("shutter_key_trace_full", "max=" + MAX_EDGES);
            return false;
        }
        edges++;
        log.log("shutter_key", "edge=" + edge + " key=" + key + " scan=" + scan + " state=" + state
            + " af=" + focus + " dt_ms=" + (last < 0 ? -1 : now - last));
        last = now;
        return true;
    }
}
