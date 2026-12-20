package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.playerux.FuguPlayerUxPlugin;
import dev.fugu.playerux.PluginTasks;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Vector3f;

/**
 * キオスク/ゲート台座19種の右クリック処理（B-304 §3.6/§3.7）。
 *
 * <p>{@link PlazaBlueprint.KioskSpec} の固定テーブルのみで処理し、500msデバウンスする。
 * {@code /rtp} 案内板は料金/CDの案内メッセージのみで自動コマンド発火は行わない。
 * 各キオスクには視認性の高い非永続 {@code TextDisplay} 看板ラベルを出す。
 */
public final class PlazaKioskService implements Listener {

    private static final long DEBOUNCE_MS = 500L;
    private static final Map<String, PlazaBlueprint.KioskSpec> BY_CELL = buildCellMap();

    static final double STALL_LABEL_Z = -41.8;
    static final Display.Brightness FULL_LABEL_BRIGHTNESS = new Display.Brightness(15, 15);

    private record RanchLabelSpec(String id, double x, double y, double z,
            String title, String subtitle) {
    }

    private static final List<RanchLabelSpec> RANCH_LABELS = List.of(
            new RanchLabelSpec("ranch_allay", 43.5, 67.85, 34.0,
                    "【アレイ牧場】", "Shift+アメジストで契約体験"),
            new RanchLabelSpec("ranch_axolotl", 43.5, 67.25, 45.0,
                    "【ウーパールーパー池】", "野生ペット保護区画"),
            new RanchLabelSpec("ranch_tropical", 52.5, 68.45, 45.0,
                    "【熱帯魚水槽】", "野生ペット保護区画"));

