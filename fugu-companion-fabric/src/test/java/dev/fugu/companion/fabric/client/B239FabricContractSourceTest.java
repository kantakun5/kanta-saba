package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Source-level contracts for B-239 Lane C2 (fabric): networking registration, the
 * HubMenuScreen display-success ack hook, welcome/mini-HUD/toast/quick-action screen
 * wiring, the new mixin registration, and untouched forbidden surfaces. Screen/network
 * classes are verified as text so no Minecraft bootstrap runs in the test JVM.
 */
class B239FabricContractSourceTest {

    private static final List<String> NEW_SOURCES =
            List.of(
                    "dev/fugu/companion/fabric/client/onboarding/OnboardingNetworking.java",
                    "dev/fugu/companion/fabric/client/onboarding/OnboardingClientController.java",
                    "dev/fugu/companion/fabric/client/onboarding/OnboardingSnapshotBridge.java",
                    "dev/fugu/companion/fabric/client/onboarding/OnboardingLayoutBridge.java",
                    "dev/fugu/companion/fabric/client/onboarding/OnboardingRenderGuards.java",
                    "dev/fugu/companion/fabric/client/onboarding/OnboardingStackLayoutResolver.java",
                    "dev/fugu/companion/fabric/client/onboarding/WelcomeGuideScreen.java",
                    "dev/fugu/companion/fabric/client/onboarding/OnboardingMiniHudOverlay.java",
                    "dev/fugu/companion/fabric/client/onboarding/FirstActionToastOverlay.java",
                    "dev/fugu/companion/fabric/client/quickaction/QuickActionNetworking.java",
                    "dev/fugu/companion/fabric/client/quickaction/PlayerQuickActionScreen.java",
                    "dev/fugu/companion/fabric/client/quickaction/QuickActionGuard.java",
                    "dev/fugu/companion/fabric/client/quickaction/QuickActionFeedback.java",
                    "dev/fugu/companion/fabric/client/quickaction/QuickActionLayoutMath.java",
                    "dev/fugu/companion/fabric/client/mixin/QuickActionInputMixin.java");

