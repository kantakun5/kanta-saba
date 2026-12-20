package dev.fugu.raid;

import dev.fugu.raid.actionbar.RaidActionBarCompat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Dedicated lift-pad multi-floor transport service.
 *
 * <p>Activated exclusively by right-clicking the lift pad button ({@code POLISHED_BLACKSTONE_BUTTON})
 * or its copper base ({@code COPPER_BLOCK}), charging for 2.0 seconds using a monotonic clock
 * before performing an internal teleport. Jump and sneak events never trigger lifts.
 */
public final class RaidLiftService implements Listener {
    public static final long CHARGE_DURATION_NANOS = 2_000_000_000L;
    public static final double MAX_CHARGE_DISTANCE_BLOCKS = 2.5;
    private static final double MAX_CHARGE_DISTANCE_SQUARED =
            MAX_CHARGE_DISTANCE_BLOCKS * MAX_CHARGE_DISTANCE_BLOCKS;

    public enum ChargeStepStatus {
        CHARGING,
        READY,
        CANCELLED_DISTANCE,
        CANCELLED_STATE
    }

    public record ActiveCharge(
            UUID playerId,
            RaidElevatorGraph.BlockKey padKey,
            RaidElevatorGraph.FloorTarget destination,
            boolean up,
            long startNanos,
            long durationNanos,
            String startedRunId,
            int lastTickBucket) {
        public ActiveCharge withLastTickBucket(int bucket) {
            return new ActiveCharge(
                    playerId,
                    padKey,
                    destination,
                    up,
                    startNanos,
                    durationNanos,
                    startedRunId,
                    bucket);
        }
    }

    public record ChargeStepResult(ChargeStepStatus status, double progress) {}

    private final String worldName;
    private final long cooldownNanos;
    private final LongSupplier nanoClock;
    private final RaidElevatorGraph graph = new RaidElevatorGraph();
    private final Map<UUID, Long> cooldownUntilNanos = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveCharge> activeCharges = new ConcurrentHashMap<>();

    private volatile BooleanSupplier placingGuard = () -> false;
    private volatile BiPredicate<Player, Location> teleportCallback;
    private volatile Supplier<String> activeRunIdSupplier = () -> null;
    private volatile Predicate<UUID> activeParticipantPredicate = uuid -> false;
    private volatile BukkitTask tickTask;

    public RaidLiftService(String worldName, long cooldownMillis) {
        this(worldName, cooldownMillis, System::nanoTime);
    }

    public RaidLiftService(String worldName, long cooldownMillis, LongSupplier nanoClock) {
        this.worldName = Objects.requireNonNull(worldName, "worldName");
        this.cooldownNanos = Math.max(0L, cooldownMillis) * 1_000_000L;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    public RaidLiftService(
            String worldName,
            long cooldownMillis,
            BooleanSupplier placingGuard,
            BiPredicate<Player, Location> teleportCallback) {
        this(worldName, cooldownMillis, System::nanoTime);
        bindWorldGuard(placingGuard, teleportCallback);
    }

    public void bindWorldGuard(
            BooleanSupplier placingGuard, BiPredicate<Player, Location> teleportCallback) {
        this.placingGuard = placingGuard == null ? () -> false : placingGuard;
        this.teleportCallback = teleportCallback;
    }

    public void bindRunContext(
            Supplier<String> activeRunIdSupplier, Predicate<UUID> activeParticipantPredicate) {
        this.activeRunIdSupplier = activeRunIdSupplier == null ? () -> null : activeRunIdSupplier;
        this.activeParticipantPredicate =
                activeParticipantPredicate == null ? uuid -> false : activeParticipantPredicate;
    }

    public void startTickTask(JavaPlugin plugin) {
        stopTickTask();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickCharges, 2L, 2L);
    }

    public void stopTickTask() {
        BukkitTask existing = tickTask;
        tickTask = null;
        if (existing != null) {
            existing.cancel();
        }
    }

    public void link(Location lower, Location upper) {
        graph.link(key(lower), 0, key(upper), 1);
    }

    public void link(RaidElevatorLinkSpec spec) {
        graph.link(spec);
    }

