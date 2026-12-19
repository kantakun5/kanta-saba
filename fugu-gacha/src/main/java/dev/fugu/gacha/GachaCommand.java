package dev.fugu.gacha;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class GachaCommand implements CommandExecutor, TabCompleter {
    private final GachaPullService pullService;
    private final GachaResourcePackService resourcePackService;
    private final GachaMenuGui menuGui;
    private final GachaCompanionBridge gachaBridge;
    private final GachaReelGui reelGui;

    public GachaCommand(
            GachaPullService pullService,
            GachaResourcePackService resourcePackService,
            GachaMenuGui menuGui) {
        this(pullService, resourcePackService, menuGui, null, null);
    }

    public GachaCommand(
            GachaPullService pullService,
            GachaResourcePackService resourcePackService,
            GachaMenuGui menuGui,
            GachaCompanionBridge gachaBridge) {
        this(pullService, resourcePackService, menuGui, gachaBridge, null);
    }

    public GachaCommand(
            GachaPullService pullService,
            GachaResourcePackService resourcePackService,
            GachaMenuGui menuGui,
            GachaCompanionBridge gachaBridge,
            GachaReelGui reelGui) {
        this.pullService = pullService;
        this.resourcePackService = resourcePackService;
        this.menuGui = menuGui;
        this.gachaBridge = gachaBridge;
        this.reelGui = reelGui;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player player) {
                if (gachaBridge != null && gachaBridge.isCompanionListening(player)) {
                    gachaBridge.open(player);
                } else {
                    menuGui.open(player);
                }
            } else {
                sender.sendMessage(
                        "/gacha pull|open10|classic|odds|buy|claim|resume|accept|reroll|ticket|pity|gokujo|resourcepack");
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "classic" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                if (gachaBridge != null) {
                    gachaBridge.close(player);
                }
                menuGui.open(player);
                yield true;
            }
            case "open10", "multi" -> open10(sender, args);
            case "pull" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                pullService.pullCommon(player);
                yield true;
            }
            case "odds" -> {
                for (String line : pullService.oddsLines()) {
                    sender.sendMessage(line);
                }
                yield true;
            }
            case "dumpitems" -> {
                if (!sender.hasPermission("fugu.gacha.admin")) {
                    sender.sendMessage("§cpermission denied");
                    yield true;
                }
                JavaPlugin plugin = (JavaPlugin) Bukkit.getPluginManager().getPlugin("FuguGacha");
                if (plugin == null) {
                    sender.sendMessage("§cFuguGacha plugin not found");
                    yield true;
                }
                Path out = plugin.getDataFolder().toPath().resolve("item-pool.txt");
                try {
                    Files.write(out, pullService.itemIds(), StandardCharsets.UTF_8);
                    sender.sendMessage("§a wrote " + out + " (" + pullService.itemIds().size() + ")");
                } catch (IOException ex) {
                    sender.sendMessage("§c write failed: " + ex.getClass().getSimpleName());
                }
                yield true;
            }
            case "buy" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                int amount = 1;
                if (args.length >= 2) {
                    try {
                        amount = Integer.parseInt(args[1]);
                    } catch (NumberFormatException ex) {
                        player.sendMessage("/gacha buy [1-5]");
                        yield true;
                    }
                }
                pullService.buyCommonTicket(player, amount);
                yield true;
            }
            case "claim" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                pullService.claimPending(player);
                yield true;
            }
            case "resume" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                pullService.resume(player);
                yield true;
            }
            case "accept" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                yield handleAccept(player, args);
            }
            case "reroll" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cプレイヤーのみ実行できます");
                    yield true;
                }
                yield handleReroll(player, args);
            }
            case "pity" -> {
                if (args.length >= 2 && "drop".equalsIgnoreCase(args[1])) {
                    yield pityDrop(sender, args);
                }
                yield pity(sender, args);
            }
            case "admin" -> admin(sender, args);
            case "ticket" -> ticket(sender, args);
            case "gokujo", "極上" -> gokujo(sender, args);
            case "resourcepack", "pack" -> resourcePack(sender, args);
            default -> {
                sender.sendMessage(
                        "/gacha pull|open10|classic|odds|buy|claim|resume|accept|reroll|ticket|pity|gokujo|resourcepack");
                yield true;
            }
        };
    }

    private boolean handleAccept(Player player, String[] args) {
        if (args == null || args.length != 1) {
            player.sendMessage("使い方: /gacha accept");
            return true;
        }
        if (reelGui == null) {
            player.sendMessage("§c利用できません（ガチャ演出が無効です）");
            return true;
        }
        reelGui.accept(player);
        return true;
    }

    private boolean handleReroll(Player player, String[] args) {
        if (args == null || args.length > 2) {
            player.sendMessage("/gacha reroll [full|item|enchant|level|cancel]");
            return true;
        }
        if (reelGui == null) {
            player.sendMessage("§c利用できません（ガチャ演出が無効です）");
            return true;
        }
        if (args.length <= 1) {
            reelGui.showRerollMenu(player);
            return true;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "full" -> reelGui.selectReroll(player, GachaRerollMode.FULL);
            case "item" -> reelGui.selectReroll(player, GachaRerollMode.ITEM);
            case "enchant" -> reelGui.selectReroll(player, GachaRerollMode.ENCHANT);
            case "level" -> reelGui.selectReroll(player, GachaRerollMode.LEVEL);
            case "cancel", "やめる" -> reelGui.cancelReroll(player);
            default -> player.sendMessage("/gacha reroll [full|item|enchant|level|cancel]");
        }
        return true;
    }

    private boolean open10(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cプレイヤーのみ実行できます");
            return true;
        }
        GachaTicketItems.Rarity target;
        if (args.length >= 2) {
            Optional<GachaTicketItems.Rarity> parsed = GachaPullService.parseRarity(args[1]);
            if (parsed.isEmpty()) {
                player.sendMessage("§c不明なチケットレア: " + args[1]);
                return true;
            }
            target = parsed.get();
            if (target == GachaTicketItems.Rarity.GOKUJO) {
                player.sendMessage("§c極上チケットはまとめて開封できません（1枚ずつ開封してください）");
                return true;
            }
        } else {
            Optional<GachaTicketItems.Rarity> best = pullService.pickBestAutoOpenRarity(player);
            if (best.isEmpty()) {
                player.sendMessage("§eまとめて開封できるチケットを持っていません（極上チケットは1枚ずつ右クリックで開封）");
                return true;
            }
            target = best.get();
        }
        pullService.openTicketBatch(player, target, GachaPullService.MAX_MULTI_OPEN, null);
        return true;
    }

    private boolean gokujo(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("/gacha gokujo list|fulfill <claimId> [メモ]");
            return true;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        if ("list".equals(sub) || "ls".equals(sub)) {
            if (!sender.hasPermission("fugu.gacha.admin") && !sender.isOp()) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            boolean all = args.length >= 3 && "all".equalsIgnoreCase(args[2]);
            for (String line : pullService.gokujoListLines(!all)) {
                sender.sendMessage(line);
            }
            return true;
        }
        if ("fulfill".equals(sub) || "done".equals(sub)) {
            if (!sender.hasPermission("fugu.gacha.admin") && !sender.isOp()) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            if (args.length < 3) {
                sender.sendMessage("/gacha gokujo fulfill <claimId> [メモ]");
                return true;
            }
            String claimId = args[2];
            String note = args.length >= 4 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)) : "";
            if (!pullService.gokujoWins().get(claimId).isPresent()) {
                sender.sendMessage("不明な claimId: " + claimId);
                return true;
            }
            if (pullService.gokujoWins().get(claimId).get().fulfilled()) {
                sender.sendMessage("すでに発送済: " + claimId);
                return true;
            }
            if (!pullService.fulfillGokujo(claimId, sender.getName(), note)) {
                sender.sendMessage("§c発送記録に失敗しました（保存エラー）: " + claimId);
                return true;
            }
            sender.sendMessage("§a極上 claim §f" + claimId + " §aを発送済にしました");
            return true;
        }
        if ("odds".equals(sub)) {
            for (String line : pullService.gokujoPrizes().oddsLines()) {
                sender.sendMessage(line);
            }
            return true;
        }
        sender.sendMessage("/gacha gokujo list|fulfill <claimId> [メモ]|odds");
        return true;
    }

    private boolean resourcePack(CommandSender sender, String[] args) {
        if (args.length >= 2 && "resend".equalsIgnoreCase(args[1])) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("§cプレイヤーのみ実行できます");
                return true;
            }
            resourcePackService.sendTo(player);
            player.sendMessage("§aガチャリソースパックを再送しました");
            return true;
        }
        if (args.length >= 2 && "reload".equalsIgnoreCase(args[1])) {
            if (!sender.hasPermission("fugu.gacha.admin")) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            resourcePackService.stop();
            resourcePackService.start();
            sender.sendMessage(
                    resourcePackService.enabled()
                            ? "§aリソースパック再読込: " + resourcePackService.downloadUrl()
                            : "§cリソースパック無効（zip または port を確認）");
            return true;
        }
        if (resourcePackService.enabled()) {
            sender.sendMessage("§eガチャリソースパック§r: " + resourcePackService.downloadUrl());
            sender.sendMessage("§7SHA1: " + resourcePackService.sha1Hex());
            sender.sendMessage("§7/gacha resourcepack resend — 自分へ再送");
        } else {
            sender.sendMessage("§cガチャリソースパックは無効（config / zip / port を確認）");
        }
        return true;
    }

    // ---- B-248 RCON/admin (strict ^OK/^ERR one-line contract, design 7.5) ----

    private void rconOk(CommandSender sender, String body) {
        sender.sendMessage(GachaRconResponse.ok(body));
    }

    private void rconErr(CommandSender sender, String code, String detail) {
        sender.sendMessage(GachaRconResponse.err(code, detail));
    }

    private static boolean isAdmin(CommandSender sender) {
        return sender.isOp() || sender.hasPermission("fugu.gacha.admin");
    }

    private GachaLedgerDb ledger() {
        org.bukkit.plugin.Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguGacha");
        if (plugin instanceof FuguGachaPlugin gacha) {
            GachaLedgerDb db = gacha.gachaLedgerDb();
            return db != null && db.isOpen() && !db.isFailClosed() ? db : null;
        }
        return null;
    }

    private GachaDropPityPolicy dropPolicy() {
        org.bukkit.plugin.Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguGacha");
        if (plugin instanceof FuguGachaPlugin gacha && gacha.dropPityPolicy() != null) {
            return gacha.dropPityPolicy();
        }
        return GachaDropPityPolicy.defaults();
    }

    private static final java.util.regex.Pattern STRICT_UUID =
            java.util.regex.Pattern.compile(
                    "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    static Optional<java.util.UUID> resolveTargetUuid(String arg) {
        if (arg == null || arg.isBlank()) {
            return Optional.empty();
        }
        String trimmed = arg.trim();
        // Strict 36-char hyphenated UUIDs are accepted as-is (online or not); anything else is a name.
        if (STRICT_UUID.matcher(trimmed).matches()) {
            try {
                return Optional.of(java.util.UUID.fromString(trimmed));
            } catch (RuntimeException ex) {
                return Optional.empty();
            }
        }
        try {
            Player online = Bukkit.getPlayerExact(trimmed);
            if (online != null) {
                return Optional.of(online.getUniqueId());
            }
            org.bukkit.OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(trimmed);
            return cached == null ? Optional.empty() : Optional.of(cached.getUniqueId());
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    static GachaDropPitySource parseSource(String raw) {
        try {
            return GachaDropPitySource.fromId(raw);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean targetFrozen(GachaLedgerDb db, java.util.UUID playerId) {
        try {
            return db.hasUnresolvedTicketConsumption(playerId)
                    || db.hasNonTerminalPayment(playerId)
                    || db.hasUnresolvedSlotSpin(playerId)
                    || db.hasFrozenWagerHold(playerId)
                    || db.hasVerifyingDelivery(playerId);
        } catch (RuntimeException ex) {
            return true; // unreadable ledger state: fail closed
        }
    }

    /**
     * {@code /gacha pity drop get|set|reset <player|uuid> <SOURCE> [count]} and reset-ALL forms:
     * {@code reset ALL <SOURCE>} / {@code reset <player|uuid> ALL}. Change operations share the
     * {@code ERR LEDGER_FROZEN} guard.
     */
    private boolean pityDrop(CommandSender sender, String[] args) {
        if (!isAdmin(sender)) {
            rconErr(sender, GachaRconResponse.PERMISSION_DENIED, "fugu.gacha.admin required");
            return true;
        }
        if (args.length < 3) {
            rconErr(sender, GachaRconResponse.INVALID_SOURCE, "usage: pity drop get|set|reset ...");
            return true;
        }
        String op = args[2].toLowerCase(Locale.ROOT);
        GachaLedgerDb db = ledger();
        if (db == null) {
            rconErr(sender, GachaRconResponse.LEDGER_FROZEN, "ledger unavailable");
            return true;
        }
        GachaDropPityPolicy policy = dropPolicy();
        switch (op) {
            case "get" -> {
                if (args.length != 4) {
                    rconErr(sender, GachaRconResponse.INVALID_SOURCE, "usage: pity drop get <player|uuid>");
                    return true;
                }
                Optional<java.util.UUID> target = resolveTargetUuid(args[3]);
                if (target.isEmpty()) {
                    rconErr(sender, GachaRconResponse.UNKNOWN_PLAYER, "unknown player: " + args[3]);
                    return true;
                }
                StringBuilder sb = new StringBuilder();
                sb.append("pity-drop-get ").append(target.get());
                for (GachaDropPitySource source : GachaDropPitySource.values()) {
                    sb.append(' ')
                            .append(source.name())
                            .append('=')
                            .append(db.getMissStreak(target.get(), source))
                            .append('/')
                            .append(policy.threshold(source));
                }
                rconOk(sender, sb.toString());
                return true;
            }
            case "set" -> {
                if (args.length != 6) {
                    rconErr(sender, GachaRconResponse.INVALID_COUNT, "usage: pity drop set <player|uuid> <SOURCE> <count>");
                    return true;
                }
                GachaDropPitySource source = parseSource(args[4]);
                if (source == null) {
                    rconErr(sender, GachaRconResponse.INVALID_SOURCE, "unknown source: " + args[4]);
                    return true;
                }
                Optional<java.util.UUID> target = resolveTargetUuid(args[3]);
                if (target.isEmpty()) {
                    rconErr(sender, GachaRconResponse.UNKNOWN_PLAYER, "unknown player: " + args[3]);
                    return true;
                }
                int count;
                try {
                    count = Integer.parseInt(args[5]);
                } catch (NumberFormatException ex) {
                    rconErr(sender, GachaRconResponse.INVALID_COUNT, "count is not an integer: " + args[5]);
                    return true;
                }
                if (count < 0) {
                    rconErr(sender, GachaRconResponse.NEGATIVE_COUNT, "count=" + count);
                    return true;
                }
                if (count > 10_000) {
                    rconErr(sender, GachaRconResponse.INVALID_COUNT, "count>10000: " + count);
                    return true;
                }
                if (targetFrozen(db, target.get())) {
                    rconErr(sender, GachaRconResponse.LEDGER_FROZEN, "target has unresolved/frozen ledger state");
                    return true;
                }
                final int setCount = count;
                db.inTransaction(
                        conn -> {
                            GachaLedgerDb.setMissStreakLocked(
                                    conn, target.get(), source, setCount, policy.configGeneration());
                            GachaLedgerDb.insertAdminAuditLocked(
                                    conn, sender.getName(), "pity-drop-set", "drop_pity_counters",
                                    target.get() + "/" + source.name(), "", String.valueOf(setCount),
                                    "rcon");
                            return null;
                        });
                rconOk(sender, "pity-drop-set " + target.get() + " " + source.name() + "=" + count);
                return true;
            }
            case "reset" -> {
                if (args.length != 5) {
                    rconErr(sender, GachaRconResponse.INVALID_SOURCE, "usage: pity drop reset <player|uuid> <SOURCE|ALL>");
                    return true;
                }
                Optional<java.util.UUID> target = resolveTargetUuid(args[3]);
                if (target.isEmpty()) {
                    rconErr(sender, GachaRconResponse.UNKNOWN_PLAYER, "unknown player: " + args[3]);
                    return true;
                }
                boolean allSources = "ALL".equalsIgnoreCase(args[4]);
                List<GachaDropPitySource> sources = new ArrayList<>();
                if (allSources) {
                    sources.addAll(List.of(GachaDropPitySource.values()));
                } else {
                    GachaDropPitySource source = parseSource(args[4]);
                    if (source == null) {
                        rconErr(sender, GachaRconResponse.INVALID_SOURCE, "unknown source: " + args[4]);
                        return true;
                    }
                    sources.add(source);
                }
                if (targetFrozen(db, target.get())) {
                    rconErr(sender, GachaRconResponse.LEDGER_FROZEN,
                            "target has unresolved/frozen ledger state: " + target.get());
                    return true;
                }
                db.inTransaction(
                        conn -> {
                            for (GachaDropPitySource source : sources) {
                                GachaLedgerDb.setMissStreakLocked(
                                        conn, target.get(), source, 0, policy.configGeneration());
                            }
                            GachaLedgerDb.insertAdminAuditLocked(
                                    conn, sender.getName(), "pity-drop-reset", "drop_pity_counters",
                                    target.get() + "/" + args[4].toUpperCase(Locale.ROOT), "", "0",
                                    "rcon");
                            return null;
                        });
                if (allSources) {
                    rconOk(
                            sender,
                            "pity-drop-reset " + target.get()
                                    + " CHEST=0 SILK=0 FISHING=0 CRAZY_MOB=0 SLOT=0");
                } else {
                    rconOk(
                            sender,
                            "pity-drop-reset " + target.get() + " " + sources.get(0).name() + "=0");
                }
                return true;
            }
            default -> {
                rconErr(sender, GachaRconResponse.INVALID_SOURCE, "unknown op: " + op);
                return true;
            }
        }
    }

    /**
     * Target-specified {@code pity set} form: console/RCON in any arity, or a player with exactly
     * {@code pity set <player|uuid> <rarity> <count>} (5 args). The legacy 4-arg player form
     * ({@code pity set <rarity> <count>}) never routes here.
     */
    static boolean isPitySetTargetedForm(CommandSender sender, String[] args) {
        return args != null
                && args.length >= 2
                && "set".equalsIgnoreCase(args[1])
                && (!(sender instanceof Player) || args.length == 5);
    }

    /**
     * {@code /gacha pity set <player|uuid> <rarity> <count>} — same check order and single-TX
     * ledger+audit write as {@code pity drop set}. Returns the strict one-line RCON response.
     * Package-private and ledger/threshold-injected so unit tests can drive it without Bukkit.
     */
    static String executePitySetTargeted(
            boolean admin,
            java.util.function.Supplier<GachaLedgerDb> ledgerSupplier,
            java.util.function.IntSupplier pityThreshold,
            String actorName,
            String[] args) {
        if (!admin) {
            return GachaRconResponse.err(
                    GachaRconResponse.PERMISSION_DENIED, "fugu.gacha.admin required");
        }
        if (args.length != 5) {
            return GachaRconResponse.err(
                    GachaRconResponse.INVALID_COUNT,
                    "usage: pity set <player|uuid> <rarity> <count>");
        }
        Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(args[3]);
        if (rarity.isEmpty() || rarity.get() == GachaTicketItems.Rarity.GOKUJO) {
            return GachaRconResponse.err(
                    GachaRconResponse.INVALID_SOURCE, "unknown rarity: " + args[3]);
        }
        Optional<java.util.UUID> target = resolveTargetUuid(args[2]);
        if (target.isEmpty()) {
            return GachaRconResponse.err(
                    GachaRconResponse.UNKNOWN_PLAYER, "unknown player: " + args[2]);
        }
        int count;
        try {
            count = Integer.parseInt(args[4]);
        } catch (NumberFormatException ex) {
            return GachaRconResponse.err(
                    GachaRconResponse.INVALID_COUNT, "count is not an integer: " + args[4]);
        }
        if (count < 0) {
            return GachaRconResponse.err(GachaRconResponse.NEGATIVE_COUNT, "count=" + count);
        }
        if (count > 10_000) {
            return GachaRconResponse.err(
                    GachaRconResponse.INVALID_COUNT, "count>10000: " + count);
        }
        GachaLedgerDb db = ledgerSupplier.get();
        if (db == null) {
            return GachaRconResponse.err(GachaRconResponse.LEDGER_FROZEN, "ledger unavailable");
        }
        if (targetFrozen(db, target.get())) {
            return GachaRconResponse.err(
                    GachaRconResponse.LEDGER_FROZEN,
                    "target has unresolved/frozen ledger state");
        }
        final int setCount = count;
        final GachaTicketItems.Rarity targetRarity = rarity.get();
        db.inTransaction(
                conn -> {
                    GachaLedgerDb.setUpsideStreakLocked(
                            conn, target.get(), targetRarity.name(), setCount, 0L);
                    GachaLedgerDb.insertAdminAuditLocked(
                            conn, actorName, "pity-set", "gacha_upside_pity",
                            target.get() + "/" + targetRarity.name(), "", String.valueOf(setCount),
                            "rcon");
                    return null;
                });
        return GachaRconResponse.ok(
                "pity-set " + target.get() + " " + targetRarity.name() + "=" + setCount + "/"
                        + pityThreshold.getAsInt());
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!isAdmin(sender)) {
            rconErr(sender, GachaRconResponse.PERMISSION_DENIED, "fugu.gacha.admin required");
            return true;
        }
        if (args.length < 2) {
            rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin payments|casino|ledger ...");
            return true;
        }
        GachaLedgerDb db = ledger();
        if (db == null) {
            rconErr(sender, GachaRconResponse.LEDGER_FROZEN, "ledger unavailable");
            return true;
        }
        String area = args[1].toLowerCase(Locale.ROOT);
        return switch (area) {
            case "payments" -> adminPayments(sender, args, db);
            case "casino" -> adminCasino(sender, args, db);
            case "ledger" -> adminLedger(sender, args, db);
            default -> {
                rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown admin area: " + area);
                yield true;
            }
        };
    }

    private static String joinTail(String[] args, int from) {
        if (args.length <= from) {
            return "";
        }
        return String.join(" ", Arrays.copyOfRange(args, from, args.length)).strip();
    }

    private boolean adminPayments(CommandSender sender, String[] args, GachaLedgerDb db) {
        if (args.length < 3) {
            rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin payments list|resolve-fulfilled|reissue-refund|mark-rejected ...");
            return true;
        }
        String sub = args[2].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> {
                if (args.length < 4) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin payments list <player|uuid>");
                    return true;
                }
                Optional<java.util.UUID> target = resolveTargetUuid(args[3]);
                if (target.isEmpty()) {
                    rconErr(sender, GachaRconResponse.UNKNOWN_PLAYER, "unknown player: " + args[3]);
                    return true;
                }
                List<GachaLedgerDb.PaymentAttemptRow> rows =
                        db.listPaymentAttempts(target.get().toString(), 50);
                StringBuilder ids = new StringBuilder();
                for (GachaLedgerDb.PaymentAttemptRow row : rows) {
                    if (ids.length() > 0) {
                        ids.append(',');
                    }
                    ids.append(row.attemptId());
                }
                rconOk(
                        sender,
                        "payments-list " + target.get() + " count=" + rows.size() + " ids=" + ids);
                return true;
            }
            case "resolve-fulfilled" -> {
                if (args.length < 5) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin payments resolve-fulfilled <attemptId> <coreOpId> <evidence>");
                    return true;
                }
                String evidence = joinTail(args, 5);
                if (evidence.isEmpty()) {
                    rconErr(sender, GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
                    return true;
                }
                String attemptId = args[3];
                String coreOpId = args[4];
                GachaLedgerDb.ResolveFulfilledResult result =
                        db.resolveFulfilledTx(attemptId, coreOpId, sender.getName(), evidence);
                switch (result) {
                    case OK -> rconOk(sender, "payments-resolve-fulfilled " + attemptId);
                    case NOT_FOUND -> rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown attempt: " + attemptId);
                    case BUSINESS_EXISTS -> rconErr(sender, GachaRconResponse.CONTRADICTION_REQUIRES_AUDIT, "business completion exists: " + attemptId);
                    case REFUND_BLOCKED -> rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "refund already started/confirmed: " + attemptId);
                    case CHARGE_MISMATCH -> rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "charge projection mismatch: " + attemptId);
                    case INVALID_STATE -> rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "state is not CHARGE_CONFIRMED_PENDING_FULFILL: " + attemptId);
                }
                return true;
            }
            case "mark-rejected" -> {
                if (args.length < 4) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin payments mark-rejected <attemptId> <evidence>");
                    return true;
                }
                String evidence = joinTail(args, 4);
                if (evidence.isEmpty()) {
                    rconErr(sender, GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
                    return true;
                }
                String attemptId = args[3];
                boolean ok = db.markRejectedTx(attemptId, sender.getName(), evidence);
                if (!ok) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "state/business guard rejected: " + attemptId);
                    return true;
                }
                rconOk(sender, "payments-mark-rejected " + attemptId);
                return true;
            }
            case "reissue-refund" -> {
                if (args.length < 4) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin payments reissue-refund <attemptId> <evidence>");
                    return true;
                }
                String evidence = joinTail(args, 4);
                if (evidence.isEmpty()) {
                    rconErr(sender, GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
                    return true;
                }
                String attemptId = args[3];
                Optional<GachaLedgerDb.PaymentAttemptRow> found = db.getPaymentAttempt(attemptId);
                if (found.isEmpty()) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown attempt: " + attemptId);
                    return true;
                }
                GachaLedgerDb.PaymentAttemptRow row = found.get();
                if (!GachaPaymentPolicy.STATE_CHARGE_CONFIRMED_UNFULFILLED_FROZEN.equals(row.state())
                        && !GachaPaymentPolicy.STATE_CHARGE_CONFIRMED_PENDING_FULFILL.equals(row.state())) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "state=" + row.state());
                    return true;
                }
                List<GachaLedgerDb.RefundHistoryRow> history = db.listRefundHistory(attemptId);
                var guard = GachaPaymentPolicy.evaluateRefundGuard(
                        history, db.listRefundHistoryEvidence(attemptId),
                        db.hasConfirmedRefundEvidence(attemptId), row.refundStatus());
                if (!guard.allowed()) {
                    rconErr(sender, GachaRconResponse.CONTRADICTION_REQUIRES_AUDIT, guard.reason());
                    return true;
                }
                String refundIdem = "gacha-refund:" + UUID.randomUUID();
                String refundHash = GachaPaymentPolicy.refundPayloadHash(
                        refundIdem, row.playerUuid(), row.currencyId(), row.amountMinor(),
                        GachaPaymentPolicy.REASON_REFUND);
                long bootGen = db.currentBootGeneration();
                long seq = db.reserveRefundTx(
                        attemptId, refundIdem, refundHash, findControlEpoch(), bootGen,
                        sender.getName(), evidence);
                if (seq < 0) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "reserve CAS/guard failed state=" + row.state());
                    return true;
                }
                executeRefundReissue(db, row, attemptId, seq, refundIdem, bootGen);
                rconOk(sender, "payments-reissue-refund " + attemptId + " " + refundIdem);
                return true;
            }
            default -> {
                rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown payments subcommand: " + sub);
                return true;
            }
        }
    }

    /**
     * Executes one reserved refund reissue against Core (source reward, unprefixed hash) and
     * records the RESULT evidence append-only. Definitive not-sent returns the attempt to {@code
     * CHARGE_CONFIRMED_UNFULFILLED_FROZEN}; anything unknown freezes as {@code REFUND_UNKNOWN_FROZEN}.
     */
    private void executeRefundReissue(
            GachaLedgerDb db, GachaLedgerDb.PaymentAttemptRow row, String attemptId, long seq,
            String refundIdem, long bootGen) {
        String unknown = GachaPaymentPolicy.STATE_REFUND_UNKNOWN_FROZEN;
        try {
            var currencyRsp = Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            var controlRsp = Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                db.recordRefundResultTx(attemptId, seq, unknown, null, "CORE_UNAVAILABLE", false,
                        "{\"dispatch\":\"core-unavailable\"}", bootGen);
                return;
            }
            var status = controlRsp.getProvider().status();
            if (status.errorCode() != dev.fugu.contracts.error.FuguErrorCode.OK
                    || status.adoptedContext().isEmpty()) {
                db.recordRefundResultTx(attemptId, seq, unknown, null, "CORE_UNAVAILABLE", false,
                        "{\"dispatch\":\"control-inactive\"}", bootGen);
                return;
            }
            var ctx = status.adoptedContext().get();
            var currencyId = new dev.fugu.contracts.ids.CurrencyId(row.currencyId());
            currencyRsp.getProvider()
                    .postSourceRewardAsync(
                            new dev.fugu.api.currency.CurrencyService.PostingRequest(
                                    new dev.fugu.contracts.ids.IdempotencyKey(refundIdem),
                                    new dev.fugu.contracts.ids.PlayerId(row.playerUuid()),
                                    new dev.fugu.contracts.ids.AccountId("system:source"),
                                    dev.fugu.contracts.money.Money.ofMinor(currencyId, row.amountMinor()),
                                    ctx,
                                    GachaPaymentPolicy.REASON_REFUND))
                    .whenComplete(
                            (result, err) -> {
                                String classified =
                                        GachaPaymentPolicy.classifyRefund(
                                                err != null,
                                                result == null || result.errorCode() == null
                                                        ? ""
                                                        : result.errorCode().name(),
                                                result != null && result.replay(),
                                                result == null ? null : result.status().map(Enum::name).orElse(null),
                                                result != null && result.operationId().isPresent());
                                db.recordRefundResultTx(
                                        attemptId, seq, classified,
                                        result == null ? null
                                                : result.operationId()
                                                        .map(dev.fugu.contracts.ids.OperationId::value)
                                                        .orElse(null),
                                        result == null || result.errorCode() == null
                                                ? ""
                                                : result.errorCode().name(),
                                        result != null && result.replay(),
                                        "{\"source\":\"admin-reissue-refund\"}",
                                        bootGen);
                            });
        } catch (RuntimeException ex) {
            Bukkit.getLogger().warning("refund reissue dispatch failed attempt=" + attemptId + ": " + ex.getMessage());
            try {
                db.recordRefundResultTx(attemptId, seq, unknown, null, "DISPATCH_EXCEPTION", false,
                        "{\"exception\":\"" + ex.getClass().getSimpleName() + "\"}", bootGen);
            } catch (RuntimeException ignored) {
                // stays REFUND_PENDING for startup freezing; never auto-retried
            }
        }
    }

    private Long findControlEpoch() {
        try {
            var controlRsp = Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            if (controlRsp != null) {
                var status = controlRsp.getProvider().status();
                if (status.errorCode() == dev.fugu.contracts.error.FuguErrorCode.OK
                        && status.adoptedContext().isPresent()) {
                    return status.adoptedContext().get().controlEpoch();
                }
            }
        } catch (RuntimeException ignored) {
            // best effort: history row keeps null epoch when Core is unavailable
        }
        return null;
    }

    private boolean adminCasino(CommandSender sender, String[] args, GachaLedgerDb db) {
        if (args.length < 3) {
            rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin casino list|release-hold|mark-spin-resolved ...");
            return true;
        }
        String sub = args[2].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> {
                if (args.length < 4) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin casino list <player|uuid>");
                    return true;
                }
                Optional<java.util.UUID> target = resolveTargetUuid(args[3]);
                if (target.isEmpty()) {
                    rconErr(sender, GachaRconResponse.UNKNOWN_PLAYER, "unknown player: " + args[3]);
                    return true;
                }
                rconOk(
                        sender,
                        "casino-list " + target.get()
                                + " spins=" + db.countNonTerminalSlotSpins(target.get())
                                + " holds=" + db.countUnresolvedWagerHolds(target.get()));
                return true;
            }
            case "release-hold" -> {
                if (args.length < 4) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin casino release-hold <reservationId|holdOpId> <evidence>");
                    return true;
                }
                String evidence = joinTail(args, 4);
                if (evidence.isEmpty()) {
                    rconErr(sender, GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
                    return true;
                }
                String key = args[3];
                Optional<GachaLedgerDb.WagerHoldRow> hold =
                        db.getWagerHoldByReservation(key).isPresent()
                                ? db.getWagerHoldByReservation(key)
                                : db.getWagerHoldByOp(key);
                if (hold.isEmpty()) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown hold: " + key);
                    return true;
                }
                String reservationId = hold.get().reservationId();
                boolean ok = db.releaseHoldTx(reservationId, sender.getName(), evidence);
                if (!ok) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "hold/spin guard rejected: " + reservationId);
                    return true;
                }
                rconOk(sender, "casino-release-hold " + reservationId);
                return true;
            }
            case "mark-spin-resolved" -> {
                if (args.length < 4) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin casino mark-spin-resolved <spinId> <evidence>");
                    return true;
                }
                String evidence = joinTail(args, 4);
                if (evidence.isEmpty()) {
                    rconErr(sender, GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
                    return true;
                }
                String spinId = args[3];
                boolean ok = db.markSpinResolvedTx(spinId, sender.getName(), evidence);
                if (!ok) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "spin not frozen: " + spinId);
                    return true;
                }
                rconOk(sender, "casino-mark-spin-resolved " + spinId);
                return true;
            }
            default -> {
                rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown casino subcommand: " + sub);
                return true;
            }
        }
    }

    private boolean adminLedger(CommandSender sender, String[] args, GachaLedgerDb db) {
        if (args.length < 3) {
            rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin ledger resume-delivery|reconcile-unknown|discard-corrupt-session ...");
            return true;
        }
        String sub = args[2].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reconcile-unknown" -> {
                if (args.length < 4) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin ledger reconcile-unknown <deliveryId> <evidence>");
                    return true;
                }
                String evidence = joinTail(args, 4);
                if (evidence.isEmpty()) {
                    rconErr(sender, GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
                    return true;
                }
                String deliveryId = args[3];
                if (db.getDeliveryEntitlement(deliveryId).isEmpty()) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown delivery: " + deliveryId);
                    return true;
                }
                // Evidence-append only: quantities/state are never rewritten here.
                db.appendDeliveryEvidence(deliveryId,
                        "reconcile-unknown by=" + sender.getName() + " note=" + evidence);
                db.insertAdminAudit(sender.getName(), "ledger-reconcile-unknown", "delivery_entitlements",
                        deliveryId, "", "", evidence);
                rconOk(sender, "ledger reconcile-unknown " + deliveryId + " (evidence appended, quantities unchanged)");
                return true;
            }
            case "resume-delivery" -> {
                if (args.length < 5) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "usage: admin ledger resume-delivery <deliveryId> <expectedGen> <evidence>");
                    return true;
                }
                long gen;
                try {
                    gen = Long.parseLong(args[4]);
                } catch (NumberFormatException ex) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "expectedGen is not a number: " + args[4]);
                    return true;
                }
                String evidence = joinTail(args, 5);
                if (evidence.isEmpty()) {
                    rconErr(sender, GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
                    return true;
                }
                String deliveryId = args[3];
                Optional<GachaLedgerDb.DeliveryEntitlementRow> found = db.getDeliveryEntitlement(deliveryId);
                if (found.isEmpty()) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown delivery: " + deliveryId);
                    return true;
                }
                GachaLedgerDb.DeliveryEntitlementRow row = found.get();
                if (row.unknownQty() > 0) {
                    rconErr(sender, GachaRconResponse.LEDGER_FROZEN, "unknown_qty>0 cannot resume");
                    return true;
                }
                // Owner resolution: direct delivery_entitlements.player_uuid first, then the
                // indirect parent linkage (payment / consumption / session / slot spin /
                // PLAYER_DELIVERY parent) for legacy rows with an empty owner column.
                java.util.UUID owner = null;
                if (row.playerUuid() != null && !row.playerUuid().isBlank()) {
                    try {
                        owner = java.util.UUID.fromString(row.playerUuid().trim());
                    } catch (RuntimeException ignored) {
                        owner = null;
                    }
                }
                if (owner == null) {
                    owner = db.resolveDeliveryOwnerUuid(deliveryId).orElse(null);
                }
                if (owner == null || Bukkit.getPlayer(owner) == null) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "delivery owner offline");
                    return true;
                }
                boolean ok = pullService.resumeDeliveryEntitlement(owner, deliveryId, gen, evidence);
                if (!ok) {
                    rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "CAS/gen/state guard failed");
                    return true;
                }
                db.insertAdminAudit(sender.getName(), "ledger-resume-delivery", "delivery_entitlements",
                        deliveryId, row.state(), "DELIVERY_DISPATCHED_VERIFYING", evidence);
                rconOk(sender, "ledger resume-delivery " + deliveryId);
                return true;
            }
            case "discard-corrupt-session" -> {
                sender.sendMessage(
                        executeDiscardCorruptSession(
                                isAdmin(sender),
                                () -> db,
                                uuid ->
                                        pullService != null
                                                && pullService.sessions() != null
                                                && pullService.sessions().isCorruptSession(uuid),
                                () -> {
                                    if (pullService != null && pullService.sessions() != null) {
                                        pullService.sessions().refreshCorruptSessions();
                                    }
                                },
                                sender.getName(),
                                args,
                                Bukkit.getLogger()));
                return true;
            }
            default -> {
                rconErr(sender, GachaRconResponse.INVALID_STATE_OR_CAS, "unknown ledger subcommand: " + sub);
                return true;
            }
        }
    }

    /**
     * {@code /gacha admin ledger discard-corrupt-session <player|uuid> <evidence>} (B-279 A-5,
     * design §3.1, Fix-5): never deletes anything. After the same permission/usage/evidence/
     * target/ledger/corrupt checks, a verified corrupt session is refused with {@code ERR
     * INVALID_STATE_OR_CAS} and the original row plus related ledger rows are preserved
     * untouched. Strict one-line RCON response.
     * Package-private and ledger-injected so unit tests can drive it without Bukkit.
     *
     * <p>Check order: permission -&gt; usage -&gt; {@code ERR EMPTY_EVIDENCE} for a missing/blank
     * evidence note -&gt; target resolution -&gt; ledger availability -&gt; corrupt-session gate
     * (B-02: a session that is not actually corrupt is {@code ERR INVALID_STATE_OR_CAS} and is
     * never deleted; {@code corruptChecker} is the session store's {@code isCorruptSession})
     * -&gt; Fix-5 refusal ({@code ERR INVALID_STATE_OR_CAS corrupt session deletion disabled}),
     * with no DB change and no session-store refresh.
     */
    static String executeDiscardCorruptSession(
            boolean admin,
            java.util.function.Supplier<GachaLedgerDb> ledgerSupplier,
            java.util.function.Predicate<UUID> corruptChecker,
            Runnable refreshAction,
            String actorName,
            String[] args,
            java.util.logging.Logger logger) {
        if (!admin) {
            return GachaRconResponse.err(GachaRconResponse.PERMISSION_DENIED, "fugu.gacha.admin required");
        }
        if (args == null || args.length < 4) {
            return GachaRconResponse.err(
                    GachaRconResponse.INVALID_STATE_OR_CAS,
                    "usage: admin ledger discard-corrupt-session <player|uuid> <evidence>");
        }
        String evidence = joinTail(args, 4);
        if (evidence.isEmpty()) {
            return GachaRconResponse.err(GachaRconResponse.EMPTY_EVIDENCE, "evidence note required");
        }
        Optional<java.util.UUID> target = resolveTargetUuid(args[3]);
        if (target.isEmpty()) {
            return GachaRconResponse.err(GachaRconResponse.UNKNOWN_PLAYER, "unknown player: " + args[3]);
        }
        GachaLedgerDb db = ledgerSupplier == null ? null : ledgerSupplier.get();
        if (db == null) {
            return GachaRconResponse.err(GachaRconResponse.LEDGER_FROZEN, "ledger unavailable");
        }
        // B-02: only a session the store actually failed to rebuild may be discarded; a healthy
        // session (charged / unrevealed) must never be deleted by mistake.
        boolean corrupt;
        try {
            corrupt = corruptChecker != null && corruptChecker.test(target.get());
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        java.util.logging.Level.WARNING,
                        "gacha corrupt-session check failed player=" + target.get(),
                        ex);
            }
            corrupt = false;
        }
        if (!corrupt) {
            return GachaRconResponse.err(
                    GachaRconResponse.INVALID_STATE_OR_CAS, "not a corrupt session: " + target.get());
        }
        // Fix-5 (A-5): even a verified corrupt session is never deleted here. The original row
        // and all related payment/ticket/prize/delivery ledger rows are preserved untouched
        // (no DB write, no session-store refresh); recovery is an offline procedure requiring
        // rights verification and separate approval.
        if (logger != null) {
            logger.warning(
                    "gacha corrupt-session deletion refused (original preserved) player="
                            + target.get()
                            + " actor="
                            + actorName);
        }
        return GachaRconResponse.err(
                GachaRconResponse.INVALID_STATE_OR_CAS,
                "corrupt session deletion disabled: original row and rights preserved");
    }

    private boolean pity(CommandSender sender, String[] args) {
        if (isPitySetTargetedForm(sender, args)) {
            sender.sendMessage(
                    executePitySetTargeted(
                            isAdmin(sender),
                            this::ledger,
                            () -> pullService.pity().threshold(),
                            sender.getName(),
                            args));
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cプレイヤーのみ実行できます");
            return true;
        }
        if (args.length >= 2 && "set".equalsIgnoreCase(args[1])) {
            if (!sender.hasPermission("fugu.gacha.admin")) {
                sender.sendMessage("権限がありません (fugu.gacha.admin)");
                return true;
            }
            if (args.length < 4) {
                sender.sendMessage("/gacha pity set <レア> <回数>");
                return true;
            }
            Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(args[2]);
            if (rarity.isEmpty()) {
                sender.sendMessage("不明なレア: " + args[2]);
                return true;
            }
            int count;
            try {
                count = Integer.parseInt(args[3]);
            } catch (NumberFormatException ex) {
                sender.sendMessage("回数は整数");
                return true;
            }
            pullService.pity().set(player.getUniqueId(), rarity.get(), count);
            sender.sendMessage(
                    "天井 "
                            + GachaJaNames.ticketRarity(rarity.get())
                            + "="
                            + pullService.pity().get(player.getUniqueId(), rarity.get())
                            + " / "
                            + pullService.pity().threshold());
            return true;
        }
        sender.sendMessage(
                "§e天井カウンター§r 上限=" + pullService.pity().threshold() + "（レア別・非共有）");
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                continue;
            }
            int n = pullService.pity().get(player.getUniqueId(), rarity);
            sender.sendMessage(
                    "  " + GachaJaNames.ticketRarity(rarity) + ": " + n + "/" + pullService.pity().threshold());
        }
        return true;
    }

    private boolean ticket(CommandSender sender, String[] args) {
        if (args.length < 2 || !"give".equalsIgnoreCase(args[1])) {
            sender.sendMessage("/gacha ticket give <レア> [枚数] [プレイヤー]");
            return true;
        }
        if (!sender.hasPermission("fugu.gacha.admin")) {
            sender.sendMessage("権限がありません (fugu.gacha.admin)");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("/gacha ticket give <レア> [枚数] [プレイヤー]");
            return true;
        }
        Optional<GachaTicketItems.Rarity> rarity = GachaTicketItems.Rarity.parse(args[2]);
        if (rarity.isEmpty()) {
            sender.sendMessage("不明なレア: " + args[2]);
            return true;
        }
        int amount = 1;
        String targetName = null;
        if (args.length >= 4) {
            try {
                amount = Integer.parseInt(args[3]);
            } catch (NumberFormatException ex) {
                targetName = args[3];
            }
        }
        if (args.length >= 5) {
            targetName = args[4];
        }
        if (amount < 1 || amount > 64) {
            sender.sendMessage("枚数は 1..64");
            return true;
        }
        Player target;
        if (targetName == null) {
            if (!(sender instanceof Player self)) {
                sender.sendMessage("コンソールはプレイヤー指定が必要");
                return true;
            }
            target = self;
        } else {
            target = Bukkit.getPlayerExact(targetName);
            if (target == null) {
                sender.sendMessage("オンラインでない: " + targetName);
                return true;
            }
        }
        pullService.deliverTicket(target, rarity.get(), amount);
        sender.sendMessage(
                "§a"
                        + GachaJaNames.ticketRarity(rarity.get())
                        + "§r×"
                        + amount
                        + " を "
                        + target.getName()
                        + " に付与");
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            return filter(
                    List.of(
                            "pull",
                            "open10",
                            "classic",
                            "odds",
                            "buy",
                            "claim",
                            "resume",
                            "accept",
                            "reroll",
                            "ticket",
                            "pity",
                            "admin",
                            "gokujo",
                            "resourcepack"),
                    args[0]);
        }
        if (args.length == 2
                && ("open10".equalsIgnoreCase(args[0]) || "multi".equalsIgnoreCase(args[0]))) {
            return filter(
                    GachaPullService.RARITY_LADDER.stream()
                            .filter(r -> r != GachaTicketItems.Rarity.GOKUJO)
                            .map(r -> r.name().toLowerCase(Locale.ROOT))
                            .toList(),
                    args[1]);
        }
        if (args.length == 2 && "reroll".equalsIgnoreCase(args[0])) {
            return filter(List.of("full", "item", "enchant", "level", "cancel"), args[1]);
        }
        if (args.length == 2 && "gokujo".equalsIgnoreCase(args[0])) {
            return filter(List.of("list", "fulfill", "odds"), args[1]);
        }
        if (args.length == 3 && "gokujo".equalsIgnoreCase(args[0]) && "list".equalsIgnoreCase(args[1])) {
            return filter(List.of("all"), args[2]);
        }
        if (args.length == 2 && ("resourcepack".equalsIgnoreCase(args[0]) || "pack".equalsIgnoreCase(args[0]))) {
            return filter(List.of("resend", "reload"), args[1]);
        }
        if (args.length == 2 && "ticket".equalsIgnoreCase(args[0])) {
            return filter(List.of("give"), args[1]);
        }
        if (args.length == 2 && "pity".equalsIgnoreCase(args[0])) {
            return filter(List.of("set", "drop"), args[1]);
        }
        if (args.length == 2 && "admin".equalsIgnoreCase(args[0])) {
            return filter(List.of("payments", "casino", "ledger"), args[1]);
        }
        if (args.length == 3 && "admin".equalsIgnoreCase(args[0]) && "ledger".equalsIgnoreCase(args[1])) {
            return filter(
                    List.of("reconcile-unknown", "resume-delivery", "discard-corrupt-session"), args[2]);
        }
        if (args.length == 3 && "pity".equalsIgnoreCase(args[0]) && "drop".equalsIgnoreCase(args[1])) {
            return filter(List.of("get", "set", "reset"), args[2]);
        }
        if (args.length == 3 && "ticket".equalsIgnoreCase(args[0]) && "give".equalsIgnoreCase(args[1])) {
            return filter(
                    Arrays.stream(GachaTicketItems.Rarity.values())
                            .map(r -> r.name().toLowerCase(Locale.ROOT))
                            .toList(),
                    args[2]);
        }
        if (args.length == 3 && "pity".equalsIgnoreCase(args[0]) && "set".equalsIgnoreCase(args[1])) {
            return filter(
                    Arrays.stream(GachaTicketItems.Rarity.values())
                            .map(r -> r.name().toLowerCase(Locale.ROOT))
                            .toList(),
                    args[2]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.startsWith(p)).toList();
    }
}
