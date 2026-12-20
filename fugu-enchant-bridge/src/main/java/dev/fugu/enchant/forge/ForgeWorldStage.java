package dev.fugu.enchant.forge;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 3D world anvil staging for Enchant Forge (B-202):
 * - Exclusive per-anvil lock & break/piston/explosion protection during active forging
 * - Non-persistent {@link ItemDisplay} pair (base gear + donor material orbiting & converging)
 * - Overhead {@link TextDisplay} live AION 2-style tug-of-war bar visible to nearby friends
 * - Synchronized 5-strike sparks, rising anvil sounds, vanilla arm swing, and 32m {@code FFM1} broadcast
 */
public final class ForgeWorldStage implements Listener {
    private static final double BROADCAST_RADIUS_SQ = 32.0 * 32.0;
    private static final long RESULT_LINGER_MS = 1_500L;
    private static final float[] STRIKE_PITCHES = {0.84f, 0.96f, 1.08f, 1.24f, 1.48f};

    public record BlockPosKey(String worldName, int x, int y, int z) {
        public static BlockPosKey of(Block block) {
            return new BlockPosKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        }

        public static BlockPosKey of(Location loc) {
            return new BlockPosKey(
                    loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        }
    }

    @FunctionalInterface
    public interface MotionBroadcaster {
        void broadcast(World world, Location center, byte[] payload);
    }

    private static final class ActiveStage {
        final UUID playerId;
        final BlockPosKey anvilKey;
        final Location anvilCenter;
        final int durationMs;
        final int[] strikeTimesMs;
        final int[] tugPositions;
        final ForgeMath.Outcome outcome;
        final String resultHeadline;
        final long startedAtMs;
        final ItemDisplay baseDisplay;
        final ItemDisplay matDisplay;
        final TextDisplay barDisplay;
        final Runnable onComplete;
        int strikesFired;
        boolean completed;
        long lingerUntilMs;

        ActiveStage(
                UUID playerId,
                BlockPosKey anvilKey,
                Location anvilCenter,
                int durationMs,
                int[] strikeTimesMs,
                int[] tugPositions,
                ForgeMath.Outcome outcome,
                String resultHeadline,
                long startedAtMs,
                ItemDisplay baseDisplay,
                ItemDisplay matDisplay,
                TextDisplay barDisplay,
                Runnable onComplete) {
            this.playerId = playerId;
            this.anvilKey = anvilKey;
            this.anvilCenter = anvilCenter;
            this.durationMs = durationMs;
            this.strikeTimesMs = strikeTimesMs;
            this.tugPositions = tugPositions;
            this.outcome = outcome;
            this.resultHeadline = resultHeadline;
            this.startedAtMs = startedAtMs;
            this.baseDisplay = baseDisplay;
            this.matDisplay = matDisplay;
            this.barDisplay = barDisplay;
            this.onComplete = onComplete;
        }
    }

    private final JavaPlugin plugin;
    private final NamespacedKey stageMarkerKey;
    private final Map<BlockPosKey, ActiveStage> byAnvil = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveStage> byPlayer = new ConcurrentHashMap<>();
    private volatile MotionBroadcaster motionBroadcaster;
    private BukkitTask tickTask;

    public ForgeWorldStage(JavaPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.stageMarkerKey = new NamespacedKey(plugin, "forge_stage_display");
    }

    public void setMotionBroadcaster(MotionBroadcaster broadcaster) {
        this.motionBroadcaster = broadcaster;
    }

