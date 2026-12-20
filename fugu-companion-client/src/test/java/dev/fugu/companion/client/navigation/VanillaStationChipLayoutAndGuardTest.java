package dev.fugu.companion.client.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.forge.ForgeAction;
import dev.fugu.companion.client.forge.ForgeProtocolCodec;
import dev.fugu.companion.client.navigation.ContainerSideChipInputGuard.ClickDecision;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.ChipCopy;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.CookingAvailability;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.Mode;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.Plan;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.Rect;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout.StationKind;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class VanillaStationChipLayoutAndGuardTest {
    @Test
    void copyForAnvilAndBrewingStandMatchesConfirmedWording() {
        assertEquals(
                new ChipCopy(
                        "エンチャント鍛造",
                        "Lv2048移植・合成（金床Shift+右）",
                        "鍛造を開く",
                        "鍛造",
                        "鍛造 ▶",
                        "現在開いている金床でエンチャント鍛造を開く"),
                VanillaStationChipLayout.copyFor(
                        StationKind.ANVIL, CookingAvailability.UNAVAILABLE, 0));
        assertEquals(
                new ChipCopy(
                        "禁断の錬金炉",
                        "全23種ロマン霊薬・ランク図鑑",
                        "錬金図鑑を開く",
                        "錬金図鑑",
                        "錬金 ▶",
                        "禁断の錬金炉の霊薬図鑑と薬屋リラの入手案内を開く"),
                VanillaStationChipLayout.copyFor(
                        StationKind.BREWING_STAND, CookingAvailability.UNAVAILABLE, 0));
    }

    @Test
    void copyForFurnaceReflectsCookingThreeStatesAndSyncedCount() {
        ChipCopy synced =
                VanillaStationChipLayout.copyFor(
                        StationKind.FURNACE_OR_SMOKER, CookingAvailability.COMPANION_UI, 40);
        assertEquals("グルメ料理", synced.heading());
        assertEquals("6種の3D調理器具・定番40種＆AI料理", synced.summary());
        assertEquals("レシピ手帳を開く", synced.ctaFull());
        assertEquals("レシピ手帳", synced.ctaCompact());
        assertEquals("料理 ▶", synced.chipLabel());
        assertEquals("グルメ料理のレシピ図鑑を開く", synced.ctaTooltip());

        // Companion UI present but catalog not synced yet: stay generic, never pin a number.
        assertEquals(
                "レシピ図鑑・調理器具・AI料理",
                VanillaStationChipLayout.copyFor(
                                StationKind.FURNACE_OR_SMOKER, CookingAvailability.COMPANION_UI, 0)
                        .summary());
        // Classic-only environment: generic wording even if a count happens to be known.
        assertEquals(
                "レシピ図鑑・調理器具・AI料理",
                VanillaStationChipLayout.copyFor(
                                StationKind.FURNACE_OR_SMOKER, CookingAvailability.CLASSIC_ONLY, 40)
                        .summary());
        assertEquals(
                "レシピ図鑑・調理器具・AI料理",
                VanillaStationChipLayout.copyFor(
                                StationKind.FURNACE_OR_SMOKER, CookingAvailability.UNAVAILABLE, 0)
                        .summary());
    }

    @Test
    void stationAvailabilityFollowsFeatureAndCookingState() {
        assertTrue(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.ANVIL, true, false, CookingAvailability.UNAVAILABLE));
        assertFalse(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.ANVIL, false, true, CookingAvailability.COMPANION_UI));
        assertTrue(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.BREWING_STAND, false, true, CookingAvailability.UNAVAILABLE));
        assertFalse(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.BREWING_STAND, true, false, CookingAvailability.COMPANION_UI));
        assertFalse(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.FURNACE_OR_SMOKER, true, true, CookingAvailability.UNAVAILABLE));
        assertTrue(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.FURNACE_OR_SMOKER, false, false, CookingAvailability.CLASSIC_ONLY));
        assertTrue(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.FURNACE_OR_SMOKER, false, false, CookingAvailability.COMPANION_UI));
        assertFalse(
                VanillaStationChipLayout.isStationAvailable(
                        StationKind.FURNACE_OR_SMOKER, true, true, null));
    }

    @Test
    void solveExpandsRightOfContainerAtNormalResolution() {
        Plan plan =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 640, 360, 232, 97, 176, 166, false, true, false);
        assertEquals(Mode.EXPANDED, plan.mode());
        assertEquals(StationKind.ANVIL, plan.kind());
        assertFalse(plan.compactLabels());
        assertEquals(new Rect(414, 97, 148, 112), plan.panelRect());
        assertEquals(new Rect(542, 103, 14, 14), plan.toggleRect());
        assertEquals(new Rect(421, 182, 134, 20), plan.ctaRect());
        assertFalse(plan.compactCtaLabel());
        assertFalse(plan.chipCompactLabel());
        assertLayoutInvariants(plan, 640, 360, 232, 97, 176, 166);
    }

    @Test
    void solveFollowsRecipeBookShiftAndUsesCompactLabelsAtScale3() {
        // Recipe book open shifts the container right by 77px; the panel follows it.
        Plan recipeOpen =
                VanillaStationChipLayout.solve(
                        StationKind.BREWING_STAND, 640, 360, 309, 97, 176, 166, false, true, false);
        assertEquals(Mode.EXPANDED, recipeOpen.mode());
        assertEquals(491, recipeOpen.panelRect().x());
        assertEquals(145, recipeOpen.panelRect().w());
        assertFalse(recipeOpen.compactLabels());
        assertLayoutInvariants(recipeOpen, 640, 360, 309, 97, 176, 166);

        // GUI scale 3 (426x240), recipe book closed: compact expanded panel.
        Plan scale3 =
                VanillaStationChipLayout.solve(
                        StationKind.FURNACE_OR_SMOKER, 426, 240, 125, 37, 176, 166, false, true, false);
        assertEquals(Mode.EXPANDED, scale3.mode());
        assertTrue(scale3.compactLabels());
        assertEquals(115, scale3.panelRect().w());
        assertLayoutInvariants(scale3, 426, 240, 125, 37, 176, 166);
    }

    @Test
    void solveAutoCollapsesWhenNarrowAndManualCollapsesWhenAmple() {
        // Scale 3 with recipe book open (container at x=202): auto-collapsed narrow chip.
        Plan auto =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 426, 240, 202, 37, 176, 166, false, true, false);
        assertEquals(Mode.COLLAPSED_AUTO, auto.mode());
        assertTrue(auto.panelRect().isEmpty());
        assertTrue(auto.ctaRect().isEmpty());
        assertEquals(new Rect(384, 37, 22, 20), auto.toggleRect());
        assertTrue(auto.chipCompactLabel());
        assertLayoutInvariants(auto, 426, 240, 202, 37, 176, 166);

        // Manual collapse keeps the wide chip when space is ample.
        Plan manual =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 640, 360, 232, 97, 176, 166, true, true, false);
        assertEquals(Mode.COLLAPSED_MANUAL, manual.mode());
        assertEquals(new Rect(414, 97, 58, 20), manual.toggleRect());
        assertFalse(manual.chipCompactLabel());
        assertLayoutInvariants(manual, 640, 360, 232, 97, 176, 166);
    }

    @Test
    void solveRetreatsAboveContainerWhenRightSideHasNoRoom() {
        Plan above =
                VanillaStationChipLayout.solve(
                        StationKind.BREWING_STAND, 320, 240, 140, 40, 176, 166, false, true, false);
        assertEquals(Mode.COLLAPSED_AUTO, above.mode());
        assertEquals(new Rect(258, 18, 58, 20), above.toggleRect());
        assertTrue(above.toggleRect().bottom() <= 40);
        assertLayoutInvariants(above, 320, 240, 140, 40, 176, 166);
    }

    @Test
    void solveHidesWhenUnavailableFullscreenRecipeBookOrCramped() {
        assertEquals(
                Mode.HIDDEN,
                VanillaStationChipLayout.solve(
                                StationKind.ANVIL, 640, 360, 232, 97, 176, 166, false, false, false)
                        .mode());
        Plan fullscreen =
                VanillaStationChipLayout.solve(
                        StationKind.FURNACE_OR_SMOKER, 640, 360, 232, 97, 176, 166, false, true, true);
        assertEquals(Mode.HIDDEN, fullscreen.mode());
        assertEquals(StationKind.FURNACE_OR_SMOKER, fullscreen.kind());
        assertTrue(fullscreen.panelRect().isEmpty());
        assertTrue(fullscreen.toggleRect().isEmpty());
        assertTrue(fullscreen.ctaRect().isEmpty());

        assertEquals(
                Mode.HIDDEN,
                VanillaStationChipLayout.solve(
                                StationKind.ANVIL, 180, 170, 2, 2, 176, 166, false, true, false)
                        .mode());
        assertEquals(
                Plan.hidden(StationKind.BREWING_STAND),
                VanillaStationChipLayout.solve(
                        StationKind.BREWING_STAND, 640, 360, 232, 97, 176, 166, false, false, false));
    }

    @Test
    void chipStatePersistsCollapsePreferencePerStation(@TempDir Path tempDir) throws Exception {
        VanillaStationChipState state = new VanillaStationChipState();
        state.ensureLoaded(tempDir);
        assertFalse(state.isCollapsed(StationKind.ANVIL));
        assertFalse(state.isCollapsed(StationKind.BREWING_STAND));
        assertFalse(state.isCollapsed(StationKind.FURNACE_OR_SMOKER));
        Path file =
                tempDir.resolve("config").resolve("fugu-companion").resolve("station-chips.properties");
        assertTrue(Files.isRegularFile(file));

        state.setCollapsed(StationKind.ANVIL, true);
        assertTrue(state.toggleCollapsed(StationKind.FURNACE_OR_SMOKER));
        assertFalse(state.isCollapsed(StationKind.BREWING_STAND));

        VanillaStationChipState reloaded = new VanillaStationChipState();
        reloaded.ensureLoaded(tempDir);
        assertTrue(reloaded.isCollapsed(StationKind.ANVIL));
        assertFalse(reloaded.isCollapsed(StationKind.BREWING_STAND));
        assertTrue(reloaded.isCollapsed(StationKind.FURNACE_OR_SMOKER));

        reloaded.setCollapsed(StationKind.ANVIL, false);
        VanillaStationChipState reloadedAgain = new VanillaStationChipState();
        reloadedAgain.ensureLoaded(tempDir);
        assertFalse(reloadedAgain.isCollapsed(StationKind.ANVIL));
        assertTrue(reloadedAgain.isCollapsed(StationKind.FURNACE_OR_SMOKER));

        reloadedAgain.resetForTest();
        assertFalse(reloadedAgain.isCollapsed(StationKind.FURNACE_OR_SMOKER));
        assertFalse(reloadedAgain.isCollapsed(null));
    }

    @Test
    void chipStateRetriesLoadAfterMalformedFileFailure(@TempDir Path tempDir) throws Exception {
        Path configDir = tempDir.resolve("config").resolve("fugu-companion");
        Files.createDirectories(configDir);
        Path file = configDir.resolve("station-chips.properties");
        // Malformed unicode escape: Properties.load rejects the whole file.
        Files.writeString(file, "anvil.collapsed=\\uZZZZ\n");

        VanillaStationChipState state = new VanillaStationChipState();
        state.ensureLoaded(tempDir);
        assertFalse(state.isCollapsed(StationKind.ANVIL));
        assertFalse(state.isCollapsed(StationKind.BREWING_STAND));

        // The failed load must not latch loaded=true: fixing the file and re-ensuring on the
        // same instance picks the values up.
        Files.writeString(
                file, "anvil.collapsed=true\nbrewing.collapsed=true\nfurnace.collapsed=false\n");
        state.ensureLoaded(tempDir);
        assertTrue(state.isCollapsed(StationKind.ANVIL));
        assertTrue(state.isCollapsed(StationKind.BREWING_STAND));
        assertFalse(state.isCollapsed(StationKind.FURNACE_OR_SMOKER));
    }

    @Test
    void guardConsumesReleaseAfterCollapseShrinksChipAwayFromCursor() {
        Plan expanded =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 640, 360, 232, 97, 176, 166, false, true, false);
        ContainerSideChipInputGuard guard = new ContainerSideChipInputGuard();

        // Cursor-held item press on the expanded panel's collapse (toggle) button.
        double toggleX = expanded.toggleRect().x() + 7.0;
        double toggleY = expanded.toggleRect().y() + 7.0;
        assertEquals(
                ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
                guard.onMouseDown(expanded, toggleX, toggleY, 0));
        assertTrue(guard.shouldConsumeMouseDrag(0));

        // The press collapses the chip; the cursor is now outside both chip and container.
        Plan collapsed =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 640, 360, 232, 97, 176, 166, true, true, false);
        assertEquals(Mode.COLLAPSED_MANUAL, collapsed.mode());
        Rect container = new Rect(232, 97, 176, 166);
        assertFalse(collapsed.toggleRect().contains(toggleX, toggleY));
        assertFalse(container.contains(toggleX, toggleY));

        // Despite the shrink/move, the latched release is consumed and never reaches slot -999.
        assertTrue(guard.shouldConsumeMouseRelease(0));
        assertFalse(guard.shouldConsumeMouseRelease(0), "release latch is consumed exactly once");
        assertFalse(guard.shouldConsumeMouseDrag(0));
    }

    @Test
    void guardConsumesReleaseEvenAfterChipHides() {
        Plan expanded =
                VanillaStationChipLayout.solve(
                        StationKind.BREWING_STAND, 640, 360, 232, 97, 176, 166, false, true, false);
        ContainerSideChipInputGuard guard = new ContainerSideChipInputGuard();
        assertEquals(
                ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
                guard.onMouseDown(expanded, 428.0, 190.0, 0));

        Plan hidden =
                VanillaStationChipLayout.solve(
                        StationKind.BREWING_STAND, 640, 360, 232, 97, 176, 166, false, false, false);
        assertEquals(Mode.HIDDEN, hidden.mode());
        assertTrue(hidden.toggleRect().isEmpty());
        assertTrue(guard.shouldConsumeMouseRelease(0));
        assertFalse(guard.shouldConsumeMouseRelease(0));
    }

    @Test
    void guardPassesOrdinaryContainerSlotPressesThroughUnlatched() {
        Plan expanded =
                VanillaStationChipLayout.solve(
                        StationKind.FURNACE_OR_SMOKER, 640, 360, 232, 97, 176, 166, false, true, false);
        ContainerSideChipInputGuard guard = new ContainerSideChipInputGuard();

        assertEquals(
                ClickDecision.PASS_TO_CONTAINER, guard.onMouseDown(expanded, 250.0, 110.0, 0));
        assertFalse(guard.shouldConsumeMouseDrag(0));
        assertFalse(guard.shouldConsumeMouseRelease(0), "vanilla slot release must go through");

        assertEquals(ClickDecision.PASS_TO_CONTAINER, guard.onMouseDown(null, 250.0, 110.0, 0));
        assertFalse(guard.shouldConsumeMouseRelease(0));
        assertEquals(
                ClickDecision.PASS_TO_CONTAINER,
                guard.onMouseDown(Plan.hidden(StationKind.ANVIL), 549.0, 110.0, 0));
        assertFalse(guard.shouldConsumeMouseRelease(0));
    }

    @Test
    void guardConsumesPanelBodyAndNonPrimaryPressesAndTracksButtonsSeparately() {
        Plan expanded =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 640, 360, 232, 97, 176, 166, false, true, false);
        ContainerSideChipInputGuard guard = new ContainerSideChipInputGuard();

        // Panel body (not toggle/CTA): consumed entirely so the container never sees it.
        assertEquals(
                ClickDecision.CONSUME_AND_LATCH_RELEASE, guard.onMouseDown(expanded, 430.0, 120.0, 0));
        assertTrue(guard.shouldConsumeMouseRelease(0));

        // CTA with the primary button is offered to the chip widget, but still latched.
        assertEquals(
                ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
                guard.onMouseDown(expanded, 430.0, 190.0, 0));
        assertTrue(guard.shouldConsumeMouseRelease(0));

        // Right-click on the toggle is consumed and latched per button number.
        assertEquals(
                ClickDecision.CONSUME_AND_LATCH_RELEASE, guard.onMouseDown(expanded, 549.0, 110.0, 1));
        assertEquals(
                ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
                guard.onMouseDown(expanded, 549.0, 110.0, 0));
        assertTrue(guard.shouldConsumeMouseDrag(1));
        assertTrue(guard.shouldConsumeMouseRelease(0));
        assertTrue(guard.shouldConsumeMouseDrag(1), "button 1 stays latched after button 0 releases");
        assertTrue(guard.shouldConsumeMouseRelease(1));
        assertFalse(guard.shouldConsumeMouseRelease(1));

        // Untackable buttons never latch.
        assertEquals(
                ClickDecision.PASS_TO_CONTAINER, guard.onMouseDown(expanded, 549.0, 110.0, 8));
        assertFalse(guard.shouldConsumeMouseRelease(8));

        // Collapsed chip body is the toggle rect: primary press reaches the chip widget.
        Plan collapsed =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 640, 360, 232, 97, 176, 166, true, true, false);
        assertEquals(
                ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
                guard.onMouseDown(collapsed, 430.0, 105.0, 0));
        assertTrue(guard.shouldConsumeMouseRelease(0));

        guard.reset();
        assertEquals(
                ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
                guard.onMouseDown(expanded, 549.0, 110.0, 0));
        guard.reset();
        assertFalse(guard.shouldConsumeMouseRelease(0));
    }

    @Test
    void guardNullOrHiddenDownClearsPreviousLatchForThatButton() {
        Plan expanded =
                VanillaStationChipLayout.solve(
                        StationKind.ANVIL, 640, 360, 232, 97, 176, 166, false, true, false);
        ContainerSideChipInputGuard guard = new ContainerSideChipInputGuard();
        assertEquals(
                ClickDecision.PASS_TO_CHIP_WIDGET_AND_LATCH_RELEASE,
                guard.onMouseDown(expanded, 549.0, 110.0, 0));
        assertEquals(ClickDecision.PASS_TO_CONTAINER, guard.onMouseDown(null, 549.0, 110.0, 0));
        assertFalse(guard.shouldConsumeMouseRelease(0));
    }

    @Test
    void forgeOpenCurrentAnvilRoundTripsThroughProtocolCodec() {
        ForgeAction action = ForgeAction.openCurrentAnvil();
        assertEquals(ForgeAction.Kind.OPEN_CURRENT_ANVIL, action.kind());
        assertEquals(12, action.kind().wireId());
        assertEquals(ForgeAction.Kind.OPEN_CURRENT_ANVIL, ForgeAction.Kind.fromWireId(12));

        byte[] encoded = ForgeProtocolCodec.encodeAction(action);
        assertTrue(ForgeProtocolCodec.decodeAction(encoded).isPresent());
        assertEquals(action, ForgeProtocolCodec.decodeAction(encoded).orElseThrow());
    }

    private static void assertLayoutInvariants(
            Plan plan, int screenW, int screenH, int containerX, int containerY, int containerW, int containerH) {
        Rect container = new Rect(containerX, containerY, containerW, containerH);
        if (!plan.panelRect().isEmpty()) {
            assertInsideScreenMargin(plan.panelRect(), screenW, screenH);
            assertFalse(plan.panelRect().intersects(container), "panel overlaps container");
            assertInside(plan.panelRect(), plan.toggleRect());
            assertInside(plan.panelRect(), plan.ctaRect());
            assertFalse(plan.toggleRect().intersects(plan.ctaRect()), "toggle overlaps cta");
        } else if (!plan.toggleRect().isEmpty()) {
            assertInsideScreenMargin(plan.toggleRect(), screenW, screenH);
            assertFalse(plan.toggleRect().intersects(container), "chip overlaps container");
        } else {
            assertEquals(Mode.HIDDEN, plan.mode());
        }
    }

    private static void assertInsideScreenMargin(Rect rect, int screenW, int screenH) {
        assertTrue(rect.x() >= 4, "left margin violated: " + rect);
        assertTrue(rect.y() >= 4, "top margin violated: " + rect);
        assertTrue(rect.right() <= screenW - 4, "right margin violated: " + rect);
        assertTrue(rect.bottom() <= screenH - 4, "bottom margin violated: " + rect);
    }

    private static void assertInside(Rect outer, Rect inner) {
        assertTrue(
                inner.x() >= outer.x()
                        && inner.y() >= outer.y()
                        && inner.right() <= outer.right()
                        && inner.bottom() <= outer.bottom(),
                inner + " not inside " + outer);
    }
}
