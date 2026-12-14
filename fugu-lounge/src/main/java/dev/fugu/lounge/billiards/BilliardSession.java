package dev.fugu.lounge.billiards;

import dev.fugu.lounge.core.BilliardPhysics;
import dev.fugu.lounge.core.BilliardRules;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;

/**
 * Runtime state for an active or lobby billiard match on a specific table installation.
 */
public final class BilliardSession {
    public enum State {
        LOBBY,
        AIMING,
        CHARGING,
        BALL_IN_HAND,
        SIMULATING,
        FINISHED
    }

    public static final int CHARGE_HALF_PERIOD_TICKS = 20;
    public static final double MIN_POWER = 0.15;
    public static final double MAX_POWER = 1.00;
    public static final int FINISH_RESET_TICKS = 100;
    /** 45 seconds per shot in two-player matches ([G8-M43-08]). */
    public static final long SHOT_TIMEOUT_MS = 45_000L;
    /** Consecutive shot timeouts that lose the match. */
    public static final int MAX_CONSECUTIVE_TIMEOUTS = 2;

    private final UUID matchId;
    private InstallationRecord installation;
    private final BilliardRules.Mode mode;
    private State state;

    private final UUID hostUuid;
    private final String hostName;
    private UUID opponentUuid;
    private String opponentName;
    private final long stakeMinor;

    private boolean wagerLocked;
    private boolean lockingInProgress;

    private BilliardPhysics physics;
    private BilliardRules rules;

    private double aimAngleRad;
    private float lastPlayerYaw;
    private boolean hasLastPlayerYaw;
    private int chargeTicks;
    private int strokeTicksRemaining;
    private double lockedPower01;

    private int totalShotsTaken;
    private final int[] shotsTakenByPlayer = new int[2];
    private boolean hostShotAfterBreak;
    private boolean opponentShotAfterBreak;
    private int processedCollisionCount;
    private final List<Integer> pocketOrder = new ArrayList<>(15);
    private final Map<Integer, Integer> pocketDropTicks = new HashMap<>(15);

    private double previewCueX = BilliardPhysics.HEAD_SPOT_X;
    private double previewCueZ = 0.0;
    private boolean previewCueValid = true;

    private long turnStartedMs = 0L;
    private final int[] consecutiveTimeouts = new int[2];

    private UUID disconnectedPlayerUuid;
    private long disconnectDeadlineMs;
    private int finishCountdownTicks;
    private String finalSummaryLine = "";
    private int tickAge;

    private BilliardSession(
            UUID matchId,
            InstallationRecord installation,
            BilliardRules.Mode mode,
            State state,
            UUID hostUuid,
            String hostName,
            UUID opponentUuid,
            String opponentName,
            long stakeMinor,
            BilliardPhysics physics,
            BilliardRules rules) {
        this.matchId = Objects.requireNonNull(matchId, "matchId");
        this.installation = Objects.requireNonNull(installation, "installation");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.state = Objects.requireNonNull(state, "state");
        this.hostUuid = Objects.requireNonNull(hostUuid, "hostUuid");
        this.hostName = hostName == null || hostName.isBlank() ? "Player" : hostName;
        this.opponentUuid = opponentUuid;
        this.opponentName = opponentName;
        this.stakeMinor = Math.max(0L, stakeMinor);
        this.physics = Objects.requireNonNull(physics, "physics");
        this.rules = rules;
    }

    public static BilliardSession createSolo(
            InstallationRecord installation,
            UUID playerUuid,
            String playerName,
            BilliardRules.Mode mode,
            Random rng) {
        BilliardPhysics phys = createRack(mode, rng);
        BilliardRules rules = new BilliardRules(mode, List.of(playerUuid));
        return new BilliardSession(
                UUID.randomUUID(),
                installation,
                mode,
                State.AIMING,
                playerUuid,
                playerName,
                null,
                null,
                0L,
                phys,
                rules);
    }

    public static BilliardSession createLobby(
            InstallationRecord installation,
            UUID hostUuid,
            String hostName,
            BilliardRules.Mode mode,
            long stakeMinor,
            Random rng) {
        BilliardRules.Mode effectiveMode = mode == BilliardRules.Mode.PRACTICE ? BilliardRules.Mode.EIGHT_BALL : mode;
        BilliardPhysics phys = createRack(effectiveMode, rng);
        return new BilliardSession(
                UUID.randomUUID(),
                installation,
                effectiveMode,
                State.LOBBY,
                hostUuid,
                hostName,
                null,
                null,
                stakeMinor,
                phys,
                null);
    }

