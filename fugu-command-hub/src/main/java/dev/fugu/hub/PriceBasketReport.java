package dev.fugu.hub;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/** Chat lines for the five-item basket, plus the unit prices worth storing for today. */
public final class PriceBasketReport {
    public record Outcome(List<String> lines, PriceBasketHistory history, boolean save) {}

    private record Row(PriceBasketSettings.Item item, long lineMinor, boolean fallback, boolean unreadable) {}

    private record Rendered(List<String> lines, Map<String, Long> units) {}

    private PriceBasketReport() {}

    public static Outcome compose(
            PriceBasketSettings settings,
            PriceBasketOracle.Read read,
            PriceBasketHistory history,
            boolean writable,
            LocalDate today) {
        if (settings == null) {
            throw new IllegalArgumentException("settings");
        }
        if (today == null) {
            throw new IllegalArgumentException("today");
        }
        if (read == null) {
            read = new PriceBasketOracle.Read(false, Map.of());
        }
        if (history == null) {
            history = PriceBasketHistory.empty();
        }
        Rendered rendered = render(settings, read, history, today);
        int configuredItems = settings.items().size();
        int availableItems = rendered.units.size();
        if (!writable || availableItems == 0 || availableItems < minHealthyItems(configuredItems)) {
            return new Outcome(rendered.lines, history, false);
        }
        PriceBasketHistory updated =
                history.units(today).isPresent()
                        ? history.mergeDay(today, rendered.units)
                        : history.withDay(today, rendered.units);
        PriceBasketHistory next = updated.trimmed(today, settings.historyDays());
        if (next.equals(history)) {
            return new Outcome(rendered.lines, history, false);
        }
        return new Outcome(rendered.lines, next, true);
    }

    /** Minimum live items required before persisting/overwriting today's snapshot. */
    static int minHealthyItems(int configuredItems) {
        if (configuredItems <= 0) {
            return 0;
        }
        if (configuredItems <= 2) {
            return configuredItems;
        }
        return (configuredItems + 1) / 2;
    }

