package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.TextView;

/** HyperOS 设置风格的基础控件。整个 App 使用深色背景 + 大圆角卡片 + 蓝色主操作。 */
final class UiKit {
    // 主题色在 configure(Context) 中按系统深色/浅色模式刷新：深色=黑底灰卡片，浅色=白底浅灰卡片。
    static int BG = 0xFF000000;
    static int CARD = 0xFF1F1F1F;
    static int CARD_ELEV = 0xFF2A2A2A;
    static int TEXT = 0xFFF5F5F5;
    static int SUB = 0xFFA8A8A8;
    static int ACCENT = 0xFF4A90FF;
    static int GREEN = SUB;
    static int RED = SUB;
    static int AMBER = SUB;
    static int DIVIDER = 0x1FFFFFFF;
    static int SWITCH_OFF = 0x33FFFFFF;
    static int DISABLED_BG = 0xFF2A2A2A;
    static boolean DARK = true;

    static void configure(Context c) {
        boolean dark = true;
        try {
            dark = (c.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
        }
        DARK = dark;
        if (dark) {
            BG = 0xFF000000;
            CARD = 0xFF1F1F1F;
            CARD_ELEV = 0xFF2A2A2A;
            TEXT = 0xFFF5F5F5;
            SUB = 0xFFA8A8A8;
            DIVIDER = 0x1FFFFFFF;
            SWITCH_OFF = 0x33FFFFFF;
            DISABLED_BG = 0xFF2A2A2A;
            ACCENT = 0xFF4A90FF;
            GREEN = 0xFF2FB45B;
            AMBER = 0xFFD19A2A;
            RED = 0xFFD9534F;
        } else {
            // Miuix/HyperOS 浅色：浅灰页面背景 + 白色卡片，卡片内的输入框/图标底用更浅的灰。
            BG = 0xFFF5F5F5;
            CARD = 0xFFFFFFFF;
            CARD_ELEV = 0xFFECECEC;
            TEXT = 0xFF111111;
            SUB = 0xFF707070;
            DIVIDER = 0x18000000;
            SWITCH_OFF = 0x33000000;
            DISABLED_BG = 0xFFE5E5E5;
            ACCENT = 0xFF2F7EF7;
            GREEN = 0xFF2FB45B;
            AMBER = 0xFFC38A19;
            RED = 0xFFD9534F;
        }
    }

    private UiKit() {
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable round(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static GradientDrawable roundStroke(int color, int strokeColor, float strokeDp,
                                        float radiusDp, Context c) {
        GradientDrawable g = round(color, radiusDp, c);
        g.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        return g;
    }

    static int alpha(int color, float alpha) {
        return Color.argb(Math.round(alpha * 255f), Color.red(color), Color.green(color), Color.blue(color));
    }

    static TextView tv(Context c, CharSequence text, float sp, int color, boolean bold) {
        TextView v = new TextView(c);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        v.setIncludeFontPadding(false);
        if (bold) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return v;
    }

    static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout hbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = vbox(c);
        l.setBackground(round(CARD, 24f, c));
        int p = dp(c, 18);
        l.setPadding(p, dp(c, 6), p, dp(c, 6));
        l.setClipToOutline(true);
        return l;
    }

    static TextView sectionLabel(Context c, String text) {
        TextView v = tv(c, text, 13f, SUB, true);
        v.setPadding(dp(c, 8), dp(c, 14), 0, dp(c, 7));
        return v;
    }

    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(DIVIDER);
        return v;
    }

    static View spacer(Context c, int heightDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, heightDp)));
        return v;
    }

    static TextView button(Context c, String text, boolean primary, boolean enabled) {
        TextView b = tv(c, text, 16f, enabled ? (primary ? 0xFFFFFFFF : TEXT) : SUB, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 52));
        b.setPadding(dp(c, 18), dp(c, 13), dp(c, 18), dp(c, 13));
        b.setBackground(primary
                ? round(enabled ? ACCENT : DISABLED_BG, 26f, c)
                : roundStroke(enabled ? CARD_ELEV : DISABLED_BG, DIVIDER, 1f, 26f, c));
        b.setClickable(enabled);
        b.setFocusable(enabled);
        b.setEnabled(enabled);
        return b;
    }

    static TextView badge(Context c, String text, int color) {
        boolean neutral = color == SUB || color == TEXT;
        TextView v = tv(c, text, 11f, neutral ? SUB : 0xFFFFFFFF, true);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(c, 9), dp(c, 5), dp(c, 9), dp(c, 5));
        v.setBackground(round(neutral ? alpha(SUB, 0.15f) : color, 12f, c));
        return v;
    }

    /** 左侧 36dp 圆角图标底 + 中间标题/副标题 + 右侧尾随控件/状态。 */
    static LinearLayout row(Context c, String glyph, String title, String subtitle,
                            View trailing, boolean clickable) {
        LinearLayout row = hbox(c);
        row.setPadding(0, dp(c, 12), 0, dp(c, 12));
        row.setMinimumHeight(dp(c, 62));
        if (glyph != null) {
            TextView icon = tv(c, glyph, 16f, TEXT, true);
            icon.setGravity(Gravity.CENTER);
            icon.setBackground(round(CARD_ELEV, 12f, c));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36));
            row.addView(icon, ilp);
        }
        LinearLayout texts = vbox(c);
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ttlp.leftMargin = glyph == null ? 0 : dp(c, 13);
        TextView t = tv(c, title, 15.5f, TEXT, true);
        texts.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = tv(c, subtitle, 12f, SUB, false);
            s.setPadding(0, dp(c, 4), 0, 0);
            s.setLineSpacing(0f, 1.15f);
            texts.addView(s, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        row.addView(texts, ttlp);
        if (trailing != null) {
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.leftMargin = dp(c, 12);
            row.addView(trailing, trlp);
        }
        if (clickable) {
            row.setClickable(true);
            row.setFocusable(true);
        }
        return row;
    }

    /** 与 row 相同，但左侧是自绘矢量图标（居中在 36dp 圆角方框中）。 */
    static LinearLayout rowWithIcon(Context c, View iconView, String title, String subtitle,
                                    View trailing, boolean clickable) {
        LinearLayout row = hbox(c);
        row.setPadding(0, dp(c, 12), 0, dp(c, 12));
        row.setMinimumHeight(dp(c, 62));
        FrameLayout iconBox = new FrameLayout(c);
        iconBox.setBackground(round(CARD_ELEV, 12f, c));
        FrameLayout.LayoutParams icp = new FrameLayout.LayoutParams(dp(c, 22), dp(c, 22));
        icp.gravity = Gravity.CENTER;
        iconBox.addView(iconView, icp);
        row.addView(iconBox, new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36)));

        LinearLayout texts = vbox(c);
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ttlp.leftMargin = dp(c, 13);
        TextView t = tv(c, title, 15.5f, TEXT, true);
        texts.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = tv(c, subtitle, 12f, SUB, false);
            s.setPadding(0, dp(c, 4), 0, 0);
            s.setLineSpacing(0f, 1.15f);
            texts.addView(s, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        row.addView(texts, ttlp);
        if (trailing != null) {
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.leftMargin = dp(c, 12);
            row.addView(trailing, trlp);
        }
        if (clickable) {
            row.setClickable(true);
            row.setFocusable(true);
        }
        return row;
    }

    static void addDivider(LinearLayout card, Context c) {
        View d = divider(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.5f)));
        lp.leftMargin = dp(c, 49);
        card.addView(d, lp);
    }
}
