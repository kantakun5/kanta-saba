package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;

/** Wave 3 Lane 4b: /life, /life1, /life2 and /life vfx behaviour, Bukkit-free via fake players. */
class LifeCommandExecutorTest {

    @TempDir
    Path tempDir;

    private static final UUID CASTER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeCompanionUiService newService(String file, boolean fixture) throws Exception {
        return new LifeCompanionUiService(tempDir.resolve(file), new LifeClock(T0), fixture);
    }

    private static LifeCommandExecutor executorFor(LifeCompanionUiService service,
                                                    FakePlayers.Harness harness) {
        return executorFor(service, harness, new DirectLifePluginRuntime());
    }

    private static LifeCommandExecutor executorFor(LifeCompanionUiService service,
                                                    FakePlayers.Harness harness,
                                                    LifePluginRuntime runtime) {
        LifeCompanionBridge bridge = new LifeCompanionBridge(null, service, runtime,
                id -> {
                    FakePlayers.FakePlayer fake = harness.byId.get(id);
                    return fake == null ? null : fake.player;
                });
        return new LifeCommandExecutor(null, service, bridge, runtime);
    }

    @Test
    void pureCommandParsingCoversLifeVfxSkillAndSlots() {
        assertEquals(LifeCommandLogic.LifeAction.OPEN_UI,
                LifeCommandLogic.parseLifeArgs(new String[0], false));
        assertEquals(LifeCommandLogic.LifeAction.VFX_UNAVAILABLE,
                LifeCommandLogic.parseLifeArgs(new String[] {"vfx"}, false));
        assertEquals(LifeCommandLogic.LifeAction.VFX_VERIFICATION,
                LifeCommandLogic.parseLifeArgs(new String[] {"VFX"}, true));
        assertEquals(1, LifeCommandLogic.slotForCommandName("life1"));
        assertEquals(2, LifeCommandLogic.slotForCommandName("LIFE2"));
        assertEquals(-1, LifeCommandLogic.slotForCommandName("life"));
        assertFalse(LifeCommandLogic.parseSkillCommand(1, new String[] {"Alex"}, false)
                .consentVerification());
        LifeCommandLogic.SkillCommand consent =
                LifeCommandLogic.parseSkillCommand(2, new String[] {"Alex"}, true);
        assertTrue(consent.consentVerification());
        assertEquals("Alex", consent.targetPlayerName());
        assertFalse(LifeCommandLogic.parseSkillCommand(1, new String[0], true).consentVerification());
        assertThrows(IllegalArgumentException.class,
                () -> LifeCommandLogic.parseSkillCommand(3, new String[0], true));
        assertEquals(5, LifeCommandLogic.verificationSonarPoints(10, 64, -5).size());
        assertEquals(new LifeWireCodec.SonarPoint(10, 64, -5, 1),
                LifeCommandLogic.verificationSonarPoints(10, 64, -5).get(0));
        assertEquals(3, LifeCommandLogic.verificationWandCells(10, 64, -5).size());
        assertTrue(LifeCommandLogic.skillPreparingMessage(1).contains("準備中"));
    }

    @Test
    void lifeSendsStatePagesAndHudWhenCatalogAvailable() throws Exception {
        try (LifeCompanionUiService service = newService("fixture.db", true)) {
            FakePlayers.Harness harness = new FakePlayers.Harness();
            FakePlayers.FakePlayer fake = harness.add("Steve", CASTER, WORLD);
            LifeCommandExecutor executor = executorFor(service, harness);
            assertTrue(executor.onPlayerCommand(fake.player, "life", new String[0]));
            assertEquals(1, fake.sentOn(LifeChannels.S2C).size());
            assertEquals(1, fake.sentOn(LifeChannels.HUD).size());
            assertTrue(LifeWireCodec.decode(fake.sentOn(LifeChannels.S2C).get(0).bytes())
                    instanceof LifeWireCodec.StatePage);
            assertTrue(LifeWireCodec.decode(fake.sentOn(LifeChannels.HUD).get(0).bytes())
                    instanceof LifeWireCodec.HudSnapshot);
            assertTrue(fake.chat.isEmpty(), fake.chat.toString());
        }
    }

    @Test
    void lifeOpensUiWithProductionCatalogWhenFixtureOff() throws Exception {
        // B-245b Slice 1: production catalog v1 seeds on first /life even with
        // verification-fixture=false, so frames are delivered instead of the
        // former catalog-unavailable chat notice.
        try (LifeCompanionUiService service = newService("nofixture.db", false)) {
            FakePlayers.Harness harness = new FakePlayers.Harness();
            FakePlayers.FakePlayer fake = harness.add("Steve", CASTER, WORLD);
            LifeCommandExecutor executor = executorFor(service, harness);
            assertTrue(executor.onPlayerCommand(fake.player, "life", new String[0]));
            assertEquals(1, fake.sentOn(LifeChannels.S2C).size());
            assertEquals(1, fake.sentOn(LifeChannels.HUD).size());
            assertTrue(LifeWireCodec.decode(fake.sentOn(LifeChannels.S2C).get(0).bytes())
                    instanceof LifeWireCodec.StatePage);
            assertTrue(LifeWireCodec.decode(fake.sentOn(LifeChannels.HUD).get(0).bytes())
                    instanceof LifeWireCodec.HudSnapshot);
            assertTrue(fake.chat.isEmpty(), fake.chat.toString());
        }
    }

