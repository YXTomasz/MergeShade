package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 复刻原生 ExpandableNotificationRow 的最小可运行子集（只放这条重写要用到的字段/方法）。
 * 原生是 FrameLayout 派生 + 内部 NotificationContentView；对应到这里用 ModalContentView。
 */
class ModalNotificationRow extends FrameLayout {
    private final ModalContentView mPrivateLayout;
    private boolean mUserExpanded;
    private boolean mExpandAnimationRunning;
    private int mActualHeight;
    private int mCollapsedHeight;
    private int mExpandedHeight;
    private boolean mIsRowInModalState;
    private NativeRowBackgroundPort mGlassBackground;
    private int mGlassLogW;
    private int mGlassLogH;
    /** 原生 miniBar 子 view（heads_up_mini_window_bar 的 R.id.mini_window_bar）及其 marginBottom。 */
    private View mMiniBar;
    private int mMiniBarMarginBottom;
    /** 原生 miniBar 布局里的 R.id.mini_window_icon（拖动拉伸时显示应用图标）。 */
    private ImageView mMiniWindowIcon;

    ModalNotificationRow(Context context) {
        super(context);
        mPrivateLayout = new ModalContentView(context);
        addView(mPrivateLayout, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        setClipChildren(true);
    }

    ModalContentView getPrivateLayout() { return mPrivateLayout; }

    void setCollapsedHeight(int h) { mCollapsedHeight = h; }
    void setExpandedHeight(int h) { mExpandedHeight = h; }
    int getCollapsedHeight() { return mCollapsedHeight; }
    int getMaxExpandHeight() { return mExpandedHeight; }

    /** 原 ExpandableNotificationRow.getIntrinsicHeight → getIntrinsicHeightAosp 的分支简化版。 */
    int getIntrinsicHeight() {
        if (mUserExpanded) return Math.max(mCollapsedHeight, mExpandedHeight);
        return mCollapsedHeight;
    }

    void setUserExpanded(boolean expanded) { mUserExpanded = expanded; }
    boolean isExpanded$1() { return mUserExpanded; }

    void setExpandAnimationRunning(boolean running) { mExpandAnimationRunning = running; }
    boolean isExpandAnimationRunning() { return mExpandAnimationRunning; }

    void setActualHeight(int h) {
        if (mActualHeight == h) return;
        mActualHeight = h;
        mPrivateLayout.setActualHeight(h);
        if (mGlassBackground != null) {
            mGlassBackground.setNativeActualHeight(h);
            MiGlassCardPort.updateHeight(mGlassBackground, h);
        }
        // 本工程的行是 FrameLayout（非原生 ExpandableNotificationRow 的完整 onMeasure/onLayout 链）。
        // 只靠子 View mActualHeight 时 row 的 WRAP_CONTENT 高度在部分布局轮次没有跟着缩；
        // 这里同步行自身的显式高度，保证 MODAL_ROW_ACTUAL_HEIGHT 的视觉结果等于 actualHeight。
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (lp != null && lp.height != h) {
            lp.height = h;
        }
        // 原生 ExpandableNotificationRow.setActualHeight → updateMiniBarTranslation：
        // miniBar translationY = actualHeight - mini_bar_marginBottom - miniBar.measuredHeight。
        if (mMiniBar != null) {
            int barH = mMiniBar.getMeasuredHeight();
            if (barH <= 0 && mMiniBar.getLayoutParams() != null) barH = mMiniBar.getLayoutParams().height;
            // 实测本工程 row 里原生 bar 的 layout top 不为 0（即使 LP gravity=TOP|LEFT），
            // 用 setY 设定“相对 row 的最终 y”才能稳定落在底部；setY 会自动换算 translationY。
            mMiniBar.setY(h - mMiniBarMarginBottom - barH);
        }
        requestLayout();
    }

    /** 由 Overlay 在 inflate 原生 heads_up_mini_window_bar 后绑定（第3项）。 */
    void setNativeMiniBarView(View bar, int marginBottomPx) {
        mMiniBar = bar;
        mMiniBarMarginBottom = marginBottomPx;
        if (bar != null) {
            int barH = bar.getMeasuredHeight();
            if (barH <= 0 && bar.getLayoutParams() != null) barH = bar.getLayoutParams().height;
            bar.setY(mActualHeight - marginBottomPx - barH);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (mGlassBackground != null) {
            int h = getActualHeight() > 0 ? getActualHeight() : getHeight();
            mGlassBackground.setNativeActualHeight(h);
            MiGlassCardPort.updateHeight(mGlassBackground, h);
            if (getWidth() > 0 && h > 0
                    && (mGlassLogW != getWidth() || mGlassLogH != h)) {
                mGlassLogW = getWidth();
                mGlassLogH = h;
                View bg = mGlassBackground.background;
                android.util.Log.i(MergeShadeModule.TAG, "modal glass bg state w=" + getWidth()
                        + " h=" + getHeight() + " actualH=" + h + " bg=" + bg.getWidth()
                        + "x" + bg.getHeight() + " bgActual=" + mGlassBackground.nativeActualHeight()
                        + " vis=" + bg.getVisibility() + " alpha=" + bg.getAlpha()
                        + " attached=" + bg.isAttachedToWindow() + " bgParent=" + bg.getParent());
            }
        }
        if (mMiniBar != null) {
            // FrameLayout 布局会把 miniBar 的 top 重新摆到一个奇怪的位置（实测 top=474，row 高 503，
            // 导致 getY=946 落在卡片外）。布局完再按原生的 updateMiniBarTranslation 公式把 Y 定回来。
            int barH = mMiniBar.getHeight();
            if (barH <= 0 && mMiniBar.getLayoutParams() != null) barH = mMiniBar.getLayoutParams().height;
            mMiniBar.setY(getActualHeight() - mMiniBarMarginBottom - barH);
        }
    }

    void setNativeMiniWindowIcon(ImageView icon) {
        mMiniWindowIcon = icon;
        if (icon != null) {
            icon.setVisibility(View.GONE);
            icon.setAlpha(0f);
        }
    }

    /**
     * 阶段 4 形变中持续跟踪 row 新宽高，让 mini-window 图标仍保持在卡片正中央。
     * 原生 applyMiniWindowExpandParams 只更新纵向 translationY；图标初始 leftMargin 按折叠时
     * row 宽度算，row 宽度变化时要补横向位移，否则宽/高同时变化时图标会偏在旧位置。
     */
    void centerMiniWindowIconForMorph(int newWidth, int newHeight, int startWidth) {
        if (mMiniWindowIcon == null) return;
        int ih = mMiniWindowIcon.getHeight();
        if (ih <= 0 && mMiniWindowIcon.getLayoutParams() != null) {
            ih = mMiniWindowIcon.getLayoutParams().height;
        }
        if (ih > 0) mMiniWindowIcon.setTranslationY((newHeight - ih) / 2f);
        mMiniWindowIcon.setTranslationX((newWidth - startWidth) / 2f);
    }

    /**
     * 形变中 miniBar 也要跟 row 的新宽度重新居中并做长度渐变。
     * 原生小窗底部 caption 的可见条宽度约为小窗宽度的 32%（本机 990px 小窗约 317px），
     * 而模态内 miniBar 是 60dp（约 165px）；终点不能继续沿用模态 60dp 宽度或旧的 leftMargin。
     */
    void centerMiniWindowBarForMorph(int newWidth, int newBarWidth) {
        if (mMiniBar == null || newWidth <= 0 || newBarWidth <= 0) return;
        ViewGroup.LayoutParams raw = mMiniBar.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        if (lp.width == newBarWidth && lp.leftMargin == (newWidth - newBarWidth) / 2) return;
        lp.width = newBarWidth;
        lp.leftMargin = Math.max(0, (newWidth - newBarWidth) / 2);
        mMiniBar.setLayoutParams(lp);
    }

    /** 原生 ExpandableNotificationRowInjector.applyStateForMiniWindow 在本工程 row 上的等价应用。 */
    void applyMiniWindowExpandParams(int newHeight, int startHeight, float alpha,
            float backgroundAlpha) {
        float a = alpha < 0f ? 0f : (alpha > 1f ? 1f : alpha);
        float bgA = backgroundAlpha < 0f ? 0f : (backgroundAlpha > 1f ? 1f : backgroundAlpha);
        setActualHeight(newHeight);
        float delta = Math.max(0, newHeight - startHeight);
        mPrivateLayout.setTranslationY(delta / 2f);
        mPrivateLayout.setAlpha(a);
        Drawable bg = getBackground();
        if (bg != null) bg.setAlpha(Math.round(bgA * 255f));
        if (mMiniWindowIcon != null) {
            // 原生：alpha > 0.8 时 GONE；否则显示并取 alpha = 1 - params.alpha。
            mMiniWindowIcon.setVisibility(a > 0.8f ? View.GONE : View.VISIBLE);
            mMiniWindowIcon.setAlpha(Math.max(0f, 1f - a));
            int ih = mMiniWindowIcon.getHeight();
            if (ih <= 0 && mMiniWindowIcon.getLayoutParams() != null) {
                ih = mMiniWindowIcon.getLayoutParams().height;
            }
            if (ih > 0) mMiniWindowIcon.setTranslationY((newHeight - ih) / 2f);
        }
        requestLayout();
    }

    void resetMiniWindowExpandVisual() {
        mPrivateLayout.setTranslationY(0f);
        mPrivateLayout.setAlpha(1f);
        Drawable bg = getBackground();
        if (bg != null) bg.setAlpha(255);
        if (mMiniWindowIcon != null) {
            mMiniWindowIcon.setVisibility(View.GONE);
            mMiniWindowIcon.setAlpha(0f);
        }
    }

    int getActualHeight() { return mActualHeight; }

    /** Native glass background must live inside the modal row, behind ModalContentView. */
    void setGlassBackground(NativeRowBackgroundPort holder) {
        if (holder == null || holder.background == null) return;
        View background = holder.background;
        if (background.getParent() instanceof ViewGroup) {
            ((ViewGroup) background.getParent()).removeView(background);
        }
        mGlassBackground = holder;
        addView(background, 0, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    void setGlassOutlineAnimating(boolean animating) {
        if (mGlassBackground != null) {
            MiGlassCardPort.setOutlineAnimating(mGlassBackground, animating);
        }
    }

    boolean hasGlassBackground() { return mGlassBackground != null; }

    void setIsRowInModalState(boolean v) { mIsRowInModalState = v; }
    boolean isRowInModalState() { return mIsRowInModalState; }

    /** 原 ExpandableNotificationRow.isChildInGroup()：本工程普通通知行不在分组内。 */
    boolean isChildInGroup() { return false; }

    /** 原 ExpandableNotificationRow.setClipToActualHeight(boolean)，转发给内部 NotificationContentView。 */
    void setClipToActualHeight(boolean clip) { mPrivateLayout.setClipToActualHeight(clip); }

    /** 原 ExpandableNotificationRow.setVisibility 的 isRowInModalState 规则。 */
    @Override
    public void setVisibility(int visibility) {
        if (visibility == View.VISIBLE && mIsRowInModalState) visibility = View.INVISIBLE;
        super.setVisibility(visibility);
    }
}
