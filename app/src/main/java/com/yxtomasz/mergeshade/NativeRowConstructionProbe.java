package com.yxtomasz.mergeshade;

import android.content.Context;
import android.os.UserHandle;
import android.util.AttributeSet;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * P4 route A smoke test: create an independent native ExpandableNotificationRow
 * without moving or touching the row owned by NSSL. It is deliberately a
 * measurement-only experiment; if it succeeds it still has no EntryAdapter,
 * controller, content binder or window attachment.
 */
final class NativeRowConstructionProbe {
    private static final String TAG = MergeShadeModule.TAG;
    private static boolean attempted;

    private NativeRowConstructionProbe() {
    }

    static void probeOnce(NativeRowStatePort state, DataStore.Item item, View host) {
        if (attempted) return;
        attempted = true;
        try {
            Object originalObject = state.rowObject();
            if (!(originalObject instanceof View)) {
                Log.w(TAG, "native independent row probe: no original row view");
                return;
            }
            View original = (View) originalObject;
            Context systemUiContext = original.getContext();
            Object rowObject;
            String construction;
            try {
                LayoutInflater inflater = LayoutInflater.from(systemUiContext);
                final String rowClassName = original.getClass().getName();
                inflater.setFactory2(new LayoutInflater.Factory2() {
                    @Override
                    public View onCreateView(View parent, String name, Context context,
                                            AttributeSet attrs) {
                        return replaceRowTag(name, context, attrs, rowClassName);
                    }

                    @Override
                    public View onCreateView(String name, Context context, AttributeSet attrs) {
                        return replaceRowTag(name, context, attrs, rowClassName);
                    }
                });
                rowObject = inflater.inflate(0x7f0e0474, null, false);
                construction = "layoutInflate(0x7f0e0474)";
            } catch (Throwable t) {
                Log.w(TAG, "native row layout inflate failed; using bare constructor", t);
                Class<?> rowClass = original.getClass();
                java.lang.reflect.Constructor<?> constructor = rowClass.getDeclaredConstructor(
                        Context.class, AttributeSet.class, UserHandle.class);
                constructor.setAccessible(true);
                rowObject = constructor.newInstance(systemUiContext, null,
                        android.os.Process.myUserHandle());
                construction = "bareConstructor";
            }
            View row = (View) rowObject;
            Object originalAdapter = fieldValue(originalObject, "mEntryAdapter");
            String adapterState = "original=" + (originalAdapter == null ? "null"
                    : originalAdapter.getClass().getSimpleName());
            if (originalAdapter != null) {
                adapterState += installEntryAdapter(rowObject, originalAdapter);
            }
            String initializeState = initializeNativeRow(rowObject, originalObject);
            copyContentViewEntryState(originalObject, rowObject);
            String contentState = "notBound";
            if (item != null) {
                try {
                    Object privateLayout = fieldValue(rowObject, "mPrivateLayout");
                    if (privateLayout instanceof View) {
                        View content = NativeCardFactory.buildContent(systemUiContext, item);
                        if (content != null) {
                            try {
                                Method contain = privateLayout.getClass().getMethod(
                                        "setContainingNotification", rowObject.getClass());
                                contain.invoke(privateLayout, rowObject);
                            } catch (Throwable t) {
                                Log.w(TAG, "native row content: setContainingNotification failed", t);
                            }
                            Method setContracted = privateLayout.getClass().getMethod(
                                    "setContractedChild", View.class);
                            setContracted.invoke(privateLayout, content);
                            contentState = "contracted=" + content.getClass().getSimpleName()
                                    + " wrapper=" + fieldState(privateLayout, "mContractedWrapper");
                        } else {
                            contentState = "templateNull";
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "native row content bind probe failed", t);
                    contentState = "error=" + t.getClass().getSimpleName();
                }
            }
            int width = Math.max(1, original.getWidth());
            row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            String contentHeightState = "notSet";
            try {
                Object privateLayoutAfterMeasure = fieldValue(rowObject, "mPrivateLayout");
                if (privateLayoutAfterMeasure instanceof View) {
                    Method setContentHeight = privateLayoutAfterMeasure.getClass().getMethod(
                            "setContentHeight", int.class);
                    setContentHeight.invoke(privateLayoutAfterMeasure, row.getMeasuredHeight());
                    contentHeightState = "set=" + row.getMeasuredHeight();
                }
            } catch (Throwable t) {
                Log.w(TAG, "native independent row content height probe failed", t);
                contentHeightState = "error=" + t.getClass().getSimpleName();
            }
            String layoutState = "notRun";
            boolean layoutOk = false;
            try {
                row.layout(0, 0, width, row.getMeasuredHeight());
                layoutState = "ok width=" + row.getWidth() + " height=" + row.getHeight();
                layoutOk = true;
            } catch (Throwable t) {
                Log.w(TAG, "native independent row layout probe failed", t);
                layoutState = "error=" + t.getClass().getSimpleName();
            }
            Log.i(TAG, "native independent row probe: constructed class="
                    + rowObject.getClass().getName() + " width=" + width
                    + " measuredHeight=" + row.getMeasuredHeight()
                    + " construction=" + construction
                    + " privateLayout=" + fieldState(rowObject, "mPrivateLayout")
                    + " publicLayout=" + fieldState(rowObject, "mPublicLayout")
                    + " entryAdapter=" + fieldState(rowObject, "mEntryAdapter")
                    + " childrenContainer=" + fieldState(rowObject, "mChildrenContainer")
                    + " attached=" + row.isAttachedToWindow()
                    + " adapterSetup=" + adapterState
                    + " contentSetup=" + contentState
                    + " initializeSetup=" + initializeState
                    + " contentHeightSetup=" + contentHeightState
                    + " layoutSetup=" + layoutState
                    + " contentStateAfterLayout=" + contentViewState(row));
            attachHiddenForProbe(host, row, layoutOk);
        } catch (Throwable t) {
            Log.e(TAG, "native independent row probe failed", t);
        }
    }

    private static void attachHiddenForProbe(View host, View row, boolean canShow) {
        if (!(host instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) host;
        row.setVisibility(View.GONE);
        parent.addView(row);
        boolean attachedNow = row.isAttachedToWindow();
        Log.i(TAG, "native independent row attach probe: immediatelyAttached=" + attachedNow
                + " hostAttached=" + host.isAttachedToWindow()
                + " visibility=" + row.getVisibility());
        host.post(() -> {
            try {
                Log.i(TAG, "native independent row attach probe after post: attached="
                        + row.isAttachedToWindow() + " measuredHeight=" + row.getMeasuredHeight()
                        + " height=" + row.getHeight() + " visibility=" + row.getVisibility());
                if (canShow) {
                    row.setVisibility(View.VISIBLE);
                    row.requestLayout();
                    parent.requestLayout();
                    Log.i(TAG, "native independent row visible probe: made visible after "
                            + "successful direct layout");
                    host.postDelayed(() -> Log.i(TAG,
                            "native independent row visible probe after 700ms: "
                                    + contentViewState(row)), 700L);
                    host.postDelayed(() -> {
                        try {
                            Log.i(TAG, "native independent row visible probe after 20s: attached="
                                    + row.isAttachedToWindow() + " measuredHeight="
                                    + row.getMeasuredHeight() + " width=" + row.getWidth()
                                    + " height=" + row.getHeight() + " visibility="
                                    + row.getVisibility());
                        } finally {
                            parent.removeView(row);
                            Log.i(TAG, "native independent row visible probe: removed");
                        }
                    }, 20000L);
                } else {
                    parent.removeView(row);
                }
            } catch (Throwable t) {
                Log.e(TAG, "native independent row visible probe failed", t);
                parent.removeView(row);
            }
        });
    }

    private static String contentViewState(View row) {
        Object layout = fieldValue(row, "mPrivateLayout");
        if (!(layout instanceof View)) return "private=null";
        View content = (View) layout;
        Object childObject = fieldValue(layout, "mContractedChild");
        String childState = "child=null";
        if (childObject instanceof View) {
            View child = (View) childObject;
            childState = "childVis=" + child.getVisibility() + ",childAlpha=" + child.getAlpha()
                    + ",childSize=" + child.getWidth() + "x" + child.getHeight();
        }
        return "visibleType=" + fieldValue(layout, "mVisibleType")
                + ",animStartType=" + fieldValue(layout, "mAnimationStartVisibleType")
                + ",unrestricted=" + fieldValue(layout, "mUnrestrictedContentHeight")
                + ",contentVis=" + content.getVisibility() + ",contentAlpha=" + content.getAlpha()
                + "," + childState + ",rowAlpha=" + row.getAlpha()
                + ",rowVisibility=" + row.getVisibility();
    }

    /**
     * Use the concrete NotificationEntryAdapter. A dynamic Proxy cannot pass
     * the native instanceof NotificationEntryAdapter check in getLegacyEntry().
     */
    private static String installEntryAdapter(Object row, Object originalAdapter) {
        try {
            Class<?> adapterClass = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.EntryAdapter",
                    false, row.getClass().getClassLoader());
            Method setter = row.getClass().getMethod("setEntryAdapter", adapterClass);
            setter.invoke(row, originalAdapter);
            return " concreteAdapterInstalled=true";
        } catch (Throwable t) {
            Log.w(TAG, "native independent row adapter install failed", t);
            return " installError=" + t.getClass().getSimpleName();
        }
    }

    /** The binder normally sets these two fields; copy them for this isolated probe. */
    private static void copyContentViewEntryState(Object source, Object row) {
        try {
            for (String layoutName : new String[]{"mPrivateLayout", "mPublicLayout"}) {
                Object sourceLayout = fieldValue(source, layoutName);
                Object targetLayout = fieldValue(row, layoutName);
                if (sourceLayout == null || targetLayout == null) continue;
                for (String fieldName : new String[]{"mNotificationEntry", "mSbn"}) {
                    setFieldValue(targetLayout, fieldName, fieldValue(sourceLayout, fieldName));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "native independent row copy content entry state failed", t);
        }
    }

    /**
     * The native row's initialize(context...) method supplies many DI fields
     * (including mGroupExpansionManager). Reuse the already-initialized source
     * row's dependency objects for this independent instance.
     */
    private static String initializeNativeRow(Object row, Object source) {
        try {
            Object sourcePrivate = fieldValue(source, "mPrivateLayout");
            Object[] args = new Object[28];
            args[0] = fieldValue(source, "mEntryAdapter");
            args[1] = fieldValue(sourcePrivate, "mRemoteInputSubcomponentFactory");
            args[2] = fieldValue(source, "mAppName");
            args[3] = fieldValue(source, "mKey");
            args[4] = fieldValue(source, "mLogger");
            args[5] = fieldValue(source, "mBypassController");
            args[6] = fieldValue(source, "mGroupMembershipManager");
            args[7] = fieldValue(source, "mGroupExpansionManager");
            args[8] = fieldValue(source, "mHeadsUpManager");
            args[9] = fieldValue(source, "mRowContentBindStage");
            args[10] = fieldValue(source, "mOnExpandClickListener");
            args[11] = fieldValue(source, "mFalsingManager");
            args[12] = fieldValue(source, "mStatusBarStateController");
            args[13] = fieldValue(source, "mPeopleNotificationIdentifier");
            args[14] = fieldValue(source, "mOnUserInteractionCallback");
            args[15] = fieldValue(source, "mNotificationGutsManager");
            args[16] = fieldValue(source, "mDismissibilityProvider");
            args[17] = fieldValue(source, "mMetricsLogger");
            args[18] = fieldValue(source, "mChildrenContainerLogger");
            args[19] = fieldValue(source, "mColorUpdateLogger");
            args[20] = fieldValue(sourcePrivate, "mSmartReplyConstants");
            args[21] = fieldValue(sourcePrivate, "mSmartReplyController");
            args[22] = fieldValue(sourcePrivate, "mStatusBarService");
            args[23] = fieldValue(sourcePrivate, "mUiEventLogger");
            args[24] = fieldValue(source, "mRebindingTracker");
            args[25] = fieldValue(source, "mBundleInteractionLogger");
            args[26] = fieldValue(source, "mNotificationActivityStarter");
            args[27] = fieldValue(source, "mNotificationUiEligibilityChecker");
            Method initialize = null;
            for (Method candidate : row.getClass().getDeclaredMethods()) {
                if ("initialize".equals(candidate.getName())
                        && candidate.getParameterCount() == args.length) {
                    initialize = candidate;
                    break;
                }
            }
            if (initialize == null) return "no28ArgInitialize";
            initialize.setAccessible(true);
            initialize.invoke(row, args);
            return "ok manager=" + (fieldValue(row, "mGroupExpansionManager") != null);
        } catch (Throwable t) {
            Log.w(TAG, "native independent row initialize probe failed", t);
            return "error=" + t.getClass().getSimpleName();
        }
    }

    /**
     * status_bar_notification_row names ExpandableNotificationRow in XML. Its
     * public two-argument inflater constructor deliberately throws
     * "Insecure constructor"; the real RowInflaterTask supplies a Factory2
     * that calls the Context/AttributeSet/UserHandle constructor instead.
     */
    private static View replaceRowTag(String name, Context context, AttributeSet attrs,
                                      String rowClassName) {
        if (!rowClassName.equals(name)) return null;
        try {
            Class<?> rowClass = Class.forName(rowClassName, false, context.getClassLoader());
            java.lang.reflect.Constructor<?> constructor = rowClass.getDeclaredConstructor(
                    Context.class, AttributeSet.class, UserHandle.class);
            constructor.setAccessible(true);
            return (View) constructor.newInstance(context, attrs,
                    android.os.Process.myUserHandle());
        } catch (Throwable t) {
            throw new RuntimeException("native row Factory2 failed", t);
        }
    }

    private static String fieldState(Object row, String name) {
        try {
            Field field = row.getClass().getDeclaredField(name);
            field.setAccessible(true);
            Object value = field.get(row);
            return value == null ? "null" : value.getClass().getSimpleName();
        } catch (Throwable t) {
            return "?" + t.getClass().getSimpleName();
        }
    }

    private static Object fieldValue(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean setFieldValue(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
