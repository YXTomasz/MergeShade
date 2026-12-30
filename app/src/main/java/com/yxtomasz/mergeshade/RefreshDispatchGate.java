package com.yxtomasz.mergeshade;

/**
 * Single-pending dispatch state for the list refresh task.
 *
 * <p>Many native bind callbacks can request a refresh in the same window. Once
 * a task is pending, later requests must not move its deadline: the task reads
 * the latest model and snapshot when it finally runs. If execution has to be
 * deferred (for example while a row gesture is active), the task is retained
 * as pending so no update is lost.</p>
 */
final class RefreshDispatchGate {
    private boolean pending;

    /** @return true only for the request that creates the pending task. */
    boolean request() {
        if (pending) return false;
        pending = true;
        return true;
    }

    /** Called when the scheduled task starts. The pending slot is now free. */
    void beginRun() {
        pending = false;
    }

    /** Keep the task pending when execution has to be deferred. */
    void retain() {
        pending = true;
    }

    boolean isPending() {
        return pending;
    }
}
