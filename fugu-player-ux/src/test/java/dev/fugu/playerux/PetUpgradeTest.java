package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

final class PetUpgradeTest {
    @Test
    void petUpgradeMathCoversAllSixTracksAndCosts() {
        assertEquals(0.0d, PetUpgradeMath.attackBonus(0, 1.5d), 1e-9);
        assertEquals(22.5d, PetUpgradeMath.attackBonus(15, 1.5d), 1e-9);

        assertEquals(0.0d, PetUpgradeMath.healthBonus(0, 6.0d), 1e-9);
        assertEquals(90.0d, PetUpgradeMath.healthBonus(15, 6.0d), 1e-9);

        assertEquals(0.0d, PetUpgradeMath.defenseReductionPercent(0, 4.0d), 1e-9);
        assertEquals(40.0d, PetUpgradeMath.defenseReductionPercent(10, 4.0d), 1e-9);
        assertEquals(60.0d, PetUpgradeMath.applyDefenseReduction(100.0d, 10, 4.0d), 1e-9);
        assertEquals(90.0d, PetUpgradeMath.defenseReductionPercent(30, 4.0d), 1e-9);

        assertEquals(0.0d, PetUpgradeMath.speedScalar(0, 0.05d), 1e-9);
        assertEquals(0.5d, PetUpgradeMath.speedScalar(10, 0.05d), 1e-9);

        assertEquals(0.0d, PetUpgradeMath.regenPerCycle(0, 0.5d), 1e-9);
        assertEquals(5.0d, PetUpgradeMath.regenPerCycle(10, 0.5d), 1e-9);

        assertEquals(0.0d, PetUpgradeMath.pickupRadius(0, 3.0d, 1.5d), 1e-9);
        assertEquals(3.0d, PetUpgradeMath.pickupRadius(1, 3.0d, 1.5d), 1e-9);
        assertEquals(4.5d, PetUpgradeMath.pickupRadius(2, 3.0d, 1.5d), 1e-9);
        assertEquals(16.5d, PetUpgradeMath.pickupRadius(10, 3.0d, 1.5d), 1e-9);

        assertEquals(30_000L, PetUpgradeMath.upgradeCostMinor(30_000L, 1.35d, 0));
        assertEquals(40_500L, PetUpgradeMath.upgradeCostMinor(30_000L, 1.35d, 1));
    }

    @Test
    void configParsesPetUpgradesAndWeaponEnchantCap() throws Exception {
        try (InputStream in = PetUpgradeConfig.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            PetGearSettings gear = PetGearSettings.from(yaml.getConfigurationSection("pet-gear"));
            assertEquals(20, gear.weaponEnchantLevelCap());

            PetUpgradeConfig cfg = PetUpgradeConfig.from(yaml.getConfigurationSection("pet-upgrades"));
            assertEquals(15, cfg.maxLevel(PetUpgradeType.ATTACK));
            assertEquals(15, cfg.maxLevel(PetUpgradeType.HEALTH));
            assertEquals(10, cfg.maxLevel(PetUpgradeType.DEFENSE));
            assertEquals(10, cfg.maxLevel(PetUpgradeType.SPEED));
            assertEquals(10, cfg.maxLevel(PetUpgradeType.REGEN));
            assertEquals(10, cfg.maxLevel(PetUpgradeType.PICKUP));
            assertEquals(22.5d, cfg.attackBonus(99), 1e-9);
            assertEquals(90.0d, cfg.healthBonus(99), 1e-9);
            assertEquals(16.5d, cfg.pickupRadius(99), 1e-9);
        }
        assertEquals(20, PetGearItems.capEnchantLevel(255, 20));
        assertEquals(5, PetGearItems.capEnchantLevel(5, 20));
        assertEquals(255, PetGearItems.capEnchantLevel(255, 0));
        assertEquals(0, PetGearItems.capEnchantLevel(0, 20));
    }

