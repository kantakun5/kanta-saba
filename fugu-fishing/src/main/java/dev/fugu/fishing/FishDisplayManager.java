package dev.fugu.fishing;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Manages living multi-fish glass aquariums and size-proportional wall gyotaku frames
 * using non-persistent PDC-tagged Display Entities backed by SQLite {@code fish_displays}.
 */
public final class FishDisplayManager implements Listener {
    public static final NamespacedKey KEY_DISPLAY_ENTITY =
            new NamespacedKey(FishItems.NAMESPACE, "display_entity");
    public static final NamespacedKey KEY_DISPLAY_ID =
            new NamespacedKey(FishItems.NAMESPACE, "display_id");
    public static final String DISPLAY_SCOREBOARD_TAG = "fugu_fishing_display";

    private static final double ANIM_RADIUS_SQ = 28.0 * 28.0;
    private static final double BUBBLE_RADIUS_SQ = 24.0 * 24.0;

    public record ActionOutcome(boolean success, String message, FishingDatabase.DisplayRecord record) {}

    private static final class SwimmingFishNode {
        final ItemDisplay entity;
        final int index;
        final double sizeCm;

        SwimmingFishNode(ItemDisplay entity, int index, double sizeCm) {
            this.entity = entity;
            this.index = index;
            this.sizeCm = sizeCm;
        }
    }

    private static final class SpawnedBundle {
        final String displayId;
        final List<Display> allDisplays = new ArrayList<>();
        final List<SwimmingFishNode> swimmingFish = new ArrayList<>();
        final Set<UUID> entityUuids = new HashSet<>();

        SpawnedBundle(String displayId) {
            this.displayId = displayId;
        }
    }

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final FishingDatabase database;
    private final Map<String, FishingDatabase.DisplayRecord> recordsById = new ConcurrentHashMap<>();
    private final FishDisplayLogic.ProtectionIndex protectionIndex = new FishDisplayLogic.ProtectionIndex();
    private final Map<String, SpawnedBundle> spawnedById = new ConcurrentHashMap<>();
    private final Map<UUID, Long> interactDebounceMs = new ConcurrentHashMap<>();

    private BukkitTask tickTask;
    private long animStep = 0L;
    private Runnable changeHook;
    private Predicate<UUID> interactSuppressed = id -> false;

