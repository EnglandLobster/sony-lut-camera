package io.github.englandlobster.lutcamera;

/** One stop RPC owns CameraEx's single callback slot. The latest UI transition
 * takes over its continuation (for example, close while entering the gallery). */
final class DirectShutterStop {
    private long generation;
    private Runnable continuation;

    /** Zero means a native stop is already pending and no second RPC is needed. */
    long request(Runnable stopped){
        boolean pending=continuation!=null;
        continuation=stopped;
        return pending?0:++generation;
    }
    Runnable acknowledge(long token){
        if(token!=generation)return null;
        Runnable stopped=continuation;
        abandon();
        return stopped;
    }
    void abandon(){continuation=null;}
}
