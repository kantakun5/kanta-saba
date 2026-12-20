package dev.fugu.lounge;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaLoungeSeeder;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

/**
 * B-304「冒険者広場」南街区 公共3Dラウンジ卓7種シード（設計 §3.1/§3.6）。
 *
 * <p>安全契約: 所有ワールドUID＋ワールド名一致と専有フットプリント全ブロックのチャンク
 * ロード済みを確認した場合のみ着手する。既存の {@code PLAZA_SYSTEM_OWNER} 卓は
 * {@code blockIndex} とビジュアルを冪等同期して数え、重複DB行を作らない。別オーナーの卓や
 * 競合設置物がある場合は破壊・上書きせず警告スキップする（Fail-Closed）。未設置の場合は
 * {@code PLAZA_SYSTEM_OWNER} 所有としてDB保存＋ランタイム／blockIndex登録＋spawnVisualsまでを
 * {@link LoungeInstallationManager#ensurePublicInstallation} に一貫実行させる。
 *
 * <p>ワールド解決・チャンク／空間判定と設置永続化は内部ポートに切り出しており、
 * MockBukkit無しで全分岐を単体テストできる。
 */
public final class PlazaLoungeSeederImpl implements PlazaLoungeSeeder {

    interface WorldPort {
        Optional<WorldHandle> resolve(UUID worldUid, String worldName);
    }

    interface WorldHandle {
        boolean areAllChunksLoaded(List<BlockPos> positions);

        boolean isSpaceValid(LoungeType type, BlockPos origin, Facing facing);
    }

    interface InstallationPort {
        Optional<InstallationRecord> findExact(
                LoungeType type, String world, BlockPos origin, Facing facing);

        boolean ensurePublicInstallation(
                LoungeType type, UUID owner, String world, BlockPos origin, Facing facing);
    }

    private final WorldPort worlds;
    private final InstallationPort installations;
    private final Logger logger;

    /** テスト用ポートコンストラクタ。 */
    PlazaLoungeSeederImpl(WorldPort worlds, InstallationPort installations, Logger logger) {
        this.worlds = Objects.requireNonNull(worlds, "worlds");
        this.installations = Objects.requireNonNull(installations, "installations");
        this.logger = logger == null ? Logger.getLogger(PlazaLoungeSeederImpl.class.getName()) : logger;
    }

    /** 実環境コンストラクタ（プラグイン配線用）。 */
    public PlazaLoungeSeederImpl(LoungeInstallationManager installationManager, Logger logger) {
        this(productionWorlds(), productionInstallations(installationManager), logger);
    }

    /** TableKind（SPI）→ LoungeType（内部型）の全7種マッピング。 */
    static LoungeType mapKind(TableKind kind) {
        Objects.requireNonNull(kind, "kind");
        return switch (kind) {
            case ROULETTE_TABLE -> LoungeType.ROULETTE_TABLE;
            case BLACKJACK_TABLE -> LoungeType.BLACKJACK_TABLE;
            case CARD_TABLE -> LoungeType.CARD_TABLE;
            case POKER_TABLE -> LoungeType.POKER_TABLE;
            case BILLIARDS -> LoungeType.BILLIARDS;
            case DARTS -> LoungeType.DARTS;
            case LIFE_GAME_TABLE -> LoungeType.LIFE_GAME_TABLE;
        };
    }

    /** 向き文字列（"NORTH"等、大文字小文字不問）の解決。解決できない場合はnull。 */
    static Facing resolveFacing(String raw) {
        return Facing.parse(raw);
    }

    /** place() と同一規約の専有フットプリント（blockIndex対象全ブロック）。 */
    static List<BlockPos> footprintPositions(LoungeType type, BlockPos origin, Facing facing) {
        return LoungeInstallationManager.indexedBlockPositions(type, origin, facing);
    }

