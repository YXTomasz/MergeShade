package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Many native bind hooks may request one refresh without postponing its deadline. */
public class RefreshDispatchGateTest {
    @Test
    public void repeatedRequestsDoNotCreateAnotherPendingTask() {
        RefreshDispatchGate gate = new RefreshDispatchGate();

        assertTrue(gate.request());
        assertFalse(gate.request());
        assertFalse(gate.request());
        assertTrue(gate.isPending());
    }

    @Test
    public void aRequestAfterExecutionStartsCanScheduleTheNextRun() {
        RefreshDispatchGate gate = new RefreshDispatchGate();
        assertTrue(gate.request());
        gate.beginRun();

        assertFalse(gate.isPending());
        assertTrue(gate.request());
    }

    @Test
    public void deferringKeepsTheTaskPendingAndDropsRedundantRequests() {
        RefreshDispatchGate gate = new RefreshDispatchGate();
        assertTrue(gate.request());
        gate.beginRun();
        gate.retain();

        assertTrue(gate.isPending());
        assertFalse(gate.request());
    }
}
