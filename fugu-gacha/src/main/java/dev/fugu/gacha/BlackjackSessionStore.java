package dev.fugu.gacha;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable write-ahead atomic YAML store for Blackjack hands and SETTLING states (P-009).
 */
final class BlackjackSessionStore {
    record StoredSession(
            UUID playerId,
            long stakeMinor,
            String stakeHold,
            String doubleHold,
            String insuranceHold,
            long insuranceMinor,
            List<BlackjackMath.Card> shoe,
            List<BlackjackMath.Card> playerCards,
            List<BlackjackMath.Card> dealerCards,
            boolean doubled,
            boolean awaitingPlayer,
            boolean awaitingInsurance,
            boolean settling,
            BlackjackMath.Outcome outcome,
            boolean stakeHoldDone,
            boolean doubleHoldDone,
            boolean winTransferDone,
            boolean insHoldDone,
            boolean insWinTransferDone,
            long createdAtMs) {
        boolean tracksOperationId(String opId) {
            if (opId == null) {
                return false;
            }
            return opId.equals(stakeHold)
                    || opId.equals(doubleHold)
                    || opId.equals(insuranceHold);
        }
    }

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final BooleanSupplier saveHook;
    private final Map<UUID, StoredSession> byPlayer = new LinkedHashMap<>();

    BlackjackSessionStore(File dataFolder, Logger logger) {
        this(dataFolder, logger, null);
    }

    BlackjackSessionStore(File dataFolder, Logger logger, BooleanSupplier saveHook) {
        this.file = new File(Objects.requireNonNull(dataFolder, "dataFolder"), "blackjack-sessions.yml");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.saveHook = saveHook;
        this.yaml = YamlConfiguration.loadConfiguration(file);
        loadAll();
    }

    synchronized boolean put(StoredSession session) {
        Objects.requireNonNull(session, "session");
        StoredSession prev = byPlayer.get(session.playerId());
        writeSection(session);
        if (!saveAtomic()) {
            if (prev != null) {
                writeSection(prev);
            } else {
                yaml.set("sessions." + session.playerId(), null);
            }
            return false;
        }
        byPlayer.put(session.playerId(), session);
        return true;
    }

    synchronized StoredSession get(UUID playerId) {
        return byPlayer.get(playerId);
    }

    synchronized boolean remove(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        StoredSession prev = byPlayer.get(playerId);
        if (prev == null) {
            return true;
        }
        yaml.set("sessions." + playerId, null);
        if (!saveAtomic()) {
            writeSection(prev);
            return false;
        }
        byPlayer.remove(playerId);
        return true;
    }

    synchronized List<StoredSession> all() {
        return new ArrayList<>(byPlayer.values());
    }

    synchronized boolean isTrackedHold(String operationId) {
        if (operationId == null) {
            return false;
        }
        for (StoredSession s : byPlayer.values()) {
            if (s.tracksOperationId(operationId)) {
                return true;
            }
        }
        return false;
    }

    void save() {
        saveAtomic();
    }

    synchronized boolean saveAtomic() {
        if (saveHook != null && !saveHook.getAsBoolean()) {
            return false;
        }
        return GachaAtomicYaml.save(file, yaml, logger, "blackjack-sessions.yml");
    }

    private void loadAll() {
        byPlayer.clear();
        ConfigurationSection sec = yaml.getConfigurationSection("sessions");
        if (sec == null) {
            return;
        }
        for (String key : sec.getKeys(false)) {
            ConfigurationSection row = sec.getConfigurationSection(key);
            if (row == null) {
                continue;
            }
            try {
                UUID playerId = UUID.fromString(key);
                String stakeHold = row.getString("stakeHold");
                if (stakeHold == null || stakeHold.isBlank()) {
                    continue;
                }
                String outcomeRaw = row.getString("outcome");
                BlackjackMath.Outcome outcome =
                        outcomeRaw == null ? null : BlackjackMath.Outcome.valueOf(outcomeRaw);
                byPlayer.put(
                        playerId,
                        new StoredSession(
                                playerId,
                                row.getLong("stakeMinor", 0L),
                                stakeHold,
                                row.getString("doubleHold"),
                                row.getString("insuranceHold"),
                                row.getLong("insuranceMinor", 0L),
                                decodeCards(row.getStringList("shoe")),
                                decodeCards(row.getStringList("playerCards")),
                                decodeCards(row.getStringList("dealerCards")),
                                row.getBoolean("doubled", false),
                                row.getBoolean("awaitingPlayer", false),
                                row.getBoolean("awaitingInsurance", false),
                                row.getBoolean("settling", false),
                                outcome,
                                row.getBoolean("stakeHoldDone", false),
                                row.getBoolean("doubleHoldDone", false),
                                row.getBoolean("winTransferDone", false),
                                row.getBoolean("insHoldDone", false),
                                row.getBoolean("insWinTransferDone", false),
                                row.getLong("createdAtMs", 0L)));
            } catch (IllegalArgumentException ex) {
                logger.warning("blackjack-sessions.yml skip corrupt key=" + key);
            }
        }
    }

    private void writeSection(StoredSession session) {
        String path = "sessions." + session.playerId();
        yaml.set(path + ".stakeMinor", session.stakeMinor());
        yaml.set(path + ".stakeHold", session.stakeHold());
        yaml.set(path + ".doubleHold", session.doubleHold());
        yaml.set(path + ".insuranceHold", session.insuranceHold());
        yaml.set(path + ".insuranceMinor", session.insuranceMinor());
        yaml.set(path + ".shoe", encodeCards(session.shoe()));
        yaml.set(path + ".playerCards", encodeCards(session.playerCards()));
        yaml.set(path + ".dealerCards", encodeCards(session.dealerCards()));
        yaml.set(path + ".doubled", session.doubled());
        yaml.set(path + ".awaitingPlayer", session.awaitingPlayer());
        yaml.set(path + ".awaitingInsurance", session.awaitingInsurance());
        yaml.set(path + ".settling", session.settling());
        yaml.set(path + ".outcome", session.outcome() == null ? null : session.outcome().name());
        yaml.set(path + ".stakeHoldDone", session.stakeHoldDone());
        yaml.set(path + ".doubleHoldDone", session.doubleHoldDone());
        yaml.set(path + ".winTransferDone", session.winTransferDone());
        yaml.set(path + ".insHoldDone", session.insHoldDone());
        yaml.set(path + ".insWinTransferDone", session.insWinTransferDone());
        yaml.set(path + ".createdAtMs", session.createdAtMs());
    }

    private static List<String> encodeCards(List<BlackjackMath.Card> cards) {
        if (cards == null || cards.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(cards.size());
        for (BlackjackMath.Card card : cards) {
            out.add(card.rank() + "-" + card.suit().name());
        }
        return out;
    }

    private static List<BlackjackMath.Card> decodeCards(List<String> raw) {
        List<BlackjackMath.Card> out = new ArrayList<>(raw.size());
        for (String entry : raw) {
            int sep = entry.indexOf('-');
            if (sep <= 0 || sep >= entry.length() - 1) {
                continue;
            }
            int rank = Integer.parseInt(entry.substring(0, sep));
            BlackjackMath.Suit suit = BlackjackMath.Suit.valueOf(entry.substring(sep + 1));
            out.add(new BlackjackMath.Card(rank, suit));
        }
        return out;
    }
}
