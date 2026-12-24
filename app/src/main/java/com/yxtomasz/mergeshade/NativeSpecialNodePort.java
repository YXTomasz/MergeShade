package com.yxtomasz.mergeshade;


import android.view.View;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;


/** Weak link to a non-notification NodeController; never takes ownership of its View. */
final class NativeSpecialNodePort {
    final String kind;
    final String key;
    private final WeakReference<Object> controller;

    NativeSpecialNodePort(Object controller) throws ReflectiveOperationException {
        this.controller = new WeakReference<>(controller);
        String name = controller.getClass().getSimpleName();
        if ("SectionHeaderNodeControllerImpl".equals(name)) kind = "section";
        else if ("AffordanceNodeController".equals(name)) kind = "onboarding";
        else kind = "unsupported";
        Object label = controller.getClass().getMethod("getNodeLabel").invoke(controller);
        key = "special:" + kind + ":" + name + ":" + String.valueOf(label);
    }

    static final class Snapshot {
        final boolean visible;
        final String text;


        Snapshot(boolean visible, String text) {
            this.visible = visible;
            this.text = text;

        }
    }

    Snapshot snapshot() {
        try {
            Object source = controller.get();
            if (source == null) return new Snapshot(false, "");
            Object rawView = source.getClass().getMethod("getView").invoke(source);
            if (!(rawView instanceof View)) return new Snapshot(false, "");
            View view = (View) rawView;
            boolean visible = view.getVisibility() == View.VISIBLE;
            if ("section".equals(kind)) {
                Object label = field(view, "mLabelView");
                String text = label instanceof TextView && ((TextView) label).getText() != null
                        ? ((TextView) label).getText().toString() : "";
                return new Snapshot(visible && !text.isEmpty(), text);
            }
            // Preserve topology for onboarding/unknown nodes, but do not offer
            // inert controls or fabricate a replacement for an unported binder.
            return new Snapshot(false, "");
        } catch (ReflectiveOperationException | RuntimeException e) {
            return new Snapshot(false, "");
        }
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }
}