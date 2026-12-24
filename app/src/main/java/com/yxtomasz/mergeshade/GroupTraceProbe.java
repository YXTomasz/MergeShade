package com.yxtomasz.mergeshade;

import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Read-only trace for the official notification group animation path.
 * It is armed only by a group expand/collapse AnimationEvent, writes no native
 * state, and records shape/role/float metadata rather than notification text.
 */
final class GroupTraceProbe {
    private static final long WINDOW_MS = 1200L;
    private static final int MAX_LINES = 20000;
    private static long session;
    private static long sequence;
    private static long startedAt;
    private static long deadline;
    private static int lineCount;
    private static int frameCount;
    private static View focusView;
    private static boolean framePosted;
    private static boolean awaitingManagerEvent;

    private static final Choreographer.FrameCallback FRAME_CALLBACK =
            new Choreographer.FrameCallback() {
                @Override public void doFrame(long frameTimeNanos) {
                    framePosted = false;
                    if (!isActive()) return;
                    frameCount++;
                    try {
                        sampleFrame(frameCount);
                    } catch (Throwable t) {
                        log("k=FRAME_ERROR msg=" + safeMessage(t));
                    }
                    if (isActive()) postFrame();
                }
            };

    private GroupTraceProbe() { }

    private static boolean active() {
        long now = SystemClock.uptimeMillis();
        if (deadline == 0L || now > deadline || lineCount >= MAX_LINES) return false;
        return true;
    }

    private static boolean isActive() { return active(); }

    private static void log(String body) {
        if (lineCount >= MAX_LINES) return;
        long now = SystemClock.uptimeMillis();
        lineCount++;
        Log.i(MergeShadeModule.TAG, "GT n=" + (++sequence) + " S=" + session
                + " ms=" + (now - startedAt) + " " + body);
    }

    private static void postFrame() {
        if (framePosted) return;
        framePosted = true;
        Choreographer.getInstance().postFrameCallback(FRAME_CALLBACK);
    }

    /**
     * Entry of GroupExpansionManagerImpl.setGroupExpanded. Arm before native
     * layout/content selection can run for this gesture.
     */
    static void onGroupExpansionRequest(Object adapter, boolean expanded) {
        if (adapter == null) return;
        long now = SystemClock.uptimeMillis();
        session++;
        sequence = 0;
        startedAt = now;
        deadline = now + WINDOW_MS;
        lineCount = 0;
        frameCount = 0;
        Object row = invokeNoArg(adapter, "getRow");
        focusView = row instanceof View ? (View) row : null;
        awaitingManagerEvent = true;
        log("k=MANAGER expanded=" + expanded + " view=" + viewTag(focusView));
    }

    /** Entry of StackStateAnimatorInjector.startAnimationForEvents. */
    static void onEvents(Object eventsObject, long additionalDelay) {
        if (!(eventsObject instanceof List)) return;
        List<?> events = (List<?>) eventsObject;
        boolean hasGroup = false;
        for (Object event : events) {
            int type = intField(event, "animationType", -1);
            if (type == 0x2725 || type == 0x2726) {
                hasGroup = true;
                break;
            }
        }
        if (!hasGroup) return;
        long now = SystemClock.uptimeMillis();
        if (!(active() && awaitingManagerEvent)) {
            session++;
            sequence = 0;
            startedAt = now;
            deadline = now + WINDOW_MS;
            lineCount = 0;
            frameCount = 0;
            focusView = null;
            log("k=EVENT_ARM count=" + events.size());
        } else {
            deadline = Math.max(deadline, now + WINDOW_MS);
        }
        awaitingManagerEvent = false;
        log("k=EVENTS delay=" + additionalDelay + " count=" + events.size());
        for (Object event : events) {
            int type = intField(event, "animationType", -1);
            long length = longField(event, "length", -1);
            Object filter = field(event, "filter");
            Object changing = field(event, "mChangingView");
            String view = viewTag(changing);
            log("k=EVENT type=" + type + " len=" + length + " view=" + view
                    + " filter=" + filterString(filter));
            if ((type == 0x2725 || type == 0x2726) && changing instanceof View) {
                focusView = (View) changing;
            }
        }
        postFrame();
    }

