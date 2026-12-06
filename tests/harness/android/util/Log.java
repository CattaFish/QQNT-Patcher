package android.util;

/**
 * JVM test replacement for android.util.Log (shadows android.jar Stub! methods).
 */
public final class Log {
    public static int v(String tag, String msg) { return 0; }
    public static int d(String tag, String msg) { return 0; }
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) { return 0; }
    public static int w(String tag, String msg, Throwable tr) { return 0; }
    public static int e(String tag, String msg) { return 0; }
    public static int e(String tag, String msg, Throwable tr) {
        System.err.println("[E/" + tag + "] " + msg + (tr != null ? ": " + tr : ""));
        return 0;
    }
}
