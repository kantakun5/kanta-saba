package dev.fugu.api.combat;

import java.util.Objects;

/**
 * 現在処理中の攻撃元素を伝播する ThreadLocal コンテキスト（B-275 §3.3-1）。
 *
 * <p>{@code fugu-combat} のスキルダメージ経路が {@link #run} で元素を積み、
 * 同一スレッドのイベントリスナー（ハント/レイド）が {@link #current()} を読む。
 * 元素なし（通常攻撃等）は {@code null} とし、「通常ヒット」として扱う。</p>
 *
 * <p>{@link #run} は実行前の値を保存し、終了時に例外の有無にかかわらず復元する。
 * ネスト時は外側の値へ戻る。{@code element} が null の場合は内側を「元素なし」にして
 * 実行し、外側の値は復元される。</p>
 */
public final class BossHitContext {

    private static final ThreadLocal<BossElement> CURRENT = new ThreadLocal<>();

    private BossHitContext() {
    }

    /**
     * 現在のスレッドの元素（なければ {@code null}）。
     */
    public static BossElement current() {
        return CURRENT.get();
    }

    /**
     * 指定元素を積んで {@code action} を実行し、元の値を復元する。
     *
     * @param element 積む元素（null 可。その場合は「元素なし」で実行する）
     * @param action 実行する処理（null 不可）
     * @throws NullPointerException {@code action} が null の場合
     */
    public static void run(BossElement element, Runnable action) {
        Objects.requireNonNull(action, "action");
        BossElement previous = CURRENT.get();
        if (element == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(element);
        }
        try {
            action.run();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /** 現在のスレッドの元素を消去する（通常は {@link #run} の復元機構を使う）。 */
    public static void clear() {
        CURRENT.remove();
    }
}