    public void registerAll(List<RaidElevatorLinkSpec> specs) {
        activeCharges.clear();
        graph.clear();
        if (specs == null) {
            return;
        }
        for (RaidElevatorLinkSpec spec : specs) {
            graph.link(spec);
        }
    }

    public void clear() {
        activeCharges.clear();
        graph.clear();
        cooldownUntilNanos.clear();
    }

    public void shutdown() {
        stopTickTask();
        clear();
    }

    public int sensorCount() {
        return graph.sensorCount();
    }

    public int linkCount() {
        return graph.linkCount();
    }

    public boolean hasUp(int x, int y, int z) {
        return graph.hasUp(new RaidElevatorGraph.BlockKey(x, y, z));
    }

    public boolean hasDown(int x, int y, int z) {
        return graph.hasDown(new RaidElevatorGraph.BlockKey(x, y, z));
    }

    public RaidElevatorGraph graph() {
        return graph;
    }

    public boolean isCharging(UUID playerId) {
        return playerId != null && activeCharges.containsKey(playerId);
    }

    public ActiveCharge activeCharge(UUID playerId) {
        return playerId == null ? null : activeCharges.get(playerId);
    }

    public void cancelCharge(UUID playerId) {
        if (playerId != null) {
            activeCharges.remove(playerId);
        }
    }

    public void cancelAllChargesForRunEnd() {
        for (Iterator<Map.Entry<UUID, ActiveCharge>> it = activeCharges.entrySet().iterator();
                it.hasNext(); ) {
            Map.Entry<UUID, ActiveCharge> entry = it.next();
            if (entry.getValue().startedRunId() != null) {
                it.remove();
            }
        }
    }

    /**
     * Resolves lift direction for {@code padKey}: single-direction pads ignore sneak;
     * middle-floor pads go UP on normal right-click and DOWN on shift+right-click.
     */
    public Boolean resolveDirection(RaidElevatorGraph.BlockKey padKey, boolean sneaking) {
        if (padKey == null) {
            return null;
        }
        boolean hasUp = graph.hasUp(padKey);
        boolean hasDown = graph.hasDown(padKey);
        if (!hasUp && !hasDown) {
            return null;
        }
        if (hasUp && !hasDown) {
            return Boolean.TRUE;
        }
        if (!hasUp) {
            return Boolean.FALSE;
        }
        return !sneaking;
    }

    /** Pure-Java charge starter used both by Bukkit interaction and deterministic unit tests. */
    public ActiveCharge tryBeginCharge(
            UUID playerId,
            RaidElevatorGraph.BlockKey padKey,
            boolean sneaking,
            double playerX,
            double playerY,
            double playerZ,
            String activeRunId) {
        if (playerId == null || padKey == null || placingGuard.getAsBoolean()) {
            return null;
        }
        long now = nanoClock.getAsLong();
        Long cdUntil = cooldownUntilNanos.get(playerId);
        if (cdUntil != null && now < cdUntil) {
            return null;
        }
        Boolean dir = resolveDirection(padKey, sneaking);
        if (dir == null) {
            return null;
        }
        if (!isWithinChargeRange(padKey, playerX, playerY, playerZ)) {
            return null;
        }
        RaidElevatorGraph.FloorTarget destination = graph.resolve(padKey, dir);
        if (destination == null) {
            return null;
        }
        ActiveCharge existing = activeCharges.get(playerId);
        if (existing != null
                && existing.padKey().equals(padKey)
                && existing.up() == dir) {
            return existing;
        }
        ActiveCharge charge =
                new ActiveCharge(
                        playerId,
                        padKey,
                        destination,
                        dir,
                        now,
                        CHARGE_DURATION_NANOS,
                        activeRunId,
                        -1);
        activeCharges.put(playerId, charge);
        return charge;
    }

