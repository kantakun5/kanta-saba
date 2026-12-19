package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.life.LifeJob;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.FuguCompanionClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

/**
 * Source-level contracts for the Lane 2 wiring: life-skill key transfer to
 * {@code /life1}/{@code /life2} (never {@code /js1}/{@code /js2}, never from
 * {@code R}/{@code H}), {@code LIFE_HUD} 11-part layout editor support, the
 * legacy-chip gate, and the B-237 back-to-menu pattern. Screen/network classes
 * are verified as text so no Minecraft bootstrap runs in the test JVM.
 */
class LifeFabricContractSourceTest {

    private static String readClientSource(String relative) {
        Path moduleRelative = Path.of("src/client/java/" + relative);
        Path path = Files.exists(moduleRelative) ? moduleRelative : Path.of("fugu-companion-fabric/src/client/java/" + relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    @Test
    void lifeSkillKeysSendLife1Life2AndNeverJsOrRhPaths() {
        String client =
                readClientSource(
                        "dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        assertTrue(client.contains("runCommand(client, \"life1\")"), "slot1 must send /life1");
        assertTrue(client.contains("runCommand(client, \"life2\")"), "slot2 must send /life2");
        assertFalse(client.contains("\"js1\""), "old /js1 transfer must be gone");
        assertFalse(client.contains("\"js2\""), "old /js2 transfer must be gone");
        assertFalse(client.contains("/js1"), "no /js1 mention may remain");
        assertFalse(client.contains("/js2"), "no /js2 mention may remain");
        assertTrue(
                client.contains("if (!CombatHudState.get().isCombatMode())"),
                "life skill keys must stay life-mode-only");

        String combatKeys =
                readClientSource("dev/fugu/companion/fabric/client/CombatKeyBindings.java");
        assertEquals(
                1,
                countOccurrences(combatKeys, "GLFW_KEY_R"),
                "GLFW_KEY_R must remain combatSkill3Key only");
        assertTrue(
                Pattern.compile("registerKey\\(\\s*\"key\\.fugu-companion\\.combat_skill3\"\\s*,\\s*GLFW\\.GLFW_KEY_R")
                        .matcher(combatKeys)
                        .find(),
                "R must stay owned by combat_skill3");

        String hub = readClientSource("dev/fugu/companion/fabric/client/hub/HubClientMod.java");
        assertTrue(
                Pattern.compile("DEFAULT_HUB_MENU_KEY\\s*=\\s*GLFW\\.GLFW_KEY_H").matcher(hub).find(),
                "H must stay owned by the hub menu");
        assertEquals(GLFW.GLFW_KEY_H, HubModDefaultHubKey());
    }

    private static int HubModDefaultHubKey() {
        return dev.fugu.companion.fabric.client.hub.HubClientMod.DEFAULT_HUB_MENU_KEY;
    }

    @Test
    void jobSkillKeyLabelFallsBackToBoundDefaultsBeforeRegistration() {
        assertEquals(";", FuguCompanionClient.jobSkillKeyLabel(1));
        assertEquals("'", FuguCompanionClient.jobSkillKeyLabel(2));
        assertEquals("?", FuguCompanionClient.jobSkillKeyLabel(3));
        assertEquals(GLFW.GLFW_KEY_SEMICOLON, FuguCompanionClient.DEFAULT_JOB_SKILL_1_KEY);
        assertEquals(GLFW.GLFW_KEY_APOSTROPHE, FuguCompanionClient.DEFAULT_JOB_SKILL_2_KEY);
    }

    @Test
    void hudLayoutScreenSupportsAllElevenPartsIncludingLifeHud() {
        assertEquals(11, HudPart.values().length);
        assertEquals("lifeHud", HudPart.LIFE_HUD.key());
        assertEquals("生活HUD", HudPart.LIFE_HUD.displayName());
        assertEquals(0.85f, HudPart.LIFE_HUD.defaultConfig().scale(), 0.0001f);
        assertEquals(0.92f, HudPart.LIFE_HUD.defaultConfig().opacity(), 0.0001f);
        assertEquals(0.01f, HudPart.LIFE_HUD.defaultConfig().xRatio(), 0.0001f);
        assertEquals(0.99f, HudPart.LIFE_HUD.defaultConfig().yRatio(), 0.0001f);

        Set<HudPart> drawSet = EnumSet.noneOf(HudPart.class);
        for (HudPart part : CombatHudLayoutScreen.DRAW_ORDER) {
            assertTrue(drawSet.add(part), "duplicate DRAW_ORDER part: " + part);
            assertFalse(CombatHudLayoutScreen.compactPartName(part).isBlank(), "blank compact name: " + part);
        }
        assertEquals(EnumSet.allOf(HudPart.class), drawSet);
        assertTrue(drawSet.contains(HudPart.LIFE_HUD));
        assertTrue(drawSet.contains(HudPart.TARGET_BAR));

        Set<HudPart> hitSet = new HashSet<>();
        for (HudPart part : CombatHudLayoutScreen.HIT_ORDER) {
            assertTrue(hitSet.add(part), "duplicate HIT_ORDER part: " + part);
        }
        assertEquals(EnumSet.allOf(HudPart.class), hitSet);
        assertEquals("生活HUD", CombatHudLayoutScreen.compactPartName(HudPart.LIFE_HUD));

        String screen = readClientSource("dev/fugu/companion/fabric/client/CombatHudLayoutScreen.java");
        assertTrue(screen.contains("HudPart.LIFE_HUD"), "layout screen must handle LIFE_HUD");
        assertTrue(
                screen.contains("LifeHudOverlay.renderPreviewAt"),
                "layout screen must preview the life HUD");
    }

    @Test
    void combatHudOverlayGatesLegacyChipOnLifeHudOpen() {
        String overlay = readClientSource("dev/fugu/companion/fabric/client/CombatHudOverlay.java");
        int gate = overlay.indexOf("LifeClientState.get().isHudOpen()");
        int chipCall = overlay.indexOf("renderLifeChip(graphics");
        assertTrue(gate >= 0, "legacy chip must be gated on LifeClientState.isHudOpen()");
        assertTrue(chipCall > gate, "the isHudOpen gate must precede the legacy chip call");
        assertTrue(overlay.contains("renderLifeChip"), "legacy chip rendering must be retained");
    }

    @Test
    void fuguLifeScreenBackUsesBeforeSendContractWithoutPriorOnClose() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");
        assertTrue(screen.contains("HubClientMod.requestOpenMenuEntry("), "back must use requestOpenMenuEntry");
        assertTrue(screen.contains("\"life\""), "back must target the life menu entry");
        int start = screen.indexOf("private void onBackToMenu()");
        assertTrue(start >= 0, "onBackToMenu missing");
        int end = screen.indexOf("allowDebouncedAction", start);
        assertTrue(end > start, "onBackToMenu body not delimited");
        String body = screen.substring(start, end);
        assertFalse(body.contains(".onClose("), "onBackToMenu must not call onClose() before the request");
        assertTrue(
                body.contains("LifeClientNetworking.noteManualClose()"),
                "close bookkeeping must live inside beforeSend");
    }

    @Test
    void networkingRegistersFourChannelsAndVfxUsesStandardRenderTypes() {
        String networking =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeClientNetworking.java");
        for (String channel : new String[] {"life_s2c", "life_hud_s2c", "life_vfx_s2c", "life_c2s"}) {
            assertTrue(networking.contains("\"" + channel + "\""), "missing channel " + channel);
        }
        assertEquals(3, countOccurrences(networking, "registerGlobalReceiver"));
        assertTrue(networking.contains("PayloadTypeRegistry.clientboundPlay()"));
        assertTrue(networking.contains("PayloadTypeRegistry.serverboundPlay()"));

        String vfx =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeVfxWorldRenderer.java");
        assertTrue(vfx.contains("LevelRenderEvents.COLLECT_SUBMITS"), "VFX must use COLLECT_SUBMITS");
        assertTrue(vfx.contains("RenderTypes.eyes"), "VFX must use a standard RenderTypes layer");
        assertFalse(vfx.contains("CoreShader"), "custom core shaders are forbidden");
    }

    @Test
    void companionClientRegistersLifeNetworkingHudAndRenderer() {
        String client =
                readClientSource(
                        "dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        assertTrue(client.contains("LifeClientNetworking.register()"));
        assertTrue(client.contains("LifeHudOverlay.register()"));
        assertTrue(client.contains("LifeVfxWorldRenderer.register()"));
        assertTrue(client.contains("LifeClientState.get().reset()"), "disconnect must reset life state");
        assertTrue(client.contains("LifeClientState.get().tick()"), "client tick must drive life TTLs");
        assertTrue(client.contains("FuguLifeScreen"), "disconnect/level-change must close the life screen");

        String gradle =
                readGradle();
        assertEquals(1, countOccurrences(gradle, "implementation(project(\":fugu-life-core\"))"));
        assertEquals(1, countOccurrences(gradle, "include(project(\":fugu-life-core\"))"));
    }

    @Test
    void directCommandSendsThenClosesAndRosterBadgeOutranksRow() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");

        int directStart = screen.indexOf("private void sendDirectCommand");
        assertTrue(directStart >= 0, "sendDirectCommand missing");
        int directEnd = screen.indexOf("traderAccentForJob", directStart);
        assertTrue(directEnd > directStart, "sendDirectCommand body not delimited");
        String directBody = screen.substring(directStart, directEnd);
        int sendIdx = directBody.indexOf("sendCommand(commandWithoutSlash)");
        int closeIdx = directBody.indexOf("onClose()");
        assertTrue(sendIdx >= 0, "direct command must be sent");
        assertTrue(closeIdx > sendIdx, "screen must close after sending so the destination opens");

        int closeStart = screen.indexOf("public void onClose()");
        assertTrue(closeStart >= 0, "onClose missing");
        int closeEnd = screen.indexOf("public void removed()", closeStart);
        String closeBody = screen.substring(closeStart, closeEnd);
        assertTrue(
                closeBody.contains("LifeClientState.get().noteScreenClosed()"),
                "onClose must notify client state");
        assertTrue(
                closeBody.contains("LifeClientNetworking.noteManualClose()"),
                "onClose must record the manual close");

        int rosterStart = screen.indexOf("renderRosterTab");
        int rowIdx = screen.indexOf("selectedJobId = jobId", rosterStart);
        int badgeIdx = screen.indexOf("onToggleMain(jobId, captured)", rosterStart);
        assertTrue(rowIdx >= 0 && badgeIdx > rowIdx, "row must register before the badge");
        assertTrue(
                screen.contains("LifeScreenHitTest.PRIORITY_INTERACTIVE"),
                "badge/direct buttons must use interactive priority over the row");
        assertTrue(screen.contains(".directCommands()"), "all direct commands must be rendered");
        assertEquals(List.of("forge", "craftlevel"), LifeJob.BLACKSMITH.directCommands());
    }

    @Test
    void milestoneScrollNetworkingReopenAndHudFloatWiringArePresent() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");
        assertTrue(screen.contains("mouseScrolled"), "milestone wheel scrolling missing");
        assertTrue(screen.contains("LifeMilestoneScrollMath"), "milestone scroll math missing");
        assertTrue(
                screen.contains("LifeMilestoneScrollMath.positionLabel"),
                "milestone position label missing");
        assertTrue(screen.contains("milestoneScrollOffset"), "scroll offset state missing");
        assertTrue(screen.contains("TRANSITION_TIMEOUT_MS"), "transition timeout missing");
        assertTrue(screen.contains("clearStaleTransition"), "stale transition restore missing");

        String networking =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeClientNetworking.java");
        assertTrue(
                networking.contains("consumeScreenOpenRequest"),
                "networking must gate opening on the explicit open request");
        assertTrue(networking.contains("onScreenOpenRequested"));
        assertTrue(
                networking.contains("noteScreenClosed"),
                "noteManualClose must delegate to client-state screen-closed");
        assertFalse(
                networking.contains("MANUAL_CLOSE_SUPPRESS"),
                "time-based suppression must not block valid resends");

        String overlay =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeHudOverlay.java");
        assertTrue(
                overlay.contains("LifeHudFloatLayoutMath.floatAreaForLocalBox"),
                "HUD floats must use local-coordinate float area");
        assertTrue(
                overlay.contains("LifeHudFloatLayoutMath.placements"),
                "HUD floats must use the pure placement helper");
        assertFalse(overlay.contains("shown < 2"), "float cap must come from the helper");
        assertFalse(
                overlay.contains("Rect area = parts.floatArea()"),
                "screen-coordinate float area must not be used in local pose space");
    }

