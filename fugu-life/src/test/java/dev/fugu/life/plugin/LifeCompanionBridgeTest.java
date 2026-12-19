package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.companion.LifeCompanionUiService.OutboundFrame;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.mastery.LifeBossProcessedItems;

/** Wave 3 Lane 4b (P1-updated): channel routing, recipient delivery, generation guards. */
class LifeCompanionBridgeTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BENEFICIARY = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID WORLD2 = UUID.fromString("00000000-0000-4000-8000-000000000011");

    private LifeCompanionUiService service;
    private LifeCompanionBridge bridge;
    private FakePlayers.Harness harness;
    private LifePluginRuntime runtime;

    @BeforeEach
    void setUp() throws Exception {
        service = new LifeCompanionUiService(tempDir.resolve("life.db"),
                new LifeClock(Instant.parse("2026-12-13T10:00:00+09:00")), true);
        harness = new FakePlayers.Harness();
        runtime = new DirectLifePluginRuntime();
        bridge = new LifeCompanionBridge(null, service, runtime,
                id -> {
                    FakePlayers.FakePlayer fake = harness.byId.get(id);
                    return fake == null ? null : fake.player;
                });
        service.onPlayerSession(PLAYER, WORLD);
        assertTrue(service.openUi(PLAYER).success());
    }

    @AfterEach
    void tearDown() {
        runtime.shutdown();
        service.close();
    }

    @Test
    void channelForFrameRoutesEachMagicToItsChannel() {
        byte[] flf = service.encodeStatePages(PLAYER).get(0);
        byte[] flh = service.encodeHudSnapshot(PLAYER);
        byte[] flv = service.encodeVfxSonar(PLAYER,
                List.of(new LifeWireCodec.SonarPoint(1, 2, 3, 1)), 5_000).get(0);
        byte[] flk = LifeWireCodec.encode(new LifeWireCodec.ToggleSetting(
                1L, 1L, "t-1", 1L, 0L, 1, 1));
        assertEquals(LifeChannels.S2C, LifeChannels.channelForFrame(flf).orElseThrow());
        assertEquals(LifeChannels.HUD, LifeChannels.channelForFrame(flh).orElseThrow());
        assertEquals(LifeChannels.VFX, LifeChannels.channelForFrame(flv).orElseThrow());
        assertEquals(LifeChannels.C2S, LifeChannels.channelForFrame(flk).orElseThrow());
        assertEquals(LifeWireCodec.Channel.S2C.channelId(), LifeChannels.S2C);
        assertEquals(LifeWireCodec.Channel.HUD.channelId(), LifeChannels.HUD);
        assertEquals(LifeWireCodec.Channel.VFX.channelId(), LifeChannels.VFX);
        assertEquals(LifeWireCodec.Channel.C2S.channelId(), LifeChannels.C2S);
        assertTrue(LifeChannels.channelForFrame(new byte[] {9, 9, 9, 9}).isEmpty());
        assertTrue(LifeChannels.channelForFrame(null).isEmpty());
    }

    @Test
    void handleIncomingDelegatesSyncToActionStateAndHudFrames() {
        byte[] sync = LifeWireCodec.encode(new LifeWireCodec.SyncStateRequest(
                1L, 1L, "sync-1", 999L, 0L, 1));
        List<OutboundFrame> responses = bridge.handleIncoming(PLAYER, WORLD, sync);
        assertEquals(3, responses.size());
        assertTrue(responses.stream().allMatch(f -> f.recipientId().equals(PLAYER)));
        assertEquals(LifeChannels.S2C,
                LifeChannels.channelForFrame(responses.get(0).frame()).orElseThrow());
        assertEquals(LifeChannels.S2C,
                LifeChannels.channelForFrame(responses.get(1).frame()).orElseThrow());
        assertEquals(LifeChannels.HUD,
                LifeChannels.channelForFrame(responses.get(2).frame()).orElseThrow());
        assertTrue(LifeWireCodec.decode(responses.get(0).frame())
                instanceof LifeWireCodec.ActionResult);
        assertTrue(LifeWireCodec.decode(responses.get(1).frame())
                instanceof LifeWireCodec.StatePage);
        assertTrue(LifeWireCodec.decode(responses.get(2).frame())
                instanceof LifeWireCodec.HudSnapshot);
    }

    @Test
    void handleIncomingDiscardsBadBytesWithoutThrowing() {
        assertTrue(bridge.handleIncoming(PLAYER, WORLD, new byte[] {1, 2, 3}).isEmpty());
        assertTrue(bridge.handleIncoming(PLAYER, WORLD, null).isEmpty());
        assertTrue(bridge.handleIncoming(UUID.randomUUID(), WORLD,
                LifeWireCodec.encode(new LifeWireCodec.SyncStateRequest(
                        1L, 1L, "sync-x", 0L, 0L, 1))).isEmpty());
    }

    @Test
    void sendFrameRoutesToFakePlayerByMagicChannel() {
        FakePlayers.FakePlayer fake = harness.add("Steve", PLAYER, WORLD);
        byte[] page = service.encodeStatePages(PLAYER).get(0);
        byte[] hud = service.encodeHudSnapshot(PLAYER);
        byte[] sonar = service.encodeVfxSonar(PLAYER,
                List.of(new LifeWireCodec.SonarPoint(4, 64, 4, 2)), 15_000).get(0);
        byte[] wand = service.encodeWandGhost(PLAYER,
                List.of(new LifeWireCodec.WandCell(4, 64, 4, 0)), 5_000).get(0);
        assertTrue(bridge.sendFrame(fake.player, page));
        assertTrue(bridge.sendFrame(fake.player, hud));
        assertTrue(bridge.sendFrame(fake.player, sonar));
        assertTrue(bridge.sendFrame(fake.player, wand));
        assertEquals(1, fake.sentOn(LifeChannels.S2C).size());
        assertEquals(1, fake.sentOn(LifeChannels.HUD).size());
        assertEquals(2, fake.sentOn(LifeChannels.VFX).size());
        assertEquals(LifeChannels.S2C, fake.pluginMessages.get(0).channel());
        // A C2S frame is never sent back out on a server channel.
        byte[] c2s = LifeWireCodec.encode(new LifeWireCodec.ToggleSetting(
                1L, 1L, "t-9", 1L, 0L, 1, 1));
        assertTrue(!bridge.sendFrame(fake.player, c2s));
        assertEquals(4, fake.pluginMessages.size());
    }

    @Test
    void submitIncomingDeliversConsentStatusToCasterAndResultToResponder() {
        FakePlayers.FakePlayer caster = harness.add("Steve", PLAYER, WORLD);
        FakePlayers.FakePlayer beneficiary = harness.add("Alex", BENEFICIARY, WORLD);
        service.onPlayerSession(BENEFICIARY, WORLD);

        LifeCompanionUiService.ConsentIssueVerification issued =
                service.issueConsentForVerification(PLAYER, BENEFICIARY, 3, 1);
        assertEquals(2, bridge.deliverOutbound(issued.frames()));
        assertEquals(1, beneficiary.sentOn(LifeChannels.S2C).size());
        assertTrue(LifeWireCodec.decode(beneficiary.sentOn(LifeChannels.S2C).get(0).bytes())
                instanceof LifeWireCodec.ConsentPrompt);
        assertEquals(1, caster.sentOn(LifeChannels.S2C).size());
        LifeWireCodec.ConsentStatus pending = (LifeWireCodec.ConsentStatus)
                LifeWireCodec.decode(caster.sentOn(LifeChannels.S2C).get(0).bytes());
        assertEquals(1, pending.consentState());

        byte[] approve = LifeWireCodec.encode(new LifeWireCodec.ConsentResponse(
                1L, 1L, "cr-1", 0L, 0L, issued.consentId(), issued.consentGen(),
                issued.effectBindingEpoch(), 1));
        // Direct runtime: DB work + main delivery run inline.
        assertTrue(bridge.submitIncoming(beneficiary.player, approve));
        assertEquals(2, beneficiary.sentOn(LifeChannels.S2C).size());
        assertTrue(LifeWireCodec.decode(beneficiary.sentOn(LifeChannels.S2C).get(1).bytes())
                instanceof LifeWireCodec.ActionResult);
        assertEquals(2, caster.sentOn(LifeChannels.S2C).size());
        LifeWireCodec.ConsentStatus approved = (LifeWireCodec.ConsentStatus)
                LifeWireCodec.decode(caster.sentOn(LifeChannels.S2C).get(1).bytes());
        assertEquals(2, approved.consentState());
    }

    @Test
    void deliverOutboundDropsFramesAfterWorldChangeAndWhenOffline() {
        FakePlayers.FakePlayer caster = harness.add("Steve", PLAYER, WORLD);
        FakePlayers.FakePlayer beneficiary = harness.add("Alex", BENEFICIARY, WORLD);
        service.onPlayerSession(BENEFICIARY, WORLD);
        LifeCompanionUiService.ConsentIssueVerification issued =
                service.issueConsentForVerification(PLAYER, BENEFICIARY, 3, 1);
        byte[] approve = LifeWireCodec.encode(new LifeWireCodec.ConsentResponse(
                1L, 1L, "cr-1", 0L, 0L, issued.consentId(), issued.consentGen(),
                issued.effectBindingEpoch(), 1));
        List<OutboundFrame> responses = service.handleC2S(BENEFICIARY, WORLD, approve);
        assertEquals(2, responses.size());

        // Beneficiary changes world after the DB work: their frame (gen 1/1)
        // is stale and dropped; the caster frame (still gen 1/1) is delivered.
        service.onWorldChanged(BENEFICIARY, WORLD2);
        assertEquals(1, bridge.deliverOutbound(responses));
        assertTrue(beneficiary.pluginMessages.isEmpty());
        assertEquals(1, caster.pluginMessages.size());

        // Offline recipients are dropped even with matching generations.
        caster.online = false;
        List<OutboundFrame> hudFrames = List.of(new OutboundFrame(PLAYER,
                service.encodeHudSnapshot(PLAYER)));
        assertEquals(0, bridge.deliverOutbound(hudFrames));
        assertEquals(1, caster.pluginMessages.size());
    }

    // Slice 2B: pushStateToPlayer rebuilds STATE_PAGE(s) + HUD on the DB
    // thread and delivers them to the online session player on the
    // S2C/HUD channels with the session's current generations.
    @Test
    void pushStateToPlayerDeliversStatePagesAndHudToOnlineSession() {
        FakePlayers.FakePlayer fake = harness.add("Steve", PLAYER, WORLD);
        assertTrue(bridge.pushStateToPlayer(PLAYER));
        assertTrue(!fake.sentOn(LifeChannels.S2C).isEmpty(), fake.pluginMessages.toString());
        assertEquals(1, fake.sentOn(LifeChannels.HUD).size());
        assertTrue(fake.pluginMessages.stream().allMatch(m ->
                m.channel().equals(LifeChannels.S2C) || m.channel().equals(LifeChannels.HUD)));
        var session = service.findSession(PLAYER).orElseThrow();
        LifeWireCodec.WireMessage state = LifeWireCodec.decode(
                fake.sentOn(LifeChannels.S2C).get(0).bytes());
        assertTrue(state instanceof LifeWireCodec.StatePage);
        assertEquals(session.sessionGen(), state.sessionGen());
        assertEquals(session.worldTransitionGen(), state.worldTransitionGen());
        LifeWireCodec.WireMessage hud = LifeWireCodec.decode(
                fake.sentOn(LifeChannels.HUD).get(0).bytes());
        assertTrue(hud instanceof LifeWireCodec.HudSnapshot);
        assertEquals(session.sessionGen(), hud.sessionGen());
        assertEquals(session.worldTransitionGen(), hud.worldTransitionGen());
    }

    // Slice 2B: no session -> false and nothing sent; offline -> accepted
    // but dropped at delivery; a session world change while the fake player
    // still reports the old world -> dropped by the delivery world guard.
    @Test
    void pushStateToPlayerSkipsMissingSessionOfflineAndStaleWorld() {
        assertFalse(bridge.pushStateToPlayer(null));
        assertFalse(bridge.pushStateToPlayer(UUID.randomUUID()));
        FakePlayers.FakePlayer fake = harness.add("Steve", PLAYER, WORLD);
        fake.online = false;
        assertTrue(bridge.pushStateToPlayer(PLAYER));
        assertTrue(fake.pluginMessages.isEmpty());
        fake.online = true;
        service.onWorldChanged(PLAYER, WORLD2);
        assertTrue(bridge.pushStateToPlayer(PLAYER));
        assertTrue(fake.pluginMessages.isEmpty());
    }

    // ---- B-283 weekly-trial boss-item delivery through the bridge ----

    private static final class FakeStack extends ItemStack {
        private final Material type;
        private final ItemMeta meta;
        private int amount;

        FakeStack(Material type, ItemMeta meta, int amount) {
            this.type = type;
            this.meta = meta;
            this.amount = amount;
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
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public ItemStack clone() {
            return new FakeStack(type, meta, amount);
        }
    }

    private static ItemStack bossStack(Material type, Map<NamespacedKey, Object> pdcValues,
                                       int amount) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                LifeCompanionBridgeTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> {
                    if ("get".equals(method.getName()) && args != null && args.length == 2
                            && args[0] instanceof NamespacedKey key) {
                        return pdcValues.get(key);
                    }
                    Class<?> returnType = method.getReturnType();
                    if (!returnType.isPrimitive()) {
                        return null;
                    }
                    return returnType == boolean.class ? false : 0;
                });
        ItemMeta meta = (ItemMeta) Proxy.newProxyInstance(
                LifeCompanionBridgeTest.class.getClassLoader(), new Class<?>[] {ItemMeta.class},
                (proxy, method, args) -> {
                    if ("getPersistentDataContainer".equals(method.getName())) {
                        return pdc;
                    }
                    Class<?> returnType = method.getReturnType();
                    if (!returnType.isPrimitive()) {
                        return null;
                    }
                    return returnType == boolean.class ? false : 0;
                });
        return new FakeStack(type, meta, amount);
    }

    private static ItemStack potionStack(int amount) {
        Map<NamespacedKey, Object> pdc = new HashMap<>();
        pdc.put(LifeBossProcessedItems.BOSS_PREP_ITEM, (byte) 1);
        pdc.put(LifeBossProcessedItems.POTION_KIND, "boss_slayer_guard");
        return bossStack(Material.POTION, pdc, amount);
    }

    private long queryLong(String sql) throws Exception {
        return service.engine().read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    private byte[] deliveryFrame(String requestId, int jobId) {
        return LifeWireCodec.encode(new LifeWireCodec.WeeklyTrialAction(
                1L, 1L, requestId, service.latestStateVersion(PLAYER), 0L, jobId, 0));
    }

    private void mainMinerLv100() {
        assertTrue(service.adminSetMainJobs(PLAYER, List.of(LifeJobKey.MINER)));
        assertTrue(service.activityService().adminSetJobLevel(PLAYER, LifeJobKey.MINER, 100));
    }

    @Test
    void bridgeDeliveryConsumesOneValidItemOnSuccess() throws Exception {
        mainMinerLv100();
        FakePlayers.FakePlayer fake = harness.add("Steve", PLAYER, WORLD);
        fake.inventory[5] = potionStack(2);

        assertTrue(bridge.submitIncoming(fake.player, deliveryFrame("bridge-deliver-ok", 0)));
        assertEquals(1, fake.inventoryAmountOf("POTION"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_weekly_trials "
                + "WHERE player_uuid='" + PLAYER + "' AND choice='BOSS_ITEM' "
                + "AND delivered_kind=0 AND status='COMPLETED'"));
        assertFalse(fake.pluginMessages.isEmpty());
        byte[] actionBytes = fake.sentOn(LifeChannels.S2C).stream()
                .map(FakePlayers.SentPluginMessage::bytes)
                .filter(bytes -> LifeWireCodec.decode(bytes)
                        instanceof LifeWireCodec.ActionResult)
                .findFirst().orElseThrow();
        assertEquals("OK", ((LifeWireCodec.ActionResult) LifeWireCodec.decode(actionBytes))
                .reasonCode());
    }

    @Test
    void bridgeDeliveryReturnsItemWhenServiceRejects() throws Exception {
        mainMinerLv100();
        FakePlayers.FakePlayer fake = harness.add("Steve", PLAYER, WORLD);
        fake.inventory[0] = potionStack(2);

        // HARVESTER_CHEF is not a main job: the removed item must come back.
        assertTrue(bridge.submitIncoming(fake.player, deliveryFrame("bridge-deliver-rej", 1)));
        assertEquals(2, fake.inventoryAmountOf("POTION"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_weekly_trials "
                + "WHERE player_uuid='" + PLAYER + "'"));
    }

    @Test
    void removedItemReturnDecisionCoversAcceptedRejectedUnknown() {
        // Freshly accepted: never return. Known rejection: return.
        // Commit outcome unknown: hold as consumed (never return).
        assertFalse(LifeCompanionBridge.shouldReturnRemovedItem(true, false));
        assertFalse(LifeCompanionBridge.shouldReturnRemovedItem(true, true));
        assertTrue(LifeCompanionBridge.shouldReturnRemovedItem(false, false));
        assertFalse(LifeCompanionBridge.shouldReturnRemovedItem(false, true));
    }

    @Test
    void bridgeSaturatedQueueReturnsItemImmediately() throws Exception {
        mainMinerLv100();
        LifePluginRuntime rejecting = new LifePluginRuntime() {
            @Override
            public boolean submitDbTask(Runnable task) {
                return false;
            }

            @Override
            public void runOnMain(Runnable task) {
                task.run();
            }

            @Override
            public void shutdown() {
            }
        };
        LifeCompanionBridge saturated = new LifeCompanionBridge(null, service, rejecting,
                id -> {
                    FakePlayers.FakePlayer fake = harness.byId.get(id);
                    return fake == null ? null : fake.player;
                });
        FakePlayers.FakePlayer fake = harness.add("Steve", PLAYER, WORLD);
        fake.inventory[3] = potionStack(1);

        assertFalse(saturated.submitIncoming(fake.player, deliveryFrame("bridge-deliver-sat", 0)));
        assertEquals(1, fake.inventoryAmountOf("POTION"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_weekly_trials "
                + "WHERE player_uuid='" + PLAYER + "'"));
    }
}
