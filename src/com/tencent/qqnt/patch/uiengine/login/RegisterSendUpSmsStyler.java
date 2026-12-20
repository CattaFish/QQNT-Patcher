package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.BackdropStageView;
import com.tencent.qqnt.patch.uiengine.widget.GlassIcons;
import com.tencent.qqnt.patch.uiengine.widget.GlassSupport;
import com.tencent.qqnt.patch.uiengine.widget.GlassTiltCardLayout;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.uiengine.widget.ViewSnapshot;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 注册上行短信验证页 (RegisterSendUpSms Activity) 液态玻璃控制器（兼容新旧版本，不强依赖固定资源 ID）。
 */
public final class RegisterSendUpSmsStyler {

    private static final String SHELL_TAG = "zzz_custom_upsms_shell";

    private static final int[] FALLBACK_BACK_BTNS = new int[]{0x7f0a0f52, 0x7f0a0ef6};
    private static final int[] FALLBACK_HINT_TVS = new int[]{0x7f0a8ff4, 0x7f0a86a4};
    private static final int[] FALLBACK_SMS_BODY_TVS = new int[]{0x7f0a8e96, 0x7f0a8550};
    private static final int[] FALLBACK_SMS_PORT_TVS = new int[]{0x7f0a8de5, 0x7f0a84b1};
    private static final int[] FALLBACK_GO_SMS_BTNS = new int[]{0x7f0a0e3c, 0x7f0a0deb};
    private static final int[] FALLBACK_SENT_BTNS = new int[]{0x7f0a0d07, 0x7f0a0ccb};
    private static final int[] FALLBACK_STATUS_TVS = new int[]{0x7f0a8444, 0x7f0a7b7b};

    private static final Map<Activity, RegisterSendUpSmsStyler> sInstances =
            Collections.synchronizedMap(new WeakHashMap<Activity, RegisterSendUpSmsStyler>());

    private final Activity mActivity;
    private final ViewSnapshot mSnapshot = new ViewSnapshot();

    private ViewGroup mRootContent;
    private FrameLayout mShellRoot;
    private BackdropStageView mBackdrop;
    private LinearLayout mPageColumn;

    private FrameLayout mBackCircleBtn;
    private ImageView mBackCustomIv;
    private GlassIcons.BackChevronView mBackIconView;

    private GlassTiltCardLayout mCardContainer;
    private LiquidGlassDrawable mCardGlassDrawable;
    private TextView mCardTitleTv;
    private View mTitleHairline;
    private LinearLayout mBodyRowBox;
    private TextView mBodyTagTv;
    private LinearLayout mPortRowBox;
    private TextView mPortTagTv;
    private FrameLayout mGoSmsBtnHost;
    private TextView mGoSmsLabelTv;
    private FrameLayout mSentBtnHost;
    private TextView mSentLabelTv;

    private View mNativeBackBtn;
    private TextView mNativeHintTv;
    private TextView mNativeSmsBodyTv;
    private TextView mNativeSmsPortTv;
    private TextView mNativeStatusTv;
    private View mNativeGoSmsBtn;
    private View mNativeSentBtn;

    private UiTheme mCurrentTheme;
    private int mAppliedThemeVersion = -1;
    private boolean mAppliedNight = false;
    private SystemBarsHelper.Snapshot mSysBarsSnapshot;
    private Application.ActivityLifecycleCallbacks mLifecycleCallback;
    private boolean mAttached = false;

    private final Runnable mBlurReadyCallback = this::refreshAllGlassViews;

    private RegisterSendUpSmsStyler(Activity activity) {
        this.mActivity = activity;
    }

    public static void onActivityCreated(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!CustomUiModule.isLoginUiActive()) return;

