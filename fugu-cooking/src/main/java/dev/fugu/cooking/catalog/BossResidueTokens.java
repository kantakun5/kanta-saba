package dev.fugu.cooking.catalog;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.Collection;
import java.util.Optional;

/**
 * B-251 精錬残滓 PDC 判定（純 Java）。
 *
 * <p>計画書 §3.2.3 の確定仕様どおり、ボス料理の材料は<strong>精錬残滓</strong>である。
 * 判定は PDC 名前空間 {@code fugu_bosslife} の {@code refined_id}
 * （{@link BossResidueCatalog#PDC_REFINED_ID}）の値のみで行う。生残滓
 * （{@code residue_id} のみ）・PDC なしの同名 Material・別ボスの精錬残滓は
 * 要求トークンに一致しない（精錬工程の迂回を防ぐ）。</p>
 */
public final class BossResidueTokens {

    private BossResidueTokens() {}

    /** PDC の {@code refined_id} 値が既知の精錬残滓 ID か（生残滓 ID は {@code false}）。 */
    public static boolean isRefinedResidueId(String pdcRefinedId) {
        return pdcRefinedId != null && BossResidueCatalog.byRefinedId(pdcRefinedId).isPresent();
    }

    /** 精錬残滓 PDC 値からトークンを作る。生残滓・未知・blank は空。 */
    public static Optional<IngredientToken> tokenForPdcRefinedId(String pdcRefinedId) {
        return IngredientToken.refinedResidueTokenForPdcRefinedId(pdcRefinedId);
    }

    /** トークンが精錬残滓（{@link IngredientToken.Kind#BOSS_REFINED_RESIDUE}）か。 */
    public static boolean isRefinedResidueToken(IngredientToken token) {
        return token != null && token.kind() == IngredientToken.Kind.BOSS_REFINED_RESIDUE;
    }

    /**
     * ゲートOFF時に料理ステーションへの投入を拒否すべきトークンか。
     * 精錬残滓のみが対象で、ゲートON時は常に {@code false}（従来どおり投入可）。
     * 投入経路（右クリック投入・地面ドロップ吸収・調理開始）の共通判定に使う。
     */
    public static boolean isBlockedWhenBossDishesDisabled(IngredientToken token, boolean bossDishesEnabled) {
        return !bossDishesEnabled && isRefinedResidueToken(token);
    }

    /** トークン集合に精錬残滓が含まれるか（null/空は {@code false}）。 */
    public static boolean containsRefinedResidue(Collection<? extends IngredientToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return false;
        }
        for (IngredientToken token : tokens) {
            if (isRefinedResidueToken(token)) {
                return true;
            }
        }
        return false;
    }

    /** トークン集合に、ゲートOFFで投入・調理を拒否すべき精錬残滓が含まれるか。 */
    public static boolean containsBlockedWhenBossDishesDisabled(
            Collection<? extends IngredientToken> tokens, boolean bossDishesEnabled) {
        return !bossDishesEnabled && containsRefinedResidue(tokens);
    }

    /** 集合内の最初の精錬残滓トークン（フィードバック表示名の取得用）。無ければ空。 */
    public static Optional<IngredientToken> firstRefinedResidueToken(
            Collection<? extends IngredientToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return Optional.empty();
        }
        for (IngredientToken token : tokens) {
            if (isRefinedResidueToken(token)) {
                return Optional.of(token);
            }
        }
        return Optional.empty();
    }

    /**
     * 要求トークンが、PDC {@code refined_id} 値を持つ精錬残滓で満たされるか。
     * 要求側が {@link IngredientToken.Kind#BOSS_REFINED_RESIDUE} でない場合は {@code false}。
     */
    public static boolean matches(IngredientToken required, String pdcRefinedId) {
        if (required == null || required.kind() != IngredientToken.Kind.BOSS_REFINED_RESIDUE) {
            return false;
        }
        return tokenForPdcRefinedId(pdcRefinedId)
                .map(token -> token.equals(required))
                .orElse(false);
    }
}
