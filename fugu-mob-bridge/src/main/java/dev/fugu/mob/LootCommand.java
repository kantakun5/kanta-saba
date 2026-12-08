package dev.fugu.mob;

import dev.fugu.mob.koma.KomaBattleRequest;
import dev.fugu.mob.koma.KomaBattleRules;
import dev.fugu.mob.koma.KomaBattleService;
import dev.fugu.mob.koma.KomaEntry;
import dev.fugu.mob.koma.KomaParticipant;
import dev.fugu.mob.koma.KomaPendingStore;
import dev.fugu.mob.koma.KomaRewardDeliverer;
import dev.fugu.mob.koma.KomaSoftDeps;
import dev.fugu.mob.koma.KomaSourceKind;
import dev.fugu.mob.koma.KomaTier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Player & admin command {@code /loot}: opens active Koma Battle GUIs, claims pending rewards,
 * and provides OP/console test triggers ({@code demo}, {@code spawnpack}, {@code givegear}).
 */
public final class LootCommand implements CommandExecutor, TabCompleter {
    private static final String ADMIN_PERM = "fugumob.loot.admin";

    private final MobBridgeConfig config;
    private final KomaBattleService komaService;
    private final KomaPendingStore pendingStore;
    private final KomaRewardDeliverer deliverer;
    private final CrazyPackSpawner packSpawner;

    public LootCommand(
            MobBridgeConfig config,
            KomaBattleService komaService,
            KomaPendingStore pendingStore,
            KomaRewardDeliverer deliverer,
            CrazyPackSpawner packSpawner) {
        this.config = config;
        this.komaService = komaService;
        this.pendingStore = pendingStore;
        this.deliverer = deliverer;
        this.packSpawner = packSpawner;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (args.length == 0) {
            return handleOpenOrClaim(sender);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "classic" -> handleOpenOrClaim(sender, true);
            case "status" -> handleStatus(sender);
            case "claim" -> handleClaim(sender);
            case "demo" -> handleDemo(sender, args);
            case "spawnpack" -> handleSpawnPack(sender, args);
            case "givegear" -> handleGiveGear(sender, args);
            default -> {
                sendHelp(sender);
                yield true;
            }
        };
    }

    private boolean handleOpenOrClaim(CommandSender sender) {
        return handleOpenOrClaim(sender, false);
    }