    @Test
    void consentBarButtonsRequireBeneficiaryAndFailSafeWithoutLocalPlayer() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");
        assertTrue(
                screen.contains("LifeConsentBarLogic.chooseForDisplay"),
                "consent bar choice must go through the beneficiary-aware pure logic");
        assertTrue(
                screen.contains("LifeConsentBarLogic.canAct"),
                "consent buttons must be gated on canAct (beneficiary only)");
        assertFalse(
                screen.contains("localId == null ||"),
                "an unknown local player must never be treated as the beneficiary");
        assertTrue(
                screen.contains("localPlayerUuid()"),
                "local UUID must come from the local player via a single helper");

        int start = screen.indexOf("private void renderConsentBar(");
        assertTrue(start >= 0, "renderConsentBar missing");
        int end = screen.indexOf("private void drawChip(", start);
        assertTrue(end > start, "renderConsentBar body not delimited");
        String body = screen.substring(start, end);
        int canActIdx = body.indexOf("LifeConsentBarLogic.canAct");
        int approveIdx = body.indexOf("\"承認\"");
        int revokeIdx = body.indexOf("\"撤回\"");
        assertTrue(canActIdx >= 0 && approveIdx > canActIdx, "canAct gate must precede approve/deny chips");
        assertTrue(revokeIdx > canActIdx, "canAct gate must precede the revoke chip");
        assertTrue(
                body.contains("if (!canAct)"),
                "non-beneficiary entries must return before any button is drawn");
    }

    @Test
    void hudCooldownShowsExactJobSlotOnlyWithoutSameSlotFallback() {
        String overlay =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeHudOverlay.java");
        assertTrue(
                overlay.contains("LifeHudCooldownMath.findExactForMain"),
                "HUD cooldown lookup must use the exact job+slot helper");
        assertFalse(
                overlay.contains("cd.slot() == slot"),
                "the same-slot different-job cooldown fallback must be gone");
        assertFalse(
                overlay.contains("findCooldown("),
                "the fallback findCooldown implementation must be gone");
    }

    @Test
    void networkingReopenPreservesHubParentInsteadOfAlwaysNull() {
        String networking =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeClientNetworking.java");
        assertFalse(
                networking.contains("new FuguLifeScreen(null)"),
                "reopen must not discard the parent screen");
        assertTrue(
                networking.contains("resolveParentForNewLifeScreen"),
                "networking must resolve the parent before opening the life screen");
        assertTrue(
                networking.contains("new HubMenuScreen()"),
                "a no-screen reopen after a hub-owned open must supply a fresh hub parent");
        assertTrue(
                networking.contains("wasScreenOpenedFromHub"),
                "the retained from-hub fact must be consulted on reopen");
        assertTrue(
                networking.contains("new FuguLifeScreen(parent)"),
                "the resolved parent must be passed to the life screen");
    }

    @Test
    void waveCLifeScreenMasteryWeeklyCodexAndBotWiring() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");
        assertTrue(screen.contains("masteryProgressBar"), "mastery bar must use the layout API");
        assertTrue(screen.contains("weeklyHeadingRect"), "weekly heading must use the heading strip API");
        assertTrue(screen.contains("月02:00更新"), "weekly heading must show the Monday 02:00 update note");
        assertTrue(screen.contains("weeklyRowLayouts"), "weekly rows must use the layout API");
        assertTrue(screen.contains("cell.height() < 9"), "tiny codex cells must skip their symbol");
        assertTrue(screen.contains("weeklyRowText"), "weekly rows must use the two-line label helper");
        assertTrue(
                screen.contains("drawStoneCard(g, rowRect.x(), rowRect.y(), rowRect.width(), rowRect.height(), false, wView == null"),
                "weekly rows must sit on a stone-card backing for AA contrast");
        assertTrue(
                screen.contains("Math.min(row.bottom() - 9, row.y() + Math.max(11, row.height() - 10))"),
                "milestone line 2 must clear the card bottom border");
        assertTrue(screen.contains("rowRect.y() + 2"), "weekly line 1 must clear the card top border");
        assertTrue(screen.contains("rowRect.y() + 11"), "weekly line 2 must sit in the lower half of the row");
        assertTrue(screen.contains("codexCells"), "codex grid must use the layout API");
        assertTrue(screen.contains("FovClientSettings.reduceMotion"), "M10 must honour reduceMotion");
        assertTrue(screen.contains("称号『究極』"), "M10 ultimate title must be shown");
        assertTrue(screen.contains("達人マスタリー"), "mastery well heading missing");
        assertTrue(screen.contains("週次 巨匠の試練"), "weekly heading missing");
        assertTrue(screen.contains("達人図鑑"), "codex heading missing");
        assertTrue(screen.contains("sendWeeklyTrialAction"), "weekly buttons must send WeeklyTrialAction");
        assertTrue(screen.contains("slotShortLabel"), "codex column labels must use CodexJobView labels");
        assertTrue(screen.contains("titleUnlocked"), "codex decorations must be derived from slot masks");

        String networking =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeClientNetworking.java");
        assertTrue(networking.contains("sendWeeklyTrialAction"));
        assertTrue(networking.contains("buildWeeklyTrialAction"));

        String state =
                readClientSource(
                        "dev/fugu/companion/fabric/client/life/LifeClientState.java");
        assertTrue(state.contains("buildWeeklyTrialAction"));
        assertTrue(state.contains("case 7"), "section 7 mastery conversion missing");
        assertTrue(state.contains("case 8"), "section 8 weekly conversion missing");
        assertTrue(state.contains("case 9"), "section 9 codex conversion missing");
        assertTrue(state.contains("WeeklyTrialView.EMPTY"), "missing sections must fall back to EMPTY");

        String botMod = readClientBotSource("dev/fugu/companion/bot/FuguClientBotMod.java");
        assertTrue(botMod.contains("\"life-mastery\""), "life-mastery bot scenario must be registered");
        assertTrue(botMod.contains("LifeMasteryBotScenario"), "bot dispatch must use LifeMasteryBotScenario");
        String bot = readClientBotSource("dev/fugu/companion/bot/LifeMasteryBotScenario.java");
        assertTrue(bot.contains("resetmastery"), "bot must reset mastery state at the end");
        assertTrue(bot.contains("\"clear \" + user"), "bot must clear inventory before giveprep");
        assertTrue(bot.contains("PREP_VERIFY_WAIT"), "bot must verify seeded state after /life opens");
        assertTrue(bot.contains("PREP_RECOVERY_SEND"), "bot must resend seeding commands once on timeout");
        assertTrue(bot.contains("isPrepStateReady"), "bot prep verification must check the screen model");
        assertTrue(bot.contains("02-codex-before.png"), "bot must capture the codex-before shot");
        assertTrue(bot.contains("08-codex-after.png"), "bot must capture the codex-after shot");
        assertTrue(
                bot.contains("09-skills-m10-reduced-motion.png"),
                "bot must capture the reduceMotion M10 shot");
        assertTrue(bot.contains("EXPECTED_SHOTS = 9"), "bot must expect 9 screenshots including 09");
        assertTrue(bot.contains("toggleReduceMotion"), "bot must toggle reduceMotion for the 09 shot");
        assertTrue(
                bot.contains("restoreReduceMotionIfToggled"),
                "bot must restore the original reduceMotion value");
        assertTrue(
                bot.contains("reduceMotionOriginal"), "bot must save the original reduceMotion value");
        assertTrue(bot.contains("reduceMotionShot"), "bot report must record the reduceMotion shot");
        assertTrue(bot.contains("\\\"pass\\\""), "bot report must keep the pass field");
    }

    private static String readClientBotSource(String relative) {
        Path moduleRelative = Path.of("src/clientBot/java/" + relative);
        Path path = Files.exists(moduleRelative)
                ? moduleRelative
                : Path.of("fugu-companion-fabric/src/clientBot/java/" + relative);
        assertTrue(Files.exists(path), "clientBot source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    private static String readGradle() {
        Path moduleRelative = Path.of("build.gradle.kts");
        Path path = Files.exists(moduleRelative) ? moduleRelative : Path.of("fugu-companion-fabric/build.gradle.kts");
        assertTrue(Files.exists(path), "build.gradle.kts missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