    private static Map<String, PlazaBlueprint.KioskSpec> buildCellMap() {
        Map<String, PlazaBlueprint.KioskSpec> map = new HashMap<>();
        for (PlazaBlueprint.KioskSpec spec : PlazaBlueprint.kiosks()) {
            var fp = spec.footprint();
            for (int x = fp.minX(); x <= fp.maxX(); x++) {
                for (int y = fp.minY(); y <= fp.maxY(); y++) {
                    for (int z = fp.minZ(); z <= fp.maxZ(); z++) {
                        map.put(x + "," + y + "," + z, spec);
                    }
                }
            }
        }
        return Map.copyOf(map);
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private final PlazaTeleportService teleportService;
    private final PlazaTrialKit trialKit;
    private final NamespacedKey labelKey;
    private final Map<UUID, Long> lastInteractMs = new ConcurrentHashMap<>();
    private int taskId = -1;

    public PlazaKioskService(FuguPlayerUxPlugin plugin, PlazaWorldService worldService,
            PlazaTeleportService teleportService, PlazaTrialKit trialKit) {
        this.plugin = plugin;
        this.worldService = worldService;
        this.teleportService = teleportService;
        this.trialKit = trialKit;
        this.labelKey = new NamespacedKey(plugin, "plaza_kiosk_label");
    }

    public synchronized void start() {
        if (taskId != -1) {
            return;
        }
        taskId = Bukkit.getScheduler()
                .runTaskTimer(plugin, this::ensureLabels, 100L, 100L)
                .getTaskId();
        ensureLabels();
    }

    public synchronized void shutdown() {
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (event.getWorld() != null && worldService.isOwnedPlazaWorld(event.getWorld())) {
            PluginTasks.runLater(plugin, this::ensureLabels, 1L);
        }
    }

    // ------------------------------------------------------------------ labels

    void ensureLabels() {
        if (!worldService.isPlazaAvailable()) {
            return;
        }
        World world = worldService.activeWorld();
        if (world == null) {
            return;
        }
        for (PlazaBlueprint.KioskSpec spec : PlazaBlueprint.kiosks()) {
            int cx = spec.interactX() >> 4;
            int cz = spec.interactZ() >> 4;
            if (!world.isChunkLoaded(cx, cz)) {
                continue;
            }
            if (findLabelById(world, spec.interactX(), spec.interactZ(), spec.id()) != null) {
                continue;
            }
            spawnLabel(world, spec);
        }
        for (PlazaBlueprint.TraderStallSpec stall : PlazaBlueprint.traderStalls()) {
            String labelId = "stall_" + stall.traderId();
            int blockX = (int) Math.floor(stall.x());
            int blockZ = Location.locToBlock(STALL_LABEL_Z);
            int cx = blockX >> 4;
            int cz = blockZ >> 4;
            if (!world.isChunkLoaded(cx, cz)) {
                continue;
            }
            if (findLabelById(world, blockX, blockZ, labelId) != null) {
                continue;
            }
            spawnStallLabel(world, stall, labelId);
        }
        for (RanchLabelSpec ranch : RANCH_LABELS) {
            int blockX = (int) Math.floor(ranch.x());
            int blockZ = (int) Math.floor(ranch.z());
            int cx = blockX >> 4;
            int cz = blockZ >> 4;
            if (!world.isChunkLoaded(cx, cz)) {
                continue;
            }
            if (findLabelById(world, blockX, blockZ, ranch.id()) != null) {
                continue;
            }
            spawnRanchLabel(world, ranch);
        }
    }

    static double labelYForKiosk(PlazaBlueprint.KioskSpec spec) {
        return Math.max(spec.interactY() + 2.45, spec.footprint().maxY() + 1.45);
    }

    static double labelYForStall(PlazaBlueprint.TraderStallSpec stall) {
        return stall.footprint().maxY() + 1.15;
    }

    private TextDisplay findLabelById(World world, int blockX, int blockZ, String id) {
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        for (Entity entity : world.getChunkAt(cx, cz).getEntities()) {
            if (entity instanceof TextDisplay display
                    && id.equals(display.getPersistentDataContainer()
                            .get(labelKey, PersistentDataType.STRING))) {
                return display;
            }
        }
        return null;
    }

    private void spawnLabel(World world, PlazaBlueprint.KioskSpec spec) {
        Component text = Component.empty()
                .append(Component.text(spec.title(), NamedTextColor.YELLOW))
                .appendNewline()
                .append(Component.text(spec.subtitle(), NamedTextColor.WHITE));
        spawnTextLabel(world, spec.interactX() + 0.5, labelYForKiosk(spec),
                spec.interactZ() + 0.5, spec.id(), text, 1.2f);
    }

    private void spawnStallLabel(World world, PlazaBlueprint.TraderStallSpec stall, String labelId) {
        Component text = Component.empty()
                .append(Component.text("【" + stall.displayName() + "】", NamedTextColor.GOLD))
                .appendNewline()
                .append(Component.text("対面クリックで解禁・取引", NamedTextColor.WHITE));
        spawnTextLabel(world, stall.x(), labelYForStall(stall), STALL_LABEL_Z,
                labelId, text, 1.75f);
    }

    private void spawnRanchLabel(World world, RanchLabelSpec ranch) {
        Component text = Component.empty()
                .append(Component.text(ranch.title(), NamedTextColor.GOLD))
                .appendNewline()
                .append(Component.text(ranch.subtitle(), NamedTextColor.WHITE));
        spawnTextLabel(world, ranch.x(), ranch.y(), ranch.z(), ranch.id(), text, 1.2f);
    }

    private void spawnTextLabel(World world, double x, double y, double z,
            String id, Component text, float scale) {
        Location loc = new Location(world, x, y, z);
        try {
            TextDisplay display = world.spawn(loc, TextDisplay.class, spawned -> {
                spawned.setBrightness(FULL_LABEL_BRIGHTNESS);
                spawned.setPersistent(false);
                spawned.setInvulnerable(true);
                spawned.setBillboard(Display.Billboard.CENTER);
                spawned.setAlignment(TextDisplay.TextAlignment.CENTER);
                spawned.setBackgroundColor(org.bukkit.Color.fromARGB(216, 16, 18, 26));
                spawned.setShadowed(true);
                spawned.setSeeThrough(false);
                spawned.setLineWidth(280);
                Transformation prev = spawned.getTransformation();
                spawned.setTransformation(new Transformation(prev.getTranslation(),
                        prev.getLeftRotation(), new Vector3f(scale, scale, scale),
                        prev.getRightRotation()));
                spawned.text(text);
                spawned.getPersistentDataContainer().set(
                        labelKey, PersistentDataType.STRING, id);
            });
            if (display == null) {
                plugin.getLogger().warning("B-304 kiosk label spawn returned null: " + id);
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 kiosk label spawn failed: " + id, ex);
        }
    }

    // ------------------------------------------------------------------ interaction

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK
                || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null || !worldService.isPlazaAvailable()
                || !worldService.isOwnedPlazaWorld(block.getWorld())) {
            return;
        }
        PlazaBlueprint.KioskSpec spec = BY_CELL.get(
                key(block.getX(), block.getY(), block.getZ()));
        if (spec == null) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (!player.hasPermission(AdventurePlazaConstants.PERM_USE)) {
            player.sendMessage("§c冒険者広場を利用する権限がありません");
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastInteractMs.get(player.getUniqueId());
        if (last != null && now - last < DEBOUNCE_MS) {
            return;
        }
        lastInteractMs.put(player.getUniqueId(), now);
        handleAction(spec.action(), player);
    }

    private void handleAction(PlazaBlueprint.KioskAction action, Player player) {
        switch (action) {
            case TRIAL_KIT_DISPENSER -> trialKit.claim(player);
            case MENU_GUIDE -> dispatch(player, "menu");
            case EARNING_GUIDE -> dispatch(player, "kasegi");
            case LOGIN_REWARD -> dispatch(player, "loginreward");
            case DAILY_CHALLENGE -> dispatch(player, "daily");
            case ACHIEVEMENTS -> dispatch(player, "achievements");
            case MAILBOX_CLAIM -> dispatch(player, "fugu claim");
            case RETURN_GATE -> teleportService.returnBack(player);
            case SURVIVAL_SPAWN_GATE -> teleportService.goToSurvivalSpawn(player);
            case RTP_INFO_BOARD -> {
                // 自動発火せず案内のみ（正規 /rtp の料金・CD と隣のスポーンゲートを案内する）。
                long costMinor = plugin.getConfig().getLong("rtp-cost-minor", 250_000L);
                long cooldownSeconds = plugin.getConfig().getLong("rtp-cooldown-ms", 180_000L) / 1000L;
                player.sendMessage("§eランダム転送案内: /rtp は通常ワールドで使えます（料金 "
                        + formatCoin(costMinor) + "、クールダウン約 "
                        + cooldownSeconds + "秒）。自動では発火しません。"
                        + "隣の初期スポーンゲートからも出発できます。");
            }
            case AUCTION_COUNTER -> dispatch(player, "auction");
            case MARKET_BOARD -> dispatch(player, "kabu");
            case COMBAT_CLASS_BOARD -> player.sendMessage(
                    "§e訓練道場の案内: 6職の選択は /class、戦闘モードは Gキーです。"
                            + "道場のかかしでスキル練習ができます。");
            case HUNT_DEPARTURE_BOARD -> dispatch(player, "hunt");
            case RAID_INFO_BOARD -> player.sendMessage(
                    "§eレイド出発案内: レイドは別ワールドへ出発します（参加費900C）。"
                            + "/raid ui で案内を開けます（ここからは自動入場しません）。");
            case FORGE_GUIDE -> dispatch(player, "forge open");
            case GACHA_ALTAR -> dispatch(player, "gacha");
            case COINTOSS_TABLE -> player.sendMessage(
                    "§eコイントスは /cointoss [相手] [金額] で遊べます。"
                            + "社交ラウンジの実プレイ卓もご利用ください。");
            case JUKEBOX_STAGE -> {
                if (!dispatch(player, "jb ui")) {
                    player.sendMessage("§e音楽ステージ: 台上のジュークボックスで音楽を奏でられます。");
                }
            }
        }
    }

    private String formatCoin(long minor) {
        int scale = Math.max(0, plugin.getConfig().getInt("currency-scale", 2));
        java.text.NumberFormat format =
                java.text.NumberFormat.getNumberInstance(java.util.Locale.ROOT);
        format.setGroupingUsed(true);
        format.setMinimumFractionDigits(0);
        format.setMaximumFractionDigits(scale);
        return format.format(java.math.BigDecimal.valueOf(minor, scale));
    }

    private boolean dispatch(Player player, String command) {
        try {
            return Bukkit.dispatchCommand(player, command);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 kiosk dispatch failed: /" + command, ex);
            return false;
        }
    }

    static PlazaBlueprint.KioskSpec kioskAt(int x, int y, int z) {
        return BY_CELL.get(key(x, y, z));
    }
}
