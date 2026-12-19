package dev.fugu.fishing;

import dev.fugu.fishing.FishingWireCodec.FishingSnapshot;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * Command handler and tab completer for {@code /fish} (aliases {@code fishing}, {@code tsuri}, {@code zukan}).
 */
public final class FishCommand implements CommandExecutor, TabCompleter {
    private static final List<String> ROOT_SUBS =
            List.of("dex", "sell", "shop", "rank", "tourney", "display", "tanks", "classic", "toggle", "help", "admin");
    private static final List<String> ADMIN_SUBS =
            List.of("status", "give", "catch", "starttourney", "endtourney", "spawnnabura", "placedisplay", "resetdaily");

    private final FishingConfig config;
    private final FishingDatabase database;
    private final FishingGameplayService gameplayService;
    private final FishingTournamentService tourneyService;
    private final FishDisplayManager displayManager;
    private final NaburaService naburaService;
    private final FishingCompanionBridge companionBridge;
    private final FishingChestGui chestGui;

    public FishCommand(
            FishingConfig config,
            FishingDatabase database,
            FishingGameplayService gameplayService,
            FishingTournamentService tourneyService,
            FishDisplayManager displayManager,
            NaburaService naburaService,
            FishingCompanionBridge companionBridge,
            FishingChestGui chestGui) {
        this.config = Objects.requireNonNull(config, "config");
        this.database = Objects.requireNonNull(database, "database");
        this.gameplayService = Objects.requireNonNull(gameplayService, "gameplayService");
        this.tourneyService = Objects.requireNonNull(tourneyService, "tourneyService");
        this.displayManager = Objects.requireNonNull(displayManager, "displayManager");
        this.naburaService = Objects.requireNonNull(naburaService, "naburaService");
        this.companionBridge = Objects.requireNonNull(companionBridge, "companionBridge");
        this.chestGui = Objects.requireNonNull(chestGui, "chestGui");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("fugu.fishing.use")) {
            sender.sendMessage(Component.text("§c権限がありません"));
            return true;
        }
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sendHelp(sender);
                return true;
            }
            if (denyIfBoundary(sender, player)) {
                return true;
            }
            companionBridge.openUi(player, FishingSnapshot.TAB_DEX);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("admin".equals(sub)) {
            return handleAdmin(sender, args);
        }
        if ("help".equals(sub)) {
            sendHelp(sender);
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("§cプレイヤーのみ実行できます（管理用は /fish admin ...）"));
            return true;
        }
        switch (sub) {
            case "dex" -> {
                if (denyIfBoundary(player, player)) {
                    return true;
                }
                companionBridge.openUi(player, FishingSnapshot.TAB_DEX);
            }
            case "sell" -> {
                if (denyIfBoundary(player, player)) {
                    return true;
                }
                if (args.length >= 2 && "all".equalsIgnoreCase(args[1])) {
                    var res = gameplayService.sellAll(player);
                    player.sendMessage(Component.text((res.ok() ? "§a" : "§e") + res.message()));
                } else {
                    companionBridge.openUi(player, FishingSnapshot.TAB_MARKET);
                }
            }
            case "shop" -> {
                if (denyIfBoundary(player, player)) {
                    return true;
                }
                companionBridge.openUi(player, FishingSnapshot.TAB_SHOP);
            }
            case "rank" -> {
                if (denyIfBoundary(player, player)) {
                    return true;
                }
                printWorldRecords(player);
                companionBridge.openUi(player, FishingSnapshot.TAB_RECORDS);
            }
            case "tourney" -> handleTourney(player, args);
            case "display", "tanks" -> handleDisplay(player, args);
            case "classic" -> {
                if (denyIfBoundary(player, player)) {
                    return true;
                }
                chestGui.open(player, FishingSnapshot.TAB_DEX);
            }
            case "toggle" -> {
                if (args.length >= 2 && "minigame".equalsIgnoreCase(args[1])) {
                    if (denyIfBoundary(player, player)) {
                        return true;
                    }
                    boolean next = gameplayService.toggleMinigame(player.getUniqueId(), null);
                    player.sendMessage(Component.text("§b引き上げミニゲームを §f" + (next ? "ON" : "OFF") + " §bにしました"));
                } else {
                    player.sendMessage(Component.text("§7使い方: /fish toggle minigame"));
                }
            }
            default -> sendHelp(player);
        }
        return true;
    }

    /**
     * B-257: sends the Japanese boundary message to {@code recipient} and returns true when
     * {@code subject}'s current world is forbidden or unresolvable (fail-closed).
     */
    private boolean denyIfBoundary(CommandSender recipient, Player subject) {
        FishingBoundaryGuard.Verdict verdict = FishingBoundaryGuard.evaluate(subject);
        if (FishingBoundaryGuard.isAllowed(verdict)) {
            return false;
        }
        recipient.sendMessage(Component.text("§c" + FishingBoundaryGuard.messageFor(verdict)));
        return true;
    }

    private void handleTourney(Player player, String[] args) {
        if (args.length >= 2) {
            String op = args[1].toLowerCase(Locale.ROOT);
            if ("vote".equals(op)) {
                if (denyIfBoundary(player, player)) {
                    return;
                }
                var res = tourneyService.voteToStart(player);
                player.sendMessage(Component.text((res.accepted() ? "§a" : "§e") + res.message()));
                return;
            }
            if ("status".equals(op)) {
                var st = tourneyService.statusFor(player.getUniqueId());
                if (st.active()) {
                    player.sendMessage(Component.text(
                            "§b[釣り大会 開催中] §f" + st.modeLabel()
                                    + (st.targetFishName().isEmpty() ? "" : " (対象:" + st.targetFishName() + ")")
                                    + " §7残り " + FishingTournamentService.formatMmSs(st.remainingSec())));
                } else {
                    player.sendMessage(Component.text(
                            "§7[釣り大会 待機中] 投票: " + st.voteCount() + "/" + st.voteNeeded()
                                    + " | 次の定時: " + FishingTournamentService.formatMmSs(st.nextAutoSec())));
                }
                return;
            }
        }
        if (denyIfBoundary(player, player)) {
            return;
        }
        companionBridge.openUi(player, FishingSnapshot.TAB_TOURNEY);
    }

    private void handleDisplay(Player player, String[] args) {
        if (args.length >= 2) {
            String op = args[1].toLowerCase(Locale.ROOT);
            if ("list".equals(op)) {
                List<FishingDatabase.DisplayRecord> list = displayManager.displaysOf(player.getUniqueId());
                player.sendMessage(Component.text("§b[拠点水槽・魚拓] §f" + list.size() + " / " + config.maxDisplaysPerPlayer() + " 台"));
                for (FishingDatabase.DisplayRecord rec : list) {
                    player.sendMessage(Component.text(
                            "§7- ID:" + rec.id() + " " + rec.kind().jaName()
                                    + " @ " + rec.world() + " (" + rec.x() + "," + rec.y() + "," + rec.z()
                                    + ") 魚:" + rec.fishList().size() + "匹"));
                }
                return;
            }
            if ("remove".equals(op) && args.length >= 3) {
                if (denyIfBoundary(player, player)) {
                    return;
                }
                var res = displayManager.removeDisplay(args[2], player, player.hasPermission("fugu.fishing.admin"));
                player.sendMessage(Component.text((res.success() ? "§a" : "§c") + res.message()));
                return;
            }
        }
        if (denyIfBoundary(player, player)) {
            return;
        }
        companionBridge.openUi(player, FishingSnapshot.TAB_TANKS);
    }

    private void printWorldRecords(Player player) {
        try {
            Map<String, FishingDatabase.WorldRecord> map = database.getAllWorldRecords();
            player.sendMessage(Component.text("§6[釣り世界記録] §7記録登録済み: " + map.size() + " / " + FishCatalog.TOTAL_SPECIES + " 種"));
            int shown = 0;
            for (FishingDatabase.WorldRecord wr : map.values()) {
                if (shown++ >= 5) {
                    break;
                }
                String name = FishCatalog.find(wr.fishId()).map(FishSpecies::jaName).orElse(wr.fishId());
                player.sendMessage(Component.text(
                        String.format(Locale.US, "§7- §f%s: §b%.1f cm §7(%s)", name, wr.sizeCm(), wr.holderName())));
            }
        } catch (IOException ignored) {
        }
    }

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.fishing.admin")) {
            sender.sendMessage(Component.text("§c管理者権限がありません"));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(Component.text("§e使い方: /fish admin <status|give|catch|starttourney|endtourney|spawnnabura|placedisplay|resetdaily>"));
            return true;
        }
        String op = args[1].toLowerCase(Locale.ROOT);
        switch (op) {
            case "status" -> {
                boolean dbOk = database.integrityCheck();
                var st = tourneyService.statusFor(null);
                sender.sendMessage(Component.text(
                        "FuguFishing status: species=" + FishCatalog.TOTAL_SPECIES
                                + ", displays=" + displayManager.activeRecordCount()
                                + ", displayEntities=" + displayManager.activeEntityCount()
                                + ", nabura=" + naburaService.activeCount()
                                + ", tourney=" + (st.active() ? st.modeId() : "IDLE")
                                + ", db=" + (dbOk ? "ok" : "error")));
            }
            case "give" -> handleAdminGive(sender, args);
            case "catch" -> handleAdminCatch(sender, args);
            case "starttourney" -> {
                if (sender instanceof Player sp && denyIfBoundary(sender, sp)) {
                    return true;
                }
                FishingTournamentService.Mode mode =
                        args.length >= 3 ? FishingTournamentService.Mode.parse(args[2]).orElse(null) : null;
                Integer sec = args.length >= 4 ? parseIntOrNull(args[3]) : null;
                tourneyService.startTournament(mode, sec, "管理者による開催");
                sender.sendMessage(Component.text("§a釣り大会を開始しました"));
            }
            case "endtourney" -> {
                if (sender instanceof Player sp && denyIfBoundary(sender, sp)) {
                    return true;
                }
                tourneyService.endTournament(false);
                sender.sendMessage(Component.text("§a釣り大会を終了・精算しました"));
            }
            case "spawnnabura" -> {
                Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2]) : (sender instanceof Player p ? p : null);
                if (target == null || !target.isOnline()) {
                    sender.sendMessage(Component.text("§c対象プレイヤーが見つかりません"));
                    return true;
                }
                if (denyIfBoundary(sender, target)) {
                    return true;
                }
                var spot = naburaService.spawnNear(target.getLocation());
                sender.sendMessage(Component.text(
                        String.format(Locale.US, "§bナブラを生成しました @ %s (%.1f, %.1f, %.1f)",
                                spot.worldName(), spot.x(), spot.y(), spot.z())));
            }
            case "placedisplay" -> handleAdminPlaceDisplay(sender, args);
            case "resetdaily" -> {
                if (sender instanceof Player sp && denyIfBoundary(sender, sp)) {
                    return true;
                }
                if (args.length < 3) {
                    sender.sendMessage(Component.text("§c使い方: /fish admin resetdaily <player>"));
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sender.sendMessage(Component.text("§c対象プレイヤーがオンラインではありません"));
                    return true;
                }
                try {
                    database.resetDailySell(target.getUniqueId(), FishingDatabase.dayKey(Instant.now()));
                    sender.sendMessage(Component.text("§a" + target.getName() + " の本日売却枠をリセットしました"));
                } catch (IOException ex) {
                    sender.sendMessage(Component.text("§cリセット失敗: " + ex.getMessage()));
                }
            }
            default -> sender.sendMessage(Component.text("§c不明な管理サブコマンドです: " + op));
        }
        return true;
    }

    private void handleAdminGive(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(Component.text("§c使い方: /fish admin give <player> <fish_id|bait_id|aquarium|gyotaku> [count|sizeCm]"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(Component.text("§c対象プレイヤーが見つかりません: " + args[2]));
            return;
        }
        if (denyIfBoundary(sender, target)) {
            return;
        }
        String itemId = args[3];
        Optional<FishSpecies> fishOpt = FishCatalog.find(itemId);
        if (fishOpt.isPresent()) {
            FishSpecies sp = fishOpt.get();
            double sizeCm = sp.midCm();
            if (args.length >= 5) {
                Double parsed = parseFiniteDoubleOrNull(args[4]);
                if (parsed != null) {
                    sizeCm = clampAdminSizeCm(sp, parsed);
                }
            }
            double weightKg = FishCatalog.calculateWeightKg(sp, sizeCm);
            StoredFish sf =
                    new StoredFish(
                            sp.id(),
                            sp.rarity(),
                            sizeCm,
                            weightKg,
                            target.getUniqueId(),
                            target.getName(),
                            System.currentTimeMillis(),
                            false);
            FishingRodHelper.giveOrDrop(target, FishItems.createFishItem(sf));
            sender.sendMessage(Component.text(String.format(Locale.US, "§a付与しました: %s (%.1f cm) -> %s", sp.jaName(), sizeCm, target.getName())));
            return;
        }
        Optional<FishingShopCatalog.ShopItem> shopOpt = FishingShopCatalog.find(itemId);
        if (shopOpt.isPresent()) {
            FishingShopCatalog.ShopItem si = shopOpt.get();
            int count = si.displayKitKind() != null ? 1 : si.bundleCount();
            if (args.length >= 5) {
                Integer parsed = parseIntOrNull(args[4]);
                if (parsed != null && parsed > 0) {
                    count = Math.min(64, parsed);
                }
            }
            var stack =
                    si.baitType() != null
                            ? FishItems.createBaitItem(si.baitType(), count)
                            : FishItems.createDisplayKitItem(si.displayKitKind(), count);
            FishingRodHelper.giveOrDrop(target, stack);
            sender.sendMessage(Component.text("§a付与しました: " + si.jaName() + " ×" + count + " -> " + target.getName()));
            return;
        }
        sender.sendMessage(Component.text("§c未知の魚・ショップIDです: " + itemId));
    }

    private void handleAdminCatch(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(Component.text("§c使い方: /fish admin catch <player> [habitat|fish_id] [sizeCm]"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(Component.text("§c対象プレイヤーが見つかりません: " + args[2]));
            return;
        }
        if (denyIfBoundary(sender, target)) {
            return;
        }
        String specArg = args.length >= 4 ? args[3] : "";
        FishCatalog.RolledFish rolled;
        Optional<FishSpecies> directSpecies = FishCatalog.find(specArg);
        if (directSpecies.isPresent()) {
            FishSpecies sp = directSpecies.get();
            double sizeCm;
            if (args.length >= 5) {
                Double parsed = parseFiniteDoubleOrNull(args[4]);
                if (parsed == null) {
                    sender.sendMessage(Component.text("§cサイズが不正です（数値で指定してください）: " + args[4]));
                    return;
                }
                sizeCm = clampAdminSizeCm(sp, parsed);
            } else {
                sizeCm = FishCatalog.rollSizeCm(sp, 0, config.luckLevelCap(), null, ThreadLocalRandom.current());
            }
            double weightKg = FishCatalog.calculateWeightKg(sp, sizeCm);
            long sell = FishCatalog.calculateSellCoins(sp, sizeCm, false);
            rolled = new FishCatalog.RolledFish(sp, sizeCm, weightKg, sell, false, null);
        } else {
            FishHabitat habitat = FishingRodHelper.resolveHabitat(target.getLocation());
            if (!specArg.isEmpty()) {
                try {
                    habitat = FishHabitat.valueOf(specArg.trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    sender.sendMessage(Component.text("§c未知の魚種/生息エリアです: " + specArg));
                    return;
                }
            }
            World world = target.getWorld();
            rolled =
                    FishCatalog.rollCatch(
                            habitat,
                            world.getTime(),
                            world.hasStorm(),
                            world.isThundering(),
                            FishingRodHelper.readLuckOfTheSeaLevel(target, config.luckLevelCap()),
                            config.luckLevelCap(),
                            null,
                            naburaService.isInNabura(target.getLocation()),
                            ThreadLocalRandom.current());
        }
        gameplayService.deliverCaughtFish(target, rolled, 0.0, false);
        sender.sendMessage(Component.text(
                String.format(Locale.US, "§a模擬釣獲を付与: %s -> %s (%.1f cm)",
                        target.getName(), rolled.species().jaName(), rolled.sizeCm())));
    }

    private void handleAdminPlaceDisplay(CommandSender sender, String[] args) {
        if (args.length < 7) {
            sender.sendMessage(Component.text("§c使い方: /fish admin placedisplay <player> <aquarium|gyotaku> <x> <y> <z> [facing]"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(Component.text("§c対象プレイヤーが見つかりません: " + args[2]));
            return;
        }
        Optional<DisplayKitKind> kindOpt = DisplayKitKind.fromId(args[3]);
        Integer x = parseIntOrNull(args[4]);
        Integer y = parseIntOrNull(args[5]);
        Integer z = parseIntOrNull(args[6]);
        if (kindOpt.isEmpty() || x == null || y == null || z == null) {
            sender.sendMessage(Component.text("§c引数が不正です"));
            return;
        }
        String facing = args.length >= 8 ? args[7] : "SOUTH";
        Location loc = new Location(target.getWorld(), x, y, z);
        var res = displayManager.placeDisplay(target.getUniqueId(), target.getName(), kindOpt.get(), loc, facing);
        sender.sendMessage(Component.text((res.success() ? "§a" : "§c") + res.message()));
    }

    private static void sendHelp(CommandSender sender) {
        sender.sendMessage(Component.text("§b=== FuguFishing (/fish) ==="));
        sender.sendMessage(Component.text("§7/fish [dex|sell|shop|rank|tourney|display|classic] §f- 各画面を開く"));
        sender.sendMessage(Component.text("§7/fish sell all §f- 手持ちのカスタム魚をまとめて売却"));
        sender.sendMessage(Component.text("§7/fish tourney vote | status §f- 大会投票・状況確認"));
        sender.sendMessage(Component.text("§7/fish display list | remove <id> §f- 水槽・魚拓の確認/回収"));
        sender.sendMessage(Component.text("§7/fish toggle minigame §f- 引き上げミニゲーム ON/OFF"));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> out = new ArrayList<>();
            for (String s : ROOT_SUBS) {
                if (!"admin".equals(s) || sender.hasPermission("fugu.fishing.admin")) {
                    if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) {
                        out.add(s);
                    }
                }
            }
            return out;
        }
        if (args.length == 2 && "admin".equalsIgnoreCase(args[0]) && sender.hasPermission("fugu.fishing.admin")) {
            return ADMIN_SUBS.stream().filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && "sell".equalsIgnoreCase(args[0])) {
            return List.of("all");
        }
        if (args.length == 2 && "tourney".equalsIgnoreCase(args[0])) {
            return List.of("vote", "status");
        }
        if (args.length == 2 && ("display".equalsIgnoreCase(args[0]) || "tanks".equalsIgnoreCase(args[0]))) {
            return List.of("list", "remove");
        }
        if (args.length == 2 && "toggle".equalsIgnoreCase(args[0])) {
            return List.of("minigame");
        }
        return List.of();
    }

    static double clampAdminSizeCm(FishSpecies species, double rawSizeCm) {
        double clamped = Math.max(species.minCm(), Math.min(species.absoluteMaxCm(), rawSizeCm));
        return Math.round(clamped * 10.0) / 10.0;
    }

    static Double parseFiniteDoubleOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            double val = Double.parseDouble(raw.trim());
            return Double.isFinite(val) ? val : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static Integer parseIntOrNull(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception ex) {
            return null;
        }
    }
}
