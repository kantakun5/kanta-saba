package dev.fugu.combat;

import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Applies artifact stats, legacy passives, and 3-tree radial rune modifiers to vanilla attributes. */
public final class PassiveService {
    public static final String QUICK = "hunter_quick";
    public static final String CRIT = "hunter_crit";
    public static final String MARK = "hunter_mark";
    public static final String COMBO = "hunter_combo";
    public static final String RANGED = "hunter_ranged";
    public static final String AGILITY = "hunter_agility";
    public static final String VANGUARD = "hunter_vanguard";
    public static final String BERSERK = "hunter_berserk";
    public static final String SNIPER = "hunter_sniper";
    public static final String BARRAGE = "hunter_barrage";
    public static final String SOUL_FLOW = "hunter_soul_flow";
    public static final String HEAVY_MASTER = "hunter_heavy_master";
    public static final String TRAPPER = "hunter_trapper";
    public static final String SHADOW_STEP = "hunter_shadow_step";
    public static final String PREDATOR = "hunter_predator";
    public static final String KS_DEADEYE = "hunter_ks_deadeye";
    public static final String KS_APEX = "hunter_ks_apex";
    public static final String KS_PHANTOM = "hunter_ks_phantom";

    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final NamespacedKey hasteKey;
    private final NamespacedKey healthKey;
    private final NamespacedKey speedKey;
    private final NamespacedKey reachBaseKey;
    private final NamespacedKey reachSwordKey;
    private final NamespacedKey blockReachKey;
    private final NamespacedKey stepHeightKey;
    private final NamespacedKey knockbackKey;
    private final NamespacedKey miningEffKey;
    private final NamespacedKey waterMoveKey;
    private final NamespacedKey submergedMiningKey;
    private CombatTreeService treeService;
    private CombatModeService modeService;

