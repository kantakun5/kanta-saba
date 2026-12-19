package dev.fugu.fishing;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/**
 * Enables safe fishing in Nether lava pools with invulnerable floating bobbers,
 * Lure/Magma-Bait/Nabura wait reduction, and a 2.2s biting window.
 */
public final class LavaFishingService implements Listener {
    public static final long MIN_WAIT_MS = 5_000L;
    public static final long MAX_WAIT_MS = 14_000L;
    public static final long FLOOR_WAIT_MS = 2_000L;
    public static final long BITE_WINDOW_MS = 2_200L;

    public enum HookPhase {
        CASTING,
        LAVA_WAITING,
        LAVA_BITING
    }

    private static final class LavaSession {
        final UUID playerId;
        final FishHook hook;
        HookPhase phase = HookPhase.CASTING;
        long phaseDeadlineMs;

        LavaSession(UUID playerId, FishHook hook) {
            this.playerId = playerId;
            this.hook = hook;
        }
    }

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final NaburaService naburaService;
    private final Map<UUID, LavaSession> sessions = new ConcurrentHashMap<>();
    private BukkitTask tickTask;
    private long tickCounter = 0L;

    public LavaFishingService(
            JavaPlugin plugin, FishingConfig config, NaburaService naburaService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.naburaService = Objects.requireNonNull(naburaService, "naburaService");
    }

    public void start() {
        if (tickTask == null && plugin.isEnabled()) {
            tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2L, 2L);
        }
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        sessions.clear();
    }

    public void trackHook(Player player, FishHook hook) {
        if (player == null || hook == null) {
            return;
        }
        if (hook.getWorld().getEnvironment() != World.Environment.NETHER) {
            return;
        }
        hook.setInvulnerable(true);
        hook.setFireTicks(0);
        sessions.put(player.getUniqueId(), new LavaSession(player.getUniqueId(), hook));
    }

    public boolean consumeBitingHook(UUID playerId, FishHook hook) {
        if (playerId == null) {
            return false;
        }
        LavaSession session = sessions.remove(playerId);
        if (session == null) {
            return false;
        }
        if (hook != null && !session.hook.equals(hook)) {
            return false;
        }
        return session.phase == HookPhase.LAVA_BITING && System.currentTimeMillis() <= session.phaseDeadlineMs;
    }

    public void clearHook(UUID playerId) {
        if (playerId != null) {
            sessions.remove(playerId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    private void tick() {
        tickCounter++;
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, LavaSession> entry : sessions.entrySet()) {
            UUID playerId = entry.getKey();
            LavaSession session = entry.getValue();
            Player player = Bukkit.getPlayer(playerId);
            FishHook hook = session.hook;
            if (player == null
                    || !player.isOnline()
                    || !hook.isValid()
                    || hook.isDead()
                    || !player.getWorld().equals(hook.getWorld())
                    || hook.getWorld().getEnvironment() != World.Environment.NETHER) {
                sessions.remove(playerId, session);
                continue;
            }
            hook.setInvulnerable(true);
            hook.setFireTicks(0);
            Location hLoc = hook.getLocation();
            boolean inLava = isInOrOnLava(hLoc);

            if (session.phase == HookPhase.CASTING) {
                if (inLava) {
                    session.phase = HookPhase.LAVA_WAITING;
                    long waitMs = computeWaitMs(player, hLoc);
                    session.phaseDeadlineMs = now + waitMs;
                    boolean inNabura = naburaService.isInNabura(hLoc);
                    ActionBarOutbox.show("FuguFishing", player,
                            Component.text(
                                    inNabura
                                            ? "§6◆ 溶岩ナブラに着水！ (Rare以上+10% / 待ち時間-25%)"
                                            : "§6◆ 溶岩に浮きを着水…アタリを待っています"));
                }
                continue;
            }

            if (!inLava) {
                continue;
            }
            keepBobberAfloat(hook);

            if (session.phase == HookPhase.LAVA_WAITING) {
                if (tickCounter % 5L == 0L) {
                    hook.getWorld().spawnParticle(Particle.SMOKE, hLoc.clone().add(0.0, 0.25, 0.0), 2, 0.12, 0.05, 0.12, 0.01);
                }
                if (now >= session.phaseDeadlineMs) {
                    session.phase = HookPhase.LAVA_BITING;
                    session.phaseDeadlineMs = now + BITE_WINDOW_MS;
                    hook.getWorld().spawnParticle(Particle.LAVA, hLoc.clone().add(0.0, 0.2, 0.0), 10, 0.25, 0.15, 0.25, 0.05);
                    hook.getWorld().spawnParticle(Particle.FLAME, hLoc.clone().add(0.0, 0.2, 0.0), 14, 0.30, 0.20, 0.30, 0.04);
                    hook.getWorld().playSound(hLoc, Sound.BLOCK_LAVA_POP, 1.0f, 1.15f);
                    player.playSound(player.getLocation(), Sound.BLOCK_LAVA_POP, 0.9f, 1.35f);
                    ActionBarOutbox.show("FuguFishing", player, Component.text("§6◆ 溶岩の魚が食いついた！今すぐ右クリックで引き上げろ！"));
                }
            } else if (session.phase == HookPhase.LAVA_BITING) {
                hook.getWorld().spawnParticle(Particle.FLAME, hLoc.clone().add(0.0, 0.25, 0.0), 3, 0.15, 0.10, 0.15, 0.02);
                if (now >= session.phaseDeadlineMs) {
                    session.phase = HookPhase.LAVA_WAITING;
                    session.phaseDeadlineMs = now + computeWaitMs(player, hLoc);
                    ActionBarOutbox.show("FuguFishing", player, Component.text("§7溶岩の魚に逃げられた…再びアタリを待っています"));
                }
            }
        }
    }

    private long computeWaitMs(Player player, Location hookLoc) {
        double base = MIN_WAIT_MS + ThreadLocalRandom.current().nextDouble() * (MAX_WAIT_MS - MIN_WAIT_MS);
        int lureLv = FishingRodHelper.readLureLevel(player, config.luckLevelCap());
        double lureDiscount = lureLv <= 0 ? 0.0 : Math.min(0.40, 0.10 * lureLv);
        double mult = 1.0 - lureDiscount;
        if (FishingRodHelper.inspectActiveBait(player).map(b -> b.type() == BaitType.MAGMA_BAIT).orElse(false)) {
            mult *= 0.80;
        }
        if (naburaService.isInNabura(hookLoc)) {
            mult *= 0.75;
        }
        return Math.max(FLOOR_WAIT_MS, Math.round(base * mult));
    }

    private static boolean isInOrOnLava(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        Block at = loc.getBlock();
        if (at.getType() == Material.LAVA) {
            return true;
        }
        Block below = loc.clone().subtract(0.0, 0.85, 0.0).getBlock();
        return below.getType() == Material.LAVA;
    }

    private static void keepBobberAfloat(FishHook hook) {
        Location loc = hook.getLocation();
        Vector vel = hook.getVelocity();
        if (loc.getBlock().getType() == Material.LAVA) {
            hook.setVelocity(new Vector(vel.getX() * 0.45, 0.06, vel.getZ() * 0.45));
        } else {
            hook.setVelocity(new Vector(vel.getX() * 0.55, Math.max(-0.02, vel.getY() * 0.5), vel.getZ() * 0.55));
        }
    }
}
