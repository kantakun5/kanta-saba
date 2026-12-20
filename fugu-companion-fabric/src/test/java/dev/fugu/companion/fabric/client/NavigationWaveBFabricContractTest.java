package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.navigation.VanillaStationChipLayout.StationKind;
import dev.fugu.companion.fabric.client.navigation.VanillaStationOverlay;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Source/class contracts for B-237 Wave B (Impl-2A): the shared confirmed-return plumbing, the
 * vanilla station classification (headless, no screen instantiation), and the front-half 13
 * screens' back-to-menu wiring.
 */
class NavigationWaveBFabricContractTest {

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
    void classifyScreenClassAcceptsThreeStationsAndExcludesBlastFurnace() {
        assertEquals(
                StationKind.ANVIL,
                VanillaStationOverlay.classifyScreenClass(
                        net.minecraft.client.gui.screens.inventory.AnvilScreen.class));
        assertEquals(
                StationKind.BREWING_STAND,
                VanillaStationOverlay.classifyScreenClass(
                        net.minecraft.client.gui.screens.inventory.BrewingStandScreen.class));
        assertEquals(
                StationKind.FURNACE_OR_SMOKER,
                VanillaStationOverlay.classifyScreenClass(
                        net.minecraft.client.gui.screens.inventory.FurnaceScreen.class));
        assertEquals(
                StationKind.FURNACE_OR_SMOKER,
                VanillaStationOverlay.classifyScreenClass(
                        net.minecraft.client.gui.screens.inventory.SmokerScreen.class));
        assertNull(
                VanillaStationOverlay.classifyScreenClass(
                        net.minecraft.client.gui.screens.inventory.BlastFurnaceScreen.class),
                "BlastFurnaceScreen must be strictly excluded");
        assertNull(VanillaStationOverlay.classifyScreenClass(net.minecraft.client.gui.screens.Screen.class));
        assertNull(VanillaStationOverlay.classifyScreenClass(null));
        assertNull(VanillaStationOverlay.classifyScreen(null));
    }

    @Test
    void hubClientModRoutesThroughReturnCoordinatorAndGuardsOpenMenuArrival() {
        String hub = readClientSource("dev/fugu/companion/fabric/client/hub/HubClientMod.java");
        assertTrue(hub.contains("private static final MenuReturnCoordinator RETURN_COORDINATOR"), "shared coordinator field");
        assertTrue(hub.contains("public static MenuReturnCoordinator returnCoordinator()"), "coordinator accessor");
        assertTrue(hub.contains("RETURN_COORDINATOR.tryDirectMenuOpen("), "direct H-key open must go through the coordinator");
        assertTrue(hub.contains("HubMenuReturnGuard.canLeaveForMenu("), "direct open must respect screen locks");
        assertTrue(hub.contains("HubMenuReturnGuard.isRaidLocked()"), "direct open must respect raid lock");
        assertTrue(hub.contains("RETURN_COORDINATOR.tryBeginReturn("), "confirmed return must begin via the coordinator");
        assertTrue(hub.contains("public static MenuReturnCoordinator.BeginOutcome requestConfirmedMenuReturn("), "confirmed return API");
        assertTrue(
                hub.contains("Screen sourceScreen, String entryId, BooleanSupplier canLeave, Runnable onConfirmedExit"),
                "5-arg requestOpenMenuEntry overload for FuguLifeScreen");
        assertTrue(hub.contains("RETURN_COORDINATOR.onOpenMenuArrived("), "OPEN_MENU arrival must be decided by the coordinator");
        assertTrue(hub.contains("IGNORE_STALE_OR_MISMATCH"), "stale OPEN_MENU must be ignored");
        assertTrue(hub.contains("REJECT_ACTIVE_SCREEN_LOCKED"), "locked-screen OPEN_MENU must be rejected");
        assertTrue(hub.contains("decision.confirmedExitHook().run()"), "confirmed exit hook must run before setScreen");
        int hook = hub.indexOf("decision.confirmedExitHook().run()");
        int apply = hub.indexOf("STATE.applyOpenMenu(open.snapshot())");
        assertTrue(hook >= 0 && apply > hook, "confirmed exit hook runs before the snapshot is applied");
        assertTrue(hub.contains("String focusId = decision.focusEntryId();"), "focus comes from the coordinator decision");
        assertEquals(3, countOccurrences(hub, "RETURN_COORDINATOR.clearPending()"), "join/disconnect/level-change must clear pending");
    }

