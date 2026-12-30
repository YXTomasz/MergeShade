package com.yxtomasz.mergeshade;

import android.animation.TimeInterpolator;

/**
 * 真实 Folme StepPhysics（miuix.animation，HyperOS 4 classes3.dex）数学的移植。
 *
 * 反编译证据（CFR 0.152，work/.../cfr_out/classes3.jar）：
 *  - EaseManager.getStyle(-2, factors...) -> EaseManager.StepPhysicsEaseStyle(-2, factors)
 *      factors = [dampingRatio, response, mass(optional, default 1.0)]
 *      构造时 FolmeCore.getPhyOperator(-2).getParameters(factors, parameters)
 *  - FolmeCore.getPhyOperator(-2) -> sSpring，类型 miuix.animation.physics.SpringOperator
 *      （不是 SpringStepForce；整个 classes3.jar 中 SpringStepForce 无任何引用，是未被 -2 使用的类）
 *  - SpringOperator.getParameters:
 *      w0 = 2*PI / response
 *      m  = factors.length >= 3 ? factors[2] : 1.0
 *      parameters[0] = w0*w0*m                 // k
 *      parameters[1] = 2*w0*dampingRatio*m     // c
 *      parameters[2] = sqrt(1 - damping^2)*w0  // wd（欠阻尼角频率）
 *  - FolmeCore.doPhysicsCalculation（targetValue 有效时的 float 属性）走 bl=true 分支：
 *      SpringOperator.updateValues(animData, factors[0], parameters[1], parameters[2], dt, false)
 *    即每帧用「阻尼谐振子解析传播」推进 dt，而不是半隐式欧拉：
 *      A = x - target, exp = e^(-c*dt/2)
 *      ζ<1 : temp=(c*A/2+v)/wd; x' = target + (temp*sin(wd*dt)+A*cos(wd*dt))*exp
 *            v' = (temp*cos(wd*dt)-A*sin(wd*dt))*wd*exp - x'*c/2   （x' 相对 target 的位移）
 *      ζ=1 : temp=c*A/2+v; x' = target+(temp*dt+A)*exp
 *            v' = temp*exp - (x'-target)*c/2
 *      ζ>1 : 同形 cosh/sinh 版本
 *    另：frameCount==1 的首个运动帧会先调一次 updateValues 更新 velocity、把 value 还原，
 *    再调一次 updateValues —— 本类按此 quirk 逐帧复现。
 *  - dt 来源 FolmeEngine.updateRunningTime/calculateAverageDelta：最近 5 帧真实 delta 的平均，
 *    封顶 FolmeEngine.MAX_DELTA=16666666ns。本类按 60Hz 帧间隔 1/60s 采样求总帧数；
 *    运行时 ValueAnimator 仍按真实帧调用，fraction 增量 * 总时长得到实际 dt（封顶 16.666666ms）。
 *  - 终止 EquilibriumChecker（针对 -2）：
 *      valueThreshold = property.getMinVisibleChange() * 0.75
 *      velocityThreshold = valueThreshold * 16.666666
 *      |value-target| < valueThreshold && |velocity| < velocityThreshold
 *    首次满足后 FolmeCore.setFinishValue 对 -2 直接把 value 置为 targetValue（snap 到终点）。
 *  - 上限 FolmeCore.LONGEST_DURATION_NANOS=10s（600 帧 @60Hz）。
 *
 * 归一化：updateValues 对 (x-target, v) 是线性的；令 p=(x-target)/(start-target)，
 * 则任意幅度 A=|target-start| 的 p、vp 演化与 value:0→1、velocity:0 完全相同，只有终止阈值
 * 依赖 A 与属性的 getMinVisibleChange()。所以 Spring 保存 (damping,response)，用真实数学
 * 逐帧推到平衡得到帧数 N，从而得到真实时长 durationMs=N*1000/60，不再假定固定 1000ms。
 * getInterpolation(fraction)：把 fraction 按 durationMs 映射为帧推进（每帧套用上述解析传播，
 * 首帧带 Folme 的双更新 quirk），fraction>=1 时返回 1（Folme 的 snap）。
 *
 * 与 Folme 的差异：
 *  1) Folme 由 Choreographer 无限帧驱动直到平衡；本工程仍用 ValueAnimator/ViewPropertyAnimator，
 *     只能把按 60Hz 采样得到的 N 帧真实时长设给它们。高刷屏时本插值器按 fraction 增量得到更小
 *     dt（与 Folme 实时 dt 一致），但总时长按 60Hz 的 N 帧估算，可能略早/略晚 snap。
 *  2) 同一 ValueAnimator 驱动多个属性时取各属性平衡帧数的最大值；实际 Folme 每个属性独立在各自
 *     平衡帧 snap，短属性在长属性结束前只会有阈值内的微小余量，这里统一到 f=1 才 snap。
 *  3) 无对应原生属性（本工程 grow 的 height）用像素 minVisibleChange=1px（与 translation 同级）估算。
 *  4) R.id 与 TextView 等系统属性之外的自定义属性 Folme 可单独 setMinVisibleChange；本工程按其
 *     原生默认常量传参（translation/height=1.0, scale=0.004, alpha=0.00390625）。
 */
