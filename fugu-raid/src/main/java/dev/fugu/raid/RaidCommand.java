package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** Fugu Raid Reborn command executor & tab completer. */
public final class RaidCommand implements CommandExecutor, TabCompleter {
    private static final List<String> USER_SUBCOMMANDS =
            List.of("party", "start", "join", "leave", "status", "ui");
    private static final List<String> ADMIN_SUBCOMMANDS =
            List.of("end", "rebuild", "map", "metrics", "test", "resetcd");
    private static final List<String> PARTY_SUBCOMMANDS =
            List.of("create", "invite", "join", "leave", "ready", "kick");
    private static final List<String> UI_TABS_USER =
            List.of("sortie", "party", "stats", "codex");
    private static final List<String> UI_TABS_ADMIN =
            List.of("sortie", "party", "stats", "codex", "op");

    private final RaidWorldService world;
    private final RaidRunService runService;
    private final RaidMobService mobService;
    private final RaidLobbyService lobbyService;
    private final RaidLobbyGui lobbyGui;
    private volatile RaidStatsStore statsStore;
    private volatile RaidEncounterService encounterService;
    private volatile RaidCompanionBridge companionBridge;

    public RaidCommand(RaidWorldService world) {
        this(world, null, null, null, null);
    }

    public RaidCommand(RaidWorldService world, RaidRunService runService) {
        this(world, runService, null, null, null);
    }

    public RaidCommand(
            RaidWorldService world, RaidRunService runService, RaidMobService mobService) {
        this(world, runService, mobService, null, null);
    }

    public RaidCommand(
            RaidWorldService world,
            RaidRunService runService,
            RaidMobService mobService,
            RaidLobbyService lobbyService,
            RaidLobbyGui lobbyGui) {
        this.world = world;
        this.runService = runService;
        this.mobService = mobService;
        this.lobbyService = lobbyService;
        this.lobbyGui = lobbyGui;
    }

    public void bindStatsStore(RaidStatsStore statsStore) {
        this.statsStore = statsStore;
    }

    public void bindEncounterService(RaidEncounterService encounterService) {
        this.encounterService = encounterService;
    }

    public void bindCompanionBridge(RaidCompanionBridge companionBridge) {
        this.companionBridge = companionBridge;
    }

    static boolean hasTestSeedPermission(boolean hasSeed, boolean isAdmin) {
        return !hasSeed || isAdmin;
    }

    static boolean canUseTestSubcommand(String[] args, boolean isAdmin) {
        if (!isAdmin) {
            return false;
        }
        boolean hasSeed = args != null && args.length >= 2;
        return hasTestSeedPermission(hasSeed, true);
    }

    static List<String> tabOptions(boolean isAdmin) {
        if (!isAdmin) {
            return USER_SUBCOMMANDS;
        }
        List<String> all = new ArrayList<>(USER_SUBCOMMANDS.size() + ADMIN_SUBCOMMANDS.size());
        all.addAll(USER_SUBCOMMANDS);
        all.addAll(ADMIN_SUBCOMMANDS);
        return List.copyOf(all);
    }

    static String formatP5StatusSuffix(int uniqueTemplates, int aliveMobs, int plannedMobs) {
        return "templates="
                + Math.max(0, uniqueTemplates)
                + "/"
                + RaidRoomCatalog.CATALOG_SIZE
                + " mobs="
                + Math.max(0, aliveMobs)
                + "/"
                + Math.max(0, plannedMobs);
    }

    static String formatCellLine(
            RaidCell cell, RaidModuleType type, RaidRoomSize roomSize, String links) {
        StringBuilder sb = new StringBuilder();
        sb.append("floor=")
                .append(cell.floor())
                .append(" cell=")
                .append(cell.x())
                .append(',')
                .append(cell.z())
                .append(" type=")
                .append(type.name())
                .append(" size=")
                .append(roomSize.width())
                .append('x')
                .append(roomSize.depth())
                .append(" links=")
                .append(links);
        if (cell.theme() != null) {
            sb.append(" theme=").append(cell.theme().name());
        }
        if (cell.templateId() != null && !cell.templateId().isBlank()) {
            sb.append(" template=").append(cell.templateId());
        }
        return sb.toString();
    }

