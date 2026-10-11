package dev.fugu.market;

import java.util.List;

public final class Sparkline {
    private static final String BARS = "▁▂▃▄▅▆▇█";

    private Sparkline() {}

    public static String of(List<Long> values) {
        if (values == null || values.isEmpty()) {
            return "·";
        }
        if (values.size() == 1) {
            return "▅";
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (Long value : values) {
            if (value == null) {
                continue;
            }
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        if (min == Long.MAX_VALUE) {
            return "·";
        }
        StringBuilder out = new StringBuilder(values.size());
        for (Long value : values) {
            long sample = value == null ? min : value;
            int idx;
            if (max == min) {
                idx = 4;
            } else {
                idx = (int) ((sample - min) * (BARS.length() - 1) / (max - min));
            }
            out.append(BARS.charAt(Math.max(0, Math.min(BARS.length() - 1, idx))));
        }
        return out.toString();
    }
}
