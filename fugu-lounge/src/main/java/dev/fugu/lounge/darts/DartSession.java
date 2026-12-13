package dev.fugu.lounge.darts;

import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.DartRules.Mode;
import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight.FlightSample;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Runtime state for a single active or lobby darts session bound to a dartboard installation.
 */
public final class DartSession {
    public enum State {
        LOBBY,
        AIMING,
        TIMING,
        FLIGHT,
        TURN_PAUSE,
        FINISHED
    }

    private final UUID matchId;
    private InstallationRecord installation;
    private final Mode mode;
    private final boolean doubleOut;
    private final int maxPlayers;
    private final long stakeMinor;
    private final UUID hostUuid;
    private final List<UUID> players = new ArrayList<>(4);
    private final Map<UUID, String> playerNames = new HashMap<>();
    private final Set<UUID> eliminatedPlayers = new HashSet<>();
    private final Map<UUID, Long> disconnectedDeadlinesMs = new HashMap<>();

    private State state;
    private boolean lockingEscrow;
    private DartRules rules;

    private double baseAimU;
    private double baseAimV;
    private double aimU;
    private double aimV;
    private double lockedAimU;
    private double lockedAimV;
    private long aimTicks;
    private int timingTicks;

    private int flightTicks;
    private List<FlightSample> flightSamples = List.of();
    private double flightImpactU;
    private double flightImpactV;
    private int flightDartSlot;
    private int flightPlayerIndex;
    private final int[] wobbleTicks = {-1, -1, -1};

    /** 30 seconds per throw in multiplayer matches ([G8-M43-08]). */
    public static final long THROW_TIMEOUT_MS = 30_000L;
    /** Consecutive throw timeouts that lose the match. */
    public static final int MAX_CONSECUTIVE_TIMEOUTS = 2;

    private long turnStartedMs = 0L;
    private final Map<UUID, Integer> consecutiveTimeouts = new HashMap<>();

    private HitResult lastHit;
    private String lastCalloutOverride = "";
    private int turnPauseTicks;
    private int postMatchTicks;
    private boolean statsRecorded;
    private boolean escrowSettled;

    public DartSession(
            UUID matchId,
            InstallationRecord installation,
            Mode mode,
            boolean doubleOut,
            int maxPlayers,
            long stakeMinor,
            UUID hostUuid,
            String hostName,
            State initialState) {
        this.matchId = Objects.requireNonNull(matchId, "matchId");
        this.installation = Objects.requireNonNull(installation, "installation");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.doubleOut = doubleOut;
        this.maxPlayers = Math.max(1, Math.min(4, maxPlayers));
        this.stakeMinor = Math.max(0L, stakeMinor);
        this.hostUuid = Objects.requireNonNull(hostUuid, "hostUuid");
        this.state = Objects.requireNonNull(initialState, "initialState");
        this.players.add(hostUuid);
        this.playerNames.put(hostUuid, safeName(hostName, hostUuid));
    }

    // ---- Required Read-Only Getters ----

    public String installId() {
        return installation.id();
    }

    public Mode mode() {
        return mode;
    }

    public boolean doubleOut() {
        return doubleOut;
    }

    public State state() {
        return state;
    }

    public UUID hostUuid() {
        return hostUuid;
    }

    public List<UUID> playerUuids() {
        return List.copyOf(players);
    }

    public int maxPlayers() {
        return maxPlayers;
    }

    public long stakeMinor() {
        return stakeMinor;
    }

    public UUID activePlayerUuid() {
        if (rules == null || state == State.LOBBY || state == State.FINISHED || rules.isFinished()) {
            return null;
        }
        return rules.activePlayer();
    }

    public String summaryLine() {
        String title = DartboardVisuals.formatModeTitle(mode, doubleOut);
        String wagerPart = stakeMinor > 0L ? " | 賭け " + LoungeConfig.formatCoins(stakeMinor) + "C" : "";
        if (state == State.LOBBY) {
            return title + " | ロビー " + players.size() + "/" + maxPlayers + "人" + wagerPart;
        }
        if (state == State.FINISHED && rules != null) {
            if (rules.isDraw()) {
                return title + " | 引き分け" + wagerPart;
            }
            UUID winId = rules.winner();
            String winName = winId != null ? playerName(winId) : "勝者";
            return title + " | 勝者: " + winName + wagerPart;
        }
        if (rules != null) {
            UUID active = rules.activePlayer();
            String activeName = playerName(active);
            int activeScore = rules.score(rules.activePlayerIndex());
            return title + " R" + rules.currentRound() + " | ▶ " + activeName + " (" + activeScore + ")" + wagerPart;
        }
        return title + wagerPart;
    }