    private boolean handleOpenOrClaim(CommandSender sender, boolean forceClassic) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§e[Loot] §7進行中セッション数: §f" + komaService.activeSessionCount());
            sendHelp(sender);
            return true;
        }
        boolean opened =
                forceClassic
                        ? komaService.openClassicForPlayer(player)
                        : komaService.openForPlayer(player);
        if (opened) {
            return true;
        }
        int pending = pendingStore.pendingCount(player.getUniqueId());
        if (pending > 0) {
            int claimed = pendingStore.deliver(player);
            int remain = pendingStore.pendingCount(player.getUniqueId());
            player.sendMessage("§a✔ 保留アイテムを §f" + claimed + "件 §a受け取りました！（残り " + remain + "件）");
            return true;
        }
        player.sendMessage("§7現在参加中のコマバトルや未受取報酬はありません。");
        return true;
    }

    private boolean handleStatus(CommandSender sender) {
        int active = komaService.activeSessionCount();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(
                    "§e[Loot] §7アクティブなコマバトル: §f"
                            + active
                            + " §8(activeSessionCount="
                            + active
                            + ")");
            return true;
        }
        sender.sendMessage(komaService.statusSummary(player.getUniqueId()) + " §8(activeSessionCount=" + active + ")");
        int pending = pendingStore.pendingCount(player.getUniqueId());
        sender.sendMessage("§7未受取保留報酬: §f" + pending + "件" + (pending > 0 ? " §e(/loot claim)" : ""));
        return true;
    }

    private boolean handleClaim(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cこのサブコマンドはプレイヤー専用です。");
            return true;
        }
        int before = pendingStore.pendingCount(player.getUniqueId());
        if (before == 0) {
            player.sendMessage("§7未受取のコマバトル報酬はありません。");
            return true;
        }
        int delivered = pendingStore.deliver(player);
        int remain = pendingStore.pendingCount(player.getUniqueId());
        if (delivered > 0) {
            player.sendMessage("§a✔ 保留アイテム §f" + delivered + "件 §aを受け取りました！（残り " + remain + "件）");
        } else {
            player.sendMessage("§cインベントリの空きが足りません（残り " + remain + "件）");
        }
        return true;
    }

    private boolean handleDemo(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERM)) {
            sender.sendMessage("§c権限がありません (" + ADMIN_PERM + ")");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("§c使い方: /loot demo <hunt|pack|rgb> [fast] [player1...] [rival]");
            return true;
        }
        String mode = args[1].toLowerCase(Locale.ROOT);
        if (!mode.equals("hunt") && !mode.equals("pack") && !mode.equals("rgb")) {
            sender.sendMessage("§cモードは hunt / pack / rgb のいずれかを指定してください。");
            return true;
        }
        int idx = 2;
        boolean fast = false;
        if (idx < args.length && "fast".equalsIgnoreCase(args[idx])) {
            fast = true;
            idx++;
        }
        boolean withRival = false;
        List<Player> targets = new ArrayList<>();
        for (int i = idx; i < args.length; i++) {
            if ("rival".equalsIgnoreCase(args[i])) {
                withRival = true;
                continue;
            }
            Player p = Bukkit.getPlayerExact(args[i]);
            if (p != null && p.isOnline() && !targets.contains(p)) {
                targets.add(p);
            } else {
                sender.sendMessage("§cプレイヤーが見つかりません: " + args[i]);
            }
        }
        if (targets.isEmpty() && sender instanceof Player self) {
            targets.add(self);
        }
        if (targets.isEmpty()) {
            sender.sendMessage("§c対象プレイヤーを指定してください（オンラインプレイヤー）。");
            return true;
        }

        List<KomaParticipant> participants = new ArrayList<>(targets.size() + (withRival ? 1 : 0));
        for (int i = 0; i < targets.size(); i++) {
            Player p = targets.get(i);
            boolean mvp = i == 0 && "hunt".equals(mode) && (targets.size() >= 2 || withRival);
            participants.add(
                    new KomaParticipant(
                            p.getUniqueId(), p.getName(), mvp ? 1.25 : 1.0, mvp ? "MVP" : null));
        }
        if (withRival) {
            participants.add(
                    new KomaParticipant(
                            KomaBattleRules.DEMO_RIVAL_UUID, "ライバルコマ", 1.0, "支援MVP"));
        }
        boolean soloDraft = participants.size() == 1;
        List<KomaEntry> entries = buildDemoEntries(mode, participants.size(), soloDraft);
        MobBridgeConfig.KomaBattleConfig kb = config.komaBattle();
        int selectSec = fast ? 5 : kb.selectSeconds();
        int reselectSec = fast ? 4 : kb.reselectSeconds();
        String title =
                switch (mode) {
                    case "hunt" -> "§6§l[DEMO] 協力ハント報酬";
                    case "pack" -> "§6§l[DEMO] イカれパック報酬";
                    default -> "§d§l[DEMO] RGB 神域報酬";
                };
        String id =
                komaService.startBattle(
                        new KomaBattleRequest(
                                "demo:" + mode + ":" + UUID.randomUUID().toString().substring(0, 8),
                                title,
                                KomaSourceKind.DEMO,
                                participants,
                                entries,
                                10,
                                selectSec,
                                reselectSec,
                                kb.consolationCoins(),
                                kb.consolationProofs(),
                                soloDraft));
        sender.sendMessage("§a✔ デモコマバトルを起動しました (id=" + id + ", 人数=" + participants.size() + ", fast=" + fast + ")");
        return true;
    }

    private boolean handleSpawnPack(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERM)) {
            sender.sendMessage("§c権限がありません (" + ADMIN_PERM + ")");
            return true;
        }
        int size = 2;
        Player target = sender instanceof Player p ? p : null;
        if (args.length >= 2) {
            try {
                size = Math.max(1, Math.min(7, Integer.parseInt(args[1])));
                if (args.length >= 3) {
                    target = Bukkit.getPlayerExact(args[2]);
                }
            } catch (NumberFormatException ex) {
                target = Bukkit.getPlayerExact(args[1]);
            }
        }
        if (target == null || !target.isOnline()) {
            sender.sendMessage("§c対象プレイヤーがオンラインではありません。使い方: /loot spawnpack [size] [playerName]");
            return true;
        }
        String packId = packSpawner.spawnPackNear(target, size);
        if (packId == null) {
            sender.sendMessage("§cパックの召喚に失敗しました。");
            return true;
        }
        sender.sendMessage("§a✔ イカれパック (" + size + "体, id=" + packId + ") を §f" + target.getName() + " §a付近に召喚しました。");
        return true;
    }

    private boolean handleGiveGear(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERM)) {
            sender.sendMessage("§c権限がありません (" + ADMIN_PERM + ")");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("§c使い方: /loot givegear <single|pack_boss|hunt_boss|rgb_mythic> [playerName] [bossTheme]");
            return true;
        }
        CrazyGearCatalog.Tier tier;
        try {
            tier = CrazyGearCatalog.Tier.valueOf(args[1].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            sender.sendMessage("§cティアは single / pack_boss / hunt_boss / rgb_mythic のいずれかを指定してください。");
            return true;
        }
        Player target = sender instanceof Player p ? p : null;
        String bossTheme = null;
        if (args.length >= 3) {
            Player resolved = Bukkit.getPlayerExact(args[2]);
            if (resolved != null) {
                target = resolved;
                if (args.length >= 4) {
                    bossTheme = args[3];
                }
            } else if (sender instanceof Player
                    && args.length == 3
                    && isKnownBossTheme(args[2])) {
                bossTheme = args[2];
            } else {
                sender.sendMessage("§cプレイヤーが見つかりません: " + args[2]);
                return true;
            }
        }
        if (target == null || !target.isOnline()) {
            sender.sendMessage("§c対象プレイヤーがオンラインではありません。");
            return true;
        }
        ItemStack gear = CrazyGearCatalog.rollGear(tier, bossTheme, ThreadLocalRandom.current());
        boolean pending =
                deliverer.deliverItemOrPending(
                        target,
                        target.getUniqueId(),
                        "givegear:" + UUID.randomUUID().toString().substring(0, 8),
                        tier.name(),
                        gear);
        sender.sendMessage(
                "§a✔ 専用イカれ装備 (" + tier.name() + ") を §f" + target.getName() + " §aへ付与しました"
                        + (pending ? " §e(保留配送)" : ""));
        return true;
    }

    private static List<KomaEntry> buildDemoEntries(
            String mode, int participantCount, boolean soloDraft) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        if ("pack".equals(mode)) {
            return CrazyMobDropListener.buildPackEntries(participantCount, soloDraft, rng);
        }
        if ("rgb".equals(mode)) {
            return RainbowMobDrop.buildRgbEntries(participantCount, soloDraft, rng);
        }
        int count = soloDraft ? 3 : Math.max(1, participantCount);
        List<KomaEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            KomaTier tier =
                    i == 0 ? KomaTier.GRAND : i == 1 ? KomaTier.MEDIUM : KomaTier.SMALL;
            if (tier == KomaTier.GRAND) {
                String[] demoThemes = {"nikillum", "chogath", "ignis_rex", "glacies_mech"};
                ItemStack gear =
                        CrazyGearCatalog.rollGear(
                                CrazyGearCatalog.Tier.HUNT_BOSS,
                                demoThemes[rng.nextInt(demoThemes.length)],
                                rng);
                entries.add(
                        new KomaEntry(
                                "demo_hunt_" + i,
                                KomaTier.GRAND,
                                "§6§lボス専用イカれ装備",
                                gear,
                                gear,
                                350,
                                2,
                                "LEGENDARY",
                                1,
                                0,
                                false,
                                List.of("§7[DEMO] ハントボス大当たり枠")));
            } else if (tier == KomaTier.MEDIUM) {
                ItemStack potion = KomaSoftDeps.createRandomExtremePotion(rng, 2);
                ItemStack icon =
                        potion != null ? potion : KomaSoftDeps.createGachaTicket("EPIC", 1);
                entries.add(
                        new KomaEntry(
                                "demo_hunt_" + i,
                                KomaTier.MEDIUM,
                                "§d§lEPIC チケット + 極端ポーション",
                                icon,
                                potion,
                                150,
                                1,
                                "EPIC",
                                1,
                                0,
                                false,
                                List.of("§7[DEMO] ハント中当たり枠")));
            } else {
                ItemStack icon = KomaSoftDeps.createGachaTicket("RARE", 1);
                if (icon == null) {
                    icon = new ItemStack(Material.GOLDEN_APPLE, 3);
                }
                entries.add(
                        new KomaEntry(
                                "demo_hunt_" + i,
                                KomaTier.SMALL,
                                "§bRARE チケット + 狩人の証",
                                icon,
                                null,
                                100,
                                1,
                                "RARE",
                                1,
                                0,
                                false,
                                List.of("§7[DEMO] ハント小当たり枠")));
            }
        }
        return entries;
    }

    private static void sendHelp(CommandSender sender) {
        sender.sendMessage("§6=== /loot コマンド ===");
        sender.sendMessage("§e/loot §7— 参加中のコマバトルUIを開く／保留受取");
        sender.sendMessage("§e/loot classic §7— 従来版54枠チェストGUIでコマバトルを開く");
        sender.sendMessage("§e/loot status §7— 進行状況と保留件数を確認");
        sender.sendMessage("§e/loot claim §7— 未受取の報酬アイテムを受け取る");
        if (sender.hasPermission(ADMIN_PERM)) {
            sender.sendMessage("§c/loot demo <hunt|pack|rgb> [fast] [player...] [rival] §7— デモ起動");
            sender.sendMessage("§c/loot spawnpack [size] [player] §7— 追跡パック召喚");
            sender.sendMessage("§c/loot givegear <tier> [player] [theme] §7— 専用装備付与");
        }
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("classic", "status", "claim"));
            if (sender.hasPermission(ADMIN_PERM)) {
                subs.add("demo");
                subs.add("spawnpack");
                subs.add("givegear");
            }
            return filterPrefix(subs, args[0]);
        }
        if (!sender.hasPermission(ADMIN_PERM)) {
            return List.of();
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("demo".equals(sub)) {
            if (args.length == 2) {
                return filterPrefix(List.of("hunt", "pack", "rgb"), args[1]);
            }
            if (args.length == 3) {
                List<String> opts = new ArrayList<>();
                opts.add("fast");
                opts.add("rival");
                for (Player p : Bukkit.getOnlinePlayers()) {
                    opts.add(p.getName());
                }
                return filterPrefix(opts, args[2]);
            }
            List<String> opts = new ArrayList<>(onlinePlayerNames(args[args.length - 1]));
            if ("rival".startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))) {
                opts.add("rival");
            }
            return opts;
        }
        if ("spawnpack".equals(sub)) {
            if (args.length == 2) {
                return filterPrefix(List.of("2", "4", "7"), args[1]);
            }
            if (args.length == 3) {
                return onlinePlayerNames(args[2]);
            }
        }
        if ("givegear".equals(sub)) {
            if (args.length == 2) {
                return filterPrefix(
                        List.of("single", "pack_boss", "hunt_boss", "rgb_mythic"), args[1]);
            }
            if (args.length == 3) {
                return onlinePlayerNames(args[2]);
            }
            if (args.length == 4) {
                return filterPrefix(
                        List.of("nikillum", "chogath", "ignis_rex", "glacies_mech"), args[3]);
            }
        }
        return List.of();
    }

    private static boolean isKnownBossTheme(String arg) {
        if (arg == null) {
            return false;
        }
        String lower = arg.trim().toLowerCase(Locale.ROOT);
        return lower.equals("chogath")
                || lower.equals("nikillum")
                || lower.equals("ignis_rex")
                || lower.equals("ignis")
                || lower.equals("glacies_mech")
                || lower.equals("glacies");
    }

    private static List<String> onlinePlayerNames(String prefix) {
        List<String> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            out.add(p.getName());
        }
        return filterPrefix(out, prefix);
    }

    private static List<String> filterPrefix(List<String> options, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String opt : options) {
            if (opt.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(opt);
            }
        }
        return out;
    }
}
