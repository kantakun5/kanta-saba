package dev.fugu.raid;

import dev.fugu.raid.actionbar.RaidActionBarCompat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.util.Vector;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Manages Wave 3A party downed state (15s monotonic rescue timer, 2.5s proximity crouch or
 * right-click revive within 3.0m, invulnerability during downed grace window, total-wipe
 * settlement, and guaranteed debuff cleanup on all exit paths).
 */
public final class RaidDownedService implements Listener {
    public static final long DOWNED_DURATION_NANOS = 15_000_000_000L;
    public static final long REVIVE_DURATION_NANOS = 2_500_000_000L;
    public static final long SYRINGE_IMMUNITY_NANOS = 3_000_000_000L;
    /** B-230 G7-M40-04: post-revive invulnerability for normal (crouch/click) revives. */
    public static final long NORMAL_REVIVE_IMMUNITY_NANOS = 2_000_000_000L;
    public static final double REVIVE_RADIUS = 3.0;
    public static final double REVIVE_RADIUS_SQUARED = REVIVE_RADIUS * REVIVE_RADIUS;
    private static final long INTERACT_HOLD_WINDOW_NANOS = 800_000_000L;
    private static final long TICK_PERIOD_TICKS = 2L;

    private record ReviveProgress(UUID rescuerId, long startedNanos) {}

    private final JavaPlugin plugin;
    private final RaidWorldService worldService;
    private final LongSupplier nanoClock;
    private final Map<UUID, Long> downedDeadlinesNanos = new ConcurrentHashMap<>();
    private final Map<UUID, ReviveProgress> reviveByDowned = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, Long>> lastInteractRescueNanos = new ConcurrentHashMap<>();
    private final Map<UUID, Long> damageImmuneUntilNanos = new ConcurrentHashMap<>();

    private volatile RaidRunService runService;
    private volatile java.util.function.BiConsumer<UUID, UUID> reviveCallback;
    private volatile BukkitTask tickTask;

    public RaidDownedService(JavaPlugin plugin, RaidWorldService worldService) {
        this(plugin, worldService, System::nanoTime);
    }

    public RaidDownedService(
            JavaPlugin plugin, RaidWorldService worldService, LongSupplier nanoClock) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    public void bindRunService(RaidRunService runService) {
        this.runService = runService;
    }

    public void setReviveCallback(java.util.function.BiConsumer<UUID, UUID> reviveCallback) {
        this.reviveCallback = reviveCallback;
    }

