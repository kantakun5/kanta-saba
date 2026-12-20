package dev.fugu.cooking.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaCookingSeeder;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedSkilletRow;
import dev.fugu.cooking.db.CookingDatabase.PlacedStationRow;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.station.KitchenStationManager;
import dev.fugu.cooking.station.SkilletCookingManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/**
 * B-304 東街区「公共キッチン」シード実装（設計 §3.1 / §3.6）。
 *
 * <p>座標規約は各マネージャの現行基準に一致させる: まな板・石窯・カフェ・燻製炉は
 * 支持ブロック座標（{@code supportY}＝台座）、鉄フライパンは焚き火ブロック座標、
 * 大鍋は下段焚き火座標（上段 {@code supportY+1} が満水大鍋）。全件
 * {@link AdventurePlazaConstants#PLAZA_SYSTEM_OWNER} 所有で冪等登録し、別オーナー設置物は
 * 上書きしない。DB 不健全（閉鎖／B-271 ライフサイクル抑止中）は全件スキップする。</p>
 */
public final class PlazaCookingSeederImpl implements PlazaCookingSeeder {

    /** ランタイム登録＋ビジュアル同期の継ぎ目（本番は各マネージャ、テストは記録用フェイク）。 */
    @FunctionalInterface
    public interface KitchenRegistrar {
        boolean register(PlacedStationRow row, World world);
    }

    @FunctionalInterface
    public interface SkilletRegistrar {
        boolean register(PlacedSkilletRow row, World world);
    }

    private final Logger logger;
    private final CookingDatabase database;
    private final Function<UUID, World> worldByUid;
    private final KitchenRegistrar kitchenRegistrar;
    private final SkilletRegistrar skilletRegistrar;

    public PlazaCookingSeederImpl(
            Plugin plugin,
            CookingDatabase database,
            KitchenStationManager kitchenStationManager,
            SkilletCookingManager skilletManager) {
        this(
                plugin == null ? Logger.getLogger(PlazaCookingSeederImpl.class.getName()) : plugin.getLogger(),
                database,
                uid -> Bukkit.getWorld(uid),
                kitchenStationManager == null ? null : kitchenStationManager::registerPublicStation,
                skilletManager == null ? null : skilletManager::registerPublicSkillet);
    }

    /** テスト用継ぎ目付きコンストラクタ。 */
    PlazaCookingSeederImpl(
            Logger logger,
            CookingDatabase database,
            Function<UUID, World> worldByUid,
            KitchenRegistrar kitchenRegistrar,
            SkilletRegistrar skilletRegistrar) {
        this.logger = logger == null ? Logger.getLogger(PlazaCookingSeederImpl.class.getName()) : logger;
        this.database = Objects.requireNonNull(database, "database");
        this.worldByUid = Objects.requireNonNull(worldByUid, "worldByUid");
        this.kitchenRegistrar = kitchenRegistrar;
        this.skilletRegistrar = skilletRegistrar;
    }