    /** Pure-Java charge tick evaluation using the injected monotonic clock. */
    public ChargeStepResult evaluateChargeStep(
            ActiveCharge charge,
            boolean playerValid,
            boolean inRaidWorld,
            double playerX,
            double playerY,
            double playerZ,
            String currentRunId,
            boolean stillParticipant) {
        if (charge == null || !playerValid || !inRaidWorld || placingGuard.getAsBoolean()) {
            return new ChargeStepResult(ChargeStepStatus.CANCELLED_STATE, 0.0);
        }
        if (charge.startedRunId() != null) {
            if (!charge.startedRunId().equals(currentRunId) || !stillParticipant) {
                return new ChargeStepResult(ChargeStepStatus.CANCELLED_STATE, 0.0);
            }
        }
        if (!isWithinChargeRange(charge.padKey(), playerX, playerY, playerZ)) {
            return new ChargeStepResult(ChargeStepStatus.CANCELLED_DISTANCE, 0.0);
        }
        long elapsed = Math.max(0L, nanoClock.getAsLong() - charge.startNanos());
        if (elapsed >= charge.durationNanos()) {
            return new ChargeStepResult(ChargeStepStatus.READY, 1.0);
        }
        double progress = (double) elapsed / (double) charge.durationNanos();
        return new ChargeStepResult(ChargeStepStatus.CHARGING, Math.max(0.0, Math.min(1.0, progress)));
    }

    public boolean isCooldownActive(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Long until = cooldownUntilNanos.get(playerId);
        return until != null && nanoClock.getAsLong() < until;
    }