    static String formatChestLine(RaidChestSpec chest) {
        StringBuilder sb = new StringBuilder();
        sb.append("chest=")
                .append(chest.x())
                .append(',')
                .append(chest.y())
                .append(',')
                .append(chest.z())
                .append(" floor=")
                .append(chest.cell().floor());
        if (chest.lootTier() != null && chest.lootTier() != RaidLootTier.NONE) {
            sb.append(" tier=").append(chest.lootTier().name());
        }
        return sb.toString();
    }

    static String formatMobLine(RaidMobSpec mob) {
        return "mob="
                + mob.x()
                + ","
                + mob.y()
                + ","
                + mob.z()
                + " floor="
                + mob.floor()
                + " archetype="
                + mob.archetype().id();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sendStatus(sender);
                return true;
            }
            if (!player.hasPermission("fugu.raid.use")) {
                player.sendMessage("§cpermission denied");
                return true;
            }
            boolean inRaid =
                    world.isInRaid(player)
                            || (runService != null
                                    && runService.isActiveParticipant(player.getUniqueId()));
            if (inRaid || lobbyGui == null) {
                sendStatus(player);
            } else {
                lobbyGui.open(player);
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("end".equals(sub)) {
            if (!sender.hasPermission("fugu.raid.admin")) {
                sender.sendMessage("§cOPのみ");
                return true;
            }
            if (runService == null) {
                sender.sendMessage("§cレイドラン機能が有効ではありません。");
                return true;
            }
            runService.endRunByAdmin(sender);
            return true;
        }
        if ("resetcd".equals(sub)) {
            if (!sender.hasPermission("fugu.raid.admin")) {
                sender.sendMessage("§cOPのみ");
                return true;
            }
            handleResetCooldown(sender, args);
            return true;
        }
        if ("status".equals(sub)) {
            if (!sender.hasPermission("fugu.raid.use")) {
                sender.sendMessage("§cpermission denied");
                return true;
            }
            sendStatus(sender);
            return true;
        }
        if ("metrics".equals(sub)) {
            if (!sender.hasPermission("fugu.raid.admin")) {
                sender.sendMessage("§cOPのみ");
                return true;
            }
            sender.sendMessage("§e" + world.metricsLine());
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        if (!player.hasPermission("fugu.raid.use")) {
            player.sendMessage("§cpermission denied");
            return true;
        }
        switch (sub) {
            case "ui" -> handleUiCommand(player, args);
            case "party" -> handlePartyCommand(player, args);
            case "start" -> handleStartCommand(player, args);
            case "join" -> {
                if (runService == null) {
                    player.sendMessage("§cレイドラン機能が有効ではありません。");
                    return true;
                }
                runService.joinRun(player);
            }
            case "test" -> {
                if (!player.hasPermission("fugu.raid.admin")) {
                    player.sendMessage("§cOPのみ");
                    return true;
                }
                if (args.length >= 2 && "items".equalsIgnoreCase(args[1])) {
                    if (args.length >= 3 && "give".equalsIgnoreCase(args[2])) {
                        int count = RaidItemShowcaseGui.giveShowcaseSamples(player);
                        player.sendMessage("§a[Raid Showcase] 確認用アイテム " + count + " 種を付与しました（換金不可タグ付き）");
                    } else {
                        RaidItemShowcaseGui.open(player);
                    }
                    return true;
                }
                switch (parseSeed(args)) {
                    case SeedParseResult.Absent() -> world.join(player, null);
                    case SeedParseResult.Valid(long seed) -> world.join(player, seed);
                    case SeedParseResult.Invalid() -> player.sendMessage("§eseedは数字で指定");
                }
            }
            case "leave" -> {
                if (runService != null && runService.handleLeave(player)) {
                    return true;
                }
                world.leave(player);
            }
            case "map" -> {
                if (!player.hasPermission("fugu.raid.admin")) {
                    player.sendMessage("§cOPのみ");
                    return true;
                }
                int floors = world.floorCount();
                switch (parseFloorFilter(args, floors)) {
                    case FloorFilterResult.All() -> {
                        for (String line : world.mapLines(null)) {
                            player.sendMessage("§7" + line);
                        }
                        sendEncounterMapLines(player, null);
                    }
                    case FloorFilterResult.Selected(int floorIndex) -> {
                        for (String line : world.mapLines(floorIndex)) {
                            player.sendMessage("§7" + line);
                        }
                        sendEncounterMapLines(player, floorIndex);
                    }
                    case FloorFilterResult.Invalid() ->
                            player.sendMessage("§e階層は 1〜" + floors + " の数字で指定");
                }
            }
            case "rebuild" -> {
                if (!player.hasPermission("fugu.raid.admin")) {
                    player.sendMessage("§cOPのみ");
                    return true;
                }
                if (runService != null && runService.isRunActiveOrStarting()) {
                    player.sendMessage("§cレイドラン進行中は再生成できません。先に /raid end を実行してください。");
                    return true;
                }
                switch (parseSeed(args)) {
                    case SeedParseResult.Absent() -> {
                        long seed = world.rebuildAsync(null, player.getUniqueId());
                        player.sendMessage("§eレイド再生成を開始しました。seed=" + seed);
                    }
                    case SeedParseResult.Valid(long requested) -> {
                        long seed = world.rebuildAsync(requested, player.getUniqueId());
                        player.sendMessage("§eレイド再生成を開始しました。seed=" + seed);
                    }
                    case SeedParseResult.Invalid() -> player.sendMessage("§eseedは数字で指定");
                }
            }
            default -> sendUsage(player);
        }
        return true;
    }

    private void handleUiCommand(Player player, String[] args) {
        if (isInRaidOrActive(player)) {
            player.sendMessage("§cレイド内では専用UIを開けません（脱出後にロビーからご利用ください）。");
            return;
        }
        RaidCompanionBridge bridge = this.companionBridge;
        if (bridge == null) {
            player.sendMessage("§c専用レイドUI機能が有効ではありません。");
            return;
        }
        int tab = 0;
        if (args.length >= 2 && args[1] != null && !args[1].isBlank()) {
            String rawTab = args[1].trim().toLowerCase(Locale.ROOT);
            switch (rawTab) {
                case "sortie", "0" -> tab = 0;
                case "party", "1" -> tab = 1;
                case "stats", "2" -> tab = 2;
                case "codex", "3" -> tab = 3;
                case "op", "4" -> {
                    if (!player.hasPermission("fugu.raid.admin")) {
                        player.sendMessage("§cOPのみ");
                        return;
                    }
                    tab = 4;
                }
                default -> {
                    player.sendMessage(
                            "§e使い方: /raid ui [sortie|party|stats|codex"
                                    + (player.hasPermission("fugu.raid.admin") ? "|op" : "")
                                    + "]");
                    return;
                }
            }
        }
        bridge.open(player, tab);
    }

    private void handleStartCommand(Player player, String[] args) {
        if (runService == null) {
            player.sendMessage("§cレイドラン機能が有効ではありません。");
            return;
        }
        StartParseResult parsed = parseStartArgs(args);
        if (!parsed.valid()) {
            player.sendMessage("§e使い方: /raid start [tier1|tier2|tier3|tier4] [seed]");
            return;
        }
        if (parsed.seed() != null && !player.hasPermission("fugu.raid.admin")) {
            player.sendMessage("§cseed指定はOPのみ使用できます。");
            return;
        }
        UUID uuid = player.getUniqueId();
        RaidParty party = lobbyService != null ? lobbyService.partyOf(uuid) : null;
        if (party != null) {
            if (!party.isLeader(uuid)) {
                player.sendMessage("§cパーティリーダーのみレイドを開始できます。");
                return;
            }
            if (!party.isAllReady()) {
                player.sendMessage("§c全員が準備完了（Ready）になるまで開始できません。");
                return;
            }
            RaidTier tier = parsed.tier() != null ? parsed.tier() : party.selectedTier();
            runService.startPartyRun(party, tier, parsed.seed());
            return;
        }
        RaidTier tier =
                parsed.tier() != null
                        ? parsed.tier()
                        : (lobbyService != null
                                ? lobbyService.preferredTier(uuid)
                                : RaidTier.TIER_1);
        runService.startRun(player, parsed.seed(), tier);
    }

    private void handlePartyCommand(Player player, String[] args) {
        if (lobbyService == null) {
            player.sendMessage("§cパーティ機能が有効ではありません。");
            return;
        }
        if (args.length < 2) {
            player.sendMessage("§e/raid party <create|invite <player>|join <leader>|leave|ready|kick <player>>");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        UUID uuid = player.getUniqueId();
        switch (action) {
            case "create" -> {
                if (isInRaidOrActive(player)) {
                    player.sendMessage("§cレイド内ではパーティを作成できません。");
                    return;
                }
                RaidLobbyService.ActionOutcome outcome = lobbyService.createParty(uuid);
                if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                    player.sendMessage("§aレイドパーティを作成しました！(/raid party invite <名前>)");
                } else {
                    player.sendMessage("§e既にパーティに参加しています。");
                }
            }
            case "invite" -> {
                if (isInRaidOrActive(player)) {
                    player.sendMessage("§cレイド内ではパーティ招待を送信できません。");
                    return;
                }
                if (args.length < 3) {
                    player.sendMessage("§e/raid party invite <プレイヤー名>");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    target = Bukkit.getPlayer(args[2]);
                }
                if (target == null || !target.isOnline()) {
                    player.sendMessage("§cプレイヤーが見つかりません: " + args[2]);
                    return;
                }
                if (isInRaidOrActive(target)) {
                    player.sendMessage("§c相手は現在レイド内のため招待できません: " + target.getName());
                    return;
                }
                RaidLobbyService.ActionOutcome outcome =
                        lobbyService.invitePlayer(uuid, target.getUniqueId());
                switch (outcome) {
                    case SUCCESS -> {
                        player.sendMessage("§a" + target.getName() + " をパーティに招待しました（60秒有効）。");
                        target.sendMessage(
                                "§e" + player.getName() + " からレイドパーティに招待されました！ /raid party join "
                                        + player.getName()
                                        + " で参加できます。");
                    }
                    case NOT_IN_PARTY -> player.sendMessage("§c先に /raid party create でパーティを作成してください。");
                    case NOT_LEADER -> player.sendMessage("§cパーティリーダーのみ招待できます。");
                    case CANNOT_TARGET_SELF -> player.sendMessage("§c自分自身は招待できません。");
                    case TARGET_ALREADY_IN_PARTY -> player.sendMessage("§e相手は既に別パーティに参加しています。");
                    case PARTY_FULL -> player.sendMessage("§cパーティは最大4人までです。");
                    default -> player.sendMessage("§c招待に失敗しました。");
                }
            }
            case "join" -> {
                if (isInRaidOrActive(player)) {
                    player.sendMessage("§cレイド内では別のパーティに参加できません。");
                    return;
                }
                if (args.length < 3) {
                    player.sendMessage("§e/raid party join <リーダー名>");
                    return;
                }
                Player leader = Bukkit.getPlayerExact(args[2]);
                if (leader == null) {
                    leader = Bukkit.getPlayer(args[2]);
                }
                if (leader == null || !leader.isOnline()) {
                    player.sendMessage("§cリーダーが見つかりません: " + args[2]);
                    return;
                }
                if (isInRaidOrActive(leader)) {
                    player.sendMessage("§cリーダーは現在レイド中のため参加できません。");
                    return;
                }
                RaidLobbyService.ActionOutcome outcome =
                        lobbyService.joinParty(uuid, leader.getUniqueId());
                switch (outcome) {
                    case SUCCESS -> {
                        player.sendMessage("§a" + leader.getName() + " のパーティに参加しました！(/raid party ready で準備完了)");
                        leader.sendMessage("§a" + player.getName() + " がパーティに参加しました。");
                    }
                    case ALREADY_IN_PARTY -> player.sendMessage("§e既にパーティに参加しています。");
                    case INVITE_NOT_FOUND -> player.sendMessage("§c有効な招待が見つかりません。");
                    case PARTY_FULL -> player.sendMessage("§cパーティが満員です。");
                    case NOT_IN_PARTY -> player.sendMessage("§cそのプレイヤーはパーティを開いていません。");
                    default -> player.sendMessage("§cパーティ参加に失敗しました。");
                }
            }
            case "leave" -> {
                RaidLobbyService.ActionOutcome outcome = lobbyService.leaveParty(uuid);
                if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                    player.sendMessage("§eパーティから離脱しました。");
                } else {
                    player.sendMessage("§eパーティに参加していません。");
                }
            }
            case "ready" -> {
                RaidLobbyService.ActionOutcome outcome = lobbyService.toggleReady(uuid);
                if (outcome == RaidLobbyService.ActionOutcome.NOT_IN_PARTY) {
                    player.sendMessage("§eパーティに参加していません。");
                } else {
                    RaidParty party = lobbyService.partyOf(uuid);
                    boolean ready = party != null && party.isReady(uuid);
                    player.sendMessage(ready ? "§a準備完了（Ready）にしました。" : "§e準備完了を解除しました。");
                }
            }
            case "kick" -> {
                if (args.length < 3) {
                    player.sendMessage("§e/raid party kick <プレイヤー名>");
                    return;
                }
                RaidParty party = lobbyService.partyOf(uuid);
                if (party == null) {
                    player.sendMessage("§cパーティに参加していません。");
                    return;
                }
                UUID targetId = findMemberByName(party, args[2]);
                if (targetId == null) {
                    player.sendMessage("§cそのプレイヤーはパーティにいません: " + args[2]);
                    return;
                }
                RaidLobbyService.ActionOutcome outcome = lobbyService.kickMember(uuid, targetId);
                switch (outcome) {
                    case SUCCESS -> {
                        player.sendMessage("§e" + args[2] + " をパーティからキックしました。");
                        Player kicked = Bukkit.getPlayer(targetId);
                        if (kicked != null && kicked.isOnline()) {
                            kicked.sendMessage("§cパーティからキックされました。");
                        }
                    }
                    case NOT_LEADER -> player.sendMessage("§cパーティリーダーのみキックできます。");
                    case CANNOT_TARGET_SELF -> player.sendMessage("§c自分自身はキックできません。");
                    default -> player.sendMessage("§cキックに失敗しました。");
                }
            }
            default ->
                    player.sendMessage("§e/raid party <create|invite <player>|join <leader>|leave|ready|kick <player>>");
        }
    }