final class MiuixSpringEase {
    /** ViewProperty.TRANSLATION_X/Y/Z 的 getMinVisibleChange()。 */
    static final float MIN_VISIBLE_PIXELS = 1.0f;
    /** ViewProperty.SCALE_X/Y 的 getMinVisibleChange()。 */
    static final float MIN_VISIBLE_SCALE = 0.004f;
    /** ViewProperty.ALPHA / TRANSITION_ALPHA 的 getMinVisibleChange()。 */
    static final float MIN_VISIBLE_ALPHA = 0.00390625f;
    /** MiuiPanelAnimValueObjectImpl EXPAND_TRANS_X 的 minVisibleChange。 */
    private static final float MIN_VISIBLE_PANEL_TRANS_X = 0.004f;
    /** MiuiPanelAnimValueObjectImpl EXPAND_TRANS_Y 的 minVisibleChange。 */
    private static final float MIN_VISIBLE_PANEL_TRANS_Y = 0.001f;
    /** EquilibriumChecker.VELOCITY_THRESHOLD_MULTIPLIER。 */
    private static final double VELOCITY_THRESHOLD_MULTIPLIER = 16.666666d;
    private static final double THRESHOLD_MULTIPLIER = 0.75d;
    /** FolmeEngine.MAX_DELTA = 16666666ns。 */
    private static final double MAX_DELTA_SECONDS = 0.016666666d;
    private static final double FRAME_SECONDS = 1.0d / 60.0d;
    /** FolmeCore.LONGEST_DURATION_NANOS / 1e9 / FRAME_SECONDS = 600 帧。 */
    private static final int MAX_FRAMES = 600;

    private MiuixSpringEase() {
    }

    // ---- ModalWindowView 的真实 ease 参数（smali_sysui2/.../ModalWindowView.smali 构造函数） ----

    /** mEnterModalTranslationEase = EaseManager.getStyle(-2, {0.75, 0.3})。 */
    static Spring enter(float... amplitudeMvcPairs) {
        return create(0.75f, 0.3f, amplitudeMvcPairs);
    }

    /** mExitModalTranslationEase = EaseManager.getStyle(-2, {0.9, 0.3})。 */
    static Spring exit(float... amplitudeMvcPairs) {
        return create(0.9f, 0.3f, amplitudeMvcPairs);
    }

    /** mModalAlphaEase = EaseManager.getStyle(-2, {0.95, 0.15})。 */
    static Spring modalAlpha(float... amplitudeMvcPairs) {
        return create(0.95f, 0.15f, amplitudeMvcPairs);
    }

    /** mQuicklyExitModalEase = EaseManager.getStyle(-2, {0.95, 0.05})。 */
    static Spring quickExit(float... amplitudeMvcPairs) {
        return create(0.95f, 0.05f, amplitudeMvcPairs);
    }

    /** mExitMiniBarTranslationEase = EaseManager.getStyle(-2, {0.9, 0.2})。 */
    static Spring exitMiniBar(float... amplitudeMvcPairs) {
        return create(0.9f, 0.2f, amplitudeMvcPairs);
    }

