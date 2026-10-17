package dev.fugu.gacha;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Compact Companion HUD text for the seated slot table. Fits {@code notice_s2c} 2048-byte strings. */
final class SlotOddsPanel {
    static final int MAX_BYTES = 2048;

    private SlotOddsPanel() {}

    static String format(long stakeMinor, int scale) {
        List<String> lines = new ArrayList<>();
        lines.add("スロット " + BlackjackMath.formatMinor(stakeMinor, scale) + "コイン");
        lines.add(
                "RTP "
                        + String.format(
                                Locale.ROOT,
                                "%.2f",
                                SlotStakeOdds.rtpNumerator(stakeMinor) * 100.0 / SlotMath.DENOMINATOR)
                        + "%  当たり "
                        + formatPct(SlotStakeOdds.hitPercent(stakeMinor)));
        lines.add("倍率は賭け金込み");
        for (SlotMath.Symbol symbol : SlotMath.Symbol.values()) {
            lines.add(
                    symbol.label()
                            + " ×"
                            + symbol.profitMultiplier()
                            + "  "
                            + formatPct(SlotStakeOdds.symbolPercent(stakeMinor, symbol)));
        }
        lines.add("— おまけ in-play → 3揃い払い");
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            lines.add(
                    plainTicket(rarity)
                            + "  "
                            + formatPct(SlotStakeOdds.ticketChancePct(rarity, stakeMinor))
                            + " → "
                            + formatPct(SlotStakeOdds.ticketPayPercent(rarity, stakeMinor)));
        }
        lines.add("※低レア減・高レア微増 / 詳細 knt5.com");
        return utf8Truncate(String.join("\n", lines), MAX_BYTES);
    }

    static String plainTicket(GachaTicketItems.Rarity rarity) {
        return GachaJaNames.ticketRarity(rarity).replaceAll("§[0-9A-FK-ORa-fk-or]", "");
    }

    static String formatPct(double pct) {
        if (pct >= 10.0) {
            return String.format(Locale.ROOT, "%.1f%%", pct);
        }
        if (pct >= 1.0) {
            return String.format(Locale.ROOT, "%.2f%%", pct);
        }
        if (pct >= 0.01) {
            return String.format(Locale.ROOT, "%.2f%%", pct);
        }
        return String.format(Locale.ROOT, "%.4f%%", pct);
    }

    static String utf8Truncate(String text, int maxBytes) {
        if (text == null) {
            return "";
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return text;
        }
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int n = ch.getBytes(StandardCharsets.UTF_8).length;
            if (used + n > maxBytes - 3) {
                sb.append("…");
                break;
            }
            sb.append(ch);
            used += n;
            i += Character.charCount(cp);
        }
        return sb.toString();
    }
}
