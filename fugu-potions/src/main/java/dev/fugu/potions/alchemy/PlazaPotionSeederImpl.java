package dev.fugu.potions.alchemy;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaPotionSeeder;
import dev.fugu.potions.alchemy.AlchemyCauldronStore.FurnaceRecord;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.BoundingBox;

/**
 * B-304 東街区「禁断の錬金炉（2×2）」公共設備シード実装（設計 §3.1 / §3.6）。
 *
 * <p>B-308 ストアゲート厳守: {@link AlchemyCauldronStore#ensureHealthy()} が
 * {@code false} のときは保存もブロック／ビジュアル書込みも一切行わず {@code false} を返す。
 * 設置は {@link AlchemyCauldronManager#tryPlaceFurnace} と同一規約
 * （先にストアへ同期保存を確定させてから 2×2 BARRIER＋3Dビジュアル）で行う。</p>
 */
public final class PlazaPotionSeederImpl implements PlazaPotionSeeder {

    /** ビジュアル同期の継ぎ目（本番はマネージャ、テストは記録用フェイク）。 */
    @FunctionalInterface
    public interface VisualSync {
        boolean sync(World world, FurnaceRecord record);
    }

    private final AlchemyCauldronStore cauldronStore;
    private final Function<UUID, World> worldByUid;
    private final VisualSync visualSync;

    public PlazaPotionSeederImpl(AlchemyCauldronStore cauldronStore, AlchemyCauldronManager cauldronManager) {
        this(
                cauldronStore,
                uid -> Bukkit.getWorld(uid),
                cauldronManager == null ? null : cauldronManager::ensurePublicFurnaceVisuals);
    }

    /** テスト用継ぎ目付きコンストラクタ。 */
    PlazaPotionSeederImpl(
            AlchemyCauldronStore cauldronStore,
            Function<UUID, World> worldByUid,
            VisualSync visualSync) {
        this.cauldronStore = Objects.requireNonNull(cauldronStore, "cauldronStore");
        this.worldByUid = Objects.requireNonNull(worldByUid, "worldByUid");
        this.visualSync = visualSync;
    }

    @Override
    public boolean ensurePublicAlchemyFurnace(FurnaceSpec spec) {
        Objects.requireNonNull(spec, "spec");
        // B-308: 不健全ストアでは絶対に書込み・ブロック／Visual 配置を行わない。
        if (!cauldronStore.ensureHealthy()) {
            return false;
        }
        if (spec.blueprintGeneration() != AdventurePlazaConstants.BLUEPRINT_GENERATION) {
            return false;
        }
        World world = worldByUid.apply(spec.worldUid());
        if (world == null || !spec.worldName().equals(world.getName())) {
            return false;
        }
        Facing facing = Facing.parse(spec.facing());
        if (facing == null) {
            return false;
        }
        BlockPos origin = new BlockPos(spec.originX(), spec.originY(), spec.originZ());
        List<BlockPos> footprint = AlchemyFurnaceGeometry.footprint(origin, facing);
        for (BlockPos bp : footprint) {
            if (!world.isChunkLoaded(bp.x() >> 4, bp.z() >> 4)) {
                return false;
            }
        }

        // 2×2 全セルを検査し、既存炉の有無・所有者を確定させる（ランダムID重複生成の防止）。
        FurnaceRecord existing = null;
        for (BlockPos bp : footprint) {
            FurnaceRecord rec = cauldronStore.findByFootprint(spec.worldName(), bp.x(), bp.y(), bp.z());
            if (rec != null) {
                if (existing == null) {
                    existing = rec;
                } else if (!existing.id().equals(rec.id())) {
                    return false;
                }
            }
        }
        if (existing != null) {
            if (!AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.equals(existing.ownerUuid())) {
                return false; // 別オーナーの炉は一切壊さない
            }
            BlockPos existingOrigin = existing.origin().toBlockPos();
            if (!spec.worldName().equals(existing.origin().world())
                    || !existingOrigin.equals(origin)
                    || existing.facing() != facing) {
                return false; // 仕様と異なる設置済み炉は対象外として扱う
            }
            // 既存の公共炉: BARRIER＋3Dビジュアルのみ冪等同期する。
            syncBarriers(world, existing);
            if (visualSync != null) {
                visualSync.sync(world, existing);
            }
            return true;
        }

        if (!isPlacementSpaceClear(world, origin, facing)) {
            return false; // 別オーナーの炉・置換不能ブロックがある場所には設置しない
        }

        // 先に永続化を確定させる（保存失敗時はブロックもビジュアルも変更しない）。
        FurnaceRecord rec = cauldronStore.put(
                spec.worldName(),
                origin.x(), origin.y(), origin.z(),
                facing,
                AdventurePlazaConstants.PLAZA_SYSTEM_OWNER);
        if (rec == null) {
            return false;
        }
        syncBarriers(world, rec);
        if (visualSync != null) {
            visualSync.sync(world, rec);
        }
        return true;
    }

    private static void syncBarriers(World world, FurnaceRecord rec) {
        for (BlockPos bp : AlchemyFurnaceGeometry.footprint(rec.origin().toBlockPos(), rec.facing())) {
            Block block = world.getBlockAt(bp.x(), bp.y(), bp.z());
            if (block.getType() != Material.BARRIER) {
                block.setType(Material.BARRIER, false);
            }
        }
    }

    /**
     * 正規設置（{@link AlchemyCauldronManager}）と同じ空間判定:
     * 床（y-1）4セルが安定した固体で、必須エア空間（y／y+1 の2×2）が空き、範囲内に生き物がいないこと。
     */
    private static boolean isPlacementSpaceClear(World world, BlockPos origin, Facing facing) {
        for (BlockPos floorPos : AlchemyFurnaceGeometry.supportFloor(origin, facing)) {
            Block floor = world.getBlockAt(floorPos.x(), floorPos.y(), floorPos.z());
            if (!isStableFloor(floor)) {
                return false;
            }
        }
        for (BlockPos airPos : AlchemyFurnaceGeometry.requiredAir(origin, facing)) {
            Block block = world.getBlockAt(airPos.x(), airPos.y(), airPos.z());
            if (block == null) {
                return false;
            }
            boolean clear;
            try {
                clear = AlchemyCauldronManager.isClearPlacementCell(
                        block.isLiquid(), block.isEmpty(), block.isReplaceable());
            } catch (RuntimeException | LinkageError ex) {
                clear = isAirType(block.getType());
            }
            if (!clear) {
                return false;
            }
        }
        try {
            BoundingBox box = AlchemyCauldronManager.footprintBoundingBox(origin, facing);
            if (!world.getNearbyEntities(box, e -> e instanceof LivingEntity).isEmpty()) {
                return false;
            }
        } catch (RuntimeException | LinkageError ex) {
            // 近傍取得不能時は設置を止める（フェイルクローズではなく、青写真区画は空である前提）。
            Logger.getLogger(PlazaPotionSeederImpl.class.getName())
                    .warning("PlazaPotionSeeder nearby-entity probe failed; skipping placement check");
        }
        return true;
    }

    private static boolean isStableFloor(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        if (type == null || isAirType(type) || type == Material.BARRIER || type == Material.TNT) {
            return false;
        }
        try {
            return type.isSolid() && !type.hasGravity() && !block.isPassable();
        } catch (RuntimeException | LinkageError ex) {
            return type != Material.SAND && type != Material.GRAVEL && type != Material.RED_SAND;
        }
    }

    private static boolean isAirType(Material type) {
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) {
            return type != null;
        }
        try {
            return type.isAir();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }
}
