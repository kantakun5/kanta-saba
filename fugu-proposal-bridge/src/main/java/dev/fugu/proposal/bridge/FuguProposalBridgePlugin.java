package dev.fugu.proposal.bridge;

import dev.fugu.proposal.ProposalSecretPolicy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class FuguProposalBridgePlugin extends JavaPlugin {
    private WorkerClient worker;
    private ProposalInbox inbox;
    private FuguAiCommand command;
    private String sharedSecret;
    private String deploymentId;
    private final PullGate pullGate = new PullGate();
    private final List<BukkitTask> scheduleTasks = new ArrayList<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        boolean production = getConfig().getBoolean("production", false);
        boolean allowDevSecret = getConfig().getBoolean("allow-dev-secret", false);
        Path dataFolder = getDataFolder().toPath();
        Path serverRoot =
                dataFolder.getParent() != null && dataFolder.getParent().getParent() != null
                        ? dataFolder.getParent().getParent()
                        : dataFolder;
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve(
                        getConfig().getString("shared-secret", ""),
                        getConfig().getString("shared-secret-file", ""),
                        serverRoot,
                        allowDevSecret,
                        production);
        if (!decision.ok()) {
            getLogger()
                    .severe(
                            "FuguProposalBridge disabled: shared-secret resolution failed (code="
                                    + decision.code()
                                    + "). Set shared-secret-file inside the server root and keep"
                                    + " shared-secret blank; allow-dev-secret is only for a"
                                    + " non-production verify server.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        if (decision.devWarning()) {
            getLogger()
                    .severe(
                            "FuguProposalBridge is using the DEVELOPMENT shared secret. "
                                    + "This is verify-only; set a real secret before production.");
        }
        this.sharedSecret = decision.secret();
        this.deploymentId = getConfig().getString("deployment-id", "deploy-s3-paper-26.2-87");
        try {
            worker = new WorkerClient(this, decision.secret());
        } catch (IllegalStateException ex) {
            getLogger().severe("FuguProposalBridge disabled: " + ex.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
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
                                + getConfig().getBoolean("auto-apply-within-guardrail", false)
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
        for (BukkitTask task : scheduleTasks) {
            task.cancel();
        }
        scheduleTasks.clear();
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
        long poll = Math.max(20L * 30L, getConfig().getLong("jev-poll-ticks", 1_200L));
        scheduleTasks.add(
                Bukkit.getScheduler()
                        .runTaskLaterAsynchronously(
                                this, () -> command.scheduledPullAndAutoApply(), initialDelay));
        scheduleTasks.add(
                Bukkit.getScheduler()
                        .runTaskTimerAsynchronously(
                                this, () -> command.scheduledDirty(), initialDelay + poll, poll));
        scheduleTasks.add(
                Bukkit.getScheduler()
                        .runTaskTimerAsynchronously(
                                this,
                                () -> command.scheduledPullAndAutoApply(),
                                initialDelay + interval,
                                interval));
        getLogger()
                .info(
                        "oracle schedule started delayTicks="
                                + initialDelay
                                + " pollTicks="
                                + poll
                                + " safetyTicks="
                                + interval
                                + (bootstrapActive() ? " (bootstrap safety)" : " (24h safety net)"));
    }

    public WorkerClient worker() {
        return worker;
    }

    public ProposalInbox inbox() {
        return inbox;
    }

    public PullGate pullGate() {
        return pullGate;
    }

    public String sharedSecret() {
        return sharedSecret;
    }

    public String deploymentId() {
        return deploymentId;
    }
}