    public void startTask() {
        stopTask();
        if (!plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        var scheduler = Bukkit.getScheduler();
        if (scheduler == null) {
            return;
        }
        try {
            tickTask =
                    scheduler
                            .runTaskTimer(
                                    plugin,
                                    () -> tick(nanoClock.getAsLong()),
                                    TICK_PERIOD_TICKS,
                                    TICK_PERIOD_TICKS);
        } catch (IllegalPluginAccessException ignored) {
            plugin.getLogger().fine("Downed tick task start skipped during shutdown: " + ignored.getMessage());
        }
    }

    public void stopTask() {
        BukkitTask existing = tickTask;
        tickTask = null;
        if (existing != null) {
            existing.cancel();
        }
    }

    public boolean isDowned(UUID playerId) {
        return playerId != null && downedDeadlinesNanos.containsKey(playerId);
    }

    public List<UUID> downedPlayerIds() {
        return List.copyOf(downedDeadlinesNanos.keySet());
    }

    public boolean isDamageImmune(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Long until = damageImmuneUntilNanos.get(playerId);
        if (until == null) {
            return false;
        }
        if (nanoClock.getAsLong() >= until) {
            damageImmuneUntilNanos.remove(playerId, until);
            return false;
        }
        return true;
    }

    /**
     * Instantly revives a downed participant via {@code revive_syringe} with 60% HP and 3s full
     * damage immunity.
     */
    public boolean instantReviveBySyringe(Player downed, Player rescuer) {
        if (downed == null || rescuer == null) {
            return false;
        }
        UUID downedId = downed.getUniqueId();
        UUID rescuerId = rescuer.getUniqueId();
        if (downedId.equals(rescuerId) || isDowned(rescuerId) || !isDowned(downedId)) {
            return false;
        }
        downedDeadlinesNanos.remove(downedId);
        reviveByDowned.remove(downedId);
        lastInteractRescueNanos.remove(downedId);
        clearDownedEffects(downed);

        double maxHp = resolveMaxHealth(downed);
        downed.setHealth(Math.max(2.0, Math.min(maxHp, maxHp * 0.60)));
        damageImmuneUntilNanos.put(downedId, nanoClock.getAsLong() + SYRINGE_IMMUNITY_NANOS);
        try {
            downed.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 60, 1, true, true));
            downed.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, 0, true, true));
        } catch (RuntimeException | LinkageError ignored) {
            // Mock player safety
        }
        Location loc = downed.getLocation();
        if (loc != null && loc.getWorld() != null) {
            try {
                loc.getWorld().spawnParticle(Particle.HEART, loc.clone().add(0, 1.2, 0), 16, 0.45, 0.45, 0.45, 0.02);
                loc.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, loc.clone().add(0, 1.0, 0), 20, 0.5, 0.5, 0.5, 0.08);
            } catch (RuntimeException | LinkageError ignored) {
                plugin.getLogger().fine("Syringe revive particle effect failed: " + ignored.getMessage());
            }
            safePlaySound(loc.getWorld(), loc, Sound.ITEM_TOTEM_USE, 0.7f, 1.45f);
        }
        java.util.function.BiConsumer<UUID, UUID> cb = this.reviveCallback;
        if (cb != null) {
            try {
                cb.accept(rescuerId, downedId);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Revive callback failed (syringe)", ex);
            }
        }
        List<UUID> participants = runService != null ? runService.activeParticipants() : List.of(rescuerId, downedId);
        notifyParticipants(
                participants,
                rescuer.getName() + " が蘇生注射器で " + downed.getName() + " を即時蘇生！（3秒無敵）",
                NamedTextColor.LIGHT_PURPLE);
        return true;
    }

    public int downedRemainingMs(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        Long deadline = downedDeadlinesNanos.get(playerId);
        if (deadline == null) {
            return 0;
        }
        long rem = Math.max(0L, deadline - nanoClock.getAsLong());
        return (int) Math.min(Integer.MAX_VALUE, rem / 1_000_000L);
    }

    /**
     * Evaluates lethal raid damage for {@code victim}.
     *
     * @return {@code true} if victim entered 15s DOWNED state (callers keep {@code reviveHealth=2.0}),
     *     or {@code false} if solo or party wipe occurred and victim was settled immediately.
     */
    public boolean tryEnterDownedOrHandleWipe(Player victim) {
        if (victim == null || runService == null || !runService.isRunActive()) {
            return false;
        }
        UUID victimId = victim.getUniqueId();
        if (!runService.isActiveParticipant(victimId)) {
            return false;
        }
        if (downedDeadlinesNanos.containsKey(victimId)) {
            // B-230 G7-M40-04: an already-downed player whose death recurs must still
            // evaluate the wipe: continue while a rescuer remains standing, otherwise run
            // the party wipe exactly once (wipe helpers clear entries before settling).
            List<UUID> currentParticipants = runService.activeParticipants();
            if (!hasAnyStandingAlly(currentParticipants)) {
                wipeAllDownedAndClear();
                return false;
            }
            return true;
        }

        List<UUID> participants = runService.activeParticipants();
        if (!hasOtherStandingAlly(victimId, participants)) {
            wipeAllDownedAndClear();
            return false;
        }

        long now = nanoClock.getAsLong();
        downedDeadlinesNanos.put(victimId, now + DOWNED_DURATION_NANOS);
        reviveByDowned.remove(victimId);
        runService.cancelExtraction(victim, "ダウンしたため抽出を中断しました");
        RaidLiftService lift = worldService.liftService();
        if (lift != null) {
            lift.cancelCharge(victimId);
        }
        try {
            victim.closeInventory();
        } catch (RuntimeException | LinkageError ignored) {
            // Mock player safety
        }
        applyDownedEffects(victim);
        notifyParticipants(
                participants,
                victim.getName() + " がダウン！3m以内でしゃがみ／右クリック 2.5秒で救助可能！",
                NamedTextColor.RED);
        return true;
    }

    public void clearPlayerState(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        downedDeadlinesNanos.remove(uuid);
        reviveByDowned.remove(uuid);
        lastInteractRescueNanos.remove(uuid);
        damageImmuneUntilNanos.remove(uuid);
        clearDownedEffects(player);
    }

    public void clearAllAndRestoreOnlinePlayers() {
        stopTask();
        List<UUID> prev = new ArrayList<>(downedDeadlinesNanos.keySet());
        downedDeadlinesNanos.clear();
        reviveByDowned.clear();
        lastInteractRescueNanos.clear();
        damageImmuneUntilNanos.clear();
        if (Bukkit.getServer() == null) {
            return;
        }
        for (UUID id : prev) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                clearDownedEffects(p);
            }
        }
    }

    public void shutdown() {
        clearAllAndRestoreOnlinePlayers();
    }

    void recordInteractRescue(UUID rescuerId, UUID downedId, long nowNanos) {
        if (rescuerId == null || downedId == null || rescuerId.equals(downedId)) {
            return;
        }
        lastInteractRescueNanos
                .computeIfAbsent(downedId, ignored -> new ConcurrentHashMap<>())
                .put(rescuerId, nowNanos);
    }

    void tick(long nowNanos) {
        if (runService == null || !runService.isRunActive()) {
            if (!downedDeadlinesNanos.isEmpty()) {
                clearAllAndRestoreOnlinePlayers();
            }
            return;
        }
        if (downedDeadlinesNanos.isEmpty()) {
            return;
        }
        List<UUID> participants = runService.activeParticipants();
        if (!hasAnyStandingAlly(participants)) {
            triggerPartyWipe(participants);
            return;
        }

        for (Map.Entry<UUID, Long> entry : List.copyOf(downedDeadlinesNanos.entrySet())) {
            UUID downedId = entry.getKey();
            long deadline = entry.getValue();
            Player downedPlayer = Bukkit.getPlayer(downedId);
            if (downedPlayer == null
                    || !downedPlayer.isOnline()
                    || !runService.isActiveParticipant(downedId)) {
                downedDeadlinesNanos.remove(downedId);
                reviveByDowned.remove(downedId);
                continue;
            }
            if (nowNanos >= deadline) {
                downedDeadlinesNanos.remove(downedId);
                reviveByDowned.remove(downedId);
                clearDownedEffects(downedPlayer);
                downedPlayer.sendMessage("§c救助が間に合わず力尽きました…（15秒経過）");
                runService.settleDeath(downedPlayer);
                continue;
            }
            evaluateRescueFor(downedPlayer, participants, nowNanos);
        }

        // Re-check wipe after any timeout settlement.
        List<UUID> remaining = runService.activeParticipants();
        if (!downedDeadlinesNanos.isEmpty() && !hasAnyStandingAlly(remaining)) {
            triggerPartyWipe(remaining);
        }
    }

    private void evaluateRescueFor(Player downedPlayer, List<UUID> participants, long nowNanos) {
        UUID downedId = downedPlayer.getUniqueId();
        Location downedLoc = downedPlayer.getLocation();
        if (downedLoc == null) {
            reviveByDowned.remove(downedId);
            return;
        }
        Player activeRescuer = findActiveRescuer(downedId, downedLoc, participants, nowNanos);
        if (activeRescuer == null) {
            reviveByDowned.remove(downedId);
            return;
        }
        ReviveProgress current = reviveByDowned.get(downedId);
        if (current == null || !current.rescuerId().equals(activeRescuer.getUniqueId())) {
            current = new ReviveProgress(activeRescuer.getUniqueId(), nowNanos);
            reviveByDowned.put(downedId, current);
        }
        long elapsed = Math.max(0L, nowNanos - current.startedNanos());
        if (elapsed >= REVIVE_DURATION_NANOS) {
            completeRevive(downedPlayer, activeRescuer, participants);
            return;
        }
        int pct = (int) Math.min(99, Math.round((elapsed * 100.0) / REVIVE_DURATION_NANOS));
        RaidActionBarCompat.show("FuguRaid", activeRescuer,
                Component.text("蘇生中 (" + downedPlayer.getName() + "): " + pct + "%", NamedTextColor.GREEN));
        RaidActionBarCompat.show("FuguRaid", downedPlayer,
                Component.text(activeRescuer.getName() + " が蘇生中: " + pct + "%", NamedTextColor.AQUA));
    }

    private Player findActiveRescuer(
            UUID downedId, Location downedLoc, List<UUID> participants, long nowNanos) {
        Map<UUID, Long> clickMap = lastInteractRescueNanos.get(downedId);
        for (UUID candidateId : participants) {
            if (candidateId == null || candidateId.equals(downedId) || isDowned(candidateId)) {
                continue;
            }
            Player candidate = Bukkit.getPlayer(candidateId);
            if (candidate == null
                    || !candidate.isOnline()
                    || candidate.isDead()
                    || !worldService.isInRaid(candidate)) {
                continue;
            }
            Location cLoc = candidate.getLocation();
            if (cLoc == null
                    || cLoc.getWorld() == null
                    || !cLoc.getWorld().equals(downedLoc.getWorld())
                    || cLoc.distanceSquared(downedLoc) > REVIVE_RADIUS_SQUARED) {
                continue;
            }
            boolean sneaking = candidate.isSneaking();
            boolean recentClick =
                    clickMap != null
                            && nowNanos - clickMap.getOrDefault(candidateId, 0L)
                                    <= INTERACT_HOLD_WINDOW_NANOS;
            if (sneaking || recentClick) {
                return candidate;
            }
        }
        return null;
    }

    private void completeRevive(Player downed, Player rescuer, List<UUID> participants) {
        UUID downedId = downed.getUniqueId();
        downedDeadlinesNanos.remove(downedId);
        reviveByDowned.remove(downedId);
        lastInteractRescueNanos.remove(downedId);
        clearDownedEffects(downed);

        double maxHp = resolveMaxHealth(downed);
        downed.setHealth(Math.max(2.0, Math.min(maxHp, maxHp * 0.50)));
        // B-230 G7-M40-04: 2s damage immunity after a normal revive (syringe keeps its 3s).
        damageImmuneUntilNanos.put(
                downedId, nanoClock.getAsLong() + NORMAL_REVIVE_IMMUNITY_NANOS);
        try {
            downed.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 40, 1, true, true));
        } catch (RuntimeException | LinkageError ignored) {
            // Mock player safety
        }
        Location loc = downed.getLocation();
        if (loc != null && loc.getWorld() != null) {
            loc.getWorld().spawnParticle(Particle.HEART, loc.clone().add(0, 1.2, 0), 12, 0.4, 0.4, 0.4, 0.02);
            safePlaySound(loc.getWorld(), loc, Sound.ITEM_TOTEM_USE, 0.5f, 1.4f);
        }
        java.util.function.BiConsumer<UUID, UUID> cb = this.reviveCallback;
        if (cb != null) {
            try {
                cb.accept(rescuer.getUniqueId(), downedId);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Revive callback failed", ex);
            }
        }
        notifyParticipants(
                participants,
                rescuer.getName() + " が " + downed.getName() + " を蘇生しました！",
                NamedTextColor.GREEN);
    }

    private void wipeAllDownedAndClear() {
        for (UUID downedId : List.copyOf(downedDeadlinesNanos.keySet())) {
            downedDeadlinesNanos.remove(downedId);
            reviveByDowned.remove(downedId);
            lastInteractRescueNanos.remove(downedId);
            Player p = Bukkit.getPlayer(downedId);
            if (p != null) {
                clearDownedEffects(p);
                if (p.isOnline() && runService.isActiveParticipant(downedId)) {
                    p.sendMessage("§cパーティ全員がダウンしたため全滅しました。");
                    runService.settleDeath(p);
                }
            }
        }
    }

    private void triggerPartyWipe(List<UUID> participants) {
        for (UUID downedId : List.copyOf(downedDeadlinesNanos.keySet())) {
            downedDeadlinesNanos.remove(downedId);
            reviveByDowned.remove(downedId);
            lastInteractRescueNanos.remove(downedId);
            Player p = Bukkit.getPlayer(downedId);
            if (p != null) {
                clearDownedEffects(p);
                if (p.isOnline() && runService.isActiveParticipant(downedId)) {
                    p.sendMessage("§cパーティ全滅によりレイド失敗となりました。");
                    runService.settleDeath(p);
                }
            }
        }
    }

    boolean hasOtherStandingAlly(UUID victimId, List<UUID> participants) {
        if (participants == null) {
            return false;
        }
        for (UUID id : participants) {
            if (id == null || id.equals(victimId) || isDowned(id)) {
                continue;
            }
            Player ally = Bukkit.getServer() != null ? Bukkit.getPlayer(id) : null;
            if (ally != null && ally.isOnline() && !ally.isDead() && worldService.isInRaid(ally)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasAnyStandingAlly(List<UUID> participants) {
        if (participants == null) {
            return false;
        }
        for (UUID id : participants) {
            if (id == null || isDowned(id)) {
                continue;
            }
            Player ally = Bukkit.getPlayer(id);
            if (ally != null && ally.isOnline() && !ally.isDead() && worldService.isInRaid(ally)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ Event Handlers

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player
                && (isDowned(player.getUniqueId()) || isDamageImmune(player.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && isDowned(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (isDowned(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /** B-230 G7-M40-04: downed players cannot drop items (Q). */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        if (isDowned(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /** B-230 G7-M40-04: downed players cannot swap main/off hand. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerSwapHandItems(PlayerSwapHandItemsEvent event) {
        if (isDowned(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /**
     * B-230 G7-M40-04: suppress jumping while downed without the unsafe
     * {@code JUMP_BOOST 128} potion (which launched players). Upward velocity and rising
     * movement are flattened; horizontal movement is preserved.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (!isDowned(player.getUniqueId())) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        double velY = player.getVelocity() != null ? player.getVelocity().getY() : 0.0;
        boolean rising = to != null && from != null && to.getY() > from.getY() + 1e-9;
        if (shouldSuppressJumpVelocity(true, velY, rising)) {
            Vector vel = player.getVelocity();
            player.setVelocity(new Vector(vel.getX(), 0.0, vel.getZ()));
            if (to != null && from != null && rising) {
                Location clamped = to.clone();
                clamped.setY(from.getY());
                event.setTo(clamped);
            }
        }
    }

    static boolean shouldSuppressJumpVelocity(boolean downed, double velY, boolean rising) {
        return downed && (velY > 0.01 || rising);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player && isDowned(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && isDowned(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && isDowned(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Player target)) {
            return;
        }
        Player rescuer = event.getPlayer();
        if (isDowned(rescuer.getUniqueId()) || !isDowned(target.getUniqueId())) {
            return;
        }
        recordInteractRescue(rescuer.getUniqueId(), target.getUniqueId(), nanoClock.getAsLong());
    }

    // ------------------------------------------------------------------ Potion & Effects

    static void applyDownedEffects(Player player) {
        if (player == null) {
            return;
        }
        try {
            // B-230 G7-M40-04: no JUMP_BOOST 128 (unsafe launch); jump suppression is handled
            // by onPlayerMove velocity flattening plus this severe slowness.
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 400, 10, true, false));
            player.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 400, 0, true, false));
        } catch (RuntimeException | LinkageError ignored) {
            // Mock/test double safety
        }
    }

    static void clearDownedEffects(Player player) {
        if (player == null) {
            return;
        }
        try {
            player.removePotionEffect(PotionEffectType.SLOWNESS);
            // Legacy cleanup: removes JUMP_BOOST left by pre-B-230 downed effects.
            player.removePotionEffect(PotionEffectType.JUMP_BOOST);
            player.removePotionEffect(PotionEffectType.GLOWING);
        } catch (RuntimeException | LinkageError ignored) {
            // Mock/test double safety
        }
    }

    private static double resolveMaxHealth(Player player) {
        AttributeInstance attr = player.getAttribute(Attribute.MAX_HEALTH);
        double max = attr != null ? attr.getValue() : 20.0;
        if (!Double.isFinite(max) || max < 1.0) {
            return 20.0;
        }
        return max;
    }

    private static void safePlaySound(
            World world, Location loc, Sound sound, float volume, float pitch) {
        if (world == null || loc == null || Bukkit.getServer() == null || Bukkit.getVersion() == null) {
            return;
        }
        try {
            world.playSound(loc, sound, volume, pitch);
        } catch (RuntimeException | LinkageError ignored) {
            // Mock safety
        }
    }

    private static void notifyParticipants(
            List<UUID> participants, String message, NamedTextColor color) {
        if (participants == null || Bukkit.getServer() == null) {
            return;
        }
        for (UUID id : participants) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                RaidActionBarCompat.show("FuguRaid", p, Component.text(message, color));
            }
        }
    }
}
