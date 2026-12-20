package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.playerux.FuguPlayerUxPlugin;
import dev.fugu.playerux.PetOwnership;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

/**
 * ペット契約体験牧場（物理分離3区画・4枠）の維持（B-304 §3.6）。
 *
 * <p>20 tick監視し、牧場チャンクがロード済みのときのみ動作する。
 * スロット記録が空の枠のみ野生個体を生成して追跡を記録する。記録済み個体が
 * 生存し、かつ {@link PetOwnership} の契約オーナー判定（Tameable持ち主・
 * Fox信頼・契約PDC {@code pet_owner}）を持ったときのみスロットを切り離して
 * 新しい野生個体を1体補充する。チャンク未ロードや原因不明の消失では
 * 自動再補充しない。
 */
public final class PlazaPetRanchController {

    private static final NamespacedKey RANCH_SLOT_KEY =
            NamespacedKey.fromString(AdventurePlazaConstants.PLAZA_RANCH_SLOT_KEY);

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private final PlazaOwnershipStore ownershipStore;
    private final NamespacedKey petOwnerKey;
    private final Set<String> warnedMissingSlots = new HashSet<>();
    private int taskId = -1;

    public PlazaPetRanchController(FuguPlayerUxPlugin plugin, PlazaWorldService worldService,
            PlazaOwnershipStore ownershipStore, NamespacedKey petOwnerKey) {
        this.plugin = plugin;
        this.worldService = worldService;
        this.ownershipStore = ownershipStore;
        this.petOwnerKey = petOwnerKey;
    }

    public synchronized void start() {
        if (taskId != -1) {
            return;
        }
        taskId = Bukkit.getScheduler()
                .runTaskTimer(plugin, this::tick, 20L, 20L)
                .getTaskId();
    }

    public synchronized void shutdown() {
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
    }

    void tick() {
        if (!worldService.isPlazaAvailable() || !ownershipStore.isVerifiedOwned()) {
            return;
        }
        World world = worldService.activeWorld();
        if (world == null) {
            return;
        }
        for (PlazaBlueprint.RanchSlotSpec slot : PlazaBlueprint.ranchSlots()) {
            tickSlot(world, slot);
        }
    }

    private void tickSlot(World world, PlazaBlueprint.RanchSlotSpec slot) {
        int cx = ((int) Math.floor(slot.spawnX())) >> 4;
        int cz = ((int) Math.floor(slot.spawnZ())) >> 4;
        if (!world.isChunkLoaded(cx, cz)) {
            return; // チャンク未ロードでは増減判定を一切行わない（非失効）。
        }
        if (!world.getChunkAt(cx, cz).isEntitiesLoaded()) {
            return;
        }
        var tracked = ownershipStore.ranchSlot(slot.slotId());
        if (tracked.isEmpty()) {
            Entity spawned = spawnWild(world, slot);
            if (spawned != null) {
                if (ownershipStore.updateRanchSlot(slot.slotId(), spawned.getUniqueId())) {
                    warnedMissingSlots.remove(slot.slotId());
                } else {
                    // 記録できなかった個体は同居させず除去する（重複スポーン防止）。
                    plugin.getLogger().warning("B-304 ranch slot record failed for "
                            + slot.slotId() + "; removing untracked spawn");
                    spawned.remove();
                }
            }
            return;
        }
        Entity entity = findLoadedEntity(world, tracked.get());
        if (entity == null) {
            // チャンクはロード済みだが個体が見つからない。原因不明の消失では補充しない。
            if (warnedMissingSlots.add(slot.slotId())) {
                plugin.getLogger().warning("B-304 ranch slot entity missing (not replenished): "
                        + slot.slotId() + " uuid=" + tracked.get());
            }
            return;
        }
        if (PetOwnership.isOwnedByAnyone(entity, petOwnerKey)) {
            detachSlot(world, slot, entity);
            return;
        }
        // 未契約の野生体験個体が区画外へ出ていたらスポーン地点へ戻す（契約済みは上記で分離済み）。
        Location location = entity.getLocation();
        if (location != null && isOutsideRanchEnclosure(slot.structure(),
                location.getX(), location.getY(), location.getZ())) {
            try {
                entity.teleport(new Location(world, slot.spawnX(), slot.spawnY(), slot.spawnZ()));
            } catch (RuntimeException ignored) {
                // テレポート失敗時は次回 tick で再試行する。
            }
            if (entity instanceof LivingEntity living) {
                living.setVelocity(new Vector(0, 0, 0));
            }
        }
    }

