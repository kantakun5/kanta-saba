package dev.fugu.api.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class TabDirectoryTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    @Test
    void entryKeepsLastSeenForOfflineSearch() {
        TabDirectoryEntry entry = new TabDirectoryEntry(A, "Notch", 1_000L, 9_000L);

        assertEquals(9_000L, entry.lastSeenEpochMs());
        assertEquals("Notch", entry.currentName());
        assertThrows(
                IllegalArgumentException.class,
                () -> new TabDirectoryEntry(A, "Notch", 9_000L, 1_000L));
        assertThrows(
                IllegalArgumentException.class, () -> new TabDirectoryEntry(A, "Notch", 0L, 0L));
    }

    @Test
    void lookupOkAlwaysHasAnEntry() {
        TabDirectoryEntry entry = new TabDirectoryEntry(A, "Notch", 1_000L, 9_000L);
        TabDirectoryLookup lookup = TabDirectoryLookup.ok(entry);

        assertEquals(TabDirectoryStatus.OK, lookup.status());
        assertTrue(lookup.entry().isPresent());
        assertEquals(entry, lookup.entry().orElseThrow());

        assertEquals(TabDirectoryStatus.NOT_FOUND, TabDirectoryLookup.notFound().status());
        assertTrue(TabDirectoryLookup.notFound().entry().isEmpty());
        assertEquals(TabDirectoryStatus.UNAVAILABLE, TabDirectoryLookup.unavailable().status());
        assertTrue(TabDirectoryLookup.unavailable().entry().isEmpty());
    }

    @Test
    void ambiguousResolutionKeepsEveryCandidate() {
        TabDirectoryEntry a = new TabDirectoryEntry(A, "Alex", 1_000L, 9_000L);
        TabDirectoryEntry b = new TabDirectoryEntry(B, "Alex2", 1_000L, 8_000L);
        TabDirectoryResolution resolution = TabDirectoryResolution.ambiguous(List.of(a, b));

        assertEquals(TabDirectoryStatus.AMBIGUOUS, resolution.status());
        assertEquals(2, resolution.candidates().size());
        assertThrows(
                IllegalArgumentException.class,
                () -> TabDirectoryResolution.ambiguous(List.of(a)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> TabDirectoryResolution.ok(a).candidates().add(b));
    }

    @Test
    void namePrefixIsNormalizedAndValidated() {
        assertEquals("notch", TabDirectory.normalizeNamePrefix("  Notch "));
        assertEquals("a_b1", TabDirectory.normalizeNamePrefix("A_B1"));

        assertThrows(
                IllegalArgumentException.class, () -> TabDirectory.normalizeNamePrefix(""));
        assertThrows(
                IllegalArgumentException.class, () -> TabDirectory.normalizeNamePrefix("a|b"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TabDirectory.normalizeNamePrefix("abcdefghijklmnopq"));
    }

    @Test
    void uuidParsingRejectsLooseForms() {
        assertEquals(
                A, TabDirectory.parseUuid("00000000-0000-0000-0000-00000000000A").orElseThrow());
        assertTrue(TabDirectory.parseUuid("1-1-1-1-1").isEmpty());
        assertTrue(TabDirectory.parseUuid("Notch").isEmpty());
        assertTrue(TabDirectory.parseUuid(null).isEmpty());
    }

    @Test
    void searchLimitIsClamped() {
        assertEquals(0, TabDirectory.clampLimit(-1));
        assertEquals(0, TabDirectory.clampLimit(0));
        assertEquals(10, TabDirectory.clampLimit(10));
        assertEquals(TabDirectory.MAX_SEARCH_LIMIT, TabDirectory.clampLimit(10_000));
    }

    @Test
    void resolveUsesExactThenPrefixAndKeepsAmbiguity() {
        TabDirectory directory =
                new FakeDirectory(
                        List.of(
                                new TabDirectoryEntry(A, "Alex", 0L, 100L),
                                new TabDirectoryEntry(B, "Alex2", 0L, 200L),
                                new TabDirectoryEntry(C, "Bob", 0L, 300L)));

        TabDirectoryResolution exact = directory.resolve("alex");
        assertEquals(TabDirectoryStatus.OK, exact.status());
        assertEquals("Alex", exact.candidates().get(0).currentName());

        TabDirectoryResolution prefix = directory.resolve("ale");
        assertEquals(TabDirectoryStatus.AMBIGUOUS, prefix.status());
        assertEquals(2, prefix.candidates().size());

        assertEquals(TabDirectoryStatus.OK, directory.resolve("BOB").status());
        assertEquals(TabDirectoryStatus.OK, directory.resolve(B.toString()).status());
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.resolve("zzz").status());
        assertEquals(
                TabDirectoryStatus.NOT_FOUND,
                directory.resolve("00000000-0000-0000-0000-00000000000f").status());
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.resolve("bad name").status());
    }

    @Test
    void exactMatchWinsEvenWhenPrefixMatchesExist() {
        TabDirectoryEntry exact = new TabDirectoryEntry(A, "Al", 0L, 100L);
        TabDirectoryEntry longer = new TabDirectoryEntry(B, "Alex", 0L, 200L);

        TabDirectoryResolution resolution =
                TabDirectory.chooseResolution(List.of(exact), List.of(longer));

        assertEquals(TabDirectoryStatus.OK, resolution.status());
        assertEquals(exact, resolution.candidates().get(0));
    }

    @Test
    void resolveFailsClosedWhenTheDirectoryThrows() {
        TabDirectory broken =
                new TabDirectory() {
                    @Override
                    public TabDirectoryLookup lookup(UUID playerId) {
                        throw new IllegalStateException("db down");
                    }

                    @Override
                    public List<TabDirectoryEntry> searchByName(String namePrefix, int limit) {
                        throw new IllegalStateException("db down");
                    }
                };

        assertEquals(TabDirectoryStatus.UNAVAILABLE, broken.resolve("Notch").status());
        assertEquals(TabDirectoryStatus.UNAVAILABLE, broken.resolve(A.toString()).status());
    }

    private record FakeDirectory(List<TabDirectoryEntry> entries) implements TabDirectory {
        @Override
        public TabDirectoryLookup lookup(UUID playerId) {
            return entries.stream()
                    .filter(entry -> entry.playerId().equals(playerId))
                    .findFirst()
                    .map(TabDirectoryLookup::ok)
                    .orElseGet(TabDirectoryLookup::notFound);
        }

        @Override
        public List<TabDirectoryEntry> searchByName(String namePrefix, int limit) {
            int capped = TabDirectory.clampLimit(limit);
            return entries.stream()
                    .filter(
                            entry ->
                                    entry.currentName()
                                            .toLowerCase(Locale.ROOT)
                                            .startsWith(namePrefix))
                    .limit(capped)
                    .toList();
        }
    }
}
