package dev.fugu.raid;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-Java per-run combat, rescue, and extraction MVP accumulator for Fugu Raid (B-173).
 */
public final class RaidMvpTracker {
    public record MvpEntry(UUID playerId, String name, long value) {}

    public record MvpSummary(
            MvpEntry damageMvp,
            MvpEntry lootMvp,
            MvpEntry rescueMvp,
            int totalKills,
            long totalDamage,
            long totalExtractedCoins) {}

    private static final class PlayerAccum {
        String name;
        double damageDealt;
        int kills;
        int revives;
        long extractedCoins;

        PlayerAccum(String name) {
            this.name = (name == null || name.isBlank()) ? "Unknown" : name;
        }
    }

    private final Map<UUID, PlayerAccum> byPlayer = new ConcurrentHashMap<>();

    public void reset() {
        byPlayer.clear();
    }

    public void recordParticipant(UUID playerId, String playerName) {
        if (playerId == null) {
            return;
        }
        ensure(playerId, playerName);
    }

    public void recordDamage(UUID playerId, String playerName, double damage) {
        if (playerId == null || !Double.isFinite(damage) || damage <= 0.0) {
            return;
        }
        PlayerAccum acc = ensure(playerId, playerName);
        synchronized (acc) {
            acc.damageDealt += damage;
        }
    }

    public void recordKill(UUID playerId, String playerName) {
        if (playerId == null) {
            return;
        }
        PlayerAccum acc = ensure(playerId, playerName);
        synchronized (acc) {
            acc.kills++;
        }
    }

    public void recordRevive(UUID rescuerId, String rescuerName) {
        if (rescuerId == null) {
            return;
        }
        PlayerAccum acc = ensure(rescuerId, rescuerName);
        synchronized (acc) {
            acc.revives++;
        }
    }

    public void recordExtractedCoins(UUID playerId, String playerName, long coins) {
        if (playerId == null || coins <= 0L) {
            return;
        }
        PlayerAccum acc = ensure(playerId, playerName);
        synchronized (acc) {
            acc.extractedCoins = saturatingAdd(acc.extractedCoins, coins);
        }
    }

    public long damageOf(UUID playerId) {
        PlayerAccum acc = playerId != null ? byPlayer.get(playerId) : null;
        if (acc == null) {
            return 0L;
        }
        synchronized (acc) {
            return Math.max(0L, Math.round(acc.damageDealt));
        }
    }

    public int killsOf(UUID playerId) {
        PlayerAccum acc = playerId != null ? byPlayer.get(playerId) : null;
        if (acc == null) {
            return 0;
        }
        synchronized (acc) {
            return acc.kills;
        }
    }

    public int revivesOf(UUID playerId) {
        PlayerAccum acc = playerId != null ? byPlayer.get(playerId) : null;
        if (acc == null) {
            return 0;
        }
        synchronized (acc) {
            return acc.revives;
        }
    }

    public long extractedCoinsOf(UUID playerId) {
        PlayerAccum acc = playerId != null ? byPlayer.get(playerId) : null;
        if (acc == null) {
            return 0L;
        }
        synchronized (acc) {
            return acc.extractedCoins;
        }
    }

    public List<UUID> trackedPlayers() {
        return List.copyOf(byPlayer.keySet());
    }

    public boolean hasAnyActivity() {
        for (PlayerAccum acc : byPlayer.values()) {
            synchronized (acc) {
                if (acc.damageDealt > 0.0 || acc.kills > 0 || acc.revives > 0 || acc.extractedCoins > 0L) {
                    return true;
                }
            }
        }
        return false;
    }

    public MvpSummary summarize() {
        List<Map.Entry<UUID, SnapshotRow>> rows = new ArrayList<>();
        int totalKills = 0;
        long totalDamage = 0L;
        long totalCoins = 0L;
        for (Map.Entry<UUID, PlayerAccum> entry : byPlayer.entrySet()) {
            UUID id = entry.getKey();
            PlayerAccum acc = entry.getValue();
            SnapshotRow row;
            synchronized (acc) {
                long dmg = Math.max(0L, Math.round(acc.damageDealt));
                row = new SnapshotRow(acc.name, dmg, acc.kills, acc.revives, acc.extractedCoins);
            }
            totalKills += row.kills();
            totalDamage = saturatingAdd(totalDamage, row.damage());
            totalCoins = saturatingAdd(totalCoins, row.extractedCoins());
            rows.add(Map.entry(id, row));
        }

        MvpEntry damageMvp = pickTop(rows, r -> r.damage());
        MvpEntry lootMvp = pickTop(rows, r -> r.extractedCoins());
        MvpEntry rescueMvp = pickTop(rows, r -> (long) r.revives());
        return new MvpSummary(damageMvp, lootMvp, rescueMvp, totalKills, totalDamage, totalCoins);
    }

