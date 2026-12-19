package dev.fugu.combat;

import dev.fugu.api.delivery.PlayerdataSnapshotReader;
import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.core.TrainingDummyMetrics;
import dev.fugu.combat.core.TrainingDummyMetrics.DummyProfile;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Placeable ArmorStand training dummy with live 5s DPS, total, max hit, and NORMAL/ELITE/BOSS profiles. */
public final class TrainingDummyService implements Listener {
    public static final int MAX_PER_PLAYER = 2;
    /** B-238 fixed ownership/placement cap; configuration can never raise it. */
    public static final int MAX_DUMMIES_PER_PLAYER = TrainingDummyPlacementStore.MAX_DUMMIES_PER_PLAYER;
    public static final String TAG_DUMMY = "fugu_combat_training_dummy";
    public static final String TAG_STUDIO_DUMMY = "fugu_combat_studio_dummy";
    static final NamespacedKey TRADER_EQUIPMENT_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu:trader_equipment"));
    private static final Pattern REGION_FILE_NAME = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    /** Result of comparing a ledger transition against the entity + inventory .dat evidence. */
    public enum PendingResolution {
        ACTIVATE,
        DELETE_PLACING,
        RESTORE_ACTIVE,
        COMPLETE_REMOVING,
        HOLD
    }

    /** Inventory evidence state for one origin key inside the authoritative .dat image. */
    enum InventoryPresence {
        PRESENT,
        ABSENT,
        READER_ABSENT,
        UNKNOWN
    }

    /**
     * Disk evidence state for one entity UUID inside the world {@code entities/*.mca} region
     * file: {@code PRESENT} only when the UUID was independently read back from disk after a
     * world/chunk save, {@code ABSENT} when the saved chunk (or region file) provably holds no
     * such entity, {@code UNKNOWN} when the image is unreadable (callers must fail closed).
     */
    enum EntityDiskPresence {
        PRESENT,
        ABSENT,
        UNKNOWN
    }

    /**
     * Seam for the entities-MCA disk-presence verifier so unit tests can substitute a fake
     * without a live world. The production implementation is {@link #verifyEntityInMcaOnDisk}.
     */
    @FunctionalInterface
    interface EntityMcaPresenceVerifier {
        EntityDiskPresence verify(Path worldFolder, int chunkX, int chunkZ, UUID entityUuid);
    }

    record ScanChunk(String worldName, int chunkX, int chunkZ) {}

    /** Region-file size ceiling for MCA disk reads (mirrors the core chunk-save verifier). */
    static final long MAX_ENTITY_REGION_BYTES = 64L * 1024 * 1024;
    /** Decompressed chunk ceiling: anything larger is unreadable evidence (UNKNOWN), never proof. */
    static final int MAX_DECOMPRESSED_CHUNK_BYTES = 16 * 1024 * 1024;
    /**
     * Bounded backoff retry delays (ms) after the initial entities-MCA disk proof attempt.
     * Paper 26.2 (Moonrise) queues chunk saves asynchronously from {@code World#save()}, so
     * initial + up to 7 retries (~5.65s total) wait for the async flush without blocking main.
     */
    static final long[] DEFAULT_DISK_PROOF_RETRY_DELAYS_MS =
            new long[] {100L, 200L, 350L, 500L, 1000L, 1500L, 2000L};

    private final JavaPlugin plugin;
    private final NamespacedKey itemKey;
    private final NamespacedKey ownerKey;
    private final NamespacedKey profileKey;
    private final NamespacedKey snapshotKey;
    private final NamespacedKey originKey;
    private final Map<UUID, DummyState> dummies = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastDummyByPlayer = new ConcurrentHashMap<>();
    private final Set<UUID> placementInFlightOwners = ConcurrentHashMap.newKeySet();
    private final Set<UUID> resolveInFlightEntities = ConcurrentHashMap.newKeySet();
    private final Set<UUID> ledgerRegisteredEntities = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean backfillScanInProgress = new AtomicBoolean(false);
    private CombatCompanionBridge bridge;
    private TrainingDummyPlacementStore placementStore;
    private volatile EntityMcaPresenceVerifier entityMcaPresenceVerifier =
            TrainingDummyService::verifyEntityInMcaOnDisk;
    private volatile long[] diskProofRetryDelaysMs = DEFAULT_DISK_PROOF_RETRY_DELAYS_MS;
    private volatile Function<String, World> worldLookup = Bukkit::getWorld;
    private BukkitTask task;

    /** Test seam: substitutes the entities-MCA disk verifier (production default reads disk). */
    void setEntityMcaPresenceVerifier(EntityMcaPresenceVerifier verifier) {
        this.entityMcaPresenceVerifier =
                verifier == null ? TrainingDummyService::verifyEntityInMcaOnDisk : verifier;
    }

    /**
     * Test seam: overrides the bounded backoff retry delays (ms) for entities-MCA disk proof.
     * Passing {@code null} restores {@link #DEFAULT_DISK_PROOF_RETRY_DELAYS_MS}.
     */
    void setDiskProofRetryDelaysMs(long... delaysMs) {
        if (delaysMs == null) {
            this.diskProofRetryDelaysMs = DEFAULT_DISK_PROOF_RETRY_DELAYS_MS;
            return;
        }
        long[] copy = new long[delaysMs.length];
        for (int i = 0; i < delaysMs.length; i++) {
            copy[i] = Math.max(0L, delaysMs[i]);
        }
        this.diskProofRetryDelaysMs = copy;
    }

    /** Test seam: substitutes world lookup during backfill scan (production default uses Bukkit). */
    void setWorldLookup(Function<String, World> worldLookup) {
        this.worldLookup = worldLookup == null ? Bukkit::getWorld : worldLookup;
    }

