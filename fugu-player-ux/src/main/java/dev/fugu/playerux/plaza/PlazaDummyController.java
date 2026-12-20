package dev.fugu.playerux.plaza;

import dev.fugu.playerux.FuguPlayerUxPlugin;
import dev.fugu.playerux.PluginTasks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * 訓練かかし×3体の維持（B-304 §3.6）。
 *
 * <p>{@code fugu-combat} の実タグ（{@code fugu_combat_training_dummy} /
 * {@code fugu_combat_studio_dummy}）を持つ非永続 ArmorStand を道場チャンク
 * ロード時と100 tick監視で維持する。台帳（combat側所有PDC）は汚染しない。
 */
public final class PlazaDummyController implements Listener {

    /** {@code TrainingDummyService.TAG_DUMMY} と同一文字列（依存なく二重化しないため定数で参照）。 */
    public static final String TAG_DUMMY = "fugu_combat_training_dummy";
    /** {@code TrainingDummyService.TAG_STUDIO_DUMMY} と同一文字列。 */
    public static final String TAG_STUDIO_DUMMY = "fugu_combat_studio_dummy";

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private final NamespacedKey dummySlotKey;
    private int taskId = -1;

    public PlazaDummyController(FuguPlayerUxPlugin plugin, PlazaWorldService worldService) {
        this.plugin = plugin;
        this.worldService = worldService;
        this.dummySlotKey = new NamespacedKey(plugin, "plaza_dummy_slot");
    }

    public synchronized void start() {
        if (taskId != -1) {
            return;
        }
        taskId = Bukkit.getScheduler()
                .runTaskTimer(plugin, this::ensureDummies, 100L, 100L)
                .getTaskId();
        ensureDummies();
    }

    public synchronized void shutdown() {
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        World world = event.getWorld();
        if (world != null && worldService.isOwnedPlazaWorld(world)) {
            PluginTasks.runLater(plugin, this::ensureDummies, 1L);
        }
    }

    void ensureDummies() {
        if (!worldService.isPlazaAvailable()) {
            return;
        }
        World world = worldService.activeWorld();
        if (world == null) {
            return;
        }
        for (PlazaBlueprint.DummyPlacement placement : PlazaBlueprint.dummies()) {
            int cx = ((int) Math.floor(placement.x())) >> 4;
            int cz = ((int) Math.floor(placement.z())) >> 4;
            if (!world.isChunkLoaded(cx, cz)) {
                continue;
            }
            if (findDummy(world, placement) != null) {
                continue;
            }
            spawnDummy(world, placement);
        }
    }

    private ArmorStand findDummy(World world, PlazaBlueprint.DummyPlacement placement) {
        int cx = ((int) Math.floor(placement.x())) >> 4;
        int cz = ((int) Math.floor(placement.z())) >> 4;
        org.bukkit.Chunk chunk = world.getChunkAt(cx, cz);
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof ArmorStand stand) || !stand.isValid()) {
                continue;
            }
            String slot = stand.getPersistentDataContainer()
                    .get(dummySlotKey, PersistentDataType.STRING);
            if (placement.id().equals(slot)) {
                return stand;
            }
            // PDC 欠落個体でも両タグ＋近接位置なら同一かかしとして扱う（重複を防ぐ）。
            if (stand.getScoreboardTags().contains(TAG_DUMMY)
                    && stand.getScoreboardTags().contains(TAG_STUDIO_DUMMY)
                    && stand.getLocation().distanceSquared(
                            new Location(world, placement.x(), placement.y(), placement.z()))
                    < 4.0) {
                return stand;
            }
        }
        return null;
    }

    private void spawnDummy(World world, PlazaBlueprint.DummyPlacement placement) {
        Location loc = new Location(world, placement.x(), placement.y(), placement.z(),
                placement.yaw(), 0.0f);
        try {
            world.spawn(loc, ArmorStand.class, stand -> {
                stand.setPersistent(false);
                stand.setBasePlate(true);
                stand.setArms(true);
                stand.setGravity(false);
                stand.setCanPickupItems(false);
                stand.setInvulnerable(false);
                stand.addScoreboardTag(TAG_DUMMY);
                stand.addScoreboardTag(TAG_STUDIO_DUMMY);
                stand.getEquipment().setHelmet(new ItemStack(Material.HAY_BLOCK));
                stand.getEquipment()
                        .setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
                AttributeInstance maxHp = stand.getAttribute(Attribute.MAX_HEALTH);
                if (maxHp != null) {
                    maxHp.setBaseValue(1024.0);
                }
                stand.setHealth(1024.0);
                stand.setCustomNameVisible(true);
                stand.customName(net.kyori.adventure.text.Component.text("訓練かかし"));
                stand.getPersistentDataContainer().set(
                        dummySlotKey, PersistentDataType.STRING, placement.id());
            });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 plaza dummy spawn failed: " + placement.id(), ex);
        }
    }
}