    @Test
    void skillSlotsChatPreparingAndSendFeatureDisabledResult() throws Exception {
        try (LifeCompanionUiService service = newService("skill.db", false)) {
            FakePlayers.Harness harness = new FakePlayers.Harness();
            FakePlayers.FakePlayer fake = harness.add("Steve", CASTER, WORLD);
            LifeCommandExecutor executor = executorFor(service, harness);
            assertTrue(executor.onPlayerCommand(fake.player, "life1", new String[0]));
            // Even with a target-looking argument, fixture OFF never issues consent.
            assertTrue(executor.onPlayerCommand(fake.player, "life2", new String[] {"Alex"}));
            assertEquals(2, fake.chat.size());
            assertTrue(fake.chat.get(0).contains("生活技スロット1は準備中"));
            assertTrue(fake.chat.get(1).contains("生活技スロット2は準備中"));
            assertEquals(2, fake.sentOn(LifeChannels.S2C).size());
            for (FakePlayers.SentPluginMessage sent : fake.sentOn(LifeChannels.S2C)) {
                LifeWireCodec.ActionResult result =
                        (LifeWireCodec.ActionResult) LifeWireCodec.decode(sent.bytes());
                assertEquals(LifeCompanionUiService.OUTCOME_REJECTED, result.outcome());
                assertEquals("FEATURE_DISABLED", result.reasonCode());
                assertEquals(1L, result.sessionGen());
                assertEquals(1L, result.worldTransitionGen());
                assertEquals(0L, result.latestVersion());
            }
        }
    }

    @Test
    void skillTargetIssuesConsentPromptOnlyInFixtureMode() throws Exception {
        try (LifeCompanionUiService service = newService("consent.db", true)) {
            FakePlayers.Harness harness = new FakePlayers.Harness();
            FakePlayers.FakePlayer caster = harness.add("Steve", CASTER, WORLD);
            FakePlayers.FakePlayer target = harness.add("Alex", TARGET, WORLD);
            LifeCommandExecutor executor = executorFor(service, harness);
            assertTrue(executor.onPlayerCommand(caster.player, "life1", new String[] {"Alex"}));
            assertEquals(1, target.sentOn(LifeChannels.S2C).size());
            LifeWireCodec.ConsentPrompt prompt = (LifeWireCodec.ConsentPrompt)
                    LifeWireCodec.decode(target.sentOn(LifeChannels.S2C).get(0).bytes());
            assertEquals(CASTER, prompt.casterUuid());
            assertEquals(TARGET, prompt.beneficiaryUuid());
            assertEquals(0, prompt.jobId());
            assertEquals(1, prompt.slot());
            assertTrue(caster.chat.stream().anyMatch(m -> m.contains("同意検証プロンプト")
                    && m.contains("実効果 OFF")), caster.chat.toString());
            // Caster receives the drained PENDING CONSENT_STATUS (recipient
            // addressing); the prompt itself goes only to the target.
            assertEquals(1, caster.sentOn(LifeChannels.S2C).size());
            LifeWireCodec.ConsentStatus pending = (LifeWireCodec.ConsentStatus)
                    LifeWireCodec.decode(caster.sentOn(LifeChannels.S2C).get(0).bytes());
            assertEquals(1, pending.consentState());
            assertEquals(prompt.consentId(), pending.consentId());
        }
    }

    @Test
    void saturatedDbQueueNotifiesBusyWithoutFrames() throws Exception {
        try (LifeCompanionUiService service = newService("busy.db", true)) {
            FakePlayers.Harness harness = new FakePlayers.Harness();
            FakePlayers.FakePlayer fake = harness.add("Steve", CASTER, WORLD);
            DirectLifePluginRuntime runtime = new DirectLifePluginRuntime();
            LifeCommandExecutor executor = executorFor(service, harness, runtime);
            runtime.shutdown();
            assertTrue(executor.onPlayerCommand(fake.player, "life", new String[0]));
            assertEquals(List.of(LifeCommandLogic.BUSY_MESSAGE), fake.chat);
            assertTrue(fake.pluginMessages.isEmpty());
        }
    }

    @Test
    void lifeVfxSendsSonarAndWandOnlyInFixtureMode() throws Exception {
        try (LifeCompanionUiService off = newService("vfx-off.db", false)) {
            FakePlayers.Harness harness = new FakePlayers.Harness();
            FakePlayers.FakePlayer fake = harness.add("Steve", CASTER, WORLD);
            LifeCommandExecutor executor = executorFor(off, harness);
            assertTrue(executor.onPlayerCommand(fake.player, "life", new String[] {"vfx"}));
            assertTrue(fake.pluginMessages.isEmpty());
            assertEquals(List.of(LifeCommandLogic.VFX_UNAVAILABLE_MESSAGE), fake.chat);
        }
        try (LifeCompanionUiService on = newService("vfx-on.db", true)) {
            FakePlayers.Harness harness = new FakePlayers.Harness();
            FakePlayers.FakePlayer fake = harness.add("Steve", CASTER, WORLD);
            LifeCommandExecutor executor = executorFor(on, harness);
            assertTrue(executor.onPlayerCommand(fake.player, "life", new String[] {"vfx"}));
            List<FakePlayers.SentPluginMessage> vfx = fake.sentOn(LifeChannels.VFX);
            assertEquals(2, vfx.size());
            LifeWireCodec.SonarPoints sonar =
                    (LifeWireCodec.SonarPoints) LifeWireCodec.decode(vfx.get(0).bytes());
            assertEquals(15_000, sonar.ttlMs());
            assertEquals(5, sonar.points().size());
            assertEquals(new LifeWireCodec.SonarPoint(10, 64, -5, 1), sonar.points().get(0));
            LifeWireCodec.WandGhost wand =
                    (LifeWireCodec.WandGhost) LifeWireCodec.decode(vfx.get(1).bytes());
            assertEquals(5_000, wand.ttlMs());
            assertEquals(3, wand.cells().size());
            assertTrue(fake.chat.stream().anyMatch(m -> m.contains("FLV1")), fake.chat.toString());
        }
    }
}
