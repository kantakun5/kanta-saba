package dev.fugu.jobs;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable YAML state store for the server treasury (B-180): active cashback boost pool, recent
 * redemption history, and optional auto-trigger state.
 */
public final class TreasuryStateStore {
    public static final int MAX_HISTORY = 20;

    public record ActiveBoost(
            String boostId,
            int bonusBps,
            long budgetMinor,
            long spentMinor,
            long startedAtMs,
            long endsAtMs,
            String startedBy) {
        public long remainingMinor() {
            return Math.max(0L, budgetMinor - spentMinor);
        }

        public boolean isActive(long nowMs) {
            return bonusBps > 0 && remainingMinor() > 0L && nowMs < endsAtMs;
        }

        public long remainingMinutes(long nowMs) {
            long remMs = endsAtMs - nowMs;
            if (remMs <= 0L) {
                return 0L;
            }
            return (remMs + 59_999L) / 60_000L;
        }
    }

    public record ReserveResult(
            String boostId, long reservedMinor, long remainingAfterMinor, boolean exhaustedNow) {
        static final ReserveResult NONE = new ReserveResult("", 0L, 0L, false);
    }

    public record RedemptionRecord(
            long atMs, String mode, long amountMinor, String detail, String actor) {}

    public record AutoTriggerState(
            boolean enabled,
            TreasurySettings.AutoMode mode,
            long thresholdMinor,
            long lastTriggeredAtMs) {}

    private final File file;
    private final File backupFile;
    private final Logger logger;
    private ActiveBoost activeBoost;
    private final Deque<RedemptionRecord> history = new ArrayDeque<>();
    private AutoTriggerState autoState;

    public TreasuryStateStore(File file, Logger logger, TreasurySettings defaults) {
        this.file = file;
        this.backupFile =
                file == null
                        ? null
                        : new File(
                                file.getParentFile() == null ? new File(".") : file.getParentFile(),
                                file.getName() + ".bak");
        this.logger = logger != null ? logger : Logger.getLogger(TreasuryStateStore.class.getName());
        TreasurySettings safe = defaults != null ? defaults : TreasurySettings.defaults(2);
        this.autoState =
                new AutoTriggerState(
                        safe.autoEnabled(), safe.autoMode(), safe.autoThresholdMinor(), 0L);
    }

    public synchronized void load() {
        if (file == null) {
            return;
        }
        if (file.isFile() && loadFrom(file)) {
            return;
        }
        if (backupFile != null && backupFile.isFile() && loadFrom(backupFile)) {
            logger.warning("Loaded treasury state from backup " + backupFile.getName());
        }
    }

