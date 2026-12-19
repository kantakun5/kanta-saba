package dev.fugu.combat;

import dev.fugu.api.combat.BossElement;
import dev.fugu.combat.core.ElementType;
import java.util.UUID;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;

/**
 * {@code fugu-combat} の {@link ElementType} を共通コアの {@link BossElement} へ 1:1 対応させる
 * ヘルパ（B-275 §2.1 / §3.3-1）。null は「元素なし（通常ヒット）」を表し、そのまま null を返す。
 *
 * <p>あわせて、ジャスト回避／カウンターシグナル（{@code BossStanceSignals}）へ渡す攻撃元
 * エンティティ UUID の解決もここに集約する（投射物は射手、それ以外は damager 自身）。</p>
 */
public final class CombatBossElement {

    private CombatBossElement() {}

    /** 元素を {@link BossElement} へ変換する（null は null）。 */
    public static BossElement from(ElementType element) {
        if (element == null) {
            return null;
        }
        return switch (element) {
            case FIRE -> BossElement.FIRE;
            case ICE -> BossElement.ICE;
            case LIGHTNING -> BossElement.LIGHTNING;
            case NATURE -> BossElement.NATURE;
            case LIGHT -> BossElement.LIGHT;
            case DARK -> BossElement.DARK;
        };
    }

    /** {@link BossElement} の識別子コード（null は空文字）。 */
    public static String code(BossElement element) {
        return element == null ? "" : element.id();
    }

    /** {@link ElementType} の識別子コード（null は空文字）。 */
    public static String code(ElementType element) {
        return code(from(element));
    }

    /** 識別子コードを {@link BossElement} へ解析する（未知コードは null）。 */
    public static BossElement parseCode(String code) {
        return BossElement.parse(code).orElse(null);
    }

    /**
     * ダメージイベントから攻撃元エンティティの UUID を解決する。
     * {@link EntityDamageByEntityEvent} でなければ null（元素なしイベント等）。
     */
    public static UUID resolveDamageSource(EntityDamageEvent event) {
        if (!(event instanceof EntityDamageByEntityEvent byEntity)) {
            return null;
        }
        return resolveEntityId(byEntity.getDamager());
    }

    /** エンティティから攻撃元 UUID を解決する（投射物は射手、それ以外は自身。解決不能は null）。 */
    public static UUID resolveEntityId(Entity entity) {
        if (entity == null) {
            return null;
        }
        if (entity instanceof Projectile projectile) {
            return projectile.getShooter() instanceof Entity shooter ? shooter.getUniqueId() : null;
        }
        return entity.getUniqueId();
    }
}
