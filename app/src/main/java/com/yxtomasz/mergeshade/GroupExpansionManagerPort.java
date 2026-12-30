package com.yxtomasz.mergeshade;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure port of GroupExpansionManagerImpl's state/notification core.
 *
 * <p>setGroupExpanded only changes the expanded-key set and notifies registered listeners when
 * membership actually changed — native performs the listener loop only inside that change check.
 * The host maps the entry key back to its TreeRow and updates NotificationChildrenContainer via
 * setChildrenExpanded, mirroring the native OnGroupExpansionChangeListener consumer.
 */
final class GroupExpansionManagerPort {
    interface OnGroupExpansionChangeListener {
        void onGroupExpansionChange(boolean expanded, String key);
    }

    private final Set<String> expandedKeys = new LinkedHashSet<>();
    private final Set<OnGroupExpansionChangeListener> listeners = new LinkedHashSet<>();

    boolean isGroupExpanded(String key) {
        return key != null && expandedKeys.contains(key);
    }

    /** @return true when membership changed and listeners were notified. */
    boolean setGroupExpanded(String key, boolean expanded) {
        if (key == null) return false;
        boolean changed = expanded ? expandedKeys.add(key) : expandedKeys.remove(key);
        if (!changed) return false;
        List<OnGroupExpansionChangeListener> snapshot = new ArrayList<>(listeners);
        for (OnGroupExpansionChangeListener listener : snapshot) {
            listener.onGroupExpansionChange(expanded, key);
        }
        return true;
    }

    /**
     * Native collapseGroups(): clear the authoritative set and notify each
     * changed group once. The host uses this when the shade leaves its expanded
     * state, instead of synthesizing user clicks on whichever row Views exist.
     */
    List<String> clearAll() {
        List<String> cleared = new ArrayList<>(expandedKeys);
        expandedKeys.clear();
        for (String key : cleared) notifyChanged(false, key);
        return cleared;
    }

    /** Drop keys whose group disappeared from the rendered tree. */
    List<String> retainOnly(Set<String> validKeys) {
        List<String> removed = new ArrayList<>();
        for (String key : new ArrayList<>(expandedKeys)) {
            if (validKeys != null && validKeys.contains(key)) continue;
            expandedKeys.remove(key);
            removed.add(key);
        }
        for (String key : removed) notifyChanged(false, key);
        return removed;
    }

    Set<String> snapshot() {
        return new LinkedHashSet<>(expandedKeys);
    }

    private void notifyChanged(boolean expanded, String key) {
        List<OnGroupExpansionChangeListener> snapshot = new ArrayList<>(listeners);
        for (OnGroupExpansionChangeListener listener : snapshot) {
            listener.onGroupExpansionChange(expanded, key);
        }
    }

    void addOnGroupExpansionChangeListener(OnGroupExpansionChangeListener listener) {
        if (listener != null) listeners.add(listener);
    }

    void removeOnGroupExpansionChangeListener(OnGroupExpansionChangeListener listener) {
        listeners.remove(listener);
    }

    int size() {
        return expandedKeys.size();
    }
}
