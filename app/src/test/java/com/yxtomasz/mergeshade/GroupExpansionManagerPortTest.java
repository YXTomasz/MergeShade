package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** Native GroupExpansionManagerImpl membership-change and listener contract. */
public class GroupExpansionManagerPortTest {
    @Test
    public void setGroupExpandedNotifiesOnlyWhenMembershipChanges() {
        GroupExpansionManagerPort manager = new GroupExpansionManagerPort();
        List<String> events = new ArrayList<>();
        manager.addOnGroupExpansionChangeListener((expanded, key) ->
                events.add(key + ":" + expanded));

        assertFalse(manager.isGroupExpanded("A"));
        assertTrue(manager.setGroupExpanded("A", true));
        assertTrue(manager.isGroupExpanded("A"));
        assertFalse("same expanded state is a silent no-op",
                manager.setGroupExpanded("A", true));
        assertEquals(1, events.size());
        assertEquals("A:true", events.get(0));

        assertTrue(manager.setGroupExpanded("A", false));
        assertFalse(manager.isGroupExpanded("A"));
        assertEquals(2, events.size());
        assertEquals("A:false", events.get(1));
        assertFalse("collapsing an absent group is a silent no-op",
                manager.setGroupExpanded("A", false));
        assertEquals(2, events.size());
    }

    @Test
    public void multipleGroupsAndRemovedListenerFollowNativeSetSemantics() {
        GroupExpansionManagerPort manager = new GroupExpansionManagerPort();
        List<String> a = new ArrayList<>();
        List<String> b = new ArrayList<>();
        GroupExpansionManagerPort.OnGroupExpansionChangeListener removed =
                (expanded, key) -> a.add(key + ":" + expanded);
        manager.addOnGroupExpansionChangeListener(removed);
        manager.addOnGroupExpansionChangeListener((expanded, key) ->
                b.add(key + ":" + expanded));

        manager.setGroupExpanded("one", true);
        manager.setGroupExpanded("two", true);
        manager.setGroupExpanded("one", false);
        manager.removeOnGroupExpansionChangeListener(removed);
        manager.setGroupExpanded("two", false);

        assertEquals(3, a.size());
        assertEquals(4, b.size());
        assertTrue(manager.size() == 0);
    }

    @Test
    public void clearAllIsIdempotentAndNotifiesEveryExpandedGroupOnce() {
        GroupExpansionManagerPort manager = new GroupExpansionManagerPort();
        List<String> events = new ArrayList<>();
        manager.addOnGroupExpansionChangeListener((expanded, key) ->
                events.add(key + ":" + expanded));
        manager.setGroupExpanded("one", true);
        manager.setGroupExpanded("two", true);

        assertEquals(Arrays.asList("one", "two"), manager.clearAll());
        assertEquals(0, manager.size());
        assertTrue(manager.clearAll().isEmpty());
        assertEquals(4, events.size());
        assertTrue(events.contains("one:false"));
        assertTrue(events.contains("two:false"));
    }

    @Test
    public void retainOnlyDropsDisappearedGroups() {
        GroupExpansionManagerPort manager = new GroupExpansionManagerPort();
        manager.setGroupExpanded("keep", true);
        manager.setGroupExpanded("gone", true);

        assertEquals(Arrays.asList("gone"),
                manager.retainOnly(new HashSet<>(Arrays.asList("keep"))));
        assertTrue(manager.isGroupExpanded("keep"));
        assertFalse(manager.isGroupExpanded("gone"));
    }
}
