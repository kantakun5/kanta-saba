package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * チョガス「棘」着弾後に残る棘床の純 Java 管理（B-275 §2.5）。
 * 円 r=2.0m、4.0 秒持続、0.5 秒ごとに 1.5 ダメージ（ダメージ適用は呼び出し側）。
 */
public final class HuntChogathSpikeField {

    public static final double RADIUS = 2.0d;
    public static final double DAMAGE = 1.5d;
    public static final long DURATION_MS = 4_000L;
    public static final long DAMAGE_INTERVAL_MS = 500L;

    public record Floor(long id, double x, double y, double z, long spawnedMs, long expiresMs) {}

    public record DamageDue(Floor floor, long dueMs) {}

    private static final class MutableFloor {
        private final long id;
        private final double x;
        private final double y;
        private final double z;
        private final long spawnedMs;
        private final long expiresMs;
        private long nextDamageMs;

        private MutableFloor(long id, double x, double y, double z, long nowMs) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
            this.spawnedMs = nowMs;
            this.expiresMs = nowMs + DURATION_MS;
            this.nextDamageMs = nowMs + DAMAGE_INTERVAL_MS;
        }

        private Floor snapshot() {
            return new Floor(id, x, y, z, spawnedMs, expiresMs);
        }
    }

    private final List<MutableFloor> floors = new ArrayList<>();
    private long nextId = 1L;

    public Floor spawn(double x, double y, double z, long nowMs) {
        MutableFloor floor = new MutableFloor(nextId++, x, y, z, nowMs);
        floors.add(floor);
        return floor.snapshot();
    }

    public Floor spawn(double x, double z, long nowMs) {
        return spawn(x, 0.0d, z, nowMs);
    }

    /**
     * 期限を迎えた床を除去し、除去した床一覧を返す。
     * 期限ちょうどの床は失効したものとして扱う（ダメージ間隔の最終回は期限前に出す）。
     */
    public List<Floor> pruneExpired(long nowMs) {
        List<Floor> removed = new ArrayList<>();
        Iterator<MutableFloor> it = floors.iterator();
        while (it.hasNext()) {
            MutableFloor floor = it.next();
            if (nowMs >= floor.expiresMs) {
                removed.add(floor.snapshot());
                it.remove();
            }
        }
        return List.copyOf(removed);
    }

    /**
     * 有効な床のうち、この呼び出しでダメージ間隔を迎えた分を返す（経過分はすべて返す）。
     * 失効した床は削除せず対象外としてスキップする（削除は {@link #pruneExpired} のみ）。
     */
    public List<DamageDue> pollDue(long nowMs) {
        List<DamageDue> due = new ArrayList<>();
        for (MutableFloor floor : floors) {
            if (nowMs >= floor.expiresMs) {
                continue;
            }
            while (floor.nextDamageMs <= nowMs && floor.nextDamageMs < floor.expiresMs) {
                due.add(new DamageDue(floor.snapshot(), floor.nextDamageMs));
                floor.nextDamageMs += DAMAGE_INTERVAL_MS;
            }
        }
        return List.copyOf(due);
    }

    public List<Floor> activeFloors(long nowMs) {
        List<Floor> out = new ArrayList<>(floors.size());
        for (MutableFloor floor : floors) {
            if (nowMs < floor.expiresMs) {
                out.add(floor.snapshot());
            }
        }
        return List.copyOf(out);
    }

    public boolean contains(double x, double z, Floor floor) {
        if (floor == null) {
            return false;
        }
        double dx = x - floor.x();
        double dz = z - floor.z();
        return dx * dx + dz * dz <= RADIUS * RADIUS + 1.0e-9d;
    }

    /** 有効な（未失効の）床が無い場合のみ true。失効床の削除はしない。 */
    public boolean isEmpty(long nowMs) {
        return floors.stream().allMatch(floor -> nowMs >= floor.expiresMs);
    }

    /** 有効な（未失効の）床の件数。失効床の削除はしない。 */
    public int size(long nowMs) {
        int count = 0;
        for (MutableFloor floor : floors) {
            if (nowMs < floor.expiresMs) {
                count++;
            }
        }
        return count;
    }

    public void clear() {
        floors.clear();
    }
}
