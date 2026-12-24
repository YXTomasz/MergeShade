package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Draws the real Notifications' background view behind module-owned content.
 * The native NotificationBackgroundView is cloned by NativeRowStatePort; this
 * container only supplies the missing parent bounds, because the original
 * native background remains attached to the native ExpandableNotificationRow.
 */
final class NativeRowBackgroundPort extends FrameLayout {
    final View background;
    final View content;

    NativeRowBackgroundPort(Context context, View background, View content) {
        super(context);
        this.background = background;
        this.content = content;
        addView(background, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        setClipChildren(true);
    }

    /** Drive the same NotificationBackgroundView.mActualHeight field as the native row. */
    void setNativeActualHeight(int height) {
        try {
            background.getClass().getMethod("setActualHeight", int.class)
                    .invoke(background, Math.max(0, height));
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    int nativeActualHeight() {
        try {
            Object value = background.getClass().getMethod("getActualHeight").invoke(background);
            if (value instanceof Number) return ((Number) value).intValue();
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        return background.getHeight();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int widthMode = MeasureSpec.getMode(widthSpec);
        int childWidth = MeasureSpec.makeMeasureSpec(width,
                widthMode == MeasureSpec.EXACTLY ? MeasureSpec.EXACTLY : MeasureSpec.AT_MOST);
        content.measure(childWidth, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int height = Math.max(content.getMeasuredHeight(), getSuggestedMinimumHeight());
        background.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        int measuredWidth = Math.max(width, content.getMeasuredWidth());
        setMeasuredDimension(resolveSize(measuredWidth, widthSpec), resolveSize(height, heightSpec));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        background.layout(0, 0, width, height);
        content.layout(0, 0, width, height);
    }
}
