package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.delivery.PlayerdataSnapshotReader;
import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerdataNbtInspectorTest {
    @TempDir Path temp;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @Test
    void readsAuthoritativeModernDatWithReceiptsAndFingerprints() throws Exception {
        Path dat = temp.resolve("players").resolve("data").resolve(PLAYER + ".dat");
        Files.createDirectories(dat.getParent());
        var receipt = new PlayerdataNbtInspector.ClaimReceipt(
                "claim-abc", "ent-1", "op-1", PLAYER.toString(), "a".repeat(64),
                6L, 7L, 4L, 1L, 5L, "b".repeat(64));
        byte[] gzip = NbtTestWriter.gzip(NbtTestWriter.writeRoot(sampleRoot(receipt)));
        Files.write(dat, gzip);

        var inspection = PlayerdataNbtInspector.inspectFile(dat, PLAYER);
        assertEquals(PlayerdataNbtInspector.ReadStatus.READABLE, inspection.status());
        assertEquals(Sha256.hex(Sha256.digest(gzip)), inspection.savedDatSha256OrNull());
        assertTrue(inspection.savedDatSha256OrNull().matches("[0-9a-f]{64}"));
        assertEquals(7L, inspection.claimSaveGen());
        assertEquals(3L, inspection.sellSaveGen());
        assertEquals(List.of(receipt), inspection.claimReceipts());
        assertEquals(receipt, inspection.receiptForAttempt("claim-abc"));
        assertEquals(4, inspection.totalStorageItemCount());
        assertEquals(java.util.Set.of("claim-abc"), inspection.inventoryClaimAttemptIds());
        assertEquals("EQ:fugu-lounge:darts", inspection.stringPdcOrNull(0, "fugu:trader_equipment"));

        String diamondPdcSha = CanonicalSlotFingerprint.customPdcFingerprintSha256(Map.of(
                "fugu:claim_attempt_id", "claim-abc",
                "fugu:trader_equipment", "EQ:fugu-lounge:darts"));
        var expectedDiamond = CanonicalSlotFingerprint.fingerprintHex(
                new CanonicalSlotFingerprint.SlotTuple(
                        0, "minecraft:diamond", 3, "claim-abc", "EQ:fugu-lounge:darts", "", "", "",
                        diamondPdcSha));
        assertEquals(expectedDiamond, inspection.slotFingerprintOrNull(0));

        String boardPdcSha = CanonicalSlotFingerprint.customPdcFingerprintSha256(Map.of(
                "fugumarket:board_item_instrument", "ABCD",
                "fugumarket:board_item_size", "2x2"));
        var expectedBoard = CanonicalSlotFingerprint.fingerprintHex(
                new CanonicalSlotFingerprint.SlotTuple(
                        1, "minecraft:paper", 1, "", "", "2x2", "ABCD", "", boardPdcSha));
        assertEquals(expectedBoard, inspection.slotFingerprintOrNull(1));
    }

    @Test
    void readsPaper262PublicBukkitValuesUnderCustomDataAndMatchesCanonicalFingerprint()
            throws Exception {
        Map<String, Object> publicBukkitValues = new LinkedHashMap<>();
        publicBukkitValues.put("fugu:claim_attempt_id", "claim-paper-262");
        publicBukkitValues.put("fugu:trader_equipment", "EQ:fugu-lounge:darts");

        Map<String, Object> customData = new LinkedHashMap<>();
        customData.put("PublicBukkitValues", publicBukkitValues);
        customData.put("unrelated_non_pdc_scalar", "ignored-when-pbv-present");

        Map<String, Object> components = new LinkedHashMap<>();
        components.put("minecraft:custom_data", customData);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("Slot", (byte) 4);
        item.put("id", "minecraft:diamond");
        item.put("count", 2);
        item.put("components", components);

        String expectedPdcSha = CanonicalSlotFingerprint.customPdcFingerprintSha256(Map.of(
                "fugu:claim_attempt_id", "claim-paper-262",
                "fugu:trader_equipment", "EQ:fugu-lounge:darts"));
        var expectedTuple = new CanonicalSlotFingerprint.SlotTuple(
                4, "minecraft:diamond", 2, "claim-paper-262", "EQ:fugu-lounge:darts", "", "", "",
                expectedPdcSha);
        String expectedHex = CanonicalSlotFingerprint.fingerprintHex(expectedTuple);

        var directTuple = PlayerdataNbtInspector.tupleFromNbtItem(4, item);
        assertEquals(expectedTuple, directTuple);
        assertEquals(expectedHex, CanonicalSlotFingerprint.fingerprintHex(directTuple));

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("UUID", uuidInts(PLAYER));
        root.put("DataVersion", 4784);
        root.put("Inventory", List.of(item));

        Path dat = temp.resolve("players").resolve("data").resolve(PLAYER + "-p262.dat");
        Files.createDirectories(dat.getParent());
        Files.write(dat, NbtTestWriter.gzip(NbtTestWriter.writeRoot(root)));

        var inspection = PlayerdataNbtInspector.inspectFile(dat, PLAYER);
        assertEquals(PlayerdataNbtInspector.ReadStatus.READABLE, inspection.status());
        assertEquals(expectedHex, inspection.slotFingerprintOrNull(4));
        assertEquals("claim-paper-262", inspection.stringPdcOrNull(4, "fugu:claim_attempt_id"));
        assertEquals("EQ:fugu-lounge:darts", inspection.stringPdcOrNull(4, "fugu:trader_equipment"));
        assertEquals(java.util.Set.of("claim-paper-262"), inspection.inventoryClaimAttemptIds());
    }

    @Test
    void snapshotReaderMapsToSpiWithReceiptEntry() throws Exception {
        Path world = temp.resolve("world");
        Path dat = world.resolve("players").resolve("data").resolve(PLAYER + ".dat");
        Files.createDirectories(dat.getParent());
        var receipt = new PlayerdataNbtInspector.ClaimReceipt(
                "claim-xyz", "ent-2", "op-2", PLAYER.toString(), "c".repeat(64),
                1L, 2L, 0L, 1L, 1L, "d".repeat(64));
        Files.write(dat, NbtTestWriter.gzip(NbtTestWriter.writeRoot(sampleRoot(receipt))));

        var inspector = new PlayerdataNbtInspector(
                () -> world, Runnable::run);
        var snapshot = inspector.readAuthoritativeSnapshotAsync(PLAYER).get(10, TimeUnit.SECONDS);
        assertEquals(PlayerdataSnapshotReader.ReadStatus.READABLE, snapshot.status());
        assertEquals(7L, snapshot.claimSaveGen());
        assertEquals(3L, snapshot.sellSaveGen());
        assertTrue(snapshot.slotFingerprintsBySlot().containsKey(0));
        assertEquals(
                PlayerdataNbtInspector.encodeReceipts(List.of(receipt)),
                snapshot.stringPdcOrNull(-1, "fugu:claim_receipts"));
    }

    @Test
    void missingFileIsNotFoundAndGarbageOrUuidMismatchIsAmbiguous() throws Exception {
        Path missing = temp.resolve("players").resolve("data").resolve(PLAYER + ".dat");
        assertEquals(
                PlayerdataNbtInspector.ReadStatus.NOT_FOUND,
                PlayerdataNbtInspector.inspectFile(missing, PLAYER).status());

        Path garbage = temp.resolve("garbage.dat");
        Files.write(garbage, new byte[] {1, 2, 3, 4, 5});
        assertEquals(
                PlayerdataNbtInspector.ReadStatus.AMBIGUOUS_OR_UNREADABLE,
                PlayerdataNbtInspector.inspectFile(garbage, PLAYER).status());

        Path wrongUuid = temp.resolve("wrong.dat");
        var root = sampleRoot(new PlayerdataNbtInspector.ClaimReceipt(
                "claim-abc", "ent-1", "op-1", PLAYER.toString(), "a".repeat(64),
                6L, 7L, 4L, 1L, 5L, "b".repeat(64)));
        root.put("UUID", uuidInts(UUID.randomUUID()));
        Files.write(wrongUuid, NbtTestWriter.gzip(NbtTestWriter.writeRoot(root)));
        assertEquals(
                PlayerdataNbtInspector.ReadStatus.AMBIGUOUS_OR_UNREADABLE,
                PlayerdataNbtInspector.inspectFile(wrongUuid, PLAYER).status());
    }

    @Test
    void receiptsJsonRoundTrips() {
        var receipts = List.of(
                new PlayerdataNbtInspector.ClaimReceipt(
                        "claim-1", "ent-1", "op-1", PLAYER.toString(), "a".repeat(64),
                        0L, 1L, 0L, 2L, 2L, "b".repeat(64)),
                new PlayerdataNbtInspector.ClaimReceipt(
                        "claim-2", "ent-2", "op-2", PLAYER.toString(), "c".repeat(64),
                        5L, 6L, 9L, 1L, 10L, "d".repeat(64)));
        assertEquals(receipts, PlayerdataNbtInspector.parseReceipts(
                PlayerdataNbtInspector.encodeReceipts(receipts)));
        assertEquals(List.of(), PlayerdataNbtInspector.parseReceipts("[]"));
        assertEquals(List.of(), PlayerdataNbtInspector.parseReceipts(""));
    }

    @Test
    void authoritativePathUsesModernLayoutOnly() {
        Path world = temp.resolve("world");
        assertEquals(
                world.resolve("players").resolve("data").resolve(PLAYER + ".dat"),
                PlayerdataPaths.resolveAuthoritative(world, PLAYER));
    }

    private static Map<String, Object> sampleRoot(PlayerdataNbtInspector.ClaimReceipt receipt) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("UUID", uuidInts(PLAYER));
        root.put("DataVersion", 3959);
        Map<String, Object> diamondCustom = new LinkedHashMap<>();
        diamondCustom.put("fugu:claim_attempt_id", "claim-abc");
        diamondCustom.put("fugu:trader_equipment", "EQ:fugu-lounge:darts");
        Map<String, Object> diamondComponents = new LinkedHashMap<>();
        diamondComponents.put("minecraft:custom_data", diamondCustom);
        Map<String, Object> diamond = new LinkedHashMap<>();
        diamond.put("Slot", (byte) 0);
        diamond.put("id", "minecraft:diamond");
        diamond.put("count", 3);
        diamond.put("components", diamondComponents);

        Map<String, Object> boardCustom = new LinkedHashMap<>();
        boardCustom.put("fugumarket:board_item_size", "2x2");
        boardCustom.put("fugumarket:board_item_instrument", "ABCD");
        Map<String, Object> boardComponents = new LinkedHashMap<>();
        boardComponents.put("minecraft:custom_data", boardCustom);
        Map<String, Object> board = new LinkedHashMap<>();
        board.put("Slot", (byte) 1);
        board.put("id", "minecraft:paper");
        board.put("count", 1);
        board.put("components", boardComponents);
        root.put("Inventory", List.of(diamond, board));

        Map<String, Object> playerPdc = new LinkedHashMap<>();
        playerPdc.put("fugu:claim_save_gen", 7L);
        playerPdc.put("fugu:sell_save_gen", 3L);
        playerPdc.put("fugu:claim_receipts", PlayerdataNbtInspector.encodeReceipts(List.of(receipt)));
        Map<String, Object> fugu = new LinkedHashMap<>();
        fugu.put("persistentDataContainer", playerPdc);
        root.put("fugu", fugu);
        return root;
    }

    private static int[] uuidInts(UUID uuid) {
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        return new int[] {
                (int) (msb >> 32), (int) msb, (int) (lsb >> 32), (int) lsb};
    }
}
