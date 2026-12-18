package dev.fugu.cooking.catalog;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Canonical recipe token representing a custom ingredient, vanilla material, recipe tag,
 * B-184 custom fish, or seasoning.
 */
public final class IngredientToken implements Comparable<IngredientToken> {
    public enum Kind {
        INGREDIENT,
        MATERIAL,
        TAG,
        CUSTOM_FISH,
        SEASONING,
        /**
         * B-251 精錬残滓（生残滓ではない。精錬工程を経たものだけがボス料理の材料になる）。
         * {@code id()} は {@link BossResidueCatalog} の精錬残滓 ID（{@code *_refined}）。
         */
        BOSS_REFINED_RESIDUE
    }

    /** 精錬残滓 ID -> 短縮キー（canonical {@code ing:refined_<short>} 用）。ボス料理 4 種のみ定義。 */
    private static final Map<String, String> REFINED_SHORT_KEYS = Map.of(
            "ignis_rex_refined", "ignis",
            "glacies_mech_refined", "glacies",
            "ashvald_refined", "ashvald",
            "void_sovereign_refined", "void");

    public static final String TAG_ANY_FISH = "ANY_FISH";
    public static final String TAG_ANY_BEEF = "ANY_BEEF";
    public static final String TAG_ANY_MUSHROOM = "ANY_MUSHROOM";

    private static final Set<String> VANILLA_FISH_MATERIALS =
            Set.of("COD", "COOKED_COD", "SALMON", "COOKED_SALMON", "TROPICAL_FISH", "PUFFERFISH");
    private static final Set<String> VANILLA_BEEF_MATERIALS = Set.of("BEEF", "COOKED_BEEF");
    private static final Set<String> VANILLA_MUSHROOM_MATERIALS =
            Set.of("BROWN_MUSHROOM", "RED_MUSHROOM");

