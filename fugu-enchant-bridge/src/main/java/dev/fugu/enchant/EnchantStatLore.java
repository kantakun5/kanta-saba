package dev.fugu.enchant;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Dopamine lore for Bridge effects. Always-on layout is one line per enchant, grouped by role, so
 * multi-enchant items stay scannable.
 */
public final class EnchantStatLore {
    private EnchantStatLore() {}

    public static List<Component> build(ItemStack stack, EnchantBridgeConfig config) {
        return buildAlwaysOn(stack, config);
    }

    public static List<Component> build(
            ItemStack stack, EnchantBridgeConfig config, boolean detailed) {
        if (!detailed) {
            return buildCompact(enchantsOf(stack));
        }
        return buildAlwaysOn(stack, config);
    }

    /**
     * Always-on lore for multiple enchants: section headers + one scan-line each.
     *
     * <pre>
     * ✦ 実効 ×3
     * — 攻撃 —
     * ダメージ増加 Lv88  +44.5ダメ
     * — 防御 —
     * ダメージ軽減 Lv50  −5.00カット*
     * </pre>
     */
    public static List<Component> buildAlwaysOn(ItemStack stack, EnchantBridgeConfig config) {
        return buildAlwaysOn(stack, config, null);
    }

    public static List<Component> buildAlwaysOn(
            ItemStack stack, EnchantBridgeConfig config, JavaPlugin plugin) {
        return buildAlwaysOnInternal(stack, config, plugin, false);
    }

    /**
     * No-write variant (B-243a): identical output, but Binding remaining deaths are read via
     * {@link BindingDeaths#remainingReadOnly} so no PDC is ever initialized.
     */
    public static List<Component> buildAlwaysOnReadOnly(
            ItemStack stack, EnchantBridgeConfig config, JavaPlugin plugin) {
        return buildAlwaysOnInternal(stack, config, plugin, true);
    }

