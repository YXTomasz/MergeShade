package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;

/**
 * 通知内容 View 的唯一来源：MIUI 自己的 NotificationRowContentBinderInjectorImpl。
 * 不再回退 Android Notification.Builder 的模板 —— 那不是目标的小米经典样式。
 */
final class NativeCardFactory {
    private NativeCardFactory() {
    }

    /** contracted：对应原生 inflaterInjector.buildBaseContent(notification, sysuiContext)。 */
    static View buildContent(Context ctx, DataStore.Item item) {
        if (ctx == null || item == null || item.sbn == null) return null;
        return MiuiClassicTemplateFactory.build(ctx, item, false);
    }

    /** expanded：有 android.bigText 走 buildBigTextContent，否则 buildBigBaseContent（含动作按钮）。 */
    static View buildBigContent(Context ctx, DataStore.Item item) {
        if (ctx == null || item == null || item.sbn == null) return null;
        return MiuiClassicTemplateFactory.build(ctx, item, true);
    }
}
