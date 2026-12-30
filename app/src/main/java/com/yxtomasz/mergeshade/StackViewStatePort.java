package com.yxtomasz.mergeshade;

import android.view.View;

/** Settled stack row properties, independent of notification-row height and clipping. */
class StackViewStatePort {
    float xTranslation;
    float yTranslation;
    float zTranslation;
    float scaleX = 1f;
    float scaleY = 1f;
    float alpha = 1f;
    boolean gone;
    boolean hidden;

    void reset(View view) {
        gone = view.getVisibility() == View.GONE;
        hidden = false;
        alpha = 1f;
        // Targets must not inherit values written by a transition on the same View.
        xTranslation = 0f;
        yTranslation = 0f;
        zTranslation = 0f;
        scaleX = 1f;
        scaleY = 1f;
    }

    void applyToView(View view) {
        if (!NotificationStackHostPort.isModalSourceHidden(view)) {
            view.setVisibility(gone ? View.GONE : hidden ? View.INVISIBLE : View.VISIBLE);
        }
        view.setTranslationX(xTranslation);
        view.setTranslationY(yTranslation);
        view.setTranslationZ(zTranslation);
        // Do not write scale here: TreeRow's long-press scale is owned by its
        // press animator. Refreshing stack state during a hold used to reset
        // that scale to 1 and made the modal take over at full size.
        view.setAlpha(alpha);
    }
}
