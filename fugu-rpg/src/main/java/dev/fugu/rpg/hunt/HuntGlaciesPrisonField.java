package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * グラキエス「氷牢拘束」の氷殻耐久の純 Java 管理（B-275 §2.5）。
 *
 * <ul>
 *   <li>耐久 20、7.0 秒で自然失効。</li>
 *   <li>(a) 炎属性スキルがボスへ命中するたび囚われ全員 −10。</li>
 *   <li>(b) 他プレイヤーの攻撃は氷殻が肩代わりし −5（イベントキャンセルは呼び出し側）。</li>
 *   <li>(c) 右クリックでも −5。同一攻撃者→対象は 0.5 秒 CD。</li>
 * </ul>
 * 耐久 0 で即解除（freeze/slow/mining fatigue 除去等の演出は呼び出し側）。
 */
public final class HuntGlaciesPrisonField {

    public static final int MAX_DURABILITY = 20;
    public static final int FIRE_HIT_DAMAGE = 10;
    public static final int SHELL_HIT_DAMAGE = 5;
    public static final long DURATION_MS = 7_000L;
    public static final long INTERACT_COOLDOWN_MS = 500L;

    /** 耐久減少の結果。 */
    public record HitResult(boolean applied, boolean freed, int remainingDurability) {}

    private static final HitResult NOT_IMPRISONED = new HitResult(false, false, 0);

    private static final class Shell {
        private int durability;
        private final long expiresMs;

        private Shell(long expiresMs) {
            this.durability = MAX_DURABILITY;
            this.expiresMs = expiresMs;
        }
    }

    private final Map<UUID, Shell> shells = new ConcurrentHashMap<>();
    private final Map<String, Long> lastInteractMs = new ConcurrentHashMap<>();

    public void imprison(UUID playerId, long nowMs) {
        if (playerId == null) {
            return;
        }
        shells.put(playerId, new Shell(nowMs + DURATION_MS));
    }

    /**
     * 失効した氷殻は削除せず対象外として扱う（失効削除は {@link #expire} のみが行う）。
     */
    public boolean isImprisoned(UUID playerId, long nowMs) {
        if (playerId == null) {
            return false;
        }
        Shell shell = shells.get(playerId);
        return shell != null && nowMs < shell.expiresMs;
    }

    public int remainingDurability(UUID playerId, long nowMs) {
        if (!isImprisoned(playerId, nowMs)) {
            return 0;
        }
        Shell shell = shells.get(playerId);
        return shell == null ? 0 : Math.max(0, shell.durability);
    }

    /**
     * (a) 炎属性スキル命中: 囚われている全プレイヤーの耐久 −10。解除されたプレイヤー一覧を返す。
     * 失効した氷殻は対象外としてスキップし削除しない（削除は {@link #expire} のみ）。
     */
    public List<UUID> damageByFireHit(long nowMs) {
        List<UUID> freed = new ArrayList<>();
        for (Map.Entry<UUID, Shell> entry : shells.entrySet()) {
            Shell shell = entry.getValue();
            if (nowMs >= shell.expiresMs) {
                continue;
            }
            shell.durability -= FIRE_HIT_DAMAGE;
            if (shell.durability <= 0) {
                freed.add(entry.getKey());
            }
        }
        for (UUID id : freed) {
            shells.remove(id);
            clearInteractFor(id);
        }
        return List.copyOf(freed);
    }

    /** (b) 他プレイヤーの攻撃を氷殻が肩代わり: 対象耐久 −5。 */
    public HitResult damageByShellHit(UUID targetId, long nowMs) {
        if (targetId == null || !isImprisoned(targetId, nowMs)) {
            return NOT_IMPRISONED;
        }
        return applyDamage(targetId, SHELL_HIT_DAMAGE);
    }

    /** (c) 右クリック: 同一攻撃者→対象 0.5 秒 CD で対象耐久 −5。本人操作は無効。 */
    public HitResult damageByInteract(UUID targetId, UUID attackerId, long nowMs) {
        if (targetId == null || attackerId == null || targetId.equals(attackerId)) {
            return NOT_IMPRISONED;
        }
        if (!isImprisoned(targetId, nowMs)) {
            return NOT_IMPRISONED;
        }
        String key = interactKey(attackerId, targetId);
        Long last = lastInteractMs.get(key);
        if (last != null && nowMs - last < INTERACT_COOLDOWN_MS) {
            return new HitResult(false, false, remainingDurability(targetId, nowMs));
        }
        lastInteractMs.put(key, nowMs);
        return applyDamage(targetId, SHELL_HIT_DAMAGE);
    }

    /**
     * 期限切れの氷殻を除去する唯一の入口。失効したプレイヤー一覧を返す（効果除去は呼び出し側）。
     * その他のメソッドは失効した氷殻を削除せず対象外として扱う。
     */
    public List<UUID> expire(long nowMs) {
        List<UUID> expired = new ArrayList<>();
        Iterator<Map.Entry<UUID, Shell>> it = shells.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Shell> entry = it.next();
            if (nowMs >= entry.getValue().expiresMs) {
                expired.add(entry.getKey());
                it.remove();
            }
        }
        for (UUID id : expired) {
            clearInteractFor(id);
        }
        return List.copyOf(expired);
    }

    /** 有効な（未失効の）氷殻のプレイヤー一覧。失効分の削除はしない。 */
    public List<UUID> imprisonedIds(long nowMs) {
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<UUID, Shell> entry : shells.entrySet()) {
            if (nowMs < entry.getValue().expiresMs) {
                out.add(entry.getKey());
            }
        }
        return List.copyOf(out);
    }

    /** 明示解除（死亡・退出・浄化等の後始末用）。解除できた場合のみ true。 */
    public boolean release(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        boolean removed = shells.remove(playerId) != null;
        if (removed) {
            clearInteractFor(playerId);
        }
        return removed;
    }

    /** 有効な（未失効の）氷殻の件数。失効分の削除はしない。 */
    public int size(long nowMs) {
        int count = 0;
        for (Shell shell : shells.values()) {
            if (nowMs < shell.expiresMs) {
                count++;
            }
        }
        return count;
    }

    public void clear() {
        shells.clear();
        lastInteractMs.clear();
    }

    private HitResult applyDamage(UUID targetId, int amount) {
        Shell shell = shells.get(targetId);
        if (shell == null) {
            return NOT_IMPRISONED;
        }
        shell.durability -= amount;
        if (shell.durability <= 0) {
            shells.remove(targetId);
            clearInteractFor(targetId);
            return new HitResult(true, true, 0);
        }
        return new HitResult(true, false, shell.durability);
    }

    private void clearInteractFor(UUID playerId) {
        String suffix = "->" + playerId;
        String prefix = playerId + "->";
        lastInteractMs.keySet().removeIf(key -> key.startsWith(prefix) || key.endsWith(suffix));
    }

    private static String interactKey(UUID attackerId, UUID targetId) {
        return Objects.requireNonNull(attackerId) + "->" + Objects.requireNonNull(targetId);
    }
}
