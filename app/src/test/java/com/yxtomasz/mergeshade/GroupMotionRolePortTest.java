package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * Golden cases copied from the read-only live trace in
 * work/round70_native_group_trace_extended.log. A zero index for a child
 * background fade maps to GROUP_ELEMENT_INTERPOLATOR; absent mappings remain
 * null so the caller uses its ordinary fallback.
 */
public class GroupMotionRolePortTest {
    private static final int EXPAND0 = 0;
    private static final int EXPAND1 = 1;
    private static final int EXPAND2 = 2;
    private static final GroupMotionCurvePort.Property TY =
            GroupMotionCurvePort.Property.TRANSLATION_Y;
    private static final GroupMotionCurvePort.Property A = GroupMotionCurvePort.Property.ALPHA;
    private static final GroupMotionCurvePort.Property SX =
            GroupMotionCurvePort.Property.SCALE_X;
    private static final GroupMotionCurvePort.Property SY =
            GroupMotionCurvePort.Property.SCALE_Y;

    @Test public void expandedChildTranslationUsesPerIndexCompanionCurves() {
        expect(true, GroupMotionRolePort.Scope.CHILD_ROW, TY, 0, 3,
                "c178d06b", "400dd0fc", "c0e092d8");
        expect(true, GroupMotionRolePort.Scope.CHILD_ROW, TY, 1, 3,
                "c16231d5", "40db1a29", "c00424b8");
        expect(true, GroupMotionRolePort.Scope.CHILD_ROW, TY, 2, 3,
                "c1333fa4", "407827fb", "c038ea14");
    }

    @Test public void overLimitChildRowAlphaUsesCompanionCurvesInBothDirections() {
        // round73 INTERP: total=5, row outer alpha (role=child, list=EX/CO).
        expect(true, GroupMotionRolePort.Scope.CHILD_ROW, A, 3, 5,
                "c11e5615", "405b3467", "c038ea0f");
        expect(true, GroupMotionRolePort.Scope.CHILD_ROW, A, 4, 5,
                "c0f328c5", "3ffe36bc", "c074de27");
        expect(false, GroupMotionRolePort.Scope.CHILD_ROW, A, 3, 5,
                "c16d8120", "40a4674c", "c038ea11");
        expect(false, GroupMotionRolePort.Scope.CHILD_ROW, A, 4, 5,
                "c19a90fd", "4101594c", "c018f460");
    }

    @Test public void backgroundAndContentKeepSeparateRolesButShareIndexedCompanionCurves() {
        for (GroupMotionRolePort.Scope scope : new GroupMotionRolePort.Scope[]{
                GroupMotionRolePort.Scope.CHILD_BACKGROUND,
                GroupMotionRolePort.Scope.CHILD_CONTENT}) {
            for (int index = 1; index <= 2; index++) {
                expect(true, scope, A, index, 3,
                        index == 1 ? "c1e231d5" : "c11e5615",
                        index == 1 ? "415b1a29" : "405b3467",
                        index == 1 ? "c00424b8" : "c038ea0f");
                expect(true, scope, SX, index, 3,
                        index == 1 ? "c0e231d5" : "c0cbef2b",
                        index == 1 ? "405b1a29" : "40366bbd",
                        index == 1 ? "c00424b8" : "c00f186c");
            }
        }
    }

    @Test public void firstBackgroundFadeUsesGroupElementButFirstContentUsesFallback() {
        expect(true, GroupMotionRolePort.Scope.CHILD_BACKGROUND, A, 0, 3,
                "c1f8d06b", "408dd0fc", "c0e092d8");
        assertNull(GroupMotionRolePort.curve(true, GroupMotionRolePort.Scope.CHILD_CONTENT,
                A, 0, 3));
        assertNull(GroupMotionRolePort.curve(true, GroupMotionRolePort.Scope.CHILD_CONTENT,
                SX, 0, 3));
    }

    @Test public void collapseUsesFallbackFamilyAndIndexedAlpha() {
        for (int i = 0; i < 3; i++) {
            expect(false, GroupMotionRolePort.Scope.CHILD_ROW, TY, i, 3,
                    "c10e2df4", "3fa21377", "c0e092c5");
            if (i == 0) {
                assertNull(GroupMotionRolePort.curve(false,
                        GroupMotionRolePort.Scope.CHILD_BACKGROUND, SX, i, 3));
                assertNull(GroupMotionRolePort.curve(false,
                        GroupMotionRolePort.Scope.CHILD_CONTENT, SY, i, 3));
            } else {
                expect(false, GroupMotionRolePort.Scope.CHILD_BACKGROUND, SX, i, 3,
                        "c10e2df4", "3fa21377", "c0e092c5");
                expect(false, GroupMotionRolePort.Scope.CHILD_CONTENT, SY, i, 3,
                        "c10e2df4", "3fa21377", "c0e092c5");
            }
        }
        expect(false, GroupMotionRolePort.Scope.CHILD_BACKGROUND, A, 1, 3,
                "c125e047", "3fbd16ae", "c0e092ce");
        expect(false, GroupMotionRolePort.Scope.CHILD_CONTENT, A, 2, 3,
                "c16d8120", "40a4674c", "c038ea11");
    }

    @Test public void headerHasGroupElementAlphaAndNormalFallbackForTranslation() {
        expect(true, GroupMotionRolePort.Scope.GROUP_HEADER, A, -1, 0,
                "c1f8d06b", "408dd0fc", "c0e092d8");
        expect(false, GroupMotionRolePort.Scope.GROUP_HEADER, A, -1, 0,
                "c1f8d06b", "408dd0fc", "c0e092d8");
        assertNull(GroupMotionRolePort.curve(true, GroupMotionRolePort.Scope.GROUP_HEADER,
                TY, -1, 0));
        assertNull(GroupMotionRolePort.curve(false, GroupMotionRolePort.Scope.GROUP_HEADER,
                TY, -1, 0));
    }

    private static void expect(boolean expanding, GroupMotionRolePort.Scope scope,
                               GroupMotionCurvePort.Property property, int index, int total,
                               String r, String w, String c2) {
        GroupMotionCurvePort.Curve curve =
                GroupMotionRolePort.curve(expanding, scope, property, index, total);
        assertNotNull("missing curve", curve);
        org.junit.Assert.assertEquals("r", hex(r), Float.floatToRawIntBits(curve.r));
        org.junit.Assert.assertEquals("w", hex(w), Float.floatToRawIntBits(curve.w));
        org.junit.Assert.assertEquals("c2", hex(c2), Float.floatToRawIntBits(curve.c2));
    }

    private static int hex(String bits) {
        return (int) Long.parseLong(bits, 16);
    }
}
