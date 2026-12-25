package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;

/**
 * 列表行的 ExpandableNotificationRow 最小等价物。
 *
 * 与模态副本共用 {@link ModalNotificationRow}/{@link ModalContentView}，但列表行只承载
 * contracted 内容；真正的 expanded 内容仍由进入模态后的 Modal 副本（createModalCopy）负责。
 * 这样列表行就具备实际高度 / intrinsicHeight / collapsed / expanded / clipToActualHeight
 * 这些原生行状态，不再依赖 CappedFrameLayout 的 capHeight 兜底。
 */
final class ListNotificationRow extends ModalNotificationRow {
    private View mListContentView;
    private NativeViewWrapperLite mListContentWrapper;

    ListNotificationRow(Context context) {
        super(context);
        getPrivateLayout().setClipToActualHeight(true);
    }

    /**
     * 把原生模板的 contracted 内容挂进 ModalContentView。
     * 重绑时复用同一个 row：先拿掉旧 child，再把新的 child/wrapper 装进去；不重建 row，
     * 因此外面的手势、动画和 map key 都保持有效。
     */
    void setListContent(View content, NativeViewWrapperLite wrapper) {
        ModalContentView cv = getPrivateLayout();
        View old = cv.getContractedChild();
        if (old != content) {
            if (old != null) cv.removeView(old);
            mListContentView = content;
            mListContentWrapper = wrapper;
            if (content != null) {
                cv.setContractedChild(content);
            }
        } else {
            // 同模板原地更新（RemoteViews.reapply）：保留现有 content child，只更新 wrapper。
            mListContentView = content;
            mListContentWrapper = wrapper;
        }
        cv.setContractedWrapper(wrapper);
        cv.setIsContentExpandable(false);
        cv.selectLayout(false, true);
    }

    View getListContentView() {
        return mListContentView;
    }

    NativeViewWrapperLite getListContentWrapper() {
        return mListContentWrapper;
    }

    /** 原 ExpandableNotificationRow.setContentAlpha：只调 NotificationContentView 的 alpha。 */
    void setSwipeContentAlpha(float alpha) {
        getPrivateLayout().setAlpha(alpha);
    }

    float getSwipeContentAlpha() {
        return getPrivateLayout().getAlpha();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        // 原生 ExpandableNotificationRow 的 collapsedHeight 来自 NotificationContentView 的测量；
        // 列表行没有 user-expanded 状态，用当前实际测量高度作为两边的高度基准。
        int h = getMeasuredHeight();
        if (h > 0) {
            setCollapsedHeight(h);
            setExpandedHeight(h);
        }
    }

    @Override
    int getActualHeight() {
        int actual = super.getActualHeight();
        return actual > 0 ? actual : getMeasuredHeight();
    }
}
