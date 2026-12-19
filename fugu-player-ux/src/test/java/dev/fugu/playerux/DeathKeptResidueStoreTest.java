package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-251 Lane C2 follow-up: boss residue stashed at death must survive a server restart
 * (death-kept-residues.yml), be handed out exactly once (removal persisted before
 * distribution), keep its {@code fugu_bosslife} PDC namespace through encode/decode, preserve
 * undecodable entries, and back up corrupt files instead of overwriting them.
 *
 * <p>Headless precedent (Koma pending codec / DeathKeepPricing.AppraisalItem): the production
 * generic store core is driven with a fake stack + fake codec that carries every field
 * (material, amount, full PDC key list) verbatim. Production uses Base64 {@code
 * ItemStack#serializeAsBytes()}, the identical mechanism DeathEscrowStore already relies on.
 */
class DeathKeptResidueStoreTest {
    private static final Logger LOGGER = Logger.getLogger("test");

    /** Fake residue stack: PDC keys are carried explicitly so namespace loss is observable. */
    private record FakeResidue(String material, int amount, List<String> pdcKeys) {}

    private static final DeathKeptResidueStore.Codec<FakeResidue> FAKE_CODEC =
            new DeathKeptResidueStore.Codec<>(
                    stack ->
                            stack.material()
                                    + "|"
                                    + stack.amount()
                                    + "|"
                                    + String.join(",", stack.pdcKeys()),
                    encoded -> {
                        String[] parts = encoded.split("\\|", -1);
                        if (parts.length != 3) {
                            throw new IllegalArgumentException("malformed fake residue: " + encoded);
                        }
                        List<String> keys =
                                parts[2].isEmpty() ? List.of() : List.of(parts[2].split(",", -1));
                        return new FakeResidue(parts[0], Integer.parseInt(parts[1]), keys);
                    });

    private static DeathKeptResidueStore<FakeResidue> store(Path dir) {
        return new DeathKeptResidueStore<>(
                dir.resolve(DeathKeptResidueStore.FILE_NAME), LOGGER, FAKE_CODEC);
    }

    private static PersistentDataContainerView pdcViewOf(List<String> keys) {
        Map<NamespacedKey, Object> map = new java.util.LinkedHashMap<>();
        for (String key : keys) {
            map.put(NamespacedKey.fromString(key), "x");
        }
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return map.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return map.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(map.keySet());
                            }
                            return null;
                        });
    }

    @Test
    void stashSurvivesRestartAndRestoredStackKeepsBosslifeNamespace(@TempDir Path dir)
            throws Exception {
        UUID player = UUID.randomUUID();
        FakeResidue residue =
                new FakeResidue(
                        "minecraft:iron_ingot",
                        2,
                        List.of(
                                "fugu_bosslife:residue_boss",
                                "fugu_bosslife:residue_id",
                                "fugu_bosslife:boss_only"));

        DeathKeptResidueStore<FakeResidue> beforeRestart = store(dir);
        beforeRestart.stash(player, List.of(residue));
        assertTrue(Files.exists(dir.resolve(DeathKeptResidueStore.FILE_NAME)));
        assertFalse(Files.exists(dir.resolve(DeathKeptResidueStore.FILE_NAME + ".tmp")));

        // Restart-equivalent: a brand-new store instance loads only from disk.
        DeathKeptResidueStore<FakeResidue> afterRestart = store(dir);
        assertTrue(afterRestart.hasPending(player));
        List<FakeResidue> restored = afterRestart.takeForDelivery(player);
        assertEquals(List.of(residue), restored);
        // PDC namespace survived encode -> persist -> load -> decode intact.
        assertEquals(residue.pdcKeys(), restored.get(0).pdcKeys());
        assertTrue(DeathKeepListener.hasBossResidueNamespace(pdcViewOf(restored.get(0).pdcKeys())));
    }

    @Test
    void deliveryRemovalIsPersistedBeforeDistributionSoNoDoubleHandOutAfterRestart(
            @TempDir Path dir) {
        UUID player = UUID.randomUUID();
        FakeResidue residue =
                new FakeResidue(
                        "minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));

        DeathKeptResidueStore<FakeResidue> store = store(dir);
        store.stash(player, List.of(residue));
        // takeForDelivery persists the removal before returning anything to distribute:
        // even if the process dies right here (before the caller hands items out),
        // a restarted server must not hand the same residue out again.
        assertEquals(List.of(residue), store.takeForDelivery(player));
        assertEquals(List.of(), store.takeForDelivery(player), "second take in same session");

        DeathKeptResidueStore<FakeResidue> restarted = store(dir);
        assertFalse(restarted.hasPending(player));
        assertEquals(List.of(), restarted.takeForDelivery(player), "no re-delivery after restart");
    }

    @Test
    void corruptYamlIsBackedUpAsideAndNotOverwrittenWithEmptyState(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve(DeathKeptResidueStore.FILE_NAME);
        String garbage = "players:\n  bad: [unterminated\n";
        Files.writeString(file, garbage, StandardCharsets.UTF_8);

        DeathKeptResidueStore<FakeResidue> store = store(dir);
        assertFalse(store.hasPending(UUID.randomUUID()));

        long backups;
        try (Stream<Path> stream = Files.list(dir)) {
            backups =
                    stream.filter(
                                    p ->
                                            p.getFileName()
                                                    .toString()
                                                    .startsWith(
                                                            DeathKeptResidueStore.FILE_NAME
                                                                    + ".corrupt-"))
                            .count();
        }
        assertEquals(1L, backups);
        // Original corrupt bytes are preserved in the backup, not lost to an empty overwrite.
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path backup :
                    stream.filter(
                                    p ->
                                            p.getFileName()
                                                    .toString()
                                                    .contains(".corrupt-"))
                            .toList()) {
                assertEquals(garbage, Files.readString(backup, StandardCharsets.UTF_8));
            }
        }
        assertFalse(Files.exists(file), "corrupt original moved aside, not left to be overwritten");
    }

    @Test
    void undecodableEntryIsPreservedAcrossDeliveryAndLaterSaves(@TempDir Path dir) throws Exception {
        UUID player = UUID.randomUUID();
        FakeResidue valid =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        String validEncoded = FAKE_CODEC.encode().apply(valid);
        Path file = dir.resolve(DeathKeptResidueStore.FILE_NAME);
        Files.writeString(
                file,
                "players:\n"
                        + "  "
                        + player
                        + ":\n"
                        + "    items-bytes:\n"
                        + "      - \"!!!not-valid!!!\"\n"
                        + "      - \""
                        + validEncoded
                        + "\"\n",
                StandardCharsets.UTF_8);

        DeathKeptResidueStore<FakeResidue> store = store(dir);
        assertEquals(List.of(valid), store.takeForDelivery(player));
        assertEquals(1, store.pendingEncodedCount(player), "bad entry must remain pending");

        // A later save (another stash) must not drop the preserved raw entry.
        store.stash(UUID.randomUUID(), List.of(valid));
        String persisted = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(persisted.contains("!!!not-valid!!!"), persisted);

        DeathKeptResidueStore<FakeResidue> restarted = store(dir);
        assertEquals(List.of(), restarted.takeForDelivery(player));
        assertEquals(1, restarted.pendingEncodedCount(player), "bad entry survives restart too");
    }

    @Test
    void repeatedStashesAccumulateAndPlayersAreIsolated(@TempDir Path dir) {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeResidue a = new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue b =
                new FakeResidue(
                        "minecraft:ender_eye", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue c =
                new FakeResidue(
                        "minecraft:magma_cream", 3, List.of("fugu_bosslife:refined_id"));

        DeathKeptResidueStore<FakeResidue> store = store(dir);
        store.stash(p1, List.of(a));
        store.stash(p1, List.of(b));
        store.stash(p2, List.of(c));

        DeathKeptResidueStore<FakeResidue> restarted = store(dir);
        assertEquals(List.of(a, b), restarted.takeForDelivery(p1));
        assertTrue(restarted.hasPending(p2), "other player untouched by p1 delivery");
        assertEquals(List.of(c), restarted.takeForDelivery(p2));
    }

    @Test
    void encodeFailuresAreReturnedNotStoredSoCallerKeepsThemInDrops(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        FakeResidue good =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue bad = new FakeResidue("minecraft:bad", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue blank =
                new FakeResidue("minecraft:blank", 1, List.of("fugu_bosslife:residue_id"));
        DeathKeptResidueStore.Codec<FakeResidue> pickyCodec =
                new DeathKeptResidueStore.Codec<>(
                        stack -> {
                            if (stack.material().equals("minecraft:bad")) {
                                throw new IllegalStateException("encode boom");
                            }
                            if (stack.material().equals("minecraft:blank")) {
                                return " ";
                            }
                            return FAKE_CODEC.encode().apply(stack);
                        },
                        FAKE_CODEC.decode());
        DeathKeptResidueStore<FakeResidue> store =
                new DeathKeptResidueStore<>(
                        dir.resolve(DeathKeptResidueStore.FILE_NAME), LOGGER, pickyCodec);

        List<FakeResidue> failures = store.stash(player, List.of(good, bad, blank));
        assertEquals(List.of(bad, blank), failures, "unencodable stacks returned to caller");
        assertEquals(1, store.pendingEncodedCount(player), "only the encodable stack stored");
        assertEquals(List.of(good), store(dir).takeForDelivery(player));
    }

    /**
     * B-251 patrol P2 regression: when the synchronous save inside {@code stash} fails, this
     * call's additions must be rolled back and the original stacks returned to the caller (the
     * death handler puts them back into the ground drops with {@code death_owner}), instead of
     * lingering only in memory where a crash before the next flush would lose residue already
     * removed from the drops. Pre-existing pending entries (this player and others) must stay
     * intact, and a recovery {@code saveSync()} afterwards must not persist the rolled-back
     * stacks either (which would duplicate the ground-dropped copies).
     */
    @Test
    void saveFailureRollsBackStashReturnsStacksAndRecoverySaveDoesNotPersistThem(@TempDir Path dir)
            throws Exception {
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        FakeResidue existing =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue otherExisting =
                new FakeResidue("minecraft:ender_eye", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue rolledBack =
                new FakeResidue("minecraft:magma_cream", 3, List.of("fugu_bosslife:refined_id"));

        Path storeDir = dir.resolve("store");
        Path file = storeDir.resolve(DeathKeptResidueStore.FILE_NAME);
        DeathKeptResidueStore<FakeResidue> store =
                new DeathKeptResidueStore<>(file, LOGGER, FAKE_CODEC);
        assertEquals(List.of(), store.stash(player, List.of(existing)));
        assertEquals(List.of(), store.stash(other, List.of(otherExisting)));
        assertEquals(1, store.pendingEncodedCount(player));

        // Sabotage the store path (replace the directory with a regular file) so the next
        // synchronous save fails with an IOException, then stash again.
        Files.delete(file);
        Files.delete(storeDir);
        Files.writeString(storeDir, "blocker", StandardCharsets.UTF_8);

        List<FakeResidue> failures = store.stash(player, List.of(rolledBack));
        assertEquals(
                List.of(rolledBack),
                failures,
                "save-failed stacks returned to caller for the ground-drop fallback");
        assertEquals(1, store.pendingEncodedCount(player), "pending must not grow on save failure");
        assertEquals(1, store.pendingEncodedCount(other), "other player's pending untouched");

        // Recovery: restore the directory and flush. The rolled-back stack must NOT be
        // persisted by this later save (it was already handed back to the caller).
        Files.delete(storeDir);
        Files.createDirectories(storeDir);
        assertTrue(store.saveSync(), "recovery save succeeds");
        assertEquals(1, store.pendingEncodedCount(player), "pending still holds only the original");
        String persisted = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(persisted.contains("magma_cream"), persisted);

        DeathKeptResidueStore<FakeResidue> restarted =
                new DeathKeptResidueStore<>(file, LOGGER, FAKE_CODEC);
        assertEquals(List.of(existing), restarted.takeForDelivery(player));
        assertEquals(List.of(otherExisting), restarted.takeForDelivery(other));
    }

    /**
     * Save failure with a mixed call (some stacks encode, some do not): the whole call is
     * reported as failed and nothing is stored, so the death handler's ground fallback gets
     * every stack back. Uses the degraded seam (save always refuses) for determinism.
     */
    @Test
    void saveFailureWithMixedEncodeFailuresReturnsEverythingAndStoresNothing(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        FakeResidue good =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue bad = new FakeResidue("minecraft:bad", 1, List.of("fugu_bosslife:residue_id"));
        FakeResidue blank =
                new FakeResidue("minecraft:blank", 1, List.of("fugu_bosslife:residue_id"));
        DeathKeptResidueStore.Codec<FakeResidue> pickyCodec =
                new DeathKeptResidueStore.Codec<>(
                        stack -> {
                            if (stack.material().equals("minecraft:bad")) {
                                throw new IllegalStateException("encode boom");
                            }
                            if (stack.material().equals("minecraft:blank")) {
                                return " ";
                            }
                            return FAKE_CODEC.encode().apply(stack);
                        },
                        FAKE_CODEC.decode());
        DeathKeptResidueStore<FakeResidue> store =
                new DeathKeptResidueStore<>(
                        dir.resolve(DeathKeptResidueStore.FILE_NAME), LOGGER, pickyCodec);
        store.markDegradedForTest();

        List<FakeResidue> failures = store.stash(player, List.of(good, bad, blank));
        assertEquals(3, failures.size(), "whole call returned on save failure");
        assertTrue(
                failures.containsAll(List.of(good, bad, blank)),
                "encode failures and rolled-back successes all returned: " + failures);
        assertEquals(0, store.pendingEncodedCount(player), "nothing kept in memory either");
        assertFalse(store.saveSync(), "degraded store still refuses to write");

        // Nothing was ever persisted: a fresh store over the same path stays empty.
        assertEquals(List.of(), store(dir).takeForDelivery(player));
        assertFalse(dir.resolve(DeathKeptResidueStore.FILE_NAME).toFile().exists());
    }

    @Test
    void degradedStoreRefusesSaveAndTakeRestoresPendingForRetry(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        FakeResidue residue =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        DeathKeptResidueStore<FakeResidue> store = store(dir);
        store.stash(player, List.of(residue));

        store.markDegradedForTest();
        assertTrue(store.isDegradedForTest());
        assertFalse(store.saveSync(), "degraded store must refuse to overwrite");
        assertEquals(List.of(), store.takeForDelivery(player), "nothing distributed without persist");
        assertEquals(1, store.pendingEncodedCount(player), "pending restored in memory for retry");

        // The on-disk state was never destructively overwritten: a fresh store still delivers it.
        assertEquals(List.of(residue), store(dir).takeForDelivery(player));
    }

    @Test
    void restashAfterTakeRoundTripsExactlyOnceFullInventoryRetry(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        FakeResidue residue =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        DeathKeptResidueStore<FakeResidue> store = store(dir);
        store.stash(player, List.of(residue));

        // Delivery attempt with a full inventory: caller re-stashes the leftover (P11).
        List<FakeResidue> taken = store.takeForDelivery(player);
        assertEquals(List.of(), store.stash(player, taken), "re-stash must succeed");
        assertEquals(List.of(residue), store(dir).takeForDelivery(player));
        assertEquals(List.of(), store(dir).takeForDelivery(player), "still exactly-once overall");
    }

    /**
     * B-251 patrol regression (re-stash path): when the delivery-retry {@code restash} save
     * fails (full inventory leftover), the entries must stay pending in memory instead of
     * being rolled back and lost — {@code takeForDelivery} already persisted the removal, so
     * rollback would discard the residue immediately. After the path recovers, {@code
     * saveSync()} persists them and a restarted store hands them out exactly once.
     */
    @Test
    void restashRetainsOnSaveFailureThenRecoverySavePersistsExactlyOnce(@TempDir Path dir)
            throws Exception {
        UUID player = UUID.randomUUID();
        FakeResidue residue =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));

        Path storeDir = dir.resolve("store");
        Path file = storeDir.resolve(DeathKeptResidueStore.FILE_NAME);
        DeathKeptResidueStore<FakeResidue> store =
                new DeathKeptResidueStore<>(file, LOGGER, FAKE_CODEC);
        assertEquals(List.of(), store.stash(player, List.of(residue)));

        // Delivery attempt: removal is persisted before distribution (save-then-distribute).
        List<FakeResidue> taken = store.takeForDelivery(player);
        assertEquals(List.of(residue), taken);
        assertEquals(0, store.pendingEncodedCount(player));

        // Sabotage the store path so the re-stash save fails (inventory was full, caller
        // re-stashes the leftover). Unlike stash(), restash must retain in memory and must
        // not report the save-failed stacks as failures.
        Files.delete(file);
        Files.delete(storeDir);
        Files.writeString(storeDir, "blocker", StandardCharsets.UTF_8);
        List<FakeResidue> failures = store.restash(player, taken);
        assertEquals(List.of(), failures, "save-failed re-stash entries are retained, not returned");
        assertEquals(1, store.pendingEncodedCount(player), "leftover retained in memory");
        assertTrue(store.hasPending(player));

        // Recovery: restore the directory and flush (onDisable-equivalent saveSync). The
        // retained entry must now be persisted.
        Files.delete(storeDir);
        Files.createDirectories(storeDir);
        assertTrue(store.saveSync(), "recovery save succeeds");
        String persisted = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(persisted.contains("minecraft:bone"), persisted);

        // After restart the retained residue is delivered exactly once.
        DeathKeptResidueStore<FakeResidue> restarted =
                new DeathKeptResidueStore<>(file, LOGGER, FAKE_CODEC);
        assertEquals(List.of(residue), restarted.takeForDelivery(player));
        assertEquals(List.of(), restarted.takeForDelivery(player), "still exactly-once overall");
        DeathKeptResidueStore<FakeResidue> restartedAgain =
                new DeathKeptResidueStore<>(file, LOGGER, FAKE_CODEC);
        assertEquals(List.of(), restartedAgain.takeForDelivery(player));
    }

    @Test
    void saveSyncFlushIsIdempotentAndPreservesPendingAcrossReload(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        FakeResidue residue =
                new FakeResidue("minecraft:bone", 1, List.of("fugu_bosslife:residue_id"));
        DeathKeptResidueStore<FakeResidue> store = store(dir);
        store.stash(player, List.of(residue));
        // onDisable-equivalent flush: pending state must remain intact after reload.
        assertTrue(store.saveSync());
        assertEquals(List.of(residue), store(dir).takeForDelivery(player));
    }
}