    public void start() {
        if (tickTask != null) {
            return;
        }
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickAll, 1L, 1L);
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        List<ActiveStage> all = new ArrayList<>(byPlayer.values());
        byAnvil.clear();
        byPlayer.clear();
        for (ActiveStage stage : all) {
            try {
                cleanupDisplays(stage);
            } catch (RuntimeException ignored) {
            }
        }
        if (plugin.isEnabled()) {
            for (ActiveStage stage : all) {
                try {
                    broadcastMotionStop(stage);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    public boolean isAnvilBusy(BlockPosKey key, UUID requesterId) {
        ActiveStage stage = byAnvil.get(key);
        return stage != null && !stage.completed && !stage.playerId.equals(requesterId);
    }

    public boolean isAnvilActivelyForging(BlockPosKey key) {
        ActiveStage stage = byAnvil.get(key);
        return stage != null && !stage.completed;
    }

    public boolean isPlayerForging(UUID playerId) {
        ActiveStage stage = byPlayer.get(playerId);
        return stage != null && !stage.completed;
    }

    public boolean startStage(
            Player player,
            Block anvilBlock,
            ItemStack baseClone,
            ItemStack matClone,
            ForgeMath.Outcome outcome,
            ForgeMath.TugTimeline timeline,
            String resultHeadline,
            Runnable onComplete) {
        if (player == null || anvilBlock == null || anvilBlock.getWorld() == null) {
            return false;
        }
        BlockPosKey key = BlockPosKey.of(anvilBlock);
        if (isAnvilBusy(key, player.getUniqueId()) || isPlayerForging(player.getUniqueId())) {
            return false;
        }
        // Clean up any lingering finished stage on this anvil or player first.
        cancelLingeringFor(player.getUniqueId(), key);

        World world = anvilBlock.getWorld();
        Location center = anvilBlock.getLocation().add(0.5, 1.08, 0.5);
        ItemStack safeBase = baseClone == null ? new ItemStack(org.bukkit.Material.IRON_SWORD) : baseClone.clone();
        safeBase.setAmount(1);
        ItemStack safeMat = matClone == null ? new ItemStack(org.bukkit.Material.ENCHANTED_BOOK) : matClone.clone();
        safeMat.setAmount(1);

        ItemDisplay baseDisplay = null;
        ItemDisplay matDisplay = null;
        TextDisplay barDisplay = null;
        try {
            baseDisplay = spawnStageItem(world, center.clone().add(-0.36, 0.08, 0.0), safeBase, 0.52f);
            matDisplay = spawnStageItem(world, center.clone().add(0.36, 0.14, 0.0), safeMat, 0.46f);
            barDisplay = spawnStageBar(world, center.clone().add(0.0, 0.96, 0.0), 50, 0, timeline.strikeTimesCopy().length);
        } catch (RuntimeException ex) {
            removeQuietly(baseDisplay);
            removeQuietly(matDisplay);
            removeQuietly(barDisplay);
            plugin.getLogger().warning("Forge stage display spawn failed: " + ex.getMessage());
            return false;
        }

        long now = System.currentTimeMillis();
        ActiveStage stage =
                new ActiveStage(
                        player.getUniqueId(),
                        key,
                        center,
                        ForgeMath.FORGE_DURATION_MS,
                        timeline.strikeTimesCopy(),
                        timeline.tugPositionsCopy(),
                        outcome,
                        resultHeadline,
                        now,
                        baseDisplay,
                        matDisplay,
                        barDisplay,
                        onComplete);
        byAnvil.put(key, stage);
        byPlayer.put(player.getUniqueId(), stage);

        // Broadcast 3D hammering motion START (op=1) to nearby Companion clients
        broadcastMotion(
                world,
                center,
                ForgeWireCodec.encodeMotion(
                        player.getUniqueId(),
                        1,
                        anvilBlock.getX(),
                        anvilBlock.getY(),
                        anvilBlock.getZ(),
                        ForgeMath.FORGE_DURATION_MS,
                        timeline.strikeTimesCopy(),
                        outcome.name()));
        world.playSound(center, Sound.BLOCK_ANVIL_PLACE, 0.7f, 1.15f);
        return true;
    }

    public void cancelForPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        ActiveStage stage = byPlayer.remove(playerId);
        if (stage != null) {
            byAnvil.remove(stage.anvilKey, stage);
            cleanupDisplays(stage);
            broadcastMotionStop(stage);
        }
    }

    private void cancelLingeringFor(UUID playerId, BlockPosKey key) {
        ActiveStage prevP = byPlayer.remove(playerId);
        if (prevP != null) {
            byAnvil.remove(prevP.anvilKey, prevP);
            cleanupDisplays(prevP);
        }
        ActiveStage prevA = byAnvil.remove(key);
        if (prevA != null) {
            byPlayer.remove(prevA.playerId, prevA);
            cleanupDisplays(prevA);
        }
    }

    private void tickAll() {
        if (byPlayer.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, ActiveStage>> it = byPlayer.entrySet().iterator();
        List<Runnable> callbacks = new ArrayList<>();
        while (it.hasNext()) {
            ActiveStage s = it.next().getValue();
            if (s.completed) {
                if (now >= s.lingerUntilMs) {
                    it.remove();
                    byAnvil.remove(s.anvilKey, s);
                    cleanupDisplays(s);
                }
                continue;
            }
            long elapsed = Math.max(0L, now - s.startedAtMs);
            float progress = Math.min(1f, (float) elapsed / Math.max(1, s.durationMs));
            animateDisplays(s, elapsed, progress);

            // Fire synchronized strikes
            while (s.strikesFired < s.strikeTimesMs.length && elapsed >= s.strikeTimesMs[s.strikesFired]) {
                int idx = s.strikesFired;
                s.strikesFired++;
                fireStrikeEffects(s, idx);
            }

            if (elapsed >= s.durationMs) {
                s.completed = true;
                s.lingerUntilMs = now + RESULT_LINGER_MS;
                fireFinishEffects(s);
                if (s.onComplete != null) {
                    callbacks.add(s.onComplete);
                }
            }
        }
        for (Runnable cb : callbacks) {
            try {
                cb.run();
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Forge completion callback error: " + ex.getMessage());
            }
        }
    }

    private void animateDisplays(ActiveStage s, long elapsedMs, float progress) {
        float angle = (elapsedMs / 1000.0f) * 3.2f;
        float sep = 0.36f * Math.max(0.18f, 1f - progress * 0.92f);
        float bob = (float) Math.sin(elapsedMs * 0.012) * 0.04f;
        if (s.baseDisplay != null && s.baseDisplay.isValid()) {
            s.baseDisplay.setInterpolationDelay(0);
            s.baseDisplay.setInterpolationDuration(2);
            s.baseDisplay.setTransformation(
                    new Transformation(
                            new Vector3f(-sep, 0.06f + bob, 0f),
                            new Quaternionf().rotationY(angle),
                            new Vector3f(0.55f, 0.55f, 0.55f),
                            new Quaternionf()));
        }
        if (s.matDisplay != null && s.matDisplay.isValid()) {
            float matScale = Math.max(0.08f, 0.44f * (1f - Math.max(0f, progress - 0.72f) * 3.0f));
            s.matDisplay.setInterpolationDelay(0);
            s.matDisplay.setInterpolationDuration(2);
            s.matDisplay.setTransformation(
                    new Transformation(
                            new Vector3f(sep, 0.14f - bob, 0f),
                            new Quaternionf().rotationY(-angle * 1.4f),
                            new Vector3f(matScale, matScale, matScale),
                            new Quaternionf()));
        }
        // Continuous embers while charging final strike
        World w = s.anvilCenter.getWorld();
        if (w != null && (elapsedMs / 50L) % 3L == 0L) {
            boolean finalCharge =
                    s.strikeTimesMs.length >= 2
                            && elapsedMs >= s.strikeTimesMs[s.strikeTimesMs.length - 2] + 200L
                            && elapsedMs < s.strikeTimesMs[s.strikeTimesMs.length - 1];
            w.spawnParticle(
                    finalCharge ? Particle.FLAME : Particle.ENCHANT,
                    s.anvilCenter,
                    finalCharge ? 3 : 2,
                    0.18,
                    0.08,
                    0.18,
                    0.015);
        }
    }

    private void fireStrikeEffects(ActiveStage s, int strikeIndex) {
        World w = s.anvilCenter.getWorld();
        if (w == null) {
            return;
        }
        Player p = Bukkit.getPlayer(s.playerId);
        if (p != null && p.isOnline() && p.getWorld().equals(w)) {
            p.swingMainHand();
        }
        int tugPos =
                (strikeIndex + 1 < s.tugPositions.length)
                        ? s.tugPositions[strikeIndex + 1]
                        : (s.outcome.isWin() ? 100 : 0);
        float pitch = STRIKE_PITCHES[Math.min(strikeIndex, STRIKE_PITCHES.length - 1)];
        w.playSound(s.anvilCenter, Sound.BLOCK_ANVIL_USE, 0.9f, pitch);
        boolean danger = tugPos < 35;
        w.spawnParticle(Particle.CRIT, s.anvilCenter, 6, 0.20, 0.08, 0.20, 0.08);
        w.spawnParticle(Particle.FLAME, s.anvilCenter, 4, 0.18, 0.08, 0.18, 0.04);
        if (danger) {
            w.spawnParticle(Particle.LAVA, s.anvilCenter, 4, 0.16, 0.08, 0.16, 0.03);
            w.playSound(s.anvilCenter, Sound.BLOCK_GLASS_BREAK, 0.45f, 0.7f);
        } else {
            w.spawnParticle(Particle.ENCHANT, s.anvilCenter, 5, 0.18, 0.10, 0.18, 0.08);
        }
        if (s.barDisplay != null && s.barDisplay.isValid()) {
            s.barDisplay.text(buildBarText(tugPos, strikeIndex + 1, s.strikeTimesMs.length));
        }
    }

    private void fireFinishEffects(ActiveStage s) {
        World w = s.anvilCenter.getWorld();
        if (w == null) {
            return;
        }
        if (s.matDisplay != null && s.matDisplay.isValid()) {
            s.matDisplay.remove();
        }
        if (s.baseDisplay != null && s.baseDisplay.isValid()) {
            s.baseDisplay.setInterpolationDelay(0);
            s.baseDisplay.setInterpolationDuration(4);
            s.baseDisplay.setTransformation(
                    new Transformation(
                            new Vector3f(0f, 0.24f, 0f),
                            new Quaternionf(),
                            new Vector3f(0.68f, 0.68f, 0.68f),
                            new Quaternionf()));
        }
        switch (s.outcome) {
            case GREAT_SUCCESS -> {
                w.playSound(s.anvilCenter, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.95f, 1.12f);
                w.playSound(s.anvilCenter, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.0f, 1.35f);
                w.spawnParticle(Particle.END_ROD, s.anvilCenter, 28, 0.35, 0.55, 0.35, 0.08);
                w.spawnParticle(Particle.WAX_ON, s.anvilCenter, 24, 0.38, 0.40, 0.38, 0.12);
            }
            case SUCCESS -> {
                w.playSound(s.anvilCenter, Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.25f);
                w.playSound(s.anvilCenter, Sound.BLOCK_ANVIL_LAND, 0.6f, 1.3f);
                w.spawnParticle(Particle.HAPPY_VILLAGER, s.anvilCenter, 22, 0.35, 0.35, 0.35, 0.05);
                w.spawnParticle(Particle.ENCHANT, s.anvilCenter, 20, 0.30, 0.35, 0.30, 0.2);
            }
            case FAIL -> {
                w.playSound(s.anvilCenter, Sound.BLOCK_ANVIL_DESTROY, 0.85f, 0.75f);
                w.spawnParticle(Particle.LARGE_SMOKE, s.anvilCenter, 18, 0.30, 0.25, 0.30, 0.04);
                w.spawnParticle(Particle.LAVA, s.anvilCenter, 10, 0.25, 0.20, 0.25, 0.05);
            }
            case CRIT_FAIL -> {
                w.playSound(s.anvilCenter, Sound.ENTITY_ITEM_BREAK, 1.0f, 0.72f);
                w.playSound(s.anvilCenter, Sound.BLOCK_ANVIL_DESTROY, 0.95f, 0.58f);
                w.spawnParticle(Particle.LARGE_SMOKE, s.anvilCenter, 28, 0.35, 0.30, 0.35, 0.06);
                w.spawnParticle(Particle.LAVA, s.anvilCenter, 18, 0.30, 0.25, 0.30, 0.08);
            }
        }
        if (s.barDisplay != null && s.barDisplay.isValid()) {
            NamedTextColor col =
                    switch (s.outcome) {
                        case GREAT_SUCCESS -> NamedTextColor.GOLD;
                        case SUCCESS -> NamedTextColor.GREEN;
                        case FAIL -> NamedTextColor.RED;
                        case CRIT_FAIL -> NamedTextColor.DARK_RED;
                    };
            s.barDisplay.text(Component.text(s.resultHeadline, col, TextDecoration.BOLD));
        }
        broadcastMotion(
                w,
                s.anvilCenter,
                ForgeWireCodec.encodeMotion(
                        s.playerId,
                        2,
                        s.anvilKey.x(),
                        s.anvilKey.y(),
                        s.anvilKey.z(),
                        0,
                        new int[0],
                        s.outcome.name()));
    }

    private void broadcastMotionStop(ActiveStage s) {
        World w = s.anvilCenter.getWorld();
        if (w == null) {
            return;
        }
        broadcastMotion(
                w,
                s.anvilCenter,
                ForgeWireCodec.encodeMotion(
                        s.playerId,
                        3,
                        s.anvilKey.x(),
                        s.anvilKey.y(),
                        s.anvilKey.z(),
                        0,
                        new int[0],
                        "NONE"));
    }

    private void broadcastMotion(World world, Location center, byte[] payload) {
        MotionBroadcaster b = this.motionBroadcaster;
        if (b != null && world != null && center != null && payload != null) {
            b.broadcast(world, center, payload);
        }
    }

    public static boolean isWithinBroadcastRadius(Location center, Location playerLoc) {
        if (center == null || playerLoc == null || center.getWorld() == null) {
            return false;
        }
        if (!center.getWorld().equals(playerLoc.getWorld())) {
            return false;
        }
        return center.distanceSquared(playerLoc) <= BROADCAST_RADIUS_SQ;
    }

    private ItemDisplay spawnStageItem(World world, Location loc, ItemStack stack, float scale) {
        return world.spawn(
                loc,
                ItemDisplay.class,
                d -> {
                    d.setItemStack(stack);
                    d.setPersistent(false);
                    d.setBillboard(Display.Billboard.FIXED);
                    d.setViewRange(0.75f);
                    d.setTransformation(
                            new Transformation(
                                    new Vector3f(0f, 0.06f, 0f),
                                    new Quaternionf(),
                                    new Vector3f(scale, scale, scale),
                                    new Quaternionf()));
                    d.getPersistentDataContainer()
                            .set(stageMarkerKey, PersistentDataType.BYTE, (byte) 1);
                });
    }

    private static final TextColor BAR_GOLD = TextColor.color(0xE8C15A);
    private static final TextColor BAR_WIN = TextColor.color(0x4E9A51);
    private static final TextColor BAR_FAIL = TextColor.color(0xB83B3B);
    private static final TextColor BAR_MARKER = TextColor.color(0xFFF0A6);

    private TextDisplay spawnStageBar(World world, Location loc, int tugPos, int strike, int total) {
        return world.spawn(
                loc,
                TextDisplay.class,
                d -> {
                    d.text(buildBarText(tugPos, strike, total));
                    d.setPersistent(false);
                    d.setBillboard(Display.Billboard.CENTER);
                    d.setBackgroundColor(Color.fromARGB(235, 24, 21, 18));
                    d.setShadowed(true);
                    d.setViewRange(0.75f);
                    d.setTransformation(
                            new Transformation(
                                    new Vector3f(0f, 0f, 0f),
                                    new Quaternionf(),
                                    new Vector3f(0.82f, 0.82f, 0.82f),
                                    new Quaternionf()));
                    d.getPersistentDataContainer()
                            .set(stageMarkerKey, PersistentDataType.BYTE, (byte) 1);
                });
    }

    private static Component buildBarText(int tugPos, int strike, int total) {
        int clamped = Math.max(0, Math.min(100, tugPos));
        int segments = 10;
        int marker = Math.min(segments - 1, (clamped * segments) / 100);
        Component line =
                Component.text(" 鍛造 " + strike + "/" + total + " ", BAR_GOLD)
                        .append(Component.text("崩壊 ", BAR_FAIL));
        for (int i = 0; i < segments; i++) {
            if (i == marker) {
                line = line.append(Component.text("◆", BAR_MARKER, TextDecoration.BOLD));
            } else if (i < marker) {
                line = line.append(Component.text("█", BAR_WIN));
            } else {
                line = line.append(Component.text("█", BAR_FAIL));
            }
        }
        return line.append(Component.text(" 成功 ", BAR_WIN));
    }

    private void cleanupDisplays(ActiveStage s) {
        removeQuietly(s.baseDisplay);
        removeQuietly(s.matDisplay);
        removeQuietly(s.barDisplay);
    }

    private static void removeQuietly(Entity e) {
        if (e != null && e.isValid()) {
            e.remove();
        }
    }

    // --- Anvil protection while forging + orphan sweep ---

    /** True while this anvil (or the block directly below an actively forging anvil) is protected. */
    public boolean isAnvilOrSupport(Block block) {
        return isProtectedAnvilOrSupport(block);
    }

    private boolean isProtectedAnvilOrSupport(Block block) {
        if (block == null) {
            return false;
        }
        ActiveStage direct = byAnvil.get(BlockPosKey.of(block));
        if (direct != null && !direct.completed) {
            return true;
        }
        ActiveStage above = byAnvil.get(BlockPosKey.of(block.getRelative(0, 1, 0)));
        return above != null && !above.completed;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (isProtectedAnvilOrSupport(event.getBlock())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("鍛造中の金床（および土台）は破壊できません", NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (isProtectedAnvilOrSupport(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block b : event.getBlocks()) {
            if (isProtectedAnvilOrSupport(b)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block b : event.getBlocks()) {
            if (isProtectedAnvilOrSupport(b)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedAnvilOrSupport);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedAnvilOrSupport);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        String worldName = event.getWorld().getName();
        List<ActiveStage> toRemove = new ArrayList<>();
        for (ActiveStage stage : byPlayer.values()) {
            if (stage.anvilKey != null && worldName.equals(stage.anvilKey.worldName())) {
                toRemove.add(stage);
            }
        }
        for (ActiveStage stage : toRemove) {
            byPlayer.remove(stage.playerId, stage);
            byAnvil.remove(stage.anvilKey, stage);
            cleanupDisplays(stage);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof Display
                    && entity.getPersistentDataContainer()
                            .has(stageMarkerKey, PersistentDataType.BYTE)) {
                if (!isManagedDisplay(entity)) {
                    entity.remove();
                }
            }
        }
    }

    private boolean isManagedDisplay(Entity entity) {
        UUID id = entity.getUniqueId();
        for (ActiveStage s : byPlayer.values()) {
            if ((s.baseDisplay != null && s.baseDisplay.getUniqueId().equals(id))
                    || (s.matDisplay != null && s.matDisplay.getUniqueId().equals(id))
                    || (s.barDisplay != null && s.barDisplay.getUniqueId().equals(id))) {
                return true;
            }
        }
        return false;
    }
}
