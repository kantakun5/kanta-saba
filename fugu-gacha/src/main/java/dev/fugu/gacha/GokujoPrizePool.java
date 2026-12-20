package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Real-world prize pool for GOKUJO tickets. Gate is separate ({@link #winChancePercent}); this rolls
 * only among prizes after a hit.
 */
public final class GokujoPrizePool {
    public static final double DEFAULT_WIN_CHANCE_PERCENT = 0.0001;

    public record Prize(String id, String label, int weight) {}

    private final double winChancePercent;
    private final List<Prize> prizes;

    public GokujoPrizePool(double winChancePercent, List<Prize> prizes) {
        // B-279 A-6 (EC86): fail-closed — no clamping, no built-in fallback prizes.
        if (!Double.isFinite(winChancePercent) || winChancePercent < 0.0 || winChancePercent > 100.0) {
            throw new IllegalArgumentException(
                    "gokujo win-chance-percent must be a finite value in [0,100]: "
                            + winChancePercent);
        }
        this.winChancePercent = winChancePercent;
        this.prizes = List.copyOf(Objects.requireNonNull(prizes, "prizes"));
        if (this.prizes.isEmpty()) {
            throw new IllegalArgumentException("gokujo prizes must not be empty");
        }
        int total = 0;
        for (Prize prize : this.prizes) {
            Objects.requireNonNull(prize, "prize");
            if (prize.id() == null
                    || prize.id().isBlank()
                    || prize.label() == null
                    || prize.label().isBlank()
                    || prize.weight() <= 0) {
                throw new IllegalArgumentException(
                        "gokujo prize id/label must be non-blank and weight > 0: " + prize);
            }
            total = Math.addExact(total, prize.weight());
        }
    }

    public static GokujoPrizePool fromConfig(FileConfiguration config) {
        double chance = winChanceFromConfig(config);
        List<Prize> list = new ArrayList<>();
        List<?> raw = config.getList("gokujo.prizes");
        if (raw != null) {
            int index = 0;
            for (Object entry : raw) {
                String where = "gokujo.prizes[" + index++ + "]";
                if (entry instanceof ConfigurationSection section) {
                    addPrize(list, section, where);
                } else if (entry instanceof java.util.Map<?, ?> map) {
                    String id = requiredText(map.get("id"), where + ".id");
                    String label = requiredText(map.get("label"), where + ".label");
                    int weight = requireWeight(map.get("weight"), where + ".weight");
                    list.add(new Prize(id, label, weight));
                } else {
                    throw new IllegalArgumentException(
                            "gokujo prize entry must be a section/map: " + where + "=" + entry);
                }
            }
        }
        ConfigurationSection section = config.getConfigurationSection("gokujo.prizes");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                ConfigurationSection prize = section.getConfigurationSection(key);
                if (prize != null) {
                    addPrize(list, prize, "gokujo.prizes." + key);
                }
            }
        }
        if (list.isEmpty()) {
            throw new IllegalArgumentException(
                    "gokujo.prizes must not be empty (fail-closed; built-in fallback removed in B-279 A-6)");
        }
        return new GokujoPrizePool(chance, list);
    }

    private static double winChanceFromConfig(FileConfiguration config) {
        Object raw = config.get("gokujo.win-chance-percent");
        if (raw == null) {
            return DEFAULT_WIN_CHANCE_PERCENT;
        }
        if (!(raw instanceof Number number)) {
            throw new IllegalArgumentException(
                    "gokujo.win-chance-percent must be numeric: " + raw);
        }
        return number.doubleValue();
    }

    private static String requiredText(Object raw, String where) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            throw new IllegalArgumentException("gokujo prize " + where + " must be non-blank");
        }
        return String.valueOf(raw).trim();
    }

    private static int requireWeight(Object raw, String where) {
        if (!(raw instanceof Number number)) {
            throw new IllegalArgumentException(
                    "gokujo prize " + where + " must be a positive integer: " + raw);
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value != Math.floor(value) || value < 1.0
                || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "gokujo prize " + where + " must be a positive integer: " + raw);
        }
        return number.intValue();
    }

    private static void addPrize(List<Prize> list, ConfigurationSection section, String where) {
        String id = requiredText(section.getString("id"), where + ".id");
        String label = requiredText(section.getString("label"), where + ".label");
        int weight = requireWeight(section.get("weight"), where + ".weight");
        list.add(new Prize(id, label, weight));
    }

    public double winChancePercent() {
        return winChancePercent;
    }

    /** Display label without trailing zeros: 0.0001, 0.5, 100. */
    public String winChanceLabel() {
        return java.math.BigDecimal.valueOf(winChancePercent)
                .stripTrailingZeros()
                .toPlainString();
    }

    public List<Prize> prizes() {
        return prizes;
    }

    /** Exact gate: win if uniform [0,100) &lt; winChancePercent. */
    public boolean rollHit() {
        if (winChancePercent <= 0.0) {
            return false;
        }
        if (winChancePercent >= 100.0) {
            return true;
        }
        return ThreadLocalRandom.current().nextDouble() * 100.0 < winChancePercent;
    }

    public Prize rollPrize() {
        int total = 0;
        for (Prize p : prizes) {
            total += p.weight();
        }
        int roll = ThreadLocalRandom.current().nextInt(total);
        for (Prize p : prizes) {
            roll -= p.weight();
            if (roll < 0) {
                return p;
            }
        }
        return prizes.get(prizes.size() - 1);
    }

    public List<String> oddsLines() {
        List<String> lines = new ArrayList<>();
        lines.add("§c極上ガチャ§7（実物リターン）");
        lines.add(
                String.format(
                        Locale.ROOT,
                        "§7当たりゲート: §e%s%%§7（ハズレ %.4f%%）",
                        winChanceLabel(),
                        Math.max(0.0, 100.0 - winChancePercent)));
        lines.add("§7当たり後の景品（仮・等確率想定可）:");
        int total = prizes.stream().mapToInt(Prize::weight).sum();
        for (Prize p : prizes) {
            double pct = 100.0 * p.weight() / total;
            lines.add(
                    String.format(
                            Locale.ROOT,
                            "  §f%s§7 — 当たり内 §e%.1f%%§8 (%s)",
                            p.label(),
                            pct,
                            p.id()));
        }
        return lines;
    }
}
