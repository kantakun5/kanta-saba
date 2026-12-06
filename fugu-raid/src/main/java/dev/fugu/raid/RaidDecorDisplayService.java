package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Bukkit runtime service for B-159 Display Entity decorations, Paper native interpolation
 * animations, live chest/gimmick visual transitions, per-theme ambient particles &amp; subtle sound,
 * plugin chunk-ticket retention, and strict PDC-scoped entity cleanup.
 */
public final class RaidDecorDisplayService implements Listener {
    public static final NamespacedKey DECOR_DISPLAY_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:decor_display"));
    public static final NamespacedKey DECOR_RUN_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:decor_run_id"));
    public static final String DECOR_SCOREBOARD_TAG = "fugu_raid_decor";
    public static final float DEFAULT_VIEW_RANGE = 0.75f;

    private static final long TICK_PERIOD_TICKS = 10L;
    private static final double ANIM_RADIUS_SQ = 28.0 * 28.0;
    private static final double AMBIENT_RADIUS_SQ = 22.0 * 22.0;
    private static final long AMBIENT_SOUND_COOLDOWN_NANOS = 6_000_000_000L;
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacySection();

    private record AnimatedEntry(
            Display display,
            String tag,
            double x,
            double y,
            double z,
            boolean blockDisplay,
            float scaleX,
            float scaleY,
            float scaleZ,
            float rotXDeg,
            float rotYDeg,
            float rotZDeg,
            boolean animateRotate,
            float bobAmplitude,
            float phaseOffset) {}

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final Map<String, List<Display>> displaysByTag = new ConcurrentHashMap<>();
    private final List<AnimatedEntry> animatedEntries = new CopyOnWriteArrayList<>();
    private final Map<RaidGimmickService.BlockPos, RaidDecorPlan.ChestVisualNode> unopenedChests =
            new ConcurrentHashMap<>();
    private final Set<Integer> unlockedSecondaryFloors = ConcurrentHashMap.newKeySet();
    private final Set<Long> heldChunkTickets = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastAmbientSoundNanos = new ConcurrentHashMap<>();

    private volatile RaidRunService runService;
    private volatile List<RaidDecorPlan.AmbientNode> ambientNodes = List.of();
    private volatile List<RaidDecorPlan.ExtractBeamNode> extractBeams = List.of();
    private volatile World activeWorld;
    private volatile String activeRunId;
    private volatile RaidDecorPlan lastPlan;
    private volatile BukkitTask tickTask;
    private long animTickStep;

