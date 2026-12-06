package dev.fugu.discord.hub.chat;

import dev.fugu.discord.hub.HubTexts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /emoji search <query> | /emoji list [page] */ 
public final class EmojiCommand implements CommandExecutor, TabCompleter {
    public static final int PAGE_SIZE = 15;

    private final EmojiCatalog catalog;
    private final Function<UUID, Set<String>> memberRolesLookup;
    private final Predicate<UUID> isLinkedLookup;

    public EmojiCommand(EmojiCatalog catalog) {
        this(catalog, uuid -> Set.of(), uuid -> false);
    }

    public EmojiCommand(
            EmojiCatalog catalog,
            Function<UUID, Set<String>> memberRolesLookup,
            Predicate<UUID> isLinkedLookup) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.memberRolesLookup =
                memberRolesLookup == null ? uuid -> Set.of() : memberRolesLookup;
        this.isLinkedLookup = isLinkedLookup == null ? uuid -> false : isLinkedLookup;
    }

    @Override
    public boolean onCommand(
            CommandSender sender, Command command, String label, String[] args) {
        Set<String> roles = Set.of();
        boolean linked = false;
        if (sender instanceof Player player) {
            UUID id = player.getUniqueId();
            Set<String> resolved = memberRolesLookup.apply(id);
            roles = resolved == null ? Set.of() : resolved;
            linked = isLinkedLookup.test(id);
        }

        if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
            int page = 1;
            if (args.length >= 2) {
                try {
                    page = Integer.parseInt(args[1]);
                } catch (NumberFormatException ex) {
                    sender.sendMessage(Component.text("ページ番号は1以上の数字で指定してください", NamedTextColor.RED));
                    return true;
                }
                if (page < 1) {
                    sender.sendMessage(Component.text("ページ番号は1以上の数字で指定してください", NamedTextColor.RED));
                    return true;
                }
            }
            sendList(sender, roles, linked, page);
            return true;
        }

        if (args[0].equalsIgnoreCase("search")) {
            if (args.length < 2) {
                sender.sendMessage(Component.text("使い方: /emoji search <検索語>", NamedTextColor.GRAY));
                return true;
            }
            String query = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).strip();
            sendSearch(sender, query, roles, linked);
            return true;
        }

        sender.sendMessage(Component.text(HubTexts.EMOJI_USAGE, NamedTextColor.GRAY));
        return true;
    }

    private void sendList(
            CommandSender sender, Set<String> roles, boolean linked, int page) {
        List<EmojiCatalog.Entry> usable = catalog.search("", roles, linked, Integer.MAX_VALUE);
        if (usable.isEmpty()) {
            sender.sendMessage(Component.text(HubTexts.EMOJI_EMPTY, NamedTextColor.GRAY));
            return;
        }
        int totalPages = Math.max(1, (usable.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int clampedPage = Math.min(page, totalPages);
        int start = (clampedPage - 1) * PAGE_SIZE;
        int end = Math.min(usable.size(), start + PAGE_SIZE);
        sender.sendMessage(
                Component.text(
                        "サーバー絵文字一覧 (" + clampedPage + "/" + totalPages + "ページ・全" + usable.size() + "件)",
                        NamedTextColor.GOLD));
        sendEntries(sender, usable.subList(start, end));
    }

    private void sendSearch(
            CommandSender sender, String query, Set<String> roles, boolean linked) {
        List<EmojiCatalog.Entry> matches = catalog.search(query, roles, linked, PAGE_SIZE);
        if (matches.isEmpty()) {
            sender.sendMessage(Component.text(HubTexts.EMOJI_NO_MATCH, NamedTextColor.GRAY));
            return;
        }
        sender.sendMessage(
                Component.text(
                        "検索結果 (" + matches.size() + "件): " + query,
                        NamedTextColor.GOLD));
        sendEntries(sender, matches);
    }

    private static void sendEntries(CommandSender sender, List<EmojiCatalog.Entry> entries) {
        TextComponent.Builder line = Component.text();
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                line.append(Component.text(" ", NamedTextColor.DARK_GRAY));
            }
            EmojiCatalog.Entry entry = entries.get(i);
            String token = ":" + entry.alias() + ":";
            String hover =
                    "名前: " + entry.name() + "\n種別: " + (entry.animated() ? "アニメ" : "静止画") + "\nクリックで入力欄に挿入";
            line.append(
                    Component.text(token, NamedTextColor.AQUA)
                            .clickEvent(ClickEvent.suggestCommand(token))
                            .hoverEvent(HoverEvent.showText(Component.text(hover))));
        }
        sender.sendMessage(line.build());
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> subs = new ArrayList<>(2);
            if ("list".startsWith(prefix)) {
                subs.add("list");
            }
            if ("search".startsWith(prefix)) {
                subs.add("search");
            }
            return subs;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("search")) {
            Set<String> roles = Set.of();
            boolean linked = false;
            if (sender instanceof Player player) {
                UUID id = player.getUniqueId();
                Set<String> resolved = memberRolesLookup.apply(id);
                roles = resolved == null ? Set.of() : resolved;
                linked = isLinkedLookup.test(id);
            }
            List<EmojiCatalog.Entry> found = catalog.search(args[1], roles, linked, PAGE_SIZE);
            List<String> suggestions = new ArrayList<>(found.size());
            for (EmojiCatalog.Entry entry : found) {
                suggestions.add(entry.alias());
            }
            return suggestions;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("list")) {
            return List.of("1");
        }
        return List.of();
    }
}
