package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-134 cash opt-out store: public by default, fail-closed when damaged. */
class TabPreferencesTest {
    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @TempDir Path dataFolder;

    private TabPreferences store() {
        return new TabPreferences(dataFolder, Logger.getLogger("TabPreferencesTest"));
    }

    @Test
    void missingFileMeansPublic() {
        TabPreferences prefs = store();
        assertFalse(prefs.degraded());
        assertFalse(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashVisible(PLAYER));
    }

    @Test
    void explicitOptOutSurvivesReloadAndDoesNotAffectOthers() throws IOException {
        TabPreferences prefs = store();
        assertTrue(prefs.setCashVisible(PLAYER, false));
        assertTrue(Files.exists(prefs.file()));
        assertFalse(Files.exists(prefs.file().resolveSibling(TabPreferences.FILE_NAME + ".tmp")));

        TabPreferences reloaded = store();
        assertTrue(reloaded.cashHidden(PLAYER));
        assertFalse(reloaded.cashHidden(OTHER));
        String saved = Files.readString(prefs.file(), StandardCharsets.UTF_8);
        assertTrue(saved.contains("cash-visible: false"));
    }

    @Test
    void optInIsPersistedAgain() {
        TabPreferences prefs = store();
        prefs.setCashVisible(PLAYER, false);
        prefs.setCashVisible(PLAYER, true);
        assertFalse(store().cashHidden(PLAYER));
    }

