package com.yxtomasz.mergeshade;

import android.service.notification.NotificationListenerService.Ranking;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Capture the real SystemUI NodeSpecBuilder input without owning native row Views. */
final class NativeListBridge {
    private static final String TAG = "MergeShade";
    private static volatile List<Entry> latest;
    private static boolean loggedSpecFailure;
    private static String lastSpecKinds;

    static final class Entry {
        final String id;
        final String kind;
        final boolean bundledGroup;
        final StatusBarNotification sbn;
        final Ranking ranking;
        final NativeRowStatePort nativeState;
        final List<Entry> children;
        final NativeSpecialNodePort special;

        Entry(String id, String kind, boolean bundledGroup, StatusBarNotification sbn, Ranking ranking, List<Entry> children, NativeRowStatePort nativeState) {
            this(id, kind, bundledGroup, sbn, ranking, children, nativeState, null);
        }
        Entry(String id, String kind, boolean bundledGroup, StatusBarNotification sbn, Ranking ranking, List<Entry> children, NativeRowStatePort nativeState, NativeSpecialNodePort special) {
            this.id = id;
            this.kind = kind;
            this.bundledGroup = bundledGroup;
            this.sbn = sbn;
            this.ranking = ranking;
            this.nativeState = nativeState;
            this.special = special;
            this.children = Collections.unmodifiableList(new ArrayList<>(children));
        }
    }

    static void invalidate() { latest = null; }

    static void capture(List<?> entries, Object rootSpec) throws ReflectiveOperationException {
        List<Entry> next = new ArrayList<>();
        for (Object entry : entries) next.add(read(entry, 0));
        try {
            next = mergeSpec(next, rootSpec);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Keep known-good notification pipeline data if spec identity validation fails.
            if (!loggedSpecFailure) {
                loggedSpecFailure = true;
                Log.w(TAG, "native spec validation unavailable; keeping pipeline tree", e);
            }
        }
        boolean first = latest == null;
        latest = Collections.unmodifiableList(next);
        if (first) Log.i(TAG, "native list capture active: roots=" + next.size());
    }

    private static List<Entry> mergeSpec(List<Entry> entries, Object rootSpec)
            throws ReflectiveOperationException {
        Object rawChildren = field(rootSpec, "children");
        if (!(rawChildren instanceof List)) throw new IllegalArgumentException("invalid native spec");
        List<Entry> merged = new ArrayList<>();
        int index = 0, specialCount = 0, sectionCount = 0, ignoredCount = 0;
        for (Object child : (List<?>) rawChildren) {
            Object controller = field(child, "controller");
            if ("ExpandableNotificationRowController".equals(controller.getClass().getSimpleName())) {
                if (index >= entries.size() || !matches(entries.get(index), child, 0))
                    throw new IllegalArgumentException("native spec row identity mismatch");
                merged.add(entries.get(index++));
            } else {
                // Only list-owned special nodes are in scope. Other controllers,
                // including the device's standalone media module, are ignored.
                String name = controller.getClass().getSimpleName();
                if (!"SectionHeaderNodeControllerImpl".equals(name)
                        && !"AffordanceNodeController".equals(name)) {
                    ignoredCount++;
                    continue;
                }
                NativeSpecialNodePort special = new NativeSpecialNodePort(controller);
                merged.add(new Entry(special.key, special.kind, false, null, null,
                        Collections.emptyList(), null, special));
                specialCount++;
                if ("section".equals(special.kind)) sectionCount++;
            }
        }
        if (index != entries.size()) throw new IllegalArgumentException("native spec row count mismatch");
        String kinds = "special=" + specialCount + " sections=" + sectionCount + " ignored=" + ignoredCount;
        if (!kinds.equals(lastSpecKinds)) {
            lastSpecKinds = kinds;
            Log.i(TAG, "native node spec active: " + kinds);
        }
        return merged;
    }

    private static boolean matches(Entry entry, Object spec, int depth) throws ReflectiveOperationException {
        if (depth > 12 || entry.nativeState == null
                || !entry.nativeState.matchesController(field(spec, "controller"))) return false;
        Object raw = field(spec, "children");
        if (!(raw instanceof List) || ((List<?>) raw).size() != entry.children.size()) return false;
        List<?> children = (List<?>) raw;
        for (int i = 0; i < children.size(); i++)
            if (!matches(entry.children.get(i), children.get(i), depth + 1)) return false;
        return true;
    }

    private static Entry read(Object entry, int depth) throws ReflectiveOperationException {
        if (entry == null || depth > 12) throw new IllegalArgumentException("invalid pipeline node");
        String key = (String) field(entry, "key");
        switch (entryKind(entry.getClass())) {
            case "NotificationEntry":
                return new Entry("n:" + key, "notification", false,
                        (StatusBarNotification) field(entry, "mSbn"),
                        (Ranking) field(entry, "mRanking"), Collections.emptyList(), new NativeRowStatePort(entry, false));
            case "GroupEntry":
                Object summary = field(entry, "mSummary");
                Entry row = summary == null ? null : read(summary, depth + 1);
                return new Entry("g:" + key, "group", isBundled(summary), row == null ? null : row.sbn,
                        row == null ? null : row.ranking,
                        children(field(entry, "mUnmodifiableChildren"), depth), row == null ? null : row.nativeState);
            case "BundleEntry":
                return new Entry("b:" + key, "bundle", false, null, null,
                        children(field(entry, "children"), depth), new NativeRowStatePort(entry, true));
            default:
                throw new IllegalArgumentException("unsupported pipeline entry: " + entry.getClass().getName());
        }
    }

    /** NotificationEntry.isBundled reads its Ranking channel's bundle flag. */
    private static boolean isBundled(Object summary) throws ReflectiveOperationException {
        if (summary == null) return false;
        return Boolean.TRUE.equals(summary.getClass().getMethod("isBundled").invoke(summary));
    }
    private static String entryKind(Class<?> type) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            String name = c.getSimpleName();
            if ("NotificationEntry".equals(name) || "GroupEntry".equals(name)
                    || "BundleEntry".equals(name)) return name;
        }
        return type.getSimpleName();
    }
    private static List<Entry> children(Object value, int depth) throws ReflectiveOperationException {
        if (!(value instanceof List)) throw new IllegalArgumentException("invalid pipeline children");
        List<Entry> out = new ArrayList<>();
        for (Object item : (List<?>) value) out.add(read(item, depth + 1));
        return out;
    }

    private static Object field(Object entry, String name) throws ReflectiveOperationException {
        Class<?> type = entry.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(entry);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    static List<StackEntryModel> models() {
        List<Entry> current = latest;
        if (current == null) return null;
        List<StackEntryModel> result = new ArrayList<>();
        for (Entry entry : current) result.add(model(entry));
        return result;
    }

    private static StackEntryModel model(Entry entry) {
        if (entry.special != null) return StackEntryModel.special(entry.id, entry.kind, entry.special.snapshot());
        List<StackEntryModel> children = new ArrayList<>();
        for (Entry child : entry.children) children.add(model(child));
        DataStore.Item item = DataStore.itemFromNative(entry.sbn, entry.ranking);
        return new StackEntryModel(entry.id, entry.kind, entry.bundledGroup, item, children, entry.nativeState);
    }
}
