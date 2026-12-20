package dev.fugu.playerux.plaza;

import dev.fugu.api.combat.CombatOnboardingQuerySpi;
import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.playerux.FuguPlayerUxPlugin;
import dev.fugu.playerux.PetRpgService;
import dev.fugu.playerux.PluginTasks;
import dev.fugu.playerux.plaza.PlazaStore.ReturnPos;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * 広場移動（3秒静止詠唱・10秒クールダウン・3時点再確認）と帰還・安全退出（B-304 §3.3）。
 *
 * <p>移動/被弾/死亡/退出/ワールド変更で詠唱は即時キャンセルしクールダウンは消費しない。
 * 効果適用直前（保存先ワールドへの非同期保存完了後のメインスレッド復帰時）にも
 * 同一 {@code opId}・同一 {@code loginEpoch}・非取消・無移動・無被弾・非交戦・
 * ストア健全・行先所有 UID・権限を再確認し、1つでも欠ければ移動・CD・ペット操作を一切行わない。
 */
public final class PlazaTeleportService implements Listener {

    public static final double MOVE_EPSILON = 1.0e-4;

    private static final Set<String> UNSAFE_GROUND = Set.of(
            "AIR", "CAVE_AIR", "VOID_AIR", "WATER", "LAVA", "FIRE", "SOUL_FIRE",
            "MAGMA_BLOCK", "CACTUS", "SWEET_BERRY_BUSH");
    private static final Set<String> SAFE_FEET_HEAD = Set.of(
            "AIR", "CAVE_AIR", "VOID_AIR", "SHORT_GRASS", "TALL_GRASS", "FERN",
            "LARGE_FERN", "SNOW");

    private record CastState(String opId, long loginEpoch, long castStartMs,
            Location startLocation, boolean startedInPlaza) {}

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private final PlazaStore plazaStore;
    private final Map<UUID, CastState> casts = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> loginEpochs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastDamagedAtMs = new ConcurrentHashMap<>();
    private final AtomicLong epochCounter = new AtomicLong(0L);

    public PlazaTeleportService(FuguPlayerUxPlugin plugin, PlazaWorldService worldService,
            PlazaStore plazaStore) {
        this.plugin = plugin;
        this.worldService = worldService;
        this.plazaStore = plazaStore;
    }

    // ------------------------------------------------------------------ pure helpers