    // ---- Additional State Accessors ----

    public UUID matchId() {
        return matchId;
    }

    public InstallationRecord installation() {
        return installation;
    }

    void setInstallation(InstallationRecord installation) {
        this.installation = Objects.requireNonNull(installation, "installation");
    }

    public DartRules rules() {
        return rules;
    }

    public String playerName(UUID playerId) {
        return playerNames.getOrDefault(playerId, playerId != null ? playerId.toString().substring(0, 8) : "Player");
    }

    void setPlayerName(UUID playerId, String name) {
        if (playerId != null) {
            playerNames.put(playerId, safeName(name, playerId));
        }
    }

    boolean addLobbyPlayer(UUID playerId, String name) {
        if (state != State.LOBBY || players.size() >= maxPlayers || players.contains(playerId)) {
            return false;
        }
        players.add(playerId);
        playerNames.put(playerId, safeName(name, playerId));
        return true;
    }

    boolean removeLobbyPlayer(UUID playerId) {
        if (state != State.LOBBY) {
            return false;
        }
        playerNames.remove(playerId);
        return players.remove(playerId);
    }

    // ---- Throw timeout tracking ([G8-M43-08]) ----

    public void resetTurnClock(long nowMs) {
        this.turnStartedMs = nowMs;
    }

    public long turnStartedMs() {
        return turnStartedMs;
    }

    public boolean isTurnTimedOut(long nowMs) {
        if (players.size() < 2 || turnStartedMs <= 0L) {
            return false;
        }
        if (state != State.AIMING && state != State.TIMING) {
            return false;
        }
        if (rules == null || rules.isFinished()) {
            return false;
        }
        UUID active = activePlayerUuid();
        if (active == null || eliminatedPlayers.contains(active)) {
            return false;
        }
        return nowMs - turnStartedMs >= THROW_TIMEOUT_MS;
    }

    public int registerTimeout(UUID player) {
        int next = consecutiveTimeouts.getOrDefault(player, 0) + 1;
        consecutiveTimeouts.put(player, next);
        return next;
    }

    public int consecutiveTimeouts(UUID player) {
        return consecutiveTimeouts.getOrDefault(player, 0);
    }

    public void resetConsecutiveTimeouts(UUID player) {
        if (player != null) {
            consecutiveTimeouts.remove(player);
        }
    }

    void initRules() {
        this.turnStartedMs = 0L;
        this.consecutiveTimeouts.clear();
        this.rules = new DartRules(mode, players, doubleOut);
        this.state = State.AIMING;
        this.aimTicks = 0L;
        this.baseAimU = 0.0;
        this.baseAimV = 0.0;
        this.aimU = 0.0;
        this.aimV = 0.0;
        this.lastHit = null;
        this.lastCalloutOverride = "";
        resetWobbles();
    }

    void setState(State state) {
        this.state = Objects.requireNonNull(state, "state");
    }

    boolean isLockingEscrow() {
        return lockingEscrow;
    }

    void setLockingEscrow(boolean lockingEscrow) {
        this.lockingEscrow = lockingEscrow;
    }

    boolean isEliminated(UUID playerId) {
        return eliminatedPlayers.contains(playerId);
    }

    void markEliminated(UUID playerId) {
        eliminatedPlayers.add(playerId);
        disconnectedDeadlinesMs.remove(playerId);
    }

