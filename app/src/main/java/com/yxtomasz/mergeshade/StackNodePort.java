package com.yxtomasz.mergeshade;

import android.view.View;

/** Persistent key, view and calculated state. */
final class StackNodePort {
    final String key;
    final View view;
    final ExpandableViewStatePort state = new ExpandableViewStatePort();
    String kind;
    boolean clearable;
    boolean isBundle() { return "bundle".equals(kind); }
    boolean isSection() { return "section".equals(kind); }

    StackNodePort(String key, View view) {
        this.key = key;
        this.view = view;
    }
}