    private static List<Component> buildAlwaysOnInternal(
            ItemStack stack, EnchantBridgeConfig config, JavaPlugin plugin, boolean readOnly) {
        Map<Enchantment, Integer> enchants = enchantsOf(stack);
        if (enchants.isEmpty()) {
            return List.of();
        }
        Map<Cat, List<Map.Entry<Enchantment, Integer>>> grouped = new LinkedHashMap<>();
        for (Cat c : Cat.values()) {
            grouped.put(c, new ArrayList<>());
        }
        for (Map.Entry<Enchantment, Integer> e : enchants.entrySet()) {
            grouped.get(catOf(e.getKey().getKey().getKey())).add(e);
        }

        List<Component> lines = new ArrayList<>();
        lines.add(
                tagBridge(
                        Component.text("✦ 実効", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                                .append(Component.text(" ×" + enchants.size(), NamedTextColor.GRAY))
                                .decoration(TextDecoration.ITALIC, false)));

        if (config != null && config.durabilityLore()) {
            DurabilityDisplay.read(stack)
                    .ifPresent(
                            dur ->
                                    lines.add(
                                            tagBridge(
                                                    Component.text(
                                                                    DurabilityDisplay.loreLine(dur),
                                                                    durabilityColor(dur))
                                                            .decoration(TextDecoration.ITALIC, false))));
        }

        boolean anySoft = false;
        for (Cat cat : Cat.values()) {
            List<Map.Entry<Enchantment, Integer>> group = grouped.get(cat);
            if (group.isEmpty()) {
                continue;
            }
            lines.add(
                    tagBridge(
                            Component.text("— " + cat.label + " —", NamedTextColor.DARK_GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            for (Map.Entry<Enchantment, Integer> e : group) {
                Summary s =
                        summarize(
                                e.getKey().getKey().getKey(),
                                e.getValue(),
                                config,
                                stack,
                                plugin,
                                true,
                                readOnly);
                anySoft |= s.softCapped();
                lines.add(row(e.getKey(), e.getValue(), s));
            }
        }
        if (anySoft) {
            lines.add(
                    tagBridge(
                            Component.text("* 高Lvは計算側で頭打ち", NamedTextColor.DARK_GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
        }
        lines.add(footerHint(stack));
        return lines;
    }

    public static List<Component> buildCompact(Map<Enchantment, Integer> enchants) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                tagBridge(
                        Component.text("✦ エンチャント", NamedTextColor.AQUA, TextDecoration.BOLD)
                                .decoration(TextDecoration.ITALIC, false)));
        for (Map.Entry<Enchantment, Integer> e : enchants.entrySet()) {
            lines.add(titleLine(e.getKey(), e.getValue()));
        }
        return lines;
    }

    /** Effect phrase only (no name/level), single-item soft-capped. */
    public static String effectOnly(String enchantKey, int level, EnchantBridgeConfig config) {
        if (enchantKey == null || enchantKey.isBlank() || level <= 0) {
            return "";
        }
        return summarize(enchantKey, level, config, null, null, true).value();
    }

    /** Effect phrase for combined loadout levels (no per-slot re-cap; appends '*' on result caps). */
    static String effectOnlyCombined(
            String enchantKey, int combinedLevel, EnchantBridgeConfig config) {
        if (enchantKey == null || enchantKey.isBlank() || combinedLevel <= 0) {
            return "";
        }
        Summary s = summarize(enchantKey, combinedLevel, config, null, null, false);
        return s.softCapped() ? s.value() + "*" : s.value();
    }

    /** Verbose preview for unit tests (key-based, no Registry needed for effects). */
    public static List<Component> buildForKey(
            String enchantKey, int level, EnchantBridgeConfig config) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                tagBridge(
                        Component.text("✦ 実効", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                                .decoration(TextDecoration.ITALIC, false)));
        Summary s = summarize(enchantKey, level, config, null, null, true);
        lines.add(
                tagBridge(
                        Component.text(enchantKey.replace('_', ' ') + " Lv" + level, NamedTextColor.AQUA)
                                .append(Component.text("  ", NamedTextColor.DARK_GRAY))
                                .append(Component.text(s.value(), s.color(), TextDecoration.BOLD))
                                .append(
                                        s.softCapped()
                                                ? Component.text("*", NamedTextColor.YELLOW)
                                                : Component.empty())
                                .decoration(TextDecoration.ITALIC, false)));
        return lines;
    }

    private enum Cat {
        ATTACK("攻撃"),
        DEFENSE("防御"),
        MOVE("移動"),
        TOOL("ツール"),
        GENERIC("汎用"),
        CURSE("呪い"),
        OTHER("その他");

        final String label;

        Cat(String label) {
            this.label = label;
        }
    }

    private record Summary(String value, NamedTextColor color, boolean softCapped) {}

    private static Cat catOf(String key) {
        return switch (key) {
            case "sharpness",
                    "smite",
                    "bane_of_arthropods",
                    "impaling",
                    "fire_aspect",
                    "knockback",
                    "looting",
                    "sweeping_edge",
                    "density",
                    "breach",
                    "wind_burst",
                    "power",
                    "punch",
                    "flame",
                    "channeling",
                    "loyalty",
                    "riptide",
                    "lunge" -> Cat.ATTACK;
            case "multishot",
                    "piercing",
                    "quick_charge",
                    "infinity",
                    "lure",
                    "luck_of_the_sea" -> Cat.TOOL;
            case "protection",
                    "fire_protection",
                    "blast_protection",
                    "projectile_protection",
                    "feather_falling",
                    "thorns" -> Cat.DEFENSE;
            case "aqua_affinity",
                    "depth_strider",
                    "respiration",
                    "frost_walker",
                    "soul_speed",
                    "swift_sneak" -> Cat.MOVE;
            case "efficiency", "fortune", "silk_touch" -> Cat.TOOL;
            case "unbreaking", "mending" -> Cat.GENERIC;
            case "binding_curse", "vanishing_curse" -> Cat.CURSE;
            default -> Cat.OTHER;
        };
    }

    private static Component row(Enchantment enchant, int raw, Summary summary) {
        Component line =
                Component.translatable(enchantTranslationKey(enchant))
                        .color(NamedTextColor.AQUA)
                        .append(Component.text(" Lv" + raw, NamedTextColor.WHITE))
                        .append(Component.text("  ", NamedTextColor.DARK_GRAY))
                        .append(
                                Component.text(
                                        summary.value(), summary.color(), TextDecoration.BOLD));
        if (summary.softCapped()) {
            line = line.append(Component.text("*", NamedTextColor.YELLOW));
        }
        return tagBridge(line.decoration(TextDecoration.ITALIC, false));
    }

    private static Summary summarize(
            String key,
            int raw,
            EnchantBridgeConfig cfg,
            ItemStack stack,
            JavaPlugin plugin,
            boolean applySlotSoftCap) {
        return summarize(key, raw, cfg, stack, plugin, applySlotSoftCap, false);
    }

    private static Summary summarize(
            String key,
            int raw,
            EnchantBridgeConfig cfg,
            ItemStack stack,
            JavaPlugin plugin,
            boolean applySlotSoftCap,
            boolean readOnly) {
        int softDefault = applySlotSoftCap ? softLevel(key, raw, cfg) : Math.max(0, raw);
        boolean levelCapped = applySlotSoftCap && raw > softDefault;
        return switch (key) {
            case "protection" -> {
                int soft = softDefault;
                double rawFlat = cfg.protectionPerLevel() * soft;
                double flat = cfg.clampFlatProtection(rawFlat);
                yield new Summary(
                        String.format(Locale.ROOT, "−%.2fカット", flat),
                        NamedTextColor.GREEN,
                        levelCapped || rawFlat > flat + 1e-9);
            }
            case "fire_protection" -> {
                int soft = softDefault;
                double rawFlat = cfg.fireProtectionPerLevel() * soft;
                double flat = cfg.clampFlatProtection(rawFlat);
                int burnCut = cfg.fireBurnReduceTicks(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "炎−%.2f/燃焼−%dt", flat, burnCut),
                        NamedTextColor.GREEN,
                        levelCapped || rawFlat > flat + 1e-9);
            }
            case "blast_protection" -> {
                int soft = softDefault;
                double rawFlat = cfg.blastProtectionPerLevel() * soft;
                double flat = cfg.clampFlatProtection(rawFlat);
                double kbCut = cfg.blastKnockbackReduce(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "爆−%.2f/KB−%.2f", flat, kbCut),
                        NamedTextColor.GREEN,
                        levelCapped || rawFlat > flat + 1e-9);
            }
            case "projectile_protection" -> {
                int soft = softDefault;
                double rawFlat = cfg.projectileProtectionPerLevel() * soft;
                double flat = cfg.clampFlatProtection(rawFlat);
                yield new Summary(
                        String.format(Locale.ROOT, "射−%.2f", flat),
                        NamedTextColor.GREEN,
                        levelCapped || rawFlat > flat + 1e-9);
            }
            case "feather_falling" -> {
                int soft = softDefault;
                double rawFlat = cfg.featherFallingPerLevel() * soft;
                double flat = cfg.clampFlatProtection(rawFlat);
                yield new Summary(
                        String.format(Locale.ROOT, "落−%.2f", flat),
                        NamedTextColor.GREEN,
                        levelCapped || rawFlat > flat + 1e-9);
            }
            case "thorns" -> {
                int soft = softDefault;
                int softCap = cfg.softCapKey("thorns");
                double pctReflect = cfg.thornsReflectPercent(soft, softCap);
                // Lore assumes this one piece contributes; full set = 5 × per-piece chance.
                double onePieceChance = cfg.thornsChancePerPiece();
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "発動%s/反射%s",
                                pct(onePieceChance),
                                pct(pctReflect / 100.0)),
                        NamedTextColor.RED,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "sharpness" -> {
                int soft = softDefault;
                double rawBonus = 0.5 * soft + 0.5;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "+%.1fダメ", bonus),
                        NamedTextColor.RED,
                        levelCapped || rawBonus > bonus + 1e-9);
            }
            case "smite" -> {
                int soft = softDefault;
                double rawBonus = 2.5 * soft * 2.0;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "不死+%.1f", bonus),
                        NamedTextColor.RED,
                        levelCapped || rawBonus > bonus + 1e-9);
            }
            case "bane_of_arthropods" -> {
                int soft = softDefault;
                double rawBonus = 2.5 * soft * 2.0;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "虫+%.1f", bonus),
                        NamedTextColor.RED,
                        levelCapped || rawBonus > bonus + 1e-9);
            }
            case "impaling" -> {
                int soft = softDefault;
                double rawBonus = 2.5 * soft * 2.0;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "水生+%.1f", bonus),
                        NamedTextColor.AQUA,
                        levelCapped || rawBonus > bonus + 1e-9);
            }
            case "fire_aspect" -> {
                int soft = softDefault;
                long rawTicks = 80L * (long) soft;
                int ticks = cfg.clampFireTicks((int) Math.min(Integer.MAX_VALUE, rawTicks));
                yield new Summary(
                        String.format(Locale.ROOT, "燃焼%.1fs", ticks / 20.0),
                        NamedTextColor.GOLD,
                        levelCapped || rawTicks > (long) ticks);
            }
            case "knockback" -> {
                int soft = softDefault;
                double rawStr = 0.4 * soft;
                double strength = cfg.clampKnockback(rawStr);
                yield new Summary(
                        String.format(Locale.ROOT, "KB%.2f", strength),
                        NamedTextColor.YELLOW,
                        levelCapped || rawStr > strength + 1e-9);
            }
            case "looting" -> {
                int soft = softDefault;
                int rolls = cfg.lootingRolls(soft);
                yield new Summary(
                        "ドロップ×" + rolls + "/" + pct(0.50),
                        NamedTextColor.GREEN,
                        levelCapped || (cfg.lootingRollsCap() > 0 && soft > rolls));
            }
            case "efficiency" -> {
                int soft = softDefault;
                double rawAmount = soft <= 0 ? 0.0 : 1.0 + (double) soft * (double) soft;
                double amount =
                        soft <= 0 ? 0.0 : Math.min(cfg.efficiencyAttributeCap(), rawAmount);
                boolean bedrock = cfg.efficiencyCanBreakBedrock(soft);
                String extra = bedrock ? "/岩盤" : "";
                if (cfg.efficiencyAoeEnabled()) {
                    int half = cfg.efficiencyAoeHalfExtent(soft);
                    int side = EfficiencyMining.aoeSide(half);
                    boolean stoneInstant = soft >= 6;
                    int tunnel = cfg.efficiencyAoeTunnelDepth(soft, stoneInstant);
                    StringBuilder sb = new StringBuilder();
                    if (half > 0) {
                        sb.append(String.format(Locale.ROOT, "/%dx%d", side, side));
                    }
                    if (tunnel > 0) {
                        sb.append(String.format(Locale.ROOT, "/奥+%d", tunnel));
                    }
                    sb.append(extra);
                    extra = sb.toString();
                }
                yield new Summary(
                        String.format(Locale.ROOT, "掘削+%.0f%s", amount, extra),
                        NamedTextColor.AQUA,
                        levelCapped || rawAmount > amount + 1e-9);
            }
            case "fortune" -> {
                int soft = softDefault;
                int rolls = cfg.fortuneRolls(soft);
                yield new Summary(
                        "幸運×" + rolls + "/" + pct(cfg.fortuneChance(soft)),
                        NamedTextColor.GREEN,
                        levelCapped || (cfg.fortuneRollsCap() > 0 && soft > rolls));
            }
            case "silk_touch" -> {
                int soft = softDefault;
                double rawChance = SilkMining.chestProcChance(soft);
                double chance = cfg.silkChestProcChance(soft);
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "Silk/宝箱%.3f%%",
                                chance * 100.0),
                        NamedTextColor.AQUA,
                        levelCapped || rawChance > chance + 1e-12);
            }
            case "unbreaking" -> {
                int soft = softDefault;
                int mult = UnbreakingDurability.multiplier(soft);
                yield new Summary(
                        "耐久×" + mult,
                        NamedTextColor.YELLOW,
                        levelCapped);
            }
            case "mending" -> {
                int soft = softDefault;
                yield new Summary(
                        "修繕+" + cfg.mendingRepairPerXp(soft) + "/XP",
                        NamedTextColor.GREEN,
                        levelCapped);
            }
            case "aqua_affinity" -> {
                int soft = softDefault;
                double rawBonus = soft <= 0 ? 0.0 : 1.0 + (double) soft * (double) soft;
                double bonus = AquaMining.efficiencyLikeBonus(soft, cfg.aquaMiningEfficiencyCap());
                // Lore: stone-tier instant is ~Lv6 with 1+Lv²; tunnel only then.
                boolean stoneInstant = soft >= 6;
                int rawTunnel =
                        AquaMining.tunnelDepth(soft, stoneInstant, cfg.aquaTunnelLevelStep());
                int tunnel =
                        cfg.aquaTunnelMaxBreaks() > 0
                                ? Math.min(rawTunnel, cfg.aquaTunnelMaxBreaks())
                                : rawTunnel;
                yield new Summary(
                        String.format(Locale.ROOT, "水中+%.0f/奥+%d", bonus, tunnel),
                        NamedTextColor.AQUA,
                        levelCapped || rawTunnel > tunnel || rawBonus > bonus + 1e-9);
            }
            case "depth_strider" -> {
                int soft = softDefault;
                double rawWaterBonus = soft <= 3 ? 0.0 : (soft - 3) * 0.05;
                double waterBonus = cfg.depthStriderWaterSpeedBonus(soft);
                if (waterBonus > 0.0) {
                    yield new Summary(
                            String.format(Locale.ROOT, "水中×1.00/+%.0f%%", waterBonus * 100.0),
                            NamedTextColor.AQUA,
                            levelCapped || rawWaterBonus > waterBonus + 1e-9);
                }
                double eff = Math.min(1.0, cfg.depthStriderEfficiency(soft));
                yield new Summary(
                        String.format(Locale.ROOT, "水中移動×%.2f", eff),
                        NamedTextColor.AQUA,
                        levelCapped);
            }
            case "respiration" -> {
                int soft = softDefault;
                yield new Summary("酸素+" + soft, NamedTextColor.AQUA, levelCapped);
            }
            case "frost_walker" -> {
                int soft = softDefault;
                long rawRadius = soft <= 0 ? 0L : 2L + (long) soft;
                int radius = cfg.frostWalkerRadius(soft);
                yield new Summary(
                        "氷r" + radius,
                        NamedTextColor.AQUA,
                        levelCapped || rawRadius > (long) radius);
            }
            case "soul_speed" -> {
                int soft = softDefault;
                double rawScalar = soft <= 0 ? 0.0 : soft * 0.105 + 0.3;
                double amount = cfg.soulSpeedScalar(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "魂+%.0f%%", amount * 100.0),
                        NamedTextColor.GOLD,
                        levelCapped || rawScalar > amount + 1e-9);
            }
            case "swift_sneak" -> {
                int soft = softDefault;
                double rawSneak = 0.15 * soft;
                double cappedSneak = cfg.swiftSneakSpeed(soft);
                double sneakBase = Math.min(1.0, cappedSneak);
                double rawScalar = soft <= 5 ? 0.0 : (soft - 5) * 0.05;
                double bonusScalar = cfg.swiftSneakBonusScalar(soft);
                if (bonusScalar > 0.0) {
                    yield new Summary(
                            String.format(
                                    Locale.ROOT,
                                    "スニーク×%.2f/+%.0f%%",
                                    sneakBase,
                                    bonusScalar * 100.0),
                            NamedTextColor.YELLOW,
                            levelCapped || rawScalar > bonusScalar + 1e-9);
                }
                yield new Summary(
                        String.format(Locale.ROOT, "スニーク×%.2f", sneakBase),
                        NamedTextColor.YELLOW,
                        levelCapped
                                || (cfg.swiftSneakSpeedCap() > 0.0
                                        && rawSneak > cappedSneak + 1e-9));
            }
            case "binding_curse" -> {
                int soft = softDefault;
                int required = cfg.bindingDeathsRequired(soft);
                boolean isBook =
                        stack != null && stack.getItemMeta() instanceof EnchantmentStorageMeta;
                if (stack != null && plugin != null && required > 0 && !isBook) {
                    int left;
                    if (readOnly) {
                        left = BindingDeaths.remainingReadOnly(stack, soft, plugin);
                    } else {
                        BindingDeaths.ensureInitialized(stack, soft, plugin);
                        left = BindingDeaths.remaining(stack, soft, plugin);
                    }
                    yield new Summary(
                            "束縛残" + left + "/" + required + "死",
                            left > 0 ? NamedTextColor.DARK_RED : NamedTextColor.GRAY,
                            levelCapped);
                }
                yield new Summary("束縛" + required + "死", NamedTextColor.DARK_RED, levelCapped);
            }
            case "vanishing_curse" -> {
                int soft = softDefault;
                double chance = cfg.vanishingInventoryWipeChance(soft);
                int softCap = cfg.softCapKey("vanishing_curse");
                yield new Summary(
                        "消滅Wipe" + pct(chance),
                        NamedTextColor.DARK_RED,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "power" -> {
                int soft = softDefault;
                double rawBonus = 0.5 * soft + 0.5;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "矢+%.1f", bonus),
                        NamedTextColor.RED,
                        levelCapped || rawBonus > bonus + 1e-9);
            }
            case "punch" -> {
                int soft = softDefault;
                double rawKb = 0.4 * soft;
                double kb = cfg.clampKnockback(rawKb);
                yield new Summary(
                        String.format(Locale.ROOT, "矢KB%.1f", kb),
                        NamedTextColor.YELLOW,
                        levelCapped || rawKb > kb + 1e-9);
            }
            case "flame" -> {
                int soft = softDefault;
                long rawTicks = 80L * (long) soft;
                int ticks = cfg.clampFireTicks((int) Math.min(Integer.MAX_VALUE, rawTicks));
                yield new Summary(
                        String.format(Locale.ROOT, "炎矢%.1fs", ticks / 20.0),
                        NamedTextColor.GOLD,
                        levelCapped || rawTicks > (long) ticks);
            }
            case "infinity" -> {
                int soft = softDefault;
                int budget = cfg.infinityBudget(soft);
                boolean isBook =
                        stack != null && stack.getItemMeta() instanceof EnchantmentStorageMeta;
                if (stack != null && plugin != null && !isBook) {
                    yield InfinityDisplay.read(stack, soft, cfg.infinityUsesPerSoft(), plugin)
                            .map(
                                    state ->
                                            new Summary(
                                                    InfinityDisplay.loreLine(state),
                                                    state.remaining() > 0
                                                            ? NamedTextColor.AQUA
                                                            : NamedTextColor.RED,
                                                    levelCapped))
                            .orElse(
                                    new Summary(
                                            "無限/" + budget + "回",
                                            NamedTextColor.AQUA,
                                            levelCapped));
                }
                yield new Summary(
                        "無限 上限" + budget + "回",
                        NamedTextColor.AQUA,
                        levelCapped);
            }
            case "piercing" -> {
                int soft = softDefault;
                double meters = cfg.piercingMeters(soft);
                int pierceLv = PiercingBridge.entityPierceLevel(meters);
                int softCap = cfg.softCapKey("piercing");
                yield new Summary(
                        String.format(Locale.ROOT, "貫通%.1fm/%d", meters, pierceLv),
                        NamedTextColor.AQUA,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "multishot" -> {
                int soft = softDefault;
                int total = cfg.multishotTotalArrows(soft);
                int softCap = cfg.softCapKey("multishot");
                yield new Summary(
                        "連射" + total + "本",
                        NamedTextColor.AQUA,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "quick_charge" -> {
                int soft = softDefault;
                int softCap = cfg.softCapKey("quick_charge");
                int bowTicks = cfg.quickChargeTicks(soft, softCap, org.bukkit.Material.BOW);
                int xbTicks = cfg.quickChargeTicks(soft, softCap, org.bukkit.Material.CROSSBOW);
                int triTicks = cfg.quickChargeTicks(soft, softCap, org.bukkit.Material.TRIDENT);
                yield new Summary(
                        String.format(Locale.ROOT, "装填%d/%d/%dt", bowTicks, xbTicks, triTicks),
                        NamedTextColor.YELLOW,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "loyalty" -> {
                int soft = softDefault;
                int softCap = cfg.softCapKey("loyalty");
                double throwMult = cfg.loyaltyThrowSpeedMultiplier(soft, softCap);
                double ret = cfg.loyaltyReturnSpeed(soft, softCap);
                yield new Summary(
                        String.format(Locale.ROOT, "投×%.1f/帰%.0f", throwMult, ret),
                        NamedTextColor.AQUA,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "channeling" -> {
                int soft = softDefault;
                int bolts = cfg.channelingBolts(soft);
                int softCap = cfg.softCapKey("channeling");
                yield new Summary(
                        "雷×" + bolts,
                        NamedTextColor.YELLOW,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "riptide" -> {
                int soft = softDefault;
                double rawStrength = 1.2 + 0.6 * soft;
                double strength = cfg.riptideStrength(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "推進%.1f", strength),
                        NamedTextColor.AQUA,
                        levelCapped || rawStrength > strength + 1e-9);
            }
            case "lunge" -> {
                int soft = softDefault;
                double rawImpulse = soft * cfg.lungeImpulsePerLevel();
                double impulse = cfg.lungeImpulse(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "突進%.2f", impulse),
                        NamedTextColor.AQUA,
                        levelCapped || rawImpulse > impulse + 1e-9);
            }
            case "lure" -> {
                int soft = softDefault;
                LureScaling.Timings t = LureScaling.timings(cfg, soft);
                int softCap = cfg.softCapKey("lure");
                if (t.instant()) {
                    yield new Summary(
                            String.format(Locale.ROOT, "即釣り 短縮%d%%", t.shortenPercent()),
                            NamedTextColor.GREEN,
                            levelCapped || exceedsRatioCap(soft, softCap));
                }
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "約%.1f-%.1f秒 短縮%d%%",
                                t.minWaitSeconds(),
                                t.maxWaitSeconds(),
                                t.shortenPercent()),
                        NamedTextColor.GREEN,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "luck_of_the_sea" -> {
                int soft = softDefault;
                int extras = cfg.luckOfTheSeaExtraItems(soft);
                int softCap = cfg.softCapKey("luck_of_the_sea");
                double gachaMult = LuckOfTheSeaBridge.gachaGateMultiplier(soft, softCap);
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "釣+%d/ガチャ×%s",
                                extras,
                                formatMultiplier(gachaMult)),
                        NamedTextColor.GREEN,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "density" -> {
                int soft = softDefault;
                yield new Summary(
                        String.format(Locale.ROOT, "落下+%.1f/blk", 0.5 * soft),
                        NamedTextColor.RED,
                        levelCapped);
            }
            case "breach" -> {
                int soft = softDefault;
                double fraction = cfg.breachBonusFraction(soft);
                int softCap = cfg.softCapKey("breach");
                yield new Summary(
                        "防具貫通" + pct(fraction),
                        NamedTextColor.GOLD,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            case "wind_burst" -> {
                int soft = softDefault;
                double rawUp = 0.85 + 0.35 * soft;
                double rawFwd = 0.15 * soft;
                double up = cfg.windBurstUp(soft);
                double fwd = cfg.windBurstForward(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "浮上%.0f/前%.0f", up, fwd),
                        NamedTextColor.AQUA,
                        levelCapped || rawUp > up + 1e-9 || rawFwd > fwd + 1e-9);
            }
            case "sweeping_edge" -> {
                int soft = softDefault;
                int softCap = cfg.softCapKey("sweeping_edge");
                double ratio = soft / (double) (soft + 1);
                double radius = cfg.sweepingRadius(soft, softCap);
                double angle = cfg.sweepingAngleDegrees(soft, softCap);
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "範囲%s/%.1fm/%.0f°",
                                pct(ratio),
                                radius,
                                angle),
                        NamedTextColor.RED,
                        levelCapped || exceedsRatioCap(soft, softCap));
            }
            default -> new Summary("Lv" + raw, NamedTextColor.GRAY, false);
        };
    }

    private static boolean exceedsRatioCap(int soft, int softCap) {
        int effectiveCap = (softCap <= 0 || softCap == Integer.MAX_VALUE) ? 2048 : softCap;
        return soft > effectiveCap;
    }

    private static Component titleLine(Enchantment enchant, int raw) {
        return tagBridge(
                Component.translatable(enchantTranslationKey(enchant))
                        .color(NamedTextColor.AQUA)
                        .append(Component.text("  Lv" + raw, NamedTextColor.WHITE))
                        .decoration(TextDecoration.ITALIC, false));
    }

    private static NamedTextColor durabilityColor(DurabilityDisplay.State dur) {
        if (dur.remaining() <= 0) {
            return NamedTextColor.RED;
        }
        if (dur.max() <= 0) {
            return NamedTextColor.GRAY;
        }
        double ratio = dur.remaining() / (double) dur.max();
        if (ratio >= 0.5) {
            return NamedTextColor.GREEN;
        }
        if (ratio >= 0.2) {
            return NamedTextColor.YELLOW;
        }
        return NamedTextColor.GOLD;
    }

    private static Component tagBridge(Component component) {
        return component == null
                ? null
                : component.insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
    }

    static Component footerHint(ItemStack stack) {
        boolean isBook =
                stack != null
                        && (stack.getType() == Material.ENCHANTED_BOOK
                                || (stack.hasItemMeta()
                                        && stack.getItemMeta() instanceof EnchantmentStorageMeta));
        String text =
                isBook
                        ? "※ 本のままでは効果なし（金床で装備へ付与）"
                        : "※ 攻撃・ツールはメイン+オフ合算 / 防御は防具+手合算";
        return tagBridge(
                Component.text(text, NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false));
    }

    private static String pct(double fraction) {
        return String.format(Locale.ROOT, "%.0f%%", fraction * 100.0);
    }

    private static String formatMultiplier(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String enchantTranslationKey(Enchantment enchantment) {
        var key = enchantment.getKey();
        return "enchantment." + key.getNamespace() + "." + key.getKey();
    }


    private static int softLevel(String key, int raw, EnchantBridgeConfig cfg) {
        if (cfg == null || key == null) {
            return Math.max(0, Math.min(10, raw));
        }
        return Math.min(cfg.softCapKey(key), Math.max(0, raw));
    }
    public static Map<Enchantment, Integer> enchantsOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return new LinkedHashMap<>();
        }
        return enchantsOf(stack.getItemMeta());
    }

    static Map<Enchantment, Integer> enchantsOf(ItemMeta meta) {
        Map<Enchantment, Integer> out = new LinkedHashMap<>();
        if (meta == null) {
            return out;
        }
        out.putAll(meta.getEnchants());
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> e : storage.getStoredEnchants().entrySet()) {
                out.merge(e.getKey(), e.getValue(), Math::max);
            }
        }
        for (Map.Entry<Enchantment, Integer> e : List.copyOf(out.entrySet())) {
            int trueLevel = EnchantTrueLevels.level(meta, e.getKey());
            out.put(e.getKey(), resolveEffectiveLevel(e.getValue(), trueLevel));
        }
        return out;
    }

    static int resolveEffectiveLevel(int existingLevel, int truePdcLevel) {
        int safeExisting = Math.max(0, existingLevel);
        return truePdcLevel > 0 ? Math.max(safeExisting, truePdcLevel) : safeExisting;
    }

}
