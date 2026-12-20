package dev.fugu.lounge;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.billiards.BilliardTableVisuals;
import dev.fugu.lounge.blackjack.BlackjackManager;
import dev.fugu.lounge.blackjack.BlackjackWorldGeometry;
import dev.fugu.lounge.cards.CardGameManager;
import dev.fugu.lounge.cards.CardGameSession;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.darts.DartManager;
import dev.fugu.lounge.darts.DartboardVisuals;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeClaimService;
import dev.fugu.lounge.economy.LoungeEconomy;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.PayOutcome;
import dev.fugu.lounge.lifegame.LifeGameManager;
import dev.fugu.lounge.roulette.RouletteManager;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.logging.Level;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Manages persisted lounge installations, spatial protection index, chunk entity reconciliation,
 * and 100% SINK purchases with idempotent retry &amp; crash-safe refund recovery.
 */
public final class LoungeInstallationManager {
    public static final int ADMIN_MAX_PER_TYPE = 50;

    public record BlockPosKey(String world, int x, int y, int z) {
        public static BlockPosKey of(String world, BlockPos pos) {
            return new BlockPosKey(world, pos.x(), pos.y(), pos.z());
        }
    }

    /**
     * One issued Step-1 quote remembered by the lounge surface (B-238 §6.2). The durable quote
     * itself lives in {@code equipment-orders.db}; this in-memory copy carries the exact
     * price/generation/viewEpoch the confirm step must echo back unchanged.
     */
    public record PendingQuote(
            String quoteId,
            UUID playerId,
            LoungeType type,
            String stableKey,
            long priceMinor,
            long catalogGeneration,
            long viewEpoch,
            long expiresAtMs) {
        public PendingQuote {
            quoteId = Objects.requireNonNull(quoteId, "quoteId");
            playerId = Objects.requireNonNull(playerId, "playerId");
            type = Objects.requireNonNull(type, "type");
            stableKey = Objects.requireNonNull(stableKey, "stableKey");
        }
    }

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final Ledger ledger;
    private final BilliardManager billiardManager;
    private final DartManager dartManager;
    private final CardGameManager cardGameManager;
    private final RouletteManager rouletteManager;
    private final BlackjackManager blackjackManager;
    private volatile LifeGameManager lifeGameManager;

    private final Map<String, InstallationRecord> installationsById = new LinkedHashMap<>();
    private final Map<BlockPosKey, String> blockIndex = new HashMap<>();
    private final Set<UUID> inFlightPurchases = ConcurrentHashMap.newKeySet();
    private final Set<String> inFlightPickups = ConcurrentHashMap.newKeySet();
    private final Set<UUID> inFlightPlacements = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean refundRetryInFlight = new AtomicBoolean(false);
    private final AtomicBoolean claimRetryInFlight = new AtomicBoolean(false);
    private volatile LoungeClaimService claimService;
    private volatile LoungeParticipationRegistry participationRegistry;
    private volatile Predicate<UUID> purchaseBlockedCheck = id -> false;
    private volatile java.util.function.BooleanSupplier legacyPurchaseGateOpenCheck = () -> false;
    private final Map<String, PendingQuote> pendingQuotes = new ConcurrentHashMap<>();
    private final Map<UUID, java.util.concurrent.atomic.AtomicLong> viewEpochs = new ConcurrentHashMap<>();
    private volatile boolean dbLoadedSuccessfully;
    private volatile long loadGeneration;
    private volatile boolean shuttingDown;

    public void setPurchaseBlockedCheck(Predicate<UUID> check) {
        this.purchaseBlockedCheck = check == null ? id -> false : check;
    }

    /**
     * Wires the legacy-migration gate flag (owned by {@code FuguLoungePlugin}). Until it reports
     * open, every common-purchase quote attempt fails closed here and in the provider.
     */
    public void setLegacyPurchaseGateOpenCheck(java.util.function.BooleanSupplier check) {
        this.legacyPurchaseGateOpenCheck = check == null ? () -> false : check;
    }

    public void setClaimService(LoungeClaimService claimService) {
        this.claimService = claimService;
    }

    public void setParticipationRegistry(LoungeParticipationRegistry participationRegistry) {
        this.participationRegistry = participationRegistry;
    }

    public void setLifeGameManager(LifeGameManager lifeGameManager) {
        this.lifeGameManager = lifeGameManager;
    }

    public LoungeParticipationRegistry participationRegistry() {
        return participationRegistry;
    }

    /** Falls back to a locally constructed service when the plugin has not wired one (tests). */
    private LoungeClaimService resolveClaimService() {
        LoungeClaimService svc = claimService;
        if (svc == null) {
            synchronized (this) {
                if (claimService == null) {
                    claimService = new LoungeClaimService(db, ledger);
                }
                svc = claimService;
            }
        }
        return svc;
    }

    /**
     * Pure placement-in-flight guard ([P0-1]): at most one placement per player may be between
     * pre-consumption and DB completion, so rapid re-clicks cannot slip a second free placement
     * through the async window.
     */
    public static boolean tryBeginPlacement(Set<UUID> inFlightPlacements, UUID playerUuid) {
        return playerUuid != null && inFlightPlacements.add(playerUuid);
    }

    public static void endPlacement(Set<UUID> inFlightPlacements, UUID playerUuid) {
        if (playerUuid != null) {
            inFlightPlacements.remove(playerUuid);
        }
    }

    /**
     * Pure failure-return classification ([P0-1]): a pre-consumed placement item may be handed
     * straight back only when it was actually consumed and the (online) player has a free slot;
     * every other case goes through the durable entitlement path so the item is never lost.
     */
    public static boolean shouldReturnConsumedPlaceItemToInventory(
            boolean preConsumed, boolean online, boolean hasEmptySlot) {
        return preConsumed && online && hasEmptySlot;
    }

    /** Pure delivery classification, shared by the Bukkit deliverer and unit tests. */
    public static LoungeClaimService.ItemDeliverer.DeliveryOutcome classifyDelivery(
            boolean online, boolean alreadyTaggedInInventory, boolean hasEmptySlot) {
        if (!online) {
            return LoungeClaimService.ItemDeliverer.DeliveryOutcome.NO_SPACE;
        }
        if (alreadyTaggedInInventory) {
            return LoungeClaimService.ItemDeliverer.DeliveryOutcome.ALREADY_GIVEN;
        }
        return hasEmptySlot
                ? LoungeClaimService.ItemDeliverer.DeliveryOutcome.GIVEN
                : LoungeClaimService.ItemDeliverer.DeliveryOutcome.NO_SPACE;
    }

