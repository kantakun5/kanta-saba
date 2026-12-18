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
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Source/class contract for the blacksmith crafting listener (B-245b
 * Slice 3): a MONITOR/ignoreCancelled=false CraftItemEvent handler
 * restricts to survival players, credits equipment/tool results only via
 * {@code LifeBlacksmithRules} (normal and shift-click counts, the latter
 * also bounded by free storage capacity), re-measures cancelled
 * shift-clicks two ticks later for the inventory delta, and forwards
 * rewards solely through {@code LifeCompanionUiService#recordCraftingActivity}
 * on the DB executor ({@code submitDbTask}) with FINE fail-soft handling.
 * No Bukkit server is started; Paper API classes are only inspected.
 */
class LifeBlacksmithListenerContractTest {

    private static final Path SOURCE =
            Path.of("src/main/java/dev/fugu/life/plugin/LifeBlacksmithListener.java");

    private static final List<String> FORBIDDEN = List.of(
            "CurrencyService", "QuestClaimService", "LifeRuneXpSpi", "dev.fugu.jobs.",
            "BulkMiningGuard", "TreasuryBoostSpi", "FurnaceExtractEvent",
            "consumeIfPlaced", "placed_mining_blocks");

    private static String readSource() throws Exception {
        assertTrue(Files.exists(SOURCE), "missing source: " + SOURCE.toAbsolutePath());
        return Files.readString(SOURCE, StandardCharsets.UTF_8);
    }

    private static String classPool() throws Exception {
        try (InputStream in = LifeBlacksmithListenerContractTest.class.getResourceAsStream(
                "/dev/fugu/life/plugin/LifeBlacksmithListener.class")) {
            assertTrue(in != null, "LifeBlacksmithListener.class missing");
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    void wiresCraftEventSurvivalAndEquipmentRulesOnly() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "CraftItemEvent", "onCraft(CraftItemEvent", "EventPriority.MONITOR",
                "ignoreCancelled = false", "instanceof Player", "getWhoClicked()",
                "GameMode.SURVIVAL", "getInventory().getResult()", "getType().isAir()",
                "LifeBlacksmithRules.actionKeyFor", "isShiftClick()", "getMatrix()",
                "event.isCancelled()", "runTaskLater(plugin,", "countResultInStorage",
                "getStorageContents()", "freeCapacityItems",
                "LifeBlacksmithRules.shiftCraftCount(matrixAmounts, result.getAmount(), freeCapacityItems)",
                "LifeBlacksmithRules.normalCraftCount", "Math.min(delta, 16)",
                "count <= 0")) {
            assertTrue(source.contains(required), "blacksmith listener missing: " + required);
        }
    }

    @Test
    void forwardsRewardsOnlyViaCompanionUiServiceOnDbTaskWithFineFailSoft() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordCraftingActivity",
                "submitDbTask", "Instant.now()", "completedAt", "Level.FINE",
                "db queue saturated")) {
            assertTrue(source.contains(required), "blacksmith listener missing reward wiring: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(source.contains(banned), "blacksmith listener must not reference " + banned);
        }
        String pool = classPool();
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordCraftingActivity",
                "submitDbTask", "CraftItemEvent", "LifeBlacksmithRules", "runTaskLater",
                "shiftCraftCount", "countResultInStorage", "freeCapacityItems")) {
            assertTrue(pool.contains(required), "blacksmith class missing: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(pool.contains(banned), "blacksmith class must not reference " + banned);
        }
    }

    @Test
    void publicApiMatchesPluginWiringContract() throws Exception {
        assertTrue(Listener.class.isAssignableFrom(LifeBlacksmithListener.class),
                "blacksmith listener must implement Listener");
        Constructor<?> ctor = LifeBlacksmithListener.class.getConstructor(
                JavaPlugin.class, LifeCompanionUiService.class, LifePluginRuntime.class,
                Logger.class);
        assertNotNull(ctor);
        Method onCraft = LifeBlacksmithListener.class.getMethod("onCraft", CraftItemEvent.class);
        assertNotNull(onCraft);
        EventHandler handler = onCraft.getAnnotation(EventHandler.class);
        assertNotNull(handler, "onCraft must carry @EventHandler");
        assertEquals(EventPriority.MONITOR, handler.priority());
        assertFalse(handler.ignoreCancelled(), "onCraft must observe cancelled events");
    }
}
