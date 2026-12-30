package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** Group-scoped cancel must not broaden to the whole package. */
public class DataStoreCancelKeysTest {
    private static DataStore.Item item(String key, boolean clearable) {
        DataStore.Item item = new DataStore.Item();
        item.key = key;
        item.clearable = clearable;
        return item;
    }

    @Test
    public void selectsOnlyClearableMembersOfTheRenderedGroup() {
        DataStore.Item otherGroup = item("other", true);
        DataStore.Item nonClearable = item("member-ongoing", false);
        DataStore.Item duplicate = item("member-a", true);

        assertEquals(Arrays.asList("member-a", "member-b"),
                DataStore.selectKeysForCancel(
                        Arrays.asList("member-a", "member-b", "member-ongoing"),
                        Arrays.asList(item("member-a", true), nonClearable,
                                item("member-b", true), duplicate, otherGroup)));
    }

    @Test
    public void emptyInputNeverSelectsAnything() {
        assertEquals(Collections.emptyList(),
                DataStore.selectKeysForCancel(Collections.emptyList(),
                        Collections.singletonList(item("a", true))));
    }
}
