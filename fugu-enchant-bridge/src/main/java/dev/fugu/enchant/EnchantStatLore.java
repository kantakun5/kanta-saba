package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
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
     * ダメージ軽減 Lv50  −2.44%
     * </pre>
     */
    public static List<Component> buildAlwaysOn(ItemStack stack, EnchantBridgeConfig config) {
        return buildAlwaysOn(stack, config, null);
    }

    public static List<Component> buildAlwaysOn(
            ItemStack stack, EnchantBridgeConfig config, JavaPlugin plugin) {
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
                Component.text("✦ 実効", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                        .append(Component.text(" ×" + enchants.size(), NamedTextColor.GRAY))
                        .decoration(TextDecoration.ITALIC, false));

        if (config != null && config.durabilityLore()) {
            DurabilityDisplay.read(stack)
                    .ifPresent(
                            dur ->
                                    lines.add(
                                            Component.text(
                                                            DurabilityDisplay.loreLine(dur),
                                                            durabilityColor(dur))
                                                    .decoration(TextDecoration.ITALIC, false)));
        }

        boolean anySoft = false;
        for (Cat cat : Cat.values()) {
            List<Map.Entry<Enchantment, Integer>> group = grouped.get(cat);
            if (group.isEmpty()) {
                continue;
            }
            lines.add(
                    Component.text("— " + cat.label + " —", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            for (Map.Entry<Enchantment, Integer> e : group) {
                Summary s = summarize(e.getKey().getKey().getKey(), e.getValue(), config, stack, plugin);
                anySoft |= s.softCapped();
                lines.add(row(e.getKey(), e.getValue(), s));
            }
        }
        if (anySoft) {
            lines.add(
                    Component.text("* 高Lvは計算側で頭打ち", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false));
        }
        lines.add(footerHint(stack));
        return lines;
    }

    public static List<Component> buildCompact(Map<Enchantment, Integer> enchants) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.text("✦ エンチャント", NamedTextColor.AQUA, TextDecoration.BOLD)
                        .decoration(TextDecoration.ITALIC, false));
        for (Map.Entry<Enchantment, Integer> e : enchants.entrySet()) {
            lines.add(titleLine(e.getKey(), e.getValue()));
        }
        return lines;
    }

    /** Effect phrase only (no name/level), for the inventory loadout catalog. */
    public static String effectOnly(String enchantKey, int level, EnchantBridgeConfig config) {
        if (enchantKey == null || enchantKey.isBlank() || level <= 0) {
            return "";
        }
        return summarize(enchantKey, level, config, null, null).value();
    }

    /** Verbose preview for unit tests (key-based, no Registry needed for effects). */
    public static List<Component> buildForKey(
            String enchantKey, int level, EnchantBridgeConfig config) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.text("✦ 実効", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                        .decoration(TextDecoration.ITALIC, false));
        Summary s = summarize(enchantKey, level, config, null, null);
        lines.add(
                Component.text(enchantKey.replace('_', ' ') + " Lv" + level, NamedTextColor.AQUA)
                        .append(Component.text("  ", NamedTextColor.DARK_GRAY))
                        .append(Component.text(s.value(), s.color(), TextDecoration.BOLD))
                        .append(
                                s.softCapped()
                                        ? Component.text("*", NamedTextColor.YELLOW)
                                        : Component.empty())
                        .decoration(TextDecoration.ITALIC, false));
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
                    "riptide" -> Cat.ATTACK;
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
        return line.decoration(TextDecoration.ITALIC, false);
    }

    private static Summary summarize(
            String key, int raw, EnchantBridgeConfig cfg, ItemStack stack, JavaPlugin plugin) {
        int softDefault = softLevel(key, raw, cfg);
        return switch (key) {
            case "protection" -> {
                int soft = softDefault;
                double ratio =
                        cfg.protectionReductionRatio(soft, cfg.protectionInvincibleLevel());
                yield new Summary(
                        protectionReductionText(ratio),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "fire_protection" -> {
                int soft = softDefault;
                double ratio =
                        cfg.protectionReductionRatio(soft, cfg.protectionInvincibleLevel());
                int burnCut = cfg.fireBurnReduceTicks(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "炎%s/燃焼−%dt", protectionPercent(ratio), burnCut),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "blast_protection" -> {
                int soft = softDefault;
                double ratio =
                        cfg.protectionReductionRatio(soft, cfg.protectionInvincibleLevel());
                double kbCut = cfg.blastKnockbackReduce(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "爆%s/KB−%.2f", protectionPercent(ratio), kbCut),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "projectile_protection" -> {
                int soft = softDefault;
                double ratio =
                        cfg.protectionReductionRatio(soft, cfg.protectionInvincibleLevel());
                yield new Summary(
                        "射" + protectionPercent(ratio),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "feather_falling" -> {
                int soft = softDefault;
                double ratio =
                        cfg.protectionReductionRatio(soft, cfg.protectionInvincibleLevel());
                yield new Summary(
                        "落" + protectionPercent(ratio),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "thorns" -> {
                int soft = softDefault;
                int softCap = cfg.softCapKey("thorns");
                double pctReflect = cfg.thornsReflectPercent(soft, softCap);
                // Lore assumes this one piece contributes; full set = 5 × per-piece chance.
                double onePieceChance = cfg.thornsChancePerPiece();
                String reflectText =
                        cfg.thornsIsInstantKill(soft, softCap)
                                ? "即死"
                                : pct(pctReflect / 100.0);
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "発動%s/反射%s",
                                pct(onePieceChance),
                                reflectText),
                        NamedTextColor.RED,
                        raw > soft);
            }
            case "sharpness" -> {
                double rawBonus = 0.5 * raw + 0.5;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "+%.1fダメ", bonus),
                        NamedTextColor.RED,
                        rawBonus > bonus + 1e-9);
            }
            case "smite" -> {
                int soft = softDefault;
                double rawBonus = 2.5 * soft * 2.0;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "不死+%.1f", bonus),
                        NamedTextColor.RED,
                        raw > soft || rawBonus > bonus + 1e-9);
            }
            case "bane_of_arthropods" -> {
                int soft = softDefault;
                double rawBonus = 2.5 * soft * 2.0;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "虫+%.1f", bonus),
                        NamedTextColor.RED,
                        raw > soft || rawBonus > bonus + 1e-9);
            }
            case "impaling" -> {
                int soft = softDefault;
                double rawBonus = 2.5 * soft * 2.0;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "水生+%.1f", bonus),
                        NamedTextColor.AQUA,
                        raw > soft || rawBonus > bonus + 1e-9);
            }
            case "fire_aspect" -> {
                int soft = softDefault;
                int rawTicks = 80 * soft;
                int ticks = cfg.clampFireTicks(rawTicks);
                yield new Summary(
                        String.format(Locale.ROOT, "燃焼%.1fs", ticks / 20.0),
                        NamedTextColor.GOLD,
                        raw > soft || rawTicks > ticks);
            }
            case "knockback" -> {
                int soft = softDefault;
                double rawStr = 0.4 * soft;
                double strength = cfg.clampKnockback(rawStr);
                yield new Summary(
                        String.format(Locale.ROOT, "KB%.2f", strength),
                        NamedTextColor.YELLOW,
                        raw > soft || rawStr > strength + 1e-9);
            }
            case "looting" -> {
                int soft = softDefault;
                int rolls = cfg.lootingRolls(soft);
                yield new Summary(
                        "ドロップ×" + rolls + "/" + pct(0.50),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "efficiency" -> {
                int soft = softDefault;
                double amount =
                        soft <= 0
                                ? 0.0
                                : Math.min(
                                        cfg.efficiencyAttributeCap(),
                                        1.0 + (double) soft * soft);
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
                        raw > soft);
            }
            case "fortune" -> {
                int soft = softDefault;
                yield new Summary(
                        "幸運×"
                                + cfg.fortuneRolls(soft)
                                + "/"
                                + pct(cfg.fortuneChance(soft)),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "silk_touch" -> {
                int soft = softDefault;
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "Silk/宝箱%.3f%%",
                                SilkMining.chestProcChancePercent(soft)),
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "unbreaking" -> {
                int soft = softDefault;
                int mult = UnbreakingDurability.multiplier(soft);
                yield new Summary(
                        "耐久×" + mult,
                        NamedTextColor.YELLOW,
                        raw > soft);
            }
            case "mending" -> {
                int soft = softDefault;
                yield new Summary(
                        "修繕+" + cfg.mendingRepairPerXp(soft) + "/XP",
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "aqua_affinity" -> {
                int soft = softDefault;
                double bonus = AquaMining.efficiencyLikeBonus(soft, cfg.aquaMiningEfficiencyCap());
                // Lore: stone-tier instant is ~Lv6 with 1+Lv²; tunnel only then.
                boolean stoneInstant = soft >= 6;
                int tunnel =
                        AquaMining.tunnelDepth(soft, stoneInstant, cfg.aquaTunnelLevelStep());
                yield new Summary(
                        String.format(Locale.ROOT, "水中+%.0f/奥+%d", bonus, tunnel),
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "depth_strider" -> {
                int soft = softDefault;
                double eff = cfg.depthStriderEfficiency(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "水中移動×%.2f", eff),
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "respiration" -> {
                int soft = softDefault;
                yield new Summary("酸素+" + soft, NamedTextColor.AQUA, raw > soft);
            }
            case "frost_walker" -> {
                int soft = softDefault;
                yield new Summary(
                        "氷r" + cfg.frostWalkerRadius(soft),
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "soul_speed" -> {
                int soft = softDefault;
                double amount = cfg.soulSpeedScalar(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "魂+%.0f%%", amount * 100.0),
                        NamedTextColor.GOLD,
                        raw > soft);
            }
            case "swift_sneak" -> {
                int soft = softDefault;
                double speed = cfg.swiftSneakSpeed(soft);
                yield new Summary(
                        String.format(Locale.ROOT, "スニーク×%.2f", speed),
                        NamedTextColor.YELLOW,
                        raw > soft);
            }
            case "binding_curse" -> {
                int soft = softDefault;
                int required = cfg.bindingDeathsRequired(soft);
                if (stack != null && plugin != null && required > 0) {
                    BindingDeaths.ensureInitialized(stack, soft, plugin);
                    int left = BindingDeaths.remaining(stack, soft, plugin);
                    yield new Summary(
                            "束縛残" + left + "/" + required + "死",
                            left > 0 ? NamedTextColor.DARK_RED : NamedTextColor.GRAY,
                            raw > soft);
                }
                yield new Summary("束縛" + required + "死", NamedTextColor.DARK_RED, raw > soft);
            }
            case "vanishing_curse" -> {
                int soft = softDefault;
                double chance = cfg.vanishingInventoryWipeChance(soft);
                yield new Summary("消滅Wipe" + pct(chance), NamedTextColor.DARK_RED, raw > soft);
            }
            case "power" -> {
                double rawBonus = 0.5 * raw + 0.5;
                double bonus = cfg.clampBonusDamage(rawBonus);
                yield new Summary(
                        String.format(Locale.ROOT, "矢+%.1f", bonus),
                        NamedTextColor.RED,
                        rawBonus > bonus + 1e-9);
            }
            case "punch" -> {
                int soft = softDefault;
                double kb = cfg.clampKnockback(0.4 * soft);
                yield new Summary(
                        String.format(Locale.ROOT, "矢KB%.1f", kb),
                        NamedTextColor.YELLOW,
                        raw > soft || 0.4 * soft > kb + 1e-9);
            }
            case "flame" -> {
                int soft = softDefault;
                int rawTicks = 80 * soft;
                int ticks = cfg.clampFireTicks(rawTicks);
                yield new Summary(
                        String.format(Locale.ROOT, "炎矢%.1fs", ticks / 20.0),
                        NamedTextColor.GOLD,
                        raw > soft || rawTicks > ticks);
            }
            case "infinity" -> {
                int soft = softDefault;
                int budget = cfg.infinityBudget(soft);
                if (stack != null && plugin != null) {
                    yield InfinityDisplay.read(stack, soft, cfg.infinityUsesPerSoft(), plugin)
                            .map(
                                    state ->
                                            new Summary(
                                                    InfinityDisplay.loreLine(state),
                                                    state.remaining() > 0
                                                            ? NamedTextColor.AQUA
                                                            : NamedTextColor.RED,
                                                    raw > soft))
                            .orElse(
                                    new Summary(
                                            "無限/" + budget + "回",
                                            NamedTextColor.AQUA,
                                            raw > soft));
                }
                yield new Summary(
                        "無限 上限" + budget + "回",
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "piercing" -> {
                int soft = softDefault;
                double meters = cfg.piercingMeters(soft);
                int pierceLv = PiercingBridge.entityPierceLevel(meters);
                yield new Summary(
                        String.format(Locale.ROOT, "貫通%.1fm/%d", meters, pierceLv),
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "multishot" -> {
                int soft = softDefault;
                int total = cfg.multishotTotalArrows(soft);
                yield new Summary(
                        "連射" + total + "本",
                        NamedTextColor.AQUA,
                        raw > soft);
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
                        raw > soft);
            }
            case "loyalty" -> {
                int soft = softDefault;
                int softCap = cfg.softCapKey("loyalty");
                double throwMult = cfg.loyaltyThrowSpeedMultiplier(soft, softCap);
                double ret = cfg.loyaltyReturnSpeed(soft, softCap);
                yield new Summary(
                        String.format(Locale.ROOT, "投×%.1f/帰%.0f", throwMult, ret),
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "channeling" -> {
                int soft = softDefault;
                int bolts = cfg.channelingBolts(soft);
                yield new Summary(
                        "雷×" + bolts,
                        NamedTextColor.YELLOW,
                        raw > soft);
            }
            case "riptide" -> {
                int soft = softDefault;
                yield new Summary(
                        String.format(Locale.ROOT, "推進%.1f", cfg.riptideStrength(soft)),
                        NamedTextColor.AQUA,
                        raw > soft);
            }
            case "lure" -> {
                int soft = softDefault;
                LureScaling.Timings t = LureScaling.timings(cfg, soft);
                if (t.instant()) {
                    yield new Summary(
                            String.format(Locale.ROOT, "即釣り 短縮%d%%", t.shortenPercent()),
                            NamedTextColor.GREEN,
                            raw > soft);
                }
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "約%.1f-%.1f秒 短縮%d%%",
                                t.minWaitSeconds(),
                                t.maxWaitSeconds(),
                                t.shortenPercent()),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "luck_of_the_sea" -> {
                int soft = softDefault;
                int extras = cfg.luckOfTheSeaExtraItems(soft);
                double gachaMult =
                        LuckOfTheSeaBridge.gachaGateMultiplier(
                                soft, cfg.softCapKey("luck_of_the_sea"));
                yield new Summary(
                        String.format(
                                Locale.ROOT,
                                "釣+%d/ガチャ×%s",
                                extras,
                                formatMultiplier(gachaMult)),
                        NamedTextColor.GREEN,
                        raw > soft);
            }
            case "density" -> {
                int soft = softDefault;
                yield new Summary(
                        String.format(Locale.ROOT, "落下+%.1f/blk", 0.5 * soft),
                        NamedTextColor.RED,
                        raw > soft);
            }
            case "breach" -> {
                int soft = softDefault;
                double fraction = cfg.breachBonusFraction(soft);
                yield new Summary(
                        "防具貫通" + pct(fraction),
                        NamedTextColor.GOLD,
                        raw > soft);
            }
            case "wind_burst" -> {
                int soft = softDefault;
                double up = 0.85 + 0.35 * soft;
                double fwd = 0.15 * soft;
                yield new Summary(
                        String.format(Locale.ROOT, "浮上%.0f/前%.0f", up, fwd),
                        NamedTextColor.AQUA,
                        raw > soft);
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
                        raw > soft);
            }
            default -> new Summary("Lv" + raw, NamedTextColor.GRAY, false);
        };
    }

    private static Component titleLine(Enchantment enchant, int raw) {
        return Component.translatable(enchantTranslationKey(enchant))
                .color(NamedTextColor.AQUA)
                .append(Component.text("  Lv" + raw, NamedTextColor.WHITE))
                .decoration(TextDecoration.ITALIC, false);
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

    private static Component footerHint(ItemStack stack) {
        return Component.text("※ 攻撃はメイン×オフ乗算 / 防御は合算のみ", NamedTextColor.DARK_GRAY)
                .decoration(TextDecoration.ITALIC, false);
    }

    private static String pct(double fraction) {
        return String.format(Locale.ROOT, "%.0f%%", fraction * 100.0);
    }

    /** {@code −x.xx%} for partial protection, {@code 無敵} at 100% reduction. */
    static String protectionReductionText(double ratio) {
        if (ratio >= 1.0) {
            return "無敵";
        }
        return protectionPercent(ratio);
    }

    /** {@code −x.xx%} (or {@code −100.00%}) for a protection-family reduction ratio. */
    static String protectionPercent(double ratio) {
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        return String.format(Locale.ROOT, "−%.2f%%", clamped * 100.0);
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
    static Map<Enchantment, Integer> enchantsOf(ItemStack stack) {
        Map<Enchantment, Integer> out = new LinkedHashMap<>();
        if (stack == null || !stack.hasItemMeta()) {
            return out;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return out;
        }
        out.putAll(meta.getEnchants());
        for (Map.Entry<Enchantment, Integer> e : List.copyOf(out.entrySet())) {
            int trueLevel = EnchantTrueLevels.level(stack, e.getKey());
            if (trueLevel > 0) {
                out.put(e.getKey(), trueLevel);
            }
        }
        return out;
    }

    static boolean isOurHeader(Component line) {
        if (line == null) {
            return false;
        }
        String plain =
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(line);
        return plain.contains("実効");
    }
}
