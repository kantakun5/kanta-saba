package dev.fugu.rpg.jobskill;

import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/** Timed gather/work modes with a boss bar countdown. */
public final class JobSkillModes {
    private final Plugin plugin;
    private final Map<UUID, Mode> modes = new ConcurrentHashMap<>();
    private BukkitTask ticker;

    public JobSkillModes(Plugin plugin) {
        this.plugin = plugin;
    }

    public void startTicker() {
        if (ticker != null) {
            return;
        }
        ticker = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
    }

    public void shutdown() {
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
        for (Mode mode : modes.values()) {
            mode.bar.removeAll();
        }
        modes.clear();
    }

    public void start(Player player, JobSkillType skill) {
        if (!skill.timedMode()) {
            return;
        }
        clear(player.getUniqueId());
        long durationMs = skill.modeDurationSec() * 1000L;
        BossBar bar =
                Bukkit.createBossBar(
                        barTitle(skill, skill.modeDurationSec()), barColor(skill), BarStyle.SOLID);
        bar.addPlayer(player);
        bar.setProgress(1.0);
        modes.put(player.getUniqueId(), new Mode(skill, System.currentTimeMillis() + durationMs, durationMs, bar));
    }

    public Optional<JobSkillType> active(UUID playerId) {
        Mode mode = modes.get(playerId);
        if (mode == null || mode.expiresAt <= System.currentTimeMillis()) {
            return Optional.empty();
        }
        return Optional.of(mode.skill);
    }

    public boolean isActive(UUID playerId, JobSkillType skill) {
        return active(playerId).filter(s -> s == skill).isPresent();
    }

    public void clear(UUID playerId) {
        Mode mode = modes.remove(playerId);
        if (mode != null) {
            mode.bar.removeAll();
        }
    }

    /** Drop timber/vein/dig/build modes when a hunt starts. */
    public void clearHuntSwaps() {
        for (UUID id : Set.copyOf(modes.keySet())) {
            Mode mode = modes.get(id);
            if (mode != null && mode.skill.huntSwaps()) {
                clear(id);
            }
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Mode>> it = modes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Mode> e = it.next();
            Mode mode = e.getValue();
            Player player = Bukkit.getPlayer(e.getKey());
            if (player == null || !player.isOnline() || mode.expiresAt <= now) {
                mode.bar.removeAll();
                it.remove();
                continue;
            }
            long leftMs = mode.expiresAt - now;
            mode.bar.setProgress(Math.max(0.0, Math.min(1.0, leftMs / (double) mode.durationMs)));
            mode.bar.setTitle(barTitle(mode.skill, (int) Math.ceil(leftMs / 1000.0)));
            if (!mode.bar.getPlayers().contains(player)) {
                mode.bar.addPlayer(player);
            }
        }
    }

    private static String barTitle(JobSkillType skill, int remainSec) {
        int m = Math.max(0, remainSec) / 60;
        int s = Math.max(0, remainSec) % 60;
        return skill.displayJa() + "  " + m + ":" + String.format("%02d", s);
    }

    private static BarColor barColor(JobSkillType skill) {
        return switch (skill) {
            case WOODCUTTER -> BarColor.GREEN;
            case MINER -> BarColor.BLUE;
            case DIGGER -> BarColor.YELLOW;
            case BUILDER -> BarColor.WHITE;
            case EXPLORER -> BarColor.PURPLE;
            default -> BarColor.PINK;
        };
    }

    private record Mode(JobSkillType skill, long expiresAt, long durationMs, BossBar bar) {}
}
