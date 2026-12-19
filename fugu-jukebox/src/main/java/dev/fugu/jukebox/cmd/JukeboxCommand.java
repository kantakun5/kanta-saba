package dev.fugu.jukebox.cmd;

import dev.fugu.jukebox.FuguJukeboxPlugin;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.policy.VolumeSyncModel;
import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.ingest.CatalogSearchService;
import dev.fugu.jukebox.ingest.YtDlpIngestService;
import dev.fugu.jukebox.service.BackpackService;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.service.PlaybackSession;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Full command interface for /jukebox (/jb) with Japanese messages and tab completion.
 */
public final class JukeboxCommand implements CommandExecutor, TabCompleter {
    private static final List<String> PLAYER_SUBS = List.of(
            "add", "search", "play", "stop", "pause", "resume", "next", "prev",
            "album", "eq", "volume", "backpack", "headbang", "cover",
            "grab", "listen", "unlisten", "sync", "ui", "fallback", "status"
    );
    private static final List<String> ADMIN_SUBS = List.of("reload", "admin");

    private final FuguJukeboxPlugin plugin;
    private final Supplier<List<String>> activeJobIdsSupplier;
    private final Supplier<List<String>> onlinePlayerNamesSupplier;

    public JukeboxCommand(FuguJukeboxPlugin plugin) {
        this(
                plugin,
                () -> plugin != null && plugin.ingestService() != null
                        ? plugin.ingestService().activeJobIds()
                        : List.of(),
                () -> Bukkit.getServer() == null
                        ? List.of()
                        : Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
    }

    JukeboxCommand(
            FuguJukeboxPlugin plugin,
            Supplier<List<String>> activeJobIdsSupplier,
            Supplier<List<String>> onlinePlayerNamesSupplier) {
        this.plugin = plugin;
        this.activeJobIdsSupplier = Objects.requireNonNull(activeJobIdsSupplier, "activeJobIdsSupplier");
        this.onlinePlayerNamesSupplier = Objects.requireNonNull(onlinePlayerNamesSupplier, "onlinePlayerNamesSupplier");
    }

    static boolean isAdmin(CommandSender sender) {
        return sender != null && (sender.hasPermission("fugujukebox.admin") || sender.isOp());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("reload".equals(sub)) {
            if (!sender.hasPermission("fugujukebox.admin")) {
                msg(sender, "権限がありません", NamedTextColor.RED);
                return true;
            }
            plugin.reloadJukeboxConfig();
            msg(sender, "設定をリロードしました", NamedTextColor.GREEN);
            return true;
        }
        if ("admin".equals(sub)) {
            return handleAdmin(sender, args);
        }
        if ("status".equals(sub)) {
            if (!sender.hasPermission("fugujukebox.use")) {
                msg(sender, "権限がありません", NamedTextColor.RED);
                return true;
            }
            return handleStatus(sender);
        }
        if (!(sender instanceof Player player)) {
            msg(sender, "このコマンドはプレイヤー専用です", NamedTextColor.RED);
            return true;
        }
        if (!player.hasPermission("fugujukebox.use")) {
            msg(player, "権限がありません", NamedTextColor.RED);
            return true;
        }
        return switch (sub) {
            case "add" -> handleAdd(player, args);
            case "search" -> handleSearch(player, args);
            case "play" -> handlePlay(player, args);
            case "stop" -> handleControl(player, "STOP");
            case "pause" -> handleControl(player, "PAUSE");
            case "resume" -> handleControl(player, "RESUME");
            case "next" -> handleControl(player, "NEXT");
            case "prev" -> handleControl(player, "PREV");
            case "album" -> handleAlbum(player, args);
            case "eq" -> handleEq(player, args);
            case "volume", "vol" -> handleVolume(player, args);
            case "backpack", "bp" -> {
                plugin.backpackService().toggleBackpackCommand(player);
                yield true;
            }
            case "headbang", "hb" -> handleHeadbang(player, args);
            case "cover" -> handleCover(player, args);
            case "grab" -> handleGrab(player, args);
            case "listen" -> handleListen(player, args);
            case "unlisten" -> handleUnlisten(player);
            case "sync" -> handleSync(player, args);
            case "ui" -> handleUi(player, args);
            case "fallback" -> handleFallback(player);
            default -> {
                sendHelp(sender);
                yield true;
            }
        };
    }

    private boolean handleAdd(Player player, String[] args) {
        if (args.length < 2) {
            msg(player, "使い方: /jb add <url> [playlist] (YouTube / Spotify / Apple Music 公開URL対応)", NamedTextColor.GOLD);
            return true;
        }
        String url = args[1];
        boolean playlist = args.length >= 3 && ("playlist".equalsIgnoreCase(args[2]) || "true".equalsIgnoreCase(args[2]));
        YtDlpIngestService.SubmitResult res = plugin.ingestService().submit(player.getUniqueId(), url, playlist);
        if (!res.accepted()) {
            msg(player, res.error(), NamedTextColor.RED);
        } else {
            msg(player, "取り込みを開始しました (" + res.jobId() + ")", NamedTextColor.GREEN);
        }
        return true;
    }

    private boolean handlePlay(Player player, String[] args) {
        if (args.length < 2) {
            msg(player, "使い方: /jb play <trackId|曲名>", NamedTextColor.GOLD);
            return true;
        }
        String query = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        Optional<TrackMeta> track = plugin.libraryStore().findTrackByQuery(player.getUniqueId(), query);
        if (track.isEmpty()) {
            msg(player, "該当する曲が見つかりません: " + query, NamedTextColor.RED);
            return true;
        }
        String err = plugin.playbackManager().playTrack(player, null, track.get().trackId());
        if (!err.isEmpty()) {
            msg(player, err, NamedTextColor.RED);
        } else {
            msg(player, "再生開始: " + track.get().title(), NamedTextColor.GREEN);
        }
        return true;
    }

    private boolean handleControl(Player player, String action) {
        String err = plugin.playbackManager().control(player, null, action, 0L);
        if (!err.isEmpty()) {
            msg(player, err, NamedTextColor.GOLD);
        } else {
            msg(player, "操作完了: " + action, NamedTextColor.AQUA);
        }
        return true;
    }

    private boolean handleAlbum(Player player, String[] args) {
        if (args.length < 2) {
            msg(player, "使い方: /jb album <create|rename|delete|add|remove|reorder|play|list> ...", NamedTextColor.GOLD);
            return true;
        }
        LibraryStore store = plugin.libraryStore();
        UUID uid = player.getUniqueId();
        String op = args[1].toLowerCase(Locale.ROOT);
        try {
            switch (op) {
                case "list" -> {
                    List<Album> albums = store.listAlbums(uid);
                    if (albums.isEmpty()) {
                        msg(player, "アルバムはまだありません", NamedTextColor.GRAY);
                    } else {
                        for (Album a : albums) {
                            msg(player, a.albumId() + " : " + a.name() + " (" + a.trackIds().size() + "曲)", NamedTextColor.AQUA);
                        }
                    }
                }
                case "create" -> {
                    if (args.length < 3) {
                        msg(player, "使い方: /jb album create <アルバム名>", NamedTextColor.GOLD);
                        return true;
                    }
                    String name = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                    Album a = store.createAlbum(uid, name, List.of());
                    msg(player, "アルバムを作成しました: " + a.name() + " (" + a.albumId() + ")", NamedTextColor.GREEN);
                    plugin.channelHandler().sendLibraryPage(player, 0);
                }
                case "rename" -> {
                    if (args.length < 4) {
                        msg(player, "使い方: /jb album rename <albumId> <新しい名前>", NamedTextColor.GOLD);
                        return true;
                    }
                    String newName = String.join(" ", Arrays.copyOfRange(args, 3, args.length));
                    Album a = store.renameAlbum(uid, args[2], newName);
                    msg(player, "アルバム名を変更しました: " + a.name(), NamedTextColor.GREEN);
                    plugin.channelHandler().sendLibraryPage(player, 0);
                }
                case "delete" -> {
                    if (args.length < 3) {
                        msg(player, "使い方: /jb album delete <albumId>", NamedTextColor.GOLD);
                        return true;
                    }
                    boolean removed = store.deleteAlbum(uid, args[2]);
                    msg(player, removed ? "アルバムを削除しました" : "アルバムが見つかりません", removed ? NamedTextColor.GREEN : NamedTextColor.RED);
                    plugin.channelHandler().sendLibraryPage(player, 0);
                }
                case "add" -> {
                    if (args.length < 4) {
                        msg(player, "使い方: /jb album add <albumId> <trackId>", NamedTextColor.GOLD);
                        return true;
                    }
                    Album a = store.addTrackToAlbum(uid, args[2], args[3]);
                    msg(player, "曲を追加しました: " + a.name() + " (" + a.trackIds().size() + "曲)", NamedTextColor.GREEN);
                    plugin.channelHandler().sendLibraryPage(player, 0);
                }
                case "remove" -> {
                    if (args.length < 4) {
                        msg(player, "使い方: /jb album remove <albumId> <trackId>", NamedTextColor.GOLD);
                        return true;
                    }
                    Album a = store.removeTrackFromAlbum(uid, args[2], args[3]);
                    msg(player, "曲を削除しました: " + a.name(), NamedTextColor.GREEN);
                    plugin.channelHandler().sendLibraryPage(player, 0);
                }
                case "reorder" -> {
                    if (args.length < 5) {
                        msg(player, "使い方: /jb album reorder <albumId> <fromIdx> <toIdx>", NamedTextColor.GOLD);
                        return true;
                    }
                    int from = Integer.parseInt(args[3]);
                    int to = Integer.parseInt(args[4]);
                    Album a = store.reorderAlbumTrack(uid, args[2], from, to);
                    msg(player, "曲順を変更しました: " + a.name(), NamedTextColor.GREEN);
                    plugin.channelHandler().sendLibraryPage(player, 0);
                }
                case "play" -> {
                    if (args.length < 3) {
                        msg(player, "使い方: /jb album play <albumId> [startIndex]", NamedTextColor.GOLD);
                        return true;
                    }
                    int idx = args.length >= 4 ? Integer.parseInt(args[3]) : 0;
                    String err = plugin.playbackManager().playAlbum(player, null, args[2], idx);
                    msg(player, err.isEmpty() ? "アルバム再生を開始しました" : err, err.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED);
                }
                default -> msg(player, "不明なアルバム操作: " + op, NamedTextColor.RED);
            }
        } catch (Exception e) {
            msg(player, "エラー: " + e.getMessage(), NamedTextColor.RED);
        }
        return true;
    }

    private boolean handleEq(Player player, String[] args) {
        LibraryStore store = plugin.libraryStore();
        UUID uid = player.getUniqueId();
        PlayerJukeboxSettings cur = store.getSettings(uid);
        PlayerEqState eq = cur.eq();
        if (args.length < 2 || "list".equalsIgnoreCase(args[1])) {
            msg(player, "現在のEQ: " + eq.activeOwnProfile().name() + " (" + eq.activeProfileId() + ")", NamedTextColor.AQUA);
            msg(player, "他人用EQ: " + (eq.othersOverrideEnabled() ? eq.othersProfile().name() : "自分EQを継承")
                    + " / 再生者EQバイパス: " + (eq.bypassEmitterEq() ? "ON" : "OFF"), NamedTextColor.GRAY);
            List<String> ids = new ArrayList<>();
            for (EqProfile p : DefaultEqProfiles.ALL) ids.add(p.id());
            ids.addAll(eq.customProfiles().keySet());
            msg(player, "利用可能: " + String.join(", ", ids), NamedTextColor.WHITE);
            return true;
        }
        String op = args[1].toLowerCase(Locale.ROOT);
        try {
            PlayerEqState nextEq = switch (op) {
                case "select" -> {
                    if (args.length < 3) throw new IllegalArgumentException("/jb eq select <profileId>");
                    yield EqPolicy.selectOwnProfile(eq, args[2]);
                }
                case "set" -> {
                    if (args.length < 4) throw new IllegalArgumentException("/jb eq set <band0..9> <gainDb> [q]");
                    int band = Integer.parseInt(args[2]);
                    double gain = Double.parseDouble(args[3]);
                    EqBand existing = eq.activeOwnProfile().bands().get(band);
                    double q = args.length >= 5 ? Double.parseDouble(args[4]) : existing.q();
                    yield EqPolicy.editOwnBand(eq, band, gain, q, existing.type());
                }
                case "reset" -> EqPolicy.selectOwnProfile(EqPolicy.resetOthersOverride(eq), DefaultEqProfiles.FLAT.id());
                case "others" -> {
                    if (args.length >= 3 && "reset".equalsIgnoreCase(args[2])) {
                        yield EqPolicy.resetOthersOverride(eq);
                    }
                    if (args.length < 3) throw new IllegalArgumentException("/jb eq others <profileId|reset>");
                    yield EqPolicy.selectOthersProfile(eq, args[2]);
                }
                case "bypass" -> {
                    boolean val = args.length >= 3
                            ? ("on".equalsIgnoreCase(args[2]) || "true".equalsIgnoreCase(args[2]))
                            : !eq.bypassEmitterEq();
                    yield EqPolicy.setBypassEmitterEq(eq, val);
                }
                default -> throw new IllegalArgumentException("不明なEQコマンド: " + op);
            };
            PlayerJukeboxSettings updated = new PlayerJukeboxSettings(
                    cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), nextEq, cur.mobHeadbangEnabled(), cur.allowSyncListen()
            );
            store.updateSettings(uid, updated);
            plugin.channelHandler().sendSettingsSync(player, 0L);
            plugin.playbackManager().onOwnerEqChanged(uid, nextEq);
            msg(player, "EQを更新しました: " + nextEq.activeOwnProfile().name(), NamedTextColor.GREEN);
        } catch (Exception e) {
            msg(player, "EQエラー: " + e.getMessage(), NamedTextColor.RED);
        }
        return true;
    }