    private boolean isInRaidOrActive(Player player) {
        return player != null
                && (world.isInRaid(player)
                        || (runService != null
                                && runService.isActiveParticipant(player.getUniqueId())));
    }

    private static UUID findMemberByName(RaidParty party, String name) {
        for (UUID memberId : party.members()) {
            String resolved = RaidLobbyService.resolvePlayerName(memberId);
            if (resolved.equalsIgnoreCase(name)) {
                return memberId;
            }
        }
        return null;
    }

    private void sendEncounterMapLines(Player player, Integer floorFilter) {
        RaidEncounterService enc = this.encounterService;
        if (enc == null || player == null) {
            return;
        }
        RaidCell pCell = enc.peddlerCell();
        org.bukkit.Location pLoc = enc.peddlerLocation();
        if (pCell != null
                && pLoc != null
                && (floorFilter == null || floorFilter == pCell.floor())) {
            player.sendMessage(
                    "§7peddler="
                            + pLoc.getBlockX()
                            + ","
                            + pLoc.getBlockY()
                            + ","
                            + pLoc.getBlockZ()
                            + " floor="
                            + pCell.floor());
        }
        for (RaidEncounterService.GoldenChestState gs : enc.goldenChests().values()) {
            if (gs == null || gs.pos() == null) {
                continue;
            }
            int gf = gs.cell() != null ? gs.cell().floor() : -1;
            if (floorFilter != null && gf != floorFilter) {
                continue;
            }
            player.sendMessage(
                    "§7golden_chest="
                            + gs.pos().x()
                            + ","
                            + gs.pos().y()
                            + ","
                            + gs.pos().z()
                            + " floor="
                            + gf
                            + " mimic="
                            + gs.isMimic()
                            + " opened="
                            + gs.isOpened());
        }
    }

