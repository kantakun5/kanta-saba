package dev.fugu.paper.mailbox;

import dev.fugu.api.entitlement.EntitlementService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns mailbox rows ({@code entitlementType} + {@code payloadJson}) into Japanese one-liners.
 *
 * <p>Plain Java on purpose: the Phase-A / mailbox tests run headless, and no player may ever see a
 * raw payload JSON, an {@code entitlementId} UUID or an internal {@code fugu:} key. Unknown payloads
 * collapse to {@link #UNKNOWN_LABEL}.
 */
public final class MailboxFormatter {
    public static final String EMPTY = "未受取の郵便はありません。";
    public static final String CLAIM_EMPTY = "受け取れる郵便がありません。";
    public static final String UNKNOWN_LABEL = "特典アイテム";
    /** Claim chat stays readable even when a large backlog is claimed at once. */
    static final int MAX_SUMMARY_LINES = 10;

    private static final Map<String, String> KNOWN_IDS = new LinkedHashMap<>();
    private static final Map<String, String> MATERIAL_JA = new LinkedHashMap<>();

    static {
        KNOWN_IDS.put("fugu:gacha_ticket_common", "ガチャチケット（コモン）");
        KNOWN_IDS.put("fugu:gacha_ticket_uncommon", "ガチャチケット（アンコモン）");
        KNOWN_IDS.put("fugu:gacha_ticket_rare", "ガチャチケット（レア）");
        KNOWN_IDS.put("fugu:gacha_ticket_epic", "ガチャチケット（エピック）");
        KNOWN_IDS.put("fugu:gacha_ticket_legendary", "ガチャチケット（レジェンダリー）");
        KNOWN_IDS.put("fugu:gacha_ticket_ultimate", "ガチャチケット（アルティメット）");
        KNOWN_IDS.put("fugu:gacha_ticket_godlike", "ガチャチケット（ゴッド）");
        KNOWN_IDS.put("fugu:gacha_ticket_dirt", "ガチャチケット（ダート）");
        KNOWN_IDS.put("fugu:gacha_ticket_morimori", "ガチャチケット（かんたもりもり）");
        KNOWN_IDS.put("fugu:gacha_ticket_poteto", "ガチャチケット（ポテト）");
        KNOWN_IDS.put("fugu:gacha_ticket_gokujo", "ガチャチケット（極上）");
        KNOWN_IDS.put("fugu:skill_item", "スキルアイテム");
        KNOWN_IDS.put("fugu:trader_delivery", "トレーダー納品の報酬");
        KNOWN_IDS.put("fugu:raid_loot", "レイドの戦利品");

        MATERIAL_JA.put("diamond", "ダイヤモンド");
        MATERIAL_JA.put("diamond_block", "ダイヤモンドブロック");
        MATERIAL_JA.put("netherite_ingot", "ネザライトインゴット");
        MATERIAL_JA.put("netherite_scrap", "ネザライトの欠片");
        MATERIAL_JA.put("emerald", "エメラルド");
        MATERIAL_JA.put("gold_ingot", "金インゴット");
        MATERIAL_JA.put("iron_ingot", "鉄インゴット");
        MATERIAL_JA.put("copper_ingot", "銅インゴット");
        MATERIAL_JA.put("coal", "石炭");
        MATERIAL_JA.put("redstone", "レッドストーン");
        MATERIAL_JA.put("lapis_lazuli", "ラピスラズリ");
        MATERIAL_JA.put("quartz", "ネザークォーツ");
        MATERIAL_JA.put("amethyst_shard", "アメジストの欠片");
        MATERIAL_JA.put("echo_shard", "エコーの欠片");
        MATERIAL_JA.put("paper", "紙");
        MATERIAL_JA.put("book", "本");
        MATERIAL_JA.put("enchanted_book", "エンチャントの本");
        MATERIAL_JA.put("wheat", "小麦");
        MATERIAL_JA.put("bread", "パン");
        MATERIAL_JA.put("apple", "リンゴ");
        MATERIAL_JA.put("golden_apple", "金のリンゴ");
        MATERIAL_JA.put("cooked_beef", "ステーキ");
        MATERIAL_JA.put("oak_log", "オークの原木");
        MATERIAL_JA.put("cobblestone", "丸石");
        MATERIAL_JA.put("gunpowder", "火薬");
        MATERIAL_JA.put("ender_pearl", "エンダーパール");
        MATERIAL_JA.put("blaze_rod", "ブレイズロッド");
        MATERIAL_JA.put("totem_of_undying", "不死のトーテム");
        MATERIAL_JA.put("elytra", "エリトラ");
    }

    private final int currencyScale;

    public MailboxFormatter() {
        this(2);
    }

    public MailboxFormatter(int currencyScale) {
        this.currencyScale = Math.max(0, Math.min(6, currencyScale));
    }

    public record Summary(int totalCount, long coinTotalMinor, int itemCount) {}

    private record ParsedEntry(boolean isCoin, long coinMinor, String description) {}

    /** Summarizes mailbox entries into total count, coin minor total, and non-coin item count. */
    public Summary summarize(List<EntitlementService.MailboxEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return new Summary(0, 0L, 0);
        }
        long coinTotal = 0L;
        int itemCount = 0;
        for (EntitlementService.MailboxEntry entry : entries) {
            ParsedEntry parsed = parseEntry(entry);
            if (parsed.isCoin()) {
                coinTotal = saturatingAdd(coinTotal, Math.max(0L, parsed.coinMinor()));
            } else {
                itemCount++;
            }
        }
        return new Summary(entries.size(), coinTotal, itemCount);
    }

    /** One human line for a mailbox row (never the raw payload or entitlement id). */
    public String describe(EntitlementService.MailboxEntry entry) {
        return parseEntry(entry).description();
    }

    private ParsedEntry parseEntry(EntitlementService.MailboxEntry entry) {
        if (entry == null) {
            return new ParsedEntry(false, 0L, UNKNOWN_LABEL);
        }
        String type = entry.entitlementType() == null ? "" : entry.entitlementType().toLowerCase(Locale.ROOT);
        String payload = entry.payloadJson() == null ? "" : entry.payloadJson();

        Long amountMinor = longField(payload, "amount_minor");
        if (amountMinor == null) {
            amountMinor = longField(payload, "amount");
        }
        String itemId = stringField(payload, "id");
        if (itemId == null || itemId.isBlank()) {
            itemId = stringField(payload, "material");
        }
        boolean coinType =
                type.contains("coin") || type.contains("currency") || type.contains("money");

        boolean hasItem = itemId != null && !itemId.isBlank();
        // A coin entitlement wins over a stray item key; an item bundle keeps the item line.
        if (hasItem && !(coinType && amountMinor != null)) {
            Integer explicitCount = intField(payload, "count", null);
            if (explicitCount == null) {
                explicitCount = intField(payload, "amount", null);
            }
            String label = itemLabel(itemId, stringField(payload, "item_name"));
            if (UNKNOWN_LABEL.equals(label) && explicitCount == null) {
                // Nothing recognisable and no count: stay at the plain label, never invent "×1".
                return new ParsedEntry(false, 0L, UNKNOWN_LABEL);
            }
            int count = explicitCount == null ? 1 : Math.max(1, explicitCount);
            return new ParsedEntry(false, 0L, label + " ×" + count);
        }
        if (amountMinor != null) {
            return new ParsedEntry(true, amountMinor, "コイン " + formatCoins(amountMinor));
        }
        if (coinType) {
            return new ParsedEntry(true, 0L, "コイン 0");
        }
        return new ParsedEntry(false, 0L, UNKNOWN_LABEL);
    }

    private static long saturatingAdd(long a, long b) {
        if (Long.MAX_VALUE - a < b) {
            return Long.MAX_VALUE;
        }
        return a + b;
    }

    /** Full {@code /fugu mailbox} body: header, numbered rows and the claim hint. */
    public List<String> mailboxLines(List<EntitlementService.MailboxEntry> entries) {
        List<String> lines = new ArrayList<>();
        if (entries == null || entries.isEmpty()) {
            lines.add(EMPTY);
            return lines;
        }
        lines.add("=== 郵便受け（未受取 " + entries.size() + " 件）===");
        int index = 1;
        for (EntitlementService.MailboxEntry entry : entries) {
            lines.add(index + ". " + describe(entry));
            index++;
        }
        lines.add("受け取り: /fugu claim");
        return lines;
    }

    /** Full {@code /fugu claim} body: result, remaining count and what was received. */
    public List<String> claimLines(int claimed, int remaining, List<String> summaries) {
        List<String> lines = new ArrayList<>();
        if (claimed <= 0) {
            lines.add(CLAIM_EMPTY);
            return lines;
        }
        lines.add(
                "郵便を "
                        + claimed
                        + " 件受け取りました（残り "
                        + Math.max(0, remaining)
                        + " 件）");
        if (summaries != null) {
            int shown = 0;
            for (String summary : summaries) {
                if (summary == null || summary.isBlank()) {
                    continue;
                }
                if (shown >= MAX_SUMMARY_LINES) {
                    lines.add(" - …ほか " + (summaries.size() - shown) + " 件");
                    break;
                }
                lines.add(" - " + summary);
                shown++;
            }
        }
        if (remaining > 0) {
            lines.add("次: /fugu claim で残りも受け取れます。");
        }
        return lines;
    }

    /** {@code 100} / {@code 100.5} for a minor amount (trailing zeros are dropped). */
    public String formatCoins(long amountMinor) {
        BigDecimal major = BigDecimal.valueOf(amountMinor, currencyScale);
        String text = major.stripTrailingZeros().toPlainString();
        return text.isEmpty() ? "0" : text;
    }

    static String itemLabel(String itemId, String itemName) {
        if (itemName != null && !itemName.isBlank()) {
            return itemName.trim();
        }
        String key = itemId.trim().toLowerCase(Locale.ROOT);
        String known = KNOWN_IDS.get(key);
        if (known != null) {
            return known;
        }
        if (key.contains(":")) {
            String namespace = key.substring(0, key.indexOf(':'));
            String path = key.substring(key.indexOf(':') + 1);
            if (!namespace.equals("minecraft")) {
                return UNKNOWN_LABEL;
            }
            return MATERIAL_JA.getOrDefault(path, path.replace('_', ' '));
        }
        return MATERIAL_JA.getOrDefault(key, key.replace('_', ' '));
    }

    static String stringField(String json, String field) {
        if (json == null || json.isBlank()) {
            return null;
        }
        String needle = "\"" + field + "\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int colon = json.indexOf(':', i + needle.length());
        if (colon < 0) {
            return null;
        }
        int cursor = colon + 1;
        while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
            cursor++;
        }
        if (cursor >= json.length() || json.charAt(cursor) != '"') {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int p = cursor + 1; p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '\\' && p + 1 < json.length()) {
                sb.append(json.charAt(++p));
                continue;
            }
            if (c == '"') {
                return sb.toString();
            }
            sb.append(c);
        }
        return null;
    }

    static Integer intField(String json, String field, Integer defaultValue) {
        Long value = longField(json, field);
        if (value == null) {
            return defaultValue;
        }
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return value.intValue();
    }

    static Long longField(String json, String field) {
        if (json == null || json.isBlank()) {
            return null;
        }
        String needle = "\"" + field + "\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int colon = json.indexOf(':', i + needle.length());
        if (colon < 0) {
            return null;
        }
        int cursor = colon + 1;
        while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
            cursor++;
        }
        int start = cursor;
        if (cursor < json.length() && (json.charAt(cursor) == '-' || json.charAt(cursor) == '+')) {
            cursor++;
        }
        int digits = cursor;
        while (cursor < json.length() && Character.isDigit(json.charAt(cursor))) {
            cursor++;
        }
        if (cursor == digits) {
            return null;
        }
        try {
            return Long.parseLong(json.substring(start, cursor));
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