    /** 牧場区画（structure）の封じ込め判定。Y方向のみ +1.5、XZは +1.0 の余裕を見る。 */
    static boolean isOutsideRanchEnclosure(PlazaBlueprint.Aabb structure,
            double x, double y, double z) {
        if (structure == null) {
            return false;
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return true;
        }
        return x < structure.minX() || x > structure.maxX() + 1.0
                || y < structure.minY() || y > structure.maxY() + 1.5
                || z < structure.minZ() || z > structure.maxZ() + 1.0;
    }

    private void detachSlot(World world, PlazaBlueprint.RanchSlotSpec slot, Entity entity) {
        entity.getPersistentDataContainer().remove(RANCH_SLOT_KEY);
        entity.setPersistent(true);
        entity.setInvulnerable(false);
        if (entity instanceof LivingEntity living) {
            living.setRemoveWhenFarAway(false);
        }
        Entity replacement = spawnWild(world, slot);
        if (replacement != null
                && ownershipStore.updateRanchSlot(slot.slotId(), replacement.getUniqueId())) {
            warnedMissingSlots.remove(slot.slotId());
            return;
        }
        if (replacement != null) {
            plugin.getLogger().warning("B-304 ranch slot record failed for "
                    + slot.slotId() + "; removing untracked replacement");
            replacement.remove();
        }
        // 補充を記録できない場合はスロットを空け、次回 tick で再試行する。
        ownershipStore.updateRanchSlot(slot.slotId(), null);
    }

    private Entity findLoadedEntity(World world, UUID entityUuid) {
        // ロード済みエンティティのみを走査する（未ロード個体を消失扱いしない）。
        for (Entity entity : world.getEntities()) {
            if (entityUuid.equals(entity.getUniqueId())) {
                return entity;
            }
        }
        return null;
    }

    private Entity spawnWild(World world, PlazaBlueprint.RanchSlotSpec slot) {
        EntityType type = switch (slot.species()) {
            case "allay" -> EntityType.ALLAY;
            case "axolotl" -> EntityType.AXOLOTL;
            case "tropical_fish" -> EntityType.TROPICAL_FISH;
            default -> null;
        };
        if (type == null) {
            return null;
        }
        Location loc = new Location(world, slot.spawnX(), slot.spawnY(), slot.spawnZ());
        Entity entity;
        try {
            entity = world.spawnEntity(loc, type);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 ranch spawn failed for " + slot.slotId(), ex);
            return null;
        }
        if (entity instanceof LivingEntity living) {
            living.setPersistent(true);
            living.setRemoveWhenFarAway(false);
            living.setInvulnerable(true);
            living.setCanPickupItems(false);
            living.setCustomNameVisible(true);
            living.customName(Component.text("体験ペット（" + speciesDisplayName(slot.species()) + "）"));
        }
        if (entity instanceof Allay allay) {
            allay.setCanDuplicate(false);
        }
        entity.getPersistentDataContainer().set(
                RANCH_SLOT_KEY, PersistentDataType.STRING, slot.slotId());
        return entity;
    }

    private static String speciesDisplayName(String species) {
        return switch (species) {
            case "allay" -> "アレイ";
            case "axolotl" -> "ウーパールーパー";
            case "tropical_fish" -> "熱帯魚";
            default -> species;
        };
    }
}
