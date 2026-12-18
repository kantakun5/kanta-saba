package dev.fugu.cooking.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.DishVisualRow;
import dev.fugu.cooking.items.CookingItems;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingCompanionBridgeTest {

    @TempDir
    Path tempDir;

    private static DishVisualRow visual(String key, String vessel, boolean deleted) {
        return new DishVisualRow(
                key, "ai", "owner-uuid", "Owner", "dish", key,
                new byte[0], 24, 24, vessel, "", "", "", "", 1, 0, deleted, 0L, 0L);
    }

    private static Player fakePlayer(boolean op, Set<String> permissions) {
        return (Player) Proxy.newProxyInstance(
                CookingCompanionBridgeTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "isOp":
                            return op;
                        case "hasPermission":
                            return args != null && args.length == 1 && args[0] instanceof String perm
                                    && permissions.contains(perm);
                        case "getName":
                            return "Fake";
                        case "toString":
                            return "FakePlayer";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == (args == null ? null : args[0]);
                        default:
                            Class<?> type = method.getReturnType();
                            if (!type.isPrimitive()) {
                                return null;
                            }
                            if (type == boolean.class) {
                                return false;
                            }
                            if (type == char.class) {
                                return '\0';
                            }
                            if (type == long.class) {
                                return 0L;
                            }
                            if (type == double.class) {
                                return 0.0d;
                            }
                            if (type == float.class) {
                                return 0.0f;
                            }
                            return 0;
                    }
                });
    }

    @Test
    void requestVisualTokenBucketIsSeparatedFromUserActionRate() {
        CookingCompanionBridge.SessionState st = new CookingCompanionBridge.SessionState();
        st.lastActionMs = 123_456L;
        long now = 1_000_000L;
        for (int i = 0; i < CookingCompanionBridge.VISUAL_REQUEST_BURST; i++) {
            assertTrue(CookingCompanionBridge.consumeVisualRequestToken(st, now), "burst " + i);
        }
        assertFalse(CookingCompanionBridge.consumeVisualRequestToken(st, now));
        assertFalse(CookingCompanionBridge.consumeVisualRequestToken(st, now + 99L));
        assertTrue(CookingCompanionBridge.consumeVisualRequestToken(st, now + 100L));
        // Visual requests never touch the user-action timestamp.
        assertEquals(123_456L, st.lastActionMs);
        assertEquals(20, CookingCompanionBridge.AI_PAGE_SIZE);
    }

    @Test
    void uploadBeginValidationRejectsShortChunkCountsAndLongNames() {
        assertTrue(CookingCompanionBridge.isValidUploadBegin("up1", "art.png", 65_536, 4));
        assertTrue(CookingCompanionBridge.isValidUploadBegin("up1", "art.png", 16_384, 1));
        assertTrue(CookingCompanionBridge.isValidUploadBegin("up1", "x".repeat(128), 100, 1));
        // 65536 bytes in a single 16KiB chunk can never arrive whole.
        assertFalse(CookingCompanionBridge.isValidUploadBegin("up1", "art.png", 65_536, 1));
        assertFalse(CookingCompanionBridge.isValidUploadBegin("up1", "art.png", 32_769, 2));
        assertFalse(CookingCompanionBridge.isValidUploadBegin("up1", "x".repeat(129), 100, 1));
        assertFalse(CookingCompanionBridge.isValidUploadBegin("", "art.png", 100, 1));
        assertFalse(CookingCompanionBridge.isValidUploadBegin("up1", "art.png", 0, 1));
        assertFalse(CookingCompanionBridge.isValidUploadBegin("up1", "art.png", 65_537, 4));
    }

    @Test
    void uploadChunkGateIsStrictlySequentialAndBudgetExactWithoutDoubleCounting() {
        // 16 concurrent sessions reserving 64KiB each exactly fill the 1MiB BEGIN budget.
        CookingCompanionBridge.UploadSession[] sessions = new CookingCompanionBridge.UploadSession[16];
        long reservedTotal = 0L;
        for (int i = 0; i < sessions.length; i++) {
            sessions[i] = new CookingCompanionBridge.UploadSession(
                    "up" + i, "art", 65_536, 4, "", false, "", 0L);
            reservedTotal += sessions[i].totalBytes;
        }
        assertEquals(CookingCompanionBridge.MAX_UPLOAD_TOTAL_BYTES, reservedTotal);
        for (CookingCompanionBridge.UploadSession session : sessions) {
            // The first chunk of every session is accepted: the aggregate check runs at BEGIN
            // only, so filling the reserved budget exactly must not reject chunks.
            assertTrue(CookingCompanionBridge.canAcceptUploadChunk(session, 0, 16_384));
            assertFalse(CookingCompanionBridge.canAcceptUploadChunk(session, 1, 16_384));
            session.chunks[0] = new byte[16_384];
            session.receivedChunks++;
            session.receivedBytes += 16_384;
            assertTrue(CookingCompanionBridge.canAcceptUploadChunk(session, 1, 16_384));
            assertFalse(CookingCompanionBridge.canAcceptUploadChunk(session, 2, 16_384));
            assertFalse(CookingCompanionBridge.canAcceptUploadChunk(session, 1, 0));
            assertFalse(CookingCompanionBridge.canAcceptUploadChunk(session, 1, 16_385));
        }
    }

    @Test
    void uploadCompletionRequiresExactBytes() {
        CookingCompanionBridge.UploadSession session = new CookingCompanionBridge.UploadSession(
                "up", "art", 10, 1, "", false, "", 0L);
        session.chunks[0] = new byte[9];
        session.receivedChunks = 1;
        session.receivedBytes = 9;
        assertFalse(CookingCompanionBridge.isUploadComplete(session));
        session.receivedBytes = 10;
        assertTrue(CookingCompanionBridge.isUploadComplete(session));
    }

    @Test
    void aiDexVesselMappingCoversAllNineTypesAndVisualOverride() {
        assertEquals("plate", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.BOWL));
        assertEquals("ramen", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.RAMEN));
        assertEquals("skillet", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.SKILLET_PLATE));
        assertEquals("donabe", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.DONABE));
        assertEquals("board", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.FUNAMORI));
        assertEquals("parfait", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.DESSERT));
        assertEquals("parfait", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.DRINK));
        assertEquals("plate", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.PLATTER));
        assertEquals("plate", CookingCompanionBridge.normalizeAiDexVessel(null, AiVesselType.BIZARRE));
        assertEquals("plate", CookingCompanionBridge.normalizeAiDexVessel(null, null));
        // A live visual's stored vessel wins; a deleted visual falls back to the record mapping.
        assertEquals("cauldron", CookingCompanionBridge.normalizeAiDexVessel(
                visual("ai:000000000001", "cauldron", false), AiVesselType.BOWL));
        assertEquals("ramen", CookingCompanionBridge.normalizeAiDexVessel(
                visual("ai:000000000001", "cauldron", true), AiVesselType.RAMEN));
    }

    @Test
    void traderShopSuccessClosesCookingUiAndFailureKeepsItOpen() {
        CookingCompanionBridge.SessionState st = new CookingCompanionBridge.SessionState();
        st.open = true;
        CookingCompanionBridge.applyTraderShopResult(st, true);
        assertFalse(st.open);
        st.open = true;
        CookingCompanionBridge.applyTraderShopResult(st, false);
        assertTrue(st.open);
    }

    @Test
    void studioSelectClearsStaleComboForCustomArt() {
        CookingCompanionBridge.SessionState st = new CookingCompanionBridge.SessionState();
        st.studioComboHash = "ai:oldoldoldold";
        CookingCompanionBridge.applyStudioSelect(st, "", "u_0123456789abcdef");
        assertEquals("", st.studioComboHash);
        assertEquals("u_0123456789abcdef", st.studioVisualKey);

        CookingCompanionBridge.applyStudioSelect(st, "", "ai:newnewnewnew");
        assertEquals("ai:newnewnewnew", st.studioComboHash);

        CookingCompanionBridge.applyStudioSelect(st, "explicitcombo1", "u_0123456789abcdef");
        assertEquals("ai:explicitcombo1", st.studioComboHash);

        CookingCompanionBridge.applyStudioSelect(st, "onlycombo123", "");
        assertEquals("ai:onlycombo123", st.studioComboHash);
        assertEquals("ai:onlycombo123", st.studioVisualKey);
    }

    @Test
    void classicFilterOnlyAllowsKnownCategories() {
        assertEquals("", CookingCompanionBridge.normalizeClassicFilter("nonsense-category"));
        assertEquals("", CookingCompanionBridge.normalizeClassicFilter("x".repeat(64)));
        assertEquals("", CookingCompanionBridge.normalizeClassicFilter(null));
        assertEquals("all", CookingCompanionBridge.normalizeClassicFilter("all"));
        assertEquals("JAPANESE_SEAFOOD", CookingCompanionBridge.normalizeClassicFilter("JAPANESE_SEAFOOD"));
        assertEquals("和食・海鮮", CookingCompanionBridge.normalizeClassicFilter("和食・海鮮"));
    }

    @Test
    void aiPageClampedIntoRange() {
        assertEquals(0, CookingCompanionBridge.clampPage(-3, 5));
        assertEquals(4, CookingCompanionBridge.clampPage(99, 5));
        assertEquals(2, CookingCompanionBridge.clampPage(2, 5));
        assertEquals(0, CookingCompanionBridge.clampPage(3, 1));
    }

    @Test
    void uploadBeginChunkCommitAtSameTimestampAllPassWithoutRefreshingRate() {
        // R2-A-P0-1: the client sends BEGIN -> CHUNK xN -> COMMIT synchronously (0ms apart).
        CookingCompanionBridge.SessionState st = new CookingCompanionBridge.SessionState();
        long now = 1_000_000L;
        assertTrue(CookingCompanionBridge.isValidUploadBegin("up1", "art.png", 4, 1));
        assertTrue(CookingCompanionBridge.consumeSharedActionRate(st, "UPLOAD_PNG_BEGIN", now));
        assertEquals(now, st.lastActionMs);
        assertFalse(CookingCompanionBridge.consumeSharedActionRate(st, "OPEN", now));

        Map<UUID, CookingCompanionBridge.UploadSession> uploads = new HashMap<>();
        UUID uuid = UUID.randomUUID();
        CookingCompanionBridge.UploadSession session =
                new CookingCompanionBridge.UploadSession("up1", "art", 4, 1, "", false, "", now);
        uploads.put(uuid, session);

        assertTrue(CookingCompanionBridge.consumeSharedActionRate(st, "UPLOAD_PNG_CHUNK", now));
        assertTrue(CookingCompanionBridge.canAcceptUploadChunk(session, 0, 4));
        session.chunks[0] = new byte[] {1, 2, 3, 4};
        session.receivedChunks++;
        session.receivedBytes += 4;
        assertTrue(CookingCompanionBridge.isUploadComplete(session));

        // COMMIT at the same timestamp must pass and must not refresh lastActionMs.
        assertTrue(CookingCompanionBridge.consumeSharedActionRate(st, "UPLOAD_PNG_COMMIT", now));
        assertEquals(now, st.lastActionMs);
        assertTrue(CookingCompanionBridge.takeUploadSession(uploads, uuid, "up1") == session);
        assertTrue(uploads.isEmpty());
        // A second (orphan) COMMIT finds no live session and is a harmless no-op.
        assertNull(CookingCompanionBridge.takeUploadSession(uploads, uuid, "up1"));

        // The 100ms gate from BEGIN still applies to ordinary actions.
        assertFalse(CookingCompanionBridge.consumeSharedActionRate(st, "OPEN", now));
        assertTrue(CookingCompanionBridge.consumeSharedActionRate(st, "OPEN", now + 100L));
    }

    @Test
    void uploadCommitWithoutLiveSessionIsHarmlessNoOp() {
        Map<UUID, CookingCompanionBridge.UploadSession> uploads = new HashMap<>();
        UUID uuid = UUID.randomUUID();
        assertNull(CookingCompanionBridge.takeUploadSession(uploads, uuid, "up1"));
        uploads.put(uuid, new CookingCompanionBridge.UploadSession("up1", "art", 4, 1, "", false, "", 0L));
        assertNull(CookingCompanionBridge.takeUploadSession(uploads, uuid, "wrong-id"));
        assertEquals(1, uploads.size());
    }

    @Test
    void customSelectionClearsStaleAiComboAndStudioOutputsBlankCombo() {
        // R2-A-P1-1: AI dish -> PNG upload / custom apply.
        CookingCompanionBridge.SessionState st = new CookingCompanionBridge.SessionState();
        CookingCompanionBridge.applyStudioSelect(st, "", "ai:oldoldoldold");
        assertEquals("ai:oldoldoldold", st.studioComboHash);

        CookingCompanionBridge.selectCustomStudioArt(st, "u_0123456789abcdef");
        assertEquals("u_0123456789abcdef", st.studioVisualKey);
        assertEquals("", st.studioComboHash);
        DishVisualRow customLive = new DishVisualRow(
                "u_0123456789abcdef", "custom", "owner-uuid", "Owner", "my art", "",
                new byte[0], 16, 16, "plate", "", "", "", "", 1, 0, false, 0L, 0L);
        String targetKind = CookingCompanionBridge.studioTargetKind(customLive, customLive.visualKey());
        assertEquals("custom", targetKind);
        assertEquals("", CookingCompanionBridge.studioTargetComboHash(
                targetKind, customLive.deleted(), customLive.visualKey()));
        assertEquals("u_0123456789abcdef",
                CookingCompanionBridge.studioTargetVisualKey(customLive));
        assertEquals("", CookingCompanionBridge.studioTargetComboHash("none", false, ""));
        assertEquals("", CookingCompanionBridge.studioTargetComboHash("ai", true, "ai:oldoldoldold"));
    }

    @Test
    void deletingSelectedStudioTargetClearsComboAndDoesNotResurrectOldAiKey() {
        CookingCompanionBridge.SessionState st = new CookingCompanionBridge.SessionState();
        CookingCompanionBridge.applyStudioSelect(st, "", "ai:deaddeaddead");
        assertEquals("ai:deaddeaddead", st.studioComboHash);

        CookingCompanionBridge.clearStudioSelectionIfDeleted(st, "ai:deaddeaddead");
        assertEquals("", st.studioVisualKey);
        assertEquals("", st.studioComboHash);
        String restoredTarget = st.studioVisualKey.isBlank()
                ? CookingItems.normalizeAiVisualKey(st.studioComboHash)
                : st.studioVisualKey;
        assertEquals("", restoredTarget);
        assertEquals("", CookingCompanionBridge.studioTargetComboHash("none", false, restoredTarget));
        assertEquals("", CookingCompanionBridge.studioTargetVisualKey(
                visual("ai:deaddeaddead", "plate", true)));

        // Deleting an unrelated art keeps the current custom selection...
        CookingCompanionBridge.selectCustomStudioArt(st, "u_0123456789abcdef");
        CookingCompanionBridge.clearStudioSelectionIfDeleted(st, "u_9999999999999999");
        assertEquals("u_0123456789abcdef", st.studioVisualKey);
        // ...while deleting the selected custom art clears it.
        CookingCompanionBridge.clearStudioSelectionIfDeleted(st, "u_0123456789abcdef");
        assertEquals("", st.studioVisualKey);
        assertEquals("", st.studioComboHash);
    }

    @Test
    void studioTargetVisualKeyBlankUntilLiveRowExists() {
        // R2-A-P1-2: ungenerated/deleted AI -> "" (client first generation, reroll=false);
        // live AI -> "ai:..." (client reroll = !targetVisualKey.isBlank() reaches 2nd/OP reroll).
        assertEquals("", CookingCompanionBridge.studioTargetVisualKey(null));
        assertEquals("", CookingCompanionBridge.studioTargetVisualKey(
                visual("ai:abc123abc123", "plate", true)));
        DishVisualRow live = visual("ai:abc123abc123", "plate", false);
        assertEquals("ai:abc123abc123", CookingCompanionBridge.studioTargetVisualKey(live));
        assertFalse(CookingCompanionBridge.studioTargetVisualKey(live).isBlank());
        assertTrue(CookingCompanionBridge.studioTargetVisualKey(null).isBlank());
        // The ungenerated AI target is still identifiable via its combo hash.
        assertEquals("ai:abc123abc123",
                CookingCompanionBridge.studioTargetComboHash("ai", false, "ai:abc123abc123"));
    }

    @Test
    void strictEquipmentPurchaseRequestShapeIsEnforced() {
        Map<String, Object> strict = new LinkedHashMap<>();
        strict.put("action", "SHOP_BUY");
        strict.put("sku", "utensil:iron_skillet");
        strict.put("contractVersion", 2L);
        strict.put("itemKey", "EQ:fugu-cooking:iron_skillet");
        strict.put("quoteId", "quote-1");
        strict.put("orderOpId", "order-1");
        strict.put("expectedPriceMinor", 50_000L);
        strict.put("catalogGeneration", 3L);
        strict.put("viewEpoch", 7L);
        assertTrue(CookingCompanionBridge.isStrictEquipmentPurchaseRequest(strict));

        // Legacy SHOP_BUY framing (sku only) must not pass the strict equipment gate.
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("action", "SHOP_BUY");
        legacy.put("sku", "utensil:iron_skillet");
        assertFalse(CookingCompanionBridge.isStrictEquipmentPurchaseRequest(legacy));

        Map<String, Object> wrongVersion = new LinkedHashMap<>(strict);
        wrongVersion.put("contractVersion", 3L);
        assertFalse(CookingCompanionBridge.isStrictEquipmentPurchaseRequest(wrongVersion));

        Map<String, Object> noQuote = new LinkedHashMap<>(strict);
        noQuote.put("quoteId", "");
        assertFalse(CookingCompanionBridge.isStrictEquipmentPurchaseRequest(noQuote));

        Map<String, Object> seasoningKey = new LinkedHashMap<>(strict);
        seasoningKey.put("itemKey", "EQ:fugu-cooking:secret_dashi");
        assertFalse(CookingCompanionBridge.isStrictEquipmentPurchaseRequest(seasoningKey));

        assertFalse(CookingCompanionBridge.isStrictEquipmentPurchaseRequest(null));
    }

    @Test
    void shopBuyDuplicateRejectedAndPaidOfflinePurchaseQueuedPending() throws Exception {
        // R2-A-P1-3: per-player in-flight lock (CookingGui parity).
        UUID uuid = UUID.randomUUID();
        Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
        assertTrue(CookingCompanionBridge.tryStartPurchase(inFlight, uuid));
        assertFalse(CookingCompanionBridge.tryStartPurchase(inFlight, uuid));
        inFlight.remove(uuid);
        assertTrue(CookingCompanionBridge.tryStartPurchase(inFlight, uuid));
        inFlight.remove(uuid);

        assertTrue(CookingCompanionBridge.shouldQueuePendingDelivery(true, false, true, false));
        assertTrue(CookingCompanionBridge.shouldQueuePendingDelivery(true, true, false, false));
        assertTrue(CookingCompanionBridge.shouldQueuePendingDelivery(true, true, true, true));
        assertFalse(CookingCompanionBridge.shouldQueuePendingDelivery(true, true, true, false));
        assertFalse(CookingCompanionBridge.shouldQueuePendingDelivery(false, false, false, true));

        try (CookingDatabase db = new CookingDatabase(tempDir.resolve("bridge-shop.db"))) {
            Logger logger = Logger.getLogger(CookingCompanionBridgeTest.class.getName());
            UUID seasoningNonce = UUID.randomUUID();
            UUID utensilNonce = UUID.randomUUID();
            CookingCompanionBridge.queuePendingDeliverySafe(
                    db, logger, uuid, seasoningNonce, "seasoning", SeasoningType.SECRET_DASHI.id(), 100L);
            CookingCompanionBridge.queuePendingDeliverySafe(
                    db, logger, uuid, utensilNonce, "utensil", UtensilType.IRON_SKILLET.id(), 250L);

            assertEquals(2, db.listPendingDeliveries(uuid).size());
            var seasoningRow = db.findPendingDelivery(seasoningNonce.toString()).orElseThrow();
            assertEquals("seasoning", seasoningRow.itemKind());
            assertEquals(SeasoningType.SECRET_DASHI.id(), seasoningRow.itemId());
            assertEquals(1, seasoningRow.amount());
            assertEquals(100L, seasoningRow.coinsPaid());
            var utensilRow = db.findPendingDelivery(utensilNonce.toString()).orElseThrow();
            assertEquals("utensil", utensilRow.itemKind());
            assertEquals(UtensilType.IRON_SKILLET.id(), utensilRow.itemId());
            assertEquals(1, utensilRow.amount());
            assertEquals(250L, utensilRow.coinsPaid());
        }
    }

    @Test
    void nonOpAdminPermissionHolderIsNotRejected() {
        // R2-A-P2-1: fugu.cooking.admin alone (non-OP) satisfies the gate and admin checks.
        Player adminOnly = fakePlayer(false, Set.of("fugu.cooking.admin"));
        assertFalse(adminOnly.isOp());
        assertTrue(CookingCompanionBridge.hasAdminPermission(adminOnly));
        assertFalse(!adminOnly.hasPermission("fugu.cooking.use")
                && !CookingCompanionBridge.hasAdminPermission(adminOnly));

        Player plain = fakePlayer(false, Set.of());
        assertFalse(CookingCompanionBridge.hasAdminPermission(plain));
        assertTrue(!plain.hasPermission("fugu.cooking.use")
                && !CookingCompanionBridge.hasAdminPermission(plain));

        Player useOnly = fakePlayer(false, Set.of("fugu.cooking.use"));
        assertFalse(CookingCompanionBridge.hasAdminPermission(useOnly));
        assertFalse(!useOnly.hasPermission("fugu.cooking.use")
                && !CookingCompanionBridge.hasAdminPermission(useOnly));

        assertTrue(CookingCompanionBridge.hasAdminPermission(fakePlayer(true, Set.of())));
        assertFalse(CookingCompanionBridge.hasAdminPermission(null));
    }

    @Test
    void classicDexDishesFollowBossDishGate() {
        // B-251 P2-3: Companion図鑑スナップショットのゲート判定（classicDexSection が使う純ロジック）。
        // ゲートOFFでは40件のみで、ボス料理のID・表示名のどちらも出ない。ONでは44件すべて出る。
        List<String> bossIds = List.of(
                "boss_ignis_grill", "boss_glacies_soup", "boss_ashvald_course", "boss_void_feast");
        List<String> bossNames = List.of("紅蓮の炭火焼き", "氷結の冷製スープ", "灰燼の特製コース", "深淵の饗宴");

        List<DishDefinition> off = CookingCompanionBridge.classicDexDishes(false);
        assertEquals(40, off.size(), "ゲートOFFの図鑑は定番40件");
        for (String id : bossIds) {
            assertTrue(off.stream().noneMatch(d -> d.id().equals(id)), "ゲートOFFでIDを出さない: " + id);
        }
        for (String name : bossNames) {
            assertTrue(off.stream().noneMatch(d -> d.displayName().equals(name)), "ゲートOFFで名前を出さない: " + name);
        }
        assertTrue(off.stream().noneMatch(DishDefinition::isBossDish));

        List<DishDefinition> on = CookingCompanionBridge.classicDexDishes(true);
        assertEquals(44, on.size(), "ゲートONの図鑑は44件");
        for (String id : bossIds) {
            assertTrue(on.stream().anyMatch(d -> d.id().equals(id)), "ゲートONでIDを出す: " + id);
        }
        for (String name : bossNames) {
            assertTrue(on.stream().anyMatch(d -> d.displayName().equals(name)), "ゲートONで名前を出す: " + name);
        }
    }
}
