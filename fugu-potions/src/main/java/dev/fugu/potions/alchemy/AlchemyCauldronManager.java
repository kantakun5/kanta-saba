package dev.fugu.potions.alchemy;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.potions.BossPotionSpecs;
import dev.fugu.potions.PotionKind;
import dev.fugu.potions.PotionTexts;
import dev.fugu.potions.alchemy.AlchemyCauldronStore.FurnaceRecord;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Vec3;
import dev.fugu.potions.actionbar.PotionsActionBarCompat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.FireworkEffectMeta;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Manages dedicated 2x2 3D Forbidden Alchemy Furnaces: placement, BARRIER footprint protection,
 * dynamic liquid color &amp; 3D ladle visuals, drop-in / right-click ingredients, floating 3D ItemDisplays,
 * timing stir minigame, multi-bottle (1..3) completion, concentration bonus, and zero-loss refunds.
 */
public final class AlchemyCauldronManager {
    public static final int DEFAULT_MAX_FURNACES_PER_PLAYER = 8;
    public static final int MAX_FURNACES_CAP = 64;
    private static final String ADMIN_PERM = "fugu.potions.admin";
    private static final long DROP_TRACK_TTL_MS = 8_000L;
    private static final long DROP_ABSORB_COOLDOWN_MS = 1_500L;
    private static final long REMOVE_CONFIRM_WINDOW_MS = 5_000L;
    private static final double DROP_ABSORB_RADIUS = 1.45d;
    private static final double UI_NEARBY_RADIUS = 7.0d;
    private static final double STIR_MAX_DIST_SQ = 64.0d; // 8m

    public static final double DISPLAY_ITEM_HEIGHT_OFFSET = AlchemyFurnaceGeometry.FLOATING_ITEM_LOCAL_Y;
    public static final float DISPLAY_ITEM_SCALE = 0.36f;
    public static final double DISPLAY_ITEM_ORBIT_RADIUS = 0.24d;
    public static final float DISPLAY_ITEM_TILT_RAD = (float) Math.toRadians(-15.0d);
    public static final double HOLOGRAM_HEIGHT_OFFSET = AlchemyFurnaceGeometry.HOLOGRAM_LOCAL_Y;
    public static final float HOLOGRAM_SCALE = AlchemyFurnaceVisuals.HOLOGRAM_SCALE;

    public record BlockPosKey(String world, int x, int y, int z) {}

    private record TrackedDrop(UUID throwerUuid, long createdAtMs) {}

    private record PendingRemoval(String furnaceId, long expiresAtMs) {}

    public record NearbyCauldronInfo(
            boolean hasNearby,
            String summary,
            List<String> ingredients,
            boolean stirring,
            String previewName,
            int previewRgb) {
        public static NearbyCauldronInfo none() {
            return new NearbyCauldronInfo(
                    false,
                    "周囲7m以内に禁断の錬金炉がありません",
                    List.of(),
                    false,
                    "",
                    AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB);
        }
    }

    public record UiActionResult(boolean success, String notice) {}

    /** Placement probe seam (B222-D021). The default delegates to {@link AlchemyRegionGuard}. */
    @FunctionalInterface
    interface FurnacePlacementProbe {
        boolean canPlaceFootprint(
                Player player, List<Block> footprintBlocks, Block supportBlock, ItemStack itemInHand, EquipmentSlot hand);
    }

    private final AlchemyHost host;
    private final JavaPlugin plugin;
    private final AlchemyProgressStore progressStore;
    private final AlchemyCauldronStore cauldronStore;

    private final Map<String, AlchemyFurnaceVisuals> visualsById = new HashMap<>();
    private final Map<String, AlchemyPotState> pots = new HashMap<>();
    private final Map<UUID, TrackedDrop> trackedDrops = new HashMap<>();
    private final Map<UUID, Long> itemCooldowns = new HashMap<>();
    private final Map<UUID, Long> stirClickCooldowns = new HashMap<>();
    private final Map<UUID, PendingRemoval> pendingRemovals = new HashMap<>();
    private FurnacePlacementProbe furnacePlacementProbe = AlchemyRegionGuard::canPlaceAll;
    private Function<UUID, Integer> alchemistLevelResolver = AlchemyCauldronManager::resolveAlchemistLevel;
    private Consumer<Player> openCompanionUiCallback;
    private BukkitTask tickTask;
    private long serverTickCounter;
    private boolean shuttingDown;

    public AlchemyCauldronManager(
            AlchemyHost host,
            AlchemyProgressStore progressStore,
            AlchemyCauldronStore cauldronStore) {
        this.host = Objects.requireNonNull(host, "host");
        this.plugin = host.plugin();
        this.progressStore = Objects.requireNonNull(progressStore, "progressStore");
        this.cauldronStore = Objects.requireNonNull(cauldronStore, "cauldronStore");
    }

    public void setOpenCompanionUiCallback(Consumer<Player> callback) {
        this.openCompanionUiCallback = callback;
    }

    /** Test seam: replaces the footprint protection probe; {@code null} restores the region guard. */
    void setFurnacePlacementProbeForTest(FurnacePlacementProbe probe) {
        this.furnacePlacementProbe = probe == null ? AlchemyRegionGuard::canPlaceAll : probe;
    }

    /** Test seam: replaces ALCHEMIST level resolution; {@code null} restores the ServicesManager lookup. */
    void setAlchemistLevelResolverForTest(Function<UUID, Integer> resolver) {
        this.alchemistLevelResolver = resolver == null ? AlchemyCauldronManager::resolveAlchemistLevel : resolver;
    }

    /** Loads the life-skill SPI dynamically; {@code null} when unregistered or Bukkit is absent (fail-closed). */
    static LifeSkillService loadLifeSkillService() {
        try {
            return Bukkit.getServicesManager().load(LifeSkillService.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** ALCHEMIST level via the life-skill SPI; unregistered/null/error all resolve to Lv1 (fail-closed). */
    static int resolveAlchemistLevel(UUID playerUuid) {
        if (playerUuid == null) {
            return 1;
        }
        LifeSkillService service = loadLifeSkillService();
        if (service == null) {
            return 1;
        }
        try {
            return Math.max(1, service.getJobLevel(playerUuid, LifeSkillService.LifeJobKey.ALCHEMIST));
        } catch (Throwable ignored) {
            return 1;
        }
    }

    int alchemistLevel(UUID playerUuid) {
        if (playerUuid == null) {
            return 1;
        }
        try {
            Integer level = alchemistLevelResolver.apply(playerUuid);
            return level == null ? 1 : Math.max(1, level);
        } catch (RuntimeException ignored) {
            return 1;
        }
    }

    boolean canInsertRefinedResidue(UUID playerUuid, String refinedId) {
        return BossPotionUnlock.isUnlockedForRefinedId(refinedId, alchemistLevel(playerUuid));
    }

    /**
     * Unlock-lock message when a matched boss potion exceeds the player's ALCHEMIST level,
     * or {@code null} when the match is not a locked boss potion.
     */
    static String bossUnlockLockMessage(AlchemyRecipeCatalog.PotMatch match, int alchemistLevel) {
        if (match == null || match.outcome() != AlchemyRecipeCatalog.MatchOutcome.FUGU) {
            return null;
        }
        PotionKind kind = match.fuguKind();
        if (kind == null || !kind.isBossPrep()) {
            return null;
        }
        int required = BossPotionUnlock.requiredLevelForKind(kind);
        return alchemistLevel >= required ? null : BossPotionUnlock.unlockMessage(required);
    }

    /**
     * Records confirmed boss-brew XP (55 XP/bottle, JOB_XP only, 0 coins) off the main thread.
     * Failures are logged only and never block brewing. A {@code null} plugin runs the record
     * inline (headless tests only; production always passes the plugin instance).
     */
    static void recordBossBrewXp(JavaPlugin plugin, UUID playerUuid, String worldId, PotionKind kind, int producedCount) {
        if (!BossPotionUnlock.shouldRecordBrewXp(
                AlchemyRecipeCatalog.isBossPotionsEnabled(), kind, producedCount)) {
            return;
        }
        tryDispatchBossBrewXp(plugin, loadLifeSkillService(), playerUuid, worldId, producedCount);
    }

    static boolean tryDispatchBossBrewXp(
            JavaPlugin plugin, LifeSkillService service, UUID playerUuid, String worldId, int producedCount) {
        if (service == null
                || playerUuid == null
                || worldId == null
                || worldId.isBlank()
                || producedCount < 1
                || producedCount > 3) {
            return false;
        }
        Runnable task = () -> {
            try {
                BossProcessingRewards.record(
                        service,
                        BossProcessingRewards.ACTION_BOSS_BREW,
                        playerUuid,
                        worldId,
                        producedCount,
                        Instant.now());
            } catch (Throwable failure) {
                if (plugin != null) {
                    try {
                        plugin.getLogger().warning("ボス霊薬の生活職XP記録に失敗しました: " + failure.getMessage());
                    } catch (Throwable ignored) {
                        // ログ出力の失敗で進行を止めない。
                    }
                }
            }
        };
        if (plugin == null) {
            task.run();
            return true;
        }
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
            return true;
        } catch (Throwable failure) {
            try {
                plugin.getLogger().warning("ボス霊薬の生活職XP記録の予約に失敗しました: " + failure.getMessage());
            } catch (Throwable ignored) {
                // ログ出力の失敗で進行を止めない。
            }
            return false;
        }
    }

    public int maxFurnacesPerPlayer() {
        return clampMaxFurnaces(host.maxFurnacesPerPlayer());
    }

    public static int clampMaxFurnaces(int configured) {
        if (configured < 1 || configured > MAX_FURNACES_CAP) {
            return DEFAULT_MAX_FURNACES_PER_PLAYER;
        }
        return configured;
    }

    public static boolean canPlaceMoreFurnaces(int currentCount, int maxLimit) {
        return currentCount < clampMaxFurnaces(maxLimit);
    }

    public static UUID resolveRefundRecipientUuid(UUID potOwnerUuid, UUID actorUuid) {
        return potOwnerUuid != null ? potOwnerUuid : actorUuid;
    }

    public static boolean isClearPlacementCell(boolean liquid, boolean empty, boolean replaceable) {
        return !liquid && (empty || replaceable);
    }

    /**
     * Headless-safe air check (B-308): Paper 26.2 {@code Material.isAir()} triggers
     * {@code Registry} class initialization, which fails when no server is present, so
     * the registry-backed call is only used while a server is running.
     */
    static boolean isAirMaterial(Material type) {
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) {
            return true;
        }
        return Bukkit.getServer() != null && type.isAir();
    }

    /** Headless-safe item check; see {@link #isAirMaterial(Material)}. */
    static boolean isItemMaterial(Material type) {
        if (isAirMaterial(type)) {
            return false;
        }
        return Bukkit.getServer() == null || type.isItem();
    }

    /**
     * Refined-residue lookup that never calls {@code BossPotionSpecs.refinedIdOf} for
     * meta-less stacks (that method calls registry-backed {@code Material.isAir()} first).
     */
    private static String refinedIdOfSafe(ItemStack item) {
        if (item == null || !item.hasItemMeta() || isAirMaterial(item.getType())) {
            return null;
        }
        return BossPotionSpecs.refinedIdOf(item);
    }

    public static BoundingBox footprintBoundingBox(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (BlockPos bp : AlchemyFurnaceGeometry.footprint(origin, facing)) {
            minX = Math.min(minX, bp.x());
            minZ = Math.min(minZ, bp.z());
            maxX = Math.max(maxX, bp.x());
            maxZ = Math.max(maxZ, bp.z());
        }
        return new BoundingBox(minX, origin.y(), minZ, maxX + 1.0d, origin.y() + 1.0d, maxZ + 1.0d);
    }

    public void start() {
        shuttingDown = false;
        // B-308: 未読込ストアを根拠にワールド内表示を誤削除しない（劣化時は表示同期を抑止）。
        if (cauldronStore.isLoadedSuccessfully()) {
            cleanupOrphanDisplaysInLoadedWorlds();
            for (World world : plugin.getServer().getWorlds()) {
                reconcileLoadedWorld(world);
            }
        }
        if (tickTask == null) {
            tickTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 2L, 2L);
        }
    }

