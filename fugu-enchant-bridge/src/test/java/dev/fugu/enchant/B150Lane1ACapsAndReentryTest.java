package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.BulkMiningGuard;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.World;
import net.kyori.adventure.text.Component;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.type.Candle;
import org.bukkit.block.data.type.FlowerBed;
import org.bukkit.block.data.type.SeaPickle;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Snow;
import org.bukkit.block.data.type.TurtleEgg;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class B150Lane1ACapsAndReentryTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @AfterEach
    void cleanupGuard() {
        CombatReentryGuard.ACTIVE.clear();
    }

    @Test
    void handsCombineAdditivelyWithoutIntOverflow() {
        assertEquals(4096, EnchantHands.sumHandsLevels(2048, 2048, 0, 2048));
        assertEquals(4097, EnchantHands.sumHandsLevels(2048, 2048, 1, 2048));
        assertEquals(
                Integer.MAX_VALUE,
                EnchantHands.sumHandsLevels(
                        Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(0, EnchantHands.mainOffProduct(null, null, 2048));
        assertEquals(0, EnchantHands.gearPower(null, null, 2048));
    }

    @Test
    void loreFooterAndLoadoutCatalogReflectAdditiveAndMaxModes() {
        String footer = PLAIN.serialize(EnchantStatLore.footerHint(null));
        assertEquals("※ 攻撃・ツールはメイン+オフ合算 / 防御は防具+手合算", footer);
        assertEquals("GEAR_SUM", EnchantLoadoutCatalog.modeNameFor("protection"));
        assertEquals("HANDS_SUM", EnchantLoadoutCatalog.modeNameFor("sharpness"));
        assertEquals("HANDS_SUM", EnchantLoadoutCatalog.modeNameFor("efficiency"));
        assertEquals("HANDS_MAX", EnchantLoadoutCatalog.modeNameFor("lure"));
    }

    @Test
    void bundledConfigAndCodeDefaultsEnforceAllWave1SafetyCaps() throws Exception {
        YamlConfiguration bundled = new YamlConfiguration();
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in, "bundled config.yml must exist on test classpath");
            bundled = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        for (EnchantBridgeConfig cfg :
                List.of(new EnchantBridgeConfig(bundled), new EnchantBridgeConfig(new YamlConfiguration()))) {
            assertEquals(24, cfg.frostWalkerRadiusCap());
            assertEquals(7, cfg.frostWalkerRadius(5));
            assertEquals(24, cfg.frostWalkerRadius(2048));

            assertEquals(8.0, cfg.riptideStrengthCap(), 1e-9);
            assertEquals(3.0, cfg.riptideStrength(3), 1e-9);
            assertEquals(8.0, cfg.riptideStrength(2048), 1e-9);

            assertEquals(15.0, cfg.knockbackCap(), 1e-9);
            assertEquals(2.0, cfg.clampKnockback(0.4 * 5), 1e-9);
            assertEquals(15.0, cfg.clampKnockback(0.4 * 2048), 1e-9);

            assertEquals(8.0, cfg.windBurstUpCap(), 1e-9);
            assertEquals(4.0, cfg.windBurstForwardCap(), 1e-9);
            assertEquals(1.2, cfg.windBurstUp(1), 1e-9);
            assertEquals(8.0, cfg.windBurstUp(2048), 1e-9);
            assertEquals(0.15, cfg.windBurstForward(1), 1e-9);
            assertEquals(4.0, cfg.windBurstForward(2048), 1e-9);

            assertEquals(5.0, cfg.soulSpeedScalarCap(), 1e-9);
            assertEquals(0.405, cfg.soulSpeedScalar(1), 1e-9);
            assertEquals(5.0, cfg.soulSpeedScalar(2048), 1e-9);

            assertEquals(128, cfg.lootingRollsCap());
            assertEquals(64, cfg.lootingRolls(64));
            assertEquals(128, cfg.lootingRolls(4096));

            assertEquals(128, cfg.fortuneRollsCap());
            assertEquals(64, cfg.fortuneRolls(64));
            assertEquals(128, cfg.fortuneRolls(4096));

            assertEquals(0.005, cfg.silkChestProcChanceCap(), 1e-12);
            assertEquals(0.002048, cfg.silkChestProcChance(2048), 1e-12);
            assertEquals(0.005, cfg.silkChestProcChance(10000), 1e-12);

            assertEquals(48, cfg.aquaTunnelMaxBreaks());
        }
    }

    @Test
    void statLoreUsesCappedWindBurstRiptideAndSilkChestValues() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.wind_burst", 2048);
        yaml.set("soft-caps.enchants.riptide", 2048);
        yaml.set("soft-caps.enchants.silk_touch", 10000);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        assertEquals("浮上8/前4", EnchantStatLore.effectOnly("wind_burst", 2048, cfg));
        assertEquals("推進8.0", EnchantStatLore.effectOnly("riptide", 2048, cfg));
        assertEquals("Silk/宝箱0.500%", EnchantStatLore.effectOnly("silk_touch", 10000, cfg));

        yaml.set("soft-caps.enchants.aqua_affinity", 4096);
        EnchantBridgeConfig aquaCfg = new EnchantBridgeConfig(yaml);
        assertEquals("水中+250/奥+48", EnchantStatLore.effectOnly("aqua_affinity", 4096, aquaCfg));
    }

    @Test
    void frostWalkerRadiusNeverOverflowsAtIntMax() {
        YamlConfiguration uncapped = new YamlConfiguration();
        uncapped.set("frost-walker-radius-cap", 0);
        EnchantBridgeConfig uncappedCfg = new EnchantBridgeConfig(uncapped);
        assertEquals(Integer.MAX_VALUE, uncappedCfg.frostWalkerRadius(Integer.MAX_VALUE));

        EnchantBridgeConfig cappedCfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(24, cappedCfg.frostWalkerRadius(Integer.MAX_VALUE));
    }

    @Test
    void sweepingAndPiercingClampPastSoftCap() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(8.0, cfg.sweepingRadius(4096, 2048), 1e-9);
        assertEquals(360.0, cfg.sweepingAngleDegrees(4096, 2048), 1e-9);
        assertEquals(16.0, PiercingBridge.meters(4096, 2048, 16.0), 1e-9);
    }

    @Test
    void bulkMiningGuardPreventsCrossChainingAndClearsCleanly() {
        UUID id = UUID.randomUUID();
        BulkMiningGuard guard = BulkMiningGuard.shared();
        BulkMiningGuard.Lease lease = null;
        try {
            assertFalse(guard.currentLease(null).isPresent());
            assertFalse(guard.currentLease(id).isPresent());
            BulkMiningGuard.AcquireResult parent =
                    guard.tryAcquire(
                            id,
                            "enchant_eff_aoe:" + UUID.randomUUID(),
                            0L,
                            4,
                            Duration.ofSeconds(5));
            assertEquals(BulkMiningGuard.AcquireStatus.ACQUIRED, parent.status());
            lease = parent.lease();
            assertNotNull(lease);
            assertTrue(guard.currentLease(id).isPresent());
            // A derived/nested bulk operation must not start a second expansion.
            BulkMiningGuard.AcquireResult nested =
                    guard.tryAcquire(
                            id,
                            "enchant_aqua_tunnel:" + UUID.randomUUID(),
                            1L,
                            4,
                            Duration.ofSeconds(5));
            assertEquals(BulkMiningGuard.AcquireStatus.ALREADY_ACTIVE, nested.status());
            assertTrue(guard.release(lease));
            assertFalse(guard.currentLease(id).isPresent());
            lease = null;
            BulkMiningGuard.AcquireResult next =
                    guard.tryAcquire(
                            id,
                            "enchant_force_break:" + UUID.randomUUID(),
                            2L,
                            1,
                            Duration.ofSeconds(5));
            assertEquals(BulkMiningGuard.AcquireStatus.ACQUIRED, next.status());
            lease = next.lease();
            assertTrue(guard.release(lease));
            lease = null;
        } finally {
            BulkMiningGuard.Lease leaked = lease;
            if (leaked != null) {
                guard.release(leaked);
            }
            guard.currentLease(id).ifPresent(guard::release);
        }
    }

    @Test
    void combatReentryGuardSharedAcrossAllFourCombatListeners() throws Exception {
        UUID id = UUID.randomUUID();
        assertFalse(CombatReentryGuard.isActive(null));
        assertFalse(CombatReentryGuard.tryEnter(null));
        assertFalse(CombatReentryGuard.isActive(id));
        assertTrue(CombatReentryGuard.tryEnter(id));
        assertTrue(CombatReentryGuard.isActive(id));
        assertFalse(CombatReentryGuard.tryEnter(id));
        CombatReentryGuard.exit(id);
        assertFalse(CombatReentryGuard.isActive(id));

        for (Class<?> listener :
                List.of(
                        CombatEnchantListener.class,
                        ArmorEnchantListener.class,
                        TridentEnchantBridgeListener.class,
                        PiercingReachListener.class,
                        MovementEnchantListener.class,
                        ToolEnchantListener.class)) {
            assertNotNull(
                    listener.getDeclaredMethod("onQuit", PlayerQuitEvent.class)
                            .getAnnotation(EventHandler.class),
                    listener.getSimpleName() + "#onQuit must be @EventHandler");
        }

        Player player =
                proxy(Player.class, (p, m, a) -> "getUniqueId".equals(m.getName()) ? id : null);
        assertTrue(CombatReentryGuard.tryEnter(id));
        new CombatEnchantListener(new EnchantBridgeConfig(new YamlConfiguration()))
                .onQuit(new PlayerQuitEvent(player, Component.empty()));
        assertFalse(CombatReentryGuard.isActive(id));
    }

    @Test
    void fortuneStacksExtraDropsByMaxStackSize() {
        assertEquals(List.of(), ToolEnchantListener.stackChunkSizes(0, 64));
        assertEquals(List.of(64, 64), ToolEnchantListener.stackChunkSizes(128, 64));
        assertEquals(List.of(64, 64, 1), ToolEnchantListener.stackChunkSizes(129, 64));
        assertEquals(List.of(16, 4), ToolEnchantListener.stackChunkSizes(20, 16));
        assertEquals(List.of(1, 1, 1), ToolEnchantListener.stackChunkSizes(3, 1));
    }

    @Test
    void bedrockBreakAllowedOnlyOnNetherCeilingSingleClickAndNeverInAoe() {
        assertTrue(EfficiencyMining.canBreakBedrockAt(World.Environment.NETHER, 123, 2048, 2048));
        assertTrue(EfficiencyMining.canBreakBedrockAt(World.Environment.NETHER, 127, 2048, 2048));
        assertFalse(EfficiencyMining.canBreakBedrockAt(World.Environment.NETHER, 122, 2048, 2048));
        assertFalse(EfficiencyMining.canBreakBedrockAt(World.Environment.NETHER, 0, 2048, 2048));
        assertFalse(EfficiencyMining.canBreakBedrockAt(World.Environment.NORMAL, 127, 2048, 2048));
        assertFalse(EfficiencyMining.canBreakBedrockAt(World.Environment.THE_END, 127, 2048, 2048));
        assertFalse(EfficiencyMining.canBreakBedrockAt(World.Environment.NETHER, 127, 2047, 2048));

        Player player = proxy(Player.class, (p, m, a) -> null);
        Block bedrock =
                proxy(Block.class, (p, m, a) -> "getType".equals(m.getName()) ? Material.BEDROCK : null);
        assertFalse(EfficiencyMining.canAoeBreak(player, bedrock, 2048, 2048));
    }

    @Test
    void silkBridgeBlockExcludesSpecialBlocksDoubleSlabsAndWrongTools() {
        Slab doubleSlab = slabProxy(Slab.Type.DOUBLE);
        Slab singleSlab = slabProxy(Slab.Type.BOTTOM);

        assertTrue(SilkMining.isAllowedSilkBridgeBlock(Material.STONE, null, false, true, 1.5f));
        assertTrue(SilkMining.isAllowedSilkBridgeBlock(Material.OBSIDIAN, null, false, true, 50.0f));
        assertTrue(SilkMining.isAllowedSilkBridgeBlock(Material.OAK_SLAB, singleSlab, false, true, 2.0f));
        assertTrue(SilkMining.isAllowedSilkBridgeBlock(Material.SLIME_BLOCK, null, false, false, 0.0f));

        // Bare hand / wrong tool cannot silk-touch blocks with hardness > 0
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.OBSIDIAN, null, false, false, 50.0f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.DIAMOND_ORE, null, false, false, 3.0f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.ANCIENT_DEBRIS, null, false, false, 30.0f));

        // Tile states, double slabs, unbreakable, and disallowed special blocks
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.CHEST, null, true, true, 2.5f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.OAK_SLAB, doubleSlab, false, true, 2.0f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.STONE, null, false, true, -1.0f));
        for (Material disallowed :
                List.of(
                        Material.BEDROCK,
                        Material.BARRIER,
                        Material.END_PORTAL_FRAME,
                        Material.SPAWNER,
                        Material.TRIAL_SPAWNER,
                        Material.VAULT,
                        Material.BUDDING_AMETHYST,
                        Material.REINFORCED_DEEPSLATE,
                        Material.FARMLAND,
                        Material.DIRT_PATH,
                        Material.INFESTED_STONE,
                        Material.INFESTED_DEEPSLATE,
                        Material.INFESTED_COBBLESTONE,
                        Material.WHEAT,
                        Material.CARROTS,
                        Material.POTATOES,
                        Material.BEETROOTS,
                        Material.NETHER_WART,
                        Material.SEA_PICKLE,
                        Material.PINK_PETALS,
                        Material.TURTLE_EGG,
                        Material.CANDLE,
                        Material.WHITE_CANDLE)) {
            assertFalse(
                    SilkMining.isAllowedSilkBridgeBlock(disallowed, null, false, true, 1.5f),
                    disallowed.name() + " must be excluded from Silk bridge");
        }

        Ageable ageable = proxy(Ageable.class, (p, m, a) -> 0);
        SeaPickle pickle = proxy(SeaPickle.class, (p, m, a) -> 2);
        Candle candle = proxy(Candle.class, (p, m, a) -> 2);
        FlowerBed petals = proxy(FlowerBed.class, (p, m, a) -> 2);
        TurtleEgg egg = proxy(TurtleEgg.class, (p, m, a) -> 2);
        Snow multiSnow = proxy(Snow.class, (p, m, a) -> "getLayers".equals(m.getName()) ? 3 : null);
        Snow singleSnow = proxy(Snow.class, (p, m, a) -> "getLayers".equals(m.getName()) ? 1 : null);

        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.STONE, ageable, false, true, 0.0f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.STONE, pickle, false, true, 0.0f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.STONE, candle, false, true, 0.1f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.STONE, petals, false, true, 0.0f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.STONE, egg, false, true, 0.5f));
        assertFalse(SilkMining.isAllowedSilkBridgeBlock(Material.SNOW, multiSnow, false, true, 0.1f));
        assertTrue(SilkMining.isAllowedSilkBridgeBlock(Material.SNOW, singleSnow, false, true, 0.1f));
    }

    @Test
    void migratesLegacyV1ZeroCapsAndMissingKeysToV2() {
        YamlConfiguration v1 = new YamlConfiguration();
        v1.set("knockback-cap", 0);
        v1.set("frost-walker-radius-cap", 0);
        v1.set("soul-speed-scalar-cap", 0);
        v1.set("looting-rolls-cap", 0);
        v1.set("fortune-rolls-cap", 0);

        assertTrue(EnchantConfigMigration.migrateIfNeeded(v1));
        assertEquals(EnchantConfigMigration.CURRENT_VERSION, v1.getInt("config-version"));
        assertEquals(15.0, v1.getDouble("knockback-cap"), 1e-9);
        assertEquals(24, v1.getInt("frost-walker-radius-cap"));
        assertEquals(5.0, v1.getDouble("soul-speed-scalar-cap"), 1e-9);
        assertEquals(128, v1.getInt("looting-rolls-cap"));
        assertEquals(128, v1.getInt("fortune-rolls-cap"));
        assertEquals(48, v1.getInt("aqua-tunnel-max-breaks"));
        assertEquals(0.005, v1.getDouble("silk-chest-proc-chance-cap"), 1e-12);
        assertEquals(8.0, v1.getDouble("riptide-strength-cap"), 1e-9);
        assertEquals(8.0, v1.getDouble("wind-burst-up-cap"), 1e-9);
        assertEquals(4.0, v1.getDouble("wind-burst-forward-cap"), 1e-9);

        assertFalse(EnchantConfigMigration.migrateIfNeeded(v1));
    }

    @Test
    void migrationPreservesPositiveCustomV1Values() {
        YamlConfiguration v1 = new YamlConfiguration();
        v1.set("knockback-cap", 20.0);
        v1.set("frost-walker-radius-cap", 12);
        v1.set("soul-speed-scalar-cap", 3.5);
        v1.set("looting-rolls-cap", 64);
        v1.set("fortune-rolls-cap", 32);
        v1.set("aqua-tunnel-max-breaks", 16);

        assertTrue(EnchantConfigMigration.migrateIfNeeded(v1));
        assertEquals(EnchantConfigMigration.CURRENT_VERSION, v1.getInt("config-version"));
        assertEquals(20.0, v1.getDouble("knockback-cap"), 1e-9);
        assertEquals(12, v1.getInt("frost-walker-radius-cap"));
        assertEquals(3.5, v1.getDouble("soul-speed-scalar-cap"), 1e-9);
        assertEquals(64, v1.getInt("looting-rolls-cap"));
        assertEquals(32, v1.getInt("fortune-rolls-cap"));
        assertEquals(16, v1.getInt("aqua-tunnel-max-breaks"));
        assertEquals(0.005, v1.getDouble("silk-chest-proc-chance-cap"), 1e-12);
    }

    @Test
    void migrationDoesNotOverwriteExplicitV2Zeros() {
        YamlConfiguration v2 = new YamlConfiguration();
        v2.set("config-version", EnchantConfigMigration.CURRENT_VERSION);
        v2.set("knockback-cap", 0);
        v2.set("frost-walker-radius-cap", 0);
        v2.set("soul-speed-scalar-cap", 0);
        v2.set("looting-rolls-cap", 0);
        v2.set("fortune-rolls-cap", 0);

        assertFalse(EnchantConfigMigration.migrateIfNeeded(v2));
        assertEquals(0.0, v2.getDouble("knockback-cap"), 1e-9);
        assertEquals(0, v2.getInt("frost-walker-radius-cap"));
        assertEquals(0.0, v2.getDouble("soul-speed-scalar-cap"), 1e-9);
        assertEquals(0, v2.getInt("looting-rolls-cap"));
        assertEquals(0, v2.getInt("fortune-rolls-cap"));
    }

    private static Slab slabProxy(Slab.Type type) {
        return proxy(Slab.class, (p, m, a) -> "getType".equals(m.getName()) ? type : null);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> iface, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface}, handler);
    }
}
