package dev.fugu.companion.fabric.client.tab;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

/**
 * Splits the server TAB row component into the fixed status label and the rest, without losing the
 * styles of the rest. The seed puts the status bracket first ({@code [status] name [class] ...}).
 *
 * <p>Only the first bracket is removed. Everything after it is kept as styled segments so the
 * Companion can draw the same class/Jobs/coords text at the fixed x after its own bracket. If the
 * row does not start with a bracket, {@code ok=false} and the caller draws the original component
 * after the face instead of inventing a status.
 */
public final class TabRowText {
    public record Segment(Style style, String text) {
        public Component component() {
            return Component.literal(text).withStyle(style);
        }
    }

    public record Parsed(String statusLabel, List<Segment> remainder, boolean ok) {
        public Parsed {
            remainder = List.copyOf(remainder);
        }
    }

    private TabRowText() {}

    public static Parsed parse(Component display) {
        List<Segment> segments = new ArrayList<>();
        if (display != null) {
            try {
                display.visit(
                        (style, text) -> {
                            if (text != null && !text.isEmpty()) {
                                segments.add(new Segment(style, text));
                            }
                            return Optional.empty();
                        },
                        Style.EMPTY);
            } catch (RuntimeException ex) {
                return new Parsed(null, segments, false);
            }
        }
        StringBuilder plain = new StringBuilder();
        for (Segment segment : segments) {
            plain.append(segment.text());
        }
        String text = plain.toString();
        int open = text.indexOf('[');
        int close = open < 0 ? -1 : text.indexOf(']', open + 1);
        if (open < 0 || close < 0) {
            return new Parsed(null, segments, false);
        }
        String label = text.substring(open + 1, close).strip();
        int rest = close + 1;
        while (rest < text.length() && text.charAt(rest) == ' ') {
            rest++;
        }
        return new Parsed(label, slice(segments, rest), true);
    }

    private static List<Segment> slice(List<Segment> segments, int from) {
        List<Segment> out = new ArrayList<>();
        int at = 0;
        for (Segment segment : segments) {
            int end = at + segment.text().length();
            if (end <= from) {
                at = end;
                continue;
            }
            int local = Math.max(0, from - at);
            if (local < segment.text().length()) {
                out.add(new Segment(segment.style(), segment.text().substring(local)));
            }
            at = end;
        }
        return out;
    }
}
