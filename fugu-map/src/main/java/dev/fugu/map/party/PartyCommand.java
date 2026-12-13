package dev.fugu.map.party;

import dev.fugu.api.party.PartyService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * {@code /party} command (B-242b): generic exploratory party (max 8) with
 * {@code create|invite|accept|decline|leave|kick|transfer|disband|info|help}.
 *
 * <p>Kick/transfer accept a member name (including offline members, resolved from the
 * persisted party snapshot) or a UUID, so offline members can be removed by the leader.
 * This party is independent from the 4-player {@code /raid party}. All output uses literal
 * {@link Component#text(String)} components only — never legacy color-coded strings — so
 * player-controlled names containing {@code §} are rendered as plain text.
 */
public final class PartyCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of(
            "create", "invite", "accept", "decline", "leave",
            "kick", "transfer", "disband", "info", "help");

    private final FuguPartyManager partyManager;
    private final Function<UUID, Player> onlinePlayerByUuid;

    public PartyCommand(FuguPartyManager partyManager) {
        this(partyManager, PartyCommand::bukkitOnlinePlayer);
    }

    /** Test/coordination constructor with an injectable online-player lookup. */
    PartyCommand(FuguPartyManager partyManager, Function<UUID, Player> onlinePlayerByUuid) {
        this.partyManager = Objects.requireNonNull(partyManager, "partyManager");
        this.onlinePlayerByUuid = Objects.requireNonNull(onlinePlayerByUuid, "onlinePlayerByUuid");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        if ("help".equals(sub)) {
            sendHelp(sender);
            return true;
        }
        if (!(sender instanceof Player player)) {
            send(sender, "このコマンドはプレイヤーのみ使用できます。");
            return true;
        }
        UUID selfUuid = player.getUniqueId();
        String selfName = player.getName();
        switch (sub) {
            case "create" -> {
                var result = partyManager.createParty(selfUuid, selfName);
                sendResult(sender, result, "探索パーティ(最大8人)を作成しました。");
            }
            case "invite" -> handleInvite(sender, player, args);
            case "accept" -> handleAccept(sender, player, args);
            case "decline" -> handleDecline(sender, player, args);
            case "leave" -> {
                var result = partyManager.leave(selfUuid);
                sendResult(sender, result, "パーティを脱退しました。");
            }
            case "kick" -> handleKick(sender, player, args);
            case "transfer" -> handleTransfer(sender, player, args);
            case "disband" -> {
                var result = partyManager.disband(selfUuid);
                sendResult(sender, result, "パーティを解散しました。");
            }
            case "info" -> handleInfo(sender, player);
            default -> {
                send(sender, "不明なサブコマンドです: " + sub);
                sendHelp(sender);
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filterByPrefix(SUBCOMMANDS, args[0]);
        }
        if (args.length != 2 || !(sender instanceof Player player)) {
            return List.of();
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "invite" -> filterByPrefix(onlinePlayerNames(), args[1]);
            case "kick", "transfer" -> filterByPrefix(otherMemberNames(player), args[1]);
            case "accept", "decline" -> filterByPrefix(inviterNames(player), args[1]);
            default -> List.of();
        };
    }

    private void handleInvite(CommandSender sender, Player player, String[] args) {
        if (args.length < 2) {
            send(sender, "使い方: /party invite <プレイヤー名>");
            return;
        }
        Optional<UUID> target = resolveUuid(args[1]);
        if (target.isEmpty()) {
            send(sender, "プレイヤーが見つかりません: " + args[1]);
            return;
        }
        var result = partyManager.invite(
                player.getUniqueId(), target.get(), System.currentTimeMillis());
        sendResult(sender, result, args[1] + "さんを招待しました(60秒有効)。");
        if (result.status() == PartyService.PartyActionStatus.OK) {
            Player targetPlayer = onlinePlayerByUuid.apply(target.get());
            if (targetPlayer != null) {
                targetPlayer.sendMessage(Component.text(
                        player.getName() + "さんから探索パーティ(最大8人)へ招待されました。"
                                + "参加するには /party accept " + player.getName()
                                + " と入力してください（60秒有効）。"));
            }
        }
    }

    private void handleAccept(CommandSender sender, Player player, String[] args) {
        Optional<UUID> inviterFilter = resolveInviterFilter(sender, args);
        if (inviterFilter == null) {
            return;
        }
        var result = partyManager.acceptInvite(
                player.getUniqueId(), player.getName(), inviterFilter, System.currentTimeMillis());
        sendResult(sender, result, "パーティに参加しました。");
    }

    private void handleDecline(CommandSender sender, Player player, String[] args) {
        Optional<UUID> inviterFilter = resolveInviterFilter(sender, args);
        if (inviterFilter == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        boolean hasInvite = partyManager.invitesFor(player.getUniqueId(), nowMs).stream()
                .anyMatch(invite -> inviterFilter.isEmpty()
                        || inviterFilter.get().equals(invite.inviterUuid()));
        if (!hasInvite) {
            send(sender, "有効な招待はありません。");
            return;
        }
        // Invites are explicit opt-in: declining simply means not accepting; any pending
        // invite expires automatically after 60 seconds.
        send(sender, "招待を辞退しました（招待は60秒で失効します）。");
    }

    /** Returns the inviter filter, or {@code null} when an argument was given but unresolvable (error already sent). */
    private Optional<UUID> resolveInviterFilter(CommandSender sender, String[] args) {
        if (args.length < 2) {
            return Optional.empty();
        }
        Optional<UUID> resolved = resolveUuid(args[1]);
        if (resolved.isEmpty()) {
            send(sender, "招待者が見つかりません: " + args[1]);
            return null;
        }
        return resolved;
    }

    private void handleKick(CommandSender sender, Player player, String[] args) {
        if (args.length < 2) {
            send(sender, "使い方: /party kick <名前|UUID> (オフラインのメンバーも指定できます)");
            return;
        }
        Optional<UUID> target = resolveMemberUuid(player.getUniqueId(), args[1]);
        if (target.isEmpty()) {
            send(sender, "パーティメンバーが見つかりません: " + args[1]);
            return;
        }
        var result = partyManager.kick(player.getUniqueId(), target.get());
        sendResult(sender, result, "メンバーをキックしました。");
    }

    private void handleTransfer(CommandSender sender, Player player, String[] args) {
        if (args.length < 2) {
            send(sender, "使い方: /party transfer <名前|UUID>");
            return;
        }
        Optional<UUID> target = resolveMemberUuid(player.getUniqueId(), args[1]);
        if (target.isEmpty()) {
            send(sender, "パーティメンバーが見つかりません: " + args[1]);
            return;
        }
        var result = partyManager.transferLeader(player.getUniqueId(), target.get());
        sendResult(sender, result, "リーダーを譲渡しました。");
    }

    private void handleInfo(CommandSender sender, Player player) {
        Optional<PartyService.PartySnapshot> snapshot = partyManager.findPartyByMember(player.getUniqueId());
        if (snapshot.isEmpty()) {
            send(sender, "パーティに所属していません。/party create で探索パーティ(最大8人)を作成できます。");
            return;
        }
        var party = snapshot.get();
        send(sender, "探索パーティ(最大8人) メンバー " + party.members().size() + "人:");
        for (PartyService.PartyMember member : party.members()) {
            String mark = member.playerUuid().equals(party.leaderUuid()) ? " [リーダー]" : "";
            send(sender, "・" + member.lastKnownName() + mark);
        }
    }

    private void sendHelp(CommandSender sender) {
        send(sender, "探索パーティ(最大8人) コマンド (既存の4人制 /raid party とは独立しています):");
        send(sender, "/party create - 探索パーティを作成");
        send(sender, "/party invite <プレイヤー名> - 招待 (60秒有効、リーダーのみ)");
        send(sender, "/party accept [招待者名] - 招待を承諾");
        send(sender, "/party decline [招待者名] - 招待を辞退");
        send(sender, "/party leave - 脱退 (リーダーは最古参へ自動譲渡)");
        send(sender, "/party kick <名前|UUID> - キック (オフラインのメンバーも可、リーダーのみ)");
        send(sender, "/party transfer <名前|UUID> - リーダー譲渡 (リーダーのみ)");
        send(sender, "/party disband - 解散 (リーダーのみ)");
        send(sender, "/party info - メンバー一覧");
        send(sender, "/party help - このヘルプ");
    }

    private void sendResult(CommandSender sender, PartyService.PartyActionResult result, String okMessage) {
        if (result.status() == PartyService.PartyActionStatus.OK) {
            send(sender, okMessage);
        } else {
            send(sender, "エラー: " + describeFailure(result));
        }
    }

    private static void send(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text));
    }

    private static String describeFailure(PartyService.PartyActionResult result) {
        String detail = result.message() == null || result.message().isBlank() ? "" : " (" + result.message() + ")";
        return switch (result.status()) {
            case NOT_IN_PARTY -> "パーティに所属していません。" + detail;
            case ALREADY_IN_PARTY -> "すでにパーティに所属しています。" + detail;
            case NOT_LEADER -> "リーダーのみ実行できます。" + detail;
            case PARTY_FULL -> "パーティは最大8人で満員です。" + detail;
            case TARGET_ALREADY_IN_PARTY -> "そのプレイヤーはすでに別のパーティに所属しています。" + detail;
            case INVITE_NOT_FOUND -> "有効な招待が見つかりません。" + detail;
            case INVITE_EXPIRED -> "招待の有効期限(60秒)が切れています。" + detail;
            case TARGET_NOT_MEMBER -> "そのプレイヤーはパーティメンバーではありません。" + detail;
            case INVALID_ARGUMENT -> "引数が不正です。" + detail;
            case OK -> result.message();
        };
    }

    // ---- tab-completion helpers ----

    private static List<String> filterByPrefix(List<String> candidates, String prefix) {
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(needle)) {
                out.add(candidate);
            }
        }
        return out;
    }

    private List<String> otherMemberNames(Player player) {
        Optional<PartyService.PartySnapshot> own = partyManager.findPartyByMember(player.getUniqueId());
        if (own.isEmpty()) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (PartyService.PartyMember member : own.get().members()) {
            if (!member.playerUuid().equals(player.getUniqueId())) {
                names.add(member.lastKnownName());
            }
        }
        return names;
    }

    private List<String> inviterNames(Player player) {
        long nowMs = System.currentTimeMillis();
        List<String> names = new ArrayList<>();
        for (PartyService.PartyInvite invite : partyManager.invitesFor(player.getUniqueId(), nowMs)) {
            String name = memberName(invite.inviterUuid());
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        return names;
    }

    private String memberName(UUID uuid) {
        for (PartyService.PartySnapshot party : partyManager.allParties()) {
            for (PartyService.PartyMember member : party.members()) {
                if (member.playerUuid().equals(uuid)) {
                    return member.lastKnownName();
                }
            }
        }
        return uuid.toString();
    }

    private static List<String> onlinePlayerNames() {
        try {
            if (Bukkit.getServer() == null) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
                names.add(online.getName());
            }
            return names;
        } catch (RuntimeException | LinkageError e) {
            return List.of();
        }
    }

    private static Player bukkitOnlinePlayer(UUID uuid) {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getPlayer(uuid);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    // ---- target resolution helpers ----

    /**
     * Resolves a kick/transfer target inside the sender's own party first (so offline
     * members match by their persisted last-known name), then by raw UUID.
     */
    private Optional<UUID> resolveMemberUuid(UUID selfUuid, String arg) {
        Optional<PartyService.PartySnapshot> own = partyManager.findPartyByMember(selfUuid);
        if (own.isPresent()) {
            for (PartyService.PartyMember member : own.get().members()) {
                if (member.lastKnownName().equalsIgnoreCase(arg)
                        || member.playerUuid().toString().equalsIgnoreCase(arg)) {
                    return Optional.of(member.playerUuid());
                }
            }
        }
        return parseUuid(arg);
    }

    /** Resolves a player reference: UUID, party-member name, then online player by name. */
    private Optional<UUID> resolveUuid(String arg) {
        Optional<UUID> parsed = parseUuid(arg);
        if (parsed.isPresent()) {
            return parsed;
        }
        for (PartyService.PartySnapshot party : partyManager.allParties()) {
            for (PartyService.PartyMember member : party.members()) {
                if (member.lastKnownName().equalsIgnoreCase(arg)) {
                    return Optional.of(member.playerUuid());
                }
            }
        }
        return onlinePlayerUuid(arg);
    }

    private static Optional<UUID> parseUuid(String arg) {
        try {
            return Optional.of(UUID.fromString(arg.trim()));
        } catch (IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    private static Optional<UUID> onlinePlayerUuid(String name) {
        try {
            if (Bukkit.getServer() == null) {
                return Optional.empty();
            }
            Player online = Bukkit.getPlayerExact(name);
            return online == null ? Optional.empty() : Optional.of(online.getUniqueId());
        } catch (RuntimeException | LinkageError e) {
            return Optional.empty();
        }
    }
}