    private void sendStatus(CommandSender sender) {
        String statusLine = world.status();
        if (!statusLine.contains("templates=")) {
            int aliveMobs = mobService != null ? mobService.aliveCount() : world.aliveMobCount();
            statusLine =
                    statusLine
                            + " "
                            + formatP5StatusSuffix(
                                    world.uniqueTemplateCount(),
                                    aliveMobs,
                                    world.plannedMobCount());
        }
        sender.sendMessage("§e" + statusLine);
    }

    private void handleResetCooldown(CommandSender sender, String[] args) {
        if (args.length < 2 || args[1] == null || args[1].isBlank()) {
            sender.sendMessage("§e使い方: /raid resetcd <プレイヤー名>");
            return;
        }
        if (statsStore == null) {
            sender.sendMessage("§c戦績・クールダウン機能が有効ではありません。");
            return;
        }
        // B-271 (CB210): a degraded stats ledger refuses the reset; show failure, never success.
        if (statsStore.isDegraded()) {
            sender.sendMessage("§c戦績ストアが異常なためクールダウンをリセットできません（管理者へ連絡してください）。");
            return;
        }
        String targetName = args[1].trim();
        Player online = Bukkit.getPlayerExact(targetName);
        if (online == null) {
            online = Bukkit.getPlayer(targetName);
        }
        UUID targetId = online != null ? online.getUniqueId() : statsStore.findUuidByLastName(targetName);
        String resolvedName = online != null ? online.getName() : targetName;
        if (targetId == null) {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(targetName);
            if (cached != null) {
                targetId = cached.getUniqueId();
                if (cached.getName() != null && !cached.getName().isBlank()) {
                    resolvedName = cached.getName();
                }
            }
        }
        if (targetId == null) {
            sender.sendMessage("§cプレイヤーが見つかりません: " + targetName);
            return;
        }
        boolean cleared = statsStore.clearCooldowns(targetId);
        // §8.4: the success reply below fires only when the cleared cooldowns were durably
        // saved; a failed save write-holds the store and takes the failure branch instead.
        if (!cleared && statsStore.isDegraded()) {
            sender.sendMessage("§c戦績ストアが異常なためクールダウンをリセットできません（管理者へ連絡してください）。");
            return;
        }
        if (cleared) {
            sender.sendMessage("§a" + resolvedName + " のレイド入場クールダウンをリセットしました。");
            if (online != null && online.isOnline()) {
                online.sendMessage("§a[Raid] 管理者によりレイド入場クールダウンがリセットされました。");
                if (lobbyGui != null) {
                    lobbyGui.refreshIfViewing(online.getUniqueId());
                }
                RaidCompanionBridge bridge = this.companionBridge;
                if (bridge != null) {
                    bridge.refreshIfOpen(
                            online.getUniqueId(),
                            "管理者によりクールダウンがリセットされました",
                            "info");
                }
            }
        } else {
            sender.sendMessage("§e" + resolvedName + " にリセット対象のクールダウン記録はありません。");
        }
    }

