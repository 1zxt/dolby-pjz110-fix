package org.lunaris.dolby.headtrack;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import androidx.compose.foundation.DarkThemeKt;
import androidx.compose.foundation.layout.SizeKt;
import androidx.compose.material.icons.Icons;
import androidx.compose.material.icons.filled.SpatialTrackingKt;
import androidx.compose.material3.ColorScheme;
import androidx.compose.material3.MaterialTheme;
import androidx.compose.runtime.Composer;
import androidx.compose.runtime.MutableState;
import androidx.compose.runtime.SnapshotStateKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.platform.AndroidCompositionLocals_androidKt;
import androidx.compose.ui.viewinterop.AndroidView_androidKt;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.lunaris.dolby.ui.components.FloatingNavToolbarKt;

/**
 * Compose 导航桥接层（由 NavigationKt.smali 与 FloatingNavToolbarKt.smali 调用）：
 * - 管理 Dock 栏第 4 项“头部追踪”的显示状态（Compose MutableState，状态变化自动平滑重组）
 * - 渲染第 4 页 HeadTrackPageView，实时同步 MaterialTheme.colorScheme 动态配色
 * - 当头部追踪关闭且用户正停留在第 4 页时，自动回退到首页防止越界
 */
public final class HeadTrackNav {
    public static final String ROUTE = "head_tracking";

    private static final MutableState<Boolean> dockVisibleState =
            SnapshotStateKt.mutableStateOf$default(Boolean.FALSE, null, 2, null);
    private static volatile boolean initialized;
    private static volatile int currentPagerPage = 0;
    private static volatile HeadTrackPageView activeView;
    private static final Map<String, Method> colorMethods = new HashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean fallbackPosted;

    private HeadTrackNav() {}

    private static void ensureInit(Context ctx) {
        if (!initialized) {
            initialized = true;
            HeadTrackController c = HeadTrackController.get(ctx);
            dockVisibleState.setValue(c.isDockVisible());
            c.refreshSpatialStatusAsync();
        }
    }

    public static void onVisibilityChanged(boolean visible) {
        dockVisibleState.setValue(visible);
    }

    /** 供 NavigationKt$MainPagerScreen$lambda$0$0 调用：返回 4（启用时）或 3（未启用时）。 */
    public static int pageCount() {
        return Boolean.TRUE.equals(dockVisibleState.getValue()) ? 4 : 3;
    }

    /**
     * 供 NavigationKt.MainPagerScreen 调用：记录当前页并在头部追踪被关闭时自动触发安全回退。
     * 返回当前页对应的路由名。
     */
    public static String routeForPage(int page, Composer composer) {
        Context ctx = (Context) composer.consume(AndroidCompositionLocals_androidKt.getLocalContext());
        ensureInit(ctx);
        currentPagerPage = page;
        HeadTrackPageView v = activeView;
        if (v != null) {
            v.setPageSelected(page == 3);
        }
        switch (page) {
            case 1: return "equalizer";
            case 2: return "advanced";
            case 3: return ROUTE;
            default: return "settings";
        }
    }

    /** 供 FloatingNavToolbarKt.FloatingNavToolbar$lambda$0$0 末尾调用：条件挂载第 4 个 Dock 图标。 */
    public static void toolbarItem(
            boolean isHome,
            boolean isEq,
            boolean isAdv,
            long primaryColor,
            long onPrimaryColor,
            long containerColor,
            long onContainerColor,
            Function1<String, Unit> onNavigate,
            Composer composer) {
        Context ctx = (Context) composer.consume(AndroidCompositionLocals_androidKt.getLocalContext());
        ensureInit(ctx);
        boolean visible = Boolean.TRUE.equals(dockVisibleState.getValue());
        boolean selected = !isHome && !isEq && !isAdv;

        // 边界保护：如果正停留在第 4 页时头部追踪关闭，切回首页。
        // 导航是副作用，不能在组合过程中直接做：投递到主线程下一帧执行，并去重，避免每次重组都触发一次。
        if (!visible && selected) {
            if (!fallbackPosted) {
                fallbackPosted = true;
                MAIN.post(() -> {
                    fallbackPosted = false;
                    if (!Boolean.TRUE.equals(dockVisibleState.getValue())) onNavigate.invoke("settings");
                });
            }
            return;
        }
        if (!visible) return;

        boolean zh = "zh".equals(Locale.getDefault().getLanguage());
        String label = zh ? "追踪" : "Track";
        FloatingNavToolbarKt.NavToolbarItemBridge(
                SpatialTrackingKt.getSpatialTracking(Icons.INSTANCE.getDefault()),
                label,
                selected,
                primaryColor,
                onPrimaryColor,
                containerColor,
                onContainerColor,
                () -> {
                    HeadTrackPageView v = activeView;
                    if (v != null) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    onNavigate.invoke(ROUTE);
                    return Unit.INSTANCE;
                },
                null,
                false,
                composer,
                0,
                0x300);
    }

