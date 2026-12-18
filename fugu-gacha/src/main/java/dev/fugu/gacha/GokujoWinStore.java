package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** Durable real-world prize wins for GOKUJO — OP fulfills offline. */
public final class GokujoWinStore {
    public record Claim(
            String claimId,
            UUID playerId,
            String playerName,
            String prizeId,
            String prizeLabel,
            long createdAtMs,
            boolean fulfilled,
            String fulfilledBy,
            long fulfilledAtMs,
            String note) {}

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private volatile GachaLedgerDb ledger;

    public GokujoWinStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "gokujo-wins.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    /** B-248: ledger gokujo_wins is the authority when bound. */
    public void bindLedger(GachaLedgerDb ledgerDb) {
        this.ledger = ledgerDb;
    }

    public Optional<Claim> recordWin(
            UUID playerId, String playerName, GokujoPrizePool.Prize prize) {
        return recordWin(playerId, playerName, prize, null);
    }

    public Optional<Claim> recordWin(
            UUID playerId, String playerName, GokujoPrizePool.Prize prize, String consumptionAttemptId) {
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()) {
                logger.severe("GOKUJO WIN RECORD FAILED player=" + playerName + " (ledger unavailable)");
                return Optional.empty();
            }
            String claimId = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            try {
                ledger.insertGokujoWin(
                        new GachaLedgerDb.GokujoWinRow(
                                claimId, consumptionAttemptId, playerId.toString(), playerName,
                                prize.id(), prize.label(), now, false, null, 0L, null, now));
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "GOKUJO WIN RECORD FAILED player=" + playerName, ex);
                return Optional.empty();
            }
            return Optional.of(
                    new Claim(claimId, playerId, playerName, prize.id(), prize.label(), now, false,
                            null, 0L, null));
        }
        String claimId = UUID.randomUUID().toString().substring(0, 8);
        long now = System.currentTimeMillis();
        String path = "claims." + claimId;
        yaml.set(path + ".playerId", playerId.toString());
        yaml.set(path + ".playerName", playerName);
        yaml.set(path + ".prizeId", prize.id());
        yaml.set(path + ".prizeLabel", prize.label());
        yaml.set(path + ".createdAtMs", now);
        yaml.set(path + ".fulfilled", false);
        if (!save()) {
            yaml.set(path, null);
            logger.severe(
                    "GOKUJO WIN RECORD FAILED player="
                            + playerName
                            + " prize="
                            + prize.id()
                            + " (gokujo-wins.yml is not writable)");
            return Optional.empty();
        }
        return Optional.of(
                new Claim(
                        claimId, playerId, playerName, prize.id(), prize.label(), now, false, null,
                        0L, null));
    }

    public List<Claim> listOpen() {
        return listAll().stream().filter(c -> !c.fulfilled()).toList();
    }

    public List<Claim> listAll() {
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()) {
                return List.of();
            }
            List<Claim> out = new ArrayList<>();
            for (GachaLedgerDb.GokujoWinRow row : ledger.listGokujoWins()) {
                fromLedgerRow(row).ifPresent(out::add);
            }
            out.sort(Comparator.comparingLong(Claim::createdAtMs));
            return out;
        }
        List<Claim> out = new ArrayList<>();
        ConfigurationSection root = yaml.getConfigurationSection("claims");
        if (root == null) {
            return List.of();
        }
        for (String id : root.getKeys(false)) {
            read(id).ifPresent(out::add);
        }
        out.sort(Comparator.comparingLong(Claim::createdAtMs));
        return out;
    }

    public Optional<Claim> get(String claimId) {
        if (claimId == null || claimId.isBlank()) {
            return Optional.empty();
        }
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()) {
                return Optional.empty();
            }
            return ledger.getGokujoWin(claimId.trim()).flatMap(this::fromLedgerRow);
        }
        return read(claimId.trim());
    }

    private Optional<Claim> fromLedgerRow(GachaLedgerDb.GokujoWinRow row) {
        try {
            return Optional.of(
                    new Claim(
                            row.claimId(), UUID.fromString(row.playerUuid()), row.playerName(),
                            row.prizeId(), row.prizeLabel(), row.createdAtMs(), row.fulfilled(),
                            row.fulfilledBy(), row.fulfilledAtMs(), row.note()));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    public Optional<Claim> fulfill(String claimId, String by, String note) {
        Optional<Claim> existing = get(claimId);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        Claim c = existing.get();
        if (c.fulfilled()) {
            return Optional.of(c);
        }
        long now = System.currentTimeMillis();
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()
                    || !ledger.updateGokujoFulfilled(
                            c.claimId(), by == null ? "?" : by, note == null ? "" : note, now)) {
                logger.severe("GOKUJO FULFILL RECORD FAILED claim=" + c.claimId());
                return Optional.empty();
            }
            return Optional.of(
                    new Claim(
                            c.claimId(), c.playerId(), c.playerName(), c.prizeId(), c.prizeLabel(),
                            c.createdAtMs(), true, by, now, note));
        }
        String path = "claims." + c.claimId();
        yaml.set(path + ".fulfilled", true);
        yaml.set(path + ".fulfilledBy", by == null ? "?" : by);
        yaml.set(path + ".fulfilledAtMs", now);
        yaml.set(path + ".note", note == null ? "" : note);
        if (!save()) {
            yaml.set(path + ".fulfilled", false);
            yaml.set(path + ".fulfilledBy", null);
            yaml.set(path + ".fulfilledAtMs", null);
            yaml.set(path + ".note", null);
            logger.severe("GOKUJO FULFILL RECORD FAILED claim=" + c.claimId());
            return Optional.empty();
        }
        return Optional.of(
                new Claim(
                        c.claimId(), c.playerId(), c.playerName(), c.prizeId(), c.prizeLabel(),
                        c.createdAtMs(), true, by, now, note));
    }

    public boolean save() {
        if (ledger != null) {
            return true;
        }
        if (file.getParentFile() != null
                && new File(file.getParentFile(), "gacha-ledger.db").isFile()) {
            return true; // migrated to ledger gokujo_wins; do not recreate legacy YAML
        }
        try {
            yaml.save(file);
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "gokujo-wins.yml save failed", ex);
            return false;
        }
    }

    private Optional<Claim> read(String claimId) {
        ConfigurationSection section = yaml.getConfigurationSection("claims." + claimId);
        if (section == null) {
            return Optional.empty();
        }
        String playerIdRaw = section.getString("playerId");
        if (playerIdRaw == null) {
            return Optional.empty();
        }
        UUID playerId;
        try {
            playerId = UUID.fromString(playerIdRaw);
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
        return Optional.of(
                new Claim(
                        claimId,
                        playerId,
                        section.getString("playerName", "?"),
                        section.getString("prizeId", "?"),
                        section.getString("prizeLabel", "?"),
                        section.getLong("createdAtMs", 0L),
                        section.getBoolean("fulfilled", false),
                        section.getString("fulfilledBy"),
                        section.getLong("fulfilledAtMs", 0L),
                        section.getString("note")));
    }
}