    @Override
    public synchronized int ensurePublicTables(List<TableSpec> specs) {
        Objects.requireNonNull(specs, "specs");
        for (TableSpec spec : specs) {
            Objects.requireNonNull(spec, "spec element");
        }

        int ensured = 0;
        for (TableSpec spec : specs) {
            try {
                LoungeType type = mapKind(spec.kind());
                Facing facing = resolveFacing(spec.facing());
                if (facing == null) {
                    logger.warning("plaza lounge seed skipped (unknown facing) kind=" + spec.kind()
                            + " facing=" + spec.facing());
                    continue;
                }
                BlockPos origin = new BlockPos(spec.originX(), spec.originY(), spec.originZ());

                Optional<WorldHandle> worldOpt = worlds.resolve(spec.worldUid(), spec.worldName());
                if (worldOpt.isEmpty()) {
                    logger.warning("plaza lounge seed skipped (world uid/name mismatch) kind=" + spec.kind()
                            + " world=" + spec.worldName());
                    continue;
                }
                WorldHandle world = worldOpt.get();

                List<BlockPos> footprint = footprintPositions(type, origin, facing);
                if (!world.areAllChunksLoaded(footprint)) {
                    logger.warning("plaza lounge seed skipped (footprint chunk not loaded) kind=" + spec.kind()
                            + " origin=" + origin);
                    continue;
                }

                Optional<InstallationRecord> existing =
                        installations.findExact(type, spec.worldName(), origin, facing);
                if (existing.isPresent()) {
                    if (!AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.equals(existing.get().owner())) {
                        logger.warning("plaza lounge seed skipped (foreign owner conflict) kind=" + spec.kind()
                                + " origin=" + origin + " owner=" + existing.get().owner());
                        continue;
                    }
                    // 既存の公共卓: blockIndex＋ビジュアルを冪等同期して数える（重複DB行なし）。
                    if (installations.ensurePublicInstallation(
                            type, AdventurePlazaConstants.PLAZA_SYSTEM_OWNER, spec.worldName(), origin, facing)) {
                        ensured++;
                    }
                    continue;
                }

                // 新規設置のみ、place() と同じ空間要件（固体床・本体空気・ダーツ壁面）を確認する。
                if (!world.isSpaceValid(type, origin, facing)) {
                    logger.warning("plaza lounge seed skipped (space not valid) kind=" + spec.kind()
                            + " origin=" + origin + " facing=" + facing);
                    continue;
                }

                if (installations.ensurePublicInstallation(
                        type, AdventurePlazaConstants.PLAZA_SYSTEM_OWNER, spec.worldName(), origin, facing)) {
                    ensured++;
                }
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING,
                        "plaza lounge seed skipped (unexpected failure) kind=" + spec.kind(), ex);
            }
        }
        return ensured;
    }

    // ---- 実環境アダプタ ----

    private static WorldPort productionWorlds() {
        return (worldUid, worldName) -> {
            try {
                World world = Bukkit.getWorld(worldUid);
                if (world == null || !world.getName().equals(worldName)) {
                    return Optional.empty();
                }
                return Optional.of(new BukkitWorldHandle(world));
            } catch (RuntimeException | LinkageError ex) {
                return Optional.empty();
            }
        };
    }

    private static InstallationPort productionInstallations(LoungeInstallationManager manager) {
        return new InstallationPort() {
            @Override
            public Optional<InstallationRecord> findExact(
                    LoungeType type, String world, BlockPos origin, Facing facing) {
                return manager == null
                        ? Optional.empty()
                        : manager.findExactInstallation(type, world, origin, facing);
            }

            @Override
            public boolean ensurePublicInstallation(
                    LoungeType type, UUID owner, String world, BlockPos origin, Facing facing) {
                return manager != null
                        && manager.ensurePublicInstallation(type, owner, world, origin, facing);
            }
        };
    }

    private static final class BukkitWorldHandle implements WorldHandle {
        private final World world;

        BukkitWorldHandle(World world) {
            this.world = world;
        }

        @Override
        public boolean areAllChunksLoaded(List<BlockPos> positions) {
            for (BlockPos bp : positions) {
                if (!world.isChunkLoaded(bp.x() >> 4, bp.z() >> 4)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean isSpaceValid(LoungeType type, BlockPos origin, Facing facing) {
            if (type == LoungeType.DARTS) {
                if (origin.y() < world.getMinHeight() || origin.y() >= world.getMaxHeight()) {
                    return false;
                }
                if (!isSolidStableBlock(world.getBlockAt(origin.x(), origin.y(), origin.z()))) {
                    return false;
                }
                BlockPos front = LoungeGeometry.dartFrontAirBlock(origin, facing);
                BlockPos leftWing = front.offset(-facing.rightX(), 0, -facing.rightZ());
                BlockPos rightWing = front.offset(facing.rightX(), 0, facing.rightZ());
                return isClearAirSpace(world.getBlockAt(front.x(), front.y(), front.z()))
                        && isClearAirSpace(world.getBlockAt(leftWing.x(), leftWing.y(), leftWing.z()))
                        && isClearAirSpace(world.getBlockAt(rightWing.x(), rightWing.y(), rightWing.z()));
            }
            if (origin.y() < world.getMinHeight() || origin.y() + 1 >= world.getMaxHeight()) {
                return false;
            }
            List<BlockPos> support = type == LoungeType.CARD_TABLE
                    ? LoungeGeometry.cardTableSupportFloor(origin, facing)
                    : LoungeGeometry.billiardSupportFloor(origin, facing);
            List<BlockPos> body = type == LoungeType.CARD_TABLE
                    ? LoungeGeometry.cardTableBodyAir(origin, facing)
                    : LoungeGeometry.billiardBodyAir(origin, facing);
            for (BlockPos bp : support) {
                if (!isSolidStableBlock(world.getBlockAt(bp.x(), bp.y(), bp.z()))) {
                    return false;
                }
            }
            for (BlockPos bp : body) {
                if (!isClearAirSpace(world.getBlockAt(bp.x(), bp.y(), bp.z()))) {
                    return false;
                }
            }
            return true;
        }

        // LoungeInstallationManager の設置検証（validateTableSpace等）と同じ判定。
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
    }
}
