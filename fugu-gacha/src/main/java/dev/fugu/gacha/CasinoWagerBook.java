package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Per player, per Tokyo day, how much casino stake has already been locked. */
final class CasinoWagerBook {
    record Reservation(String playerId, String dayKey, long amountMinor) {}

    private final File file;
    private final Logger logger;
    private final Map<String, Long> wagered = new LinkedHashMap<>();
    private final Map<String, Reservation> pending = new LinkedHashMap<>();

    CasinoWagerBook(File file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    static CasinoWagerBook load(File file, Logger logger) {
        CasinoWagerBook book = new CasinoWagerBook(file, logger);
        if (!file.isFile()) {
            return book;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection wageredSec = yaml.getConfigurationSection("wagered");
        if (wageredSec != null) {
            for (String playerId : wageredSec.getKeys(false)) {
                ConfigurationSection days = wageredSec.getConfigurationSection(playerId);
                if (days == null) {
                    continue;
                }
                for (String storedDay : days.getKeys(false)) {
                    long amount = days.getLong(storedDay, 0L);
                    if (amount > 0L) {
                        book.wagered.put(key(playerId, isoDay(storedDay)), amount);
                    }
                }
            }
        }
        ConfigurationSection pendingSec = yaml.getConfigurationSection("pending");
        if (pendingSec != null) {
            for (String operationId : pendingSec.getKeys(false)) {
                ConfigurationSection row = pendingSec.getConfigurationSection(operationId);
                if (row == null) {
                    continue;
                }
                String playerId = row.getString("player");
                String dayKey = isoDay(row.getString("day"));
                long amount = row.getLong("amount", 0L);
                if (playerId == null || playerId.isBlank() || dayKey == null || dayKey.isBlank() || amount <= 0L) {
                    continue;
                }
                book.pending.put(operationId, new Reservation(playerId, dayKey, amount));
            }
        }
        return book;
    }

    synchronized long wagered(String playerId, String dayKey) {
        return wagered.getOrDefault(key(playerId, dayKey), 0L);
    }

    synchronized long remaining(String playerId, String dayKey, long limitMinor) {
        long used = wagered(playerId, dayKey);
        if (used >= limitMinor) {
            return 0L;
        }
        return limitMinor - used;
    }

    synchronized Optional<Reservation> tryReserve(String playerId, String dayKey, long amountMinor, long limitMinor) {
        if (playerId == null || playerId.isBlank() || dayKey == null || dayKey.isBlank()) {
            return Optional.empty();
        }
        if (amountMinor <= 0L || limitMinor < 0L) {
            return Optional.empty();
        }
        long used = wagered(playerId, dayKey);
        if (used > limitMinor || amountMinor > limitMinor - used) {
            return Optional.empty();
        }
        wagered.put(key(playerId, dayKey), used + amountMinor);
        return Optional.of(new Reservation(playerId, dayKey, amountMinor));
    }

    synchronized void refund(Reservation reservation) {
        if (subtract(reservation)) {
            save();
        }
    }

    /** Hold is open. A later void (orphan release) returns this day's budget. */
    synchronized void attach(Reservation reservation, String operationId) {
        if (reservation == null || operationId == null || operationId.isBlank()) {
            return;
        }
        pending.put(operationId, reservation);
        save();
    }

    /** Bet finished. Usage stays; the hold is no longer voidable. */
    synchronized void commit(String operationId) {
        if (operationId == null) {
            return;
        }
        if (pending.remove(operationId) != null) {
            save();
        }
    }

    /** Hold was released because the bet never settled. Returns the budget once. */
    synchronized void voidHold(String operationId) {
        if (operationId == null) {
            return;
        }
        Reservation reservation = pending.remove(operationId);
        if (reservation == null) {
            return;
        }
        subtract(reservation);
        save();
    }

    synchronized java.util.Set<java.util.UUID> pendingPlayerIds() {
        java.util.Set<java.util.UUID> ids = new java.util.LinkedHashSet<>();
        for (Reservation reservation : pending.values()) {
            try {
                ids.add(java.util.UUID.fromString(reservation.playerId()));
            } catch (IllegalArgumentException ignored) {
                // skip malformed id
            }
        }
        return ids;
    }

    private boolean subtract(Reservation reservation) {
        if (reservation == null || reservation.amountMinor() <= 0L) {
            return false;
        }
        String mapKey = key(reservation.playerId(), reservation.dayKey());
        long used = wagered.getOrDefault(mapKey, 0L);
        long next = used - reservation.amountMinor();
        if (next > 0L) {
            wagered.put(mapKey, next);
        } else {
            wagered.remove(mapKey);
        }
        return true;
    }

    synchronized void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<String, Long> entry : wagered.entrySet()) {
            int split = entry.getKey().indexOf('|');
            if (split <= 0 || split >= entry.getKey().length() - 1) {
                continue;
            }
            String playerId = entry.getKey().substring(0, split);
            String dayKey = entry.getKey().substring(split + 1);
            yaml.set("wagered." + playerId + "." + yamlDay(dayKey), entry.getValue());
        }
        for (Map.Entry<String, Reservation> entry : pending.entrySet()) {
            Reservation reservation = entry.getValue();
            String base = "pending." + entry.getKey();
            yaml.set(base + ".player", reservation.playerId());
            yaml.set(base + ".day", yamlDay(reservation.dayKey()));
            yaml.set(base + ".amount", reservation.amountMinor());
        }
        saveAtomicYaml(yaml);
    }

    synchronized boolean saveAtomic() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<String, Long> entry : wagered.entrySet()) {
            int split = entry.getKey().indexOf('|');
            if (split <= 0 || split >= entry.getKey().length() - 1) {
                continue;
            }
            String playerId = entry.getKey().substring(0, split);
            String dayKey = entry.getKey().substring(split + 1);
            yaml.set("wagered." + playerId + "." + yamlDay(dayKey), entry.getValue());
        }
        for (Map.Entry<String, Reservation> entry : pending.entrySet()) {
            Reservation reservation = entry.getValue();
            String base = "pending." + entry.getKey();
            yaml.set(base + ".player", reservation.playerId());
            yaml.set(base + ".day", yamlDay(reservation.dayKey()));
            yaml.set(base + ".amount", reservation.amountMinor());
        }
        return saveAtomicYaml(yaml);
    }

    private boolean saveAtomicYaml(YamlConfiguration yaml) {
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            File tmp = new File(parent, file.getName() + ".tmp");
            yaml.save(tmp);
            try {
                java.nio.file.Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                java.nio.file.Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "casino-wagers.yml save failed", ex);
            return false;
        }
    }

    private static String key(String playerId, String dayKey) {
        return playerId + "|" + dayKey;
    }

    /** YAML would treat {@code 2026-10-17} as a date. Underscores stay a plain key. */
    private static String yamlDay(String dayKey) {
        return dayKey == null ? "" : dayKey.replace('-', '_');
    }

    private static String isoDay(String stored) {
        return stored == null ? "" : stored.replace('_', '-');
    }
}
