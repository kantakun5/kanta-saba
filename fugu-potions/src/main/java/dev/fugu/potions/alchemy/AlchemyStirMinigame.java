package dev.fugu.potions.alchemy;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * Pure-Java timing stir minigame for the Forbidden Alchemy Cauldron.
 * Cursor oscillates across 0..20; player hits 3 times near the center sweet spot.
 */
public final class AlchemyStirMinigame {
    public static final int BAR_WIDTH = 21;
    public static final int CENTER_INDEX = 10;
    public static final int PERFECT_RADIUS = 2;
    public static final int GOOD_RADIUS = 4;
    public static final int REQUIRED_HITS = 3;
    public static final int MAX_MISSES = 5;
    public static final long TIMEOUT_MS = 16_000L;

    public enum HitGrade {
        PERFECT,
        GOOD,
        MISS
    }

    public record HitResult(
            HitGrade grade,
            int hits,
            int perfectHits,
            int misses,
            boolean finished,
            boolean perfectClear) {}

    private final long startedAtMs;
    private int cursor;
    private int direction = 1;
    private int hits;
    private int perfectHits;
    private int misses;
    private boolean finished;
    private boolean timedOut;

    public AlchemyStirMinigame(long startedAtMs) {
        this.startedAtMs = startedAtMs;
        this.cursor = 0;
    }

    public void tick(long nowMs) {
        if (finished) {
            return;
        }
        if (nowMs - startedAtMs >= TIMEOUT_MS) {
            finished = true;
            timedOut = true;
            return;
        }
        cursor += direction;
        if (cursor >= BAR_WIDTH - 1) {
            cursor = BAR_WIDTH - 1;
            direction = -1;
        } else if (cursor <= 0) {
            cursor = 0;
            direction = 1;
        }
    }

    public HitResult registerHit(long nowMs) {
        if (finished) {
            return new HitResult(HitGrade.MISS, hits, perfectHits, misses, true, isPerfect());
        }
        if (nowMs - startedAtMs >= TIMEOUT_MS) {
            finished = true;
            timedOut = true;
            return new HitResult(HitGrade.MISS, hits, perfectHits, misses, true, false);
        }
        int dist = Math.abs(cursor - CENTER_INDEX);
        HitGrade grade;
        if (dist <= PERFECT_RADIUS) {
            grade = HitGrade.PERFECT;
            hits++;
            perfectHits++;
        } else if (dist <= GOOD_RADIUS) {
            grade = HitGrade.GOOD;
            hits++;
        } else {
            grade = HitGrade.MISS;
            misses++;
        }
        if (hits >= REQUIRED_HITS || misses >= MAX_MISSES) {
            finished = true;
        }
        return new HitResult(grade, hits, perfectHits, misses, finished, isPerfect());
    }

    /** Deterministic test helper to position cursor before registering a hit. */
    public void setCursorForTest(int index) {
        this.cursor = Math.max(0, Math.min(BAR_WIDTH - 1, index));
    }

    public int cursor() {
        return cursor;
    }

    public int hits() {
        return hits;
    }

    public int perfectHits() {
        return perfectHits;
    }

    public int misses() {
        return misses;
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean isTimedOut() {
        return timedOut;
    }

    public boolean isPerfect() {
        return finished && !timedOut && misses == 0 && perfectHits >= REQUIRED_HITS;
    }

    /** Renders a pure-BMP timing bar suitable for Minecraft ActionBar. */
    public String renderActionBar() {
        StringBuilder sb = new StringBuilder(64);
        sb.append("かき混ぜ [");
        for (int i = 0; i < BAR_WIDTH; i++) {
            if (i == cursor) {
                sb.append('◆');
            } else if (i == CENTER_INDEX) {
                sb.append('|');
            } else if (Math.abs(i - CENTER_INDEX) <= PERFECT_RADIUS) {
                sb.append('=');
            } else if (Math.abs(i - CENTER_INDEX) <= GOOD_RADIUS) {
                sb.append('-');
            } else {
                sb.append('.');
            }
        }
        sb.append("] ").append(hits).append('/').append(REQUIRED_HITS);
        if (perfectHits > 0) {
            sb.append(" ★").append(perfectHits);
        }
        return sb.toString();
    }

    /** Renders a high-contrast color-coded Adventure Component ActionBar for Minecraft clients. */
    public Component renderActionBarComponent() {
        TextComponent.Builder out = Component.text()
                .append(Component.text("✦ かき混ぜ ", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD))
                .append(Component.text("[", NamedTextColor.WHITE));
        for (int i = 0; i < BAR_WIDTH; i++) {
            int dist = Math.abs(i - CENTER_INDEX);
            if (i == cursor) {
                NamedTextColor cursorColor = dist <= PERFECT_RADIUS ? NamedTextColor.GOLD : NamedTextColor.WHITE;
                out.append(Component.text("◆", cursorColor, TextDecoration.BOLD));
            } else if (i == CENTER_INDEX) {
                out.append(Component.text("|", NamedTextColor.GREEN, TextDecoration.BOLD));
            } else if (dist <= PERFECT_RADIUS) {
                out.append(Component.text("=", NamedTextColor.GREEN));
            } else if (dist <= GOOD_RADIUS) {
                out.append(Component.text("-", NamedTextColor.YELLOW));
            } else {
                out.append(Component.text(".", NamedTextColor.GRAY));
            }
        }
        out.append(Component.text("] ", NamedTextColor.WHITE));
        out.append(Component.text(hits + "/" + REQUIRED_HITS, NamedTextColor.GOLD, TextDecoration.BOLD));
        if (perfectHits > 0) {
            out.append(Component.text(" ★" + perfectHits, NamedTextColor.AQUA, TextDecoration.BOLD));
        }
        return out.build();
    }
}
