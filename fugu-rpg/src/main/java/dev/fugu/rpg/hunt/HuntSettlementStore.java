package dev.fugu.rpg.hunt;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable record of an unfinished hunt settlement (BUG-036 / P-017).
 *
 * <p>When the {@link HuntRewardOutbox} cannot save a reward, the decided roll and every leg's
 * idempotency key must still survive a hard crash. This store owns
 * {@code hunt-pending-settlement.yml} (atomic temp+move) and is independent from the outbox file so
 * the two can fail separately. {@link #clear()} only removes the record after every reward was
 * settled or durably queued.
 */
public final class HuntSettlementStore {
    public static final String FILE_NAME = "hunt-pending-settlement.yml";
    private static final int VERSION = 1;

    /** Test seam: replaces the built-in atomic YAML writer. */
    public interface SaveHook {
        boolean save(File target, Snapshot snapshot);
    }

    /** One player's decided reward (the roll is fixed here so a restart cannot re-roll). */
    public record Intent(
            UUID playerId,
            String playerName,
            int coins,
            String ticket,
            boolean damageMvp,
            boolean supportMvp) {}

    /** A participant who earned no reward; kept only for the one-time notice. */
    public record NonParticipant(UUID playerId, String playerName) {}

    /** Full record needed to resume a settlement after a crash. */
    public record Snapshot(
            String encounterId,
            List<Intent> intents,
            List<NonParticipant> nonParticipants,
            Set<String> settledLegs,
            Set<String> notified) {}

    private final File file;
    private final Logger logger;
    private final SaveHook saveHook;

    /** Production constructor: {@code <dataFolder>/hunt-pending-settlement.yml}. */
    public HuntSettlementStore(File dataFolder, Logger logger) {
        this(new File(dataFolder, FILE_NAME), logger, null);
    }

    /** Explicit file (tests) and/or a save hook to inject storage failures. */
    public HuntSettlementStore(File file, Logger logger, SaveHook saveHook) {
        this.file = file;
        this.logger = logger;
        this.saveHook = saveHook;
    }

    public File file() {
        return file;
    }

    public boolean exists() {
        return file != null && Files.isRegularFile(file.toPath());
    }

    /** Reads the unfinished settlement, or {@code null} when there is none / it is unusable. */
    public synchronized Snapshot load() {
        if (file == null || !Files.isRegularFile(file.toPath())) {
            return null;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            String encounterId = yaml.getString("encounter", "");
            if (encounterId == null || encounterId.isBlank()) {
                return null;
            }
            List<Intent> intents = new ArrayList<>();
            for (Map<?, ?> row : yaml.getMapList("intents")) {
                Intent intent = readIntent(row);
                if (intent != null) {
                    intents.add(intent);
                }
            }
            List<NonParticipant> nonParticipants = new ArrayList<>();
            for (Map<?, ?> row : yaml.getMapList("non-participants")) {
                NonParticipant np = readNonParticipant(row);
                if (np != null) {
                    nonParticipants.add(np);
                }
            }
            return new Snapshot(
                    encounterId,
                    List.copyOf(intents),
                    List.copyOf(nonParticipants),
                    Set.copyOf(readStrings(yaml.getStringList("settled-legs"))),
                    Set.copyOf(readStrings(yaml.getStringList("notified"))));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "hunt settlement load failed", ex);
            return null;
        }
    }

    /**
     * Atomically persists the settlement. Returns {@code false} on any IO problem so the caller can
     * avoid an irreversible grant before the decision is durable.
     */
    public synchronized boolean save(Snapshot snapshot) {
        if (snapshot == null
                || snapshot.encounterId() == null
                || snapshot.encounterId().isBlank()) {
            return false;
        }
        if (saveHook != null) {
            try {
                return saveHook.save(file, snapshot);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "hunt settlement save hook failed", ex);
                return false;
            }
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("version", VERSION);
        yaml.set("encounter", snapshot.encounterId());
        List<Map<String, Object>> intents = new ArrayList<>(snapshot.intents().size());
        for (Intent intent : snapshot.intents()) {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("player", intent.playerId().toString());
            row.put("name", intent.playerName());
            row.put("coins", intent.coins());
            row.put("ticket", intent.ticket());
            row.put("damage-mvp", intent.damageMvp());
            row.put("support-mvp", intent.supportMvp());
            intents.add(row);
        }
        yaml.set("intents", intents);
        yaml.set("settled-legs", new ArrayList<>(snapshot.settledLegs()));
        yaml.set("notified", new ArrayList<>(snapshot.notified()));
        List<Map<String, Object>> nonParticipants =
                new ArrayList<>(snapshot.nonParticipants().size());
        for (NonParticipant np : snapshot.nonParticipants()) {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("player", np.playerId().toString());
            row.put("name", np.playerName());
            nonParticipants.add(row);
        }
        yaml.set("non-participants", nonParticipants);
        try {
            Path target = file.toPath();
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            yaml.save(tmp.toFile());
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "hunt settlement save failed", ex);
            return false;
        }
    }

    /**
     * Deletes the record; {@code true} only when the file is really gone. An unfinished record must
     * never be cleared, so callers check this result before closing the encounter.
     */
    public synchronized boolean clear() {
        if (file == null) {
            return true;
        }
        try {
            Files.deleteIfExists(file.toPath());
            return !Files.exists(file.toPath());
        } catch (IOException ex) {
            logger.log(Level.WARNING, "hunt settlement clear failed", ex);
            return false;
        }
    }

    private static Intent readIntent(Map<?, ?> row) {
        if (row == null) {
            return null;
        }
        UUID playerId = uuid(row.get("player"));
        if (playerId == null) {
            return null;
        }
        Object coins = row.get("coins");
        Object damage = row.get("damage-mvp");
        Object support = row.get("support-mvp");
        return new Intent(
                playerId,
                text(row.get("name")),
                coins instanceof Number number ? number.intValue() : 0,
                text(row.get("ticket")),
                damage instanceof Boolean bool && bool,
                support instanceof Boolean bool && bool);
    }

    private static NonParticipant readNonParticipant(Map<?, ?> row) {
        if (row == null) {
            return null;
        }
        UUID playerId = uuid(row.get("player"));
        return playerId == null ? null : new NonParticipant(playerId, text(row.get("name")));
    }

    private static UUID uuid(Object raw) {
        if (!(raw instanceof String text) || text.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(text.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw);
    }

    private static Set<String> readStrings(List<String> rows) {
        Set<String> out = new LinkedHashSet<>();
        if (rows == null) {
            return out;
        }
        for (String row : rows) {
            if (row != null && !row.isBlank()) {
                out.add(row.trim());
            }
        }
        return out;
    }
}
