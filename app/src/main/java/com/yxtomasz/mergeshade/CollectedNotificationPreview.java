package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;

/** Blank collapsed preview slot for the module-owned collected-notification group. */
final class CollectedNotificationPreview extends View {
    private final int height;

    CollectedNotificationPreview(Context context, int height) {
        super(context);
        this.height = Math.max(1, height);
        setClickable(true);
        setFocusable(false);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = resolveSize(getSuggestedMinimumWidth(), widthSpec);
        setMeasuredDimension(width, resolveSize(height, heightSpec));
    }
}
