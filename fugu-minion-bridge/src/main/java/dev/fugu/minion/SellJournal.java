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

    public record SlotTake(
            UUID worldId,
            int x,
            int y,
            int z,
            int slotIndex,
            String materialKey,
            int beforeCount,
            int takeCount) {}

    public record Preparing(Pending pending, List<SlotTake> takes) {
        public Preparing {
            takes = takes == null ? List.of() : List.copyOf(takes);
        }
    }

    public record Pending(
            String operationId, UUID owner, String dayKey, long amountMinor, String currencyId, List<Sale> sales) {
        public Pending {
            sales = sales == null ? List.of() : List.copyOf(sales);
        }

        public Pending(String operationId, UUID owner, String dayKey, long amountMinor, String currencyId) {
            this(operationId, owner, dayKey, amountMinor, currencyId, List.of());
        }
    }

    /**
     * Write-ahead PREPARING record written BEFORE chest items are removed (BUG-047). Recovery can
     * verify the recorded chest slots to distinguish pre-removal crashes from post-removal crashes.
     */
    public boolean writePreparing(Pending pending, List<SlotTake> takes) {
        if (!valid(pending) || takes == null || takes.isEmpty()) {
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
                writer.write("PREPARING");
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
                for (SlotTake take : takes) {
                    writer.write(
                            "take "
                                    + take.worldId()
                                    + " "
                                    + take.x()
                                    + " "
                                    + take.y()
                                    + " "
                                    + take.z()
                                    + " "
                                    + take.slotIndex()
                                    + " "
                                    + take.materialKey()
                                    + " "
                                    + take.beforeCount()
                                    + " "
                                    + take.takeCount());
                    writer.newLine();
                }
            }
            move(tmp, file);
            return true;
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // nothing removed yet
            }
            logger.warning("minion sell journal preparing write failed op=" + pending.operationId());
            return false;
        }
    }

    /** Atomically promotes a PREPARING record to REMOVED once chest extraction completes. */
    public boolean promoteToRemoved(Pending pending) {
        return write(pending);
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

    public List<Preparing> loadPreparing() {
        ArrayList<Preparing> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.txt")) {
            for (Path file : stream) {
                Preparing prep = readPreparing(file);
                if (prep != null) {
                    out.add(prep);
                }
            }
        } catch (IOException ex) {
            logger.warning("minion sell journal preparing unreadable");
        }
        return out;
    }

    public void quarantine(String operationId) {
        Path file = file(operationId);
        if (file == null || !Files.exists(file)) {
            return;
        }
        Path target = file.resolveSibling(operationId + ".unresolved");
        try {
            move(file, target);
        } catch (IOException ex) {
            logger.warning("minion sell journal quarantine failed op=" + operationId);
        }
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

    private Preparing readPreparing(Path file) {
        try {
            List<String> lines = Files.readAllLines(file);
            if (lines.size() < 7 || !"v1".equals(lines.get(0).trim())) {
                return null;
            }
            if (!"PREPARING".equals(lines.get(1).trim())) {
                return null;
            }
            String op = lines.get(2).trim();
            UUID owner = UUID.fromString(lines.get(3).trim());
            String day = lines.get(4).trim();
            long amount = Long.parseLong(lines.get(5).trim());
            String currency = lines.get(6).trim();
            ArrayList<Sale> sales = new ArrayList<>();
            ArrayList<SlotTake> takes = new ArrayList<>();
            for (int i = 7; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.startsWith("sale ")) {
                    Sale sale = sale(line);
                    if (sale == null) {
                        return null;
                    }
                    sales.add(sale);
                } else if (line.startsWith("take ")) {
                    SlotTake take = slotTake(line);
                    if (take == null) {
                        return null;
                    }
                    takes.add(take);
                } else {
                    return null;
                }
            }
            Pending pending = new Pending(op, owner, day, amount, currency, sales);
            if (!valid(pending) || takes.isEmpty() || !file.getFileName().toString().equals(op + ".txt")) {
                return null;
            }
            return new Preparing(pending, takes);
        } catch (IOException | RuntimeException ex) {
            logger.warning("minion sell journal preparing skipped " + file.getFileName());
            return null;
        }
    }

    private static SlotTake slotTake(String line) {
        if (line == null) {
            return null;
        }
        String[] parts = line.trim().split(" ");
        if (parts.length != 9 || !"take".equals(parts[0]) || parts[6].isBlank()) {
            return null;
        }
        try {
            UUID worldId = UUID.fromString(parts[1]);
            int x = Integer.parseInt(parts[2]);
            int y = Integer.parseInt(parts[3]);
            int z = Integer.parseInt(parts[4]);
            int slot = Integer.parseInt(parts[5]);
            String mat = parts[6];
            int before = Integer.parseInt(parts[7]);
            int take = Integer.parseInt(parts[8]);
            if (slot < 0 || before < 1 || take < 1 || take > before) {
                return null;
            }
            return new SlotTake(worldId, x, y, z, slot, mat, before, take);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Pending read(Path file) {
        try {
            List<String> lines = Files.readAllLines(file);
            if (lines.size() < 7 || !"v1".equals(lines.get(0).trim())) {
                logger.warning("minion sell journal skipped " + file.getFileName());
                return null;
            }
            String state = lines.get(1).trim();
            if ("PREPARING".equals(state)) {
                return null;
            }
            if (!"REMOVED".equals(state)) {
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
