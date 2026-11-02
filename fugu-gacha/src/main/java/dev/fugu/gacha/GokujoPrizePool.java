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
        this.winChancePercent = Math.max(0.0, winChancePercent);
        this.prizes = List.copyOf(Objects.requireNonNull(prizes, "prizes"));
        if (this.prizes.isEmpty()) {
            throw new IllegalArgumentException("gokujo prizes must not be empty");
        }
    }

    public static GokujoPrizePool fromConfig(FileConfiguration config) {
        double chance =
                config.getDouble("gokujo.win-chance-percent", DEFAULT_WIN_CHANCE_PERCENT);
        List<Prize> list = new ArrayList<>();
        List<?> raw = config.getList("gokujo.prizes");
        if (raw != null) {
            for (Object entry : raw) {
                if (entry instanceof ConfigurationSection section) {
                    addPrize(list, section);
                } else if (entry instanceof java.util.Map<?, ?> map) {
                    Object id = map.get("id");
                    Object label = map.get("label");
                    Object weight = map.get("weight");
                    if (id != null && label != null) {
                        int w = weight instanceof Number n ? Math.max(1, n.intValue()) : 1;
                        list.add(new Prize(String.valueOf(id), String.valueOf(label), w));
                    }
                }
            }
        }
        ConfigurationSection section = config.getConfigurationSection("gokujo.prizes");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                ConfigurationSection prize = section.getConfigurationSection(key);
                if (prize != null) {
                    addPrize(list, prize);
                }
            }
        }
        if (list.isEmpty()) {
            list.add(new Prize("discord_nitro_1m", "Discord Nitro 1ヶ月", 1));
            list.add(new Prize("amazon_gift_3000", "Amazonギフト券 3000円", 1));
            list.add(new Prize("travel_voucher", "旅行券", 1));
            list.add(new Prize("ssd_500gb", "500GB SSD", 1));
        }
        return new GokujoPrizePool(chance, list);
    }

    private static void addPrize(List<Prize> list, ConfigurationSection section) {
        String id = section.getString("id");
        String label = section.getString("label");
        if (id == null || id.isBlank() || label == null || label.isBlank()) {
            return;
        }
        list.add(new Prize(id.trim(), label.trim(), Math.max(1, section.getInt("weight", 1))));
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