    /**
     * リザルト表示（{@link #formatSummaryLines}）が実際に見せる MVP 全員のプレイヤー ID 一覧。
     * 表示と同一の {@link #summarize()} 結果から導出し、複数カテゴリで同一人物の場合は 1 回にまとめる
     * （順序は表示順: ダメージ→お宝→救助）。表示側と付与側で同じ単一情報源を共有するための共通入口。
     */
    public List<UUID> displayedMvpPlayerIds() {
        return displayedMvpPlayerIds(summarize());
    }

    /** {@link MvpSummary} から表示 MVP のプレイヤー ID 一覧を重複除去して返す。 */
    public static List<UUID> displayedMvpPlayerIds(MvpSummary summary) {
        if (summary == null) {
            return List.of();
        }
        LinkedHashSet<UUID> ids = new LinkedHashSet<>();
        addMvpId(ids, summary.damageMvp());
        addMvpId(ids, summary.lootMvp());
        addMvpId(ids, summary.rescueMvp());
        return List.copyOf(ids);
    }

    private static void addMvpId(LinkedHashSet<UUID> ids, MvpEntry entry) {
        if (entry != null && entry.playerId() != null) {
            ids.add(entry.playerId());
        }
    }

    public List<String> formatSummaryLines(RaidTier tier, String runId) {
        MvpSummary summary = summarize();
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        String tierLabel = tier != null ? tier.displayName() : "Raid";
        List<String> lines = new ArrayList<>();
        lines.add("§6§l========== レイド MVP リザルト [" + tierLabel + "] ==========");
        lines.add(
                summary.damageMvp() != null
                        ? "§c⚔ ダメージMVP: §f"
                                + summary.damageMvp().name()
                                + " §7("
                                + nf.format(summary.damageMvp().value())
                                + " DMG)"
                        : "§c⚔ ダメージMVP: §7該当なし");
        lines.add(
                summary.lootMvp() != null
                        ? "§e💰 お宝MVP: §f"
                                + summary.lootMvp().name()
                                + " §7(¥"
                                + nf.format(summary.lootMvp().value())
                                + ")"
                        : "§e💰 お宝MVP: §7該当なし");
        lines.add(
                summary.rescueMvp() != null
                        ? "§d✚ 救助MVP: §f"
                                + summary.rescueMvp().name()
                                + " §7("
                                + nf.format(summary.rescueMvp().value())
                                + " 回)"
                        : "§d✚ 救助MVP: §7該当なし");
        lines.add(
                "§7合計討伐: §f"
                        + nf.format(summary.totalKills())
                        + "体 §7/ 累計与ダメ: §f"
                        + nf.format(summary.totalDamage())
                        + " §7/ 合計持ち帰り: §e¥"
                        + nf.format(summary.totalExtractedCoins()));
        return List.copyOf(lines);
    }

    private record SnapshotRow(String name, long damage, int kills, int revives, long extractedCoins) {}

    private static MvpEntry pickTop(
            List<Map.Entry<UUID, SnapshotRow>> rows,
            java.util.function.ToLongFunction<SnapshotRow> extractor) {
        return rows.stream()
                .filter(e -> extractor.applyAsLong(e.getValue()) > 0L)
                .sorted(
                        Comparator.<Map.Entry<UUID, SnapshotRow>>comparingLong(
                                        e -> extractor.applyAsLong(e.getValue()))
                                .reversed()
                                .thenComparing(e -> e.getKey().toString()))
                .findFirst()
                .map(
                        e ->
                                new MvpEntry(
                                        e.getKey(),
                                        e.getValue().name(),
                                        extractor.applyAsLong(e.getValue())))
                .orElse(null);
    }

    private PlayerAccum ensure(UUID playerId, String playerName) {
        PlayerAccum acc =
                byPlayer.computeIfAbsent(playerId, ignored -> new PlayerAccum(playerName));
        if (playerName != null && !playerName.isBlank()) {
            synchronized (acc) {
                acc.name = playerName;
            }
        }
        return acc;
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }
}