    public FishDisplayManager(
            JavaPlugin plugin, FishingConfig config, FishingDatabase database) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.database = Objects.requireNonNull(database, "database");
    }

    public void setChangeHook(Runnable changeHook) {
        this.changeHook = changeHook;
    }

    public void setInteractSuppressed(Predicate<UUID> interactSuppressed) {
        this.interactSuppressed = interactSuppressed == null ? id -> false : interactSuppressed;
    }

    public void start() {
        loadFromDatabase();
        for (World world : Bukkit.getWorlds()) {
            purgeOrphanEntitiesInWorld(world);
            spawnLoadedInWorld(world);
        }
        if (tickTask == null && plugin.isEnabled()) {
            tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
        }
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        despawnAll();
        for (World world : Bukkit.getWorlds()) {
            purgeOrphanEntitiesInWorld(world);
        }
        recordsById.clear();
        protectionIndex.clear();
        interactDebounceMs.clear();
    }

    public static boolean isOwnedDisplayEntity(Entity entity) {
        if (!(entity instanceof Display)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        Byte marker = pdc.get(KEY_DISPLAY_ENTITY, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    public static String displayIdOf(Entity entity) {
        if (entity == null) {
            return null;
        }
        return entity.getPersistentDataContainer().get(KEY_DISPLAY_ID, PersistentDataType.STRING);
    }

    public List<FishingDatabase.DisplayRecord> displaysOf(UUID ownerUuid) {
        List<FishingDatabase.DisplayRecord> out = new ArrayList<>();
        if (ownerUuid == null) {
            return out;
        }
        for (FishingDatabase.DisplayRecord rec : recordsById.values()) {
            if (ownerUuid.equals(rec.ownerUuid())) {
                out.add(rec);
            }
        }
        out.sort(java.util.Comparator.comparingLong(FishingDatabase.DisplayRecord::createdAtMs));
        return out;
    }

    public int activeRecordCount() {
        return recordsById.size();
    }

    public int activeEntityCount() {
        int count = 0;
        for (SpawnedBundle b : spawnedById.values()) {
            for (Display d : b.allDisplays) {
                if (d != null && d.isValid() && !d.isDead()) {
                    count++;
                }
            }
        }
        return count;
    }

    public synchronized ActionOutcome placeDisplay(
            UUID ownerUuid,
            String ownerName,
            DisplayKitKind kind,
            Location cellLocation,
            String facing) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(cellLocation, "cellLocation");
        World world = cellLocation.getWorld();
        if (world == null) {
            return new ActionOutcome(false, "ワールドが見つかりません", null);
        }
        if (FishDisplayLogic.isForbiddenWorld(world.getName())) {
            return new ActionOutcome(false, "レイド・保護区域では水槽・魚拓を設置できません", null);
        }
        if (displaysOf(ownerUuid).size() >= config.maxDisplaysPerPlayer()) {
            return new ActionOutcome(
                    false,
                    "設置上限 (" + config.maxDisplaysPerPlayer() + "台) に達しています",
                    null);
        }
        int bx = cellLocation.getBlockX();
        int by = cellLocation.getBlockY();
        int bz = cellLocation.getBlockZ();
        String normFacing = FishDisplayLogic.normalizeCardinalFacing(facing, "SOUTH");
        FishDisplayLogic.BlockPos cellPos = new FishDisplayLogic.BlockPos(world.getName(), bx, by, bz);
        if (protectionIndex.isOccupiedCell(cellPos)) {
            return new ActionOutcome(false, "ここにはすでに展示が設置されています", null);
        }

        Block cellBlock = world.getBlockAt(bx, by, bz);
        if (!cellBlock.isEmpty() && !cellBlock.isPassable()) {
            return new ActionOutcome(false, "設置先に空間がありません", null);
        }
        if (kind == DisplayKitKind.AQUARIUM) {
            Block above = cellBlock.getRelative(BlockFace.UP);
            if (!above.isEmpty() && !above.isPassable()) {
                return new ActionOutcome(false, "水槽の上に 1 ブロック分の空間が必要です", null);
            }
            Block floor = cellBlock.getRelative(BlockFace.DOWN);
            if (floor.isEmpty()) {
                return new ActionOutcome(false, "水槽の下に床ブロックが必要です", null);
            }
        } else {
            BlockFace face = FishDisplayLogic.cardinalFace(normFacing);
            Block back = world.getBlockAt(bx - face.getModX(), by - face.getModY(), bz - face.getModZ());
            if (back.isEmpty()) {
                return new ActionOutcome(false, "魚拓を掛ける壁ブロックが必要です", null);
            }
        }

        String id = UUID.randomUUID().toString().substring(0, 8);
        FishingDatabase.DisplayRecord rec =
                new FishingDatabase.DisplayRecord(
                        id,
                        ownerUuid,
                        ownerName == null ? "" : ownerName,
                        kind,
                        world.getName(),
                        bx,
                        by,
                        bz,
                        normFacing,
                        List.of(),
                        System.currentTimeMillis());
        try {
            database.insertDisplay(rec);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to insert display " + id, ex);
            return new ActionOutcome(false, "データベース保存に失敗しました", null);
        }
        indexRecord(rec);
        if (world.isChunkLoaded(bx >> 4, bz >> 4)) {
            spawnDisplayBundle(world, rec);
        }
        notifyChanged();
        return new ActionOutcome(true, kind.jaName() + " (ID:" + id + ") を設置しました", rec);
    }

    public synchronized ActionOutcome removeDisplay(String displayId, Player actor, boolean adminBypass) {
        if (displayId == null || displayId.isBlank()) {
            return new ActionOutcome(false, "展示 ID を指定してください", null);
        }
        FishingDatabase.DisplayRecord rec = recordsById.get(displayId.trim());
        if (rec == null) {
            return new ActionOutcome(false, "指定した展示が見つかりません: " + displayId, null);
        }
        if (!adminBypass && (actor == null || !rec.ownerUuid().equals(actor.getUniqueId()))) {
            return new ActionOutcome(false, "この展示は他のプレイヤーの所有物です", null);
        }
        // B-257: judged at confirm time with the actor's current world; rejection keeps the
        // record, its fish and ownership untouched (no delete, no hand-over).
        ActionOutcome boundaryReject = boundaryRejectionFor(actor, rec);
        if (boundaryReject != null) {
            return boundaryReject;
        }
        try {
            database.deleteDisplay(rec.id());
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to delete display " + rec.id(), ex);
            return new ActionOutcome(false, "展示削除の保存に失敗しました", null);
        }
        unindexRecord(rec);
        despawnBundle(rec.id());

        Player recipient = actor != null ? actor : Bukkit.getPlayer(rec.ownerUuid());
        if (recipient != null && recipient.isOnline()) {
            FishingRodHelper.giveOrDrop(recipient, FishItems.createDisplayKitItem(rec.kind(), 1));
            for (StoredFish fish : rec.fishList()) {
                FishingRodHelper.giveOrDrop(recipient, FishItems.createFishItem(fish));
            }
            recipient.playSound(recipient.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.8f, 1.1f);
        }
        notifyChanged();
        return new ActionOutcome(
                true,
                rec.kind().jaName() + " (ID:" + rec.id() + ") を回収しました（格納魚 " + rec.fishList().size() + "匹返却）",
                rec);
    }

    public synchronized ActionOutcome addFishToDisplay(String displayId, Player actor, StoredFish fish) {
        FishingDatabase.DisplayRecord rec = recordsById.get(displayId);
        if (rec == null) {
            return new ActionOutcome(false, "展示が見つかりません", null);
        }
        if (actor == null || !rec.ownerUuid().equals(actor.getUniqueId())) {
            return new ActionOutcome(false, "この展示は他のプレイヤーの所有物です", null);
        }
        ActionOutcome boundaryReject = boundaryRejectionFor(actor, rec);
        if (boundaryReject != null) {
            return boundaryReject;
        }
        if (!FishDisplayLogic.canAddFish(rec.kind(), rec.fishList(), config.maxFishPerAquarium())) {
            int cap = rec.kind() == DisplayKitKind.AQUARIUM ? config.maxFishPerAquarium() : 1;
            return new ActionOutcome(false, rec.kind().jaName() + " は満杯です (最大 " + cap + "匹)", rec);
        }
        List<StoredFish> updated = new ArrayList<>(rec.fishList());
        updated.add(fish);
        try {
            database.updateDisplayFishList(rec.id(), updated);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to update display fish_json", ex);
            return new ActionOutcome(false, "展示更新の保存に失敗しました", rec);
        }
        FishingDatabase.DisplayRecord next =
                new FishingDatabase.DisplayRecord(
                        rec.id(),
                        rec.ownerUuid(),
                        rec.ownerName(),
                        rec.kind(),
                        rec.world(),
                        rec.x(),
                        rec.y(),
                        rec.z(),
                        rec.facing(),
                        List.copyOf(updated),
                        rec.createdAtMs());
        recordsById.put(next.id(), next);
        respawnIfLoaded(next);
        notifyChanged();
        String fishName = FishCatalog.find(fish.fishId()).map(FishSpecies::jaName).orElse(fish.fishId());
        return new ActionOutcome(true, fishName + " を " + next.kind().jaName() + " に入れました", next);
    }

    public synchronized ActionOutcome popLastFish(String displayId, Player actor) {
        FishingDatabase.DisplayRecord rec = recordsById.get(displayId);
        if (rec == null) {
            return new ActionOutcome(false, "展示が見つかりません", null);
        }
        if (actor == null || !rec.ownerUuid().equals(actor.getUniqueId())) {
            return new ActionOutcome(false, "この展示は他のプレイヤーの所有物です", null);
        }
        ActionOutcome boundaryReject = boundaryRejectionFor(actor, rec);
        if (boundaryReject != null) {
            return boundaryReject;
        }
        if (rec.fishList().isEmpty()) {
            return new ActionOutcome(false, rec.kind().jaName() + " にはまだ魚が入っていません", rec);
        }
        List<StoredFish> updated = new ArrayList<>(rec.fishList());
        StoredFish popped = updated.remove(updated.size() - 1);
        try {
            database.updateDisplayFishList(rec.id(), updated);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to pop display fish", ex);
            return new ActionOutcome(false, "展示更新の保存に失敗しました", rec);
        }
        FishingDatabase.DisplayRecord next =
                new FishingDatabase.DisplayRecord(
                        rec.id(),
                        rec.ownerUuid(),
                        rec.ownerName(),
                        rec.kind(),
                        rec.world(),
                        rec.x(),
                        rec.y(),
                        rec.z(),
                        rec.facing(),
                        List.copyOf(updated),
                        rec.createdAtMs());
        recordsById.put(next.id(), next);
        FishingRodHelper.giveOrDrop(actor, FishItems.createFishItem(popped));
        respawnIfLoaded(next);
        notifyChanged();
        String fishName = FishCatalog.find(popped.fishId()).map(FishSpecies::jaName).orElse(popped.fishId());
        return new ActionOutcome(true, fishName + " を取り出しました", next);
    }

    /**
     * B-257 boundary for display mutations: the actor's current world must be allowed, and a
     * display recorded in a forbidden world stays preserved. Unknown verdicts fail closed.
     */
    private ActionOutcome boundaryRejectionFor(Player actor, FishingDatabase.DisplayRecord rec) {
        FishingBoundaryGuard.Verdict actorVerdict = FishingBoundaryGuard.evaluate(actor);
        if (!FishingBoundaryGuard.isAllowed(actorVerdict)) {
            return new ActionOutcome(
                    false, FishingBoundaryGuard.messageFor(actorVerdict), rec);
        }
        if (rec != null
                && !FishingBoundaryGuard.isAllowed(
                        FishingBoundaryGuard.evaluateWorldName(rec.world()))) {
            return new ActionOutcome(false, FishingBoundaryGuard.MESSAGE_FORBIDDEN, rec);
        }
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (interactSuppressed.test(player.getUniqueId())) {
            return;
        }
        Action action = event.getAction();
        boolean isRight = action == Action.RIGHT_CLICK_BLOCK || action == Action.RIGHT_CLICK_AIR;
        boolean isLeft = action == Action.LEFT_CLICK_BLOCK || action == Action.LEFT_CLICK_AIR;
        if (!isRight && !isLeft) {
            return;
        }

        ItemStack hand = player.getInventory().getItemInMainHand();
        Optional<DisplayKitKind> heldKit = FishItems.readDisplayKit(hand);
        if (isRight && heldKit.isPresent() && action == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
            if (event.useInteractedBlock() == Event.Result.DENY
                    || event.useItemInHand() == Event.Result.DENY) {
                return;
            }
            if (debounceInteract(player.getUniqueId())) {
                return;
            }
            event.setCancelled(true);
            Block clicked = event.getClickedBlock();
            BlockFace face = event.getBlockFace();
            DisplayKitKind kit = heldKit.get();
            if (kit == DisplayKitKind.AQUARIUM && face != BlockFace.UP) {
                player.sendMessage(Component.text("§cガラス水槽は床ブロックの上面へ設置してください"));
                return;
            }
            if (kit == DisplayKitKind.GYOTAKU
                    && face != BlockFace.NORTH
                    && face != BlockFace.SOUTH
                    && face != BlockFace.EAST
                    && face != BlockFace.WEST) {
                player.sendMessage(Component.text("§c魚拓フレームは壁面（東西南北）へ設置してください"));
                return;
            }
            Block target = clicked.getRelative(face);
            String facing = kit == DisplayKitKind.GYOTAKU ? face.name() : "SOUTH";
            ActionOutcome outcome = placeDisplay(player.getUniqueId(), player.getName(), kit, target.getLocation(), facing);
            player.sendMessage(Component.text((outcome.success() ? "§b" : "§c") + outcome.message()));
            if (outcome.success() && player.getGameMode() != org.bukkit.GameMode.CREATIVE) {
                int nextAmt = hand.getAmount() - 1;
                if (nextAmt <= 0) {
                    player.getInventory().setItemInMainHand(null);
                } else {
                    hand.setAmount(nextAmt);
                }
                player.playSound(target.getLocation(), Sound.BLOCK_WOOD_PLACE, 0.9f, 1.1f);
            }
            return;
        }

        // Check ray intersection against existing displays within 5.0 blocks
        FishingDatabase.DisplayRecord targetRec = findTargetedDisplay(player, event.getClickedBlock());
        if (targetRec == null) {
            return;
        }

        if (isLeft && player.isSneaking()) {
            if (debounceInteract(player.getUniqueId())) {
                return;
            }
            event.setCancelled(true);
            boolean adminBypass = player.hasPermission("fugu.fishing.admin");
            ActionOutcome res = removeDisplay(targetRec.id(), player, adminBypass);
            player.sendMessage(Component.text((res.success() ? "§a" : "§c") + res.message()));
            return;
        }

        if (isRight) {
            if (debounceInteract(player.getUniqueId())) {
                return;
            }
            event.setCancelled(true);
            Optional<StoredFish> heldFish = FishItems.readFish(hand);
            if (heldFish.isPresent()) {
                ActionOutcome res = addFishToDisplay(targetRec.id(), player, heldFish.get());
                player.sendMessage(Component.text((res.success() ? "§b" : "§c") + res.message()));
                if (res.success()) {
                    int nextAmt = hand.getAmount() - 1;
                    if (nextAmt <= 0) {
                        player.getInventory().setItemInMainHand(null);
                    } else {
                        hand.setAmount(nextAmt);
                    }
                    player.playSound(player.getLocation(), Sound.ENTITY_FISH_SWIM, 0.8f, 1.2f);
                }
                return;
            }
            if (hand.getType().isAir()) {
                ActionOutcome res = popLastFish(targetRec.id(), player);
                player.sendMessage(Component.text((res.success() ? "§a" : "§e") + res.message()));
            } else {
                player.sendMessage(
                        Component.text(
                                "§b[" + targetRec.kind().jaName() + " ID:" + targetRec.id() + "] §7魚 "
                                        + targetRec.fishList().size() + "匹格納（魚を持って右クリックで追加 / 空手で取出 / Shift+左で回収）"));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("§c展示（水槽・魚拓）に保護されているため破壊できません"));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        BlockFace dir = event.getDirection();
        for (Block b : event.getBlocks()) {
            if (isProtectedBlock(b) || isProtectedBlock(b.getRelative(dir))) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (isOccupiedCell(event.getBlockPlaced())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("§c展示（水槽・魚拓）が設置されている場所にはブロックを置けません"));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        BlockFace dir = event.getDirection();
        for (Block b : event.getBlocks()) {
            if (isProtectedBlock(b) || isProtectedBlock(b.getRelative(dir))) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        World world = event.getWorld();
        for (Entity entity : new ArrayList<>(event.getEntities())) {
            if (isOwnedDisplayEntity(entity)) {
                String dispId = displayIdOf(entity);
                SpawnedBundle bundle = dispId == null ? null : spawnedById.get(dispId);
                if (bundle == null || !bundle.entityUuids.contains(entity.getUniqueId())) {
                    entity.remove();
                }
            }
        }
        int cx = event.getChunk().getX();
        int cz = event.getChunk().getZ();
        spawnChunkDisplays(world, cx, cz);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        spawnChunkDisplays(event.getWorld(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        World world = event.getWorld();
        int cx = event.getChunk().getX();
        int cz = event.getChunk().getZ();
        for (FishingDatabase.DisplayRecord rec : recordsById.values()) {
            if (rec.world().equals(world.getName()) && (rec.x() >> 4) == cx && (rec.z() >> 4) == cz) {
                despawnBundle(rec.id());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        World world = event.getWorld();
        purgeOrphanEntitiesInWorld(world);
        spawnLoadedInWorld(world);
    }

    private void tick() {
        animStep++;
        boolean bubbleTick = (animStep % 2L) == 0L;
        for (SpawnedBundle bundle : spawnedById.values()) {
            FishingDatabase.DisplayRecord rec = recordsById.get(bundle.displayId);
            if (rec == null || rec.kind() != DisplayKitKind.AQUARIUM) {
                continue;
            }
            World world = Bukkit.getWorld(rec.world());
            if (world == null) {
                continue;
            }
            List<Player> players = world.getPlayers();
            if (players.isEmpty()) {
                continue;
            }
            double cx = rec.x() + 0.5;
            double cy = rec.y() + 0.55;
            double cz = rec.z() + 0.5;
            if (!anyPlayerWithin(players, cx, cy, cz, ANIM_RADIUS_SQ)) {
                continue;
            }
            int total = Math.max(1, bundle.swimmingFish.size());
            for (SwimmingFishNode node : bundle.swimmingFish) {
                ItemDisplay d = node.entity;
                if (d == null || !d.isValid() || d.isDead()) {
                    continue;
                }
                FishDisplayLogic.OrbitPose pose =
                        FishDisplayLogic.aquariumOrbitPose(node.index, total, animStep, node.sizeCm);
                d.setInterpolationDelay(0);
                d.setInterpolationDuration(10);
                d.setTransformation(
                        new Transformation(
                                new Vector3f(pose.offsetX(), pose.offsetY(), pose.offsetZ()),
                                new Quaternionf().rotationY(pose.yawRad()),
                                new Vector3f(pose.scale(), pose.scale(), pose.scale()),
                                new Quaternionf()));
            }
            if (bubbleTick && anyPlayerWithin(players, cx, cy, cz, BUBBLE_RADIUS_SQ)) {
                world.spawnParticle(
                        Particle.BUBBLE_POP,
                        new Location(world, cx, rec.y() + 0.35, cz),
                        2,
                        0.32,
                        0.15,
                        0.22,
                        0.02);
            }
        }
    }

    private void loadFromDatabase() {
        recordsById.clear();
        protectionIndex.clear();
        try {
            for (FishingDatabase.DisplayRecord rec : database.getAllDisplays()) {
                indexRecord(rec);
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load fish_displays from SQLite", ex);
        }
    }

    private void indexRecord(FishingDatabase.DisplayRecord rec) {
        recordsById.put(rec.id(), rec);
        protectionIndex.index(rec);
    }

    private void unindexRecord(FishingDatabase.DisplayRecord rec) {
        recordsById.remove(rec.id());
        protectionIndex.unindex(rec);
    }

    private boolean isProtectedBlock(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        FishDisplayLogic.BlockPos pos =
                new FishDisplayLogic.BlockPos(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        return protectionIndex.isProtectedBlock(pos);
    }

    private boolean isOccupiedCell(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        FishDisplayLogic.BlockPos pos =
                new FishDisplayLogic.BlockPos(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        return protectionIndex.isOccupiedCell(pos);
    }

    private void spawnLoadedInWorld(World world) {
        for (FishingDatabase.DisplayRecord rec : recordsById.values()) {
            if (rec.world().equals(world.getName()) && world.isChunkLoaded(rec.x() >> 4, rec.z() >> 4)) {
                if (!spawnedById.containsKey(rec.id())) {
                    spawnDisplayBundle(world, rec);
                }
            }
        }
    }

    private void spawnChunkDisplays(World world, int cx, int cz) {
        for (FishingDatabase.DisplayRecord rec : recordsById.values()) {
            if (rec.world().equals(world.getName()) && (rec.x() >> 4) == cx && (rec.z() >> 4) == cz) {
                if (!spawnedById.containsKey(rec.id())) {
                    spawnDisplayBundle(world, rec);
                }
            }
        }
    }

    private void respawnIfLoaded(FishingDatabase.DisplayRecord rec) {
        despawnBundle(rec.id());
        World world = Bukkit.getWorld(rec.world());
        if (world != null && world.isChunkLoaded(rec.x() >> 4, rec.z() >> 4)) {
            spawnDisplayBundle(world, rec);
        }
    }

    private void spawnDisplayBundle(World world, FishingDatabase.DisplayRecord rec) {
        despawnBundle(rec.id());
        SpawnedBundle bundle = new SpawnedBundle(rec.id());
        spawnedById.put(rec.id(), bundle);
        if (rec.kind() == DisplayKitKind.AQUARIUM) {
            spawnAquarium(world, rec, bundle);
        } else {
            spawnGyotaku(world, rec, bundle);
        }
    }

    private void spawnAquarium(World world, FishingDatabase.DisplayRecord rec, SpawnedBundle bundle) {
        Location baseLoc = new Location(world, rec.x() + 0.5, rec.y(), rec.z() + 0.5);
        // Spruce wood stand
        addBlock(bundle, world, baseLoc, rec.id(), Material.SPRUCE_PLANKS, -0.75f, 0.0f, -0.50f, 1.50f, 0.14f, 1.00f, 0f);
        // Sand substrate
        addBlock(bundle, world, baseLoc, rec.id(), Material.SAND, -0.68f, 0.14f, -0.43f, 1.36f, 0.08f, 0.86f, 0f);
        // Seagrass & coral accents
        addBlock(bundle, world, baseLoc, rec.id(), Material.SEAGRASS, -0.46f, 0.22f, -0.22f, 0.26f, 0.34f, 0.26f, 0f);
        addBlock(bundle, world, baseLoc, rec.id(), Material.BRAIN_CORAL, 0.20f, 0.22f, 0.08f, 0.24f, 0.24f, 0.24f, 0f);
        // Glass tank enclosure
        addBlock(bundle, world, baseLoc, rec.id(), Material.LIGHT_BLUE_STAINED_GLASS, -0.72f, 0.18f, -0.47f, 1.44f, 0.82f, 0.94f, 0f);

        // Swimming fish ItemDisplays (up to 5)
        Location center = new Location(world, rec.x() + 0.5, rec.y() + 0.56, rec.z() + 0.5);
        List<StoredFish> fishList = rec.fishList();
        int total = Math.max(1, fishList.size());
        for (int i = 0; i < fishList.size(); i++) {
            StoredFish f = fishList.get(i);
            FishDisplayLogic.OrbitPose pose = FishDisplayLogic.aquariumOrbitPose(i, total, animStep, f.sizeCm());
            ItemStack fishStack = FishItems.createFishItem(f);
            final int fishIndex = i;
            ItemDisplay itemDisp =
                    world.spawn(
                            center,
                            ItemDisplay.class,
                            d -> {
                                applyCommonProps(d, rec.id());
                                d.setItemStack(fishStack);
                                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                                d.setBillboard(Display.Billboard.FIXED);
                                d.setTransformation(
                                        new Transformation(
                                                new Vector3f(pose.offsetX(), pose.offsetY(), pose.offsetZ()),
                                                new Quaternionf().rotationY(pose.yawRad()),
                                                new Vector3f(pose.scale(), pose.scale(), pose.scale()),
                                                new Quaternionf()));
                            });
            trackSpawned(bundle, itemDisp);
            bundle.swimmingFish.add(new SwimmingFishNode(itemDisp, fishIndex, f.sizeCm()));
        }

        // Header TextDisplay
        String header = buildAquariumHeader(rec, config.maxFishPerAquarium());
        Location textLoc = new Location(world, rec.x() + 0.5, rec.y() + 1.15, rec.z() + 0.5);
        TextDisplay textDisp =
                world.spawn(
                        textLoc,
                        TextDisplay.class,
                        d -> {
                            applyCommonProps(d, rec.id());
                            d.text(Component.text(header));
                            d.setBillboard(Display.Billboard.CENTER);
                            d.setBackgroundColor(Color.fromARGB(0xB01A1E24));
                            d.setShadowed(true);
                            d.setLineWidth(180);
                            d.setTransformation(
                                    new Transformation(
                                            new Vector3f(0f, 0f, 0f),
                                            new Quaternionf(),
                                            new Vector3f(0.55f, 0.55f, 0.55f),
                                            new Quaternionf()));
                        });
        trackSpawned(bundle, textDisp);
    }

    private void spawnGyotaku(World world, FishingDatabase.DisplayRecord rec, SpawnedBundle bundle) {
        BlockFace face = FishDisplayLogic.cardinalFace(rec.facing());
        float yaw = FishDisplayLogic.facingYawRad(rec.facing());
        // Mount slightly off the backing wall inside (x,y,z)
        double wallOffset = -0.44;
        double cx = rec.x() + 0.5 + face.getModX() * wallOffset;
        double cy = rec.y() + 0.5;
        double cz = rec.z() + 0.5 + face.getModZ() * wallOffset;
        Location mountLoc = new Location(world, cx, cy, cz);

        // Dark oak frame
        addBlock(bundle, world, mountLoc, rec.id(), Material.DARK_OAK_PLANKS, -0.55f, -0.40f, -0.02f, 1.10f, 0.80f, 0.05f, yaw);
        // Parchment / birch paper backing
        addBlock(bundle, world, mountLoc, rec.id(), Material.BIRCH_PLANKS, -0.47f, -0.32f, 0.02f, 0.94f, 0.64f, 0.03f, yaw);

        StoredFish fish = rec.fishList().isEmpty() ? null : rec.fishList().get(0);
        float displayScale = 0f;
        if (fish != null) {
            final float scale = FishDisplayLogic.gyotakuScale(fish.sizeCm());
            displayScale = scale;
            ItemStack fishStack = FishItems.createFishItem(fish);
            Location fishLoc = new Location(world, cx + face.getModX() * 0.09, cy, cz + face.getModZ() * 0.09);
            ItemDisplay itemDisp =
                    world.spawn(
                            fishLoc,
                            ItemDisplay.class,
                            d -> {
                                applyCommonProps(d, rec.id());
                                d.setItemStack(fishStack);
                                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                                d.setBillboard(Display.Billboard.FIXED);
                                d.setTransformation(
                                        new Transformation(
                                                new Vector3f(0f, 0f, 0f),
                                                new Quaternionf().rotationY(yaw),
                                                new Vector3f(scale, scale, scale * 0.35f),
                                                new Quaternionf()));
                            });
            trackSpawned(bundle, itemDisp);
        }

        String plaque = buildGyotakuPlaque(rec, fish);
        double plaqueY = cy + FishDisplayLogic.gyotakuPlaqueYOffset(displayScale);
        Location textLoc = new Location(world, cx + face.getModX() * 0.14, plaqueY, cz + face.getModZ() * 0.14);
        TextDisplay textDisp =
                world.spawn(
                        textLoc,
                        TextDisplay.class,
                        d -> {
                            applyCommonProps(d, rec.id());
                            d.text(Component.text(plaque));
                            d.setBillboard(Display.Billboard.CENTER);
                            d.setBackgroundColor(Color.fromARGB(0xCC241C14));
                            d.setShadowed(true);
                            d.setLineWidth(180);
                            d.setTransformation(
                                    new Transformation(
                                            new Vector3f(0f, 0f, 0f),
                                            new Quaternionf(),
                                            new Vector3f(0.55f, 0.55f, 0.55f),
                                            new Quaternionf()));
                        });
        trackSpawned(bundle, textDisp);
    }

    private void addBlock(
            SpawnedBundle bundle,
            World world,
            Location loc,
            String displayId,
            Material material,
            float tx,
            float ty,
            float tz,
            float sx,
            float sy,
            float sz,
            float yawRad) {
        BlockDisplay bd =
                world.spawn(
                        loc,
                        BlockDisplay.class,
                        d -> {
                            applyCommonProps(d, displayId);
                            d.setBlock(Bukkit.createBlockData(material));
                            Quaternionf rot = new Quaternionf().rotationY(yawRad);
                            Vector3f trans = new Vector3f(tx, ty, tz).rotate(rot);
                            d.setTransformation(
                                    new Transformation(trans, rot, new Vector3f(sx, sy, sz), new Quaternionf()));
                        });
        trackSpawned(bundle, bd);
    }

    private static void applyCommonProps(Display display, String displayId) {
        display.setPersistent(false);
        display.setInvulnerable(true);
        display.setGravity(false);
        display.setViewRange(0.75f);
        display.setShadowRadius(0f);
        display.setShadowStrength(0f);
        display.setBrightness(new Display.Brightness(15, 15));
        display.addScoreboardTag(DISPLAY_SCOREBOARD_TAG);
        PersistentDataContainer pdc = display.getPersistentDataContainer();
        pdc.set(KEY_DISPLAY_ENTITY, PersistentDataType.BYTE, (byte) 1);
        pdc.set(KEY_DISPLAY_ID, PersistentDataType.STRING, displayId);
    }

    private static void trackSpawned(SpawnedBundle bundle, Display display) {
        if (display != null) {
            bundle.allDisplays.add(display);
            bundle.entityUuids.add(display.getUniqueId());
        }
    }

    private void despawnBundle(String displayId) {
        SpawnedBundle bundle = spawnedById.remove(displayId);
        if (bundle == null) {
            return;
        }
        for (Display d : bundle.allDisplays) {
            if (d != null) {
                try {
                    d.remove();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private void despawnAll() {
        for (String id : spawnedById.keySet().toArray(String[]::new)) {
            despawnBundle(id);
        }
        spawnedById.clear();
    }

    private void purgeOrphanEntitiesInWorld(World world) {
        if (world == null) {
            return;
        }
        for (Display d : new ArrayList<>(world.getEntitiesByClass(Display.class))) {
            if (isOwnedDisplayEntity(d)) {
                String dispId = displayIdOf(d);
                SpawnedBundle bundle = dispId == null ? null : spawnedById.get(dispId);
                if (bundle == null || !bundle.entityUuids.contains(d.getUniqueId())) {
                    d.remove();
                }
            }
        }
    }

    private FishingDatabase.DisplayRecord findTargetedDisplay(Player player, Block clickedBlock) {
        World world = player.getWorld();
        if (clickedBlock != null && clickedBlock.getWorld().equals(world)) {
            String byBlock =
                    protectionIndex.displayIdAtCell(
                            new FishDisplayLogic.BlockPos(
                                    world.getName(), clickedBlock.getX(), clickedBlock.getY(), clickedBlock.getZ()));
            if (byBlock != null) {
                FishingDatabase.DisplayRecord rec = recordsById.get(byBlock);
                if (rec != null) {
                    return rec;
                }
            }
        }
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        double bestDist = Double.POSITIVE_INFINITY;
        FishingDatabase.DisplayRecord best = null;
        for (FishingDatabase.DisplayRecord rec : recordsById.values()) {
            if (!rec.world().equals(world.getName())) {
                continue;
            }
            double minX = rec.x() - 0.35;
            double minY = rec.y() - 0.05;
            double minZ = rec.z() - 0.35;
            double maxX = rec.x() + 1.35;
            double maxY = rec.y() + 1.25;
            double maxZ = rec.z() + 1.35;
            double hit =
                    FishDisplayLogic.rayIntersectsAabb(
                            eye.getX(), eye.getY(), eye.getZ(),
                            dir.getX(), dir.getY(), dir.getZ(),
                            minX, minY, minZ, maxX, maxY, maxZ, 5.0);
            if (hit < bestDist) {
                bestDist = hit;
                best = rec;
            }
        }
        return best;
    }

    private boolean debounceInteract(UUID playerId) {
        long now = System.currentTimeMillis();
        Long prev = interactDebounceMs.get(playerId);
        if (prev != null && now - prev < 150L) {
            return true;
        }
        interactDebounceMs.put(playerId, now);
        return false;
    }

    private void notifyChanged() {
        if (changeHook != null) {
            changeHook.run();
        }
    }

    private static String buildAquariumHeader(FishingDatabase.DisplayRecord rec, int maxFishPerAquarium) {
        int count = rec.fishList().size();
        StringBuilder sb = new StringBuilder();
        sb.append("§b§lガラス水槽 §7[").append(count).append('/').append(Math.max(1, maxFishPerAquarium)).append("匹]");
        if (!rec.fishList().isEmpty()) {
            StoredFish biggest = rec.fishList().get(0);
            for (StoredFish f : rec.fishList()) {
                if (f.sizeCm() > biggest.sizeCm()) {
                    biggest = f;
                }
            }
            String name = FishCatalog.find(biggest.fishId()).map(FishSpecies::jaName).orElse(biggest.fishId());
            sb.append("\n")
                    .append(biggest.rarity().colorCode())
                    .append(name)
                    .append(String.format(Locale.US, " §f(%.1f cm)", biggest.sizeCm()));
        }
        return sb.toString();
    }

    private static String buildGyotakuPlaque(FishingDatabase.DisplayRecord rec, StoredFish fish) {
        if (fish == null) {
            return "§6§l魚拓フレーム §7[空]\n§7魚を持って右クリックで展示";
        }
        String name = FishCatalog.find(fish.fishId()).map(FishSpecies::jaName).orElse(fish.fishId());
        String catcher = fish.catcherName().isBlank() ? rec.ownerName() : fish.catcherName();
        return fish.rarity().colorCode()
                + "§l" + name
                + String.format(Locale.US, "\n§f%.1f cm / %.2f kg", fish.sizeCm(), fish.weightKg())
                + "\n§7釣獲: " + catcher;
    }

    private static boolean anyPlayerWithin(List<Player> players, double x, double y, double z, double maxDistSq) {
        for (Player p : players) {
            Location loc = p.getLocation();
            double dx = loc.getX() - x;
            double dy = loc.getY() - y;
            double dz = loc.getZ() - z;
            if (dx * dx + dy * dy + dz * dz <= maxDistSq) {
                return true;
            }
        }
        return false;
    }
}
