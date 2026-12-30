package com.yxtomasz.mergeshade;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.text.Collator;
import java.util.Locale;

/** Module-side render model; group summary is the group's own content, not another root. */
final class StackEntryModel {
    static final String COLLECTED_GROUP_KEY = "collected:more";
    static final String COLLECTED_GROUP_KIND = "collected-group";
    static final String COLLECTED_GROUP_LABEL = "更多通知";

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

    boolean isCollectedGroup() { return COLLECTED_GROUP_KIND.equals(kind); }

    /**
     * Top-level entries rendered by the stack host, in their original order.
     * Special nodes are owned by other hosts and duplicate keys are ignored by
     * the tree binder.
     */
    static List<StackEntryModel> renderedRoots(List<StackEntryModel> entries) {
        List<StackEntryModel> out = new ArrayList<>();
        if (entries == null) return out;
        Set<String> seen = new HashSet<>();
        for (StackEntryModel entry : entries) {
            if (entry == null || entry.key == null || entry.special != null
                    || !seen.add(entry.key)) continue;
            out.add(entry);
        }
        return out;
    }

    /**
     * Identity of the rendered tree, excluding notification content. Progress,
     * title, text and other item values may change without changing this key;
     * keys, row kinds, group geometry flags, child membership and order may not.
     */
    String structureSignature() {
        StringBuilder out = new StringBuilder();
        appendStructure(out, this);
        return out.toString();
    }

    static String structureSignature(List<StackEntryModel> entries) {
        List<StackEntryModel> roots = renderedRoots(entries);
        StringBuilder out = new StringBuilder();
        out.append(roots.size()).append('[');
        for (StackEntryModel root : roots) appendStructure(out, root);
        out.append(']');
        return out.toString();
    }

    private static void appendStructure(StringBuilder out, StackEntryModel node) {
        appendPart(out, node.key);
        appendPart(out, node.kind);
        out.append(node.bundledGroup ? '1' : '0');
        out.append(node.special != null ? 'S' : 'R');
        Set<String> seen = new HashSet<>();
        List<StackEntryModel> children = new ArrayList<>();
        for (StackEntryModel child : node.children) {
            if (child == null || child.key == null || !seen.add(child.key)) continue;
            children.add(child);
        }
        out.append(children.size()).append('[');
        for (StackEntryModel child : children) appendStructure(out, child);
        out.append(']');
    }

    private static void appendPart(StringBuilder out, String value) {
        if (value == null) {
            out.append("-;");
            return;
        }
        out.append(value.length()).append(':').append(value).append(';');
    }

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
        if (node.isCollectedGroup()) return 4;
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
     * Native's main tree omits both notifications folded into "more" sections
     * and unimportant notifications. The listener snapshot still contains
     * them. Keep those rows together in one module-owned collapsed group
     * instead of flattening every missing key into a top-level notification.
     */
    static List<StackEntryModel> withCollectedGroup(List<StackEntryModel> tree,
                                                     List<DataStore.Item> listenerItems) {
        Set<String> present = new HashSet<>();
        for (StackEntryModel node : tree) collectItemKeys(node, present);
        List<StackEntryModel> collected = new ArrayList<>();
        for (DataStore.Item item : listenerItems) {
            if (item == null || item.key == null
                    || item.unimportantEntrance || !present.add(item.key)) continue;
            collected.add(new StackEntryModel("n:" + item.key, "notification", false,
                    item, Collections.emptyList(), null));
        }
        if (collected.isEmpty()) return tree;
        DataStore.Item summary = new DataStore.Item();
        summary.key = COLLECTED_GROUP_KEY;
        summary.appLabel = COLLECTED_GROUP_LABEL;
        summary.title = "";
        summary.text = "";
        summary.progress = -1;
        StackEntryModel group = new StackEntryModel(COLLECTED_GROUP_KEY,
                COLLECTED_GROUP_KIND, false, summary, collected, null);
        List<StackEntryModel> out = new ArrayList<>(tree);
        out.add(group);
        return out;
    }

    private static void collectItemKeys(StackEntryModel node, Set<String> out) {
        if (node == null) return;
        if (node.item != null && node.item.key != null) out.add(node.item.key);
        for (StackEntryModel child : node.children) collectItemKeys(child, out);
    }

    /**
     * A listener snapshot is delivered before SystemUI's NodeSpecBuilder has
     * rebuilt its tree for a freshly posted notification. If that item were
     * rendered immediately, withCollectedGroup() would put it into the tail
     * "更多通知" group for one frame, and the next refresh would remove that
     * placeholder and play the real ADD animation at the correct position.
     * Return the first fresh important item still missing from the native tree
     * so the caller can wait for the native capture instead of rendering it.
     */
    static String pendingNativeCaptureKey(List<StackEntryModel> nativeTree,
                                          List<DataStore.Item> items,
                                          long nowMs, long graceMs) {
        if (nativeTree == null || items == null) return null;
        Set<String> present = new HashSet<>();
        for (StackEntryModel node : nativeTree) collectItemKeys(node, present);
        for (DataStore.Item item : items) {
            if (item == null || item.key == null) continue;
            if (item.unimportant || item.unimportantEntrance) continue;
            // Module-owned media rows intentionally do not need a native row.
            if (item.isMedia || (item.template != null
                    && item.template.contains("MediaStyle"))) continue;
            if (present.contains(item.key)) continue;
            long age = nowMs - item.time;
            if (age >= 0L && age < graceMs) return item.key;
        }
        return null;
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

    /** Real notification keys owned by this node, excluding synthetic group keys. */
    Set<String> notificationKeys() {
        Set<String> keys = new LinkedHashSet<>();
        collectNotificationKeys(this, keys);
        return keys;
    }

    private static void collectNotificationKeys(StackEntryModel node, Set<String> out) {
        if (node == null) return;
        if (node.item != null && node.item.key != null
                && ("notification".equals(node.kind) || node.isModuleMedia())) {
            out.add(node.item.key);
        }
        for (StackEntryModel child : node.children) {
            collectNotificationKeys(child, out);
        }
    }

    boolean hasClearable() {
        if (item != null && item.clearable) return true;
        for (StackEntryModel child : children) if (child.hasClearable()) return true;
        return false;
    }
}
