package io.github.englandlobster.lutcamera;

import java.util.ArrayDeque;

/** Per-process handoff. Only short memory operations may hold this monitor.
 * A new exposure can start before the preceding batch reaches the writer. */
final class DiagnosticBatch {
    static final int MAX_LINES=192, MAX_CHARS=65536;
    private final ArrayDeque<String> lines=new ArrayDeque<String>();
    private int chars, ready;
    private long dropped;
    private boolean shooting;

    /** Returns true when the writer should run immediately. */
    synchronized boolean add(String event,String line){
        if("armed".equals(event))shooting=true;
        if(line.length()>MAX_CHARS)dropped++;
        else{
            while(lines.size()>=MAX_LINES||chars+line.length()>MAX_CHARS){
                chars-=lines.removeFirst().length();
                if(ready>0)ready--;
                dropped++;
            }
            lines.addLast(line);
            chars+=line.length();
        }
        boolean finished="next_ready".equals(event)||"shutter_canceled".equals(event);
        if(finished)shooting=false;
        if(!shooting)ready=lines.size();
        return finished;
    }
    synchronized boolean idle(){return !shooting;}
    synchronized long takeDropped(){long count=dropped;dropped=0;return count;}

    /** Detach only completed events, unless exporting, failing or shutting down. */
    synchronized String[] take(boolean all){
        int count=all?lines.size():ready;
        String[] batch=new String[count];
        for(int i=0;i<count;i++){
            batch[i]=lines.removeFirst();
            chars-=batch[i].length();
        }
        ready=0;
        return batch;
    }
    synchronized void endShot(){shooting=false;}
}
