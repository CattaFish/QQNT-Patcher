package com.tencent.qqnt.patch.modules.chat;

import android.view.MotionEvent;
import android.view.ViewConfiguration;

import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;

import java.util.WeakHashMap;

public class PaiYiPaiNoCooldownModule implements IPatchModule {

    public static final String FEATURE_ID = "paiyipai_no_cooldown";
    private static final long MIN_SUPPRESS_WINDOW_MS = 500L;
    private static final long DOUBLE_TAP_WINDOW_PADDING_MS = 200L;

    private static final WeakHashMap<Object, Long> sLastDoubleTapDownTime = new WeakHashMap<>();

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "拍一拍无冷却";
    }

    @Override
    public String getCategory() {
        return CATEGORY_CHAT;
    }

    @Override
    public String getSubName() {
        return "移除拍一拍客户端 10 秒冷却限制，并防止连拍后误打开资料页";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    public static boolean isModuleActive() {
        return ConfigManager.isModuleEnabled(FEATURE_ID, false);
    }

    public static void onAvatarDoubleTap(Object listener, MotionEvent event) {
        if (listener == null || event == null) return;
        if (!isModuleActive()) {
            synchronized (sLastDoubleTapDownTime) {
                sLastDoubleTapDownTime.remove(listener);
            }
            return;
        }
        long downTime = event.getDownTime();
        if (downTime <= 0L) return;
        synchronized (sLastDoubleTapDownTime) {
            sLastDoubleTapDownTime.put(listener, downTime);
        }
    }

    public static boolean shouldSuppressSingleTap(Object listener, MotionEvent event) {
        if (listener == null || event == null) return false;
        if (!isModuleActive()) {
            synchronized (sLastDoubleTapDownTime) {
                sLastDoubleTapDownTime.clear();
            }
            return false;
        }

        Long lastDownTime;
        synchronized (sLastDoubleTapDownTime) {
            lastDownTime = sLastDoubleTapDownTime.remove(listener);
        }
        if (lastDownTime == null) return false;

        long delta = event.getDownTime() - lastDownTime;
        long windowMs = Math.max(MIN_SUPPRESS_WINDOW_MS, ViewConfiguration.getDoubleTapTimeout() + DOUBLE_TAP_WINDOW_PADDING_MS);
        return delta >= 0L && delta <= windowMs;
    }
}