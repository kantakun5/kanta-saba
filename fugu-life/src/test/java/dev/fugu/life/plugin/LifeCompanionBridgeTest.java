package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.companion.LifeCompanionUiService.OutboundFrame;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;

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
}