    private boolean handleVolume(Player player, String[] args) {
        if (args.length < 3) {
            PlayerJukeboxSettings cur = plugin.libraryStore().getSettings(player.getUniqueId());
            msg(player, String.format("音量: own=%d%% / others=%d%% (変更: /jb volume <own|others> <0..100>)",
                    Math.round(cur.ownVolume() * 100.0), Math.round(cur.othersVolume() * 100.0)), NamedTextColor.AQUA);
            return true;
        }
        String target = args[1].toLowerCase(Locale.ROOT);
        double pct;
        try {
            pct = Double.parseDouble(args[2]);
        } catch (NumberFormatException e) {
            msg(player, "0〜100の数値を指定してください", NamedTextColor.RED);
            return true;
        }
        double norm = VolumeSyncModel.clamp01(pct / 100.0);
        PlayerJukeboxSettings cur = plugin.libraryStore().getSettings(player.getUniqueId());
        double own = "own".equals(target) ? norm : cur.ownVolume();
        double others = "others".equals(target) ? norm : cur.othersVolume();
        if (!"own".equals(target) && !"others".equals(target)) {
            msg(player, "own または others を指定してください", NamedTextColor.RED);
            return true;
        }
        PlayerJukeboxSettings updated = new PlayerJukeboxSettings(
                own, others, cur.volumeRevision() + 1L, cur.eq(), cur.mobHeadbangEnabled(), cur.allowSyncListen()
        );
        plugin.libraryStore().updateSettings(player.getUniqueId(), updated);
        plugin.channelHandler().sendSettingsSync(player, 0L);
        msg(player, String.format("音量を更新しました: own=%d%% / others=%d%%",
                Math.round(own * 100.0), Math.round(others * 100.0)), NamedTextColor.GREEN);
        return true;
    }