    public void shutdown() {
        shuttingDown = true;
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        for (String furnaceId : new ArrayList<>(pots.keySet())) {
            AlchemyPotState state = pots.remove(furnaceId);
            FurnaceRecord rec = cauldronStore.findById(furnaceId);
            if (state != null) {
                refundAndClearPot(rec, state, null, true, true);
            }
        }
        pots.clear();
        for (AlchemyFurnaceVisuals visuals : new ArrayList<>(visualsById.values())) {
            visuals.despawn();
        }
        visualsById.clear();
        trackedDrops.clear();
        itemCooldowns.clear();
        stirClickCooldowns.clear();
        pendingRemovals.clear();
        // B-308: 未読込ストアを根拠にワールド内表示を誤削除しない（start() と同ゲート）。
        if (cauldronStore.isLoadedSuccessfully()) {
            cleanupOrphanDisplaysInLoadedWorlds();
        }
    }

    public static boolean isRaidWorld(World world) {
        return world != null && world.getName().toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    public static boolean isCampfire(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        return type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE;
    }

    /**
     * Rejects enchanted gear, custom-named/lored/PDC items, containers, tools/armor (except plain undamaged
     * turtle_helmet), and damaged items so valuable equipment can never be consumed or dropped into a furnace.
     */
    public static boolean isPlainAlchemyIngredient(ItemStack stack) {
        if (stack == null || isAirMaterial(stack.getType()) || stack.getAmount() <= 0) {
            return false;
        }
        String norm = AlchemyRecipeCatalog.normalizeMaterial(stack.getType().name());
        if (norm == null || AlchemyRecipeCatalog.isDisallowedMaterialKey(norm)) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return true;
        }
        boolean hasCustomModel = meta.hasCustomModelData() || meta.hasCustomModelDataComponent();
        boolean damaged = meta instanceof Damageable dmg && dmg.hasDamage();
        boolean blockState = meta instanceof BlockStateMeta;
        boolean special = meta instanceof BundleMeta
                || meta instanceof EnchantmentStorageMeta
                || meta instanceof BookMeta
                || meta instanceof PotionMeta
                || meta instanceof SkullMeta
                || (meta instanceof ArmorMeta am && am.hasTrim())
                || meta instanceof FireworkMeta
                || meta instanceof FireworkEffectMeta;
        AlchemyRecipeCatalog.PlainItemCheck check = new AlchemyRecipeCatalog.PlainItemCheck(
                norm,
                meta.hasEnchants(),
                meta.hasCustomName(),
                meta.hasItemName(),
                meta.hasLocalizedName(),
                meta.hasLore(),
                !meta.getPersistentDataContainer().isEmpty(),
                hasCustomModel,
                meta.hasAttributeModifiers(),
                meta.isUnbreakable(),
                meta.hasItemModel(),
                meta.hasEnchantmentGlintOverride(),
                damaged,
                blockState,
                special);
        return check.isPlainIngredient();
    }

    public boolean isPlainVanillaPotionBottle(ItemStack stack) {
        if (!isVanillaPotionBottle(stack) || host.kindOf(stack) != null) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        if (!(stack.getItemMeta() instanceof PotionMeta meta)) {
            return false;
        }
        return !meta.hasCustomName()
                && !meta.hasItemName()
                && !meta.hasLocalizedName()
                && !meta.hasLore()
                && meta.getPersistentDataContainer().isEmpty()
                && !meta.hasCustomEffects()
                && !meta.hasCustomModelData()
                && !meta.hasCustomModelDataComponent()
                && !meta.hasItemModel()
                && !meta.hasAttributeModifiers();
    }

    public boolean isProtectedBlock(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        return cauldronStore.findByProtectedBlock(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ()) != null;
    }

    public boolean isFootprintBlock(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        return cauldronStore.findByFootprint(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ()) != null;
    }

