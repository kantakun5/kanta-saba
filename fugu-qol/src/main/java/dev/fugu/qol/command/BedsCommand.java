package dev.fugu.qol.command;

import dev.fugu.qol.store.PlayerBedStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * {@code /beds} command layer (B-243a Wave 2b, §3.2): the caller's own bed history, newest first
 * ({@code bed_gen DESC}, capped at {@link PlayerBedStore#MAX_BEDS} by the store). Reads and
 * deletes are async writer-thread calls; {@code clear} requires an explicit {@code confirm}
 * second invocation so a single stray execution can never wipe the history.
 */
public final class BedsCommand implements CommandExecutor, TabCompleter {

    private final PlayerBedStore bedStore;
    private final Plugin plugin;

    public BedsCommand(PlayerBedStore bedStore, Plugin plugin) {
        this.bedStore = bedStore;
        this.plugin = plugin;
    }

    // ---- pure helpers (unit-tested) ----

    /** Parses a 1-based display index token; {@code -1} for anything unparseable/out of range. */
    public static int parseIndex(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value >= 1 && value <= PlayerBedStore.MAX_BEDS ? value : -1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /** Display name for a stored world UUID; falls back to {@code world:<short>} offline. */
    static String resolveWorldName(String worldUuid) {
        if (worldUuid == null || worldUuid.isBlank()) {
            return "world:unknown";
        }
        try {
            World world = Bukkit.getWorld(UUID.fromString(worldUuid));
            if (world != null) {
                return world.getName();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // No server (unit tests) or malformed UUID: fall through to the short form.
        }
        return "world:" + (worldUuid.length() > 8 ? worldUuid.substring(0, 8) : worldUuid);
    }

    static String bedLine(int displayIndex, PlayerBedStore.BedRow row) {
        return "§f["
                + displayIndex
                + "] "
                + resolveWorldName(row.worldUuid())
                + " §7("
                + row.x()
                + ","
                + row.y()
                + ","
                + row.z()
                + ")"
                + " §8gen="
                + row.bedGen();
    }

    // ---- command execution ----

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cベッド履歴はプレイヤーのみ表示できます。");
            return true;
        }
        if (bedStore == null) {
            player.sendMessage("§cベッド履歴ストアが利用できません (DB 未初期化)。");
            return true;
        }
        if (args.length == 0 || "list".equalsIgnoreCase(args[0])) {
            showBeds(player);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "remove", "delete" -> handleRemove(player, args);
            case "clear" -> handleClear(player, args);
            default -> {
                player.sendMessage("§c不明なサブコマンドです: " + args[0]);
                player.sendMessage("§e/beds §7- list | remove <index> | clear");
            }
        }
        return true;
    }

    private void showBeds(Player player) {
        bedStore
                .listBeds(player.getUniqueId())
                .whenComplete(
                        (rows, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null || rows == null) {
                                                player.sendMessage("§cベッド履歴の読込に失敗しました。");
                                                return;
                                            }
                                            renderBeds(player, rows);
                                        }));
    }

    private void renderBeds(Player player, List<PlayerBedStore.BedRow> rows) {
        if (rows.isEmpty()) {
            player.sendMessage("§7登録済みのベッドはありません。ベッドで寝ると履歴に記録されます。");
            return;
        }
        player.sendMessage("§e[登録済みベッド] §7最新順 (" + rows.size() + " 件)");
        for (int i = 0; i < rows.size(); i++) {
            player.sendMessage(bedLine(i + 1, rows.get(i)));
        }
        player.sendMessage("§7削除: /beds remove <番号> / 全件削除: /beds clear");
    }

    private void handleRemove(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage("§c使い方: /beds remove <番号> (一覧は /beds で確認)");
            return;
        }
        int index = parseIndex(args[1]);
        if (index < 0) {
            player.sendMessage("§c正しい番号 (1-" + PlayerBedStore.MAX_BEDS + ") を指定してください。");
            return;
        }
        bedStore
                .listBeds(player.getUniqueId())
                .thenCompose(
                        rows -> {
                            if (index > rows.size()) {
                                return CompletableFuture.completedFuture(false);
                            }
                            return bedStore.deleteBed(player.getUniqueId(), rows.get(index - 1).bedGen());
                        })
                .whenComplete(
                        (deleted, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null) {
                                                player.sendMessage("§cベッド履歴の削除に失敗しました。");
                                            } else if (Boolean.TRUE.equals(deleted)) {
                                                player.sendMessage("§aベッド履歴 " + index + " を削除しました。");
                                            } else {
                                                player.sendMessage("§cその番号のベッド履歴はありません。/beds で確認してください。");
                                            }
                                        }));
    }

    private void handleClear(Player player, String[] args) {
        boolean confirmed = args.length >= 2 && "confirm".equalsIgnoreCase(args[1]);
        if (!confirmed) {
            // Confirmation gate: show the history first; only `/beds clear confirm` deletes.
            player.sendMessage("§eベッド履歴をすべて削除しますか？ 削除する場合はもう一度実行してください:");
            player.sendMessage("§f/beds clear confirm");
            showBeds(player);
            return;
        }
        bedStore
                .listBeds(player.getUniqueId())
                .thenCompose(
                        rows -> {
                            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
                            for (PlayerBedStore.BedRow row : rows) {
                                chain = chain.thenCompose(
                                        count -> bedStore.deleteBed(player.getUniqueId(), row.bedGen())
                                                .thenApply(deleted -> count + (Boolean.TRUE.equals(deleted) ? 1 : 0)));
                            }
                            return chain;
                        })
                .whenComplete(
                        (deletedCount, ex) ->
                                CommandSupport.runOnMain(
                                        plugin,
                                        () -> {
                                            if (ex != null || deletedCount == null) {
                                                player.sendMessage("§cベッド履歴の削除に失敗しました。");
                                            } else {
                                                player.sendMessage("§aベッド履歴 " + deletedCount + " 件を削除しました。");
                                            }
                                        }));
    }

    // ---- tab completion ----

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return CommandSupport.filterCandidates(List.of("list", "remove", "delete", "clear"), args[0]);
        }
        if (args.length == 2 && ("remove".equalsIgnoreCase(args[0]) || "delete".equalsIgnoreCase(args[0]))) {
            List<String> indices = new ArrayList<>();
            for (int i = 1; i <= PlayerBedStore.MAX_BEDS; i++) {
                indices.add(Integer.toString(i));
            }
            return CommandSupport.filterCandidates(indices, args[1]);
        }
        if (args.length == 2 && "clear".equalsIgnoreCase(args[0])) {
            return CommandSupport.filterCandidates(List.of("confirm"), args[1]);
        }
        return List.of();
    }
}