    @Test
    void hubBackButtonsSyncLockStateAndDrawStoneAndCasinoVariants() {
        String buttons = readClientSource("dev/fugu/companion/fabric/client/hub/HubBackButtons.java");
        assertTrue(buttons.contains("HubBackButton create(") && buttons.contains("BackToMenuButtonMath.Rect rect"), "rect-based create");
        assertTrue(buttons.contains("drawStoneBackButton"), "stone variant");
        assertTrue(buttons.contains("drawCasinoBackButton"), "casino variant");
        assertTrue(buttons.contains("HubMenuReturnGuard.canLeaveForMenu(sourceScreen)"), "per-frame lock evaluation");
        int extractStart = buttons.indexOf("protected void extractContents");
        assertTrue(extractStart >= 0, "extractContents override present");
        String extractBody = buttons.substring(extractStart);
        assertTrue(extractBody.contains("boolean ok = canLeaveNow();"), "extractContents must use the exception-guarded canLeaveNow");
        assertFalse(extractBody.contains("canLeave.getAsBoolean()"), "extractContents must not call the raw canLeave supplier");
        assertFalse(buttons.contains("super.extractContents"), "custom rendering must not delegate to the default sprite/label");
        assertTrue(buttons.contains("Component.literal(LABEL_FULL)"), "widget message stays LABEL_FULL for clientBot getMessage searches");
        assertTrue(buttons.contains("this.active = ok;"), "button active state synced from lock state");
        assertTrue(buttons.contains("LABEL_FULL"), "full label drawn as plain string (WithInactiveMessage avoidance)");
        assertTrue(buttons.contains("LABEL_COMPACT"), "compact label fallback");
        assertTrue(buttons.contains("SoundEvents.UI_BUTTON_CLICK"), "click sound on SENT");
        assertTrue(buttons.contains("requestConfirmedMenuReturn"), "trigger goes through confirmed return");

        String guard = readClientSource("dev/fugu/companion/fabric/client/hub/HubMenuReturnGuard.java");
        assertTrue(guard.contains("interface LockAwareScreen"), "lock-aware screen contract");
        assertTrue(guard.contains("RaidHudState.get().snapshot()"), "raid lock source");
        assertTrue(guard.contains("レイド進行中はメニューへ戻れません"), "raid lock reason");
    }