    public void recordCooldown(UUID playerId) {
        if (playerId != null && cooldownNanos > 0L) {
            cooldownUntilNanos.put(playerId, nanoClock.getAsLong() + cooldownNanos);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null
                || clicked.getWorld() == null
                || !worldName.equals(clicked.getWorld().getName())) {
            return;
        }
        RaidElevatorGraph.BlockKey padKey = resolveClickedPadKey(clicked);
        if (padKey == null) {
            return;
        }
        boolean preCancelledOrBag =
                event.useInteractedBlock() == org.bukkit.event.Event.Result.DENY
                        || RaidBagSoftDep.isBag(event.getItem());
        event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND || preCancelledOrBag) {
            return;
        }
        Player player = event.getPlayer();
        if (placingGuard.getAsBoolean()) {
            return;
        }
        if (isCooldownActive(player.getUniqueId())) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text("リフト再起動中...", NamedTextColor.YELLOW));
            return;
        }
        String runId = activeRunIdSupplier.get();
        String startedRunId =
                (runId != null && activeParticipantPredicate.test(player.getUniqueId()))
                        ? runId
                        : null;
        Location loc = player.getLocation();
        Boolean desiredDir = resolveDirection(padKey, player.isSneaking());
        ActiveCharge previous = activeCharges.get(player.getUniqueId());
        boolean samePadAndDir =
                previous != null
                        && previous.padKey().equals(padKey)
                        && desiredDir != null
                        && previous.up() == desiredDir;
        ActiveCharge charge =
                tryBeginCharge(
                        player.getUniqueId(),
                        padKey,
                        player.isSneaking(),
                        loc.getX(),
                        loc.getY(),
                        loc.getZ(),
                        startedRunId);
        if (charge == null) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text("リフト盤に近づいて右クリックしてください", NamedTextColor.YELLOW));
            return;
        }
        if (samePadAndDir) {
            return;
        }
        if (player.getWorld() != null && loc != null) {
            player.playSound(loc, Sound.BLOCK_BEACON_ACTIVATE, 0.55f, charge.up() ? 1.35f : 0.95f);
        }
        sendChargingFeedback(player, charge, 0.0, true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        ActiveCharge charge = activeCharges.get(player.getUniqueId());
        if (charge == null) {
            return;
        }
        Location to = event.getTo();
        if (to == null
                || to.getWorld() == null
                || !worldName.equals(to.getWorld().getName())
                || !isWithinChargeRange(charge.padKey(), to.getX(), to.getY(), to.getZ())) {
            activeCharges.remove(player.getUniqueId(), charge);
            RaidActionBarCompat.show("FuguRaid", player, Component.text("リフト盤から離れたためキャンセルしました", NamedTextColor.RED));
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        cancelCharge(event.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (!worldName.equals(player.getWorld().getName())) {
            cancelCharge(player.getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        activeCharges.remove(uuid);
        cooldownUntilNanos.remove(uuid);
    }

    void tickCharges() {
        if (activeCharges.isEmpty()) {
            return;
        }
        String currentRunId = activeRunIdSupplier.get();
        for (ActiveCharge charge : List.copyOf(activeCharges.values())) {
            UUID uuid = charge.playerId();
            Player player = Bukkit.getPlayer(uuid);
            boolean valid = player != null && player.isOnline() && !player.isDead();
            boolean inRaid =
                    valid
                            && player.getWorld() != null
                            && worldName.equals(player.getWorld().getName());
            Location loc = valid ? player.getLocation() : null;
            ChargeStepResult step =
                    evaluateChargeStep(
                            charge,
                            valid,
                            inRaid,
                            loc != null ? loc.getX() : 0.0,
                            loc != null ? loc.getY() : 0.0,
                            loc != null ? loc.getZ() : 0.0,
                            currentRunId,
                            activeParticipantPredicate.test(uuid));
            switch (step.status()) {
                case CANCELLED_DISTANCE -> {
                    activeCharges.remove(uuid, charge);
                    if (valid) {
                        RaidActionBarCompat.show("FuguRaid", player,
                                Component.text("リフト盤から離れたためキャンセルしました", NamedTextColor.RED));
                        player.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                    }
                }
                case CANCELLED_STATE -> activeCharges.remove(uuid, charge);
                case CHARGING -> {
                    int bucket = (int) (step.progress() * 5.0);
                    boolean soundBeat = bucket != charge.lastTickBucket();
                    if (soundBeat) {
                        activeCharges.replace(uuid, charge, charge.withLastTickBucket(bucket));
                    }
                    sendChargingFeedback(player, charge, step.progress(), soundBeat);
                }
                case READY -> {
                    activeCharges.remove(uuid, charge);
                    completeTeleport(player, charge);
                }
            }
        }
    }

    private void sendChargingFeedback(
            Player player, ActiveCharge charge, double progress, boolean withEffects) {
        Set<String> channels = player.getListeningPluginChannels();
        boolean hasCompanionHud = channels != null && channels.contains(RaidHudWireCodec.CHANNEL);
        if (!hasCompanionHud) {
            String bar = formatProgressBar(progress);
            double remSec = Math.max(0.0, (1.0 - progress) * (charge.durationNanos() / 1_000_000_000.0));
            int targetDisplayFloor = charge.destination().targetFloor() + 1;
            String arrow = charge.up() ? "▲ " + targetDisplayFloor + "F へ上昇" : "▼ " + targetDisplayFloor + "F へ下降";
            String hint =
                    graph.hasUp(charge.padKey()) && graph.hasDown(charge.padKey())
                            ? (charge.up() ? " (Shiftで下降)" : " (通常で上昇)")
                            : "";
            NamedTextColor color = charge.up() ? NamedTextColor.AQUA : NamedTextColor.YELLOW;
            RaidActionBarCompat.show("FuguRaid", player,
                    Component.text(
                            String.format(
                                    Locale.ROOT,
                                    "%s [%s] %.1fs%s",
                                    arrow,
                                    bar,
                                    remSec,
                                    hint),
                            color));
        }
        if (withEffects && player.getWorld() != null) {
            World w = player.getWorld();
            Location center =
                    new Location(
                            w,
                            charge.padKey().x() + 0.5,
                            charge.padKey().y() + 0.25,
                            charge.padKey().z() + 0.5);
            w.spawnParticle(Particle.END_ROD, center, 2, 0.30, 0.12, 0.30, 0.015);
            w.spawnParticle(Particle.PORTAL, center, 3, 0.30, 0.12, 0.30, 0.03);
            float pitch = 0.8f + (float) (progress * 0.8);
            player.playSound(center, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.45f, pitch);
        }
    }

    private void completeTeleport(Player player, ActiveCharge charge) {
        World world = player.getWorld();
        if (world == null || !worldName.equals(world.getName())) {
            return;
        }
        RaidElevatorGraph.FloorTarget destination = charge.destination();
        Block destPad = world.getBlockAt(destination.x(), destination.y(), destination.z());
        Block destFeet = world.getBlockAt(destination.x(), destination.y() + 1, destination.z());
        Block destHead = world.getBlockAt(destination.x(), destination.y() + 2, destination.z());
        if (!isSafeDestination(destPad, destFeet, destHead)) {
            RaidActionBarCompat.show("FuguRaid", player,
                    Component.text("着地先のリフト安全確認に失敗したため移動を中断しました", NamedTextColor.RED));
            return;
        }
        Location to =
                new Location(
                        world,
                        destination.x() + 0.5,
                        RaidCoordinates.feetYFromDetectorY(destination.y()),
                        destination.z() + 0.5,
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch());
        BiPredicate<Player, Location> callback = teleportCallback;
        boolean ok = callback != null ? callback.test(player, to) : player.teleport(to);
        if (!ok) {
            return;
        }
        player.setFallDistance(0);
        recordCooldown(player.getUniqueId());
        player.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 0.65f, 1.35f);
        world.spawnParticle(Particle.PORTAL, to, 28, 0.35, 0.6, 0.35, 0.05);
        world.spawnParticle(Particle.END_ROD, to, 14, 0.35, 0.6, 0.35, 0.03);
        String directionLabel = charge.up() ? "▲ 上階へ" : "▼ 下階へ";
        int displayFloor = destination.targetFloor() + 1;
        RaidActionBarCompat.show("FuguRaid", player,
                Component.text(directionLabel + " (" + displayFloor + "F)", NamedTextColor.AQUA));
    }

    private RaidElevatorGraph.BlockKey resolveClickedPadKey(Block clicked) {
        Material type = clicked.getType();
        if (type == Material.POLISHED_BLACKSTONE_BUTTON) {
            RaidElevatorGraph.BlockKey k = key(clicked);
            return (graph.hasUp(k) || graph.hasDown(k)) ? k : null;
        }
        if (type == Material.COPPER_BLOCK) {
            Block above = clicked.getRelative(BlockFace.UP);
            if (above.getType() == Material.POLISHED_BLACKSTONE_BUTTON) {
                RaidElevatorGraph.BlockKey k = key(above);
                return (graph.hasUp(k) || graph.hasDown(k)) ? k : null;
            }
        }
        return null;
    }

    static boolean isWithinChargeRange(
            RaidElevatorGraph.BlockKey padKey, double playerX, double playerY, double playerZ) {
        if (padKey == null) {
            return false;
        }
        double dx = playerX - (padKey.x() + 0.5);
        double dy = playerY - padKey.y();
        double dz = playerZ - (padKey.z() + 0.5);
        return (dx * dx + dy * dy + dz * dz) <= MAX_CHARGE_DISTANCE_SQUARED;
    }

    static boolean isSafeDestination(Block destPad, Block destFeet, Block destHead) {
        if (destPad == null
                || destPad.getType() != Material.POLISHED_BLACKSTONE_BUTTON
                || !isSafeLandingSpace(destFeet)
                || !isSafeLandingSpace(destHead)) {
            return false;
        }
        Block support = destPad.getRelative(BlockFace.DOWN);
        return support == null || isSafeSupportBlock(support);
    }

    static boolean isSafeSupportBlock(Block support) {
        return support != null
                && !support.isPassable()
                && !support.isLiquid()
                && !support.getType().isAir()
                && isSafeLandingMaterial(support.getType());
    }

    static boolean isSafeLandingMaterial(Material type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case LAVA,
                    WATER,
                    FIRE,
                    SOUL_FIRE,
                    CAMPFIRE,
                    SOUL_CAMPFIRE,
                    CACTUS,
                    SWEET_BERRY_BUSH,
                    WITHER_ROSE,
                    POWDER_SNOW,
                    COBWEB,
                    POINTED_DRIPSTONE -> false;
            default -> true;
        };
    }

    static boolean isSafeLandingSpace(Block block) {
        return block != null
                && block.isPassable()
                && !block.isLiquid()
                && isSafeLandingMaterial(block.getType());
    }

    static String formatProgressBar(double progress) {
        int filled = Math.max(0, Math.min(10, (int) Math.round(progress * 10.0)));
        return "█".repeat(filled) + "░".repeat(10 - filled);
    }

    private static RaidElevatorGraph.BlockKey key(Location location) {
        return new RaidElevatorGraph.BlockKey(
                location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    private static RaidElevatorGraph.BlockKey key(Block block) {
        return new RaidElevatorGraph.BlockKey(block.getX(), block.getY(), block.getZ());
    }
}
