package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 列表行 holder。messaging（2025 平台模板）把 3 个 layout_height=match_parent 的列
 * 放在 wrap_content 的容器里，ScrollView 的 UNSPECIFIED 测量会让它们吃满可用高度、
 * 把折叠卡撑成 1300+px 空白卡。原生 NotificationContentView.onMeasure 对 contracted
 * child 用 AT_MOST(mSmallHeight) 量；这里对 holder 的 onMeasure 做等价限制。
 */
final class CappedFrameLayout extends FrameLayout {

    int capHeight;

    CappedFrameLayout(Context context) {
        super(context);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (capHeight > 0) {
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            if (mode == MeasureSpec.EXACTLY) {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(
                        Math.min(size, capHeight), MeasureSpec.EXACTLY);
            } else {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(capHeight, MeasureSpec.AT_MOST);
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