    /** 供 NavigationKt.MainPagerScreen$lambda$2$0 (page == 3) 调用：渲染头部追踪可视化页面。 */
    public static void pageContent(Composer composer) {
        Context ctx = (Context) composer.consume(AndroidCompositionLocals_androidKt.getLocalContext());
        ensureInit(ctx);
        ColorScheme cs = MaterialTheme.INSTANCE.getColorScheme(composer, MaterialTheme.$stable);
        boolean dark = DarkThemeKt.isSystemInDarkTheme(composer, 0);

        final int cSurfCont = readColor(cs, "getSurfaceContainer-0d7_KjU", dark ? 0xFF1A1B20 : 0xFFF3F3F8);
        final int cSurfCard = dark
                ? readColor(cs, "getSurfaceContainerHigh-0d7_KjU", 0xFF25262C)
                : readColor(cs, "getSurfaceContainerLowest-0d7_KjU", 0xFFFFFFFF);
        final int cSurfHighest = readColor(cs, "getSurfaceContainerHighest-0d7_KjU", dark ? 0xFF33353D : 0xFFE2E4EC);
        final int cPrimary = readColor(cs, "getPrimary-0d7_KjU", dark ? 0xFFAAC7FF : 0xFF3B5BA9);
        final int cOnPrimary = readColor(cs, "getOnPrimary-0d7_KjU", dark ? 0xFF0A305F : 0xFFFFFFFF);
        final int cPriCont = readColor(cs, "getPrimaryContainer-0d7_KjU", dark ? 0xFF284777 : 0xFFD9E2FF);
        final int cOnPriCont = readColor(cs, "getOnPrimaryContainer-0d7_KjU", dark ? 0xFFD6E3FF : 0xFF001945);
        final int cSecCont = readColor(cs, "getSecondaryContainer-0d7_KjU", dark ? 0xFF3E4759 : 0xFFDDE2F2);
        final int cOnSecCont = readColor(cs, "getOnSecondaryContainer-0d7_KjU", dark ? 0xFFDAE2F9 : 0xFF141B2C);
        final int cTert = readColor(cs, "getTertiary-0d7_KjU", dark ? 0xFFDDBCE0 : 0xFF725572);
        final int cTertCont = readColor(cs, "getTertiaryContainer-0d7_KjU", dark ? 0xFF573E5C : 0xFFFDD7FB);
        final int cOnTertCont = readColor(cs, "getOnTertiaryContainer-0d7_KjU", dark ? 0xFFFAD8FD : 0xFF2A132C);
        final int cOnSurf = readColor(cs, "getOnSurface-0d7_KjU", dark ? 0xFFE3E2E6 : 0xFF1A1B20);
        final int cOnSurfVar = readColor(cs, "getOnSurfaceVariant-0d7_KjU", dark ? 0xFFC4C6D0 : 0xFF44474F);
        final int cOutVar = readColor(cs, "getOutlineVariant-0d7_KjU", dark ? 0xFF44474F : 0xFFC4C6D0);
        final boolean isSel = (currentPagerPage == 3);

        Modifier fill = SizeKt.fillMaxSize$default(Modifier.Companion, 0f, 1, null);
        AndroidView_androidKt.AndroidView(
                c -> {
                    HeadTrackPageView v = new HeadTrackPageView(c);
                    activeView = v;
                    v.setThemeColors(cSurfCont, cSurfCard, cSurfHighest, cPrimary, cOnPrimary,
                            cPriCont, cOnPriCont, cSecCont, cOnSecCont, cTert, cTertCont,
                            cOnTertCont, cOnSurf, cOnSurfVar, cOutVar, dark);
                    v.setPageSelected(isSel);
                    return v;
                },
                fill,
                v -> {
                    activeView = v;
                    v.setThemeColors(cSurfCont, cSurfCard, cSurfHighest, cPrimary, cOnPrimary,
                            cPriCont, cOnPriCont, cSecCont, cOnSecCont, cTert, cTertCont,
                            cOnTertCont, cOnSurf, cOnSurfVar, cOutVar, dark);
                    v.setPageSelected(isSel);
                    return Unit.INSTANCE;
                },
                composer,
                48,
                0);
    }

    /** 从 Compose ColorScheme 读取 sRGB ARGB 整型色值（缓存反射 Method，零开销）。 */
    private static int readColor(ColorScheme cs, String methodName, int fallback) {
        if (cs == null) return fallback;
        try {
            Method m = colorMethods.get(methodName);
            if (m == null) {
                m = cs.getClass().getMethod(methodName);
                colorMethods.put(methodName, m);
            }
            Object raw = m.invoke(cs);
            if (raw instanceof Long) {
                long ul = (Long) raw;
                // Compose Color 在 sRGB 色彩空间（低 6 位为 0）时，高 32 位直接是 0xAARRGGBB
                if ((ul & 0x3FL) == 0L) return (int) (ul >>> 32);
                Method toArgb = Class.forName("androidx.compose.ui.graphics.ColorKt")
                        .getMethod("toArgb-8_81llA", long.class);
                return (Integer) toArgb.invoke(null, ul);
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }
}