    /** Resolved meaning of the second /jb headbang argument (extra arguments are ignored). */
    enum HeadbangAction { TOGGLE, ON, OFF, STATUS, USAGE }

    /** Primitive beat snapshot for status display; intentionally independent of the service BeatView type. */
    record HeadbangBeatView(float bpm, boolean hype) {
    }

    /**
     * Dependencies used by the headbang command. The production instance delegates to the plugin;
     * tests supply a fake so on/off/status/unknown dispatch is verifiable without a Bukkit server.
     */
    interface HeadbangDeps {
        PlayerJukeboxSettings settings(UUID playerId);

        void updateSettings(UUID playerId, PlayerJukeboxSettings updated);

        void sendSettingsSync(Player player);

        JukeboxConfig config();

        Optional<PlaybackSession> findByOwner(UUID ownerId);

        HeadbangBeatView latestBeat(String sessionId);
    }

    static HeadbangAction resolveHeadbangAction(String[] args) {
        if (args == null || args.length < 2 || args[1] == null) {
            return HeadbangAction.TOGGLE;
        }
        if ("status".equalsIgnoreCase(args[1])) {
            return HeadbangAction.STATUS;
        }
        if ("on".equalsIgnoreCase(args[1]) || "true".equalsIgnoreCase(args[1])) {
            return HeadbangAction.ON;
        }
        if ("off".equalsIgnoreCase(args[1]) || "false".equalsIgnoreCase(args[1])) {
            return HeadbangAction.OFF;
        }
        return HeadbangAction.USAGE;
    }