    @Test
    void petUpgradeStorePersistsPdcAndSyncsAttributesIdempotently() {
        PetUpgradeStore store = new PetUpgradeStore(null, PetUpgradeConfig.defaults());
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                PetUpgradeTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (p, m, a) -> switch (m.getName()) {
                    case "get" -> pdcMap.get(a[0]);
                    case "set" -> {
                        pdcMap.put((NamespacedKey) a[0], a[2]);
                        yield null;
                    }
                    case "remove" -> {
                        pdcMap.remove(a[0]);
                        yield null;
                    }
                    case "has" -> pdcMap.containsKey(a[0]);
                    default -> null;
                });

        Map<NamespacedKey, AttributeModifier> healthMods = new LinkedHashMap<>();
        Map<NamespacedKey, AttributeModifier> speedMods = new LinkedHashMap<>();
        AttributeInstance healthAttr = fakeAttribute(20.0d, healthMods);
        AttributeInstance speedAttr = fakeAttribute(0.3d, speedMods);
        final double[] currentHp = {10.0d};
        LivingEntity pet = (LivingEntity) Proxy.newProxyInstance(
                PetUpgradeTest.class.getClassLoader(),
                new Class<?>[] {LivingEntity.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getPersistentDataContainer" -> pdc;
                    case "getAttribute" -> {
                        if (a[0] == null) yield null;
                        if (a[0].equals(Attribute.MAX_HEALTH)) yield healthAttr;
                        if (a[0].equals(Attribute.MOVEMENT_SPEED)) yield speedAttr;
                        yield null;
                    }
                    case "getHealth" -> currentHp[0];
                    case "setHealth" -> {
                        currentHp[0] = (Double) a[0];
                        yield null;
                    }
                    default -> defaultValue(m.getReturnType());
                });

        assertTrue(store.isPickupEnabled(pet));
        store.setPickupEnabled(pet, false);
        assertFalse(store.isPickupEnabled(pet));
        store.setPickupEnabled(pet, true);
        assertTrue(store.isPickupEnabled(pet));

        store.setLevel(pet, PetUpgradeType.HEALTH, 5);
        store.setLevel(pet, PetUpgradeType.SPEED, 4);
        store.applyAttributes(pet, true);
        store.applyAttributes(pet, false); // idempotent re-sync must not duplicate modifier

        assertEquals(1, healthMods.size());
        assertEquals(30.0d, healthMods.get(PetUpgradeStore.HEALTH_MODIFIER_KEY).getAmount(), 1e-9);
        assertEquals(50.0d, currentHp[0], 1e-9);
        assertEquals(1, speedMods.size());
        assertEquals(0.20d, speedMods.get(PetUpgradeStore.SPEED_MODIFIER_KEY).getAmount(), 1e-9);
    }

    private static AttributeInstance fakeAttribute(double baseValue, Map<NamespacedKey, AttributeModifier> mods) {
        return (AttributeInstance) Proxy.newProxyInstance(
                PetUpgradeTest.class.getClassLoader(),
                new Class<?>[] {AttributeInstance.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getModifier" -> mods.get(a[0]);
                    case "removeModifier" -> {
                        if (a[0] instanceof AttributeModifier mod) {
                            mods.remove(mod.getKey());
                        } else if (a[0] instanceof NamespacedKey key) {
                            mods.remove(key);
                        }
                        yield null;
                    }
                    case "addModifier" -> {
                        AttributeModifier mod = (AttributeModifier) a[0];
                        mods.put(mod.getKey(), mod);
                        yield null;
                    }
                    case "getValue" -> {
                        double total = baseValue;
                        for (AttributeModifier mod : mods.values()) {
                            if (mod.getOperation() == AttributeModifier.Operation.ADD_NUMBER) {
                                total += mod.getAmount();
                            }
                        }
                        yield total;
                    }
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0d;
        return null;
    }
}