    public void startTwoPlayer(UUID challengerUuid, String challengerName, Random rng) {
        if (state != State.LOBBY) {
            throw new IllegalStateException("Cannot start 2P match from state " + state);
        }
        this.opponentUuid = Objects.requireNonNull(challengerUuid, "challengerUuid");
        this.opponentName = challengerName == null || challengerName.isBlank() ? "Player2" : challengerName;
        this.physics = createRack(mode, rng);
        this.rules = new BilliardRules(mode, List.of(hostUuid, opponentUuid));
        this.state = State.AIMING;
        this.totalShotsTaken = 0;
        this.shotsTakenByPlayer[0] = 0;
        this.shotsTakenByPlayer[1] = 0;
        this.hostShotAfterBreak = false;
        this.opponentShotAfterBreak = false;
        this.processedCollisionCount = 0;
        this.pocketOrder.clear();
        this.pocketDropTicks.clear();
        this.hasLastPlayerYaw = false;
        this.chargeTicks = 0;
        this.strokeTicksRemaining = 0;
        this.turnStartedMs = 0L;
        this.consecutiveTimeouts[0] = 0;
        this.consecutiveTimeouts[1] = 0;
    }

    public void resetSoloRack(Random rng) {
        this.physics = createRack(mode, rng);
        this.rules = new BilliardRules(mode, List.of(hostUuid));
        this.state = State.AIMING;
        this.totalShotsTaken = 0;
        this.shotsTakenByPlayer[0] = 0;
        this.shotsTakenByPlayer[1] = 0;
        this.hostShotAfterBreak = false;
        this.opponentShotAfterBreak = false;
        this.processedCollisionCount = 0;
        this.pocketOrder.clear();
        this.pocketDropTicks.clear();
        this.hasLastPlayerYaw = false;
        this.chargeTicks = 0;
        this.strokeTicksRemaining = 0;
    }

    public static BilliardPhysics createRack(BilliardRules.Mode mode, Random rng) {
        return switch (mode) {
            case EIGHT_BALL -> BilliardPhysics.rackEightBall(rng);
            case NINE_BALL -> BilliardPhysics.rackNineBall(rng);
            case PRACTICE -> BilliardPhysics.rackPractice();
        };
    }

    // ---- Required public read-only getters ----

    public String installId() {
        return installation.id();
    }

    public BilliardRules.Mode mode() {
        return mode;
    }

    public State state() {
        return state;
    }

    public UUID hostUuid() {
        return hostUuid;
    }

    public UUID opponentUuid() {
        return opponentUuid;
    }

    public long stakeMinor() {
        return stakeMinor;
    }

    public UUID activePlayerUuid() {
        if (rules == null) {
            return hostUuid;
        }
        return rules.activePlayer();
    }

    public String summaryLine() {
        if (state == State.FINISHED && !finalSummaryLine.isBlank()) {
            return finalSummaryLine;
        }
        if (state == State.LOBBY) {
            String stakeLabel = stakeMinor > 0L ? ("賭け: " + LoungeConfig.formatCoins(stakeMinor) + "コイン") : "フリー対戦";
            return "[" + hostName + "] 対戦募集中 (" + mode.displayName() + " / " + stakeLabel + ") 右クリックで参加!";
        }
        String activeName = nameFor(activePlayerUuid());
        String stakeTag = stakeMinor > 0L ? (" | 賭け " + LoungeConfig.formatCoins(stakeMinor)) : "";
        String groupTag = "";
        if (mode == BilliardRules.Mode.EIGHT_BALL && rules != null) {
            groupTag = " [" + rules.activeGroup().displayName() + "]";
        }
        if (disconnectedPlayerUuid != null) {
            long remSec = Math.max(0L, (disconnectDeadlineMs - System.currentTimeMillis() + 999L) / 1000L);
            return mode.displayName() + " | " + nameFor(disconnectedPlayerUuid) + " 切断中 (残り" + remSec + "秒)";
        }
        String turnNote = rules == null ? "" : rules.lastTurnSummary();
        return mode.displayName() + " | 手番: " + activeName + groupTag + stakeTag + (turnNote.isBlank() ? "" : " — " + turnNote);
    }

    // ---- Package / runtime state accessors ----

    public UUID matchId() {
        return matchId;
    }

    public InstallationRecord installation() {
        return installation;
    }

    public void setInstallation(InstallationRecord installation) {
        this.installation = Objects.requireNonNull(installation, "installation");
    }

    public String hostName() {
        return hostName;
    }

    public String opponentName() {
        return opponentName;
    }

