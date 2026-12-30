package com.yxtomasz.mergeshade;

import android.content.Context;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.VelocityTracker;
import android.widget.ScrollView;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * 通知列表滚动容器：越界时内容跟手位移（阻尼），松手后用 miuix Folme 弹簧动画弹回。
 *
 * 回弹走原生同一套：SystemUI 的 StackStateAnimatorInjector 里
 *   overScrollFolme = Folme.useValue("nssl_over_scroll")
 *   overScrollConfig = new AnimConfig().setEase(2, 参数表)
 *   animateOverScrollToAmount: overScrollFolme.setConfig(config.setFromSpeed(velocity)).to(state)
 * 这里反射调用系统里已有的 Lmiuix/animation/* 类；拿不到（签名不同/类缺失）时退回自写弹簧积分。
 *
 * 越界位移只作用在 scrollView 的 translationY 上；ScrollView 自身开了硬件层缓存，避免每帧重录整棵子树。
 */
final class BounceScrollView extends ScrollView {
    /** 回弹初速度换算系数（越界阶段不再用固定阻尼，位移由饱和映射给出） */
    private static final float DAMPING = 0.55f;
    /** 单侧最大越界位移（dp） */
    private static final float MAX_OVER_DP = 110f;
    /**
     * 系统原生控制中心 StackStateAnimatorInjector.overScrollConfig 的参数：
     * AnimConfig.setEase(-2, new float[]{0.95f, 0.35f})（-2 = SPRING）。
     * EaseManager 把第 0 个作为 damping（阻尼比）、第 1 个作为 response（周期，秒）；
     * 对应物理弹簧 ω0=2π/response、k=ω0²、c=2·damping·ω0。
     */
    private static final float NATIVE_DAMPING = 0.95f;
    private static final float NATIVE_RESPONSE_SECONDS = 0.35f;
    /** 系统原生拖动阻尼系数（rubberBandFactor = 0.4）：通知移动距离 = 手指越界距离 × 0.4。 */
    private static final float NATIVE_DRAG_FACTOR = 0.4f;

    private final float maxOver;
    /** 用户可调：回弹响应时间（秒）。默认 0.35s = 系统原生值；越大越软、越小越硬。 */
    private float springDamping = NATIVE_DAMPING;
    private float springResponse = NATIVE_RESPONSE_SECONDS;
    private float dragFactor = NATIVE_DRAG_FACTOR;
    /**
     * App 页面模式：复刻 KernelSU 使用的 Miuix overScrollVertical 物理。
     * 阻尼距离 = range * (x - x² + x³/3)，x=min(|raw|/range,1)，range=视口高度；
     * 松手后为临界阻尼弹簧（ζ=1），周期 0.4s，初速绝对值 >5000 px/s 时用 0.55s。
     */
    private boolean miuixMode;
    private float miuixSpringPeriod = 0.4f;
    private float miuixSpringStartPos;

    private int activePointerId = -1;
    /** 通知列表模式：纵向门槛来自 NSSL TouchPort，本类只执行滚动/越界与动画。 */
    private boolean nsslTouchRouting;
    private NotificationStackTouchRouter nsslTouchRouter;
    /** 管理态/模态开启期间禁止新的纵向拦截（长按手未松时，旧 TouchTarget 仍会经过本层）。 */
    private java.util.function.BooleanSupplier nsslVerticalBlocked;
    private float lastY;          // 上一帧的 raw Y
    private boolean overTop;      // 正在顶部下拉越界（translationY > 0）
    private boolean overBottom;   // 正在底部上拉越界（translationY < 0）
    /** 预览实例：从手势按下起就不允许外层设置页 ScrollView 抢滚动，保证越界体验与通知界面一致。 */
    private boolean disallowParentIntercept;
    private Runnable overscrollChangedListener;
    private float overAccum;      // 越界累计量（px，手指多拉的总量，不设上限；位移 = 饱和映射(overAccum)）
    private VelocityTracker vt;

    // fling（惯性）撞边：原生 ScrollView 的 fling 由 OverScroller 驱动，到边界钳停、没有回弹。
    // 原生 NSSL 是每帧算 curY，越过边界(0 / range)时把「越过量」和「当前速度」转成 overScroll 量回弹。
    // 这里照做：computeScroll 里先让 super 正常推进，然后直接读 scroller 的 curY（它本身不钳制）
    // 与真实的 scrollY 比较，越过边界时把越过量和速度交给 flingStep 弹簧。
    private boolean flingOverscrolling;   // 正在 fling 撞边后的越界回弹
    private float flingAccum;
    private float flingVel;
    private long flingLastT;

    private final Runnable flingStep = new Runnable() {
        @Override
        public void run() {
            if (!flingOverscrolling) return;
            long now = System.currentTimeMillis();
            float dt = Math.min(0.032f, (now - flingLastT) / 1000f);
            flingLastT = now;
            float k = springStiffness();
            float c = springDampingCoeff(k);
            float a = -k * flingAccum - c * flingVel;
            flingVel += a * dt;
            flingAccum += flingVel * dt;
            if (Float.isNaN(flingAccum) || Float.isInfinite(flingAccum)) {
                flingAccum = 0f; flingVel = 0f;
            }
            setContentTranslationY(overscrollToOffset(flingAccum));
            TouchTrace.frame("BSV_FLING_FRAME", "flingAccum=" + TouchTrace.fmt(flingAccum)
                    + " flingVel=" + TouchTrace.fmt(flingVel)
                    + " trans=" + TouchTrace.fmt(contentTranslationY()));
            if (Math.abs(flingAccum) < 0.5f && Math.abs(flingVel) < 30f) {
                flingOverscrolling = false;
                setContentTranslationY(0f);
            } else {
                postOnAnimation(this);
            }
        }
    };