    @Test
    void corruptEntryHidesEveryValue() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "players:\n  not-a-uuid:\n    cash-visible: false\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertTrue(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));
    }

    @Test
    void nonBooleanValueHidesThatEntryAndDegradesTheStore() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "players:\n  " + PLAYER + ":\n    cash-visible: \"no\"\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertTrue(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));
    }

    @Test
    void explicitTrueKeepsTheValuePublic() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "players:\n  " + PLAYER + ":\n    cash-visible: true\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertFalse(prefs.degraded());
        assertFalse(prefs.cashHidden(PLAYER));
    }

    @Test
    void repairingTheFileClearsDegradedOnReload() throws IOException {
        Path file = dataFolder.resolve(TabPreferences.FILE_NAME);
        Files.writeString(file, "players:\n  broken-key: true\n", StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertTrue(prefs.degraded());

        Files.writeString(
                file,
                "players:\n  " + PLAYER + ":\n    cash-visible: true\n",
                StandardCharsets.UTF_8);
        prefs.reload();
        assertFalse(prefs.degraded());
        assertFalse(prefs.cashHidden(PLAYER));
    }

    @Test
    void syntacticallyBrokenYamlDegradesClosedAndPreservesOptOuts() throws IOException {
        TabPreferences prefs = store();
        assertTrue(prefs.setCashVisible(PLAYER, false));
        assertTrue(prefs.cashHidden(PLAYER));
        assertFalse(prefs.cashHidden(OTHER));

        // Tab-indented YAML is a syntax error. It must not fail open to "everyone public":
        // a broken store hides everyone while keeping the previously loaded opt-outs.
        Files.writeString(
                prefs.file(),
                "players:\n\t" + PLAYER + ":\n\t\tcash-visible: false\n",
                StandardCharsets.UTF_8);
        prefs.reload();
        assertTrue(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));

        // The preserved opt-out is written back on the next save, then a reload is healthy again.
        assertTrue(prefs.setCashVisible(OTHER, false));
        String saved = Files.readString(prefs.file(), StandardCharsets.UTF_8);
        assertTrue(saved.contains(PLAYER.toString()));
        prefs.reload();
        assertFalse(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));
    }

    @Test
    void scalarPlayersKeyDegradesClosedAndPreservesOptOuts() throws IOException {
        TabPreferences prefs = store();
        assertTrue(prefs.setCashVisible(PLAYER, false));
        assertTrue(prefs.cashHidden(PLAYER));
        assertFalse(prefs.cashHidden(OTHER));

        // "players: true" parses, but the key is a scalar instead of a section: it must not
        // swap in an empty public map. Degraded + everyone hidden + previous opt-outs kept.
        Files.writeString(prefs.file(), "players: true\n", StandardCharsets.UTF_8);
        prefs.reload();
        assertTrue(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));

        assertTrue(prefs.setCashVisible(OTHER, false));
        String saved = Files.readString(prefs.file(), StandardCharsets.UTF_8);
        assertTrue(saved.contains(PLAYER.toString()));
        prefs.reload();
        assertFalse(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));
    }

    /**
     * A damaged (null-shaped) store written over a healthy opt-out must degrade closed: everyone
     * hidden, previously loaded opt-outs preserved, and the preserved opt-out written back on the
     * next save (proving the in-memory map was never swapped for an empty public one).
     */
    private void assertDamagedStoreDegradesClosedAndPreservesOptOuts(String damaged)
            throws IOException {
        TabPreferences prefs = store();
        assertTrue(prefs.setCashVisible(PLAYER, false));
        assertTrue(prefs.cashHidden(PLAYER));
        assertFalse(prefs.cashHidden(OTHER));

        Files.writeString(prefs.file(), damaged, StandardCharsets.UTF_8);
        prefs.reload();
        assertTrue(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));

        assertTrue(prefs.setCashVisible(OTHER, false));
        String saved = Files.readString(prefs.file(), StandardCharsets.UTF_8);
        assertTrue(saved.contains(PLAYER.toString()));
        prefs.reload();
        assertFalse(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertTrue(prefs.cashHidden(OTHER));
    }

    @Test
    void nullPlayersBlockDegradesClosedAndPreservesOptOuts() throws IOException {
        // "players:" with no value is a YAML null that SnakeYAML drops on load; it must not
        // swap in an empty public map.
        assertDamagedStoreDegradesClosedAndPreservesOptOuts("players:\n");
    }

    @Test
    void explicitNullPlayersDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts("players: null\n");
    }

    @Test
    void tildeNullPlayersDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts("players: ~\n");
    }

    @Test
    void nullPlayerEntryDegradesClosedAndPreservesOptOuts() throws IOException {
        // "players.<uuid>:" with nothing under it is likewise dropped on load.
        assertDamagedStoreDegradesClosedAndPreservesOptOuts("players:\n  " + PLAYER + ":\n");
    }

    @Test
    void inlineNullPlayerEntryDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts(
                "players:\n  " + PLAYER + ": null\n");
    }

    @Test
    void nullCashVisibleLeafDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts(
                "players:\n  " + PLAYER + ":\n    cash-visible: null\n");
    }

    @Test
    void meaningfulFileWithoutPlayersSectionDegradesClosedAndPreservesOptOuts()
            throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts("something-else: true\n");
    }

    @Test
    void commentedNullPlayersDegradesClosedAndPreservesOptOuts() throws IOException {
        // "players: # comment" has no inline value once the comment is stripped: it is the
        // null block form, not a non-empty inline value that bypasses the block check.
        assertDamagedStoreDegradesClosedAndPreservesOptOuts("players: # comment\n");
    }

    @Test
    void commentedPlayersWithNullLeafDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts(
                "players: # comment\n  " + PLAYER + ":\n    cash-visible:\n");
    }

    @Test
    void commentedPlayersWithValidEntriesIsHealthy() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "players: # comment\n  " + PLAYER + ":\n    cash-visible: false\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertFalse(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertFalse(prefs.cashHidden(OTHER));
    }

    @Test
    void flowEmptyValueDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts(
                "players:\n  " + PLAYER + ": {cash-visible:}\n");
    }

    @Test
    void flowEmptyValueWithSpaceDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts(
                "players:\n  " + PLAYER + ": {cash-visible: }\n");
    }

    @Test
    void flowMapWithExplicitValuesIsHealthy() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "players:\n  " + PLAYER + ": {cash-visible: false}\n"
                        + "  " + OTHER + ": {cash-visible: true}\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertFalse(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertFalse(prefs.cashHidden(OTHER));
    }

    @Test
    void duplicatePlayersKeyWithNullSecondBlockDegradesClosedAndPreservesOptOuts()
            throws IOException {
        // A second top-level "players:" block must not let its null entry slip past the scan
        // of the first block.
        assertDamagedStoreDegradesClosedAndPreservesOptOuts(
                "players:\n  " + PLAYER + ":\n    cash-visible: false\n"
                        + "players:\n  " + OTHER + ":\n");
    }

    @Test
    void duplicatePlayersKeyDegradesClosedAndPreservesOptOuts() throws IOException {
        assertDamagedStoreDegradesClosedAndPreservesOptOuts(
                "players:\n  " + PLAYER + ":\n    cash-visible: false\n"
                        + "players:\n  " + OTHER + ":\n    cash-visible: true\n");
    }

    @Test
    void quotedPlayersKeyIsHealthy() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "\"players\":\n  " + PLAYER + ":\n    cash-visible: false\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertFalse(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertFalse(prefs.cashHidden(OTHER));
    }

    @Test
    void documentMarkersAroundValidStoreAreHealthy() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "---\nplayers:\n  " + PLAYER + ":\n    cash-visible: false\n...\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertFalse(prefs.degraded());
        assertTrue(prefs.cashHidden(PLAYER));
        assertFalse(prefs.cashHidden(OTHER));
    }

    @Test
    void emptyAndCommentOnlyFilesAreLegitimateEmptyStores() throws IOException {
        Path file = dataFolder.resolve(TabPreferences.FILE_NAME);

        Files.writeString(file, "", StandardCharsets.UTF_8);
        TabPreferences empty = store();
        assertFalse(empty.degraded());
        assertFalse(empty.cashHidden(PLAYER));

        Files.writeString(
                file,
                "# B-134 TAB privacy store\n# (no entries yet)\n",
                StandardCharsets.UTF_8);
        TabPreferences commentOnly = store();
        assertFalse(commentOnly.degraded());
        assertFalse(commentOnly.cashHidden(PLAYER));
    }

    @Test
    void emptyFlowPlayersIsLegitimateEmptyStore() throws IOException {
        Files.writeString(
                dataFolder.resolve(TabPreferences.FILE_NAME),
                "players: {}\n",
                StandardCharsets.UTF_8);
        TabPreferences prefs = store();
        assertFalse(prefs.degraded());
        assertFalse(prefs.cashHidden(PLAYER));
    }

    @Test
    void nullPlayerIsHidden() {
        assertTrue(store().cashHidden(null));
    }
}
