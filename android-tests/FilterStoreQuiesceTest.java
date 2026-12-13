package io.github.englandlobster.lutcamera;

/** A queued filter-output store holds camera calls until Sony settles it. */
public final class FilterStoreQuiesceTest {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

    private static final class FakeStore implements FilterStoreQuiesce.Store {
        volatile boolean written,handedOff,failed,stopped;
        public boolean written(){return written;}
        public boolean handedOff(){return handedOff;}
        public boolean failed(){return failed;}
        public boolean stopped(){return stopped;}
    }

    /** Advances virtual time on every read, so waits finish without sleeping long. */
    private static final class StepClock implements FilterStoreQuiesce.Clock {
        long now;final long step;
        StepClock(long step){this.step=step;}
        public synchronized long now(){long t=now;now+=step;return t;}
    }

    public static void main(String[] args)throws Exception {
        check(FilterStoreQuiesce.required(true,true),"queued Scale/Crop output waits");
        check(!FilterStoreQuiesce.required(false,true),"developed L buffer keeps the queued overlap");
        check(!FilterStoreQuiesce.required(true,false),"unqueued stores already wait for their file");
        check(FilterStoreQuiesce.LIMIT_MS==CaptureStoreCompletion.HANDOFF_LIMIT_MS,"bounded by the legacy hand-off ceiling");
        check(FilterStoreQuiesce.LIMIT_MS>CaptureStoreCompletion.HANDOFF_MS,"a legacy hand-off ends the wait before the limit");

        Object lock=new Object();
        FakeStore store=new FakeStore();
        store.written=true;store.failed=true;
        check("written".equals(FilterStoreQuiesce.await(lock,store,1000,new StepClock(1))),"written wins over a later failure flag");
        store=new FakeStore();store.handedOff=true;
        check("handed_off".equals(FilterStoreQuiesce.await(lock,store,1000,new StepClock(1))),"legacy hand-off releases the wait");
        store=new FakeStore();store.failed=true;
        check("failed".equals(FilterStoreQuiesce.await(lock,store,1000,new StepClock(1))),"a failed confirmation releases the wait");
        store=new FakeStore();store.stopped=true;
        check("stopped".equals(FilterStoreQuiesce.await(lock,store,1000,new StepClock(1))),"closing releases the wait");

        // Unconfirmed store: the bound expires (virtual clock, 0 ms limit and a
        // stepping limit) and the caller continues as before the change.
        check("timeout".equals(FilterStoreQuiesce.await(lock,new FakeStore(),0,new StepClock(1))),"zero limit");
        check("timeout".equals(FilterStoreQuiesce.await(lock,new FakeStore(),-5,new StepClock(1))),"negative limit is zero");
        check("timeout".equals(FilterStoreQuiesce.await(lock,new FakeStore(),300,new StepClock(100))),"limit expires");

        // The confirmation thread sets the file and notifies the shared lock.
        final Object turn=new Object();
        final FakeStore live=new FakeStore();
        Thread confirm=new Thread(new Runnable(){public void run(){
            try{Thread.sleep(120);}catch(InterruptedException ignored){}
            synchronized(turn){live.written=true;turn.notifyAll();}
        }});
        long begin=System.nanoTime();
        confirm.start();
        String outcome=FilterStoreQuiesce.await(turn,live,5000,new FilterStoreQuiesce.Clock(){
            public long now(){return System.nanoTime()/1000000L;}
        });
        confirm.join();
        long waited=(System.nanoTime()-begin)/1000000L;
        check("written".equals(outcome),"confirmation thread ends the wait: "+outcome);
        check(waited>=100&&waited<2000,"waited for the file, not the limit: "+waited+" ms");
        System.out.println("FilterStoreQuiesceTest passed");
    }
}