    public PassiveService(
            JavaPlugin plugin, PlayerCombatStore store, CombatStatsService statsService) {
        this.plugin = plugin;
        this.store = store;
        this.statsService = statsService;
        this.hasteKey = new NamespacedKey(plugin, "combat_haste");
        this.healthKey = new NamespacedKey(plugin, "combat_health");
        this.speedKey = new NamespacedKey(plugin, "combat_speed");
        this.reachBaseKey = new NamespacedKey(plugin, "combat_reach_base");
        this.reachSwordKey = new NamespacedKey(plugin, "combat_reach_sword");
        this.blockReachKey = new NamespacedKey(plugin, "combat_block_reach");
        this.stepHeightKey = new NamespacedKey(plugin, "combat_step_height");
        this.knockbackKey = new NamespacedKey(plugin, "combat_knockback_resist");
        this.miningEffKey = new NamespacedKey(plugin, "combat_mining_efficiency");
        this.waterMoveKey = new NamespacedKey(plugin, "combat_water_movement");
        this.submergedMiningKey = new NamespacedKey(plugin, "combat_submerged_mining");
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setModeService(CombatModeService modeService) {
        this.modeService = modeService;
    }

    public boolean has(Player player, String passiveId) {
        if (player == null || passiveId == null) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        return data.hasPassive(passiveId);
    }

    public static boolean isSword(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        return stack.getType().name().endsWith("_SWORD");
    }

    public static boolean isShovel(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        return stack.getType().name().endsWith("_SHOVEL");
    }

    public void apply(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        CombatStats stats = statsService.stats(player);
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        boolean inCombatMode = modeService == null || modeService.mode(player) == CombatMode.COMBAT;
        boolean quick = data.hasPassive(QUICK);
        boolean vanguard = data.hasPassive(VANGUARD);
        boolean agility = data.hasPassive(AGILITY);
        applyScalar(
                player,
                Attribute.ATTACK_SPEED,
                hasteKey,
                quick ? 0.10 : 0.0);

        double hpScalar =
                stats.maxHealthPercent() / 100.0
                        + (vanguard ? 0.15 : 0.0)
                        + (mods == null ? 0.0 : mods.maxHealthPct() / 100.0);
        AttributeInstance maxHpAttr = player.getAttribute(Attribute.MAX_HEALTH);
        double baseHp = maxHpAttr == null ? 20.0 : Math.max(6.0, maxHpAttr.getBaseValue());
        double minHpScalar = (6.0 / baseHp) - 1.0;
        hpScalar = Math.max(minHpScalar, hpScalar);
        applyScalar(player, Attribute.MAX_HEALTH, healthKey, hpScalar);

        int runeMovePct = mods == null ? 0 : (inCombatMode ? mods.moveSpeedPct() : mods.lifeMoveSpeedPct());
        double speedScalar =
                Math.max(
                        -0.35,
                        stats.moveSpeedPercent() / 100.0
                                + (agility ? 0.08 : 0.0)
                                + runeMovePct / 100.0);
        applyScalar(player, Attribute.MOVEMENT_SPEED, speedKey, speedScalar);

        boolean suppressLegacyMastery = data.hasNonCoreCombatRune();
        double baseReach =
                (suppressLegacyMastery ? 0.0 : CombatPassiveTree.reachBaseBonus(data.passives()))
                        + (mods == null ? 0.0 : Math.min(2.0, Math.max(0.0, mods.reachBonus())));
        double swordReach =
                suppressLegacyMastery
                        ? 0.0
                        : CombatPassiveTree.reachSwordBonus(
                                data.passives(), isSword(player.getInventory().getItemInMainHand()));
        applyNumber(player, Attribute.ENTITY_INTERACTION_RANGE, reachBaseKey, baseReach);
        applyNumber(player, Attribute.ENTITY_INTERACTION_RANGE, reachSwordKey, swordReach);

        double blockReach = mods == null ? 0.0 : Math.min(4.0, Math.max(0.0, mods.lifeBlockReachBonus()));
        applyNumber(player, Attribute.BLOCK_INTERACTION_RANGE, blockReachKey, blockReach);

        double stepHeight = mods == null ? 0.0 : Math.min(1.5, Math.max(0.0, mods.lifeStepHeightBonus()));
        applyNumber(player, Attribute.STEP_HEIGHT, stepHeightKey, stepHeight);

        double kbResist = (mods != null && mods.knockbackResist()) ? 1.0 : 0.0;
        applyNumber(player, Attribute.KNOCKBACK_RESISTANCE, knockbackKey, kbResist);

        boolean holdingShovel = isShovel(player.getInventory().getItemInMainHand());
        int miningPct = 0;
        if (!inCombatMode && mods != null) {
            miningPct = mods.lifeMiningSpeedPct() + (holdingShovel ? mods.lifeDigSpeedPct() : 0);
        }
        double miningEff = miningPct > 0 ? Math.min(15.0, miningPct * 0.08) : 0.0;
        applyNumber(player, Attribute.MINING_EFFICIENCY, miningEffKey, miningEff);

        double swimEff = mods == null ? 0.0 : Math.min(1.0, Math.max(0.0, mods.lifeSwimSpeedPct() / 100.0));
        applyNumber(player, Attribute.WATER_MOVEMENT_EFFICIENCY, waterMoveKey, swimEff);

        double submergedBonus = data.isGlobalRuneEquipped("ks_abyss_diver") ? 0.30 : 0.0;
        applyScalar(player, Attribute.SUBMERGED_MINING_SPEED, submergedMiningKey, submergedBonus);

        AttributeInstance maxHp = player.getAttribute(Attribute.MAX_HEALTH);
        double max = maxHp == null ? 20.0 : Math.max(6.0, maxHp.getValue());
        if (player.getHealth() > max) {
            player.setHealth(max);
        }
    }

    public void clear(Player player) {
        if (player == null) {
            return;
        }
        remove(player, Attribute.ATTACK_SPEED, hasteKey);
        remove(player, Attribute.MAX_HEALTH, healthKey);
        remove(player, Attribute.MOVEMENT_SPEED, speedKey);
        remove(player, Attribute.ENTITY_INTERACTION_RANGE, reachBaseKey);
        remove(player, Attribute.ENTITY_INTERACTION_RANGE, reachSwordKey);
        remove(player, Attribute.BLOCK_INTERACTION_RANGE, blockReachKey);
        remove(player, Attribute.STEP_HEIGHT, stepHeightKey);
        remove(player, Attribute.KNOCKBACK_RESISTANCE, knockbackKey);
        remove(player, Attribute.MINING_EFFICIENCY, miningEffKey);
        remove(player, Attribute.WATER_MOVEMENT_EFFICIENCY, waterMoveKey);
        remove(player, Attribute.SUBMERGED_MINING_SPEED, submergedMiningKey);
    }

    private void applyNumber(Player player, Attribute attribute, NamespacedKey key, double amount) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        instance.removeModifier(key);
        if (amount <= 0.0) {
            return;
        }
        instance.addModifier(
                new AttributeModifier(
                        key, amount, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
    }

    private void applyScalar(Player player, Attribute attribute, NamespacedKey key, double amount) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        instance.removeModifier(key);
        if (Math.abs(amount) < 1.0e-6) {
            return;
        }
        instance.addModifier(
                new AttributeModifier(
                        key, amount, AttributeModifier.Operation.ADD_SCALAR, EquipmentSlotGroup.ANY));
    }

    private void remove(Player player, Attribute attribute, NamespacedKey key) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance != null) {
            instance.removeModifier(key);
        }
    }
}
