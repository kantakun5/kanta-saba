package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EmojiCatalogTest {
    private static final String ID_1 = "100000000000000001";
    private static final String ID_2 = "100000000000000002";
    private static final String ID_3 = "100000000000000003";
    private static final String ID_4 = "100000000000000004";

    @Test
    void canonicalByIdWithDeterministicCollisionAliases() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("blob", ID_3, true),
                        new EmojiCatalog.Entry("blob", ID_1, false),
                        new EmojiCatalog.Entry("blob_2", ID_2, false),
                        // Duplicate ID should keep first entry.
                        new EmojiCatalog.Entry("ignored_dup_id", ID_1, true)));

        List<EmojiCatalog.Entry> all = catalog.all();
        assertEquals(3, all.size());
        assertEquals(ID_1, all.get(0).id());
        assertEquals("blob", all.get(0).alias());
        assertFalse(all.get(0).animated());
        assertEquals(ID_2, all.get(1).id());
        assertEquals("blob_2", all.get(1).alias());
        // Existing guild name "blob_2" is skipped, so third gets "blob_3".
        assertEquals(ID_3, all.get(2).id());
        assertEquals("blob_3", all.get(2).alias());
        assertTrue(catalog.duplicateNames().contains("blob"));
        assertEquals(ID_3, catalog.byAlias("blob_3").orElseThrow().id());
        assertEquals("blob_3", catalog.byId(ID_3).orElseThrow().alias());
    }

    @Test
    void collisionAliasTruncatesLongNamesTo32Chars() {
        String longName = "a".repeat(32);
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry(longName, ID_1, false),
                        new EmojiCatalog.Entry(longName, ID_2, false)));
        String secondAlias = catalog.byId(ID_2).orElseThrow().alias();
        assertEquals(32, secondAlias.length());
        assertTrue(secondAlias.endsWith("_2"));
        assertTrue(EmojiCatalog.NAME.matcher(secondAlias).matches());
    }

    @Test
    void catalogVersionReflectsStateAndIsOrderIndependent() {
        EmojiCatalog a = new EmojiCatalog();
        assertEquals("empty", a.catalogVersion());
        EmojiCatalog.Entry e1 = new EmojiCatalog.Entry("alpha", ID_1, false);
        EmojiCatalog.Entry e2 = new EmojiCatalog.Entry("beta", ID_2, true);
        a.replace(List.of(e1, e2));

        EmojiCatalog b = new EmojiCatalog();
        b.replace(List.of(e2, e1));
        assertEquals(a.catalogVersion(), b.catalogVersion());
        assertNotEquals("empty", a.catalogVersion());

        b.replace(
                List.of(
                        e1,
                        new EmojiCatalog.Entry("beta", ID_2, true, "beta", false, Set.of())));
        assertNotEquals(a.catalogVersion(), b.catalogVersion());
    }

    @Test
    void roleRestrictionsAndAvailabilityCheckedByCanUse() {
        EmojiCatalog catalog = new EmojiCatalog();
        EmojiCatalog.Entry open = new EmojiCatalog.Entry("open", ID_1, false);
        EmojiCatalog.Entry vip =
                new EmojiCatalog.Entry("vip", ID_2, false, "vip", true, Set.of("999"));
        EmojiCatalog.Entry unavailable =
                new EmojiCatalog.Entry("dead", ID_3, false, "dead", false, Set.of());
        catalog.replace(List.of(open, vip, unavailable));

        assertTrue(catalog.canUse(open, Set.of(), false));
        assertFalse(catalog.canUse(vip, Set.of("999"), false));
        assertFalse(catalog.canUse(vip, Set.of("111"), true));
        assertTrue(catalog.canUse(vip, Set.of("999"), true));
        assertFalse(catalog.canUse(unavailable, Set.of("999"), true));
    }

    @Test
    void searchPrioritizesPrefixAndFiltersUnusable() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("my_cat", ID_1, false),
                        new EmojiCatalog.Entry("cat", ID_2, false),
                        new EmojiCatalog.Entry("caterpillar", ID_3, false),
                        new EmojiCatalog.Entry(
                                "cat_vip", ID_4, false, "cat_vip", true, Set.of("role1"))));

        List<EmojiCatalog.Entry> unlinked = catalog.search("cat", Set.of(), false, 10);
        assertEquals(List.of("cat", "caterpillar", "my_cat"),
                unlinked.stream().map(EmojiCatalog.Entry::alias).toList());

        List<EmojiCatalog.Entry> linkedVip = catalog.search("cat", Set.of("role1"), true, 10);
        assertEquals(4, linkedVip.size());

        List<EmojiCatalog.Entry> allFirst2 = catalog.search("", Set.of(), false, 2);
        assertEquals(2, allFirst2.size());
    }

    @Test
    void emptySearchSortsAlphabeticallyByAliasRegardlessOfIdOrder() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("zebra", "100000000000000001", false),
                        new EmojiCatalog.Entry("Alpha", "100000000000000002", false),
                        new EmojiCatalog.Entry("00_fugutest", "999999999999999999", false)));

        List<EmojiCatalog.Entry> page1 = catalog.search("", Set.of(), false, 2);
        assertEquals(
                List.of("00_fugutest", "Alpha"),
                page1.stream().map(EmojiCatalog.Entry::alias).toList());

        List<EmojiCatalog.Entry> all = catalog.search(null, Set.of(), false, 10);
        assertEquals(
                List.of("00_fugutest", "Alpha", "zebra"),
                all.stream().map(EmojiCatalog.Entry::alias).toList());
    }
}
