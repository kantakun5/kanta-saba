package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/**
 * イグニスレックス「炎竜ブレス掃射」後に残る溶岩床の純 Java 管理（B-275 §2.5）。
 * 円 r=2.2m、8.0 秒、0.5 秒ごとに 2.0 ダメージ（＋着火は呼び出し側）。
 * 氷属性スキル命中で最も近い有効な溶岩床 1 箇所を 10.0 秒の安全床へ冷却し、再燃しない。
 */
public final class HuntIgnisLavaField {

    public static final double RADIUS = 2.2d;
    public static final double DAMAGE = 2.0d;
    public static final long DURATION_MS = 8_000L;
    public static final long DAMAGE_INTERVAL_MS = 500L;
    public static final long COOLED_DURATION_MS = 10_000L;
    public static final double COOL_RANGE = 4.5d;

    public enum State {
        LAVA,
        COOLED
    }

    public record Floor(
            long id, double x, double y, double z, long spawnedMs, long expiresMs, State state) {}

    public record DamageDue(Floor floor, long dueMs) {}

    private static final class MutableFloor {
        private final long id;
        private final double x;
        private final double y;
        private final double z;
        private final long spawnedMs;
        private long expiresMs;
        private State state = State.LAVA;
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
            return new Floor(id, x, y, z, spawnedMs, expiresMs, state);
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
     * 溶岩床（冷却済みを除く）でダメージ間隔を迎えた分を返す。
     * 失効した床は削除せず対象外としてスキップする（削除は {@link #pruneExpired} のみ）。
     */
    public List<DamageDue> pollDue(long nowMs) {
        List<DamageDue> due = new ArrayList<>();
        for (MutableFloor floor : floors) {
            if (floor.state != State.LAVA || nowMs >= floor.expiresMs) {
                continue;
            }
            while (floor.nextDamageMs <= nowMs && floor.nextDamageMs < floor.expiresMs) {
                due.add(new DamageDue(floor.snapshot(), floor.nextDamageMs));
                floor.nextDamageMs += DAMAGE_INTERVAL_MS;
            }
        }
        return List.copyOf(due);
    }

    /**
     * プレイヤー位置から {@link #COOL_RANGE}m 以内の溶岩床のうち最も近い 1 箇所を冷却する。
     * 冷却済み床は対象にせず、再燃しない。冷却後の有効期限は冷却時点から 10 秒。
     */
    public Optional<Floor> coolNearest(double playerX, double playerZ, long nowMs) {
        MutableFloor best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (MutableFloor floor : floors) {
            if (floor.state != State.LAVA || nowMs >= floor.expiresMs) {
                continue;
            }
            double distSq = horizontalDistSq(playerX, playerZ, floor.x, floor.z);
            if (distSq > COOL_RANGE * COOL_RANGE + 1.0e-9d) {
                continue;
            }
            if (distSq < bestDistSq - 1.0e-12d
                    || (Math.abs(distSq - bestDistSq) <= 1.0e-12d && best != null && floor.id < best.id)) {
                best = floor;
                bestDistSq = distSq;
            }
        }
        if (best == null) {
            return Optional.empty();
        }
        best.state = State.COOLED;
        best.expiresMs = nowMs + COOLED_DURATION_MS;
        return Optional.of(best.snapshot());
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

    public boolean isDamageActive(long floorId, long nowMs) {
        for (MutableFloor floor : floors) {
            if (floor.id == floorId) {
                return floor.state == State.LAVA && nowMs < floor.expiresMs;
            }
        }
        return false;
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

    private static double horizontalDistSq(double ax, double az, double bx, double bz) {
        double dx = ax - bx;
        double dz = az - bz;
        return dx * dx + dz * dz;
    }
}