    /** BrightnessSliderController mirror hide: EASE_SLIDE_HIDE_COLOR_ALPHA = spring(0.9, 0.2). */
    static Spring brightnessMirrorHide(float... amplitudeMvcPairs) {
        return create(0.9f, 0.2f, amplitudeMvcPairs);
    }

    /** BrightnessSliderController mirror show: EASE_SLIDE_SHOW_COLOR_ALPHA = spring(0.95, 0.45). */
    static Spring brightnessMirrorShow(float... amplitudeMvcPairs) {
        return create(0.95f, 0.45f, amplitudeMvcPairs);
    }

    /** ControlCenterHeaderExpandController date alpha/translation ease: spring(0.9, 0.25). */
    static Spring headerControl(float... amplitudeMvcPairs) {
        return create(0.9f, 0.25f, amplitudeMvcPairs);
    }

    /** ExpandableNotificationRowInjector.touchEase = getStyle(-2, {1.0, 1.0})。 */
    static Spring pressDown(float... amplitudeMvcPairs) {
        return create(1.0f, 1.0f, amplitudeMvcPairs);
    }

    /** ExpandableNotificationRowInjector.noTouchEase = getStyle(-2, {0.95, 0.35})。 */
    static Spring pressUp(float... amplitudeMvcPairs) {
        return create(0.95f, 0.35f, amplitudeMvcPairs);
    }

    /** AppMiniWindowRowTouchHelper.mMiniWindowEase = EaseManager.getStyle(-2, {0.82, 0.4})。 */
    static Spring miniWindow(float... amplitudeMvcPairs) {
        return create(0.82f, 0.4f, amplitudeMvcPairs);
    }

    /**
     * SwipeHelper 的 mSnapBackSpringConfig：PhysicsAnimator.SpringConfig(stiffness=550, damping=0.52)。
     * 对应 SpringOperator 的 response = 2π / sqrt(550) ≈ 0.268s、dampingRatio = 0.52。
     */
    static Spring swipeSnapBack(float... amplitudeMvcPairs) {
        return create(0.52f, 0.268f, amplitudeMvcPairs);
    }

    private static float groupLerp(float a, float b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        return a + (b - a) * t;
    }

    /**
     * GroupExpandingEvent / GroupCollapseEvent 的 per-index ALPHA：
     * idx0 → .99/.4；idx>0 → t=(i-1)/(n-1)，damping lerp(.9,.99,t)，response lerp(.2,1.0,t)。
     */
    static Spring groupAlpha(int index, int size, float... amplitudeMvcPairs) {
        if (index <= 0) return create(0.99f, 0.4f, amplitudeMvcPairs);
        float t = size <= 1 ? 0f : (float) (index - 1) / (size - 1);
        return create(groupLerp(0.9f, 0.99f, t), groupLerp(0.2f, 1.0f, t), amplitudeMvcPairs);
    }

    /**
     * per-index TRANSLATION_Y：idx0 → .99/.4；
     * idx>0 → t=(i-1)/(n-1)，damping lerp(.9,.99,t)，response lerp(.4,.66,t)。
     */
    static Spring groupTranslation(int index, int size, float... amplitudeMvcPairs) {
        if (index <= 0) return create(0.99f, 0.4f, amplitudeMvcPairs);
        float t = size <= 1 ? 0f : (float) (index - 1) / (size - 1);
        return create(groupLerp(0.9f, 0.99f, t), groupLerp(0.4f, 0.66f, t), amplitudeMvcPairs);
    }

    /** GroupExpandingEvent 的默认插值器：damping .99 / response .4。 */
    static Spring groupExpand(float... amplitudeMvcPairs) {
        return create(0.99f, 0.4f, amplitudeMvcPairs);
    }

    /** GroupCollapseEvent 的默认插值器：damping .99 / response .7。 */
    static Spring groupCollapse(float... amplitudeMvcPairs) {
        return create(0.99f, 0.7f, amplitudeMvcPairs);
    }

