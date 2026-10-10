package dev.fugu.rpg;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** D-065 attack spoke ATK01–11 unlocks. */
public final class AttackTreeService {
    public record Node(String id, String name, String effect, int costSp, String requires) {}

    public static final List<Node> NODES =
            List.of(
                    new Node("ATK01", "鋭利", "与ダメ+35%", 1, null),
                    new Node("ATK02", "切れ込み", "与ダメ+50%", 1, "ATK01"),
                    new Node("ATK03", "伸ばす一打", "リーチ+0.25", 2, "ATK02"),
                    new Node("ATK04", "さらに届く", "リーチ追加", 2, "ATK03"),
                    new Node("ATK05", "剣気", "剣リーチ延長", 2, "ATK04"),
                    new Node("ATK06", "突き", "前方リーチ", 3, "ATK05"),
                    new Node("ATK07", "薙ぎ", "薄い横幅", 3, "ATK05"),
                    new Node("ATK08", "重撃", "クリダメ+5%", 2, "ATK03"),
                    new Node("ATK09", "狩人の瞳", "ボス与ダメ+5%", 2, "ATK08"),
                    new Node("ATK10", "夜刃", "夜与ダメ+5〜10%", 3, "ATK09"),
                    new Node("ATK11", "アンデッド特効", "アンデッド+10%", 3, "ATK09"));

    private final Path file;
    private final Logger logger;
    private final Map<UUID, Set<String>> unlocked = new LinkedHashMap<>();

    public AttackTreeService(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized void load() {
        unlocked.clear();
        if (!Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection sec = yaml.getConfigurationSection("players");
        if (sec == null) {
            return;
        }
        for (String key : sec.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                unlocked.put(id, new LinkedHashSet<>(sec.getStringList(key)));
            } catch (IllegalArgumentException ignored) {
                // skip
            }
        }
    }

    public synchronized void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Set<String>> e : unlocked.entrySet()) {
            yaml.set("players." + e.getKey(), List.copyOf(e.getValue()));
        }
        try {
            Files.createDirectories(file.getParent());
            yaml.save(file.toFile());
        } catch (IOException ex) {
            logger.log(Level.WARNING, "attack tree save failed", ex);
        }
    }

    public synchronized Set<String> unlocked(UUID playerId) {
        return Collections.unmodifiableSet(unlocked.getOrDefault(playerId, Set.of()));
    }

    /**
     * PvE outgoing damage multiplier.
     * ATK01/02 always; ATK08 on critical; ATK09–11 when context matches.
     */
    public synchronized double outgoingDamageMultiplier(
            UUID playerId,
            boolean undeadVictim,
            boolean bossVictim,
            boolean night,
            boolean critical) {
        return damageMultiplierFor(
                unlocked(playerId), undeadVictim, bossVictim, night, critical);
    }

    /** Pure helper for unit tests / baseline (no contextual bonuses). */
    public static double damageMultiplierFor(Set<String> unlockedNodes) {
        return damageMultiplierFor(unlockedNodes, false, false, false, false);
    }

    public static double damageMultiplierFor(
            Set<String> unlockedNodes,
            boolean undeadVictim,
            boolean bossVictim,
            boolean night) {
        return damageMultiplierFor(unlockedNodes, undeadVictim, bossVictim, night, false);
    }

    /**
     * Pure helper.
     *
     * @param critical ATK08 crit-damage +5% (vanilla crit already in event damage)
     */
    public static double damageMultiplierFor(
            Set<String> unlockedNodes,
            boolean undeadVictim,
            boolean bossVictim,
            boolean night,
            boolean critical) {
        double m = 1.0d;
        if (unlockedNodes.contains("ATK01")) {
            m *= 1.35d;
        }
        if (unlockedNodes.contains("ATK02")) {
            m *= 1.50d;
        }
        if (unlockedNodes.contains("ATK08") && critical) {
            m *= 1.05d;
        }
        if (unlockedNodes.contains("ATK09") && bossVictim) {
            m *= 1.05d;
        }
        if (unlockedNodes.contains("ATK10") && night) {
            // Design: +5〜10% → mid 7.5% until final % is locked (D-065 残件)
            m *= 1.075d;
        }
        if (unlockedNodes.contains("ATK11") && undeadVictim) {
            m *= 1.10d;
        }
        return m;
    }

    public synchronized int spentSp(UUID playerId) {
        int spent = 0;
        Set<String> have = unlocked.getOrDefault(playerId, Set.of());
        for (Node node : NODES) {
            if (have.contains(node.id())) {
                spent += node.costSp();
            }
        }
        return spent;
    }

    public synchronized String tryUnlock(UUID playerId, String nodeId, SkillPointService sp) {
        Node node =
                NODES.stream().filter(n -> n.id().equalsIgnoreCase(nodeId)).findFirst().orElse(null);
        if (node == null) {
            return "不明なノード";
        }
        Set<String> have = unlocked.computeIfAbsent(playerId, id -> new LinkedHashSet<>());
        if (have.contains(node.id())) {
            return "既に解放済み";
        }
        if (node.requires() != null && !have.contains(node.requires())) {
            return "前提 " + node.requires() + " が必要";
        }
        int available = sp.availableSp(playerId, spentSp(playerId));
        if (available < node.costSp()) {
            return "SP不足 (have=" + available + " need=" + node.costSp() + ")";
        }
        have.add(node.id());
        save();
        return "OK:" + node.id();
    }
}