    static void onSelectLayoutEnter(Object content, boolean animate, boolean force) {
        if (!active()) return;
        log("k=SELECT_BEGIN cv=" + viewTag(content) + " animate=" + boolInt(animate)
                + " force=" + boolInt(force)
                + " vt=" + intField(content, "mVisibleType", -1)
                + " tv=" + intField(content, "mTransformationStartVisibleType", -2));
    }

    static void onSelectLayoutExit(Object content, boolean animate, boolean force) {
        if (!active()) return;
        log("k=SELECT_END cv=" + viewTag(content) + " animate=" + boolInt(animate)
                + " force=" + boolInt(force)
                + " vt=" + intField(content, "mVisibleType", -1)
                + " tv=" + intField(content, "mTransformationStartVisibleType", -2));
    }

    /** Entry of StackStateAnimator$1.getCustomInterpolator. */
    static void onCustomInterpolator(Object owner, View view, Object property, Object result) {
        if (!active()) return;
        String prop = propertyName(property);
        log("k=INTERP prop=" + prop + " view=" + viewTag(view)
                + " role=" + role(owner, view) + " curve=" + curveString(result));
    }

    /** After StackStateAnimator.initAnimationProperties has initialized its properties. */
    static void onInitProperties(Object animator, View view, Object state, int index) {
        if (!active()) return;
        Object props = field(animator, "mAnimationProperties");
        Object filter = field(animator, "mAnimationFilter");
        log("k=INIT idx=" + index + " view=" + viewTag(view)
                + " dur=" + longField(props, "duration", -1)
                + " delay=" + longField(props, "delay", -1)
                + " filter=" + filterString(filter)
                + " target=" + stateString(state) + " now=" + viewGeometry(view));
    }

    /** Entry of ExpandableViewState.animateTo(View,AnimationProperties). */
    static void onAnimateTo(Object state, View view, Object props) {
        if (!active()) return;
        log("k=ANIMATE view=" + viewTag(view)
                + " dur=" + longField(props, "duration", -1)
                + " delay=" + longField(props, "delay", -1)
                + " filter=" + filterString(invokeNoArg(props, "getAnimationFilter"))
                + " target=" + stateString(state) + " now=" + viewGeometry(view));
    }

    /** Entry of a ViewState property animation; records the requested branch. */
    static void onViewStateAnimation(String property, Object state, View view, Object props) {
        if (!active()) return;
        log("k=VSTATE prop=" + property + " view=" + viewTag(view)
                + " dur=" + longField(props, "duration", -1)
                + " delay=" + longField(props, "delay", -1)
                + " filter=" + filterString(invokeNoArg(props, "getAnimationFilter"))
                + " target=" + stateString(state) + " now=" + viewGeometry(view));
    }

    /** Entry of PropertyAnimator.startAnimation. */
    static void onPropertyStart(Object viewObject, Object animProperty,
                                float target, Object props) {
        if (!active() || !(viewObject instanceof View)) return;
        View view = (View) viewObject;
        Object androidProperty = invokeNoArg(animProperty, "getProperty");
        String name = propertyName(androidProperty);
        log("k=PROP view=" + viewTag(view) + " prop=" + name
                + " from=" + currentProperty(view, name) + " to=" + target
                + " dur=" + longField(props, "duration", -1)
                + " delay=" + longField(props, "delay", -1)
                + " filter=" + filterString(invokeNoArg(props, "getAnimationFilter")));
    }

    static void onTransformFrom(Object ownState, Object otherState, float amount) {
        if (!active()) return;
        log("k=TXFROM amount=" + amount + " own=" + viewTag(field(ownState, "mTransformedView"))
                + " other=" + viewTag(field(otherState, "mTransformedView")));
    }