    private static String readClientSource(String relative) {
        Path moduleRelative = Path.of("src/client/java/" + relative);
        Path path = Files.exists(moduleRelative)
                ? moduleRelative
                : Path.of("fugu-companion-fabric/src/client/java/" + relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        try {
            // Normalize checkout line endings so source-contract checks are OS-independent.
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    private static String readResource(String relative) {
        Path moduleRelative = Path.of("src/client/resources/" + relative);
        Path path = Files.exists(moduleRelative)
                ? moduleRelative
                : Path.of("fugu-companion-fabric/src/client/resources/" + relative);
        assertTrue(Files.exists(path), "resource missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    @Test
    void hudPartContractStaysAtEleven() {
        assertEquals(11, HudPart.values().length, "B-239 must not add a HudPart");
    }

    @Test
    void mixinIsRegisteredAndCancelsOnlyThroughGuard() {
        String mixins = readResource("fugu-companion.client.mixins.json");
        assertTrue(mixins.contains("\"QuickActionInputMixin\""), "quick-action mixin must be registered");
        String mixin =
                readClientSource("dev/fugu/companion/fabric/client/mixin/QuickActionInputMixin.java");
        assertTrue(mixin.contains("method = \"startUseItem()V\""));
        assertTrue(mixin.contains("cancellable = true"));
        assertTrue(mixin.contains("QuickActionGuard.decide(inputs).allowed()"));
        assertTrue(mixin.contains("ci.cancel()"));
        assertTrue(mixin.contains("PetPettingInputController.get().isHoldingPet()"));
        assertTrue(mixin.contains("CombatHudState.get().hasState()"), "unsynced combat state must fail closed");
        assertTrue(mixin.contains("dimension().identifier().getPath()"));
        assertTrue(mixin.contains("distanceToSqr"));
    }

    @Test
    void networkingChannelsAndRegistrationAreWired() {
        String onboarding =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/OnboardingNetworking.java");
        assertEquals("fugu:onboarding_s2c", OnboardingProtocolCodec.S2C_CHANNEL);
        assertEquals("fugu:onboarding_c2s", OnboardingProtocolCodec.C2S_CHANNEL);
        assertTrue(onboarding.contains("\"onboarding_s2c\""));
        assertTrue(onboarding.contains("\"onboarding_c2s\""));
        assertTrue(onboarding.contains("PayloadTypeRegistry.clientboundPlay()"));
        assertTrue(onboarding.contains("PayloadTypeRegistry.serverboundPlay()"));
        assertTrue(onboarding.contains("registerGlobalReceiver"));
        assertTrue(onboarding.contains("ClientPlayNetworking.canSend"));
        assertTrue(onboarding.contains("OnboardingClientState.get().applySnapshot"));
        assertTrue(onboarding.contains("sendHubShown"));
        assertTrue(onboarding.contains("sendWelcomeShown"));
        assertTrue(onboarding.contains("sendToastShown"));
        assertTrue(onboarding.contains("sendToastSuppressed"));
        assertTrue(onboarding.contains("UI_TOAST_CHALLENGE_COMPLETE"), "celebrate must play the blessing sound once");
        // Toast duplicate handling: already-shown ids re-ack, failed acks roll back.
        assertTrue(onboarding.contains("isResendShown(decision)"));
        assertTrue(onboarding.contains("rollbackToast(offer.toastId())"));
        assertTrue(onboarding.contains("isMarketToastActive(nowMs)"), "market toasts suppress first-action toasts");
        // Welcome stability includes combat mode (unsynced included), and the offer is
        // never consumed before gui exists.
        assertTrue(onboarding.contains("CombatHudState.get().hasState()"));
        assertTrue(onboarding.contains("CombatHudState.get().isCombatMode()"));
        int guiGuard = onboarding.indexOf("if (client.gui == null) {\n            return;\n        }\n        long nowMs");
        int poll = onboarding.indexOf("pollWelcomeToOpen(stable)");
        assertTrue(guiGuard >= 0 && poll > guiGuard, "gui null check must precede offer consumption");
        // Celebrate latch is consumed only after the sound actually played.
        int playIdx = onboarding.indexOf("playCelebrateSound(client)");
        int markIdx = onboarding.indexOf("markCelebrateOnce();", playIdx);
        assertTrue(playIdx >= 0 && markIdx > playIdx, "sound must play before the latch is consumed");
        assertTrue(onboarding.contains("private static boolean playCelebrateSound"));

        String quick =
                readClientSource(
                        "dev/fugu/companion/fabric/client/quickaction/QuickActionNetworking.java");
        assertEquals("fugu:quick_action_s2c", QuickActionProtocolCodec.S2C_CHANNEL);
        assertEquals("fugu:quick_action_c2s", QuickActionProtocolCodec.C2S_CHANNEL);
        assertTrue(quick.contains("\"quick_action_s2c\""));
        assertTrue(quick.contains("\"quick_action_c2s\""));
        assertTrue(quick.contains("PayloadTypeRegistry.clientboundPlay()"));
        assertTrue(quick.contains("PayloadTypeRegistry.serverboundPlay()"));
        assertTrue(quick.contains("registerGlobalReceiver"));
        assertTrue(quick.contains("ClientPlayNetworking.canSend"));
        assertTrue(quick.contains("QuickActionClientState.get().apply"));
        assertTrue(quick.contains("new PlayerQuickActionScreen("));

        String client = readClientSource("dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        assertTrue(client.contains("OnboardingNetworking.register()"));
        assertTrue(client.contains("QuickActionNetworking.register()"));
        assertTrue(client.contains("OnboardingMiniHudOverlay.register()"));
        assertTrue(client.contains("FirstActionToastOverlay.register()"));
        assertEquals(2, countOccurrences(client, "OnboardingNetworking.resetState()"), "join+disconnect reset");
        assertEquals(2, countOccurrences(client, "QuickActionNetworking.resetState()"), "join+disconnect reset");
    }

    @Test
    void hubShownAckFiresFromScreenInitWithTickRetry() {
        String hub = readClientSource("dev/fugu/companion/fabric/client/hub/HubClientMod.java");
        assertTrue(hub.contains("hubMenuKeyLabel()"));
        assertTrue(hub.contains("getTranslatedKeyMessage()"));
        assertFalse(hub.contains("sendHubShown"), "ack must not live in the OpenMenu handler anymore");
        assertFalse(hub.contains("notifyHubShownDisplayed"));

        String screen =
                readClientSource("dev/fugu/companion/fabric/client/hub/HubMenuScreen.java");
        int initStart = screen.indexOf("protected void init()");
        int tryIdx = screen.indexOf("trySendHubShownAck();", initStart);
        assertTrue(initStart >= 0 && tryIdx > initStart, "init must attempt the HUB_SHOWN ack (all paths)");
        assertTrue(screen.contains("hubShownAckSent = OnboardingNetworking.sendHubShown();"),
                "latch is set only from the send result (failure stays unlatched)");
        assertTrue(screen.contains("public void tick()"), "tick retries while displayed");
        int tickStart = screen.indexOf("public void tick()");
        assertTrue(screen.indexOf("trySendHubShownAck();", tickStart) > tickStart);
        assertTrue(screen.contains("public void onClose()") && screen.contains("public void removed()"),
                "close/remove must unlatch");
    }

    @Test
    void welcomeScreenAcksOnlyAutoOffersAtInit() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/WelcomeGuideScreen.java");
        assertTrue(screen.contains("ようこそ！ふぐサーバーへ"));
        assertTrue(screen.contains("はじめる"));
        assertTrue(screen.contains("設定 → 操作設定で割り当て"));
        assertTrue(screen.contains("if (leftAltAvailable)"), "leftAlt line only when server flag allows");
        assertTrue(screen.contains("if (tradersAvailable)"), "trader line only when traders available");
        assertTrue(screen.contains("return false;") && screen.contains("isPauseScreen"));
        int initStart = screen.indexOf("protected void init()");
        int tickStart = screen.indexOf("public void tick()");
        assertTrue(initStart >= 0 && tickStart > initStart);
        String initBody = screen.substring(initStart, tickStart);
        assertTrue(
                initBody.contains("autoOffer && !welcomeAckSent")
                        && initBody.contains("OnboardingNetworking.sendWelcomeShown()"),
                "init must ack auto offers exactly once; replay never reaches this branch");
        assertTrue(screen.contains("HubClientMod.hubMenuKey()"));
        assertTrue(screen.contains("CombatKeyBindings.combatModeKey()"));
        assertTrue(screen.contains("OnboardingLayoutBridge.computeWelcomePanel"));
    }

    @Test
    void overlaysAreIndependentHudElementsWithoutHudPart() {
        String mini =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/OnboardingMiniHudOverlay.java");
        assertTrue(mini.contains("HudElementRegistry.addLast"));
        assertTrue(mini.contains("\"onboarding_mini_hud\""));
        assertTrue(mini.contains("最初の一歩"));
        assertFalse(mini.contains("HudPart"), "mini HUD must not use HudPart");
        assertTrue(mini.contains("OnboardingStackLayoutResolver.resolve"), "shared resolver owns placement");
        assertTrue(mini.contains("キー未割当"), "unbound keys must not fall back to fixed H/G glyphs");
        assertFalse(mini.contains(": \"H\""), "no stale H fallback for unbound hub key");
        assertFalse(mini.contains(": \"G\""), "no stale G fallback for unbound combat key");

        String toast =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/FirstActionToastOverlay.java");
        assertTrue(toast.contains("HudElementRegistry.addLast"));
        assertTrue(toast.contains("\"onboarding_toast\""));
        assertFalse(toast.contains("HudPart"), "toast must not use HudPart");
        assertTrue(toast.contains("OnboardingStackLayoutResolver.resolve"), "shared resolver owns placement");
        assertTrue(toast.contains("isMarketToastActive(nowMs)"), "toast hides while market toasts show");

        String controller =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/OnboardingClientController.java");
        assertTrue(controller.contains("TOAST_DURATION_MS = 6_000L"));
        assertFalse(controller.contains("RaidHudState"), "controller stays pure Java");

        // Patrol B2 P2-1: market stack bottom must use the renderer's real
        // raid/perf inputs, never fixed false/false.
        String guards =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/OnboardingRenderGuards.java");
        assertTrue(guards.contains("CompanionHudState.get()"));
        assertTrue(guards.contains("isPerformanceDisplayEnabled()"));
        assertTrue(guards.contains("hud.model().isPerformanceVisible()"));
        assertTrue(guards.contains("isRaidActive(), isPerformanceVisible()"));
        assertFalse(guards.contains(", false, false)"), "no fixed false/false layout inputs");
    }

    @Test
    void quickActionScreenContract() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/quickaction/PlayerQuickActionScreen.java");
        for (String label : new String[] {"チンチロ対戦を申し込む", "コイントス対戦を申し込む", "直接トレード", "コインを送る", "レイド / ハントに招待"}) {
            assertTrue(screen.contains(label), "missing button label: " + label);
        }
        assertTrue(screen.contains("送金システム準備中"), "PAY needs the preparing tooltip");
        assertTrue(screen.contains("ACTION_PAY"), "PAY must stay hard-disabled in B-239");
        assertTrue(screen.contains("PlayerFaceExtractor"), "header must render the target face when skin is known");
        assertTrue(screen.contains("SESSION_TTL_MS = 30_000L"));
        assertTrue(screen.contains("isPauseScreen"));
        assertTrue(screen.contains("onResult(int code)"));
        assertTrue(screen.contains("CombatHudState.get().isCombatMode()"), "combat entry must close the panel");
        // RESULT closes immediately; failures surface after close, never by lingering.
        assertFalse(screen.contains("RESULT_CLOSE_DELAY_MS"), "panel must not linger after RESULT");
        assertFalse(screen.contains("resultCloseAtMs"), "panel must not linger after RESULT");
        assertTrue(screen.contains("failWithMessage(QuickActionFeedback.messageFor(code))"));
        assertTrue(screen.contains("sendOverlayMessage"), "failure message goes to the action bar after close");

        String networking =
                readClientSource(
                        "dev/fugu/companion/fabric/client/quickaction/QuickActionNetworking.java");
        assertTrue(
                networking.contains("current instanceof PlayerQuickActionScreen"),
                "OPEN_SESSION updates only an existing quick-action screen");
        assertTrue(
                networking.contains("closeIfSession(session.sessionId())"),
                "OPEN_SESSION behind another screen is ignored (server TTL decides)");
    }

    @Test
    void newSourcesDoNotTouchForbiddenSurfaces() {
        StringBuilder all = new StringBuilder();
        for (String relative : NEW_SOURCES) {
            all.append(readClientSource(relative)).append('\n');
        }
        String combined = all.toString();
        assertFalse(combined.contains("CombatHudLayoutScreen"), "B-242j-owned file must stay untouched");
        assertFalse(combined.contains("MapUi"), "B-242j MapUi sources must stay untouched");
        assertFalse(combined.contains("fabric.client.fishing"), "fishing UI must stay untouched");
        assertFalse(combined.contains("HudPart"), "no new source may reference HudPart");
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