    @Test
    void vanillaStationOverlayAndNetworkingKeepContainerSafety() {
        String overlay = readClientSource("dev/fugu/companion/fabric/client/navigation/VanillaStationOverlay.java");
        assertTrue(
                overlay.contains("public static StationKind classifyScreen(Screen screen)")
                        || overlay.contains("public static VanillaStationChipLayout.StationKind classifyScreen(Screen screen)"),
                "screen classification API");
        assertTrue(overlay.contains("BlastFurnaceScreen"), "blast furnace exclusion");
        assertTrue(overlay.contains("public static CookingAvailability resolveCookingAvailability(Minecraft client)"), "cooking 3-state API");
        assertTrue(overlay.contains("CookingNetworking.canSend()"), "companion cooking detection");
        assertTrue(overlay.contains("getChild(\"cook\")"), "classic cook command detection");
        assertTrue(overlay.contains("ContainerSideChipInputGuard"), "input guard wiring");
        assertTrue(overlay.contains("ScreenMouseEvents.allowMouseClick"), "click guard");
        assertTrue(overlay.contains("ScreenMouseEvents.beforeMouseClick"), "press-origin tracking");
        assertTrue(overlay.contains("ScreenMouseEvents.allowMouseRelease"), "release guard");
        assertTrue(overlay.contains("s.setDragging(false);"), "dragging cleared on consumed release");
        assertTrue(overlay.contains("return false;"), "consumed release blocks slot -999 drop");
        assertTrue(overlay.contains("ForgeAction.openCurrentAnvil()"), "anvil CTA uses open-current action");
        assertTrue(overlay.contains("forge open-current"), "anvil CTA classic fallback");
        assertTrue(overlay.contains("AlchemyNetworking.open(\"DEX\")"), "brewing CTA opens alchemy dex");
        assertTrue(overlay.contains("sendCommand(\"cook\")"), "furnace companion CTA");
        assertTrue(overlay.contains("sendCommand(\"cook dex\")"), "furnace classic CTA");
        assertFalse(overlay.contains("closeContainer()"), "CTA must never close the vanilla container on click");
        assertTrue(overlay.contains("VanillaStationChipState.get().ensureLoaded("), "chip state loaded on init");
        assertTrue(overlay.contains("McGuiChrome.drawTexturedContainerPanel"), "stone panel rendering");
        assertTrue(overlay.contains("McGuiChrome.drawWoodHeaderBar"), "wood header rendering");
        assertTrue(overlay.contains("McGuiChrome.drawParchmentSpeechBox"), "parchment summary rendering");

        String forge = readClientSource("dev/fugu/companion/fabric/client/forge/ForgeNetworking.java");
        assertTrue(forge.contains("public static boolean canSend()"), "forge canSend");
        assertTrue(forge.contains("active instanceof AnvilScreen anvilScreen"), "anvil screen accepted on snapshot");
        assertTrue(forge.contains("client.player.closeContainer()"), "only the matched anvil container closes");
        assertTrue(forge.contains("anvilScreen.getMenu()"), "matched-menu check");

        String alchemy = readClientSource("dev/fugu/companion/fabric/client/alchemy/AlchemyNetworking.java");
        assertTrue(alchemy.contains("containerScreen.getMenu()"), "alchemy matched-menu check");
        assertTrue(alchemy.contains("client.player.closeContainer()"), "alchemy closes only the matched container");
        assertFalse(alchemy.contains("active.onClose()"), "alchemy must not onClose the whole container screen");

        String cooking = readClientSource("dev/fugu/companion/fabric/client/cooking/CookingNetworking.java");
        assertTrue(cooking.contains("public static boolean canSend()"), "cooking canSend");
        assertTrue(cooking.contains("containerScreen.getMenu()"), "cooking matched-menu check");
        assertTrue(cooking.contains("client.player.closeContainer()"), "cooking closes only the matched container");
        assertFalse(cooking.contains("active.onClose()"), "cooking must not onClose the whole container screen");

        String client = readClientSource("dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        int workbench = client.indexOf("WorkbenchOverlay.register();");
        int vanilla = client.indexOf("VanillaStationOverlay.register();");
        assertTrue(workbench >= 0 && vanilla > workbench, "vanilla overlay registers right after the workbench overlay");
    }

    @Test
    void frontHalfThirteenScreensWireBackToMenuWithTheirEntryIds() {
        assertBackButton(
                "dev/fugu/companion/fabric/client/TraderShopScreen.java",
                "\"shop\"",
                "notifyServerCloseOnce()");
        assertBackButton(
                "dev/fugu/companion/fabric/client/signshop/SignShopScreen.java",
                "\"fugushop_browse\"",
                "notifyCloseOnce");
        assertBackButton(
                "dev/fugu/companion/fabric/client/auction/FuguAuctionScreen.java",
                "\"auction\"",
                "notifyServerCloseOnce");
        assertBackButton(
                "dev/fugu/companion/fabric/client/MarketTerminalScreen.java",
                "\"kabu\"",
                "notifyServerCloseOnce");
        assertBackButton(
                "dev/fugu/companion/fabric/client/treasury/TreasuryTaxScreen.java",
                "\"tax\"",
                "notifyCloseOnce");
        assertBackButton(
                "dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java",
                "\"fishing\"",
                "notifyServerCloseOnce()");
        assertBackButton(
                "dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java",
                "\"alchemy\"",
                "notifyServerCloseOnce");
        assertBackButton(
                "dev/fugu/companion/fabric/client/PetTerminalScreen.java",
                "\"pet\"",
                "notifyServerCloseOnce()");

        String auction = readClientSource("dev/fugu/companion/fabric/client/auction/FuguAuctionScreen.java");
        assertTrue(auction.contains("layout.rightPane().x()"), "auction back button anchors on the right pane");

        String trader = readClientSource("dev/fugu/companion/fabric/client/TraderShopScreen.java");
        assertTrue(trader.contains("private boolean closeNotified;"), "trader close-once flag");
        assertTrue(trader.contains("public void removed()"), "trader removed() must notify close once");
        assertTrue(trader.contains("draggingModel = false;"), "trader confirmed exit clears model drag");
    }

    @Test
    void forgeScreenLocksDuringForgingAndBlocksEsc() {
        String forge = readClientSource("dev/fugu/companion/fabric/client/forge/EnchantForgeScreen.java");
        assertTrue(forge.contains("implements HubMenuReturnGuard.LockAwareScreen"), "forge implements the lock-aware contract");
        assertTrue(forge.contains("ForgeSnapshot.PHASE_FORGING.equals(snapshot.phase())"), "forging phase lock");
        assertTrue(forge.contains("鍛造進行中はメニューへ戻れません"), "forging lock reason");
        assertTrue(forge.contains("\"enchant_forge\""), "forge return entry");
        assertTrue(forge.contains("floatingOrHeader"), "forge placement uses floating-or-header fallback");
        assertTrue(forge.contains("GLFW_KEY_ESCAPE"), "ESC guard during forging");
        assertTrue(forge.contains("this::notifyServerCloseOnce"), "forge confirmed exit notifies server close once");
    }

    @Test
    void cookingLifeAndMapBackActionsUseConfirmedReturnWithoutEarlyClose() {
        String cooking = readClientSource("dev/fugu/companion/fabric/client/cooking/FuguCookingScreen.java");
        int cookingStart = cooking.indexOf("private void onBackToMenu()");
        int cookingEnd = cooking.indexOf("private void onPrimaryAction()", cookingStart);
        assertTrue(cookingStart >= 0 && cookingEnd > cookingStart, "cooking onBackToMenu body");
        String cookingBody = cooking.substring(cookingStart, cookingEnd);
        assertTrue(cookingBody.contains("HubClientMod.requestConfirmedMenuReturn("), "cooking must use confirmed return");
        assertTrue(cookingBody.contains("\"cooking\""), "cooking return entry");
        assertTrue(
                cooking.contains("HubMenuReturnGuard.canLeaveForMenu(this)")
                        && cooking.contains("HubBackButtons.buildTooltip(this, null)"),
                "cooking back button must sync lock state and tooltip");
        assertFalse(cookingBody.contains("setScreen"), "cooking must not setScreen before confirmation");
        assertFalse(
                cookingBody.contains("notifyServerCloseOnce();\n        Minecraft"),
                "cooking must not notify close before confirmation");

        String life = readClientSource("dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");
        int lifeStart = life.indexOf("private void onBackToMenu()");
        int lifeEnd = life.indexOf("allowDebouncedAction", lifeStart);
        assertTrue(lifeStart >= 0 && lifeEnd > lifeStart, "life onBackToMenu body");
        String lifeBody = life.substring(lifeStart, lifeEnd);
        assertTrue(lifeBody.contains("HubClientMod.requestOpenMenuEntry("), "life must use the 5-arg overload");
        assertTrue(lifeBody.contains("\"life\""), "life return entry");
        assertFalse(lifeBody.contains(".onClose("), "life must not call onClose before confirmation");
        assertTrue(lifeBody.contains("LifeClientNetworking.noteManualClose()"), "life close bookkeeping stays in the hook");
        assertTrue(
                life.contains("!transitioningOut && HubMenuReturnGuard.canLeaveForMenu(this)")
                        && life.contains("HubBackButtons.buildTooltip(this, null)"),
                "life back button must sync lock state and tooltip");

        String map = readClientSource("dev/fugu/companion/fabric/client/map/FuguMapScreen.java");
        int mapStart = map.indexOf("private void goBack()");
        int mapEnd = map.indexOf("public void onClose()", mapStart);
        assertTrue(mapStart >= 0 && mapEnd > mapStart, "map goBack body");
        String mapBody = map.substring(mapStart, mapEnd);
        assertTrue(mapBody.contains("if (returnScreen != null)"), "map keeps the return-screen path");
        assertTrue(mapBody.contains("HubClientMod.requestConfirmedMenuReturn("), "map must use confirmed return");
        assertTrue(mapBody.contains("\"fugu_map\""), "map return entry");
        assertFalse(mapBody.contains("new HubMenuScreen()"), "map must not pre-create an empty hub screen");
        assertTrue(
                map.contains("HubMenuReturnGuard.canLeaveForMenu(this)")
                        && map.contains("HubBackButtons.buildTooltip(this, null)"),
                "map back button must sync lock state and tooltip");

        String tv = readClientSource("dev/fugu/companion/fabric/client/tv/TvControlScreen.java");
        assertTrue(tv.contains("HubBackButtons.create("), "tv back button");
        assertTrue(tv.contains("\"fugu_tv\""), "tv return entry");
        assertTrue(tv.contains("floatingOrHeader"), "tv placement uses floating-or-header fallback");
    }

    @Test
    void marketBackButtonAvoidsFullWidthTabBar() {
        String market = readClientSource("dev/fugu/companion/fabric/client/MarketTerminalScreen.java");
        assertTrue(market.contains("BackToMenuButtonMath.floatingOrHeader("), "market must use floating-or-header placement");
        assertTrue(market.contains("layout.tabBar().y()"), "market anchor must be the tab bar top, above the tabs");
        assertTrue(
                market.contains("layout.balancePill().width() + 6"),
                "market header fallback must reserve the balance pill width");
        assertFalse(
                market.contains("BackToMenuButtonMath.aboveContainer("),
                "market must not place the back button over the full-width tab bar");
        assertTrue(
                market.contains("backToMenuRect.x() - textLeft - 4"),
                "market right-header title must clamp left of the fallback back button");
    }

    private static void assertBackButton(String relative, String entryIdLiteral, String hookSnippet) {
        String src = readClientSource(relative);
        assertTrue(src.contains("HubBackButtons.create("), relative + " must add a back button");
        assertTrue(src.contains("BackToMenuButtonMath"), relative + " must place the button via BackToMenuButtonMath");
        assertTrue(src.contains(entryIdLiteral), relative + " must target entry " + entryIdLiteral);
        assertTrue(src.contains(hookSnippet), relative + " confirmed exit must run " + hookSnippet);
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
