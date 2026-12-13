package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.List;

public final class ShutterKeyTraceTest {
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    public static void main(String[] args) {
        check("S1_DOWN".equals(ShutterKeyTrace.edge(516, 516, true, 0)), "Sony S1_ON");
        check("S1_UP".equals(ShutterKeyTrace.edge(772, 772, true, 0)), "Sony S1_OFF arrives as a down event");
        check("S2_DOWN".equals(ShutterKeyTrace.edge(0, 518, true, 0)), "S2 by scan code");
        check("S2_UP".equals(ShutterKeyTrace.edge(774, 0, true, 0)), "Sony S2_OFF");
        check("S1_DOWN".equals(ShutterKeyTrace.edge(ShutterKeyTrace.KEYCODE_FOCUS, 0, true, 0)), "Android focus key");
        check("S2_UP".equals(ShutterKeyTrace.edge(ShutterKeyTrace.KEYCODE_CAMERA, 0, false, 0)), "Android camera key up");
        check(ShutterKeyTrace.edge(516, 516, true, 3) == null, "repeats ignored");
        check(ShutterKeyTrace.edge(82, 0, true, 0) == null && ShutterKeyTrace.edge(772, 0, false, 0) == null, "other keys");

        final List<String> lines = new ArrayList<String>();
        ShutterKeyTrace trace = new ShutterKeyTrace(new ShutterKeyTrace.Log() {
            public void log(String name, String detail) { lines.add(name + " " + detail); }
        });
        // A7R II style: half press, Sony reports nothing, full press, release.
        check(trace.key(516, 516, true, 0, 1000, "READY", "NONE"), "S1 down");
        check(!trace.key(516, 516, true, 1, 1010, "READY", "NONE"), "repeat");
        check(trace.key(518, 518, true, 0, 1400, "READY", "NONE"), "S2 down");
        check(trace.key(518, 518, false, 0, 1500, "ARMED", "NONE"), "S2 up");
        check(!trace.key(774, 774, true, 0, 1501, "ARMED", "NONE"), "S2_OFF after key-up is the same edge");
        check(trace.key(772, 772, true, 0, 1600, "ARMED", "NONE"), "S1 up via S1_OFF");
        check(!trace.key(516, 516, false, 0, 1601, "ARMED", "NONE"), "key-up after S1_OFF is the same edge");
        check(lines.size() == 4 && lines.get(0).equals("shutter_key edge=S1_DOWN key=516 scan=516 state=READY af=NONE dt_ms=-1")
            && lines.get(1).endsWith("dt_ms=400") && lines.get(3).contains("edge=S1_UP"), "edges and timing: " + lines);
        for (int i = 0; i < 100; i++) trace.key(516, 516, i % 2 == 0, 0, 2000 + i, "READY", "LOCKED");
        check(lines.size() == ShutterKeyTrace.MAX_EDGES + 1 && lines.get(lines.size() - 1).startsWith("shutter_key_trace_full"),
            "bounded per session: " + lines.size());
        System.out.println("PASS shutter key trace: S1/S2 edges, Sony OFF codes, de-duplication and bound");
    }
}
