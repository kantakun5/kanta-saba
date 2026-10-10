package dev.fugu.proposal.bridge;

import java.time.Instant;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class FuguProposalBridgePlugin extends JavaPlugin {
    private WorkerClient worker;
    private ProposalInbox inbox;
    private FuguAiCommand command;
    private BukkitTask scheduleTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        worker = new WorkerClient(this);
        inbox = new ProposalInbox();
        command = new FuguAiCommand(this, worker, inbox);
        if (getCommand("fuguai") != null) {
            getCommand("fuguai").setExecutor(command);
            getCommand("fuguai").setTabCompleter(command);
        }
        startScheduleIfEnabled();
        getLogger()
                .info(
                        "FuguProposalBridge enabled autoApply="
                                + getConfig().getBoolean("auto-apply-within-guardrail", true)
                                + " schedule="
                                + getConfig().getBoolean("schedule-enabled", true)
                                + " bootstrap="
                                + bootstrapActive()
                                + " dualApprove="
                                + requireDualApprove()
                                + " worker="
                                + worker.baseUrl());
    }

    @Override
    public void onDisable() {
        if (scheduleTask != null) {
            scheduleTask.cancel();
            scheduleTask = null;
        }
    }

    /** Early-game window: 15-min cadence until bootstrap-until (default 2026-08-12 02:00 JST). */
    public boolean bootstrapActive() {
        String raw = getConfig().getString("bootstrap-until", "2026-08-12T02:00:00+09:00");
        try {
            return Instant.now().isBefore(Instant.parse(raw));
        } catch (Exception ex) {
            getLogger().warning("invalid bootstrap-until: " + raw);
            return false;
        }
    }

    /**
     * Dual OP approve required only after bootstrap (or when config forces it during bootstrap).
     * During bootstrap, dual is off regardless of require-dual-approve.
     */
    public boolean requireDualApprove() {
        if (bootstrapActive()) {
            return false;
        }
        return getConfig().getBoolean("require-dual-approve", true);
    }

    public int requiredApprovers() {
        return requireDualApprove() ? 2 : 1;
    }

    private void startScheduleIfEnabled() {
        if (!getConfig().getBoolean("schedule-enabled", true)) {
            return;
        }
        long interval;
        if (bootstrapActive()) {
            interval =
                    Math.max(
                            20L * 60L,
                            getConfig().getLong("bootstrap-schedule-interval-ticks", 18_000L));
        } else {
            interval =
                    Math.max(
                            20L * 60L, getConfig().getLong("schedule-interval-ticks", 1_728_000L));
        }
        long initialDelay =
                Math.max(20L * 30L, getConfig().getLong("schedule-initial-delay-ticks", 20L * 60L));
        scheduleTask =
                Bukkit.getScheduler()
                        .runTaskTimerAsynchronously(
                                this,
                                () -> command.scheduledPullAndAutoApply(),
                                initialDelay,
                                interval);
        getLogger()
                .info(
                        "oracle schedule started delayTicks="
                                + initialDelay
                                + " intervalTicks="
                                + interval
                                + (bootstrapActive() ? " (bootstrap 15m)" : " (steady)"));
    }

    public WorkerClient worker() {
        return worker;
    }

    public ProposalInbox inbox() {
        return inbox;
    }
}