    /**
     * MiuiPanelAnimValueObjectImpl.setIndex(): delayPer=index/10.
     * showScaleAlphaEase: damping lerp(.8,.9,t), response lerp(.4,.6,t).
     * Used for the per-notification expandAlpha branch of the panel visible
     * animation. V1 currently drives alpha only; scale uses the same ease but
     * still has a separate owner in TreeRow.
     */
    static Spring panelRowAppear(int index, float alphaAmplitude, float scaleAmplitude) {
        float t = Math.min(1f, Math.max(0f, index / 10f));
        return create(groupLerp(0.8f, 0.9f, t), groupLerp(0.4f, 0.6f, t),
                alphaAmplitude, MIN_VISIBLE_SCALE,
                scaleAmplitude, MIN_VISIBLE_SCALE);
    }

    /** hideExpandEase: damping lerp(.8,.9,t), response lerp(.25,.2,t). */
    static Spring panelRowHide(int index, float alphaAmplitude, float scaleAmplitude) {
        float t = Math.min(1f, Math.max(0f, index / 10f));
        return create(groupLerp(0.8f, 0.9f, t), groupLerp(0.25f, 0.2f, t),
                alphaAmplitude, MIN_VISIBLE_SCALE,
                scaleAmplitude, MIN_VISIBLE_SCALE);
    }

    /**
     * showExpandEase: damping lerp(.8,.95,t), response lerp(.3,.35,t).
     * Native expands expandTransX/Y from 0 to 1 at appearance.
     */
    static Spring panelRowTranslateAppear(int index, float xAmplitude, float yAmplitude) {
        float t = Math.min(1f, Math.max(0f, index / 10f));
        return create(groupLerp(0.8f, 0.95f, t), groupLerp(0.3f, 0.35f, t),
                xAmplitude, MIN_VISIBLE_PANEL_TRANS_X,
                yAmplitude, MIN_VISIBLE_PANEL_TRANS_Y);
    }

    /** hideExpandEase: damping lerp(.8,.9,t), response lerp(.25,.2,t). */
    static Spring panelRowTranslateHide(int index, float xAmplitude, float yAmplitude) {
        float t = Math.min(1f, Math.max(0f, index / 10f));
        return create(groupLerp(0.8f, 0.9f, t), groupLerp(0.25f, 0.2f, t),
                xAmplitude, MIN_VISIBLE_PANEL_TRANS_X,
                yAmplitude, MIN_VISIBLE_PANEL_TRANS_Y);
    }

    /** MiuiPanelAnimValueObjectImpl.EXPAND_TRANS_Y_EASE = spring(0.9, 0.3). */
    static Spring panelRowExpandExtra(float amplitude) {
        return create(0.9f, 0.3f, amplitude, MIN_VISIBLE_PIXELS);
    }

    /**
     * per-index SCALE_X/Y：idx0 用默认曲线；idx>0 时
     * damping lerp(.9,.99,i/7)，response lerp(.8,1.0,i/(n-1))。
     */
    static Spring groupScale(int index, int size, float... amplitudeMvcPairs) {
        if (index <= 0) return create(0.99f, 0.4f, amplitudeMvcPairs);
        float dampingT = Math.min(1f, index / 7f);
        float responseT = size <= 1 ? 0f : (float) index / (size - 1);
        return create(groupLerp(0.9f, 0.99f, dampingT),
                groupLerp(0.8f, 1.0f, responseT), amplitudeMvcPairs);
    }

    // ---- 兼容旧无参调用：给一个参考幅度（1px translation）的真实时长；现有调用点均已改为传实际幅度 ----

    @Deprecated
    static Spring enter() { return create(0.75f, 0.3f, 1.0f, MIN_VISIBLE_PIXELS); }

    @Deprecated
    static Spring exit() { return create(0.9f, 0.3f, 1.0f, MIN_VISIBLE_PIXELS); }

    /** 旧名 alpha() == modalAlpha。 */
    @Deprecated
    static Spring alpha() { return create(0.95f, 0.15f, 1.0f, MIN_VISIBLE_ALPHA); }

    @Deprecated
    static Spring alpha(float... amplitudeMvcPairs) { return modalAlpha(amplitudeMvcPairs); }

    @Deprecated
    static Spring pressDown() { return create(1.0f, 1.0f, 1.0f, MIN_VISIBLE_SCALE); }

    @Deprecated
    static Spring pressUp() { return create(0.95f, 0.35f, 1.0f, MIN_VISIBLE_SCALE); }