    static void onTransformTo(Object ownState, Object otherState, float amount, Object result) {
        if (!active()) return;
        log("k=TXTO amount=" + amount + " own=" + viewTag(field(ownState, "mTransformedView"))
                + " other=" + viewTag(field(otherState, "mTransformedView"))
                + " result=" + result);
    }

    private static void sampleFrame(int frame) {
        if (!(focusView instanceof View)) return;
        View root = focusView;
        log("k=FRAME fr=" + frame + " focus=" + viewTag(root));
        sampleRow("root", root, true);
        Object container = invokeNoArg(root, "getChildrenContainer");
        if (container == null) return;
        Object containerInjector = field(container, "mInjector");
        Object header = field(containerInjector, "mMiuiGroupHeader");
        if (header instanceof View) sampleHeader("header", (View) header);
        Object attached = invokeNoArg(container, "getAttachedChildren");
        if (!(attached instanceof List)) return;
        List<?> children = (List<?>) attached;
        int count = children.size();
        int head = Math.min(count, 8);
        for (int i = 0; i < head; i++) {
            Object child = children.get(i);
            if (child instanceof View) sampleRow("c" + i, (View) child, false);
        }
        if (count > head) {
            log("k=FRAME_GROUP_CHILDREN count=" + count + " head=" + head);
            // The user-observed sink/shrink happens on the final one or two
            // children of the expanded group. Keep those rows even when a
            // large group exceeds the regular head sampling window.
            int tail = Math.max(head, count - 2);
            for (int i = tail; i < count; i++) {
                Object child = children.get(i);
                if (child instanceof View) sampleRow("c" + i, (View) child, false);
            }
        }
    }

    private static void sampleRow(String slot, View view, boolean root) {
        StringBuilder s = new StringBuilder(260);
        s.append("k=ROW slot=").append(slot).append(" view=").append(viewTag(view));
        appendGeometry(s, view, "r");
        Object injector = invokeNoArg(view, "getInjector");
        Object background = injector == null ? null : invokeNoArg(injector, "getAnimatedBackground");
        if (background instanceof View) appendGeometry(s, (View) background, "bg");
        Object content = invokeNoArg(view, "getShowingLayout");
        if (content instanceof View) {
            View cv = (View) content;
            s.append(" cv=").append(viewTag(cv));
            appendGeometry(s, cv, "cv");
            s.append(" vt=").append(intField(cv, "mVisibleType", -1))
                    .append(" tv=").append(intField(cv, "mTransformationStartVisibleType", -2));
        }
        if (root) {
            Object container = invokeNoArg(view, "getChildrenContainer");
            if (container != null) {
                Object actual = invokeNoArg(container, "getActualHeight");
                s.append(" ccH=").append(actual == null ? "?" : actual)
                        .append(" ccSH=").append(((View) container).getHeight());
            }
        }
        log(s.toString());
    }

    private static void sampleHeader(String slot, View header) {
        StringBuilder s = new StringBuilder(150);
        s.append("k=HEADER slot=").append(slot).append(" view=").append(viewTag(header));
        appendGeometry(s, header, "h");
        log(s.toString());
    }

    private static void appendGeometry(StringBuilder s, View view, String prefix) {
        s.append(' ').append(prefix).append('=').append(viewTag(view));
        s.append(' ').append(prefix).append('h').append('=').append(view.getHeight());
        Object actual = invokeNoArg(view, "getActualHeight");
        if (actual instanceof Number) {
            s.append(' ').append(prefix).append("ah=").append(((Number) actual).intValue());
        }
        s.append(' ').append(prefix).append("ty=").append(view.getTranslationY());
        s.append(' ').append(prefix).append("a=").append(view.getAlpha());
        s.append(' ').append(prefix).append("sx=").append(view.getScaleX());
        s.append(' ').append(prefix).append("sy=").append(view.getScaleY());
        s.append(' ').append(prefix).append("vis=").append(view.getVisibility());
    }

