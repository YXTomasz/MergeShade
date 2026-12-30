package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Grouping contract for rows omitted from the main native tree. */
public class StackEntryModelCollectedGroupTest {
    private static DataStore.Item item(String key) {
        DataStore.Item item = new DataStore.Item();
        item.key = key;
        item.pkg = "pkg." + key;
        item.appLabel = "App";
        item.title = key;
        item.progress = -1;
        return item;
    }

    private static StackEntryModel leaf(String key) {
        return new StackEntryModel("n:" + key, "notification", false, item(key),
                Collections.emptyList(), null);
    }

    private static StackEntryModel appGroup(String key, String... children) {
        List<StackEntryModel> rows = new ArrayList<>();
        for (String child : children) rows.add(leaf(child));
        return new StackEntryModel("g:" + key, "group", false, item(key),
                rows, null);
    }

    private static List<String> childKeys(StackEntryModel row) {
        List<String> keys = new ArrayList<>();
        for (StackEntryModel child : row.children) keys.add(child.item.key);
        return keys;
    }

    @Test
    public void listenerOnlyRowsAreChildrenOfOneTrailingGroup() {
        List<StackEntryModel> tree = Arrays.asList(
                leaf("visible"),
                appGroup("native-group", "member-1", "member-2"));
        List<DataStore.Item> listener = new ArrayList<>();
        for (String key : Arrays.asList("visible", "member-1", "member-2",
                "more-old", "unimportant-old")) listener.add(item(key));
        DataStore.Item entrance = item("entrance");
        entrance.unimportantEntrance = true;
        listener.add(entrance);

        List<StackEntryModel> out =
                StackEntryModel.withCollectedGroup(tree, listener);

        assertEquals(3, out.size());
        StackEntryModel collected = out.get(2);
        assertTrue(collected.isCollectedGroup());
        assertEquals(StackEntryModel.COLLECTED_GROUP_KEY, collected.key);
        assertEquals(Arrays.asList("more-old", "unimportant-old"),
                childKeys(collected));
        assertEquals(2, collected.notificationCount());

        // The existing native group and its members are untouched.
        StackEntryModel nativeGroup = out.get(1);
        assertFalse(nativeGroup.isCollectedGroup());
        assertEquals(Arrays.asList("member-1", "member-2"),
                childKeys(nativeGroup));
    }

    @Test
    public void existingNestedRowsAreNotDuplicatedIntoCollectedGroup() {
        List<StackEntryModel> tree = Collections.singletonList(
                appGroup("native-group", "member-1", "member-2"));
        List<DataStore.Item> listener = Arrays.asList(
                item("member-1"), item("member-2"), item("member-1"));

        assertSame(tree, StackEntryModel.withCollectedGroup(tree, listener));
    }

    @Test
    public void moduleMediaIsNotAbsorbedByCollectedGroup() {
        DataStore.Item media = item("media");
        media.isMedia = true;
        List<StackEntryModel> tree = new ArrayList<>();
        tree.add(leaf("visible"));

        List<StackEntryModel> withMedia = StackEntryModel.withModuleMedia(
                tree, Arrays.asList(item("visible"), media));
        List<StackEntryModel> out = StackEntryModel.withCollectedGroup(
                withMedia, Arrays.asList(item("visible"), media));

        assertEquals(2, out.size());
        boolean foundMedia = false;
        for (StackEntryModel row : out) {
            if ("module-media".equals(row.kind)) foundMedia = true;
            assertFalse(row.isCollectedGroup());
        }
        assertTrue(foundMedia);
    }

    @Test
    public void collectedGroupIsSortedAfterAllRegularRows() {
        StackEntryModel ongoing = leaf("ongoing");
        ongoing.item.ongoing = true;
        List<StackEntryModel> withGroup = StackEntryModel.withCollectedGroup(
                Collections.singletonList(leaf("regular")),
                Arrays.asList(item("regular"), item("collected")));
        List<StackEntryModel> rows = new ArrayList<>(withGroup);
        rows.add(0, ongoing);

        List<StackEntryModel> sorted = StackEntryModel.sortForDisplay(rows);

        assertEquals(3, sorted.size());
        assertTrue(sorted.get(0).item.ongoing);
        assertEquals("regular", sorted.get(1).item.key);
        assertNotNull(sorted.get(2).item);
        assertTrue(sorted.get(2).isCollectedGroup());
    }
}
