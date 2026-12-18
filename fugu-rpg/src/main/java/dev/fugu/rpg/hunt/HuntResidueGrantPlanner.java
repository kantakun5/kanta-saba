package dev.fugu.rpg.hunt;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.Optional;

/**
 * B-251 ハント残滓の付与個数判定（純 Java・計画書 §3.2.1 確定値）。
 *
 * <ul>
 *   <li>その日そのボスの初回討伐（当日既付与 0）: 確定 1 個</li>
 *   <li>2 回目以降（当日既付与 1 以上）: {@link BossResidueCatalog#extraGrantOnRoll} の 25% で 1 個</li>
 *   <li>MVP（ダメージ MVP または支援 MVP）: 追加 +1 個。ただし 1 日上限を超えない</li>
 *   <li>未知ボス ID・レイド区分はハント側では no-op（0 個）</li>
 * </ul>
 */
public final class HuntResidueGrantPlanner {

    private HuntResidueGrantPlanner() {}

    /** ボス ID からハント区分の残滓だけを解決する。未知 ID / レイド区分は空。 */
    public static Optional<BossResidueCatalog.Residue> resolveHuntResidue(String bossId) {
        return BossResidueCatalog.byBossId(bossId)
                .filter(r -> r.category() == BossResidueCatalog.Category.HUNT);
    }

    /** 対象ボス ID がハント残滓として処理可能かを返す。 */
    public static boolean isHuntResidueBoss(String bossId) {
        return resolveHuntResidue(bossId).isPresent();
    }

    /**
     * 付与個数を決める。
     *
     * @param residue 残滓定義（null は 0 個）
     * @param alreadyGrantedToday その日そのボスの既付与数
     * @param mvp MVP か（ダメージ MVP または支援 MVP。両方でも追加は +1 のみ）
     * @param roll0to99 2 回目以降の抽選用ロール 0..99（初回時は未使用）
     * @return 付与個数（0..日次上限の残り）
     */
    /** 基本付与とMVP追加の内訳（メール冪等キーを種別ごとに分けるため）。 */
    public record Plan(int baseCount, int mvpCount) {
        public int total() {
            return baseCount + mvpCount;
        }
    }

    /**
     * 基本（初回確定/25%抽選）とMVP追加の内訳を決める。
     * 日次上限の残りは基本から優先して割り当て、合計が上限を超えない（確定仕様・P2-8）。
     */
    public static Plan plan(
            BossResidueCatalog.Residue residue, int alreadyGrantedToday, boolean mvp, int roll0to99) {
        if (residue == null || residue.category() != BossResidueCatalog.Category.HUNT) {
            return new Plan(0, 0);
        }
        int remaining = BossResidueCatalog.remainingToday(residue, alreadyGrantedToday);
        if (remaining <= 0) {
            return new Plan(0, 0);
        }
        int baseDesired;
        if (alreadyGrantedToday <= 0) {
            baseDesired = 1;
        } else {
            baseDesired = BossResidueCatalog.extraGrantOnRoll(residue, roll0to99) ? 1 : 0;
        }
        int baseCount = Math.min(baseDesired, remaining);
        int mvpCount = mvp ? Math.min(1, remaining - baseCount) : 0;
        return new Plan(baseCount, mvpCount);
    }

    public static int grantCount(
            BossResidueCatalog.Residue residue, int alreadyGrantedToday, boolean mvp, int roll0to99) {
        return plan(residue, alreadyGrantedToday, mvp, roll0to99).total();
    }

    /** ボス ID 版。未知 ID / レイド区分は 0 個（no-op）。 */
    public static int grantCountForBossId(
            String bossId, int alreadyGrantedToday, boolean mvp, int roll0to99) {
        Optional<BossResidueCatalog.Residue> residue = resolveHuntResidue(bossId);
        if (residue.isEmpty()) {
            return 0;
        }
        return grantCount(residue.get(), alreadyGrantedToday, mvp, roll0to99);
    }
}
