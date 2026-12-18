package io.github.englandlobster.lutcamera;

import java.util.Arrays;

public final class DiagnosticBatchTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static void expect(String[] actual,String... expected){
        if(!Arrays.equals(actual,expected))throw new AssertionError(Arrays.toString(actual));
    }
    public static void main(String[] args){
        DiagnosticBatch batch=new DiagnosticBatch();
        batch.add("ready","idle");
        check(!batch.add("armed","one"));
        batch.add("lut_done","graded");
        expect(batch.take(false),"idle"); // timer from before the exposure
        check(!batch.idle());
        check(batch.add("next_ready","ready"));
        batch.add("armed","two");
        batch.add("graded_saved","late receipt for one");
        expect(batch.take(false),"one","graded","ready");
        check(batch.add("shutter_canceled","cancel"));
        expect(batch.take(false),"two","late receipt for one","cancel");
        check(batch.idle());

        batch.add("armed","pending");
        expect(batch.take(true),"pending"); // export does not end the shot
        check(!batch.idle());
        batch.add("raw_received","raw");
        batch.endShot();
        expect(batch.take(true),"raw");
        check(batch.idle());

        batch.add("ready","old");
        batch.add("armed","armed");
        for(int i=0;i<DiagnosticBatch.MAX_LINES;i++)batch.add("af_done","event"+i);
        expect(batch.take(false)); // evicted idle line cannot expose a new shot
        check(batch.takeDropped()==2&&batch.takeDropped()==0);
        check(batch.add("next_ready","end"));
        String[] saved=batch.take(false);
        check(saved.length==DiagnosticBatch.MAX_LINES&&saved[0].equals("event1"));
        check(batch.takeDropped()==1);

        String large=new String(new char[DiagnosticBatch.MAX_CHARS/2+1]);
        batch.add("one",large);
        batch.add("two",large);
        batch.add("three",large+large);
        expect(batch.take(false),large);
        check(batch.takeDropped()==2);
        System.out.println("PASS diagnostic batch: timer, consecutive shots, late receipt, cancellation, export, limits");
    }
}
