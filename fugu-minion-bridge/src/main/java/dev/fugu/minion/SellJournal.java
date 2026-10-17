package dev.fugu.minion;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * One file per removed-but-not-yet-posted batch. Written only after the chest items are gone, and
 * deleted only after the ledger accepts the same operation id.
 */
public final class SellJournal {
    private static final String PREFIX = "minion-sell-";

    private final Path dir;
    private final Logger logger;

    public SellJournal(Path dir, Logger logger) {
        this.dir = dir;
        this.logger = logger;
    }

    public record Sale(String targetId, int quantity, long amountMinor) {}

    public record Pending(
            String operationId, UUID owner, String dayKey, long amountMinor, String currencyId, List<Sale> sales) {
        public Pending {
            sales = sales == null ? List.of() : List.copyOf(sales);
        }

        public Pending(String operationId, UUID owner, String dayKey, long amountMinor, String currencyId) {
            this(operationId, owner, dayKey, amountMinor, currencyId, List.of());
        }
    }

    public boolean write(Pending pending) {
        if (!valid(pending)) {
            return false;
        }
        Path file = file(pending.operationId());
        if (file == null) {
            return false;
        }
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        try {
            Files.createDirectories(dir);
            try (BufferedWriter writer = Files.newBufferedWriter(tmp)) {
                writer.write("v1");
                writer.newLine();
                writer.write("REMOVED");
                writer.newLine();
                writer.write(pending.operationId());
                writer.newLine();
                writer.write(pending.owner().toString());
                writer.newLine();
                writer.write(pending.dayKey());
                writer.newLine();
                writer.write(Long.toString(pending.amountMinor()));
                writer.newLine();
                writer.write(pending.currencyId());
                writer.newLine();
                for (Sale sale : pending.sales()) {
                    writer.write("sale " + sale.targetId() + " " + sale.quantity() + " " + sale.amountMinor());
                    writer.newLine();
                }
            }
            move(tmp, file);
            return true;
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // The caller puts the items back.
            }
            logger.warning("minion sell journal write failed op=" + pending.operationId());
            return false;
        }
    }

    public List<Pending> load() {
        ArrayList<Pending> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.txt")) {
            for (Path file : stream) {
                Pending pending = read(file);
                if (pending != null) {
                    out.add(pending);
                }
            }
        } catch (IOException ex) {
            logger.warning("minion sell journal unreadable");
        }
        return out;
    }

    public void delete(String operationId) {
        Path file = file(operationId);
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ex) {
            logger.warning("minion sell journal delete failed op=" + operationId);
        }
    }

    private Pending read(Path file) {
        try {
            List<String> lines = Files.readAllLines(file);
            if (lines.size() < 7 || !"v1".equals(lines.get(0).trim()) || !"REMOVED".equals(lines.get(1).trim())) {
                logger.warning("minion sell journal skipped " + file.getFileName());
                return null;
            }
            String op = lines.get(2).trim();
            UUID owner = UUID.fromString(lines.get(3).trim());
            String day = lines.get(4).trim();
            long amount = Long.parseLong(lines.get(5).trim());
            String currency = lines.get(6).trim();
            ArrayList<Sale> sales = new ArrayList<>();
            for (int i = 7; i < lines.size(); i++) {
                Sale sale = sale(lines.get(i));
                if (sale == null) {
                    logger.warning("minion sell journal skipped " + file.getFileName());
                    return null;
                }
                sales.add(sale);
            }
            Pending pending = new Pending(op, owner, day, amount, currency, sales);
            if (!valid(pending) || !file.getFileName().toString().equals(op + ".txt")) {
                logger.warning("minion sell journal skipped " + file.getFileName());
                return null;
            }
            return pending;
        } catch (IOException | RuntimeException ex) {
            logger.warning("minion sell journal skipped " + file.getFileName());
            return null;
        }
    }

    private Path file(String operationId) {
        if (!operationId(operationId)) {
            return null;
        }
        Path file = dir.resolve(operationId + ".txt").normalize();
        if (!file.startsWith(dir.normalize())) {
            return null;
        }
        return file;
    }

    private static Sale sale(String line) {
        if (line == null) {
            return null;
        }
        String[] parts = line.trim().split(" ");
        if (parts.length != 4 || !"sale".equals(parts[0]) || parts[1].isBlank() || parts[1].indexOf(' ') >= 0) {
            return null;
        }
        try {
            int qty = Integer.parseInt(parts[2]);
            long minor = Long.parseLong(parts[3]);
            if (qty < 1 || minor < 0L) {
                return null;
            }
            return new Sale(parts[1], qty, minor);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static boolean valid(Pending pending) {
        return pending != null
                && operationId(pending.operationId())
                && pending.owner() != null
                && pending.dayKey() != null
                && pending.dayKey().matches("\\d{4}-\\d{2}-\\d{2}")
                && pending.amountMinor() > 0L
                && pending.currencyId() != null
                && !pending.currencyId().isBlank()
                && !pending.currencyId().contains(" ");
    }

    static boolean operationId(String value) {
        return value != null && value.matches(PREFIX + "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    }

    private static void move(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
