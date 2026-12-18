package dev.fugu.blocks.command;

import dev.fugu.blocks.model.GateState;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Chat command surface declared in {@code plugin.yml} (B-233b design 6.1):
 * {@code /blockgen} and {@code /blockstudio} under {@code fugu.blocks.use},
 * {@code /blockadmin} under {@code fugu.blocks.admin}.
 *
 * <p>Discipline: {@code status}/{@code info}/{@code diag} are strictly
 * read-only (gate state, 3-frame classification, HALTED reason); general
 * deletion ({@code /blockstudio delete}, creator-only six-condition path) and
 * the admin logical delete ({@code /blockadmin tombstone|delete}) are
 * separate entries that never share an actor kind. There is deliberately no
 * test bypass, coexistence bypass, implicit quiescent-maintenance, force or
 * repair subcommand — unknown subcommands are refused without touching the
 * port.
 */
public final class FuguBlocksCommand implements CommandExecutor {

    public static final String PERM_USE = "fugu.blocks.use";
    public static final String PERM_ADMIN = "fugu.blocks.admin";
    public static final String NO_PERMISSION = "権限がありません";

    /** Command backend port (plugin lane implementation touches DB/services; this class owns routing + permissions). */
    public interface Port {
        /**
         * Live single-gate state (P2-8): mutating commands are admitted only
         * while OPEN; HALTED/DRAINING allow read-only status/inspection only.
         * Defaults to OPEN for test fakes that do not model the gate.
         */
        default GateState gateState() {
            return GateState.OPEN;
        }

        /** Read-only status lines (gate state / classification / HALTED reason). */
        List<String> statusLines();

        String drain(String actorUuidOrNull);

        String inspect(String worldName, int x, int y, int z);

        String quarantineResult(String actorUuidOrNull);

        List<String> ordersLines(String actorUuidOrNull, boolean adminView);

        DeleteReceipt generalDelete(String actorUuid, String blockDefId, long baseRev);

        DeleteReceipt adminTombstone(String actorUuidOrNull, String blockDefId, Long expectedRevision);

        String claim(String actorUuid, String orderId);

        /** {@code /blockgen} create/edit/undo/redo/discard/script and {@code /blockstudio quote|publish|unpublish|price}. */
        String useCommand(String commandName, String actorUuid, String[] args);
    }

    public record DeleteReceipt(boolean deleted, String detail) {
        public DeleteReceipt {
            detail = detail == null ? "" : detail;
        }

        public static DeleteReceipt ok(String detail) {
            return new DeleteReceipt(true, detail);
        }

        public static DeleteReceipt refused(String detail) {
            return new DeleteReceipt(false, detail);
        }
    }

    public record Outcome(boolean handled, boolean success, List<String> lines) {
        public Outcome {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
    }

    private final Port port;
    private final Executor writerExecutor;
    private final Consumer<Runnable> mainDispatcher;

    public FuguBlocksCommand(Port port) {
        this(port, null, null);
    }

    /**
     * Writer-lane form (P1-3): {@link #onCommand} dispatches the whole routing
     * (DB reads/writes + SINK/network actions behind the port) onto the single
     * writer executor and marshals the reply lines back through
     * {@code mainDispatcher} (Paper scheduler), so the main thread never runs
     * synchronous SQLite or blocking waits for a command.
     */
    public FuguBlocksCommand(Port port, Executor writerExecutor, Consumer<Runnable> mainDispatcher) {
        this.port = Objects.requireNonNull(port, "port");
        this.writerExecutor = writerExecutor;
        this.mainDispatcher = mainDispatcher;
    }

    // ------------------------------------------------------------ Bukkit entry

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String commandName = command != null && command.getName() != null ? command.getName() : label;
        String actorUuid = sender instanceof Player player ? player.getUniqueId().toString() : null;
        Set<String> permissions = Set.of(
                sender.hasPermission(PERM_USE) ? PERM_USE : "",
                sender.hasPermission(PERM_ADMIN) ? PERM_ADMIN : "");
        String[] safeArgs = args == null ? new String[0] : args;
        if (writerExecutor != null && mainDispatcher != null) {
            try {
                writerExecutor.execute(() -> {
                    Outcome outcome = execute(commandName, actorUuid, permissions, safeArgs);
                    mainDispatcher.accept(() -> {
                        for (String line : outcome.lines()) {
                            sender.sendMessage(line);
                        }
                    });
                });
                return true;
            } catch (RuntimeException rejected) {
                refused("コマンドキューが飽和しています").lines().forEach(sender::sendMessage);
                return true;
            }
        }
        Outcome outcome = execute(commandName, actorUuid, permissions, safeArgs);
        for (String line : outcome.lines()) {
            sender.sendMessage(line);
        }
        return outcome.handled();
    }

