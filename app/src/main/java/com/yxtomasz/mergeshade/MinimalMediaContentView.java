package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Content-only body for the minimal media style. The enclosing TreeRow owns
 * background, glass, roundness, clipping and all touch/gesture behavior; this
 * view only lays out the app icon, title/body and custom action buttons.
 */
final class MinimalMediaContentView extends LinearLayout {
    interface ActionViewFactory {
        View create(DataStore.Item.ActionInfo action);
    }

    MinimalMediaContentView(Context context) {
        super(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);
        setPadding(dp(14), dp(8), dp(18), dp(8));
        // Match the shortest normal/progress notification card (~188px on
        // this window) instead of the old compact minimal-only height.
        setMinimumHeight(dp(73));
        setBackground(null);
        setClickable(false);
        setFocusable(false);
    }

    void bind(DataStore.Item item, View leadingIcon,
              java.util.List<DataStore.Item.ActionInfo> actions,
              ActionViewFactory factory) {
        removeAllViews();
        if (leadingIcon != null) {
            addView(leadingIcon, new LayoutParams(dp(40), dp(40)));
        }
        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(VERTICAL);
        texts.setPadding(dp(13), 0, 0, 0);
        TextView title = new TextView(getContext());
        title.setText(item == null || item.title == null ? "" : item.title);
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        TextView body = new TextView(getContext());
        body.setText(item == null || item.text == null ? "" : item.text);
        body.setTextColor(0xE6FFFFFF);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        body.setMaxLines(2);
        body.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams bodyParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bodyParams.topMargin = dp(2);
        texts.addView(body, bodyParams);
        addView(texts, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        if (actions == null || actions.isEmpty()) return;
        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setOrientation(HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttons.setPadding(dp(4), 0, 0, 0);
        for (DataStore.Item.ActionInfo action : actions) {
            View button = factory == null ? null : factory.create(action);
            if (button == null) continue;
            LayoutParams lp = new LayoutParams(dp(48), dp(48));
            if (buttons.getChildCount() > 0) lp.leftMargin = dp(4);
            buttons.addView(button, lp);
        }
        if (buttons.getChildCount() > 0) addView(buttons);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