    /**
     * @param amplitudeMvcPairs 成对的 (实际位移幅度, 该属性 minVisibleChange)：
     *   translation/height 传 MIN_VISIBLE_PIXELS，scale 传 MIN_VISIBLE_SCALE，alpha 传 MIN_VISIBLE_ALPHA。
     *   多个属性共用同一 ease 时，时长取各属性 Folme 平衡帧数的最大值。
     */
    private static Spring create(float damping, float response, float... amplitudeMvcPairs) {
        int maxFrames = 1;
        if (amplitudeMvcPairs != null) {
            for (int i = 0; i + 1 < amplitudeMvcPairs.length; i += 2) {
                maxFrames = Math.max(maxFrames, framesToEquilibrium(
                        damping, response, amplitudeMvcPairs[i], amplitudeMvcPairs[i + 1]));
            }
        }
        long durationMs = Math.max(1L, Math.round(maxFrames * 1000.0d / 60.0d));
        if (durationMs > 10000L) durationMs = 10000L;
        return new Spring(damping, response, durationMs);
    }

    /**
     * 一帧 SpringOperator.updateValues（阻尼谐振子解析传播，target=1）。
     * @return {newValue, newVelocity}
     */
    private static double[] propagate(double damping, double c, double wd,
            double value, double velocity, double dt) {
        final double target = 1.0d;
        double a = value - target;                       // d8 = d6 - d5
        double exp = Math.exp(c * -0.5d * dt);           // d9
        double newA;
        double newVelocity;
        if (damping >= 0.0d && damping < 1.0d) {
            // 欠阻尼：d6=(0.5*c*a+v)/wd; d=(d6*sin(wd*dt)+a*cos(wd*dt))*exp
            double temp = (0.5d * c * a + velocity) / wd;
            double angle = wd * dt;
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            newA = (temp * sin + a * cos) * exp;
            newVelocity = (temp * cos - a * sin) * wd * exp - 0.5d * newA * c;
        } else {
            double diff = damping - 1.0d;
            double sign = diff == 0.0d ? 0.0d : (diff > 0.0d ? 1.0d : -1.0d);
            if (sign == 0.0d) {
                // 临界阻尼（touchEase damping=1.0）
                double temp = 0.5d * c * a + velocity;
                newA = (temp * dt + a) * exp;
                newVelocity = temp * exp - 0.5d * newA * c;
            } else if (sign > 0.0d) {
                // 过阻尼：cosh/sinh 形式
                double temp = (0.5d * c * a + velocity) / wd;
                double arg = wd * dt;
                double cosh = Math.cosh(arg);
                double sinh = Math.sinh(arg);
                newA = (temp * sinh + a * cosh) * exp;
                newVelocity = (a * sinh + temp * cosh) * wd * exp - 0.5d * newA * c;
            } else {
                // damping<0：真实 Folme updateValues 该分支最终得到 d=0（未定义用途）
                newA = 0.0d;
                newVelocity = velocity;
            }
        }
        return new double[]{newA + target, newVelocity};
    }

