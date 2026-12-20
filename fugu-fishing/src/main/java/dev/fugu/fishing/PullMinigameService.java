package dev.fugu.fishing;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Runtime ActionBar pull minigame controller for Rare/Epic/Legendary catches.
 * Timeout, quit, or shutdown ALWAYS delivers the normal-size fish safely (zero fish loss).
 */
public final class PullMinigameService implements Listener {
    @FunctionalInterface
    public interface CompletionCallback {
        void onComplete(Player player, FishCatalog.RolledFish rolled, double sizeBonusFraction, boolean minigameSuccess);
    }

    private static final class ActiveSession {
        final UUID playerId;
        final FishCatalog.RolledFish rolled;
        final PullMinigameSession session;
        final CompletionCallback callback;
        boolean completed;

        ActiveSession(
                UUID playerId,
                FishCatalog.RolledFish rolled,
                PullMinigameSession session,
                CompletionCallback callback) {
            this.playerId = playerId;
            this.rolled = rolled;
            this.session = session;
            this.callback = callback;
        }
    }

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final Map<UUID, ActiveSession> sessions = new ConcurrentHashMap<>();
    private BukkitTask tickerTask;

    public PullMinigameService(JavaPlugin plugin, FishingConfig config) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
    }

    public void start() {
        if (tickerTask == null && plugin.isEnabled()) {
            tickerTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2L, 2L);
        }
    }

    public void stop() {
        if (tickerTask != null) {
            tickerTask.cancel();
            tickerTask = null;
        }
        for (UUID playerId : sessions.keySet().toArray(UUID[]::new)) {
            ActiveSession active = sessions.remove(playerId);
            if (active != null && !active.completed) {
                active.completed = true;
                active.session.expire();
                Player p = Bukkit.getPlayer(playerId);
                if (p != null && p.isOnline()) {
                    active.callback.onComplete(p, active.rolled, 0.0, false);
                }
            }
        }
    }

    public boolean isActive(UUID playerId) {
        return playerId != null && sessions.containsKey(playerId);
    }

    public boolean begin(
            Player player, FishCatalog.RolledFish rolled, CompletionCallback callback) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(rolled, "rolled");
        Objects.requireNonNull(callback, "callback");
        if (!player.isOnline()) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (sessions.containsKey(playerId)) {
            return false;
        }
        PullMinigameSession session =
                new PullMinigameSession(
                        rolled.species().rarity(),
                        config.minigameHitsRequired(),
                        config.minigameDurationSec(),
                        System.currentTimeMillis(),
                        ThreadLocalRandom.current());
        ActiveSession active = new ActiveSession(playerId, rolled, session, callback);
        if (sessions.putIfAbsent(playerId, active) != null) {
            return false;
        }
        ActionBarOutbox.show("FuguFishing", player, Component.text(session.renderActionBarGauge(System.currentTimeMillis())));
        String durText = formatDurationSec(config.minigameDurationSec());
        player.sendMessage(
                rolled.species().rarity().colorCode()
                        + "★ 大物の手応え！ §f" + rolled.species().jaName()
                        + " §7(" + durText + "秒以内に緑ゾーンへ右クリックまたはスニーク" + config.minigameHitsRequired() + "回)");
        return true;
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ActiveSession active = sessions.get(event.getPlayer().getUniqueId());
        if (active == null) {
            return;
        }
        event.setCancelled(true);
        handleHitInput(event.getPlayer(), active);
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) {
            return;
        }
        ActiveSession active = sessions.get(event.getPlayer().getUniqueId());
        if (active == null) {
            return;
        }
        handleHitInput(event.getPlayer(), active);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        ActiveSession active = sessions.remove(event.getPlayer().getUniqueId());
        if (active != null && !active.completed) {
            active.completed = true;
            active.session.expire();
            active.callback.onComplete(event.getPlayer(), active.rolled, 0.0, false);
        }
    }

    private void handleHitInput(Player player, ActiveSession active) {
        long nowMs = System.currentTimeMillis();
        PullMinigameSession.HitOutcome outcome = active.session.attemptHit(nowMs);
        switch (outcome) {
            case DEBOUNCED -> {}
            case HIT -> {
                float pitch = hitPitch(active.session.hits());
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, pitch);
                player.getWorld()
                        .spawnParticle(
                                Particle.SPLASH,
                                player.getLocation().add(0.0, 1.0, 0.0),
                                12,
                                0.35,
                                0.25,
                                0.35,
                                0.1);
                ActionBarOutbox.show("FuguFishing", player, Component.text(active.session.renderActionBarGauge(nowMs)));
            }
            case MISS -> {
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.75f);
                ActionBarOutbox.show("FuguFishing", player, Component.text(active.session.renderActionBarGauge(nowMs)));
            }
            case SUCCEEDED -> {
                if (sessions.remove(active.playerId, active) && !active.completed) {
                    active.completed = true;
                    player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.7f);
                    player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_SPLASH, 0.8f, 1.2f);
                    player.getWorld()
                            .spawnParticle(
                                    Particle.SPLASH,
                                    player.getLocation().add(0.0, 1.1, 0.0),
                                    24,
                                    0.45,
                                    0.35,
                                    0.45,
                                    0.15);
                    ActionBarOutbox.show("FuguFishing", player, Component.text("§a★ 引き上げ大成功！ サイズ＆売値ボーナス獲得！"));
                    active.callback.onComplete(
                            player, active.rolled, active.session.sizeBonusFraction(), true);
                }
            }
            case TIMED_OUT -> finishTimeout(player, active);
        }
    }

    private void tick() {
        long nowMs = System.currentTimeMillis();
        for (ActiveSession active : sessions.values()) {
            Player player = Bukkit.getPlayer(active.playerId);
            if (player == null || !player.isOnline()) {
                if (sessions.remove(active.playerId, active) && !active.completed) {
                    active.completed = true;
                    active.session.expire();
                }
                continue;
            }
            if (active.session.isTimedOut(nowMs)) {
                finishTimeout(player, active);
                continue;
            }
            active.session.advanceTick();
            ActionBarOutbox.show("FuguFishing", player, Component.text(active.session.renderActionBarGauge(nowMs)));
        }
    }

    private void finishTimeout(Player player, ActiveSession active) {
        if (sessions.remove(active.playerId, active) && !active.completed) {
            active.completed = true;
            active.session.expire();
            ActionBarOutbox.show("FuguFishing", player, Component.text("§e時間切れ！通常サイズでそのまま釣り上げました"));
            active.callback.onComplete(player, active.rolled, 0.0, false);
        }
    }

    private static String formatDurationSec(double sec) {
        if (Math.abs(sec - Math.rint(sec)) < 1e-6) {
            return Long.toString(Math.round(sec));
        }
        return String.format(Locale.US, "%.1f", sec);
    }

    private static float hitPitch(int hitNumber) {
        return switch (hitNumber) {
            case 1 -> 1.0f;
            case 2 -> 1.3f;
            default -> 1.7f;
        };
    }
}