    private boolean handleHeadbang(Player player, String[] args) {
        return handleHeadbang(player, args, pluginHeadbangDeps());
    }

    boolean handleHeadbang(Player player, String[] args, HeadbangDeps deps) {
        Objects.requireNonNull(deps, "deps");
        UUID uid = player.getUniqueId();
        PlayerJukeboxSettings cur = deps.settings(uid);
        if (cur == null) {
            cur = PlayerJukeboxSettings.defaults();
        }
        HeadbangAction action = resolveHeadbangAction(args);
        if (action == HeadbangAction.STATUS) {
            sendHeadbangStatus(player, cur, deps);
            return true;
        }
        if (action == HeadbangAction.USAGE) {
            msg(player, "使い方: /jb headbang [on|off|status]", NamedTextColor.GOLD);
            return true;
        }
        boolean next = switch (action) {
            case ON -> true;
            case OFF -> false;
            default -> !cur.mobHeadbangEnabled();
        };
        PlayerJukeboxSettings updated = new PlayerJukeboxSettings(
                cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), cur.eq(), next, cur.allowSyncListen()
        );
        deps.updateSettings(uid, updated);
        deps.sendSettingsSync(player);
        msg(player, "モブヘドバンを " + (next ? "ON" : "OFF") + " にしました", NamedTextColor.GREEN);
        return true;
    }

    private HeadbangDeps pluginHeadbangDeps() {
        return new HeadbangDeps() {
            @Override
            public PlayerJukeboxSettings settings(UUID playerId) {
                return plugin.libraryStore().getSettings(playerId);
            }

            @Override
            public void updateSettings(UUID playerId, PlayerJukeboxSettings updated) {
                plugin.libraryStore().updateSettings(playerId, updated);
            }

            @Override
            public void sendSettingsSync(Player player) {
                plugin.channelHandler().sendSettingsSync(player, 0L);
            }

            @Override
            public JukeboxConfig config() {
                return plugin.jukeboxConfig();
            }

            @Override
            public Optional<PlaybackSession> findByOwner(UUID ownerId) {
                PlaybackManager pm = plugin.playbackManager();
                return pm == null ? Optional.empty() : pm.findByOwner(ownerId);
            }

            @Override
            public HeadbangBeatView latestBeat(String sessionId) {
                if (plugin.headbangService() == null) {
                    return null;
                }
                var beat = plugin.headbangService().latestBeatForSession(sessionId);
                return beat == null ? null : new HeadbangBeatView(beat.bpm(), beat.hype());
            }
        };
    }

    private void sendHeadbangStatus(Player player, PlayerJukeboxSettings cur, HeadbangDeps deps) {
        JukeboxConfig cfg = deps.config();
        boolean enabled = cur.mobHeadbangEnabled();
        boolean playing = false;
        String trackTitle = "";
        float bpm = 120.0f;
        boolean hype = false;
        if (enabled) {
            Optional<PlaybackSession> sessionOpt = deps.findByOwner(player.getUniqueId());
            if (sessionOpt != null && sessionOpt.isPresent() && !sessionOpt.get().paused()) {
                HeadbangBeatView beat = deps.latestBeat(sessionOpt.get().sessionId());
                if (beat != null) {
                    playing = true;
                    String title = sessionOpt.get().displayTitle();
                    trackTitle = title == null ? "" : title;
                    bpm = beat.bpm();
                    hype = beat.hype();
                }
            }
        }
        List<String> lines = formatHeadbangStatus(
                enabled,
                cfg == null ? 24.0 : cfg.mobHeadbangRadius(),
                cfg == null ? 32 : cfg.mobHeadbangMaxPerSession(),
                cfg == null ? 64 : cfg.mobHeadbangGlobalTickCap(),
                cfg == null || cfg.mobHeadbangAllowTamedPets(),
                cfg == null || cfg.mobHeadbangAllowNamedVillagers(),
                cfg == null ? null : cfg.mobHeadbangGroups(),
                cfg == null ? 0.62 : cfg.mobHeadbangHypeThreshold(),
                cfg == null ? 90 : cfg.mobHeadbangPhaseSpreadMs(),
                playing, trackTitle, bpm, hype
        );
        for (int i = 0; i < lines.size(); i++) {
            msg(player, lines.get(i), i == 0 ? NamedTextColor.AQUA : NamedTextColor.GRAY);
        }
    }

    static List<String> formatHeadbangStatus(
            boolean enabled,
            double radiusMeters,
            int maxPerSession,
            int globalTickCap,
            boolean allowTamedPets,
            boolean allowNamedVillagers,
            Map<String, Boolean> groups,
            double hypeThreshold,
            int phaseSpreadMs,
            boolean playing,
            String trackTitle,
            float bpm,
            boolean hype
    ) {
        List<String> lines = new ArrayList<>();
        lines.add("モブヘドバン: " + (enabled ? "ON" : "OFF"));
        lines.add("対象: 半径" + radiusMeters + "m / per-session上限 " + maxPerSession
                + " / global上限 " + globalTickCap + "/tick");
        lines.add("テイム済みペット参加: " + (allowTamedPets ? "許可" : "不可")
                + " / 名前付き村人・行商人参加: " + (allowNamedVillagers ? "許可" : "不可")
                + "（座り・保護PDC/タグ付き商人NPCなどは許可設定でも除外）");
        lines.add("グループ: 四足=" + groupOnOff(groups, "quad")
                + " 人型=" + groupOnOff(groups, "humanoid")
                + " 節足=" + groupOnOff(groups, "arthropod")
                + " 小型=" + groupOnOff(groups, "small")
                + " スライム=" + groupOnOff(groups, "slime")
                + " 浮遊=" + groupOnOff(groups, "floating")
                + " 重量級=" + groupOnOff(groups, "heavy")
                + " その他=" + groupOnOff(groups, "default"));
        lines.add("盛り上がり閾値: " + hypeThreshold + " / 位相ずれ幅: " + phaseSpreadMs + "ms");
        if (playing) {
            lines.add("再生中: " + (trackTitle == null ? "" : trackTitle)
                    + " / BPM " + formatBpm(bpm)
                    + " / 盛り上がり: " + (hype ? "ON" : "OFF"));
        }
        return List.copyOf(lines);
    }

    private static String groupOnOff(Map<String, Boolean> groups, String key) {
        if (groups == null) {
            return "ON";
        }
        Boolean value = groups.get(key);
        return value == null || value ? "ON" : "OFF";
    }

    private static String formatBpm(float bpm) {
        if (!Float.isFinite(bpm)) {
            return "120";
        }
        if (bpm == Math.rint(bpm)) {
            return String.valueOf((long) bpm);
        }
        return String.valueOf(bpm);
    }

    private boolean handleCover(Player player, String[] args) {
        if (args.length < 3 || !"refetch".equalsIgnoreCase(args[1])) {
            msg(player, "使い方: /jb cover refetch <trackId> [検索クエリ]", NamedTextColor.GOLD);
            return true;
        }
        String trackId = args[2];
        String query = args.length >= 4 ? String.join(" ", Arrays.copyOfRange(args, 3, args.length)) : "";
        Optional<TrackMeta> opt = plugin.libraryStore().getTrack(player.getUniqueId(), trackId);
        if (opt.isEmpty()) {
            msg(player, "曲が見つかりません: " + trackId, NamedTextColor.RED);
            return true;
        }
        TrackMeta track = opt.get();
        UUID uid = player.getUniqueId();
        msg(player, "カバーアートを再検索しています...", NamedTextColor.AQUA);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            CoverArtService.CoverResult res = plugin.coverArtService().refetchWithQuery(
                    query, track.title(), track.artist(), track.durationMs()
            );
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player online = Bukkit.getPlayer(uid);
                if (!res.present()) {
                    if (online != null) msg(online, "カバーアートが見つかりませんでした", NamedTextColor.GOLD);
                    return;
                }
                try {
                    Optional<TrackMeta> updated = plugin.libraryStore().updateTrackCover(
                            uid, trackId, res.coverHash(), res.coverSource()
                    );
                    updated.ifPresent(t -> plugin.playbackManager().onTrackCoverUpdated(uid, t));
                    if (online != null) {
                        plugin.channelHandler().sendLibraryPage(online, 0);
                        msg(online, "カバーアートを更新しました (" + res.coverSource() + ")", NamedTextColor.GREEN);
                    }
                } catch (IOException e) {
                    if (online != null) msg(online, "保存に失敗しました", NamedTextColor.RED);
                }
            });
        });
        return true;
    }

    private boolean handleGrab(Player player, String[] args) {
        UUID targetOwner = null;
        if (args.length >= 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target != null) {
                targetOwner = target.getUniqueId();
            }
        }
        String err = plugin.playbackManager().grabFromSession(player, "", targetOwner, false);
        if (!err.isEmpty()) {
            msg(player, err, NamedTextColor.GOLD);
        } else {
            msg(player, "再生中の曲を自分のライブラリへ取得しました！", NamedTextColor.GREEN);
        }
        return true;
    }

    private boolean handleListen(Player player, String[] args) {
        if (args.length < 2) {
            msg(player, "使い方: /jb listen <player>", NamedTextColor.GOLD);
            return true;
        }
        return startSyncWithName(player, args[1]);
    }

    private boolean handleUnlisten(Player player) {
        boolean stopped = plugin.playbackManager().stopSyncListen(player, "同期聴取を終了しました");
        if (stopped) {
            msg(player, "同期聴取を終了しました", NamedTextColor.AQUA);
        } else {
            msg(player, "現在同期聴取していません", NamedTextColor.GRAY);
        }
        return true;
    }

    private boolean handleSync(Player player, String[] args) {
        if (args.length < 2) {
            return sendSyncStatus(player);
        }
        String arg = args[1].trim();
        String lower = arg.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "off", "stop" -> handleUnlisten(player);
            case "allow", "on" -> setSyncAllow(player, true);
            case "deny" -> setSyncAllow(player, false);
            case "status" -> sendSyncStatus(player);
            default -> startSyncWithName(player, arg);
        };
    }

    private boolean startSyncWithName(Player player, String targetName) {
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            target = Bukkit.getPlayer(targetName);
        }
        if (target == null || !target.isOnline()) {
            msg(player, "プレイヤーが見つかりません: " + targetName, NamedTextColor.RED);
            return true;
        }
        var res = plugin.playbackManager().startSyncListen(player, target.getUniqueId());
        if (!res.accepted()) {
            msg(player, res.errorMessage(), NamedTextColor.RED);
        } else {
            msg(player, "同期聴取を開始しました: " + res.session().ownerName(), NamedTextColor.GREEN);
        }
        return true;
    }

    private boolean setSyncAllow(Player player, boolean allow) {
        UUID uid = player.getUniqueId();
        PlayerJukeboxSettings cur = plugin.libraryStore().getSettings(uid);
        PlayerJukeboxSettings updated = cur.withAllowSyncListen(allow);
        plugin.libraryStore().updateSettings(uid, updated);
        plugin.channelHandler().sendSettingsSync(player, 0L);
        plugin.playbackManager().onAllowSyncListenChanged(uid, allow);
        msg(player, "同期聴取の許可を " + (allow ? "ON" : "OFF") + " にしました", NamedTextColor.GREEN);
        return true;
    }

    private boolean sendSyncStatus(Player player) {
        UUID uid = player.getUniqueId();
        PlayerJukeboxSettings settings = plugin.libraryStore().getSettings(uid);
        Optional<UUID> hostOpt = plugin.playbackManager().syncListenService().getHost(uid);
        int listeners = plugin.playbackManager().syncListenService().getListenersForHost(uid).size();
        if (hostOpt.isPresent()) {
            PlaybackSession session = plugin.playbackManager().findByOwner(hostOpt.get()).orElse(null);
            String hostName = session != null ? session.ownerName() : hostOpt.get().toString().substring(0, 8);
            String spatial = session != null ? PlaybackManager.computeSpatialMode(player, session) : "2D";
            String title = session != null ? session.displayTitle() : "";
            msg(player, "同期中: " + hostName + " [" + spatial + "] " + title
                    + " | 許可=" + (settings.allowSyncListen() ? "ON" : "OFF")
                    + " | 自分の同期リスナー=" + listeners + "人", NamedTextColor.AQUA);
        } else {
            msg(player, "同期中: なし | 許可=" + (settings.allowSyncListen() ? "ON" : "OFF")
                    + " | 自分の同期リスナー=" + listeners + "人", NamedTextColor.AQUA);
        }
        return true;
    }

    private boolean handleSearch(Player player, String[] args) {
        if (args.length < 2) {
            msg(player, "使い方: /jb search [yt] <曲名・アーティスト名>", NamedTextColor.GOLD);
            return true;
        }
        CatalogSearchModels.SearchSource source = CatalogSearchModels.SearchSource.APPLE;
        int queryStart = 1;
        if (args.length >= 3 && ("yt".equalsIgnoreCase(args[1]) || "youtube".equalsIgnoreCase(args[1]))) {
            source = CatalogSearchModels.SearchSource.YOUTUBE;
            queryStart = 2;
        } else if (args.length >= 3 && "apple".equalsIgnoreCase(args[1])) {
            source = CatalogSearchModels.SearchSource.APPLE;
            queryStart = 2;
        }
        String rawQuery = String.join(" ", Arrays.copyOfRange(args, queryStart, args.length)).trim();
        CatalogSearchService svc = plugin != null ? plugin.catalogSearchService() : null;
        if (svc == null) {
            msg(player, "検索サービスが利用できません", NamedTextColor.RED);
            return true;
        }
        msg(player, source.displayName() + " で検索中: " + rawQuery, NamedTextColor.AQUA);
        UUID uid = player.getUniqueId();
        svc.searchAsync(uid, source, rawQuery, 5, resp -> {
            if (plugin == null || !plugin.isEnabled()) {
                return;
            }
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Player online = Bukkit.getPlayer(uid);
                    if (online == null || !online.isOnline()) {
                        return;
                    }
                    if (!resp.ok()) {
                        msg(online, resp.error(), NamedTextColor.RED);
                        return;
                    }
                    if (resp.items().isEmpty()) {
                        msg(online, "該当する曲が見つかりませんでした: " + resp.query(), NamedTextColor.GRAY);
                        return;
                    }
                    msg(online, resp.source().displayName() + " 検索結果 (" + resp.items().size() + "件・クリックで追加):", NamedTextColor.GOLD);
                    for (int i = 0; i < resp.items().size(); i++) {
                        CatalogSearchModels.CatalogSearchItem item = resp.items().get(i);
                        String label = (i + 1) + ". " + item.title() + (item.artist().isBlank() ? "" : (" - " + item.artist()));
                        Component line = Component.text("  " + label, NamedTextColor.AQUA);
                        if (!item.url().isBlank()) {
                            line = line.append(Component.text(" [追加]", NamedTextColor.GREEN)
                                    .clickEvent(ClickEvent.suggestCommand("/jb add " + item.url()))
                                    .hoverEvent(HoverEvent.showText(Component.text("クリックして /jb add を入力"))));
                        }
                        online.sendMessage(line);
                    }
                });
            } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
            }
        });
        return true;
    }

    public static String normalizeUiTab(String raw) {
        if (raw == null) {
            return "library";
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "library", "lib", "0" -> "library";
            case "album", "1" -> "album";
            case "eq", "equalizer", "2" -> "eq";
            case "sync", "settings", "3" -> "sync";
            case "discover", "search", "sub", "subs", "subscriptions", "4" -> "discover";
            default -> "library";
        };
    }

    private boolean handleUi(Player player, String[] args) {
        String tab = args.length >= 2 ? normalizeUiTab(args[1]) : "library";
        plugin.openUiForPlayer(player, tab);
        return true;
    }

    private boolean handleFallback(Player player) {
        Optional<JukeboxRegistry.JukeboxInstance> carried = plugin.registry().findCarriedByOwner(player.getUniqueId());
        UUID instId = carried.map(JukeboxRegistry.JukeboxInstance::instanceId).orElse(null);
        plugin.fallbackGui().openMain(player, instId);
        return true;
    }

    private boolean handleStatus(CommandSender sender) {
        PlaybackManager pm = plugin.playbackManager();
        msg(sender, String.format(
                "FuguJukebox 稼働中 | mode=%s | activeSessions=%d | ingestJobs=%d | diskUsed=%.1fMB",
                plugin.jukeboxConfig().mediaMode(),
                pm.activeSessions().size(),
                plugin.ingestService().activeJobCount(),
                plugin.quotaManager().totalUsedBytes() / (1024.0 * 1024.0)
        ), NamedTextColor.AQUA);
        for (PlaybackSession s : pm.activeSessions()) {
            msg(sender, "  - " + s.ownerName() + " [" + s.mode() + "] " + s.displayTitle(), NamedTextColor.GRAY);
        }
        return true;
    }

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugujukebox.admin")) {
            msg(sender, "管理者権限が必要です", NamedTextColor.RED);
            return true;
        }
        if (args.length < 2) {
            msg(sender, "使い方: /jb admin <cancel <jobId>|cleanup|recover <player>>", NamedTextColor.GOLD);
            return true;
        }
        String op = args[1].toLowerCase(Locale.ROOT);
        switch (op) {
            case "cancel" -> {
                if (args.length < 3) {
                    msg(sender, "実行中ジョブ: " + String.join(", ", plugin.ingestService().activeJobIds()), NamedTextColor.AQUA);
                    return true;
                }
                boolean ok = plugin.ingestService().cancelJob(args[2]);
                msg(sender, ok ? "ジョブをキャンセルしました: " + args[2] : "ジョブが見つかりません", ok ? NamedTextColor.GREEN : NamedTextColor.RED);
            }
            case "cleanup" -> {
                int removed = plugin.hologramService().forceCleanupAllTaggedDisplays();
                plugin.backpackService().despawnAllBackDisplays();
                msg(sender, "孤児ディスプレイを回収しました: " + removed + "件", NamedTextColor.GREEN);
            }
            case "recover" -> {
                if (args.length < 3) {
                    msg(sender, "使い方: /jb admin recover <player>", NamedTextColor.GOLD);
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    msg(sender, "オンラインプレイヤーが見つかりません: " + args[2], NamedTextColor.RED);
                    return true;
                }
                int count = plugin.backpackService().recoverAllPendingForPlayer(target, true);
                msg(sender, target.getName() + " の回収ボックスから " + count + " 件復元しました", NamedTextColor.GREEN);
            }
            default -> msg(sender, "不明なadminコマンド: " + op, NamedTextColor.RED);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        boolean admin = isAdmin(sender);
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(PLAYER_SUBS);
            if (admin) {
                subs.addAll(ADMIN_SUBS);
            }
            return filterPrefix(subs, args[0]);
        }
        String sub = args[0] == null ? "" : args[0].toLowerCase(Locale.ROOT);
        if ("admin".equals(sub) && !admin) {
            return List.of();
        }
        if (args.length == 2) {
            return switch (sub) {
                case "album" -> filterPrefix(List.of("create", "rename", "delete", "add", "remove", "reorder", "play", "list"), args[1]);
                case "eq" -> filterPrefix(List.of("list", "select", "set", "reset", "others", "bypass"), args[1]);
                case "volume", "vol" -> filterPrefix(List.of("own", "others"), args[1]);
                case "headbang", "hb" -> filterPrefix(List.of("on", "off", "status"), args[1]);
                case "cover" -> filterPrefix(List.of("refetch"), args[1]);
                case "admin" -> filterPrefix(List.of("cancel", "cleanup", "recover"), args[1]);
                case "grab", "listen" -> filterPrefix(onlinePlayerNamesSupplier.get(), args[1]);
                case "sync" -> {
                    List<String> cands = new ArrayList<>(List.of("off", "allow", "deny", "status"));
                    cands.addAll(onlinePlayerNamesSupplier.get());
                    yield filterPrefix(cands, args[1]);
                }
                case "ui" -> filterPrefix(List.of("library", "album", "eq", "sync", "discover"), args[1]);
                case "search" -> filterPrefix(List.of("apple", "yt"), args[1]);
                case "play" -> sender instanceof Player p && plugin != null
                        ? filterPrefix(plugin.libraryStore().listTracks(p.getUniqueId()).stream().map(TrackMeta::trackId).toList(), args[1])
                        : List.of();
                default -> List.of();
            };
        }
        if (args.length == 3) {
            if ("add".equals(sub)) return filterPrefix(List.of("playlist"), args[2]);
            if ("eq".equals(sub) && ("select".equalsIgnoreCase(args[1]) || "others".equalsIgnoreCase(args[1]))) {
                List<String> ids = new ArrayList<>();
                DefaultEqProfiles.ALL.forEach(p -> ids.add(p.id()));
                if ("others".equalsIgnoreCase(args[1])) ids.add("reset");
                return filterPrefix(ids, args[2]);
            }
            if ("admin".equals(sub) && "cancel".equalsIgnoreCase(args[1])) {
                return filterPrefix(activeJobIdsSupplier.get(), args[2]);
            }
            if ("admin".equals(sub) && "recover".equalsIgnoreCase(args[1])) {
                return filterPrefix(onlinePlayerNamesSupplier.get(), args[2]);
            }
        }
        return List.of();
    }

    private static List<String> filterPrefix(List<String> candidates, String raw) {
        String prefix = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                out.add(c);
            }
        }
        return out;
    }

    private static void sendHelp(CommandSender sender) {
        msg(sender, "/jb add <url> [playlist] (YT/Spotify/Apple) | search [yt] <曲名> | play <id|曲名>", NamedTextColor.AQUA);
        msg(sender, "/jb album <create|rename|delete|add|remove|reorder|play|list>", NamedTextColor.GRAY);
        msg(sender, "/jb eq <list|select|set|reset|others|bypass> | volume <own|others> <0..100>", NamedTextColor.GRAY);
        msg(sender, "/jb backpack | headbang [on|off|status] | cover refetch <id> [query] | grab [player] | ui [library|album|eq|sync|discover] | fallback | status", NamedTextColor.GRAY);
        msg(sender, "/jb listen <player> | /jb unlisten | /jb sync <player|off|allow|deny|status>", NamedTextColor.GRAY);
    }

    private static void msg(CommandSender sender, String text, NamedTextColor color) {
        sender.sendMessage(Component.text("[Jukebox] " + text, color));
    }
}