    /** 越界位移打在内容容器（listContainer）上，scrollView 本身不动，避免视口错位/盖住标题栏。 */
    private void setContentTranslationY(float v) {
        View child = getChildCount() > 0 ? getChildAt(0) : null;
        if (child != null && child.getTranslationY() != v) {
            child.setTranslationY(v);
            Runnable l = overscrollChangedListener;
            if (l != null) l.run();
        }
    }

    private float contentTranslationY() {
        View child = getChildCount() > 0 ? getChildAt(0) : null;
        return child != null ? child.getTranslationY() : 0f;
    }

    /**
     * 越界累计量 -> 视觉位移：按系统原生 rubberBandFactor 线性阻尼（默认 0.4）。
     * 系数越大，同一段手指越界距离下通知实际移动越多（抵抗越小）。仅保留一个远高于正常拖动
     * 范围的保护上限，避免极端拖动把内容拉出屏幕。
     */
    private float overscrollToOffset(float accum) {
        if (miuixMode) {
            float range = Math.max(1f, getHeight());
            float x = Math.max(0f, Math.min(Math.abs(accum) / range, 1f));
            double damped = x - (double) x * x + ((double) x * x * x) / 3.0;
            return Math.copySign((float) (damped * range), accum);
        }
        float v = accum * dragFactor;
        float limit = maxOver * 2.5f;
        return Math.max(-limit, Math.min(limit, v));
    }

    /** 视觉位移 -> 越界累计量（反解，用于回推时从当前位移继续扣）。 */
    private float offsetToOverscroll(float offset) {
        if (miuixMode) {
            float range = Math.max(1f, getHeight());
            float a = Math.min(Math.abs(offset), range / 3f);
            if (a <= 0f) return 0f;
            double base = range - 3.0 * a;
            double part2 = Math.pow(range, 2.0 / 3.0) * Math.signum(base) * Math.pow(Math.abs(base), 1.0 / 3.0);
            return (float) Math.copySign(range - part2, offset);
        }
        return offset / Math.max(0.05f, dragFactor);
    }

    // ------------------------------------------------------------------ Folme（反射）

    /**
     * Folme 的 ease 常量（miuix.animation.utils.EaseManager 里的 int 常量）：
     * SPRING = -2。原生用 setEase(-2, float[]) 传弹簧参数表；具体参数表是数组常量，
     * 这里用接近原生手感的一组 [刚度, 阻尼比, 初始速度]（不同版本解释可能不同，失败会回落）。
     */
    private static final int EASE_SPRING = -2;

    private static boolean folmeInit;
    private static boolean folmeOk;
    private static Object folmeStyle;            // IStateStyle (useValue)
    private static Class<?> cIStateStyle;
    private static Class<?> cAnimConfig;
    private static Class<?> cFloatProperty;
    private static Class<?> cTransitionListener;
    private static Object baseConfig;            // AnimConfig 模板（setEase 之后）
    private static java.lang.reflect.Constructor<?> mConfigCopyCtor;
    private static Method mSetFromSpeed;
    private static Method mSetConfig;
    private static Method mTo;
    private static Method mSet;
    private static Method mGetCurrentState;
    private static Method mGetFloatStr;
    private static Object prop;                  // ValueProperty("over_scroll")
    private static Object listenerProxy;         // TransitionListener 代理（保持强引用）