        RegisterSendUpSmsStyler existing = sInstances.get(activity);
        if (existing != null) {
            existing.syncWithConfig();
            return;
        }
        RegisterSendUpSmsStyler styler = new RegisterSendUpSmsStyler(activity);
        if (styler.attach()) {
            sInstances.put(activity, styler);
            styler.registerLifecycleWatcher();
        }
    }

    private boolean attach() {
        if (mAttached) return true;

        View contentView = mActivity.findViewById(android.R.id.content);
        if (!(contentView instanceof ViewGroup) || ((ViewGroup) contentView).getChildCount() == 0) return false;
        View firstChild = ((ViewGroup) contentView).getChildAt(0);
        if (!(firstChild instanceof ViewGroup)) return false;

        mRootContent = (ViewGroup) firstChild;
        if (!bindNativeViews()) return false;

        Context ctx = mActivity;
        UiTheme theme = ThemeManager.loadActiveTheme(ctx);
        mCurrentTheme = theme;
        mAppliedThemeVersion = ThemeManager.getVersion();
        mAppliedNight = isNightSafe();

        setupRootContainer();

        int statusH = UiDsl.getStatusBarHeight(ctx);
        int navH = UiDsl.getNavigationBarHeight(ctx);

        mShellRoot = new FrameLayout(ctx);
        mShellRoot.setTag(SHELL_TAG);
        mShellRoot.setClickable(true);
        mShellRoot.setFocusable(true);
        UiDsl.disableClipping(mShellRoot);

        mBackdrop = new BackdropStageView(ctx, "login");
        mBackdrop.addBlurListener(mBlurReadyCallback);
        mShellRoot.addView(mBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scrollView = new ScrollView(ctx);
        scrollView.setFillViewport(true);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        UiDsl.disableClipping(scrollView);
        scrollView.setOnScrollChangeListener((v, sx, sy, osx, osy) -> refreshAllGlassViews());

        mPageColumn = new LinearLayout(ctx);
        mPageColumn.setOrientation(LinearLayout.VERTICAL);
        UiDsl.disableClipping(mPageColumn);

        View topSpacer = new View(ctx);
        mPageColumn.addView(topSpacer, new LinearLayout.LayoutParams(1, 0, 1.0f));

        mCardContainer = new GlassTiltCardLayout(ctx);
        mCardContainer.setOrientation(LinearLayout.VERTICAL);
        int cardPad = UiDsl.dp(ctx, 18f);
        mCardContainer.setPadding(cardPad, UiDsl.dp(ctx, 20f), cardPad, UiDsl.dp(ctx, 18f));
        UiDsl.disableClipping(mCardContainer);

        mPageColumn.addView(mCardContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        populateCard(ctx);

        View botSpacer = new View(ctx);
        mPageColumn.addView(botSpacer, new LinearLayout.LayoutParams(1, 0, 1.0f));

        int[] winSize = new int[2];
        UiDsl.getRealWindowSize(ctx, mActivity, winSize);
        updateResponsiveLayout(ctx, winSize[0], winSize[1], statusH, navH);

        scrollView.addView(mPageColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mShellRoot.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mShellRoot.addView(buildTopBar(ctx, statusH));

        mRootContent.addView(mShellRoot, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mSnapshot.addCleanup(() -> {
            if (mShellRoot != null && mShellRoot.getParent() instanceof ViewGroup) {
                ((ViewGroup) mShellRoot.getParent()).removeView(mShellRoot);
            }
        });

        mShellRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l;
            int h = b - t;
            if (w > 0 && h > 0) {
                updateResponsiveLayout(ctx, w, h, statusH, navH);
                refreshAllGlassViews();
            }
        });

        mAttached = true;
        applyTheme(theme);
        return true;
    }

    private void updateResponsiveLayout(Context ctx, int w, int h, int statusH, int navH) {
        if (mPageColumn == null || mCardContainer == null || w <= 0 || h <= 0) return;
        boolean landscape = w > h;
        int sidePad = UiDsl.dp(ctx, 20f);
        int cardW = landscape
                ? Math.min((int) (w * 0.44f), UiDsl.dp(ctx, 370f))
                : Math.min(w - sidePad * 2, UiDsl.dp(ctx, 380f));

        ViewGroup.LayoutParams cardLp = mCardContainer.getLayoutParams();
        if (cardLp != null && cardLp.width != cardW) {
            cardLp.width = cardW;
            mCardContainer.setLayoutParams(cardLp);
        }

        int padTop = statusH + UiDsl.dp(ctx, landscape ? 44f : 56f);
        int padBot = navH + UiDsl.dp(ctx, 18f);
        if (landscape) {
            int leftPad = Math.max(UiDsl.dp(ctx, 36f), (int) (w * 0.06f));
            if (mPageColumn.getPaddingLeft() != leftPad || mPageColumn.getPaddingTop() != padTop) {
                mPageColumn.setGravity(Gravity.START);
                mPageColumn.setPadding(leftPad, padTop, sidePad, padBot);
            }
        } else {
            if (mPageColumn.getPaddingLeft() != sidePad || mPageColumn.getPaddingTop() != padTop) {
                mPageColumn.setGravity(Gravity.CENTER_HORIZONTAL);
                mPageColumn.setPadding(sidePad, padTop, sidePad, padBot);
            }
        }
    }

    private boolean bindNativeViews() {
        List<Button> buttons = new ArrayList<>();
        Class<?> actClz = mActivity.getClass();
        String upMsg = readStringField(actClz, "L");
        String upNum = readStringField(actClz, "M");
        String tips = readStringField(actClz, "N");

        List<String> allStrings = new ArrayList<>();
        for (Field f : actClz.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                Object val = f.get(mActivity);
                if (val == null) continue;
                if (val instanceof Button) {
                    buttons.add((Button) val);
                } else if (mNativeStatusTv == null && val instanceof TextView) {
                    mNativeStatusTv = (TextView) val;
                } else if (val instanceof String) {
                    String s = ((String) val).trim();
                    if (!s.isEmpty()) allStrings.add(s);
                }
            } catch (Throwable ignored) {}
        }

        for (Button btn : buttons) {
            String txt = LoginViewFinder.extractTextAnyVisibility(btn);
            if (mNativeSentBtn == null && txt.contains("已")) {
                mNativeSentBtn = btn;
            } else if (mNativeGoSmsBtn == null && txt.contains("发")) {
                mNativeGoSmsBtn = btn;
            }
        }
        if (mNativeGoSmsBtn == null) mNativeGoSmsBtn = findFirstByIds(FALLBACK_GO_SMS_BTNS, Button.class);
        if (mNativeSentBtn == null) mNativeSentBtn = findFirstByIds(FALLBACK_SENT_BTNS, Button.class);
        if (mNativeGoSmsBtn == null || mNativeSentBtn == null) return false;

        if (mNativeStatusTv == null) {
            mNativeStatusTv = findFirstByIds(FALLBACK_STATUS_TVS, TextView.class);
        }

        List<TextView> plainTexts = new ArrayList<>();
        collectPlainTextViews(mRootContent, plainTexts);

        String upMsgCompact = stripSpaces(upMsg);
        String upNumCompact = stripSpaces(upNum);
        String tipsTrim = tips.trim();

        for (TextView tv : plainTexts) {
            String txt = LoginViewFinder.extractTextAnyVisibility(tv);
            String compact = stripSpaces(txt);
            if (compact.isEmpty()) continue;

            if (mNativeSmsPortTv == null && !upNumCompact.isEmpty() && upNumCompact.equals(compact)) {
                mNativeSmsPortTv = tv;
            } else if (mNativeSmsBodyTv == null && !upMsgCompact.isEmpty() && upMsgCompact.equals(compact)) {
                mNativeSmsBodyTv = tv;
            } else if (mNativeHintTv == null && !tipsTrim.isEmpty() && txt.contains(tipsTrim)) {
                mNativeHintTv = tv;
            }
        }

        if (mNativeSmsBodyTv == null) {
            mNativeSmsBodyTv = findFirstByIds(FALLBACK_SMS_BODY_TVS, TextView.class);
        }
        if (mNativeSmsPortTv == null) {
            mNativeSmsPortTv = findFirstByIds(FALLBACK_SMS_PORT_TVS, TextView.class);
        }
        if (mNativeHintTv == null) {
            mNativeHintTv = findFirstByIds(FALLBACK_HINT_TVS, TextView.class);
        }

        if (mNativeSmsPortTv == null) {
            for (TextView tv : plainTexts) {
                if (tv == mNativeSmsBodyTv || tv == mNativeHintTv) continue;
                String compact = stripSpaces(LoginViewFinder.extractTextAnyVisibility(tv));
                if (!compact.isEmpty() && isAllDigitsOrPlus(compact)) {
                    for (String s : allStrings) {
                        if (compact.equals(stripSpaces(s))) {
                            mNativeSmsPortTv = tv;
                            break;
                        }
                    }
                }
                if (mNativeSmsPortTv != null) break;
            }
        }
        if (mNativeSmsBodyTv == null) {
            for (TextView tv : plainTexts) {
                if (tv == mNativeSmsPortTv || tv == mNativeHintTv) continue;
                String txt = LoginViewFinder.extractTextAnyVisibility(tv);
                String compact = stripSpaces(txt);
                if (!compact.isEmpty() && !looksLikeHintSentence(txt)) {
                    for (String s : allStrings) {
                        if (compact.equals(stripSpaces(s))) {
                            mNativeSmsBodyTv = tv;
                            break;
                        }
                    }
                }
                if (mNativeSmsBodyTv != null) break;
            }
        }
        if (mNativeHintTv == null) {
            for (TextView tv : plainTexts) {
                if (tv == mNativeSmsBodyTv || tv == mNativeSmsPortTv || tv == mNativeStatusTv) continue;
                String txt = LoginViewFinder.extractTextAnyVisibility(tv);
                if (looksLikeHintSentence(txt)) {
                    mNativeHintTv = tv;
                    break;
                }
            }
        }

        for (int id : FALLBACK_BACK_BTNS) {
            View v = mActivity.findViewById(id);
            if (v != null && v != mNativeGoSmsBtn && v != mNativeSentBtn && v.hasOnClickListeners()) {
                mNativeBackBtn = v;
                break;
            }
        }
        if (mNativeBackBtn == null) {
            mNativeBackBtn = LoginViewFinder.findBackButton(mRootContent, 0, mNativeGoSmsBtn, mNativeSentBtn);
        }
        return true;
    }

    private String readStringField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            if (f.getType() == String.class) {
                f.setAccessible(true);
                Object v = f.get(mActivity);
                return (v instanceof String) ? ((String) v).trim() : "";
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static boolean looksLikeHintSentence(String txt) {
        if (txt == null) return false;
        return txt.length() >= 8 && (txt.contains("短信") || txt.contains("验证") || txt.contains("发送") || txt.contains("本机"));
    }

    private void collectPlainTextViews(View v, List<TextView> out) {
        if (v == null || v == mNativeGoSmsBtn || v == mNativeSentBtn || v == mNativeStatusTv) return;
        if (v instanceof TextView && !(v instanceof Button)) {
            out.add((TextView) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectPlainTextViews(vg.getChildAt(i), out);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private <T extends View> T findFirstByIds(int[] ids, Class<T> type) {
        for (int id : ids) {
            View v = mActivity.findViewById(id);
            if (type.isInstance(v)) return (T) v;
        }
        return null;
    }

    private static String stripSpaces(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", "");
    }

    private static boolean isAllDigitsOrPlus(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '+' && (c < '0' || c > '9')) return false;
        }
        return true;
    }

    private void setupRootContainer() {
        mSnapshot.recordStyleOnly(mRootContent);
        mRootContent.setBackground(null);
        mRootContent.setPadding(0, 0, 0, 0);

        ViewParent parent = mRootContent.getParent();
        if (parent instanceof View) {
            View pv = (View) parent;
            if (pv.getBackground() != null) {
                mSnapshot.recordStyleOnly(pv);
                pv.setBackground(null);
            }
        }

        final boolean origFits = mRootContent.getFitsSystemWindows();
        mRootContent.setFitsSystemWindows(false);
        mSnapshot.addCleanup(() -> mRootContent.setFitsSystemWindows(origFits));

        int hideVis = (mRootContent instanceof LinearLayout) ? View.GONE : View.INVISIBLE;
        for (int i = 0; i < mRootContent.getChildCount(); i++) {
            View c = mRootContent.getChildAt(i);
            if (c == null || SHELL_TAG.equals(c.getTag())) continue;
            mSnapshot.recordStyleOnly(c);
            c.setVisibility(hideVis);
        }
    }

    private View buildTopBar(Context ctx, int statusH) {
        FrameLayout bar = new FrameLayout(ctx);
        int padH = UiDsl.dp(ctx, 16f);
        bar.setPadding(padH, statusH + UiDsl.dp(ctx, 10f), padH, UiDsl.dp(ctx, 6f));
        UiDsl.disableClipping(bar);

        int btnSize = UiDsl.dp(ctx, 40f);
        mBackCircleBtn = new FrameLayout(ctx);
        int iconPad = UiDsl.dp(ctx, 9f);
        mBackCircleBtn.setPadding(iconPad, iconPad, iconPad, iconPad);

        mBackCustomIv = new ImageView(ctx);
        mBackCustomIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mBackCustomIv.setVisibility(View.GONE);
        mBackCircleBtn.addView(mBackCustomIv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mBackIconView = new GlassIcons.BackChevronView(ctx, Color.WHITE);
        mBackCircleBtn.addView(mBackIconView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        PressMotion.attach(mBackCircleBtn, PressMotion.SCALE_BOTTOM_BTN);
        mBackCircleBtn.setOnClickListener(v -> {
            try {
                if (mNativeBackBtn != null && mNativeBackBtn.hasOnClickListeners()) {
                    mNativeBackBtn.performClick();
                } else {
                    mActivity.onBackPressed();
                }
            } catch (Throwable t) {
                mActivity.onBackPressed();
            }
        });

        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(btnSize, btnSize);
        bLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        bar.addView(mBackCircleBtn, bLp);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.TOP;
        bar.setLayoutParams(barLp);
        return bar;
    }

    private void populateCard(Context ctx) {
        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText("发送短信完成验证");
        mCardTitleTv.setTextSize(20.5f);
        mCardTitleTv.setLetterSpacing(0.05f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        mCardContainer.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 10f));

        mTitleHairline = new View(ctx);
        LinearLayout.LayoutParams lineLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx), 0f, 14f);
        int sideInset = UiDsl.dp(ctx, 16f);
        lineLp.leftMargin = sideInset;
        lineLp.rightMargin = sideInset;
        mCardContainer.addView(mTitleHairline, lineLp);

        if (mNativeHintTv != null && !LoginViewFinder.extractTextAnyVisibility(mNativeHintTv).isEmpty()) {
            mSnapshot.moveTo(mNativeHintTv, mCardContainer, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 14f));
            mNativeHintTv.setGravity(Gravity.CENTER);
            mNativeHintTv.setTextSize(13f);
            mNativeHintTv.setLineSpacing(0f, 1.2f);
            mNativeHintTv.setVisibility(View.VISIBLE);
        }

        if (mNativeSmsBodyTv != null) {
            mBodyRowBox = buildCopyableInfoRow(ctx, "短信内容 (轻触复制)", mNativeSmsBodyTv);
            mBodyTagTv = (TextView) mBodyRowBox.getChildAt(0);
            mCardContainer.addView(mBodyRowBox, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 10f));
        }

        if (mNativeSmsPortTv != null) {
            mPortRowBox = buildCopyableInfoRow(ctx, "接收号码 (轻触复制)", mNativeSmsPortTv);
            mPortTagTv = (TextView) mPortRowBox.getChildAt(0);
            mCardContainer.addView(mPortRowBox, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 14f));
        }

        if (mNativeStatusTv != null && !LoginViewFinder.extractTextAnyVisibility(mNativeStatusTv).isEmpty()) {
            mSnapshot.moveTo(mNativeStatusTv, mCardContainer, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 10f));
            mNativeStatusTv.setGravity(Gravity.CENTER);
            mNativeStatusTv.setTextSize(12.5f);
            mNativeStatusTv.setVisibility(View.VISIBLE);
        }

        int btnH = UiDsl.dp(ctx, 46f);

        String goLabel = (mNativeGoSmsBtn instanceof TextView)
                ? LoginViewFinder.extractTextAnyVisibility((TextView) mNativeGoSmsBtn) : "";
        mGoSmsBtnHost = buildWrappedActionHost(ctx, mNativeGoSmsBtn);
        mGoSmsLabelTv = createCenteredActionLabel(ctx, goLabel.isEmpty() ? "打开短信发送" : goLabel, true);
        mGoSmsBtnHost.addView(mGoSmsLabelTv, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mCardContainer.addView(mGoSmsBtnHost, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, btnH, 2f, 10f));

        String sentLabel = (mNativeSentBtn instanceof TextView)
                ? LoginViewFinder.extractTextAnyVisibility((TextView) mNativeSentBtn) : "";
        mSentBtnHost = buildWrappedActionHost(ctx, mNativeSentBtn);
        mSentLabelTv = createCenteredActionLabel(ctx, sentLabel.isEmpty() ? "我已发送短信" : sentLabel, false);
        mSentBtnHost.addView(mSentLabelTv, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mCardContainer.addView(mSentBtnHost, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, btnH, 0f, 2f));
    }

    private LinearLayout buildCopyableInfoRow(Context ctx, String label, final TextView valueTv) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int padH = UiDsl.dp(ctx, 14f);
        int padV = UiDsl.dp(ctx, 10f);
        box.setPadding(padH, padV, padH, padV);

        TextView tagTv = new TextView(ctx);
        tagTv.setText(label);
        tagTv.setTextSize(11.5f);
        tagTv.setGravity(Gravity.CENTER);
        box.addView(tagTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 4f));

        mSnapshot.moveTo(valueTv, box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        valueTv.setVisibility(View.VISIBLE);
        valueTv.setGravity(Gravity.CENTER);
        valueTv.setTextSize(17.5f);
        valueTv.getPaint().setFakeBoldText(true);

        PressMotion.attach(box, PressMotion.SCALE_PILL);
        box.setOnClickListener(v -> {
            String txt = LoginViewFinder.extractTextAnyVisibility(valueTv);
            if (!txt.isEmpty() && UiUtils.copyToClipboard(mActivity, "zzz_upsms_info", txt)) {
                ToastHelper.show(mActivity, "已复制: " + txt);
            }
        });
        return box;
    }

    private FrameLayout buildWrappedActionHost(Context ctx, View nativeBtn) {
        FrameLayout host = new FrameLayout(ctx) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                if (ev != null) {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN) {
                        PressMotion.pressDown(this, PressMotion.SCALE_PILL);
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        PressMotion.releaseUp(this);
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        UiDsl.disableClipping(host);
        mSnapshot.moveTo(nativeBtn, host, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        nativeBtn.setVisibility(View.VISIBLE);
        nativeBtn.setAlpha(0f);
        return host;
    }

    private static TextView createCenteredActionLabel(Context ctx, String text, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(15f);
        tv.getPaint().setFakeBoldText(bold);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        return tv;
    }

    private void applyTheme(UiTheme theme) {
        if (!mAttached || theme == null) return;
        mCurrentTheme = theme;
        Context ctx = mActivity;

        mSysBarsSnapshot = SystemBarsHelper.applyTransparent(mActivity, !theme.isNight, mSysBarsSnapshot);
        if (mBackdrop != null) mBackdrop.applyTheme(theme);

        if (mBackCircleBtn != null) {
            mBackCircleBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mBackCircleBtn, theme, 0f, true));
            GlassSupport.refreshBackButtonIcon(ctx, theme, mBackCircleBtn, mBackCustomIv, mBackIconView);
        }
        if (mCardContainer != null) {
            mCardGlassDrawable = new LiquidGlassDrawable(ctx, mBackdrop, mCardContainer, theme, theme.cardRadiusDp, false);
            mCardContainer.setBackground(mCardGlassDrawable);
            mCardContainer.bindGlassDrawable(mCardGlassDrawable);
        }
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));

        restyleHintText(theme);
        if (mNativeStatusTv != null) mNativeStatusTv.setTextColor(theme.textSecondary);

        if (mBodyRowBox != null) {
            mBodyRowBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mBodyTagTv != null) mBodyTagTv.setTextColor(theme.textSecondary);
        if (mNativeSmsBodyTv != null) mNativeSmsBodyTv.setTextColor(theme.textPrimary);

        if (mPortRowBox != null) {
            mPortRowBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mPortTagTv != null) mPortTagTv.setTextColor(theme.textSecondary);
        if (mNativeSmsPortTv != null) mNativeSmsPortTv.setTextColor(theme.textPrimary);

        if (mGoSmsBtnHost != null) {
            GradientDrawable primaryBg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{ theme.primaryStartColor, theme.primaryEndColor }
            );
            primaryBg.setCornerRadius(UiDsl.dp(ctx, theme.inputRadiusDp));
            primaryBg.setStroke(Math.max(1, UiDsl.dp(ctx, 1f)), theme.primaryStrokeColor);
            mGoSmsBtnHost.setBackground(primaryBg);
        }
        if (mGoSmsLabelTv != null) {
            mGoSmsLabelTv.setTextColor(theme.primaryIconColor);
            mGoSmsLabelTv.setShadowLayer(0f, 0f, 0f, 0);
        }

        if (mSentBtnHost != null) {
            mSentBtnHost.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mSentLabelTv != null) mSentLabelTv.setTextColor(theme.textPrimary);

        refreshAllGlassViews();
    }

    private void restyleHintText(UiTheme theme) {
        if (mNativeHintTv == null) return;
        mNativeHintTv.setTextColor(theme.textSecondary);
        CharSequence cs = mNativeHintTv.getText();
        if (cs instanceof Spanned) {
            Spanned sp = (Spanned) cs;
            ForegroundColorSpan[] spans = sp.getSpans(0, sp.length(), ForegroundColorSpan.class);
            if (spans != null && spans.length > 0) {
                SpannableString clean = new SpannableString(cs.toString());
                for (ForegroundColorSpan oldSpan : spans) {
                    int start = sp.getSpanStart(oldSpan);
                    int end = sp.getSpanEnd(oldSpan);
                    if (start >= 0 && end > start && end <= clean.length()) {
                        clean.setSpan(new ForegroundColorSpan(theme.textPrimary), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                }
                mNativeHintTv.setText(clean);
            }
        }
    }

    private void syncWithConfig() {
        if (!CustomUiModule.isLoginUiActive()) {
            detach();
            return;
        }
        if (!mAttached) return;
        int curVer = ThemeManager.getVersion();
        boolean curNight = isNightSafe();
        if (mAppliedThemeVersion != curVer || mAppliedNight != curNight) {
            mAppliedThemeVersion = curVer;
            mAppliedNight = curNight;
            applyTheme(ThemeManager.loadActiveTheme(mActivity));
        } else {
            mSysBarsSnapshot = SystemBarsHelper.applyTransparent(mActivity, !mCurrentTheme.isNight, mSysBarsSnapshot);
        }
        refreshAllGlassViews();
    }

    private void detach() {
        if (!mAttached) return;
        mAttached = false;
        sInstances.remove(mActivity);
        unregisterLifecycleWatcher();

        SystemBarsHelper.restore(mActivity, mSysBarsSnapshot);
        mSysBarsSnapshot = null;
        if (mCardContainer != null) mCardContainer.cancelTiltAnim();
        if (mBackdrop != null) {
            mBackdrop.removeBlurListener(mBlurReadyCallback);
            mBackdrop.release();
        }
        mSnapshot.restoreAll();
    }

    private void registerLifecycleWatcher() {
        Application app = mActivity.getApplication();
        if (app == null || mLifecycleCallback != null) return;
        final WeakReference<Activity> actRef = new WeakReference<>(mActivity);
        mLifecycleCallback = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {
                if (a == actRef.get()) syncWithConfig();
            }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle outState) {}
            @Override public void onActivityDestroyed(Activity a) {
                if (a == actRef.get()) detach();
            }
        };
        app.registerActivityLifecycleCallbacks(mLifecycleCallback);
    }

    private void unregisterLifecycleWatcher() {
        Application app = mActivity != null ? mActivity.getApplication() : null;
        if (app != null && mLifecycleCallback != null) {
            try {
                app.unregisterActivityLifecycleCallbacks(mLifecycleCallback);
            } catch (Throwable ignored) {}
            mLifecycleCallback = null;
        }
    }

    private void refreshAllGlassViews() {
        if (mBackCircleBtn != null) mBackCircleBtn.invalidate();
        if (mCardContainer != null) mCardContainer.invalidate();
        if (mGoSmsBtnHost != null) mGoSmsBtnHost.invalidate();
    }

    private static boolean isNightSafe() {
        try {
            return ThemeManager.isEffectiveNightMode();
        } catch (Throwable ignored) {
            return false;
        }
    }
}