    @Override
    public int ensurePublicStations(List<StationSpec> specs) {
        Objects.requireNonNull(specs, "specs");
        for (StationSpec spec : specs) {
            Objects.requireNonNull(spec, "spec");
        }
        // B-271 保全契約: DB 閉鎖中／ライフサイクル抑止中は書込みを行わない。
        if (database.isClosed() || database.isOperationLifecycleBlocked()) {
            logger.warning("PlazaCookingSeeder skipped: cooking database unhealthy (closed/lifecycle-blocked)");
            return 0;
        }
        int installed = 0;
        for (StationSpec spec : specs) {
            try {
                if (ensureOne(spec)) {
                    installed++;
                }
            } catch (SQLException ex) {
                logger.log(Level.WARNING,
                        "PlazaCookingSeeder skipped station kind=" + spec.kind() + " (database failure)", ex);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING,
                        "PlazaCookingSeeder skipped station kind=" + spec.kind() + " (unexpected failure)", ex);
            }
        }
        return installed;
    }

    private boolean ensureOne(StationSpec spec) throws SQLException {
        World world = resolveWorld(spec);
        if (world == null) {
            return false;
        }
        return switch (spec.kind()) {
            case CUTTING_BOARD, STONE_OVEN, CAFE_COUNTER, SMOKER_HEARTH ->
                    ensureKitchenStation(spec, world, UtensilType.valueOf(spec.kind().name()));
            case IRON_SKILLET -> ensureSkillet(spec, world);
            case CAULDRON -> ensureCauldron(spec, world);
        };
    }

    /** 所有ワールド UID・ワールド名・設計図世代・チャンクロード済みを全て確認する。 */
    private World resolveWorld(StationSpec spec) {
        if (spec.blueprintGeneration() != AdventurePlazaConstants.BLUEPRINT_GENERATION) {
            return null;
        }
        World world = worldByUid.apply(spec.worldUid());
        if (world == null || !spec.worldName().equals(world.getName())) {
            return null;
        }
        if (!world.isChunkLoaded(spec.supportX() >> 4, spec.supportZ() >> 4)) {
            return null;
        }
        return world;
    }

    private boolean ensureKitchenStation(StationSpec spec, World world, UtensilType utensil) throws SQLException {
        String worldName = spec.worldName();
        int x = spec.supportX();
        int y = spec.supportY();
        int z = spec.supportZ();
        Block support = world.getBlockAt(x, y, z);
        Block above = world.getBlockAt(x, y + 1, z);

        Optional<PlacedStationRow> existing = database.findPlacedStationAt(worldName, x, y, z);
        if (existing.isPresent()) {
            PlacedStationRow row = existing.get();
            boolean plazaOwned = AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString().equals(row.ownerUuid());
            boolean typeOk = utensil.station().name().equalsIgnoreCase(
                    row.stationType() == null ? "" : row.stationType().strip());
            if (!plazaOwned || !typeOk) {
                return false; // 別オーナー・別種の設置物は上書きしない
            }
            if (!isValidSupportBlock(support) || !isAirBlock(above)) {
                return false;
            }
            if (kitchenRegistrar != null) {
                kitchenRegistrar.register(row, world);
            }
            return true;
        }

        // 器具空間（y+1）を別設備が占有している場合は設置しない。
        if (database.findPlacedStationAt(worldName, x, y + 1, z).isPresent()
                || database.findSkilletAt(worldName, x, y, z).isPresent()
                || database.findSkilletAt(worldName, x, y + 1, z).isPresent()) {
            return false;
        }
        if (!isValidSupportBlock(support) || !isAirBlock(above)) {
            return false;
        }
        PlacedStationRow row = new PlacedStationRow(
                UUID.randomUUID().toString(),
                utensil.station(),
                worldName,
                x, y, z,
                spec.yaw(),
                AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString(),
                System.currentTimeMillis());
        database.insertPlacedStation(row);
        if (database.findPlacedStation(row.id()).isEmpty()) {
            return false; // 保存成功を確認してからランタイム登録へ進む
        }
        if (kitchenRegistrar != null) {
            kitchenRegistrar.register(row, world);
        }
        return true;
    }

    private boolean ensureSkillet(StationSpec spec, World world) throws SQLException {
        String worldName = spec.worldName();
        int x = spec.supportX();
        int y = spec.supportY();
        int z = spec.supportZ();
        Block campfire = world.getBlockAt(x, y, z);
        Block above = world.getBlockAt(x, y + 1, z);

        Optional<PlacedSkilletRow> existing = database.findSkilletAt(worldName, x, y, z);
        if (existing.isPresent()) {
            PlacedSkilletRow row = existing.get();
            if (!AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString().equals(row.ownerUuid())) {
                return false;
            }
            if (!isAirBlock(above)) {
                return false;
            }
            ensureLitCampfire(campfire);
            if (skilletRegistrar != null) {
                skilletRegistrar.register(row, world);
            }
            return true;
        }

        if (database.findPlacedStationAt(worldName, x, y, z).isPresent()
                || database.findPlacedStationAt(worldName, x, y + 1, z).isPresent()
                || database.findSkilletAt(worldName, x, y + 1, z).isPresent()) {
            return false;
        }
        if (!isAirBlock(above)) {
            return false;
        }
        Material current = campfire.getType();
        boolean replaceable = isAirType(current)
                || current == Material.CAMPFIRE || current == Material.SOUL_CAMPFIRE;
        if (!replaceable) {
            return false; // 他人の固体ブロックは焚き火へ上書きしない
        }
        PlacedSkilletRow row = new PlacedSkilletRow(
                UUID.randomUUID().toString(),
                worldName,
                x, y, z,
                spec.yaw(),
                AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString(),
                System.currentTimeMillis());
        database.insertSkillet(row);
        if (database.findSkillet(row.id()).isEmpty()) {
            return false;
        }
        ensureLitCampfire(campfire);
        if (skilletRegistrar != null) {
            skilletRegistrar.register(row, world);
        }
        return true;
    }

    private boolean ensureCauldron(StationSpec spec, World world) throws SQLException {
        String worldName = spec.worldName();
        int x = spec.supportX();
        int y = spec.supportY();
        int z = spec.supportZ();
        Block lower = world.getBlockAt(x, y, z);
        Block upper = world.getBlockAt(x, y + 1, z);

        if (database.findSkilletAt(worldName, x, y, z).isPresent()
                || database.findPlacedStationAt(worldName, x, y, z).isPresent()
                || database.findPlacedStationAt(worldName, x, y + 1, z).isPresent()) {
            return false;
        }
        if (isLitCampfireBlock(lower) && isFullWaterCauldron(upper)) {
            return true; // 設置済み（冪等同期）
        }
        Material lowerType = lower.getType();
        Material upperType = upper.getType();
        boolean lowerReplaceable = isAirType(lowerType)
                || lowerType == Material.CAMPFIRE || lowerType == Material.SOUL_CAMPFIRE;
        boolean upperReplaceable = isAirType(upperType)
                || upperType == Material.WATER_CAULDRON || upperType == Material.CAULDRON;
        if (!lowerReplaceable || !upperReplaceable) {
            return false;
        }
        ensureLitCampfire(lower);
        setFullWaterCauldron(upper);
        return isLitCampfireBlock(lower) && isFullWaterCauldron(upper);
    }

    @Override
    public ItemStack createTrialTorafugu() {
        return assembleTrialTorafugu(new ItemStack(Material.PUFFERFISH, 1));
    }

    @Override
    public ItemStack createTrialDashiKombu() {
        return assembleTrialDashiKombu(CookingItems.createIngredient(IngredientId.DASHI_KOMBU, 1));
    }

    /**
     * 練習トラフグの組立（テストはフェイクスタックへも適用できるよう分離）。
     * PDC は trial キーのみを持つため {@code ItemTokenResolver} では
     * {@code mat:PUFFERFISH} へ解決され、{@code fishInput} が空なので希少魚10秒ガードも掛からない。
     */
    static ItemStack assembleTrialTorafugu(ItemStack base) {
        Objects.requireNonNull(base, "base");
        ItemMeta meta = base.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text("練習用 トラフグ", NamedTextColor.WHITE)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(CookingItems.trialKitLoreComponent()));
            CookingItems.applyTrialKitMarker(meta.getPersistentDataContainer());
            base.setItemMeta(meta);
        }
        return base;
    }

    /**
     * 練習だし昆布の組立。{@code ing:dashi_kombu} PDC を保持したまま trial マーカーと
     * Lore 末尾行を上乗せする（{@code ItemTokenResolver} で {@code ing:dashi_kombu} へ解決される）。
     */
    static ItemStack assembleTrialDashiKombu(ItemStack base) {
        Objects.requireNonNull(base, "base");
        ItemMeta meta = base.getItemMeta();
        if (meta != null) {
            CookingItems.applyTrialKitMarker(meta.getPersistentDataContainer());
            List<Component> lore = meta.lore();
            List<Component> updated = lore == null ? new ArrayList<>() : new ArrayList<>(lore);
            if (!CookingItems.containsTrialKitLore(updated)) {
                updated.add(CookingItems.trialKitLoreComponent());
            }
            meta.lore(updated);
            base.setItemMeta(meta);
        }
        return base;
    }

    // ---- block helpers ----

    static boolean isAirType(Material type) {
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) {
            return type != null;
        }
        try {
            return type.isAir();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isAirBlock(Block block) {
        return block != null && isAirType(block.getType());
    }

    private static boolean isSolidMaterial(Material type) {
        if (type == null || isAirType(type)) {
            return false;
        }
        try {
            return type.isSolid();
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

    /** {@link KitchenStationManager} と同じ支持基準（固体・大鍋/焚き火以外）。 */
    private static boolean isValidSupportBlock(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        if (type == null || isAirType(type)) {
            return false;
        }
        if (type == Material.WATER_CAULDRON || type == Material.CAULDRON
                || type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE) {
            return false;
        }
        return isSolidMaterial(type);
    }

    private static boolean isLitCampfireBlock(Block block) {
        if (block == null || block.getType() != Material.CAMPFIRE) {
            return false;
        }
        try {
            BlockData data = block.getBlockData();
            return data instanceof Campfire campfire && campfire.isLit() && !campfire.isSignalFire();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** 点火済み（{@code lit=true, signalFire=false}）焚き火を確保する。 */
    private static void ensureLitCampfire(Block block) {
        if (isLitCampfireBlock(block)) {
            return;
        }
        block.setType(Material.CAMPFIRE, false);
        BlockData data = block.getBlockData();
        if (data instanceof Campfire campfire) {
            campfire.setLit(true);
            campfire.setSignalFire(false);
            block.setBlockData(data, false);
        }
    }

    private static boolean isFullWaterCauldron(Block block) {
        if (block == null || block.getType() != Material.WATER_CAULDRON) {
            return false;
        }
        try {
            BlockData data = block.getBlockData();
            return data instanceof Levelled levelled && levelled.getLevel() >= levelled.getMaximumLevel();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static void setFullWaterCauldron(Block block) {
        block.setType(Material.WATER_CAULDRON, false);
        BlockData data = block.getBlockData();
        if (data instanceof Levelled levelled) {
            levelled.setLevel(levelled.getMaximumLevel());
            block.setBlockData(data, false);
        }
    }
}
