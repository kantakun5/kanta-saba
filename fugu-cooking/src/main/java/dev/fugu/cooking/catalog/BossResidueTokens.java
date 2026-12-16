package dev.fugu.cooking.catalog;

import dev.fugu.api.item.BossResidueCatalog;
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