    public String nameFor(UUID uuid) {
        if (uuid == null) {
            return "-";
        }
        if (uuid.equals(hostUuid)) {
            return hostName;
        }
        if (uuid.equals(opponentUuid)) {
            return opponentName == null ? "Player2" : opponentName;
        }
        return uuid.toString().substring(0, 8);
    }

    public UUID otherPlayer(UUID uuid) {
        if (opponentUuid == null || uuid == null) {
            return null;
        }
        if (uuid.equals(hostUuid)) {
            return opponentUuid;
        }
        if (uuid.equals(opponentUuid)) {
            return hostUuid;
        }
        return null;
    }

    public boolean involvesPlayer(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        return uuid.equals(hostUuid) || uuid.equals(opponentUuid);
    }

    public void setState(State state) {
        this.state = Objects.requireNonNull(state, "state");
    }

    public boolean isWagerLocked() {
        return wagerLocked;
    }

    public void setWagerLocked(boolean wagerLocked) {
        this.wagerLocked = wagerLocked;
    }

    public boolean isLockingInProgress() {
        return lockingInProgress;
    }

    public void setLockingInProgress(boolean lockingInProgress) {
        this.lockingInProgress = lockingInProgress;
    }

    public BilliardPhysics physics() {
        return physics;
    }

    public BilliardRules rules() {
        return rules;
    }

    public double aimAngleRad() {
        return aimAngleRad;
    }

    public void setAimAngleRad(double aimAngleRad) {
        this.aimAngleRad = normalizeAngleRad(aimAngleRad);
    }

    public void updateAimFromPlayerLook(float playerYawDeg, boolean sneaking) {
        Facing facing = installation.facing();
        double rawAim = worldYawToTableAimRad(facing, playerYawDeg);
        if (!sneaking) {
            this.aimAngleRad = rawAim;
            this.lastPlayerYaw = playerYawDeg;
            this.hasLastPlayerYaw = true;
            return;
        }
        if (!hasLastPlayerYaw) {
            this.aimAngleRad = rawAim;
            this.lastPlayerYaw = playerYawDeg;
            this.hasLastPlayerYaw = true;
            return;
        }
        double prevAim = worldYawToTableAimRad(facing, lastPlayerYaw);
        double delta = shortestAngleDiffRad(rawAim, prevAim);
        this.aimAngleRad = normalizeAngleRad(this.aimAngleRad + 0.25 * delta);
        this.lastPlayerYaw = playerYawDeg;
    }

    public void resetPlayerYawTracking() {
        this.hasLastPlayerYaw = false;
    }

    public int chargeTicks() {
        return chargeTicks;
    }

    public void setChargeTicks(int chargeTicks) {
        this.chargeTicks = Math.max(0, chargeTicks);
    }

    public int incrementAndGetChargeTicks() {
        this.chargeTicks++;
        return this.chargeTicks;
    }

    public int strokeTicksRemaining() {
        return strokeTicksRemaining;
    }

    public void setStrokeTicksRemaining(int strokeTicksRemaining) {
        this.strokeTicksRemaining = Math.max(0, strokeTicksRemaining);
    }

    public double lockedPower01() {
        return lockedPower01;
    }

    public void setLockedPower01(double lockedPower01) {
        this.lockedPower01 = lockedPower01;
    }

    public int totalShotsTaken() {
        return totalShotsTaken;
    }

    public int shotsTakenBy(UUID uuid) {
        if (uuid == null) {
            return 0;
        }
        if (uuid.equals(hostUuid)) {
            return shotsTakenByPlayer[0];
        }
        if (uuid.equals(opponentUuid)) {
            return shotsTakenByPlayer[1];
        }
        return 0;
    }

    // ---- Shot timeout tracking ([G8-M43-08], deterministic via caller-supplied clocks) ----

    public void resetTurnClock(long nowMs) {
        this.turnStartedMs = nowMs;
    }

    public long turnStartedMs() {
        return turnStartedMs;
    }

    public boolean isTwoPlayer() {
        return opponentUuid != null;
    }

    public boolean isTurnTimedOut(long nowMs) {
        if (!isTwoPlayer() || turnStartedMs <= 0L) {
            return false;
        }
        if (state != State.AIMING && state != State.CHARGING && state != State.BALL_IN_HAND) {
            return false;
        }
        return nowMs - turnStartedMs >= SHOT_TIMEOUT_MS;
    }

    public int registerTimeout(UUID player) {
        int idx = playerIndexOf(player);
        if (idx < 0) {
            return 0;
        }
        return ++consecutiveTimeouts[idx];
    }

