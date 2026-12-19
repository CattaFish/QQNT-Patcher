package com.tencent.qqnt.patch.uiengine.widget;

import android.app.Activity;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 场景背景复用查询注册表：
 * 由各业务模块（如 login，以及未来的 main/chat）向底层 widget 注册当前 Activity 对应的缓存 sceneKey，
 * 避免 QQCustomDialogStyler 等全局组件反向依赖具体业务包。
 */
public final class SceneBackdropRegistry {

    public interface Resolver {
        /** 若当前 Activity 可复用已缓存的模糊壁纸，则返回 sceneKey（如 "login" / "country"），否则返回 null */
        String resolveSceneKey(Activity activity, UiTheme theme);
    }

    private static final List<Resolver> sResolvers = new CopyOnWriteArrayList<>();

    private SceneBackdropRegistry() {}

    public static void register(Resolver resolver) {
        if (resolver != null && !sResolvers.contains(resolver)) {
            sResolvers.add(resolver);
        }
    }

    public static String resolveSceneKey(Activity activity, UiTheme theme) {
        if (activity == null || theme == null) return null;
        for (Resolver r : sResolvers) {
            try {
                String key = r.resolveSceneKey(activity, theme);
                if (key != null && !key.isEmpty()) {
                    return key;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }
}