package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.playerux.FuguPlayerUxPlugin;
import dev.fugu.playerux.PluginTasks;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;

/**
 * 再生採集練習（22箇所）の完全分離コントローラ（B-304 §3.4）。
 *
 * <p>対象座標の破壊は {@code LOWEST} で常にキャンセルし、外部の報酬・ドロップ・
 * トースト経路へ1回も流さない。実効有効・設定有効・サバイバル・適正ツール・
 * 残回数がある場合のみ耐久予約してプレースホルダへ視覚置換し、60 tick 後に
 * 一致を確認して復元する（報酬・達成は一切発生しない）。
 */
public final class PlazaRegenResourceController implements Listener {

    private static final Map<String, PlazaBlueprint.RegenResourceSpot> SPOTS = buildSpotMap();

    private static Map<String, PlazaBlueprint.RegenResourceSpot> buildSpotMap() {
        Map<String, PlazaBlueprint.RegenResourceSpot> map = new HashMap<>();
        for (PlazaBlueprint.RegenResourceSpot spot : PlazaBlueprint.regenResources()) {
            map.put(key(spot.x(), spot.y(), spot.z()), spot);
        }
        return Map.copyOf(map);
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private final PlazaStore plazaStore;
    private final PlazaConfig config;
    private final Map<String, PlazaBlueprint.RegenResourceSpot> pendingRestores =
            new ConcurrentHashMap<>();
    /** 耐久予約の非同期処理中座標（連打での多重予約を防ぐ）。 */
    private final java.util.Set<String> inflightReserves =
            ConcurrentHashMap.newKeySet();

    public PlazaRegenResourceController(FuguPlayerUxPlugin plugin, PlazaWorldService worldService,
            PlazaStore plazaStore, PlazaConfig config) {
        this.plugin = plugin;
        this.worldService = worldService;
        this.plazaStore = plazaStore;
        this.config = config;
    }

    // ------------------------------------------------------------------ pure helpers

    /**
     * 適正ツール判定（純判定）。
     * 石・石炭はツルハシ必須、原木は斧必須、作物は任意（素手含む）。
     */
    static boolean isProperTool(String category, String heldMaterialName) {
        if (category == null) {
            return false;
        }
        String held = heldMaterialName == null ? "" : heldMaterialName.toUpperCase(Locale.ROOT);
        return switch (category.toUpperCase(Locale.ROOT)) {
            case "STONE", "COAL_ORE" -> held.endsWith("_PICKAXE");
            case "OAK_LOG" -> held.endsWith("_AXE") && !held.endsWith("_PICKAXE");
            case "WHEAT", "CARROTS", "POTATOES" -> true;
            default -> false;
        };
    }

    static boolean isCropSpot(PlazaBlueprint.RegenResourceSpot spot) {
        return spot != null && spot.matureAge() > 0;
    }

    // ------------------------------------------------------------------ break handling

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        PlazaBlueprint.RegenResourceSpot spot = SPOTS.get(
                key(block.getX(), block.getY(), block.getZ()));
        if (spot == null || !worldService.isOwnedPlazaWorld(block.getWorld())) {
            return; // 他ワールドの同座標ブロックには一切干渉しない。
        }
        // 常にキャンセルする（このイベントに相乗りする外部報酬経路へ流さない）。
        event.setCancelled(true);
        String coordKey = key(block.getX(), block.getY(), block.getZ());
        if (pendingRestores.containsKey(coordKey) || isPlaceholder(block, spot)) {
            return; // プレースホルダ表示中は練習として数えない。
        }
        if (!block.getType().name().equals(spot.material())) {
            return;
        }
        org.bukkit.entity.Player player = event.getPlayer();
        if (!worldService.isPlazaAvailable() || !config.regenPracticeEnabled()) {
            return;
        }
        if (player.getGameMode() != GameMode.SURVIVAL) {
            player.sendMessage("§e採集練習はサバイバルモードでできます");
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        String heldName = held == null ? "" : held.getType().name();
        if (!isProperTool(spot.category(), heldName)) {
            player.sendMessage("§e適正ツールを持っていません（石・石炭はツルハシ、"
                    + "原木は斧、作物は素手でも練習できます）");
            return;
        }
        if (plazaStore.practiceAttemptsUsed(player.getUniqueId())
                >= AdventurePlazaConstants.MAX_REGEN_PRACTICE_ATTEMPTS) {
            player.sendMessage("§e再生採集練習は上限に達しました（"
                    + AdventurePlazaConstants.MAX_REGEN_PRACTICE_ATTEMPTS + "/"
                    + AdventurePlazaConstants.MAX_REGEN_PRACTICE_ATTEMPTS
                    + "）。実採集や生活職は釣り堀または /rtp へ");
            return;
        }
        if (!inflightReserves.add(coordKey)) {
            return; // 予約処理中の連打は1回として扱う。
        }
        UUID playerId = player.getUniqueId();
        String opId = UUID.randomUUID().toString();
        plazaStore.reservePracticeAttempt(playerId, opId,
                        AdventurePlazaConstants.CONFIG_GENERATION,
                        AdventurePlazaConstants.MAX_REGEN_PRACTICE_ATTEMPTS)
                .whenComplete((used, error) -> PluginTasks.runSync(plugin, () -> {
                    // メインスレッド上で先に解除し、同一スレッド内の次イベントと競合させない。
                    inflightReserves.remove(coordKey);
                    org.bukkit.entity.Player live = Bukkit.getPlayer(playerId);
                    if (error != null || used == null || used < 0) {
                        if (live != null && live.isOnline()) {
                            live.sendMessage("§c採集練習を予約できませんでした");
                        }
                        return;
                    }
                    applyPlaceholder(coordKey, spot, used, live);
                }));
    }

    private void applyPlaceholder(String coordKey, PlazaBlueprint.RegenResourceSpot spot,
            int usedCount, org.bukkit.entity.Player live) {
        World world = worldService.activeWorld();
        if (world == null || !worldService.isOwnedPlazaWorld(world)) {
            return;
        }
        Block block = world.getBlockAt(spot.x(), spot.y(), spot.z());
        if (!block.getType().name().equals(spot.material())
                || (isCropSpot(spot) && ageOf(block) != spot.matureAge())) {
            if (live != null && live.isOnline()) {
                live.sendMessage("§e資源の状態が変化していたため練習は行われませんでした");
            }
            return;
        }
        pendingRestores.put(coordKey, spot);
        block.setBlockData(createData(spot.placeholderMaterial(),
                isCropSpot(spot) ? 0 : -1), false);
        if (live != null && live.isOnline()) {
            live.sendMessage("§e報酬・ドロップなしの採集練習（" + usedCount + "/"
                    + AdventurePlazaConstants.MAX_REGEN_PRACTICE_ATTEMPTS
                    + "）・実採集や生活職は釣り堀または /rtp へ");
        }
        PluginTasks.runLater(plugin, () -> restoreIfPlaceholder(coordKey, spot, false), 60L);
    }

    private boolean isPlaceholder(Block block, PlazaBlueprint.RegenResourceSpot spot) {
        if (block == null || !block.getType().name().equals(spot.placeholderMaterial())) {
            return false;
        }
        // 作物は同マテリアルで age=0 のときのみプレースホルダとみなす。
        return !isCropSpot(spot) || ageOf(block) == 0;
    }

    private boolean restoreIfPlaceholder(String coordKey, PlazaBlueprint.RegenResourceSpot spot,
            boolean onlyLoadedChunks) {
        World world = worldService.activeWorld();
        if (world == null) {
            return false;
        }
        int cx = spot.x() >> 4;
        int cz = spot.z() >> 4;
        if (onlyLoadedChunks && !world.isChunkLoaded(cx, cz)) {
            return false;
        }
        Block block = world.getBlockAt(spot.x(), spot.y(), spot.z());
        if (!isPlaceholder(block, spot)) {
            pendingRestores.remove(coordKey);
            return false;
        }
        block.setBlockData(createData(spot.material(), spot.matureAge()), false);
        pendingRestores.remove(coordKey);
        return true;
    }

    private static int ageOf(Block block) {
        try {
            if (block.getBlockData() instanceof Ageable ageable) {
                return ageable.getAge();
            }
        } catch (RuntimeException ignored) {
            // 判定不能時は -1（プレースホルダとみなさない）。
        }
        return -1;
    }

    private static BlockData createData(String materialName, int age) {
        Material material = Material.matchMaterial(materialName);
        if (material == null) {
            return Bukkit.createBlockData(Material.BEDROCK);
        }
        BlockData data = Bukkit.createBlockData(material);
        if (age >= 0 && data instanceof Ageable ageable) {
            ageable.setAge(Math.max(0, Math.min(ageable.getMaximumAge(), age)));
        }
        return data;
    }

    /** 停止時: 現在ロード済みかつプレースホルダ一致の所有座標のみ同期復元する。 */
    public void shutdownSyncRestore() {
        inflightReserves.clear();
        for (Map.Entry<String, PlazaBlueprint.RegenResourceSpot> entry
                : Map.copyOf(pendingRestores).entrySet()) {
            try {
                restoreIfPlaceholder(entry.getKey(), entry.getValue(), true);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "B-304 regen placeholder restore failed at " + entry.getKey(), ex);
            }
        }
        pendingRestores.clear();
    }

    public boolean hasPendingRestore(int x, int y, int z) {
        return pendingRestores.containsKey(key(x, y, z));
    }

    static PlazaBlueprint.RegenResourceSpot spotAt(int x, int y, int z) {
        return SPOTS.get(key(x, y, z));
    }
}