    public RaidDecorDisplayService(JavaPlugin plugin, RaidConfig config) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
    }

    public void bindRunService(RaidRunService runService) {
        this.runService = runService;
    }

    /**
     * Returns {@code true} only when {@code entity} is a {@link Display} carrying
     * {@code fugu_raid:decor_display = 1}.
     */
    public static boolean isOwnedDecorDisplay(Entity entity) {
        if (!(entity instanceof Display)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        Byte marker = pdc.get(DECOR_DISPLAY_KEY, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    public static String decorRunId(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc == null ? null : pdc.get(DECOR_RUN_ID_KEY, PersistentDataType.STRING);
    }

    /**
     * Purges any existing raid-owned Display entities, plans deterministic decorations for {@code
     * plan}, spawns all Display entities, and starts the 10-tick lightweight animation &amp;
     * ambient loop.
     */
    public int spawnForPlan(
            World world,
            RaidBuildPlan plan,
            RaidTier tier,
            String runId,
            RaidGimmickService gimmickService) {
        try {
            stopTickTask();
            purgeOwnedEntities(world);
            if (world == null || plan == null) {
                this.activeWorld = null;
                this.activeRunId = null;
                this.lastPlan = null;
                return 0;
            }

            RaidDecorPlan.GimmickVisualSnapshot snapshot =
                    gimmickService != null
                            ? gimmickService.visualSnapshot()
                            : RaidDecorPlan.GimmickVisualSnapshot.EMPTY;
            int floorY = plan.moduleBounds().minY();
            RaidDecorPlan decorPlan = RaidDecorPlan.build(plan, tier, floorY, snapshot);

            this.activeWorld = world;
            this.activeRunId = runId;
            this.lastPlan = decorPlan;
            this.ambientNodes = decorPlan.ambientNodes();
            this.extractBeams = decorPlan.extractBeams();
            this.animTickStep = 0L;
            this.unlockedSecondaryFloors.clear();
            this.unlockedSecondaryFloors.addAll(snapshot.unlockedSecondaryFloors());
            this.unopenedChests.clear();
            for (RaidDecorPlan.ChestVisualNode node : decorPlan.chestNodes()) {
                this.unopenedChests.put(
                        new RaidGimmickService.BlockPos(node.x(), node.y(), node.z()), node);
            }

            acquirePlanChunkTickets(world, decorPlan);

            int spawnedCount = 0;
            int animIdx = 0;
            for (RaidDecorPlan.BlockDisplaySpec spec : decorPlan.blockDisplays()) {
                BlockDisplay display = spawnBlockDisplay(world, spec, runId);
                if (display != null) {
                    registerDisplay(spec.tag(), display);
                    if (spec.animateRotate() || spec.bobAmplitude() > 0f) {
                        animatedEntries.add(
                                new AnimatedEntry(
                                        display,
                                        spec.tag(),
                                        spec.x(),
                                        spec.y(),
                                        spec.z(),
                                        true,
                                        spec.scaleX(),
                                        spec.scaleY(),
                                        spec.scaleZ(),
                                        spec.rotXDeg(),
                                        spec.rotYDeg(),
                                        spec.rotZDeg(),
                                        spec.animateRotate(),
                                        spec.bobAmplitude(),
                                        animIdx * 0.7f));
                        animIdx++;
                    }
                    spawnedCount++;
                }
            }
            for (RaidDecorPlan.ItemDisplaySpec spec : decorPlan.itemDisplays()) {
                ItemDisplay display = spawnItemDisplay(world, spec, runId);
                if (display != null) {
                    registerDisplay(spec.tag(), display);
                    if (spec.animateRotate() || spec.bobAmplitude() > 0f) {
                        animatedEntries.add(
                                new AnimatedEntry(
                                        display,
                                        spec.tag(),
                                        spec.x(),
                                        spec.y(),
                                        spec.z(),
                                        false,
                                        spec.scaleX(),
                                        spec.scaleY(),
                                        spec.scaleZ(),
                                        spec.rotXDeg(),
                                        spec.rotYDeg(),
                                        spec.rotZDeg(),
                                        spec.animateRotate(),
                                        spec.bobAmplitude(),
                                        animIdx * 0.7f));
                        animIdx++;
                    }
                    spawnedCount++;
                }
            }
            for (RaidDecorPlan.TextDisplaySpec spec : decorPlan.textDisplays()) {
                TextDisplay display = spawnTextDisplay(world, spec, runId);
                if (display != null) {
                    registerDisplay(spec.tag(), display);
                    spawnedCount++;
                }
            }

            int plannedCount = decorPlan.totalDisplayCount();
            if (spawnedCount < plannedCount) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Raid decor display spawn incomplete: spawned="
                                        + spawnedCount
                                        + "/"
                                        + plannedCount
                                        + " runId="
                                        + runId);
            }

            startTickTask();
            return spawnedCount;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Failed to spawn raid decor displays; degrading gracefully",
                            ex);
            try {
                shutdown(world);
            } catch (RuntimeException ignored) {
                this.activeWorld = null;
                this.activeRunId = null;
                this.lastPlan = null;
            }
            return 0;
        }
    }

    // ------------------------------------------------------------------ Real-time Visual Updates

    public void onChestOpened(World world, RaidGimmickService.BlockPos pos) {
        if (pos == null) {
            return;
        }
        String tag = RaidDecorPlan.chestTag(pos.x(), pos.y(), pos.z());
        removeByTag(tag);
        unopenedChests.remove(pos);

        World targetWorld = resolveWorld(world);
        if (targetWorld != null) {
            Location loc = new Location(targetWorld, pos.x() + 0.5, pos.y() + 1.0, pos.z() + 0.5);
            safeSpawnParticle(targetWorld, Particle.HAPPY_VILLAGER, loc, 10, 0.35, 0.35, 0.35, 0.04);
            safeSpawnParticle(targetWorld, Particle.TOTEM_OF_UNDYING, loc, 6, 0.30, 0.35, 0.30, 0.08);
            safePlayWorldSound(
                    targetWorld, loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.35f, 1.35f);
        }
    }

    public void onVaultUnlocked(World world) {
        List<Display> removed = removeByTag(RaidDecorPlan.TAG_VAULT_LOCK);
        World targetWorld = resolveWorld(world);
        List<Location> burstLocations = new ArrayList<>();
        for (Map.Entry<RaidGimmickService.BlockPos, RaidDecorPlan.ChestVisualNode> entry :
                unopenedChests.entrySet()) {
            RaidDecorPlan.ChestVisualNode node = entry.getValue();
            if (node != null && node.lockedVault()) {
                entry.setValue(
                        new RaidDecorPlan.ChestVisualNode(
                                node.x(), node.y(), node.z(), node.lootTier(), false));
                if (targetWorld != null) {
                    burstLocations.add(
                            new Location(
                                    targetWorld, node.x() + 0.5, node.y() + 1.2, node.z() + 0.5));
                }
            }
        }
        if (burstLocations.isEmpty() && targetWorld != null) {
            for (Display display : removed) {
                if (display != null && display.getLocation() != null) {
                    burstLocations.add(display.getLocation());
                    break;
                }
            }
        }
        if (targetWorld != null) {
            for (Location loc : burstLocations) {
                safeSpawnParticle(
                        targetWorld, Particle.TOTEM_OF_UNDYING, loc, 18, 0.45, 0.45, 0.45, 0.12);
                safeSpawnParticle(
                        targetWorld, Particle.HAPPY_VILLAGER, loc, 12, 0.40, 0.40, 0.40, 0.05);
            }
            if (!burstLocations.isEmpty()) {
                safePlayWorldSound(
                        targetWorld,
                        burstLocations.get(0),
                        Sound.BLOCK_VAULT_OPEN_SHUTTER,
                        0.70f,
                        1.20f);
            }
        }
    }

    public void onBreakerActivated(World world, int targetFloor) {
        updateTextByTag(RaidDecorPlan.TAG_BREAKER_LABEL, "§a⚡ 電源ブレーカー（起動済）", 0xAA102418);
        onSecondaryExitUnlocked(world, targetFloor);
    }

    public void onSecondaryExitUnlocked(World world, int floor) {
        unlockedSecondaryFloors.add(floor);
        updateTextByTag(
                RaidDecorPlan.secondaryExitTag(floor),
                "§b◆ 予備脱出（解放済）◆\n§78秒滞在で脱出可能",
                0xAA10222E);
    }

    public void onGreedAltarActivated(World world) {
        updateTextByTag(
                RaidDecorPlan.TAG_ALTAR_LABEL, "§d☠ 強欲の呪い発動中（報酬+35%）", 0xAA320E3C);
    }

    /** Spawns an owned dynamic encounter {@link TextDisplay} tracked under {@code tag}. */
    public TextDisplay spawnDynamicText(
            World world,
            String runId,
            String tag,
            double x,
            double y,
            double z,
            String text,
            int backgroundArgb,
            float scale) {
        World targetWorld = resolveWorld(world);
        if (targetWorld == null || tag == null || tag.isBlank() || text == null) {
            return null;
        }
        acquireChunkTicket(targetWorld, Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16));
        RaidDecorPlan.TextDisplaySpec spec =
                new RaidDecorPlan.TextDisplaySpec(tag, x, y, z, text, backgroundArgb, scale, true);
        TextDisplay display = spawnTextDisplay(targetWorld, spec, runId);
        if (display != null) {
            registerDisplay(tag, display);
        }
        return display;
    }

    /** Spawns an owned dynamic encounter {@link ItemDisplay} tracked under {@code tag}. */
    public ItemDisplay spawnDynamicItem(
            World world,
            String runId,
            String tag,
            double x,
            double y,
            double z,
            Material material,
            float scale,
            boolean animateRotate,
            float bobAmplitude) {
        World targetWorld = resolveWorld(world);
        if (targetWorld == null || tag == null || tag.isBlank() || material == null) {
            return null;
        }
        acquireChunkTicket(targetWorld, Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16));
        RaidDecorPlan.ItemDisplaySpec spec =
                new RaidDecorPlan.ItemDisplaySpec(
                        tag,
                        x,
                        y,
                        z,
                        material,
                        "FIXED",
                        scale,
                        scale,
                        scale,
                        0f,
                        0f,
                        0f,
                        15,
                        animateRotate,
                        bobAmplitude);
        ItemDisplay display = spawnItemDisplay(targetWorld, spec, runId);
        if (display != null) {
            registerDisplay(tag, display);
            if (animateRotate || bobAmplitude > 0f) {
                animatedEntries.add(
                        new AnimatedEntry(
                                display,
                                tag,
                                x,
                                y,
                                z,
                                false,
                                scale,
                                scale,
                                scale,
                                0f,
                                0f,
                                0f,
                                animateRotate,
                                bobAmplitude,
                                0.5f));
            }
        }
        return display;
    }

    /** Removes all dynamic or planned Display entities tracked under {@code tag}. */
    public void removeDynamicTag(String tag) {
        if (tag == null || tag.isBlank()) {
            return;
        }
        removeByTag(tag);
    }

    // ------------------------------------------------------------------ Cleanup & Lifecycle

    /**
     * Idempotently purges all Display entities carrying {@code fugu_raid:decor_display = 1} in
     * {@code world}, preserving any foreign Display entities.
     */
    public int purgeOwnedEntities(World world) {
        World targetWorld = resolveWorld(world);
        int removed = 0;
        Set<UUID> removedIds = new HashSet<>();
        if (targetWorld != null) {
            Collection<Display> displays = null;
            try {
                displays = targetWorld.getEntitiesByClass(Display.class);
            } catch (RuntimeException ignored) {
                // Fall back to getEntities() on partial test mocks
            }
            if (displays != null) {
                for (Display display : new ArrayList<>(displays)) {
                    if (display == null) {
                        continue;
                    }
                    try {
                        if (isOwnedDecorDisplay(display)) {
                            UUID id = safeUuid(display);
                            display.remove();
                            if (id == null || removedIds.add(id)) {
                                removed++;
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // Best-effort cleanup: one failing Display must not abort remaining removals
                    }
                }
            } else {
                List<Entity> entities = null;
                try {
                    entities = targetWorld.getEntities();
                } catch (RuntimeException ignored) {
                    // Ignore mock errors
                }
                if (entities != null) {
                    for (Entity entity : new ArrayList<>(entities)) {
                        if (entity instanceof Display display) {
                            try {
                                if (isOwnedDecorDisplay(display)) {
                                    UUID id = safeUuid(display);
                                    display.remove();
                                    if (id == null || removedIds.add(id)) {
                                        removed++;
                                    }
                                }
                            } catch (RuntimeException ignored) {
                                // Best-effort cleanup: one failing Display must not abort remaining removals
                            }
                        }
                    }
                }
            }
        }
        for (List<Display> tagged : displaysByTag.values()) {
            for (Display display : new ArrayList<>(tagged)) {
                if (display == null) {
                    continue;
                }
                UUID id = safeUuid(display);
                if (id != null && removedIds.contains(id)) {
                    continue;
                }
                try {
                    if (display.isValid() && !display.isDead()) {
                        display.remove();
                        if (id == null || removedIds.add(id)) {
                            removed++;
                        }
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup on test double
                }
            }
        }
        releaseChunkTickets(targetWorld);
        clearTracking();
        return removed;
    }

    public void shutdown(World world) {
        stopTickTask();
        purgeOwnedEntities(world);
        this.activeWorld = null;
        this.activeRunId = null;
        this.lastPlan = null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        World world = event.getWorld();
        if (world == null || !config.worldName().equals(world.getName())) {
            return;
        }
        List<Entity> loaded = event.getEntities();
        if (loaded == null || loaded.isEmpty()) {
            return;
        }
        String expectedRunId = this.activeRunId;
        for (Entity entity : new ArrayList<>(loaded)) {
            if (entity == null) {
                continue;
            }
            try {
                if (isOwnedDecorDisplay(entity)
                        && (expectedRunId == null || !expectedRunId.equals(decorRunId(entity)))) {
                    entity.remove();
                }
            } catch (RuntimeException ignored) {
                // Best-effort stale display cleanup on chunk load
            }
        }
    }

    public int activeDisplayCount() {
        int count = 0;
        for (List<Display> list : displaysByTag.values()) {
            for (Display display : list) {
                if (display == null) {
                    continue;
                }
                try {
                    if (display.isValid() && !display.isDead()) {
                        count++;
                    }
                } catch (RuntimeException ignored) {
                    // Ignore invalid/mock-failing display reference
                }
            }
        }
        return count;
    }

    int heldChunkTicketCount() {
        return heldChunkTickets.size();
    }

    boolean hasActiveTickTask() {
        return tickTask != null;
    }

    public int unopenedChestCount() {
        return unopenedChests.size();
    }

    public List<Display> displaysForTag(String tag) {
        if (tag == null) {
            return List.of();
        }
        List<Display> list = displaysByTag.get(tag);
        return list == null ? List.of() : List.copyOf(list);
    }

    public RaidDecorPlan lastPlan() {
        return lastPlan;
    }

    // ------------------------------------------------------------------ 10-Tick Animation & Ambient

    void tickDecor() {
        World world = this.activeWorld;
        if (world == null) {
            stopTickTask();
            return;
        }
        List<Player> players = collectActivePlayers(world);
        if (players.isEmpty()) {
            return;
        }
        animTickStep++;
        float yawStepRad = (float) (animTickStep * Math.toRadians(18.0));
        double bobBase = animTickStep * 0.45;

        // 1. Interpolated rotation & gentle vertical bobbing within 28m.
        for (AnimatedEntry entry : animatedEntries) {
            Display display = entry.display();
            if (display == null) {
                continue;
            }
            try {
                if (!display.isValid() || display.isDead()) {
                    continue;
                }
            } catch (RuntimeException ignored) {
                continue;
            }
            if (!anyPlayerWithin(players, entry.x(), entry.y(), entry.z(), ANIM_RADIUS_SQ)) {
                continue;
            }
            float extraYaw = entry.animateRotate() ? yawStepRad + entry.phaseOffset() : 0f;
            float bobY =
                    entry.bobAmplitude() > 0f
                            ? (float) (Math.sin(bobBase + entry.phaseOffset()) * entry.bobAmplitude())
                            : 0f;
            Transformation next =
                    buildTransformation(
                            entry.blockDisplay(),
                            entry.scaleX(),
                            entry.scaleY(),
                            entry.scaleZ(),
                            entry.rotXDeg(),
                            entry.rotYDeg(),
                            entry.rotZDeg(),
                            extraYaw,
                            bobY);
            try {
                display.setInterpolationDelay(0);
                display.setInterpolationDuration((int) TICK_PERIOD_TICKS);
                display.setTransformation(next);
            } catch (RuntimeException ignored) {
                // Safe against mock/test doubles
            }
        }

        // 2. Theme ambient particles within 22m.
        boolean secondaryPulse = (animTickStep % 2L) == 0L;
        for (RaidDecorPlan.AmbientNode node : ambientNodes) {
            if (!anyPlayerWithin(players, node.x(), node.y(), node.z(), AMBIENT_RADIUS_SQ)) {
                continue;
            }
            Location loc = new Location(world, node.x(), node.y(), node.z());
            switch (node.theme()) {
                case FACILITY -> {
                    safeSpawnParticle(world, Particle.WHITE_SMOKE, loc, 2, 2.2, 0.8, 2.2, 0.01);
                    if (secondaryPulse) {
                        safeSpawnParticle(
                                world, Particle.ELECTRIC_SPARK, loc, 2, 2.4, 1.0, 2.4, 0.02);
                    }
                }
                case ARCHIVE -> {
                    safeSpawnParticle(world, Particle.ENCHANT, loc, 4, 2.4, 1.2, 2.4, 0.05);
                    if (secondaryPulse) {
                        safeSpawnParticle(
                                world, Particle.SPORE_BLOSSOM_AIR, loc, 2, 2.2, 1.0, 2.2, 0.01);
                    }
                }
                case VAULT_FORGE -> {
                    safeSpawnParticle(world, Particle.SMALL_FLAME, loc, 3, 2.2, 0.8, 2.2, 0.01);
                    if (secondaryPulse) {
                        safeSpawnParticle(world, Particle.ASH, loc, 4, 2.5, 1.2, 2.5, 0.01);
                    }
                }
                case ABYSS_SANCTUM -> {
                    safeSpawnParticle(world, Particle.PORTAL, loc, 5, 2.4, 1.2, 2.4, 0.05);
                    if (secondaryPulse) {
                        safeSpawnParticle(world, Particle.REVERSE_PORTAL, loc, 3, 2.2, 1.0, 2.2, 0.02);
                    }
                }
            }
        }

        // 3. Unopened chest subtle glimmer particles within 22m.
        for (RaidDecorPlan.ChestVisualNode chest : unopenedChests.values()) {
            double cx = chest.x() + 0.5;
            double cy = chest.y() + 1.15;
            double cz = chest.z() + 0.5;
            if (!anyPlayerWithin(players, cx, cy, cz, AMBIENT_RADIUS_SQ)) {
                continue;
            }
            Location loc = new Location(world, cx, cy, cz);
            if (chest.lockedVault()) {
                safeSpawnParticle(world, Particle.FLAME, loc, 2, 0.25, 0.25, 0.25, 0.01);
            } else {
                switch (chest.lootTier()) {
                    case TIER_4_ELITE_VAULT ->
                            safeSpawnParticle(world, Particle.END_ROD, loc, 2, 0.25, 0.30, 0.25, 0.02);
                    case TIER_3_VAULT ->
                            safeSpawnParticle(world, Particle.END_ROD, loc, 1, 0.20, 0.25, 0.20, 0.01);
                    case TIER_2_ARCHIVE ->
                            safeSpawnParticle(world, Particle.ENCHANT, loc, 2, 0.25, 0.25, 0.25, 0.02);
                    case TIER_1_FACILITY, NONE ->
                            safeSpawnParticle(
                                    world, Particle.HAPPY_VILLAGER, loc, 1, 0.22, 0.22, 0.22, 0.01);
                }
            }
        }

        // 4. Extract beacon vertical beam & defense alarm FLAME ring within 22m.
        RaidRunService activeRun = this.runService;
        boolean defenseAlarm = activeRun != null && activeRun.isPrimaryDefenseAlarmActive();
        for (RaidDecorPlan.ExtractBeamNode beam : extractBeams) {
            if (!anyPlayerWithin(players, beam.x(), beam.y(), beam.z(), AMBIENT_RADIUS_SQ)) {
                continue;
            }
            for (int step = 0; step < 5; step++) {
                Location pLoc = new Location(world, beam.x(), beam.y() + 0.35 + step * 0.72, beam.z());
                safeSpawnParticle(world, Particle.END_ROD, pLoc, 1, 0.04, 0.04, 0.04, 0.0);
            }
            if (!beam.secondary() && defenseAlarm) {
                double ringBaseAngle = animTickStep * 0.35;
                for (int i = 0; i < 8; i++) {
                    double angle = ringBaseAngle + (i * Math.PI * 0.25);
                    Location rLoc =
                            new Location(
                                    world,
                                    beam.x() + Math.cos(angle) * 1.8,
                                    beam.y() + 0.35,
                                    beam.z() + Math.sin(angle) * 1.8);
                    safeSpawnParticle(world, Particle.FLAME, rLoc, 1, 0.05, 0.05, 0.05, 0.01);
                }
            } else if (beam.secondary() && unlockedSecondaryFloors.contains(beam.floor())) {
                Location baseLoc = new Location(world, beam.x(), beam.y() + 0.3, beam.z());
                safeSpawnParticle(
                        world, Particle.SOUL_FIRE_FLAME, baseLoc, 2, 0.35, 0.35, 0.35, 0.01);
            }
        }

        // 5. Low-frequency subtle theme ambient sound (~6 seconds, volume 0.14..0.16).
        long nowNanos = System.nanoTime();
        for (Player player : players) {
            UUID uuid = player.getUniqueId();
            Long last = lastAmbientSoundNanos.get(uuid);
            if (last != null && nowNanos - last < AMBIENT_SOUND_COOLDOWN_NANOS) {
                continue;
            }
            RaidDecorPlan.AmbientNode nearest = findNearestAmbientNode(player.getLocation());
            if (nearest == null) {
                continue;
            }
            lastAmbientSoundNanos.put(uuid, nowNanos);
            switch (nearest.theme()) {
                case FACILITY ->
                        safePlayPlayerSound(
                                player, Sound.BLOCK_BEACON_AMBIENT, 0.14f, 0.85f);
                case ARCHIVE ->
                        safePlayPlayerSound(
                                player, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.15f, 1.10f);
                case VAULT_FORGE ->
                        safePlayPlayerSound(
                                player, Sound.BLOCK_BLASTFURNACE_FIRE_CRACKLE, 0.16f, 0.90f);
                case ABYSS_SANCTUM ->
                        safePlayPlayerSound(
                                player, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.15f, 0.72f);
            }
        }
    }

    // ------------------------------------------------------------------ Spawning & Transform Helpers

    static Transformation buildTransformation(
            boolean isBlockDisplay,
            float scaleX,
            float scaleY,
            float scaleZ,
            float rotXDeg,
            float rotYDeg,
            float rotZDeg,
            float extraYawRad,
            float bobOffsetY) {
        Quaternionf leftRot =
                new Quaternionf()
                        .rotateY((float) Math.toRadians(rotYDeg) + extraYawRad)
                        .rotateX((float) Math.toRadians(rotXDeg))
                        .rotateZ((float) Math.toRadians(rotZDeg));
        Vector3f translation;
        if (isBlockDisplay) {
            // BlockDisplay geometry spans [0..1]^3; shift by rotated -scale/2 so rotation pivots
            // around the block center at the Display entity's spawn coordinates.
            translation = leftRot.transform(new Vector3f(-scaleX / 2f, -scaleY / 2f, -scaleZ / 2f));
            translation.y += bobOffsetY;
        } else {
            translation = new Vector3f(0f, bobOffsetY, 0f);
        }
        return new Transformation(
                translation, leftRot, new Vector3f(scaleX, scaleY, scaleZ), new Quaternionf());
    }

    static ItemDisplay.ItemDisplayTransform parseItemTransform(String mode) {
        if (mode == null || mode.isBlank()) {
            return ItemDisplay.ItemDisplayTransform.FIXED;
        }
        return switch (mode.trim().toUpperCase(Locale.ROOT)) {
            case "GROUND" -> ItemDisplay.ItemDisplayTransform.GROUND;
            case "HEAD" -> ItemDisplay.ItemDisplayTransform.HEAD;
            case "NONE" -> ItemDisplay.ItemDisplayTransform.NONE;
            default -> ItemDisplay.ItemDisplayTransform.FIXED;
        };
    }

    private BlockDisplay spawnBlockDisplay(
            World world, RaidDecorPlan.BlockDisplaySpec spec, String runId) {
        try {
            Location loc = new Location(world, spec.x(), spec.y(), spec.z());
            BlockData blockData = resolveBlockData(spec.material(), spec.blockDataSpec());
            Transformation transform =
                    buildTransformation(
                            true,
                            spec.scaleX(),
                            spec.scaleY(),
                            spec.scaleZ(),
                            spec.rotXDeg(),
                            spec.rotYDeg(),
                            spec.rotZDeg(),
                            0f,
                            0f);
            return world.spawn(
                    loc,
                    BlockDisplay.class,
                    display -> {
                        applyCommonDisplayProps(display, runId, spec.brightnessBlock());
                        display.setBillboard(Display.Billboard.FIXED);
                        if (blockData != null) {
                            display.setBlock(blockData);
                        }
                        display.setTransformation(transform);
                    });
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.FINE, "Skipping BlockDisplay spawn for tag=" + spec.tag(), ex);
            return null;
        }
    }

    private ItemDisplay spawnItemDisplay(
            World world, RaidDecorPlan.ItemDisplaySpec spec, String runId) {
        try {
            Location loc = new Location(world, spec.x(), spec.y(), spec.z());
            ItemStack stack = createItemStackSafe(spec.itemMaterial());
            ItemDisplay.ItemDisplayTransform transformMode =
                    parseItemTransform(spec.transformMode());
            Transformation transform =
                    buildTransformation(
                            false,
                            spec.scaleX(),
                            spec.scaleY(),
                            spec.scaleZ(),
                            spec.rotXDeg(),
                            spec.rotYDeg(),
                            spec.rotZDeg(),
                            0f,
                            0f);
            return world.spawn(
                    loc,
                    ItemDisplay.class,
                    display -> {
                        applyCommonDisplayProps(display, runId, spec.brightnessBlock());
                        display.setBillboard(Display.Billboard.FIXED);
                        if (stack != null) {
                            display.setItemStack(stack);
                        }
                        display.setItemDisplayTransform(transformMode);
                        display.setTransformation(transform);
                    });
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.FINE, "Skipping ItemDisplay spawn for tag=" + spec.tag(), ex);
            return null;
        }
    }

    private TextDisplay spawnTextDisplay(
            World world, RaidDecorPlan.TextDisplaySpec spec, String runId) {
        try {
            Location loc = new Location(world, spec.x(), spec.y(), spec.z());
            Component component = LEGACY.deserialize(spec.text());
            Color bgColor = Color.fromARGB(spec.backgroundArgb());
            Transformation transform =
                    new Transformation(
                            new Vector3f(0f, 0f, 0f),
                            new Quaternionf(),
                            new Vector3f(spec.scale(), spec.scale(), spec.scale()),
                            new Quaternionf());
            return world.spawn(
                    loc,
                    TextDisplay.class,
                    display -> {
                        applyCommonDisplayProps(display, runId, 15);
                        display.text(component);
                        display.setBackgroundColor(bgColor);
                        display.setDefaultBackground(false);
                        display.setShadowed(true);
                        display.setBillboard(
                                spec.billboardCenter()
                                        ? Display.Billboard.CENTER
                                        : Display.Billboard.FIXED);
                        display.setAlignment(TextDisplay.TextAlignment.CENTER);
                        display.setSeeThrough(false);
                        display.setLineWidth(200);
                        display.setTransformation(transform);
                    });
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.FINE, "Skipping TextDisplay spawn for tag=" + spec.tag(), ex);
            return null;
        }
    }

    private static void applyCommonDisplayProps(Display display, String runId, int brightnessBlock) {
        display.setPersistent(false);
        display.setInvulnerable(true);
        display.setGravity(false);
        display.setViewRange(DEFAULT_VIEW_RANGE);
        display.setShadowRadius(0f);
        display.setShadowStrength(0f);
        display.setBrightness(
                new Display.Brightness(Math.max(0, Math.min(15, brightnessBlock)), 15));
        display.addScoreboardTag(DECOR_SCOREBOARD_TAG);
        PersistentDataContainer pdc = display.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(DECOR_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
            if (runId != null && !runId.isBlank()) {
                pdc.set(DECOR_RUN_ID_KEY, PersistentDataType.STRING, runId);
            }
        }
    }

    private void registerDisplay(String tag, Display display) {
        displaysByTag
                .computeIfAbsent(tag, ignored -> new CopyOnWriteArrayList<>())
                .add(display);
    }

    private List<Display> removeByTag(String tag) {
        if (tag == null) {
            return List.of();
        }
        List<Display> list = displaysByTag.remove(tag);
        animatedEntries.removeIf(entry -> tag.equals(entry.tag()));
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        for (Display display : list) {
            if (display != null) {
                try {
                    display.remove();
                } catch (RuntimeException ignored) {
                    // Best-effort removal
                }
            }
        }
        return list;
    }

    private void updateTextByTag(String tag, String legacyText, int backgroundArgb) {
        if (tag == null || legacyText == null) {
            return;
        }
        List<Display> list = displaysByTag.get(tag);
        if (list == null || list.isEmpty()) {
            return;
        }
        Component component = LEGACY.deserialize(legacyText);
        Color bgColor = Color.fromARGB(backgroundArgb);
        for (Display display : list) {
            if (display instanceof TextDisplay textDisplay) {
                try {
                    textDisplay.text(component);
                    textDisplay.setBackgroundColor(bgColor);
                } catch (RuntimeException ignored) {
                    // Mock/test double safety
                }
            }
        }
    }

    private void startTickTask() {
        stopTickTask();
        if (activeWorld == null
                || !plugin.isEnabled()
                || Bukkit.getServer() == null
                || Bukkit.getScheduler() == null) {
            return;
        }
        try {
            tickTask =
                    Bukkit.getScheduler()
                            .runTaskTimer(
                                    plugin,
                                    this::tickDecor,
                                    TICK_PERIOD_TICKS,
                                    TICK_PERIOD_TICKS);
        } catch (RuntimeException ignored) {
            // Plugin disabled or mock scheduler without timer support
        }
    }

    private void stopTickTask() {
        BukkitTask existing = tickTask;
        tickTask = null;
        if (existing != null) {
            try {
                existing.cancel();
            } catch (RuntimeException ignored) {
                // Ignore cancel failure on mock task
            }
        }
    }

    private void acquirePlanChunkTickets(World world, RaidDecorPlan decorPlan) {
        if (world == null || decorPlan == null) {
            return;
        }
        for (RaidDecorPlan.BlockDisplaySpec spec : decorPlan.blockDisplays()) {
            acquireChunkTicket(
                    world,
                    Math.floorDiv((int) Math.floor(spec.x()), 16),
                    Math.floorDiv((int) Math.floor(spec.z()), 16));
        }
        for (RaidDecorPlan.ItemDisplaySpec spec : decorPlan.itemDisplays()) {
            acquireChunkTicket(
                    world,
                    Math.floorDiv((int) Math.floor(spec.x()), 16),
                    Math.floorDiv((int) Math.floor(spec.z()), 16));
        }
        for (RaidDecorPlan.TextDisplaySpec spec : decorPlan.textDisplays()) {
            acquireChunkTicket(
                    world,
                    Math.floorDiv((int) Math.floor(spec.x()), 16),
                    Math.floorDiv((int) Math.floor(spec.z()), 16));
        }
    }

    private void acquireChunkTicket(World world, int chunkX, int chunkZ) {
        if (world == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        long chunkKey = (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
        if (!heldChunkTickets.add(chunkKey)) {
            return;
        }
        try {
            world.addPluginChunkTicket(chunkX, chunkZ, plugin);
        } catch (RuntimeException ignored) {
            heldChunkTickets.remove(chunkKey);
        }
    }

    private void releaseChunkTickets(World world) {
        if (heldChunkTickets.isEmpty()) {
            return;
        }
        List<Long> toRelease = new ArrayList<>(heldChunkTickets);
        heldChunkTickets.clear();
        if (world == null || Bukkit.getServer() == null) {
            return;
        }
        for (long key : toRelease) {
            int cx = (int) (key >> 32);
            int cz = (int) key;
            try {
                world.removePluginChunkTicket(cx, cz, plugin);
            } catch (RuntimeException ignored) {
                // Best-effort release during shutdown or on partial test mocks
            }
        }
    }

    private void clearTracking() {
        displaysByTag.clear();
        animatedEntries.clear();
        unopenedChests.clear();
        unlockedSecondaryFloors.clear();
        lastAmbientSoundNanos.clear();
        ambientNodes = List.of();
        extractBeams = List.of();
    }

    private World resolveWorld(World candidate) {
        if (candidate != null) {
            return candidate;
        }
        if (activeWorld != null) {
            return activeWorld;
        }
        return Bukkit.getServer() != null ? Bukkit.getWorld(config.worldName()) : null;
    }

    private static BlockData resolveBlockData(Material material, String blockDataSpec) {
        if (Bukkit.getServer() == null) {
            return null;
        }
        try {
            if (blockDataSpec != null && !blockDataSpec.isBlank()) {
                BlockData parsed = Bukkit.createBlockData(blockDataSpec);
                if (parsed != null) {
                    return parsed;
                }
            }
            return Bukkit.createBlockData(material);
        } catch (RuntimeException ignored) {
            try {
                return material.createBlockData();
            } catch (RuntimeException ignored2) {
                return null;
            }
        }
    }

    private static ItemStack createItemStackSafe(Material material) {
        if (material == null) {
            return null;
        }
        try {
            return new ItemStack(material, 1);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<Player> collectActivePlayers(World world) {
        List<Player> raw;
        try {
            raw = world.getPlayers();
        } catch (RuntimeException ignored) {
            return List.of();
        }
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Player> active = new ArrayList<>(raw.size());
        for (Player p : raw) {
            if (p != null && p.isOnline() && !p.isDead() && p.getLocation() != null) {
                active.add(p);
            }
        }
        return active;
    }

    private static boolean anyPlayerWithin(
            List<Player> players, double x, double y, double z, double maxDistSq) {
        for (Player p : players) {
            Location loc = p.getLocation();
            if (loc == null) {
                continue;
            }
            double dx = loc.getX() - x;
            double dy = loc.getY() - y;
            double dz = loc.getZ() - z;
            if (dx * dx + dy * dy + dz * dz <= maxDistSq) {
                return true;
            }
        }
        return false;
    }

    private RaidDecorPlan.AmbientNode findNearestAmbientNode(Location loc) {
        if (loc == null) {
            return null;
        }
        RaidDecorPlan.AmbientNode best = null;
        double bestDistSq = AMBIENT_RADIUS_SQ;
        for (RaidDecorPlan.AmbientNode node : ambientNodes) {
            double dx = loc.getX() - node.x();
            double dy = loc.getY() - node.y();
            double dz = loc.getZ() - node.z();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= bestDistSq) {
                bestDistSq = d2;
                best = node;
            }
        }
        return best;
    }

    private static UUID safeUuid(Entity entity) {
        try {
            return entity.getUniqueId();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void safeSpawnParticle(
            World world,
            Particle particle,
            Location loc,
            int count,
            double offsetX,
            double offsetY,
            double offsetZ,
            double extra) {
        if (world == null || loc == null || particle == null) {
            return;
        }
        try {
            world.spawnParticle(particle, loc, count, offsetX, offsetY, offsetZ, extra);
        } catch (RuntimeException ignored) {
            // Mock/test double safety
        }
    }

    private static void safePlayWorldSound(
            World world, Location loc, Sound sound, float volume, float pitch) {
        if (world == null
                || loc == null
                || sound == null
                || Bukkit.getServer() == null
                || Bukkit.getVersion() == null) {
            return;
        }
        try {
            world.playSound(loc, sound, volume, pitch);
        } catch (RuntimeException ignored) {
            // Mock/test double safety
        }
    }

    private static void safePlayPlayerSound(
            Player player, Sound sound, float volume, float pitch) {
        if (player == null
                || sound == null
                || player.getLocation() == null
                || Bukkit.getServer() == null
                || Bukkit.getVersion() == null) {
            return;
        }
        try {
            player.playSound(player.getLocation(), sound, volume, pitch);
        } catch (RuntimeException ignored) {
            // Mock/test double safety
        }
    }
}
