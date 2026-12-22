package com.yxtomasz.mergeshade;

import android.text.Layout;
import android.text.Spanned;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

/**
 * 从原生 com.android.systemui.statusbar.notification.TextViewTransformState 搬入。
 * 纯文本相同/省略号/换行判断用于后续 TransformState.transformViewTo/From 的 sameAs 分支。
 */
final class TextViewTransformState extends TransformState {
    /** 原生 TextViewTransformState.sInstancePool。 */
    static final TransformStatePool<TextViewTransformState> sInstancePool =
            new TransformStatePool<>(40);

    TextView mText;

    @Override
    public void initFrom(View view, ViewTransformationHelperLite transformInfo) {
        super.initFrom(view, transformInfo);
        mText = (TextView) view;
    }

    @Override
    public void recycle() {
        super.recycle();
        if (getClass() == TextViewTransformState.class) {
            sInstancePool.release(this);
        }
    }

    @Override
    public void reset() {
        super.reset();
        mText = null;
    }

    @Override
    public int getContentHeight() {
        return mText.getLineHeight();
    }

    @Override
    public int getContentWidth() {
        Layout layout = mText.getLayout();
        return layout != null ? (int) layout.getLineWidth(0) : mTransformedView.getWidth();
    }

    public int getEllipsisCount() {
        Layout layout = mText.getLayout();
        if (layout == null || layout.getLineCount() <= 0) return 0;
        return layout.getEllipsisCount(0);
    }

    @Override
    public boolean sameAs(TransformState other) {
        if (mSameAsAny) return true;
        if (!(other instanceof TextViewTransformState)) return false;
        TextViewTransformState t = (TextViewTransformState) other;
        if (!TextUtils.equals(t.mText.getText(), mText.getText())) return false;
        if (getEllipsisCount() != t.getEllipsisCount()) return false;
        if (mText.getLineCount() != t.mText.getLineCount()) return false;
        boolean z = mText instanceof Spanned;
        if (z != (t.mText instanceof Spanned)) return false;
        if (!z) return true;
        Spanned a = (Spanned) mText;
        Spanned b = (Spanned) t.mText;
        Object[] sa = a.getSpans(0, a.length(), Object.class);
        Object[] sb = b.getSpans(0, b.length(), Object.class);
        if (sa.length != sb.length) return false;
        for (int i = 0; i < sa.length; i++) {
            Object x = sa[i], y = sb[i];
            if (!x.getClass().equals(y.getClass())
                    || a.getSpanStart(x) != b.getSpanStart(y)
                    || a.getSpanEnd(x) != b.getSpanEnd(y)) return false;
        }
        return true;
    }

    @Override
    public boolean transformScale(TransformState other) {
        if (!(other instanceof TextViewTransformState)) return false;
        TextViewTransformState t = (TextViewTransformState) other;
        int lineCount = mText.getLineCount();
        return TextUtils.equals(mText.getText(), t.mText.getText())
                && lineCount == 1
                && lineCount == t.mText.getLineCount()
                && getEllipsisCount() == t.getEllipsisCount()
                && mText.getLineHeight() != t.mText.getLineHeight();
    }
}
