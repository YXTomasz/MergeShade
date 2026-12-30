package com.yxtomasz.mergeshade;

/**
 * Minimal native-shaped animation event for the removal / refill branch.
 * View references stay Object-typed so this state layer is independently
 * testable on the JVM.
 */
final class AnimationEventPort {
    static final int ADD = 0;
    static final int REMOVE = 1;
    static final int REMOVE_SWIPED_OUT = 2;
    static final int TOP_PADDING_CHANGED = 3;
    static final int ACTIVATED_CHILD = 4;
    static final int DIM = 5;
    static final int CHANGE_POSITION = 6;
    static final int GO_TO_FULL_SHADE = 7;
    static final int HIDE_SENSITIVE = 8;
    static final int VIEW_RESIZE = 9;
    static final int GROUP_EXPANSION_CHANGED = 10;
    static final int HEADS_UP_APPEAR = 11;
    static final int HEADS_UP_DISAPPEAR = 12;
    static final int HEADS_UP_DISAPPEAR_CLICK = 13;
    static final int HEADS_UP_OTHER = 14;
    static final int EVERYTHING = 15;
    static final int HEADS_UP_CYCLING_OUT = 16;
    static final int HEADS_UP_CYCLING_IN = 17;

    /** NotificationStackScrollLayout$AnimationEvent.LENGTHS (0..17). */
    static final long[] LENGTHS = {
            0x1d0L, 0x1d0L, 0x168L, 0x168L, 0x0dcL, 0x0dcL, 0x168L, 0x1c0L,
            0x168L, 0x168L, 0x168L, 0x258L, 0x190L, 0x190L, 0x168L, 0x168L,
            0x190L, 0x190L
    };

    final int animationType;
    final long length;
    final AnimationFilterPort filter;
    final Object changingView;
    Object viewAfterChangingView;

    AnimationEventPort(int animationType, long length, Object changingView) {
        this.animationType = animationType;
        this.length = length;
        this.filter = AnimationFilterPort.forEventType(animationType);
        this.changingView = changingView;
    }

    AnimationEventPort(int animationType, Object changingView) {
        this(animationType, LENGTHS[animationType], changingView);
    }

    static AnimationEventPort removeSwipedOut(Object view) {
        return new AnimationEventPort(REMOVE_SWIPED_OUT, view);
    }

    static AnimationEventPort remove(Object view) {
        return new AnimationEventPort(REMOVE, view);
    }

    static AnimationEventPort viewResize(Object view) {
        return new AnimationEventPort(VIEW_RESIZE, view);
    }

    static AnimationEventPort add(Object view) {
        return new AnimationEventPort(ADD, view);
    }

    static AnimationEventPort hideSensitive() {
        return new AnimationEventPort(HIDE_SENSITIVE, null);
    }
}
