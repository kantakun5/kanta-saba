package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.block.Block;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.placed.LifeContainerLotModel;

/**
 * Source/class contract for the furnace and brewing lot listeners
 * (B-245b Slice 2A + Slice 2B reward connection): required Bukkit events and
 * PDC keys are wired, the forbidden extract event stays absent, automation
 * plus survival-only manual handling is present, and actual hand-claimed
 * counts ({@code claimed > 0}) are forwarded only via
 * {@code LifeCompanionUiService} on the DB executor ({@code submitDbTask}),
 * never through any direct currency/quest/rune linkage. No Bukkit server is
 * started; Paper API classes are only inspected.
 */
class LifeContainerLotListenerContractTest {

    private static final Path FURNACE_SOURCE =
            Path.of("src/main/java/dev/fugu/life/plugin/LifeFurnaceLotListener.java");
    private static final Path BREWING_SOURCE =
            Path.of("src/main/java/dev/fugu/life/plugin/LifeBrewingLotListener.java");

    private static String readSource(Path path) throws Exception {
        assertTrue(Files.exists(path), "missing source: " + path.toAbsolutePath());
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static String classPool(String className) throws Exception {
        try (InputStream in = LifeContainerLotListenerContractTest.class.getResourceAsStream(
                "/dev/fugu/life/plugin/" + className + ".class")) {
            assertTrue(in != null, className + ".class missing");
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    void furnaceListenerWiresClickSmeltAutomationBreakAndPdcWithoutExtractEvent() throws Exception {
        String source = readSource(FURNACE_SOURCE);
        for (String required : List.of(
                "InventoryClickEvent", "FurnaceSmeltEvent", "InventoryMoveItemEvent",
                "BlockBreakEvent", "BlockExplodeEvent", "EntityExplodeEvent",
                "FurnaceInventory", "org.bukkit.block.Furnace",
                "PersistentDataType", "furnace_lot", "furnace_lots",
                "DEFAULT_FURNACE_INPUTS", "runTask", "runTaskLater",
                "pendingClicks", "conflict", "recordManualFurnaceRemoval",
                "invalidateFurnaceAvailable", "invalidateSkippedFurnace",
                "preSnapshotValid", "== (long) preAmount + 1L")) {
            assertTrue(source.contains(required), "furnace listener missing: " + required);
        }
        assertFalse(source.contains("FurnaceExtractEvent"),
                "furnace listener must not reference the extract event");
    }

    @Test
    void brewingListenerWiresClickBrewAutomationBreakAndPdc() throws Exception {
        String source = readSource(BREWING_SOURCE);
        // Paper 26.2 reality: the brewing stand inventory type is BrewerInventory
        for (String required : List.of(
                "InventoryClickEvent", "BrewEvent", "InventoryMoveItemEvent",
                "BlockBreakEvent", "BlockExplodeEvent", "EntityExplodeEvent",
                "BrewerInventory", "org.bukkit.block.BrewingStand", "PersistentDataType",
                "brew_lot", "brew_lots", "runTask", "runTaskLater",
                "pendingClicks", "conflict", "recordManualBrewBottleRemoval",
                "invalidateBrewAvailable", "invalidateSkippedStand")) {
            assertTrue(source.contains(required), "brewing listener missing: " + required);
        }
    }

    @Test
    void listenersStayManualSurvivalOnlyAndRejectAutomation() throws Exception {
        for (Path path : List.of(FURNACE_SOURCE, BREWING_SOURCE)) {
            String source = readSource(path);
            assertTrue(source.contains("GameMode.SURVIVAL"),
                    path + " must restrict handling to survival players");
            assertTrue(source.contains("instanceof Player"),
                    path + " must require a Player actor");
            assertTrue(source.contains("InventoryMoveItemEvent"),
                    path + " must observe automation transfers");
            assertTrue(source.contains("recentAutomationTouches"),
                    path + " must remember automation touches");
            assertTrue(source.contains("Level.FINE"),
                    path + " must fail soft with FINE logging");
        }
    }

    @Test
    void listenersConnectRewardsOnlyViaCompanionUiServiceOnDbTask() throws Exception {
        String furnace = readSource(FURNACE_SOURCE);
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordSmeltingActivity",
                "submitDbTask", "Instant", "completedAt", "claimFurnace", "claimed > 0",
                "findFurnaceLot", "inputKey()")) {
            assertTrue(furnace.contains(required), "furnace listener missing reward wiring: " + required);
        }
        String brewing = readSource(BREWING_SOURCE);
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordBrewingActivity",
                "submitDbTask", "Instant", "completedAt", "claimBrew", "totalClaimed > 0")) {
            assertTrue(brewing.contains(required), "brewing listener missing reward wiring: " + required);
        }
        // Rewards go through the companion UI service only: no direct
        // mining/currency/quest/rune linkage from either lot listener.
        List<String> forbidden = List.of(
                "recordMiningActivity", "CurrencyService",
                "QuestClaimService", "LifeRuneXpSpi", "giveExp", "addExp");
        for (Path path : List.of(FURNACE_SOURCE, BREWING_SOURCE)) {
            String source = readSource(path);
            for (String banned : forbidden) {
                assertFalse(source.contains(banned),
                        path + " must not reference " + banned);
            }
            assertFalse(source.contains("FurnaceExtractEvent"),
                    path + " must not reference the extract event");
        }
        String furnacePool = classPool("LifeFurnaceLotListener");
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordSmeltingActivity",
                "submitDbTask", "furnace_lot", "furnace_lots")) {
            assertTrue(furnacePool.contains(required), "furnace class missing: " + required);
        }
        String brewPool = classPool("LifeBrewingLotListener");
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordBrewingActivity",
                "submitDbTask", "brew_lot", "brew_lots", "brew_rewarded", "stampRewarded")) {
            assertTrue(brewPool.contains(required), "brewing class missing: " + required);
        }
        for (String className : List.of("LifeFurnaceLotListener", "LifeBrewingLotListener")) {
            String pool = classPool(className);
            for (String banned : List.of(
                    "recordMiningActivity", "CurrencyService",
                    "QuestClaimService", "LifeRuneXpSpi", "FurnaceExtractEvent")) {
                assertFalse(pool.contains(banned),
                        className + ".class must not reference " + banned);
            }
        }
    }

    @Test
    void brewingListenerStampsBrewRewardedAndSkipsAlreadyRewardedBottles() throws Exception {
        String brewing = readSource(BREWING_SOURCE);
        for (String required : List.of(
                "brew_rewarded", "new NamespacedKey(\"fugu_life\", \"brew_rewarded\")",
                "PersistentDataType.BYTE", "stampRewarded", "stampedRewardedClone",
                "getContents()", "setItem(", "getItemOnCursor", "setItemOnCursor",
                "preBottleRewarded", "isRewarded")) {
            assertTrue(brewing.contains(required), "brewing listener missing rewarded handling: " + required);
        }
        // Pre-snapshot rewarded flags exclude bottles from the claim loop,
        // and brew completion never re-produces/re-stamps rewarded bottles.
        assertTrue(brewing.contains("pending.preBottleRewarded[slot]"),
                "claim loop must skip already-rewarded pre bottles");
        assertTrue(brewing.contains("if (isRewarded(post))"),
                "brew completion must skip already-rewarded bottles");
        assertTrue(brewing.contains("preBottleRewarded[slot] = isRewarded(preBottles[slot])"),
                "click snapshot must record the pre rewarded flag per bottle slot");
    }

    @Test
    void itemStampsUseExplicitFuguLifeNamespaceWhileLedgersStayPluginDerived() throws Exception {
        String furnace = readSource(FURNACE_SOURCE);
        String brewing = readSource(BREWING_SOURCE);
        assertTrue(furnace.contains("new NamespacedKey(\"fugu_life\", \"furnace_lot\")"),
                "furnace stamp key must use the explicit fugu_life namespace");
        assertTrue(brewing.contains("new NamespacedKey(\"fugu_life\", \"brew_lot\")"),
                "brewing stamp key must use the explicit fugu_life namespace");
        assertTrue(brewing.contains("new NamespacedKey(\"fugu_life\", \"brew_rewarded\")"),
                "brew rewarded key must use the explicit fugu_life namespace");
        for (String source : List.of(furnace, brewing)) {
            assertFalse(source.contains("new NamespacedKey(plugin, ITEM_KEY_NAME)"),
                    "item stamp key must not be plugin-name derived");
            assertTrue(source.contains("new NamespacedKey(plugin, LEDGER_KEY_NAME)"),
                    "chunk ledger key stays plugin-derived (fugulife namespace)");
        }
        assertTrue(classPool("LifeFurnaceLotListener").contains("fugu_life")
                && classPool("LifeFurnaceLotListener").contains("furnace_lot"),
                "furnace class bytes must carry the fugu_life stamp key");
        assertTrue(classPool("LifeBrewingLotListener").contains("fugu_life")
                && classPool("LifeBrewingLotListener").contains("brew_lot"),
                "brewing class bytes must carry the fugu_life stamp key");
    }

    @Test
    void publicApiMatchesPluginWiringContract() throws Exception {
        // Legacy single-argument constructors stay (reward sink = none)...
        Constructor<?> furnaceCtor = LifeFurnaceLotListener.class.getConstructor(JavaPlugin.class);
        assertNotNull(furnaceCtor);
        // ...and the Slice 2B reward-wiring constructors exist alongside.
        Constructor<?> furnaceRewardCtor = LifeFurnaceLotListener.class.getConstructor(
                JavaPlugin.class, LifeCompanionUiService.class, LifePluginRuntime.class, Logger.class);
        assertNotNull(furnaceRewardCtor);
        Method furnaceUnclaimed = LifeFurnaceLotListener.class.getMethod("unclaimedFor", Block.class, UUID.class);
        assertEquals(int.class, furnaceUnclaimed.getReturnType());
        Method furnaceFind = LifeFurnaceLotListener.class.getMethod("findLot", Block.class, UUID.class);
        assertEquals(Optional.class, furnaceFind.getReturnType());

        Constructor<?> brewCtor = LifeBrewingLotListener.class.getConstructor(JavaPlugin.class);
        assertNotNull(brewCtor);
        Constructor<?> brewRewardCtor = LifeBrewingLotListener.class.getConstructor(
                JavaPlugin.class, LifeCompanionUiService.class, LifePluginRuntime.class, Logger.class);
        assertNotNull(brewRewardCtor);
        Method brewUnclaimed = LifeBrewingLotListener.class.getMethod("unclaimedFor", Block.class, UUID.class);
        assertEquals(int.class, brewUnclaimed.getReturnType());
        Method brewFind = LifeBrewingLotListener.class.getMethod("findLot", Block.class, UUID.class);
        assertEquals(Optional.class, brewFind.getReturnType());

        Method furnaceRemoval = LifeContainerLotModel.class.getMethod(
                "recordManualFurnaceRemoval", String.class, String.class, int.class);
        assertEquals(int.class, furnaceRemoval.getReturnType());
        Method available = LifeContainerLotModel.FurnaceLot.class.getMethod("availableInput");
        assertEquals(int.class, available.getReturnType());
        Method brewRemoval = LifeContainerLotModel.class.getMethod(
                "recordManualBrewBottleRemoval", String.class, int.class);
        assertEquals(int.class, brewRemoval.getReturnType());
        Method furnaceInvalidate = LifeContainerLotModel.class.getMethod(
                "invalidateFurnaceAvailable", String.class);
        assertEquals(int.class, furnaceInvalidate.getReturnType());
        Method brewInvalidate = LifeContainerLotModel.class.getMethod(
                "invalidateBrewAvailable", String.class);
        assertEquals(int.class, brewInvalidate.getReturnType());
    }
}
