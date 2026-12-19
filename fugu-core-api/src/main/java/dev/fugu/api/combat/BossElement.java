package dev.fugu.api.combat;

import java.util.Locale;
import java.util.Optional;

/**
 * ボスの弱点属性（B-275 §2.1）。
 *
 * <p>{@code fugu-combat} の {@code ElementType} 6 種と 1:1 対応する純 Java enum。
 * {@link #DARK} は現行 9 ボスの弱点には使われないが、対応表として定義に含める。</p>
 */
public enum BossElement {
    /** 炎。 */
    FIRE("炎"),
    /** 氷。 */
    ICE("氷"),
    /** 雷。 */
    LIGHTNING("雷"),
    /** 自然。 */
    NATURE("自然"),
    /** 光。 */
    LIGHT("光"),
    /** 闇（弱点としては未使用）。 */
    DARK("闇");

    private final String displayJa;

    BossElement(String displayJa) {
        this.displayJa = displayJa;
    }

    /** 日本語表示名（炎/氷/雷/自然/光/闇）。 */
    public String displayJa() {
        return displayJa;
    }

    /** 識別子（enum 名。例: {@code "LIGHTNING"}）。 */
    public String id() {
        return name();
    }

    /**
     * enum 名を解析する（前後空白 trim・大文字小文字無視）。
     *
     * @param value 解析対象（null/blank/不正値は空）
     * @return 一致する元素、なければ {@link Optional#empty()}
     */
    public static Optional<BossElement> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (BossElement element : values()) {
            if (element.name().equals(normalized)) {
                return Optional.of(element);
            }
        }
        return Optional.empty();
    }
}
