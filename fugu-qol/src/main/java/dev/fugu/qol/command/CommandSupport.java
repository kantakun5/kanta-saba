package dev.fugu.qol.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.Plugin;

/** Shared gates/formatting for the QoL command layer (B-243a Wave 2b). */
final class CommandSupport {

    private CommandSupport() {}

    static boolean isConsole(CommandSender sender) {
        return sender instanceof ConsoleCommandSender;
    }

    /** {@code /qol diag ...}: console / OP (plus the {@code fugu.qol.diag} permission node). */
    static boolean isDiagAllowed(CommandSender sender) {
        return sender != null
                && (isConsole(sender) || sender.isOp() || sender.hasPermission("fugu.qol.diag"));
    }

    /** {@code /qol reload}: console / OP / {@code fugu.qol.reload} / {@code fugu.qol.admin}. */
    static boolean isReloadAllowed(CommandSender sender) {
        return sender != null
                && (isConsole(sender)
                        || sender.isOp()
                        || sender.hasPermission("fugu.qol.reload")
                        || sender.hasPermission("fugu.qol.admin"));
    }

    /** {@code /chunkloader resolve}: console / OP / {@code fugu.qol.admin}. */
    static boolean isAdminAllowed(CommandSender sender) {
        return sender != null
                && (isConsole(sender) || sender.isOp() || sender.hasPermission("fugu.qol.admin"));
    }

    static String formatMs(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        return String.format(Locale.ROOT, "%.3f", value);
    }

    static String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    /** Case-insensitive prefix filter preserving candidate order. */
    static List<String> filterCandidates(List<String> candidates, String prefix) {
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(needle)) {
                out.add(candidate);
            }
        }
        return out;
    }

    private static final Logger LOGGER = Logger.getLogger(CommandSupport.class.getName());

    /**
     * Hops to the main thread via the plugin scheduler (async DB results must not touch Bukkit
     * state off-thread). Inline execution is allowed only when the caller already runs on the
     * primary thread. If scheduling fails from a non-main thread (e.g.
     * {@code IllegalPluginAccessException} while the plugin is disabling, or a SQL-writer-thread
     * completion racing shutdown), the task is discarded fail-closed with a warning — it is
     * <em>never</em> executed inline on the writer thread. The sole exception is the no-server
     * unit-test harness ({@code plugin == null} and no Bukkit server), where inline execution is
     * the established fake-sender contract.
     */
    static void runOnMain(Plugin plugin, Runnable task) {
        if (task == null) {
            return;
        }
        Boolean primary = primaryThreadState();
        if (Boolean.TRUE.equals(primary)) {
            task.run();
            return;
        }
        if (plugin == null) {
            if (primary == null) {
                // No Bukkit server at all (unit tests with fake senders): nowhere to schedule to.
                task.run();
            } else {
                LOGGER.log(Level.WARNING, "runOnMain: プラグインが無くメインスレッドでもないためタスクを破棄しました (Fail-Closed)");
            }
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (Throwable ex) {
            LOGGER.log(
                    Level.WARNING,
                    "runOnMain: スケジューラへの投入に失敗したためタスクを破棄しました (ライタースレッドでのインライン実行はしません): " + ex,
                    ex);
        }
    }

    /**
     * Test seam: same fail-closed contract with an explicit primary-thread verdict. Returns
     * {@code true} when the task was run inline (already primary) or accepted by the scheduler,
     * {@code false} when it was discarded.
     */
    static boolean executeOnMain(Plugin plugin, Runnable task, boolean callerIsPrimaryThread) {
        if (task == null) {
            return false;
        }
        if (callerIsPrimaryThread) {
            task.run();
            return true;
        }
        if (plugin == null) {
            LOGGER.log(Level.WARNING, "runOnMain: プラグインが無くメインスレッドでもないためタスクを破棄しました (Fail-Closed)");
            return false;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
            return true;
        } catch (Throwable ex) {
            LOGGER.log(
                    Level.WARNING,
                    "runOnMain: スケジューラへの投入に失敗したためタスクを破棄しました (ライタースレッドでのインライン実行はしません): " + ex,
                    ex);
            return false;
        }
    }

    /** {@code Boolean.TRUE}=primary, {@code FALSE}=non-primary, {@code null}=no Bukkit server (tests). */
    private static Boolean primaryThreadState() {
        try {
            return Bukkit.isPrimaryThread();
        } catch (Throwable ex) {
            return null;
        }
    }
}