    public TrainingDummyService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.itemKey = key(plugin, "training_dummy_item");
        this.ownerKey = key(plugin, "training_dummy_owner");
        this.profileKey = key(plugin, "training_dummy_profile");
        this.snapshotKey = key(plugin, "dummy_item_snapshot");
        this.originKey = key(plugin, "dummy_origin_id");
    }

    public void setPlacementStore(TrainingDummyPlacementStore placementStore) {
        this.placementStore = placementStore;
    }

    public TrainingDummyPlacementStore placementStore() {
        return placementStore;
    }

    private static NamespacedKey key(JavaPlugin plugin, String key) {
        if (plugin != null) {
            return new NamespacedKey(plugin, key);
        }
        return NamespacedKey.fromString(EnchantBridgeContract.COMBAT_NAMESPACE + ":" + key);
    }

    public void setBridge(CombatCompanionBridge bridge) {
        this.bridge = bridge;
    }

    public void start() {
        Map<UUID, TrainingDummyPlacementStore.Placement> foundLoaded = new LinkedHashMap<>();
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (entity instanceof ArmorStand stand) {
                    if (isStudioDummy(stand)) {
                        stand.remove();
                    } else if (isDummy(stand)) {
                        ensureTracked(stand);
                        if (stand.isPersistent()) {
                            foundLoaded.put(stand.getUniqueId(), placementFromEntity(stand));
                        }
                    }
                }
            }
        }
        if (task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
        }
        if (placementStore != null) {
            maybeCompleteNewWorldBackfill(foundLoaded);
            resolvePendingPlacementsOnStartup();
        }
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        dummies.clear();
        lastDummyByPlayer.clear();
        placementInFlightOwners.clear();
        resolveInFlightEntities.clear();
        ledgerRegisteredEntities.clear();
        backfillScanInProgress.set(false);
    }

    public ItemStack createDummyItem() {
        return createDummyItem("");
    }

    public ItemStack createDummyItem(String originIdOrNull) {
        ItemStack stack = new ItemStack(Material.ARMOR_STAND);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("訓練かかし", NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(dummyItemLore());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            meta.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1);
            if (originIdOrNull != null && !originIdOrNull.isBlank()) {
                meta.getPersistentDataContainer()
                        .set(originKey, PersistentDataType.STRING, originIdOrNull);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Equipment-order unit item (B-238): dummy identity + origin + shared trader-equipment key. */
    public ItemStack createEquipmentDummyItem(String originId) {
        ItemStack stack = createDummyItem(originId);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer()
                    .set(
                            TRADER_EQUIPMENT_KEY,
                            PersistentDataType.STRING,
                            CombatEquipmentProvider.STABLE_KEY);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public String dummyOriginId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return "";
        }
        String origin = meta.getPersistentDataContainer().get(originKey, PersistentDataType.STRING);
        return origin == null ? "" : origin;
    }

    public String dummyOriginId(Entity entity) {
        if (entity == null) {
            return "";
        }
        String origin =
                entity.getPersistentDataContainer().get(originKey, PersistentDataType.STRING);
        return origin == null ? "" : origin;
    }

    static String legacyItemOrigin(UUID ownerId, int slotIndex, String itemFingerprint) {
        return "legacy-item:"
                + (ownerId == null ? "" : ownerId.toString())
                + ":"
                + slotIndex
                + ":"
                + (itemFingerprint == null ? "" : itemFingerprint);
    }

    static String legacyEntityOrigin(UUID entityUuid) {
        return "legacy-entity:" + entityUuid;
    }

    /**
     * Individual-item fingerprint: SHA-256 over the serialized item bytes, so two stacks that
     * merely share material/amount (or the same slot across players) never collapse into one
     * legacy origin. Falls back to a type+amount hash only when serialization is unavailable.
     */
    static String dummyItemFingerprint(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return "";
        }
        try {
            byte[] serialized = stack.serializeAsBytes();
            if (serialized != null && serialized.length > 0) {
                return Sha256.hex(Sha256.digest(serialized));
            }
        } catch (RuntimeException ignored) {
            // Fall through to the type+amount fingerprint below.
        }
        return Sha256.hexOfUtf8(stack.getType().name() + "|" + stack.getAmount());
    }

    /** True when the owner UUID is the all-zero sentinel used for a missing owner PDC. */
    static boolean isMissingOwnerUuid(UUID ownerId) {
        return ownerId == null
                || (ownerId.getMostSignificantBits() == 0L && ownerId.getLeastSignificantBits() == 0L);
    }

    static List<Component> dummyItemLore() {
        return List.of(
                line("地面を右クリックで設置（1人2体まで）", NamedTextColor.GRAY),
                line("シフト＋左クリック: 通常／精英／ボス切替", NamedTextColor.AQUA),
                line("シフト＋右クリック: 回収", NamedTextColor.YELLOW));
    }

    /**
     * OP/RCON free distribution (B-238 design §2.2, permission {@code fugu.combat.admin} checked by
     * the command layer). The granted item carries origin {@code "admin:"+grantUuid}. A full
     * inventory refuses the grant instead of dropping the item on the ground.
     */
    public boolean giveAdminDummyItem(CommandSender sender, Player target) {
        if (target == null || !target.isOnline()) {
            if (sender != null) {
                sender.sendMessage("§c配布先プレイヤーがオンラインではありません");
            }
            return false;
        }
        if (target.getInventory().firstEmpty() == -1) {
            if (sender != null) {
                sender.sendMessage("§c" + target.getName() + " のインベントリに空きがないため配布できません");
            }
            return false;
        }
        String origin = "admin:" + UUID.randomUUID();
        ItemStack stack = createDummyItem(origin);
        if (!target.getInventory().addItem(stack).isEmpty()) {
            if (sender != null) {
                sender.sendMessage("§c訓練かかしの配布に失敗しました（インベントリ満杯の可能性があります）");
            }
            return false;
        }
        target.sendMessage("§a管理者から訓練かかしを受け取りました（地面右クリックで設置）");
        if (sender != null && !sender.equals(target)) {
            sender.sendMessage("§a" + target.getName() + " に訓練かかしを無料配布しました（origin: " + origin + "）");
        }
        return true;
    }

    /**
     * Live-inventory dummy origins (ownership union source 2): storage + offhand + cursor +
     * ender chest, recursing into shulker/bundle contents. Items without an origin key use the
     * owner-scoped {@code legacy-item:<ownerUuid>:<slot>:<fingerprint>} identity, where the
     * fingerprint is the SHA-256 of the serialized item bytes (computed lazily, only for dummy
     * items missing an origin key).
     */
    public Set<String> scanInventoryDummyOrigins(Player player) {
        Set<String> out = new LinkedHashSet<>();
        if (player == null) {
            return out;
        }
        UUID ownerId = player.getUniqueId();
        try {
            ItemStack[] storage = player.getInventory().getStorageContents();
            for (int slot = 0; slot < storage.length; slot++) {
                collectDummyOrigins(storage[slot], ownerId, slot, out, 0);
            }
            collectDummyOrigins(player.getInventory().getItemInOffHand(), ownerId, 40, out, 0);
            collectDummyOrigins(player.getItemOnCursor(), ownerId, -1, out, 0);
            ItemStack[] ender = player.getEnderChest().getContents();
            for (int slot = 0; slot < ender.length; slot++) {
                collectDummyOrigins(ender[slot], ownerId, 100 + slot, out, 0);
            }
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().warning("dummy inventory origin scan failed: " + ex.getMessage());
            }
        }
        return out;
    }

    private void collectDummyOrigins(
            ItemStack stack, UUID ownerId, int slotIndex, Set<String> out, int depth) {
        if (stack == null || depth > 4) {
            return;
        }
        if (isDummyItem(stack)) {
            String origin = dummyOriginId(stack);
            out.add(
                    origin.isBlank()
                            ? legacyItemOrigin(ownerId, slotIndex, dummyItemFingerprint(stack))
                            : origin);
        }
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        if (meta instanceof BlockStateMeta blockStateMeta
                && blockStateMeta.getBlockState() instanceof org.bukkit.block.Container container) {
            ItemStack[] contents = container.getInventory().getContents();
            for (int i = 0; i < contents.length; i++) {
                collectDummyOrigins(contents[i], ownerId, i, out, depth + 1);
            }
        } else if (meta instanceof BundleMeta bundleMeta) {
            List<ItemStack> items = bundleMeta.getItems();
            for (int i = 0; i < items.size(); i++) {
                collectDummyOrigins(items.get(i), ownerId, i, out, depth + 1);
            }
        }
    }

    public boolean isDummyItem(ItemStack stack) {
        if (stack == null || stack.getType() != Material.ARMOR_STAND || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null
                && meta.getPersistentDataContainer().has(itemKey, PersistentDataType.BYTE);
    }

    public boolean isDummy(Entity entity) {
        return entity instanceof ArmorStand stand
                && (stand.getScoreboardTags().contains(TAG_DUMMY)
                        || stand.getPersistentDataContainer().has(ownerKey, PersistentDataType.STRING));
    }

    public boolean isStudioDummy(Entity entity) {
        return entity instanceof ArmorStand stand
                && stand.getScoreboardTags().contains(TAG_STUDIO_DUMMY);
    }

    public ArmorStand spawnStudioDummy(Player player, Location spawnLoc) {
        if (player == null || spawnLoc == null || spawnLoc.getWorld() == null) {
            return null;
        }
        ArmorStand stand =
                spawnLoc.getWorld()
                        .spawn(
                                spawnLoc,
                                ArmorStand.class,
                                created -> {
                                    created.setPersistent(false);
                                    created.setBasePlate(true);
                                    created.setArms(true);
                                    created.setGravity(false);
                                    created.setCanPickupItems(false);
                                    created.addScoreboardTag(TAG_DUMMY);
                                    created.addScoreboardTag(TAG_STUDIO_DUMMY);
                                    created.getEquipment().setHelmet(new ItemStack(Material.HAY_BLOCK));
                                    created.getEquipment()
                                            .setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
                                    AttributeInstance maxHp = created.getAttribute(Attribute.MAX_HEALTH);
                                    if (maxHp != null) {
                                        maxHp.setBaseValue(1024.0);
                                    }
                                    created.setHealth(1024.0);
                                    created.setCustomNameVisible(true);
                                    PersistentDataContainer pdc = created.getPersistentDataContainer();
                                    pdc.set(
                                            ownerKey,
                                            PersistentDataType.STRING,
                                            player.getUniqueId().toString());
                                    pdc.set(
                                            profileKey,
                                            PersistentDataType.STRING,
                                            DummyProfile.NORMAL.id());
                                });
        DummyState state =
                new DummyState(player.getUniqueId(), DummyProfile.NORMAL, new TrainingDummyMetrics(), true);
        dummies.put(stand.getUniqueId(), state);
        lastDummyByPlayer.put(player.getUniqueId(), stand.getUniqueId());
        updateHologram(stand, state, System.currentTimeMillis());
        return stand;
    }

    public void removeStudioDummy(UUID dummyId) {
        if (dummyId == null) {
            return;
        }
        dummies.remove(dummyId);
        lastDummyByPlayer.entrySet().removeIf(entry -> dummyId.equals(entry.getValue()));
        Entity entity = plugin.getServer().getEntity(dummyId);
        if (entity != null && entity.isValid()) {
            entity.remove();
        }
    }

    public void removeAllStudioDummies() {
        for (Iterator<Map.Entry<UUID, DummyState>> it = dummies.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, DummyState> entry = it.next();
            if (entry.getValue().studio()) {
                UUID dummyId = entry.getKey();
                it.remove();
                lastDummyByPlayer.entrySet().removeIf(e -> dummyId.equals(e.getValue()));
                Entity entity = plugin.getServer().getEntity(dummyId);
                if (entity != null && entity.isValid()) {
                    entity.remove();
                }
            }
        }
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (isStudioDummy(entity)) {
                    dummies.remove(entity.getUniqueId());
                    entity.remove();
                }
            }
        }
    }

    public void recordReaction(LivingEntity target) {
        if (!(target instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        DummyState state = ensureTracked(stand);
        long now = System.currentTimeMillis();
        state.metrics().recordReaction(now);
        updateHologram(stand, state, now);
    }

    /**
     * B-257 (B222-D184): protected dummy-placement worlds ({@code fugu_raid*} raid instances and
     * the hunt arena, matching the restricted-world convention used by other Fugu modules).
     * Unknown/blank world names fail closed ({@code true}) so an unverifiable spawn location is
     * never treated as ground.
     */
    static boolean isProtectedDummyWorld(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        String normalized = worldName.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("fugu_raid") || normalized.equals("fugu_hunt_arena");
    }

    /**
     * Boundary gate for dummy placement: the player and the spawn location must be in the same,
     * known, non-protected world. Checked at event entry and again immediately before spawn /
     * consumption (B-257 §2).
     */
    static boolean isDummyPlacementAllowed(String playerWorldName, String spawnWorldName) {
        if (playerWorldName == null || spawnWorldName == null) {
            return false;
        }
        if (!playerWorldName.equals(spawnWorldName)) {
            return false;
        }
        return !isProtectedDummyWorld(spawnWorldName);
    }

    /**
     * Exactly-once compensation guard for one placement attempt (B-257/B222-D184): the held
     * dummy item may be returned only after its consumption was confirmed, and at most once.
     * An attempt that never consumed returns nothing (no duplicate-item exploit).
     */
    static final class DummyPlacementConsumption {
        private boolean consumed;
        private boolean compensated;

        void markConsumed() {
            consumed = true;
        }

        boolean isConsumed() {
            return consumed;
        }

        boolean isCompensated() {
            return compensated;
        }

        boolean compensateOnce(Runnable returnItem) {
            if (!consumed || compensated) {
                return false;
            }
            compensated = true;
            if (returnItem != null) {
                returnItem.run();
            }
            return true;
        }
    }

    /**
     * Placement (B-238 design §2.1): the ledger {@code PLACING} row is inserted on the async
     * worker first (backfill gate + pending/cap checks enforced there), then the stand is
     * spawned on the main thread and the held item is consumed in <em>all</em> game modes
     * (creative exemption removed), and only after the inventory save confirmation is the row
     * promoted to {@code ACTIVE}. Any unresolved ambiguity keeps the {@code PLACING} row and
     * fails closed for later purchases.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND && event.getHand() != EquipmentSlot.OFF_HAND) {
            return;
        }
        ItemStack stack = event.getItem();
        if (!isDummyItem(stack)) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (CombatEnchantGuard.hasBindingOrVanishingCurse(stack)) {
            player.sendMessage("§c呪い付きの訓練かかしは設置できません");
            return;
        }
        boolean needsSnapshot = shouldSnapshotDummyItem(stack);
        byte[] snapshotBytes = needsSnapshot ? serializeSnapshotIfNeeded(stack) : null;
        if (needsSnapshot && (snapshotBytes == null || snapshotBytes.length == 0)) {
            player.sendMessage("§cエンチャント付き訓練かかしの保存に失敗したため設置を中止しました");
            return;
        }
        Location spawnLoc =
                event.getClickedBlock()
                        .getRelative(event.getBlockFace())
                        .getLocation()
                        .add(0.5, 0.0, 0.5);
        spawnLoc.setYaw((player.getLocation().getYaw() + 180.0f) % 360.0f);
        spawnLoc.setPitch(0.0f);

        // B-257 (B222-D184): boundary check FIRST, before any ledger row, spawn or item
        // consumption. Protected worlds (fugu_raid* / hunt arena) and unknown/cross-world
        // spawns are refused here; the async path re-checks again immediately before the
        // consumption point so a world change in between cannot slip through.
        String spawnWorldName = spawnLoc.getWorld() == null ? null : spawnLoc.getWorld().getName();
        String playerWorldName =
                player.getWorld() == null ? null : player.getWorld().getName();
        if (!isDummyPlacementAllowed(playerWorldName, spawnWorldName)) {
            player.sendMessage("§c保護区域では訓練かかしを設置できません");
            return;
        }

        String itemOrigin = dummyOriginId(stack);
        int handSlot = event.getHand() == EquipmentSlot.OFF_HAND ? 40 : player.getInventory().getHeldItemSlot();
        UUID ownerId = player.getUniqueId();
        String origin =
                !itemOrigin.isBlank()
                        ? itemOrigin
                        : legacyItemOrigin(ownerId, handSlot, dummyItemFingerprint(stack));
        EquipmentSlot hand = event.getHand();
        final byte[] snapshotFinal = snapshotBytes;
        final String originFinal = origin;

        if (placementStore == null) {
            // No placement ledger: fail closed. Never spawn without a PLACING row (the legacy
            // degraded synchronous placement bypassed backfill/cap gates and lost origin proof).
            player.sendMessage("§c設置台帳が利用できないため訓練かかしを設置できません");
            return;
        }
        if (!placementInFlightOwners.add(ownerId)) {
            player.sendMessage("§e訓練かかしの設置処理中です。少し待ってから再試行してください");
            return;
        }
        String provisionalId = UUID.randomUUID().toString();
        TrainingDummyPlacementStore.PlacementDraft draft =
                new TrainingDummyPlacementStore.PlacementDraft(
                        provisionalId,
                        ownerId,
                        originFinal,
                        spawnLoc.getWorld() == null ? "" : spawnLoc.getWorld().getName(),
                        spawnLoc.getX(),
                        spawnLoc.getY(),
                        spawnLoc.getZ(),
                        DummyProfile.NORMAL.id());
        placementStore
                .beginPlacingAsync(draft)
                .whenComplete(
                        (ok, err) ->
                                runOnMainService(
                                        () -> {
                                            if (err != null || !Boolean.TRUE.equals(ok)) {
                                                placementInFlightOwners.remove(ownerId);
                                                Player now = Bukkit.getPlayer(ownerId);
                                                if (now != null && now.isOnline()) {
                                                    now.sendMessage(
                                                            "§c訓練かかしを設置できません（設置上限2体・台帳確認中・バックフィル未完了のいずれかです）");
                                                }
                                                return;
                                            }
                                            Player now = Bukkit.getPlayer(ownerId);
                                            ItemStack handNow = now == null ? null : currentHandItem(now, hand);
                                            String handOrigin = handNow == null ? "" : dummyOriginId(handNow);
                                            if (now == null
                                                    || !now.isOnline()
                                                    || handNow == null
                                                    || !isDummyItem(handNow)
                                                    || (!handOrigin.isBlank() && !handOrigin.equals(originFinal))) {
                                                placementStore.deletePlacingAsync(provisionalId, ownerId);
                                                placementInFlightOwners.remove(ownerId);
                                                if (now != null && now.isOnline()) {
                                                    now.sendMessage("§c設置対象の訓練かかしが手元にありません");
                                                }
                                                return;
                                            }
                                            // B-257 (B222-D184): re-validate the boundary immediately
                                            // before spawn/consumption. The player may have changed
                                            // world while the ledger row was being created; nothing
                                            // has been consumed yet, so abort without compensating
                                            // (never return an unconsumed item).
                                            String nowWorldName =
                                                    now.getWorld() == null ? null : now.getWorld().getName();
                                            String spawnWorldNameNow =
                                                    spawnLoc.getWorld() == null
                                                            ? null
                                                            : spawnLoc.getWorld().getName();
                                            if (!isDummyPlacementAllowed(nowWorldName, spawnWorldNameNow)) {
                                                placementStore.deletePlacingAsync(provisionalId, ownerId);
                                                placementInFlightOwners.remove(ownerId);
                                                now.sendMessage("§c保護区域では訓練かかしを設置できません");
                                                return;
                                            }
                                            ItemStack consumedTemplate = handNow.clone();
                                            consumedTemplate.setAmount(1);
                                            DummyPlacementConsumption consumption =
                                                    new DummyPlacementConsumption();
                                            ArmorStand stand = null;
                                            boolean inFlightReleased = false;
                                            try {
                                                stand =
                                                        spawnDummyStand(
                                                                spawnLoc, ownerId, originFinal, snapshotFinal);
                                                consumeOneFromHand(now, hand);
                                                consumption.markConsumed();
                                                placementInFlightOwners.remove(ownerId);
                                                inFlightReleased = true;
                                            now.playSound(spawnLoc, Sound.ENTITY_ARMOR_STAND_PLACE, 1.0f, 1.0f);
                                            now.sendMessage(
                                                    "§a訓練かかしを設置しました（シフト左でモード切替 / シフト右で回収）");
                                            // Persist the consumed inventory slot BEFORE comparing
                                            // the .dat image: a save failure leaves the PLACING row
                                            // held (fail-closed), never promoted on stale evidence.
                                            boolean saved = true;
                                            try {
                                                now.saveData();
                                            } catch (RuntimeException saveEx) {
                                                saved = false;
                                                if (plugin != null) {
                                                    plugin.getLogger()
                                                            .warning(
                                                                    "training dummy placement saveData failed (entity="
                                                                            + stand.getUniqueId()
                                                                            + ", origin="
                                                                            + originFinal
                                                                            + "): "
                                                                            + saveEx.getMessage()
                                                                            + "; PLACING held unresolved");
                                                }
                                            }
                                            // Flush the world chunk to disk BEFORE the independent
                                            // entities-MCA read-back: live spawn alone is not proof.
                                            boolean worldSaved = true;
                                            World spawnWorld = spawnLoc.getWorld();
                                            try {
                                                if (spawnWorld == null) {
                                                    worldSaved = false;
                                                } else {
                                                    spawnWorld.save();
                                                }
                                            } catch (RuntimeException saveEx) {
                                                worldSaved = false;
                                                if (plugin != null) {
                                                    plugin.getLogger()
                                                            .warning(
                                                                    "training dummy placement world.save failed (entity="
                                                                            + stand.getUniqueId()
                                                                            + "): "
                                                                            + saveEx.getMessage()
                                                                            + "; PLACING held unresolved");
                                                }
                                            }
                                            if (saved && worldSaved) {
                                                confirmPlacementActivation(
                                                        provisionalId,
                                                        stand.getUniqueId(),
                                                        ownerId,
                                                        originFinal,
                                                        worldFolderPath(spawnWorld),
                                                        spawnLoc.getBlockX() >> 4,
                                                        spawnLoc.getBlockZ() >> 4);
                                            }
                                            } catch (RuntimeException ex) {
                                                // B-257 (B222-D184): an unexpected interruption after the
                                                // spawn/consumption point unwinds exactly once: remove the
                                                // stand, return the consumed item a single time, and drop
                                                // the PLACING row. If consumption never happened, nothing
                                                // is returned (no duplication). saveData/world.save failures
                                                // above do NOT reach this catch: they keep the B-238
                                                // PLACING-held semantics and are not compensated here.
                                                if (!inFlightReleased) {
                                                    placementInFlightOwners.remove(ownerId);
                                                }
                                                final ArmorStand spawnedStand = stand;
                                                boolean compensated =
                                                        consumption.compensateOnce(
                                                                () -> {
                                                                    if (spawnedStand != null) {
                                                                        try {
                                                                            if (spawnedStand.isValid()) {
                                                                                spawnedStand.remove();
                                                                            }
                                                                        } catch (RuntimeException ignored) {
                                                                            // Best-effort unwind only.
                                                                        }
                                                                    }
                                                                    try {
                                                                        now.getInventory()
                                                                                .addItem(consumedTemplate.clone());
                                                                    } catch (RuntimeException addEx) {
                                                                        if (plugin != null) {
                                                                            plugin.getLogger()
                                                                                    .warning(
                                                                                            "training dummy compensation addItem failed (origin="
                                                                                                    + originFinal
                                                                                                    + "): "
                                                                                                    + addEx.getMessage());
                                                                        }
                                                                    }
                                                                });
                                                if (!compensated && spawnedStand != null) {
                                                    try {
                                                        if (spawnedStand.isValid()) {
                                                            spawnedStand.remove();
                                                        }
                                                    } catch (RuntimeException ignored) {
                                                        // Best-effort unwind only.
                                                    }
                                                }
                                                placementStore.deletePlacingAsync(provisionalId, ownerId);
                                                if (plugin != null) {
                                                    plugin.getLogger()
                                                            .warning(
                                                                    "training dummy placement interrupted (origin="
                                                                            + originFinal
                                                                            + ", consumed="
                                                                            + consumption.isConsumed()
                                                                            + ", compensatedOnce="
                                                                            + compensated
                                                                            + "): "
                                                                            + ex.getMessage());
                                                }
                                                try {
                                                    now.sendMessage(
                                                            compensated
                                                                    ? "§c設置に失敗したため訓練かかしを返却しました"
                                                                    : "§c訓練かかしの設置に失敗しました");
                                                } catch (RuntimeException ignored) {
                                                    // Player already unreachable; nothing more to compensate.
                                                }
                                            }
                                        }));
    }

    private ArmorStand spawnDummyStand(
            Location spawnLoc, UUID ownerId, String originId, byte[] snapshotBytes) {
        ArmorStand stand =
                spawnLoc.getWorld()
                        .spawn(
                                spawnLoc,
                                ArmorStand.class,
                                created -> {
                                    created.setBasePlate(true);
                                    created.setArms(true);
                                    created.setGravity(false);
                                    created.setCanPickupItems(false);
                                    created.addScoreboardTag(TAG_DUMMY);
                                    created.getEquipment().setHelmet(new ItemStack(Material.HAY_BLOCK));
                                    created.getEquipment()
                                            .setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
                                    AttributeInstance maxHp = created.getAttribute(Attribute.MAX_HEALTH);
                                    if (maxHp != null) {
                                        maxHp.setBaseValue(1024.0);
                                    }
                                    created.setHealth(1024.0);
                                    created.setCustomNameVisible(true);
                                    PersistentDataContainer pdc = created.getPersistentDataContainer();
                                    pdc.set(ownerKey, PersistentDataType.STRING, ownerId.toString());
                                    pdc.set(profileKey, PersistentDataType.STRING, DummyProfile.NORMAL.id());
                                    if (originId != null && !originId.isBlank()) {
                                        pdc.set(originKey, PersistentDataType.STRING, originId);
                                    }
                                    if (snapshotBytes != null && snapshotBytes.length > 0 && snapshotKey != null) {
                                        pdc.set(snapshotKey, PersistentDataType.BYTE_ARRAY, snapshotBytes);
                                    }
                                });
        DummyState state =
                new DummyState(ownerId, DummyProfile.NORMAL, new TrainingDummyMetrics(), false, originId);
        dummies.put(stand.getUniqueId(), state);
        lastDummyByPlayer.put(ownerId, stand.getUniqueId());
        updateHologram(stand, state, System.currentTimeMillis());
        return stand;
    }

    /**
     * Promotes {@code PLACING -> ACTIVE} only when the spawned entity UUID is independently
     * present in the saved entities MCA on disk (retrying with bounded non-blocking backoff for
     * async Moonrise chunk flushes). ABSENT/UNKNOWN/exception holds fail-closed.
     */
    CompletableFuture<Boolean> activatePlacingAfterDiskProof(
            String provisionalId,
            UUID entityUuid,
            UUID ownerId,
            String originId,
            Path worldFolder,
            int chunkX,
            int chunkZ) {
        return awaitDiskEntityPresenceAsync(
                        worldFolder, chunkX, chunkZ, entityUuid, EntityDiskPresence.PRESENT)
                .thenCompose(
                        presence -> {
                            if (presence == EntityDiskPresence.PRESENT) {
                                return placementStore.activatePlacingAsync(
                                        provisionalId, entityUuid, ownerId);
                            }
                            if (plugin != null) {
                                plugin.getLogger()
                                        .warning(
                                                "training dummy PLACING held unresolved (entity="
                                                        + entityUuid
                                                        + ", origin="
                                                        + originId
                                                        + ", disk="
                                                        + presence
                                                        + "); entities MCA disk proof not established");
                            }
                            return CompletableFuture.completedFuture(false);
                        })
                .exceptionally(
                        err -> {
                            if (plugin != null) {
                                plugin.getLogger()
                                        .warning(
                                                "training dummy PLACING held unresolved (entity="
                                                        + entityUuid
                                                        + ", origin="
                                                        + originId
                                                        + ", disk="
                                                        + EntityDiskPresence.UNKNOWN
                                                        + "); entities MCA disk proof failed: "
                                                        + err.getMessage());
                            }
                            return false;
                        });
    }

    /**
     * Deletes the {@code REMOVING} row only when the entity UUID is independently absent from
     * the saved entities MCA on disk (retrying with bounded non-blocking backoff for async
     * Moonrise chunk flushes). Still-present/UNKNOWN/exception holds fail-closed.
     */
    CompletableFuture<Boolean> completeRemovingAfterDiskProof(
            String entityUuidString,
            UUID entityUuid,
            String originId,
            UUID ownerId,
            Path worldFolder,
            int chunkX,
            int chunkZ) {
        return awaitDiskEntityPresenceAsync(
                        worldFolder, chunkX, chunkZ, entityUuid, EntityDiskPresence.ABSENT)
                .thenCompose(
                        presence -> {
                            if (presence == EntityDiskPresence.ABSENT) {
                                return placementStore.completeRemovingAsync(
                                        entityUuidString, originId, ownerId);
                            }
                            if (plugin != null) {
                                plugin.getLogger()
                                        .warning(
                                                "training dummy REMOVING held unresolved (entity="
                                                        + entityUuid
                                                        + ", origin="
                                                        + originId
                                                        + ", disk="
                                                        + presence
                                                        + "); entities MCA still holds the entity or is unreadable");
                            }
                            return CompletableFuture.completedFuture(false);
                        })
                .exceptionally(
                        err -> {
                            if (plugin != null) {
                                plugin.getLogger()
                                        .warning(
                                                "training dummy REMOVING held unresolved (entity="
                                                        + entityUuid
                                                        + ", origin="
                                                        + originId
                                                        + ", disk="
                                                        + EntityDiskPresence.UNKNOWN
                                                        + "); entities MCA disk proof failed: "
                                                        + err.getMessage());
                            }
                            return false;
                        });
    }

    /**
     * Polls {@link #diskEntityPresenceAsync} asynchronously with bounded backoff until
     * {@code expected} is independently confirmed on disk or all retry delays are exhausted.
     */
    private CompletableFuture<EntityDiskPresence> awaitDiskEntityPresenceAsync(
            Path worldFolder,
            int chunkX,
            int chunkZ,
            UUID entityUuid,
            EntityDiskPresence expected) {
        long[] delays = diskProofRetryDelaysMs;
        return pollDiskEntityPresenceAsync(
                worldFolder, chunkX, chunkZ, entityUuid, expected, delays, 0);
    }

    private CompletableFuture<EntityDiskPresence> pollDiskEntityPresenceAsync(
            Path worldFolder,
            int chunkX,
            int chunkZ,
            UUID entityUuid,
            EntityDiskPresence expected,
            long[] delays,
            int attemptIndex) {
        return diskEntityPresenceAsync(worldFolder, chunkX, chunkZ, entityUuid)
                .handle(
                        (disk, err) ->
                                err == null && disk != null ? disk : EntityDiskPresence.UNKNOWN)
                .thenCompose(
                        presence -> {
                            if (presence == expected || attemptIndex >= delays.length) {
                                return CompletableFuture.completedFuture(presence);
                            }
                            long delayMs = delays[attemptIndex];
                            if (delayMs <= 0L) {
                                return pollDiskEntityPresenceAsync(
                                        worldFolder,
                                        chunkX,
                                        chunkZ,
                                        entityUuid,
                                        expected,
                                        delays,
                                        attemptIndex + 1);
                            }
                            Executor delayedExecutor =
                                    CompletableFuture.delayedExecutor(
                                            delayMs, TimeUnit.MILLISECONDS);
                            return CompletableFuture.runAsync(() -> {}, delayedExecutor)
                                    .thenCompose(
                                            ignored ->
                                                    pollDiskEntityPresenceAsync(
                                                            worldFolder,
                                                            chunkX,
                                                            chunkZ,
                                                            entityUuid,
                                                            expected,
                                                            delays,
                                                            attemptIndex + 1));
                        });
    }

    private void confirmPlacementActivation(
            String provisionalId,
            UUID entityUuid,
            UUID ownerId,
            String originId,
            Path worldFolder,
            int chunkX,
            int chunkZ) {
        inventoryOriginPresence(ownerId, originId)
                .whenComplete(
                        (presence, err) -> {
                            // Only a readable .dat proving the consumed origin is gone may
                            // promote PLACING -> ACTIVE, and only together with the independent
                            // entities-MCA disk proof. READER_ABSENT/UNKNOWN/PRESENT all hold.
                            if (presence == InventoryPresence.ABSENT) {
                                activatePlacingAfterDiskProof(
                                        provisionalId, entityUuid, ownerId, originId, worldFolder, chunkX, chunkZ);
                                return;
                            }
                            if (plugin != null) {
                                plugin.getLogger()
                                        .warning(
                                                "training dummy PLACING held unresolved (entity="
                                                        + entityUuid
                                                        + ", origin="
                                                        + originId
                                                        + ", presence="
                                                        + presence
                                                        + "); purchase gate stays fail-closed until resolved");
                            }
                        });
    }

    private static ItemStack currentHandItem(Player player, EquipmentSlot hand) {
        return hand == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
    }

    private static void consumeOneFromHand(Player player, EquipmentSlot hand) {
        ItemStack current = currentHandItem(player, hand);
        if (current == null || current.getType().isAir()) {
            return;
        }
        ItemStack next = current.getAmount() <= 1 ? null : current.clone();
        if (next != null) {
            next.setAmount(current.getAmount() - 1);
        }
        if (hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(next);
        } else {
            player.getInventory().setItemInMainHand(next);
        }
    }

    /**
     * Checks whether {@code originId} is still present in the owner's authoritative inventory
     * .dat image. {@code READER_ABSENT} (snapshot SPI not registered) and {@code UNKNOWN}
     * (unreadable image) are both unproven evidence: every caller must fail closed and hold the
     * pending ledger row instead of falling back to promotion/completion.
     */
    private CompletableFuture<InventoryPresence> inventoryOriginPresence(UUID ownerId, String originId) {
        PlayerdataSnapshotReader reader = null;
        try {
            var rsp = Bukkit.getServicesManager().getRegistration(PlayerdataSnapshotReader.class);
            reader = rsp == null ? null : rsp.getProvider();
        } catch (RuntimeException | LinkageError ignored) {
            reader = null;
        }
        if (reader == null) {
            return CompletableFuture.completedFuture(InventoryPresence.READER_ABSENT);
        }
        CompletableFuture<PlayerdataSnapshotReader.PlayerdataSnapshot> future;
        try {
            future = reader.readAuthoritativeSnapshotAsync(ownerId);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(InventoryPresence.UNKNOWN);
        }
        if (future == null) {
            return CompletableFuture.completedFuture(InventoryPresence.UNKNOWN);
        }
        return future
                .thenApply(
                        snapshot -> {
                            if (snapshot == null || !snapshot.isReadable()) {
                                return InventoryPresence.UNKNOWN;
                            }
                            boolean present =
                                    snapshot.inventoryStringPdcBySlotKey().values().contains(originId);
                            return present ? InventoryPresence.PRESENT : InventoryPresence.ABSENT;
                        })
                .exceptionally(err -> InventoryPresence.UNKNOWN);
    }

    // -------------------------------------------------------------------------------------------------
    // World-entity disk proof (design §2.1): a ledger transition is durable only when BOTH the
    // player .dat proof and an independent entities/*.mca read-back agree. Live spawn/remove or
    // saveData() completion alone never proves durability.
    // -------------------------------------------------------------------------------------------------

    /** Activation gate: disk entity PRESENT plus inventory origin ABSENT (consumed item saved). */
    static boolean mayActivatePlacing(EntityDiskPresence disk, InventoryPresence inventory) {
        return disk == EntityDiskPresence.PRESENT && inventory == InventoryPresence.ABSENT;
    }

    /** Removal gate: successful save plus disk entity ABSENT plus returned origin PRESENT in .dat. */
    static boolean mayCompleteRemoving(
            boolean saved, EntityDiskPresence disk, InventoryPresence inventory) {
        return saved && disk == EntityDiskPresence.ABSENT && inventory == InventoryPresence.PRESENT;
    }

    /** Verifier-seam activation gate used by tests; any verifier failure holds fail-closed. */
    static boolean mayActivatePlacing(
            EntityMcaPresenceVerifier verifier,
            Path worldFolder,
            int chunkX,
            int chunkZ,
            UUID entityUuid,
            InventoryPresence inventory) {
        return inventory == InventoryPresence.ABSENT
                && diskPresenceOf(verifier, worldFolder, chunkX, chunkZ, entityUuid)
                        == EntityDiskPresence.PRESENT;
    }

    /** Verifier-seam removal gate used by tests; any verifier failure holds fail-closed. */
    static boolean mayCompleteRemoving(
            EntityMcaPresenceVerifier verifier,
            Path worldFolder,
            int chunkX,
            int chunkZ,
            UUID entityUuid,
            boolean saved,
            InventoryPresence inventory) {
        return saved
                && inventory == InventoryPresence.PRESENT
                && diskPresenceOf(verifier, worldFolder, chunkX, chunkZ, entityUuid)
                        == EntityDiskPresence.ABSENT;
    }

    private static EntityDiskPresence diskPresenceOf(
            EntityMcaPresenceVerifier verifier,
            Path worldFolder,
            int chunkX,
            int chunkZ,
            UUID entityUuid) {
        if (verifier == null) {
            return EntityDiskPresence.UNKNOWN;
        }
        try {
            EntityDiskPresence presence = verifier.verify(worldFolder, chunkX, chunkZ, entityUuid);
            return presence == null ? EntityDiskPresence.UNKNOWN : presence;
        } catch (RuntimeException | LinkageError ex) {
            return EntityDiskPresence.UNKNOWN;
        }
    }

    /** Async disk verify (file IO off the main thread); any failure resolves to UNKNOWN. */
    private CompletableFuture<EntityDiskPresence> diskEntityPresenceAsync(
            Path worldFolder, int chunkX, int chunkZ, UUID entityUuid) {
        EntityMcaPresenceVerifier verifier = entityMcaPresenceVerifier;
        return CompletableFuture.supplyAsync(
                        () -> diskPresenceOf(verifier, worldFolder, chunkX, chunkZ, entityUuid))
                .exceptionally(err -> EntityDiskPresence.UNKNOWN);
    }

    private static Path worldFolderPath(World world) {
        if (world == null) {
            return null;
        }
        try {
            java.io.File folder = world.getWorldFolder();
            return folder == null ? null : folder.toPath();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * Independently reads the target chunk sector of {@code <world>/entities/r.<rx>.<rz>.mca}
     * from disk and reports whether {@code entityUuid} is present in its saved Entities list.
     * A missing region file or unallocated chunk sector is {@code ABSENT}; any I/O, decompression
     * or NBT failure is {@code UNKNOWN} (unreadable, fail-closed).
     */
    static EntityDiskPresence verifyEntityInMcaOnDisk(
            Path worldFolder, int chunkX, int chunkZ, UUID entityUuid) {
        if (worldFolder == null || entityUuid == null) {
            return EntityDiskPresence.UNKNOWN;
        }
        int regionX = chunkX >> 5;
        int regionZ = chunkZ >> 5;
        Path file = worldFolder.resolve("entities").resolve("r." + regionX + "." + regionZ + ".mca");
        if (!Files.isRegularFile(file)) {
            return EntityDiskPresence.ABSENT;
        }
        try {
            if (Files.size(file) > MAX_ENTITY_REGION_BYTES) {
                return EntityDiskPresence.UNKNOWN;
            }
        } catch (IOException ex) {
            return EntityDiskPresence.UNKNOWN;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long length = raf.length();
            if (length < 4096L || length > MAX_ENTITY_REGION_BYTES) {
                return EntityDiskPresence.UNKNOWN;
            }
            int index = (chunkX & 31) + (chunkZ & 31) * 32;
            raf.seek((long) index * 4L);
            int location = raf.readInt();
            int sectorOffset = (location >>> 8) & 0xFF_FFFF;
            if (sectorOffset == 0) {
                return EntityDiskPresence.ABSENT;
            }
            long chunkStart = (long) sectorOffset * 4096L;
            if (chunkStart + 5L > length) {
                return EntityDiskPresence.UNKNOWN;
            }
            raf.seek(chunkStart);
            int payloadLength = raf.readInt();
            if (payloadLength < 1
                    || payloadLength - 1L > MAX_DECOMPRESSED_CHUNK_BYTES
                    || chunkStart + 4L + payloadLength > length) {
                return EntityDiskPresence.UNKNOWN;
            }
            int compression = raf.readUnsignedByte();
            byte[] compressed = new byte[payloadLength - 1];
            raf.readFully(compressed);
            byte[] nbt = decompressChunk(compression, compressed);
            if (nbt == null) {
                return EntityDiskPresence.UNKNOWN;
            }
            return nbtBytesPresence(nbt, entityUuid);
        } catch (IOException | RuntimeException ex) {
            return EntityDiskPresence.UNKNOWN;
        }
    }

    /** Pure in-memory variant of the disk verifier (whole region-file bytes), used by unit tests. */
    static EntityDiskPresence mcaBytesPresence(
            byte[] mcaBytes, int chunkX, int chunkZ, UUID entityUuid) {
        if (mcaBytes == null || entityUuid == null) {
            return EntityDiskPresence.UNKNOWN;
        }
        if (mcaBytes.length < 4096 || mcaBytes.length > MAX_ENTITY_REGION_BYTES) {
            return EntityDiskPresence.UNKNOWN;
        }
        int index = (chunkX & 31) + (chunkZ & 31) * 32;
        int locOff = index * 4;
        int location =
                ((mcaBytes[locOff] & 0xFF) << 24)
                        | ((mcaBytes[locOff + 1] & 0xFF) << 16)
                        | ((mcaBytes[locOff + 2] & 0xFF) << 8)
                        | (mcaBytes[locOff + 3] & 0xFF);
        int sectorOffset = (location >>> 8) & 0xFF_FFFF;
        if (sectorOffset == 0) {
            return EntityDiskPresence.ABSENT;
        }
        long chunkStart = (long) sectorOffset * 4096L;
        if (chunkStart + 5L > mcaBytes.length) {
            return EntityDiskPresence.UNKNOWN;
        }
        int start = (int) chunkStart;
        int payloadLength =
                ((mcaBytes[start] & 0xFF) << 24)
                        | ((mcaBytes[start + 1] & 0xFF) << 16)
                        | ((mcaBytes[start + 2] & 0xFF) << 8)
                        | (mcaBytes[start + 3] & 0xFF);
        if (payloadLength < 1
                || payloadLength - 1L > MAX_DECOMPRESSED_CHUNK_BYTES
                || chunkStart + 4L + payloadLength > mcaBytes.length) {
            return EntityDiskPresence.UNKNOWN;
        }
        int compression = mcaBytes[start + 4] & 0xFF;
        byte[] compressed = new byte[payloadLength - 1];
        System.arraycopy(mcaBytes, start + 5, compressed, 0, compressed.length);
        try {
            byte[] nbt = decompressChunk(compression, compressed);
            return nbt == null ? EntityDiskPresence.UNKNOWN : nbtBytesPresence(nbt, entityUuid);
        } catch (IOException | RuntimeException ex) {
            return EntityDiskPresence.UNKNOWN;
        }
    }

    /**
     * Reads {@code in} fully but refuses to materialize more than {@code maxBytes}: the first byte
     * past the cap throws instead of growing memory (zip-bomb / corrupt-chunk guard). Callers map
     * the failure to UNKNOWN (fail-closed).
     */
    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buffer = new byte[8192];
        long total = 0L;
        int read;
        while ((read = in.read(buffer)) >= 0) {
            total += read;
            if (total > maxBytes) {
                throw new IOException(
                        "chunk exceeds decompressed size cap (" + maxBytes + " bytes)");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static byte[] decompressChunk(int compression, byte[] data) throws IOException {
        if (data == null || data.length > MAX_DECOMPRESSED_CHUNK_BYTES) {
            return null;
        }
        InputStream input;
        switch (compression) {
            case 1 -> input = new GZIPInputStream(new ByteArrayInputStream(data));
            case 2 -> input = new InflaterInputStream(new ByteArrayInputStream(data));
            case 3 -> {
                return data.clone();
            }
            default -> {
                return null;
            }
        }
        try (InputStream in = input) {
            return readBounded(in, MAX_DECOMPRESSED_CHUNK_BYTES);
        }
    }

    /** True when the (decompressed) chunk NBT Entities list contains {@code target}. */
    static boolean nbtBytesContainEntityUuid(byte[] nbtBytes, UUID target) {
        return nbtBytesPresence(nbtBytes, target) == EntityDiskPresence.PRESENT;
    }

    /** Parses chunk NBT and reports entity-UUID presence; malformed input is UNKNOWN, never ABSENT. */
    static EntityDiskPresence nbtBytesPresence(byte[] nbtBytes, UUID target) {
        if (nbtBytes == null || nbtBytes.length == 0 || target == null) {
            return EntityDiskPresence.UNKNOWN;
        }
        try {
            NbtCursor cursor = new NbtCursor(nbtBytes);
            int rootType = cursor.readUByte();
            if (rootType != 10) {
                return EntityDiskPresence.UNKNOWN;
            }
            cursor.readName();
            return parseNbtCompound(cursor, target, false, 0)
                    ? EntityDiskPresence.PRESENT
                    : EntityDiskPresence.ABSENT;
        } catch (RuntimeException ex) {
            return EntityDiskPresence.UNKNOWN;
        }
    }

    private static boolean parseNbtCompound(
            NbtCursor cursor, UUID target, boolean entityCompound, int depth) {
        if (depth > 64) {
            throw new IllegalArgumentException("NBT nesting too deep");
        }
        UUID intArrayUuid = null;
        long uuidMost = 0L;
        long uuidLeast = 0L;
        boolean hasMost = false;
        boolean hasLeast = false;
        while (true) {
            int type = cursor.readUByte();
            if (type == 0) {
                break;
            }
            String name = cursor.readName();
            switch (type) {
                case 11 -> {
                    int len = cursor.readInt();
                    if (len < 0 || len > cursor.remaining() / 4) {
                        throw new IllegalArgumentException("bad int-array length");
                    }
                    int[] values = new int[len];
                    for (int i = 0; i < len; i++) {
                        values[i] = cursor.readInt();
                    }
                    if (entityCompound && "UUID".equals(name) && len == 4) {
                        intArrayUuid =
                                new UUID(
                                        ((long) values[0] << 32) | (values[1] & 0xFFFF_FFFFL),
                                        ((long) values[2] << 32) | (values[3] & 0xFFFF_FFFFL));
                    }
                }
                case 4 -> {
                    long value = cursor.readLong();
                    if (entityCompound && "UUIDMost".equals(name)) {
                        uuidMost = value;
                        hasMost = true;
                    } else if (entityCompound && "UUIDLeast".equals(name)) {
                        uuidLeast = value;
                        hasLeast = true;
                    }
                }
                case 10 -> {
                    if (parseNbtCompound(cursor, target, false, depth + 1)) {
                        return true;
                    }
                }
                case 9 -> {
                    int elementType = cursor.readUByte();
                    int size = cursor.readInt();
                    if (size < 0) {
                        throw new IllegalArgumentException("bad list size");
                    }
                    boolean entitiesList = "Entities".equals(name);
                    for (int i = 0; i < size; i++) {
                        if (elementType == 10) {
                            if (parseNbtCompound(cursor, target, entitiesList, depth + 1)) {
                                return true;
                            }
                        } else {
                            skipNbtPayload(cursor, elementType, depth + 1);
                        }
                    }
                }
                default -> skipNbtPayload(cursor, type, depth + 1);
            }
        }
        if (entityCompound) {
            if (intArrayUuid != null && intArrayUuid.equals(target)) {
                return true;
            }
            if (hasMost && hasLeast && new UUID(uuidMost, uuidLeast).equals(target)) {
                return true;
            }
        }
        return false;
    }

    private static void skipNbtPayload(NbtCursor cursor, int type, int depth) {
        if (depth > 64) {
            throw new IllegalArgumentException("NBT nesting too deep");
        }
        switch (type) {
            case 1 -> cursor.skip(1);
            case 2 -> cursor.skip(2);
            case 3 -> cursor.skip(4);
            case 4 -> cursor.skip(8);
            case 5 -> cursor.skip(4);
            case 6 -> cursor.skip(8);
            case 7 -> {
                int len = cursor.readInt();
                if (len < 0) {
                    throw new IllegalArgumentException("bad byte-array length");
                }
                cursor.skip(len);
            }
            case 8 -> cursor.skip(cursor.readUShort());
            case 9 -> {
                int elementType = cursor.readUByte();
                int size = cursor.readInt();
                if (size < 0) {
                    throw new IllegalArgumentException("bad list size");
                }
                for (int i = 0; i < size; i++) {
                    skipNbtPayload(cursor, elementType, depth + 1);
                }
            }
            case 10 -> {
                while (true) {
                    int inner = cursor.readUByte();
                    if (inner == 0) {
                        break;
                    }
                    cursor.readName();
                    skipNbtPayload(cursor, inner, depth + 1);
                }
            }
            case 11 -> {
                int len = cursor.readInt();
                if (len < 0 || len > cursor.remaining() / 4) {
                    throw new IllegalArgumentException("bad int-array length");
                }
                cursor.skip(len * 4);
            }
            case 12 -> {
                int len = cursor.readInt();
                if (len < 0 || len > cursor.remaining() / 8) {
                    throw new IllegalArgumentException("bad long-array length");
                }
                cursor.skip(len * 8);
            }
            default -> throw new IllegalArgumentException("unknown NBT tag type " + type);
        }
    }

    private static final class NbtCursor {
        private final byte[] data;
        private int pos;

        NbtCursor(byte[] data) {
            this.data = data;
        }

        int remaining() {
            return data.length - pos;
        }

        private void ensure(int count) {
            if (count < 0 || remaining() < count) {
                throw new IllegalArgumentException("truncated NBT");
            }
        }

        int readUByte() {
            ensure(1);
            return data[pos++] & 0xFF;
        }

        int readUShort() {
            ensure(2);
            int value = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return value;
        }

        int readInt() {
            ensure(4);
            int value =
                    ((data[pos] & 0xFF) << 24)
                            | ((data[pos + 1] & 0xFF) << 16)
                            | ((data[pos + 2] & 0xFF) << 8)
                            | (data[pos + 3] & 0xFF);
            pos += 4;
            return value;
        }

        long readLong() {
            ensure(8);
            long value = 0L;
            for (int i = 0; i < 8; i++) {
                value = (value << 8) | (data[pos + i] & 0xFFL);
            }
            pos += 8;
            return value;
        }

        void skip(int count) {
            ensure(count);
            pos += count;
        }

        String readName() {
            int len = readUShort();
            ensure(len);
            String name = new String(data, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return name;
        }
    }

    private void runOnMainService(Runnable task) {
        if (plugin == null || Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            if (plugin.isEnabled()) {
                task.run();
            }
        }
    }

    /**
     * Pickup (B-238 design §2.1): inventory space is confirmed <em>before</em> any ledger change,
     * the row moves {@code ACTIVE -> REMOVING} (still occupying the slot), the stand is removed
     * and the returned item keeps the identical {@code originKey}; the row is deleted only after
     * the returned item is proven in the saved inventory image. Ground drops are forbidden.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractAt(PlayerInteractAtEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (!(event.getRightClicked() instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (!player.isSneaking()) {
            return;
        }
        if (isStudioDummy(stand)) {
            player.sendMessage("§eスタジオかかしは /combat studio exit で撤去されます");
            return;
        }
        DummyState state = ensureTracked(stand);
        if (!isOwnerOrAdmin(player, state.ownerId())) {
            player.sendMessage("§c持ち主のみ回収できます");
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            player.sendMessage("§cインベントリが満杯のため回収できません（1枠以上空けてください）");
            return;
        }
        String entityOrigin = dummyOriginId(stand);
        String origin =
                !entityOrigin.isBlank()
                        ? entityOrigin
                        : (!state.originId().isBlank()
                                ? state.originId()
                                : legacyEntityOrigin(stand.getUniqueId()));
        byte[] snapshot =
                snapshotKey == null
                        ? null
                        : stand.getPersistentDataContainer()
                                .get(snapshotKey, PersistentDataType.BYTE_ARRAY);
        UUID entityUuid = stand.getUniqueId();
        UUID ownerId = player.getUniqueId();
        final String originFinal = origin;
        final byte[] snapshotFinal = snapshot;
        final World pickupWorld = stand.getWorld();
        final Path pickupWorldFolder = worldFolderPath(pickupWorld);
        final int pickupChunkX = stand.getLocation().getBlockX() >> 4;
        final int pickupChunkZ = stand.getLocation().getBlockZ() >> 4;

        if (placementStore == null) {
            // No placement ledger: fail closed. The stand stays put and nothing is returned or
            // dropped on the ground (the legacy degraded path removed the stand untracked).
            player.sendMessage("§c設置台帳が利用できないため回収できません（かかしはそのままです）");
            return;
        }
        UUID ledgerOwnerId = state.ownerId();
        placementStore
                .beginRemovingAsync(entityUuid.toString(), originFinal, ledgerOwnerId)
                .whenComplete(
                        (updated, err) ->
                                runOnMainService(
                                        () -> {
                                            if (err != null || updated == null || updated.isEmpty()) {
                                                player.sendMessage("§c回収状態を確認できませんでした（かかしはそのままです）");
                                                return;
                                            }
                                            Player now = Bukkit.getPlayer(ownerId);
                                            if (now == null
                                                    || !now.isOnline()
                                                    || !stand.isValid()
                                                    || now.getInventory().firstEmpty() == -1) {
                                                placementStore.restoreActiveAsync(
                                                        entityUuid.toString(), originFinal, ledgerOwnerId);
                                                if (now != null && now.isOnline()) {
                                                    now.sendMessage(
                                                            "§cインベントリに空きがないため回収を中止しました");
                                                }
                                                return;
                                            }
                                            dummies.remove(entityUuid);
                                            stand.remove();
                                            ItemStack back =
                                                    stampDummyItemOrigin(
                                                            restoreDummyItem(snapshotFinal), originFinal);
                                            if (!now.getInventory().addItem(back).isEmpty()) {
                                                // Space was confirmed twice; on a raced full
                                                // inventory the REMOVING row stays unresolved
                                                // (admin-resolvable) instead of dropping the item.
                                                if (plugin != null) {
                                                    plugin.getLogger()
                                                            .severe(
                                                                    "training dummy pickup addItem raced full inventory: entity="
                                                                            + entityUuid
                                                                            + " origin="
                                                                            + originFinal
                                                                            + " (REMOVING held)");
                                                }
                                                now.sendMessage(
                                                        "§c回収を完了できませんでした。管理者に連絡してください（かかしは自動ではドロップされません）");
                                                return;
                                            }
                                            now.playSound(
                                                    now.getLocation(), Sound.ENTITY_ARMOR_STAND_BREAK, 0.9f, 1.1f);
                                            now.sendMessage("§a訓練かかしを回収しました");
                                            if (bridge != null) {
                                                bridge.pushImmediate(now, "訓練かかしを回収");
                                            }
                                            boolean saved = true;
                                            try {
                                                now.saveData();
                                            } catch (RuntimeException saveEx) {
                                                saved = false;
                                                if (plugin != null) {
                                                    plugin.getLogger()
                                                            .warning(
                                                                    "training dummy pickup saveData failed: "
                                                                            + saveEx.getMessage()
                                                                            + " (REMOVING held)");
                                                }
                                            }
                                            final boolean savedFinal = saved;
                                            // Flush the removal to disk BEFORE the independent
                                            // entities-MCA read-back: live stand.remove() alone is
                                            // not proof the entity vanished durably.
                                            boolean worldSaved = true;
                                            try {
                                                if (pickupWorld == null) {
                                                    worldSaved = false;
                                                } else {
                                                    pickupWorld.save();
                                                }
                                            } catch (RuntimeException saveEx) {
                                                worldSaved = false;
                                                if (plugin != null) {
                                                    plugin.getLogger()
                                                            .warning(
                                                                    "training dummy pickup world.save failed: "
                                                                            + saveEx.getMessage()
                                                                            + " (REMOVING held)");
                                                }
                                            }
                                            final boolean worldSavedFinal = worldSaved;
                                            inventoryOriginPresence(ownerId, originFinal)
                                                    .whenComplete(
                                                            (presence, presenceErr) -> {
                                                                // Only a successful save plus a readable
                                                                // .dat proving the returned origin AND the
                                                                // entities-MCA disk proof of absence may
                                                                // delete the REMOVING row. READER_ABSENT/
                                                                // UNKNOWN/save failure all hold fail-closed.
                                                                if (savedFinal
                                                                        && worldSavedFinal
                                                                        && presence == InventoryPresence.PRESENT) {
                                                                    completeRemovingAfterDiskProof(
                                                                            entityUuid.toString(),
                                                                            entityUuid,
                                                                            originFinal,
                                                                            ledgerOwnerId,
                                                                            pickupWorldFolder,
                                                                            pickupChunkX,
                                                                            pickupChunkZ);
                                                                } else if (plugin != null) {
                                                                    plugin.getLogger()
                                                                            .warning(
                                                                                    "training dummy REMOVING held unresolved (entity="
                                                                                            + entityUuid
                                                                                            + ", origin="
                                                                                            + originFinal
                                                                                            + ", presence="
                                                                                            + presence
                                                                                            + ", saved="
                                                                                            + savedFinal
                                                                                            + ", worldSaved="
                                                                                            + worldSavedFinal
                                                                                            + ")");
                                                                }
                                                            });
                                        }));
    }

    private ItemStack stampDummyItemOrigin(ItemStack item, String originId) {
        if (item == null) {
            return createDummyItem(originId);
        }
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            var pdc = meta.getPersistentDataContainer();
            if (!pdc.has(itemKey, PersistentDataType.BYTE)) {
                pdc.set(itemKey, PersistentDataType.BYTE, (byte) 1);
            }
            if (originId != null && !originId.isBlank()) {
                pdc.set(originKey, PersistentDataType.STRING, originId);
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    /** Sneak-left-click profile toggle runs at LOW so CombatDamageListener (HIGH) never consumes buffs. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSneakToggleProfile(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        if (!(event.getDamager() instanceof Player direct) || !direct.isSneaking()) {
            return;
        }
        event.setCancelled(true);
        DummyState state = ensureTracked(stand);
        if (!isOwnerOrAdmin(direct, state.ownerId())) {
            direct.sendMessage("§c持ち主のみプロファイルを変更できます");
            return;
        }
        DummyProfile next = state.profile().next();
        state.profile(next);
        state.metrics().reset();
        stand.getPersistentDataContainer()
                .set(profileKey, PersistentDataType.STRING, next.id());
        applyProfileTags(stand, next);
        updateHologram(stand, state, System.currentTimeMillis());
        direct.playSound(stand.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.2f);
        direct.sendMessage("§a訓練かかし: " + next.display() + " モードに切替（計測リセット）");
        if (bridge != null) {
            bridge.pushImmediate(direct, "かかし: " + next.display());
        }
    }

    /** Captures final damage after CombatDamageListener (HIGH) and cancels event so ArmorStand never breaks. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDummyDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        DummyState state = ensureTracked(stand);
        if (state.profile() == DummyProfile.BOSS) {
            event.setDamage(event.getDamage() * state.profile().damageMultiplier());
        }
        long now = System.currentTimeMillis();
        Player attacker = null;
        if (event instanceof EntityDamageByEntityEvent byEntity) {
            attacker = resolvePlayer(byEntity.getDamager());
        }
        double dealt = Math.max(0.0, event.getFinalDamage());
        if (dealt > 0.0 && (attacker != null || state.metrics().active(now))) {
            state.metrics().recordHit(dealt, now);
            updateHologram(stand, state, now);
            stand.getWorld()
                    .spawnParticle(
                            Particle.CRIT,
                            stand.getLocation().add(0, 1.2, 0),
                            6,
                            0.25,
                            0.3,
                            0.25,
                            0.04);
            stand.getWorld().playSound(stand.getLocation(), Sound.ENTITY_ARMOR_STAND_HIT, 0.7f, 1.0f);
            if (attacker != null) {
                lastDummyByPlayer.put(attacker.getUniqueId(), stand.getUniqueId());
                if (bridge != null) {
                    bridge.pushImmediate(attacker, "");
                }
            }
        }
        AttributeInstance maxHp = stand.getAttribute(Attribute.MAX_HEALTH);
        double max = maxHp == null ? 1024.0 : maxHp.getValue();
        stand.setHealth(max);
        stand.setFireTicks(0);
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCombust(EntityCombustEvent event) {
        if (isDummy(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    // -------------------------------------------------------------------------------------------------
    // B-238 backfill gate, pending-transition resolution and admin resolution
    // -------------------------------------------------------------------------------------------------

    /** Pure pending-transition decision table (design §2.1): ambiguous evidence always holds. */
    static PendingResolution decidePendingResolution(
            String state, boolean entityPresent, boolean inventoryPresent) {
        if (TrainingDummyPlacementStore.STATE_PLACING.equals(state)) {
            if (entityPresent && !inventoryPresent) {
                return PendingResolution.ACTIVATE;
            }
            if (!entityPresent && inventoryPresent) {
                return PendingResolution.DELETE_PLACING;
            }
            return PendingResolution.HOLD;
        }
        if (TrainingDummyPlacementStore.STATE_REMOVING.equals(state)) {
            if (!entityPresent && inventoryPresent) {
                return PendingResolution.COMPLETE_REMOVING;
            }
            if (entityPresent && !inventoryPresent) {
                return PendingResolution.RESTORE_ACTIVE;
            }
            return PendingResolution.HOLD;
        }
        return PendingResolution.HOLD;
    }

    private void maybeCompleteNewWorldBackfill(
            Map<UUID, TrainingDummyPlacementStore.Placement> foundLoaded) {
        if (placementStore == null || !placementStore.wasNewlyCreated()) {
            return;
        }
        List<World> worlds = plugin.getServer().getWorlds();
        if (worlds.isEmpty()) {
            return;
        }
        for (World world : worlds) {
            if (world.getWorldFolder() == null || hasSavedEntityChunks(world.getWorldFolder().toPath())) {
                return;
            }
        }
        String verifiedWorlds = verifiedWorldsJson(worlds.stream().map(World::getName).toList());
        for (TrainingDummyPlacementStore.Placement placement : foundLoaded.values()) {
            if (TrainingDummyPlacementStore.isMissingOwner(placement.ownerUuid())) {
                // Owner PDC missing: keep this individual unverified and never flip the gate.
                if (plugin != null) {
                    plugin.getLogger()
                            .warning(
                                    "training dummy backfill held unverified (entity="
                                            + placement.entityUuid()
                                            + " has no owner PDC); gate stays UNVERIFIED_LEGACY");
                }
                return;
            }
        }
        placementStore
                .completeBackfillAsync(foundLoaded.values(), verifiedWorlds, "startup-new-world-scan")
                .whenComplete(
                        (count, err) -> {
                            if (err != null) {
                                plugin.getLogger()
                                        .warning(
                                                "training dummy new-world backfill completion failed: "
                                                        + err.getMessage());
                            } else {
                                plugin.getLogger()
                                        .info(
                                                "training dummy ledger backfill completed for a new world (found="
                                                        + count
                                                        + ")");
                            }
                        });
    }

    static boolean hasSavedEntityChunks(Path worldFolder) {
        Path entitiesDir = worldFolder.resolve("entities");
        if (!Files.isDirectory(entitiesDir)) {
            return false;
        }
        try (Stream<Path> stream = Files.list(entitiesDir)) {
            for (Path file : stream.filter(path -> path.getFileName().toString().endsWith(".mca")).toList()) {
                int[] coords = parseRegionFileCoords(file.getFileName().toString());
                if (coords == null) {
                    continue;
                }
                byte[] header = readRegionHeader(file);
                if (!chunkCoordsFromRegionHeader(header, coords[0], coords[1]).isEmpty()) {
                    return true;
                }
            }
        } catch (IOException ex) {
            return true;
        }
        return false;
    }

    static int[] parseRegionFileCoords(String fileName) {
        if (fileName == null) {
            return null;
        }
        Matcher matcher = REGION_FILE_NAME.matcher(fileName);
        if (!matcher.matches()) {
            return null;
        }
        try {
            return new int[] {Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Pure MCA header scan: chunk coords whose sector offset entry is non-zero. */
    static List<int[]> chunkCoordsFromRegionHeader(byte[] headerBytes, int regionX, int regionZ) {
        List<int[]> out = new ArrayList<>();
        if (headerBytes == null || headerBytes.length < 4096) {
            return out;
        }
        for (int index = 0; index < 1024; index++) {
            int offset = index * 4;
            int sectorOffset =
                    ((headerBytes[offset] & 0xFF) << 16)
                            | ((headerBytes[offset + 1] & 0xFF) << 8)
                            | (headerBytes[offset + 2] & 0xFF);
            if (sectorOffset != 0) {
                out.add(new int[] {regionX * 32 + (index % 32), regionZ * 32 + (index / 32)});
            }
        }
        return out;
    }

    static long packChunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFF_FFFFL);
    }

    private static byte[] readRegionHeader(Path file) throws IOException {
        byte[] header = new byte[4096];
        try (InputStream input = new BufferedInputStream(Files.newInputStream(file))) {
            int read = 0;
            while (read < header.length) {
                int next = input.read(header, read, header.length - read);
                if (next < 0) {
                    break;
                }
                read += next;
            }
            if (read < header.length) {
                return new byte[0];
            }
        }
        return header;
    }

    private void resolvePendingPlacementsOnStartup() {
        if (placementStore == null || plugin == null) {
            return;
        }
        placementStore
                .listPendingTransitionsAsync()
                .whenComplete(
                        (rows, err) -> {
                            if (err != null || rows == null) {
                                if (err != null) {
                                    plugin.getLogger()
                                            .warning(
                                                    "training dummy pending resolution load failed: "
                                                            + err.getMessage());
                                }
                                return;
                            }
                            for (TrainingDummyPlacementStore.Placement row : rows) {
                                resolvePlacementRow(row);
                            }
                        });
    }

    private void resolvePlacementRow(TrainingDummyPlacementStore.Placement row) {
        if (plugin == null || row == null) {
            return;
        }
        World world = row.worldName() == null ? null : Bukkit.getWorld(row.worldName());
        if (world == null) {
            logPendingHold(row, "world not loaded");
            return;
        }
        int chunkX = (int) Math.floor(row.x() / 16.0);
        int chunkZ = (int) Math.floor(row.z() / 16.0);
        CompletableFuture<org.bukkit.Chunk> future;
        try {
            future = world.getChunkAtAsync(chunkX, chunkZ, false);
        } catch (RuntimeException | LinkageError ex) {
            logPendingHold(row, "chunk load unavailable: " + ex.getMessage());
            return;
        }
        if (future == null) {
            logPendingHold(row, "chunk load returned no future");
            return;
        }
        future.whenComplete(
                (chunk, err) ->
                        runOnMainService(
                                () -> {
                                    if (err != null || chunk == null) {
                                        logPendingHold(row, "chunk not loaded from disk");
                                        return;
                                    }
                                    ArmorStand found = findDummyInChunk(chunk, row);
                                    resolvePlacementWithEvidence(row, found);
                                }));
    }

    private void resolvePlacementWithEvidence(
            TrainingDummyPlacementStore.Placement row, ArmorStand foundEntity) {
        UUID ownerUuid;
        try {
            ownerUuid = UUID.fromString(row.ownerUuid());
        } catch (RuntimeException ex) {
            logPendingHold(row, "owner uuid unreadable");
            return;
        }
        boolean entityPresent = foundEntity != null;
        inventoryOriginPresence(ownerUuid, row.originId())
                .whenComplete(
                        (presence, err) -> {
                            if (presence == InventoryPresence.UNKNOWN
                                    || presence == InventoryPresence.READER_ABSENT) {
                                logPendingHold(row, "inventory .dat evidence unavailable (" + presence + ")");
                                return;
                            }
                            boolean inventoryPresent = presence == InventoryPresence.PRESENT;
                            PendingResolution decision =
                                    decidePendingResolution(row.state(), entityPresent, inventoryPresent);
                            switch (decision) {
                                case ACTIVATE ->
                                        activatePlacingAfterDiskProof(
                                                row.entityUuid(),
                                                foundEntity.getUniqueId(),
                                                ownerUuid,
                                                row.originId(),
                                                worldFolderPath(foundEntity.getWorld()),
                                                foundEntity.getLocation().getBlockX() >> 4,
                                                foundEntity.getLocation().getBlockZ() >> 4);
                                case DELETE_PLACING ->
                                        placementStore.deletePlacingAsync(row.entityUuid(), ownerUuid);
                                case RESTORE_ACTIVE ->
                                        placementStore.restoreActiveAsync(
                                                row.entityUuid(), row.originId(), ownerUuid);
                                case COMPLETE_REMOVING -> {
                                    UUID rowEntityUuid;
                                    try {
                                        rowEntityUuid = UUID.fromString(row.entityUuid());
                                    } catch (RuntimeException ex) {
                                        logPendingHold(row, "entity uuid unreadable");
                                        return;
                                    }
                                    World rowWorld =
                                            row.worldName() == null
                                                    ? null
                                                    : Bukkit.getWorld(row.worldName());
                                    completeRemovingAfterDiskProof(
                                            row.entityUuid(),
                                            rowEntityUuid,
                                            row.originId(),
                                            ownerUuid,
                                            worldFolderPath(rowWorld),
                                            (int) Math.floor(row.x() / 16.0),
                                            (int) Math.floor(row.z() / 16.0));
                                }
                                case HOLD -> logPendingHold(row, "ambiguous evidence (both present or both absent)");
                            }
                        });
    }

    private ArmorStand findDummyInChunk(
            org.bukkit.Chunk chunk, TrainingDummyPlacementStore.Placement row) {
        UUID wantedUuid = null;
        try {
            wantedUuid = UUID.fromString(row.entityUuid());
        } catch (RuntimeException ignored) {
            wantedUuid = null;
        }
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof ArmorStand stand) || !isDummy(stand) || isStudioDummy(stand)) {
                continue;
            }
            if (wantedUuid != null && wantedUuid.equals(stand.getUniqueId())) {
                return stand;
            }
            if (row.originId() != null && row.originId().equals(dummyOriginId(stand))) {
                return stand;
            }
        }
        return null;
    }

    private void logPendingHold(TrainingDummyPlacementStore.Placement row, String reason) {
        if (plugin != null) {
            plugin.getLogger()
                    .warning(
                            "training dummy "
                                    + row.state()
                                    + " row held unresolved (entity="
                                    + row.entityUuid()
                                    + ", origin="
                                    + row.originId()
                                    + "): "
                                    + reason);
        }
    }

    /** Chunk-load resolution: a PLACING entity whose origin left the inventory becomes ACTIVE. */
    private void maybeResolvePlacingOnLoad(ArmorStand stand) {
        if (placementStore == null || stand == null || isStudioDummy(stand)) {
            return;
        }
        UUID entityUuid = stand.getUniqueId();
        if (!resolveInFlightEntities.add(entityUuid)) {
            return;
        }
        String origin = dummyOriginId(stand);
        DummyState tracked = dummies.get(entityUuid);
        UUID ownerHint = tracked == null ? null : tracked.ownerId();
        if (isMissingOwnerUuid(ownerHint)) {
            // Owner PDC missing: no owner-scoped lookup is possible; hold fail-closed.
            resolveInFlightEntities.remove(entityUuid);
            return;
        }
        placementStore
                .findByEntityOrOriginAsync(entityUuid.toString(), origin, ownerHint)
                .whenComplete(
                        (found, err) -> {
                            if (err != null || found == null || found.isEmpty()) {
                                resolveInFlightEntities.remove(entityUuid);
                                return;
                            }
                            TrainingDummyPlacementStore.Placement row = found.get();
                            if (!TrainingDummyPlacementStore.STATE_PLACING.equals(row.state())
                                    && !TrainingDummyPlacementStore.STATE_REMOVING.equals(row.state())) {
                                resolveInFlightEntities.remove(entityUuid);
                                return;
                            }
                            UUID ownerUuid;
                            try {
                                ownerUuid = UUID.fromString(row.ownerUuid());
                            } catch (RuntimeException ex) {
                                resolveInFlightEntities.remove(entityUuid);
                                return;
                            }
                            inventoryOriginPresence(ownerUuid, row.originId())
                                    .whenComplete(
                                            (presence, presenceErr) -> {
                                                resolveInFlightEntities.remove(entityUuid);
                                                if (presence == InventoryPresence.UNKNOWN
                                                        || presence == InventoryPresence.READER_ABSENT) {
                                                    return;
                                                }
                                                boolean inventoryPresent =
                                                        presence == InventoryPresence.PRESENT;
                                                PendingResolution decision =
                                                        decidePendingResolution(
                                                                row.state(), true, inventoryPresent);
                                                switch (decision) {
                                                    case ACTIVATE ->
                                                            activatePlacingAfterDiskProof(
                                                                    row.entityUuid(),
                                                                    entityUuid,
                                                                    ownerUuid,
                                                                    row.originId(),
                                                                    worldFolderPath(stand.getWorld()),
                                                                    stand.getLocation().getBlockX() >> 4,
                                                                    stand.getLocation().getBlockZ() >> 4);
                                                    case RESTORE_ACTIVE ->
                                                            placementStore.restoreActiveAsync(
                                                                    row.entityUuid(), row.originId(), ownerUuid);
                                                    default -> {
                                                        // HOLD (both present) or not applicable:
                                                        // keep the pending row fail-closed.
                                                    }
                                                }
                                            });
                        });
    }

    /** Admin audit resolution for ambiguous PLACING/REMOVING holds (permission checked by command). */
    public void resolvePendingAdmin(
            UUID entityUuid, boolean confirmRemoved, String evidenceId, CommandSender sender) {
        String senderName = sender == null ? "console" : sender.getName();
        if (placementStore == null) {
            if (sender != null) {
                sender.sendMessage("§c設置台帳が利用できません");
            }
            return;
        }
        placementStore
                .resolvePendingAdminAsync(
                        entityUuid.toString(),
                        confirmRemoved
                                ? TrainingDummyPlacementStore.Resolution.CONFIRM_REMOVED
                                : TrainingDummyPlacementStore.Resolution.CONFIRM_ACTIVE,
                        evidenceId,
                        senderName)
                .whenComplete(
                        (ok, err) ->
                                runOnMainService(
                                        () -> {
                                            if (sender == null) {
                                                return;
                                            }
                                            if (err != null || !Boolean.TRUE.equals(ok)) {
                                                sender.sendMessage(
                                                        "§c対象の保留かかしが見つからないか、解決に失敗しました");
                                                return;
                                            }
                                            sender.sendMessage(
                                                    "§a保留かかしを監査解決しました（"
                                                            + (confirmRemoved ? "撤去確定" : "存続確定")
                                                            + ", evidence: "
                                                            + evidenceId
                                                            + "）");
                                            Entity entity = plugin == null ? null : plugin.getServer().getEntity(entityUuid);
                                            if (confirmRemoved) {
                                                dummies.remove(entityUuid);
                                                if (entity != null && entity.isValid()) {
                                                    entity.remove();
                                                }
                                            } else if (entity instanceof ArmorStand stand && isDummy(stand)) {
                                                ensureTracked(stand);
                                            }
                                        }));
    }

    /**
     * Admin backfill scan (design §2.1): enumerates every saved chunk from the {@code entities} /
     * {@code region} MCA headers, loads each unloaded chunk, registers every persistent
     * non-studio dummy, and only then flips the gate to {@code COMPLETE}. Any load failure aborts
     * the scan without completing the gate.
     */
    public void startBackfillScan(CommandSender sender) {
        if (plugin == null || placementStore == null) {
            if (sender != null) {
                sender.sendMessage("§c設置台帳が利用できません");
            }
            return;
        }
        if (!backfillScanInProgress.compareAndSet(false, true)) {
            sender.sendMessage("§eバックフィル走査はすでに実行中です");
            return;
        }
        String senderName = sender == null ? "console" : sender.getName();
        List<World> worlds = List.copyOf(plugin.getServer().getWorlds());
        String verifiedWorlds = verifiedWorldsJson(worlds.stream().map(World::getName).toList());
        Map<UUID, TrainingDummyPlacementStore.Placement> found = new ConcurrentHashMap<>();
        for (World world : worlds) {
            for (Entity entity : world.getEntities()) {
                if (entity instanceof ArmorStand stand) {
                    collectBackfillStand(stand, found);
                }
            }
        }
        List<ScanChunk> queue = new ArrayList<>();
        try {
            for (World world : worlds) {
                if (world.getWorldFolder() == null) {
                    continue;
                }
                for (long packed : enumeratedSavedChunkKeys(world.getWorldFolder().toPath())) {
                    int chunkX = (int) (packed >> 32);
                    int chunkZ = (int) packed;
                    if (!world.isChunkLoaded(chunkX, chunkZ)) {
                        queue.add(new ScanChunk(world.getName(), chunkX, chunkZ));
                    }
                }
            }
        } catch (IOException ex) {
            backfillScanInProgress.set(false);
            sender.sendMessage("§cバックフィル走査を中止しました（MCA一覧の取得に失敗: " + ex.getMessage() + "）");
            return;
        }
        sender.sendMessage(
                "§eバックフィル走査を開始します（未ロードチャンク " + queue.size() + " 件を順次走査）");
        advanceBackfillScan(queue, 0, found, verifiedWorlds, senderName, sender);
    }

    void advanceBackfillScan(
            List<ScanChunk> queue,
            int index,
            Map<UUID, TrainingDummyPlacementStore.Placement> found,
            String verifiedWorlds,
            String senderName,
            CommandSender sender) {
        if (index >= queue.size()) {
            placementStore
                    .completeBackfillAsync(found.values(), verifiedWorlds, senderName)
                    .whenComplete(
                            (count, err) -> {
                                backfillScanInProgress.set(false);
                                runOnMainService(
                                        () -> {
                                            if (sender == null) {
                                                return;
                                            }
                                            if (err != null) {
                                                sender.sendMessage(
                                                        "§cバックフィル完了記録に失敗しました: " + err.getMessage());
                                            } else {
                                                sender.sendMessage(
                                                        "§aバックフィル走査が完了しました（登録 "
                                                                + count
                                                                + " 体 / gate=COMPLETE）");
                                            }
                                        });
                            });
            return;
        }
        ScanChunk target = queue.get(index);
        World world = worldLookup.apply(target.worldName());
        if (world == null) {
            abortBackfillScan(sender, "ワールドが見つかりません: " + target.worldName());
            return;
        }
        CompletableFuture<org.bukkit.Chunk> future;
        try {
            future = world.getChunkAtAsync(target.chunkX(), target.chunkZ(), false);
        } catch (RuntimeException | LinkageError ex) {
            abortBackfillScan(sender, "チャンク読み込みに失敗しました");
            return;
        }
        if (future == null) {
            abortBackfillScan(sender, "チャンク読み込みに失敗しました");
            return;
        }
        future.whenComplete(
                (chunk, err) -> {
                    if (err != null) {
                        abortBackfillScan(
                                sender,
                                "チャンク "
                                        + target.chunkX()
                                        + ","
                                        + target.chunkZ()
                                        + " の読み込みに失敗しました");
                        return;
                    }
                    if (chunk == null) {
                        runOnMainService(
                                () ->
                                        advanceBackfillScan(
                                                queue,
                                                index + 1,
                                                found,
                                                verifiedWorlds,
                                                senderName,
                                                sender));
                        return;
                    }
                    runOnMainService(
                            () -> {
                                for (Entity entity : chunk.getEntities()) {
                                    if (entity instanceof ArmorStand stand) {
                                        collectBackfillStand(stand, found);
                                    }
                                }
                                advanceBackfillScan(queue, index + 1, found, verifiedWorlds, senderName, sender);
                            });
                });
    }

    private void abortBackfillScan(CommandSender sender, String reason) {
        backfillScanInProgress.set(false);
        if (plugin != null) {
            plugin.getLogger().warning("training dummy backfill scan aborted: " + reason);
        }
        if (sender != null) {
            runOnMainService(
                    () ->
                            sender.sendMessage(
                                    "§cバックフィル走査を中止しました（" + reason + "）。gate は未完了のままです"));
        }
    }

    private void collectBackfillStand(
            ArmorStand stand, Map<UUID, TrainingDummyPlacementStore.Placement> found) {
        if (!isDummy(stand) || isStudioDummy(stand) || !stand.isPersistent()) {
            return;
        }
        ensureTracked(stand);
        // Ownerless stands are collected too: the store refuses to flip the gate to COMPLETE
        // while any collected placement carries the all-zero sentinel owner.
        found.put(stand.getUniqueId(), placementFromEntity(stand));
    }

    static Set<Long> enumeratedSavedChunkKeys(Path worldFolder) throws IOException {
        Set<Long> out = new LinkedHashSet<>();
        Path entitiesDir = worldFolder.resolve("entities");
        Path dir = Files.isDirectory(entitiesDir) ? entitiesDir : worldFolder.resolve("region");
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path file : stream.filter(path -> path.getFileName().toString().endsWith(".mca")).toList()) {
                int[] coords = parseRegionFileCoords(file.getFileName().toString());
                if (coords == null) {
                    continue;
                }
                for (int[] chunk : chunkCoordsFromRegionHeader(readRegionHeader(file), coords[0], coords[1])) {
                    out.add(packChunkKey(chunk[0], chunk[1]));
                }
            }
        }
        return out;
    }

    private static String verifiedWorldsJson(List<String> worldNames) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < worldNames.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append('"').append(worldNames.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return out.append(']').toString();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof ArmorStand stand) {
                if (isStudioDummy(stand)) {
                    dummies.remove(stand.getUniqueId());
                    stand.remove();
                } else if (isDummy(stand)) {
                    ensureTracked(stand);
                    maybeResolvePlacingOnLoad(stand);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return;
        }
        if (event.getEntity() instanceof ArmorStand stand) {
            dummies.remove(stand.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        lastDummyByPlayer.remove(playerId);
        placementInFlightOwners.remove(playerId);
    }

    public CombatProtocolCodec.DummySnapshot snapshotFor(Player player) {
        if (player == null) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        UUID dummyId = lastDummyByPlayer.get(player.getUniqueId());
        if (dummyId == null) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        DummyState state = dummies.get(dummyId);
        if (state == null) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        long now = System.currentTimeMillis();
        if (!state.metrics().active(now)) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        return new CombatProtocolCodec.DummySnapshot(
                true,
                state.metrics().dps5s(now),
                state.metrics().total(),
                state.metrics().maxHit(),
                state.metrics().hits(),
                state.profile().name());
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, DummyState> entry : dummies.entrySet()) {
            Entity entity = plugin.getServer().getEntity(entry.getKey());
            if (!(entity instanceof ArmorStand stand) || !stand.isValid() || stand.isDead()) {
                continue;
            }
            DummyState state = entry.getValue();
            boolean reset = state.metrics().refresh(now);
            if (reset || state.metrics().active(now)) {
                updateHologram(stand, state, now);
            }
        }
    }

    private DummyState ensureTracked(ArmorStand stand) {
        DummyState state =
                dummies.computeIfAbsent(
                        stand.getUniqueId(),
                        ignored -> {
                            stand.addScoreboardTag(TAG_DUMMY);
                            String rawOwner =
                                    stand.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
                            UUID owner;
                            try {
                                owner = UUID.fromString(rawOwner == null ? "" : rawOwner);
                            } catch (IllegalArgumentException ex) {
                                owner = new UUID(0L, 0L);
                            }
                            String rawProfile =
                                    stand.getPersistentDataContainer()
                                            .getOrDefault(
                                                    profileKey,
                                                    PersistentDataType.STRING,
                                                    DummyProfile.NORMAL.id());
                            DummyProfile profile = DummyProfile.fromId(rawProfile);
                            applyProfileTags(stand, profile);
                            boolean studio = stand.getScoreboardTags().contains(TAG_STUDIO_DUMMY);
                            String origin =
                                    stand.getPersistentDataContainer()
                                            .get(originKey, PersistentDataType.STRING);
                            return new DummyState(
                                    owner, profile, new TrainingDummyMetrics(), studio, origin == null ? "" : origin);
                        });
        registerLoadedDummyInLedger(stand, state);
        return state;
    }

    /**
     * Registers a loaded non-studio persistent dummy in the placement ledger once per session.
     * Studio (non-persistent) dummies are never registered. A provisional PLACING row for the
     * same origin is superseded by the store's upsert.
     */
    private void registerLoadedDummyInLedger(ArmorStand stand, DummyState state) {
        if (placementStore == null || state.studio() || !stand.isPersistent()) {
            return;
        }
        UUID entityUuid = stand.getUniqueId();
        if (!ledgerRegisteredEntities.add(entityUuid)) {
            return;
        }
        if (isMissingOwnerUuid(state.ownerId())) {
            // Owner PDC missing: never register under the all-zero sentinel owner.
            if (plugin != null) {
                plugin.getLogger()
                        .warning(
                                "training dummy ledger registration skipped for ownerless stand "
                                        + entityUuid
                                        + " (owner PDC missing)");
            }
            return;
        }
        placementStore
                .upsertActiveAsync(placementFromEntity(stand, state))
                .whenComplete(
                        (ok, err) -> {
                            if (err != null) {
                                ledgerRegisteredEntities.remove(entityUuid);
                                if (plugin != null) {
                                    plugin.getLogger()
                                            .warning(
                                                    "training dummy ledger registration failed for "
                                                            + entityUuid
                                                            + ": "
                                                            + err.getMessage());
                                }
                            }
                        });
    }

    private TrainingDummyPlacementStore.Placement placementFromEntity(ArmorStand stand) {
        DummyState state = dummies.get(stand.getUniqueId());
        return placementFromEntity(stand, state);
    }

    private TrainingDummyPlacementStore.Placement placementFromEntity(ArmorStand stand, DummyState state) {
        UUID owner = state == null ? new UUID(0L, 0L) : state.ownerId();
        String origin = dummyOriginId(stand);
        if (origin.isBlank()) {
            origin = state != null && !state.originId().isBlank() ? state.originId() : legacyEntityOrigin(stand.getUniqueId());
        }
        String profile =
                state == null
                        ? DummyProfile.NORMAL.id()
                        : state.profile().id();
        Location loc = stand.getLocation();
        return new TrainingDummyPlacementStore.Placement(
                stand.getUniqueId().toString(),
                owner.toString(),
                origin,
                TrainingDummyPlacementStore.STATE_ACTIVE,
                loc.getWorld() == null ? "" : loc.getWorld().getName(),
                loc.getX(),
                loc.getY(),
                loc.getZ(),
                profile,
                System.currentTimeMillis(),
                System.currentTimeMillis());
    }

    private int countOwnerDummies(UUID ownerId) {
        int count = 0;
        for (Iterator<Map.Entry<UUID, DummyState>> it = dummies.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, DummyState> entry = it.next();
            Entity entity = plugin.getServer().getEntity(entry.getKey());
            if (entity != null && (!entity.isValid() || entity.isDead())) {
                it.remove();
                continue;
            }
            // Unloaded dummies (entity == null) still count toward the per-player cap.
            if (!entry.getValue().studio() && entry.getValue().ownerId().equals(ownerId)) {
                count++;
            }
        }
        return count;
    }

    private static boolean isOwnerOrAdmin(Player player, UUID ownerId) {
        return player.getUniqueId().equals(ownerId) || player.hasPermission("fugu.combat.admin");
    }

    private static void applyProfileTags(ArmorStand stand, DummyProfile profile) {
        stand.addScoreboardTag(TAG_DUMMY);
        stand.removeScoreboardTag("fugu_elite");
        stand.removeScoreboardTag("fugu_elite_leader");
        stand.removeScoreboardTag("fugu_hunt_boss");
        if (profile == DummyProfile.ELITE) {
            stand.addScoreboardTag("fugu_elite");
        } else if (profile == DummyProfile.BOSS) {
            stand.addScoreboardTag("fugu_elite");
            stand.addScoreboardTag("fugu_elite_leader");
            stand.addScoreboardTag("fugu_hunt_boss");
        }
    }

    private static void updateHologram(ArmorStand stand, DummyState state, long now) {
        TrainingDummyMetrics m = state.metrics();
        String label = state.studio() ? "スタジオ" : "かかし";
        if (!m.active(now)) {
            stand.customName(
                    Component.text(
                            "[" + label + ": " + state.profile().display() + "] 殴って計測",
                            state.studio() ? NamedTextColor.AQUA : NamedTextColor.YELLOW));
            return;
        }
        String text =
                String.format(
                        Locale.ROOT,
                        "[" + label + ":%s] DPS %.1f | 計 %.0f | 最大 %.1f (%d打)",
                        state.profile().display(),
                        m.dps5s(now),
                        m.total(),
                        m.maxHit(),
                        m.hits());
        if (m.reactions() > 0) {
            text += String.format(Locale.ROOT, " | 反応 %d", m.reactions());
        }
        stand.customName(Component.text(text, NamedTextColor.GOLD));
    }

    private static Player resolvePlayer(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Player shooter) {
            return shooter;
        }
        return null;
    }

    static boolean shouldSnapshotDummyItem(ItemStack stack) {
        if (stack == null || CombatEnchantGuard.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        if (CombatEnchantGuard.hasProtectedExternalState(stack)) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && meta.hasLore()) {
            List<Component> lore = meta.lore();
            if (lore != null) {
                for (Component entry : lore) {
                    if (entry != null
                            && !EnchantBridgeContract.LORE_INSERTION_COMBAT_DUMMY.equals(
                                    entry.insertion())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private byte[] serializeSnapshotIfNeeded(ItemStack stack) {
        if (!shouldSnapshotDummyItem(stack)) {
            return null;
        }
        try {
            ItemStack one = stack.clone();
            one.setAmount(1);
            return one.serializeAsBytes();
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger()
                        .warning("Failed to serialize training dummy snapshot: " + ex.getMessage());
            }
            return null;
        }
    }

    ItemStack restoreDummyItem(byte[] snapshot) {
        if (snapshot != null && snapshot.length > 0) {
            try {
                ItemStack restored = ItemStack.deserializeBytes(snapshot);
                if (restored != null && !CombatEnchantGuard.isAir(restored.getType())) {
                    restored.setAmount(1);
                    return restored;
                }
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger()
                            .warning("Failed to deserialize training dummy snapshot: " + ex.getMessage());
                }
            }
        }
        return createDummyItem();
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color)
                .decoration(TextDecoration.ITALIC, false)
                .insertion(EnchantBridgeContract.LORE_INSERTION_COMBAT_DUMMY);
    }

    private static final class DummyState {
        private final UUID ownerId;
        private DummyProfile profile;
        private final TrainingDummyMetrics metrics;
        private final boolean studio;
        private final String originId;

        private DummyState(
                UUID ownerId, DummyProfile profile, TrainingDummyMetrics metrics, boolean studio) {
            this(ownerId, profile, metrics, studio, "");
        }

        private DummyState(
                UUID ownerId,
                DummyProfile profile,
                TrainingDummyMetrics metrics,
                boolean studio,
                String originId) {
            this.ownerId = ownerId;
            this.profile = profile;
            this.metrics = metrics;
            this.studio = studio;
            this.originId = originId == null ? "" : originId;
        }

        boolean studio() {
            return studio;
        }

        UUID ownerId() {
            return ownerId;
        }

        String originId() {
            return originId;
        }

        DummyProfile profile() {
            return profile;
        }

        void profile(DummyProfile profile) {
            this.profile = profile;
        }

        TrainingDummyMetrics metrics() {
            return metrics;
        }
    }
}
