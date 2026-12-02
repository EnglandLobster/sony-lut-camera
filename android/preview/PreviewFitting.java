package io.github.englandlobster.lutcamera;

/** Runs only on the library/import IO queue, before camera ownership is acquired. */
final class PreviewFitting {
    static NativePreviewProfile ensure(final LutLibrary.Entry entry)throws Exception{
        LutBinaryCache.verifySource(entry);
        return loadOrFit(entry);
    }
    /** Import-path entry point: importFile staged, hashed and committed this
     * entry moments ago, so verifySource would only re-read and re-hash the
     * same bytes a third time. Load-or-fit only; capture preparation keeps
     * using ensure() and its cross-session integrity check. */
    static NativePreviewProfile ensureAfterImport(final LutLibrary.Entry entry)throws Exception{
        return loadOrFit(entry);
    }
    private static NativePreviewProfile loadOrFit(final LutLibrary.Entry entry)throws Exception{
        long begin=android.os.SystemClock.elapsedRealtime();
        NativePreviewProfile profile=PreviewProfileStore.ensure(entry,new PreviewProfileStore.Fitter(){
            public String fit(LutLibrary.Entry e){return Native.fitPreview(e.file.getPath(),LutBinaryCache.binary(e.file).getPath(),e.id);}
        });
        android.util.Log.i("SonyPreviewFit","ready sha="+entry.id+" elapsed_ms="+(android.os.SystemClock.elapsedRealtime()-begin)
            +" mae="+profile.mae+" p95="+profile.p95+" warning="+profile.largeError());return profile;
    }
}