    private boolean loadFrom(File source) {
        try {
            String raw = Files.readString(source.toPath(), StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(raw);

            ActiveBoost loadedBoost = null;
            ConfigurationSection boostSec = yaml.getConfigurationSection("activeBoost");
            if (boostSec != null) {
                String id = boostSec.getString("boostId", "");
                int bps = boostSec.getInt("bonusBps", 0);
                long budget = boostSec.getLong("budgetMinor", 0L);
                long spent = Math.max(0L, boostSec.getLong("spentMinor", 0L));
                long startedAt = boostSec.getLong("startedAtMs", 0L);
                long endsAt = boostSec.getLong("endsAtMs", 0L);
                String by = boostSec.getString("startedBy", "server");
                if (!id.isBlank() && bps > 0 && budget > 0L && endsAt > startedAt) {
                    loadedBoost = new ActiveBoost(id, bps, budget, Math.min(spent, budget), startedAt, endsAt, by);
                }
            }

            List<RedemptionRecord> loadedHistory = new ArrayList<>();
            ConfigurationSection histSec = yaml.getConfigurationSection("history");
            if (histSec != null) {
                List<String> keys = new ArrayList<>(histSec.getKeys(false));
                keys.sort(
                        (a, b) -> {
                            try {
                                return Integer.compare(Integer.parseInt(a), Integer.parseInt(b));
                            } catch (NumberFormatException ex) {
                                return a.compareTo(b);
                            }
                        });
                for (String k : keys) {
                    ConfigurationSection row = histSec.getConfigurationSection(k);
                    if (row == null) {
                        continue;
                    }
                    loadedHistory.add(
                            new RedemptionRecord(
                                    row.getLong("atMs", 0L),
                                    row.getString("mode", "EVENT"),
                                    Math.max(0L, row.getLong("amountMinor", 0L)),
                                    row.getString("detail", ""),
                                    row.getString("actor", "server")));
                }
            }

            ConfigurationSection autoSec = yaml.getConfigurationSection("autoTrigger");
            AutoTriggerState loadedAuto = autoState;
            if (autoSec != null) {
                boolean enabled = autoSec.getBoolean("enabled", autoState.enabled());
                TreasurySettings.AutoMode mode =
                        TreasurySettings.AutoMode.parse(
                                autoSec.getString("mode"), autoState.mode());
                long threshold = autoSec.getLong("thresholdMinor", autoState.thresholdMinor());
                if (threshold <= 0L) {
                    threshold = autoState.thresholdMinor();
                }
                long lastAt = Math.max(0L, autoSec.getLong("lastTriggeredAtMs", 0L));
                loadedAuto = new AutoTriggerState(enabled, mode, threshold, lastAt);
            }

            this.activeBoost = loadedBoost;
            this.history.clear();
            for (RedemptionRecord r : loadedHistory) {
                if (this.history.size() < MAX_HISTORY) {
                    this.history.addLast(r);
                }
            }
            this.autoState = loadedAuto;
            return true;
        } catch (Exception ex) {
            logger.log(Level.WARNING, "Failed to read treasury state from " + source.getName(), ex);
            return false;
        }
    }

    public synchronized boolean save() {
        if (file == null) {
            return true;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        if (activeBoost != null) {
            yaml.set("activeBoost.boostId", activeBoost.boostId());
            yaml.set("activeBoost.bonusBps", activeBoost.bonusBps());
            yaml.set("activeBoost.budgetMinor", activeBoost.budgetMinor());
            yaml.set("activeBoost.spentMinor", activeBoost.spentMinor());
            yaml.set("activeBoost.startedAtMs", activeBoost.startedAtMs());
            yaml.set("activeBoost.endsAtMs", activeBoost.endsAtMs());
            yaml.set("activeBoost.startedBy", activeBoost.startedBy());
        }
        int idx = 0;
        for (RedemptionRecord r : history) {
            String p = "history." + (idx++);
            yaml.set(p + ".atMs", r.atMs());
            yaml.set(p + ".mode", r.mode());
            yaml.set(p + ".amountMinor", r.amountMinor());
            yaml.set(p + ".detail", r.detail());
            yaml.set(p + ".actor", r.actor());
        }
        yaml.set("autoTrigger.enabled", autoState.enabled());
        yaml.set("autoTrigger.mode", autoState.mode().key());
        yaml.set("autoTrigger.thresholdMinor", autoState.thresholdMinor());
        yaml.set("autoTrigger.lastTriggeredAtMs", autoState.lastTriggeredAtMs());

        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            Path target = file.toPath();
            Path tmp = target.resolveSibling(file.getName() + ".tmp");
            Files.writeString(tmp, yaml.saveToString(), StandardCharsets.UTF_8);
            if (file.isFile() && backupFile != null) {
                Files.copy(target, backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Failed to save treasury state", ex);
            return false;
        }
    }

    public synchronized Optional<ActiveBoost> activeBoost(long nowMs) {
        if (activeBoost == null) {
            return Optional.empty();
        }
        if (!activeBoost.isActive(nowMs)) {
            activeBoost = null;
            save();
            return Optional.empty();
        }
        return Optional.of(activeBoost);
    }

    public synchronized Optional<ActiveBoost> tryStartBoostIfIdle(
            String boostId,
            int bonusBps,
            long budgetMinor,
            long startedAtMs,
            long durationMs,
            String startedBy) {
        if (activeBoost != null && activeBoost.isActive(startedAtMs)) {
            return Optional.empty();
        }
        return Optional.of(startBoost(boostId, bonusBps, budgetMinor, startedAtMs, durationMs, startedBy));
    }

    public synchronized ActiveBoost startBoost(
            String boostId,
            int bonusBps,
            long budgetMinor,
            long startedAtMs,
            long durationMs,
            String startedBy) {
        Objects.requireNonNull(boostId, "boostId");
        long endsAtMs = Math.addExact(startedAtMs, Math.max(60_000L, durationMs));
        activeBoost =
                new ActiveBoost(
                        boostId,
                        bonusBps,
                        budgetMinor,
                        0L,
                        startedAtMs,
                        endsAtMs,
                        startedBy == null ? "server" : startedBy);
        save();
        return activeBoost;
    }

    public synchronized Optional<ActiveBoost> stopBoost() {
        ActiveBoost prev = activeBoost;
        activeBoost = null;
        if (prev != null) {
            save();
        }
        return Optional.ofNullable(prev);
    }

    public synchronized Optional<ActiveBoost> stopBoostIfId(String boostId) {
        if (boostId == null || activeBoost == null || !boostId.equals(activeBoost.boostId())) {
            return Optional.empty();
        }
        ActiveBoost prev = activeBoost;
        activeBoost = null;
        save();
        return Optional.of(prev);
    }

    public synchronized ReserveResult reserveBoostBonus(long requestedMinor, long nowMs) {
        if (requestedMinor <= 0L || activeBoost == null) {
            return ReserveResult.NONE;
        }
        if (!activeBoost.isActive(nowMs)) {
            activeBoost = null;
            save();
            return ReserveResult.NONE;
        }
        long remaining = activeBoost.remainingMinor();
        if (remaining <= 0L) {
            activeBoost = null;
            save();
            return ReserveResult.NONE;
        }
        long award = Math.min(requestedMinor, remaining);
        long nextSpent = activeBoost.spentMinor() + award;
        long remainingAfter = Math.max(0L, activeBoost.budgetMinor() - nextSpent);
        String id = activeBoost.boostId();
        boolean exhausted = remainingAfter == 0L;
        if (exhausted) {
            activeBoost = null;
        } else {
            activeBoost =
                    new ActiveBoost(
                            activeBoost.boostId(),
                            activeBoost.bonusBps(),
                            activeBoost.budgetMinor(),
                            nextSpent,
                            activeBoost.startedAtMs(),
                            activeBoost.endsAtMs(),
                            activeBoost.startedBy());
        }
        save();
        return new ReserveResult(id, award, remainingAfter, exhausted);
    }

    public synchronized void refundBoostBonus(String boostId, long minor) {
        if (minor <= 0L || boostId == null || activeBoost == null) {
            return;
        }
        if (!boostId.equals(activeBoost.boostId())) {
            return;
        }
        long nextSpent = Math.max(0L, activeBoost.spentMinor() - minor);
        activeBoost =
                new ActiveBoost(
                        activeBoost.boostId(),
                        activeBoost.bonusBps(),
                        activeBoost.budgetMinor(),
                        nextSpent,
                        activeBoost.startedAtMs(),
                        activeBoost.endsAtMs(),
                        activeBoost.startedBy());
        save();
    }

    public synchronized void recordRedemption(
            long atMs, String mode, long amountMinor, String detail, String actor) {
        history.addFirst(
                new RedemptionRecord(
                        atMs,
                        mode == null ? "EVENT" : mode,
                        Math.max(0L, amountMinor),
                        detail == null ? "" : detail,
                        actor == null ? "server" : actor));
        while (history.size() > MAX_HISTORY) {
            history.removeLast();
        }
        save();
    }

    public synchronized List<RedemptionRecord> recentRedemptions(int limit) {
        if (limit <= 0 || history.isEmpty()) {
            return List.of();
        }
        List<RedemptionRecord> out = new ArrayList<>(Math.min(limit, history.size()));
        for (RedemptionRecord r : history) {
            out.add(r);
            if (out.size() >= limit) {
                break;
            }
        }
        return List.copyOf(out);
    }

    public synchronized AutoTriggerState autoState() {
        return autoState;
    }

    public synchronized AutoTriggerState updateAutoState(
            boolean enabled, TreasurySettings.AutoMode mode, long thresholdMinor) {
        TreasurySettings.AutoMode nextMode = mode != null ? mode : autoState.mode();
        long nextThreshold = thresholdMinor > 0L ? thresholdMinor : autoState.thresholdMinor();
        autoState =
                new AutoTriggerState(
                        enabled, nextMode, nextThreshold, autoState.lastTriggeredAtMs());
        save();
        return autoState;
    }

    public synchronized void markAutoTriggered(long atMs) {
        autoState =
                new AutoTriggerState(
                        autoState.enabled(),
                        autoState.mode(),
                        autoState.thresholdMinor(),
                        atMs);
        save();
    }

    /** Pure-Java progress bar: {@code [■■■■■■□□□□] 60%} (clamped fill, exact percent). */
    public static String formatGauge(long balanceMinor, long goalMinor, int width) {
        int safeWidth = Math.max(4, Math.min(20, width));
        long safeBal = Math.max(0L, balanceMinor);
        if (goalMinor <= 0L) {
            return "[" + "■".repeat(safeWidth) + "] 100%";
        }
        java.math.BigInteger biBal = java.math.BigInteger.valueOf(safeBal);
        java.math.BigInteger biGoal = java.math.BigInteger.valueOf(goalMinor);
        java.math.BigInteger pct = biBal.multiply(java.math.BigInteger.valueOf(100L)).divide(biGoal);
        int filled =
                safeBal >= goalMinor
                        ? safeWidth
                        : biBal.multiply(java.math.BigInteger.valueOf(safeWidth))
                                .divide(biGoal)
                                .min(java.math.BigInteger.valueOf(safeWidth))
                                .intValue();
        filled = Math.max(0, Math.min(safeWidth, filled));
        String bar = "■".repeat(filled) + "□".repeat(safeWidth - filled);
        if (safeBal >= goalMinor) {
            return "[" + bar + "] " + pct + "%（目標達成！）";
        }
        return "[" + bar + "] " + pct + "%";
    }
}
