package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

/** Content changes must be detected independently from rendered tree structure. */
public class DataStoreContentSignatureTest {
    private static DataStore.Item item() {
        DataStore.Item item = new DataStore.Item();
        item.key = "n:a";
        item.title = "title";
        item.text = "body";
        item.progress = 10;
        item.progressMax = 100;
        item.styleSig = "style";
        return item;
    }

    @Test
    public void equalContentProducesEqualSignatureAcrossItemInstances() {
        assertEquals(item().contentSignature(), item().contentSignature());
    }

    @Test
    public void progressTitleAndStyleAreContentChanges() {
        String base = item().contentSignature();
        DataStore.Item progress = item();
        progress.progress = 20;
        DataStore.Item title = item();
        title.title = "new title";
        DataStore.Item style = item();
        style.styleSig = "new style";

        assertNotEquals(base, progress.contentSignature());
        assertNotEquals(base, title.contentSignature());
        assertNotEquals(base, style.contentSignature());
    }
}
