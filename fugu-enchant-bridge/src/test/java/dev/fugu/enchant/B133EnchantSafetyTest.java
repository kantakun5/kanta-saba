package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.junit.jupiter.api.Test;

/** B-133 Lane 2: Protection Lv2048 / Thorns Lv2048 / Binding 1/4 / Milk cleanse / Vanishing. */
final class B133EnchantSafetyTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private static EnchantBridgeConfig config() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.protection", 2048);
        yaml.set("soft-caps.enchants.fire_protection", 2048);
        yaml.set("soft-caps.enchants.blast_protection", 2048);
        yaml.set("soft-caps.enchants.projectile_protection", 2048);
        yaml.set("soft-caps.enchants.feather_falling", 2048);
        yaml.set("soft-caps.enchants.thorns", 2048);
        yaml.set("protection-invincible-level", 2048);
        yaml.set("thorns-reflect-percent-below-max", 80.0);
        yaml.set("thorns-reflect-percent-at-max", 500.0);
        yaml.set("thorns-instant-kill-at-cap", true);
        return new EnchantBridgeConfig(yaml);
    }

    // ── Protection ────────────────────────────────────────────────────────

    @Test
    void oneLv2048ProtectionPieceIsInvincible() {
        EnchantBridgeConfig cfg = config();
        int total =
                ArmorEnchantListener.enchantTrueLevelTotal(
                        new int[] {2048, 0, 0, 0}, 0, 0, 0, cfg.softCapKey("protection"));
        assertEquals(2048, total, "Lv2048 must not be reduced by vanilla-store subtraction");
        double ratio = cfg.protectionReductionRatio(total, cfg.protectionInvincibleLevel());
        assertEquals(1.0, ratio, 1e-12);
        assertEquals(0.0, ArmorEnchantListener.reducedDamage(7.0, ratio), 1e-12);
        assertEquals(0.0, ArmorEnchantListener.reducedDamage(1024.0, ratio), 1e-12);
    }

    @Test
    void protectionLevelsAccumulateAcrossSlots() {
        EnchantBridgeConfig cfg = config();
        int total =
                ArmorEnchantListener.enchantTrueLevelTotal(
                        new int[] {512, 512, 512, 512}, 0, 0, 0, cfg.softCapKey("protection"));
        assertEquals(2048, total);
        assertEquals(
                1.0,
                cfg.protectionReductionRatio(total, cfg.protectionInvincibleLevel()),
                1e-12);
    }

    @Test
    void lv40ProtectionIsAboutTwoPercentNotInvincible() {
        EnchantBridgeConfig cfg = config();
        int total =
                ArmorEnchantListener.enchantTrueLevelTotal(
                        new int[] {40, 0, 0, 0}, 0, 0, 0, cfg.softCapKey("protection"));
        assertEquals(40, total);
        double ratio = cfg.protectionReductionRatio(total, cfg.protectionInvincibleLevel());
        assertEquals(40.0 / 2048.0, ratio, 1e-12);
        assertTrue(ratio < 0.02, "Lv40 must stay below 2% reduction, was " + ratio);
        assertEquals(20.0 * (1.0 - ratio), ArmorEnchantListener.reducedDamage(20.0, ratio), 1e-9);
        assertTrue(ArmorEnchantListener.reducedDamage(20.0, ratio) > 19.0);
    }

    @Test
    void vanillaProtectionFourSetBarelyAddsOnTopOfVanilla() {
        EnchantBridgeConfig cfg = config();
        int total =
                ArmorEnchantListener.enchantTrueLevelTotal(
                        new int[] {4, 4, 4, 4}, 0, 0, 0, cfg.softCapKey("protection"));
        assertEquals(16, total);
        double ratio = cfg.protectionReductionRatio(total, cfg.protectionInvincibleLevel());
        assertEquals(16.0 / 2048.0, ratio, 1e-12);
        assertTrue(ratio < 0.01);
    }

    @Test
    void protectionFamilySelectsMatchingCause() {
        assertTrue(ArmorEnchantListener.isFallCause(EntityDamageEvent.DamageCause.FALL));
        assertFalse(ArmorEnchantListener.isFallCause(EntityDamageEvent.DamageCause.FIRE));
        assertTrue(ArmorEnchantListener.isFireCause(EntityDamageEvent.DamageCause.FIRE_TICK));
        assertTrue(ArmorEnchantListener.isFireCause(EntityDamageEvent.DamageCause.LAVA));
        assertTrue(
                ArmorEnchantListener.isBlastCause(
                        EntityDamageEvent.DamageCause.ENTITY_EXPLOSION));
        assertTrue(
                ArmorEnchantListener.isBlastCause(
                        EntityDamageEvent.DamageCause.BLOCK_EXPLOSION));
        assertTrue(
                ArmorEnchantListener.isProjectileCause(
                        EntityDamageEvent.DamageCause.PROJECTILE));
        assertFalse(
                ArmorEnchantListener.isProjectileCause(
                        EntityDamageEvent.DamageCause.ENTITY_ATTACK));
    }

    @Test
    void fireAndBlastUtilityReductionStayIntact() {
        EnchantBridgeConfig cfg = config();
        assertEquals(1024, cfg.fireBurnReduceTicks(2048));
        assertEquals(1024.0, cfg.blastKnockbackReduce(2048), 1e-9);
    }

    @Test
    void defenseLoreShowsPercentInsteadOfFlatCut() {
        EnchantBridgeConfig cfg = config();
        List<String> lines = plain("fire_protection", 40, cfg);
        assertTrue(lines.stream().anyMatch(s -> s.contains("炎−1.95%/燃焼−20t")), lines.toString());
        List<String> max = plain("protection", 2048, cfg);
        assertTrue(max.stream().anyMatch(s -> s.contains("無敵")), max.toString());
    }

    // ── Thorns ────────────────────────────────────────────────────────────

    @Test
    void oneLv2048ThornsPieceHitsCapAndInstaKills() {
        EnchantBridgeConfig cfg = config();
        int softCap = cfg.softCapKey("thorns");
        int soft =
                EnchantHands.soft(
                        ArmorEnchantListener.enchantTrueLevelTotal(
                                new int[] {2048, 0, 0, 0}, 0, 0, 0, softCap),
                        softCap);
        assertEquals(2048, soft, "must be 2048, not 2048 - vanilla 3");
        assertTrue(cfg.thornsIsInstantKill(soft, softCap));

        double lethal = 20.0 + 4.0 + 1000.0;
        double reflect = Math.max(lethal, cfg.thornsReflectDamage(soft, softCap, 1.0));
        assertEquals(1024.0, reflect, 1e-9);
    }

    @Test
    void lv1000ThornsDoesNotInstaKill() {
        EnchantBridgeConfig cfg = config();
        int softCap = cfg.softCapKey("thorns");
        int soft =
                EnchantHands.soft(
                        ArmorEnchantListener.enchantTrueLevelTotal(
                                new int[] {1000, 0, 0, 0}, 0, 0, 0, softCap),
                        softCap);
        assertEquals(1000, soft);
        assertFalse(cfg.thornsIsInstantKill(soft, softCap));
        assertEquals(80.0 * 1000.0 / 2048.0, cfg.thornsReflectPercent(soft, softCap), 1e-9);
        assertEquals(
                20.0 * (80.0 * 1000.0 / 2048.0) / 100.0,
                cfg.thornsReflectDamage(soft, softCap, 20.0),
                1e-9);
    }

    @Test
    void thornsSoftCapsAtCapWhenMultiplePiecesExceedIt() {
        EnchantBridgeConfig cfg = config();
        int softCap = cfg.softCapKey("thorns");
        int soft =
                EnchantHands.soft(
                        ArmorEnchantListener.enchantTrueLevelTotal(
                                new int[] {2048, 2048, 2048, 2048}, 0, 0, 0, softCap),
                        softCap);
        assertEquals(2048, soft);
        assertTrue(cfg.thornsIsInstantKill(soft, softCap));
    }

    @Test
    void thornsInstantKillFlagCanBeDisabled() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.thorns", 2048);
        yaml.set("thorns-instant-kill-at-cap", false);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertFalse(cfg.thornsInstantKillAtCap());
        assertFalse(cfg.thornsIsInstantKill(2048, 2048));
        assertEquals(500.0, cfg.thornsReflectPercent(2048, 2048), 1e-9);
    }

    @Test
    void thornsLoreShowsInstantKillAtCapAndPercentBelow() {
        EnchantBridgeConfig cfg = config();
        List<String> cap = plain("thorns", 2048, cfg);
        assertTrue(cap.stream().anyMatch(s -> s.contains("反射即死")), cap.toString());
        List<String> mid = plain("thorns", 1024, cfg);
        assertTrue(mid.stream().anyMatch(s -> s.contains("反射40%")), mid.toString());
    }

    // ── Thorns real handler (P1-02 / P2-06) ───────────────────────────────

    @Test
    void thornsBelowCapNeverKillsLowHpAttacker() {
        ArmorEnchantListener listener = new ArmorEnchantListener(thornsConfig(), null);
        List<Double> atOneHp = new ArrayList<>();
        listener.onThorns(
                attacker(1.0, 0.0, atOneHp, null),
                null,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                20.0,
                2047,
                2048,
                5);
        assertTrue(atOneHp.isEmpty(), "Lv2047 must not damage a 1 HP attacker: " + atOneHp);

        List<Double> atTenHp = new ArrayList<>();
        listener.onThorns(
                attacker(10.0, 0.0, atTenHp, null),
                null,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                20.0,
                2047,
                2048,
                5);
        assertEquals(1, atTenHp.size());
        assertEquals(9.0, atTenHp.get(0), 1e-9);
    }

    @Test
    void thornsBelowCapClampsRawReflectToLeaveOneHp() {
        EnchantBridgeConfig cfg = thornsConfig();
        double raw = cfg.thornsReflectDamage(2047, 2048, 20.0);
        assertTrue(raw > 15.0, "raw=" + raw);
        assertEquals(
                0.0,
                ArmorEnchantListener.computeThornsDamage(2047, 2048, 20.0, 1.0, 0.0, cfg),
                1e-9);
        assertEquals(
                9.0,
                ArmorEnchantListener.computeThornsDamage(2047, 2048, 20.0, 10.0, 0.0, cfg),
                1e-9);
        assertEquals(
                Math.min(raw, 19.0),
                ArmorEnchantListener.computeThornsDamage(2047, 2048, 20.0, 20.0, 0.0, cfg),
                1e-9);
    }

    @Test
    void thornsAtCapDealsLethalDamage() {
        List<Double> calls = new ArrayList<>();
        new ArmorEnchantListener(thornsConfig(), null)
                .onThorns(
                        attacker(20.0, 0.0, calls, null),
                        null,
                        EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                        20.0,
                        2048,
                        2048,
                        5);
        assertEquals(1, calls.size());
        assertTrue(calls.get(0) >= 1020.0, "lethal damage was " + calls.get(0));
        assertEquals(
                1020.0,
                ArmorEnchantListener.computeThornsDamage(
                        2048, 2048, 20.0, 20.0, 0.0, thornsConfig()),
                1e-9);
    }

    @Test
    void thornsHandlerIgnoresThornsCause() {
        List<Double> calls = new ArrayList<>();
        new ArmorEnchantListener(thornsConfig(), null)
                .onThorns(
                        attacker(20.0, 0.0, calls, null),
                        null,
                        EntityDamageEvent.DamageCause.THORNS,
                        20.0,
                        2047,
                        2048,
                        5);
        assertTrue(calls.isEmpty(), "THORNS cause must not recurse: " + calls);
    }

    @Test
    void thornsResetsRecursionGuardAfterDamageThrows() {
        ArmorEnchantListener listener = new ArmorEnchantListener(thornsConfig(), null);
        List<Double> thrown = new ArrayList<>();
        assertThrows(
                IllegalStateException.class,
                () ->
                        listener.onThorns(
                                attacker(10.0, 0.0, thrown, new IllegalStateException("boom")),
                                null,
                                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                                20.0,
                                2047,
                                2048,
                                5));
        assertEquals(1, thrown.size());

        List<Double> next = new ArrayList<>();
        listener.onThorns(
                attacker(10.0, 0.0, next, null),
                null,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                20.0,
                2047,
                2048,
                5);
        assertEquals(1, next.size(), "IN_THORNS must be reset by finally");
        assertEquals(9.0, next.get(0), 1e-9);
    }

    @Test
    void thornsHandlerRunsAtHighPriority() throws Exception {
        EventHandler ann =
                ArmorEnchantListener.class
                        .getMethod("onThorns", EntityDamageByEntityEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, ann.priority());
        assertTrue(ann.ignoreCancelled());
    }

    // ── Binding 1/4 ───────────────────────────────────────────────────────

    @Test
    void bindingDeathsAreQuarterOfLevel() {
        assertEquals(1, BindingDeaths.deathsRequired(1));
        assertEquals(1, BindingDeaths.deathsRequired(7));
        assertEquals(2, BindingDeaths.deathsRequired(8));
        assertEquals(10, BindingDeaths.deathsRequired(40));
        assertEquals(512, BindingDeaths.deathsRequired(2048));
        assertEquals(0, BindingDeaths.deathsRequired(0));
    }

    // ── Milk cleanse ──────────────────────────────────────────────────────

    @Test
    void milkCleanseMessageIsJapaneseAndCountsTypes() {
        assertEquals(
                "牛乳を飲んで、食べ物・ポーションのエンチャント効果を解除しました（2 種）",
                ConsumedEnchantListener.milkCleanseMessage(2));
    }

    @Test
    void consumedClearIsNullSafe() {
        assertEquals(0, ConsumedEnchantStore.clearReturningCount(null));
        ConsumedEnchantStore.clear(null);
    }

    // ── Vanishing priority ────────────────────────────────────────────────

    @Test
    void vanishingDeathRunsAtHighBeforeDeathKeepMonitor() throws Exception {
        EventHandler ann =
                VanishingCurseListener.class
                        .getMethod("onDeath", PlayerDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, ann.priority());
        assertTrue(ann.ignoreCancelled());
    }

    private static List<String> plain(String key, int level, EnchantBridgeConfig cfg) {
        return EnchantStatLore.buildForKey(key, level, cfg).stream().map(PLAIN::serialize).toList();
    }

    private static EnchantBridgeConfig thornsConfig() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.thorns", 2048);
        yaml.set("thorns-reflect-percent-below-max", 80.0);
        yaml.set("thorns-reflect-percent-at-max", 500.0);
        yaml.set("thorns-instant-kill-at-cap", true);
        yaml.set("thorns-chance-per-piece", 1.0);
        return new EnchantBridgeConfig(yaml);
    }

    /** Proxy attacker: records {@code damage(...)} calls and can throw to test the finally reset. */
    private static LivingEntity attacker(
            double health,
            double absorption,
            List<Double> damageCalls,
            RuntimeException failure) {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getHealth":
                            return health;
                        case "getAbsorptionAmount":
                            return absorption;
                        case "damage":
                            damageCalls.add(((Number) args[0]).doubleValue());
                            if (failure != null) {
                                throw failure;
                            }
                            return null;
                        case "toString":
                            return "FakeAttacker";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            return defaultValue(method.getReturnType());
                    }
                };
        return (LivingEntity)
                Proxy.newProxyInstance(
                        B133EnchantSafetyTest.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return (char) 0;
        }
        return null;
    }
}