    private static Player onlinePlayerOrNull(UUID playerUuid) {
        if (playerUuid == null) {
            return null;
        }
        try {
            Player player = Bukkit.getPlayer(playerUuid);
            return player != null && player.isOnline() ? player : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Idempotent furniture deliverer for {@link LoungeClaimService}. A crash after granting is
     * detected by scanning for the claim op-id stamped on the item ({@code ALREADY_GIVEN}); a
     * full/offline inventory keeps the entitlement ({@code NO_SPACE}) and never drops at feet.
     */
    private final LoungeClaimService.ItemDeliverer itemDeliverer = new LoungeClaimService.ItemDeliverer() {
        @Override
        public boolean hasSpace(UUID playerUuid) {
            Player player = onlinePlayerOrNull(playerUuid);
            return player != null && player.getInventory().firstEmpty() != -1;
        }

        @Override
        public DeliveryOutcome deliver(UUID playerUuid, LoungeType type, UUID opId, String payload) {
            Player player = onlinePlayerOrNull(playerUuid);
            boolean alreadyTagged = false;
            boolean hasEmptySlot = false;
            if (player != null) {
                for (ItemStack stack : player.getInventory().getContents()) {
                    if (stack != null
                            && LoungeItems.readClaimOpId(stack).map(opId::equals).orElse(false)) {
                        alreadyTagged = true;
                        break;
                    }
                }
                hasEmptySlot = player.getInventory().firstEmpty() != -1;
            }
            DeliveryOutcome outcome = classifyDelivery(player != null, alreadyTagged, hasEmptySlot);
            if (outcome != DeliveryOutcome.GIVEN || type == null || opId == null) {
                return outcome == DeliveryOutcome.GIVEN
                        ? DeliveryOutcome.NO_SPACE
                        : outcome;
            }
            ItemStack item = LoungeItems.tagClaimOpId(LoungeItems.createPlaceableItem(type), opId);
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
            if (!leftover.isEmpty()) {
                return DeliveryOutcome.NO_SPACE;
            }
            LoungeTexts.sendSuccess(player, type.displayName() + " を受け取りました。");
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                    SoundCategory.PLAYERS, 0.7f, 1.25f);
            return DeliveryOutcome.GIVEN;
        }
    };

    private boolean isPluginEnabled() {
        return plugin == null || plugin.isEnabled();
    }

    private void logWarning(String message, Throwable err) {
        if (plugin != null) {
            if (err == null) {
                plugin.getLogger().warning(message);
            } else {
                plugin.getLogger().log(Level.WARNING, message, err);
            }
        }
    }

    private void logSevere(String message) {
        if (plugin != null) {
            plugin.getLogger().severe(message);
        }
    }

    private void runOnMainThread(Runnable task) {
        Objects.requireNonNull(task, "task");
        try {
            if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
                task.run();
                return;
            }
        } catch (RuntimeException ignored) {
            task.run();
            return;
        }
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (plugin.isEnabled()) {
                    task.run();
                }
            });
        } catch (RuntimeException ignored) {
            // Plugin shutting down: scheduled callback is dropped with the plugin.
        }
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeEconomy economy,
            BilliardManager billiardManager,
            DartManager dartManager) {
        this(plugin, config, db, economy.asLedger(), billiardManager, dartManager, null);
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeEconomy economy,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager) {
        this(plugin, config, db, economy.asLedger(), billiardManager, dartManager, cardGameManager);
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            Ledger ledger,
            BilliardManager billiardManager,
            DartManager dartManager) {
        this(plugin, config, db, ledger, billiardManager, dartManager, null);
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeEconomy economy,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager) {
        this(plugin, config, db, economy.asLedger(), billiardManager, dartManager, cardGameManager, rouletteManager, null);
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeEconomy economy,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            BlackjackManager blackjackManager) {
        this(plugin, config, db, economy.asLedger(), billiardManager, dartManager, cardGameManager, rouletteManager, blackjackManager);
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            Ledger ledger,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager) {
        this(plugin, config, db, ledger, billiardManager, dartManager, cardGameManager, null, null);
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            Ledger ledger,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager) {
        this(plugin, config, db, ledger, billiardManager, dartManager, cardGameManager, rouletteManager, null);
    }

    public LoungeInstallationManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            Ledger ledger,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            BlackjackManager blackjackManager) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.billiardManager = Objects.requireNonNull(billiardManager, "billiardManager");
        this.dartManager = Objects.requireNonNull(dartManager, "dartManager");
        this.cardGameManager = cardGameManager;
        this.rouletteManager = rouletteManager;
        this.blackjackManager = blackjackManager;
    }

    private LoungeInstallationManager(LoungeConfig config, LoungeDatabase db, Ledger ledger) {
        this.plugin = null;
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.billiardManager = null;
        this.dartManager = null;
        this.cardGameManager = null;
        this.rouletteManager = null;
        this.blackjackManager = null;
    }

    /** Test-only factory without a running Paper plugin instance. */
    public static LoungeInstallationManager createForTest(
            LoungeConfig config, LoungeDatabase db, Ledger ledger) {
        return new LoungeInstallationManager(config, db, ledger);
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public boolean isDbLoadedSuccessfully() {
        return dbLoadedSuccessfully;
    }

    /** B-243a QoL bridge: successful DB load generation (0 until the first successful load). */
    public long loadGeneration() {
        return loadGeneration;
    }

    public void loadAll() {
        installationsById.clear();
        blockIndex.clear();
        try {
            List<InstallationRecord> loaded = db.listInstallations();
            for (InstallationRecord rec : loaded) {
                installationsById.put(rec.id(), rec);
                indexInstallation(rec);
            }
            dbLoadedSuccessfully = true;
            loadGeneration++;
            for (World world : Bukkit.getWorlds()) {
                spawnLoadedWorldInstallations(world);
            }
            plugin.getLogger().info("Loaded " + loaded.size() + " FuguLounge installations.");
        } catch (IOException ex) {
            dbLoadedSuccessfully = false;
            if (plugin != null) {
                plugin.getLogger().log(Level.SEVERE, "Failed to load FuguLounge installations from SQLite", ex);
            }
        }
    }

    public void shutdown() {
        shuttingDown = true;
        inFlightPurchases.clear();
        inFlightPickups.clear();
        inFlightPlacements.clear();
        pendingQuotes.clear();
    }

    // ---- Pure-Java Spatial Indexing Helpers (Testable Without Bukkit) ----

    /**
     * Computes every block position protected/indexed for an installation.
     * Billiards / Poker Table: 6 support floor blocks + 12 body air blocks (18 total).
     * Card Table: 4 support floor blocks + 8 body air blocks (12 total).
     * Darts: 1 backing wall block + 1 front air block + left/right open cabinet wing air blocks + upper pediment air block (5 total).
     */
    public static List<BlockPos> indexedBlockPositions(LoungeType type, BlockPos origin, Facing facing) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        if (type == LoungeType.BILLIARDS
                || type == LoungeType.POKER_TABLE
                || type == LoungeType.ROULETTE_TABLE
                || type == LoungeType.BLACKJACK_TABLE
                || type == LoungeType.LIFE_GAME_TABLE) {
            List<BlockPos> out = new ArrayList<>(18);
            out.addAll(LoungeGeometry.billiardSupportFloor(origin, facing));
            out.addAll(LoungeGeometry.billiardBodyAir(origin, facing));
            return Collections.unmodifiableList(out);
        }
        if (type == LoungeType.CARD_TABLE) {
            List<BlockPos> out = new ArrayList<>(12);
            out.addAll(LoungeGeometry.cardTableSupportFloor(origin, facing));
            out.addAll(LoungeGeometry.cardTableBodyAir(origin, facing));
            return Collections.unmodifiableList(out);
        }
        List<BlockPos> out = new ArrayList<>(5);
        BlockPos backing = LoungeGeometry.dartBackingBlock(origin);
        BlockPos front = LoungeGeometry.dartFrontAirBlock(origin, facing);
        out.add(backing);
        out.add(front);
        out.add(front.offset(-facing.rightX(), 0, -facing.rightZ()));
        out.add(front.offset(facing.rightX(), 0, facing.rightZ()));
        out.add(front.offset(0, 1, 0));
        return Collections.unmodifiableList(out);
    }

    public static boolean hasSpatialOverlap(
            Map<BlockPosKey, String> existingIndex, String worldName, LoungeType type, BlockPos origin, Facing facing) {
        for (BlockPos bp : indexedBlockPositions(type, origin, facing)) {
            if (existingIndex.containsKey(BlockPosKey.of(worldName, bp))) {
                return true;
            }
        }
        return false;
    }

    public static List<BlockPos> computeBilliardCandidateOrigins(BlockPos clickedSupport, Facing facing) {
        Objects.requireNonNull(clickedSupport, "clickedSupport");
        Objects.requireNonNull(facing, "facing");
        BlockPos centered = clickedSupport.offset(-facing.rightX(), 1, -facing.rightZ());
        BlockPos corner = clickedSupport.offset(0, 1, 0);
        return List.of(centered, corner);
    }

    public static List<BlockPos> computeCardTableCandidateOrigins(BlockPos clickedSupport, Facing facing) {
        Objects.requireNonNull(clickedSupport, "clickedSupport");
        Objects.requireNonNull(facing, "facing");
        BlockPos c0 = clickedSupport.offset(0, 1, 0);
        BlockPos c1 = clickedSupport.offset(-facing.rightX(), 1, -facing.rightZ());
        BlockPos c2 = clickedSupport.offset(-facing.modX(), 1, -facing.modZ());
        BlockPos c3 = clickedSupport.offset(-facing.rightX() - facing.modX(), 1, -facing.rightZ() - facing.modZ());
        return List.of(c0, c1, c2, c3);
    }

    public static Vec3 centerFor(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        return centerFor(rec.type(), rec.origin(), rec.facing());
    }

    public static Vec3 centerFor(LoungeType type, BlockPos origin, Facing facing) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        return switch (type) {
            case BILLIARDS -> LoungeGeometry.billiardTableCenter(origin, facing);
            case DARTS -> LoungeGeometry.dartBoardFaceCenter(origin, facing);
            case CARD_TABLE -> LoungeGeometry.cardTableCenter(origin, facing);
            case POKER_TABLE -> LoungeGeometry.pokerTableCenter(origin, facing);
            case ROULETTE_TABLE -> LoungeGeometry.rouletteTableCenter(origin, facing);
            case BLACKJACK_TABLE -> BlackjackWorldGeometry.tableCenter(origin, facing);
            case LIFE_GAME_TABLE -> LoungeGeometry.billiardTableCenter(origin, facing);
        };
    }

    // ---- Queries ----

    public boolean isProtectedBlock(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        BlockPosKey key = new BlockPosKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        return blockIndex.containsKey(key);
    }

    public Optional<InstallationRecord> get(String installId) {
        return Optional.ofNullable(installId == null ? null : installationsById.get(installId));
    }

    public Optional<InstallationRecord> getByBlock(Block block) {
        if (block == null || block.getWorld() == null) {
            return Optional.empty();
        }
        String id = blockIndex.get(new BlockPosKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
        return id == null ? Optional.empty() : get(id);
    }

    public Collection<InstallationRecord> listAll() {
        return Collections.unmodifiableCollection(installationsById.values());
    }

    public List<InstallationRecord> listByOwner(UUID owner) {
        if (owner == null) {
            return List.of();
        }
        List<InstallationRecord> out = new ArrayList<>();
        for (InstallationRecord rec : installationsById.values()) {
            if (owner.equals(rec.owner())) {
                out.add(rec);
            }
        }
        return List.copyOf(out);
    }

    public int countByOwnerAndType(UUID owner, LoungeType type) {
        int count = 0;
        for (InstallationRecord rec : installationsById.values()) {
            if (owner.equals(rec.owner()) && rec.type() == type) {
                count++;
            }
        }
        return count;
    }

    /** B-304公共卓シード用: 種別・ワールド・原点・向きが完全一致する既存設置を返す。 */
    public Optional<InstallationRecord> findExactInstallation(
            LoungeType type, String world, BlockPos origin, Facing facing) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        for (InstallationRecord rec : installationsById.values()) {
            if (rec.type() == type
                    && rec.world().equals(world)
                    && rec.origin().equals(origin)
                    && rec.facing() == facing) {
                return Optional.of(rec);
            }
        }
        return Optional.empty();
    }

    /**
     * B-304公共卓の冪等ensure（設計 §3.6）: 同一footprintに要求所有者の卓が既存なら
     * {@code blockIndex} と3Dビジュアルを冪等同期してtrueを返す（重複DB行を作らない）。
     * 別所有者・部分重複の競合がある場合は上書きせず警告してfalse（Fail-Closed）。
     * 未設置の場合はDB保存→ランタイム登録→{@code blockIndex}登録→{@code spawnVisuals}までを一貫実行する。
     * 所有者は広場公共設備では {@code PLAZA_SYSTEM_OWNER} が渡される。これにより一般プレイヤーからの
     * 回収・フェルト変更・ランプ切替は既存の所有者照合で拒否され、着席・プレイのみ開放される。
     */
    public synchronized boolean ensurePublicInstallation(
            LoungeType type, UUID owner, String world, BlockPos origin, Facing facing) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        if (shuttingDown) {
            logWarning("plaza public installation skipped (manager shutting down) type=" + type, null);
            return false;
        }
        Optional<InstallationRecord> exact = findExactInstallation(type, world, origin, facing);
        if (exact.isPresent()) {
            InstallationRecord rec = exact.get();
            if (!owner.equals(rec.owner())) {
                logWarning("plaza public installation conflict (foreign owner) type=" + type
                        + " world=" + world + " origin=" + origin + " existingOwner=" + rec.owner(), null);
                return false;
            }
            indexInstallation(rec);
            try {
                spawnVisuals(rec);
            } catch (RuntimeException ex) {
                logWarning("plaza public installation visuals resync deferred type=" + type
                        + " id=" + rec.id(), ex);
            }
            return true;
        }
        // 部分重複（完全一致でない競合設置物）は上書きしない。
        Set<BlockPos> candidate = new HashSet<>(indexedBlockPositions(type, origin, facing));
        for (InstallationRecord rec : installationsById.values()) {
            if (!rec.world().equals(world)) {
                continue;
            }
            for (BlockPos bp : indexedBlockPositions(rec.type(), rec.origin(), rec.facing())) {
                if (candidate.contains(bp)) {
                    logWarning("plaza public installation conflict (footprint overlap) type=" + type
                            + " world=" + world + " origin=" + origin
                            + " conflictingId=" + rec.id() + " owner=" + rec.owner(), null);
                    return false;
                }
            }
        }
        if (hasSpatialOverlap(blockIndex, world, type, origin, facing)) {
            logWarning("plaza public installation conflict (blockIndex overlap) type=" + type
                    + " world=" + world + " origin=" + origin, null);
            return false;
        }
        long now = System.currentTimeMillis();
        InstallationRecord rec = new InstallationRecord(
                UUID.randomUUID().toString(),
                type,
                owner,
                world,
                origin.x(),
                origin.y(),
                origin.z(),
                facing,
                FeltTheme.GREEN,
                true,
                now,
                now);
        try {
            db.insertInstallation(rec);
        } catch (IOException ex) {
            logWarning("plaza public installation DB insert failed type=" + type
                    + " world=" + world + " origin=" + origin, ex);
            return false;
        }
        installationsById.put(rec.id(), rec);
        indexInstallation(rec);
        try {
            spawnVisuals(rec);
        } catch (RuntimeException ex) {
            // DB＋ランタイム登録は確定済み。ビジュアルはEntitiesLoad/再シードで冪等に再同期される。
            logWarning("plaza public installation visuals deferred type=" + type + " id=" + rec.id(), ex);
        }
        return true;
    }

    public Optional<InstallationRecord> findNearest(Location loc, LoungeType typeFilter, double maxDist) {
        if (loc == null || loc.getWorld() == null) {
            return Optional.empty();
        }
        String worldName = loc.getWorld().getName();
        double bestDistSq = maxDist * maxDist;
        InstallationRecord best = null;
        for (InstallationRecord rec : installationsById.values()) {
            if (!worldName.equals(rec.world())) {
                continue;
            }
            if (typeFilter != null && rec.type() != typeFilter) {
                continue;
            }
            Vec3 center = centerFor(rec);
            double dx = loc.getX() - center.x();
            double dy = loc.getY() - center.y();
            double dz = loc.getZ() - center.z();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= bestDistSq) {
                bestDistSq = d2;
                best = rec;
            }
        }
        return Optional.ofNullable(best);
    }

    public Optional<InstallationRecord> findByIdOrPrefix(String query, UUID ownerFilter) {
        if (query == null || query.isBlank()) {
            return Optional.empty();
        }
        String trimmed = query.trim();
        InstallationRecord exact = installationsById.get(trimmed);
        if (exact != null && (ownerFilter == null || ownerFilter.equals(exact.owner()))) {
            return Optional.of(exact);
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (InstallationRecord rec : installationsById.values()) {
            if (ownerFilter != null && !ownerFilter.equals(rec.owner())) {
                continue;
            }
            if (rec.id().toLowerCase(Locale.ROOT).startsWith(lower)) {
                return Optional.of(rec);
            }
        }
        return Optional.empty();
    }

    // ---- Placement / Pickup / Customization ----

    public boolean place(Player player, LoungeType type, Block clickedBlock, BlockFace clickedFace) {
        return place(player, type, clickedBlock, clickedFace, EquipmentSlot.HAND);
    }

    public boolean place(
            Player player, LoungeType type, Block clickedBlock, BlockFace clickedFace, EquipmentSlot hand) {
        if (player == null || type == null || clickedBlock == null || clickedFace == null) {
            return false;
        }
        World world = clickedBlock.getWorld();
        if (config.isDisallowedWorld(world.getName())) {
            LoungeTexts.sendError(player, "このワールドにはラウンジ家具を設置できません。");
            return false;
        }
        boolean isAdmin = player.hasPermission("fugu.lounge.admin");
        int limit = isAdmin ? ADMIN_MAX_PER_TYPE : config.placementLimit(type);
        if (countByOwnerAndType(player.getUniqueId(), type) >= limit) {
            LoungeTexts.sendError(player, type.displayName() + " の設置上限 (" + limit + " 台) に達しています。");
            return false;
        }

        Facing facing;
        BlockPos origin;
        if (type == LoungeType.BILLIARDS
                || type == LoungeType.POKER_TABLE
                || type == LoungeType.ROULETTE_TABLE
                || type == LoungeType.BLACKJACK_TABLE
                || type == LoungeType.LIFE_GAME_TABLE) {
            if (clickedFace != BlockFace.UP) {
                LoungeTexts.sendWarn(player, type.displayName() + "は平らな床の上面を右クリックして設置してください。");
                return false;
            }
            Vector dir = player.getLocation().getDirection();
            facing = Facing.fromLookDirection(dir.getX(), dir.getZ());
            BlockPos clickedPos = new BlockPos(clickedBlock.getX(), clickedBlock.getY(), clickedBlock.getZ());
            origin = resolveValidTableOrigin(world, clickedPos, facing, type, player);
            if (origin == null) {
                return false;
            }
        } else if (type == LoungeType.CARD_TABLE) {
            if (clickedFace != BlockFace.UP) {
                LoungeTexts.sendWarn(player, "カードテーブルは平らな床の上面を右クリックして設置してください。");
                return false;
            }
            Vector dir = player.getLocation().getDirection();
            facing = Facing.fromLookDirection(dir.getX(), dir.getZ());
            BlockPos clickedPos = new BlockPos(clickedBlock.getX(), clickedBlock.getY(), clickedBlock.getZ());
            origin = resolveValidCardTableOrigin(world, clickedPos, facing, player);
            if (origin == null) {
                return false;
            }
        } else {
            facing = switch (clickedFace) {
                case NORTH -> Facing.NORTH;
                case SOUTH -> Facing.SOUTH;
                case EAST -> Facing.EAST;
                case WEST -> Facing.WEST;
                default -> null;
            };
            if (facing == null) {
                LoungeTexts.sendWarn(player, "ダーツボードは垂直な壁の側面 (北・南・東・西) を右クリックして設置してください。");
                return false;
            }
            origin = new BlockPos(clickedBlock.getX(), clickedBlock.getY(), clickedBlock.getZ());
            if (!validateDartsSpace(world, origin, facing, player)) {
                return false;
            }
        }

        long now = System.currentTimeMillis();
        String installId = UUID.randomUUID().toString();
        InstallationRecord rec = new InstallationRecord(
                installId,
                type,
                player.getUniqueId(),
                world.getName(),
                origin.x(),
                origin.y(),
                origin.z(),
                facing,
                FeltTheme.GREEN,
                true,
                now,
                now);

        // Reception gates ([P0-1]): placements are financial-adjacent writes, so they require
        // completed startup recovery, and one in-flight placement per player at a time.
        if (!db.isStartupRecoveryComplete()) {
            LoungeTexts.sendError(player, "経済システムの起動復旧が完了していないため設置できません。しばらくしてから再度お試しください。");
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (!tryBeginPlacement(inFlightPlacements, playerId)) {
            LoungeTexts.sendWarn(player, "現在、設置処理中です。しばらくお待ちください。");
            return false;
        }

        // Reserve the space in memory first so overlapping placements cannot race the async DB
        // write, and pre-consume one item on the main thread at the same moment ([P0-1]). The
        // item is therefore spent before any async window in which the slot could be switched,
        // the item moved/dropped, or the player disconnected — the placement can never become
        // free. A failed insert rolls the reservation back and returns the item (directly, or
        // through a durable entitlement when that is not possible).
        installationsById.put(installId, rec);
        indexInstallation(rec);

        boolean preConsumed = false;
        if (player.getGameMode() != GameMode.CREATIVE) {
            ItemStack held = hand == EquipmentSlot.OFF_HAND
                    ? player.getInventory().getItemInOffHand()
                    : player.getInventory().getItemInMainHand();
            if (LoungeItems.parsePlaceableType(held).filter(type::equals).isEmpty()) {
                rollbackPlace(rec);
                endPlacement(inFlightPlacements, playerId);
                LoungeTexts.sendError(player, "手元の家具アイテムが設置対象と一致しません。");
                return false;
            }
            consumeOneFromHand(player, hand);
            preConsumed = true;
        }
        final boolean consumed = preConsumed;

        if (Bukkit.getServer() == null) {
            try {
                db.insertInstallation(rec);
                finishPlaceSuccess(player, type, rec);
                return true;
            } catch (IOException ex) {
                rollbackPlace(rec);
                returnPlaceItemOnFailure(player, type, consumed);
                logWarning("Failed to insert lounge installation", ex);
                LoungeTexts.sendError(player, "家具の保存に失敗しました。しばらくしてからお試しください。");
                return false;
            } finally {
                endPlacement(inFlightPlacements, playerId);
            }
        }

        db.callAsync(() -> {
                    db.insertInstallation(rec);
                    return null;
                })
                .whenComplete((ignored, ex) -> {
                    endPlacement(inFlightPlacements, playerId);
                    runOnMainThread(() -> {
                        if (!isPluginEnabled()) {
                            return;
                        }
                        if (ex == null) {
                            finishPlaceSuccess(player, type, rec);
                        } else {
                            rollbackPlace(rec);
                            returnPlaceItemOnFailure(player, type, consumed);
                            logWarning("Failed to insert lounge installation", ex);
                            if (player.isOnline()) {
                                LoungeTexts.sendError(player, "家具の保存に失敗しました。しばらくしてからお試しください。");
                            }
                        }
                    });
                });
        return true;
    }

    private void rollbackPlace(InstallationRecord rec) {
        installationsById.remove(rec.id());
        unindexInstallation(rec);
    }

    /**
     * Returns a pre-consumed placement item after a failed insert ([P0-1]): straight back to
     * the inventory when the player is online with a free slot, otherwise through a durable
     * PICKUP entitlement (delivered on join / when space frees) so the item is never lost.
     */
    private void returnPlaceItemOnFailure(Player player, LoungeType type, boolean preConsumed) {
        if (!preConsumed) {
            return;
        }
        UUID playerId = player.getUniqueId();
        Player online = onlinePlayerOrNull(playerId);
        boolean hasEmptySlot = online != null && online.getInventory().firstEmpty() != -1;
        if (shouldReturnConsumedPlaceItemToInventory(preConsumed, online != null, hasEmptySlot)) {
            Map<Integer, ItemStack> leftover =
                    online.getInventory().addItem(LoungeItems.createPlaceableItem(type));
            if (leftover.isEmpty()) {
                return;
            }
            // Inventory filled concurrently: fall through to the durable entitlement.
        }
        issuePlaceRollbackEntitlement(playerId, type);
    }

    private void issuePlaceRollbackEntitlement(UUID playerId, LoungeType type) {
        UUID opId = UUID.randomUUID();
        LoungeClaimService svc = resolveClaimService();
        long now = System.currentTimeMillis();
        svc.registerPickupIntent(opId, playerId, type, "place-rollback", now)
                .thenCompose(intent -> intent != null && intent.outcome() == PayOutcome.OK
                        ? svc.confirmPickupEntitled(opId, System.currentTimeMillis())
                        : CompletableFuture.completedFuture(intent))
                .thenCompose(confirmed -> confirmed != null && confirmed.isEntitled()
                        ? svc.deliverPending(opId, itemDeliverer, System.currentTimeMillis())
                        : CompletableFuture.completedFuture(confirmed))
                .whenComplete((outcome, err) -> {
                    boolean held = err == null && outcome != null && outcome.isEntitled();
                    boolean delivered = err == null && outcome != null && outcome.isDelivered();
                    if (!held && !delivered) {
                        logSevere("Failed to preserve pre-consumed placement item: player="
                                + playerId + " type=" + type + " opId=" + opId
                                + (err != null ? " err=" + err : " outcome=" + outcome));
                    }
                });
    }

    private void finishPlaceSuccess(Player player, LoungeType type, InstallationRecord rec) {
        spawnVisuals(rec);
        if (Bukkit.getServer() != null) {
            World world = player.getWorld();
            Location soundLoc = new Location(world, rec.x() + 0.5, rec.y() + 0.5, rec.z() + 0.5);
            world.playSound(soundLoc, Sound.BLOCK_WOOD_PLACE, SoundCategory.BLOCKS, 0.9f, 1.0f);
        }
        if (player.isOnline()) {
            String shortId = rec.id().substring(0, 8);
            LoungeTexts.sendSuccess(player, type.displayName() + " [ID:" + shortId + "] を設置しました！");
        }
    }

    public boolean pickup(Player actor, String installId, boolean adminOverride) {
        InstallationRecord rec = installationsById.get(installId);
        if (rec == null) {
            if (actor != null) {
                LoungeTexts.sendError(actor, "指定された家具が見つかりません。");
            }
            return false;
        }
        boolean isOwner = actor != null && actor.getUniqueId().equals(rec.owner());
        if (!isOwner && !adminOverride) {
            if (actor != null) {
                LoungeTexts.sendError(actor, "この家具は所有者または管理者のみ回収できます。");
            }
            return false;
        }
        // Admin recovery for roulette/blackjack: unseat merely-waiting players first. Locked
        // bets or settling seats still block the removal outright.
        if (adminOverride && rec.type() == LoungeType.ROULETTE_TABLE && rouletteManager != null) {
            if (!rouletteManager.forceUnseatNonLockedPlayers(installId)) {
                if (actor != null) {
                    LoungeTexts.sendError(actor, "ベット確定中または精算中のプレイヤーがいるため撤去できません。");
                }
                return false;
            }
        } else if (adminOverride && rec.type() == LoungeType.BLACKJACK_TABLE && blackjackManager != null) {
            if (!blackjackManager.forceUnseatNonLockedPlayers(installId)) {
                if (actor != null) {
                    LoungeTexts.sendError(actor, "ベット確定中または精算中のプレイヤーがいるため撤去できません。");
                }
                return false;
            }
        } else if (adminOverride && rec.type() == LoungeType.LIFE_GAME_TABLE && lifeGameManager != null) {
            if (!lifeGameManager.forceUnseatNonLockedPlayers(installId)) {
                if (actor != null) {
                    LoungeTexts.sendError(actor, "対局進行中または精算中のプレイヤーがいるため撤去できません。");
                }
                return false;
            }
        }
        boolean activeMatch = switch (rec.type()) {
            case BILLIARDS -> billiardManager.hasActiveMatch(installId);
            case DARTS -> dartManager.hasActiveMatch(installId);
            case CARD_TABLE, POKER_TABLE -> cardGameManager != null && cardGameManager.hasActiveMatch(installId);
            case ROULETTE_TABLE -> rouletteManager != null && rouletteManager.hasActiveMatch(installId);
            case BLACKJACK_TABLE -> blackjackManager != null && blackjackManager.hasActiveMatch(installId);
            case LIFE_GAME_TABLE -> lifeGameManager != null && lifeGameManager.hasActiveMatch(installId);
        };
        if (activeMatch) {
            if (actor != null) {
                LoungeTexts.sendError(actor, "試合中またはロビー待機中のため回収できません (先に /lounge leave で終了してください)。");
            }
            return false;
        }
        if (!inFlightPickups.add(installId)) {
            if (actor != null) {
                LoungeTexts.sendWarn(actor, "現在、この家具の回収処理中です。しばらくお待ちください。");
            }
            return false;
        }

        if (isOwner && actor != null && actor.isOnline()) {
            if (!db.isAcceptingFinancialOps()) {
                inFlightPickups.remove(installId);
                LoungeTexts.sendError(actor, "経済システムの起動復旧が完了していないため回収できません。しばらくしてから再度お試しください。");
                return false;
            }
            return pickupOwnerWithEntitlement(actor, rec);
        }
        return pickupAdminRemote(actor, rec);
    }

    /**
     * Owner pickup through the entitlement contract: durable pickup INTENT first, then the
     * installation row is deleted, then the claim becomes ENTITLED and is delivered. A full or
     * offline inventory keeps the ENTITLED claim (never dropped at the feet) for later delivery.
     */
    private boolean pickupOwnerWithEntitlement(Player actor, InstallationRecord rec) {
        String installId = rec.id();
        UUID opId = UUID.randomUUID();
        LoungeClaimService svc = resolveClaimService();
        long now = System.currentTimeMillis();
        svc.registerPickupIntent(opId, actor.getUniqueId(), rec.type(), installId, now)
                .thenCompose(intent -> {
                    if (intent == null || intent.outcome() != PayOutcome.OK) {
                        return CompletableFuture.<LoungeClaimService.ClaimOutcome>completedFuture(null);
                    }
                    return db.callAsync(() -> db.deleteInstallation(installId))
                            .thenCompose(deleted -> {
                                if (!Boolean.TRUE.equals(deleted)) {
                                    return CompletableFuture.<LoungeClaimService.ClaimOutcome>completedFuture(null);
                                }
                                runOnMainThread(() -> {
                                    if (isPluginEnabled()) {
                                        installationsById.remove(installId);
                                        unindexInstallation(rec);
                                        despawnVisuals(rec);
                                    }
                                });
                                return svc.confirmPickupEntitled(opId, System.currentTimeMillis())
                                        .thenCompose(confirmed -> svc.deliverPending(
                                                opId, itemDeliverer, System.currentTimeMillis()));
                            });
                })
                .whenComplete((outcome, err) -> runOnMainThread(() -> {
                    inFlightPickups.remove(installId);
                    if (!isPluginEnabled() || !actor.isOnline()) {
                        return;
                    }
                    if (err == null && outcome != null && outcome.isDelivered()) {
                        LoungeTexts.sendSuccess(actor, rec.type().displayName()
                                + " [ID:" + installId.substring(0, 8) + "] を撤去しました（アイテムを回収）");
                    } else if (err == null && outcome != null && outcome.isEntitled()) {
                        LoungeTexts.sendSuccess(actor, rec.type().displayName()
                                + " [ID:" + installId.substring(0, 8) + "] を撤去しました");
                        LoungeTexts.sendInfo(actor,
                                "インベントリ満杯のため受取権を保持しました。空きを作ると自動で受け取れます。");
                    } else {
                        logWarning("Failed to complete lounge pickup entitlement for " + installId, err);
                        LoungeTexts.sendError(actor, "家具の回収保存に失敗しました。しばらくしてから再度お試しください。");
                    }
                }));
        return true;
    }

    /** Admin/console removal: async DB delete, in-memory removal on the main thread, no item return. */
    private boolean pickupAdminRemote(Player actor, InstallationRecord rec) {
        String installId = rec.id();
        db.callAsync(() -> db.deleteInstallation(installId))
                .whenComplete((deleted, err) -> runOnMainThread(() -> {
                    inFlightPickups.remove(installId);
                    if (!isPluginEnabled()) {
                        return;
                    }
                    if (err == null && Boolean.TRUE.equals(deleted)) {
                        installationsById.remove(installId);
                        unindexInstallation(rec);
                        despawnVisuals(rec);
                        if (actor != null && actor.isOnline()) {
                            LoungeTexts.sendSuccess(actor, rec.type().displayName()
                                    + " [ID:" + installId.substring(0, 8) + "] を撤去しました（管理者撤去）");
                        }
                    } else {
                        logWarning("Failed to delete lounge installation " + installId, err);
                        if (actor != null && actor.isOnline()) {
                            LoungeTexts.sendError(actor, "家具の撤去保存に失敗しました。");
                        }
                    }
                }));
        return true;
    }

    public boolean updateTheme(Player actor, String installId, FeltTheme theme) {
        if (actor == null || installId == null || theme == null) {
            return false;
        }
        InstallationRecord rec = installationsById.get(installId);
        if (rec == null || rec.type() == LoungeType.DARTS) {
            LoungeTexts.sendError(actor, "ラシャ色を変更できるテーブルが見つかりません。");
            return false;
        }
        if (!actor.getUniqueId().equals(rec.owner()) && !actor.hasPermission("fugu.lounge.admin")) {
            LoungeTexts.sendError(actor, "テーブルの見た目は所有者または管理者のみ変更できます。");
            return false;
        }
        if (isMatchPlayingOnTable(rec, installId)) {
            LoungeTexts.sendError(actor, "試合中はラシャ色を変更できません。");
            return false;
        }
        long now = System.currentTimeMillis();
        InstallationRecord updated = new InstallationRecord(
                rec.id(), rec.type(), rec.owner(), rec.world(), rec.x(), rec.y(), rec.z(),
                rec.facing(), theme, rec.lampEnabled(), rec.createdAtMs(), now);
        installationsById.put(installId, updated);
        refreshTableVisuals(updated);
        db.callAsync(() -> {
                    db.updateInstallationThemeAndLamp(installId, theme, rec.lampEnabled(), now);
                    return null;
                })
                .whenComplete((ignored, ex) -> {
                    if (ex != null) {
                        runOnMainThread(() -> {
                            if (!isPluginEnabled()) {
                                return;
                            }
                            installationsById.put(installId, rec);
                            refreshTableVisuals(rec);
                            logWarning("Failed to update felt theme for " + installId, ex);
                            LoungeTexts.sendError(actor, "設定の保存に失敗しました。");
                        });
                    }
                });
        LoungeTexts.sendSuccess(actor, "ラシャ色を " + theme.displayName() + " に変更しました。");
        return true;
    }

    public boolean toggleLamp(Player actor, String installId) {
        if (actor == null || installId == null) {
            return false;
        }
        InstallationRecord rec = installationsById.get(installId);
        if (rec == null || rec.type() == LoungeType.DARTS) {
            LoungeTexts.sendError(actor, "ランプを設定できるテーブルが見つかりません。");
            return false;
        }
        if (!actor.getUniqueId().equals(rec.owner()) && !actor.hasPermission("fugu.lounge.admin")) {
            LoungeTexts.sendError(actor, "ランプ設定は所有者または管理者のみ変更できます。");
            return false;
        }
        if (isMatchPlayingOnTable(rec, installId)) {
            LoungeTexts.sendError(actor, "試合中はランプ設定を変更できません。");
            return false;
        }
        boolean nextLamp = !rec.lampEnabled();
        long now = System.currentTimeMillis();
        InstallationRecord updated = new InstallationRecord(
                rec.id(), rec.type(), rec.owner(), rec.world(), rec.x(), rec.y(), rec.z(),
                rec.facing(), rec.feltTheme(), nextLamp, rec.createdAtMs(), now);
        installationsById.put(installId, updated);
        refreshTableVisuals(updated);
        db.callAsync(() -> {
                    db.updateInstallationThemeAndLamp(installId, rec.feltTheme(), nextLamp, now);
                    return null;
                })
                .whenComplete((ignored, ex) -> {
                    if (ex != null) {
                        runOnMainThread(() -> {
                            if (!isPluginEnabled()) {
                                return;
                            }
                            installationsById.put(installId, rec);
                            refreshTableVisuals(rec);
                            logWarning("Failed to toggle lamp for " + installId, ex);
                            LoungeTexts.sendError(actor, "設定の保存に失敗しました。");
                        });
                    }
                });
        LoungeTexts.sendSuccess(actor, "頭上ランプを " + (nextLamp ? "ON" : "OFF") + " にしました。");
        return true;
    }

    private boolean isMatchPlayingOnTable(InstallationRecord rec, String installId) {
        if (rec.type() == LoungeType.BILLIARDS) {
            if (billiardManager.hasActiveMatch(installId)) {
                var sessionOpt = billiardManager.sessionForInstall(installId);
                return sessionOpt.isPresent()
                        && sessionOpt.get().state() != dev.fugu.lounge.billiards.BilliardSession.State.LOBBY;
            }
            return false;
        }
        if ((rec.type() == LoungeType.CARD_TABLE || rec.type() == LoungeType.POKER_TABLE)
                && cardGameManager != null && cardGameManager.hasActiveMatch(installId)) {
            var sessionOpt = cardGameManager.sessionForInstall(installId);
            return sessionOpt.isPresent() && sessionOpt.get().state() != CardGameSession.State.LOBBY;
        }
        if (rec.type() == LoungeType.ROULETTE_TABLE && rouletteManager != null) {
            return rouletteManager.isSpinningOnTable(installId);
        }
        if (rec.type() == LoungeType.BLACKJACK_TABLE && blackjackManager != null) {
            return blackjackManager.isRoundInProgress(installId);
        }
        if (rec.type() == LoungeType.LIFE_GAME_TABLE && lifeGameManager != null) {
            return lifeGameManager.runtimeForInstall(installId)
                    .map(rt -> rt.state() == LifeGameManager.RuntimeState.LOCKING
                            || rt.state() == LifeGameManager.RuntimeState.ROLLBACK_PENDING
                            || rt.state() == LifeGameManager.RuntimeState.PLAYING
                            || rt.state() == LifeGameManager.RuntimeState.SETTLEMENT_PENDING)
                    .orElse(false);
        }
        return false;
    }

    private void refreshTableVisuals(InstallationRecord updated) {
        if (updated.type() == LoungeType.BILLIARDS) {
            billiardManager.refreshVisuals(updated);
        } else if ((updated.type() == LoungeType.CARD_TABLE || updated.type() == LoungeType.POKER_TABLE)
                && cardGameManager != null) {
            cardGameManager.refreshVisuals(updated);
        } else if (updated.type() == LoungeType.ROULETTE_TABLE && rouletteManager != null) {
            rouletteManager.refreshVisuals(updated);
        } else if (updated.type() == LoungeType.BLACKJACK_TABLE && blackjackManager != null) {
            blackjackManager.refreshVisuals(updated);
        } else if (updated.type() == LoungeType.LIFE_GAME_TABLE && lifeGameManager != null) {
            lifeGameManager.refreshVisuals(updated);
        }
    }

    // ---- B-238 common purchase (2-step quote/commit via TraderEquipmentService, 100% SINK) ----

    /** Pure public-purchase gate (B-235 §3.1: LIFE_GAME_TABLE stays locked until B-238 opens it). */
    public static boolean isPublicPurchaseAllowed(LoungeConfig cfg, LoungeType type) {
        if (cfg == null || type == null) {
            return false;
        }
        return type != LoungeType.LIFE_GAME_TABLE || cfg.lifeGamePublicPurchaseEnabled();
    }

    /**
     * Step 1 of the B-238 two-step common purchase (design §6.2): validates every lounge gate,
     * then asks {@code TraderEquipmentService} (via {@code fugu-core-api} only, no villager-bridge
     * dependency) for a durable single-use quote and tells the player to confirm with {@code
     * /lounge buy confirm <quoteId>} within the quote TTL. The pre-purchase inventory-full check
     * is kept. Nothing is charged in this step.
     */
    public void requestEquipmentQuote(Player player, LoungeType type) {
        if (player == null || type == null) {
            return;
        }
        if (!isPublicPurchaseAllowed(config, type)) {
            LoungeTexts.sendWarn(player,
                    type.displayName() + " は現在建築士トビの解放準備中のため一般購入できません（管理者試遊卓のみ利用可能）。");
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!db.isAcceptingFinancialOps()) {
            LoungeTexts.sendError(player, "経済システムの起動復旧が完了していないため購入できません。しばらくしてから再度お試しください。");
            return;
        }
        if (!legacyPurchaseGateOpenCheck.getAsBoolean()) {
            LoungeTexts.sendError(player, "旧購入データの移行ゲートが閉じています。移行完了後に購入できます。");
            return;
        }
        if (purchaseBlockedCheck.test(playerId)) {
            LoungeTexts.sendWarn(player, "現在、対戦のコイン精算処理中です。完了後に再度お試しください。");
            return;
        }
        if (inFlightPurchases.contains(playerId)) {
            LoungeTexts.sendWarn(player, "現在、前回の購入処理を確認中です。しばらくお待ちください。");
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            LoungeTexts.sendError(player, "インベントリに1枠以上の空きが必要です。");
            return;
        }
        TraderEquipmentService equipment = equipmentService();
        Optional<ControlContext> ctx = controlContext();
        java.util.OptionalLong connectionEpoch = connectionEpoch(playerId);
        if (equipment == null || ctx.isEmpty() || connectionEpoch.isEmpty()) {
            LoungeTexts.sendError(player, "共通購入サービスが現在利用できません。しばらくしてからお試しください。");
            return;
        }
        pruneExpiredPendingQuotes(playerId, System.currentTimeMillis());
        long viewEpoch = viewEpochs
                .computeIfAbsent(playerId, id -> new java.util.concurrent.atomic.AtomicLong(0L))
                .incrementAndGet();
        String stableKey = LoungeEquipmentProvider.stableKeyFor(type);
        inFlightPurchases.add(playerId);
        CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> future;
        try {
            future = equipment.createEquipmentQuoteAsync(
                    new TraderEquipmentService.EquipmentQuoteRequest(
                            playerId, LoungeEquipmentProvider.PROVIDER_ID, stableKey, "",
                            "lounge", connectionEpoch.getAsLong(), viewEpoch, ctx.get()));
        } catch (RuntimeException ex) {
            inFlightPurchases.remove(playerId);
            LoungeTexts.sendError(player, "見積発行に失敗しました。しばらくしてからお試しください。");
            return;
        }
        if (future == null) {
            inFlightPurchases.remove(playerId);
            LoungeTexts.sendError(player, "見積発行に失敗しました。しばらくしてからお試しください。");
            return;
        }
        future.whenComplete((result, err) -> {
            inFlightPurchases.remove(playerId);
            if (shuttingDown || !isPluginEnabled()) {
                return;
            }
            runOnMainThread(() -> {
                Player online = onlinePlayerOrNull(playerId);
                if (online == null) {
                    return;
                }
                if (err != null || result == null || !result.ok()) {
                    String reason = result == null || result.rejectReasonOrNull() == null
                            ? "UNKNOWN"
                            : result.rejectReasonOrNull().name();
                    LoungeTexts.sendError(online, "購入できませんでした (" + reason + ")。");
                    return;
                }
                long expiresAtMs = parseExpiresAtMs(result.expiresAtUtcOrNull());
                pendingQuotes.put(result.quoteIdOrNull(), new PendingQuote(
                        result.quoteIdOrNull(), playerId, type, stableKey,
                        result.priceMinor(), result.catalogGeneration(), result.viewEpoch(), expiresAtMs));
                LoungeTexts.sendSuccess(online, type.displayName() + " の見積を発行しました ("
                        + LoungeTexts.formatCoins(result.priceMinor()) + " / 100% SINK)。");
                LoungeTexts.sendInfo(online,
                        "確定する場合は60秒以内に /lounge buy confirm " + result.quoteIdOrNull()
                                + " を実行してください。");
            });
        });
    }

    /**
     * Step 2 of the B-238 two-step common purchase: consumes the remembered quote into a durable
     * Core order via {@code commitEquipmentPurchaseAsync}. The quote id doubles as the stable
     * client request id, so a replayed confirm is idempotent at the coordinator. On success the
     * item arrives as Core mail — payment confirmation and mail receipt stay strictly separate.
     */
    public void confirmEquipmentPurchase(Player player, String quoteId) {
        if (player == null || quoteId == null || quoteId.isBlank()) {
            return;
        }
        String trimmedQuoteId = quoteId.trim();
        UUID playerId = player.getUniqueId();
        PendingQuote pending = pendingQuotes.get(trimmedQuoteId);
        if (pending == null) {
            LoungeTexts.sendError(player,
                    "見積が見つかりません (期限切れの可能性があります)。再度 /lounge buy から見積を発行してください。");
            return;
        }
        if (!pending.playerId().equals(playerId)) {
            LoungeTexts.sendError(player, "その見積は他のプレイヤーのものです。");
            return;
        }
        if (!legacyPurchaseGateOpenCheck.getAsBoolean()) {
            LoungeTexts.sendError(player, "旧購入データの移行ゲートが閉じています。移行完了後に購入できます。");
            return;
        }
        if (purchaseBlockedCheck.test(playerId)) {
            LoungeTexts.sendWarn(player, "現在、対戦のコイン精算処理中です。完了後に再度お試しください。");
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            LoungeTexts.sendError(player, "インベントリに1枠以上の空きが必要です。空きを作ってから再度確定してください。");
            return;
        }
        TraderEquipmentService equipment = equipmentService();
        Optional<ControlContext> ctx = controlContext();
        java.util.OptionalLong connectionEpoch = connectionEpoch(playerId);
        if (equipment == null || ctx.isEmpty() || connectionEpoch.isEmpty()) {
            LoungeTexts.sendError(player, "共通購入サービスが現在利用できません。しばらくしてからお試しください。");
            return;
        }
        if (!pendingQuotes.remove(trimmedQuoteId, pending)) {
            LoungeTexts.sendWarn(player, "この見積はすでに確定処理中です。しばらくお待ちください。");
            return;
        }
        TraderEquipmentService.EquipmentPurchaseRequest request = buildCommitRequest(
                pending, connectionEpoch.getAsLong(), ctx.get());
        CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> future;
        try {
            future = equipment.commitEquipmentPurchaseAsync(request);
        } catch (RuntimeException ex) {
            LoungeTexts.sendError(player, "購入確定に失敗しました。見積は失効済みです。再度 /lounge buy からお試しください。");
            return;
        }
        if (future == null) {
            LoungeTexts.sendError(player, "購入確定に失敗しました。見積は失効済みです。再度 /lounge buy からお試しください。");
            return;
        }
        future.whenComplete((result, err) -> {
            if (err != null) {
                // Outcome unknown here: keep the pending quote so the player can retry the
                // confirm within its TTL (the coordinator is idempotent by quote id).
                if (!shuttingDown && isPluginEnabled()) {
                    pendingQuotes.putIfAbsent(pending.quoteId(), pending);
                }
            }
            if (shuttingDown || !isPluginEnabled()) {
                return;
            }
            runOnMainThread(() -> {
                Player online = onlinePlayerOrNull(playerId);
                if (online == null) {
                    return;
                }
                if (err != null) {
                    LoungeTexts.sendWarn(online,
                            "購入結果を確認中です。注文が確定済みの場合は二重課金されません — "
                                    + "/lounge buy confirm " + pending.quoteId()
                                    + " で再確認するか、/fugu claim を確認してください。");
                    return;
                }
                if (result != null && result.ok()) {
                    LoungeTexts.sendSuccess(online, pending.type().displayName()
                            + " の購入が確定しました (" + LoungeTexts.formatCoins(pending.priceMinor()) + " / 100% SINK)。");
                    LoungeTexts.sendInfo(online,
                            "決済完了。アイテムは郵便で届きます — /fugu claim で受け取ってください。");
                    return;
                }
                String reason = result == null || result.rejectReasonOrNull() == null
                        ? "UNKNOWN"
                        : result.rejectReasonOrNull().name();
                String outcome = result == null ? "" : " [" + result.outcomeCode() + "]";
                LoungeTexts.sendError(online, "購入が成立しませんでした (" + reason + outcome
                        + ")。確定済みの注文がある場合は /fugu claim を確認してください。");
            });
        });
    }

    /** Builds the Phase B purchase request: the quote id is the stable client request id. */
    public static TraderEquipmentService.EquipmentPurchaseRequest buildCommitRequest(
            PendingQuote pending, long connectionEpoch, ControlContext controlContext) {
        Objects.requireNonNull(pending, "pending");
        Objects.requireNonNull(controlContext, "controlContext");
        return new TraderEquipmentService.EquipmentPurchaseRequest(
                pending.playerId(),
                pending.quoteId(),
                pending.quoteId(),
                "",
                "lounge",
                pending.priceMinor(),
                pending.catalogGeneration(),
                pending.viewEpoch(),
                connectionEpoch,
                controlContext);
    }

    private void pruneExpiredPendingQuotes(UUID playerId, long nowMs) {
        pendingQuotes.values().removeIf(p ->
                p.playerId().equals(playerId) && p.expiresAtMs() > 0L && p.expiresAtMs() < nowMs);
    }

    static long parseExpiresAtMs(String expiresAtUtcOrNull) {
        if (expiresAtUtcOrNull == null || expiresAtUtcOrNull.isBlank()) {
            return 0L;
        }
        try {
            return java.time.Instant.parse(expiresAtUtcOrNull.trim()).toEpochMilli();
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    private TraderEquipmentService equipmentService() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            RegisteredServiceProvider<TraderEquipmentService> rsp =
                    Bukkit.getServicesManager().getRegistration(TraderEquipmentService.class);
            return rsp == null ? null : rsp.getProvider();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private Optional<ControlContext> controlContext() {
        try {
            if (Bukkit.getServer() == null) {
                return Optional.empty();
            }
            RegisteredServiceProvider<ControlPlaneService> rsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (rsp == null) {
                return Optional.empty();
            }
            ControlPlaneService.StatusResult status = rsp.getProvider().status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private java.util.OptionalLong connectionEpoch(UUID playerId) {
        try {
            if (Bukkit.getServer() == null || playerId == null) {
                return java.util.OptionalLong.empty();
            }
            RegisteredServiceProvider<OperationAuthorizationService> rsp =
                    Bukkit.getServicesManager().getRegistration(OperationAuthorizationService.class);
            if (rsp == null || rsp.getProvider() == null) {
                return java.util.OptionalLong.empty();
            }
            return rsp.getProvider().currentConnectionEpoch(playerId);
        } catch (RuntimeException | LinkageError ex) {
            return java.util.OptionalLong.empty();
        }
    }

    /** Periodic driver (40L task): resumes due PICKUP deliveries only (PURCHASE rows never auto-retry). */
    public void processPendingPurchases(long nowMs) {
        if (shuttingDown || !db.isAcceptingFinancialOps()) {
            return;
        }
        if (!claimRetryInFlight.compareAndSet(false, true)) {
            return;
        }
        resolveClaimService().retryDueClaims(nowMs, itemDeliverer)
                .whenComplete((outcomes, err) -> {
                    claimRetryInFlight.set(false);
                    if (err != null) {
                        plugin.getLogger().log(Level.WARNING, "Lounge claim retry failed", err);
                    }
                });
    }

    /** Login hook: delivers every ENTITLED PICKUP claim of the joining player (PURCHASE excluded). */
    public void handlePlayerJoin(Player player) {
        if (player == null || shuttingDown || !db.isAcceptingFinancialOps()) {
            return;
        }
        resolveClaimService().deliverAllEntitled(
                        player.getUniqueId(), itemDeliverer, System.currentTimeMillis())
                .whenComplete((outcomes, err) -> {
                    if (err != null) {
                        plugin.getLogger().log(Level.WARNING, "Lounge entitlement delivery on join failed", err);
                    }
                });
    }

    public boolean tryBeginRefundRetry() {
        return refundRetryInFlight.compareAndSet(false, true);
    }

    public void endRefundRetry() {
        refundRetryInFlight.set(false);
    }

    public void handlePlayerQuit(UUID playerId) {
        // PICKUP entitlement rows are durable in the DB; quitting never drops or refunds them.
        // They are resumed by processPendingPurchases and delivered on the next join. In-memory
        // Step-1 quotes are bound to this connection, so they are discarded on quit.
        if (playerId != null) {
            inFlightPurchases.remove(playerId);
            pendingQuotes.values().removeIf(p -> p.playerId().equals(playerId));
        }
    }

    // ---- Chunk / World Lifecycle & Orphan Sweep ----

    public void onWorldLoad(WorldLoadEvent event) {
        if (shuttingDown || !isPluginEnabled() || event == null) {
            return;
        }
        spawnLoadedWorldInstallations(event.getWorld());
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (shuttingDown || !isPluginEnabled() || event == null) {
            return;
        }
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        String worldName = world.getName();

        if (dbLoadedSuccessfully) {
            for (Entity entity : event.getEntities()) {
                if (isLoungeTaggedEntity(entity)) {
                    String installId = entityInstallId(entity);
                    if (installId == null || !installationsById.containsKey(installId)) {
                        entity.remove();
                    }
                }
            }
        }

        int cx = chunk.getX();
        int cz = chunk.getZ();
        for (InstallationRecord rec : installationsById.values()) {
            if (!worldName.equals(rec.world())) {
                continue;
            }
            if ((rec.x() >> 4) == cx && (rec.z() >> 4) == cz) {
                spawnVisuals(rec);
            }
        }
    }

    public static boolean isLoungeTaggedEntity(Entity entity) {
        if (entity == null || !(entity instanceof Display || entity instanceof Interaction)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        Byte marker = pdc.get(BilliardTableVisuals.KEY_ENTITY_MARKER, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    public static String entityInstallId(Entity entity) {
        if (!isLoungeTaggedEntity(entity)) {
            return null;
        }
        String id = entity.getPersistentDataContainer().get(BilliardTableVisuals.KEY_INSTALL_ID, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? null : id;
    }

    // ---- Internal Helpers ----

    private void spawnLoadedWorldInstallations(World world) {
        if (world == null) {
            return;
        }
        String worldName = world.getName();
        for (InstallationRecord rec : installationsById.values()) {
            if (worldName.equals(rec.world()) && world.isChunkLoaded(rec.x() >> 4, rec.z() >> 4)) {
                spawnVisuals(rec);
            }
        }
    }

    private void spawnVisuals(InstallationRecord rec) {
        switch (rec.type()) {
            case BILLIARDS -> {
                if (billiardManager != null) {
                    billiardManager.spawnVisuals(rec);
                }
            }
            case DARTS -> {
                if (dartManager != null) {
                    dartManager.spawnVisuals(rec);
                }
            }
            case CARD_TABLE, POKER_TABLE -> {
                if (cardGameManager != null) {
                    cardGameManager.spawnVisuals(rec);
                }
            }
            case ROULETTE_TABLE -> {
                if (rouletteManager != null) {
                    rouletteManager.spawnVisuals(rec);
                }
            }
            case BLACKJACK_TABLE -> {
                if (blackjackManager != null) {
                    blackjackManager.spawnVisuals(rec);
                }
            }
            case LIFE_GAME_TABLE -> {
                if (lifeGameManager != null) {
                    lifeGameManager.spawnVisuals(rec);
                }
            }
        }
    }

    private void despawnVisuals(InstallationRecord rec) {
        switch (rec.type()) {
            case BILLIARDS -> {
                if (billiardManager != null) {
                    billiardManager.despawnVisuals(rec.id());
                }
            }
            case DARTS -> {
                if (dartManager != null) {
                    dartManager.despawnVisuals(rec.id());
                }
            }
            case CARD_TABLE, POKER_TABLE -> {
                if (cardGameManager != null) {
                    cardGameManager.despawnVisuals(rec.id());
                }
            }
            case ROULETTE_TABLE -> {
                if (rouletteManager != null) {
                    rouletteManager.despawnVisuals(rec.id());
                }
            }
            case BLACKJACK_TABLE -> {
                if (blackjackManager != null) {
                    blackjackManager.despawnVisuals(rec.id());
                }
            }
            case LIFE_GAME_TABLE -> {
                if (lifeGameManager != null) {
                    lifeGameManager.despawnVisuals(rec.id());
                }
            }
        }
    }

    private void indexInstallation(InstallationRecord rec) {
        for (BlockPos bp : indexedBlockPositions(rec.type(), rec.origin(), rec.facing())) {
            blockIndex.put(BlockPosKey.of(rec.world(), bp), rec.id());
        }
    }

    private void unindexInstallation(InstallationRecord rec) {
        for (BlockPos bp : indexedBlockPositions(rec.type(), rec.origin(), rec.facing())) {
            blockIndex.remove(BlockPosKey.of(rec.world(), bp), rec.id());
        }
    }

    private BlockPos resolveValidTableOrigin(
            World world, BlockPos clickedSupport, Facing facing, LoungeType type, Player player) {
        String lastError = null;
        for (BlockPos candidate : computeBilliardCandidateOrigins(clickedSupport, facing)) {
            String err = validateTableSpace(world, candidate, facing, type);
            if (err == null) {
                return candidate;
            }
            lastError = err;
        }
        if (lastError != null) {
            LoungeTexts.sendError(player, lastError);
        }
        return null;
    }

    private BlockPos resolveValidCardTableOrigin(World world, BlockPos clickedSupport, Facing facing, Player player) {
        String lastError = null;
        for (BlockPos candidate : computeCardTableCandidateOrigins(clickedSupport, facing)) {
            String err = validateCardTableSpace(world, candidate, facing);
            if (err == null) {
                return candidate;
            }
            lastError = err;
        }
        if (lastError != null) {
            LoungeTexts.sendError(player, lastError);
        }
        return null;
    }

    private String validateTableSpace(World world, BlockPos origin, Facing facing, LoungeType type) {
        if (origin.y() < world.getMinHeight() || origin.y() + 1 >= world.getMaxHeight()) {
            return "ワールドの高さ制限を超えるため設置できません。";
        }
        if (hasSpatialOverlap(blockIndex, world.getName(), type, origin, facing)) {
            return "他のラウンジ家具と重なるため設置できません。";
        }
        for (BlockPos floorPos : LoungeGeometry.billiardSupportFloor(origin, facing)) {
            Block b = world.getBlockAt(floorPos.x(), floorPos.y(), floorPos.z());
            if (!isSolidStableBlock(b)) {
                return "3×2 の安定した固体床が必要です (砂・砂利・TNT の上には設置できません)。";
            }
        }
        for (BlockPos airPos : LoungeGeometry.billiardBodyAir(origin, facing)) {
            Block b = world.getBlockAt(airPos.x(), airPos.y(), airPos.z());
            if (!isClearAirSpace(b)) {
                return type.displayName() + " (3×2×高さ2) の空間に障害物があります。";
            }
        }
        return null;
    }

    private String validateCardTableSpace(World world, BlockPos origin, Facing facing) {
        if (origin.y() < world.getMinHeight() || origin.y() + 1 >= world.getMaxHeight()) {
            return "ワールドの高さ制限を超えるため設置できません。";
        }
        if (hasSpatialOverlap(blockIndex, world.getName(), LoungeType.CARD_TABLE, origin, facing)) {
            return "他のラウンジ家具と重なるため設置できません。";
        }
        for (BlockPos floorPos : LoungeGeometry.cardTableSupportFloor(origin, facing)) {
            Block b = world.getBlockAt(floorPos.x(), floorPos.y(), floorPos.z());
            if (!isSolidStableBlock(b)) {
                return "2×2 の安定した固体床が必要です (砂・砂利・TNT の上には設置できません)。";
            }
        }
        for (BlockPos airPos : LoungeGeometry.cardTableBodyAir(origin, facing)) {
            Block b = world.getBlockAt(airPos.x(), airPos.y(), airPos.z());
            if (!isClearAirSpace(b)) {
                return "カードテーブル (2×2×高さ2) の空間に障害物があります。";
            }
        }
        return null;
    }

    private boolean validateDartsSpace(World world, BlockPos origin, Facing facing, Player player) {
        if (origin.y() < world.getMinHeight() || origin.y() >= world.getMaxHeight()) {
            LoungeTexts.sendError(player, "ワールドの高さ制限を超えるため設置できません。");
            return false;
        }
        if (hasSpatialOverlap(blockIndex, world.getName(), LoungeType.DARTS, origin, facing)) {
            LoungeTexts.sendError(player, "他のラウンジ家具と重なるため設置できません。");
            return false;
        }
        Block backing = world.getBlockAt(origin.x(), origin.y(), origin.z());
        if (!isSolidStableBlock(backing)) {
            LoungeTexts.sendError(player, "安定した固体壁が必要です (砂・砂利・TNT には設置できません)。");
            return false;
        }
        BlockPos front = LoungeGeometry.dartFrontAirBlock(origin, facing);
        if (!isClearAirSpace(world.getBlockAt(front.x(), front.y(), front.z()))) {
            LoungeTexts.sendError(player, "ダーツボードの正面に障害物があります。");
            return false;
        }
        BlockPos leftWing = front.offset(-facing.rightX(), 0, -facing.rightZ());
        BlockPos rightWing = front.offset(facing.rightX(), 0, facing.rightZ());
        if (!isClearAirSpace(world.getBlockAt(leftWing.x(), leftWing.y(), leftWing.z()))
                || !isClearAirSpace(world.getBlockAt(rightWing.x(), rightWing.y(), rightWing.z()))) {
            LoungeTexts.sendError(player, "左右のスコア黒板扉を開くため、壁の正面左右 1 マスずつの空間が必要です。");
            return false;
        }
        return true;
    }

    private static boolean isSolidStableBlock(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        if (Bukkit.getServer() == null) {
            return type != null
                    && type != Material.AIR
                    && type != Material.CAVE_AIR
                    && type != Material.VOID_AIR
                    && type != Material.TNT
                    && !block.isPassable();
        }
        return type.isSolid() && !type.hasGravity() && type != Material.TNT && !block.isPassable();
    }

    private static boolean isClearAirSpace(Block block) {
        if (block == null) {
            return false;
        }
        return !block.isLiquid() && (block.isEmpty() || block.isPassable());
    }

    private static void consumeOneFromHand(Player player, EquipmentSlot hand) {
        ItemStack cur = hand == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
        if (cur.getType().isAir()) {
            return;
        }
        int next = cur.getAmount() - 1;
        if (next <= 0) {
            if (hand == EquipmentSlot.OFF_HAND) {
                player.getInventory().setItemInOffHand(null);
            } else {
                player.getInventory().setItemInMainHand(null);
            }
        } else {
            cur.setAmount(next);
        }
    }
}
