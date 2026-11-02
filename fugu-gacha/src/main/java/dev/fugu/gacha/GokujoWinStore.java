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

    public GokujoWinStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "gokujo-wins.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    public Optional<Claim> recordWin(
            UUID playerId, String playerName, GokujoPrizePool.Prize prize) {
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
            // Never hand out a claim id that is not durable.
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
                        claimId,
                        playerId,
                        playerName,
                        prize.id(),
                        prize.label(),
                        now,
                        false,
                        null,
                        0L,
                        null));
    }

    public List<Claim> listOpen() {
        return listAll().stream().filter(c -> !c.fulfilled()).toList();
    }

    public List<Claim> listAll() {
        ConfigurationSection root = yaml.getConfigurationSection("claims");
        if (root == null) {
            return List.of();
        }
        List<Claim> out = new ArrayList<>();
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
        return read(claimId.trim());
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
                        c.claimId(),
                        c.playerId(),
                        c.playerName(),
                        c.prizeId(),
                        c.prizeLabel(),
                        c.createdAtMs(),
                        true,
                        by,
                        now,
                        note));
    }

    public boolean save() {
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
