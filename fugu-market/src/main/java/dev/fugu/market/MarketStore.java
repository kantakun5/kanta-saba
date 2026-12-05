package dev.fugu.market;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One text file, replaced only after a forced flush. A torn temp file never becomes the book. An
 * unreadable existing file throws so the plugin can refuse to start empty.
 */
public final class MarketStore {
    private final Path file;

    public MarketStore(Path file) {
        this.file = file;
    }

    public MarketBook load(String dayKey) throws IOException {
        MarketBook book = new MarketBook();
        if (!Files.exists(file)) {
            book.ensure(dayKey);
            return book;
        }
        List<String> lines = Files.readAllLines(file);
        if (lines.isEmpty() || !"v1".equals(lines.get(0).trim())) {
            throw new IOException("bad market book");
        }
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            apply(book, line);
        }
        book.ensure(dayKey);
        book.pruneStaleData(System.currentTimeMillis(), dayKey);
        return book;
    }

    public synchronized void save(MarketBook book) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        Files.writeString(tmp, encode(book));
        try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static String encode(MarketBook book) {
        StringBuilder out = new StringBuilder();
        out.append("v1\n");
        out.append("seed ").append(book.seed).append('\n');
        out.append("escrow ").append(book.escrowMinor).append('\n');
        out.append("issueDay ").append(blank(book.issueDay)).append('\n');
        out.append("issued ").append(book.issuedMinor).append('\n');
        out.append("jobsDay ").append(blank(book.jobsDay)).append('\n');
        out.append("jobsSample ").append(book.jobsSampleMinor).append('\n');
        out.append("mob ").append(book.mobPending).append('\n');
        out.append("players ");
        if (book.knownPlayers.isEmpty()) {
            out.append('-');
        } else {
            boolean first = true;
            for (String id : book.knownPlayers) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(id);
            }
        }
        out.append('\n');
        for (MarketBook.Inst inst : book.instruments.values()) {
            out.append("I ")
                    .append(inst.id)
                    .append(' ')
                    .append(inst.index)
                    .append(' ')
                    .append(inst.dayOpen)
                    .append(' ')
                    .append(blank(inst.dayKey))
                    .append(' ')
                    .append(inst.generation)
                    .append(' ')
                    .append(inst.updatedAtMs)
                    .append(' ')
                    .append(inst.quotedAtMs)
                    .append(' ')
                    .append(inst.rateScaled)
                    .append(' ')
                    .append(inst.anchorRateScaled)
                    .append(' ')
                    .append(inst.adminBaseline)
                    .append(' ')
                    .append(inst.admin ? 1 : 0)
                    .append(' ')
                    .append(inst.halted ? 1 : 0)
                    .append(' ')
                    .append(token(inst.officialText))
                    .append(' ')
                    .append(token(inst.lastRealToken))
                    .append(' ')
                    .append(inst.lastRealScaled)
                    .append(' ')
                    .append(inst.lastRealQuotedAt)
                    .append(' ')
                    .append(inst.bandHaltUntilMs)
                    .append(' ')
                    .append(inst.fxHaltedAtMs)
                    .append('\n');
            out.append("H ").append(inst.id).append(' ');
            if (inst.history.isEmpty()) {
                out.append('-');
            } else {
                for (int i = 0; i < inst.history.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    out.append(inst.history.get(i));
                }
            }
            out.append('\n');
        }
        for (MarketBook.Pos pos : book.positions.values()) {
            if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
                continue;
            }
            out.append("P ")
                    .append(pos.player)
                    .append(' ')
                    .append(pos.instrument)
                    .append(' ')
                    .append(pos.unitsScaled)
                    .append(' ')
                    .append(pos.costMinor)
                    .append('\n');
        }
        for (var entry : book.profitMinor.entrySet()) {
            out.append("R ").append(entry.getKey().replace('|', ' ')).append(' ').append(entry.getValue()).append('\n');
        }
        for (var entry : book.cooldownUntilMs.entrySet()) {
            out.append("C ").append(entry.getKey().replace('|', ' ')).append(' ').append(entry.getValue()).append('\n');
        }
        for (MarketBook.Order order : book.orders.values()) {
            if (order.status == MarketBook.Status.APPLIED || order.status == MarketBook.Status.FAILED) {
                continue;
            }
            out.append("O ")
                    .append(order.id)
                    .append(' ')
                    .append(order.player)
                    .append(' ')
                    .append(order.instrument)
                    .append(' ')
                    .append(order.side)
                    .append(' ')
                    .append(order.amountMinor)
                    .append(' ')
                    .append(order.generation)
                    .append(' ')
                    .append(order.index)
                    .append(' ')
                    .append(order.status)
                    .append(' ')
                    .append(order.proceedsMinor)
                    .append(' ')
                    .append(order.feeMinor)
                    .append(' ')
                    .append(order.fromEscrowMinor)
                    .append(' ')
                    .append(order.issueMinor)
                    .append(' ')
                    .append(order.profitMinor)
                    .append(' ')
                    .append(order.unitsScaled)
                    .append(' ')
                    .append(order.sweepMinor)
                    .append(' ')
                    .append(blank(order.dayKey))
                    .append(' ')
                    .append(blank(order.holdOperationId))
                    .append('\n');
        }
        return out.toString();
    }

    private static void apply(MarketBook book, String line) throws IOException {
        String[] p = line.split(" ");
        try {
            switch (p[0]) {
                case "seed" -> book.seed = Long.parseLong(p[1]);
                case "escrow" -> book.escrowMinor = Long.parseLong(p[1]);
                case "issueDay" -> book.issueDay = dash(p[1]);
                case "issued" -> book.issuedMinor = Long.parseLong(p[1]);
                case "jobsDay" -> book.jobsDay = dash(p[1]);
                case "jobsSample" -> book.jobsSampleMinor = Long.parseLong(p[1]);
                case "mob" -> book.mobPending = Long.parseLong(p[1]);
                case "players" -> {
                    if (!"-".equals(p[1])) {
                        for (String id : p[1].split(",")) {
                            if (!id.isBlank()) {
                                book.knownPlayers.add(id);
                            }
                        }
                    }
                }
                case "I" -> readInst(book, p);
                case "H" -> readHistory(book, p);
                case "P" -> {
                    MarketBook.Pos pos = new MarketBook.Pos(UUID.fromString(p[1]), p[2]);
                    pos.unitsScaled = Long.parseLong(p[3]);
                    pos.costMinor = Long.parseLong(p[4]);
                    book.positions.put(MarketBook.key(pos.player, pos.instrument), pos);
                }
                case "R" -> book.profitMinor.put(MarketBook.key(UUID.fromString(p[1]), p[2]), Long.parseLong(p[3]));
                case "C" -> book.cooldownUntilMs.put(MarketBook.key(UUID.fromString(p[1]), p[2]), Long.parseLong(p[3]));
                case "O" -> readOrder(book, p);
                default -> throw new IOException("unknown row");
            }
        } catch (RuntimeException ex) {
            throw new IOException("bad market book", ex);
        }
    }

    private static void readInst(MarketBook book, String[] p) {
        MarketBook.Inst inst = new MarketBook.Inst(p[1]);
        inst.index = Long.parseLong(p[2]);
        inst.dayOpen = Long.parseLong(p[3]);
        inst.dayKey = dash(p[4]);
        inst.generation = Long.parseLong(p[5]);
        inst.updatedAtMs = Long.parseLong(p[6]);
        inst.quotedAtMs = Long.parseLong(p[7]);
        inst.rateScaled = Long.parseLong(p[8]);
        inst.anchorRateScaled = Long.parseLong(p[9]);
        inst.adminBaseline = Long.parseLong(p[10]);
        inst.admin = "1".equals(p[11]);
        inst.halted = "1".equals(p[12]);
        inst.officialText = dash(p[13]);
        inst.lastRealToken = dash(p[14]);
        inst.lastRealScaled = Long.parseLong(p[15]);
        inst.lastRealQuotedAt = Long.parseLong(p[16]);
        inst.bandHaltUntilMs = p.length > 17 ? Long.parseLong(p[17]) : 0L;
        inst.fxHaltedAtMs = p.length > 18 ? Long.parseLong(p[18]) : 0L;
        book.instruments.put(inst.id, inst);
    }

    private static void readHistory(MarketBook book, String[] p) {
        MarketBook.Inst inst = book.instruments.get(p[1]);
        if (inst == null) {
            throw new IllegalArgumentException("history");
        }
        inst.history.clear();
        if ("-".equals(p[2])) {
            return;
        }
        for (String part : p[2].split(",")) {
            inst.history.add(Long.parseLong(part));
        }
    }

    private static void readOrder(MarketBook book, String[] p) {
        MarketBook.Order order = new MarketBook.Order();
        order.id = UUID.fromString(p[1]);
        order.player = UUID.fromString(p[2]);
        order.instrument = p[3];
        order.side = MarketBook.Side.valueOf(p[4]);
        order.amountMinor = Long.parseLong(p[5]);
        order.generation = Long.parseLong(p[6]);
        order.index = Long.parseLong(p[7]);
        order.status = MarketBook.Status.valueOf(p[8]);
        order.proceedsMinor = Long.parseLong(p[9]);
        order.feeMinor = Long.parseLong(p[10]);
        order.fromEscrowMinor = Long.parseLong(p[11]);
        order.issueMinor = Long.parseLong(p[12]);
        order.profitMinor = Long.parseLong(p[13]);
        order.unitsScaled = Long.parseLong(p[14]);
        order.sweepMinor = Long.parseLong(p[15]);
        order.dayKey = dash(p[16]);
        order.holdOperationId = p.length > 17 ? dash(p[17]) : "";
        book.orders.put(order.id, order);
    }

    private static String blank(String raw) {
        return raw == null || raw.isBlank() ? "-" : raw;
    }

    private static String dash(String raw) {
        return raw == null || raw.equals("-") ? "" : raw;
    }

    private static String token(String raw) {
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        if (!raw.matches("[0-9]+(\\.[0-9]+)?")) {
            return "-";
        }
        return raw;
    }

    static List<String> splitForTest(String encoded) {
        List<String> lines = new ArrayList<>();
        for (String line : encoded.split("\n")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        return lines;
    }
}