    List<UUID> remainingActivePlayers() {
        List<UUID> out = new ArrayList<>(players.size());
        for (UUID id : players) {
            if (!eliminatedPlayers.contains(id)) {
                out.add(id);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public boolean isDisconnected(UUID playerId) {
        return disconnectedDeadlinesMs.containsKey(playerId);
    }

    Map<UUID, Long> disconnectedDeadlinesMs() {
        return disconnectedDeadlinesMs;
    }

    void markDisconnected(UUID playerId, long deadlineMs) {
        disconnectedDeadlinesMs.put(playerId, deadlineMs);
    }

    void markReconnected(UUID playerId) {
        disconnectedDeadlinesMs.remove(playerId);
    }

    double baseAimU() {
        return baseAimU;
    }

    double baseAimV() {
        return baseAimV;
    }

    void setBaseAim(double u, double v) {
        this.baseAimU = u;
        this.baseAimV = v;
    }

    double aimU() {
        return aimU;
    }

    double aimV() {
        return aimV;
    }

    void setAim(double u, double v) {
        this.aimU = u;
        this.aimV = v;
    }

    double lockedAimU() {
        return lockedAimU;
    }

    double lockedAimV() {
        return lockedAimV;
    }

    void lockAimForTiming() {
        this.lockedAimU = this.aimU;
        this.lockedAimV = this.aimV;
        this.timingTicks = 0;
        this.state = State.TIMING;
    }

    long incrementAimTicks() {
        return ++aimTicks;
    }

    long aimTicks() {
        return aimTicks;
    }

    int timingTicks() {
        return timingTicks;
    }

    int incrementTimingTicks() {
        return ++timingTicks;
    }

    void startFlight(
            int dartSlot,
            int playerIndex,
            double impactU,
            double impactV,
            List<FlightSample> samples) {
        this.flightDartSlot = dartSlot;
        this.flightPlayerIndex = playerIndex;
        this.flightImpactU = impactU;
        this.flightImpactV = impactV;
        this.flightSamples = List.copyOf(samples);
        this.flightTicks = 0;
        this.state = State.FLIGHT;
    }

    int flightTicks() {
        return flightTicks;
    }

    void setFlightTicks(int flightTicks) {
        this.flightTicks = flightTicks;
    }

    List<FlightSample> flightSamples() {
        return flightSamples;
    }

    double flightImpactU() {
        return flightImpactU;
    }

    double flightImpactV() {
        return flightImpactV;
    }

    int flightDartSlot() {
        return flightDartSlot;
    }

    int flightPlayerIndex() {
        return flightPlayerIndex;
    }

    int[] wobbleTicks() {
        return wobbleTicks;
    }

    void startWobble(int slot) {
        if (slot >= 0 && slot < wobbleTicks.length) {
            wobbleTicks[slot] = 0;
        }
    }

    void resetWobbles() {
        Arrays.fill(wobbleTicks, -1);
    }

    HitResult lastHit() {
        return lastHit;
    }

    void setLastHit(HitResult lastHit) {
        this.lastHit = lastHit;
    }

    String lastCalloutOverride() {
        return lastCalloutOverride;
    }

    void setLastCalloutOverride(String lastCalloutOverride) {
        this.lastCalloutOverride = lastCalloutOverride == null ? "" : lastCalloutOverride;
    }

    int turnPauseTicks() {
        return turnPauseTicks;
    }

    int incrementTurnPauseTicks() {
        return ++turnPauseTicks;
    }

    void resetTurnPauseTicks() {
        this.turnPauseTicks = 0;
    }

    int postMatchTicks() {
        return postMatchTicks;
    }

    int incrementPostMatchTicks() {
        return ++postMatchTicks;
    }

    void resetPostMatchTicks() {
        this.postMatchTicks = 0;
    }

    boolean isStatsRecorded() {
        return statsRecorded;
    }

    void markStatsRecorded() {
        this.statsRecorded = true;
    }

    boolean isEscrowSettled() {
        return escrowSettled;
    }

    void markEscrowSettled() {
        this.escrowSettled = true;
    }

    List<String> orderedPlayerNames() {
        List<String> out = new ArrayList<>(players.size());
        for (UUID id : players) {
            out.add(playerName(id));
        }
        return out;
    }

    Set<Integer> disconnectedIndices() {
        Set<Integer> out = new HashSet<>();
        for (int i = 0; i < players.size(); i++) {
            UUID id = players.get(i);
            if (disconnectedDeadlinesMs.containsKey(id) || eliminatedPlayers.contains(id)) {
                out.add(i);
            }
        }
        return out;
    }

    private static String safeName(String name, UUID uuid) {
        return name == null || name.isBlank() ? uuid.toString().substring(0, 8) : name;
    }
}