    private static void sendUsage(Player player) {
        if (player.hasPermission("fugu.raid.admin")) {
            player.sendMessage(
                    "§e/raid <party|start|join|leave|status|ui|end|rebuild|map|metrics|test|resetcd>");
        } else {
            player.sendMessage("§e/raid <party|start|join|leave|status|ui>");
        }
    }

    public record StartParseResult(boolean valid, RaidTier tier, Long seed) {}

    public static StartParseResult parseStartArgs(String[] args) {
        if (args == null || args.length <= 1) {
            return new StartParseResult(true, null, null);
        }
        if (args.length == 2) {
            RaidTier tier = RaidTier.fromArg(args[1]);
            if (tier != null) {
                return new StartParseResult(true, tier, null);
            }
            try {
                return new StartParseResult(true, null, Long.parseLong(args[1]));
            } catch (NumberFormatException ex) {
                return new StartParseResult(false, null, null);
            }
        }
        RaidTier tier = RaidTier.fromArg(args[1]);
        if (tier == null) {
            return new StartParseResult(false, null, null);
        }
        try {
            return new StartParseResult(true, tier, Long.parseLong(args[2]));
        } catch (NumberFormatException ex) {
            return new StartParseResult(false, null, null);
        }
    }

    public static SeedParseResult parseSeed(String[] args) {
        if (args == null || args.length < 2) {
            return new SeedParseResult.Absent();
        }
        String raw = args[1];
        if (raw == null || raw.isBlank()) {
            return new SeedParseResult.Invalid();
        }
        try {
            return new SeedParseResult.Valid(Long.parseLong(raw));
        } catch (NumberFormatException ex) {
            return new SeedParseResult.Invalid();
        }
    }

