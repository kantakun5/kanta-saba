package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.playerux.FuguPlayerUxPlugin;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;

/**
 * 所有確認済み広場内の環境保護（B-304 §3.2/§3.6）。
 *
 * <p>ブロック破壊/設置（バケツ汲み出し含む）・爆発・ピストン・落下ブロック・
 * 畑踏み荒らし・火災/自然消滅・自然湧き・PvP・プレイヤー被ダメ・エンダーパール/
 * コーラスフルーツ越壁・金床劣化（使用後の損傷回復。GUI開放自体は妨げない）を遮断する。プレイヤーから
 * 訓練かかし（ArmorStand）への攻撃のみ通し、空虚救出3点セット
 * （Move/Teleport・Join {@code y < 50}・VOIDダメージ無効）を備える。
 */
public final class PlazaProtectionListener implements Listener {

    private static final NamespacedKey RANCH_SLOT_KEY =
            NamespacedKey.fromString(AdventurePlazaConstants.PLAZA_RANCH_SLOT_KEY);
    private static final NamespacedKey OWNED_ENTITY_KEY =
            NamespacedKey.fromString(AdventurePlazaConstants.PLAZA_OWNED_ENTITY_KEY);

    private static final Set<String> BLOCKED_SPAWN_REASONS = Set.of(
            "SPAWNER_EGG", "DISPENSE_EGG", "EGG", "BREEDING", "NATURAL", "JOCKEY",
            "PATROL", "RAID", "REINFORCEMENTS", "VILLAGE_DEFENSE", "VILLAGE_INVASION",
            "NETHER_PORTAL", "LIGHTNING", "BUILD_SNOWMAN", "BUILD_IRONGOLEM",
            "BUILD_WITHER", "CURED", "INFECTION", "TRAP", "SILVERFISH_BLOCK",
            "ENDER_PEARL");

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private final Set<UUID> pendingRescues = ConcurrentHashMap.newKeySet();

    public PlazaProtectionListener(FuguPlayerUxPlugin plugin, PlazaWorldService worldService) {
        this.plugin = plugin;
        this.worldService = worldService;
    }

    private boolean isOwned(World world) {
        // 所有確認済みワールド（activeWorldUid 設定済み）のみ対象とする。
        // ストアが実行中に不健全化しても保護自体は維持し、建築の改変を許さない。
        return worldService.isOwnedPlazaWorld(world);
    }