    /**
     * 用真实 Folme 步进（dt=1/60s，与 FolmeEngine 的 60Hz 平均 delta 一致）数到首次满足平衡条件。
     * 复现 FolmeCore 的 frameCount==1 首帧双更新 quirk：第一次只更新 velocity，value 还原后再更新一次。
     */
    private static int framesToEquilibrium(float damping, float response, float amplitude, float minVisibleChange) {
        if (!(amplitude > 0.0f) || !(minVisibleChange > 0.0f)
                || Float.isNaN(amplitude) || Float.isNaN(minVisibleChange)) {
            return 1;
        }
        double w0 = 2.0d * Math.PI / response;
        double c = 2.0d * w0 * damping;
        double wd = 0.0d;
        if (damping >= 0.0d && damping < 1.0d) {
            wd = Math.sqrt(1.0d - damping * damping) * w0;
        } else if (damping > 1.0d) {
            wd = Math.sqrt(damping * damping - 1.0d) * w0;
        }
        double valueThreshold = THRESHOLD_MULTIPLIER * minVisibleChange;
        double velocityThreshold = valueThreshold * VELOCITY_THRESHOLD_MULTIPLIER;
        double value = 0.0d;
        double velocity = 0.0d;
        for (int frame = 1; frame <= MAX_FRAMES; frame++) {
            if (frame == 1) {
                // FolmeCore: frameCount==1 时先 updateValues 更新 velocity，再把 value 还原，
                // 然后第二次 updateValues。
                double savedValue = value;
                double[] first = propagate(damping, c, wd, value, velocity, FRAME_SECONDS);
                value = savedValue;
                velocity = first[1];
            }
            double[] next = propagate(damping, c, wd, value, velocity, FRAME_SECONDS);
            value = next[0];
            velocity = next[1];
            if (!Double.isFinite(value) || !Double.isFinite(velocity)) {
                return MAX_FRAMES;
            }
            // 实际属性的误差/速度 = 幅度 * 归一化误差/速度。
            if (Math.abs(amplitude * (1.0d - value)) < valueThreshold
                    && Math.abs(amplitude * velocity) < velocityThreshold) {
                return frame;
            }
        }
        return MAX_FRAMES;
    }

    /**
     * Folme -2 StepPhysics 插值器。每个动画实例持有自己的 (value, velocity)，通过
     * TimeInterpolator.getInterpolation(fraction) 按真实 dt 推进解析传播；fraction>=1 时 snap 到 1。
     */
    static final class Spring implements TimeInterpolator {
        final float damping;
        final float response;
        private final long mDurationMs;
        private final double mC;
        private final double mWd;
        private double mValue;
        private double mVelocity;
        private float mLastFraction;
        private int mFrameCount;
        private boolean mStarted;

        Spring(float damping, float response, long durationMs) {
            this.damping = damping;
            this.response = response;
            this.mDurationMs = durationMs;
            double w0 = 2.0d * Math.PI / response;
            this.mC = 2.0d * w0 * damping;
            if (damping >= 0.0d && damping < 1.0d) {
                this.mWd = Math.sqrt(1.0d - damping * damping) * w0;
            } else if (damping > 1.0d) {
                this.mWd = Math.sqrt(damping * damping - 1.0d) * w0;
            } else {
                this.mWd = 0.0d;
            }
        }

        /** 真实 Folme 平衡时长（毫秒），供 ValueAnimator/ViewPropertyAnimator.setDuration。 */
        public long durationMs() {
            return mDurationMs;
        }

        public float getDamping() { return damping; }

        public float getResponse() { return response; }

        @Override
        public float getInterpolation(float fraction) {
            if (!mStarted || fraction < mLastFraction) {
                mStarted = true;
                mValue = 0.0d;
                mVelocity = 0.0d;
                mLastFraction = 0.0f;
                mFrameCount = 0;
            }
            if (fraction >= 1.0f) {
                mLastFraction = 1.0f;
                // FolmeCore.setFinishValue: style==-2 时结束时直接置为 targetValue (=1.0 normalized)
                mValue = 1.0d;
                mVelocity = 0.0d;
                return 1.0f;
            }
            if (fraction < 0.0f) fraction = 0.0f;
            double dt = (fraction - mLastFraction) * (mDurationMs / 1000.0d);
            mLastFraction = fraction;
            if (dt > 0.0d) {
                // FolmeEngine MAX_DELTA：单帧 dt 封顶 16.666666ms。
                if (dt > MAX_DELTA_SECONDS) dt = MAX_DELTA_SECONDS;
                mFrameCount++;
                if (mFrameCount == 1) {
                    // FolmeCore 的 frameCount==1 双更新 quirk（只保留第一次更新的 velocity）。
                    double savedValue = mValue;
                    double[] first = propagate(damping, mC, mWd, mValue, mVelocity, dt);
                    mValue = savedValue;
                    mVelocity = first[1];
                }
                double[] next = propagate(damping, mC, mWd, mValue, mVelocity, dt);
                mValue = next[0];
                mVelocity = next[1];
                if (!Double.isFinite(mValue) || !Double.isFinite(mVelocity)) {
                    mValue = 1.0d;
                    mVelocity = 0.0d;
                }
            }
            return (float) mValue;
        }
    }
}
