package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.entitlement.MailboxItemPayloadVerifier;
import dev.fugu.api.trader.EquipmentProtectionPolicy;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.EntitlementStatus;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class PaperMailboxItemPayloadVerifierTest {
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000f1");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-verifier"), 1L);

    private static PaperMailboxItemPayloadVerifier verifier(EntitlementService service) {
        return new PaperMailboxItemPayloadVerifier(service, Runnable::run, new byte[] {1, 2, 3, 4});
    }

    @Test
    void identityTableCoversAllTwentyFourStableKeys() {
        assertEquals(24, EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.size());
        for (String key : EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS) {
            assertTrue(
                    PaperMailboxItemPayloadVerifier.expectedIdentityFor(key).isPresent(),
                    "missing identity for " + key);
        }
        var board = PaperMailboxItemPayloadVerifier.expectedIdentityFor("EQ:fugu-market:board_2x2").orElseThrow();
        assertEquals("minecraft:glow_item_frame", board.materialKey());
        assertEquals("2x2", board.boardSizeOrNull());
        assertEquals(null, board.itemModelOrNull());

        var dummy = PaperMailboxItemPayloadVerifier.expectedIdentityFor("EQ:fugu-combat:training_dummy")
                .orElseThrow();
        assertEquals("minecraft:armor_stand", dummy.materialKey());
        assertTrue(dummy.trainingDummy());
        assertEquals(Set.of("fugucombat:training_dummy_item"), dummy.requiredByteOneKeys());

        var alchemy = PaperMailboxItemPayloadVerifier.expectedIdentityFor("EQ:fugu-potions:alchemy_cauldron")
                .orElseThrow();
        assertEquals("fugu_potions:alchemy_furnace_item", alchemy.itemModelOrNull());
        assertEquals(Set.of("fugu_potions:alchemy_cauldron"), alchemy.requiredByteOneKeys());
    }

    @Test
    void tvIdentitiesPinMaterialModelAndRequiredPdc() {
        Map<String, String> expected =
                Map.of(
                        "EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1",
                        "EQ:fugu-tv:tv_wide_3x2", "fugu_tv:tv_wide_3x2",
                        "EQ:fugu-tv:tv_theater_4x3", "fugu_tv:tv_theater_4x3");
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            var identity =
                    PaperMailboxItemPayloadVerifier.expectedIdentityFor(entry.getKey()).orElseThrow();
            assertEquals("minecraft:polished_blackstone_slab", identity.materialKey(), entry.getKey());
            assertEquals(entry.getValue(), identity.itemModelOrNull(), entry.getKey());
            assertEquals(
                    Map.of("fugu_tv:equipment_tag", entry.getValue()),
                    identity.requiredStringPdc(),
                    entry.getKey());
            assertEquals(Set.of("fugu_tv:place_item"), identity.requiredByteOneKeys(), entry.getKey());
            assertEquals(null, identity.boardSizeOrNull(), entry.getKey());
            assertFalse(identity.trainingDummy(), entry.getKey());
            // placement_token is order-dynamic and deliberately not pinned in the fixed table.
            assertFalse(
                    identity.requiredStringPdc().containsKey("fugu_tv:placement_token"), entry.getKey());
            assertEquals("", PaperMailboxItemPayloadVerifier.normalizeOptionArg(entry.getKey(), "ABCD"));
        }
    }

    @Test
    void tvMalformedPdcSnapshotsFailTheVerificationGate() {
        // Positive: B-238 stamped TV item (trader_equipment + TvItems trio) is well-formed.
        Map<NamespacedKey, Object> correct =
                tvPdcStore("EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", true);
        Map<String, Object> snapshot = PaperMailboxItemPayloadVerifier.typedSnapshot(strictPdc(correct));
        assertFalse(EquipmentProtectionPolicy.isMalformedEquipmentPdc(snapshot));
        assertTrue(EquipmentProtectionPolicy.isEquipmentPdc(snapshot));

        // place_item BYTE 0 is malformed (fail-closed before the required-BYTE==1 check).
        Map<NamespacedKey, Object> byteZero =
                tvPdcStore("EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", true);
        byteZero.put(PaperMailboxItemPayloadVerifier.namespacedKey("fugu_tv:place_item"), (byte) 0);
        assertTrue(EquipmentProtectionPolicy.isMalformedEquipmentPdc(
                PaperMailboxItemPayloadVerifier.typedSnapshot(strictPdc(byteZero))));

        // Unknown equipment_tag is malformed; a different known SKU tag is policy-valid but
        // mismatches this SKU's exact requiredStringPdc, so verifyItem rejects it.
        Map<NamespacedKey, Object> unknownTag =
                tvPdcStore("EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_55x1", true);
        assertTrue(EquipmentProtectionPolicy.isMalformedEquipmentPdc(
                PaperMailboxItemPayloadVerifier.typedSnapshot(strictPdc(unknownTag))));
        var small = PaperMailboxItemPayloadVerifier.expectedIdentityFor("EQ:fugu-tv:tv_small_1x1")
                .orElseThrow();
        assertEquals("fugu_tv:tv_small_1x1", small.requiredStringPdc().get("fugu_tv:equipment_tag"));

        // Missing place_item: policy alone cannot see absence, but the identity requires BYTE 1.
        Map<NamespacedKey, Object> missingPlace =
                tvPdcStore("EQ:fugu-tv:tv_small_1x1", "fugu_tv:tv_small_1x1", false);
        assertFalse(missingPlace.containsKey(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu_tv:place_item")));
        assertTrue(small.requiredByteOneKeys().contains("fugu_tv:place_item"));
    }

    @Test
    void tvCanonicalRoundTripAcceptsCorrectStackAndRejectsMismatchedRoundTrip() {
        byte[] canonicalBytes = new byte[] {10, 20, 30};
        String skuId = "fugu_tv:tv_wide_3x2";
        String stableKey = "EQ:fugu-tv:tv_wide_3x2";
        ItemMeta baseMeta = stubItemMeta(
                PaperMailboxItemPayloadVerifier.namespacedKey(skuId),
                tvPdcStore(stableKey, skuId, true));
        StubItemStack baseStack =
                new StubItemStack(Material.POLISHED_BLACKSTONE_SLAB, 1, canonicalBytes, true, baseMeta);

        var result = PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                "minecraft:polished_blackstone_slab",
                baseStack,
                parsed -> List.of(new StubItemStack(
                        Material.POLISHED_BLACKSTONE_SLAB, 1, canonicalBytes, true, baseMeta)));
        assertEquals(
                PaperMailboxItemPayloadVerifier.canonicalPayloadJson(
                        "minecraft:polished_blackstone_slab", canonicalBytes),
                result.canonicalJson());

        // Material mismatch (e.g. PAPER instead of polished_blackstone_slab).
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:polished_blackstone_slab",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER, 1, canonicalBytes, true, baseMeta))));
        // ItemModel mismatch (different SKU model).
        ItemMeta wrongModelMeta = stubItemMeta(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu_tv:tv_small_1x1"),
                tvPdcStore(stableKey, skuId, true));
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:polished_blackstone_slab",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.POLISHED_BLACKSTONE_SLAB, 1, canonicalBytes, true,
                                wrongModelMeta))));
        // equipment_tag mismatch (another SKU's tag).
        ItemMeta wrongTagMeta = stubItemMeta(
                PaperMailboxItemPayloadVerifier.namespacedKey(skuId),
                tvPdcStore(stableKey, "fugu_tv:tv_small_1x1", true));
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:polished_blackstone_slab",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.POLISHED_BLACKSTONE_SLAB, 1, canonicalBytes, true,
                                wrongTagMeta))));
        // place_item missing from the round-tripped PDC.
        ItemMeta missingPlaceMeta = stubItemMeta(
                PaperMailboxItemPayloadVerifier.namespacedKey(skuId),
                tvPdcStore(stableKey, skuId, false));
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:polished_blackstone_slab",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.POLISHED_BLACKSTONE_SLAB, 1, canonicalBytes, true,
                                missingPlaceMeta))));
    }

    private static Map<NamespacedKey, Object> tvPdcStore(
            String stableKey, String skuId, boolean includePlaceItem) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu:trader_equipment"), stableKey);
        store.put(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu_tv:equipment_tag"), skuId);
        if (includePlaceItem) {
            store.put(
                    PaperMailboxItemPayloadVerifier.namespacedKey("fugu_tv:place_item"), (byte) 1);
        }
        store.put(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu_tv:placement_token"),
                "3f5c2d10-0000-4000-8000-000000000010");
        return store;
    }

    @Test
    void canonicalPayloadAndOptionNormalizationFollowDesign() {
        assertEquals(
                "{\"id\":\"minecraft:diamond\",\"count\":1,\"item_b64\":\"AQID\"}",
                PaperMailboxItemPayloadVerifier.canonicalPayloadJson(
                        "minecraft:diamond", new byte[] {1, 2, 3}));
        assertEquals("", PaperMailboxItemPayloadVerifier.normalizeOptionArg("EQ:fugu-market:board_1x1", "auto"));
        assertEquals("", PaperMailboxItemPayloadVerifier.normalizeOptionArg("EQ:fugu-market:board_1x1", "AUTO"));
        assertEquals("ABCD", PaperMailboxItemPayloadVerifier.normalizeOptionArg("EQ:fugu-market:board_1x1", "ABCD"));
        assertEquals("", PaperMailboxItemPayloadVerifier.normalizeOptionArg("EQ:fugu-lounge:darts", "ABCD"));
    }

    @Test
    void verifyItemRejectsUnknownKeyAndOutOfBoundsBeforeDeserialization() {
        var verifier = verifier(req -> EntitlementService.MailboxResult.ok(List.of()));
        assertThrows(IllegalArgumentException.class, () -> verifier.verifyItem(
                new MailboxItemPayloadVerifier.ItemVerifyRequest("EQ:unknown", "", new byte[] {1})));
        assertThrows(IllegalArgumentException.class, () -> verifier.verifyItem(
                new MailboxItemPayloadVerifier.ItemVerifyRequest("EQ:fugu-lounge:darts", "", new byte[0])));
        assertThrows(IllegalArgumentException.class, () -> verifier.verifyItem(
                new MailboxItemPayloadVerifier.ItemVerifyRequest(
                        "EQ:fugu-lounge:darts", "", new byte[PaperMailboxItemPayloadVerifier.MAX_UNIT_ITEM_BYTES + 1])));
        assertThrows(IllegalArgumentException.class, () -> verifier.verifyItem(
                new MailboxItemPayloadVerifier.ItemVerifyRequest("EQ:fugu-lounge:darts", "ABCD", new byte[] {1})));
    }

    @Test
    void dummyAuditFailsClosedOnUndecodableAvailablePayload() throws Exception {
        EntitlementService service = req -> EntitlementService.MailboxResult.ok(List.of(
                new EntitlementService.MailboxEntry(
                        new EntitlementId("ent-bad"), EntitlementStatus.AVAILABLE, "item", "not-json"),
                new EntitlementService.MailboxEntry(
                        new EntitlementId("ent-coin"),
                        EntitlementStatus.AVAILABLE,
                        "coins",
                        "{\"amount_minor\":100}")));
        var result = verifier(service).inspectAvailableDummyOriginsAsync(PLAYER, CTX)
                .get(10, TimeUnit.SECONDS);
        assertTrue(result.decodeFailed());
        assertEquals(Set.of(), result.activeOriginKeys());
    }

    @Test
    void dummyAuditSkipsNonItemEntriesAndReturnsCleanEmptySet() throws Exception {
        EntitlementService service = req -> EntitlementService.MailboxResult.ok(List.of(
                new EntitlementService.MailboxEntry(
                        new EntitlementId("ent-coin"),
                        EntitlementStatus.AVAILABLE,
                        "coins",
                        "{\"amount_minor\":100}"),
                new EntitlementService.MailboxEntry(
                        new EntitlementId("ent-done"),
                        EntitlementStatus.FULFILLED,
                        "item",
                        "not-json")));
        var result = verifier(service).inspectAvailableDummyOriginsAsync(PLAYER, CTX)
                .get(10, TimeUnit.SECONDS);
        assertTrue(!result.decodeFailed());
        assertEquals(Set.of(), result.activeOriginKeys());
    }

    @Test
    void typedSnapshotHandlesByteAndScalarTagsOnStrictCraftBukkitPdc() {
        NamespacedKey cauldronKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu_potions:alchemy_cauldron");
        NamespacedKey equipKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:trader_equipment");
        NamespacedKey shortKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:test_short");
        NamespacedKey intKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:test_int");
        NamespacedKey longKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:test_long");
        NamespacedKey floatKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:test_float");
        NamespacedKey doubleKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:test_double");

        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(cauldronKey, (byte) 1);
        store.put(equipKey, "EQ:fugu-potions:alchemy_cauldron");
        store.put(shortKey, (short) 7);
        store.put(intKey, 42);
        store.put(longKey, 123456789L);
        store.put(floatKey, 1.5f);
        store.put(doubleKey, 2.25d);

        PersistentDataContainer pdc = strictPdc(store);
        // Verify the test double enforces Paper 26.2 CraftPersistentDataContainer type-mismatch semantics.
        assertThrows(IllegalArgumentException.class, () -> pdc.get(cauldronKey, PersistentDataType.STRING));

        Map<String, Object> snapshot = PaperMailboxItemPayloadVerifier.typedSnapshot(pdc);
        assertEquals((byte) 1, snapshot.get("fugu_potions:alchemy_cauldron"));
        assertEquals("EQ:fugu-potions:alchemy_cauldron", snapshot.get("fugu:trader_equipment"));
        assertEquals((short) 7, snapshot.get("fugu:test_short"));
        assertEquals(42, snapshot.get("fugu:test_int"));
        assertEquals(123456789L, snapshot.get("fugu:test_long"));
        assertEquals(1.5f, snapshot.get("fugu:test_float"));
        assertEquals(2.25d, snapshot.get("fugu:test_double"));
        assertFalse(EquipmentProtectionPolicy.isMalformedEquipmentPdc(snapshot));
    }

    @Test
    void canonicalRoundTripRequiresCanonicalByteIdentity() {
        byte[] canonicalBytes = new byte[] {10, 20, 30, 40, 50};
        byte[] reorderedBytes = new byte[] {50, 40, 30, 20, 10};
        assertFalse(java.util.Arrays.equals(canonicalBytes, reorderedBytes));

        NamespacedKey itemModel = PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:cafe_counter");
        NamespacedKey equipKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:trader_equipment");
        NamespacedKey utensilKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:utensil_id");
        NamespacedKey flagKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:flag");

        Map<NamespacedKey, Object> pdcOrderA = new LinkedHashMap<>();
        pdcOrderA.put(equipKey, "EQ:fugu-cooking:cafe_counter");
        pdcOrderA.put(utensilKey, "cafe_counter");
        pdcOrderA.put(flagKey, (byte) 1);

        Map<NamespacedKey, Object> pdcOrderB = new LinkedHashMap<>();
        pdcOrderB.put(flagKey, (byte) 1);
        pdcOrderB.put(utensilKey, "cafe_counter");
        pdcOrderB.put(equipKey, "EQ:fugu-cooking:cafe_counter");

        StubItemStack deserializedStack = new StubItemStack(
                Material.PAPER, 1, canonicalBytes, true, stubItemMeta(itemModel, pdcOrderA));

        // Byte-identical re-serialization passes even when the stub PDC iteration order differs:
        // semantic equivalence alone is not the gate, canonical bytes are.
        PaperMailboxItemPayloadVerifier.CanonicalRoundTrip result =
                PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        deserializedStack,
                        parsed -> {
                            assertEquals(
                                    Base64.getEncoder().encodeToString(canonicalBytes),
                                    parsed.itemB64());
                            return List.of(new StubItemStack(
                                    Material.PAPER,
                                    parsed.count(),
                                    canonicalBytes.clone(),
                                    true,
                                    stubItemMeta(itemModel, pdcOrderB)));
                        });

        String expectedJson =
                PaperMailboxItemPayloadVerifier.canonicalPayloadJson("minecraft:paper", canonicalBytes);
        assertEquals(expectedJson, result.canonicalJson());
        assertEquals(Sha256.hexOfUtf8(expectedJson), result.payloadSha());

        // Non-NBT byte-different re-serialization still fails closed (§3.3-3 slow path requires
        // strictly equal NBT; arbitrary bytes never qualify).
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        deserializedStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER,
                                parsed.count(),
                                reorderedBytes,
                                true,
                                stubItemMeta(itemModel, pdcOrderB)))));
    }

    @Test
    void canonicalRoundTripFailsClosedOnSemanticMismatchOrInvalidReserializedBounds() {
        byte[] canonicalBytes = new byte[] {10, 20, 30};
        NamespacedKey itemModel = PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:cafe_counter");
        NamespacedKey otherModel = PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:stone_oven");
        NamespacedKey equipKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu:trader_equipment");
        NamespacedKey utensilKey = PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:utensil_id");

        Map<NamespacedKey, Object> pdcA = new LinkedHashMap<>();
        pdcA.put(equipKey, "EQ:fugu-cooking:cafe_counter");
        pdcA.put(utensilKey, "cafe_counter");

        Map<NamespacedKey, Object> pdcMutated = new LinkedHashMap<>();
        pdcMutated.put(equipKey, "EQ:fugu-cooking:cafe_counter");
        pdcMutated.put(utensilKey, "stone_oven");

        ItemMeta baseMeta = stubItemMeta(itemModel, pdcA);
        StubItemStack baseStack = new StubItemStack(Material.PAPER, 1, canonicalBytes, true, baseMeta);

        // isSimilar == false -> fail closed.
        StubItemStack dissimilarStack =
                new StubItemStack(Material.PAPER, 1, canonicalBytes, false, baseMeta);
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        dissimilarStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER, 1, canonicalBytes, true, baseMeta))));

        // Material mismatch -> fail closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.DIAMOND, 1, canonicalBytes, true, baseMeta))));

        // ItemModel mismatch -> fail closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER, 1, canonicalBytes, true, stubItemMeta(otherModel, pdcA)))));

        // PDC mismatch -> fail closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER,
                                1,
                                canonicalBytes,
                                true,
                                stubItemMeta(itemModel, pdcMutated)))));

        // Lost ItemMeta -> fail closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER, 1, canonicalBytes, true, null))));

        // Reserialized bytes null, empty, or oversized -> fail closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER, 1, null, true, baseMeta))));
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER, 1, new byte[0], true, baseMeta))));
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        baseStack,
                        parsed -> List.of(new StubItemStack(
                                Material.PAPER,
                                1,
                                new byte[PaperMailboxItemPayloadVerifier.MAX_UNIT_ITEM_BYTES + 1],
                                true,
                                baseMeta))));

        // Null, empty, or oversized canonicalBytes -> fail closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        new StubItemStack(Material.PAPER, 1, null, true, baseMeta),
                        parsed -> List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        new StubItemStack(Material.PAPER, 1, new byte[0], true, baseMeta),
                        parsed -> List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        new StubItemStack(
                                Material.PAPER,
                                1,
                                new byte[PaperMailboxItemPayloadVerifier.MAX_UNIT_ITEM_BYTES + 1],
                                true,
                                baseMeta),
                        parsed -> List.of()));
    }

    @Test
    void canonicalNbtEqualsToleratesOnlyCompoundKeyOrderInRawAndGzipNbt() throws Exception {
        byte[] nestedCanonical =
                compoundEntry(
                        10,
                        "nested",
                        compoundPayload(
                                compoundEntry(3, "x", intPayload(1)),
                                compoundEntry(8, "y", stringPayload("two"))));
        byte[] nestedReordered =
                compoundEntry(
                        10,
                        "nested",
                        compoundPayload(
                                compoundEntry(8, "y", stringPayload("two")),
                                compoundEntry(3, "x", intPayload(1))));
        byte[] canonicalRaw =
                compoundRoot(
                        "",
                        compoundEntry(3, "count", intPayload(1)),
                        compoundEntry(8, "name", stringPayload("cafe_counter")),
                        compoundEntry(1, "flag", bytePayload(1)),
                        nestedCanonical,
                        compoundEntry(
                                9, "tags", listPayload(8, stringPayload("a"), stringPayload("b"))));
        byte[] reorderedRaw =
                compoundRoot(
                        "",
                        compoundEntry(
                                9, "tags", listPayload(8, stringPayload("a"), stringPayload("b"))),
                        nestedReordered,
                        compoundEntry(1, "flag", bytePayload(1)),
                        compoundEntry(8, "name", stringPayload("cafe_counter")),
                        compoundEntry(3, "count", intPayload(1)));

        assertFalse(Arrays.equals(canonicalRaw, reorderedRaw));
        assertTrue(PaperMailboxItemPayloadVerifier.canonicalNbtEquals(canonicalRaw, reorderedRaw));
        assertCanonicalRoundTripPasses(canonicalRaw, reorderedRaw);

        byte[] canonicalGzip = gzipBytes(canonicalRaw);
        byte[] reserializedGzip = gzipBytes(reorderedRaw);
        assertFalse(Arrays.equals(canonicalGzip, reserializedGzip));
        assertTrue(
                PaperMailboxItemPayloadVerifier.canonicalNbtEquals(
                        canonicalGzip, reserializedGzip));
        assertTrue(
                PaperMailboxItemPayloadVerifier.canonicalNbtEquals(canonicalRaw, reserializedGzip));
        assertCanonicalRoundTripPasses(canonicalGzip, reserializedGzip);
    }

    @Test
    void canonicalNbtEqualsAndRoundTripFailClosedOnSemanticDifferences() throws Exception {
        byte[] countEntry = compoundEntry(3, "count", intPayload(1));
        byte[] nameEntry = compoundEntry(8, "name", stringPayload("cafe_counter"));
        byte[] flagEntry = compoundEntry(1, "flag", bytePayload(1));
        byte[] tagsEntry =
                compoundEntry(9, "tags", listPayload(8, stringPayload("a"), stringPayload("b")));
        byte[] emptyEntry = compoundEntry(9, "empty", listPayload(1));
        byte[] base = compoundRoot("", countEntry, nameEntry, flagEntry, tagsEntry, emptyEntry);

        // Value change.
        assertNbtMismatch(
                base,
                compoundRoot(
                        "",
                        compoundEntry(3, "count", intPayload(2)),
                        nameEntry,
                        flagEntry,
                        tagsEntry,
                        emptyEntry));
        // Tag type change: Byte(1) vs Int(1).
        assertNbtMismatch(
                base,
                compoundRoot(
                        "",
                        countEntry,
                        nameEntry,
                        compoundEntry(3, "flag", intPayload(1)),
                        tagsEntry,
                        emptyEntry));
        // Key missing.
        assertNbtMismatch(base, compoundRoot("", countEntry, nameEntry, tagsEntry, emptyEntry));
        // Key added.
        assertNbtMismatch(
                base,
                compoundRoot(
                        "",
                        countEntry,
                        nameEntry,
                        flagEntry,
                        tagsEntry,
                        emptyEntry,
                        compoundEntry(8, "extra", stringPayload("x"))));
        // List element order change.
        assertNbtMismatch(
                base,
                compoundRoot(
                        "",
                        countEntry,
                        nameEntry,
                        flagEntry,
                        compoundEntry(
                                9, "tags", listPayload(8, stringPayload("b"), stringPayload("a"))),
                        emptyEntry));
        // Empty list element type differs (Byte vs Int).
        assertNbtMismatch(
                base,
                compoundRoot(
                        "",
                        countEntry,
                        nameEntry,
                        flagEntry,
                        tagsEntry,
                        compoundEntry(9, "empty", listPayload(3))));
        // Duplicate compound key on the reserialized side.
        assertNbtMismatch(
                base,
                compoundRoot(
                        "", countEntry, nameEntry, countEntry, flagEntry, tagsEntry, emptyEntry));
        // Trailing garbage after the root tag.
        assertNbtMismatch(base, concatBytes(base, new byte[] {0}));
        // Non-NBT bytes.
        assertNbtMismatch(new byte[] {10, 20, 30, 40, 50}, new byte[] {50, 40, 30, 20, 10});
        // Float raw-bit difference (distinct NaN payloads) must not compare equal.
        assertNbtMismatch(
                compoundRoot("", compoundEntry(5, "f", intPayload(0x7fc00001))),
                compoundRoot("", compoundEntry(5, "f", intPayload(0x7fc00002))));

        assertFalse(PaperMailboxItemPayloadVerifier.canonicalNbtEquals(null, base));
        assertFalse(PaperMailboxItemPayloadVerifier.canonicalNbtEquals(base, null));
        assertFalse(PaperMailboxItemPayloadVerifier.canonicalNbtEquals(new byte[0], base));
        assertFalse(PaperMailboxItemPayloadVerifier.canonicalNbtEquals(base, new byte[0]));
        byte[] gz = gzipBytes(base);
        assertFalse(
                PaperMailboxItemPayloadVerifier.canonicalNbtEquals(
                        gz, Arrays.copyOf(gz, gz.length / 2)));
    }

    private static void assertNbtMismatch(byte[] canonicalBytes, byte[] reserializedBytes) {
        assertFalse(
                PaperMailboxItemPayloadVerifier.canonicalNbtEquals(
                        canonicalBytes, reserializedBytes));
        assertCanonicalRoundTripFails(canonicalBytes, reserializedBytes);
    }

    private static void assertCanonicalRoundTripPasses(
            byte[] canonicalBytes, byte[] reserializedBytes) {
        ItemMeta meta = cafeCounterMeta();
        var result =
                PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                        "minecraft:paper",
                        roundTripStack(canonicalBytes, meta),
                        parsed -> List.of(roundTripStack(reserializedBytes, meta)));
        assertEquals(
                PaperMailboxItemPayloadVerifier.canonicalPayloadJson(
                        "minecraft:paper", canonicalBytes),
                result.canonicalJson());
    }

    private static void assertCanonicalRoundTripFails(
            byte[] canonicalBytes, byte[] reserializedBytes) {
        ItemMeta meta = cafeCounterMeta();
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        PaperMailboxItemPayloadVerifier.canonicalizeAndVerifyRoundTrip(
                                "minecraft:paper",
                                roundTripStack(canonicalBytes, meta),
                                parsed -> List.of(roundTripStack(reserializedBytes, meta))));
    }

    private static ItemMeta cafeCounterMeta() {
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu:trader_equipment"),
                "EQ:fugu-cooking:cafe_counter");
        pdc.put(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:utensil_id"),
                "cafe_counter");
        pdc.put(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:flag"), (byte) 1);
        return stubItemMeta(
                PaperMailboxItemPayloadVerifier.namespacedKey("fugu_cooking:cafe_counter"), pdc);
    }

    private static StubItemStack roundTripStack(byte[] bytes, ItemMeta meta) {
        return new StubItemStack(Material.PAPER, 1, bytes, true, meta);
    }

    private static byte[] compoundRoot(String name, byte[]... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(10);
        writeNbtUtf(out, name);
        for (byte[] entry : entries) {
            out.write(entry);
        }
        out.write(0);
        return out.toByteArray();
    }

    private static byte[] compoundPayload(byte[]... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] entry : entries) {
            out.write(entry);
        }
        out.write(0);
        return out.toByteArray();
    }

    private static byte[] compoundEntry(int type, String name, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(type);
        writeNbtUtf(out, name);
        out.write(payload);
        return out.toByteArray();
    }

    private static byte[] listPayload(int elementType, byte[]... elementPayloads)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(elementType);
        writeNbtInt(out, elementPayloads.length);
        for (byte[] element : elementPayloads) {
            out.write(element);
        }
        return out.toByteArray();
    }

    private static byte[] stringPayload(String value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeNbtUtf(out, value);
        return out.toByteArray();
    }

    private static byte[] intPayload(int value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeNbtInt(out, value);
        return out.toByteArray();
    }

    private static byte[] bytePayload(int value) {
        return new byte[] {(byte) value};
    }

    private static void writeNbtUtf(OutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.write((bytes.length >>> 8) & 0xFF);
        out.write(bytes.length & 0xFF);
        out.write(bytes);
    }

    private static void writeNbtInt(OutputStream out, int value) throws IOException {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static byte[] concatBytes(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part);
        }
        return out.toByteArray();
    }

    private static byte[] gzipBytes(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(raw);
        }
        return out.toByteArray();
    }

    private static ItemMeta stubItemMeta(NamespacedKey itemModel, Map<NamespacedKey, Object> pdcStore) {
        PersistentDataContainer pdc = strictPdc(pdcStore);
        return (ItemMeta) Proxy.newProxyInstance(
                ItemMeta.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getItemModel".equals(name)) {
                        return itemModel;
                    }
                    if ("getPersistentDataContainer".equals(name)) {
                        return pdc;
                    }
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret.isPrimitive()) {
                        return 0;
                    }
                    return null;
                });
    }

    private static final class StubItemStack extends ItemStack {
        private final Material type;
        private final int amount;
        private final byte[] serializedBytes;
        private final boolean similarResult;
        private final ItemMeta itemMeta;

        private StubItemStack(
                Material type,
                int amount,
                byte[] serializedBytes,
                boolean similarResult,
                ItemMeta itemMeta) {
            super();
            this.type = type;
            this.amount = amount;
            this.serializedBytes = serializedBytes == null ? null : serializedBytes.clone();
            this.similarResult = similarResult;
            this.itemMeta = itemMeta;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public ItemMeta getItemMeta() {
            return itemMeta;
        }

        @Override
        public byte[] serializeAsBytes() {
            return serializedBytes == null ? null : serializedBytes.clone();
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            return similarResult && stack != null;
        }
    }

    private static PersistentDataContainer strictPdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("has".equals(name) && args != null && args.length >= 1) {
                        Object val = store.get((NamespacedKey) args[0]);
                        if (val == null) {
                            return false;
                        }
                        if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> type) {
                            return type.getComplexType().isInstance(val);
                        }
                        return true;
                    }
                    if ("get".equals(name) && args != null && args.length >= 2) {
                        Object val = store.get((NamespacedKey) args[0]);
                        if (val == null) {
                            return null;
                        }
                        if (args[1] instanceof PersistentDataType<?, ?> type
                                && !type.getComplexType().isInstance(val)) {
                            throw new IllegalArgumentException(
                                    "The found tag instance ("
                                            + val.getClass().getSimpleName()
                                            + ") cannot store "
                                            + type.getComplexType().getSimpleName());
                        }
                        return val;
                    }
                    if ("getKeys".equals(name)) {
                        return Set.copyOf(store.keySet());
                    }
                    if ("isEmpty".equals(name)) {
                        return store.isEmpty();
                    }
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret.isPrimitive()) {
                        return 0;
                    }
                    return null;
                });
    }
}
