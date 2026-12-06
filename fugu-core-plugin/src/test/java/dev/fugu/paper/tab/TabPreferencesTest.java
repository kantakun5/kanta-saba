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
    void nullPlayerIsHidden() {
        assertTrue(store().cashHidden(null));
    }
}
