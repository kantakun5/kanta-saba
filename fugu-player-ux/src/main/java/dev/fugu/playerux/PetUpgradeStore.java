package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/** Stores per-pet upgrades in entity PDC and syncs health/speed attributes idempotently. */
public final class PetUpgradeStore {
    static final NamespacedKey PICKUP_ENABLED_KEY =
            NamespacedKey.fromString("fugu_player_ux:pet_pickup_enabled");
    static final NamespacedKey HEALTH_MODIFIER_KEY =
            NamespacedKey.fromString("fugu_player_ux:pet_upg_health_mod");
    static final NamespacedKey SPEED_MODIFIER_KEY =
            NamespacedKey.fromString("fugu_player_ux:pet_upg_speed_mod");

    private final PetUpgradeConfig config;
    private final Map<PetUpgradeType, NamespacedKey> levelKeys;

    public PetUpgradeStore(Plugin plugin, PetUpgradeConfig config) {
        this.config = config == null ? PetUpgradeConfig.defaults() : config;
        EnumMap<PetUpgradeType, NamespacedKey> keys = new EnumMap<>(PetUpgradeType.class);
        for (PetUpgradeType type : PetUpgradeType.values()) {
            NamespacedKey key =
                    plugin != null
                            ? new NamespacedKey(plugin, "pet_upg_" + type.id())
                            : NamespacedKey.fromString("fugu_player_ux:pet_upg_" + type.id());
            keys.put(type, key);
        }
        this.levelKeys = Map.copyOf(keys);
    }

    public PetUpgradeConfig config() {
        return config;
    }

    public NamespacedKey keyFor(PetUpgradeType type) {
        return levelKeys.get(type);
    }

    public int level(Entity pet, PetUpgradeType type) {
        if (pet == null || type == null) {
            return 0;
        }
        NamespacedKey key = levelKeys.get(type);
        if (key == null) {
            return 0;
        }
        PersistentDataContainer pdc = pet.getPersistentDataContainer();
        if (pdc == null) {
            return 0;
        }
        Integer raw = pdc.get(key, PersistentDataType.INTEGER);
        if (raw == null || raw <= 0) {
            return 0;
        }
        return config.clampLevel(type, raw);
    }

    public boolean setLevel(Entity pet, PetUpgradeType type, int level) {
        if (pet == null || type == null) {
            return false;
        }
        NamespacedKey key = levelKeys.get(type);
        if (key == null) {
            return false;
        }
        PersistentDataContainer pdc = pet.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        int clamped = config.clampLevel(type, level);
        try {
            if (clamped <= 0) {
                pdc.remove(key);
                return !pdc.has(key, PersistentDataType.INTEGER);
            }
            pdc.set(key, PersistentDataType.INTEGER, clamped);
            Integer stored = pdc.get(key, PersistentDataType.INTEGER);
            return stored != null && stored == clamped;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public boolean isPickupEnabled(Entity pet) {
        if (pet == null || PICKUP_ENABLED_KEY == null) {
            return true;
        }
        PersistentDataContainer pdc = pet.getPersistentDataContainer();
        if (pdc == null) {
            return true;
        }
        Byte flag = pdc.get(PICKUP_ENABLED_KEY, PersistentDataType.BYTE);
        return flag == null || flag != (byte) 0;
    }

    public void setPickupEnabled(Entity pet, boolean enabled) {
        if (pet == null || PICKUP_ENABLED_KEY == null) {
            return;
        }
        PersistentDataContainer pdc = pet.getPersistentDataContainer();
        if (pdc == null) {
            return;
        }
        pdc.set(PICKUP_ENABLED_KEY, PersistentDataType.BYTE, (byte) (enabled ? 1 : 0));
    }

    public boolean hasAnyUpgrade(Entity pet) {
        if (pet == null) {
            return false;
        }
        for (PetUpgradeType type : PetUpgradeType.values()) {
            if (level(pet, type) > 0) {
                return true;
            }
        }
        return false;
    }

    public void applyAttributes(LivingEntity pet) {
        applyAttributes(pet, false);
    }

    public void applyAttributes(LivingEntity pet, boolean healToMax) {
        if (pet == null) {
            return;
        }
        double healthBonus = config.healthBonus(level(pet, PetUpgradeType.HEALTH));
        AttributeInstance healthAttr = pet.getAttribute(Attribute.MAX_HEALTH);
        if (healthAttr != null) {
            syncModifier(healthAttr, HEALTH_MODIFIER_KEY, healthBonus, AttributeModifier.Operation.ADD_NUMBER);
            double maxHp = healthAttr.getValue();
            if (maxHp > 0.0d && (healToMax || pet.getHealth() > maxHp)) {
                pet.setHealth(maxHp);
            }
        }
        double speedScalar = config.speedScalar(level(pet, PetUpgradeType.SPEED));
        AttributeInstance speedAttr = pet.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speedAttr != null) {
            syncModifier(speedAttr, SPEED_MODIFIER_KEY, speedScalar, AttributeModifier.Operation.ADD_SCALAR);
        }
    }

    private static void syncModifier(
            AttributeInstance instance,
            NamespacedKey key,
            double amount,
            AttributeModifier.Operation op) {
        if (instance == null || key == null) {
            return;
        }
        AttributeModifier existing = instance.getModifier(key);
        if (existing != null) {
            instance.removeModifier(existing);
        }
        if (!Double.isFinite(amount) || amount <= 0.0d) {
            return;
        }
        instance.addModifier(new AttributeModifier(key, amount, op, EquipmentSlotGroup.ANY));
    }

    public List<String> summaryLines(Entity pet) {
        if (pet == null) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        int atk = level(pet, PetUpgradeType.ATTACK);
        int hp = level(pet, PetUpgradeType.HEALTH);
        int def = level(pet, PetUpgradeType.DEFENSE);
        int spd = level(pet, PetUpgradeType.SPEED);
        int reg = level(pet, PetUpgradeType.REGEN);
        int pkp = level(pet, PetUpgradeType.PICKUP);
        if (atk > 0) {
            lines.add("強化攻撃: +" + PetNumbers.format(config.attackBonus(atk)) + " (Lv." + atk + ")");
        }
        if (hp > 0) {
            lines.add("強化体力: +" + PetNumbers.format(config.healthBonus(hp)) + " HP (Lv." + hp + ")");
        }
        if (def > 0) {
            lines.add("強化防御: -" + PetNumbers.format(config.defenseReductionPercent(def)) + "% (Lv." + def + ")");
        }
        if (spd > 0) {
            lines.add("強化速度: +" + PetNumbers.format(config.speedScalar(spd) * 100.0d) + "% (Lv." + spd + ")");
        }
        if (reg > 0) {
            lines.add("自動回復: +" + PetNumbers.format(config.regenPerCycle(reg)) + "/2秒 (Lv." + reg + ")");
        }
        if (pkp > 0) {
            String state = isPickupEnabled(pet) ? "ON" : "OFF";
            lines.add("自動拾得: 半径 " + PetNumbers.format(config.pickupRadius(pkp)) + "m [" + state + "] (Lv." + pkp + ")");
        }
        if (lines.isEmpty()) {
            lines.add("強化: なし（隣の「ペット強化」で強化できます）");
        }
        return lines;
    }
}
