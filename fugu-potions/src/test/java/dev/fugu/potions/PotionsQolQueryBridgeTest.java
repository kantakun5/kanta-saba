package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.potions.alchemy.AlchemyCauldronManager;
import dev.fugu.potions.alchemy.AlchemyCauldronStore;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry;
import dev.fugu.potions.alchemy.AlchemyHost;
import dev.fugu.potions.alchemy.AlchemyProgressStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PotionsQolQueryBridgeTest {

    @Test
    void metadataContract() {
        PotionsQolQueryBridge bridge = new PotionsQolQueryBridge(null, null);
        assertEquals("fugu-potions-qol", bridge.providerId());
        assertEquals("FuguPotions", bridge.pluginName());
        assertFalse(bridge.isReady());
        assertEquals(0L, bridge.loadGeneration());
        assertTrue(bridge.registrationGeneration() >= 1L);
        bridge.markRegistered();
        assertTrue(bridge.registrationGeneration() >= 2L);
    }

    @Test
    void notReadyBridgeFailsClosedToUnknown() {
        PotionsQolQueryBridge bridge = new PotionsQolQueryBridge(null, null);
        BlockOwnershipQueryResult block =
                bridge.queryBlock(UUID.randomUUID(), 0, 64, 0);
        assertNotNull(block);
        assertEquals(OwnershipKind.UNKNOWN, block.kind());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryEntity(UUID.randomUUID(), UUID.randomUUID()).kind());
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, UUID.randomUUID()));
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(UUID.randomUUID(), null));
        assertEquals(
                RetaliationExposure.UNKNOWN,
                bridge.inspectDamageRetaliation(UUID.randomUUID()));
    }

    @Test
    void corruptCauldronStoreDegradesBridgeToUnknown(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        Files.writeString(file, ":::not: [valid: yaml", StandardCharsets.UTF_8);
        Logger log = Logger.getLogger("PotionsQolQueryBridgeTest");
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, log);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());
        assertNull(
                store.put(
                        "world", 0, 64, 0, AlchemyFurnaceGeometry.Facing.SOUTH, UUID.randomUUID()),
                "put must be suppressed while the store is degraded");

        AlchemyCauldronManager manager =
                new AlchemyCauldronManager(
                        stubHost(), new AlchemyProgressStore(dir.resolve("prog.yml"), log), store);
        assertFalse(manager.isLoadedSuccessfully());
        assertEquals(0L, manager.loadGeneration());

        PotionsQolQueryBridge bridge = new PotionsQolQueryBridge(null, manager);
        assertFalse(bridge.isReady());
        assertEquals(0L, bridge.loadGeneration());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryBlock(UUID.randomUUID(), 0, 64, 0).kind());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryEntity(UUID.randomUUID(), UUID.randomUUID()).kind());
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, UUID.randomUUID()));
        store.shutdown();
    }

    @Test
    void absentCauldronStoreLoadsReady(@TempDir Path dir) {
        Logger log = Logger.getLogger("PotionsQolQueryBridgeTest");
        AlchemyCauldronStore store =
                new AlchemyCauldronStore(dir.resolve("alchemy-cauldrons.yml"), log);
        store.load();
        assertTrue(store.isLoadedSuccessfully());
        assertEquals(1L, store.loadGeneration());

        AlchemyCauldronManager manager =
                new AlchemyCauldronManager(
                        stubHost(), new AlchemyProgressStore(dir.resolve("prog.yml"), log), store);
        PotionsQolQueryBridge bridge = new PotionsQolQueryBridge(null, manager);
        assertTrue(bridge.isReady());
        assertEquals(1L, bridge.loadGeneration());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryBlock(UUID.randomUUID(), 0, 64, 0).kind(),
                "world not loaded in unit test environment");
        store.shutdown();
    }

    private static AlchemyHost stubHost() {
        return new AlchemyHost() {
            @Override
            public JavaPlugin plugin() {
                return null;
            }

            @Override
            public PotionItems items() {
                return null;
            }

            @Override
            public PotionTuning tuning() {
                return null;
            }

            @Override
            public ItemStack createFuguPotion(PotionKind kind, int count, boolean concentrated) {
                return null;
            }

            @Override
            public PotionKind kindOf(ItemStack stack) {
                return null;
            }

            @Override
            public boolean isConcentrated(ItemStack stack) {
                return false;
            }

            @Override
            public ItemStack createCauldronItem(int count) {
                return null;
            }

            @Override
            public boolean isAlchemyCauldronItem(ItemStack stack) {
                return false;
            }

            @Override
            public boolean blocksVanillaModifier(boolean fuguPotion, String ingredientMaterial) {
                return false;
            }

            @Override
            public boolean isKindEnabled(PotionKind kind) {
                return false;
            }

            @Override
            public long shopPrice(PotionKind kind) {
                return 0L;
            }

            @Override
            public void drink(Player player, PotionKind kind, boolean concentrated) {
            }

            @Override
            public List<PotionKind> discardAll(Player player) {
                return List.of();
            }

            @Override
            public boolean clearKind(Player player, PotionKind kind) {
                return false;
            }

            @Override
            public Map<PotionKind, Long> activeRemainingMillis(Player player) {
                return Map.of();
            }

            @Override
            public Component chatComponent(String text) {
                return Component.text(text);
            }

            @Override
            public boolean grantCompletionReward(
                    UUID playerId,
                    String playerName,
                    Consumer<Boolean> onConfirmedAnyThread,
                    Consumer<Boolean> onGrantedMain,
                    Runnable onFailedMain) {
                return false;
            }
        };
    }
}