    /** Pure read for the QoL bridge: 2x2x3 protected space, footprint, or support floor cell. */
    public boolean isAlchemyBlockOrSupport(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return false;
        }
        World world = plugin.getServer().getWorld(worldId);
        if (world == null) {
            return false;
        }
        String worldName = world.getName();
        return cauldronStore.findByProtectedBlock(worldName, x, y, z) != null
                || cauldronStore.findByFootprint(worldName, x, y, z) != null;
    }

    /** Pure read for the QoL bridge: alchemy furnace display/interaction entities. */
    public boolean isProtectedEntity(Entity entity) {
        return AlchemyFurnaceVisuals.isFurnaceEntity(entity);
    }

    /** Pure read for the QoL bridge: the player is currently stirring a brew. */
    public boolean isPlayerBrewing(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (AlchemyPotState pot : pots.values()) {
            if (pot.isStirring() && playerId.equals(pot.ownerUuid())) {
                return true;
            }
        }
        return false;
    }

    /** Delegates to the cauldron store result (no unconditional success in {@code start()}). */
    public boolean isLoadedSuccessfully() {
        return cauldronStore.isLoadedSuccessfully();
    }

    /** B-308: 進捗正本（{@code progressStore}）の読込状態。設置正本とは独立に縮退する。 */
    public boolean isProgressLoadedSuccessfully() {
        return progressStore.isLoadedSuccessfully();
    }

    public long loadGeneration() {
        return cauldronStore.loadGeneration();
    }

    public boolean tryPlaceFurnace(
            Player player, Block clickedBlock, BlockFace clickedFace, EquipmentSlot hand) {
        if (player == null || clickedBlock == null || clickedFace == null) {
            return false;
        }
        ItemStack held = hand == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
        if (!host.isAlchemyCauldronItem(held)) {
            return false;
        }
        World world = clickedBlock.getWorld();
        if (isRaidWorld(world)) {
            player.sendMessage(host.chatComponent("レイド内では禁断の錬金炉を設置できません"));
            return true;
        }
        if (AlchemyRegionGuard.isForbiddenWorld(world == null ? null : world.getName())) {
            player.sendMessage(host.chatComponent("ハントコロシアムでは禁断の錬金炉を設置できません"));
            return true;
        }
        if (clickedFace != BlockFace.UP) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "禁断の錬金炉は平らな床の上面を右クリックして設置してください", NamedTextColor.YELLOW));
            return true;
        }
        if (!cauldronStore.ensureHealthy()) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "錬金炉データの読み込み異常により保護中のため設置できません", NamedTextColor.RED));
            return true;
        }
        int maxLimit = maxFurnacesPerPlayer();
        int owned = cauldronStore.countByOwner(player.getUniqueId());
        if (!canPlaceMoreFurnaces(owned, maxLimit)) {
            player.sendMessage(host.chatComponent(
                    "禁断の錬金炉の設置上限（" + maxLimit + "基）に達しています"));
            return true;
        }

        Vector dir = player.getLocation().getDirection();
        Facing facing = Facing.fromLookDirection(dir.getX(), dir.getZ());
        BlockPos clickedPos = new BlockPos(clickedBlock.getX(), clickedBlock.getY(), clickedBlock.getZ());

        BlockPos validOrigin = null;
        String lastError = null;
        for (BlockPos candidate : AlchemyFurnaceGeometry.candidateOrigins(clickedPos, facing)) {
            String err = validateFurnaceSpace(world, candidate, facing);
            if (err == null) {
                validOrigin = candidate;
                break;
            }
            lastError = err;
        }
        if (validOrigin == null) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    lastError == null ? "2×2×2 の設置空間が確保できません" : lastError, NamedTextColor.RED));
            return true;
        }

        List<BlockPos> footprint = AlchemyFurnaceGeometry.footprint(validOrigin, facing);
        List<Block> footprintBlocks = new ArrayList<>(footprint.size());
        for (BlockPos bp : footprint) {
            footprintBlocks.add(world.getBlockAt(bp.x(), bp.y(), bp.z()));
        }
        if (!furnacePlacementProbe.canPlaceFootprint(player, footprintBlocks, clickedBlock, held, hand)) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "この場所には禁断の錬金炉を設置できません", NamedTextColor.RED));
            return true;
        }
        // B-308: 先に永続化を確定させる。保存失敗・劣化時はワールドブロックも手持ちアイテムも変更しない。
        FurnaceRecord rec = cauldronStore.put(
                world.getName(), validOrigin.x(), validOrigin.y(), validOrigin.z(), facing, player.getUniqueId());
        if (rec == null) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "錬金炉データの保存に失敗したため設置できません", NamedTextColor.RED));
            return true;
        }
        for (Block block : footprintBlocks) {
            block.setType(Material.BARRIER, false);
        }
        AlchemyFurnaceVisuals visuals = new AlchemyFurnaceVisuals(rec);
        visualsById.put(rec.id(), visuals);
        visuals.spawnAll(world, AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB, null);

        if (player.getGameMode() != GameMode.CREATIVE) {
            consumeOneFromHand(player, hand);
        }

        Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(validOrigin, facing);
        Location fx = new Location(world, mouth.x(), mouth.y(), mouth.z());
        world.spawnParticle(Particle.WITCH, fx, 18, 0.35, 0.25, 0.35, 0.02);
        world.spawnParticle(Particle.DRAGON_BREATH, fx, 12, 0.3, 0.2, 0.3, 0.01, 1.0f);
        world.playSound(fx, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 1.25f);
        world.playSound(fx, Sound.BLOCK_ANVIL_PLACE, 0.45f, 0.85f);
        PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                "2×2「禁断の錬金炉」を設置しました！（" + (owned + 1) + "/" + maxLimit + "基）",
                NamedTextColor.LIGHT_PURPLE));
        return true;
    }

    /**
     * Probes every footprint block first (B222-D021); only when all are allowed are the BARRIER
     * blocks written. Package-private so the all-or-nothing gate is testable headlessly (the full
     * {@link #tryPlaceFurnace} path needs a live Bukkit server for space validation).
     */
    boolean placeFurnaceFootprintBarriers(
            Player player, List<Block> footprintBlocks, Block supportBlock, ItemStack itemInHand, EquipmentSlot hand) {
        if (!furnacePlacementProbe.canPlaceFootprint(player, footprintBlocks, supportBlock, itemInHand, hand)) {
            return false;
        }
        for (Block block : footprintBlocks) {
            block.setType(Material.BARRIER, false);
        }
        return true;
    }

    public boolean handleEntityRightClick(
            Player player, Entity target, ItemStack held, EquipmentSlot hand) {
        if (player == null || target == null) {
            return false;
        }
        if (!cauldronStore.isLoadedSuccessfully() && AlchemyFurnaceVisuals.isFurnaceEntity(target)) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "錬金炉データの読み込み異常により保護中のため操作できません", NamedTextColor.RED));
            return true;
        }
        String furnaceId = AlchemyFurnaceVisuals.furnaceIdOf(target);
        FurnaceRecord rec = furnaceId == null ? null : cauldronStore.findById(furnaceId);
        if (rec == null) {
            if (AlchemyFurnaceVisuals.isFurnaceEntity(target)) {
                target.remove();
            }
            return false;
        }
        if (hand != EquipmentSlot.HAND) {
            return true;
        }
        return handleFurnaceRightClick(player, rec, held, hand);
    }

    public boolean handleBlockRightClick(
            Player player, Block block, ItemStack held, EquipmentSlot hand) {
        if (player == null || block == null || block.getWorld() == null) {
            return false;
        }
        FurnaceRecord rec = cauldronStore.findByFootprint(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        if (rec == null) {
            return false;
        }
        if (hand != EquipmentSlot.HAND) {
            return true;
        }
        return handleFurnaceRightClick(player, rec, held, hand);
    }

    private boolean handleFurnaceRightClick(
            Player player, FurnaceRecord rec, ItemStack held, EquipmentSlot hand) {
        World world = plugin.getServer().getWorld(rec.origin().world());
        if (world == null) {
            return true;
        }
        if (isRaidWorld(world)) {
            player.sendMessage(host.chatComponent("レイド内では禁断の錬金炉を使用できません"));
            return true;
        }
        AlchemyPotState existingPot = pots.get(rec.id());
        if (existingPot != null && existingPot.isStirring()) {
            if (player.getUniqueId().equals(existingPot.ownerUuid()) && !existingPot.isAutoStir()) {
                registerStirClick(player, rec, existingPot);
            } else {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text("現在かき混ぜ中です…", NamedTextColor.LIGHT_PURPLE));
            }
            return true;
        }

        boolean emptyHand = held == null || isAirMaterial(held.getType());
        if (player.isSneaking() && emptyHand) {
            if (openCompanionUiCallback != null) {
                openCompanionUiCallback.accept(player);
            } else {
                NearbyCauldronInfo info = describeNearby(player);
                player.sendMessage(host.chatComponent(info.summary()));
            }
            return true;
        }

        if (held != null && held.getType() == Material.WATER_BUCKET) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("禁断の錬金炉は魔導の霊液を満たしており水補充不要です", NamedTextColor.LIGHT_PURPLE));
            return true;
        }

        boolean isStirTool = emptyHand
                || held.getType() == Material.STICK
                || held.getType() == Material.BLAZE_ROD;
        if (isStirTool) {
            if (existingPot == null || existingPot.isEmpty()) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                        "素材を投げ込む（Q）か手持ちで右クリック投入 → 空き手/棒で攪拌！",
                        NamedTextColor.LIGHT_PURPLE));
                return true;
            }
            if (!isOwnerOrFree(existingPot, player)) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text("他のプレイヤーが使用中の錬金炉です", NamedTextColor.RED));
                return true;
            }
            UiActionResult stirRes = startStirring(player, world, rec, existingPot);
            if (!stirRes.success()) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text(stirRes.notice(), NamedTextColor.YELLOW));
            }
            return true;
        }

        if (held.getType() == Material.GLASS_BOTTLE) {
            if (existingPot != null && !existingPot.isEmpty()) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                        "空の手か棒で右クリックしてかき混ぜよう（瓶は所持品から自動使用）", NamedTextColor.YELLOW));
            } else {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text("素材を投げ込む（Q）か手持ちで右クリック投入しよう", NamedTextColor.YELLOW));
            }
            return true;
        }

        return tryInsertHeldItem(player, world, rec, held, hand);
    }

    public boolean handleEntityLeftClick(Player player, Entity target) {
        if (player == null || target == null) {
            return false;
        }
        if (!cauldronStore.isLoadedSuccessfully() && AlchemyFurnaceVisuals.isFurnaceEntity(target)) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "錬金炉データの読み込み異常により保護中のため操作できません", NamedTextColor.RED));
            return true;
        }
        String furnaceId = AlchemyFurnaceVisuals.furnaceIdOf(target);
        FurnaceRecord rec = furnaceId == null ? null : cauldronStore.findById(furnaceId);
        if (rec == null) {
            if (AlchemyFurnaceVisuals.isFurnaceEntity(target)) {
                target.remove();
            }
            return false;
        }
        if (!player.isSneaking() && handleStirAirOrBlockClick(player)) {
            return true;
        }
        if (player.isSneaking()) {
            return handleShiftLeftClick(player, rec);
        }
        return true;
    }

    public boolean handleBlockLeftClick(Player player, Block block) {
        if (player == null || block == null || block.getWorld() == null) {
            return false;
        }
        if (!player.isSneaking() && handleStirAirOrBlockClick(player)) {
            return true;
        }
        FurnaceRecord rec = cauldronStore.findByFootprint(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        if (rec == null) {
            return false;
        }
        if (player.isSneaking()) {
            return handleShiftLeftClick(player, rec);
        }
        return true;
    }

    public boolean handleStirAirOrBlockClick(Player player) {
        if (player == null || player.isDead() || player.getWorld() == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        for (Map.Entry<String, AlchemyPotState> entry : new ArrayList<>(pots.entrySet())) {
            String furnaceId = entry.getKey();
            AlchemyPotState state = entry.getValue();
            if (!state.isStirring() || !uuid.equals(state.ownerUuid()) || state.isAutoStir()) {
                continue;
            }
            FurnaceRecord rec = cauldronStore.findById(furnaceId);
            if (rec != null && isWithinStirRange(player, rec)) {
                registerStirClick(player, rec, state);
                return true;
            }
        }
        return false;
    }

    private boolean handleShiftLeftClick(Player player, FurnaceRecord rec) {
        if (player == null || rec == null || !player.isSneaking()) {
            return false;
        }
        AlchemyPotState pot = pots.get(rec.id());
        if (pot != null && pot.isStirring()) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("かき混ぜ中は回収・撤去できません", NamedTextColor.YELLOW));
            return true;
        }

        boolean isAdmin = player.hasPermission(ADMIN_PERM);
        boolean isFurnaceOwner = rec.ownerUuid() != null && rec.ownerUuid().equals(player.getUniqueId());
        if (pot != null && !pot.isEmpty()) {
            if (!isOwnerOrFree(pot, player) && !isAdmin && !isFurnaceOwner) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text("他のプレイヤーが使用中の錬金炉です", NamedTextColor.RED));
                return true;
            }
            pots.remove(rec.id());
            pendingRemovals.remove(player.getUniqueId());
            boolean isOwnPot = pot.ownerUuid() == null || pot.ownerUuid().equals(player.getUniqueId());
            UUID recipientUuid = resolveRefundRecipientUuid(pot.ownerUuid(), player.getUniqueId());
            Player recipient = recipientUuid == null ? null : plugin.getServer().getPlayer(recipientUuid);
            refundAndClearPot(rec, pot, recipient, !isOwnPot, false);
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    isOwnPot ? "錬金炉の素材をすべて取り出しました" : "投入者の元へ素材を返却しました",
                    NamedTextColor.YELLOW));
            return true;
        }

        // B-304: 広場公共設備の錬金炉は撤去できない（素材の出し入れはこれまでどおり可能）。
        if (AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.equals(rec.ownerUuid())) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("冒険者広場の公共設備は撤去できません", NamedTextColor.RED));
            return true;
        }
        if (!isFurnaceOwner && !isAdmin && rec.ownerUuid() != null) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("この錬金炉は設置者または管理者のみ撤去できます", NamedTextColor.RED));
            return true;
        }
        if (!cauldronStore.ensureHealthy()) {
            pendingRemovals.remove(player.getUniqueId());
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "錬金炉データの読み込み異常により保護中のため撤去できません", NamedTextColor.RED));
            return true;
        }
        long nowMs = System.currentTimeMillis();
        PendingRemoval pending = pendingRemovals.get(player.getUniqueId());
        if (pending == null || !pending.furnaceId().equals(rec.id()) || nowMs > pending.expiresAtMs()) {
            pendingRemovals.put(player.getUniqueId(), new PendingRemoval(rec.id(), nowMs + REMOVE_CONFIRM_WINDOW_MS));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.0f);
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "もう一度 Shift+左クリック（5秒以内）で「禁断の錬金炉」を撤去します", NamedTextColor.GOLD));
            return true;
        }

        pendingRemovals.remove(player.getUniqueId());
        removeFurnace(rec, player, player.getGameMode() != GameMode.CREATIVE);
        return true;
    }

    private void removeFurnace(FurnaceRecord rec, Player actor, boolean returnItem) {
        FurnaceRecord removed = cauldronStore.removeById(rec.id());
        if (removed == null) {
            if (actor != null && actor.isOnline()) {
                PotionsActionBarCompat.show("FuguPotions", actor, Component.text(
                        "錬金炉データの保存に失敗したため撤去できません", NamedTextColor.RED));
            }
            return;
        }
        pots.remove(removed.id());
        AlchemyFurnaceVisuals visuals = visualsById.remove(removed.id());
        if (visuals != null) {
            visuals.despawn();
        }

        boolean giveBack = returnItem
                && actor != null
                && actor.isOnline()
                && actor.getGameMode() != GameMode.CREATIVE;
        World world = plugin.getServer().getWorld(removed.origin().world());
        if (world != null) {
            BlockPos origin = removed.origin().toBlockPos();
            AlchemyFurnaceVisuals.despawnWorldEntities(world, removed.id());
            for (BlockPos bp : AlchemyFurnaceGeometry.footprint(origin, removed.facing())) {
                Block b = world.getBlockAt(bp.x(), bp.y(), bp.z());
                if (b.getType() == Material.BARRIER) {
                    b.setType(Material.AIR, true);
                }
            }
            Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(origin, removed.facing());
            Location fx = new Location(world, mouth.x(), mouth.y(), mouth.z());
            world.playSound(fx, Sound.BLOCK_AMETHYST_BLOCK_BREAK, 0.9f, 1.1f);
            world.spawnParticle(Particle.WITCH, fx, 14, 0.3, 0.25, 0.3, 0.02);
            if (giveBack) {
                giveOrDrop(actor, host.createCauldronItem(1), fx);
            }
        } else if (giveBack) {
            giveOrDrop(actor, host.createCauldronItem(1), actor.getLocation());
        }
        if (actor != null && actor.isOnline()) {
            PotionsActionBarCompat.show("FuguPotions", actor, Component.text("禁断の錬金炉を撤去しました", NamedTextColor.GREEN));
        }
    }

    public void onDropItem(PlayerDropItemEvent event) {
        if (event == null || event.isCancelled()) {
            return;
        }
        if (!cauldronStore.isLoadedSuccessfully() || !progressStore.ensureHealthy()) {
            return;
        }
        Item item = event.getItemDrop();
        if (isRaidWorld(item.getWorld())) {
            return;
        }
        ItemStack stack = item.getItemStack();
        if (!isTrackableDrop(stack, item.getLocation())) {
            return;
        }
        trackedDrops.put(item.getUniqueId(), new TrackedDrop(event.getPlayer().getUniqueId(), System.currentTimeMillis()));
    }

    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        stirClickCooldowns.remove(uuid);
        pendingRemovals.remove(uuid);
        Iterator<Map.Entry<String, AlchemyPotState>> it = pots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, AlchemyPotState> entry = it.next(); 
            AlchemyPotState state = entry.getValue();
            if (uuid.equals(state.ownerUuid())) {
                it.remove();
                FurnaceRecord rec = cauldronStore.findById(entry.getKey());
                refundAndClearPot(rec, state, player, true, false);
            }
        }
    }

    public void onWorldLoad(WorldLoadEvent event) {
        if (shuttingDown || !plugin.isEnabled() || event == null) {
            return;
        }
        reconcileLoadedWorld(event.getWorld());
    }

    public void onChunkLoad(ChunkLoadEvent event) {
        if (shuttingDown || !plugin.isEnabled() || event == null) {
            return;
        }
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        int cx = chunk.getX();
        int cz = chunk.getZ();
        for (FurnaceRecord rec : cauldronStore.allInWorld(world.getName())) {
            if (touchesChunk(rec, cx, cz) && isFurnaceChunksLoaded(world, rec)) {
                ensureVisuals(world, rec);
            }
        }
    }

    public void onChunkUnload(Chunk chunk) {
        if (chunk == null || chunk.getWorld() == null) {
            return;
        }
        String worldName = chunk.getWorld().getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();
        for (FurnaceRecord rec : cauldronStore.allInWorld(worldName)) {
            if (!touchesChunk(rec, cx, cz)) {
                continue;
            }
            AlchemyPotState pot = pots.remove(rec.id());
            if (pot != null) {
                refundAndClearPot(rec, pot, null, true, false);
            }
            AlchemyFurnaceVisuals visuals = visualsById.remove(rec.id());
            if (visuals != null) {
                visuals.despawn();
            }
        }
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (event == null || !cauldronStore.isLoadedSuccessfully()) {
            return;
        }
        if (shuttingDown || !plugin.isEnabled()) {
            return;
        }
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        String worldName = world.getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();

        for (FurnaceRecord rec : cauldronStore.allInWorld(worldName)) {
            if (touchesChunk(rec, cx, cz) && isFurnaceChunksLoaded(world, rec)) {
                ensureVisuals(world, rec);
            }
        }

        for (Entity entity : event.getEntities()) {
            if (!AlchemyFurnaceVisuals.isFurnaceEntity(entity)) {
                continue;
            }
            String fid = AlchemyFurnaceVisuals.furnaceIdOf(entity);
            FurnaceRecord rec = fid == null ? null : cauldronStore.findById(fid);
            if (rec == null) {
                entity.remove();
                continue;
            }
            AlchemyFurnaceVisuals visuals = visualsById.get(fid);
            AlchemyPotState pot = pots.get(fid);
            UUID uuid = entity.getUniqueId();
            boolean tracked = (visuals != null && visuals.isTrackedEntityUuid(uuid))
                    || isTrackedDisplayForPot(pot, uuid);
            if (!tracked) {
                entity.remove();
            }
        }
    }

    public NearbyCauldronInfo describeNearby(Player player) {
        if (player == null || player.getWorld() == null) {
            return NearbyCauldronInfo.none();
        }
        FurnaceRecord rec = findNearestFurnace(player.getLocation(), UI_NEARBY_RADIUS);
        if (rec == null) {
            return NearbyCauldronInfo.none();
        }
        AlchemyPotState pot = pots.get(rec.id());
        if (pot == null || pot.isEmpty()) {
            return new NearbyCauldronInfo(
                    true,
                    "付近の禁断の錬金炉は空です（素材を投げ込むか右クリックで投入）",
                    List.of(),
                    false,
                    "待機中",
                    AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB);
        }
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        String previewName = match.previewNameJa();
        String summary = "素材 " + pot.ingredientCount() + "/" + AlchemyPotState.MAX_INGREDIENTS
                + (pot.baseBottleCount() > 0 ? "・ベース瓶 " + pot.baseBottleCount() + "本" : "")
                + "・" + (previewName.isEmpty() ? "待機中" : "予定: " + previewName);
        List<String> displayIngredients = pot.ingredients();
        if (displayIngredients.isEmpty() && pot.baseBottleCount() > 0) {
            displayIngredients = List.of(
                    AlchemyRecipeCatalog.vanillaPotionNameJa(pot.baseType(), pot.baseForm())
                            + " ×" + pot.baseBottleCount());
        }
        return new NearbyCauldronInfo(
                true,
                summary,
                displayIngredients,
                pot.isStirring(),
                previewName,
                computeLiquidRgb(pot));
    }

    public UiActionResult stirNearbyFromUi(Player player) {
        if (player == null || player.getWorld() == null || player.isDead()) {
            return new UiActionResult(false, "プレイヤーが無効です");
        }
        if (isRaidWorld(player.getWorld())) {
            return new UiActionResult(false, "レイド内では禁断の錬金炉を使用できません");
        }
        FurnaceRecord rec = findNearestActivePotFurnace(player.getLocation(), UI_NEARBY_RADIUS, player.getUniqueId());
        if (rec == null) {
            FurnaceRecord anyRec = findNearestActivePotFurnace(player.getLocation(), UI_NEARBY_RADIUS, null);
            if (anyRec != null) {
                return new UiActionResult(false, "他のプレイヤーが使用中の錬金炉です");
            }
            return new UiActionResult(false, "周囲7m以内に素材入りの錬金炉がありません");
        }
        AlchemyPotState pot = pots.get(rec.id());
        if (pot == null || pot.isEmpty()) {
            return new UiActionResult(false, "錬金炉に素材が入っていません");
        }
        if (!isOwnerOrFree(pot, player)) {
            return new UiActionResult(false, "他のプレイヤーが使用中の錬金炉です");
        }
        if (pot.isStirring()) {
            return new UiActionResult(false, "現在かき混ぜ中です");
        }
        return startStirring(player, player.getWorld(), rec, pot);
    }

    public UiActionResult refundNearbyFromUi(Player player) {
        if (player == null || player.getWorld() == null || player.isDead()) {
            return new UiActionResult(false, "プレイヤーが無効です");
        }
        FurnaceRecord rec = findNearestActivePotFurnace(player.getLocation(), UI_NEARBY_RADIUS, player.getUniqueId());
        if (rec == null) {
            FurnaceRecord anyRec = findNearestActivePotFurnace(player.getLocation(), UI_NEARBY_RADIUS, null);
            if (anyRec != null) {
                return new UiActionResult(false, "他のプレイヤーが使用中の錬金炉です");
            }
            return new UiActionResult(false, "周囲7m以内に素材入りの錬金炉がありません");
        }
        AlchemyPotState pot = pots.get(rec.id());
        if (pot == null || pot.isEmpty()) {
            return new UiActionResult(false, "錬金炉は空です");
        }
        if (pot.isStirring()) {
            return new UiActionResult(false, "かき混ぜ中は取り出せません");
        }
        if (!isOwnerOrFree(pot, player)) {
            return new UiActionResult(false, "他のプレイヤーが使用中の錬金炉です");
        }
        pots.remove(rec.id());
        refundAndClearPot(rec, pot, player, false, false);
        return new UiActionResult(true, "錬金炉の素材をすべて返却しました");
    }

    public void recordBrewDiscovery(Player player, PotionKind kind, boolean concentrated, boolean perfectStir) {
        if (player == null || kind == null) {
            return;
        }
        if (!progressStore.ensureHealthy()) {
            return;
        }
        AlchemyProgressStore.BrewProgressResult prog =
                progressStore.recordFuguBrew(player.getUniqueId(), kind, concentrated, perfectStir);
        if (!progressStore.isLoadedSuccessfully() || prog.xpGained() <= 0) {
            return;
        }
        notifyProgress(player, kind, concentrated, perfectStir, prog);
        if (!prog.justCompletedAll()) {
            tryRetryCompletionReward(player, true);
        }
    }

    public void tryRetryCompletionReward(Player player, boolean silentIfUnavailable) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!progressStore.isLoadedSuccessfully()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!progressStore.needsCompletionReward(playerId) || AlchemyEconomyBridge.isInFlight(playerId)) {
            return;
        }
        String playerName = player.getName();
        host.grantCompletionReward(
                playerId,
                playerName,
                replay -> progressStore.markCompletionRewardClaimed(playerId),
                replay -> {
                    if (replay) {
                        return;
                    }
                    Player online = plugin.getServer().getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        online.sendMessage(host.chatComponent(
                                "図鑑コンプリート初回報酬として "
                                        + AlchemyRank.COMPLETION_REWARD_COINS
                                        + " ふぐコインを受け取りました！"));
                    }
                },
                () -> {
                    if (silentIfUnavailable) {
                        return;
                    }
                    Player online = plugin.getServer().getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        online.sendMessage(host.chatComponent(
                                "現在経済システム停止中のためコンプリート報酬5,000コインは後ほど自動再支給されます"));
                    }
                });
    }

    private void tick() {
        serverTickCounter++;
        long nowMs = System.currentTimeMillis();
        scanTrackedDrops(nowMs);
        if (!itemCooldowns.isEmpty()) {
            itemCooldowns.entrySet().removeIf(e -> nowMs >= e.getValue());
        }
        if (!pendingRemovals.isEmpty()) {
            pendingRemovals.entrySet().removeIf(e -> nowMs > e.getValue().expiresAtMs());
        }

        for (FurnaceRecord rec : cauldronStore.all()) {
            World world = plugin.getServer().getWorld(rec.origin().world());
            if (world == null || !isFurnaceChunksLoaded(world, rec)) {
                continue;
            }
            AlchemyFurnaceVisuals visuals = ensureVisuals(world, rec);
            AlchemyPotState pot = pots.get(rec.id());
            if (pot != null && !pot.isStirring() && pot.isEmpty()) {
                removeIngredientDisplays(pot);
                pots.remove(rec.id());
                pot = null;
            }

            boolean active = pot != null && !pot.isEmpty();
            boolean stirring = pot != null && pot.isStirring();
            int targetRgb = active ? computeLiquidRgb(pot) : AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB;
            visuals.setLiquidRgb(targetRgb);
            visuals.tickAnimation(world, serverTickCounter, active, stirring);

            if ((serverTickCounter % 6L) == 0L) {
                spawnHearthFlameParticles(world, rec);
            }
            if (pot == null) {
                visuals.setHologram(world, null);
                if ((serverTickCounter % 12L) == 0L) {
                    Vec3 liquidPos = AlchemyFurnaceGeometry.liquidParticlePos(
                            rec.origin().toBlockPos(), rec.facing());
                    world.spawnParticle(
                            Particle.BUBBLE_POP,
                            new Location(world, liquidPos.x(), liquidPos.y(), liquidPos.z()),
                            1,
                            0.14,
                            0.02,
                            0.14,
                            0.01);
                }
                continue;
            }

            if (stirring || (serverTickCounter & 1L) == 0L) {
                animateIngredientDisplays(world, rec, pot);
            }
            if (!stirring) {
                if ((serverTickCounter % 6L) == 0L) {
                    spawnSimmerParticles(world, rec, pot, targetRgb);
                }
                continue;
            }
            tickStirring(world, rec, pot, nowMs);
        }
    }

    private void spawnHearthFlameParticles(World world, FurnaceRecord rec) {
        Vec3 flame = AlchemyFurnaceGeometry.flameParticlePos(rec.origin().toBlockPos(), rec.facing());
        Location fx = new Location(world, flame.x(), flame.y(), flame.z());
        world.spawnParticle(Particle.WITCH, fx, 2, 0.14, 0.08, 0.14, 0.005);
        world.spawnParticle(Particle.DRAGON_BREATH, fx, 1, 0.12, 0.06, 0.12, 0.004, 1.0f);
    }

    private void spawnSimmerParticles(World world, FurnaceRecord rec, AlchemyPotState pot, int rgb) {
        BlockPos origin = rec.origin().toBlockPos();
        Facing facing = rec.facing();
        Vec3 liquid = AlchemyFurnaceGeometry.liquidParticlePos(origin, facing);
        Location surface = new Location(world, liquid.x(), liquid.y(), liquid.z());
        Location mid = new Location(world, liquid.x(), liquid.y() + 0.08, liquid.z());
        Location upper = new Location(world, liquid.x(), liquid.y() + 0.22, liquid.z());
        world.spawnParticle(Particle.BUBBLE_POP, surface, 2, 0.12, 0.02, 0.12, 0.008);
        world.spawnParticle(Particle.WITCH, mid, 1, 0.12, 0.05, 0.12, 0.005);
        world.spawnParticle(Particle.ENCHANT, upper, 2, 0.15, 0.08, 0.15, 0.04);
        world.spawnParticle(
                Particle.DUST,
                surface,
                2,
                0.10,
                0.03,
                0.10,
                0.0,
                new Particle.DustOptions(Color.fromRGB(rgb & 0xFFFFFF), 0.75f));
    }

    private void tickStirring(World world, FurnaceRecord rec, AlchemyPotState pot, long nowMs) {
        long tick = pot.incrementStirTick();
        Vec3 liquid = AlchemyFurnaceGeometry.liquidParticlePos(rec.origin().toBlockPos(), rec.facing());
        Location fxLoc = new Location(world, liquid.x(), liquid.y(), liquid.z());
        if ((serverTickCounter % 3L) == 0L) {
            double angle = tick * 0.45;
            double rx = Math.cos(angle) * 0.18;
            double rz = Math.sin(angle) * 0.18;
            world.spawnParticle(Particle.WITCH, fxLoc.clone().add(rx, 0.04, rz), 1, 0.03, 0.03, 0.03, 0.005);
            world.spawnParticle(Particle.BUBBLE_POP, fxLoc, 2, 0.12, 0.03, 0.12, 0.008);
        }
        if (tick % 8 == 0) {
            world.playSound(fxLoc, Sound.BLOCK_BUBBLE_COLUMN_UPWARDS_AMBIENT, 0.5f, 1.25f);
        }

        Player owner = pot.ownerUuid() == null ? null : plugin.getServer().getPlayer(pot.ownerUuid());
        if (owner == null
                || !owner.isOnline()
                || owner.isDead()
                || !isWithinStirRange(owner, rec)) {
            pots.remove(rec.id());
            refundAndClearPot(rec, pot, owner, true, false);
            return;
        }

        if (pot.isAutoStir()) {
            pots.remove(rec.id());
            completePot(owner, world, rec, pot, false);
            return;
        }

        AlchemyStirMinigame minigame = pot.stirMinigame();
        if (minigame == null) {
            pots.remove(rec.id());
            completePot(owner, world, rec, pot, false);
            return;
        }
        minigame.tick(nowMs);
        if (minigame.isFinished()) {
            pots.remove(rec.id());
            completePot(owner, world, rec, pot, minigame.isPerfect());
            return;
        }
        PotionsActionBarCompat.show("FuguPotions", owner, minigame.renderActionBarComponent());
    }

    private void registerStirClick(Player player, FurnaceRecord rec, AlchemyPotState pot) {
        if (player.isDead() || !isWithinStirRange(player, rec)) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        Long last = stirClickCooldowns.get(player.getUniqueId());
        if (last != null && nowMs - last < 90L) {
            return;
        }
        stirClickCooldowns.put(player.getUniqueId(), nowMs);
        AlchemyStirMinigame minigame = pot.stirMinigame();
        if (minigame == null) {
            return;
        }
        AlchemyStirMinigame.HitResult res = minigame.registerHit(nowMs);
        Vec3 liquid = AlchemyFurnaceGeometry.liquidParticlePos(rec.origin().toBlockPos(), rec.facing());
        Location fxLoc = new Location(player.getWorld(), liquid.x(), liquid.y() + 0.05, liquid.z());
        switch (res.grade()) {
            case PERFECT -> {
                player.playSound(fxLoc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 1.65f);
                player.getWorld().spawnParticle(Particle.END_ROD, fxLoc, 8, 0.2, 0.1, 0.2, 0.03);
                PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                        "★ PERFECT! (" + res.hits() + "/" + AlchemyStirMinigame.REQUIRED_HITS + ")",
                        NamedTextColor.AQUA));
            }
            case GOOD -> {
                player.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
                PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                        "◎ GOOD! (" + res.hits() + "/" + AlchemyStirMinigame.REQUIRED_HITS + ")",
                        NamedTextColor.GREEN));
            }
            case MISS -> {
                player.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.55f, 0.75f);
                PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                        "× MISS (" + res.hits() + "/" + AlchemyStirMinigame.REQUIRED_HITS + ")",
                        NamedTextColor.RED));
            }
        }
        if (res.finished()) {
            pots.remove(rec.id());
            World world = plugin.getServer().getWorld(rec.origin().world());
            if (world != null) {
                completePot(player, world, rec, pot, res.perfectClear());
            } else {
                refundAndClearPot(rec, pot, player, true, false);
            }
        }
    }

    private UiActionResult startStirring(
            Player player, World world, FurnaceRecord rec, AlchemyPotState pot) {
        if (!cauldronStore.ensureHealthy() || !progressStore.ensureHealthy()) {
            return new UiActionResult(false, "錬金データの読み込み異常により保護中のため攪拌できません");
        }
        if (!isOwnerOrFree(pot, player)) {
            return new UiActionResult(false, "他のプレイヤーが使用中の錬金炉です");
        }
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER) {
            return new UiActionResult(false, match.previewNameJa());
        }
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.INCOMPLETE) {
            return new UiActionResult(false, match.previewNameJa());
        }
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.EMPTY) {
            return new UiActionResult(false, "素材を投入してください");
        }
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU && !host.isKindEnabled(match.fuguKind())) {
            return new UiActionResult(false, "このポーションは現在無効です");
        }
        String unlockLock = bossUnlockLockMessage(match, alchemistLevel(player.getUniqueId()));
        if (unlockLock != null) {
            // レベル未満: 攪拌を開始せず、投入済み素材はそのまま保持する（消費しない）。
            return new UiActionResult(false, unlockLock);
        }

        int outputCount;
        if (pot.baseBottleCount() > 0) {
            outputCount = pot.baseBottleCount();
        } else {
            int heldBottles = countPlainBottles(player);
            outputCount = heldBottles > 0 ? Math.min(AlchemyPotState.MAX_BASE_BOTTLES, heldBottles) : 1;
        }

        AlchemyProgressStore.ProgressSnapshot prog = progressStore.snapshot(player.getUniqueId());
        boolean autoStir = !prog.minigameEnabled();
        long nowMs = System.currentTimeMillis();
        pot.beginStir(player.getUniqueId(), nowMs, autoStir, outputCount);

        AlchemyFurnaceVisuals visuals = ensureVisuals(world, rec);
        visuals.setHologram(world, buildHologramComponent(pot));
        visuals.tickAnimation(world, serverTickCounter, true, true);

        Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(rec.origin().toBlockPos(), rec.facing());
        Location fx = new Location(world, mouth.x(), mouth.y(), mouth.z());
        world.playSound(fx, Sound.ITEM_BUCKET_EMPTY, 0.7f, 1.2f);
        if (autoStir) {
            pots.remove(rec.id());
            completePot(player, world, rec, pot, false);
            return new UiActionResult(true, "自動攪拌で錬金を完了しました！");
        }
        animateIngredientDisplays(world, rec, pot);
        return new UiActionResult(true, "かき混ぜを開始しました！画面を閉じてタイミングよくクリックしよう");
    }

    private void completePot(
            Player player, World world, FurnaceRecord rec, AlchemyPotState pot, boolean perfectStir) {
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        if (match.outcome() != AlchemyRecipeCatalog.MatchOutcome.FUGU
                && match.outcome() != AlchemyRecipeCatalog.MatchOutcome.VANILLA) {
            refundAndClearPot(rec, pot, player, true, false);
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("レシピが成立しませんでした（素材返却）", NamedTextColor.RED));
            return;
        }
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU && !host.isKindEnabled(match.fuguKind())) {
            refundAndClearPot(rec, pot, player, true, false);
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("このポーションは現在無効です（素材返却）", NamedTextColor.RED));
            return;
        }
        String unlockLock = bossUnlockLockMessage(match, alchemistLevel(player.getUniqueId()));
        if (unlockLock != null) {
            // レベル未満では完成させず素材を返却する（生成も瓶消費も行わない）。
            refundAndClearPot(rec, pot, player, true, false);
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(unlockLock + "（素材返却）", NamedTextColor.RED));
            return;
        }
        if (!progressStore.ensureHealthy()) {
            refundAndClearPot(rec, pot, player, true, false);
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "錬金進捗データの保護中のため調合を中断し素材を返却しました", NamedTextColor.RED));
            return;
        }

        int outputCount = pot.plannedOutputCount();
        // B-304: 練習瓶も容器として消費し、1本でも使えば完成品へタグを伝播する。
        boolean consumedTrialBottle = false;
        if (pot.baseBottleCount() == 0 && player.getGameMode() != GameMode.CREATIVE) {
            BottleConsumption bottleResult = consumeAcceptedBottlesUpTo(player, outputCount);
            consumedTrialBottle = bottleResult.consumedTrialBottle();
            outputCount = bottleResult.consumed() > 0 ? bottleResult.consumed() : 1;
        }

        removeIngredientDisplays(pot);
        pot.clearAll();
        AlchemyFurnaceVisuals visuals = visualsById.get(rec.id());
        if (visuals != null) {
            visuals.despawnLadle();
            visuals.setHologram(world, null);
            visuals.setLiquidRgb(AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB);
        }

        Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(rec.origin().toBlockPos(), rec.facing());
        Location fxLoc = new Location(world, mouth.x(), mouth.y(), mouth.z());
        AlchemyProgressStore.ProgressSnapshot prog = progressStore.snapshot(player.getUniqueId());

        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU) {
            PotionKind kind = match.fuguKind();
            int chancePct = AlchemyRank.concentrateChancePct(prog.rankLevel(), perfectStir);
            boolean concentrated = ThreadLocalRandom.current().nextInt(100) < chancePct;
            for (int i = 0; i < outputCount; i++) {
                ItemStack fuguPotion = host.createFuguPotion(kind, 1, concentrated);
                stampTrialKitIfNeeded(fuguPotion, consumedTrialBottle);
                giveOrDrop(player, fuguPotion, fxLoc);
            }
            Color color = Color.fromRGB(PotionTexts.liquidRgb(kind));
            world.spawnParticle(Particle.ENTITY_EFFECT, fxLoc, 18, 0.28, 0.25, 0.28, 0.0, color);
            world.spawnParticle(Particle.WITCH, fxLoc, 14, 0.25, 0.25, 0.25, 0.02);
            if (concentrated || perfectStir) {
                world.spawnParticle(Particle.END_ROD, fxLoc, 14, 0.3, 0.3, 0.3, 0.04);
            }
            world.playSound(fxLoc, Sound.BLOCK_BREWING_STAND_BREW, 1.0f, concentrated ? 1.35f : 1.05f);
            String title = (concentrated ? "§6★ [濃縮] " : "§d") + PotionTexts.name(kind) + " ×" + outputCount;
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("錬成完了: " + title));
            recordBrewDiscovery(player, kind, concentrated, perfectStir);
            if (kind.isBossPrep()) {
                recordBossBrewXp(plugin, player.getUniqueId(), world.getName(), kind, outputCount);
            }
        } else {
            for (int i = 0; i < outputCount; i++) {
                ItemStack vanillaPotion = createVanillaPotion(match.vanillaType(), match.vanillaForm());
                stampTrialKitIfNeeded(vanillaPotion, consumedTrialBottle);
                giveOrDrop(player, vanillaPotion, fxLoc);
            }
            Color color = Color.fromRGB(AlchemyRecipeCatalog.vanillaColorRgb(match.vanillaType()));
            world.spawnParticle(Particle.ENTITY_EFFECT, fxLoc, 14, 0.25, 0.25, 0.25, 0.0, color);
            if (perfectStir) {
                world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 16, 0.3, 0.3, 0.3, 0.0);
                world.spawnParticle(Particle.END_ROD, fxLoc, 12, 0.28, 0.28, 0.28, 0.04);
                world.playSound(fxLoc, Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
            } else {
                world.playSound(fxLoc, Sound.BLOCK_BREWING_STAND_BREW, 0.95f, 1.0f);
            }
            AlchemyProgressStore.BrewProgressResult res =
                    progressStore.recordVanillaBrew(player.getUniqueId(), perfectStir);
            String perfectTag = perfectStir ? " §6★PERFECT (+ボーナスXP)" : "";
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "醸造完了: " + match.previewNameJa() + " ×" + outputCount + perfectTag,
                    perfectStir ? NamedTextColor.GOLD : NamedTextColor.AQUA));
            if (progressStore.isLoadedSuccessfully() && res.xpGained() > 0 && res.newLevel() > res.oldLevel()) {
                player.sendMessage(host.chatComponent(
                        "錬金ランクアップ！ Lv." + res.newLevel() + "「" + AlchemyRank.titleForLevel(res.newLevel()) + "」"));
                world.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
            }
        }
    }

    private void notifyProgress(
            Player player,
            PotionKind kind,
            boolean concentrated,
            boolean perfectStir,
            AlchemyProgressStore.BrewProgressResult prog) {
        StringBuilder msg = new StringBuilder();
        if (prog.newDiscovery()) {
            msg.append("図鑑新発見！「").append(PotionTexts.name(kind)).append("」 (")
                    .append(prog.discoveredCount()).append("/").append(PotionKind.legacyCount()).append(") ");
        }
        if (concentrated) {
            msg.append("★濃縮成功（効果時間+30%） ");
        } else if (perfectStir) {
            msg.append("★PERFECT攪拌 ");
        }
        msg.append("+").append(prog.xpGained()).append(" XP");
        player.sendMessage(host.chatComponent(msg.toString()));
        if (prog.newLevel() > prog.oldLevel()) {
            player.sendMessage(host.chatComponent(
                    "錬金ランクアップ！ Lv." + prog.newLevel() + "「" + AlchemyRank.titleForLevel(prog.newLevel()) + "」"));
            player.getWorld().playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.25f);
        }
        if (prog.justCompletedAll()) {
            player.sendMessage(host.chatComponent(
                    "全 " + PotionKind.legacyCount() + " 種の図鑑コンプリート！称号「"
                            + AlchemyRank.MASTER_TITLE_JA + "」を獲得しました！"));
            Bukkit.broadcast(host.chatComponent(
                    player.getName() + " が禁断の錬金図鑑全 " + PotionKind.legacyCount()
                            + " 種をコンプリートし「" + AlchemyRank.MASTER_TITLE_JA + "」になりました！"));
            tryRetryCompletionReward(player, false);
        }
    }

    private boolean tryInsertHeldItem(
            Player player, World world, FurnaceRecord rec, ItemStack held, EquipmentSlot hand) {
        if (held == null || isAirMaterial(held.getType())) {
            return false;
        }
        if (host.kindOf(held) != null || host.isAlchemyCauldronItem(held)) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("このアイテムは錬金炉に投入できません", NamedTextColor.RED));
            return true;
        }
        if (!cauldronStore.ensureHealthy() || !progressStore.ensureHealthy()) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    "錬金データの読み込み異常により保護中のため素材を投入できません", NamedTextColor.RED));
            return true;
        }
        AlchemyPotState pot = pots.computeIfAbsent(rec.id(), ignored -> new AlchemyPotState());
        if (!isOwnerOrFree(pot, player)) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text("他のプレイヤーが使用中の錬金炉です", NamedTextColor.RED));
            cleanupPotIfIdle(rec.id(), pot);
            return true;
        }
        String refinedId = AlchemyRecipeCatalog.isBossPotionsEnabled() ? refinedIdOfSafe(held) : null;
        if (refinedId != null && !canInsertRefinedResidue(player.getUniqueId(), refinedId)) {
            PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                    BossPotionUnlock.unlockMessage(BossPotionUnlock.requiredLevelForRefinedId(refinedId)),
                    NamedTextColor.RED));
            cleanupPotIfIdle(rec.id(), pot);
            return true;
        }
        if (refinedId == null && isVanillaPotionBottle(held)) {
            if (!isPlainVanillaPotionBottle(held)) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text("カスタム・特殊ポーションは投入できません", NamedTextColor.RED));
                cleanupPotIfIdle(rec.id(), pot);
                return true;
            }
            PotionMeta meta = (PotionMeta) held.getItemMeta();
            PotionType type = meta != null && meta.hasBasePotionType() ? meta.getBasePotionType() : PotionType.WATER;
            AlchemyRecipeCatalog.VanillaForm form = formOf(held.getType());
            if (!pot.canAddBaseBottle(type, form)) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text(
                        "ベース瓶は同じ種類で最大" + AlchemyPotState.MAX_BASE_BOTTLES + "本までです", NamedTextColor.RED));
                cleanupPotIfIdle(rec.id(), pot);
                return true;
            }
            ItemStack snapshot = held.clone();
            snapshot.setAmount(1);
            if (player.getGameMode() != GameMode.CREATIVE) {
                consumeOneFromHand(player, hand);
            }
            if (pot.ownerUuid() == null) {
                pot.setOwnerUuid(player.getUniqueId());
            }
            ItemDisplay display = spawnIngredientDisplay(world, rec, snapshot, pot.totalVisualCount());
            pot.addBaseBottle(type, form, snapshot, display.getUniqueId());
            onItemInsertedVisual(world, rec, pot, player);
            return true;
        }

        String matKey;
        if (refinedId != null) {
            matKey = BossPotionSpecs.refinedIngredientKey(refinedId);
        } else {
            if (!isPlainAlchemyIngredient(held)) {
                PotionsActionBarCompat.show("FuguPotions", player, Component.text("エンチャント品・カスタム品・装備・容器は投入できません", NamedTextColor.RED));
                cleanupPotIfIdle(rec.id(), pot);
                return true;
            }
            matKey = AlchemyRecipeCatalog.normalizeMaterial(held.getType().name());
            if (matKey == null) {
                cleanupPotIfIdle(rec.id(), pot);
                return false;
            }
        }
        if (!canInsertIngredient(pot, matKey, player)) {
            cleanupPotIfIdle(rec.id(), pot);
            return true;
        }
        ItemStack snapshot = held.clone();
        snapshot.setAmount(1);
        if (player.getGameMode() != GameMode.CREATIVE) {
            consumeOneFromHand(player, hand);
        }
        if (pot.ownerUuid() == null) {
            pot.setOwnerUuid(player.getUniqueId());
        }
        ItemDisplay display = spawnIngredientDisplay(world, rec, snapshot, pot.totalVisualCount());
        pot.addIngredient(matKey, snapshot, display.getUniqueId());
        onItemInsertedVisual(world, rec, pot, player);
        return true;
    }

    private boolean canInsertIngredient(AlchemyPotState pot, String matKey, Player actor) {
        if (!pot.canAddIngredient()) {
            if (actor != null) {
                PotionsActionBarCompat.show("FuguPotions", actor, Component.text(
                        "錬金炉がいっぱいです（素材最大" + AlchemyPotState.MAX_INGREDIENTS + "個）", NamedTextColor.RED));
            }
            return false;
        }
        ArrayList<String> candidate = new ArrayList<>(pot.ingredients());
        candidate.add(matKey);
        AlchemyRecipeCatalog.PotMatch after = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), candidate);
        if (after.outcome() == AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER) {
            if (actor != null) {
                PotionsActionBarCompat.show("FuguPotions", actor, Component.text("Fuguポーションにバニラ強化は混ぜられません", NamedTextColor.RED));
            }
            return false;
        }
        return true;
    }

    private void onItemInsertedVisual(
            World world, FurnaceRecord rec, AlchemyPotState pot, Player actor) {
        Vec3 liquid = AlchemyFurnaceGeometry.liquidParticlePos(rec.origin().toBlockPos(), rec.facing());
        Location fx = new Location(world, liquid.x(), liquid.y(), liquid.z());
        world.playSound(fx, Sound.ENTITY_GENERIC_SPLASH, 0.55f, 1.35f);
        world.spawnParticle(Particle.BUBBLE_POP, fx, 8, 0.18, 0.05, 0.18, 0.02);

        AlchemyFurnaceVisuals visuals = ensureVisuals(world, rec);
        visuals.setLiquidRgb(computeLiquidRgb(pot));
        visuals.setHologram(world, buildHologramComponent(pot));

        if (actor != null && actor.isOnline()) {
            AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
            String preview = match.previewNameJa().isEmpty() ? "待機中" : match.previewNameJa();
            PotionsActionBarCompat.show("FuguPotions", actor, Component.text(
                    "投入 (" + pot.ingredientCount() + "/" + AlchemyPotState.MAX_INGREDIENTS + ") 予定: " + preview,
                    NamedTextColor.AQUA));
        }
    }

    private void scanTrackedDrops(long nowMs) {
        if (trackedDrops.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, TrackedDrop>> it = trackedDrops.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, TrackedDrop> entry = it.next();
            if (nowMs - entry.getValue().createdAtMs() > DROP_TRACK_TTL_MS) {
                it.remove();
                continue;
            }
            Entity entity = plugin.getServer().getEntity(entry.getKey());
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                it.remove();
                continue;
            }
            Long cd = itemCooldowns.get(item.getUniqueId());
            if (cd != null && nowMs < cd) {
                continue;
            }
            FurnaceRecord furnace = findDropTargetFurnace(item.getLocation());
            if (furnace != null && tryAbsorbDroppedItem(item, entry.getValue().throwerUuid(), furnace, nowMs)) {
                if (!item.isValid() || item.isDead()) {
                    it.remove();
                }
            }
        }
    }

    private boolean tryAbsorbDroppedItem(
            Item itemEntity, UUID throwerUuid, FurnaceRecord rec, long nowMs) {
        if (!cauldronStore.isLoadedSuccessfully() || !progressStore.ensureHealthy()) {
            return false;
        }
        if (throwerUuid == null) {
            return false;
        }
        World world = itemEntity.getWorld();
        if (isRaidWorld(world)) {
            return false;
        }
        ItemStack stack = itemEntity.getItemStack();
        if (isAirMaterial(stack.getType()) || host.kindOf(stack) != null || host.isAlchemyCauldronItem(stack)) {
            return false;
        }
        AlchemyPotState pot = pots.computeIfAbsent(rec.id(), ignored -> new AlchemyPotState());
        if (pot.isStirring()) {
            return false;
        }
        Player thrower = plugin.getServer().getPlayer(throwerUuid);
        if (pot.ownerUuid() != null && !pot.ownerUuid().equals(throwerUuid)) {
            cleanupPotIfIdle(rec.id(), pot);
            return false;
        }

        String droppedRefinedId = AlchemyRecipeCatalog.isBossPotionsEnabled()
                ? refinedIdOfSafe(stack)
                : null;
        if (droppedRefinedId != null && !canInsertRefinedResidue(throwerUuid, droppedRefinedId)) {
            // 未解禁の精錬残滓は吸収せず（消費しない）。ドロップへの通知は連打防止のため行わない。
            cleanupPotIfIdle(rec.id(), pot);
            return false;
        }
        if (droppedRefinedId == null && isVanillaPotionBottle(stack)) {
            if (!isPlainVanillaPotionBottle(stack) || !pot.canAddBaseBottle(
                    stack.getItemMeta() instanceof PotionMeta pm && pm.hasBasePotionType()
                            ? pm.getBasePotionType() : PotionType.WATER,
                    formOf(stack.getType()))) {
                cleanupPotIfIdle(rec.id(), pot);
                return false;
            }
            PotionMeta meta = (PotionMeta) stack.getItemMeta();
            PotionType type = meta != null && meta.hasBasePotionType() ? meta.getBasePotionType() : PotionType.WATER;
            AlchemyRecipeCatalog.VanillaForm form = formOf(stack.getType());
            ItemStack snapshot = consumeOneFromDrop(itemEntity, stack, nowMs);
            if (pot.ownerUuid() == null) {
                pot.setOwnerUuid(throwerUuid);
            }
            ItemDisplay display = spawnIngredientDisplay(world, rec, snapshot, pot.totalVisualCount());
            pot.addBaseBottle(type, form, snapshot, display.getUniqueId());
            onItemInsertedVisual(world, rec, pot, thrower);
            return true;
        }

        String matKey;
        if (droppedRefinedId != null) {
            matKey = BossPotionSpecs.refinedIngredientKey(droppedRefinedId);
        } else {
            if (!isPlainAlchemyIngredient(stack)) {
                cleanupPotIfIdle(rec.id(), pot);
                return false;
            }
            matKey = AlchemyRecipeCatalog.normalizeMaterial(stack.getType().name());
            if (matKey == null) {
                cleanupPotIfIdle(rec.id(), pot);
                return false;
            }
        }
        if (!canInsertIngredient(pot, matKey, thrower)) {
            cleanupPotIfIdle(rec.id(), pot);
            return false;
        }
        ItemStack snapshot = consumeOneFromDrop(itemEntity, stack, nowMs);
        if (pot.ownerUuid() == null) {
            pot.setOwnerUuid(throwerUuid);
        }
        ItemDisplay display = spawnIngredientDisplay(world, rec, snapshot, pot.totalVisualCount());
        pot.addIngredient(matKey, snapshot, display.getUniqueId());
        onItemInsertedVisual(world, rec, pot, thrower);
        return true;
    }

    private ItemStack consumeOneFromDrop(Item itemEntity, ItemStack stack, long nowMs) {
        ItemStack snapshot = stack.clone();
        snapshot.setAmount(1);
        if (stack.getAmount() > 1) {
            stack.setAmount(stack.getAmount() - 1);
            itemEntity.setItemStack(stack);
            itemCooldowns.put(itemEntity.getUniqueId(), nowMs + DROP_ABSORB_COOLDOWN_MS);
        } else {
            itemEntity.remove();
        }
        return snapshot;
    }

    private FurnaceRecord findDropTargetFurnace(Location loc) {
        World world = loc.getWorld();
        if (world == null) {
            return null;
        }
        FurnaceRecord best = null;
        double bestDistSq = DROP_ABSORB_RADIUS * DROP_ABSORB_RADIUS;
        for (FurnaceRecord rec : cauldronStore.allInWorld(world.getName())) {
            Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(rec.origin().toBlockPos(), rec.facing());
            double dx = loc.getX() - mouth.x();
            double dy = loc.getY() - mouth.y();
            double dz = loc.getZ() - mouth.z();
            double dSq = dx * dx + dy * dy + dz * dz;
            if (dSq <= bestDistSq) {
                bestDistSq = dSq;
                best = rec;
            }
        }
        return best;
    }

    private FurnaceRecord findNearestFurnace(Location center, double radius) {
        World world = center.getWorld();
        if (world == null) {
            return null;
        }
        FurnaceRecord best = null;
        double bestDistSq = radius * radius;
        for (FurnaceRecord rec : cauldronStore.allInWorld(world.getName())) {
            Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(rec.origin().toBlockPos(), rec.facing());
            double dx = center.getX() - mouth.x();
            double dy = center.getY() - mouth.y();
            double dz = center.getZ() - mouth.z();
            double dSq = dx * dx + dy * dy + dz * dz;
            if (dSq <= bestDistSq) {
                bestDistSq = dSq;
                best = rec;
            }
        }
        return best;
    }

    private FurnaceRecord findNearestActivePotFurnace(Location center, double radius, UUID preferredOwner) {
        World world = center.getWorld();
        if (world == null) {
            return null;
        }
        FurnaceRecord best = null;
        double bestDistSq = radius * radius;
        for (Map.Entry<String, AlchemyPotState> entry : pots.entrySet()) {
            AlchemyPotState state = entry.getValue();
            if (state.isEmpty()) {
                continue;
            }
            if (preferredOwner != null
                    && state.ownerUuid() != null
                    && !preferredOwner.equals(state.ownerUuid())) {
                continue;
            }
            FurnaceRecord rec = cauldronStore.findById(entry.getKey());
            if (rec == null || !world.getName().equals(rec.origin().world())) {
                continue;
            }
            Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(rec.origin().toBlockPos(), rec.facing());
            double dx = center.getX() - mouth.x();
            double dy = center.getY() - mouth.y();
            double dz = center.getZ() - mouth.z();
            double dSq = dx * dx + dy * dy + dz * dz;
            if (dSq <= bestDistSq) {
                bestDistSq = dSq;
                best = rec;
            }
        }
        return best;
    }

    private boolean isTrackableDrop(ItemStack stack, Location dropLoc) {
        if (stack == null || isAirMaterial(stack.getType())) {
            return false;
        }
        if (host.kindOf(stack) != null || host.isAlchemyCauldronItem(stack)) {
            return false;
        }
        if (AlchemyRecipeCatalog.isBossPotionsEnabled() && refinedIdOfSafe(stack) != null) {
            return true;
        }
        if (isVanillaPotionBottle(stack)) {
            return isPlainVanillaPotionBottle(stack);
        }
        if (!isPlainAlchemyIngredient(stack)) {
            return false;
        }
        String key = AlchemyRecipeCatalog.normalizeMaterial(stack.getType().name());
        if (key != null && AlchemyRecipeCatalog.isKnownBrewInput(key)) {
            return true;
        }
        return findNearestFurnace(dropLoc, 3.5d) != null;
    }

    private ItemDisplay spawnIngredientDisplay(
            World world, FurnaceRecord rec, ItemStack snapshot, int index) {
        double angle = index * 1.1d;
        double radius = DISPLAY_ITEM_ORBIT_RADIUS;
        Vec3 pos = AlchemyFurnaceGeometry.floatingItemPos(
                rec.origin().toBlockPos(),
                rec.facing(),
                Math.cos(angle) * radius,
                0.0d,
                Math.sin(angle) * radius);
        Location loc = new Location(world, pos.x(), pos.y(), pos.z());
        loc.setYaw((float) Math.toDegrees(angle));
        return world.spawn(loc, ItemDisplay.class, d -> {
            d.setItemStack(snapshot.clone());
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setPersistent(false);
            d.setInvulnerable(true);
            d.setViewRange(0.75f);
            d.setTeleportDuration(2);
            d.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f(DISPLAY_ITEM_TILT_RAD, 1f, 0f, 0f),
                    new Vector3f(DISPLAY_ITEM_SCALE, DISPLAY_ITEM_SCALE, DISPLAY_ITEM_SCALE),
                    new AxisAngle4f()));
            PersistentDataContainer pdc = d.getPersistentDataContainer();
            pdc.set(AlchemyFurnaceVisuals.KEY_CAULDRON_FX, PersistentDataType.BYTE, (byte) 1);
            pdc.set(AlchemyFurnaceVisuals.KEY_FURNACE_ID, PersistentDataType.STRING, rec.id());
            pdc.set(AlchemyFurnaceVisuals.KEY_PART, PersistentDataType.STRING, "ingredient");
        });
    }

    private Component buildHologramComponent(AlchemyPotState pot) {
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        List<String> names = AlchemyRecipeCatalog.materialNamesJa(pot.ingredients());
        String joined = names.isEmpty() ? "なし" : String.join(", ", names);
        String line1 = "§d◆ 禁断の錬金炉 §7[" + pot.ingredientCount() + "/" + AlchemyPotState.MAX_INGREDIENTS + "]";
        String line2 = "§f素材: " + joined;
        String line3 = "§e予定: " + (match.previewNameJa().isEmpty() ? "待機中" : match.previewNameJa());
        String line4 = pot.isStirring()
                ? "§bかき混ぜ中！タイミング良くクリック"
                : "§a空き手/棒で右: 攪拌 §7| §eShift+左: 返却";
        return Component.text(line1 + "\n" + line2 + "\n" + line3 + "\n" + line4);
    }

    private void animateIngredientDisplays(World world, FurnaceRecord rec, AlchemyPotState pot) {
        List<UUID> uuids = pot.itemDisplayUuids();
        if (uuids.isEmpty()) {
            return;
        }
        boolean stirring = pot.isStirring();
        double baseAngle;
        if (stirring) {
            double stirAgeTicks = pot.stirStartedAtMs() > 0L
                    ? Math.max(0.0d, (System.currentTimeMillis() - pot.stirStartedAtMs()) / 50.0d)
                    : 0.0d;
            baseAngle = -0.35d + stirAgeTicks * 0.06d;
        } else {
            baseAngle = serverTickCounter * 0.06d;
        }
        int count = uuids.size();
        BlockPos origin = rec.origin().toBlockPos();
        Facing facing = rec.facing();
        for (int i = 0; i < count; i++) {
            Entity entity = plugin.getServer().getEntity(uuids.get(i));
            if (!(entity instanceof ItemDisplay display) || !display.isValid()) {
                continue;
            }
            double orbit = baseAngle + (i * (2.0d * Math.PI / Math.max(1, count)));
            double radius = stirring ? 0.38d : (count == 1 ? 0.0d : DISPLAY_ITEM_ORBIT_RADIUS);
            double bob = (stirring ? 0.40d : 0.0d) + Math.sin(serverTickCounter * 0.25d + i) * 0.04d;
            Vec3 pos = AlchemyFurnaceGeometry.floatingItemPos(
                    origin, facing, Math.cos(orbit) * radius, bob, Math.sin(orbit) * radius);
            Location nextLoc = new Location(world, pos.x(), pos.y(), pos.z());
            nextLoc.setYaw((float) Math.toDegrees(orbit));
            display.teleport(nextLoc);
        }
    }

    private void refundAndClearPot(
            FurnaceRecord rec,
            AlchemyPotState pot,
            Player preferredRecipient,
            boolean allowNaturalDrop,
            boolean forceChunkLoad) {
        removeIngredientDisplays(pot);
        List<ItemStack> refunds = pot.refundSnapshots();
        UUID ownerId = pot.ownerUuid();
        Player target = null;
        if (ownerId != null) {
            if (preferredRecipient != null
                    && preferredRecipient.isOnline()
                    && ownerId.equals(preferredRecipient.getUniqueId())) {
                target = preferredRecipient;
            } else {
                target = plugin.getServer().getPlayer(ownerId);
            }
        } else if (preferredRecipient != null && preferredRecipient.isOnline()) {
            target = preferredRecipient;
        }
        World world = rec == null ? null : plugin.getServer().getWorld(rec.origin().world());
        Location dropLoc = null;
        if (world != null && rec != null) {
            Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(rec.origin().toBlockPos(), rec.facing());
            dropLoc = new Location(world, mouth.x(), mouth.y() + 0.15d, mouth.z());
        }
        for (ItemStack item : refunds) {
            if (target != null && target.isOnline()) {
                giveOrDrop(target, item, dropLoc);
            } else if (allowNaturalDrop && dropLoc != null) {
                int cx = dropLoc.getBlockX() >> 4;
                int cz = dropLoc.getBlockZ() >> 4;
                if (!world.isChunkLoaded(cx, cz) && forceChunkLoad) {
                    world.getChunkAt(cx, cz);
                }
                if (world.isChunkLoaded(cx, cz)) {
                    world.dropItemNaturally(dropLoc, item);
                }
            }
        }
        pot.clearAll();
        if (rec != null) {
            AlchemyFurnaceVisuals visuals = visualsById.get(rec.id());
            if (visuals != null) {
                visuals.despawnLadle();
                visuals.setHologram(world, null);
                visuals.setLiquidRgb(AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB);
            }
        }
    }

    private void removeIngredientDisplays(AlchemyPotState pot) {
        for (UUID uuid : pot.itemDisplayUuids()) {
            Entity entity = plugin.getServer().getEntity(uuid);
            if (entity != null) {
                entity.remove();
            }
        }
    }

    private void cleanupPotIfIdle(String furnaceId, AlchemyPotState pot) {
        if (!pot.isStirring() && pot.isEmpty()) {
            removeIngredientDisplays(pot);
            pots.remove(furnaceId);
        }
    }

    private void reconcileLoadedWorld(World world) {
        if (world == null) {
            return;
        }
        for (FurnaceRecord rec : cauldronStore.allInWorld(world.getName())) {
            if (isFurnaceChunksLoaded(world, rec)) {
                ensureVisuals(world, rec);
            }
        }
    }

    private AlchemyFurnaceVisuals ensureVisuals(World world, FurnaceRecord rec) {
        AlchemyFurnaceVisuals visuals = visualsById.get(rec.id());
        if (visuals == null) {
            visuals = new AlchemyFurnaceVisuals(rec);
            visualsById.put(rec.id(), visuals);
        }
        ensureFootprintBarriers(world, rec);
        AlchemyPotState pot = pots.get(rec.id());
        int rgb = (pot != null && !pot.isEmpty())
                ? computeLiquidRgb(pot)
                : AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB;
        Component holo = (pot != null && !pot.isEmpty()) ? buildHologramComponent(pot) : null;
        visuals.ensureSpawned(world, rgb, holo);
        return visuals;
    }

    private static void ensureFootprintBarriers(World world, FurnaceRecord rec) {
        for (BlockPos bp : AlchemyFurnaceGeometry.footprint(rec.origin().toBlockPos(), rec.facing())) {
            Block b = world.getBlockAt(bp.x(), bp.y(), bp.z());
            if (b.getType() != Material.BARRIER) {
                b.setType(Material.BARRIER, false);
            }
        }
    }

    private void cleanupOrphanDisplaysInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class, Interaction.class)) {
                if (AlchemyFurnaceVisuals.isFurnaceEntity(entity)) {
                    entity.remove();
                }
            }
        }
    }

    private String validateFurnaceSpace(World world, BlockPos origin, Facing facing) {
        if (origin.y() < world.getMinHeight() || origin.y() + 1 >= world.getMaxHeight()) {
            return "ワールドの高さ制限を超えるため設置できません";
        }
        if (cauldronStore.hasOverlap(world.getName(), origin, facing)) {
            return "他の禁断の錬金炉と重なるため設置できません";
        }
        for (BlockPos floorPos : AlchemyFurnaceGeometry.supportFloor(origin, facing)) {
            Block b = world.getBlockAt(floorPos.x(), floorPos.y(), floorPos.z());
            if (!isSolidStableBlock(b)) {
                return "2×2 の安定した固体床が必要です（砂・砂利・TNT・バリアの上は不可）";
            }
        }
        for (BlockPos airPos : AlchemyFurnaceGeometry.requiredAir(origin, facing)) {
            Block b = world.getBlockAt(airPos.x(), airPos.y(), airPos.z());
            if (!isClearAirSpace(b)) {
                return "2×2×高さ2 の設置空間に障害物があります";
            }
        }
        BoundingBox footprintBox = footprintBoundingBox(origin, facing);
        if (!world.getNearbyEntities(footprintBox, e -> e instanceof LivingEntity).isEmpty()) {
            return "設置範囲内にプレイヤーやモブがいるため設置できません";
        }
        return null;
    }

    private static boolean isSolidStableBlock(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        return type.isSolid()
                && !type.hasGravity()
                && type != Material.TNT
                && type != Material.BARRIER
                && !isCampfire(block)
                && !block.isPassable();
    }

    private static boolean isClearAirSpace(Block block) {
        if (block == null) {
            return false;
        }
        return isClearPlacementCell(block.isLiquid(), block.isEmpty(), block.isReplaceable());
    }

    private static boolean isFurnaceChunksLoaded(World world, FurnaceRecord rec) {
        for (BlockPos bp : AlchemyFurnaceGeometry.footprint(rec.origin().toBlockPos(), rec.facing())) {
            if (!world.isChunkLoaded(bp.x() >> 4, bp.z() >> 4)) {
                return false;
            }
        }
        return true;
    }

    private static boolean touchesChunk(FurnaceRecord rec, int cx, int cz) {
        for (BlockPos bp : AlchemyFurnaceGeometry.footprint(rec.origin().toBlockPos(), rec.facing())) {
            if ((bp.x() >> 4) == cx && (bp.z() >> 4) == cz) {
                return true;
            }
        }
        return false;
    }

    private static int computeLiquidRgb(AlchemyPotState pot) {
        if (pot == null || pot.isEmpty()) {
            return AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB;
        }
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.EMPTY) {
            return AlchemyFurnaceVisuals.DEFAULT_LIQUID_RGB;
        }
        return match.previewRgb() & 0xFFFFFF;
    }

    private static boolean isTrackedDisplayForPot(AlchemyPotState pot, UUID uuid) {
        if (pot == null || uuid == null) {
            return false;
        }
        return pot.itemDisplayUuids().contains(uuid);
    }

    private static boolean isOwnerOrFree(AlchemyPotState pot, Player player) {
        return pot.ownerUuid() == null || pot.ownerUuid().equals(player.getUniqueId());
    }

    private static boolean isWithinStirRange(Player player, FurnaceRecord rec) {
        if (player == null || player.getWorld() == null || !player.getWorld().getName().equals(rec.origin().world())) {
            return false;
        }
        Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(rec.origin().toBlockPos(), rec.facing());
        Location loc = player.getLocation();
        double dx = loc.getX() - mouth.x();
        double dy = loc.getY() - mouth.y();
        double dz = loc.getZ() - mouth.z();
        return (dx * dx + dy * dy + dz * dz) <= STIR_MAX_DIST_SQ;
    }

    private static ItemStack createVanillaPotion(PotionType type, AlchemyRecipeCatalog.VanillaForm form) {
        Material mat = switch (form == null ? AlchemyRecipeCatalog.VanillaForm.NORMAL : form) {
            case NORMAL -> Material.POTION;
            case SPLASH -> Material.SPLASH_POTION;
            case LINGERING -> Material.LINGERING_POTION;
        };
        ItemStack stack = new ItemStack(mat, 1);
        if (stack.getItemMeta() instanceof PotionMeta meta) {
            meta.setBasePotionType(type);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static boolean isVanillaPotionBottle(ItemStack stack) {
        if (stack == null) {
            return false;
        }
        Material t = stack.getType();
        return t == Material.POTION || t == Material.SPLASH_POTION || t == Material.LINGERING_POTION;
    }

    private static AlchemyRecipeCatalog.VanillaForm formOf(Material mat) {
        return switch (mat) {
            case SPLASH_POTION -> AlchemyRecipeCatalog.VanillaForm.SPLASH;
            case LINGERING_POTION -> AlchemyRecipeCatalog.VanillaForm.LINGERING;
            default -> AlchemyRecipeCatalog.VanillaForm.NORMAL;
        };
    }

    private static void consumeOneFromHand(Player player, EquipmentSlot hand) {
        ItemStack current = hand == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
        if (current == null || isAirMaterial(current.getType())) {
            return;
        }
        if (current.getAmount() <= 1) {
            if (hand == EquipmentSlot.OFF_HAND) {
                player.getInventory().setItemInOffHand(null);
            } else {
                player.getInventory().setItemInMainHand(null);
            }
        } else {
            current.setAmount(current.getAmount() - 1);
        }
    }

    private static int countPlainBottles(Player player) {
        return countAcceptedBottles(player);
    }

    /** B-304: 平文瓶＋正規練習瓶の合計本数。 */
    static int countAcceptedBottles(Player player) {
        int total = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (isAcceptedEmptyGlassBottle(item)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    /** B-304: 瓶消費結果（消費本数と、練習瓶を1本でも消費したか）。 */
    record BottleConsumption(int consumed, boolean consumedTrialBottle) {}

    private static int consumePlainBottlesUpTo(Player player, int max) {
        return consumeAcceptedBottlesUpTo(player, max).consumed();
    }

    /**
     * B-304: 受付可能な空き瓶（平文＋正規練習瓶）を最大 {@code max} 本まで消費し、
     * 練習瓶が含まれていたかを捕捉する（完成ポーションへのタグ伝播用）。
     */
    static BottleConsumption consumeAcceptedBottlesUpTo(Player player, int max) {
        int remaining = max;
        boolean consumedTrial = false;
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (!isAcceptedEmptyGlassBottle(item)) {
                continue;
            }
            int take = Math.min(remaining, item.getAmount());
            if (take > 0 && isTrialGlassBottle(item)) {
                consumedTrial = true;
            }
            remaining -= take;
            if (item.getAmount() <= take) {
                contents[i] = null;
            } else {
                item.setAmount(item.getAmount() - take);
            }
        }
        player.getInventory().setStorageContents(contents);
        return new BottleConsumption(max - remaining, consumedTrial);
    }

    public static boolean isPlainGlassBottle(ItemStack stack) {
        if (stack == null || stack.getType() != Material.GLASS_BOTTLE || stack.getAmount() <= 0) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null
                || (!meta.hasEnchants()
                        && !meta.hasCustomName()
                        && !meta.hasItemName()
                        && !meta.hasLocalizedName()
                        && !meta.hasLore()
                        && meta.getPersistentDataContainer().isEmpty()
                        && !meta.hasCustomModelData()
                        && !meta.hasCustomModelDataComponent()
                        && !meta.hasItemModel()
                        && !meta.hasAttributeModifiers());
    }

    // ---- B-304 練習用空き瓶（容器としての受付）と完成ポーションへのタグ伝播 ----

    /** 練習キット品マーカー（{@code fugu:trial_kit_item}=Byte 1）。正本は {@link AdventurePlazaConstants}。 */
    public static final NamespacedKey KEY_TRIAL_KIT_ITEM =
            NamespacedKey.fromString(AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY);

    /** アイテムが練習キットマーカーを持つか（PDC キー存在のみ・値不問）。 */
    public static boolean hasTrialKitTag(ItemStack stack) {
        if (stack == null || isAirMaterial(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            return meta != null && meta.getPersistentDataContainer().has(KEY_TRIAL_KIT_ITEM);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /**
     * 正規の練習用空き瓶か。{@code GLASS_BOTTLE} でありエンチャント・カスタム名・
     * カスタムモデル・他 PDC キーが一切無く、{@code fugu:trial_kit_item} キーのみを持ち、
     * Lore も無しまたは練習キット行のみである瓶だけを認める。
     * （錬金素材側の {@link #isPlainAlchemyIngredient} は広げない。）
     */
    public static boolean isTrialGlassBottle(ItemStack stack) {
        if (stack == null || stack.getType() != Material.GLASS_BOTTLE || stack.getAmount() <= 0) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        try {
            if (meta.hasEnchants()
                    || meta.hasCustomName()
                    || meta.hasItemName()
                    || meta.hasLocalizedName()
                    || meta.hasCustomModelData()
                    || meta.hasCustomModelDataComponent()
                    || meta.hasItemModel()
                    || meta.hasAttributeModifiers()
                    || meta.isUnbreakable()
                    || meta.hasEnchantmentGlintOverride()) {
                return false;
            }
            Set<NamespacedKey> keys = meta.getPersistentDataContainer().getKeys();
            if (keys == null || keys.size() != 1 || !keys.contains(KEY_TRIAL_KIT_ITEM)) {
                return false;
            }
            List<Component> lore = meta.lore();
            if (lore != null) {
                for (Component line : lore) {
                    if (!isTrialKitLoreLine(line)) {
                        return false;
                    }
                }
            }
            return true;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** 平文瓶または正規練習瓶（容器として受付可能か）。 */
    public static boolean isAcceptedEmptyGlassBottle(ItemStack stack) {
        return isPlainGlassBottle(stack) || isTrialGlassBottle(stack);
    }

    private static boolean isTrialKitLoreLine(Component line) {
        if (line == null) {
            return false;
        }
        String plain;
        try {
            plain = PlainTextComponentSerializer.plainText().serialize(line);
        } catch (RuntimeException ex) {
            return false;
        }
        return normalizeTrialLore(plain).equals(normalizeTrialLore(AdventurePlazaConstants.TRIAL_KIT_LORE_LINE));
    }

    private static String normalizeTrialLore(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("§[0-9A-Fa-fK-Ok-oRr]", "").strip();
    }

    /** 練習キット警告 Lore 行（非イタリック）。 */
    public static Component trialKitLoreComponent() {
        return Component.text(AdventurePlazaConstants.TRIAL_KIT_LORE_LINE, NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false);
    }

    /** 完成ポーションへ練習キットマーカー（PDC Byte 1＋警告 Lore・重複防止付き）をスタンプする。 */
    public static boolean applyTrialKitMarker(ItemStack stack) {
        if (stack == null || isAirMaterial(stack.getType())) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return false;
            }
            meta.getPersistentDataContainer().set(KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE, (byte) 1);
            List<Component> lore = meta.lore();
            List<Component> updated = lore == null ? new ArrayList<>() : new ArrayList<>(lore);
            boolean present = false;
            for (Component line : updated) {
                if (isTrialKitLoreLine(line)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                updated.add(trialKitLoreComponent());
            }
            meta.lore(updated);
            stack.setItemMeta(meta);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** 練習瓶を消費した場合だけ完成ポーションへタグを伝播する。 */
    static void stampTrialKitIfNeeded(ItemStack stack, boolean consumedTrialBottle) {
        if (consumedTrialBottle) {
            applyTrialKitMarker(stack);
        }
    }

    /**
     * B-304: 公共錬金炉（広場シード）用の冪等ビジュアル＋バリア同期。
     * B-308 ストアゲートを厳守し、不健全時は一切のワールド書込みを行わない。
     */
    public boolean ensurePublicFurnaceVisuals(World world, FurnaceRecord rec) {
        if (world == null || rec == null) {
            return false;
        }
        if (!cauldronStore.ensureHealthy()) {
            return false;
        }
        ensureVisuals(world, rec);
        return true;
    }

    public static void giveOrDrop(Player player, ItemStack stack, Location fallbackDrop) {
        if (stack == null || isAirMaterial(stack.getType())) {
            return;
        }
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
        for (ItemStack extra : leftover.values()) {
            Location drop = player.getWorld() != null ? player.getLocation() : fallbackDrop;
            if (drop != null && drop.getWorld() != null) {
                drop.getWorld().dropItemNaturally(drop, extra);
            }
        }
    }
}
