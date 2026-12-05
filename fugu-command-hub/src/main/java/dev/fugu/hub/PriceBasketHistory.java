package dev.fugu.hub;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One line per Tokyo date in the command-hub data folder. Unit prices are minor, per 1 item. */
public final class PriceBasketHistory {
    public static final String FILE_NAME = "bukka-daily.txt";

    private static final int MAX_CHARS = 256 * 1024;
    private static final int MAX_LINE = 4_000;

    public record LoadedFile(PriceBasketHistory history, boolean writable) {}

    private record Snapshot(LocalDate date, Map<String, Long> units) {}

    private static final PriceBasketHistory EMPTY = new PriceBasketHistory(List.of());

    private final List<Snapshot> snapshots;

    private PriceBasketHistory(List<Snapshot> snapshots) {
        this.snapshots = List.copyOf(snapshots);
    }

    public static PriceBasketHistory empty() {
        return EMPTY;
    }

    public Optional<Map<String, Long>> units(LocalDate day) {
        if (day == null) {
            return Optional.empty();
        }
        for (Snapshot snapshot : snapshots) {
            if (snapshot.date.equals(day)) {
                return Optional.of(snapshot.units);
            }
        }
        return Optional.empty();
    }

    public PriceBasketHistory withDay(LocalDate day, Map<String, Long> units) {
        if (day == null) {
            return this;
        }
        Map<String, Long> frozen = freeze(units);
        if (frozen.isEmpty()) {
            return this;
        }
        List<Snapshot> next = new ArrayList<>();
        boolean replaced = false;
        for (Snapshot snapshot : snapshots) {
            if (snapshot.date.equals(day)) {
                next.add(new Snapshot(day, frozen));
                replaced = true;
            } else {
                next.add(snapshot);
            }
        }
        if (!replaced) {
            next.add(new Snapshot(day, frozen));
        }
        next.sort(Comparator.comparing(Snapshot::date));
        return new PriceBasketHistory(next);
    }

    /**
     * Updates {@code day} with {@code units} while retaining already-recorded items for {@code day}
     * that are temporarily absent from {@code units}.
     */
    public PriceBasketHistory mergeDay(LocalDate day, Map<String, Long> units) {
        if (day == null) {
            return this;
        }
        Map<String, Long> incoming = freeze(units);
        if (incoming.isEmpty()) {
            return this;
        }
        Optional<Map<String, Long>> existing = units(day);
        if (existing.isEmpty() || existing.get().isEmpty()) {
            return withDay(day, incoming);
        }
        LinkedHashMap<String, Long> merged = new LinkedHashMap<>(existing.get());
        merged.putAll(incoming);
        return withDay(day, merged);
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj || (obj instanceof PriceBasketHistory other && snapshots.equals(other.snapshots));
    }

    @Override
    public int hashCode() {
        return snapshots.hashCode();
    }

    /** Drops dates strictly before {@code today - (keepDays - 1)}. Later dates stay. */
    public PriceBasketHistory trimmed(LocalDate today, int keepDays) {
        if (today == null || keepDays < 1 || snapshots.isEmpty()) {
            return this;
        }
        LocalDate oldest = today.minusDays(keepDays - 1L);
        List<Snapshot> next = new ArrayList<>();
        for (Snapshot snapshot : snapshots) {
            if (!snapshot.date.isBefore(oldest)) {
                next.add(snapshot);
            }
        }
        if (next.size() == snapshots.size()) {
            return this;
        }
        return new PriceBasketHistory(next);
    }

    public String format(int scale) {
        StringBuilder out = new StringBuilder();
        out.append("# fugu-bukka 1\n");
        out.append("# scale ").append(scale).append('\n');
        for (Snapshot snapshot : snapshots) {
            out.append(snapshot.date);
            for (Map.Entry<String, Long> entry : snapshot.units.entrySet()) {
                out.append(' ').append(entry.getKey()).append('=').append(entry.getValue());
            }
            out.append('\n');
        }
        return out.toString();
    }

    public static LoadedFile load(Path path, int scale) {
        if (path == null || !Files.exists(path)) {
            return new LoadedFile(empty(), true);
        }
        if (Files.isDirectory(path)) {
            return new LoadedFile(empty(), false);
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            return parse(text, scale);
        } catch (IOException ex) {
            return new LoadedFile(empty(), false);
        }
    }

    public static LoadedFile parse(String text, int expectedScale) {
        if (text == null || text.isBlank()) {
            return new LoadedFile(empty(), true);
        }
        if (text.length() > MAX_CHARS) {
            return new LoadedFile(empty(), false);
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        boolean future = false;
        boolean scaleConflict = false;
        Integer fileScale = null;
        Map<LocalDate, Map<String, Long>> found = new LinkedHashMap<>();
        for (String raw : text.split("\\R")) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_LINE) {
                continue;
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith("# fugu-bukka")) {
                    String ver = trimmed.substring("# fugu-bukka".length()).trim();
                    if (!"1".equals(ver)) {
                        future = true;
                    }
                } else if (trimmed.startsWith("# scale ")) {
                    String num = trimmed.substring("# scale ".length()).trim();
                    try {
                        int parsed = Integer.parseInt(num);
                        if (fileScale == null) {
                            fileScale = parsed;
                        } else if (fileScale != parsed) {
                            scaleConflict = true;
                        }
                    } catch (NumberFormatException ex) {
                        scaleConflict = true;
                    }
                }
                continue;
            }
            String[] parts = trimmed.split("\\s+");
            LocalDate date;
            try {
                date = LocalDate.parse(parts[0]);
            } catch (DateTimeParseException ex) {
                continue;
            }
            LinkedHashMap<String, Long> units = new LinkedHashMap<>();
            for (int i = 1; i < parts.length; i++) {
                putToken(units, parts[i]);
            }
            if (!units.isEmpty()) {
                found.put(date, Collections.unmodifiableMap(units));
            }
        }
        if (future || scaleConflict || (fileScale != null && fileScale != expectedScale)) {
            return new LoadedFile(empty(), false);
        }
        List<LocalDate> dates = new ArrayList<>(found.keySet());
        dates.sort(Comparator.naturalOrder());
        List<Snapshot> snapshots = new ArrayList<>();
        for (LocalDate date : dates) {
            snapshots.add(new Snapshot(date, found.get(date)));
        }
        return new LoadedFile(new PriceBasketHistory(snapshots), true);
    }

    public static void write(Path path, PriceBasketHistory history, int scale) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = path.resolveSibling(path.getFileName().toString() + ".tmp");
        try {
            Files.writeString(tmp, history.format(scale), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void putToken(Map<String, Long> units, String token) {
        int eq = token.indexOf('=');
        if (eq <= 0 || eq == token.length() - 1) {
            return;
        }
        String id = token.substring(0, eq);
        String num = token.substring(eq + 1);
        if (!PriceBasketIds.isItemId(id)) {
            return;
        }
        long minor;
        try {
            minor = Long.parseLong(num);
        } catch (NumberFormatException ex) {
            return;
        }
        if (minor <= 0L) {
            return;
        }
        units.put(id, minor);
    }

    private static Map<String, Long> freeze(Map<String, Long> units) {
        if (units == null || units.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, Long> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : units.entrySet()) {
            if (!PriceBasketIds.isItemId(entry.getKey()) || entry.getValue() == null || entry.getValue() <= 0L) {
                continue;
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        if (copy.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(copy);
    }
}
