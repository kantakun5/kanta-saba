package dev.fugu.qol.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerPrefsStoreTest {

    @TempDir Path tempDir;

    private QolDatabase db;
    private PlayerPrefsStore store;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void openDb() throws Exception {
        db = new QolDatabase(tempDir.resolve("prefs.db"));
        db.open();
        store = new PlayerPrefsStore(db);
    }

    @AfterEach
    void closeDb() {
        if (db != null) {
            db.onDisable(false);
        }
    }

    @Test
    void unregisteredPairDefaultsToOn() throws Exception {
        assertTrue(store.isEnabled(player, QolConfig.Feature.Q01_DURABILITY_ALERT));
        assertTrue(store.find(player, QolConfig.Feature.Q01_DURABILITY_ALERT).get(5, TimeUnit.SECONDS).isEmpty());
    }

    @Test
    void firstWriteInsertsGen1ThenCasIncrements() throws Exception {
        assertTrue(store.setEnabledCas(player, QolConfig.Feature.Q05_ATTACK_THROUGH, false, 0L).get(5, TimeUnit.SECONDS));
        var first = store.find(player, QolConfig.Feature.Q05_ATTACK_THROUGH).get(5, TimeUnit.SECONDS);
        assertTrue(first.isPresent());
        assertEquals(1L, first.get().prefGen());
        assertFalse(first.get().enabled());

        // Stale expectation (0 again, or wrong gen) must lose the CAS.
        assertFalse(store.setEnabledCas(player, QolConfig.Feature.Q05_ATTACK_THROUGH, true, 0L).get(5, TimeUnit.SECONDS));
        assertFalse(store.setEnabledCas(player, QolConfig.Feature.Q05_ATTACK_THROUGH, true, 99L).get(5, TimeUnit.SECONDS));

        assertTrue(store.setEnabledCas(player, QolConfig.Feature.Q05_ATTACK_THROUGH, true, 1L).get(5, TimeUnit.SECONDS));
        var second = store.find(player, QolConfig.Feature.Q05_ATTACK_THROUGH).get(5, TimeUnit.SECONDS);
        assertEquals(2L, second.get().prefGen());
        assertTrue(second.get().enabled());
    }

    @Test
    void readModifyWriteTracksGenerationAndCache() throws Exception {
        assertTrue(store.setEnabled(player, QolConfig.Feature.Q02_TOTEM_REPLACER, false).get(5, TimeUnit.SECONDS));
        assertTrue(store.setEnabled(player, QolConfig.Feature.Q02_TOTEM_REPLACER, true).get(5, TimeUnit.SECONDS));
        var row = store.find(player, QolConfig.Feature.Q02_TOTEM_REPLACER).get(5, TimeUnit.SECONDS);
        assertEquals(2L, row.get().prefGen());
        assertTrue(row.get().enabled());

        store.loadAndCache(player).get(5, TimeUnit.SECONDS);
        assertTrue(store.isEnabled(player, QolConfig.Feature.Q02_TOTEM_REPLACER));
        assertTrue(store.setEnabled(player, QolConfig.Feature.Q02_TOTEM_REPLACER, false).get(5, TimeUnit.SECONDS));
        store.loadAndCache(player).get(5, TimeUnit.SECONDS);
        assertFalse(store.isEnabled(player, QolConfig.Feature.Q02_TOTEM_REPLACER));
    }

    @Test
    void casSuccessCachesCommittedRowDirectly() throws Exception {
        // No find()/loadAndCache() after the write: the cache must already hold the committed row.
        String q05Key = PlayerPrefsStore.featureKey(QolConfig.Feature.Q05_ATTACK_THROUGH);
        assertTrue(store.setEnabledCas(player, q05Key, false, 0L, 1234L).get(5, TimeUnit.SECONDS));
        var cached = store.cached(player, QolConfig.Feature.Q05_ATTACK_THROUGH);
        assertTrue(cached.isPresent());
        assertEquals(1L, cached.get().prefGen());
        assertFalse(cached.get().enabled());
        assertEquals(1234L, cached.get().updatedMs());
        assertFalse(store.isEnabled(player, QolConfig.Feature.Q05_ATTACK_THROUGH));

        assertTrue(store.setEnabledCas(player, q05Key, true, 1L, 2345L).get(5, TimeUnit.SECONDS));
        var second = store.cached(player, QolConfig.Feature.Q05_ATTACK_THROUGH);
        assertTrue(second.isPresent());
        assertEquals(2L, second.get().prefGen());
        assertTrue(second.get().enabled());
        assertTrue(store.isEnabled(player, QolConfig.Feature.Q05_ATTACK_THROUGH));

        // Read-modify-write path caches the committed generation too.
        assertTrue(store.setEnabled(player, QolConfig.Feature.Q02_TOTEM_REPLACER, false).get(5, TimeUnit.SECONDS));
        var rmw = store.cached(player, QolConfig.Feature.Q02_TOTEM_REPLACER);
        assertTrue(rmw.isPresent());
        assertEquals(1L, rmw.get().prefGen());
        assertFalse(rmw.get().enabled());
    }

    @Test
    void unknownFeatureKeyRejected() {
        assertThrows(IllegalArgumentException.class, () -> store.isEnabled(player, "no-such-feature"));
        assertThrows(IllegalArgumentException.class, () -> store.find(player, "no-such-feature"));
    }

    @Test
    void negativeExpectedGenRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> store.setEnabledCas(player, QolConfig.Feature.Q01_DURABILITY_ALERT, true, -1L));
    }
}
