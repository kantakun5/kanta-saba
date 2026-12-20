package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.villager.ShopWireCodec.BuyEntry;
import dev.fugu.villager.ShopWireCodec.ChatLine;
import dev.fugu.villager.ShopWireCodec.DeliveryCard;
import dev.fugu.villager.ShopWireCodec.SellEntry;
import dev.fugu.villager.ShopWireCodec.ShopAction;
import dev.fugu.villager.ShopWireCodec.ShopSnapshot;
import dev.fugu.villager.ShopWireCodec.TraderCard;
import dev.fugu.villager.TraderHaggleRules.HaggleConfig;
import dev.fugu.villager.TraderHaggleService.TalkOutcome;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShopCompanionBridgeTest {
    @TempDir Path temp;

    @Test
    void capabilityCheckRequiresOnlineChannelAndNotClassic() {
        assertTrue(ShopCompanionBridge.isCompanionCapable(true, true, false));
        assertFalse(ShopCompanionBridge.isCompanionCapable(false, true, false));
        assertFalse(ShopCompanionBridge.isCompanionCapable(true, false, false));
        assertFalse(ShopCompanionBridge.isCompanionCapable(true, true, true));
    }

    @Test
    void wireCodecEncodesSnapshotAndRoundTripsActions() {
        ShopSnapshot snap =
                new ShopSnapshot(
                        true,
                        "BUY",
                        "general",
                        "ポッケ",
                        "旅商人",
                        "general",
                        1,
                        "常連",
                        25,
                        60,
                        200,
                        150,
                        64,
                        1,
                        4,
                        false,
                        false,
                        "HAPPY",
                        "いらっしゃい！",
                        10_000L,
                        2,
                        "",
                        0,
                        1,
                        "",
                        List.of(
                                new TraderCard(
                                        "general", "ポッケ", "旅商人", "BUNDLE", true, 1, "常連", 25, 60, 200, 150, 15, "納品未", true)),
                        List.of(
                                new BuyEntry(
                                        0, "STRING:8", "STRING", "STRING", 8, 1000L, 965L, "Oracle", 64, 64, 0, 8, true, 0, false, false, List.of(), "general", "旅商人 ポッケ", true)),
                        List.of(
                                new SellEntry(0, "革", "LEATHER", 4, 800L, 800L, 0L, false, true, "")),
                        DeliveryCard.EMPTY,
                        List.of(new ChatLine("ポッケ", "いらっしゃい！", false)));
        byte[] packet = ShopWireCodec.encodeSnapshotS2C(snap);
        assertEquals(ShopWireCodec.MAGIC_S2C, ByteBuffer.wrap(packet).getInt(0));
        assertEquals(1, packet[4]);
        String json = new String(packet, ShopWireCodec.HEADER_BYTES, packet.length - ShopWireCodec.HEADER_BYTES, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"traderId\":\"general\""));
        assertTrue(json.contains("\"haggleDiscountBps\":150"));

        ShopAction talk = new ShopAction("TALK", "general", "旅の話聞かせて！", 0, 0);
        byte[] c2s = ShopWireCodec.encodeActionC2S(talk);
        assertEquals(talk, ShopWireCodec.decodeActionC2S(c2s));

        assertThrows(IllegalArgumentException.class, () -> ShopWireCodec.decodeActionC2S(new byte[] {'B', 'A', 'D', '1', 1, '{', '}'}));
    }

    @Test
    void haggleServiceEnforcesCooldownTurnsAndMoodBreakdown() {
        AtomicLong nowMs = new AtomicLong(Instant.parse("2026-12-05T03:00:00Z").toEpochMilli());
        Clock mutableClock =
                new Clock() {
                    @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
                    @Override public Clock withZone(java.time.ZoneId zone) { return this; }
                    @Override public Instant instant() { return Instant.ofEpochMilli(nowMs.get()); }
                };
        HaggleConfig cfg =
                new HaggleConfig(
                        true, 4, 1000, 300, 9200, 8500, 2500L, 120, false,
                        "http://localhost/v1", "sarashina3-nano", "missing.txt", 5, 6);
        TraderHaggleStore store = new TraderHaggleStore(temp.resolve("haggle.yml"), Logger.getLogger("BridgeTest"));
        TraderAiClient ai = new TraderAiClient(cfg, temp, Logger.getLogger("BridgeTest"));
        TraderHaggleService svc = new TraderHaggleService(store, ai, cfg, Runnable::run, mutableClock);

        TraderDefinition pokke =
                new TraderDefinition(
                        "general", "ポッケ", "旅商人", "LEATHERWORKER", "PLAINS", "general",
                        1.2, false, false, List.of(), List.of(), List.of());
        UUID player = UUID.randomUUID();

        AtomicReference<TalkOutcome> out = new AtomicReference<>();
        svc.submitTalk(player, "Tester", pokke, 0, "バックパックすごいね！", out::set);
        assertTrue(out.get().accepted());
        assertEquals(200, out.get().state().discountBps());
        assertEquals(64, out.get().state().mood());
        assertEquals(1, out.get().state().turnsUsed());

        // Cooldown rejection before 2500ms
        svc.submitTalk(player, "Tester", pokke, 0, "もう一声！", out::set);
        assertFalse(out.get().accepted());
        assertEquals(1, out.get().state().turnsUsed());

        // Rude utterances drive mood <= 10 -> breakdown locks trader and wipes positive discount
        for (int i = 0; i < 3; i++) {
            nowMs.addAndGet(3_000L);
            svc.submitTalk(player, "Tester", pokke, 0, "タダでよこせ", out::set);
        }
        assertTrue(out.get().state().locked());
        assertTrue(out.get().state().discountBps() <= 0);

        // Further talk after lock returns locked immediately
        nowMs.addAndGet(3_000L);
        svc.submitTalk(player, "Tester", pokke, 0, "ごめんね", out::set);
        assertFalse(out.get().accepted());
        assertTrue(out.get().state().locked());

        // Admin reset restores clean state
        svc.resetPlayer(player, "general");
        assertEquals(0, svc.haggleDiscountBps(player, "general", 0));
    }

    @Test
    void rejectsIntOverflowInWireCodecAndChecksBuySellPermissions() {
        byte[] overflow =
                "FSA1\u0001{\"type\":\"BUY\",\"traderId\":\"general\",\"arg\":\"\",\"index\":4294967296,\"quantity\":1}"
                        .getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> ShopWireCodec.decodeActionC2S(overflow));

        assertTrue(ShopCompanionBridge.hasBuyPermission(true, false));
        // Gate-3 P1-3 (design §2.2): OP alone never grants general purchase permission.
        assertFalse(ShopCompanionBridge.hasBuyPermission(false, true));
        assertFalse(ShopCompanionBridge.hasBuyPermission(false, false));

        assertTrue(ShopCompanionBridge.hasSellPermission(true, false));
        assertFalse(ShopCompanionBridge.hasSellPermission(false, true));
        assertFalse(ShopCompanionBridge.hasSellPermission(false, false));
    }

    @Test
    void callbackToctouAndDayRolloverAndExecutorRejectionDoNotLeakOrCorrupt() {
        // 01:59:59 JST on 2026-12-05 -> 2026-12-05 day key (16:59:59 UTC)
        AtomicLong nowMs = new AtomicLong(Instant.parse("2026-12-05T16:59:59Z").toEpochMilli());
        Clock mutableClock =
                new Clock() {
                    @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
                    @Override public Clock withZone(java.time.ZoneId zone) { return this; }
                    @Override public Instant instant() { return Instant.ofEpochMilli(nowMs.get()); }
                };
        HaggleConfig cfg =
                new HaggleConfig(
                        true, 4, 1000, 300, 9200, 8500, 2500L, 120, false,
                        "http://localhost/v1", "sarashina3-nano", "missing.txt", 5, 6);
        TraderHaggleStore store = new TraderHaggleStore(temp.resolve("haggle-rollover.yml"), Logger.getLogger("BridgeTest"));
        TraderAiClient ai = new TraderAiClient(cfg, temp, Logger.getLogger("BridgeTest"));
        java.util.Queue<Runnable> pendingMain = new java.util.ArrayDeque<>();
        TraderHaggleService svc = new TraderHaggleService(store, ai, cfg, pendingMain::add, mutableClock);

        TraderDefinition pokke =
                new TraderDefinition(
                        "general", "ポッケ", "旅商人", "LEATHERWORKER", "PLAINS", "general",
                        1.2, false, false, List.of(), List.of(), List.of());
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();

        // Start request for playerA before 02:00 JST (day = 2026-12-05)
        AtomicReference<TalkOutcome> outcomeA = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean inFlightInsideCallback = new java.util.concurrent.atomic.AtomicBoolean(true);
        svc.submitTalk(
                playerA,
                "A",
                pokke,
                0,
                "バックパックすごいね！",
                res -> {
                    inFlightInsideCallback.set(svc.isInFlight(playerA));
                    outcomeA.set(res);
                });
        assertTrue(svc.isInFlight(playerA));

        // Duplicate request while in flight is rejected without clearing inFlight
        AtomicReference<TalkOutcome> dupOut = new AtomicReference<>();
        svc.submitTalk(playerA, "A", pokke, 0, "もう一回！", dupOut::set);
        assertFalse(dupOut.get().accepted());
        assertTrue(svc.isInFlight(playerA));

        // Cross 02:00 JST -> 2026-12-06 and have playerB save new-day state
        nowMs.set(Instant.parse("2026-12-05T17:00:05Z").toEpochMilli());
        store.putAndSave(
                "2026-12-06",
                playerB,
                "general",
                new TraderHaggleStore.HaggleState(70, 200, 1, false, "new-day", "DEAL", List.of()));

        // Now execute playerA's delayed main-thread callback from 2026-12-05
        assertEquals(1, pendingMain.size());
        pendingMain.poll().run();
        assertFalse(inFlightInsideCallback.get(), "inFlight must already be released when onComplete runs");
        assertFalse(svc.isInFlight(playerA));
        assertFalse(outcomeA.get().accepted());
        // PlayerB's 2026-12-06 state must remain completely intact!
        assertEquals(200, store.getOrDefault("2026-12-06", playerB, "general", 0).discountBps());

        // Normal turn on new day: verify inFlight is already false inside onComplete
        nowMs.addAndGet(5_000L);
        java.util.concurrent.atomic.AtomicBoolean normalInFlightInsideCallback = new java.util.concurrent.atomic.AtomicBoolean(true);
        AtomicReference<TalkOutcome> normalOut = new AtomicReference<>();
        svc.submitTalk(
                playerA,
                "A",
                pokke,
                0,
                "バックパックすごいね！",
                res -> {
                    normalInFlightInsideCallback.set(svc.isInFlight(playerA));
                    normalOut.set(res);
                });
        assertTrue(svc.isInFlight(playerA));
        pendingMain.poll().run();
        assertFalse(normalInFlightInsideCallback.get(), "inFlight must be false inside normal completion callback");
        assertTrue(normalOut.get().accepted());

        // TOCTOU re-check: if state becomes locked while request is in flight, callback discards mutation
        nowMs.addAndGet(5_000L);
        AtomicReference<TalkOutcome> toctouOut = new AtomicReference<>();
        svc.submitTalk(playerA, "A", pokke, 0, "バックパックすごいね！", toctouOut::set);
        assertTrue(svc.isInFlight(playerA));
        store.putAndSave(
                "2026-12-06",
                playerA,
                "general",
                new TraderHaggleStore.HaggleState(50, 0, 4, true, "locked", "ANNOYED", List.of()));
        pendingMain.poll().run();
        assertFalse(svc.isInFlight(playerA));
        assertFalse(toctouOut.get().accepted());
        assertEquals(4, store.getOrDefault("2026-12-06", playerA, "general", 0).turnsUsed());

        // Rejected executor releases inFlight cleanly
        TraderHaggleService rejectingSvc =
                new TraderHaggleService(
                        store,
                        ai,
                        cfg,
                        r -> { throw new IllegalStateException("rejected"); },
                        mutableClock);
        UUID playerC = UUID.randomUUID();
        AtomicReference<TalkOutcome> rejOut = new AtomicReference<>();
        rejectingSvc.submitTalk(playerC, "C", pokke, 0, "バックパックすごいね！", rejOut::set);
        assertFalse(rejectingSvc.isInFlight(playerC));
        assertFalse(rejOut.get().accepted());
    }

    @Test
    void computesPreDiscountPriceForOracleAndStandardizesHaggleBreakdown() {
        TraderCatalog.TraderQuote oracleQuote =
                new TraderCatalog.TraderQuote(118L, 100L, 1L, "trader:oracle+t0+h200", 1.20, 0, 0, 200, false);
        assertEquals(120L, ShopCompanionBridge.preDiscountMinor(oracleQuote));

        TraderCatalog.TraderQuote fixedQuote =
                new TraderCatalog.TraderQuote(2_125_000L, 2_500_000L, 0L, "trader+t4+h1000", 1.0, 4, 800, 1000, true);
        assertEquals(2_500_000L, ShopCompanionBridge.preDiscountMinor(fixedQuote));

        String discText = ShopCompanionBridge.formatDiscountBreakdown(false, "1.00", 1.20, 200, 250);
        assertTrue(discText.contains("(交渉割引 2.5%)"));
        String markupText = ShopCompanionBridge.formatDiscountBreakdown(true, "10.00", 1.0, 0, -300);
        assertTrue(markupText.contains("(割増 +3.0%)"));
    }

    @Test
    void companionSellEntryMapsAppraisedRaidArtifactAndBlockedLoot() {
        TraderSellService.SlotAppraisal artifactAppraisal =
                new TraderSellService.SlotAppraisal(
                        true, 4_250_000L, 4_250_000L, 0L, 0, false, false, "");
        SellEntry artifactEntry =
                ShopCompanionBridge.toSellEntry(
                        7, "古代の炉心", "AMETHYST_SHARD", 1, artifactAppraisal);
        assertTrue(artifactEntry.sellable());
        assertEquals(4_250_000L, artifactEntry.unitSellMinor());
        assertEquals(4_250_000L, artifactEntry.baseMinor());
        assertEquals(0L, artifactEntry.enchantBonusMinor());
        assertEquals("", artifactEntry.rejectReason());

        TraderSellService.SlotAppraisal blockedAppraisal =
                new TraderSellService.SlotAppraisal(
                        false, 0L, 0L, 0L, 0, false, false, "特殊品のため買取不可");
        SellEntry blockedEntry =
                ShopCompanionBridge.toSellEntry(
                        8, "未脱出戦利品", "DIAMOND", 1, blockedAppraisal);
        assertFalse(blockedEntry.sellable());
        assertEquals(0L, blockedEntry.unitSellMinor());
        assertEquals("特殊品のため買取不可", blockedEntry.rejectReason());

        ShopSnapshot snap =
                new ShopSnapshot(
                        true, "SELL", "blackmarket", "ザン", "闇市", "blackmarket",
                        0, "顔見知り", 0, 20, 0, 0, 50, 0, 4, false, false, "NEUTRAL", "何を持ってきた？",
                        0L, 2, "", 0, 1, "", List.of(), List.of(),
                        List.of(artifactEntry, blockedEntry), DeliveryCard.EMPTY, List.of());
        byte[] encoded = ShopWireCodec.encodeSnapshotS2C(snap);
        String json =
                new String(
                        encoded,
                        ShopWireCodec.HEADER_BYTES,
                        encoded.length - ShopWireCodec.HEADER_BYTES,
                        StandardCharsets.UTF_8);
        assertTrue(json.contains("\"unitSellMinor\":4250000"));
        assertTrue(json.contains("\"rejectReason\":\"特殊品のため買取不可\""));
    }

    @Test
    void potionBuyEntryMapsDedicatedAlchemyFurnaceMaterialAndNotes() {
        assertEquals(
                "CAULDRON",
                ShopCompanionBridge.potionBuyMaterialName("alchemy_cauldron", "CAULDRON"));
        assertEquals("CAULDRON", ShopCompanionBridge.potionBuyMaterialName("alchemy_cauldron", null));
        assertEquals("CAULDRON", ShopCompanionBridge.potionBuyMaterialName("alchemy_cauldron", "AIR"));
        assertEquals("POTION", ShopCompanionBridge.potionBuyMaterialName("magnet", "POTION"));
        assertEquals("POTION", ShopCompanionBridge.potionBuyMaterialName("magnet", null));

        assertEquals(
                List.of("2×2専用3Dアトリエ錬金炉・買うだけ"),
                ShopCompanionBridge.potionBuyNotes("alchemy_cauldron"));
        assertEquals(List.of("極端ポーション・買うだけ"), ShopCompanionBridge.potionBuyNotes("magnet"));
    }

    @Test
    void normalV2BuyResolvesByItemKeyOnVariableShelvesWhereLegacyPositionIsForbidden() {
        // Gate-3 P1: blocks/potion/food/weapons reject contractVersion=0 position buys, but a
        // strict v2 keyed buy (contractVersion=2 + itemKey + viewEpoch) resolves and is allowed.
        for (String traderId : List.of("blocks", "potion", "food", "weapons")) {
            BuyEntry normal =
                    new BuyEntry(
                                    4,
                                    "STONE:1",
                                    "STONE",
                                    "STONE",
                                    1,
                                    100L,
                                    90L,
                                    "",
                                    10,
                                    10,
                                    0,
                                    5,
                                    true,
                                    0,
                                    false,
                                    false,
                                    List.of(),
                                    traderId,
                                    traderId,
                                    true)
                            .asNormalV2(5L);
            BuyEntry equipment =
                    new BuyEntry(
                                    5,
                                    "EQ:example:dummy",
                                    "dummy",
                                    "PAPER",
                                    1,
                                    100L,
                                    100L,
                                    "",
                                    1,
                                    1,
                                    0,
                                    1,
                                    false,
                                    0,
                                    false,
                                    true,
                                    List.of(),
                                    traderId,
                                    traderId,
                                    true)
                            .asEquipment("EQ:example:dummy", "", "quote-1", 100L, 1L, 1L, 5L, "", "");
            List<BuyEntry> shelf = List.of(normal, equipment);

            var action =
                    new ShopAction("BUY", traderId, "", 99, 1, 2, "STONE:1", "", "", "", 0L, 0L, 5L);
            // The client's claimed index (99) is ignored: resolution is by itemKey.
            BuyEntry resolved =
                    ShopCompanionBridge.resolveNormalV2BuyEntry(shelf, traderId, "STONE:1", 5L);
            assertEquals(normal, resolved, traderId);
            assertEquals(4, resolved.index(), traderId);
            assertTrue(
                    ShopCompanionBridge.isNormalV2BuyAllowed(action, resolved, 5L), traderId);

            // Stale epoch, wrong trader, equipment key, and legacy framing all fail closed.
            assertEquals(
                    null,
                    ShopCompanionBridge.resolveNormalV2BuyEntry(shelf, traderId, "STONE:1", 4L),
                    traderId);
            assertFalse(
                    ShopCompanionBridge.isNormalV2BuyAllowed(
                            new ShopAction(
                                    "BUY", traderId, "", 4, 1, 2, "STONE:1", "", "", "", 0L, 0L, 4L),
                            resolved,
                            5L),
                    traderId);
            assertEquals(
                    null,
                    ShopCompanionBridge.resolveNormalV2BuyEntry(
                            shelf, traderId, "EQ:example:dummy", 5L),
                    traderId);
            assertFalse(
                    ShopCompanionBridge.isNormalV2BuyAllowed(
                            new ShopAction("BUY", traderId, "", 4, 1), resolved, 5L),
                    traderId);
            assertFalse(
                    ShopCompanionBridge.isLegacyPositionBuyAllowed(traderId, false, true, 4, 6),
                    traderId);
        }
    }

    @Test
    void staticCatalogBaselineIsRecordedBeforeBuyAndNeverSelfCertifiesAtBuy() {
        // Gate-3 P2 (design §6.2 condition ①): no baseline -> unchanged check fails closed;
        // the baseline is pinned explicitly (startup / first snapshot), then compared.
        ShopCompanionBridge bridge = new ShopCompanionBridge(null, null);
        TraderDefinition def =
                new TraderDefinition(
                        "general",
                        "ポッケ",
                        "旅商人",
                        "LEATHERWORKER",
                        "PLAINS",
                        "general",
                        1.2,
                        false,
                        false,
                        List.of(
                                new TraderItem(
                                        org.bukkit.Material.STONE, 1, 5, 100L, null, null, 0, 0)),
                        List.of(),
                        List.of());
        TraderDefinition changedStock =
                new TraderDefinition(
                        "general",
                        "ポッケ",
                        "旅商人",
                        "LEATHERWORKER",
                        "PLAINS",
                        "general",
                        1.2,
                        false,
                        false,
                        List.of(
                                new TraderItem(
                                        org.bukkit.Material.STONE, 1, 6, 100L, null, null, 0, 0)),
                        List.of(),
                        List.of());

        assertFalse(bridge.staticCatalogUnchanged(def));
        assertFalse(ShopCompanionBridge.staticCatalogHashMatches(null, "x"));

        bridge.recordStaticCatalogBaseline(def);
        assertTrue(bridge.staticCatalogUnchanged(def));
        assertFalse(bridge.staticCatalogUnchanged(changedStock));
        assertTrue(
                ShopCompanionBridge.staticCatalogHashMatches(
                        ShopCompanionBridge.staticCatalogHash(def),
                        ShopCompanionBridge.staticCatalogHash(def)));
    }

    private static Player gatePlayerProxy(UUID playerUuid) {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getUniqueId".equals(name)) {
                        return playerUuid;
                    }
                    if ("isOnline".equals(name)) {
                        return true;
                    }
                    if ("getListeningPluginChannels".equals(name)) {
                        // Empty channels: pushSnapshot returns before any plugin access,
                        // so the gate notice on the session is observable with plugin=null.
                        return Set.of();
                    }
                    if ("toString".equals(name)) {
                        return "gate-test-player";
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == (args == null ? null : args[0]);
                    }
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) {
                        return false;
                    }
                    if (type.isPrimitive()) {
                        return 0;
                    }
                    return null;
                };
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(), new Class<?>[] {Player.class}, handler);
    }

    private static ShopAction strictEquipmentAction() {
        return new ShopAction(
                "BUY", "general", "", 0, 1, 2, "EQ:example:dummy", "", "quote-1", "order-op-1",
                100L, 1L, 5L);
    }

    @Test
    void companionEquipmentGateSeamIsClosedWithFixedNonIdentifyingNotice() {
        // B-309: the gate is instance-based. An unwired bridge (plugin == null) fails closed,
        // an explicit true/throwing/null supplier fails closed, and false reopens.
        assertTrue(
                new ShopCompanionBridge(null, null).isEquipmentPurchaseBlocked(),
                "plugin==null fails closed");
        assertTrue(
                new ShopCompanionBridge(null, null, () -> true).isEquipmentPurchaseBlocked(),
                "stopped supplier blocks");
        assertFalse(
                new ShopCompanionBridge(null, null, () -> false).isEquipmentPurchaseBlocked(),
                "open supplier reopens");
        assertTrue(
                new ShopCompanionBridge(
                                null,
                                null,
                                () -> {
                                    throw new IllegalStateException("gate supplier failure");
                                })
                        .isEquipmentPurchaseBlocked(),
                "throwing supplier fails closed");
        assertTrue(
                new ShopCompanionBridge(null, null, null).isEquipmentPurchaseBlocked(),
                "null supplier fails closed");
        UUID player = UUID.randomUUID();
        String notice = ShopCompanionBridge.equipmentPurchaseGateNotice(player);
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE, notice);
        assertTrue(notice.contains("購入受付を停止"), notice);
        assertFalse(notice.contains(player.toString()), notice);
        // Null UUID falls back to the same fixed notice and never embeds an identifier.
        assertEquals(
                VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE,
                ShopCompanionBridge.equipmentPurchaseGateNotice(null));
    }

    @Test
    void handleBuyRefusesStrictEquipmentAtAcceptanceGateBeforePermissionOrPluginAccess() {
        // plugin=null: any permission/trader/coordinator access before the gate would NPE.
        // The proxy also has no buy permission, proving the gate runs before that check.
        ShopCompanionBridge bridge = new ShopCompanionBridge(null, null);
        ShopCompanionBridge.SessionState st = new ShopCompanionBridge.SessionState();
        UUID playerId = UUID.randomUUID();
        Player player = gatePlayerProxy(playerId);

        bridge.handleBuy(player, st, strictEquipmentAction());
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE, st.notice);
        assertFalse(st.notice.contains(playerId.toString()), st.notice);

        // Same refusal through the wire-action dispatch route (handleAction -> BUY).
        bridge.handleAction(player, strictEquipmentAction());
    }

    @Test
    void handleEquipmentBuyRefusesAtAcceptanceGateBeforeCoordinatorAccess() {
        ShopCompanionBridge bridge = new ShopCompanionBridge(null, null);
        ShopCompanionBridge.SessionState st = new ShopCompanionBridge.SessionState();
        UUID playerId = UUID.randomUUID();
        Player player = gatePlayerProxy(playerId);

        bridge.handleEquipmentBuy(player, st, strictEquipmentAction());
        assertEquals(VillagerPurchaseService.PURCHASE_ACCEPTANCE_STOPPED_MESSAGE, st.notice);
        assertFalse(st.notice.contains(playerId.toString()), st.notice);
        assertTrue(st.equipmentQuotes.isEmpty(), "gate consumed/issued no equipment quote");
    }

    @Test
    void ensureEquipmentStateIssuesNoQuoteWhileAcceptanceGateClosed() {
        // plugin=null: quote issuance (or even unlocked-cache resolution) before the gate
        // would NPE on plugin access; the gate must return first.
        ShopCompanionBridge bridge = new ShopCompanionBridge(null, null);
        ShopCompanionBridge.SessionState st = new ShopCompanionBridge.SessionState();
        st.open = true;
        st.view = "BUY";
        st.traderId = "general";
        Player player = gatePlayerProxy(UUID.randomUUID());

        bridge.ensureEquipmentState(player, st);
        assertTrue(st.equipmentQuotes.isEmpty(), "no quote cached while gate closed");
        assertTrue(st.pendingEquipmentQuotes.isEmpty(), "no quote issuance started");
        assertNull(st.unlockedCache, "gate returns before unlocked/quote resolution");
    }
}
