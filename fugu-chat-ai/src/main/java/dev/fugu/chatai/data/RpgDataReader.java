package dev.fugu.chatai.data;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Read-only FuguRpg YAML reader (lifetime XP and attack-tree counts).
 *
 * <p>File shapes source: {@code LifetimeXpStore} — {@code lifetime-xp.yml} is a flat
 * top-level {@code <uuid>: <long>} map; {@code AttackTreeService} — {@code attack-tree.yml}
 * holds {@code players.<uuid>: [<nodeId>, ...]} with node ids {@code ATK01}..{@code ATK11}.
 * The snapshot's skill points are the <em>available</em> points
 * ({@code SkillPointService.availableSp}: earned from lifetime XP minus attack-tree spent
 * SP, floored at 0), matching {@code ProgressCommand}'s "残" display. Node costs mirror
 * {@code AttackTreeService.NODES}. A missing lifetime file yields an empty result; a missing
 * attack-tree file counts as zero unlocked nodes (product default), never a failure.
 */
public final class RpgDataReader {

    private static final long[] SP_THRESHOLDS = {500L, 2_000L, 5_000L, 12_000L, 25_000L, 50_000L, 100_000L};
    private static final int[] SP_GRANTS = {1, 1, 1, 2, 2, 3, 3};

    /** Attack node id to SP cost (mirrors {@code AttackTreeService.NODES}). */
    static final Map<String, Integer> ATTACK_NODE_COSTS =
            Map.ofEntries(
                    Map.entry("ATK01", 1),
                    Map.entry("ATK02", 1),
                    Map.entry("ATK03", 2),
                    Map.entry("ATK04", 2),
                    Map.entry("ATK05", 2),
                    Map.entry("ATK06", 3),
                    Map.entry("ATK07", 3),
                    Map.entry("ATK08", 2),
                    Map.entry("ATK09", 2),
                    Map.entry("ATK10", 3),
                    Map.entry("ATK11", 3));

    private final Path fuguRpgDir;

    public RpgDataReader(Path fuguRpgDir) {
        this.fuguRpgDir = fuguRpgDir;
    }

    public Optional<PlayerDataSnapshot.RpgSummary> read(UUID playerId) {
        if (playerId == null || fuguRpgDir == null) {
            return Optional.empty();
        }
        Path lifetimeFile = fuguRpgDir.resolve("lifetime-xp.yml");
        if (!Files.isRegularFile(lifetimeFile)) {
            return Optional.empty();
        }
        long lifetimeXp;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(lifetimeFile.toFile());
            lifetimeXp = Math.max(0L, yaml.getLong(playerId.toString(), 0L));
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
        Set<String> unlocked = readUnlockedNodes(playerId);
        int spent = 0;
        for (String nodeId : unlocked) {
            spent += ATTACK_NODE_COSTS.getOrDefault(nodeId, 0);
        }
        long availableSp = Math.max(0L, (long) totalSpEarned(lifetimeXp) - spent);
        return Optional.of(
                new PlayerDataSnapshot.RpgSummary(lifetimeXp, availableSp, unlocked.size()));
    }

    public Path fuguRpgDir() {
        return fuguRpgDir;
    }

    private Set<String> readUnlockedNodes(UUID playerId) {
        Path attackFile = fuguRpgDir.resolve("attack-tree.yml");
        if (!Files.isRegularFile(attackFile)) {
            return Set.of();
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(attackFile.toFile());
            ConfigurationSection players = yaml.getConfigurationSection("players");
            if (players == null) {
                return Set.of();
            }
            Set<String> unlocked = new LinkedHashSet<>();
            for (String nodeId : players.getStringList(playerId.toString())) {
                if (nodeId != null && ATTACK_NODE_COSTS.containsKey(nodeId)) {
                    unlocked.add(nodeId);
                }
            }
            return unlocked;
        } catch (RuntimeException | LinkageError ex) {
            return Set.of();
        }
    }

    /** Mirrors {@code SkillPointService.totalSpEarned}. */
    static int totalSpEarned(long lifetimeXp) {
        long xp = Math.max(0L, lifetimeXp);
        int sp = 0;
        for (int i = 0; i < SP_THRESHOLDS.length; i++) {
            if (xp >= SP_THRESHOLDS[i]) {
                sp += SP_GRANTS[i];
            }
        }
        if (xp > 100_000L) {
            sp += (int) ((xp - 100_000L) / 50_000L) * 2;
        }
        return sp;
    }
}
