package android.content;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;

import java.io.File;

/**
 * Minimal runtime Context shim for offline JVM unit tests (shadows android.jar Stub! constructor).
 */
public abstract class Context {
    public static final int MODE_PRIVATE = 0;

    public Context() {}

    public Context getApplicationContext() { return this; }
    public String getPackageName() { return "com.tencent.mobileqq"; }
    public ClassLoader getClassLoader() { return Context.class.getClassLoader(); }
    public AssetManager getAssets() { return null; }
    public Resources getResources() { return null; }
    public PackageManager getPackageManager() { return null; }
    public ApplicationInfo getApplicationInfo() { return null; }
    public Looper getMainLooper() { return null; }
    public SharedPreferences getSharedPreferences(String name, int mode) { return null; }
    public File getFilesDir() { return new File("."); }
    public File getCacheDir() { return new File("."); }
    public File getExternalFilesDir(String type) { return new File("."); }
    public File getDir(String name, int mode) { return new File("."); }
    public Object getSystemService(String name) { return null; }
    public void sendBroadcast(Intent intent) {}
    public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) { return null; }
    public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, String broadcastPermission, Handler scheduler) { return null; }
    public void unregisterReceiver(BroadcastReceiver receiver) {}
}
