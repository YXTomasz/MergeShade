package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Content updates must not be mistaken for a rendered tree replacement. */
public class StackEntryModelStructureTest {
    private static DataStore.Item item(String key, String title, int progress) {
        DataStore.Item item = new DataStore.Item();
        item.key = key;
        item.title = title;
        item.text = "text";
        item.progress = progress;
        item.progressMax = 100;
        return item;
    }

    private static StackEntryModel leaf(String key, DataStore.Item item) {
        return new StackEntryModel("n:" + key, "notification", false, item,
                Collections.emptyList(), null);
    }

    private static StackEntryModel group(String key, boolean bundled,
                                         List<StackEntryModel> children) {
        return new StackEntryModel("g:" + key, bundled ? "bundle" : "group",
                bundled, item(key, "group", -1), children, null);
    }

    @Test
    public void contentChangesKeepTheSameStructure() {
        List<StackEntryModel> before = Arrays.asList(
                group("g", false, Arrays.asList(
                        leaf("a", item("a", "A", 10)),
                        leaf("b", item("b", "B", 20)))),
                leaf("c", item("c", "C", 30)));
        List<StackEntryModel> after = Arrays.asList(
                group("g", false, Arrays.asList(
                        leaf("a", item("a", "A updated", 11)),
                        leaf("b", item("b", "B", 20)))),
                leaf("c", item("c", "C", 31)));

        assertEquals(StackEntryModel.structureSignature(before),
                StackEntryModel.structureSignature(after));
    }

    @Test
    public void rootMembershipAndOrderAreStructural() {
        List<StackEntryModel> a = Arrays.asList(
                leaf("a", item("a", "A", 1)), leaf("b", item("b", "B", 2)));
        List<StackEntryModel> reversed = Arrays.asList(a.get(1), a.get(0));
        List<StackEntryModel> added = Arrays.asList(a.get(0), a.get(1),
                leaf("c", item("c", "C", 3)));
        List<StackEntryModel> removed = Collections.singletonList(a.get(0));

        assertNotEquals(StackEntryModel.structureSignature(a),
                StackEntryModel.structureSignature(reversed));
        assertNotEquals(StackEntryModel.structureSignature(a),
                StackEntryModel.structureSignature(added));
        assertNotEquals(StackEntryModel.structureSignature(a),
                StackEntryModel.structureSignature(removed));
    }

    @Test
    public void groupChildOrderAndMembershipAreStructural() {
        StackEntryModel a = leaf("a", item("a", "A", 1));
        StackEntryModel b = leaf("b", item("b", "B", 2));
        StackEntryModel c = leaf("c", item("c", "C", 3));

        String before = group("g", true, Arrays.asList(a, b)).structureSignature();
        String reordered = group("g", true, Arrays.asList(b, a)).structureSignature();
        String added = group("g", true, Arrays.asList(a, b, c)).structureSignature();

        assertNotEquals(before, reordered);
        assertNotEquals(before, added);
    }

    @Test
    public void renderedKindsAndDuplicateKeysAreStructural() {
        StackEntryModel a = leaf("a", item("a", "A", 1));
        StackEntryModel sameKeyDifferentKind = new StackEntryModel(
                "n:a", "module-media", false, item("a", "A", 1),
                Collections.emptyList(), null);
        StackEntryModel sameKeyDifferentBundleFlag = new StackEntryModel(
                "g:g", "group", true, item("g", "group", -1),
                Collections.emptyList(), null);
        StackEntryModel group = group("g", false, Collections.emptyList());

        assertNotEquals(a.structureSignature(), sameKeyDifferentKind.structureSignature());
        assertNotEquals(group.structureSignature(),
                sameKeyDifferentBundleFlag.structureSignature());
    }

    @Test
    public void renderedRootsSkipSpecialsAndDuplicates() {
        StackEntryModel a = leaf("a", item("a", "A", 1));
        StackEntryModel b = leaf("b", item("b", "B", 2));
        StackEntryModel special = StackEntryModel.special("special", "affordance",
                new NativeSpecialNodePort.Snapshot(true, "more"));
        List<StackEntryModel> withIgnored = Arrays.asList(a, special, a, b);

        assertEquals(Arrays.asList(a, b), StackEntryModel.renderedRoots(withIgnored));
        assertEquals(StackEntryModel.structureSignature(Arrays.asList(a, b)),
                StackEntryModel.structureSignature(withIgnored));
    }

    @Test
    public void groupNotificationKeysExcludeSyntheticGroupKeys() {
        StackEntryModel group = group("g", false, Arrays.asList(
                leaf("a", item("a", "A", 1)),
                group("nested", true, Collections.singletonList(
                        leaf("b", item("b", "B", 2))))));

        assertEquals(new java.util.HashSet<>(Arrays.asList("a", "b")),
                group.notificationKeys());
    }
}
