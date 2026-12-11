package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.lang.reflect.Method;

/** Reflection boundary for optional Sony classes, absent on stock Android. */
abstract class SonyCapturePrescale implements CapturePrescale.Camera {
    private static final String PACKAGE = "com.sony.scalar.graphics.";

    public CapturePrescale.Filter open(CapturePrescale.Step step) throws Exception {
        Class<?> type = Class.forName(PACKAGE + "imagefilter."
            + (step.crops() ? "CropImageFilter" : "ScaleImageFilter"));
        return new SonyFilter(type);
    }

    public String validate(Object output, Object developed, Object source,
                           CaptureGeometry expected) throws Exception {
        Class<?> type = Class.forName(PACKAGE + "OptimizedImage");
        if (!Boolean.TRUE.equals(type.getMethod("isValid").invoke(output)))
            throw new IOException("invalid OptimizedImage");
        int format = (Integer) type.getMethod("getImageFormat").invoke(output);
        if (format != 0) throw new IOException("output format=" + format);
        expected.verify((Integer) type.getMethod("getWidth").invoke(output),
            (Integer) type.getMethod("getHeight").invoke(output));
        return "out_format=" + format + " " + Native.devicePrescaleInfo(output, developed, source,
            expected.width, expected.height);
    }

    private static final class SonyFilter implements CapturePrescale.Filter {
        private final Class<?> type;
        private final Object filter;
        private final Method output, clear, release;

        SonyFilter(Class<?> type) throws Exception {
            this.type = type;
            output = type.getMethod("getOutput");
            clear = type.getMethod("clearSources");
            release = type.getMethod("release");
            filter = type.newInstance();
        }

        public boolean isSupported() throws Exception { return (Boolean) call("isSupported"); }

        public void setSource(Object image) throws Exception {
            // The app owns the source even if execution fails. Sony receives
            // the release flag in nativeExecute, alongside the source array.
            type.getMethod("setSource", Class.forName(PACKAGE + "OptimizedImage"), boolean.class)
                .invoke(filter, image, false);
        }

        public void configure(CapturePrescale.Step step) throws Exception {
            if (step.crops()) {
                type.getMethod("setSrcRect", int.class, int.class, int.class, int.class)
                    .invoke(filter, step.left, step.top, step.left + step.size.width, step.top + step.size.height);
            } else {
                type.getMethod("setDestSize", int.class, int.class).invoke(filter, step.size.width, step.size.height);
            }
        }

        public boolean execute() throws Exception { return (Boolean) call("execute"); }
        public Object getOutput() throws Exception { return output.invoke(filter, (Object[]) null); }
        public void clearSources() throws Exception { clear.invoke(filter, (Object[]) null); }
        public void release() throws Exception { release.invoke(filter, (Object[]) null); }

        private Object call(String name) throws Exception { return type.getMethod(name).invoke(filter); }
    }
}