    public static FloorFilterResult parseFloorFilter(String[] args, int floorCount) {
        if (args == null || args.length < 2) {
            return new FloorFilterResult.All();
        }
        if (floorCount < 1) {
            return new FloorFilterResult.Invalid();
        }
        String raw = args[1];
        if (raw == null || raw.isBlank()) {
            return new FloorFilterResult.Invalid();
        }
        try {
            int oneBased = Integer.parseInt(raw);
            if (oneBased < 1 || oneBased > floorCount) {
                return new FloorFilterResult.Invalid();
            }
            return new FloorFilterResult.Selected(oneBased - 1);
        } catch (NumberFormatException ex) {
            return new FloorFilterResult.Invalid();
        }
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        boolean isAdmin = sender.hasPermission("fugu.raid.admin");
        if (args.length == 1) {
            String prefix = args[0] == null ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String option : tabOptions(isAdmin)) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
            return out;
        }
        if (args.length == 2 && "ui".equalsIgnoreCase(args[0])) {
            String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            List<String> source = isAdmin ? UI_TABS_ADMIN : UI_TABS_USER;
            List<String> out = new ArrayList<>();
            for (String option : source) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
            return out;
        }
        if (args.length == 2 && "party".equalsIgnoreCase(args[0])) {
            String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String option : PARTY_SUBCOMMANDS) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
            return out;
        }
        if (args.length == 2 && "start".equalsIgnoreCase(args[0])) {
            String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String option : List.of("tier1", "tier2", "tier3", "tier4")) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
            return out;
        }
        if (args.length == 2 && "map".equalsIgnoreCase(args[0]) && isAdmin) {
            String prefix = args[1] == null ? "" : args[1];
            int floors = world.floorCount();
            List<String> out = new ArrayList<>(floors);
            for (int f = 1; f <= floors; f++) {
                String label = Integer.toString(f);
                if (label.startsWith(prefix)) {
                    out.add(label);
                }
            }
            return out;
        }
        if (args.length == 2 && "resetcd".equalsIgnoreCase(args[0]) && isAdmin) {
            String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
                String name = online.getName();
                if (name != null && name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(name);
                }
            }
            return out;
        }
        return List.of();
    }

    public sealed interface SeedParseResult
            permits SeedParseResult.Absent, SeedParseResult.Valid, SeedParseResult.Invalid {
        enum Status {
            ABSENT,
            VALID,
            INVALID
        }

        Status status();

        record Absent() implements SeedParseResult {
            @Override
            public Status status() {
                return Status.ABSENT;
            }
        }

        record Valid(long seed) implements SeedParseResult {
            @Override
            public Status status() {
                return Status.VALID;
            }
        }

        record Invalid() implements SeedParseResult {
            @Override
            public Status status() {
                return Status.INVALID;
            }
        }
    }

    public sealed interface FloorFilterResult
            permits FloorFilterResult.All, FloorFilterResult.Selected, FloorFilterResult.Invalid {
        enum Status {
            ALL,
            SELECTED,
            INVALID
        }

        Status status();

        record All() implements FloorFilterResult {
            @Override
            public Status status() {
                return Status.ALL;
            }
        }

        record Selected(int floorIndex) implements FloorFilterResult {
            @Override
            public Status status() {
                return Status.SELECTED;
            }
        }

        record Invalid() implements FloorFilterResult {
            @Override
            public Status status() {
                return Status.INVALID;
            }
        }
    }
}
