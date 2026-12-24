package com.yxtomasz.mergeshade;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

/** Module-side render model; group summary is the group's own content, not another root. */
final class StackEntryModel {
    final String key;
    final String kind;
    final boolean bundledGroup;
    final DataStore.Item item;
    final NativeRowStatePort nativeState;
    final List<StackEntryModel> children;
    final NativeSpecialNodePort.Snapshot special;

    StackEntryModel(String key, String kind, boolean bundledGroup, DataStore.Item item, List<StackEntryModel> children, NativeRowStatePort nativeState) {
        this(key, kind, bundledGroup, item, children, nativeState, null);
    }

    private StackEntryModel(String key, String kind, boolean bundledGroup, DataStore.Item item,
                            List<StackEntryModel> children, NativeRowStatePort nativeState, NativeSpecialNodePort.Snapshot special) {
        this.key = key;
        this.kind = kind;
        this.bundledGroup = bundledGroup;
        this.item = item;
        this.nativeState = nativeState;
        this.special = special;
        this.children = Collections.unmodifiableList(new ArrayList<>(children));
    }

    static StackEntryModel special(String key, String kind, NativeSpecialNodePort.Snapshot data) {
        return new StackEntryModel(key, kind, false, null, Collections.emptyList(), null, data);
    }

    static List<StackEntryModel> flat(List<DataStore.Item> items) {
        List<StackEntryModel> out = new ArrayList<>();
        for (DataStore.Item item : items) {
            if (item != null && item.key != null)
                out.add(new StackEntryModel("n:" + item.key, "notification", false, item, Collections.emptyList(), null));
        }
        return out;
    }

    boolean isModuleMedia() { return "module-media".equals(kind); }

    /**
     * Media remains a module-owned item from the existing listener snapshot/ranking.
     * Remove only duplicate media keys from the native tree, preserve the relative
     * order of all other native roots, and anchor media to the listener ordering.
     */
    static List<StackEntryModel> withModuleMedia(List<StackEntryModel> tree, List<DataStore.Item> listenerItems) {
        Map<String, Integer> positions = new HashMap<>();
        Set<String> mediaKeys = new HashSet<>();
        List<DataStore.Item> media = new ArrayList<>();
        for (int i = 0; i < listenerItems.size(); i++) {
            DataStore.Item item = listenerItems.get(i);
            if (item == null || item.key == null) continue;
            positions.put(item.key, i);
            if ((item.isMedia || (item.template != null && item.template.contains("MediaStyle")))
                    && mediaKeys.add(item.key)) media.add(item);
        }
        if (media.isEmpty()) return tree;
        List<StackEntryModel> out = new ArrayList<>();
        for (StackEntryModel node : tree) {
            StackEntryModel filtered = withoutMedia(node, mediaKeys);
            if (filtered != null) out.add(filtered);
        }
        for (DataStore.Item item : media) {
            int position = positions.get(item.key);
            int index = out.size();
            for (int i = 0; i < out.size(); i++) {
                int anchor = firstListenerPosition(out.get(i), positions);
                if (anchor != Integer.MAX_VALUE && anchor > position) {
                    index = i;
                    // A section label stays attached to its actual native notifications.
                    while (index > 0 && out.get(index - 1).special != null) index--;
                    break;
                }
            }
            out.add(index, new StackEntryModel("module-media:" + item.key, "module-media", false,
                    item, Collections.emptyList(), null));
        }
        return out;
    }

    private static StackEntryModel withoutMedia(StackEntryModel node, Set<String> mediaKeys) {
        if (node.item != null && mediaKeys.contains(node.item.key) && "notification".equals(node.kind))
            return null;
        if (node.children.isEmpty()) return node;
        List<StackEntryModel> children = new ArrayList<>();
        for (StackEntryModel child : node.children) {
            StackEntryModel filtered = withoutMedia(child, mediaKeys);
            if (filtered != null) children.add(filtered);
        }
        if (children.isEmpty() && !node.children.isEmpty()) return null;
        if (children.equals(node.children)) return node;
        return new StackEntryModel(node.key, node.kind, node.bundledGroup, node.item,
                children, node.nativeState, node.special);
    }

    private static int firstListenerPosition(StackEntryModel node, Map<String, Integer> positions) {
        int first = node.item == null ? Integer.MAX_VALUE :
                positions.getOrDefault(node.item.key, Integer.MAX_VALUE);
        for (StackEntryModel child : node.children) first = Math.min(first, firstListenerPosition(child, positions));
        return first;
    }

    int notificationCount() {
        int count = item != null && ("notification".equals(kind) || isModuleMedia()) ? 1 : 0;
        for (StackEntryModel child : children) count += child.notificationCount();
        return count;
    }

    boolean hasClearable() {
        if (item != null && item.clearable) return true;
        for (StackEntryModel child : children) if (child.hasClearable()) return true;
        return false;
    }
}
