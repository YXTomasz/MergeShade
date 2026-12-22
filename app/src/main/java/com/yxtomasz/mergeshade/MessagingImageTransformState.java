package com.yxtomasz.mergeshade;

import android.view.View;

import java.lang.reflect.Method;

/**
 * Port of com.android.systemui.statusbar.notification.MessagingImageTransformState
 * (smali_sysui2 / MessagingImageTransformState.smali)。
 *
 * MessagingImageMessage 的尺寸（actualWidth/actualHeight）随展开动画插值；
 * 其余几何变换继承 ImageTransformState。
 */
final class MessagingImageTransformState extends ImageTransformState {

    static final TransformStatePool<MessagingImageTransformState> sInstancePool =
            new TransformStatePool<>(40);

    private static final int START_ACTUAL_WIDTH = 0x7f0b0cb1;
    private static final int START_ACTUAL_HEIGHT = 0x7f0b0cb0;

    Object mImageMessage;

    static MessagingImageTransformState obtain() {
        MessagingImageTransformState s = sInstancePool.acquire();
        if (s == null) s = new MessagingImageTransformState();
        return s;
    }

    private static Object call(Object o, String name) {
        if (o == null) return null;
        try {
            Class<?> c = o.getClass();
            for (Method m : c.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    return m.invoke(o);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void callInt(Object o, String name, int value) {
        if (o == null) return;
        try {
            Class<?> c = o.getClass();
            for (Method m : c.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == int.class) {
                    m.setAccessible(true);
                    m.invoke(o, value);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static int intValue(Object o, String name) {
        Object r = call(o, name);
        return r instanceof Number ? ((Number) r).intValue() : 0;
    }

    private static boolean sameAsMessage(Object a, Object b) {
        if (a == null) return false;
        try {
            for (Method m : a.getClass().getMethods()) {
                if (m.getName().equals("sameAs") && m.getParameterCount() == 1) {
                    m.setAccessible(true);
                    Object r = m.invoke(a, b);
                    return r instanceof Boolean && (Boolean) r;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public void initFrom(View view, ViewTransformationHelperLite transformInfo) {
        super.initFrom(view, transformInfo);
        mImageMessage = view;
    }

    @Override
    public void recycle() {
        super.recycle();
        sInstancePool.release(this);
    }

    @Override
    public void reset() {
        super.reset();
        mImageMessage = null;
    }

    @Override
    public void resetTransformedView() {
        super.resetTransformedView();
        if (mImageMessage == null) return;
        callInt(mImageMessage, "setActualWidth", ((View) mImageMessage).getWidth());
        callInt(mImageMessage, "setActualHeight", ((View) mImageMessage).getHeight());
    }

    @Override
    public boolean sameAs(TransformState otherState) {
        if (super.sameAs(otherState)) return true;
        if (otherState instanceof MessagingImageTransformState) {
            return sameAsMessage(mImageMessage,
                    ((MessagingImageTransformState) otherState).mImageMessage);
        }
        return false;
    }

    @Override
    public boolean transformScale(TransformState otherState) {
        return false;
    }

    @Override
    public void transformViewFrom(TransformState otherState, int transformationFlags,
                                  ViewTransformationHelperLite.CustomTransformation customTransformation,
                                  float transformationAmount) {
        super.transformViewFrom(otherState, transformationFlags, customTransformation,
                transformationAmount);
        float interpolated = mDefaultInterpolator.getInterpolation(transformationAmount);
        if (otherState instanceof MessagingImageTransformState && sameAs(otherState)) {
            MessagingImageTransformState other = (MessagingImageTransformState) otherState;
            Object otherMessage = other.mImageMessage;
            if (transformationAmount == 0f) {
                mTransformedView.setTag(START_ACTUAL_WIDTH,
                        intValue(otherMessage, "getActualWidth"));
                mTransformedView.setTag(START_ACTUAL_HEIGHT,
                        intValue(otherMessage, "getActualHeight"));
            }
            Object startW = mTransformedView.getTag(START_ACTUAL_WIDTH);
            float fromW = startW instanceof Integer ? (Integer) startW : -1;
            int ownW = ((View) mImageMessage).getWidth();
            callInt(mImageMessage, "setActualWidth",
                    (int) TransformState.interpolate(fromW, ownW, interpolated));
            Object startH = mTransformedView.getTag(START_ACTUAL_HEIGHT);
            float fromH = startH instanceof Integer ? (Integer) startH : -1;
            int ownH = ((View) mImageMessage).getHeight();
            callInt(mImageMessage, "setActualHeight",
                    (int) TransformState.interpolate(fromH, ownH, interpolated));
        }
    }
}