    public int consecutiveTimeouts(UUID player) {
        int idx = playerIndexOf(player);
        return idx < 0 ? 0 : consecutiveTimeouts[idx];
    }

    public void resetConsecutiveTimeouts(UUID player) {
        int idx = playerIndexOf(player);
        if (idx >= 0) {
            consecutiveTimeouts[idx] = 0;
        }
    }

    private int playerIndexOf(UUID player) {
        if (player == null) {
            return -1;
        }
        if (player.equals(hostUuid)) {
            return 0;
        }
        if (player.equals(opponentUuid)) {
            return 1;
        }
        return -1;
    }

    public void recordShotTaken(UUID shooter, boolean wasBreakShot) {
        // A normal shot resets that player's consecutive-timeout count.
        resetConsecutiveTimeouts(shooter);
        this.totalShotsTaken++;
        this.processedCollisionCount = 0;
        if (shooter != null) {
            if (shooter.equals(hostUuid)) {
                this.shotsTakenByPlayer[0]++;
                if (!wasBreakShot) {
                    this.hostShotAfterBreak = true;
                }
            } else if (shooter.equals(opponentUuid)) {
                this.shotsTakenByPlayer[1]++;
                if (!wasBreakShot) {
                    this.opponentShotAfterBreak = true;
                }
            }
        }
    }

    public boolean isRunoutWin(UUID winnerUuid) {
        if (opponentUuid == null || winnerUuid == null || mode == BilliardRules.Mode.PRACTICE) {
            return false;
        }
        if (winnerUuid.equals(hostUuid)) {
            return shotsTakenByPlayer[0] > 0 && !opponentShotAfterBreak;
        }
        if (winnerUuid.equals(opponentUuid)) {
            return shotsTakenByPlayer[1] > 0 && !hostShotAfterBreak;
        }
        return false;
    }

    public int processedCollisionCount() {
        return processedCollisionCount;
    }

    public void setProcessedCollisionCount(int count) {
        this.processedCollisionCount = Math.max(0, count);
    }

    public List<Integer> pocketOrder() {
        return pocketOrder;
    }

    public Map<Integer, Integer> pocketDropTicks() {
        return pocketDropTicks;
    }

    public void markBallPocketed(int ballId) {
        if (ballId > 0 && !pocketOrder.contains(ballId)) {
            pocketOrder.add(ballId);
            pocketDropTicks.put(ballId, 4);
        }
    }

    public void unmarkBallPocketed(int ballId) {
        pocketOrder.remove(Integer.valueOf(ballId));
        pocketDropTicks.remove(ballId);
    }

    public void tickPocketDrops() {
        pocketDropTicks.entrySet().removeIf(e -> {
            int next = e.getValue() - 1;
            if (next <= 0) {
                return true;
            }
            e.setValue(next);
            return false;
        });
    }

    public double previewCueX() {
        return previewCueX;
    }

    public double previewCueZ() {
        return previewCueZ;
    }

    public boolean isPreviewCueValid() {
        return previewCueValid;
    }

    public void setPreviewCue(double x, double z, boolean valid) {
        this.previewCueX = x;
        this.previewCueZ = z;
        this.previewCueValid = valid;
    }

    public UUID disconnectedPlayerUuid() {
        return disconnectedPlayerUuid;
    }

    public long disconnectDeadlineMs() {
        return disconnectDeadlineMs;
    }

    public void setDisconnectedPlayer(UUID uuid, long deadlineMs) {
        this.disconnectedPlayerUuid = uuid;
        this.disconnectDeadlineMs = deadlineMs;
    }

    public void clearDisconnectedPlayer() {
        this.disconnectedPlayerUuid = null;
        this.disconnectDeadlineMs = 0L;
    }

    public int finishCountdownTicks() {
        return finishCountdownTicks;
    }

    public void setFinishCountdownTicks(int ticks) {
        this.finishCountdownTicks = Math.max(0, ticks);
    }

    public int decrementAndGetFinishCountdownTicks() {
        if (finishCountdownTicks > 0) {
            finishCountdownTicks--;
        }
        return finishCountdownTicks;
    }

    public void setFinalSummaryLine(String line) {
        this.finalSummaryLine = line == null ? "" : line;
    }

    public int tickAge() {
        return tickAge;
    }

    public int incrementAndGetTickAge() {
        return ++tickAge;
    }

    // ---- Pure math helpers (tested in BilliardRuntimeTest) ----

