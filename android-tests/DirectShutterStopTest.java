package io.github.englandlobster.lutcamera;

import java.util.ArrayDeque;
import java.util.Queue;

public final class DirectShutterStopTest {
    private static void check(boolean result,String context){
        if(!result)throw new AssertionError(context);
    }
    public static void main(String[] args){
        final DirectShutterStop stop=new DirectShutterStop();
        Queue<Runnable> looper=new ArrayDeque<Runnable>();
        final StringBuilder order=new StringBuilder();
        Runnable preview=new Runnable(){public void run(){order.append("preview");}};
        Runnable release=new Runnable(){public void run(){order.append("unlock;sequence;camera");}};
        final long token=stop.request(preview);
        check(token>0,"preview requests native stop");
        check(stop.request(release)==0,"close joins the single pending stop");
        looper.add(new Runnable(){public void run(){
            Runnable continuation=stop.acknowledge(token);
            if(continuation!=null)continuation.run();
        }});
        check(order.length()==0,"UI yields without blocking or releasing early");
        looper.remove().run();
        check(order.toString().equals("unlock;sequence;camera"),"acknowledged close supersedes preview");
        check(stop.acknowledge(token)==null,"duplicate ack cannot release twice");

        long timedOut=stop.request(release);
        stop.abandon();
        check(stop.acknowledge(timedOut)==null,"timeout invalidates the release continuation");
        long next=stop.request(preview);
        check(next>timedOut&&stop.acknowledge(timedOut)==null,"stale callback cannot affect next native stop");
        check(stop.acknowledge(next)==preview,"next current acknowledgement is delivered");
        System.out.println("PASS DirectShutterStopTest (UI handoff, timeout and stale acknowledgement)");
    }
}
