package dev.fugu.lounge;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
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
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.economy.LoungeEconomy;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.roulette.RouletteManager;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
    private static final int MAX_PURCHASE_RETRIES = 6;

    public record BlockPosKey(String world, int x, int y, int z) {
        public static BlockPosKey of(String world, BlockPos pos) {
            return new BlockPosKey(world, pos.x(), pos.y(), pos.z());
        }
    }

    private record PendingPurchase(
            UUID opId,
            String step,
            UUID playerId,
            LoungeType type,
            long priceMinor,
            int attempts,
            long nextRetryMs,
            boolean inFlight) {
        PendingPurchase withNextAttempt(long retryAtMs) {
            return new PendingPurchase(opId, step, playerId, type, priceMinor, attempts + 1, retryAtMs, false);
        }

        PendingPurchase markInFlight() {
            return new PendingPurchase(opId, step, playerId, type, priceMinor, attempts, nextRetryMs, true);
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

    private final Map<String, InstallationRecord> installationsById = new LinkedHashMap<>();
    private final Map<BlockPosKey, String> blockIndex = new HashMap<>();
    private final Set<UUID> inFlightPurchases = ConcurrentHashMap.newKeySet();
    private final Map<UUID, PendingPurchase> pendingPurchases = new HashMap<>();
    private final AtomicBoolean refundRetryInFlight = new AtomicBoolean(false);
    private volatile Predicate<UUID> purchaseBlockedCheck = id -> false;
    private volatile boolean dbLoadedSuccessfully;
    private volatile boolean shuttingDown;

    public void setPurchaseBlockedCheck(Predicate<UUID> check) {
        this.purchaseBlockedCheck = check == null ? id -> false : check;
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

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public boolean isDbLoadedSuccessfully() {
        return dbLoadedSuccessfully;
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
            for (World world : Bukkit.getWorlds()) {
                spawnLoadedWorldInstallations(world);
            }
            plugin.getLogger().info("Loaded " + loaded.size() + " FuguLounge installations.");
        } catch (IOException ex) {
            dbLoadedSuccessfully = false;
            plugin.getLogger().log(Level.SEVERE, "Failed to load FuguLounge installations from SQLite", ex);
        }
    }

    public void shutdown() {
        shuttingDown = true;
        pendingPurchases.clear();
        inFlightPurchases.clear();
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
                || type == LoungeType.BLACKJACK_TABLE) {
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
                || type == LoungeType.BLACKJACK_TABLE) {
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

        try {
            db.insertInstallation(rec);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to insert lounge installation", ex);
            LoungeTexts.sendError(player, "家具の保存に失敗しました。しばらくしてからお試しください。");
            return false;
        }

        installationsById.put(installId, rec);
        indexInstallation(rec);
        spawnVisuals(rec);

        if (player.getGameMode() != GameMode.CREATIVE) {
            consumeOneFromHand(player, hand);
        }

        Location soundLoc = new Location(world, origin.x() + 0.5, origin.y() + 0.5, origin.z() + 0.5);
        world.playSound(soundLoc, Sound.BLOCK_WOOD_PLACE, SoundCategory.BLOCKS, 0.9f, 1.0f);
        String shortId = installId.substring(0, 8);
        LoungeTexts.sendSuccess(player, type.displayName() + " [ID:" + shortId + "] を設置しました！");
        return true;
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
        boolean activeMatch = switch (rec.type()) {
            case BILLIARDS -> billiardManager.hasActiveMatch(installId);
            case DARTS -> dartManager.hasActiveMatch(installId);
            case CARD_TABLE, POKER_TABLE -> cardGameManager != null && cardGameManager.hasActiveMatch(installId);
            case ROULETTE_TABLE -> rouletteManager != null && rouletteManager.hasActiveMatch(installId);
            case BLACKJACK_TABLE -> blackjackManager != null && blackjackManager.hasActiveMatch(installId);
        };
        if (activeMatch) {
            if (actor != null) {
                LoungeTexts.sendError(actor, "試合中またはロビー待機中のため回収できません (先に /lounge leave で終了してください)。");
            }
            return false;
        }

        try {
            db.deleteInstallation(installId);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to delete lounge installation " + installId, ex);
            if (actor != null) {
                LoungeTexts.sendError(actor, "家具の撤去保存に失敗しました。");
            }
            return false;
        }

        installationsById.remove(installId);
        unindexInstallation(rec);
        despawnVisuals(rec);

        boolean returnedItem = false;
        boolean droppedItem = false;
        // Only return the placeable item when the owner themselves picks it up (prevents orphan drops on admin remote remove).
        if (actor != null && actor.isOnline() && isOwner) {
            ItemStack item = LoungeItems.createPlaceableItem(rec.type());
            droppedItem = giveOrDrop(actor, item);
            returnedItem = true;
        }
        if (actor != null && actor.isOnline()) {
            String note = returnedItem ? (droppedItem ? "（インベントリ満杯のため足元にドロップ）" : "（アイテムを回収）") : "（管理者撤去）";
            LoungeTexts.sendSuccess(actor, rec.type().displayName() + " [ID:" + rec.id().substring(0, 8) + "] を撤去しました" + note);
        }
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
        try {
            db.updateInstallationThemeAndLamp(installId, theme, rec.lampEnabled(), now);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to update felt theme for " + installId, ex);
            LoungeTexts.sendError(actor, "設定の保存に失敗しました。");
            return false;
        }
        InstallationRecord updated = new InstallationRecord(
                rec.id(), rec.type(), rec.owner(), rec.world(), rec.x(), rec.y(), rec.z(),
                rec.facing(), theme, rec.lampEnabled(), rec.createdAtMs(), now);
        installationsById.put(installId, updated);
        refreshTableVisuals(updated);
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
        try {
            db.updateInstallationThemeAndLamp(installId, rec.feltTheme(), nextLamp, now);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to toggle lamp for " + installId, ex);
            LoungeTexts.sendError(actor, "設定の保存に失敗しました。");
            return false;
        }
        InstallationRecord updated = new InstallationRecord(
                rec.id(), rec.type(), rec.owner(), rec.world(), rec.x(), rec.y(), rec.z(),
                rec.facing(), rec.feltTheme(), nextLamp, rec.createdAtMs(), now);
        installationsById.put(installId, updated);
        refreshTableVisuals(updated);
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
        }
    }

    // ---- 100% SINK Purchase Flow ----

    public void purchase(Player player, LoungeType type) {
        if (player == null || type == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (purchaseBlockedCheck.test(playerId)) {
            LoungeTexts.sendWarn(player, "現在、対戦のコイン精算処理中です。完了後に再度お試しください。");
            return;
        }
        if (inFlightPurchases.contains(playerId) || pendingPurchases.containsKey(playerId)) {
            LoungeTexts.sendWarn(player, "現在、前回の購入処理を確認中です。しばらくお待ちください。");
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            LoungeTexts.sendError(player, "インベントリに1枠以上の空きが必要です。");
            return;
        }
        if (!isEconomyAvailable()) {
            LoungeTexts.sendError(player, "経済システムが現在利用できません。しばらくしてからお試しください。");
            return;
        }
        long priceMinor = config.priceMinor(type);
        UUID opId = UUID.randomUUID();
        String step = "buy-" + LoungeItems.itemToken(type);
        PendingPurchase purchase = new PendingPurchase(opId, step, playerId, type, priceMinor, 1, 0L, true);
        inFlightPurchases.add(playerId);
        dispatchSinkPurchase(purchase);
    }

    private void dispatchSinkPurchase(PendingPurchase purchase) {
        ledger.sinkCharge(purchase.opId(), purchase.step(), purchase.playerId(), purchase.priceMinor())
                .whenComplete((pay, err) -> {
                    boolean ok = err == null && pay != null && pay.ok();
                    boolean nsf = pay != null && pay.nsf();
                    boolean retryableUnknown = err != null || pay == null || pay.isRetryableUnknown();
                    if (shuttingDown || !plugin.isEnabled()) {
                        inFlightPurchases.remove(purchase.playerId());
                        if (ok) {
                            persistAndTriggerRefund(
                                    purchase.opId(),
                                    "refund-" + LoungeItems.itemToken(purchase.type()),
                                    purchase.playerId(),
                                    purchase.priceMinor());
                        } else if (retryableUnknown) {
                            plugin.getLogger().severe("UNRESOLVED lounge purchase during shutdown: opId="
                                    + purchase.opId() + " player=" + purchase.playerId());
                        }
                        return;
                    }
                    try {
                        Bukkit.getScheduler().runTask(plugin, () ->
                                finishSinkPurchase(purchase, ok, nsf, retryableUnknown, pay, err));
                    } catch (RuntimeException ex) {
                        inFlightPurchases.remove(purchase.playerId());
                        if (ok) {
                            persistAndTriggerRefund(
                                    purchase.opId(),
                                    "refund-" + LoungeItems.itemToken(purchase.type()),
                                    purchase.playerId(),
                                    purchase.priceMinor());
                        }
                    }
                });
    }

    private void finishSinkPurchase(
            PendingPurchase purchase,
            boolean ok,
            boolean nsf,
            boolean retryableUnknown,
            Pay pay,
            Throwable err) {
        UUID playerId = purchase.playerId();
        Player online = Bukkit.getPlayer(playerId);
        String shortOp = purchase.opId().toString().substring(0, 8);

        if (ok) {
            pendingPurchases.remove(playerId);
            inFlightPurchases.remove(playerId);
            if (online == null || !online.isOnline()) {
                persistAndTriggerRefund(
                        purchase.opId(),
                        "refund-" + LoungeItems.itemToken(purchase.type()),
                        playerId,
                        purchase.priceMinor());
                return;
            }
            ItemStack item = LoungeItems.createPlaceableItem(purchase.type());
            boolean dropped = giveOrDrop(online, item);
            String suffix = dropped ? "（インベントリ満杯のため足元にドロップしました）" : "";
            LoungeTexts.sendSuccess(online,
                    purchase.type().displayName() + " を購入しました ("
                            + LoungeTexts.formatCoins(purchase.priceMinor()) + ")" + suffix);
            online.playSound(online.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 0.7f, 1.25f);
            return;
        }

        if (retryableUnknown && purchase.attempts() < MAX_PURCHASE_RETRIES) {
            long backoffMs = Math.min(20_000L, 3_000L * purchase.attempts());
            pendingPurchases.put(playerId, purchase.withNextAttempt(System.currentTimeMillis() + backoffMs));
            if (purchase.attempts() == 1 && online != null && online.isOnline()) {
                LoungeTexts.sendWarn(online,
                        "決済結果を確認中です (ID:" + shortOp + ")。二重課金を防ぐため自動で再照会します。");
            }
            return;
        }

        pendingPurchases.remove(playerId);
        inFlightPurchases.remove(playerId);
        if (retryableUnknown) {
            String reason = err != null ? err.getMessage() : (pay == null ? "null" : String.valueOf(pay.errorCode()));
            plugin.getLogger().severe("UNRESOLVED lounge purchase after retries: opId=" + purchase.opId()
                    + " player=" + playerId + " reason=" + reason);
            if (online != null && online.isOnline()) {
                LoungeTexts.sendError(online, "決済の確認がタイムアウトしました (ID:" + shortOp + ")。管理者にお問い合わせください。");
            }
            return;
        }
        if (online != null && online.isOnline()) {
            if (nsf) {
                LoungeTexts.sendError(online,
                        "コインが不足しています (必要: " + LoungeTexts.formatCoins(purchase.priceMinor()) + ")。");
            } else {
                LoungeTexts.sendError(online, "購入処理に失敗しました。しばらくしてからお試しください。");
            }
        }
    }

    private void persistAndTriggerRefund(UUID opId, String step, UUID playerId, long amountMinor) {
        long now = System.currentTimeMillis();
        PendingOpRecord rec = new PendingOpRecord(
                "purchase-refund:" + opId,
                PendingOpKind.SOURCE_REFUND,
                playerId,
                new UUID(0L, 0L),
                amountMinor,
                "",
                opId + "|" + step,
                1,
                now + 2_000L,
                now);
        try {
            db.upsertPendingOp(rec);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "Failed to persist pending purchase refund " + opId, ex);
        }
        ledger.sourceRefund(opId, step, playerId, amountMinor).whenComplete((pay, err) -> {
            if (err == null && pay != null && pay.ok()) {
                try {
                    db.deletePendingOp(rec.opId());
                } catch (IOException ignored) {
                }
                plugin.getLogger().info("Refunded offline lounge purchase opId=" + opId + " player=" + playerId);
            }
        });
    }

    public void processPendingPurchases(long nowMs) {
        if (shuttingDown || pendingPurchases.isEmpty()) {
            return;
        }
        for (PendingPurchase p : List.copyOf(pendingPurchases.values())) {
            if (!p.inFlight() && nowMs >= p.nextRetryMs()) {
                PendingPurchase running = p.markInFlight();
                pendingPurchases.put(p.playerId(), running);
                dispatchSinkPurchase(running);
            }
        }
    }

    public boolean tryBeginRefundRetry() {
        return refundRetryInFlight.compareAndSet(false, true);
    }

    public void endRefundRetry() {
        refundRetryInFlight.set(false);
    }

    public void handlePlayerQuit(UUID playerId) {
        // Keep pendingPurchases/inFlightPurchases so offline delivery converts cleanly into SOURCE_REFUND.
    }

    // ---- Chunk / World Lifecycle & Orphan Sweep ----

    public void onWorldLoad(WorldLoadEvent event) {
        if (shuttingDown || !plugin.isEnabled() || event == null) {
            return;
        }
        spawnLoadedWorldInstallations(event.getWorld());
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (shuttingDown || !plugin.isEnabled() || event == null) {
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
            case BILLIARDS -> billiardManager.spawnVisuals(rec);
            case DARTS -> dartManager.spawnVisuals(rec);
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
        }
    }

    private void despawnVisuals(InstallationRecord rec) {
        switch (rec.type()) {
            case BILLIARDS -> billiardManager.despawnVisuals(rec.id());
            case DARTS -> dartManager.despawnVisuals(rec.id());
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
        return type.isSolid() && !type.hasGravity() && type != Material.TNT && !block.isPassable();
    }

    private static boolean isClearAirSpace(Block block) {
        if (block == null) {
            return false;
        }
        return !block.isLiquid() && (block.isEmpty() || block.isPassable());
    }

    private static boolean isEconomyAvailable() {
        if (Bukkit.getServer() == null) {
            return false;
        }
        RegisteredServiceProvider<CurrencyService> cur =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> ctrl =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (cur == null || ctrl == null) {
            return false;
        }
        ControlPlaneService.StatusResult status = ctrl.getProvider().status();
        return status != null
                && status.errorCode() == FuguErrorCode.OK
                && status.localState() == CoreLocalState.ACTIVE
                && status.adoptedContext().isPresent();
    }

    private static boolean giveOrDrop(Player player, ItemStack item) {
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
        if (leftover.isEmpty()) {
            return false;
        }
        for (ItemStack rem : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), rem);
        }
        return true;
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