    /**
     * Maps Minecraft player horizontal yaw (degrees) to table-local aim angle (radians,
     * 0 = +localX, +PI/2 = +localZ).
     */
    public static double worldYawToTableAimRad(Facing facing, float playerYawDeg) {
        Objects.requireNonNull(facing, "facing");
        double rad = Math.toRadians(playerYawDeg);
        double lookX = -Math.sin(rad);
        double lookZ = Math.cos(rad);
        double localX = lookX * facing.rightX() + lookZ * facing.rightZ();
        double localZ = lookX * facing.modX() + lookZ * facing.modZ();
        return Math.atan2(localZ, localX);
    }

    /**
     * Computes the entity yaw (degrees) for the cue ItemDisplay so that after ItemDisplayRenderer's
     * unconditional Y-180° rotation, its +Z butt points along {@code -aimDir} behind the cue ball
     * and its tip at (8,8,8) points toward {@code +aimDir}.
     */
    public static float cueYawDegrees(Facing facing, double aimAngleRad) {
        Objects.requireNonNull(facing, "facing");
        double aimLocalX = Math.cos(aimAngleRad);
        double aimLocalZ = Math.sin(aimAngleRad);
        double worldAimX = aimLocalX * facing.rightX() + aimLocalZ * facing.modX();
        double worldAimZ = aimLocalX * facing.rightZ() + aimLocalZ * facing.modZ();
        return (float) Math.toDegrees(Math.atan2(-worldAimX, worldAimZ));
    }

    public static double shortestAngleDiffRad(double target, double current) {
        return normalizeAngleRad(target - current);
    }

    public static double normalizeAngleRad(double rad) {
        double twoPi = Math.PI * 2.0;
        double a = (rad + Math.PI) % twoPi;
        if (a < 0.0) {
            a += twoPi;
        }
        return a - Math.PI;
    }

    /** 20Hz oscillating triangle wave power meter in [0.15, 1.00]. */
    public static double oscillatePower01(int chargeTicks) {
        int fullPeriod = CHARGE_HALF_PERIOD_TICKS * 2;
        int phase = Math.floorMod(chargeTicks, fullPeriod);
        double tri = phase <= CHARGE_HALF_PERIOD_TICKS
                ? (phase / (double) CHARGE_HALF_PERIOD_TICKS)
                : ((fullPeriod - phase) / (double) CHARGE_HALF_PERIOD_TICKS);
        return MIN_POWER + (MAX_POWER - MIN_POWER) * tri;
    }

    public static double cuePullbackMeters(double power01) {
        double clamped = Math.max(0.0, Math.min(1.0, power01));
        return 0.04 + 0.28 * clamped;
    }

    /** Raycasts an eye ray onto the cue ball center plane and clamps to valid table bounds. */
    public static Vec2 raycastFeltLocal(
            double eyeX,
            double eyeY,
            double eyeZ,
            double dirX,
            double dirY,
            double dirZ,
            BlockPos origin,
            Facing facing,
            boolean kitchenOnly,
            double fallbackX,
            double fallbackZ) {
        double limitX = BilliardPhysics.HALF_X - BilliardPhysics.BALL_RADIUS;
        double limitZ = BilliardPhysics.HALF_Z - BilliardPhysics.BALL_RADIUS;
        double maxX = kitchenOnly ? Math.min(limitX, BilliardPhysics.HEAD_SPOT_X) : limitX;
        double planeY = origin.y() + LoungeGeometry.BILLIARD_SURFACE_HEIGHT + BilliardPhysics.BALL_RADIUS;

        double lx = fallbackX;
        double lz = fallbackZ;
        if (Math.abs(dirY) > 1e-4) {
            double t = (planeY - eyeY) / dirY;
            if (t > 0.0 && t < 16.0) {
                Vec3 hitWorld = new Vec3(eyeX + dirX * t, planeY, eyeZ + dirZ * t);
                Vec3 local = LoungeGeometry.billiardWorldToLocal(origin, facing, hitWorld);
                lx = local.x();
                lz = local.z();
            }
        }
        lx = Math.max(-limitX, Math.min(maxX, lx));
        lz = Math.max(-limitZ, Math.min(limitZ, lz));
        return new Vec2(lx, lz);
    }

    public static String renderPowerBar(double power01) {
        double clamped = Math.max(0.0, Math.min(1.0, power01));
        int pct = (int) Math.round(clamped * 100.0);
        int bars = Math.max(1, Math.min(12, (int) Math.round(clamped * 12.0)));
        StringBuilder sb = new StringBuilder("パワー [");
        for (int i = 0; i < 12; i++) {
            sb.append(i < bars ? '|' : '.');
        }
        sb.append("] ").append(pct).append('%');
        return sb.toString();
    }
}
