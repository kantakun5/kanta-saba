package dev.fugu.api.combat;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * 9 ボスの弱点属性カタログ（B-275 §2.1・純 Java）。
 *
 * <p>ボス ID は {@code BossResidueCatalog} と同一のものを使い、確定順序で保持する。
 * 検索は前後空白 trim・大文字小文字無視で、null/blank/未知 ID は空を返す。</p>
 */
public final class BossWeaknessCatalog {

    /**
     * ボス 1 体の弱点定義。
     *
     * @param bossId ボス ID（{@code BossResidueCatalog} と同一。null/blank 不可）
     * @param element 弱点属性（null 不可）
     * @param displayName ボス表示名（null/blank 不可）
     */
    public record Entry(String bossId, BossElement element, String displayName) {
        public Entry {
            if (bossId == null || bossId.isBlank()) {
                throw new IllegalArgumentException("bossId は null/blank にできません");
            }
            Objects.requireNonNull(element, "element");
            if (displayName == null || displayName.isBlank()) {
                throw new IllegalArgumentException("displayName は null/blank にできません");
            }
        }

        /** 弱点属性（{@link #element()} の別名）。 */
        public BossElement weakness() {
            return element;
        }
    }

    /** 確定データ 9 件（順序固定・B-275 §2.1）。 */
    private static final List<Entry> ALL = List.copyOf(List.of(
            new Entry("nikillum", BossElement.LIGHTNING, "ニッキルム"),
            new Entry("chogath", BossElement.LIGHT, "チョガス"),
            new Entry("ignis_rex", BossElement.ICE, "紅蓮竜帝・イグニスレックス"),
            new Entry("glacies_mech", BossElement.FIRE, "氷結機神・グラキエス"),
            new Entry("ashvald", BossElement.NATURE, "灰燼の覇王・アシュヴァルド"),
            new Entry("iron_warden", BossElement.LIGHTNING, "アイアン・ウォーデン"),
            new Entry("arch_lich", BossElement.LIGHT, "アーク・リッチ"),
            new Entry("forge_titan", BossElement.ICE, "フォージ・タイタン"),
            new Entry("void_sovereign", BossElement.LIGHT, "ヴォイド・ソヴリン")));

    private BossWeaknessCatalog() {
    }

    /** 全 9 件を確定順序で返す（不変リスト）。 */
    public static List<Entry> all() {
        return ALL;
    }

    /** ボス ID から定義を検索する（trim・大文字小文字無視）。null/blank/未知は空。 */
    public static Optional<Entry> weaknessOf(String bossId) {
        String normalized = normalize(bossId);
        if (normalized == null) {
            return Optional.empty();
        }
        for (Entry entry : ALL) {
            if (entry.bossId().equals(normalized)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /** {@link #weaknessOf(String)} の別名。 */
    public static Optional<Entry> weaknessForBossId(String bossId) {
        return weaknessOf(bossId);
    }

    /** ボス ID から弱点属性を解決する（trim・大文字小文字無視）。null/blank/未知は空。 */
    public static Optional<BossElement> elementForBossId(String bossId) {
        return weaknessOf(bossId).map(Entry::element);
    }

    /** 指定元素がボスの弱点か。元素 null・ボス未知の場合は {@code false}。 */
    public static boolean isWeakness(String bossId, BossElement element) {
        if (element == null) {
            return false;
        }
        return elementForBossId(bossId).map(element::equals).orElse(false);
    }

    private static String normalize(String bossId) {
        if (bossId == null || bossId.isBlank()) {
            return null;
        }
        return bossId.trim().toLowerCase(Locale.ROOT);
    }
}