    private static String role(Object owner, View view) {
        StringBuilder r = new StringBuilder();
        r.append("cls=").append(view == null ? "null" : simpleName(view));
        if (view == null) return r.toString();
        Object parent = view.getParent();
        r.append(",parent=").append(parent == null ? "-" : simpleName(parent));
        try {
            Object stackAnimator = field(owner, "this$0");
            Object injector = field(stackAnimator, "mInjector");
            List<?> expanding = asList(field(injector, "groupExpandingViews"));
            List<?> collapsing = asList(field(injector, "groupCollapseViews"));
            String hit = findRole(expanding, "EX", view);
            if (hit == null) hit = findRole(collapsing, "CO", view);
            if (hit != null) r.append(',').append(hit);
        } catch (Throwable ignored) { }
        return r.toString();
    }

    private static String findRole(List<?> containers, String list, View view) {
        if (containers == null) return null;
        for (Object container : containers) {
            if (!(container instanceof View)) continue;
            try {
                Object containerInjector = field(container, "mInjector");
                List<?> attached = asList(invokeNoArg(container, "getAttachedChildren"));
                int total = attached == null ? 0 : attached.size();
                int rowIndex = identityIndex(attached, view);
                if (rowIndex >= 0) {
                    return "role=child,list=" + list + ",idx=" + rowIndex + ",total=" + total;
                }
                Object ownChildren = invokeNoArg(view, "getChildrenContainer");
                if (ownChildren == container) {
                    return "role=groupRoot,list=" + list + ",total=" + total;
                }
                Object backgroundIndex = invokeOne(containerInjector,
                        "getAnimatingBackgroundViewIndex", view);
                if (backgroundIndex instanceof Number && ((Number) backgroundIndex).intValue() >= 0) {
                    return "role=background,list=" + list + ",idx=" + backgroundIndex
                            + ",total=" + total;
                }
                View parent = view.getParent() instanceof View ? (View) view.getParent() : null;
                if (parent != null && simpleName(parent).contains("NotificationContentView")) {
                    Object contentIndex = invokeOne(containerInjector,
                            "getAnimatingContentViewIndex", parent);
                    if (contentIndex instanceof Number && ((Number) contentIndex).intValue() >= 0) {
                        return "role=contentChild,list=" + list + ",idx=" + contentIndex
                                + ",total=" + total;
                    }
                }
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static int identityIndex(List<?> list, Object target) {
        if (list == null) return -1;
        for (int i = 0; i < list.size(); i++) if (list.get(i) == target) return i;
        return -1;
    }

    private static List<?> asList(Object value) {
        return value instanceof List ? (List<?>) value : null;
    }

    private static String filterString(Object filter) {
        if (filter == null) return "null";
        try {
            Object injector = field(filter, "mInjector");
            return "A" + boolInt(field(filter, "animateAlpha"))
                    + "H" + boolInt(field(filter, "animateHeight"))
                    + "T" + boolInt(field(filter, "animateTopInset"))
                    + "X" + boolInt(field(filter, "animateX"))
                    + "Y" + boolInt(field(filter, "animateY"))
                    + "Z" + boolInt(field(filter, "animateZ"))
                    + "S" + boolInt(field(filter, "animateScale"))
                    + "DS" + boolInt(field(filter, "animateHideSensitive"))
                    + "D" + boolInt(field(filter, "hasDelays"))
                    + "G" + boolInt(field(filter, "hasGoToFullShadeEvent"))
                    + "GE" + boolInt(field(injector, "hasGroupExpandingEvent"));
        } catch (Throwable t) {
            return simpleName(filter);
        }
    }

    private static String curveString(Object curve) {
        if (curve == null) return "null";
        try {
            float r = floatField(curve, "r");
            float w = floatField(curve, "w");
            float c2 = floatField(curve, "c2");
            return "physic(r=" + bits(r) + ",w=" + bits(w) + ",c2=" + bits(c2) + ")";
        } catch (Throwable ignored) {
            return simpleName(curve);
        }
    }

    private static String stateString(Object state) {
        if (state == null) return "null";
        try {
            return "h=" + intField(state, "height", -1)
                    + ",y=" + floatField(state, "mYTranslation")
                    + ",a=" + floatField(state, "mAlpha")
                    + ",sx=" + floatField(state, "mScaleX")
                    + ",sy=" + floatField(state, "mScaleY")
                    + ",z=" + floatField(state, "mZTranslation")
                    + ",ct=" + intField(state, "clipTopAmount", -1)
                    + ",cb=" + intField(state, "clipBottomAmount", -1)
                    + ",hidden=" + boolInt(field(state, "hidden"))
                    + ",gone=" + boolInt(field(state, "gone"));
        } catch (Throwable t) {
            return simpleName(state);
        }
    }

    private static String viewGeometry(View view) {
        if (view == null) return "null";
        return "{" + viewTag(view) + " h=" + view.getHeight()
                + ",ty=" + view.getTranslationY() + ",a=" + view.getAlpha()
                + ",sx=" + view.getScaleX() + ",sy=" + view.getScaleY()
                + ",vis=" + view.getVisibility() + "}";
    }

    private static String viewTag(Object value) {
        if (!(value instanceof View)) return value == null ? "null" : simpleName(value);
        View v = (View) value;
        return simpleName(v) + "@" + Integer.toHexString(System.identityHashCode(v));
    }

    private static String simpleName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static String propertyName(Object property) {
        if (property instanceof android.util.Property) {
            try { return ((android.util.Property<?, ?>) property).getName(); }
            catch (Throwable ignored) { }
        }
        return property == null ? "null" : simpleName(property);
    }

    private static float currentProperty(View view, String name) {
        switch (name) {
            case "alpha": return view.getAlpha();
            case "scaleX": return view.getScaleX();
            case "scaleY": return view.getScaleY();
            case "translationX": return view.getTranslationX();
            case "translationY": return view.getTranslationY();
            case "translationZ": return view.getTranslationZ();
            case "x": return view.getX();
            case "y": return view.getY();
            default: return Float.NaN;
        }
    }

    private static String safeMessage(Throwable t) {
        String msg = t.getMessage();
        return msg == null ? t.getClass().getSimpleName() : t.getClass().getSimpleName() + ":" + msg;
    }

    private static Field findField(Object target, String name) throws NoSuchFieldException {
        if (target == null) return null;
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object field(Object target, String name) {
        try {
            Field f = findField(target, name);
            return f == null ? null : f.get(target);
        } catch (Throwable ignored) { return null; }
    }

    private static int intField(Object target, String name, int fallback) {
        Object value = field(target, name);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    private static long longField(Object target, String name, long fallback) {
        Object value = field(target, name);
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }

    private static float floatField(Object target, String name) {
        Object value = field(target, name);
        if (!(value instanceof Number)) throw new IllegalArgumentException(name);
        return ((Number) value).floatValue();
    }

    private static int boolInt(Object value) {
        return Boolean.TRUE.equals(value) ? 1 : 0;
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Method m = type.getDeclaredMethod(name);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (NoSuchMethodException ignored) {
                type = type.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Object invokeOne(Object target, String name, Object argument) {
        if (target == null || argument == null) return null;
        Class<?> type = target.getClass();
        while (type != null) {
            for (Method m : type.getDeclaredMethods()) {
                if (!name.equals(m.getName()) || m.getParameterCount() != 1) continue;
                Class<?> param = m.getParameterTypes()[0];
                if (!param.isInstance(argument)) continue;
                try {
                    m.setAccessible(true);
                    return m.invoke(target, argument);
                } catch (Throwable ignored) {
                    return null;
                }
            }
            type = type.getSuperclass();
        }
        return null;
    }

    private static String bits(float value) {
        return Integer.toHexString(Float.floatToRawIntBits(value));
    }
}
