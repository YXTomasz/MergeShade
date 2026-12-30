package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** A fresh listener item must wait for SystemUI's rebuilt tree before render. */
public class StackEntryModelNativeLagTest {
    private static DataStore.Item item(String key, long time) {
        DataStore.Item item = new DataStore.Item();
        item.key = key;
        item.time = time;
        return item;
    }

    private static StackEntryModel leaf(DataStore.Item item) {
        return new StackEntryModel("n:" + item.key, "notification", false, item,
                Collections.emptyList(), null);
    }

    @Test
    public void freshImportantItemMissingFromNativeTreeIsDeferred() {
        long now = 1_000_000L;
        DataStore.Item fresh = item("new", now - 100L);
        assertEquals("new", StackEntryModel.pendingNativeCaptureKey(
                Collections.singletonList(leaf(item("old", now - 5000L))),
                Arrays.asList(item("old", now - 5000L), fresh), now, 1200L));
    }

    @Test
    public void capturedItemOrExpiredGraceIsNotDeferred() {
        long now = 1_000_000L;
        DataStore.Item captured = item("new", now - 100L);
        assertNull(StackEntryModel.pendingNativeCaptureKey(
                Arrays.asList(leaf(item("old", now - 5000L)), leaf(captured)),
                Collections.singletonList(captured), now, 1200L));
        assertNull(StackEntryModel.pendingNativeCaptureKey(
                Collections.singletonList(leaf(item("old", now - 5000L))),
                Collections.singletonList(item("new", now - 5000L)), now, 1200L));
    }

    @Test
    public void unimportantAndMediaItemsAreNeverHeldForNativeTree() {
        long now = 1_000_000L;
        DataStore.Item unimportant = item("folded", now - 100L);
        unimportant.unimportant = true;
        DataStore.Item media = item("media", now - 100L);
        media.isMedia = true;
        assertNull(StackEntryModel.pendingNativeCaptureKey(
                Collections.emptyList(), Arrays.asList(unimportant, media), now, 1200L));
    }
}
