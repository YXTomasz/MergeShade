package com.yxtomasz.mergeshade;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.text.Collator;
import java.util.Locale;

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
     * Top-level display order: media controls (by app name), ongoing
     * notifications, live-progress notifications, then the existing native
     * order. Sorting is stable, so unclassified rows keep their relative
     * order and equal media app names keep theirs.
     */
    static List<StackEntryModel> sortForDisplay(List<StackEntryModel> nodes) {
        if (nodes == null || nodes.size() < 2) return nodes;
        final Collator names = Collator.getInstance(Locale.CHINA);
        names.setStrength(Collator.SECONDARY);
        List<StackEntryModel> out = new ArrayList<>(nodes);
        Collections.sort(out, (a, b) -> {
            int ta = displayTier(a);
            int tb = displayTier(b);
            if (ta != tb) return Integer.compare(ta, tb);
            if (ta == 0) return names.compare(mediaAppSortName(a), mediaAppSortName(b));
            return 0;
        });
        return out;
    }

    private static int displayTier(StackEntryModel node) {
        if (node == null) return 3;
        DataStore.Item item = node.item;
        if (node.isModuleMedia() || isMediaItem(item)) return 0;
        if (item != null && item.ongoing) return 1;
        if (item != null && item.progress >= 0
                && (item.progressMax > 0 || item.progressIndeterminate)) return 2;
        return 3;
    }

    private static boolean isMediaItem(DataStore.Item item) {
        return item != null && (item.isMedia
                || (item.template != null && item.template.contains("MediaStyle")));
    }

    private static String mediaAppSortName(StackEntryModel node) {
        DataStore.Item item = node == null ? null : node.item;
        if (item == null) return "";
        String name = item.appLabel;
        if (name == null || name.trim().isEmpty()) name = item.pkg;
        return name == null ? "" : name.trim();
    }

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

    /** Remove the synthetic SystemUI unimportant-notifications entrance row. */
    static List<StackEntryModel> withoutUnimportantEntrance(List<StackEntryModel> nodes) {
        List<StackEntryModel> out = new ArrayList<>();
        for (StackEntryModel node : nodes) {
            if (node == null) continue;
            if (node.item != null && node.item.unimportantEntrance) continue;
            if (node.children.isEmpty()) {
                out.add(node);
                continue;
            }
            List<StackEntryModel> children = withoutUnimportantEntrance(node.children);
            if (children.equals(node.children)) {
                out.add(node);
            } else if (!children.isEmpty()) {
                out.add(new StackEntryModel(node.key, node.kind, node.bundledGroup, node.item,
                        children, node.nativeState, node.special));
            }
        }
        return out;
    }

    /**
     * Temporary merge: bring MIUI-folded notifications back into the main list.
     * Listener snapshots retain Fold-filtered items (without an mIsFold field
     * after parceling), so a key missing from the native tree is the signal.
     */
    static List<StackEntryModel> withUnimportant(List<StackEntryModel> tree,
                                                  List<DataStore.Item> listenerItems) {
        Set<String> present = new HashSet<>();
        for (StackEntryModel node : tree) collectItemKeys(node, present);
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < listenerItems.size(); i++) {
            DataStore.Item item = listenerItems.get(i);
            if (item != null && item.key != null) positions.put(item.key, i);
        }
        List<StackEntryModel> out = new ArrayList<>(tree);
        int added = 0;
        for (DataStore.Item item : listenerItems) {
            if (item == null || item.key == null
                    || item.unimportantEntrance || !present.add(item.key)) continue;
            // Listener snapshots still contain Fold-filtered notifications, but
            // they carry no mIsFold flag after parceling. A key present in the
            // listener list but absent from our native tree is the folded
            // notification (media is already re-added by withModuleMedia).
            Integer posObj = positions.get(item.key);
            int position = posObj == null ? Integer.MAX_VALUE : posObj;
            int index = out.size();
            for (int i = 0; i < out.size(); i++) {
                int anchor = firstListenerPosition(out.get(i), positions);
                if (anchor != Integer.MAX_VALUE && anchor > position) {
                    index = i;
                    break;
                }
            }
            out.add(index, new StackEntryModel("n:" + item.key, "notification", false,
                    item, Collections.emptyList(), null));
            added++;
        }
        if (added > 0) {
            android.util.Log.i("MergeShade", "unimportant notifications merged back=" + added);
        }
        return out;
    }

    private static void collectItemKeys(StackEntryModel node, Set<String> out) {
        if (node == null) return;
        if (node.item != null && node.item.key != null) out.add(node.item.key);
        for (StackEntryModel child : node.children) collectItemKeys(child, out);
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
