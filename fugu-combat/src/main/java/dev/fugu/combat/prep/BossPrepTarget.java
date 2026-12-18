package dev.fugu.combat.prep;

import java.util.Set;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * 対ボス準備品（B-251）用の厳格ボス判定。
 *
 * <p>ハントボス（{@code fugu_hunt_boss}）とレイドボス（{@code fugu_raid_boss}）の
 * スコアボードタグを持つエンティティのみをボスとして扱う。{@code Boss}
 * インターフェース（Wither / Ender Dragon 等）・Warden・Ravager・Elite・
 * 行商人ミニボス（{@code fugu_raid_miniboss}）・村人・ペット・プレイヤー・防具立ては対象外であり、
 * 既存の緩いボス判定（{@code CombatDamageListener.isBossLike}）とは使わない。</p>
 *
 * <p>タグ文字列は本クラスに 1 箇所だけ定義する（{@code fugu-rpg} の
 * {@code HuntSpawner.BOSS_TAG} および {@code fugu-raid} の
 * {@code RaidBossService.RAID_BOSS_TAG} と一致することを単体テストで固定する）。</p>
 */
public final class BossPrepTarget {

    /** ハントボスのスコアボードタグ。 */
    public static final String HUNT_BOSS_TAG = "fugu_hunt_boss";

    /** レイドボスのスコアボードタグ。 */
    public static final String RAID_BOSS_TAG = "fugu_raid_boss";

    private BossPrepTarget() {}

    /**
     * ハント/レイドのボスタグを持つエンティティかどうか。
     *
     * @param entity 判定するエンティティ（null の場合は {@code false}）
     * @return ボスタグを持つ場合のみ {@code true}
     */
    public static boolean isBossEntity(Entity entity) {
        if (entity == null || entity instanceof Player || entity instanceof ArmorStand) {
            return false;
        }
        Set<String> tags = entity.getScoreboardTags();
        if (tags == null) {
            return false;
        }
        return tags.contains(HUNT_BOSS_TAG) || tags.contains(RAID_BOSS_TAG);
    }
}
