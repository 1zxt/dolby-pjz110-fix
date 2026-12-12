package org.lunaris.dolby.fix;

import androidx.compose.animation.core.AnimationSpec;
import androidx.compose.animation.core.AnimationSpecKt;
import androidx.compose.animation.core.EasingKt;
import androidx.compose.foundation.pager.PagerState;
import androidx.compose.runtime.Composer;
import androidx.compose.runtime.ProvidableCompositionLocal;
import androidx.compose.ui.platform.CompositionLocalsKt;
import androidx.compose.ui.platform.ViewConfiguration;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function4;

/**
 * 横向翻页的手感（issue #15）。用在两个 HorizontalPager 上：主界面的四页（主页 / 均衡器 / 高级 / 追踪）和主页的场景轮播。
 *
 * 1) 点底栏切页：原来调 animateScrollToPage 时没传动画，用的是默认弹簧（stiffness 1500、无回弹），
 *    起步极猛、约 0.15 秒冲到位，看着发硬。四个分支（含“追踪”）都改成 300 ms 的 FastOutSlowIn。
 *
 * 2) 斜着上下滑会被翻页抢走：Compose 里横向翻页和里面的纵向列表谁先划过触摸阈值（touch slop）谁拿走整次手势。
 *    手指起步时稍微横着带一点，翻页先过阈值，这一下上滑就成了翻页：列表不动、界面晃一下或直接翻到别的页；
 *    从场景轮播上起手还可能把轮播翻走，换掉当前音效。
 *    这里只给这两个 HorizontalPager 本身换一份触摸阈值加倍的 ViewConfiguration，页面里面的内容仍用原来那份，
 *    所以列表、滑条、开关、均衡器曲线的手感都不变；翻页仍可以横划，只是要更明显的横向动作才开始。
 *    阈值加倍后，横向位移要先到 2 倍阈值、纵向还没到 1 倍阈值，翻页才会接手（直线手势约与竖直方向成 63° 以上）。
 */
public final class PagerFeel {
    static final float SLOP_FACTOR = 2f;
    private static final AnimationSpec<Float> PAGE_SPEC = AnimationSpecKt.tween(300, 0, EasingKt.getFastOutSlowInEasing());

    private static ProvidableCompositionLocal<ViewConfiguration> local;
    private static ViewConfiguration lastNormal;
    private static Strict lastStrict;
    /** 包过的页面内容，按原来的内容对象复用（原来的是 rememberComposableLambda，跨重组不变），免得每次重组都让 Pager 以为内容换了。 */
    private static final Page[] pages = new Page[4];
    private static int nextSlot;

    private PagerFeel() {}

    /** 换掉 NavigationKt$MainPagerScreen$2$2$1$1$1 里 PagerState.animateScrollToPage$default 的四处调用（参数完全相同）。 */
    public static Object animateScrollToPage(PagerState state, int page, float pageOffsetFraction,
                                             AnimationSpec<Float> spec, Continuation<? super Unit> cont, int defaults, Object marker) {
        float offset = (defaults & 0x2) != 0 ? 0f : pageOffsetFraction;
        return state.animateScrollToPage(page, offset, PAGE_SPEC, cont);
    }

    /**
     * 紧挨在 HorizontalPager 调用前：给 Pager 换上阈值加倍的 ViewConfiguration，返回包过的页面内容（里面换回原来那份）。
     * 之后必须紧跟 {@link #exit}，两者包住的只有这一个 HorizontalPager 调用。
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static Function4 enter(Function4 content, Composer composer) {
        ProvidableCompositionLocal<ViewConfiguration> l = local();
        ViewConfiguration normal = composer.consume(l);
        Page p = page(content);
        p.normal = normal;
        composer.startProvider(l.provides(strict(normal)));
        return p;
    }

    public static void exit(Composer composer) {
        composer.endProvider();
    }

    private static ProvidableCompositionLocal<ViewConfiguration> local() {
        if (local == null) local = CompositionLocalsKt.getLocalViewConfiguration();
        return local;
    }

    private static ViewConfiguration strict(ViewConfiguration normal) {
        if (normal instanceof Strict) return normal;
        if (lastStrict == null || lastNormal != normal) {
            lastNormal = normal;
            lastStrict = new Strict(normal);
        }
        return lastStrict;
    }

    @SuppressWarnings("rawtypes")
    private static Page page(Function4 content) {
        for (Page p : pages) {
            if (p != null && p.content == content) return p;
        }
        Page p = new Page(content);
        pages[nextSlot] = p;
        nextSlot = (nextSlot + 1) % pages.length;
        return p;
    }

    /** 页面内容：换回原来的 ViewConfiguration 再画，页面里的手势不受影响。 */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static final class Page implements Function4 {
        final Function4 content;
        ViewConfiguration normal;

        Page(Function4 content) {
            this.content = content;
        }

        @Override
        public Object invoke(Object scope, Object page, Object composer, Object changed) {
            Composer c = (Composer) composer;
            ViewConfiguration n = normal;
            if (n == null) return content.invoke(scope, page, composer, changed);
            c.startProvider(local().provides(n));
            content.invoke(scope, page, composer, changed);
            c.endProvider();
            return Unit.INSTANCE;
        }
    }

    /** 只把触摸阈值加倍，其余照原样。 */
    private static final class Strict implements ViewConfiguration {
        private final ViewConfiguration base;

        Strict(ViewConfiguration base) {
            this.base = base;
        }

        @Override public long getLongPressTimeoutMillis() { return base.getLongPressTimeoutMillis(); }
        @Override public long getDoubleTapTimeoutMillis() { return base.getDoubleTapTimeoutMillis(); }
        @Override public long getDoubleTapMinTimeMillis() { return base.getDoubleTapMinTimeMillis(); }
        @Override public float getTouchSlop() { return base.getTouchSlop() * SLOP_FACTOR; }
        @Override public float getHandwritingSlop() { return base.getHandwritingSlop(); }
        @Override public float getHandwritingGestureLineMargin() { return base.getHandwritingGestureLineMargin(); }
        @Override public float getMaximumFlingVelocity() { return base.getMaximumFlingVelocity(); }
        @Override public float getMinimumFlingVelocity() { return base.getMinimumFlingVelocity(); }
    }
}