    /** P2-8: true only while the single gate is OPEN; any port failure reads as closed. */
    private boolean gateOpenForMutation() {
        try {
            return port.gateState() == GateState.OPEN;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private Outcome refusedGateClosed() {
        return refused("ゲートが閉じています（HALTED/DRAINING のため変更操作はできません）");
    }

    // ------------------------------------------------------------ pure routing (unit-testable)

    /**
     * Pure command routing: permission checks first, then subcommand dispatch.
     * No port mutating method is invoked for read-only or refused commands.
     */
    public Outcome execute(String commandName, String actorUuidOrNull, Set<String> permissions, String[] args) {
        Objects.requireNonNull(commandName, "commandName");
        Objects.requireNonNull(permissions, "permissions");
        String[] safeArgs = args == null ? new String[0] : args;
        return switch (commandName.toLowerCase(java.util.Locale.ROOT)) {
            case "blockgen" -> requireUse(actorUuidOrNull, permissions, () -> {
                if (safeArgs.length == 0 || !isBlockgenSubcommand(safeArgs[0])) {
                    return refused("使い方: /blockgen <create|edit|undo|redo|discard|script> [引数]");
                }
                if (!gateOpenForMutation()) {
                    return refusedGateClosed();
                }
                return portCall(() -> List.of(port.useCommand("blockgen", actorUuidOrNull, safeArgs)));
            });
            case "blockstudio" -> blockstudio(actorUuidOrNull, permissions, safeArgs);
            case "blockadmin" -> blockadmin(actorUuidOrNull, permissions, safeArgs);
            default -> refused("未知のコマンドです: " + commandName);
        };
    }

    private Outcome blockstudio(String actorUuid, Set<String> permissions, String[] args) {
        if (!permissions.contains(PERM_USE)) {
            return refused(NO_PERMISSION);
        }
        if (args.length == 0) {
            return refused("使い方: /blockstudio <orders|claim <orderId>|quote|publish|unpublish|price|delete> [引数]");
        }
        return switch (args[0].toLowerCase(java.util.Locale.ROOT)) {
            case "orders" -> portCall(() -> port.ordersLines(actorUuid, false));
            case "claim" -> {
                if (args.length < 2 || actorUuid == null) {
                    yield refused("使い方: /blockstudio claim <orderId>");
                }
                if (!gateOpenForMutation()) {
                    yield refusedGateClosed();
                }
                yield portCall(() -> List.of(port.claim(actorUuid, args[1])));
            }
            case "delete" -> generalDelete(actorUuid, args);
            case "quote", "publish", "unpublish", "price" -> {
                if (actorUuid == null) {
                    yield refused("プレイヤーのみ実行できます");
                }
                if (!gateOpenForMutation()) {
                    yield refusedGateClosed();
                }
                yield portCall(() -> List.of(port.useCommand("blockstudio", actorUuid, args)));
            }
            default -> refused("未知のサブコマンドです: " + args[0]);
        };
    }

    private Outcome generalDelete(String actorUuid, String[] args) {
        if (actorUuid == null) {
            return refused("プレイヤーのみ実行できます");
        }
        if (args.length < 3) {
            return refused("使い方: /blockstudio delete <blockDefId> <baseRev>");
        }
        Long baseRev = parseLongOrNull(args[2]);
        if (baseRev == null) {
            return refused("baseRev は数値で指定してください");
        }
        if (!gateOpenForMutation()) {
            return refusedGateClosed();
        }
        return portCall(() -> {
            DeleteReceipt receipt = port.generalDelete(actorUuid, args[1], baseRev);
            return List.of(receipt.deleted()
                    ? "論理削除しました: " + receipt.detail()
                    : "論理削除を拒否しました: " + receipt.detail());
        });
    }

    private Outcome blockadmin(String actorUuid, Set<String> permissions, String[] args) {
        if (!permissions.contains(PERM_ADMIN)) {
            return refused(NO_PERMISSION);
        }
        if (args.length == 0) {
            return refused("使い方: /blockadmin <status|drain|inspect <world> <x> <y> <z>|quarantine|orders|tombstone <blockDefId> [--expected-rev <rev>]>");
        }
        return switch (args[0].toLowerCase(java.util.Locale.ROOT)) {
            // Read-only trio: status is canonical; info/diag are read-only aliases.
            case "status", "info", "diag" -> portCall(port::statusLines);
            case "drain" -> gateOpenForMutation()
                    ? portCall(() -> List.of(port.drain(actorUuid)))
                    : refusedGateClosed();
            case "inspect" -> inspect(actorUuid, args);
            case "quarantine" -> portCall(() -> List.of(port.quarantineResult(actorUuid)));
            case "orders" -> portCall(() -> port.ordersLines(actorUuid, true));
            case "tombstone", "delete" -> adminDelete(actorUuid, args);
            default -> refused("未知のサブコマンドです: " + args[0]);
        };
    }

    private Outcome inspect(String actorUuid, String[] args) {
        if (args.length < 5) {
            return refused("使い方: /blockadmin inspect <world> <x> <y> <z>");
        }
        Integer x = parseIntOrNull(args[2]);
        Integer y = parseIntOrNull(args[3]);
        Integer z = parseIntOrNull(args[4]);
        if (x == null || y == null || z == null) {
            return refused("座標は数値で指定してください");
        }
        return portCall(() -> List.of(port.inspect(args[1], x, y, z)));
    }

    /** Admin logical delete: separate entry, ADMIN actor kind, same six-condition exclusion downstream. */
    private Outcome adminDelete(String actorUuid, String[] args) {
        if (args.length < 2) {
            return refused("使い方: /blockadmin tombstone <blockDefId> [--expected-rev <rev>]");
        }
        if (!gateOpenForMutation()) {
            return refusedGateClosed();
        }
        Long expectedRevision = null;
        for (int i = 2; i < args.length; i++) {
            if ("--expected-rev".equals(args[i]) && i + 1 < args.length) {
                expectedRevision = parseLongOrNull(args[++i]);
                if (expectedRevision == null) {
                    return refused("--expected-rev は数値で指定してください");
                }
            } else {
                return refused("未知の引数です: " + args[i]);
            }
        }
        Long expected = expectedRevision;
        return portCall(() -> {
            DeleteReceipt receipt = port.adminTombstone(actorUuid, args[1], expected);
            return List.of(receipt.deleted()
                    ? "管理論理削除しました: " + receipt.detail()
                    : "管理論理削除を拒否しました: " + receipt.detail());
        });
    }

    private Outcome requireUse(String actorUuid, Set<String> permissions, java.util.function.Supplier<Outcome> body) {
        if (!permissions.contains(PERM_USE)) {
            return refused(NO_PERMISSION);
        }
        if (actorUuid == null) {
            return refused("プレイヤーのみ実行できます");
        }
        return body.get();
    }

    private static boolean isBlockgenSubcommand(String sub) {
        return switch (sub.toLowerCase(java.util.Locale.ROOT)) {
            case "create", "edit", "undo", "redo", "discard", "script" -> true;
            default -> false;
        };
    }

    private static Outcome refused(String line) {
        return new Outcome(true, false, List.of(line));
    }

    private static Outcome portCall(java.util.function.Supplier<List<String>> lines) {
        try {
            List<String> result = lines.get();
            return new Outcome(true, true, result == null ? List.of() : result);
        } catch (RuntimeException ex) {
            return new Outcome(true, false, List.of("エラー: " + ex.getMessage()));
        }
    }

    private static Long parseLongOrNull(String text) {
        try {
            return Long.valueOf(text);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Integer parseIntOrNull(String text) {
        try {
            return Integer.valueOf(text);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Usage lines for documentation/tests (mirrors plugin.yml). */
    public static List<String> usageLines() {
        List<String> lines = new ArrayList<>();
        lines.add("/blockgen <create|edit|undo|redo|discard|script> [引数]");
        lines.add("/blockstudio <orders|claim <orderId>|quote|publish|unpublish|price|delete> [引数]");
        lines.add("/blockadmin <status|drain|inspect <world> <x> <y> <z>|quarantine|orders|tombstone <blockDefId> [--expected-rev <rev>]>");
        return List.copyOf(lines);
    }
}
