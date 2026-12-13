package dev.fugu.map.death;

import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * 死亡時アイテム要約の抽出・優先順位付け・サニタイズ・JSON 往復（純 Java 抽象＋Bukkit 変換）。
 *
 * <p>真エンチャントは {@code fugu:enchant_true_<key>} PDC（{@link EnchantBridgeContract#TRUE_ENCHANT_PREFIX}）
 * を正本とし、表示名は {@link EnchantBridgeContract#formatDisplayNameJa} を使う。シュルカーボックス・
 * {@code fugu:bag_instance}・{@code fugu:gacha_prize}・高レベル真エンチャント装備を優先して最大 {@value #MAX_KEY_ITEMS} 件を返す。</p>
 */
public final class DeathItemSummaryExtractor {

    public static final int MAX_KEY_ITEMS = 5;
    public static final int MAX_CUSTOM_NAME_CHARS = 32;
    /** 高額扱いにする単一真エンチャント最小レベル。 */
    public static final int HIGH_VALUE_SINGLE_LEVEL = 50;
    /** 高額扱いにする真エンチャント合計レベル最小値。 */
    public static final int HIGH_VALUE_TOTAL_LEVEL = 100;

    private static final NamespacedKey BAG_INSTANCE_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.BAG_INSTANCE_KEY));
    private static final NamespacedKey GACHA_PRIZE_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.GACHA_PRIZE_KEY));
    private static final NamespacedKey LEGACY_TRUE_LEVEL_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY));
    private static final NamespacedKey LEGACY_TRUE_KEY_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY));

    private DeathItemSummaryExtractor() {
    }

    /** テスト可能な純 Java アイテムビュー（Bukkit 非依存）。 */
    public record ItemView(
            String materialKey,
            int amount,
            String customName,
            Map<String, Integer> trueEnchants,
            Map<String, Integer> vanillaEnchants,
            boolean shulkerBox,
            boolean bagInstance,
            boolean gachaPrize) {
        public ItemView {
            Objects.requireNonNull(materialKey, "materialKey");
            if (amount < 1) {
                throw new IllegalArgumentException("amount must be >= 1: " + amount);
            }
            customName = customName == null ? "" : customName;
            trueEnchants = copyLevels(trueEnchants);
            vanillaEnchants = copyLevels(vanillaEnchants);
        }

        private static Map<String, Integer> copyLevels(Map<String, Integer> src) {
            if (src == null || src.isEmpty()) {
                return Map.of();
            }
            Map<String, Integer> out = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : src.entrySet()) {
                String key = EnchantBridgeContract.normalizeEnchantKey(e.getKey());
                Integer value = e.getValue();
                if (key != null && value != null && value > 0) {
                    out.merge(key, value, Math::max);
                }
            }
            return Map.copyOf(out);
        }

        public int totalTrueLevel() {
            int sum = 0;
            for (int v : trueEnchants.values()) {
                sum += v;
            }
            return sum;
        }

        public int maxTrueLevel() {
            int max = 0;
            for (int v : trueEnchants.values()) {
                max = Math.max(max, v);
            }
            return max;
        }
    }

    // ------------------------------------------------------------------ sanitize

    private static final java.util.regex.Pattern ANSI_CSI_PATTERN =
            java.util.regex.Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final java.util.regex.Pattern LEGACY_COLOR_PATTERN =
            java.util.regex.Pattern.compile("&[0-9a-fk-orxA-FK-ORX]");

    /**
     * 金床カスタム名のサニタイズ（{@code MapPinService.sanitize} 準拠）:
     * ANSI CSI・{@code §x}・{@code &[0-9a-fk-orx]} のみの装飾コードと
     * 制御文字（CONTROL）・書式文字（FORMAT: ゼロ幅/BiDi等）を除去し、
     * 前後空白を除いて {@value #MAX_CUSTOM_NAME_CHARS} コードポイント上限にする。
     * 通常テキストの {@code &}（例: {@code "A & B"}）は保持する。
     */
    public static String sanitizeCustomName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String withoutAnsi = ANSI_CSI_PATTERN.matcher(raw).replaceAll("");
        String withoutLegacy = LEGACY_COLOR_PATTERN.matcher(withoutAnsi).replaceAll("");
        StringBuilder out = new StringBuilder(Math.min(withoutLegacy.length(), MAX_CUSTOM_NAME_CHARS + 8));
        int[] codePoints = withoutLegacy.codePoints().toArray();
        for (int i = 0; i < codePoints.length; i++) {
            int cp = codePoints[i];
            if (cp == '§') {
                i++;
                continue;
            }
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.FORMAT) {
                continue;
            }
            out.appendCodePoint(cp);
        }
        String cleaned = out.toString().trim();
        if (cleaned.codePointCount(0, cleaned.length()) <= MAX_CUSTOM_NAME_CHARS) {
            return cleaned;
        }
        int end = cleaned.offsetByCodePoints(0, MAX_CUSTOM_NAME_CHARS);
        return cleaned.substring(0, end);
    }

    /** 表示名: サニタイズ済みカスタム名があればそれを使い、無ければ materialKey を使う。 */
    public static String displayNameOf(ItemView view) {
        Objects.requireNonNull(view, "view");
        String custom = sanitizeCustomName(view.customName());
        return custom.isEmpty() ? view.materialKey() : custom;
    }

    public static boolean isHighValue(ItemView view) {
        Objects.requireNonNull(view, "view");
        return view.shulkerBox()
                || view.bagInstance()
                || view.gachaPrize()
                || view.maxTrueLevel() >= HIGH_VALUE_SINGLE_LEVEL
                || view.totalTrueLevel() >= HIGH_VALUE_TOTAL_LEVEL;
    }

    /** エンチャントハイライト（真＋通常を統合し同一キーは最大レベル、レベル降順）。 */
    public static List<String> enchantHighlightsOf(ItemView view) {
        Objects.requireNonNull(view, "view");
        Map<String, Integer> merged = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : view.vanillaEnchants().entrySet()) {
            merged.merge(e.getKey(), e.getValue(), Math::max);
        }
        for (Map.Entry<String, Integer> e : view.trueEnchants().entrySet()) {
            merged.merge(e.getKey(), e.getValue(), Math::max);
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(merged.entrySet());
        entries.sort(Comparator
                .<Map.Entry<String, Integer>>comparingInt(e -> e.getValue()).reversed()
                .thenComparing(e -> e.getKey()));
        List<String> out = new ArrayList<>(entries.size());
        for (Map.Entry<String, Integer> e : entries) {
            out.add(EnchantBridgeContract.formatDisplayNameJa(e.getKey()) + " " + e.getValue());
        }
        return List.copyOf(out);
    }

    /** 優先度スコア（大きいほど重要）: シュルカー > バッグ > ガチャ賞 > 真エンチャント > バニラエンチャント > カスタム名。 */
    public static int priorityScore(ItemView view) {
        Objects.requireNonNull(view, "view");
        int score = 0;
        if (view.shulkerBox()) {
            score += 100_000;
        }
        if (view.bagInstance()) {
            score += 90_000;
        }
        if (view.gachaPrize()) {
            score += 80_000;
        }
        score += Math.min(view.maxTrueLevel(), 5_000) * 10;
        score += Math.min(view.totalTrueLevel(), 5_000);
        score += view.vanillaEnchants().size() * 20;
        if (!sanitizeCustomName(view.customName()).isEmpty()) {
            score += 5;
        }
        return score;
    }

    public static DeathLifecycleSpi.DeathItemSummary toSummary(ItemView view) {
        Objects.requireNonNull(view, "view");
        return new DeathLifecycleSpi.DeathItemSummary(
                view.materialKey(),
                displayNameOf(view),
                view.amount(),
                enchantHighlightsOf(view),
                isHighValue(view));
    }

    /** 優先順位順に最大 {@value #MAX_KEY_ITEMS} 件へ絞る。 */
    public static List<DeathLifecycleSpi.DeathItemSummary> extract(List<ItemView> views) {
        if (views == null || views.isEmpty()) {
            return List.of();
        }
        List<ItemView> sorted = new ArrayList<>();
        for (ItemView v : views) {
            if (v != null) {
                sorted.add(v);
            }
        }
        sorted.sort(Comparator
                .comparingInt(DeathItemSummaryExtractor::priorityScore).reversed()
                .thenComparing(ItemView::materialKey));
        List<DeathLifecycleSpi.DeathItemSummary> out = new ArrayList<>(Math.min(MAX_KEY_ITEMS, sorted.size()));
        for (int i = 0; i < sorted.size() && i < MAX_KEY_ITEMS; i++) {
            out.add(toSummary(sorted.get(i)));
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ Bukkit

    /** Bukkit {@link ItemStack} から純 Java ビューへ変換する（メタ取得失敗時は素のビューへ縮退）。 */
    public static ItemView fromBukkit(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        Material material = stack.getType();
        String materialKey = material == null ? "minecraft:air" : material.getKey().toString();
        int amount = Math.max(1, stack.getAmount());
        boolean shulker = material != null && isShulkerBox(material);
        boolean hasMeta;
        try {
            hasMeta = material != null && !material.isAir() && stack.hasItemMeta();
        } catch (RuntimeException | LinkageError ignored) {
            hasMeta = false;
        }
        if (!hasMeta) {
            return new ItemView(materialKey, amount, "", Map.of(), Map.of(), shulker, false, false);
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return new ItemView(materialKey, amount, "", Map.of(), Map.of(), shulker, false, false);
        }
        Map<String, Integer> trueEnchants = new LinkedHashMap<>();
        Map<String, Integer> vanillaEnchants = new LinkedHashMap<>();
        boolean bag = false;
        boolean gacha = false;
        try {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc != null) {
                bag = pdc.has(BAG_INSTANCE_KEY, PersistentDataType.STRING);
                if (!bag) {
                    bag = pdc.getKeys().stream().anyMatch(k ->
                            EnchantBridgeContract.PDC_NAMESPACE.equals(k.getNamespace())
                                    && EnchantBridgeContract.BAG_INSTANCE_KEY.equals(k.getKey()));
                }
                gacha = pdc.getKeys().stream().anyMatch(k ->
                        EnchantBridgeContract.PDC_NAMESPACE.equals(k.getNamespace())
                                && EnchantBridgeContract.GACHA_PRIZE_KEY.equals(k.getKey()));
                for (NamespacedKey key : pdc.getKeys()) {
                    if (!EnchantBridgeContract.PDC_NAMESPACE.equals(key.getNamespace())) {
                        continue;
                    }
                    String enchantKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(key.getKey());
                    if (enchantKey == null) {
                        continue;
                    }
                    Integer level = readIntLike(pdc, key);
                    if (level != null && level > 0) {
                        trueEnchants.merge(enchantKey, level, Math::max);
                    }
                }
                // 旧形式ペア (fugu:enchant_true_key / fugu:enchant_true_level) もフォールバック検出。
                try {
                    String legacyKey = pdc.get(LEGACY_TRUE_KEY_KEY, PersistentDataType.STRING);
                    Integer legacyLevel = readIntLike(pdc, LEGACY_TRUE_LEVEL_KEY);
                    String normalized = EnchantBridgeContract.normalizeEnchantKey(legacyKey);
                    if (normalized != null && legacyLevel != null && legacyLevel > 0) {
                        trueEnchants.merge(normalized, legacyLevel, Math::max);
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // 旧形式なし。
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // テストダブル等で PDC が読めない場合は縮退（要約は他の情報で継続）。
        }
        try {
            for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> e : meta.getEnchants().entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    String norm = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
                    if (norm != null) {
                        vanillaEnchants.merge(norm, e.getValue(), Math::max);
                    }
                }
            }
            if (meta instanceof EnchantmentStorageMeta storage) {
                for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> e
                        : storage.getStoredEnchants().entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        String norm = EnchantBridgeContract.normalizeEnchantKey(e.getKey().getKey().getKey());
                        if (norm != null) {
                            vanillaEnchants.merge(norm, e.getValue(), Math::max);
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // エンチャント列挙不能時は真エンチャント PDC のみで継続。
        }
        String customName = "";
        try {
            if (meta.hasDisplayName()) {
                customName = meta.getDisplayName();
            } else if (meta.displayName() != null) {
                customName = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(meta.displayName());
            }
        } catch (RuntimeException | LinkageError ignored) {
            customName = "";
        }
        return new ItemView(materialKey, amount, sanitizeCustomName(customName),
                trueEnchants, vanillaEnchants, shulker, bag, gacha);
    }

    private static Integer readIntLike(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            Integer v = pdc.get(key, PersistentDataType.INTEGER);
            if (v != null) {
                return v;
            }
        } catch (RuntimeException ignored) {
            // 型不一致時は次の候補へ。
        }
        try {
            Long v = pdc.get(key, PersistentDataType.LONG);
            if (v != null) {
                return (int) Math.min(v, Integer.MAX_VALUE);
            }
        } catch (RuntimeException ignored) {
            // 型不一致時は次の候補へ。
        }
        try {
            String v = pdc.get(key, PersistentDataType.STRING);
            if (v != null) {
                return Integer.parseInt(v.trim());
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    public static boolean isShulkerBox(Material material) {
        if (material == null) {
            return false;
        }
        String name = material.name();
        return name.equals("SHULKER_BOX") || name.endsWith("_SHULKER_BOX");
    }

    public static List<DeathLifecycleSpi.DeathItemSummary> extractFromBukkit(List<ItemStack> stacks) {
        if (stacks == null || stacks.isEmpty()) {
            return List.of();
        }
        List<ItemView> views = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            if (stack != null && !stack.getType().isAir() && stack.getAmount() > 0) {
                views.add(fromBukkit(stack));
            }
        }
        return extract(views);
    }

    // ------------------------------------------------------------------ JSON

    /** key_items_json 用の安全な JSON 配列へ直列化（制御文字・引用符をエスケープ）。 */
    public static String toJson(List<DeathLifecycleSpi.DeathItemSummary> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        StringBuilder out = new StringBuilder(64 * items.size());
        out.append('[');
        boolean first = true;
        for (DeathLifecycleSpi.DeathItemSummary item : items) {
            if (item == null) {
                continue;
            }
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append('{');
            appendField(out, "materialKey", item.materialKey());
            out.append(',');
            appendField(out, "displayName", item.displayName());
            out.append(",\"amount\":").append(item.amount());
            out.append(",\"enchantHighlights\":[");
            boolean firstH = true;
            for (String h : item.enchantHighlights()) {
                if (!firstH) {
                    out.append(',');
                }
                firstH = false;
                appendString(out, h);
            }
            out.append("],\"highValue\":").append(item.highValue());
            out.append('}');
        }
        out.append(']');
        return out.toString();
    }

    private static void appendField(StringBuilder out, String name, String value) {
        appendString(out, name);
        out.append(':');
        appendString(out, value == null ? "" : value);
    }

    private static void appendString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7F) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /**
     * {@link #toJson} の逆変換。不正な JSON・未知フィールド・型不一致には例外を投げず空リストへ縮退する
     * （DB 汚損がプラグイン起動を落とさないための Fail-Safe）。
     */
    public static List<DeathLifecycleSpi.DeathItemSummary> fromJson(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.trim())) {
            return List.of();
        }
        try {
            return new JsonParser(json).parseSummaries();
        } catch (RuntimeException malformed) {
            return List.of();
        }
    }

    /** 最小 JSON パーサ（配列・オブジェクト・文字列・整数・真理値のみ、末尾余剰は拒否）。 */
    private static final class JsonParser {
        private final String s;
        private int pos;

        JsonParser(String s) {
            this.s = s;
        }

        List<DeathLifecycleSpi.DeathItemSummary> parseSummaries() {
            List<DeathLifecycleSpi.DeathItemSummary> out = new ArrayList<>();
            skipWs();
            expect('[');
            skipWs();
            if (consumeIf(']')) {
                skipWs();
                requireEnd();
                return List.of();
            }
            while (true) {
                out.add(parseSummary());
                skipWs();
                if (consumeIf(',')) {
                    continue;
                }
                expect(']');
                break;
            }
            skipWs();
            requireEnd();
            return List.copyOf(out);
        }

        private DeathLifecycleSpi.DeathItemSummary parseSummary() {
            String materialKey = null;
            String displayName = null;
            int amount = 1;
            List<String> highlights = new ArrayList<>();
            boolean highValue = false;
            skipWs();
            expect('{');
            skipWs();
            if (!consumeIf('}')) {
                while (true) {
                    skipWs();
                    String field = parseString();
                    skipWs();
                    expect(':');
                    skipWs();
                    switch (field) {
                        case "materialKey" -> materialKey = parseString();
                        case "displayName" -> displayName = parseString();
                        case "amount" -> amount = parseInt();
                        case "enchantHighlights" -> highlights = parseStringArray();
                        case "highValue" -> highValue = parseBoolean();
                        default -> skipValue();
                    }
                    skipWs();
                    if (consumeIf(',')) {
                        continue;
                    }
                    expect('}');
                    break;
                }
            }
            if (materialKey == null || displayName == null || amount < 1) {
                throw new IllegalArgumentException("summary fields missing/invalid");
            }
            return new DeathLifecycleSpi.DeathItemSummary(materialKey, displayName, amount, highlights, highValue);
        }

        private List<String> parseStringArray() {
            List<String> out = new ArrayList<>();
            skipWs();
            expect('[');
            skipWs();
            if (consumeIf(']')) {
                return out;
            }
            while (true) {
                out.add(parseString());
                skipWs();
                if (consumeIf(',')) {
                    continue;
                }
                expect(']');
                break;
            }
            return out;
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= s.length()) {
                        throw new IllegalArgumentException("dangling escape");
                    }
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        case '/' -> out.append('/');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'u' -> {
                            if (pos + 4 > s.length()) {
                                throw new IllegalArgumentException("short unicode escape");
                            }
                            out.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("unknown escape: " + e);
                    }
                } else {
                    if (c < 0x20) {
                        throw new IllegalArgumentException("raw control char in string");
                    }
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private int parseInt() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') {
                pos++;
            }
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("int expected at " + pos);
            }
            return Integer.parseInt(s.substring(start, pos));
        }

        private boolean parseBoolean() {
            if (s.startsWith("true", pos)) {
                pos += 4;
                return true;
            }
            if (s.startsWith("false", pos)) {
                pos += 5;
                return false;
            }
            throw new IllegalArgumentException("boolean expected at " + pos);
        }

        private void skipValue() {
            skipWs();
            if (pos >= s.length()) {
                throw new IllegalArgumentException("value expected");
            }
            char c = s.charAt(pos);
            if (c == '"') {
                parseString();
            } else if (c == '{') {
                pos++;
                skipWs();
                if (consumeIf('}')) {
                    return;
                }
                while (true) {
                    skipWs();
                    parseString();
                    skipWs();
                    expect(':');
                    skipValue();
                    skipWs();
                    if (consumeIf(',')) {
                        continue;
                    }
                    expect('}');
                    return;
                }
            } else if (c == '[') {
                pos++;
                skipWs();
                if (consumeIf(']')) {
                    return;
                }
                while (true) {
                    skipValue();
                    skipWs();
                    if (consumeIf(',')) {
                        continue;
                    }
                    expect(']');
                    return;
                }
            } else {
                while (pos < s.length() && ",}] \t\n\r".indexOf(s.charAt(pos)) < 0) {
                    pos++;
                }
            }
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private void expect(char c) {
            if (pos >= s.length() || s.charAt(pos) != c) {
                throw new IllegalArgumentException("expected '" + c + "' at " + pos);
            }
            pos++;
        }

        private boolean consumeIf(char c) {
            if (pos < s.length() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        private void requireEnd() {
            if (pos != s.length()) {
                throw new IllegalArgumentException("trailing characters at " + pos);
            }
        }
    }
}