    private static Rendered render(
            PriceBasketSettings settings,
            PriceBasketOracle.Read read,
            PriceBasketHistory history,
            LocalDate today) {
        if (settings.items().isEmpty()) {
            List<String> lines = new ArrayList<>();
            lines.add(PriceBasketTexts.emptyBasket());
            lines.addAll(wageLines(settings));
            return new Rendered(List.copyOf(lines), Map.of());
        }
        List<Row> rows = new ArrayList<>();
        LinkedHashMap<String, Long> units = new LinkedHashMap<>();
        boolean live = read.servicePresent();
        for (PriceBasketSettings.Item item : settings.items()) {
            rows.add(priceRow(settings, read, live, item, units));
        }
        Map<String, Long> yesterday = history.units(today.minusDays(1)).orElse(null);
        Map<String, Long> week = history.units(today.minusDays(7)).orElse(null);
        boolean oneEach = true;
        boolean anyFallback = false;
        boolean anyUnreadable = false;
        for (Row row : rows) {
            if (row.item.qty() != 1) {
                oneEach = false;
            }
            if (row.unreadable) {
                anyUnreadable = true;
            } else if (row.fallback) {
                anyFallback = true;
            }
        }
        List<String> lines = new ArrayList<>();
        if (!live) {
            lines.add(PriceBasketTexts.oracleDown());
        } else if (anyFallback) {
            lines.add(PriceBasketTexts.partialFallback());
        }
        lines.add(PriceBasketTexts.header(oneEach));
        boolean anyDelta = false;
        long total = 0L;
        boolean sawPrice = false;
        boolean totalOverflow = false;
        for (Row row : rows) {
            if (row.unreadable) {
                lines.add(PriceBasketTexts.unreadable(row.item.label()));
                continue;
            }
            Long yesterdayDelta = delta(row, yesterday);
            Long weekDelta = delta(row, week);
            if (yesterdayDelta != null || weekDelta != null) {
                anyDelta = true;
            }
            String change =
                    row.fallback ? "" : PriceBasketTexts.changeClause(yesterdayDelta, weekDelta, settings.scale());
            lines.add(
                    PriceBasketTexts.itemLine(
                            row.item.label(),
                            row.item.qty(),
                            PriceBasketTexts.coins(row.lineMinor, settings.scale()),
                            row.fallback,
                            change));
            if (!totalOverflow) {
                try {
                    total = Math.addExact(total, row.lineMinor);
                    sawPrice = true;
                } catch (ArithmeticException ex) {
                    totalOverflow = true;
                    anyUnreadable = true;
                }
            }
        }
        if (sawPrice && !totalOverflow) {
            Long yesterdayTotal = anyUnreadable ? null : totalDelta(rows, yesterday);
            Long weekTotal = anyUnreadable ? null : totalDelta(rows, week);
            if (yesterdayTotal != null || weekTotal != null) {
                anyDelta = true;
            }
            lines.add(
                    PriceBasketTexts.totalLine(
                            PriceBasketTexts.coins(total, settings.scale()),
                            PriceBasketTexts.changeClause(yesterdayTotal, weekTotal, settings.scale())));
        }
        if (anyUnreadable) {
            lines.add(PriceBasketTexts.partialUnreadable());
        }
        boolean historyHasCompare = yesterday != null || week != null;
        if (!anyDelta && !historyHasCompare) {
            lines.add(PriceBasketTexts.noHistoryYet());
        }
        lines.addAll(wageLines(settings));
        Map<String, Long> stored = units.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(units));
        return new Rendered(List.copyOf(lines), stored);
    }

    private static List<String> wageLines(PriceBasketSettings settings) {
        if (settings.wages() == null || settings.wages().isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        lines.add(PriceBasketTexts.wageHeader());
        for (PriceBasketSettings.Wage wage : settings.wages()) {
            lines.add(PriceBasketTexts.wageLine(wage.name(), wage.perHour()));
        }
        return lines;
    }

    private static Row priceRow(
            PriceBasketSettings settings,
            PriceBasketOracle.Read read,
            boolean live,
            PriceBasketSettings.Item item,
            Map<String, Long> units) {
        Double major = live && read.majors() != null ? read.majors().get(item.id()) : null;
        if (major != null) {
            OptionalLong unit = PriceBasketMoney.majorToMinor(major, settings.scale());
            if (unit.isPresent()) {
                OptionalLong line = PriceBasketMoney.lineMinor(unit.getAsLong(), item.qty());
                if (line.isPresent()) {
                    units.put(item.id(), unit.getAsLong());
                    return new Row(item, line.getAsLong(), false, false);
                }
                return new Row(item, 0L, false, true);
            }
        }
        OptionalLong line = PriceBasketMoney.lineMinor(item.fallbackMinor(), item.qty());
        if (line.isEmpty()) {
            return new Row(item, 0L, true, true);
        }
        return new Row(item, line.getAsLong(), true, false);
    }

    private static Long delta(Row row, Map<String, Long> past) {
        if (row.unreadable || row.fallback || past == null) {
            return null;
        }
        Long pastUnit = past.get(row.item.id());
        if (pastUnit == null || pastUnit <= 0L) {
            return null;
        }
        OptionalLong pastLine = PriceBasketMoney.lineMinor(pastUnit, row.item.qty());
        if (pastLine.isEmpty()) {
            return null;
        }
        try {
            return Math.subtractExact(row.lineMinor, pastLine.getAsLong());
        } catch (ArithmeticException ex) {
            return null;
        }
    }

    private static Long totalDelta(List<Row> rows, Map<String, Long> past) {
        if (past == null || rows.isEmpty()) {
            return null;
        }
        long sum = 0L;
        for (Row row : rows) {
            Long part = delta(row, past);
            if (part == null) {
                return null;
            }
            try {
                sum = Math.addExact(sum, part);
            } catch (ArithmeticException ex) {
                return null;
            }
        }
        return sum;
    }
}
