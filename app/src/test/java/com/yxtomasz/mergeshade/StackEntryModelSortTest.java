package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Display-order contract for prioritized notification rows. */
public class StackEntryModelSortTest {
    private static StackEntryModel row(String key, String app, boolean media,
                                       boolean ongoing, int max, int progress,
                                       boolean indeterminate) {
        DataStore.Item item = new DataStore.Item();
        item.key = key;
        item.pkg = "pkg." + key;
        item.appLabel = app;
        item.isMedia = media;
        item.ongoing = ongoing;
        item.progress = progress;
        item.progressMax = max;
        item.progressIndeterminate = indeterminate;
        return new StackEntryModel(media ? "module-media:" + key : "n:" + key,
                media ? "module-media" : "notification", false, item,
                Collections.emptyList(), null);
    }

    private static List<String> keys(List<StackEntryModel> rows) {
        List<String> out = new ArrayList<>();
        for (StackEntryModel row : rows) out.add(row.item.key);
        return out;
    }

    @Test
    public void sortsIntoTiersThenKeepsCurrentOrder() {
        List<StackEntryModel> rows = Arrays.asList(
                row("rest1", "Rest One", false, false, 0, 0, false),
                row("progress", "Progress", false, false, 100, 5, false),
                row("ongoing", "Ongoing", false, true, 0, 0, false),
                row("mediaZ", "Zulu Music", true, false, 0, 0, false),
                row("rest2", "Rest Two", false, false, 0, 0, false),
                row("mediaA", "Alpha Music", true, false, 0, 0, false));

        assertEquals(Arrays.asList("mediaA", "mediaZ", "ongoing", "progress", "rest1", "rest2"),
                keys(StackEntryModel.sortForDisplay(rows)));
    }

    @Test
    public void mediaRowsAreSortedByAppNameAndStableOnTies() {
        List<StackEntryModel> rows = Arrays.asList(
                row("mz", "Zulu", true, false, 0, 0, false),
                row("ma1", "Alpha", true, false, 0, 0, false),
                row("mm", "Mike", true, false, 0, 0, false),
                row("ma2", "Alpha", true, false, 0, 0, false));

        assertEquals(Arrays.asList("ma1", "ma2", "mm", "mz"),
                keys(StackEntryModel.sortForDisplay(rows)));
    }

    @Test
    public void ongoingAndProgressKeepTheirCurrentRelativeOrder() {
        List<StackEntryModel> rows = Arrays.asList(
                row("p1", "P1", false, false, 100, 1, false),
                row("o1", "O1", false, true, 0, 0, false),
                row("p2", "P2", false, false, 0, 0, true),
                row("o2", "O2", false, true, 0, 0, false),
                row("r1", "R1", false, false, 0, 0, false));

        assertEquals(Arrays.asList("o1", "o2", "p1", "p2", "r1"),
                keys(StackEntryModel.sortForDisplay(rows)));
    }

    @Test
    public void progressOnlyClassifiesRealProgressNotifications() {
        List<StackEntryModel> rows = Arrays.asList(
                row("placeholder", "Placeholder", false, false, 0, 0, false),
                row("real", "Real", false, false, 200, 10, false),
                row("indeterminate", "Indeterminate", false, false, 0, 0, true),
                row("negative", "Negative", false, false, 100, -1, false),
                row("rest", "Rest", false, false, 0, 0, false));

        assertEquals(Arrays.asList("real", "indeterminate", "placeholder", "negative", "rest"),
                keys(StackEntryModel.sortForDisplay(rows)));
    }
}
