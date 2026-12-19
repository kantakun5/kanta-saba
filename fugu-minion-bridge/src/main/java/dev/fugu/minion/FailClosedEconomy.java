package dev.fugu.minion;

import com.artillexstudios.axminions.api.integrations.types.EconomyIntegration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.bukkit.OfflinePlayer;

/**
 * Fail-closed AxMinions economy provider (B-302 R5-A/R7-A/R8-A): {@code getBalance} always returns
 * {@code -1.0} so the native upgrade decision point ({@code getBalance(player) < money}) fails for
 * every price including a reverted {@code money = 0}; {@code giveBalance}/{@code takeBalance} are
 * audited no-ops. Every call is recorded (player, requested amount, returned value, time, sequence)
 * so V-02 can prove the native decision point was reached. This class never claims the native path
 * is stopped when it is not the registered provider (null/other-provider route stays A OFF).
 */
final class FailClosedEconomy implements EconomyIntegration {

    record AuditEntry(long seq, String kind, String player, Double requestedAmount, double returnedValue, long atMillis) {}

    private static final int MAX_AUDIT = 1024;

    private final Logger logger;
    private final AtomicLong sequence = new AtomicLong();
    private final Deque<AuditEntry> audit = new ArrayDeque<>();

    FailClosedEconomy(Logger logger) {
        this.logger = logger;
    }

    @Override
    public void register() {
        // Integrations.register(...) drives this; self-registration is a no-op by design.
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        record("getBalance", player, null, -1.0);
        return -1.0;
    }

    @Override
    public void giveBalance(OfflinePlayer player, double amount) {
        record("giveBalance", player, amount, 0.0);
        logger.fine("axminions fail-closed economy giveBalance ignored player=" + name(player) + " amount=" + amount);
    }

    @Override
    public void takeBalance(OfflinePlayer player, double amount) {
        record("takeBalance", player, amount, 0.0);
        logger.fine("axminions fail-closed economy takeBalance ignored player=" + name(player) + " amount=" + amount);
    }

    private void record(String kind, OfflinePlayer player, Double requested, double returned) {
        AuditEntry entry =
                new AuditEntry(sequence.incrementAndGet(), kind, name(player), requested, returned, System.currentTimeMillis());
        synchronized (audit) {
            while (audit.size() >= MAX_AUDIT) {
                audit.pollFirst();
            }
            audit.addLast(entry);
        }
        logger.fine(
                "axminions fail-closed economy "
                        + kind
                        + " seq="
                        + entry.seq()
                        + " player="
                        + entry.player()
                        + " requested="
                        + requested
                        + " returned="
                        + returned);
    }

    private static String name(OfflinePlayer player) {
        if (player == null) {
            return "<null>";
        }
        try {
            return player.getName() != null ? player.getName() : String.valueOf(player.getUniqueId());
        } catch (RuntimeException ex) {
            return "<unknown>";
        }
    }

    List<AuditEntry> auditSnapshot() {
        synchronized (audit) {
            return new ArrayList<>(audit);
        }
    }

    long auditCount() {
        return sequence.get();
    }
}