    private synchronized boolean initFolme() {
        ClassLoader clNow = MergeShadeModule.pluginLoader();
        if (clNow == null) return false;   // 插件还没加载：不缓存失败，下次再试
        if (folmeInit) return folmeOk;
        folmeInit = true;
        try {
            ClassLoader cl = clNow;
            Class<?> cFolme = Class.forName("miuix.animation.Folme", false, cl);
            cIStateStyle = Class.forName("miuix.animation.IStateStyle", false, cl);
            cAnimConfig = Class.forName("miuix.animation.base.AnimConfig", false, cl);
            Class<?> cValueProperty = Class.forName("miuix.animation.property.ValueProperty", false, cl);
            cFloatProperty = Class.forName("miuix.animation.property.FloatProperty", false, cl);
            cTransitionListener = Class.forName("miuix.animation.listener.TransitionListener", false, cl);

            Method useValue = cFolme.getMethod("useValue", Object[].class);
            folmeStyle = useValue.invoke(null, (Object) new Object[]{ "mergeshade_over_scroll" });
            prop = cValueProperty.getConstructor(String.class).newInstance("over_scroll");

            // 初值 0（新 useValue 默认 0），不需要额外 set。
            mSet = cIStateStyle.getMethod("setEase", int.class, float[].class);

            // 模板 config：ease(-2, 参数表)。参数表尽量贴近原生的弹簧配置。
            baseConfig = cAnimConfig.getConstructor().newInstance();
            Method setEase = cAnimConfig.getMethod("setEase", int.class, float[].class);
            // 与系统原生 overScrollConfig 相同的 SPRING 参数 [damping, response]。
            setEase.invoke(baseConfig, Integer.valueOf(EASE_SPRING),
                    new float[]{ springDamping, springResponse });
            mConfigCopyCtor = cAnimConfig.getConstructor(cAnimConfig);
            mSetFromSpeed = cAnimConfig.getMethod("setFromSpeed", float.class);
            mSetConfig = cIStateStyle.getMethod("setConfig", cAnimConfig,
                    Array.newInstance(cFloatProperty, 0).getClass());
            mTo = cIStateStyle.getMethod("to", Object[].class);
            mGetCurrentState = cIStateStyle.getMethod("getCurrentState");
            mGetFloatStr = Class.forName("miuix.animation.controller.AnimState", false, cl)
                    .getMethod("getFloat", String.class);
            // TransitionListener 是抽象类不是接口：直接反射构造（无参）
            listenerProxy = cTransitionListener.getDeclaredConstructor().newInstance();
            folmeOk = true;
            Log.i(MergeShadeModule.TAG, "BounceScrollView: folme spring enabled responseMs="
                    + Math.round(springResponse * 1000f) + " damping=" + springDamping);
        } catch (Throwable t) {
            folmeOk = false;
            Log.w(MergeShadeModule.TAG, "BounceScrollView: folme unavailable, fallback spring: " + t);
        }
        return folmeOk;
    }

    // ------------------------------------------------------------------ 自写弹簧（兜底）

