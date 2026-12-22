package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * 结构复刻原生 com.android.systemui.statusbar.notification.row.NotificationContentView 的最小必要部分。
 *
 * 原生字段/方法（保留同名以便对照反编译）：
 *   mContractedChild / mExpandedChild
 *   mContractedWrapper / mExpandedWrapper (原生 NotificationViewWrapper；本工程暂不需要 wrapper 对象)
 *   mVisibleType / mTransformationStartVisibleType / mContentAnimating
 *   mIsContentExpandable / mUserExpanding / mContentHeight / mClipTopAmount / mClipBottomAmount
 *   selectLayout(boolean animate, boolean force)
 *   setClipToActualHeight / setClipTopAmount / setClipBottomAmount / setActualHeight
 */
final class ModalContentView extends FrameLayout {
    static final int VISIBLE_TYPE_CONTRACTED = 0;
    static final int VISIBLE_TYPE_EXPANDED = 1;
    private View mContractedChild;
    private View mExpandedChild;
    private NativeViewWrapperLite mContractedWrapper;
    private NativeViewWrapperLite mExpandedWrapper;
    private int mVisibleType = VISIBLE_TYPE_CONTRACTED;
    private int mTransformationStartVisibleType = -1;
    /** 原 NotificationContentView.mAnimationStartVisibleType：非 user-expanding 过渡的起始 type。 */
    private int mAnimationStartVisibleType = -1;
    private boolean mContentAnimating;
    private boolean mClipToActualHeight = true;
    private int mClipTopAmount;
    private int mClipBottomAmount;
    private int mContentHeight;
    private int mActualHeight = -1;
    private boolean mIsContentExpandable;
    private boolean mExpandedSelected;
    private boolean mUserExpanding;

    ModalContentView(Context context) {
        super(context);
        setClipChildren(true);
        setClipToPadding(true);
    }

