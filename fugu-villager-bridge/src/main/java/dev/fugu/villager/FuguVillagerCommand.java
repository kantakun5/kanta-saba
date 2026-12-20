package dev.fugu.villager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.util.RayTraceResult;

public final class FuguVillagerCommand implements CommandExecutor, TabCompleter {
    private static final String USAGE =
            "/fuguvillager <status|prices|quote|traders|spawn|remove|restock|reload|models|rep|repadd|represet|unlock|registry|hagglereset|orders|spawn-smoke>";

    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;

    public FuguVillagerCommand(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(USAGE);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> status(sender);
            case "prices" -> prices(sender);
            case "quote" -> quote(sender, args);
            case "traders" -> traders(sender);
            case "spawn" -> spawn(sender, args);
            case "remove" -> remove(sender);
            case "restock" -> restock(sender);
            case "reload" -> reload(sender);
            case "models" -> models(sender);
            case "rep" -> rep(sender, args);
            case "repadd" -> repAdd(sender, args);
            case "represet" -> repReset(sender, args);
            case "unlock" -> unlock(sender, args);
            case "registry" -> registry(sender, args);
            case "hagglereset" -> haggleReset(sender, args);
            case "orders" -> orders(sender, args);
            case "spawn-smoke" -> spawnSmoke(sender);
            default -> sender.sendMessage(USAGE);
        }
        return true;
    }

    private void unlock(CommandSender sender, String[] args) {
        if (!adminStrict(sender)) {
            return;
        }
        if (args.length < 4) {
            sender.sendMessage(
                    "使い方: /fuguvillager unlock <player> <traderId|--all> <reason>");
            return;
        }
        String reason = String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length));
        if (plugin.traderAuthorityStore() == null) {
            sender.sendMessage("管理解放監査が利用できません（equipment-orders.db 未初期化）");
            return;
        }
        UUID targetUuid = null;
        String targetName = args[1];
        Player online = Bukkit.getPlayer(args[1]);
        if (online != null) {
            targetUuid = online.getUniqueId();
            targetName = online.getName();
        } else {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(args[1]);
            if (cached != null) {
                targetUuid = cached.getUniqueId();
                if (cached.getName() != null) {
                    targetName = cached.getName();
                }
            }
        }
        if (targetUuid == null) {
            sender.sendMessage("プレイヤーがいません: " + args[1]);
            return;
        }
        if (!plugin.traders().hasStateService()) {
            sender.sendMessage("TraderStateService が利用できません");
            return;
        }
        String targetTrader = args[2];
        if ("--all".equalsIgnoreCase(targetTrader) || "all".equalsIgnoreCase(targetTrader)) {
            int newlyUnlocked = 0;
            int total = 0;
            for (TraderDefinition def : plugin.traders().all()) {
                total++;
                boolean first = plugin.traders().unlockTrader(targetUuid, def.id());
                if (first) {
                    newlyUnlocked++;
                }
                recordAdminUnlockAudit(sender, targetUuid, def.id(), reason, first);
            }
            sender.sendMessage(
                    "全トレーダーを解放しました: "
                            + targetName
                            + "（新規 "
                            + newlyUnlocked
                            + " / 全 "
                            + total
                            + "人）");
            return;
        }
        TraderDefinition def = plugin.traders().get(targetTrader).orElse(null);
        if (def == null) {
            sender.sendMessage("トレーダーがありません: " + targetTrader);
            return;
        }
        boolean first = plugin.traders().unlockTrader(targetUuid, def.id());
        recordAdminUnlockAudit(sender, targetUuid, def.id(), reason, first);
        sender.sendMessage(
                def.displayName()
                        + " を "
                        + targetName
                        + (first ? " に解放しました" : " は既に解放済みです"));
    }

    private void recordAdminUnlockAudit(
            CommandSender sender, UUID targetUuid, String traderId, String reason, boolean firstUnlock) {
        TraderAuthorityStore authority = plugin.traderAuthorityStore();
        if (authority == null) {
            return;
        }
        boolean console = sender instanceof ConsoleCommandSender;
        UUID actorUuid = sender instanceof Player player ? player.getUniqueId() : null;
        authority.recordAdminUnlock(
                targetUuid,
                traderId,
                console ? "CONSOLE" : "PLAYER",
                actorUuid,
                sender.getName(),
                "fugu.villager.admin",
                reason,
                firstUnlock ? "NEWLY_UNLOCKED" : "ALREADY_UNLOCKED");
    }

    /** Strict B-238 management gate (design §2.2): Console, otherwise the permission itself. */
    private boolean adminStrict(CommandSender sender) {
        if (sender instanceof ConsoleCommandSender || sender.hasPermission("fugu.villager.admin")) {
            return true;
        }
        sender.sendMessage("permission fugu.villager.admin が必要です");
        return false;
    }

    private void registry(CommandSender sender, String[] args) {
        if (!adminStrict(sender)) {
            return;
        }
        TraderAuthorityStore authority = plugin.traderAuthorityStore();
        if (authority == null) {
            sender.sendMessage("NPCレジストリが利用できません（equipment-orders.db 未初期化）");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(
                    "使い方: /fuguvillager registry <bind|revoke|list|bootstrap-from-loaded>");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "bind" -> registryBind(sender, args, authority);
            case "revoke" -> {
                if (args.length < 3) {
                    sender.sendMessage("使い方: /fuguvillager registry revoke <traderId>");
                    return;
                }
                boolean revoked = authority.revoke(args[2], sender.getName());
                sender.sendMessage(
                        revoked ? "登録を解除しました: " + args[2] : "登録がありません: " + args[2]);
            }
            case "list" -> {
                var rows = plugin.equipmentOrderStore().listNpcRegistry();
                if (rows.isEmpty()) {
                    sender.sendMessage("正式登録NPCなし（bootstrap-from-loaded で一回限り登録してください）");
                    return;
                }
                for (var row : rows) {
                    sender.sendMessage(
                            row.traderId()
                                    + " uuid="
                                    + row.npcEntityUuid()
                                    + " regGen="
                                    + row.regGen()
                                    + " active="
                                    + row.active()
                                    + " by="
                                    + row.boundBy());
                }
            }
            case "bootstrap-from-loaded" -> registryBootstrap(sender, args, authority);
            default ->
                    sender.sendMessage(
                            "使い方: /fuguvillager registry <bind|revoke|list|bootstrap-from-loaded>");
        }
    }

    private void registryBind(
            CommandSender sender, String[] args, TraderAuthorityStore authority) {
        AbstractVillager target = null;
        String traderId = null;
        if (args.length >= 4) {
            traderId = args[2];
            Entity entity = Bukkit.getEntity(UUID.fromString(args[3]));
            if (entity instanceof AbstractVillager villager) {
                target = villager;
            }
        } else if (sender instanceof Player player) {
            target = lookAtVillager(player);
        }
        if (target == null) {
            sender.sendMessage("対象の村人が見つかりません");
            return;
        }
        String pdcTrader = plugin.traderKeys().traderId(target);
        if (pdcTrader == null) {
            sender.sendMessage("トレーダーとして標識された村人ではありません");
            return;
        }
        if (traderId != null && !traderId.equals(pdcTrader)) {
            sender.sendMessage(
                    "traderId 不一致: 指定=" + traderId + " 実体=" + pdcTrader);
            return;
        }
        Location loc = target.getLocation();
        var row =
                authority.bind(
                        pdcTrader,
                        target.getUniqueId(),
                        loc.getWorld() == null ? "" : loc.getWorld().getName(),
                        loc.getX(),
                        loc.getY(),
                        loc.getZ(),
                        "registry-bind:" + sender.getName());
        sender.sendMessage(
                row.isPresent()
                        ? "正式登録しました: "
                                + pdcTrader
                                + " uuid="
                                + target.getUniqueId()
                                + " regGen="
                                + row.get().regGen()
                        : "登録できません（取消済みUUIDです）: " + target.getUniqueId());
    }

    private void registryBootstrap(
            CommandSender sender, String[] args, TraderAuthorityStore authority) {
        // Collect loaded, trader-marked villagers grouped by trader id.
        Map<String, java.util.List<UUID>> candidates = new java.util.TreeMap<>();
        for (org.bukkit.World world : Bukkit.getWorlds()) {
            for (org.bukkit.entity.Villager villager : world.getEntitiesByClass(org.bukkit.entity.Villager.class)) {
                String traderId = plugin.traderKeys().traderId(villager);
                if (traderId != null) {
                    candidates.computeIfAbsent(traderId, k -> new ArrayList<>()).add(villager.getUniqueId());
                }
            }
        }
        boolean dryRun = args.length >= 3 && "--dry-run".equalsIgnoreCase(args[2]);
        if (dryRun || args.length < 3) {
            for (Map.Entry<String, java.util.List<UUID>> entry : candidates.entrySet()) {
                for (UUID uuid : entry.getValue()) {
                    sender.sendMessage("候補 " + entry.getKey() + "=" + uuid);
                }
            }
            if (!dryRun) {
                sender.sendMessage(
                        "使い方: /fuguvillager registry bootstrap-from-loaded --dry-run|--confirm-uuids <traderId=uuid,...>");
            }
            return;
        }
        if (args.length < 4 || !"--confirm-uuids".equalsIgnoreCase(args[2])) {
            sender.sendMessage(
                    "使い方: /fuguvillager registry bootstrap-from-loaded --confirm-uuids <traderId=uuid,...>");
            return;
        }
        Map<String, UUID> confirmed = new java.util.LinkedHashMap<>();
        for (String pair : args[3].split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                sender.sendMessage("形式が不正です: " + pair);
                return;
            }
            String traderId = pair.substring(0, eq).trim();
            UUID uuid;
            try {
                uuid = UUID.fromString(pair.substring(eq + 1).trim());
            } catch (IllegalArgumentException ex) {
                sender.sendMessage("UUID が不正です: " + pair);
                return;
            }
            var pool = candidates.get(traderId);
            if (pool == null || !pool.contains(uuid)) {
                sender.sendMessage(
                        "確認済み候補にありません: " + traderId + "=" + uuid + "（--dry-run で確認してください）");
                return;
            }
            confirmed.put(traderId, uuid);
        }
        int bound = authority.bootstrapFromLoaded(confirmed, sender.getName());
        sender.sendMessage("正式登録しました（" + bound + "人）。解放はこの登録済みNPCとの対面のみ有効です");
    }

    private void haggleReset(CommandSender sender, String[] args) {
        if (!admin(sender)) {
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("使い方: /fuguvillager hagglereset <player> [traderId]");
            return;
        }
        if (plugin.haggleService() == null) {
            sender.sendMessage("交渉サービスが有効ではありません");
            return;
        }
        UUID targetUuid = null;
        String targetName = args[1];
        Player online = Bukkit.getPlayer(args[1]);
        if (online != null) {
            targetUuid = online.getUniqueId();
            targetName = online.getName();
        } else {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(args[1]);
            if (cached != null) {
                targetUuid = cached.getUniqueId();
                if (cached.getName() != null) {
                    targetName = cached.getName();
                }
            }
        }
        if (targetUuid == null) {
            sender.sendMessage("プレイヤーがいません: " + args[1]);
            return;
        }
        String traderId = args.length >= 3 ? args[2] : null;
        if (traderId != null && plugin.traders().get(traderId).isEmpty()) {
            sender.sendMessage("トレーダーがありません: " + traderId);
            return;
        }
        plugin.haggleService().resetPlayer(targetUuid, traderId);
        sender.sendMessage(
                "本日の交渉状態をリセットしました: "
                        + targetName
                        + (traderId == null ? " (全トレーダー)" : " / " + traderId));
    }

    private void repReset(CommandSender sender, String[] args) {
        if (!admin(sender)) {
            return;
        }
        if (args.length < 3) {
            sender.sendMessage("使い方: /fuguvillager represet <player> <traderId>");
            return;
        }
        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage("プレイヤーがいません: " + args[1]);
            return;
        }
        TraderDefinition def = plugin.traders().get(args[2]).orElse(null);
        if (def == null) {
            sender.sendMessage("トレーダーがありません: " + args[2]);
            return;
        }
        plugin.traders().reset(target, def.id());
        sender.sendMessage(
                "なじみ度・納品・購入回数をリセットしました "
                        + target.getName()
                        + " / "
                        + def.id());
    }

    private void repAdd(CommandSender sender, String[] args) {
        if (!admin(sender)) {
            return;
        }
        if (args.length < 4) {
            sender.sendMessage("使い方: /fuguvillager repadd <player> <traderId> <points>");
            return;
        }
        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage("プレイヤーがいません: " + args[1]);
            return;
        }
        TraderDefinition def = plugin.traders().get(args[2]).orElse(null);
        if (def == null) {
            sender.sendMessage("トレーダーがありません: " + args[2]);
            return;
        }
        int points;
        try {
            points = Integer.parseInt(args[3]);
        } catch (NumberFormatException ex) {
            sender.sendMessage("ポイントが不正です: " + args[3]);
            return;
        }
        int now = plugin.traders().addReputation(target, def.id(), points);
        sender.sendMessage(
                "なじみ度を追加しました "
                        + target.getName()
                        + " / "
                        + def.id()
                        + " / "
                        + now);
    }

    private void rep(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤー専用");
            return;
        }
        if (args.length >= 2) {
            TraderDefinition def = plugin.traders().get(args[1]).orElse(null);
            if (def == null) {
                player.sendMessage("トレーダーがありません: " + args[1]);
                return;
            }
            player.sendMessage(repLine(player, def));
            return;
        }
        if (plugin.traders().all().isEmpty()) {
            player.sendMessage("固有トレーダーが読み込まれていません");
            return;
        }
        for (TraderDefinition def : plugin.traders().all()) {
            player.sendMessage(repLine(player, def));
        }
    }

    private String repLine(Player player, TraderDefinition def) {
        int tier = plugin.traders().tier(player, def.id());
        int rep = plugin.traders().reputation(player, def.id());
        int next = plugin.traders().progression().nextTierPoints(tier);
        int limit = plugin.traders().purchaseLimit(tier);
        int basicLimit = plugin.traders().purchaseLimit(tier, true);
        boolean unlocked = plugin.traders().isUnlocked(player, def.id());
        String delivery =
                plugin.traders()
                        .deliveryFor(player, def)
                        .map(offer -> offer.completed() ? "納品済み" : "納品未")
                        .orElse("納品なし");
        return def.id()
                + " / "
                + def.displayName()
                + " ["
                + (unlocked ? "解放済み" : "未訪問")
                + "] / なじみ度 "
                + rep
                + (next > 0 ? "/" + next : " (MAX)")
                + "（"
                + plugin.traders().progression().tierName(tier)
                + "） 割引 "
                + plugin.traders().progression().formatDiscount(tier)
                + " / 本日上限 "
                + limit
                + "(基本"
                + basicLimit
                + ") / "
                + delivery;
    }

    private void models(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        sender.sendMessage(
                "BetterModel available="
                        + plugin.betterModel().available()
                        + " keys="
                        + plugin.betterModel().keys());
    }

    private void traders(CommandSender sender) {
        if (plugin.traders().all().isEmpty()) {
            sender.sendMessage("固有トレーダーが読み込まれていません");
            return;
        }
        sender.sendMessage("固有トレーダー " + plugin.traders().all().size() + "人");
        for (TraderDefinition def : plugin.traders().all()) {
            sender.sendMessage(
                    "  "
                            + def.id()
                            + " / "
                            + def.displayName()
                            + " / "
                            + def.items().size()
                            + "品 / ×"
                            + def.priceMultiplier());
        }
    }

    private void spawn(CommandSender sender, String[] args) {
        if (!admin(sender)) {
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("使い方: /fuguvillager spawn <id> [world] <x> <y> <z>");
            return;
        }
        String id = args[1];
        try {
            if (args.length == 2) {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("座標を指定してください");
                    return;
                }
                Villager villager = plugin.traderSpawn().spawn(player, id);
                sender.sendMessage(
                        "スポーンしました " + id + " uuid=" + villager.getUniqueId());
                return;
            }
            if (args.length == 5 && sender instanceof Player player) {
                Location location = coordinates(player.getWorld(), args, 2);
                Villager villager = plugin.traderSpawn().spawnAt(location, id);
                sender.sendMessage(
                        "スポーンしました " + id + " uuid=" + villager.getUniqueId());
                return;
            }
            if (args.length == 6) {
                var world = Bukkit.getWorld(args[2]);
                if (world == null) {
                    sender.sendMessage("ワールドがありません: " + args[2]);
                    return;
                }
                Location location = coordinates(world, args, 3);
                Villager villager = plugin.traderSpawn().spawnAt(location, id);
                sender.sendMessage(
                        "スポーンしました " + id + " uuid=" + villager.getUniqueId());
                return;
            }
            sender.sendMessage("使い方: /fuguvillager spawn <id> [world] <x> <y> <z>");
        } catch (IllegalArgumentException ex) {
            sender.sendMessage("スポーンできません: " + ex.getMessage());
        }
    }

    private static Location coordinates(org.bukkit.World world, String[] args, int start) {
        double x = Double.parseDouble(args[start]);
        double y = Double.parseDouble(args[start + 1]);
        double z = Double.parseDouble(args[start + 2]);
        return new Location(world, x, y, z);
    }

    private void remove(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤー専用");
            return;
        }
        plugin.traderSpawn().removeLookedAt(player);
    }

    private void restock(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        int changed = plugin.traderRestock().restockAll(true);
        sender.sendMessage("固有トレーダーの在庫をリセットしました: " + changed + "人（DB全体在庫もリセット）");
    }

    private void reload(CommandSender sender) {
        if (!admin(sender)) {
            return;
        }
        plugin.traders().reload();
        plugin.traderSpawn().rebuildAll();
        sender.sendMessage("traders.yml を再読込しました: " + plugin.traders().all().size() + "人");
    }

    private boolean admin(CommandSender sender) {
        if (sender.hasPermission("fugu.villager.admin") || sender.isOp()) {
            return true;
        }
        sender.sendMessage("permission fugu.villager.admin が必要");
        return false;
    }

    private void status(CommandSender sender) {
        VillagerPurchaseService service = plugin.purchaseService();
        VillagerPurchaseJournal journal =
                service != null ? safePurchaseJournal(service) : plugin.purchaseJournal();
        sender.sendMessage(
                "FuguVillagerBridge enabled="
                        + plugin.getConfig().getBoolean("enabled", true)
                        + " fallbackMinor="
                        + plugin.getConfig().getLong("emerald-fallback-minor", 100)
                        + " traders="
                        + plugin.traders().all().size()
                        + " purchases="
                        + purchaseGateState(service, journal)
                        + " pendingOrders="
                        + pendingOrderCount(service, journal)
                        + " (右クリック / /shop でふぐコイン取引)");
    }

    /**
     * Purchase-acceptance gate state for {@code /fuguvillager status} (B-309): {@code OPEN}
     * (accepting), {@code STOPPED_BY_CONFIG} ({@code purchases-enabled: false} or equivalent
     * stop), or {@code FAIL_CLOSED_NO_JOURNAL} (no usable durable journal — everything stops).
     */
    static String purchaseGateState(
            VillagerPurchaseService service, VillagerPurchaseJournal journal) {
        if (service == null) {
            return "FAIL_CLOSED_NO_JOURNAL";
        }
        try {
            if (service.isJournalUnavailable() || journal == null) {
                return "FAIL_CLOSED_NO_JOURNAL";
            }
        } catch (RuntimeException ex) {
            return "FAIL_CLOSED_NO_JOURNAL";
        }
        try {
            return service.isAcceptanceStopped() ? "STOPPED_BY_CONFIG" : "OPEN";
        } catch (RuntimeException ex) {
            return "FAIL_CLOSED_NO_JOURNAL";
        }
    }

    /** Durable pending count: live service snapshot first, journal listing as fallback. */
    static int pendingOrderCount(
            VillagerPurchaseService service, VillagerPurchaseJournal journal) {
        try {
            if (service != null) {
                return service.pendingPurchaseOrders().size();
            }
        } catch (RuntimeException ignored) {
            // Fall through to the durable journal listing.
        }
        try {
            if (journal != null) {
                return journal.listPending().size();
            }
        } catch (RuntimeException ignored) {
            // Unknown while fail-closed; the gate state already reports it.
        }
        return 0;
    }

    private static VillagerPurchaseJournal safePurchaseJournal(VillagerPurchaseService service) {
        try {
            return service.purchaseJournal();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Maps the {@code orders resolve} action token to the operator action (null = unknown). */
    static VillagerPurchaseService.OperatorResolveAction operatorResolveActionFor(String token) {
        if (token == null) {
            return null;
        }
        String normalized = token.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (normalized) {
            case "complete-delivered" -> VillagerPurchaseService.OperatorResolveAction.COMPLETE_DELIVERED;
            case "reject-no-loss" -> VillagerPurchaseService.OperatorResolveAction.REJECT_NO_LOSS;
            case "enable-material-claim" ->
                    VillagerPurchaseService.OperatorResolveAction.ENABLE_MATERIAL_CLAIM;
            case "mark-material-returned" ->
                    VillagerPurchaseService.OperatorResolveAction.MARK_MATERIAL_RETURNED;
            default -> null;
        };
    }

    private static final String ORDERS_USAGE =
            "使い方: /fuguvillager orders <list [player|--all]|reconcile [orderId|player]|resolve <orderId> <complete-delivered|reject-no-loss|enable-material-claim|mark-material-returned> <reason...>>";

    private void orders(CommandSender sender, String[] args) {
        if (!adminStrict(sender)) {
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(ORDERS_USAGE);
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "list" -> ordersList(sender, args);
            case "reconcile" -> ordersReconcile(sender, args);
            case "resolve" -> ordersResolve(sender, args);
            default -> sender.sendMessage(ORDERS_USAGE);
        }
    }

    private void ordersList(CommandSender sender, String[] args) {
        VillagerPurchaseService service = plugin.purchaseService();
        VillagerPurchaseJournal journal =
                service != null ? safePurchaseJournal(service) : plugin.purchaseJournal();
        boolean all = args.length >= 3 && "--all".equalsIgnoreCase(args[2]);
        List<VillagerPurchaseJournal.OrderRecord> rows;
        String heading;
        if (all) {
            if (journal == null) {
                sender.sendMessage("購入台帳が利用できません（FAIL_CLOSED_NO_JOURNAL）");
                return;
            }
            try {
                List<VillagerPurchaseJournal.OrderRecord> allRows = journal.listAll();
                rows =
                        allRows.size() > 30
                                ? allRows.subList(allRows.size() - 30, allRows.size())
                                : allRows;
            } catch (RuntimeException ex) {
                sender.sendMessage("購入台帳が利用できません（FAIL_CLOSED_NO_JOURNAL）");
                return;
            }
            heading = "全注文（末尾30件） " + rows.size() + "件";
        } else {
            rows = pendingRows(service, journal);
            if (rows == null) {
                sender.sendMessage("購入台帳が利用できません（FAIL_CLOSED_NO_JOURNAL）");
                return;
            }
            if (args.length >= 3) {
                String playerUuid = resolvePlayerUuid(args[2]);
                if (playerUuid == null) {
                    sender.sendMessage("プレイヤーがいません: " + args[2]);
                    return;
                }
                String filter = playerUuid;
                rows =
                        rows.stream()
                                .filter(
                                        row ->
                                                row != null
                                                        && filter.equalsIgnoreCase(row.playerUuid()))
                                .toList();
            }
            heading = "保留注文 " + rows.size() + "件";
        }
        sender.sendMessage(heading);
        for (VillagerPurchaseJournal.OrderRecord row : rows) {
            sender.sendMessage("  " + orderLine(row));
        }
    }

    private static List<VillagerPurchaseJournal.OrderRecord> pendingRows(
            VillagerPurchaseService service, VillagerPurchaseJournal journal) {
        try {
            if (service != null) {
                return service.pendingPurchaseOrders();
            }
        } catch (RuntimeException ignored) {
            // Fall through to the durable journal listing.
        }
        try {
            if (journal != null) {
                return journal.listPending();
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private static String orderLine(VillagerPurchaseJournal.OrderRecord row) {
        if (row == null) {
            return "(null)";
        }
        return row.orderId()
                + " player="
                + row.playerUuid()
                + " kind="
                + row.kind()
                + " state="
                + row.state()
                + " reason="
                + row.reason()
                + " priceMinor="
                + row.priceMinor();
    }

    private void ordersReconcile(CommandSender sender, String[] args) {
        VillagerPurchaseService service = plugin.purchaseService();
        if (service == null) {
            sender.sendMessage("購入台帳が利用できません（FAIL_CLOSED_NO_JOURNAL）");
            return;
        }
        String filter = args.length >= 3 ? resolveOrderFilter(args[2]) : null;
        var future = service.reconcilePendingOrdersAsync(filter);
        if (future == null) {
            sender.sendMessage("購入注文の照合を開始できませんでした");
            return;
        }
        future.whenComplete(
                (summary, error) -> {
                    Runnable send =
                            () -> {
                                if (error != null || summary == null) {
                                    String detail =
                                            error == null || error.getMessage() == null
                                                    ? ""
                                                    : " (" + error.getMessage() + ")";
                                    sender.sendMessage("購入注文の照合に失敗しました" + detail);
                                    return;
                                }
                                String line =
                                        "購入注文照合 inspected="
                                                + summary.inspected()
                                                + " resolved="
                                                + summary.resolved()
                                                + " awaitingClaim="
                                                + summary.awaitingClaim()
                                                + " manualReview="
                                                + summary.manualReview()
                                                + " errors="
                                                + summary.errors();
                                auditOrdersLog(line);
                                sender.sendMessage(line);
                                if (summary.details() != null) {
                                    int shown = 0;
                                    for (String detail : summary.details()) {
                                        if (shown++ >= 30) {
                                            break;
                                        }
                                        sender.sendMessage("  " + detail);
                                    }
                                }
                            };
                    try {
                        Bukkit.getScheduler().runTask(plugin, send);
                    } catch (RuntimeException | LinkageError ex) {
                        // プラグイン無効化等でメインスレッドへ投げられない場合は、非メイン
                        // スレッドから sender.sendMessage を直接呼ばずログのみに残す。
                        if (error != null || summary == null) {
                            plugin.getLogger()
                                    .warning(
                                            "[B-309 orders reconcile] completion not sent (scheduler"
                                                    + " unavailable): "
                                                    + (error == null
                                                            ? "summary unavailable"
                                                            : error.getMessage()));
                        } else {
                            plugin.getLogger()
                                    .info(
                                            "[B-309 orders reconcile] completion not sent (scheduler"
                                                    + " unavailable) inspected="
                                                    + summary.inspected()
                                                    + " resolved="
                                                    + summary.resolved()
                                                    + " awaitingClaim="
                                                    + summary.awaitingClaim()
                                                    + " manualReview="
                                                    + summary.manualReview()
                                                    + " errors="
                                                    + summary.errors());
                        }
                    }
                });
    }

    private void ordersResolve(CommandSender sender, String[] args) {
        if (args.length < 5) {
            sender.sendMessage(ORDERS_USAGE);
            return;
        }
        String orderId = args[2];
        String actionToken = args[3];
        VillagerPurchaseService.OperatorResolveAction action =
                operatorResolveActionFor(actionToken);
        if (action == null) {
            sender.sendMessage(ORDERS_USAGE);
            return;
        }
        String reason = String.join(" ", java.util.Arrays.copyOfRange(args, 4, args.length));
        VillagerPurchaseService service = plugin.purchaseService();
        if (service == null) {
            sender.sendMessage("購入台帳が利用できません（FAIL_CLOSED_NO_JOURNAL）");
            return;
        }
        VillagerPurchaseService.OperatorResolveResult result =
                service.resolveOrderByOperator(orderId, action, sender.getName(), reason);
        auditOrdersLog(
                "[B-309 orders resolve] operator="
                        + sender.getName()
                        + " orderId="
                        + orderId
                        + " action="
                        + actionToken
                        + " reason="
                        + reason
                        + " ok="
                        + (result != null && result.ok())
                        + " message="
                        + (result == null ? "" : result.message()));
        sender.sendMessage(result == null ? "注文を解決できませんでした" : result.message());
    }

    private void auditOrdersLog(String line) {
        try {
            plugin.getLogger().info(line);
        } catch (RuntimeException ignored) {
            // Audit logging never blocks the operator result message.
        }
    }

    /** Resolves a player name or UUID string to the canonical UUID string (null = unknown). */
    private static String resolvePlayerUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim()).toString();
        } catch (IllegalArgumentException ignored) {
            // Fall through to name lookup.
        }
        Player online = Bukkit.getPlayer(raw);
        if (online != null) {
            return online.getUniqueId().toString();
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(raw);
        return cached == null ? null : cached.getUniqueId().toString();
    }

    /**
     * Reconcile filter: a UUID or resolvable player name becomes the player UUID string;
     * anything else is passed through as an order id (the service matches orderId exactly).
     */
    private static String resolveOrderFilter(String raw) {
        String playerUuid = resolvePlayerUuid(raw);
        return playerUuid != null ? playerUuid : raw;
    }

    private void quote(CommandSender sender, String[] args) {
        String id = args.length >= 2 ? args[1] : "minecraft:diamond";
        MerchantRecipe fake =
                new MerchantRecipe(new ItemStack(materialFromKey(id), 1), 0, 999, false);
        fake.addIngredient(new ItemStack(Material.EMERALD, 1));
        VillagerPricing.Quote q = pricing.priceBase(fake);
        sender.sendMessage(
                "quote "
                        + q.targetId()
                        + " = "
                        + pricing.formatMajor(q.amountMinor())
                        + " ("
                        + q.source()
                        + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                        + ")");
    }

    private static Material materialFromKey(String id) {
        String key = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        Material m = Material.matchMaterial(key);
        return m == null ? Material.DIAMOND : m;
    }

    private void spawnSmoke(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (!player.hasPermission("fugu.villager.admin") && !player.isOp()) {
            player.sendMessage("permission fugu.villager.admin（または OP）が必要");
            return;
        }
        Location loc =
                player.getLocation()
                        .clone()
                        .add(player.getLocation().getDirection().setY(0).normalize().multiply(2));
        loc.setY(player.getLocation().getY());
        Villager villager =
                player.getWorld()
                        .spawn(
                                loc,
                                Villager.class,
                                v -> {
                                    v.customName(
                                            Component.text("FuguSmokeOracle", NamedTextColor.AQUA));
                                    v.setCustomNameVisible(true);
                                    v.setAI(false);
                                    v.setInvulnerable(true);
                                    v.setProfession(Villager.Profession.WEAPONSMITH);
                                    v.setVillagerLevel(5);
                                    if (v.getAttribute(Attribute.MOVEMENT_SPEED) != null) {
                                        v.getAttribute(Attribute.MOVEMENT_SPEED).setBaseValue(0);
                                    }
                                });
        MerchantRecipe diamond = emeraldBuy(Material.DIAMOND, 1);
        MerchantRecipe iron = emeraldBuy(Material.IRON_INGOT, 1);
        MerchantRecipe barter = barterTrade(Material.COAL, 1, Material.DIAMOND, 1);
        villager.setRecipes(List.of(diamond, iron, barter));
        player.sendMessage(
                "spawn-smoke OK uuid="
                        + villager.getUniqueId()
                        + " — emerald買い + ぶつぶつ(COAL→DIAMOND)");
        player.sendMessage("ぶつぶつ用: /give @s coal 64");
        for (MerchantRecipe r : List.of(diamond, iron)) {
            VillagerPricing.Quote q = pricing.priceOf(villager, player, r);
            player.sendMessage(
                    "  expect "
                            + q.targetId()
                            + " = "
                            + pricing.formatMajor(q.amountMinor())
                            + " ("
                            + q.source()
                            + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                            + " ×"
                            + String.format(Locale.ROOT, "%.2f", q.factor())
                            + ")");
        }
        VillagerBarter.Quote bq = new VillagerBarter(pricing).priceOf(villager, player, barter);
        player.sendMessage(
                "  barter "
                        + bq.targetId()
                        + " give="
                        + VillagerBarter.formatGive(bq.give())
                        + " coin="
                        + pricing.formatMajor(bq.coinMinor())
                        + " ("
                        + bq.source()
                        + ")");
    }

    private static MerchantRecipe emeraldBuy(Material result, int amount) {
        MerchantRecipe recipe =
                new MerchantRecipe(new ItemStack(result, amount), 0, 4, true, 5, 0.05f);
        recipe.addIngredient(new ItemStack(Material.EMERALD, 1));
        return recipe;
    }

    private static MerchantRecipe barterTrade(
            Material give, int giveAmt, Material result, int resultAmt) {
        MerchantRecipe recipe =
                new MerchantRecipe(new ItemStack(result, resultAmt), 0, 4, true, 5, 0.05f);
        recipe.addIngredient(new ItemStack(give, giveAmt));
        return recipe;
    }

    private void prices(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        AbstractVillager villager = lookAtVillager(player);
        if (villager == null) {
            player.sendMessage("視線先に村人がいません");
            return;
        }
        var fixed = plugin.traders().definition(villager);
        if (fixed.isPresent()) {
            pricesFixed(player, villager, fixed.get());
            return;
        }
        player.sendMessage("村人取引見積 (" + villager.getUniqueId() + ")");
        List<MerchantRecipe> recipes = villager.getRecipes();
        int shown = 0;
        VillagerBarter barter = new VillagerBarter(pricing);
        for (int i = 0; i < recipes.size(); i++) {
            MerchantRecipe recipe = recipes.get(i);
            if (VillagerBarter.isBarter(recipe)) {
                VillagerBarter.Quote q = barter.priceOf(villager, player, recipe);
                player.sendMessage(
                        "  ["
                                + i
                                + "] BARTER "
                                + q.targetId()
                                + " ← "
                                + VillagerBarter.formatGive(q.give())
                                + " +coin "
                                + pricing.formatMajor(q.coinMinor())
                                + " ("
                                + q.source()
                                + " uses "
                                + q.uses()
                                + "/"
                                + q.maxUses()
                                + (q.soldOut() ? " SOLD_OUT" : "")
                                + ")");
                shown++;
            } else if (VillagerPricing.isEmeraldBuy(recipe)) {
                VillagerPricing.Quote q;
                if (plugin.traders().definition(villager).isPresent()) {
                    q = plugin.traders().quote(villager, player, recipe).orElse(null);
                } else {
                    q = pricing.priceOf(villager, player, recipe);
                }
                if (q == null) {
                    player.sendMessage(
                            "  ["
                                    + i
                                    + "] "
                                    + VillagerPricing.targetId(recipe.getResult())
                                    + " (価格未設定)");
                } else {
                    player.sendMessage(
                            "  ["
                                    + i
                                    + "] "
                                    + q.targetId()
                                    + " ×"
                                    + recipe.getResult().getAmount()
                                    + " = "
                                    + pricing.formatMajor(q.amountMinor())
                                    + " ("
                                    + q.source()
                                    + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                                    + " ×"
                                    + String.format(Locale.ROOT, "%.2f", q.factor())
                                    + " uses "
                                    + q.uses()
                                    + "/"
                                    + q.maxUses()
                                    + (q.soldOut() ? " SOLD_OUT" : "")
                                    + ")");
                }
                shown++;
            }
        }
        if (shown == 0) {
            player.sendMessage("  （対象取引なし）");
        }
    }

    private void pricesFixed(Player player, AbstractVillager villager, TraderDefinition def) {
        int tier = plugin.traders().tier(player, def.id());
        int discountBps = plugin.traders().progression().discountBps(tier);
        String period = TraderRestockService.dayKey(Instant.now());
        player.sendMessage(
                "固定トレーダー価格一覧: "
                        + def.displayName()
                        + " ("
                        + def.id()
                        + ", tier="
                        + tier
                        + ", uuid="
                        + villager.getUniqueId()
                        + ")");
        int idx = 0;
        for (TraderItem item : def.items()) {
            int maxStock = Math.max(1, item.stock());
            int used = plugin.traders().globalUsed(def.id(), item.key(), period);
            int remaining = Math.max(0, maxStock - used);
            String label =
                    item.isBag()
                            ? "BAG[" + item.normalizedBagRarity() + "]"
                            : item.targetId() + " ×" + Math.max(1, item.amount());
            if (item.minTier() > tier) {
                player.sendMessage(
                        "  [" + idx + "] " + label + " (tier " + item.minTier() + " 以上で解放)");
                idx++;
                continue;
            }
            var quoted = plugin.traders().quoteFixed(player, def, item);
            if (quoted.isEmpty()) {
                player.sendMessage("  [" + idx + "] " + label + " (価格未設定)");
            } else {
                TraderCatalog.TraderQuote q = quoted.get();
                player.sendMessage(
                        "  ["
                                + idx
                                + "] "
                                + label
                                + " = "
                                + pricing.formatMajor(q.amountMinor())
                                + " ("
                                + q.source()
                                + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                                + " ×"
                                + String.format(Locale.ROOT, "%.2f", q.factor())
                                + " stock "
                                + remaining
                                + "/"
                                + maxStock
                                + " used "
                                + used
                                + (remaining <= 0 ? " SOLD_OUT" : "")
                                + ")");
            }
            idx++;
        }
        if (def.includeFuguPotions() && PotionSoftDep.available()) {
            for (String kindId : PotionSoftDep.pricedKinds()) {
                long buyMinor = plugin.traders().quoteFuguPotionMinor(player, def, kindId);
                String itemKey = TraderPotionRules.itemKey(kindId);
                int maxStock = TraderPotionRules.DEFAULT_STOCK;
                int used = plugin.traders().globalUsed(def.id(), itemKey, period);
                int remaining = Math.max(0, maxStock - used);
                String label =
                        "fugu:potion/" + kindId + " (" + PotionSoftDep.displayName(kindId) + ")";
                if (buyMinor < 1L) {
                    player.sendMessage("  [" + idx + "] " + label + " (価格未設定)");
                } else {
                    player.sendMessage(
                            "  ["
                                    + idx
                                    + "] "
                                    + label
                                    + " = "
                                    + pricing.formatMajor(buyMinor)
                                    + " (fugu-potion+t"
                                    + tier
                                    + " stock "
                                    + remaining
                                    + "/"
                                    + maxStock
                                    + " used "
                                    + used
                                    + (remaining <= 0 ? " SOLD_OUT" : "")
                                    + ")");
                }
                idx++;
            }
        }
        if (def.includeFuguCooking() && CookingSoftDep.available()) {
            for (String utensilId : CookingSoftDep.utensilIds()) {
                long buyMinor = plugin.traders().quoteFuguCookingMinor(player, def, utensilId);
                String itemKey = TraderCookingRules.itemKey(utensilId);
                int maxStock = TraderCookingRules.DEFAULT_STOCK;
                int used = plugin.traders().globalUsed(def.id(), itemKey, period);
                int remaining = Math.max(0, maxStock - used);
                String label =
                        "fugu:cooking/"
                                + utensilId
                                + " ("
                                + CookingSoftDep.displayName(utensilId)
                                + ")";
                if (buyMinor < 1L) {
                    player.sendMessage("  [" + idx + "] " + label + " (価格未設定)");
                } else {
                    player.sendMessage(
                            "  ["
                                    + idx
                                    + "] "
                                    + label
                                    + " = "
                                    + pricing.formatMajor(buyMinor)
                                    + " (fugu-cooking fixed stock "
                                    + remaining
                                    + "/"
                                    + maxStock
                                    + " used "
                                    + used
                                    + (remaining <= 0 ? " SOLD_OUT" : "")
                                    + ")");
                }
                idx++;
            }
        }
        if (idx == 0) {
            player.sendMessage("  （対象取引なし）");
        }
    }

    private static AbstractVillager lookAtVillager(Player player) {
        RayTraceResult hit =
                player.getWorld()
                        .rayTraceEntities(
                                player.getEyeLocation(),
                                player.getEyeLocation().getDirection(),
                                5.0,
                                e -> e instanceof AbstractVillager && e != player);
        if (hit == null) {
            return null;
        }
        Entity e = hit.getHitEntity();
        return e instanceof AbstractVillager v ? v : null;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of(
                            "status",
                            "prices",
                            "quote",
                            "traders",
                            "spawn",
                            "remove",
                            "restock",
                            "reload",
                            "models",
                            "rep",
                            "repadd",
                            "represet",
                            "unlock",
                            "registry",
                            "hagglereset",
                            "orders",
                            "spawn-smoke")
                    .stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("quote")) {
            return List.of("minecraft:diamond", "minecraft:iron_ingot").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2
                && (args[0].equalsIgnoreCase("spawn") || args[0].equalsIgnoreCase("rep"))) {
            return plugin.traders().all().stream()
                    .map(TraderDefinition::id)
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2
                && (args[0].equalsIgnoreCase("repadd")
                        || args[0].equalsIgnoreCase("represet")
                        || args[0].equalsIgnoreCase("unlock")
                        || args[0].equalsIgnoreCase("hagglereset"))) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3
                && (args[0].equalsIgnoreCase("repadd")
                        || args[0].equalsIgnoreCase("represet")
                        || args[0].equalsIgnoreCase("hagglereset"))) {
            return plugin.traders().all().stream()
                    .map(TraderDefinition::id)
                    .filter(s -> s.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("orders")) {
            return List.of("list", "reconcile", "resolve").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("orders")) {
            String sub = args[1].toLowerCase(Locale.ROOT);
            String prefix = args[2].toLowerCase(Locale.ROOT);
            if ("list".equals(sub)) {
                List<String> candidates = new ArrayList<>();
                candidates.add("--all");
                Bukkit.getOnlinePlayers().forEach(p -> candidates.add(p.getName()));
                return candidates.stream()
                        .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .toList();
            }
            if ("reconcile".equals(sub)) {
                return Bukkit.getOnlinePlayers().stream()
                        .map(Player::getName)
                        .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .toList();
            }
            return List.of();
        }
        if (args.length == 4
                && args[0].equalsIgnoreCase("orders")
                && args[1].equalsIgnoreCase("resolve")) {
            return List.of(
                            "complete-delivered",
                            "reject-no-loss",
                            "enable-material-claim",
                            "mark-material-returned")
                    .stream()
                    .filter(s -> s.startsWith(args[3].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("unlock")) {
            List<String> ids = new ArrayList<>();
            ids.add("--all");
            plugin.traders().all().forEach(def -> ids.add(def.id()));
            return ids.stream()
                    .filter(s -> s.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }
}