    // ------------------------------------------------------------------ blocks

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (isOwned(event.getPlayer().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (isOwned(event.getPlayer().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (event.getBlock() != null && isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (event.getEntity() != null && isOwned(event.getEntity().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        // 落下ブロックの着地・畑踏み荒らし・モブによるブロック改変を遮断する。
        if (event.getBlock() != null && isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent event) {
        if (event.getBlock() != null && isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        if (isOwned(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    /**
     * 耕地踏み荒らし・大鍋の水位変動・焚き火消火の遮断。
     *
     * <p>FuguCooking の StationListener は HIGH で調理台クリックをキャンセルするため、
     * 本ハンドラは {@code HIGHEST + ignoreCancelled=true} とし、調理台の食材投入は
     * 一切妨げず、FuguCooking が消費しなかったバニラ操作だけを止める。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onProtectedInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (player == null || !isOwned(player.getWorld())) {
            return;
        }
        Action action = event.getAction();
        if (action == Action.PHYSICAL) {
            var clicked = event.getClickedBlock();
            if (clicked != null && clicked.getType() == Material.FARMLAND) {
                event.setCancelled(true);
            }
            return;
        }
        if (action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        var clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        Material clickedType = clicked.getType();
        Material heldType = event.getItem() == null ? Material.AIR : event.getItem().getType();
        if ((clickedType == Material.WATER_CAULDRON || clickedType == Material.CAULDRON)
                && (heldType == Material.GLASS_BOTTLE || heldType == Material.POTION
                        || heldType == Material.BUCKET || heldType == Material.WATER_BUCKET
                        || heldType == Material.LAVA_BUCKET
                        || heldType == Material.POWDER_SNOW_BUCKET)) {
            event.setCancelled(true);
            return;
        }
        if ((clickedType == Material.CAMPFIRE || clickedType == Material.SOUL_CAMPFIRE)
                && (heldType.name().endsWith("_SHOVEL")
                        || heldType == Material.WATER_BUCKET
                        || heldType == Material.SPLASH_POTION)) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ spawns & damage

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        Entity entity = event.getEntity();
        if (entity == null || !isOwned(entity.getWorld())) {
            return;
        }
        CreatureSpawnEvent.SpawnReason reason = event.getSpawnReason();
        if (isBlockedPlazaSpawnReason(reason == null ? null : reason.name())) {
            event.setCancelled(true);
            return;
        }
        if (isManagedPlazaSpawn(entity)) {
            return;
        }
        event.setCancelled(true);
    }

    /**
     * プレイヤー・自然スポーン遮断の純判定。プラグイン管理生成（{@code CUSTOM} と
     * {@code DEFAULT}）のみ管理個体判定へ進め、それ以外（スポーンエッグ・繁殖・
     * 自然湧き等および未知理由）は遮断する。
     */
    static boolean isBlockedPlazaSpawnReason(String reasonName) {
        if (reasonName == null || reasonName.isBlank()) {
            return true;
        }
        String reason = reasonName.trim().toUpperCase(Locale.ROOT);
        if (reason.equals("CUSTOM") || reason.equals("DEFAULT")) {
            return false;
        }
        if (BLOCKED_SPAWN_REASONS.contains(reason)) {
            return true;
        }
        // 未知の理由も Fail-Closed で遮断する（CUSTOM/DEFAULT のみ許可）。
        return true;
    }

    /** 広場管理下の生成（商人・牧場個体・訓練かかし）は自然湧き遮断から除外する。 */
    private boolean isManagedPlazaSpawn(Entity entity) {
        try {
            var pdc = entity.getPersistentDataContainer();
            if (pdc.has(RANCH_SLOT_KEY, PersistentDataType.STRING)
                    || pdc.has(OWNED_ENTITY_KEY)) {
                return true;
            }
        } catch (RuntimeException ignored) {
            // PDC 判定不能時は位置・タグ判定へ進む。
        }
        if (entity.getScoreboardTags().contains(PlazaDummyController.TAG_DUMMY)
                && entity.getScoreboardTags().contains(PlazaDummyController.TAG_STUDIO_DUMMY)) {
            return true;
        }
        Location loc = entity.getLocation();
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        // 牧場個体は spawnEntity 直後の PDC 付与前にイベントが来るため区画内種別で許可する。
        for (PlazaBlueprint.RanchSlotSpec slot : PlazaBlueprint.ranchSlots()) {
            if ((slot.species().equals("allay") && entity.getType() == EntityType.ALLAY)
                    || (slot.species().equals("axolotl") && entity.getType() == EntityType.AXOLOTL)
                    || (slot.species().equals("tropical_fish")
                            && entity.getType() == EntityType.TROPICAL_FISH)) {
                if (slot.structure().contains(bx, by, bz)) {
                    return true;
                }
            }
        }
        // 商人村人は屋台フットプリント内のみ許可する。
        if (entity.getType() == EntityType.VILLAGER) {
            for (PlazaBlueprint.TraderStallSpec stall : PlazaBlueprint.traderStalls()) {
                if (stall.footprint().contains(bx, by, bz)) {
                    return true;
                }
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDamage(EntityDamageEvent event) {
        Entity victim = event.getEntity();
        if (victim == null || !isOwned(victim.getWorld())) {
            return;
        }
        // プレイヤー被ダメ（PvP・落下・VOID・爆発等）を全遮断する。
        if (victim instanceof Player) {
            event.setCancelled(true);
            return;
        }
        // 訓練かかしへの攻撃のみ TrainingDummyService / SkillService へ通す。
        if (victim instanceof ArmorStand
                && victim.getScoreboardTags().contains(PlazaDummyController.TAG_DUMMY)) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        boolean fromOwned = from != null && isOwned(from.getWorld());
        boolean toOwned = to != null && isOwned(to.getWorld());
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if ((fromOwned || toOwned)
                && (cause == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                        || cause == PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT)) {
            event.setCancelled(true);
            return;
        }
        // 空虚救出（Teleport点）: 行先が広場内で y<50 なら中央スポーンへ差し替える。
        if (to != null && toOwned && to.getY() < 50.0) {
            Location spawn = worldService.plazaSpawnLocation();
            if (spawn != null) {
                event.setTo(spawn);
            }
        }
    }

    /**
     * 金床の劣化防止（GUI開放は妨げない）。
     *
     * <p>通常アイテムでの右クリック開放（{@code InventoryOpenEvent(ANVIL)} /
     * {@code FirstActionToastListener} の {@code ID_ANVIL}）は一切遮断せず、
     * 結果スロット（raw 2）からの受け取りもキャンセルしない。使用後に金床ブロックが
     * 損傷状態（CHIPPED/DAMAGED_ANVIL）へ変化した場合のみ、次tickで元の
     * {@code ANVIL} へ回復する。trial 品の金床合成遮断は
     * {@code TrialKitProtectionListener}（PrepareAnvil）が担当する。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAnvilResult(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !isOwned(player.getWorld())) {
            return;
        }
        var view = event.getView();
        if (view == null || view.getTopInventory() == null
                || view.getTopInventory().getType() != InventoryType.ANVIL) {
            return;
        }
        if (event.getRawSlot() != 2 || event.getClickedInventory() == null
                || !event.getClickedInventory().equals(view.getTopInventory())) {
            return;
        }
        if (!(view.getTopInventory().getHolder() instanceof BlockState state)) {
            return;
        }
        Location anvilLocation = state.getBlock().getLocation();
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                var block = anvilLocation.getBlock();
                Material type = block.getType();
                if (type == Material.CHIPPED_ANVIL || type == Material.DAMAGED_ANVIL) {
                    block.setType(Material.ANVIL, false);
                }
            });
        } catch (RuntimeException ignored) {
            // スケジュール失敗時は劣化回復を行わない（GUI利用自体には影響しない）。
        }
    }

    // ------------------------------------------------------------------ void rescue

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location to = event.getTo();
        if (to == null || !isOwned(to.getWorld()) || to.getY() >= 50.0) {
            return;
        }
        scheduleRescue(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Location loc = player.getLocation();
        if (loc != null && isOwned(loc.getWorld()) && loc.getY() < 50.0) {
            scheduleRescue(player);
        }
    }

    private void scheduleRescue(Player player) {
        if (player == null || !pendingRescues.add(player.getUniqueId())) {
            return;
        }
        UUID playerId = player.getUniqueId();
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                pendingRescues.remove(playerId);
                Player live = Bukkit.getPlayer(playerId);
                if (live == null || !live.isOnline()) {
                    return;
                }
                Location spawn = worldService.plazaSpawnLocation();
                if (spawn != null && isOwned(spawn.getWorld())) {
                    live.teleport(spawn);
                }
            });
        } catch (RuntimeException ex) {
            pendingRescues.remove(playerId);
        }
    }
}