    void setContractedChild(View child) {
        mContractedChild = child;
        addView(child, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        child.setVisibility(GONE);
    }

    void setExpandedChild(View child) {
        mExpandedChild = child;
        addView(child, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        child.setVisibility(GONE);
    }

    View getContractedChild() { return mContractedChild; }
    View getExpandedChild() { return mExpandedChild; }
    void setContractedWrapper(NativeViewWrapperLite wrapper) { mContractedWrapper = wrapper; }
    void setExpandedWrapper(NativeViewWrapperLite wrapper) { mExpandedWrapper = wrapper; }

    private NativeViewWrapperLite wrapperFor(int type) {
        return type == VISIBLE_TYPE_EXPANDED ? mExpandedWrapper : mContractedWrapper;
    }

    /** 原 NotificationContentView.getTransformableViewForVisibleType(int)（只有 contracted/expanded 两种）。 */
    private NativeViewWrapperLite getTransformableViewForVisibleType(int type) {
        return wrapperFor(type);
    }

    void setIsContentExpandable(boolean expandable) { mIsContentExpandable = expandable; }
    void setExpandedSelected(boolean selected) { mExpandedSelected = selected; }
    void setUserExpanding(boolean expanding) { mUserExpanding = expanding; }

    /** 原 NotificationContentView.calculateVisibleType 的精简版：只有 contracted / expanded 两种。 */
    int calculateVisibleType() {
        if (mIsContentExpandable && (mExpandedSelected || mUserExpanding)) return VISIBLE_TYPE_EXPANDED;
        return VISIBLE_TYPE_CONTRACTED;
    }

    /** 原 NotificationContentView.selectLayout(boolean animate, boolean force)。 */
    void selectLayout(boolean animate, boolean force) {
        int type = calculateVisibleType();
        setVisibleType(type, animate, force);
    }

    private void setVisibleType(int type, boolean animate, boolean force) {
        if (type == mVisibleType && !force) return;
        // ---- 原 NotificationContentView.selectLayout(animate, force) 的非 user-expanding 分支 ----
        // 目标 child 先可见（原生 953-956 行：viewForVisibleType(calculateVisibleType).setVisibility(VISIBLE)）。
        View targetView = type == VISIBLE_TYPE_EXPANDED ? mExpandedChild : mContractedChild;
        if (targetView != null) targetView.setVisibility(VISIBLE);

        // 原生条件：animate && getVisibility()==VISIBLE &&
        //           ((calc==EXPANDED && mExpandedChild!=null) || ... || calc==CONTRACTED)
        boolean canAnimate = animate && getVisibility() == View.VISIBLE
                && ((type == VISIBLE_TYPE_EXPANDED && mExpandedChild != null)
                || type == VISIBLE_TYPE_CONTRACTED);
        if (!canAnimate) {
            updateViewVisibilities(type);
            mContentAnimating = false;
            mVisibleType = type;
            return;
        }

        final NativeViewWrapperLite toW = getTransformableViewForVisibleType(type);
        final NativeViewWrapperLite fromW = getTransformableViewForVisibleType(mVisibleType);
        if (toW == null || toW.helper == null) {
            animateLegacyOrJump(type);
            return;
        }
        if (toW == fromW || fromW == null || fromW.helper == null) {
            if (fromW == null || fromW.helper == null) {
                animateLegacyOrJump(type);
                return;
            }
            // 原生：transformableViewForVisibleType == transformableViewForVisibleType2 || 2 == null
            //       -> transformableViewForVisibleType.setVisible(true);
            toW.setVisible(true);
            mAnimationStartVisibleType = -1;
            mContentAnimating = false;
            mVisibleType = type;
            return;
        }

        // ---- 原 selectLayout 963-971 行 ----
        mAnimationStartVisibleType = mVisibleType;
        mTransformationStartVisibleType = mVisibleType;
        mContentAnimating = true;
        // 两个 child 都要有已 layout 的几何，TransformState 才能算两端位置（原生两个 child 一直 measured；
        // 本工程在过渡前补测，逻辑同改造前，只是不再把 from 隐藏/把 to 单独绘制）。
        ensureChildLaidOut(mContractedChild);
        ensureChildLaidOut(mExpandedChild);

        // 1) 新 wrapper：原生 transformableViewForVisibleType.transformFrom(旧)
        //    -> helper 启动 360ms LINEAR ValueAnimator，逐帧 transformViewFrom。
        toW.transformFrom(fromW);
        // 2) 目标 child 可见（原生 965 行）
        if (targetView != null) targetView.setVisibility(VISIBLE);
        // 3) 旧 wrapper：原生 transformableViewForVisibleType2.transformTo(新, AnonymousClass2)
        //    -> helper 再启动自己的 360ms 动画；结束先跑 Runnable（原 NotificationContentView$2.run），
        //       然后 onAnimationEnd 里再 setVisible(false)。
        final NativeViewWrapperLite hiddenView = fromW;
        fromW.transformTo(toW, new Runnable() {
            @Override
            public void run() {
                if (hiddenView != getTransformableViewForVisibleType(mVisibleType)) {
                    hiddenView.setVisible(false);
                }
                mAnimationStartVisibleType = -1;
                mContentAnimating = false;
                // 原 AnonymousClass2.run 只做 hiddenView.setVisible(false) + mAnimationStartVisibleType=-1；
                // 这里按工程原有收尾再 reset 两端 wrapper 并调用原生 updateViewVisibilities 统一可见性。
                resetWrappers();
                updateViewVisibilities(mVisibleType);
            }
        });
        // 与原生一致：动画启动后再更新 mVisibleType（endRunnable 之后的 hiddenView 判断用的是新值）。
        mVisibleType = type;
    }

    /**
     * 旧的自绘通知（QQ 头像消息等）不走 MIUI wrapper：其 ModalContentView 里是两个自绘正文 TextView。
     * 完整移植后 wrapper 为空不能直接 updateViewVisibilities（否则收起时文字瞬间跳到最终两行），
     * 这里恢复旧的 360ms LINEAR alpha 交叉 + helper 几何过渡，结束再切最终可见性。
     */
    private void animateLegacyOrJump(int type) {
        View from = mVisibleType == VISIBLE_TYPE_EXPANDED ? mExpandedChild : mContractedChild;
        View to = type == VISIBLE_TYPE_EXPANDED ? mExpandedChild : mContractedChild;
        if (from == null || to == null || from == to || !mContentAnimatingMaybe()) {
            updateViewVisibilities(type);
            mContentAnimating = false;
            mVisibleType = type;
            return;
        }
        mAnimationStartVisibleType = mVisibleType;
        mTransformationStartVisibleType = mVisibleType;
        mContentAnimating = true;
        ensureChildLaidOut(from);
        ensureChildLaidOut(to);
        from.setVisibility(VISIBLE);
        to.setVisibility(VISIBLE);
        from.setAlpha(1f);
        to.setAlpha(1f);
        final ViewTransformationHelperLite fh = ViewTransformationHelperLite.fromRoot(getContext(), from);
        final ViewTransformationHelperLite th = ViewTransformationHelperLite.fromRoot(getContext(), to);
        final android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(360L);
        va.setInterpolator(new android.view.animation.LinearInterpolator());
        va.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            from.setAlpha(1f - f);
            to.setAlpha(f);
            th.transformFrom(f, fh);
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                mContentAnimating = false;
                mAnimationStartVisibleType = -1;
                mTransformationStartVisibleType = -1;
                fh.reset();
                th.reset();
                from.setAlpha(1f);
                to.setAlpha(1f);
                updateViewVisibilities(type);
            }
        });
        va.start();
        mVisibleType = type;
    }

    private boolean mContentAnimatingMaybe() {
        return getVisibility() == View.VISIBLE;
    }

    /** 原 NotificationContentView.updateViewVisibilities(int)。 */
    private void updateViewVisibilities(int type) {
        if (mContractedChild != null) {
            if (mContractedWrapper != null) {
                // 原生：mContractedWrapper.setVisible(type == 0)
                mContractedWrapper.setVisible(type == VISIBLE_TYPE_CONTRACTED);
            } else {
                mContractedChild.setVisibility(type == VISIBLE_TYPE_CONTRACTED ? VISIBLE : INVISIBLE);
                mContractedChild.setAlpha(1f);
            }
        }
        if (mExpandedChild != null) {
            if (mExpandedWrapper != null) {
                // 原生：mExpandedWrapper.setVisible(type == 1)
                mExpandedWrapper.setVisible(type == VISIBLE_TYPE_EXPANDED);
            } else {
                mExpandedChild.setVisibility(type == VISIBLE_TYPE_EXPANDED ? VISIBLE : INVISIBLE);
                mExpandedChild.setAlpha(1f);
            }
        }
        // 原生 NotificationContentView 有自己的 onMeasure（按 visibleType/contentHeight 计算），
        // 即使 wrapper 把隐藏 child 设为 INVISIBLE 也不会影响测量。ModalContentView 使用 FrameLayout
        // 默认测量，INVISIBLE 仍会被测量，会让折叠高度一开始就等于 expanded 高度，textGrow=0，
        // 表现为没有伸长/收缩动画且布局状态错乱。这里在完成 wrapper 可见性切换后，把最终隐藏的
        // child 置 GONE、可见的置 VISIBLE（只影响测量/绘制，不改变 wrapper 的 helper 可见性状态）。
        if (mContractedChild != null) {
            mContractedChild.setVisibility(type == VISIBLE_TYPE_CONTRACTED ? VISIBLE : GONE);
        }
        if (mExpandedChild != null) {
            mExpandedChild.setVisibility(type == VISIBLE_TYPE_EXPANDED ? VISIBLE : GONE);
        }
        mAnimationStartVisibleType = -1;
        mTransformationStartVisibleType = -1;
    }

    /** 结束中段过渡并停在当前 mVisibleType。 */
    void finishTransition() {
        // 取消两端 helper 各自的 360ms ValueAnimator（取消回调只 abortTransformations）。
        if (mContractedWrapper != null) mContractedWrapper.cancelTransformation();
        if (mExpandedWrapper != null) mExpandedWrapper.cancelTransformation();
        mContentAnimating = false;
        mAnimationStartVisibleType = -1;
        mTransformationStartVisibleType = -1;
        resetWrappers();
        updateViewVisibilities(mVisibleType);
    }

    /** 过渡前补测：保证 child 有已 layout 的几何（旧实现内联在 setVisibleType 里）。 */
    private void ensureChildLaidOut(View child) {
        if (child == null) return;
        if ((child.getWidth() == 0 || child.getHeight() == 0) && getWidth() > 0) {
            try {
                child.measure(MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                child.layout(0, 0, child.getMeasuredWidth(), child.getMeasuredHeight());
            } catch (Throwable ignored) {
            }
        }
    }

    private void resetWrappers() {
        if (mContractedWrapper != null) mContractedWrapper.resetTransformation();
        if (mExpandedWrapper != null) mExpandedWrapper.resetTransformation();
    }

    // ---------------------------------------------------------------- actualHeight / clip
    void setActualHeight(int height) {
        if (mActualHeight == height) return;
        mActualHeight = height;
        requestLayout();
    }

    int getActualHeight() { return mActualHeight; }

    void setContentHeight(int height) { mContentHeight = height; }

    int getContentHeight() { return mContentHeight; }

    void setClipToActualHeight(boolean clip) { mClipToActualHeight = clip; }

    void setClipTopAmount(int amount) { mClipTopAmount = amount; }

    void setClipBottomAmount(int amount) { mClipBottomAmount = amount; }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // 原生 NotificationContentView：两个 child 始终按「完整内容高度」measured；
        // ExpandableNotificationRow 只按 actualHeight 裁剪可见高度（模态进场时 row 的 lp.height
        // 是一个从折叠高长到展开高的动画值）。旧实现用 super.onMeasure：FrameLayout 会把当前
        // row 的动画高度当 AT_MOST 传给 child → 展开布局里 weight/gravity 的图标/正文每帧重排，
        // getLocationOnScreen 随之变化，导致完整版 TransformState 的图标动画中途回退/上跳
        // （MT 带 actions 的 big_base 展开高度差最大，最明显）。这里 child 高度一律用
        // UNSPECIFIED 测到自然高度，本 View 自己的高度仍服从父约束（viewport），超出部分靠
        // clipChildren 裁剪，从而动画期间 child 内部几何保持恒定。
        final int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        final int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        final int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        final int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        int maxChildWidth = 0;
        int maxChildHeight = 0;
        final int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            ViewGroup.LayoutParams raw = child.getLayoutParams();
            int lpWidth = raw != null ? raw.width : LayoutParams.WRAP_CONTENT;
            int lpHeight = raw != null ? raw.height : LayoutParams.WRAP_CONTENT;
            int childWidthSpec = getChildMeasureSpec(widthMeasureSpec,
                    getPaddingLeft() + getPaddingRight(), lpWidth);
            int childHeightSpec;
            if (lpHeight >= 0) {
                childHeightSpec = MeasureSpec.makeMeasureSpec(lpHeight, MeasureSpec.EXACTLY);
            } else if (MessagingMeasure.isMessagingTemplate(child)) {
                // 2025 messaging 模板：复刻 NotificationContentView.onMeasure 的上界测量。
                // contracted → AT_MOST(mSmallHeight)；expanded → AT_MOST(notification_max_height)。
                int cap = child == mExpandedChild
                        ? MessagingMeasure.expandedMaxHeight(child.getContext())
                        : MessagingMeasure.smallHeight(child.getContext());
                childHeightSpec = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST);
            } else {
                // WRAP_CONTENT / MATCH_PARENT：都按内容自然高度测量（MATCH_PARENT 也不跟随
                // 当前 viewport 的动画高度，否则同样会漂移）。
                childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            }
            child.measure(childWidthSpec, childHeightSpec);
            maxChildWidth = Math.max(maxChildWidth, child.getMeasuredWidth());
            maxChildHeight = Math.max(maxChildHeight, child.getMeasuredHeight());
        }
        int measuredWidth;
        if (widthMode == MeasureSpec.EXACTLY) {
            measuredWidth = widthSize;
        } else {
            measuredWidth = maxChildWidth + getPaddingLeft() + getPaddingRight();
            if (widthMode == MeasureSpec.AT_MOST) {
                measuredWidth = Math.min(measuredWidth, widthSize);
            }
        }
        int measuredHeight;
        if (heightMode == MeasureSpec.EXACTLY) {
            measuredHeight = heightSize;
        } else if (heightMode == MeasureSpec.AT_MOST) {
            measuredHeight = Math.min(maxChildHeight + getPaddingTop() + getPaddingBottom(), heightSize);
        } else {
            measuredHeight = maxChildHeight + getPaddingTop() + getPaddingBottom();
        }
        if (mActualHeight > 0) {
            measuredHeight = mActualHeight;
        }
        setMeasuredDimension(measuredWidth, measuredHeight);
    }

    @Override
    protected void dispatchDraw(android.graphics.Canvas canvas) {
        if (mClipToActualHeight) {
            // ViewClippingUtil 会关闭祖先 clipChildren 供共享元素变换；原生 NotificationContentView
            // 自带 mActualHeight 裁剪兜底。本工程 actualHeight 未逐帧写入，而 onMeasure 已让本 View
            // 高度等于行 viewport 高度，因此始终按自身高度裁剪，避免图标/正文画出模态卡片之外。
            int clipBottom = mActualHeight >= 0 ? mActualHeight : getHeight();
            int h = Math.max(0, clipBottom - mClipTopAmount - mClipBottomAmount);
            canvas.save();
            canvas.clipRect(new Rect(0, mClipTopAmount, getWidth(), mClipTopAmount + h));
            super.dispatchDraw(canvas);
            canvas.restore();
            return;
        }
        super.dispatchDraw(canvas);
    }
}