    private float animPos;
    private float animVel;
    private long animLastT;
    private boolean animRunning;
    private boolean usingFolme;
    private final Runnable animStep = new Runnable() {
        @Override
        public void run() {
            if (!animRunning || usingFolme) return;
            long now = System.currentTimeMillis();
            float rawDt = (now - animLastT) / 1000f;
            // Miuix SpringEngine：dt 夹在 [0.001, 0.016] 秒，逐帧欧拉积分临界阻尼弹簧。
            float dt = miuixMode ? Math.max(0.001f, Math.min(0.016f, rawDt))
                    : Math.min(0.032f, rawDt);
            animLastT = now;
            stepSpring(dt);
            if (Float.isNaN(animPos) || Float.isInfinite(animPos)) { animPos = 0f; animVel = 0f; animRunning = false; }
            setContentTranslationY(animPos);
            TouchTrace.frame("BSV_SPRING_FRAME", "dt=" + TouchTrace.fmt(dt)
                    + " pos=" + TouchTrace.fmt(animPos) + " vel=" + TouchTrace.fmt(animVel)
                    + " running=" + animRunning);
            if (animRunning) postOnAnimation(this);
        }
    };
    private final Runnable folmeSync = new Runnable() {
        @Override
        public void run() {
            if (!animRunning || !usingFolme) return;
            try {
                Object state = mGetCurrentState.invoke(folmeStyle);
                float val = (Float) mGetFloatStr.invoke(state, "over_scroll");
                if (Float.isNaN(val) || Float.isInfinite(val)) { animRunning = false; usingFolme = false; setContentTranslationY(0f); return; }
                setContentTranslationY(val);
                if (Math.abs(val) > 0.3f) {
                    postOnAnimation(this);
                    return;
                }
                setContentTranslationY(0f);
                animRunning = false;
                usingFolme = false;
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "folme sync failed: " + t);
                animRunning = false;
                usingFolme = false;
            }
        }
    };

    BounceScrollView(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        maxOver = MAX_OVER_DP * density;
        setOverScrollMode(OVER_SCROLL_NEVER);
        setVerticalScrollBarEnabled(false);
        setClipToPadding(false);
    }

    /** 只有通知列表启用：由 NSSL port 决定纵向 owner，本类不再自行过 slop 抢手势。 */
    void setNsslTouchRouter(NotificationStackTouchRouter router) {
        nsslTouchRouter = router;
        nsslTouchRouting = router != null;
    }

    void setNsslVerticalBlocked(java.util.function.BooleanSupplier blocked) {
        nsslVerticalBlocked = blocked;
    }

    /** 配置的越界拖动阻尼系数（默认系统原生 0.4）；越大越跟手、抵抗越小。 */
    void setDragFactor(float factor) {
        dragFactor = Math.max(0.20f, Math.min(0.80f, factor));
        // 如果当前正停在越界位置，保持累计量与视觉位移一致（正常配置在启动时设置，不涉及拖动中变化）。
    }

    /** 打开后使用 KernelSU / Miuix 的页面越界回弹物理；通知列表与回弹预览保持原有模式。 */
    void setMiuixOverscroll(boolean enabled) {
        miuixMode = enabled;
        if (enabled) dragFactor = NATIVE_DRAG_FACTOR;
    }

    void setOnOverscrollChangedListener(Runnable listener) {
        overscrollChangedListener = listener;
    }

    void setDisallowParentIntercept(boolean value) {
        disallowParentIntercept = value;
    }

    private float springStiffness() {
        float w0 = (float) (2.0 * Math.PI / Math.max(0.01f, springResponse));
        return w0 * w0;
    }

    private float springDampingCoeff(float k) {
        return 2f * springDamping * (float) Math.sqrt(k);
    }

    /** 当前是否处于越界/回弹位移中 */
    boolean isOverscrolled() {
        return overTop || overBottom || Math.abs(contentTranslationY()) > 0.5f;
    }

    /** 触摸记录用的关键状态快照（一行 key=value，追加到每条 TouchTrace 记录后）。 */
    String traceState() {
        return "scrollY=" + getScrollY() + " range=" + scrollRangeCompat()
                + " scrollH=" + getHeight() + " trans=" + TouchTrace.fmt(contentTranslationY())
                + " overTop=" + overTop + " overBottom=" + overBottom
                + " overAccum=" + TouchTrace.fmt(overAccum)
                + " animRunning=" + animRunning + " animPos=" + TouchTrace.fmt(animPos)
                + " animVel=" + TouchTrace.fmt(animVel) + " usingFolme=" + usingFolme
                + " ownFling=" + ownFling + " flingOver=" + flingOverscrolling
                + " flingAccum=" + TouchTrace.fmt(flingAccum) + " flingVel=" + TouchTrace.fmt(flingVel)
                + " activePtr=" + activePointerId + " lastY=" + TouchTrace.fmt(lastY)
                + " miuix=" + miuixMode + " dragFactor=" + TouchTrace.fmt(dragFactor);
    }

    /** 当前越界位移（px）：顶部下拉为正，底部上推为负，0 = 无越界。 */
    float getOverScroll() {
        return contentTranslationY();
    }

    /** 单侧最大越界位移（px）。 */
    float getMaxOver() {
        return maxOver;
    }

    /** 松手回弹（外部调用）：按给定速度弹回 0。 */
    void flingBack(float velocityY) {
        resetOver();
        springBack(velocityY);
    }

    /** Leave/reload reset: stop fling/spring, clear overscroll, and return to scrollY 0. */
    void resetToTop() {
        cancelAnim();
        scStop();
        resetOver();
        if (contentTranslationY() != 0f) setContentTranslationY(0f);
        if (getScrollY() != 0) scrollTo(0, 0);
    }

    /** 是否处于"正在跟手越界"状态（非回弹动画）。 */
    boolean isOverscrollDragging() {
        return overTop || overBottom;
    }

    private boolean atTop() {
        return getScrollY() <= 0;
    }

    private boolean atBottom() {
        return getScrollY() >= scrollRangeCompat();
    }

    /** Panel-layer handoff requires the stack to have already been at its bottom on DOWN. */
    boolean isAtBottomForHandoff() {
        return getScrollY() >= scrollRangeCompat();
    }

    private void cancelAnim() {
        animRunning = false;
        usingFolme = false;
        flingOverscrolling = false;
        flingAccum = 0f;
        flingVel = 0f;
        ownFling = false;
        removeCallbacks(animStep);
        removeCallbacks(folmeSync);
        removeCallbacks(flingStep);
        if (folmeOk) {
            try {
                // 打断正在跑的弹簧：取消所有属性动画
                Method cancel = cIStateStyle.getMethod("cancel", Class.forName("miuix.animation.controller.AnimState", false, MergeShadeModule.pluginLoader()));
                Object cur = mGetCurrentState.invoke(folmeStyle);
                cancel.invoke(folmeStyle, cur);
            } catch (Throwable ignored) {
            }
        }
    }

    private void resetOver() {
        overTop = false;
        overBottom = false;
        overAccum = 0f;
    }

    private void releaseVt() {
        if (vt != null) {
            vt.recycle();
            vt = null;
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (nsslTouchRouting && nsslVerticalBlocked != null
                && nsslVerticalBlocked.getAsBoolean()) {
            // 长按进入同窗口 ManageLayer 时，原 TouchTarget 还没有清掉；如果这里继续按
            // 纵向拖动接管，余下的 MOVE 会把底下列表滚动。管理态由 TreeRow 的
            // swipeLongPressed 状态消费整段手势，本层不能再开始新的纵向拖动。
            return false;
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // Native reads !mScroller.isFinished() before cancelling the animation.
            boolean wasFlinging = ownFling || flingOverscrolling;
            if (disallowParentIntercept && getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            cancelAnim();
            resetOver();
            if (nsslTouchRouting && nsslTouchRouter != null) {
                nsslTouchRouter.onDownWasScrolling(wasFlinging);
            }
            activePointerId = ev.getPointerId(0);
            lastY = ev.getRawY();
            releaseVt();
            vt = VelocityTracker.obtain();
            vt.addMovement(ev);
        } else if (action == MotionEvent.ACTION_MOVE && vt != null) {
            vt.addMovement(ev);
        }

        if (nsslTouchRouting) {
            // Keep ScrollView's own DOWN/UP bookkeeping alive, but never let its
            // built-in slop test become a second vertical owner. The NSSL port
            // decides mIsBeingDragged; this class only executes the scroll.
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_CANCEL) {
                super.onInterceptTouchEvent(ev);
            }
            boolean intercepted = nsslTouchRouter != null
                    && nsslTouchRouter.onInterceptTouchEventScroll(ev);
            if (intercepted && action == MotionEvent.ACTION_MOVE) {
                lastY = ev.getRawY();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            TouchTrace.ev("BSV_INTERCEPT", TouchTrace.motion(ev) + " result=" + intercepted
                    + " nsslTouchRouting=true");
            return intercepted;
        }

        boolean intercepted = super.onInterceptTouchEvent(ev);
        TouchTrace.ev("BSV_INTERCEPT", TouchTrace.motion(ev) + " result=" + intercepted
                + " nsslTouchRouting=false");
        return intercepted;
    }

    private int scrollRangeCompat() {
        if (getChildCount() == 0) return 0;
        int range = computeVerticalScrollRange() - computeVerticalScrollExtent();
        if (range > 0) return range;
        int content = getChildAt(0).getHeight() + getPaddingTop() + getPaddingBottom();
        return Math.max(0, content - getHeight());
    }

    /** Scroll range for a content height about to be applied by a measure pass. */
    int scrollRangeForContentHeight(int contentHeight) {
        int viewport = getHeight() - getPaddingTop() - getPaddingBottom();
        return Math.max(0, contentHeight - Math.max(0, viewport));
    }

    // ------------------------------------------------------------------ 自管 fling（仿 NSSL.setOwnScrollY）

    /** 把 ScrollView 自己的 mScroller 停掉（不再让它替我们 scrollTo）。 */
    /** ScrollView 没有公开 getScrollState：反射读 mScrollState 判断 super 是否启动了 fling。 */
    private int getScrollStateCompat() {
        try {
            java.lang.reflect.Field f = ScrollView.class.getDeclaredField("mScrollState");
            f.setAccessible(true);
            return ((Integer) f.get(this)).intValue();
        } catch (Throwable t) {
            return 0;
        }
    }

    private void scStop() {
        android.widget.OverScroller sc = getOverScrollerCompat();
        if (sc != null) sc.forceFinished(true);
    }

    private android.widget.OverScroller getOverScrollerCompat() {
        try {
            Method m = ScrollView.class.getDeclaredMethod("getOverScroller");
            m.setAccessible(true);
            return (android.widget.OverScroller) m.invoke(this);
        } catch (Throwable t) {
            try {
                java.lang.reflect.Field f = ScrollView.class.getDeclaredField("mScroller");
                f.setAccessible(true);
                return (android.widget.OverScroller) f.get(this);
            } catch (Throwable t2) {
                return null;
            }
        }
    }

    /**
     * 自管 fling（对应原生 NSSL：fling 时 setOwnScrollYByAnimOrDrag(curY)，curY 按范围外算 overScroll）：
     * 每帧 scroller.computeScrollOffset() 得到 curY（不带边界钳制），自己把它写进 scrollY：
     *  - curY 在 [0, range] 内 → 直接 scrollTo(0, curY)；
     *  - curY < 0 → scrollY=0，越过量 |curY| 作为顶部越界累计量；
     *  - curY > range → scrollY=range，越过量 curY-range 作为底部越界累计量；
     * 越过后的越界量继续用同一速度做弹簧回弹（越界量 = 累计量饱和映射）。
     */
    private boolean ownFling;      // 正在自管 fling

    /** 由 UP/CANCEL 调：用松手速度启动自管 fling（velocityY 为手指速度，正 = 向下 = scrollY 减）。 */
    private void startOwnFling(float fingerVelocityY) {
        if (Math.abs(fingerVelocityY) < 120f) {   // 太慢不 fling
            ownFling = false;
            return;
        }
        android.widget.OverScroller sc = getOverScrollerCompat();
        if (sc == null) return;
        int range = scrollRangeCompat();
        if (range <= 0) return;
        int startY = getScrollY();
        // 手指往下（velocityY>0）→ 内容往下 → scrollY 减小：scroller 的 velocityY = -fingerVelocityY
        int vel = Math.round(-fingerVelocityY);
        // 仿 NSSL：不让 scroller 按 [0, range] 钳制，而是给“无穷”范围，让它算出越界的 curY，
        // 我们自己在 computeScroll 里把越过量转成 overScroll 量（setOverScrollAmount 的语义）。
        sc.fling(0, startY, 0, vel, 0, 0, Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2, 0, 0);
        ownFling = true;
    }

    @Override
    public void computeScroll() {
        // 刻意不调 super.computeScroll()：ScrollView 的 fling 按 minY/maxY 钳制，
        // 跟 NSSL 的“curY 可越界、再转 overScroll”不兼容。滚动和 fling 都由自己驱动。
        if (!ownFling || flingOverscrolling) return;
        android.widget.OverScroller sc = getOverScrollerCompat();
        if (sc == null) { ownFling = false; return; }
        if (!sc.computeScrollOffset()) {
            ownFling = false;
            scStop();
            float from = contentTranslationY();
            if (overTop || overBottom || Math.abs(from) > 0.5f) {
                float v = Math.abs(sc.getCurrVelocity());
                resetOver();
                startFlingSpring(from, Math.signum(from) * v);
            }
            return;
        }
        int range = scrollRangeCompat();
        int curY = sc.getCurrY();
        if (curY < 0 || curY > range) {
            // 撞到边界：立刻进入越界回弹（初值 = 越过量，初速 = scroller 瞬时速度同方向）。
            // 注意方向：顶部越界 translationY 为正，底部为负。
            boolean top = curY < 0;
            float overPx = top ? -(float) curY : (float) (curY - range);
            if (top) {
                if (getScrollY() != 0) scrollTo(getScrollX(), 0);
                overTop = true; overBottom = false; overAccum = overPx;
            } else {
                if (getScrollY() != range) scrollTo(getScrollX(), range);
                overTop = false; overBottom = true; overAccum = -overPx;
            }
            float v = Math.abs(sc.getCurrVelocity());
            float from = overscrollToOffset(top ? overPx : -overPx);
            setContentTranslationY(from);
            ownFling = false;
            resetOver();
            scStop();
            startFlingSpring(from, (top ? 1f : -1f) * v);
            return;
        }
        overTop = false;
        overBottom = false;
        overAccum = 0f;
        if (contentTranslationY() != 0f) setContentTranslationY(0f);
        if (getScrollY() != curY) scrollTo(getScrollX(), curY);
        postInvalidateOnAnimation();
    }

    /** scroller 跑完但仍越界：从当前越界位移起，用剩余速度做弹簧回弹。 */
    private void startFlingSpring(float from, float velocity) {
        if (Math.abs(from) <= 0.5f) { setContentTranslationY(0f); return; }
        TouchTrace.ev("BSV_FLING_SPRING", "from=" + TouchTrace.fmt(from)
                + " velocity=" + TouchTrace.fmt(velocity) + " miuix=" + miuixMode);
        if (miuixMode) {
            flingOverscrolling = false;
            startMiuixSpring(from, velocity);
            return;
        }
        flingOverscrolling = true;
        flingAccum = offsetToOverscroll(from);
        // 初速沿越界方向，但要限幅：scroller 的瞬时速度经常是几千 px/s，
        // 直接代入弹簧会让位移先冲出去很远（看起来像"挂在越界最大处"）。
        float v = Math.min(Math.abs(velocity), 1200f);
        flingVel = Math.signum(from) * v;
        flingLastT = System.currentTimeMillis();
        postOnAnimation(flingStep);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        TouchTrace.ev("BSV_TOUCH", TouchTrace.motion(ev));
        if (nsslTouchRouter != null) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                nsslTouchRouter.endScrollGesture();
            } else if (action == MotionEvent.ACTION_MOVE && !nsslTouchRouter.isBeingDragged()) {
                // A gap / non-clickable point does not give a child target to the ScrollView;
                // after its own DOWN was accepted, ViewGroup marks following events intercepted
                // without calling onInterceptTouchEvent again. Feed those MOVEs through the same
                // NSSL gate here so the gap is not a dead strip, and only then start scrolling.
                if (!nsslTouchRouter.onInterceptTouchEventScroll(ev)) return true;
                lastY = ev.getRawY();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                TouchTrace.ev("BSV_TOUCH_SCROLL_START", TouchTrace.motion(ev));
            }
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                if (disallowParentIntercept && getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                cancelAnim();
                ownFling = false;
                if (contentTranslationY() != 0f) setContentTranslationY(0f);
                resetOver();
                activePointerId = ev.getPointerId(0);
                lastY = ev.getRawY();
                releaseVt();
                vt = VelocityTracker.obtain();
                vt.addMovement(ev);
                if (nsslTouchRouter != null) nsslTouchRouter.onScrollTouchDown(ev);
                return super.onTouchEvent(ev);
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = ev.getActionIndex();
                activePointerId = ev.getPointerId(idx);
                lastY = ev.getRawY(idx);
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = ev.getActionIndex();
                if (ev.getPointerId(idx) == activePointerId) {
                    int next = idx == 0 ? 1 : 0;
                    activePointerId = ev.getPointerId(next);
                    lastY = ev.getRawY(next);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (vt != null) vt.addMovement(ev);
                int idx = ev.findPointerIndex(activePointerId);
                if (idx < 0) break;
                handleMove(ev, idx);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (vt != null) {
                    vt.addMovement(ev);
                    vt.computeCurrentVelocity(1000);
                }
                float vy = vt != null ? vt.getYVelocity(activePointerId) : 0f;
                releaseVt();
                activePointerId = -1;
                boolean wasOver = overTop || overBottom;
                resetOver();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (wasOver || Math.abs(contentTranslationY()) > 0.5f) {
                    cancelAnim();
                    // ScrollView 只在收到自己的 UP/CANCEL 时才清 mIsBeingDragged。
                    // 之前这里直接 return，会让下一次普通点击的 MOVE 被 super 误判成拖动而拦截。
                    super.onTouchEvent(ev);
                    scStop();
                    springBack(vy);
                    return true;
                }
                boolean r = super.onTouchEvent(ev);
                // super 可能刚用松手速度启动了 ScrollView 原生 fling：一律停掉它，换成自管 fling
                // （原生 fling 到边界是钳停的，没法做越界回弹；自管 fling 的 curY 不钳制，
                //   computeScroll 里按 NSSL 语义把越过边界的 curY 转成 overScroll 量）
                scStop();
                startOwnFling(vy);
                return r;
            }
            case MotionEvent.ACTION_CANCEL: {
                releaseVt();
                activePointerId = -1;
                boolean wasOver = overTop || overBottom;
                resetOver();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (wasOver || Math.abs(contentTranslationY()) > 0.5f) {
                    cancelAnim();
                    super.onTouchEvent(ev);
                    scStop();
                    springBack(0f);
                    return true;
                }
                break;
            }
            default:
                break;
        }
        return super.onTouchEvent(ev);
    }

    /**
     * 每帧处理：
     *  - 处于越界：手指位移按阻尼加到 translationY 上；往回推时先收回越界，收回完的剩余量交给 ScrollView 滚动。
     *  - 未越界：原样交给 ScrollView 正常滚动；只在「边界贴边且手指往外推」时转成越界。
     */
    private void handleMove(MotionEvent ev, int idx) {
        float y = ev.getRawY(idx);
        float d = y - lastY; // 本帧手指位移：向下为正
        lastY = y;
        if (d == 0f) return;

        if (overTop) {
            // 越界累计量：往下拉(手指向下, d>0) 让顶部继续“多拉”，往上推(d<0)先收回累计量
            float next = overAccum + d;
            if (next >= 0f) {
                overAccum = next;
                setContentTranslationY(overscrollToOffset(next));
                TouchTrace.frame("BSV_DRAG", "mode=TOP_LONG d=" + TouchTrace.fmt(d)
                        + " overAccum=" + TouchTrace.fmt(overAccum)
                        + " trans=" + TouchTrace.fmt(contentTranslationY()));
                return;
            }
            // 累计量耗尽：收回越界，剩余位移交回 ScrollView 滚动
            overTop = false;
            overAccum = 0f;
            setContentTranslationY(0f);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            scrollBy(0, -Math.round(-next));
            TouchTrace.frame("BSV_DRAG", "mode=TOP_RETURN d=" + TouchTrace.fmt(d)
                    + " scrollY=" + getScrollY());
            return;
        }

        if (overBottom) {
            float next = overAccum + d;
            if (next <= 0f) {
                overAccum = next;
                setContentTranslationY(overscrollToOffset(next));
                TouchTrace.frame("BSV_DRAG", "mode=BOTTOM_LONG d=" + TouchTrace.fmt(d)
                        + " overAccum=" + TouchTrace.fmt(overAccum)
                        + " trans=" + TouchTrace.fmt(contentTranslationY()));
                return;
            }
            overBottom = false;
            overAccum = 0f;
            setContentTranslationY(0f);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            scrollBy(0, -Math.round(next));
            TouchTrace.frame("BSV_DRAG", "mode=BOTTOM_RETURN d=" + TouchTrace.fmt(d)
                    + " scrollY=" + getScrollY());
            return;
        }

        // 未越界：原样交给 ScrollView，自己处理 touchSlop / 惯性 / 滚动
        int before = getScrollY();
        super.onTouchEvent(ev);
        int after = getScrollY();
        boolean stuck = after == before;
        int range = scrollRangeCompat();
        // 如果这一帧没有边界限制，ScrollView 应停在 wanted。实际位置被钳在 0/range，
        // 差值就是原生 customOverScrollBy 中会转成 overScroll 的那部分越界距离。
        // 不能等 ScrollView 完全没动才进入越界：从 10px 滚到顶部的同一帧里，
        // 前面的 10px 已被正常滚动消耗，剩下不足/超出边界的余量仍应继续跟手。
        float wanted = before - d;
        float topRaw = d > 0f ? Math.max(0f, -wanted) : 0f;
        float bottomRaw = d < 0f ? Math.max(0f, wanted - range) : 0f;
        TouchTrace.frame("BSV_MOVE", "d=" + TouchTrace.fmt(d) + " before=" + before + " after=" + after
                + " wanted=" + TouchTrace.fmt(wanted) + " range=" + range
                + " topRaw=" + TouchTrace.fmt(topRaw) + " bottomRaw=" + TouchTrace.fmt(bottomRaw)
                + " stuck=" + stuck + " atTop=" + atTop() + " atBottom=" + atBottom());

        // 通知列表按原生 drag → customOverScrollBy 的语义，把跨边界当帧的余量直接转成越界量。
        // 仅在真实 ScrollView 已经贴住对应边界时生效，仍然由 ScrollView 负责普通滚动。
        if (!miuixMode && after == 0 && topRaw > 0.001f) {
            overTop = true;
            overBottom = false;
            overAccum = topRaw;
            TouchTrace.ev("BSV_OVER_START", "mode=TOP d=" + TouchTrace.fmt(d)
                    + " before=" + before + " after=" + after + " raw=" + TouchTrace.fmt(topRaw));
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            setContentTranslationY(overscrollToOffset(overAccum));
            return;
        }
        if (!miuixMode && after == range && bottomRaw > 0.001f) {
            overTop = false;
            overBottom = true;
            overAccum = -bottomRaw;
            TouchTrace.ev("BSV_OVER_START", "mode=BOTTOM d=" + TouchTrace.fmt(d)
                    + " before=" + before + " after=" + after + " raw=" + TouchTrace.fmt(bottomRaw));
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            setContentTranslationY(overscrollToOffset(overAccum));
            return;
        }

        // Miuix 页面模式保持原逻辑；通知列表走到这里说明本帧完全是正常滚动或只是按下未过 slop。
        if (stuck && d > 0f && atTop()) {
            overTop = true;
            overAccum = d;
            TouchTrace.ev("BSV_OVER_START", "mode=TOP d=" + TouchTrace.fmt(d));
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            setContentTranslationY(overscrollToOffset(overAccum));
            return;
        }
        if (stuck && d < 0f && atBottom()) {
            overBottom = true;
            overAccum = d;
            TouchTrace.ev("BSV_OVER_START", "mode=BOTTOM d=" + TouchTrace.fmt(d));
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            setContentTranslationY(overscrollToOffset(overAccum));
            return;
        }
    }

    // ------------------------------------------------------------------ 回弹

    /**
     * 弹簧回弹：优先 miuix Folme（原生 overScrollFolme 同一套 ease + setFromSpeed），
     * 失败退回二阶弹簧积分。
     */
    private void springBack(float vy) {
        float from = contentTranslationY();
        TouchTrace.ev("BSV_SPRING_BACK", "vy=" + TouchTrace.fmt(vy) + " from=" + TouchTrace.fmt(from)
                + " miuix=" + miuixMode);
        if (Math.abs(from) <= 0.5f) {
            setContentTranslationY(0f);
            return;
        }
        if (miuixMode) {
            // Miuix：直接把松手时的手指速度作为弹簧初始速度，不再乘旧 DAMPING。
            startMiuixSpring(from, vy);
            return;
        }
        // Folme 的 ValueProperty 回弹驱动在本模块里释放后会残留异常 translation，导致列表消失；
        // 改回自写弹簧回退，并使用上面解析出的系统原生 SPRING 参数（damping=.95, response=.35）。
        if (false && initFolme()) {
            try {
                // （Folme 的 to() 从它自己记录的当前值出发；上次动画结束时已归 0，
                //   这里用 setTo 半同步一下 from 以免起跳位置不对。）
                try {
                    Method setTo = cIStateStyle.getMethod("setTo", Object[].class);
                    setTo.invoke(folmeStyle, (Object) new Object[]{ prop, Float.valueOf(from) });
                } catch (Throwable ignored) {
                }
                // 2) config 拷贝 + setFromSpeed(手指速度) —— 和原生 animateOverScrollToAmount 一致
                Object cfg = mConfigCopyCtor.newInstance(baseConfig);
                mSetFromSpeed.invoke(cfg, vy);
                Object props = Array.newInstance(cFloatProperty, 1);
                Array.set(props, 0, prop);
                mSetConfig.invoke(folmeStyle, cfg, props);
                // 3) to(prop, 0f) —— 目标 0，带速度弹簧
                mTo.invoke(folmeStyle, (Object) new Object[]{ prop, Float.valueOf(0f) });
                animRunning = true;
                usingFolme = true;
                postOnAnimation(folmeSync);
                return;
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "folme spring failed, fallback: " + t);
            }
        }
        startSpringFallback(from, vy);
    }

    /** 兜底：二阶弹簧积分（欠阻尼），初速 = 手指速度。 */
    private void startSpringFallback(float from, float vy) {
        cancelAnim();
        animPos = from;
        animVel = vy * DAMPING;
        animRunning = true;
        usingFolme = false;
        animLastT = System.currentTimeMillis();
        postOnAnimation(animStep);
    }

    /** 复刻 Miuix SpringEngine（临界阻尼，ω=2π/period，Euler 步进，接受初始速度）。 */
    private void startMiuixSpring(float from, float velocity) {
        TouchTrace.ev("BSV_MIUIX_SPRING", "from=" + TouchTrace.fmt(from)
                + " velocity=" + TouchTrace.fmt(velocity));
        cancelAnim();
        animPos = from;
        animVel = velocity;
        miuixSpringStartPos = from;
        miuixSpringPeriod = Math.abs(velocity) > 5000f ? 0.55f : 0.4f;
        animRunning = true;
        usingFolme = false;
        animLastT = System.currentTimeMillis();
        postOnAnimation(animStep);
    }

    private void stepSpring(float dt) {
        if (miuixMode) {
            double w = 2.0 * Math.PI / miuixSpringPeriod;
            double stiffness = w * w;             // k/m = ω²
            double damping = 2.0 * w;             // c/m = 2ζω, ζ = 1.0
            animVel += (float) ((-stiffness * animPos - damping * animVel) * dt);
            animPos += animVel * dt;
            // Miuix isAtEquilibrium：越过 0 或与目标距离 <1px 即结束。
            boolean crossed = (miuixSpringStartPos < 0f && animPos > 0f)
                    || (miuixSpringStartPos > 0f && animPos < 0f);
            if (crossed || Math.abs(animPos) < 1.0f) {
                animPos = 0f;
                animVel = 0f;
                animRunning = false;
            }
            return;
        }
        float k = springStiffness();
        float c = springDampingCoeff(k);
        float a = -k * animPos - c * animVel;
        animVel += a * dt;
        animPos += animVel * dt;
        if (Math.abs(animPos) < 0.5f && Math.abs(animVel) < 30f) {
            animPos = 0f;
            animVel = 0f;
            animRunning = false;
        }
    }
}
