package android.os;

/**
 * Minimal runtime Looper shim for offline JVM tests (shadows android.jar Stub!).
 */
public final class Looper {
    private static final Looper MAIN_LOOPER = new Looper();

    private Looper() {}

    public static Looper getMainLooper() {
        return MAIN_LOOPER;
    }

    public static Looper myLooper() {
        return MAIN_LOOPER;
    }
}