    /**
     * 制限ワールド判定（大小無視）。{@code fugu_raid*} 前方一致・
     * {@code fugu_hunt_arena} 完全一致、および設定由来ワールド名との完全一致。
     */
    public static boolean isRestrictedWorldName(String worldName, String raidWorld,
            String huntWorld) {
        if (worldName == null || worldName.isBlank()) {
            return false;
        }
        String lower = worldName.toLowerCase(Locale.ROOT);
        if (lower.startsWith("fugu_raid") || lower.equals("fugu_hunt_arena")) {
            return true;
        }
        if (raidWorld != null && !raidWorld.isBlank()
                && lower.equals(raidWorld.trim().toLowerCase(Locale.ROOT))) {
            return true;
        }
        return huntWorld != null && !huntWorld.isBlank()
                && lower.equals(huntWorld.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 交戦拒否の純判定。{@code FuguCombat} 有効時は SPI 不在・利用不可（providerId 空白/
     * generation {@code <= 0}）・例外相当をも含めて Fail-Closed で拒否する。
     * {@code isCombatMode} 単独は {@code spiInCombat} に含めない（呼び出し側で渡さない）。
     */
    public static boolean combatDenied(boolean localInCombat, boolean combatPluginEnabled,
            boolean spiPresent, boolean spiUsable, boolean spiInCombat) {
        if (localInCombat) {
            return true;
        }
        if (!combatPluginEnabled) {
            return false;
        }
        return !spiPresent || !spiUsable || spiInCombat;
    }

    /**
     * 詠唱中の移動判定。別ワールド、または座標のいずれかが {@link #MOVE_EPSILON}
     * 以上変化したら移動とみなす（純粋な視線回転 yaw/pitch は検知しない）。
     * ワールド不明（null）は安全側に倒して移動扱い。
     */
    public static boolean isMovement(String fromWorld, String toWorld,
            double fromX, double fromY, double fromZ, double toX, double toY, double toZ) {
        if (fromWorld == null || toWorld == null || !fromWorld.equals(toWorld)) {
            return true;
        }
        if (!Double.isFinite(fromX) || !Double.isFinite(fromY) || !Double.isFinite(fromZ)
                || !Double.isFinite(toX) || !Double.isFinite(toY) || !Double.isFinite(toZ)) {
            return true;
        }
        return Math.abs(toX - fromX) >= MOVE_EPSILON
                || Math.abs(toY - fromY) >= MOVE_EPSILON
                || Math.abs(toZ - fromZ) >= MOVE_EPSILON;
    }

    /**
     * 帰還先の足元安全性（純判定）。地面は固体かつ危険物でなく、
     * 足元・頭上は空気（および草等の無害な通過物）のみを許可する。
     */
    public static boolean isSafeArrival(double x, double y, double z, int minY, int maxY,
            String ground, String feet, String head) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        if (y < minY || y > maxY) {
            return false;
        }
        if (ground == null || feet == null || head == null) {
            return false;
        }
        String g = ground.toUpperCase(Locale.ROOT);
        String f = feet.toUpperCase(Locale.ROOT);
        String h = head.toUpperCase(Locale.ROOT);
        if (UNSAFE_GROUND.contains(g)) {
            return false;
        }
        return SAFE_FEET_HEAD.contains(f) && SAFE_FEET_HEAD.contains(h);
    }

    /** R3 安全退出の純判定: 広場が実効無効で、広場名ワールド内にいる場合のみ退避する。 */
    public static boolean shouldEvacuateStranded(boolean plazaAvailable, String worldName,
            String plazaWorldName) {
        return !plazaAvailable && worldName != null && plazaWorldName != null
                && worldName.equals(plazaWorldName);
    }

    // ------------------------------------------------------------------ cast lifecycle

    public long loginEpochOf(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        return loginEpochs.computeIfAbsent(playerId, ignored -> epochCounter.incrementAndGet());
    }

    public boolean hasActiveCast(UUID playerId) {
        return playerId != null && casts.containsKey(playerId);
    }

    /** 無引数 {@code /hub}（＝詠唱開始）。開始時点のゲート（①）を通った場合のみ詠唱を開始する。 */
    public void startCast(Player player) {
        if (player == null) {
            return;
        }
        String denial = eligibilityDenial(player, false);
        if (denial != null) {
            player.sendMessage(denial);
            return;
        }
        long now = System.currentTimeMillis();
        Long until = cooldownUntilMs.get(player.getUniqueId());
        if (until != null && until > now) {
            long seconds = (until - now + 999L) / 1000L;
            player.sendMessage("§c広場への移動はクールダウン中です（残り約" + seconds + "秒）");
            return;
        }
        Location start = player.getLocation().clone();
        CastState cast = new CastState(UUID.randomUUID().toString(),
                loginEpochOf(player.getUniqueId()), now, start,
                worldService.isOwnedPlazaWorld(player.getWorld()));
        casts.put(player.getUniqueId(), cast);
        double seconds = worldService.config().castTicks() / 20.0;
        player.sendMessage("§e冒険者広場への移動を詠唱中…動かないでください（"
                + trimSeconds(seconds) + "秒）");
        long ticks = Math.max(1L, worldService.config().castTicks());
        UUID playerId = player.getUniqueId();
        String opId = cast.opId();
        try {
            PluginTasks.runLater(plugin, () -> onCastComplete(playerId, opId), ticks);
        } catch (RuntimeException ex) {
            casts.remove(playerId, cast);
            player.sendMessage("§c詠唱を開始できませんでした");
        }
    }

    private static String trimSeconds(double seconds) {
        if (seconds == Math.rint(seconds)) {
            return Long.toString(Math.round(seconds));
        }
        return Double.toString(seconds);
    }

    /** 60 tick 完了時（②）の再確認。 */
    private void onCastComplete(UUID playerId, String opId) {
        CastState cast = casts.get(playerId);
        if (cast == null || !cast.opId().equals(opId)) {
            return; // 進行中にキャンセル済み（CD は消費しない）。
        }
        Player live = Bukkit.getPlayer(playerId);
        if (live == null || !live.isOnline()) {
            casts.remove(playerId, cast);
            return;
        }
        String denial = eligibilityDenial(live, true);
        if (denial != null) {
            casts.remove(playerId, cast);
            live.sendMessage(denial);
            return;
        }
        if (damagedSinceCast(playerId, cast) || movedSinceCast(live, cast)) {
            casts.remove(playerId, cast);
            live.sendMessage("§e詠唱が中断されました（クールダウンは消費されません）");
            return;
        }
        if (cast.startedInPlaza()) {
            // 広場内での再 /hub は ReturnPos を上書きせず中央へ移動する。
            Location dest = worldService.plazaSpawnLocation();
            if (dest == null || !worldService.isOwnedPlazaUid(dest.getWorld().getUID())) {
                casts.remove(playerId, cast);
                live.sendMessage("§c広場の状態が変化したため移動を中止しました");
                return;
            }
            executeTeleport(live, cast, dest);
            return;
        }
        Location from = live.getLocation();
        ReturnPos pos = new ReturnPos(from.getWorld().getUID(), from.getWorld().getName(),
                from.getX(), from.getY(), from.getZ(), from.getYaw(), from.getPitch(),
                cast.opId(), AdventurePlazaConstants.CONFIG_GENERATION,
                System.currentTimeMillis());
        UUID uuid = playerId;
        CastState snapshot = cast;
        plazaStore.saveReturnPos(uuid, pos).whenComplete((saved, error) ->
                PluginTasks.runSync(plugin, () -> afterReturnSaved(uuid, snapshot, saved, error)));
    }

    /** 帰還先の非同期保存からメインスレッドへ戻った直前（③）の最終再確認。 */
    private void afterReturnSaved(UUID playerId, CastState cast, Boolean saved, Throwable error) {
        CastState current = casts.get(playerId);
        if (current == null || !current.opId().equals(cast.opId())) {
            return; // 保存中にキャンセルされた場合は移動・CD・ペット操作を一切行わない。
        }
        Player live = Bukkit.getPlayer(playerId);
        if (live == null || !live.isOnline()) {
            casts.remove(playerId, cast);
            return;
        }
        if (error != null || saved == null || !saved) {
            casts.remove(playerId, cast);
            live.sendMessage("§c帰還先を保存できなかったため移動を中止しました");
            return;
        }
        String denial = eligibilityDenial(live, true);
        if (denial != null || loginEpochOf(playerId) != cast.loginEpoch()
                || damagedSinceCast(playerId, cast) || movedSinceCast(live, cast)) {
            casts.remove(playerId, cast);
            live.sendMessage(denial != null ? denial
                    : "§e詠唱が中断されました（クールダウンは消費されません）");
            return;
        }
        Location dest = worldService.plazaSpawnLocation();
        if (dest == null || dest.getWorld() == null
                || !worldService.isOwnedPlazaUid(dest.getWorld().getUID())) {
            casts.remove(playerId, cast);
            live.sendMessage("§c広場の状態が変化したため移動を中止しました");
            return;
        }
        executeTeleport(live, cast, dest);
    }

    private void executeTeleport(Player live, CastState cast, Location dest) {
        casts.remove(live.getUniqueId(), cast);
        // この時点でのみクールダウンを消費する。
        cooldownUntilMs.put(live.getUniqueId(),
                System.currentTimeMillis() + Math.max(0L, worldService.config().cooldownMs()));
        boolean ok = teleportWithPets(live, dest, "§a冒険者広場へ移動しました");
        if (!ok) {
            // テレポート自体の失敗時はクールダウンを取り消す（ペットは再搭乗済み）。
            cooldownUntilMs.remove(live.getUniqueId());
            live.sendMessage("§c移動に失敗しました（クールダウンは消費されません）");
        }
    }

    /** ペット同伴付きテレポート（効果確定直前のみ detach→teleport→bring を呼ぶ）。 */
    public boolean teleportWithPets(Player player, Location dest, String successMessage) {
        if (player == null || dest == null || dest.getWorld() == null) {
            return false;
        }
        Location from = player.getLocation().clone();
        PetRpgService petService = plugin.petRpgService();
        List<LivingEntity> detached = petService != null
                ? petService.detachCarriedPetsForTeleport(player) : List.of();
        boolean ok;
        try {
            ok = player.teleport(dest);
        } catch (RuntimeException ex) {
            ok = false;
        }
        if (!ok) {
            if (petService != null && !detached.isEmpty()) {
                petService.remountCarriedPets(player, detached);
            }
            // テレポート自体の失敗はクールダウンを消費し直さない（呼び出し側の事前消費も戻す）。
            return false;
        }
        if (petService != null) {
            petService.bringPetsOnTeleport(player, from, dest, detached);
        }
        if (successMessage != null && !successMessage.isBlank()) {
            player.sendMessage(successMessage);
        }
        return true;
    }

    public void cancelCast(UUID playerId, boolean notifyPlayer) {
        if (playerId == null) {
            return;
        }
        CastState removed = casts.remove(playerId);
        if (removed != null && notifyPlayer) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                player.sendMessage("§e詠唱がキャンセルされました（クールダウンは消費されません）");
            }
        }
    }

    /** ゲート共通判定（開始時・完了時・効果直前で共用）。{@code null} なら通過。 */
    private String eligibilityDenial(Player player, boolean allowExistingCast) {
        if (player == null || !player.isOnline()) {
            return "§cプレイヤーがオフラインです";
        }
        if (!worldService.isPlazaAvailable()) {
            return "§c冒険者広場は現在無効です";
        }
        if (!player.hasPermission(AdventurePlazaConstants.PERM_USE)) {
            return "§c冒険者広場を利用する権限がありません";
        }
        if (player.isDead() || player.isSleeping()
                || player.getGameMode() == GameMode.SPECTATOR) {
            return "§c現在の状態では広場へ移動できません";
        }
        if (player.isInsideVehicle()) {
            return "§c乗り物から降りてから移動してください";
        }
        if (isRestrictedWorld(player.getWorld())) {
            return "§cこのワールドからは冒険者広場へ移動できません";
        }
        if (combatDenied(player)) {
            return "§c戦闘中のため広場へは移動できません";
        }
        if (!allowExistingCast && casts.containsKey(player.getUniqueId())) {
            return "§eすでに詠唱中です";
        }
        return null;
    }

    private boolean damagedSinceCast(UUID playerId, CastState cast) {
        Long damagedAt = lastDamagedAtMs.get(playerId);
        return damagedAt != null && damagedAt >= cast.castStartMs();
    }

    private boolean movedSinceCast(Player player, CastState cast) {
        Location start = cast.startLocation();
        Location now = player.getLocation();
        if (start == null || start.getWorld() == null || now.getWorld() == null) {
            return true;
        }
        return isMovement(start.getWorld().getName(), now.getWorld().getName(),
                start.getX(), start.getY(), start.getZ(),
                now.getX(), now.getY(), now.getZ());
    }

    boolean combatDenied(Player player) {
        boolean local = plugin.inCombat(player.getUniqueId());
        boolean combatEnabled = false;
        boolean spiPresent = false;
        boolean spiUsable = false;
        boolean spiInCombat = false;
        Plugin combatPlugin = Bukkit.getPluginManager().getPlugin("FuguCombat");
        if (combatPlugin != null && combatPlugin.isEnabled()) {
            combatEnabled = true;
            CombatOnboardingQuerySpi spi = null;
            try {
                spi = Bukkit.getServicesManager().load(CombatOnboardingQuerySpi.class);
            } catch (RuntimeException | LinkageError ignored) {
                spi = null;
            }
            spiPresent = spi != null;
            if (spi != null) {
                try {
                    String id = spi.providerId();
                    spiUsable = id != null && !id.isBlank() && spi.providerGeneration() > 0L;
                    if (spiUsable) {
                        spiInCombat = spi.isInCombat(player.getUniqueId());
                    }
                } catch (RuntimeException | LinkageError ex) {
                    spiUsable = false;
                    spiInCombat = false;
                }
            }
        }
        return combatDenied(local, combatEnabled, spiPresent, spiUsable, spiInCombat);
    }

    private String configuredRaidWorld() {
        try {
            Plugin raid = Bukkit.getPluginManager().getPlugin("FuguRaid");
            if (raid != null) {
                return raid.getConfig().getString("raid.world", "fugu_raid");
            }
        } catch (RuntimeException ignored) {
            // 設定取得失敗時は既定名のみで判定する。
        }
        return "fugu_raid";
    }

    private String configuredHuntWorld() {
        try {
            Plugin rpg = Bukkit.getPluginManager().getPlugin("FuguRpg");
            if (rpg != null) {
                return rpg.getConfig().getString("hunt.colosseum-world", "fugu_hunt_arena");
            }
        } catch (RuntimeException ignored) {
            // 設定取得失敗時は既定名のみで判定する。
        }
        return "fugu_hunt_arena";
    }

    public boolean isRestrictedWorld(World world) {
        return world != null && isRestrictedWorldName(world.getName(),
                configuredRaidWorld(), configuredHuntWorld());
    }

    public boolean isRestrictedWorldNameRuntime(String worldName) {
        return isRestrictedWorldName(worldName, configuredRaidWorld(), configuredHuntWorld());
    }

    // ------------------------------------------------------------------ back / gates

    /** {@code /hub back} および帰還ゲート（所有確認済み広場内でのみ許可）。 */
    public void returnBack(Player player) {
        if (player == null) {
            return;
        }
        if (!worldService.isPlazaAvailable()) {
            player.sendMessage("§c冒険者広場は現在無効です（/menu をご利用ください）。");
            return;
        }
        if (!player.hasPermission(AdventurePlazaConstants.PERM_USE)) {
            player.sendMessage("§c冒険者広場を利用する権限がありません");
            return;
        }
        if (!worldService.isOwnedPlazaWorld(player.getWorld())) {
            player.sendMessage("§c/hub back は冒険者広場の中でのみ使えます。"
                    + "来たワールドへ戻るには広場内の帰還ゲートをご利用ください。");
            return;
        }
        Optional<ReturnPos> saved = plazaStore.returnPos(player.getUniqueId());
        if (saved.isEmpty()) {
            player.sendMessage("§e帰還先が保存されていません。中央の初期スポーンゲートから"
                    + "出発できます（勝手にワープはしません）。");
            return;
        }
        Location dest = validatedReturnLocation(saved.get());
        if (dest == null) {
            player.sendMessage("§e保存された帰還先が利用できないか危険なため戻れませんでした。"
                    + "中央の初期スポーンゲートをご利用ください。");
            return;
        }
        if (!teleportWithPets(player, dest, "§a元のワールドへ戻りました")) {
            player.sendMessage("§c帰還に失敗しました");
        }
    }

    /** 初期スポーンゲート: メインサバイバルワールドの安全スポーンへ移動する。 */
    public void goToSurvivalSpawn(Player player) {
        if (player == null) {
            return;
        }
        if (!worldService.isPlazaAvailable()) {
            player.sendMessage("§c冒険者広場は現在無効です（/menu をご利用ください）。");
            return;
        }
        if (!worldService.isOwnedPlazaWorld(player.getWorld())) {
            player.sendMessage("§c初期スポーンゲートは冒険者広場の中でのみ使えます。");
            return;
        }
        Location dest = mainSurvivalSpawn();
        if (dest == null) {
            player.sendMessage("§c出発先のワールドスポーンを確認できませんでした");
            return;
        }
        if (!teleportWithPets(player, dest, "§aメインサバイバルの拠点へ出発しました")) {
            player.sendMessage("§c出発に失敗しました");
        }
    }

    /** 保存 ReturnPos を実行時検証して Location 化する（危険・制限・欠落なら {@code null}）。 */
    public Location validatedReturnLocation(ReturnPos pos) {
        if (pos == null || pos.worldUid() == null || pos.worldName() == null
                || pos.worldName().isBlank()
                || !Double.isFinite(pos.x()) || !Double.isFinite(pos.y())
                || !Double.isFinite(pos.z()) || !Float.isFinite(pos.yaw())
                || !Float.isFinite(pos.pitch())) {
            return null;
        }
        if (pos.worldUid().equals(worldService.activeWorldUid().orElse(null))) {
            return null; // 広場自身へは帰還先として扱わない。
        }
        World world = Bukkit.getWorld(pos.worldUid());
        if (world == null || isRestrictedWorld(world)) {
            return null;
        }
        if (!isSafeArrivalRuntime(world, pos)) {
            return null;
        }
        return new Location(world, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch());
    }

    private boolean isSafeArrivalRuntime(World world, ReturnPos pos) {
        int bx = (int) Math.floor(pos.x());
        int by = (int) Math.floor(pos.y());
        int bz = (int) Math.floor(pos.z());
        try {
            world.getChunkAt(bx >> 4, bz >> 4);
        } catch (RuntimeException ex) {
            return false;
        }
        String ground = world.getBlockAt(bx, by - 1, bz).getType().name();
        String feet = world.getBlockAt(bx, by, bz).getType().name();
        String head = world.getBlockAt(bx, by + 1, bz).getType().name();
        return isSafeArrival(pos.x(), pos.y(), pos.z(),
                world.getMinHeight(), world.getMaxHeight(), ground, feet, head);
    }

    /** メインサバイバルワールド（広場・制限ワールド以外で最初の NORMAL）。 */
    public Location mainSurvivalSpawn() {
        for (World world : Bukkit.getWorlds()) {
            if (world.getEnvironment() != World.Environment.NORMAL) {
                continue;
            }
            if (worldService.isPlazaNamedWorld(world) || isRestrictedWorld(world)) {
                continue;
            }
            Location spawn = world.getSpawnLocation();
            if (spawn == null) {
                continue;
            }
            if (isSafeSpawnLocation(spawn)) {
                return spawn;
            }
            // スポーン座標自体が不安全（空中・溶岩・埋没等）なら最高ブロック上も試す。
            try {
                int highestY = world.getHighestBlockYAt(spawn.getBlockX(), spawn.getBlockZ()) + 1;
                Location fallback = new Location(world, spawn.getX(), highestY, spawn.getZ(),
                        spawn.getYaw(), spawn.getPitch());
                if (isSafeSpawnLocation(fallback)) {
                    return fallback;
                }
            } catch (RuntimeException ignored) {
                // 候補ワールドの検証失敗時は次の候補へ進む。
            }
        }
        return null;
    }

    private boolean isSafeSpawnLocation(Location location) {
        if (location == null || location.getWorld() == null
                || !Double.isFinite(location.getX()) || !Double.isFinite(location.getY())
                || !Double.isFinite(location.getZ())) {
            return false;
        }
        World world = location.getWorld();
        int bx = (int) Math.floor(location.getX());
        int by = (int) Math.floor(location.getY());
        int bz = (int) Math.floor(location.getZ());
        try {
            world.getChunkAt(bx >> 4, bz >> 4);
            String ground = world.getBlockAt(bx, by - 1, bz).getType().name();
            String feet = world.getBlockAt(bx, by, bz).getType().name();
            String head = world.getBlockAt(bx, by + 1, bz).getType().name();
            return isSafeArrival(location.getX(), location.getY(), location.getZ(),
                    world.getMinHeight(), world.getMaxHeight(), ground, feet, head);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------ R3 stranded evacuation

    /** 広場実効無効の状態で広場名ワールドに残留/ログインしたプレイヤーを安全退避する。 */
    public void evacuateIfStranded(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        World current = player.getWorld();
        if (!shouldEvacuateStranded(worldService.isPlazaAvailable(),
                current == null ? null : current.getName(), worldService.worldName())) {
            return;
        }
        Location dest = null;
        Optional<ReturnPos> saved = plazaStore.returnPos(player.getUniqueId());
        if (saved.isPresent()) {
            dest = validatedReturnLocationForEvacuation(saved.get());
        }
        if (dest == null) {
            dest = mainSurvivalSpawn();
        }
        if (dest == null) {
            plugin.getLogger().warning("B-304 stranded plaza evacuee " + player.getName()
                    + " has no safe destination");
            return;
        }
        try {
            player.teleport(dest);
            player.sendMessage("§e冒険者広場が無効のため、安全なワールドへ退避しました。");
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 stranded evacuation failed for " + player.getName(), ex);
        }
    }

    /**
     * 退避用検証。広場無効時は所有 UID が無いため {@link #validatedReturnLocation} の
     * 「広場自身への帰還」除外は名前一致で代替する。
     */
    private Location validatedReturnLocationForEvacuation(ReturnPos pos) {
        if (pos == null || pos.worldUid() == null || pos.worldName() == null
                || pos.worldName().isBlank()
                || worldService.worldName().equals(pos.worldName())
                || !Double.isFinite(pos.x()) || !Double.isFinite(pos.y())
                || !Double.isFinite(pos.z())) {
            return null;
        }
        World world = Bukkit.getWorld(pos.worldUid());
        if (world == null || worldService.isPlazaNamedWorld(world) || isRestrictedWorld(world)) {
            return null;
        }
        if (!isSafeArrivalRuntime(world, pos)) {
            return null;
        }
        return new Location(world, pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch());
    }

    public void evacuateStrandedOnlinePlayers() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            evacuateIfStranded(player);
        }
    }

    // ------------------------------------------------------------------ listeners

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        loginEpochs.put(player.getUniqueId(), epochCounter.incrementAndGet());
        lastDamagedAtMs.remove(player.getUniqueId());
        if (shouldEvacuateStranded(worldService.isPlazaAvailable(),
                player.getWorld() == null ? null : player.getWorld().getName(),
                worldService.worldName())) {
            UUID playerId = player.getUniqueId();
            PluginTasks.runLater(plugin, () -> {
                Player live = Bukkit.getPlayer(playerId);
                if (live != null) {
                    evacuateIfStranded(live);
                }
            }, 1L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            UUID playerId = player.getUniqueId();
            if (!event.isCancelled()) {
                lastDamagedAtMs.put(playerId, System.currentTimeMillis());
            }
            if (casts.containsKey(playerId)
                    && (!event.isCancelled() || worldService.isOwnedPlazaWorld(player.getWorld()))) {
                cancelCast(playerId, true);
            }
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (!casts.containsKey(player.getUniqueId())) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null) {
            cancelCast(player.getUniqueId(), true);
            return;
        }
        if (isMovement(from.getWorld() == null ? null : from.getWorld().getName(),
                to.getWorld() == null ? null : to.getWorld().getName(),
                from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ())) {
            cancelCast(player.getUniqueId(), true);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        cancelCast(event.getEntity().getUniqueId(), false);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        cancelCast(playerId, false);
        loginEpochs.remove(playerId);
        lastDamagedAtMs.remove(playerId);
        // クールダウンはログアウトでリセットしない（再ログインでの不正な連用を防ぐ）。
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        cancelCast(event.getPlayer().getUniqueId(), true);
    }

    public void shutdown() {
        casts.clear();
        lastDamagedAtMs.clear();
        loginEpochs.clear();
    }

}
