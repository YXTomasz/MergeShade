package com.yxtomasz.mergeshade;

import android.os.Handler;
import android.os.IBinder;
import android.util.Log;
import android.view.SurfaceControl;
import android.window.IRemoteTransition;
import android.window.IRemoteTransitionFinishedCallback;
import android.window.TransitionInfo;
import android.window.WindowAnimationState;

/**
 * 阶段 4：最小 RemoteTransition。ActivityOptions 正常的 ANIM_NONE 只影响 Android 的
 * Activity transition，MIUI Shell 的 MiuiFreeformModeAnimation 仍会自己跑 13 号进入动画。
 * 这里用原生 IRemoteTransition.Stub 接管本次 OPEN transition，不操作任何 leash，直接完成，
 * 已画好在 targetBounds 的 ModalHost 形变层下方小窗因此直接出现。
 */
final class NoAnimationRemoteTransition extends IRemoteTransition.Stub {
    private final Handler mainHandler;

    NoAnimationRemoteTransition(Handler mainHandler) {
        this.mainHandler = mainHandler;
    }

    private void finish(IRemoteTransitionFinishedCallback cb) {
        if (cb == null) return;
        mainHandler.post(() -> {
            try {
                // 传 null 让 WMC 走它的默认收尾（之前验证过 app 会正常显示）。
                // 不传 startAnimation 给的 t：它是动画起始事务，原样回传会让 app 不可见。
                cb.onTransitionFinished(null, null);
            } catch (Throwable e) {
                Log.w(MergeShadeModule.TAG, "no-animation remote transition finish failed", e);
            }
        });
    }

    @Override
    public void startAnimation(IBinder transition, TransitionInfo info,
                               SurfaceControl.Transaction t,
                               IRemoteTransitionFinishedCallback finishCallback) {
        finish(finishCallback);
    }

    @Override
    public void mergeAnimation(IBinder transition, TransitionInfo info,
                               SurfaceControl.Transaction t, IBinder mergeTarget,
                               IRemoteTransitionFinishedCallback finishCallback) {
        finish(finishCallback);
    }

    @Override
    public void onTransitionConsumed(IBinder transition, boolean aborted) {
    }

    @Override
    public void takeOverAnimation(IBinder transition, TransitionInfo info,
                                  SurfaceControl.Transaction t,
                                  IRemoteTransitionFinishedCallback finishCallback,
                                  WindowAnimationState[] states) {
        finish(finishCallback);
    }
}
