package com.yxtomasz.mergeshade;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Port of com.android.systemui.statusbar.notification.MessagingLayoutTransformState
 * (smali_sysui2 / MessagingLayoutTransformState.smali).
 *
 * 消息气泡的展开/收起 morph 专用 TransformState：按 MessagingGroup 的 compatibility
 * 做配对，同一组内再按消息顺序逐条 transformView（淡入/淡出 + 共享 view 的几何变换）。
 * 所有 com.android.internal.widget.* 类型都只能反射访问（SDK 里没有这些类）。
 */
final class MessagingLayoutTransformState extends TransformState {

    static final TransformStatePool<MessagingLayoutTransformState> sInstancePool =
            new TransformStatePool<>(40);

    final HashMap<Object, Object> mGroupMap = new HashMap<>();

    Object mMessagingLayout;

    float mRelativeTranslationOffset;

    private static final HashMap<String, Method> METHOD_CACHE = new HashMap<>();

    static MessagingLayoutTransformState obtain() {
        MessagingLayoutTransformState s = sInstancePool.acquire();
        if (s == null) s = new MessagingLayoutTransformState();
        return s;
    }

    // ---------------------------------------------------------------- reflection helpers

    private static Object invoke(Object o, String name, Object... args) {
        if (o == null) return null;
        try {
            Class<?> c = o.getClass();
            String key = c.getName() + '#' + name + '/' + args.length;
            Method m = METHOD_CACHE.get(key);
            if (m == null) {
                for (Class<?> q = c; q != null && m == null; q = q.getSuperclass()) {
                    try {
                        m = q.getDeclaredMethod(name, argTypes(args));
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                if (m == null) {
                    for (Method cand : c.getMethods()) {
                        if (cand.getName().equals(name) && cand.getParameterCount() == args.length) {
                            m = cand;
                            break;
                        }
                    }
                }
                if (m == null) return null;
                m.setAccessible(true);
                METHOD_CACHE.put(key, m);
            }
            return m.invoke(o, args);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Class<?>[] argTypes(Object[] args) {
        Class<?>[] t = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof Boolean) t[i] = boolean.class;
            else if (a instanceof Integer) t[i] = int.class;
            else if (a instanceof Float) t[i] = float.class;
            else if (a == null) t[i] = Object.class;
            else t[i] = a.getClass();
        }
        return t;
    }

    private static Object call(Object o, String name) {
        return invoke(o, name);
    }

    private static boolean callBool(Object o, String name) {
        Object r = call(o, name);
        return Boolean.TRUE.equals(r);
    }

    private static int callInt(Object o, String name) {
        Object r = call(o, name);
        return r instanceof Number ? ((Number) r).intValue() : 0;
    }

    private static View viewOf(Object o) {
        return o instanceof View ? (View) o : null;
    }

    // ---------------------------------------------------------------- static helpers

    static ArrayList filterHiddenGroups(ArrayList groups) {
        ArrayList out = new ArrayList(groups);
        for (int i = 0; i < out.size(); i++) {
            if (isGone(viewOf(out.get(i)))) {
                out.remove(i);
                i--;
            }
        }
        return out;
    }

    static boolean isGone(View v) {
        if (v == null) return true;
        if (v.getVisibility() == View.GONE) return true;
        if (v.getParent() == null) return true;
        if (v.getWidth() == 0) return true;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.getClass().getName().contains("MessagingLinearLayout$LayoutParams")) {
            try {
                return lp.getClass().getField("hide").getBoolean(lp);
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    /** 原 appear(float, View)：用 createFrom(view, mTransformInfo) 做 appear。 */
    void appearView(float amount, View v) {
        if (v == null || v.getVisibility() == View.GONE) return;
        TransformState s = TransformState.createFrom(v, mTransformInfo);
        if (s != null) {
            s.appear(amount, null);
            s.recycle();
        }
    }

    /** 原 disappear(float, View)。 */
    void disappearView(float amount, View v) {
        if (v == null || v.getVisibility() == View.GONE) return;
        TransformState s = TransformState.createFrom(v, mTransformInfo);
        if (s != null) {
            s.disappear(amount, null);
            s.recycle();
        }
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void initFrom(View view, ViewTransformationHelperLite transformInfo) {
        super.initFrom(view, transformInfo);
        if (view != null && view.getClass().getName().endsWith("MessagingLinearLayout")) {
            mMessagingLayout = call(view, "getMessagingLayout");
            if (view.getContext() != null) {
                mRelativeTranslationOffset =
                        view.getContext().getResources().getDisplayMetrics().density * 8.0f;
            }
        }
    }

    @Override
    public void prepareFadeIn() {
        resetTransformedView();
        setVisible(true, false);
    }

    @Override
    public void reset() {
        super.reset();
        mMessagingLayout = null;
    }

    @Override
    public void recycle() {
        super.recycle();
        mGroupMap.clear();
        sInstancePool.release(this);
    }

    @Override
    public void resetTransformedView() {
        super.resetTransformedView();
        if (mMessagingLayout == null) return;
        ArrayList groups = (ArrayList) call(mMessagingLayout, "getMessagingGroups");
        if (groups == null) return;
        for (int i = 0; i < groups.size(); i++) {
            Object g = groups.get(i);
            View gv = viewOf(g);
            if (!isGone(gv)) {
                ViewGroup container = (ViewGroup) call(g, "getMessageContainer");
                if (container != null) {
                    for (int j = 0; j < container.getChildCount(); j++) {
                        View child = container.getChildAt(j);
                        if (isGone(child)) continue;
                        TransformState s = TransformState.createFrom(child, mTransformInfo);
                        if (s != null) {
                            s.resetTransformedView();
                            s.recycle();
                        }
                        TransformState.setClippingDeactivated(child, false);
                    }
                }
                View avatar = viewOf(call(g, "getAvatar"));
                TransformState s = TransformState.createFrom(avatar, mTransformInfo);
                if (s != null) {
                    s.resetTransformedView();
                    s.recycle();
                }
                TextView sender = (TextView) call(g, "getSenderView");
                s = TransformState.createFrom(sender, mTransformInfo);
                if (s != null) {
                    s.resetTransformedView();
                    s.recycle();
                }
                View isolated = viewOf(call(g, "getIsolatedMessage"));
                if (isolated != null) {
                    s = TransformState.createFrom(isolated, mTransformInfo);
                    if (s != null) {
                        s.resetTransformedView();
                        s.recycle();
                    }
                }
                TransformState.setClippingDeactivated(avatar, false);
                TransformState.setClippingDeactivated(sender, false);
                gv.setTranslationY(0f);
                if (container != null) container.setTranslationY(0f);
                if (sender != null) sender.setTranslationY(0f);
            }
            invoke(g, "setClippingDisabled", false);
            invoke(g, "updateClipRect");
        }
        invoke(mMessagingLayout, "setMessagingClippingDisabled", false);
    }

    void setVisibleView(View v, boolean visible, boolean force) {
        if (isGone(v) || MessagingPropertyAnimatorPort.isAnimatingAlpha(v)) return;
        TransformState s = TransformState.createFrom(v, mTransformInfo);
        if (s != null) {
            s.setVisible(visible, force);
            s.recycle();
        }
    }

    @Override
    public void setVisible(boolean visible, boolean force) {
        super.setVisible(visible, force);
        resetTransformedView();
        ArrayList groups = (ArrayList) call(mMessagingLayout, "getMessagingGroups");
        if (groups == null) return;
        for (int i = 0; i < groups.size(); i++) {
            Object g = groups.get(i);
            if (isGone(viewOf(g))) continue;
            ViewGroup container = (ViewGroup) call(g, "getMessageContainer");
            if (container != null) {
                for (int j = 0; j < container.getChildCount(); j++) {
                    setVisibleView(container.getChildAt(j), visible, force);
                }
            }
            setVisibleView(viewOf(call(g, "getAvatar")), visible, force);
            setVisibleView(viewOf(call(g, "getSenderView")), visible, force);
            View isolated = viewOf(call(g, "getIsolatedMessage"));
            if (isolated != null) setVisibleView(isolated, visible, force);
        }
    }

    // ---------------------------------------------------------------- transformView

    /** smali 583-738. 返回 viewA 与 viewB 的 laid-out Y 差（用于下一帧的偏移）。 */
    int transformView(float amount, boolean fromDirection, View viewA, View viewB,
                      boolean p5, boolean p6) {
        TransformState stateA = TransformState.createFrom(viewA, mTransformInfo);
        if (stateA == null) return 0;
        if (p6) stateA.mDefaultInterpolator = new android.view.animation.LinearInterpolator();
        stateA.mSameAsAny = p5 && !isGone(viewB);
        int result = 0;
        if (fromDirection) {
            if (viewB != null) {
                TransformState stateB = TransformState.createFrom(viewB, mTransformInfo);
                if (!isGone(viewB)) {
                    stateA.transformViewTo(stateB, amount);
                } else {
                    if (!isGone(viewA)) stateA.disappear(amount, null);
                    stateA.transformViewTo(stateB, 0x10, null, amount);
                }
                if (stateB != null) {
                    result = stateA.getLaidOutLocationOnScreen()[1]
                            - stateB.getLaidOutLocationOnScreen()[1];
                    stateB.recycle();
                }
            } else {
                if (!isGone(viewA)) stateA.disappear(amount, null);
            }
        } else {
            if (viewB != null) {
                TransformState stateB = TransformState.createFrom(viewB, mTransformInfo);
                if (!isGone(viewB)) {
                    stateA.transformViewFrom(stateB, amount);
                } else {
                    if (!isGone(viewA)) stateA.appear(amount, null);
                    stateA.transformViewFrom(stateB, 0x10, null, amount);
                }
                if (stateB != null) {
                    result = stateA.getLaidOutLocationOnScreen()[1]
                            - stateB.getLaidOutLocationOnScreen()[1];
                    stateB.recycle();
                }
            } else {
                stateA.appear(amount, null);
            }
        }
        stateA.recycle();
        return result;
    }

    // ---------------------------------------------------------------- entry points

    @Override
    public void transformViewFrom(TransformState otherState, float transformationAmount) {
        if (otherState instanceof MessagingLayoutTransformState) {
            transformViewInternal((MessagingLayoutTransformState) otherState,
                    transformationAmount, false);
            return;
        }
        super.transformViewFrom(otherState, transformationAmount);
    }

    @Override
    public boolean transformViewTo(TransformState otherState, float transformationAmount) {
        if (otherState instanceof MessagingLayoutTransformState) {
            transformViewInternal((MessagingLayoutTransformState) otherState,
                    transformationAmount, true);
            return true;
        }
        return super.transformViewTo(otherState, transformationAmount);
    }

    private static boolean isEllipsized(TextView tv) {
        if (tv == null) return false;
        android.text.Layout l = tv.getLayout();
        if (l == null) return false;
        int lines = l.getLineCount();
        if (lines <= 0) return false;
        return l.getEllipsisCount(lines - 1) > 0;
    }

    // ---------------------------------------------------------------- huge transformViewInternal

    private void transformViewInternal(MessagingLayoutTransformState other,
                                       float amount, boolean p3) {
        ensureVisible();
        ArrayList groupsA = filterHiddenGroups(
                (ArrayList) call(mMessagingLayout, "getMessagingGroups"));
        ArrayList groupsB = filterHiddenGroups(
                (ArrayList) call(other.mMessagingLayout, "getMessagingGroups"));
        mGroupMap.clear();

        int lastBound = Integer.MAX_VALUE;
        for (int i = groupsA.size() - 1; i >= 0; i--) {
            Object groupA = groupsA.get(i);
            int start = Math.min(groupsB.size(), lastBound) - 1;
            Object best = null;
            int bestScore = 0;
            for (int k = start; k >= 0; k--) {
                Object groupB = groupsB.get(k);
                int score = scoreOf(groupA, groupB);
                if (score > bestScore) {
                    lastBound = k;
                    best = groupB;
                    bestScore = score;
                }
            }
            if (best != null) mGroupMap.put(groupA, best);
        }

        Object v14 = null; // first matched group (for the unmatched branch translation baseline)
        float v15 = 0f;
        boolean v8 = true;

        for (int v13 = groupsA.size() - 1; v13 >= 0; v13--) {
            Object v1 = groupsA.get(v13); // group a
            Object v16 = mGroupMap.get(v1); // matched group b

            if (!isGone(viewOf(v1))) {
                if (v16 != null) {
                    Object anim = mTransformInfo == null ? null
                            : mTransformInfo.mViewTransformationAnimation;
                    boolean animRunning = anim instanceof android.animation.ValueAnimator
                            && ((android.animation.ValueAnimator) anim).isRunning();
                    boolean v6 = call(v16, "getIsolatedMessage") == null && !animRunning;

                    TextView senderA = (TextView) call(v1, "getSenderView");
                    TextView senderB = (TextView) call(v16, "getSenderView");
                    boolean ellipsisDiff = isEllipsized(senderA) != isEllipsized(senderB);

                    transformView(amount, p3, senderA, senderB, !ellipsisDiff, v6);

                    View avatarA = viewOf(call(v1, "getAvatar"));
                    View avatarB = viewOf(call(v16, "getAvatar"));
                    int avatarOffset = transformView(amount, p3, avatarA, avatarB, true, v6);

                    List msgsA = (List) call(v1, "getMessages");
                    List msgsB = (List) call(v16, "getMessages");
                    boolean v19 = true;
                    float v18 = 0f;
                    float v12 = 0f;

                    for (int v2 = 0; v2 < msgsA.size(); v2++) {
                        Object msgA = msgsA.get(msgsA.size() - 1 - v2);
                        View v4 = viewOf(call(msgA, "getView"));
                        if (isGone(v4)) continue;
                        View v5 = null;
                        int k = msgsB.size() - 1 - v2;
                        if (k >= 0) {
                            Object msgB = msgsB.get(k);
                            View vb = viewOf(call(msgB, "getView"));
                            if (!isGone(vb)) v5 = vb;
                        }

                        float v1f;
                        View v3view = v4;
                        if (v5 == null && v18 < v12) {
                            float f = (v4.getTop() + v4.getHeight() + v18) / (float) v4.getHeight();
                            f = Math.min(1.0f, f);
                            f = Math.max(0f, f);
                            if (p3) f = 1.0f - f;
                            v1f = f;
                            v12 = avatarOffset;
                        } else {
                            v1f = amount;
                            v12 = avatarOffset;
                        }
                        // viewB for transformView is v5 in this scope; viewA is v4
                        int v5r = transformView(v1f, p3, v4, v5, false, v6);

                        boolean v2b = call(v16, "getIsolatedMessage") == v5;
                        if (v1f == 0f) {
                            if (v2b || callBool(v16, "isSingleLine")) {
                                invoke(v1, "setClippingDisabled", true);
                                invoke(mMessagingLayout, "setMessagingClippingDisabled", true);
                            }
                        }

                        if (v5 == null) {
                            if (v19) v18 = senderA.getTranslationY();
                            float v2f = v18;
                            v3view.setTranslationY(v2f);
                            TransformState.setClippingDeactivated(v3view, true);
                            v18 = v2f;
                        } else if (call(v1, "getIsolatedMessage") != v3view && !v2b) {
                            if (p3) v18 = v5.getTranslationY() - (float) v5r;
                            else v18 = v3view.getTranslationY();
                        }
                        v19 = false;
                        v12 = 0f;
                    }

                    v12 = avatarOffset;
                    invoke(v1, "updateClipRect");
                    if (v14 == null) {
                        if (p3) v15 = ((View) call(v16, "getAvatar")).getTranslationY() - v12;
                        else v15 = ((View) call(v1, "getAvatar")).getTranslationY();
                        v14 = v1;
                    }
                    v8 = true;
                } else {
                    // ---- 没有配对 group：新组整体淡入 / 旧组淡出 ----
                    float v1f;
                    if (v14 != null) {
                        v1f = mRelativeTranslationOffset;
                        if (p3) v1f *= amount;
                        else v1f *= (1.0f - amount);
                        TextView senderA = (TextView) call(v1, "getSenderView");
                        if (senderA.getVisibility() != View.GONE) v1f *= 0.5f;
                        ViewGroup container = (ViewGroup) call(v1, "getMessageContainer");
                        if (container != null) container.setTranslationY(v1f);
                        senderA.setTranslationY(v1f);
                        viewOf(v1).setTranslationY(0.9f * v15);

                        float top = viewOf(v1).getTop() + v15;
                        Object anim2 = mTransformInfo == null ? null
                                : mTransformInfo.mViewTransformationAnimation;
                        boolean running = anim2 instanceof android.animation.ValueAnimator
                                && ((android.animation.ValueAnimator) anim2).isRunning();
                        float d;
                        float denom;
                        if (running) {
                            d = -(viewOf(v1).getHeight() * 0.75f);
                            top -= d;
                            denom = Math.abs(d) + viewOf(v1).getTop();
                        } else {
                            d = -(viewOf(v1).getHeight() * 0.5f);
                            top -= d;
                            denom = Math.abs(d);
                        }
                        v1f = Math.min(1.0f, top / denom);
                        v1f = Math.max(0f, v1f);
                        if (p3) v1f = 1.0f - v1f;
                    } else {
                        v1f = amount;
                    }

                    ViewGroup container = (ViewGroup) call(v1, "getMessageContainer");
                    if (p3) {
                        if (container != null) {
                            for (int j = 0; j < container.getChildCount(); j++) {
                                View child = container.getChildAt(j);
                                if (isGone(child)) continue;
                                disappearView(v1f, child);
                                TransformState.setClippingDeactivated(child, true);
                            }
                        }
                        disappearView(v1f, viewOf(call(v1, "getAvatar")));
                        disappearView(v1f, viewOf(call(v1, "getSenderView")));
                        disappearView(v1f, viewOf(call(v1, "getIsolatedMessage")));
                        TransformState.setClippingDeactivated(
                                viewOf(call(v1, "getSenderView")), true);
                        TransformState.setClippingDeactivated(
                                viewOf(call(v1, "getAvatar")), true);
                    } else {
                        if (container != null) {
                            for (int j = 0; j < container.getChildCount(); j++) {
                                View child = container.getChildAt(j);
                                if (isGone(child)) continue;
                                appearView(v1f, child);
                                TransformState.setClippingDeactivated(child, true);
                            }
                        }
                        appearView(v1f, viewOf(call(v1, "getAvatar")));
                        appearView(v1f, viewOf(call(v1, "getSenderView")));
                        appearView(v1f, viewOf(call(v1, "getIsolatedMessage")));
                        TransformState.setClippingDeactivated(
                                viewOf(call(v1, "getSenderView")), true);
                        TransformState.setClippingDeactivated(
                                viewOf(call(v1, "getAvatar")), true);
                    }
                    v8 = true;
                }
            } else {
                v8 = true;
            }
        }
    }

    private static int scoreOf(Object groupA, Object groupB) {
        try {
            Object r = invoke(groupA, "calculateGroupCompatibility", groupB);
            return r instanceof Number ? ((Number) r).intValue() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

}
