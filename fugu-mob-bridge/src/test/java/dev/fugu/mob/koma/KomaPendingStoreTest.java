package dev.fugu.mob.koma;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KomaPendingStoreTest {
    @Test
    void settledEncounterAndRewardIdempotencyPersistsAcrossReload(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);

        assertFalse(store.isEncounterSettled("enc-1"));
        assertTrue(store.markEncounterSettled("enc-1"));
        assertFalse(store.markEncounterSettled("enc-1"));
        assertTrue(store.isEncounterSettled("enc-1"));

        assertTrue(store.markRewardDelivered("koma:enc-1:p1:entry:e1"));
        assertFalse(store.markRewardDelivered("koma:enc-1:p1:entry:e1"));

        KomaPendingStore reloaded = new KomaPendingStore(dir.toFile(), logger);
        assertTrue(reloaded.isEncounterSettled("enc-1"));
        assertTrue(reloaded.isRewardDelivered("koma:enc-1:p1:entry:e1"));
        assertFalse(Files.exists(dir.resolve("koma-pending.yml.tmp")));
    }

    @Test
    void itemBytesRoundTripAndCorruptEntryPreservedOnDecodeFailure(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        UUID playerId = UUID.randomUUID();
        byte[] payload = "paper-nbt-v1-sample".getBytes(StandardCharsets.UTF_8);

        store.enqueueItemBytes(playerId, "enc-bytes", "神域剣", payload);
        store.enqueueCorruptItemBase64ForTest(playerId, "enc-bad", "壊れデータ", "!!!not-base64!!!");
        assertEquals(2, store.pendingItemCount(playerId));

        KomaPendingStore reloaded = new KomaPendingStore(dir.toFile(), logger);
        assertEquals(2, reloaded.pendingItemCount(playerId));

        List<byte[]> decodedSeen = new ArrayList<>();
        KomaPendingStore.ItemBytesCodec testCodec =
                new KomaPendingStore.ItemBytesCodec() {
                    @Override
                    public ItemStack deserialize(byte[] bytes) {
                        decodedSeen.add(bytes);
                        // Simulate decoded item accepted by returning null? No — throw on bad, or test via exception on 2nd.
                        if (new String(bytes, StandardCharsets.UTF_8).equals("paper-nbt-v1-sample")) {
                            throw new IllegalStateException("mock-decode-preserve-check");
                        }
                        return null;
                    }

                    @Override
                    public byte[] serialize(ItemStack stack) {
                        return new byte[0];
                    }
                };
        int delivered = reloaded.deliverItemsWithCodecForTest(playerId, testCodec, s -> true);
        assertEquals(0, delivered);
        assertEquals(1, decodedSeen.size());
        assertArrayEquals(payload, decodedSeen.get(0));
        // Both entries (valid-but-failed-decode + invalid base64) MUST be preserved, never deleted!
        assertEquals(2, reloaded.pendingItemCount(playerId));
    }

    @Test
    void corruptYamlFileIsBackedUpBeforeReinitializing(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("koma-pending.yml");
        Files.writeString(file, "pending:\n  bad: [unterminated\n", StandardCharsets.UTF_8);

        KomaPendingStore store = new KomaPendingStore(dir.toFile(), Logger.getLogger("test"));
        assertEquals(0, store.pendingCount(UUID.randomUUID()));

        long backupCount;
        try (var stream = Files.list(dir)) {
            backupCount =
                    stream.filter(p -> p.getFileName().toString().startsWith("koma-pending.yml.corrupt-"))
                            .count();
        }
        assertEquals(1L, backupCount);
    }

    @Test
    void nonItemPendingRetriesRemoveSuccessesAndKeepFailures(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        UUID playerId = UUID.randomUUID();

        store.enqueueSkill(playerId, 2, true, "koma:enc:p:skill");
        store.enqueueSkill(playerId, 2, true, "koma:enc:p:skill"); // dedup
        store.enqueueCoins(playerId, 300, "koma:enc:p:coin", "koma_reward");
        store.enqueueProofs(playerId, 2, "koma:enc:p:proofs");
        store.enqueueTicket(playerId, "MORIMORI", 1, "koma:enc:p:ticket");
        assertEquals(4, store.pendingCount(playerId));

        KomaPendingStore reloaded = new KomaPendingStore(dir.toFile(), logger);
        assertEquals(4, reloaded.pendingCount(playerId));

        AtomicInteger skillCalls = new AtomicInteger();
        KomaPendingStore.NonItemDispatcher partialFail =
                new KomaPendingStore.NonItemDispatcher() {
                    @Override
                    public boolean grantSkill(
                            Player player, int tier, boolean fromBoss, String idempotencyKey) {
                        skillCalls.incrementAndGet();
                        return false; // still failing
                    }

                    @Override
                    public boolean grantProofs(UUID pid, int proofs) {
                        return true;
                    }

                    @Override
                    public boolean deliverTicket(Player player, String rarity, int count) {
                        return false;
                    }

                    @Override
                    public CompletableFuture<Boolean> grantCoinsAsync(
                            UUID pid, int coins, String idempotencyKey, String reason) {
                        return CompletableFuture.completedFuture(true);
                    }
                };
        int delivered = reloaded.deliverNonItemsForTest(playerId, partialFail);
        assertEquals(2, delivered); // proofs + coins succeeded
        assertEquals(1, skillCalls.get());
        assertEquals(2, reloaded.pendingCount(playerId)); // skill + ticket remain

        KomaPendingStore.NonItemDispatcher allOk =
                new KomaPendingStore.NonItemDispatcher() {
                    @Override
                    public boolean grantSkill(
                            Player player, int tier, boolean fromBoss, String idempotencyKey) {
                        return true;
                    }

                    @Override
                    public boolean grantProofs(UUID pid, int proofs) {
                        return true;
                    }

                    @Override
                    public boolean deliverTicket(Player player, String rarity, int count) {
                        return true;
                    }

                    @Override
                    public CompletableFuture<Boolean> grantCoinsAsync(
                            UUID pid, int coins, String idempotencyKey, String reason) {
                        return CompletableFuture.completedFuture(true);
                    }
                };
        assertEquals(2, reloaded.deliverNonItemsForTest(playerId, allOk));
        assertEquals(0, reloaded.pendingCount(playerId));
    }

    @Test
    void failedCompletedFutureCoinsRemainPendingWithoutThrowing(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        UUID playerId = UUID.randomUUID();
        store.enqueueCoins(playerId, 120, "koma:enc:p:errcoin", "koma_reward");

        KomaPendingStore.NonItemDispatcher failedFuture =
                new KomaPendingStore.NonItemDispatcher() {
                    @Override
                    public boolean grantSkill(
                            Player player, int tier, boolean fromBoss, String idempotencyKey) {
                        return false;
                    }

                    @Override
                    public boolean grantProofs(UUID pid, int proofs) {
                        return false;
                    }

                    @Override
                    public boolean deliverTicket(Player player, String rarity, int count) {
                        return false;
                    }

                    @Override
                    public CompletableFuture<Boolean> grantCoinsAsync(
                            UUID pid, int coins, String idempotencyKey, String reason) {
                        return CompletableFuture.failedFuture(new IllegalStateException("db-down"));
                    }
                };
        assertEquals(0, store.deliverNonItemsForTest(playerId, failedFuture));
        assertEquals(1, store.pendingCount(playerId));
    }

    @Test
    void pendingEntriesPersistAtomicallyAcrossReload(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        KomaPendingStore store = new KomaPendingStore(dir.toFile(), logger);
        UUID playerId = UUID.randomUUID();

        store.enqueueRaw(
                playerId,
                "enc-99",
                "頭目装備",
                Map.of("material", "NETHERITE_SWORD", "level", 420));
        assertEquals(1, store.pendingCount(playerId));
        assertTrue(Files.exists(dir.resolve("koma-pending.yml")));
        assertFalse(Files.exists(dir.resolve("koma-pending.yml.tmp")));

        KomaPendingStore reloaded = new KomaPendingStore(dir.toFile(), logger);
        assertEquals(1, reloaded.pendingCount(playerId));
        assertEquals("enc-99", reloaded.rawEntries(playerId).get(0).get("encounterId"));
    }
}