    private static final Map<String, String> MATERIAL_JP_NAMES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("WHEAT", "小麦");
        m.put("EGG", "卵");
        m.put("MILK_BUCKET", "牛乳");
        m.put("SUGAR", "砂糖");
        m.put("BREAD", "パン");
        m.put("CARROT", "ニンジン");
        m.put("GOLDEN_CARROT", "金のニンジン");
        m.put("POTATO", "ジャガイモ");
        m.put("BAKED_POTATO", "ベイクドポテト");
        m.put("CHICKEN", "生鶏肉");
        m.put("COOKED_CHICKEN", "焼き鳥肉");
        m.put("BEEF", "生牛肉");
        m.put("COOKED_BEEF", "ステーキ");
        m.put("PORKCHOP", "生豚肉");
        m.put("COOKED_PORKCHOP", "焼き豚肉");
        m.put("MUTTON", "生羊肉");
        m.put("COOKED_MUTTON", "焼き羊肉");
        m.put("RABBIT", "生ウサギ肉");
        m.put("COOKED_RABBIT", "焼きウサギ肉");
        m.put("HONEY_BOTTLE", "ハチミツ");
        m.put("APPLE", "リンゴ");
        m.put("GOLDEN_APPLE", "金のリンゴ");
        m.put("ENCHANTED_GOLDEN_APPLE", "エンチャント金のリンゴ");
        m.put("SWEET_BERRIES", "スイートベリー");
        m.put("GLOW_BERRIES", "グロウベリー");
        m.put("COCOA_BEANS", "カカオ豆");
        m.put("BROWN_MUSHROOM", "茶色いキノコ");
        m.put("RED_MUSHROOM", "赤いキノコ");
        m.put("COD", "タラ");
        m.put("COOKED_COD", "焼きタラ");
        m.put("SALMON", "サケ");
        m.put("COOKED_SALMON", "焼きサケ");
        m.put("TROPICAL_FISH", "熱帯魚");
        m.put("PUFFERFISH", "フグ");
        m.put("BEETROOT", "ビートルート");
        m.put("PUMPKIN", "カボチャ");
        m.put("MELON_SLICE", "スイカ");
        m.put("KELP", "昆布");
        m.put("DRIED_KELP", "乾燥昆布");
        m.put("CHORUS_FRUIT", "コーラスフルーツ");
        m.put("GLISTERING_MELON_SLICE", "きらめくスイカ");
        m.put("ROTTEN_FLESH", "腐った肉");
        m.put("SPIDER_EYE", "クモの目");
        m.put("FERMENTED_SPIDER_EYE", "発酵したクモの目");
        m.put("POISONOUS_POTATO", "青くなったジャガイモ");
        m.put("BONE", "骨");
        m.put("BONE_MEAL", "骨粉");
        m.put("SLIME_BALL", "スライムボール");
        m.put("MAGMA_CREAM", "マグマクリーム");
        m.put("DIRT", "土");
        m.put("COBBLESTONE", "丸石");
        m.put("STONE", "石");
        m.put("GRAVEL", "砂利");
        m.put("SAND", "砂");
        m.put("COAL", "石炭");
        m.put("CHARCOAL", "木炭");
        m.put("GUNPOWDER", "火薬");
        m.put("STRING", "糸");
        MATERIAL_JP_NAMES = Collections.unmodifiableMap(m);
    }

    private final Kind kind;
    private final String id;
    private final String canonical;

    private IngredientToken(Kind kind, String id, String canonical) {
        this.kind = kind;
        this.id = id;
        this.canonical = canonical;
    }

    public static IngredientToken ofIngredient(IngredientId ingredient) {
        Objects.requireNonNull(ingredient, "ingredient");
        return new IngredientToken(Kind.INGREDIENT, ingredient.id(), "ing:" + ingredient.id());
    }

    public static IngredientToken ofMaterial(String materialName) {
        Objects.requireNonNull(materialName, "materialName");
        String norm = materialName.strip().toUpperCase(Locale.ROOT);
        if (norm.startsWith("MAT:")) {
            norm = norm.substring(4);
        }
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("empty material name");
        }
        return new IngredientToken(Kind.MATERIAL, norm, "mat:" + norm);
    }

    public static IngredientToken ofTag(String tagName) {
        Objects.requireNonNull(tagName, "tagName");
        String norm = tagName.strip().toUpperCase(Locale.ROOT);
        if (norm.startsWith("TAG:")) {
            norm = norm.substring(4);
        }
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("empty tag name");
        }
        return new IngredientToken(Kind.TAG, norm, "tag:" + norm);
    }

    public static IngredientToken ofCustomFish(String fishId) {
        Objects.requireNonNull(fishId, "fishId");
        String norm = fishId.strip().toLowerCase(Locale.ROOT);
        if (norm.startsWith("fish:")) {
            norm = norm.substring(5);
        }
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("empty fish id");
        }
        return new IngredientToken(Kind.CUSTOM_FISH, norm, "fish:" + norm);
    }

    public static IngredientToken ofSeasoning(SeasoningType seasoning) {
        Objects.requireNonNull(seasoning, "seasoning");
        return new IngredientToken(Kind.SEASONING, seasoning.id(), "seasoning:" + seasoning.id());
    }

    /**
     * 精錬残滓トークンを生成する（B-251 §3.2.3・計画書確定仕様）。
     * 引数は {@link BossResidueCatalog} の精錬残滓 ID（例: {@code ignis_rex_refined}）。
     * 生残滓 ID・未知 ID は受け付けない（精錬工程の迂回を防ぐ）。
     */
    public static IngredientToken ofRefinedResidue(String refinedId) {
        BossResidueCatalog.Residue residue = BossResidueCatalog.byRefinedId(refinedId)
                .orElseThrow(() -> new IllegalArgumentException("unknown refined residue id: " + refinedId));
        String shortKey = REFINED_SHORT_KEYS.getOrDefault(residue.refinedId(), residue.refinedId());
        return new IngredientToken(Kind.BOSS_REFINED_RESIDUE, residue.refinedId(), "ing:refined_" + shortKey);
    }

    /**
     * PDC の {@code refined_id} 値（精錬残滓のみ）からトークンを作る。生残滓 ID・未知・blank は空。
     * Material 名だけでは一致しない（PDC なしアイテムはここを通らない）。
     */
    public static Optional<IngredientToken> refinedResidueTokenForPdcRefinedId(String pdcRefinedId) {
        if (pdcRefinedId == null || pdcRefinedId.isBlank()) {
            return Optional.empty();
        }
        return BossResidueCatalog.byRefinedId(pdcRefinedId)
                .map(r -> ofRefinedResidue(r.refinedId()));
    }

    /**
     * レシピ表記（{@code ing:refined_*} 等）から精錬残滓トークンを解決する。
     * 受け付けるのは短縮キーと精錬IDのみ（生残滓ID・ボスIDの別名は受け付けない）。
     */
    private static Optional<IngredientToken> parseRefinedResidue(String suffix) {
        if (suffix == null || suffix.isBlank()) {
            return Optional.empty();
        }
        String s = suffix.strip().toLowerCase(Locale.ROOT);
        // 短縮キー（ignis / glacies / ashvald / void）
        for (Map.Entry<String, String> e : REFINED_SHORT_KEYS.entrySet()) {
            if (e.getValue().equals(s)) {
                return Optional.of(ofRefinedResidue(e.getKey()));
            }
        }
        // 精錬IDそのもの（ignis_rex_refined 等）
        return refinedResidueTokenForPdcRefinedId(s);
    }

    public static IngredientToken parse(String raw) {
        Objects.requireNonNull(raw, "raw");
        String s = raw.strip();
        String lower = s.toLowerCase(Locale.ROOT);
        // B-251 精錬残滓トークン。通常食材 ing: より先に処理する（ing:refined_* は IngredientId に無い）。
        String[] refinedPrefixes = {"ing:refined_", "ing:refined:", "refined:", "boss_refined:"};
        for (String prefix : refinedPrefixes) {
            if (lower.startsWith(prefix)) {
                return parseRefinedResidue(lower.substring(prefix.length()))
                        .orElseThrow(() -> new IllegalArgumentException("unknown refined residue token: " + raw));
            }
        }
        if (lower.startsWith("ing:")) {
            String id = lower.substring(4);
            IngredientId ing = IngredientId.byId(id)
                    .orElseThrow(() -> new IllegalArgumentException("unknown ingredient: " + id));
            return ofIngredient(ing);
        }
        if (lower.startsWith("mat:")) {
            return ofMaterial(s.substring(4));
        }
        if (lower.startsWith("tag:")) {
            return ofTag(s.substring(4));
        }
        if (lower.startsWith("fish:")) {
            return ofCustomFish(s.substring(5));
        }
        if (lower.startsWith("seasoning:")) {
            String id = lower.substring(10);
            SeasoningType st = SeasoningType.byId(id)
                    .orElseThrow(() -> new IllegalArgumentException("unknown seasoning: " + id));
            return ofSeasoning(st);
        }
        throw new IllegalArgumentException("invalid token: " + raw);
    }

    public Kind kind() {
        return kind;
    }

    public String id() {
        return id;
    }

    public String canonical() {
        return canonical;
    }

    public Optional<IngredientId> asIngredient() {
        return kind == Kind.INGREDIENT ? IngredientId.byId(id) : Optional.empty();
    }

    public Optional<SeasoningType> asSeasoning() {
        return kind == Kind.SEASONING ? SeasoningType.byId(id) : Optional.empty();
    }

    /** 精錬残滓トークンの場合のみ、その {@link BossResidueCatalog.Residue} を返す。 */
    public Optional<BossResidueCatalog.Residue> asRefinedResidue() {
        return kind == Kind.BOSS_REFINED_RESIDUE ? BossResidueCatalog.byRefinedId(id) : Optional.empty();
    }

    public boolean isFishLike() {
        if (kind == Kind.CUSTOM_FISH) {
            return true;
        }
        if (kind == Kind.TAG && TAG_ANY_FISH.equals(id)) {
            return true;
        }
        return kind == Kind.MATERIAL && VANILLA_FISH_MATERIALS.contains(id);
    }

    public boolean isBeefLike() {
        if (kind == Kind.TAG && TAG_ANY_BEEF.equals(id)) {
            return true;
        }
        if (kind == Kind.INGREDIENT && "wagyu_sirloin".equals(id)) {
            return true;
        }
        return kind == Kind.MATERIAL && VANILLA_BEEF_MATERIALS.contains(id);
    }

    public boolean isMushroomLike() {
        if (kind == Kind.TAG && TAG_ANY_MUSHROOM.equals(id)) {
            return true;
        }
        if (kind == Kind.INGREDIENT && "truffle".equals(id)) {
            return true;
        }
        return kind == Kind.MATERIAL && VANILLA_MUSHROOM_MATERIALS.contains(id);
    }

    /** Checks if {@code this} requirement token accepts the given concrete {@code input} token. */
    public boolean matches(IngredientToken input) {
        if (input == null) {
            return false;
        }
        if (this.kind == Kind.TAG) {
            return switch (this.id) {
                case TAG_ANY_FISH -> input.isFishLike();
                case TAG_ANY_BEEF -> input.isBeefLike();
                case TAG_ANY_MUSHROOM -> input.isMushroomLike();
                default -> false;
            };
        }
        return this.canonical.equals(input.canonical);
    }

    /** Whitelisted Japanese display name (safe for GUI & AI prompts; never echoes player input). */
    public String japaneseName() {
        return switch (kind) {
            case BOSS_REFINED_RESIDUE -> BossResidueCatalog.byRefinedId(id)
                    .map(BossResidueCatalog.Residue::refinedName).orElse(id);
            case INGREDIENT -> IngredientId.byId(id).map(IngredientId::displayName).orElse(id);
            case SEASONING -> SeasoningType.byId(id).map(SeasoningType::displayName).orElse(id);
            case CUSTOM_FISH -> FishBonusLogic.displayNameFor(id);
            case TAG -> switch (id) {
                case TAG_ANY_FISH -> "お好みの魚";
                case TAG_ANY_BEEF -> "牛肉";
                case TAG_ANY_MUSHROOM -> "キノコ";
                default -> id;
            };
            case MATERIAL -> MATERIAL_JP_NAMES.getOrDefault(id, sanitizeSafeMaterialLabel(id));
        };
    }

    private static String sanitizeSafeMaterialLabel(String matId) {
        StringBuilder sb = new StringBuilder(matId.length());
        for (int i = 0; i < matId.length() && sb.length() < 24; i++) {
            char c = matId.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c == '_' ? ' ' : Character.toLowerCase(c));
            }
        }
        return sb.length() == 0 ? "食材" : sb.toString();
    }

    @Override
    public int compareTo(IngredientToken o) {
        return this.canonical.compareTo(o.canonical);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof IngredientToken other && canonical.equals(other.canonical);
    }

    @Override
    public int hashCode() {
        return canonical.hashCode();
    }

    @Override
    public String toString() {
        return canonical;
    }
}
