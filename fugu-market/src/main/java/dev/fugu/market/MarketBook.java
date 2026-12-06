package dev.fugu.market;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Positions, quotes, in-flight orders, and FX cutoff pending orders. Money movement is outside
 * this class. Callers save after every status change and before the next ledger call.
 */
public final class MarketBook {
    public enum Side {
        BUY,
        SELL
    }

    public enum Status {
        BUY_OPEN,
        BUY_HELD,
        BUY_DEBITED,
        REVERSING,
        SELL_RESERVED,
        SELL_ESCROW_PAID,
        SELL_NET_PAID,
        SELL_GROSS_PAID,
        SWEEP,
        APPLIED,
        FAILED
    }

    public enum FxPendingStatus {
        HOLDING,
        OPEN,
        CANCELLING,
        CANCELLED,
        SETTLED,
        FAILED
    }

    public enum Refuse {
        OK,
        UNKNOWN,
        STALE,
        HALTED,
        BLACKOUT,
        COOLDOWN,
        QUOTE_CHANGED,
        AMOUNT,
        POSITION,
        CAP_INSTRUMENT,
        CAP_PLAYER,
        CAP_SERVER,
        CAP_PROFIT,
        CAP_ISSUE,
        CAP_ORDER,
        BUSY,
        NO_UNITS,
        BAND,
        FICTION_ONLY,
        LIMIT_DISABLED,
        LIMIT_COUNT_CAP,
        LIMIT_ALREADY_MET,
        LIMIT_BAD_TARGET
    }

    public enum LimitType {
        LIMIT_BUY,
        LIMIT_SELL,
        STOP_SELL
    }

    public enum LimitStatus {
        HOLDING,
        OPEN,
        CANCELLING,
        EXPIRING,
        TRIGGERED,
        CANCELLED,
        EXPIRED,
        FAILED
    }

    public enum DividendStatus {
        PENDING_ESCROW,
        PENDING_ISSUE,
        PAID,
        PAID_PARTIAL,
        FAILED
    }

    public enum CancelStatus {
        CANCELLED_IMMEDIATELY,
        RELEASING_HOLD,
        NOT_FOUND,
        CUTOFF_PASSED,
        BUSY
    }

    public enum PromoteKind {
        PROMOTED,
        CANCEL_BUY_HOLD,
        REFUNDED_SELL_POSITION,
        SKIPPED
    }

    public record FxIngestResult(boolean changed, boolean newOfficialPublished, FxPrint latest) {
        public static final FxIngestResult NO_CHANGE = new FxIngestResult(false, false, null);
    }

    public record FxPendingAttempt(Refuse refuse, FxPending pending) {
        public static FxPendingAttempt no(Refuse refuse) {
            return new FxPendingAttempt(refuse, null);
        }

        public static FxPendingAttempt yes(FxPending pending) {
            return new FxPendingAttempt(Refuse.OK, pending);
        }
    }

    public record CancelAttempt(CancelStatus status, FxPending pending) {}

    public record PromoteResult(PromoteKind kind, Order order, FxPending pending, Refuse refuse) {}

    public record LimitAttempt(Refuse refuse, LimitOrder order) {
        public static LimitAttempt no(Refuse refuse) {
            return new LimitAttempt(refuse, null);
        }

        public static LimitAttempt yes(LimitOrder order) {
            return new LimitAttempt(Refuse.OK, order);
        }
    }

    public record LimitCancelAttempt(CancelStatus status, LimitOrder order) {}

    public record LimitPromoteResult(PromoteKind kind, Order order, LimitOrder limitOrder, Refuse refuse) {}

    public record MoveAlert(String instrumentId, long prevIndex, long newIndex, int deltaBps, boolean bandHalted) {}

    public record TickSummary(
            boolean regimeChanged,
            MarketRegime previousRegime,
            MarketRegime newRegime,
            List<MoveAlert> alerts,
            boolean dayRolledOver,
            MarketEarnings.StepOutcome earningsOutcome) {
        public TickSummary(
                boolean regimeChanged,
                MarketRegime previousRegime,
                MarketRegime newRegime,
                List<MoveAlert> alerts,
                boolean dayRolledOver) {
            this(regimeChanged, previousRegime, newRegime, alerts, dayRolledOver, MarketEarnings.StepOutcome.NONE);
        }
    }

    public record DividendEstimate(long totalMinor, int eligibleCount, int pendingHoldCount) {}

    public static final class Inst {
        public final String id;
        public long index;
        public long dayOpen;
        public String dayKey = "";
        public long generation;
        public long updatedAtMs;
        public long quotedAtMs;
        public long rateScaled;
        public long anchorRateScaled;
        public long adminBaseline;
        public String officialText = "";
        public boolean admin;
        public boolean halted;
        /** Epoch millis when FX circuit-breaker halt triggered. Zero when clear. */
        public long fxHaltedAtMs;
        /** Fiction only. New trades stop while {@code now < bandHaltUntilMs}. Zero means clear. */
        public long bandHaltUntilMs;
        public String lastRealToken = "";
        public long lastRealScaled;
        public long lastRealQuotedAt;
        public String lastRealObservationDate = "";
        public final List<Long> history = new ArrayList<>();

        Inst(String id) {
            this.id = id;
        }
    }

    public static final class Pos {
        public final UUID player;
        public final String instrument;
        public long unitsScaled;
        public long costMinor;
        public long firstBoughtAtMs;

        Pos(UUID player, String instrument) {
            this.player = player;
            this.instrument = instrument;
        }
    }

    public static final class Order {
        public UUID id;
        public UUID player;
        public String instrument;
        public Side side;
        public long amountMinor;
        public long generation;
        public long index;
        public Status status;
        public long proceedsMinor;
        public long feeMinor;
        public long fromEscrowMinor;
        public long issueMinor;
        public long profitMinor;
        public long unitsScaled;
        public long sweepMinor;
        public String dayKey = "";
        public String holdOperationId = "";
        public int attempts;
        public long createdAtMs;
        public transient long nextRetryAtMs;
    }

    public static final class FxPending {
        public UUID id;
        public UUID player;
        public String instrument;
        public Side side;
        public long unitsScaled;
        public long amountMinor;
        public long feeMinor;
        public FxPendingStatus status;
        public long createdAtMs;
        public long cutoffAtMs;
        public String holdOperationId = "";
        public String createdObservationDate = "";
        public int attempts;
        public transient long nextRetryAtMs;
    }

    public static final class LimitOrder {
        public UUID id;
        public UUID player;
        public String instrument;
        public LimitType type;
        public long unitsScaled;
        public long amountMinor;
        public long feeMinor;
        public long targetIndex;
        public LimitStatus status;
        public long createdAtMs;
        public long expiresAtMs;
        public String holdOperationId = "";
        public int attempts;
        public transient long nextRetryAtMs;
    }

    public static final class DividendPayout {
        public String dayKey = "";
        public UUID player;
        public long amountMinor;
        public long fromEscrowMinor;
        public long issueMinor;
        public int instrumentCount;
        public DividendStatus status;
        public long createdAtMs;
        public int attempts;
        public transient long nextRetryAtMs;

        public String key() {
            return dayKey + "|" + player;
        }
    }

    public record Attempt(Refuse refuse, Order order) {
        public static Attempt no(Refuse refuse) {
            return new Attempt(refuse, null);
        }

        public static Attempt yes(Order order) {
            return new Attempt(Refuse.OK, order);
        }
    }

    final Map<String, Inst> instruments = new LinkedHashMap<>();
    final Map<String, Pos> positions = new LinkedHashMap<>();
    final Map<String, Long> profitMinor = new LinkedHashMap<>();
    final Map<String, Long> cooldownUntilMs = new LinkedHashMap<>();
    final Map<UUID, Order> orders = new LinkedHashMap<>();
    final Map<UUID, FxPending> fxPending = new LinkedHashMap<>();
    final Map<UUID, LimitOrder> limitOrders = new LinkedHashMap<>();
    final Map<String, DividendPayout> dividendPayouts = new LinkedHashMap<>();
    final Set<String> knownPlayers = new LinkedHashSet<>();
    long escrowMinor;
    String issueDay = "";
    long issuedMinor;
    String jobsDay = "";
    long jobsSampleMinor;
    long mobPending;
    long transitPending;
    long arcanePending;
    MarketRegime regime = MarketRegime.NORMAL;
    int regimeTicksLeft = 24;
    String lastDividendDay = "";
    final MarketEarnings.State earningsState = new MarketEarnings.State();
    long seed = 0x5EEDL;

    public void ensure(String dayKey) {
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            instruments.computeIfAbsent(def.id(), id -> fresh(def, dayKey));
        }
    }

    public void rememberPlayer(UUID player) {
        if (player != null) {
            knownPlayers.add(player.toString());
        }
    }

    public List<String> knownPlayerIds() {
        return List.copyOf(knownPlayers);
    }

    public Inst instrument(String id) {
        MarketCatalog.Def def = MarketCatalog.find(id);
        return def == null ? null : instruments.get(def.id());
    }

    public long positionCost(UUID player, String instrumentId) {
        Pos pos = positions.get(key(player, instrumentId));
        return pos == null ? 0L : pos.costMinor;
    }

    public Pos positionOf(UUID player, String instrumentId) {
        return positions.get(key(player, instrumentId));
    }

    public List<Pos> positionsOf(UUID player) {
        if (player == null) {
            return List.of();
        }
        List<Pos> out = new ArrayList<>();
        for (Pos pos : positions.values()) {
            if (player.equals(pos.player) && pos.costMinor > 0 && pos.unitsScaled > 0) {
                out.add(pos);
            }
        }
        return out;
    }

    /**
     * Total open cost across live positions plus unsettled FX SELL reservations (whose escrow backing
     * must remain protected until settlement pays out).
     */
    public long openCost() {
        long sum = 0L;
        for (Pos pos : positions.values()) {
            sum += pos.costMinor;
        }
        for (FxPending pending : fxPending.values()) {
            if (pending.side == Side.SELL && pending.status == FxPendingStatus.OPEN) {
                sum += pending.amountMinor;
            }
        }
        for (LimitOrder lo : limitOrders.values()) {
            if (lo.status == LimitStatus.OPEN && (lo.type == LimitType.LIMIT_SELL || lo.type == LimitType.STOP_SELL)) {
                sum += lo.amountMinor;
            }
        }
        return sum;
    }

    public MarketRegime regime() {
        return regime == null ? MarketRegime.NORMAL : regime;
    }

    public String lastDividendDay() {
        return lastDividendDay == null ? "" : lastDividendDay;
    }

    public MarketEarnings.State earningsState() {
        return earningsState;
    }

    public long escrowMinor() {
        return escrowMinor;
    }

    public long issuedMinor() {
        return issuedMinor;
    }

    public Order inFlight() {
        for (Order order : orders.values()) {
            if (isOrderInFlight(order)) {
                return order;
            }
        }
        return null;
    }

    public List<Order> inFlightOrders() {
        List<Order> out = new ArrayList<>();
        for (Order order : orders.values()) {
            if (isOrderInFlight(order)) {
                out.add(order);
            }
        }
        return out;
    }

    public Order inFlightForPlayer(UUID player) {
        if (player == null) {
            return null;
        }
        for (Order order : orders.values()) {
            if (player.equals(order.player) && isOrderInFlight(order)) {
                return order;
            }
        }
        return null;
    }

    public FxPending inFlightFxPendingForPlayer(UUID player) {
        if (player == null) {
            return null;
        }
        for (FxPending pending : fxPending.values()) {
            if (player.equals(pending.player)
                    && (pending.status == FxPendingStatus.HOLDING
                            || pending.status == FxPendingStatus.CANCELLING)) {
                return pending;
            }
        }
        return null;
    }

    public List<FxPending> activeFxPending() {
        List<FxPending> out = new ArrayList<>();
        for (FxPending pending : fxPending.values()) {
            if (isPendingActive(pending)) {
                out.add(pending);
            }
        }
        return out;
    }

    public List<FxPending> openFxPendingForPlayer(UUID player) {
        if (player == null) {
            return List.of();
        }
        List<FxPending> out = new ArrayList<>();
        for (FxPending pending : fxPending.values()) {
            if (player.equals(pending.player) && pending.status == FxPendingStatus.OPEN) {
                out.add(pending);
            }
        }
        return out;
    }

    public FxPending fxPending(UUID id) {
        return fxPending.get(id);
    }

    public LimitOrder limitOrder(UUID id) {
        return limitOrders.get(id);
    }

    public LimitOrder inFlightLimitOrderForPlayer(UUID player) {
        if (player == null) {
            return null;
        }
        for (LimitOrder lo : limitOrders.values()) {
            if (player.equals(lo.player)
                    && (lo.status == LimitStatus.HOLDING
                            || lo.status == LimitStatus.CANCELLING
                            || lo.status == LimitStatus.EXPIRING)) {
                return lo;
            }
        }
        return null;
    }

    public List<LimitOrder> activeLimitOrders() {
        List<LimitOrder> out = new ArrayList<>();
        for (LimitOrder lo : limitOrders.values()) {
            if (isLimitActive(lo)) {
                out.add(lo);
            }
        }
        return out;
    }

    public List<LimitOrder> openLimitOrdersForPlayer(UUID player) {
        if (player == null) {
            return List.of();
        }
        List<LimitOrder> out = new ArrayList<>();
        for (LimitOrder lo : limitOrders.values()) {
            if (player.equals(lo.player) && lo.status == LimitStatus.OPEN) {
                out.add(lo);
            }
        }
        return out;
    }

    public List<DividendPayout> pendingDividends() {
        List<DividendPayout> out = new ArrayList<>();
        for (DividendPayout dp : dividendPayouts.values()) {
            if (dp.status == DividendStatus.PENDING_ESCROW || dp.status == DividendStatus.PENDING_ISSUE) {
                out.add(dp);
            }
        }
        return out;
    }

    public DividendPayout dividendPayout(String key) {
        return dividendPayouts.get(key);
    }

    private boolean isPlayerBusy(UUID player) {
        return inFlightForPlayer(player) != null
                || inFlightFxPendingForPlayer(player) != null
                || inFlightLimitOrderForPlayer(player) != null;
    }

    public boolean hasActiveSweep() {
        for (Order order : orders.values()) {
            if (order.status == Status.SWEEP) {
                return true;
            }
        }
        return false;
    }

    public boolean usesFxCutoff(Inst inst, MarketRules rules) {
        if (inst == null || rules == null) {
            return false;
        }
        MarketCatalog.Def def = MarketCatalog.find(inst.id);
        return MarketCatalog.isFx(def)
                && !inst.admin
                && rules.fxSettlementMode() == FxSchedule.SettlementMode.CUTOFF;
    }

    public Order order(UUID id) {
        return orders.get(id);
    }

    public synchronized void addMobs(long count) {
        if (count > 0) {
            mobPending += count;
        }
    }

    public synchronized long consumeMobs() {
        long count = mobPending;
        mobPending = 0L;
        return count;
    }

    public synchronized void addTransit(long count) {
        if (count > 0) {
            transitPending += count;
        }
    }

    public synchronized long consumeTransit() {
        long count = transitPending;
        transitPending = 0L;
        return count;
    }

    public synchronized void addArcane(long count) {
        if (count > 0) {
            arcanePending += count;
        }
    }

    public synchronized long consumeArcane() {
        long count = arcanePending;
        arcanePending = 0L;
        return count;
    }

    /** Coins of Jobs income since the previous sample. A new Tokyo day starts the sample over. */
    public long consumeJobsCoins(String dayKey, long totalMinor) {
        long total = Math.max(0L, totalMinor);
        if (!dayKey.equals(jobsDay)) {
            jobsDay = dayKey;
            jobsSampleMinor = total;
            return 0L;
        }
        long delta = total - jobsSampleMinor;
        jobsSampleMinor = total;
        if (delta <= 0) {
            return 0L;
        }
        return delta / MarketMath.MINOR_PER_COIN;
    }

    public Attempt tryAccept(
            UUID player,
            String instrumentId,
            Side side,
            long coins,
            long nowMs,
            String dayKey,
            MarketRules rules,
            Long shownGeneration) {
        return tryAccept(
                player, instrumentId, side, coins, nowMs, dayKey, rules, shownGeneration, rules.capProfitMinor());
    }

    public Attempt tryAccept(
            UUID player,
            String instrumentId,
            Side side,
            long coins,
            long nowMs,
            String dayKey,
            MarketRules rules,
            Long shownGeneration,
            long profitCapMinor) {
        if (isPlayerBusy(player)) {
            return Attempt.no(Refuse.BUSY);
        }
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null) {
            return Attempt.no(Refuse.UNKNOWN);
        }
        Inst inst = instruments.get(def.id());
        if (inst == null) {
            return Attempt.no(Refuse.UNKNOWN);
        }
        if (coins <= 0) {
            return Attempt.no(Refuse.AMOUNT);
        }
        long amount;
        try {
            amount = MarketMath.coinsToMinor(coins);
        } catch (ArithmeticException ex) {
            return Attempt.no(Refuse.AMOUNT);
        }
        if (amount > rules.capOrderMinor()) {
            return Attempt.no(Refuse.CAP_ORDER);
        }
        clearExpiredFxHalts(nowMs, rules);
        Refuse gate = tradable(inst, nowMs, rules);
        if (gate != Refuse.OK) {
            return Attempt.no(gate);
        }
        if (shownGeneration != null && shownGeneration.longValue() != inst.generation) {
            return Attempt.no(Refuse.QUOTE_CHANGED);
        }
        if (cooling(player, def.id(), nowMs, rules)) {
            return Attempt.no(Refuse.COOLDOWN);
        }
        rollIssue(dayKey);
        Attempt attempt =
                side == Side.BUY
                        ? acceptBuy(player, inst, amount, nowMs, rules)
                        : acceptSell(player, inst, amount, nowMs, dayKey, rules, profitCapMinor);
        if (attempt.refuse() == Refuse.OK) {
            armCooldown(player, def.id(), nowMs, rules);
            prune();
        }
        return attempt;
    }

    /**
     * Accepts a real FX cutoff pending order. BUY starts in {@link FxPendingStatus#HOLDING} so the
     * broker can hold {@code amount + fee} in Core. SELL immediately reserves position units in-memory
     * (to be persisted atomically with {@code fx_pending}) and starts in {@link FxPendingStatus#OPEN}.
     */
    public FxPendingAttempt tryAcceptFxPending(
            UUID player,
            String instrumentId,
            Side side,
            long coins,
            long nowMs,
            String dayKey,
            MarketRules rules) {
        if (isPlayerBusy(player)) {
            return FxPendingAttempt.no(Refuse.BUSY);
        }
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null || !MarketCatalog.isFx(def)) {
            return FxPendingAttempt.no(Refuse.UNKNOWN);
        }
        Inst inst = instruments.get(def.id());
        if (inst == null) {
            return FxPendingAttempt.no(Refuse.UNKNOWN);
        }
        if (coins <= 0) {
            return FxPendingAttempt.no(Refuse.AMOUNT);
        }
        long amount;
        try {
            amount = MarketMath.coinsToMinor(coins);
        } catch (ArithmeticException ex) {
            return FxPendingAttempt.no(Refuse.AMOUNT);
        }
        if (amount > rules.capOrderMinor()) {
            return FxPendingAttempt.no(Refuse.CAP_ORDER);
        }
        clearExpiredFxHalts(nowMs, rules);
        Refuse gate = tradableForFxPending(inst, nowMs, rules);
        if (gate != Refuse.OK) {
            return FxPendingAttempt.no(gate);
        }
        if (cooling(player, def.id(), nowMs, rules)) {
            return FxPendingAttempt.no(Refuse.COOLDOWN);
        }
        long cutoffAtMs = FxSchedule.nextCutoffMs(def.kind(), nowMs, rules);
        if (side == Side.BUY) {
            if (effectiveBuyExposureOn(player, inst.id) + amount > rules.capInstrumentMinor()) {
                return FxPendingAttempt.no(Refuse.CAP_INSTRUMENT);
            }
            if (effectiveBuyExposureOf(player) + amount > rules.capPlayerMinor()) {
                return FxPendingAttempt.no(Refuse.CAP_PLAYER);
            }
            if (effectiveBuyExposureServer() + amount > rules.capServerMinor()) {
                return FxPendingAttempt.no(Refuse.CAP_SERVER);
            }
            long fee;
            try {
                fee = MarketMath.feeMinor(amount, rules.feeBps());
                Math.addExact(amount, fee);
            } catch (ArithmeticException ex) {
                return FxPendingAttempt.no(Refuse.AMOUNT);
            }
            FxPending pending = new FxPending();
            pending.id = UUID.randomUUID();
            pending.player = player;
            pending.instrument = inst.id;
            pending.side = Side.BUY;
            pending.amountMinor = amount;
            pending.feeMinor = fee;
            pending.unitsScaled = 0L;
            pending.status = FxPendingStatus.HOLDING;
            pending.createdAtMs = nowMs;
            pending.cutoffAtMs = cutoffAtMs;
            pending.createdObservationDate = inst.lastRealObservationDate == null ? "" : inst.lastRealObservationDate;
            fxPending.put(pending.id, pending);
            armCooldown(player, def.id(), nowMs, rules);
            prune();
            return FxPendingAttempt.yes(pending);
        }
        // Side.SELL: reserve units & cost basis immediately so double-sell is impossible
        Pos pos = positions.get(key(player, inst.id));
        if (pos == null || pos.costMinor < amount || pos.unitsScaled <= 0) {
            return FxPendingAttempt.no(Refuse.POSITION);
        }
        long unitsOut;
        try {
            unitsOut =
                    amount == pos.costMinor
                            ? pos.unitsScaled
                            : Math.multiplyExact(pos.unitsScaled, amount) / pos.costMinor;
        } catch (ArithmeticException ex) {
            return FxPendingAttempt.no(Refuse.AMOUNT);
        }
        if (unitsOut <= 0) {
            return FxPendingAttempt.no(Refuse.NO_UNITS);
        }
        pos.unitsScaled -= unitsOut;
        pos.costMinor -= amount;
        if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
            positions.remove(key(player, inst.id));
        }
        FxPending pending = new FxPending();
        pending.id = UUID.randomUUID();
        pending.player = player;
        pending.instrument = inst.id;
        pending.side = Side.SELL;
        pending.amountMinor = amount;
        pending.feeMinor = 0L;
        pending.unitsScaled = unitsOut;
        pending.status = FxPendingStatus.OPEN;
        pending.createdAtMs = nowMs;
        pending.cutoffAtMs = cutoffAtMs;
        pending.createdObservationDate = inst.lastRealObservationDate == null ? "" : inst.lastRealObservationDate;
        fxPending.put(pending.id, pending);
        armCooldown(player, def.id(), nowMs, rules);
        prune();
        return FxPendingAttempt.yes(pending);
    }

    public boolean markFxPendingHeld(UUID pendingId, String holdOperationId) {
        FxPending pending = fxPending.get(pendingId);
        if (pending == null
                || pending.status != FxPendingStatus.HOLDING
                || holdOperationId == null
                || holdOperationId.isBlank()) {
            return false;
        }
        pending.holdOperationId = holdOperationId;
        pending.status = FxPendingStatus.OPEN;
        return true;
    }

    public boolean markFxPendingCancelling(UUID pendingId) {
        FxPending pending = fxPending.get(pendingId);
        if (pending == null
                || (pending.status != FxPendingStatus.HOLDING && pending.status != FxPendingStatus.OPEN)) {
            return false;
        }
        pending.status = FxPendingStatus.CANCELLING;
        return true;
    }

    public boolean markFxPendingCancelled(UUID pendingId) {
        FxPending pending = fxPending.get(pendingId);
        if (pending == null
                || (pending.status != FxPendingStatus.CANCELLING && pending.status != FxPendingStatus.HOLDING)) {
            return false;
        }
        pending.status = FxPendingStatus.CANCELLED;
        clearCooldownFor(pending.player, pending.instrument);
        return true;
    }

    public boolean markFxPendingFailed(UUID pendingId) {
        FxPending pending = fxPending.get(pendingId);
        if (pending == null) {
            return false;
        }
        if (pending.status == FxPendingStatus.OPEN && pending.side == Side.SELL) {
            restoreSellPendingPosition(pending);
        }
        pending.status = FxPendingStatus.FAILED;
        clearCooldownFor(pending.player, pending.instrument);
        return true;
    }

    public CancelAttempt beginCancelFxPending(UUID player, UUID pendingId, long nowMs) {
        if (isPlayerBusy(player)) {
            return new CancelAttempt(CancelStatus.BUSY, null);
        }
        FxPending pending = fxPending.get(pendingId);
        if (pending == null || !player.equals(pending.player) || pending.status != FxPendingStatus.OPEN) {
            return new CancelAttempt(CancelStatus.NOT_FOUND, null);
        }
        if (nowMs >= pending.cutoffAtMs) {
            return new CancelAttempt(CancelStatus.CUTOFF_PASSED, pending);
        }
        if (pending.side == Side.SELL) {
            restoreSellPendingPosition(pending);
            pending.status = FxPendingStatus.CANCELLED;
            clearCooldownFor(pending.player, pending.instrument);
            return new CancelAttempt(CancelStatus.CANCELLED_IMMEDIATELY, pending);
        }
        pending.status = FxPendingStatus.CANCELLING;
        return new CancelAttempt(CancelStatus.RELEASING_HOLD, pending);
    }

    public FxPending findOpenFxPending(UUID player, String token) {
        if (player == null || token == null || token.isBlank()) {
            return null;
        }
        String trimmed = token.trim();
        String lower = trimmed.toLowerCase();
        MarketCatalog.Def byInst = MarketCatalog.find(trimmed);
        for (FxPending pending : fxPending.values()) {
            if (!player.equals(pending.player) || pending.status != FxPendingStatus.OPEN) {
                continue;
            }
            if (pending.id.toString().toLowerCase().startsWith(lower)) {
                return pending;
            }
        }
        if (byInst != null) { 
            for (FxPending pending : fxPending.values()) {
                if (player.equals(pending.player)
                        && pending.status == FxPendingStatus.OPEN
                        && pending.instrument.equals(byInst.id())) {
                    return pending;
                }
            }
        }
        return null;
    }

    /**
     * Lists {@link FxPendingStatus#OPEN} orders for {@code instrumentId} that are eligible to settle
     * on the instrument's current official publication.
     */
    public List<FxPending> eligibleFxPendingForSettlement(
            String instrumentId, String newObservationDate, long newQuotedAtMs, boolean forceForAdminPublish) {
        Inst inst = instrument(instrumentId);
        if (inst == null || inst.halted || inst.admin || inst.index <= 0) {
            return List.of();
        }
        List<FxPending> out = new ArrayList<>();
        for (FxPending pending : fxPending.values()) {
            if (pending.status != FxPendingStatus.OPEN || !inst.id.equals(pending.instrument)) {
                continue;
            }
            if (!FxSchedule.isNewerObservation(newObservationDate, pending.createdObservationDate)) {
                continue;
            }
            if (!forceForAdminPublish && newQuotedAtMs < pending.cutoffAtMs) {
                continue;
            }
            out.add(pending);
        }
        return out;
    }

    /**
     * Atomically promotes an {@link FxPendingStatus#OPEN} order into a ledger {@link Order} at the
     * instrument's latest official index. Callers MUST save immediately before dispatching.
     */
    public PromoteResult promoteFxPendingToOrder(
            UUID pendingId, long nowMs, String dayKey, MarketRules rules, long profitCapMinor) {
        FxPending pending = fxPending.get(pendingId);
        if (pending == null || pending.status != FxPendingStatus.OPEN) {
            return new PromoteResult(PromoteKind.SKIPPED, null, pending, Refuse.UNKNOWN);
        }
        if (isPlayerBusy(pending.player)) {
            return new PromoteResult(PromoteKind.SKIPPED, null, pending, Refuse.BUSY);
        }
        Inst inst = instruments.get(pending.instrument);
        if (inst == null || inst.halted || inst.admin || inst.index <= 0) {
            return new PromoteResult(PromoteKind.SKIPPED, null, pending, Refuse.HALTED);
        }
        rollIssue(dayKey);
        long unit = MarketMath.unitMinor(rules.baseUnitMinor(), inst.index);
        if (pending.side == Side.BUY) {
            long units = MarketMath.unitsForCost(pending.amountMinor, unit);
            if (units <= 0 || pending.holdOperationId == null || pending.holdOperationId.isBlank()) {
                pending.status = FxPendingStatus.CANCELLING;
                return new PromoteResult(PromoteKind.CANCEL_BUY_HOLD, null, pending, Refuse.NO_UNITS);
            }
            Order order = new Order();
            order.id = pending.id;
            order.player = pending.player;
            order.instrument = pending.instrument;
            order.side = Side.BUY;
            order.amountMinor = pending.amountMinor;
            order.feeMinor = pending.feeMinor;
            order.unitsScaled = units;
            order.generation = inst.generation;
            order.index = inst.index;
            order.status = Status.BUY_HELD;
            order.holdOperationId = pending.holdOperationId;
            order.dayKey = dayKey;
            order.createdAtMs = nowMs;
            pending.status = FxPendingStatus.SETTLED;
            orders.put(order.id, order);
            return new PromoteResult(PromoteKind.PROMOTED, order, pending, Refuse.OK);
        }
        // Side.SELL settlement at the new official index
        long proceeds;
        try {
            proceeds = Math.multiplyExact(pending.unitsScaled, unit) / MarketMath.UNIT_SCALE;
        } catch (ArithmeticException ex) {
            restoreSellPendingPosition(pending);
            pending.status = FxPendingStatus.FAILED;
            return new PromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, pending, Refuse.AMOUNT);
        }
        if (proceeds <= 0) {
            restoreSellPendingPosition(pending);
            pending.status = FxPendingStatus.FAILED;
            return new PromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, pending, Refuse.NO_UNITS);
        }
        long fee = MarketMath.feeMinor(proceeds, rules.feeBps());
        if (proceeds <= fee) {
            restoreSellPendingPosition(pending);
            pending.status = FxPendingStatus.FAILED;
            return new PromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, pending, Refuse.NO_UNITS);
        }
        long profit = MarketMath.netProfitMinor(proceeds, fee, pending.amountMinor);
        long used = profitMinor.getOrDefault(key(pending.player, dayKey), 0L);
        long cap = Math.max(0L, profitCapMinor);
        if (profit > 0 && used + profit > cap) {
            restoreSellPendingPosition(pending);
            pending.status = FxPendingStatus.FAILED;
            return new PromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, pending, Refuse.CAP_PROFIT);
        }
        long fromEscrow = Math.min(Math.max(0L, escrowMinor), proceeds);
        long issue = proceeds - fromEscrow;
        long room = rules.capIssueMinor() - issuedMinor;
        if (issue > room) {
            restoreSellPendingPosition(pending);
            pending.status = FxPendingStatus.FAILED;
            return new PromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, pending, Refuse.CAP_ISSUE);
        }
        escrowMinor -= fromEscrow;
        issuedMinor += issue;
        if (profit > 0) {
            profitMinor.merge(key(pending.player, dayKey), profit, Long::sum);
        }
        Order order = new Order();
        order.id = pending.id;
        order.player = pending.player;
        order.instrument = pending.instrument;
        order.side = Side.SELL;
        order.amountMinor = pending.amountMinor;
        order.proceedsMinor = proceeds;
        order.feeMinor = fee;
        order.fromEscrowMinor = fromEscrow;
        order.issueMinor = issue;
        order.profitMinor = profit;
        order.unitsScaled = pending.unitsScaled;
        order.generation = inst.generation;
        order.index = inst.index;
        order.dayKey = dayKey;
        order.status = Status.SELL_RESERVED;
        order.createdAtMs = nowMs;
        pending.status = FxPendingStatus.SETTLED;
        orders.put(order.id, order);
        return new PromoteResult(PromoteKind.PROMOTED, order, pending, Refuse.OK);
    }

    /** Reverts an in-memory FX pending promotion if persisting to SQLite fails before dispatch. */
    public void rollbackUnsentPromotion(PromoteResult result) {
        if (result == null || result.pending() == null) {
            return;
        }
        FxPending pending = result.pending();
        if (result.kind() == PromoteKind.PROMOTED && result.order() != null) {
            Order order = result.order();
            orders.remove(order.id);
            if (order.side == Side.SELL) {
                escrowMinor += order.fromEscrowMinor;
                issuedMinor = Math.max(0L, issuedMinor - order.issueMinor);
                if (order.profitMinor > 0) {
                    String profitKey = key(order.player, order.dayKey);
                    long left = profitMinor.getOrDefault(profitKey, 0L) - order.profitMinor;
                    if (left <= 0) {
                        profitMinor.remove(profitKey);
                    } else {
                        profitMinor.put(profitKey, left);
                    }
                }
            }
            pending.status = FxPendingStatus.OPEN;
        } else if (result.kind() == PromoteKind.CANCEL_BUY_HOLD) {
            pending.status = FxPendingStatus.OPEN;
        } else if (result.kind() == PromoteKind.REFUNDED_SELL_POSITION && pending.side == Side.SELL) {
            Pos pos = positions.get(key(pending.player, pending.instrument));
            if (pos != null && pos.unitsScaled >= pending.unitsScaled && pos.costMinor >= pending.amountMinor) {
                pos.unitsScaled -= pending.unitsScaled;
                pos.costMinor -= pending.amountMinor;
                if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
                    positions.remove(key(pending.player, pending.instrument));
                }
                pending.status = FxPendingStatus.OPEN;
            }
        }
    }

    /** Reverts an in-memory FX cancel when persisting to SQLite fails before any ledger call. */
    public void rollbackUnsentCancel(CancelAttempt attempt) {
        if (attempt == null || attempt.pending() == null) {
            return;
        }
        FxPending pending = attempt.pending();
        if (attempt.status() == CancelStatus.RELEASING_HOLD) {
            pending.status = FxPendingStatus.OPEN;
        } else if (attempt.status() == CancelStatus.CANCELLED_IMMEDIATELY && pending.side == Side.SELL) {
            Pos pos = positions.get(key(pending.player, pending.instrument));
            if (pos != null && pos.unitsScaled >= pending.unitsScaled && pos.costMinor >= pending.amountMinor) {
                pos.unitsScaled -= pending.unitsScaled;
                pos.costMinor -= pending.amountMinor;
                if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
                    positions.remove(key(pending.player, pending.instrument));
                }
                pending.status = FxPendingStatus.OPEN;
            }
        }
    }

    private void restoreSellPendingPosition(FxPending pending) {
        Pos pos = position(pending.player, pending.instrument);
        pos.unitsScaled += pending.unitsScaled;
        pos.costMinor += pending.amountMinor;
        if (pos.firstBoughtAtMs <= 0L) {
            pos.firstBoughtAtMs = pending.createdAtMs;
        }
    }

    // ======================== Limit / Stop Orders (B-155) ========================

    public LimitAttempt tryAcceptLimitOrder(
            UUID player,
            String instrumentId,
            LimitType type,
            long coins,
            long targetIndex,
            long nowMs,
            MarketRules rules) {
        if (rules == null || !rules.limitOrdersEnabled()) {
            return LimitAttempt.no(Refuse.LIMIT_DISABLED);
        }
        if (isPlayerBusy(player)) {
            return LimitAttempt.no(Refuse.BUSY);
        }
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null) {
            return LimitAttempt.no(Refuse.UNKNOWN);
        }
        if (def.kind() != MarketCatalog.Kind.FICTION) {
            return LimitAttempt.no(Refuse.FICTION_ONLY);
        }
        Inst inst = instruments.get(def.id());
        if (inst == null) {
            return LimitAttempt.no(Refuse.UNKNOWN);
        }
        if (type == null || coins <= 0) {
            return LimitAttempt.no(Refuse.AMOUNT);
        }
        long amount;
        try {
            amount = MarketMath.coinsToMinor(coins);
        } catch (ArithmeticException ex) {
            return LimitAttempt.no(Refuse.AMOUNT);
        }
        if (amount > rules.capOrderMinor()) {
            return LimitAttempt.no(Refuse.CAP_ORDER);
        }
        if (targetIndex < rules.floorIndex() || targetIndex > 100_000_000L) {
            return LimitAttempt.no(Refuse.LIMIT_BAD_TARGET);
        }
        if (inst.index <= 0) {
            return LimitAttempt.no(Refuse.STALE);
        }
        if (inst.bandHaltUntilMs > nowMs) {
            return LimitAttempt.no(Refuse.BAND);
        }
        if (inst.halted) {
            return LimitAttempt.no(Refuse.HALTED);
        }
        if (cooling(player, def.id(), nowMs, rules)) {
            return LimitAttempt.no(Refuse.COOLDOWN);
        }
        if (isLimitConditionMet(type, inst.index, targetIndex)) {
            return LimitAttempt.no(Refuse.LIMIT_ALREADY_MET);
        }
        if (activeLimitCountForPlayer(player) >= rules.limitMaxPerPlayer()) {
            return LimitAttempt.no(Refuse.LIMIT_COUNT_CAP);
        }
        long expiresAtMs = nowMs + (long) rules.limitOrderTtlHours() * 3_600_000L;
        if (type == LimitType.LIMIT_BUY) {
            if (effectiveBuyExposureOn(player, inst.id) + amount > rules.capInstrumentMinor()) {
                return LimitAttempt.no(Refuse.CAP_INSTRUMENT);
            }
            if (effectiveBuyExposureOf(player) + amount > rules.capPlayerMinor()) {
                return LimitAttempt.no(Refuse.CAP_PLAYER);
            }
            if (effectiveBuyExposureServer() + amount > rules.capServerMinor()) {
                return LimitAttempt.no(Refuse.CAP_SERVER);
            }
            long fee;
            try {
                fee = MarketMath.feeMinor(amount, rules.feeBps());
                Math.addExact(amount, fee);
            } catch (ArithmeticException ex) {
                return LimitAttempt.no(Refuse.AMOUNT);
            }
            LimitOrder lo = new LimitOrder();
            lo.id = UUID.randomUUID();
            lo.player = player;
            lo.instrument = inst.id;
            lo.type = LimitType.LIMIT_BUY;
            lo.amountMinor = amount;
            lo.feeMinor = fee;
            lo.unitsScaled = 0L;
            lo.targetIndex = targetIndex;
            lo.status = LimitStatus.HOLDING;
            lo.createdAtMs = nowMs;
            lo.expiresAtMs = expiresAtMs;
            limitOrders.put(lo.id, lo);
            armCooldown(player, def.id(), nowMs, rules);
            prune();
            return LimitAttempt.yes(lo);
        }
        // LIMIT_SELL / STOP_SELL: reserve units & cost basis immediately so double-sell is impossible
        Pos pos = positions.get(key(player, inst.id));
        if (pos == null || pos.costMinor < amount || pos.unitsScaled <= 0) {
            return LimitAttempt.no(Refuse.POSITION);
        }
        long unitsOut;
        try {
            unitsOut =
                    amount == pos.costMinor
                            ? pos.unitsScaled
                            : Math.multiplyExact(pos.unitsScaled, amount) / pos.costMinor;
        } catch (ArithmeticException ex) {
            return LimitAttempt.no(Refuse.AMOUNT);
        }
        if (unitsOut <= 0) {
            return LimitAttempt.no(Refuse.NO_UNITS);
        }
        pos.unitsScaled -= unitsOut;
        pos.costMinor -= amount;
        if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
            positions.remove(key(player, inst.id));
        }
        LimitOrder lo = new LimitOrder();
        lo.id = UUID.randomUUID();
        lo.player = player;
        lo.instrument = inst.id;
        lo.type = type;
        lo.amountMinor = amount;
        lo.feeMinor = 0L;
        lo.unitsScaled = unitsOut;
        lo.targetIndex = targetIndex;
        lo.status = LimitStatus.OPEN;
        lo.createdAtMs = nowMs;
        lo.expiresAtMs = expiresAtMs;
        limitOrders.put(lo.id, lo);
        armCooldown(player, def.id(), nowMs, rules);
        prune();
        return LimitAttempt.yes(lo);
    }

    public void rollbackUnsentLimitCreate(LimitOrder lo) {
        if (lo == null) {
            return;
        }
        LimitOrder existing = limitOrders.remove(lo.id);
        if (existing == null) {
            return;
        }
        if ((existing.type == LimitType.LIMIT_SELL || existing.type == LimitType.STOP_SELL)
                && existing.status == LimitStatus.OPEN) {
            restoreSellLimitPosition(existing);
        }
        clearCooldownFor(existing.player, existing.instrument);
    }

    public boolean markLimitHeld(UUID limitId, String holdOperationId) {
        LimitOrder lo = limitOrders.get(limitId);
        if (lo == null
                || lo.status != LimitStatus.HOLDING
                || holdOperationId == null
                || holdOperationId.isBlank()) {
            return false;
        }
        lo.holdOperationId = holdOperationId;
        lo.status = LimitStatus.OPEN;
        return true;
    }

    public boolean markLimitCancelled(UUID limitId) {
        LimitOrder lo = limitOrders.get(limitId);
        if (lo == null
                || (lo.status != LimitStatus.CANCELLING && lo.status != LimitStatus.HOLDING)) {
            return false;
        }
        lo.status = LimitStatus.CANCELLED;
        clearCooldownFor(lo.player, lo.instrument);
        return true;
    }

    public boolean markLimitExpired(UUID limitId) {
        LimitOrder lo = limitOrders.get(limitId);
        if (lo == null || lo.status != LimitStatus.EXPIRING) {
            return false;
        }
        lo.status = LimitStatus.EXPIRED;
        return true;
    }

    public boolean markLimitFailed(UUID limitId) {
        LimitOrder lo = limitOrders.get(limitId);
        if (lo == null) {
            return false;
        }
        if (lo.status == LimitStatus.OPEN
                && (lo.type == LimitType.LIMIT_SELL || lo.type == LimitType.STOP_SELL)) {
            restoreSellLimitPosition(lo);
        }
        lo.status = LimitStatus.FAILED;
        clearCooldownFor(lo.player, lo.instrument);
        return true;
    }

    public LimitCancelAttempt beginCancelLimitOrder(UUID player, UUID limitId) {
        if (isPlayerBusy(player)) {
            return new LimitCancelAttempt(CancelStatus.BUSY, null);
        }
        LimitOrder lo = limitOrders.get(limitId);
        if (lo == null || !player.equals(lo.player) || lo.status != LimitStatus.OPEN) {
            return new LimitCancelAttempt(CancelStatus.NOT_FOUND, null);
        }
        if (lo.type == LimitType.LIMIT_SELL || lo.type == LimitType.STOP_SELL) {
            restoreSellLimitPosition(lo);
            lo.status = LimitStatus.CANCELLED;
            clearCooldownFor(lo.player, lo.instrument);
            return new LimitCancelAttempt(CancelStatus.CANCELLED_IMMEDIATELY, lo);
        }
        lo.status = LimitStatus.CANCELLING;
        return new LimitCancelAttempt(CancelStatus.RELEASING_HOLD, lo);
    }

    public void rollbackUnsentLimitCancel(LimitCancelAttempt attempt) {
        if (attempt == null || attempt.order() == null) {
            return;
        }
        LimitOrder lo = attempt.order();
        if (attempt.status() == CancelStatus.RELEASING_HOLD) {
            lo.status = LimitStatus.OPEN;
        } else if (attempt.status() == CancelStatus.CANCELLED_IMMEDIATELY
                && (lo.type == LimitType.LIMIT_SELL || lo.type == LimitType.STOP_SELL)) {
            Pos pos = positions.get(key(lo.player, lo.instrument));
            if (pos != null && pos.unitsScaled >= lo.unitsScaled && pos.costMinor >= lo.amountMinor) {
                pos.unitsScaled -= lo.unitsScaled;
                pos.costMinor -= lo.amountMinor;
                if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
                    positions.remove(key(lo.player, lo.instrument));
                }
                lo.status = LimitStatus.OPEN;
            }
        }
    }

    public LimitOrder findOpenLimitOrder(UUID player, String token) {
        if (player == null || token == null || token.isBlank()) {
            return null;
        }
        String trimmed = token.trim();
        String lower = trimmed.toLowerCase();
        MarketCatalog.Def byInst = MarketCatalog.find(trimmed);
        for (LimitOrder lo : limitOrders.values()) {
            if (!player.equals(lo.player) || lo.status != LimitStatus.OPEN) {
                continue;
            }
            if (lo.id.toString().toLowerCase().startsWith(lower)) {
                return lo;
            }
        }
        if (byInst != null) {
            for (LimitOrder lo : limitOrders.values()) {
                if (player.equals(lo.player)
                        && lo.status == LimitStatus.OPEN
                        && lo.instrument.equals(byInst.id())) {
                    return lo;
                }
            }
        }
        return null;
    }

    /**
     * Marks expired {@link LimitStatus#OPEN} orders. Sell orders restore positions immediately and
     * become {@link LimitStatus#EXPIRED}; buy orders become {@link LimitStatus#EXPIRING} so the
     * broker releases their Core hold.
     */
    public List<LimitOrder> expireLimitOrders(long nowMs) {
        List<LimitOrder> changed = new ArrayList<>();
        for (LimitOrder lo : limitOrders.values()) {
            if (lo.status != LimitStatus.OPEN || lo.expiresAtMs <= 0L || nowMs < lo.expiresAtMs) {
                continue;
            }
            if (lo.type == LimitType.LIMIT_BUY) {
                lo.status = LimitStatus.EXPIRING;
            } else {
                restoreSellLimitPosition(lo);
                lo.status = LimitStatus.EXPIRED;
            }
            changed.add(lo);
        }
        return changed;
    }

    public List<LimitOrder> eligibleLimitOrdersForTrigger(long nowMs) {
        List<LimitOrder> out = new ArrayList<>();
        for (LimitOrder lo : limitOrders.values()) {
            if (lo.status != LimitStatus.OPEN) {
                continue;
            }
            if (lo.expiresAtMs > 0L && nowMs >= lo.expiresAtMs) {
                continue;
            }
            Inst inst = instruments.get(lo.instrument);
            if (inst == null || inst.index <= 0 || inst.halted || inst.bandHaltUntilMs > nowMs) {
                continue;
            }
            if (isLimitConditionMet(lo.type, inst.index, lo.targetIndex)) {
                out.add(lo);
            }
        }
        return out;
    }

    public LimitPromoteResult promoteLimitOrderToOrder(
            UUID limitId, long nowMs, String dayKey, MarketRules rules, long profitCapMinor) {
        LimitOrder lo = limitOrders.get(limitId);
        if (lo == null || lo.status != LimitStatus.OPEN) {
            return new LimitPromoteResult(PromoteKind.SKIPPED, null, lo, Refuse.UNKNOWN);
        }
        if (isPlayerBusy(lo.player)) {
            return new LimitPromoteResult(PromoteKind.SKIPPED, null, lo, Refuse.BUSY);
        }
        Inst inst = instruments.get(lo.instrument);
        if (inst == null || inst.halted || inst.bandHaltUntilMs > nowMs || inst.index <= 0) {
            return new LimitPromoteResult(PromoteKind.SKIPPED, null, lo, Refuse.HALTED);
        }
        if (!isLimitConditionMet(lo.type, inst.index, lo.targetIndex)) {
            return new LimitPromoteResult(PromoteKind.SKIPPED, null, lo, Refuse.QUOTE_CHANGED);
        }
        rollIssue(dayKey);
        long unit = MarketMath.unitMinor(rules.baseUnitMinor(), inst.index);
        if (lo.type == LimitType.LIMIT_BUY) {
            long units = MarketMath.unitsForCost(lo.amountMinor, unit);
            if (units <= 0 || lo.holdOperationId == null || lo.holdOperationId.isBlank()) {
                lo.status = LimitStatus.CANCELLING;
                return new LimitPromoteResult(PromoteKind.CANCEL_BUY_HOLD, null, lo, Refuse.NO_UNITS);
            }
            Order order = new Order();
            order.id = lo.id;
            order.player = lo.player;
            order.instrument = lo.instrument;
            order.side = Side.BUY;
            order.amountMinor = lo.amountMinor;
            order.feeMinor = lo.feeMinor;
            order.unitsScaled = units;
            order.generation = inst.generation;
            order.index = inst.index;
            order.status = Status.BUY_HELD;
            order.holdOperationId = lo.holdOperationId;
            order.dayKey = dayKey;
            order.createdAtMs = nowMs;
            lo.status = LimitStatus.TRIGGERED;
            orders.put(order.id, order);
            return new LimitPromoteResult(PromoteKind.PROMOTED, order, lo, Refuse.OK);
        }
        // LIMIT_SELL or STOP_SELL settlement at current index
        long proceeds;
        try {
            proceeds = Math.multiplyExact(lo.unitsScaled, unit) / MarketMath.UNIT_SCALE;
        } catch (ArithmeticException ex) {
            restoreSellLimitPosition(lo);
            lo.status = LimitStatus.FAILED;
            return new LimitPromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, lo, Refuse.AMOUNT);
        }
        if (proceeds <= 0) {
            restoreSellLimitPosition(lo);
            lo.status = LimitStatus.FAILED;
            return new LimitPromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, lo, Refuse.NO_UNITS);
        }
        long fee = MarketMath.feeMinor(proceeds, rules.feeBps());
        if (proceeds <= fee) {
            restoreSellLimitPosition(lo);
            lo.status = LimitStatus.FAILED;
            return new LimitPromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, lo, Refuse.NO_UNITS);
        }
        long profit = MarketMath.netProfitMinor(proceeds, fee, lo.amountMinor);
        long used = profitMinor.getOrDefault(key(lo.player, dayKey), 0L);
        long cap = Math.max(0L, profitCapMinor);
        if (profit > 0 && used + profit > cap) {
            restoreSellLimitPosition(lo);
            lo.status = LimitStatus.FAILED;
            return new LimitPromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, lo, Refuse.CAP_PROFIT);
        }
        long fromEscrow = Math.min(Math.max(0L, escrowMinor), proceeds);
        long issue = proceeds - fromEscrow;
        long room = rules.capIssueMinor() - issuedMinor;
        if (issue > room) {
            restoreSellLimitPosition(lo);
            lo.status = LimitStatus.FAILED;
            return new LimitPromoteResult(PromoteKind.REFUNDED_SELL_POSITION, null, lo, Refuse.CAP_ISSUE);
        }
        escrowMinor -= fromEscrow;
        issuedMinor += issue;
        if (profit > 0) {
            profitMinor.merge(key(lo.player, dayKey), profit, Long::sum);
        }
        Order order = new Order();
        order.id = lo.id;
        order.player = lo.player;
        order.instrument = lo.instrument;
        order.side = Side.SELL;
        order.amountMinor = lo.amountMinor;
        order.proceedsMinor = proceeds;
        order.feeMinor = fee;
        order.fromEscrowMinor = fromEscrow;
        order.issueMinor = issue;
        order.profitMinor = profit;
        order.unitsScaled = lo.unitsScaled;
        order.generation = inst.generation;
        order.index = inst.index;
        order.dayKey = dayKey;
        order.status = Status.SELL_RESERVED;
        order.createdAtMs = nowMs;
        lo.status = LimitStatus.TRIGGERED;
        orders.put(order.id, order);
        return new LimitPromoteResult(PromoteKind.PROMOTED, order, lo, Refuse.OK);
    }

    public void rollbackUnsentLimitPromotion(LimitPromoteResult result) {
        if (result == null || result.limitOrder() == null) {
            return;
        }
        LimitOrder lo = result.limitOrder();
        if (result.kind() == PromoteKind.PROMOTED && result.order() != null) {
            Order order = result.order();
            orders.remove(order.id);
            if (order.side == Side.SELL) {
                escrowMinor += order.fromEscrowMinor;
                issuedMinor = Math.max(0L, issuedMinor - order.issueMinor);
                if (order.profitMinor > 0) {
                    String profitKey = key(order.player, order.dayKey);
                    long left = profitMinor.getOrDefault(profitKey, 0L) - order.profitMinor;
                    if (left <= 0) {
                        profitMinor.remove(profitKey);
                    } else {
                        profitMinor.put(profitKey, left);
                    }
                }
            }
            lo.status = LimitStatus.OPEN;
        } else if (result.kind() == PromoteKind.CANCEL_BUY_HOLD) {
            lo.status = LimitStatus.OPEN;
        } else if (result.kind() == PromoteKind.REFUNDED_SELL_POSITION
                && (lo.type == LimitType.LIMIT_SELL || lo.type == LimitType.STOP_SELL)) {
            Pos pos = positions.get(key(lo.player, lo.instrument));
            if (pos != null && pos.unitsScaled >= lo.unitsScaled && pos.costMinor >= lo.amountMinor) {
                pos.unitsScaled -= lo.unitsScaled;
                pos.costMinor -= lo.amountMinor;
                if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
                    positions.remove(key(lo.player, lo.instrument));
                }
                lo.status = LimitStatus.OPEN;
            }
        }
    }

    private void restoreSellLimitPosition(LimitOrder lo) {
        Pos pos = position(lo.player, lo.instrument);
        pos.unitsScaled += lo.unitsScaled;
        pos.costMinor += lo.amountMinor;
        if (pos.firstBoughtAtMs <= 0L) {
            pos.firstBoughtAtMs = lo.createdAtMs;
        }
    }

    public static boolean isLimitConditionMet(LimitType type, long currentIndex, long targetIndex) {
        if (type == null || currentIndex <= 0 || targetIndex <= 0) {
            return false;
        }
        return switch (type) {
            case LIMIT_BUY -> currentIndex <= targetIndex;
            case LIMIT_SELL -> currentIndex >= targetIndex;
            case STOP_SELL -> currentIndex <= targetIndex;
        };
    }

    private int activeLimitCountForPlayer(UUID player) {
        int count = 0;
        for (LimitOrder lo : limitOrders.values()) {
            if (player.equals(lo.player) && isLimitActive(lo)) {
                count++;
            }
        }
        return count;
    }

    // ======================== Daily Dividends (B-155) ========================

    public DividendEstimate estimateDailyDividend(UUID player, long nowMs, MarketRules rules) {
        if (player == null || rules == null || !rules.dividendEnabled() || rules.dividendYieldBps() <= 0) {
            return new DividendEstimate(0L, 0, 0);
        }
        long minHoldMs = (long) rules.dividendMinHoldHours() * 3_600_000L;
        int effectiveYieldBps = effectiveDividendYieldBps(rules);
        long sum = 0L;
        int eligible = 0;
        int pendingHold = 0;
        for (Pos pos : positionsOf(player)) {
            MarketCatalog.Def def = MarketCatalog.find(pos.instrument);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                continue;
            }
            Inst inst = instruments.get(pos.instrument);
            if (inst == null || inst.index <= 0) {
                continue;
            }
            if (minHoldMs > 0 && (pos.firstBoughtAtMs <= 0L || nowMs - pos.firstBoughtAtMs < minHoldMs)) {
                pendingHold++;
                continue;
            }
            long valuation = MarketMath.positionValueMinor(pos.unitsScaled, rules.baseUnitMinor(), inst.index);
            long basis = Math.max(0L, Math.min(pos.costMinor, valuation));
            long payout = dividendForBasis(basis, effectiveYieldBps);
            if (payout > 0) {
                sum += payout;
                eligible++;
            }
        }
        long capped = rules.dividendDailyCapMinor() > 0 ? Math.min(sum, rules.dividendDailyCapMinor()) : sum;
        return new DividendEstimate(capped, eligible, pendingHold);
    }

    /**
     * Plans idempotent daily dividends for {@code dayKey}. Returns newly created payouts (empty if
     * already distributed for {@code dayKey} or no eligible positions).
     */
    public List<DividendPayout> planDailyDividends(String dayKey, long nowMs, MarketRules rules) {
        if (dayKey == null || dayKey.isBlank() || rules == null || !rules.dividendEnabled()
                || rules.dividendYieldBps() <= 0) {
            return List.of();
        }
        if (dayKey.equals(lastDividendDay)) {
            return List.of();
        }
        for (DividendPayout existing : dividendPayouts.values()) {
            if (dayKey.equals(existing.dayKey)) {
                lastDividendDay = dayKey;
                return List.of();
            }
        }
        rollIssue(dayKey);
        lastDividendDay = dayKey;
        long minHoldMs = (long) rules.dividendMinHoldHours() * 3_600_000L;
        int effectiveYieldBps = effectiveDividendYieldBps(rules);
        if (effectiveYieldBps <= 0) {
            return List.of();
        }
        Map<UUID, Long> rawByPlayer = new LinkedHashMap<>();
        Map<UUID, Integer> countByPlayer = new LinkedHashMap<>();
        for (Pos pos : positions.values()) {
            if (pos.unitsScaled <= 0 || pos.costMinor <= 0) {
                continue;
            }
            MarketCatalog.Def def = MarketCatalog.find(pos.instrument);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                continue;
            }
            Inst inst = instruments.get(pos.instrument);
            if (inst == null || inst.index <= 0) {
                continue;
            }
            if (minHoldMs > 0 && (pos.firstBoughtAtMs <= 0L || nowMs - pos.firstBoughtAtMs < minHoldMs)) {
                continue;
            }
            long valuation = MarketMath.positionValueMinor(pos.unitsScaled, rules.baseUnitMinor(), inst.index);
            long basis = Math.max(0L, Math.min(pos.costMinor, valuation));
            long payout = dividendForBasis(basis, effectiveYieldBps);
            if (payout <= 0) {
                continue;
            }
            rawByPlayer.merge(pos.player, payout, Long::sum);
            countByPlayer.merge(pos.player, 1, Integer::sum);
        }
        List<DividendPayout> created = new ArrayList<>();
        for (Map.Entry<UUID, Long> entry : rawByPlayer.entrySet()) {
            UUID player = entry.getKey();
            long target = rules.dividendDailyCapMinor() > 0
                    ? Math.min(entry.getValue(), rules.dividendDailyCapMinor())
                    : entry.getValue();
            if (target <= 0) {
                continue;
            }
            long surplus = Math.max(0L, escrowMinor - openCost());
            long fromEscrow = Math.min(surplus, target);
            long room = Math.max(0L, rules.capIssueMinor() - issuedMinor);
            long issue = Math.min(target - fromEscrow, room);
            long actual = fromEscrow + issue;
            if (actual <= 0) {
                continue;
            }
            escrowMinor -= fromEscrow;
            issuedMinor += issue;
            DividendPayout dp = new DividendPayout();
            dp.dayKey = dayKey;
            dp.player = player;
            dp.amountMinor = actual;
            dp.fromEscrowMinor = fromEscrow;
            dp.issueMinor = issue;
            dp.instrumentCount = countByPlayer.getOrDefault(player, 0);
            dp.status = fromEscrow > 0 ? DividendStatus.PENDING_ESCROW : DividendStatus.PENDING_ISSUE;
            dp.createdAtMs = nowMs;
            dividendPayouts.put(dp.key(), dp);
            created.add(dp);
        }
        return created;
    }

    public boolean markDividendEscrowPaid(String key) {
        DividendPayout dp = dividendPayouts.get(key);
        if (dp == null || dp.status != DividendStatus.PENDING_ESCROW) {
            return false;
        }
        dp.status = dp.issueMinor > 0 ? DividendStatus.PENDING_ISSUE : DividendStatus.PAID;
        return true;
    }

    public boolean markDividendIssuePaid(String key) {
        DividendPayout dp = dividendPayouts.get(key);
        if (dp == null || dp.status != DividendStatus.PENDING_ISSUE) {
            return false;
        }
        dp.status = DividendStatus.PAID;
        return true;
    }

    public boolean failDividendEscrow(String key) {
        DividendPayout dp = dividendPayouts.get(key);
        if (dp == null || dp.status != DividendStatus.PENDING_ESCROW) {
            return false;
        }
        escrowMinor += dp.fromEscrowMinor;
        issuedMinor = Math.max(0L, issuedMinor - dp.issueMinor);
        dp.status = DividendStatus.FAILED;
        return true;
    }

    public boolean failDividendIssue(String key) {
        DividendPayout dp = dividendPayouts.get(key);
        if (dp == null || dp.status != DividendStatus.PENDING_ISSUE) {
            return false;
        }
        issuedMinor = Math.max(0L, issuedMinor - dp.issueMinor);
        dp.status = dp.fromEscrowMinor > 0 ? DividendStatus.PAID_PARTIAL : DividendStatus.FAILED;
        return true;
    }

    public void rollbackUnsentDividends(String previousDividendDay, List<DividendPayout> created) {
        lastDividendDay = previousDividendDay == null ? "" : previousDividendDay;
        if (created == null) {
            return;
        }
        for (DividendPayout dp : created) {
            if (dividendPayouts.remove(dp.key()) != null) {
                escrowMinor += dp.fromEscrowMinor;
                issuedMinor = Math.max(0L, issuedMinor - dp.issueMinor);
            }
        }
    }

    /**
     * Plans idempotent single-instrument special earnings dividends using the same escrow-surplus
     * and daily issuance caps as daily dividends, isolated via {@code dividendKey} ({@code yyyy-MM-dd#E-...}).
     */
    public List<DividendPayout> planSpecialDividend(
            String dividendKey,
            String instrumentId,
            int yieldBps,
            long capPerPlayerMinor,
            long nowMs,
            String dayKey,
            MarketRules rules) {
        if (dividendKey == null || dividendKey.isBlank() || rules == null || !rules.dividendEnabled()
                || yieldBps <= 0) {
            return List.of();
        }
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            return List.of();
        }
        Inst inst = instruments.get(def.id());
        if (inst == null || inst.index <= 0L) {
            return List.of();
        }
        for (DividendPayout existing : dividendPayouts.values()) {
            if (dividendKey.equals(existing.dayKey)) {
                return List.of();
            }
        }
        rollIssue(dayKey);
        long minHoldMs = (long) rules.dividendMinHoldHours() * 3_600_000L;
        List<DividendPayout> created = new ArrayList<>();
        for (Pos pos : positions.values()) {
            if (pos.unitsScaled <= 0L || pos.costMinor <= 0L || !def.id().equals(pos.instrument)) {
                continue;
            }
            if (minHoldMs > 0L && (pos.firstBoughtAtMs <= 0L || nowMs - pos.firstBoughtAtMs < minHoldMs)) {
                continue;
            }
            long valuation = MarketMath.positionValueMinor(pos.unitsScaled, rules.baseUnitMinor(), inst.index);
            long basis = Math.max(0L, Math.min(pos.costMinor, valuation));
            long raw = dividendForBasis(basis, yieldBps);
            long target = capPerPlayerMinor > 0L ? Math.min(raw, capPerPlayerMinor) : raw;
            if (target <= 0L) {
                continue;
            }
            long surplus = Math.max(0L, escrowMinor - openCost());
            long fromEscrow = Math.min(surplus, target);
            long room = Math.max(0L, rules.capIssueMinor() - issuedMinor);
            long issue = Math.min(target - fromEscrow, room);
            long actual = fromEscrow + issue;
            if (actual <= 0L) {
                continue;
            }
            escrowMinor -= fromEscrow;
            issuedMinor += issue;
            DividendPayout dp = new DividendPayout();
            dp.dayKey = dividendKey;
            dp.player = pos.player;
            dp.amountMinor = actual;
            dp.fromEscrowMinor = fromEscrow;
            dp.issueMinor = issue;
            dp.instrumentCount = 1;
            dp.status = fromEscrow > 0L ? DividendStatus.PENDING_ESCROW : DividendStatus.PENDING_ISSUE;
            dp.createdAtMs = nowMs;
            dividendPayouts.put(dp.key(), dp);
            created.add(dp);
        }
        return created;
    }

    public void rollbackUnsentSpecialDividends(List<DividendPayout> created) {
        if (created == null) {
            return;
        }
        for (DividendPayout dp : created) {
            if (dividendPayouts.remove(dp.key()) != null) {
                escrowMinor += dp.fromEscrowMinor;
                issuedMinor = Math.max(0L, issuedMinor - dp.issueMinor);
            }
        }
    }

    private static long dividendForBasis(long basisMinor, int yieldBps) {
        if (basisMinor <= 0L || yieldBps <= 0) {
            return 0L;
        }
        return BigInteger.valueOf(basisMinor)
                .multiply(BigInteger.valueOf(yieldBps))
                .divide(BigInteger.valueOf(10_000L))
                .min(BigInteger.valueOf(Long.MAX_VALUE))
                .longValueExact();
    }

    private int effectiveDividendYieldBps(MarketRules rules) {
        int base = rules.dividendYieldBps();
        if (base <= 0) {
            return 0;
        }
        int pct = rules.regimeEnabled() ? regime().dividendPercent() : 100;
        return (base * pct) / 100;
    }

    public Refuse tradable(Inst inst, long nowMs, MarketRules rules) {
        if (inst.index <= 0) {
            return Refuse.STALE;
        }
        MarketCatalog.Def def = MarketCatalog.find(inst.id);
        if (def != null && def.kind() == MarketCatalog.Kind.FICTION && inst.bandHaltUntilMs > nowMs) {
            return Refuse.BAND;
        }
        if (inst.halted && !fxCooldownElapsed(inst, nowMs, rules)) {
            return Refuse.HALTED;
        }
        if (def != null && def.kind() != MarketCatalog.Kind.FICTION && !inst.admin) {
            if (MarketMath.stale(inst.quotedAtMs, nowMs, rules.fxMaxAgeDays())) {
                return Refuse.STALE;
            }
        }
        if (rules.blackoutSeconds() > 0
                && inst.updatedAtMs > 0
                && nowMs < inst.updatedAtMs + rules.blackoutSeconds() * 1000L) {
            return Refuse.BLACKOUT;
        }
        return Refuse.OK;
    }

    private Refuse tradableForFxPending(Inst inst, long nowMs, MarketRules rules) {
        if (inst.index <= 0) {
            return Refuse.STALE;
        }
        if (inst.halted && !fxCooldownElapsed(inst, nowMs, rules)) {
            return Refuse.HALTED;
        }
        if (!inst.admin && MarketMath.stale(inst.quotedAtMs, nowMs, rules.fxMaxAgeDays())) {
            return Refuse.STALE;
        }
        return Refuse.OK;
    }

    public TickSummary tickFiction(long nowMs, String dayKey, long mobKills, long jobsCoins, MarketRules rules) {
        return tickFiction(nowMs, dayKey, mobKills, jobsCoins, Map.of(), 0L, 0L, 0L, rules);
    }

    public TickSummary tickFiction(
            long nowMs,
            String dayKey,
            long mobKills,
            long jobsCoins,
            Map<String, Long> salesCoins,
            MarketRules rules) {
        return tickFiction(nowMs, dayKey, mobKills, jobsCoins, salesCoins, 0L, 0L, 0L, rules);
    }

    public TickSummary tickFiction(
            long nowMs,
            String dayKey,
            long mobKills,
            long jobsCoins,
            Map<String, Long> salesCoins,
            long transitEvents,
            long totalCommerceCoins,
            long arcaneEvents,
            MarketRules rules) {
        clearExpiredFxHalts(nowMs, rules);
        pruneStaleData(nowMs, dayKey);
        boolean dayRolledOver = dayKey != null && !dayKey.isBlank() && !dayKey.equals(issueDay);
        Map<String, Long> sales = salesCoins == null ? Map.of() : salesCoins;
        MarketRandom random = new MarketRandom(seed);

        MarketRegime prevRegime = regime();
        boolean regimeChanged = false;
        if (rules.regimeEnabled() && rules.noiseBps() > 0) {
            regimeTicksLeft--;
            if (regimeTicksLeft <= 0) {
                MarketRegime next = pickNextRegime(prevRegime, random);
                if (next != prevRegime) {
                    regime = next;
                    regimeChanged = true;
                }
                regimeTicksLeft = 18 + Math.abs(random.nextSigned(18));
            }
        }
        MarketRegime activeRegime = regime();
        int effectiveNoiseBps =
                rules.noiseBps() <= 0
                        ? 0
                        : (rules.regimeEnabled()
                                ? Math.max(1, (rules.noiseBps() * activeRegime.volatilityPercent()) / 100)
                                : rules.noiseBps());
        int regimeDrift = (rules.regimeEnabled() && rules.noiseBps() > 0) ? activeRegime.driftBps() : 0;

        // Pre-draw shared sector shocks when noise & sector correlation are active.
        int corrBps = (effectiveNoiseBps > 0 && rules.sectorCorrelationBps() > 0) ? rules.sectorCorrelationBps() : 0;
        int sectorAmp = (effectiveNoiseBps * corrBps) / 10_000;
        int idioAmp = Math.max(0, effectiveNoiseBps - sectorAmp);
        Map<MarketCatalog.Sector, Integer> sectorShocks = new EnumMap<>(MarketCatalog.Sector.class);
        if (sectorAmp > 0) {
            for (MarketCatalog.Sector sector : MarketCatalog.Sector.values()) {
                if (sector != MarketCatalog.Sector.FX) {
                    sectorShocks.put(sector, random.nextSigned(sectorAmp));
                }
            }
        }

        List<MoveAlert> alerts = new ArrayList<>();
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            if (def.kind() != MarketCatalog.Kind.FICTION) {
                continue;
            }
            Inst inst = instruments.get(def.id());
            long prevIndex = inst == null ? 0L : inst.index;
            boolean wasBandHalted = inst != null && inst.bandHaltUntilMs > nowMs;
            int sectorShock = sectorShocks.getOrDefault(def.sector(), 0);
            int idioNoise = idioAmp > 0 ? random.nextSigned(idioAmp) : 0;
            int noise = sectorShock + idioNoise + regimeDrift;
            long coins = 0L;
            if (rules.salesSignalEnabled() && MarketSales.themed(def.id())) {
                Long found = sales.get(def.id());
                if (found != null && found > 0L) {
                    coins = found;
                }
            }
            int signal = signalBps(def, mobKills, jobsCoins, transitEvents, totalCommerceCoins, arcaneEvents, coins, rules);
            int reversion = meanReversionBps(inst, def, rules);
            move(def.id(), noise + signal + reversion, nowMs, dayKey, rules);
            if (inst != null && prevIndex > 0) {
                int actualBps = (int) Math.round(((inst.index - prevIndex) * 10_000.0d) / prevIndex);
                boolean newlyBandHalted = !wasBandHalted && inst.bandHaltUntilMs > nowMs;
                if (newlyBandHalted) {
                    long refIndex = inst.dayOpen > 0L ? inst.dayOpen : prevIndex;
                    int haltBps = (int) Math.round(((inst.index - refIndex) * 10_000.0d) / refIndex);
                    alerts.add(new MoveAlert(def.id(), refIndex, inst.index, haltBps, true));
                } else if (rules.newsMoveThresholdBps() > 0 && Math.abs(actualBps) >= rules.newsMoveThresholdBps()) {
                    alerts.add(new MoveAlert(def.id(), prevIndex, inst.index, actualBps, false));
                }
            }
        }
        MarketEarnings.StepOutcome earningsOutcome = MarketEarnings.StepOutcome.NONE;
        if (rules.earningsEnabled() && rules.noiseBps() > 0) {
            earningsOutcome = stepEarnings(nowMs, dayKey, rules, random);
        }
        seed = random.state();
        rollIssue(dayKey);
        return new TickSummary(regimeChanged, prevRegime, activeRegime, List.copyOf(alerts), dayRolledOver, earningsOutcome);
    }

    // ======================== Earnings Season (B-179) ========================

    private MarketEarnings.StepOutcome stepEarnings(
            long nowMs, String dayKey, MarketRules rules, MarketRandom random) {
        if (earningsState.ticksUntilNextPreview < 0) {
            earningsState.ticksUntilNextPreview = MarketEarnings.initialWaitTicks(rules);
        }
        if (earningsState.hasActivePreview()) {
            earningsState.previewTicksLeft--;
            if (earningsState.previewTicksLeft <= 0) {
                String targetId = earningsState.previewInstrument;
                MarketEarnings.Outlook outlook = earningsState.previewOutlook;
                long cycleId = earningsState.cycleId;
                earningsState.clearPreview();
                advanceEarningsCursor(targetId);
                earningsState.ticksUntilNextPreview = MarketEarnings.initialWaitTicks(rules);
                return executeEarningsAnnouncement(cycleId, targetId, outlook, null, nowMs, dayKey, rules, random);
            }
            return MarketEarnings.StepOutcome.NONE;
        }
        earningsState.ticksUntilNextPreview--;
        if (earningsState.ticksUntilNextPreview <= 0) {
            String nextInst = MarketEarnings.nextScheduledInstrument(earningsState);
            return startEarningsPreviewInternal(nextInst, rules, random);
        }
        return MarketEarnings.StepOutcome.NONE;
    }

    /** Verification/admin helper: immediately opens an earnings preview for a fictional stock. */
    public MarketEarnings.StepOutcome adminStartEarningsPreview(String instrumentId, MarketRules rules) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION || rules == null) {
            return MarketEarnings.StepOutcome.NONE;
        }
        MarketRandom random = new MarketRandom(seed);
        MarketEarnings.StepOutcome out = startEarningsPreviewInternal(def.id(), rules, random);
        seed = random.state();
        return out;
    }

    /** Verification/admin helper: immediately announces earnings for a fictional stock. */
    public MarketEarnings.StepOutcome adminAnnounceEarnings(
            String instrumentId,
            MarketEarnings.Grade forcedGrade,
            long nowMs,
            String dayKey,
            MarketRules rules) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION || rules == null) {
            return MarketEarnings.StepOutcome.NONE;
        }
        MarketRandom random = new MarketRandom(seed);
        long cycleId;
        MarketEarnings.Outlook outlook;
        if (earningsState.hasActivePreview() && def.id().equals(earningsState.previewInstrument)) {
            cycleId = earningsState.cycleId;
            outlook = earningsState.previewOutlook == null ? MarketEarnings.Outlook.STEADY : earningsState.previewOutlook;
            earningsState.clearPreview();
        } else {
            earningsState.cycleId++;
            cycleId = earningsState.cycleId;
            outlook = MarketEarnings.selectOutlook(instruments.get(def.id()), regime(), random);
        }
        advanceEarningsCursor(def.id());
        earningsState.ticksUntilNextPreview = MarketEarnings.initialWaitTicks(rules);
        MarketEarnings.StepOutcome out =
                executeEarningsAnnouncement(cycleId, def.id(), outlook, forcedGrade, nowMs, dayKey, rules, random);
        seed = random.state();
        return out;
    }

    private MarketEarnings.StepOutcome startEarningsPreviewInternal(
            String instrumentId, MarketRules rules, MarketRandom random) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            return MarketEarnings.StepOutcome.NONE;
        }
        Inst inst = instruments.get(def.id());
        earningsState.cycleId++;
        MarketEarnings.Outlook outlook = MarketEarnings.selectOutlook(inst, regime(), random);
        int lead = Math.max(1, rules.earningsPreviewLeadTicks());
        earningsState.previewInstrument = def.id();
        earningsState.previewOutlook = outlook;
        earningsState.previewTicksLeft = lead;
        String headline = MarketEarnings.previewHeadline(def.name(), outlook);
        String detail = MarketEarnings.previewDetail(outlook, lead);
        return new MarketEarnings.StepOutcome(
                MarketEarnings.OutcomeKind.PREVIEW_STARTED,
                earningsState.cycleId,
                def.id(),
                outlook,
                null,
                0,
                0,
                inst == null ? 0L : inst.index,
                inst == null ? 0L : inst.index,
                false,
                0,
                0L,
                lead,
                headline,
                detail);
    }

    private MarketEarnings.StepOutcome executeEarningsAnnouncement(
            long cycleId,
            String instrumentId,
            MarketEarnings.Outlook outlook,
            MarketEarnings.Grade forcedGrade,
            long nowMs,
            String dayKey,
            MarketRules rules,
            MarketRandom random) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            return MarketEarnings.StepOutcome.NONE;
        }
        Inst inst = instruments.get(def.id());
        if (inst == null || inst.index <= 0L) {
            return MarketEarnings.StepOutcome.NONE;
        }
        MarketEarnings.Outlook effOutlook = outlook == null ? MarketEarnings.Outlook.STEADY : outlook;
        MarketEarnings.Grade grade = forcedGrade != null ? forcedGrade : MarketEarnings.rollGrade(effOutlook, regime(), random);
        int requestedBps = MarketEarnings.rollDeltaBps(grade, random);
        long prevIndex = inst.index;
        boolean wasBandHalted = inst.bandHaltUntilMs > nowMs;
        move(def.id(), requestedBps, nowMs, dayKey, rules);
        long newIndex = inst.index;
        int actualBps = prevIndex > 0L ? (int) Math.round(((newIndex - prevIndex) * 10_000.0d) / prevIndex) : 0;
        boolean newlyBandHalted = !wasBandHalted && inst.bandHaltUntilMs > nowMs;
        String pct = MarketMath.formatChange(prevIndex, newIndex);
        long newUnit = MarketMath.unitMinor(rules.baseUnitMinor(), newIndex);
        String headline = MarketEarnings.announceHeadline(def.name(), grade, pct);
        String detail = MarketEarnings.announceDetail(effOutlook, grade, newUnit);
        long specialCap = MarketEarnings.effectiveSpecialDividendCap(grade, rules);
        return new MarketEarnings.StepOutcome(
                MarketEarnings.OutcomeKind.ANNOUNCED,
                cycleId,
                def.id(),
                effOutlook,
                grade,
                requestedBps,
                actualBps,
                prevIndex,
                newIndex,
                newlyBandHalted,
                grade.specialDividendBps(),
                specialCap,
                0,
                headline,
                detail);
    }

    private void advanceEarningsCursor(String announcedInstrumentId) {
        List<MarketCatalog.Def> stocks = MarketCatalog.fictionDefs();
        if (stocks.isEmpty()) {
            return;
        }
        for (int i = 0; i < stocks.size(); i++) {
            if (stocks.get(i).id().equals(announcedInstrumentId)) {
                earningsState.nextCompanyCursor = (i + 1) % stocks.size();
                return;
            }
        }
        earningsState.nextCompanyCursor = (earningsState.nextCompanyCursor + 1) % stocks.size();
    }

    /**
     * Verification helper (guarded by {@code allow-admin-price: true}): moves a fictional stock
     * directly to {@code targetIndex} so limit/stop triggers and news alerts can be verified deterministically.
     */
    public MoveAlert adminSetFictionPrice(
            String instrumentId, long targetIndex, long nowMs, String dayKey, MarketRules rules) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            return null;
        }
        Inst inst = instruments.get(def.id());
        if (inst == null || targetIndex < rules.floorIndex() || targetIndex > 100_000_000L) {
            return null;
        }
        if (!dayKey.equals(inst.dayKey)) {
            inst.dayKey = dayKey;
            inst.dayOpen = Math.max(inst.index, 1L);
            inst.bandHaltUntilMs = 0L;
        }
        long prevIndex = Math.max(inst.index, 1L);
        inst.index = targetIndex;
        inst.updatedAtMs = nowMs;
        inst.generation++;
        push(inst, rules.historyLimit());
        int deltaBps = (int) Math.round(((targetIndex - prevIndex) * 10_000.0d) / prevIndex);
        return new MoveAlert(def.id(), prevIndex, targetIndex, deltaBps, false);
    }

    private static MarketRegime pickNextRegime(MarketRegime current, MarketRandom random) {
        int r = Math.abs(random.nextSigned(100));
        return switch (current) {
            case NORMAL -> r < 30 ? MarketRegime.BULL : (r < 60 ? MarketRegime.BEAR : MarketRegime.NORMAL);
            case BULL -> r < 45 ? MarketRegime.NORMAL : (r < 55 ? MarketRegime.BEAR : MarketRegime.BULL);
            case BEAR -> r < 45 ? MarketRegime.NORMAL : (r < 55 ? MarketRegime.BULL : MarketRegime.BEAR);
        };
    }

    public void move(String id, int deltaBps, long nowMs, String dayKey, MarketRules rules) {
        Inst inst = instruments.get(id);
        if (inst == null) {
            return;
        }
        MarketCatalog.Def def = MarketCatalog.find(id);
        if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            return;
        }
        if (!dayKey.equals(inst.dayKey)) {
            inst.dayKey = dayKey;
            inst.dayOpen = Math.max(inst.index, 1L);
            inst.bandHaltUntilMs = 0L;
        }
        long next = MarketMath.applyStep(Math.max(inst.index, 1L), deltaBps);
        next = MarketMath.clampDaily(inst.dayOpen, next, rules.dailyMoveBps());
        if (next < rules.floorIndex()) {
            next = rules.floorIndex();
        }
        if (next < 1L) {
            next = 1L;
        }
        if (MarketMath.atDailyBand(inst.dayOpen, next, rules.dailyMoveBps())) {
            inst.bandHaltUntilMs = MarketDay.nextRolloverMs(nowMs);
        }
        boolean changed = next != inst.index;
        inst.index = next;
        inst.updatedAtMs = nowMs;
        if (changed) {
            inst.generation++;
            push(inst, rules.historyLimit());
        }
    }

    /**
     * Ingests a chronological ascending series of official FX observations (e.g. 90d ECB or 12m BOJ).
     * Existing anchors are preserved so open positions never shift; brand-new instruments anchor to
     * the latest rate and populate sparkline history from the series tail.
     */
    public FxIngestResult noteOfficialSeries(String id, List<FxPrint> series, MarketRules rules, long nowMs) {
        Inst inst = instrument(id);
        MarketCatalog.Def def = MarketCatalog.find(id);
        if (inst == null || !MarketCatalog.isFx(def) || series == null || series.isEmpty()) {
            return FxIngestResult.NO_CHANGE;
        }
        FxPrint latest = series.get(series.size() - 1);
        if (latest == null) {
            return FxIngestResult.NO_CHANGE;
        }
        if (inst.admin) {
            boolean changed = noteOfficial(id, latest, rules, nowMs);
            return new FxIngestResult(changed, false, latest);
        }
        if (inst.anchorRateScaled <= 0L) {
            long anchor = latest.rateScaled();
            inst.anchorRateScaled = anchor;
            inst.history.clear();
            int cap = rules.historyLimit() <= 0 ? 24 : rules.historyLimit();
            int start = Math.max(0, series.size() - cap);
            for (int i = start; i < series.size(); i++) {
                FxPrint p = series.get(i);
                if (p != null && p.rateScaled() > 0L) {
                    long idx = MarketMath.fxIndex(anchor, p.rateScaled());
                    pushValue(inst, idx, cap);
                }
            }
            inst.index = MarketMath.INDEX_SCALE;
            inst.rateScaled = latest.rateScaled();
            inst.officialText = latest.token() == null ? "" : latest.token();
            inst.quotedAtMs = latest.quotedAtMs();
            inst.lastRealToken = inst.officialText;
            inst.lastRealScaled = latest.rateScaled();
            inst.lastRealQuotedAt = latest.quotedAtMs();
            inst.lastRealObservationDate = latest.observationDate() == null ? "" : latest.observationDate();
            inst.admin = false;
            inst.halted = false;
            inst.fxHaltedAtMs = 0L;
            inst.updatedAtMs = nowMs;
            inst.generation++;
            push(inst, cap);
            return new FxIngestResult(true, true, latest);
        }
        String prevObs = inst.lastRealObservationDate;
        long prevQuoted = inst.quotedAtMs;
        boolean changed = noteOfficial(id, latest, rules, nowMs);
        if (!inst.halted && inst.history.size() <= 1 && series.size() > 1) {
            int cap = rules.historyLimit() <= 0 ? 24 : rules.historyLimit();
            inst.history.clear();
            int start = Math.max(0, series.size() - cap);
            for (int i = start; i < series.size(); i++) {
                FxPrint p = series.get(i);
                if (p != null && p.rateScaled() > 0L) {
                    pushValue(inst, MarketMath.fxIndex(inst.anchorRateScaled, p.rateScaled()), cap);
                }
            }
            push(inst, cap);
            changed = true;
        }
        boolean newPublished =
                !inst.halted
                        && (FxSchedule.isNewerObservation(latest.observationDate(), prevObs)
                                || latest.quotedAtMs() > prevQuoted);
        return new FxIngestResult(changed, newPublished, latest);
    }

    public boolean noteOfficial(String id, FxPrint print, MarketRules rules, long nowMs) {
        Inst inst = instrument(id);
        MarketCatalog.Def def = MarketCatalog.find(id);
        if (inst == null || def == null || def.kind() == MarketCatalog.Kind.FICTION || print == null) {
            return false;
        }
        boolean expiredHaltCleared = false;
        if (inst.halted && fxCooldownElapsed(inst, nowMs, rules)) {
            inst.halted = false;
            inst.fxHaltedAtMs = 0L;
            expiredHaltCleared = true;
        }
        inst.lastRealToken = print.token();
        inst.lastRealScaled = print.rateScaled();
        inst.lastRealQuotedAt = print.quotedAtMs();
        inst.lastRealObservationDate = print.observationDate() == null ? "" : print.observationDate();
        if (inst.admin) {
            return expiredHaltCleared;
        }
        long nextIndex =
                inst.anchorRateScaled <= 0
                        ? MarketMath.INDEX_SCALE
                        : MarketMath.fxIndex(inst.anchorRateScaled, print.rateScaled());
        if (!inst.halted
                && !expiredHaltCleared
                && inst.rateScaled > 0
                && inst.rateScaled == print.rateScaled()
                && inst.index == nextIndex
                && inst.quotedAtMs == print.quotedAtMs()) {
            return false;
        }
        if (!expiredHaltCleared
                && inst.rateScaled > 0
                && rules.fxMaxJumpBps() > 0
                && MarketMath.jumpTooBig(inst.rateScaled, print.rateScaled(), rules.fxMaxJumpBps())) {
            if (inst.halted && inst.fxHaltedAtMs > 0L) {
                return false;
            }
            inst.halted = true;
            if (inst.fxHaltedAtMs <= 0L) {
                inst.fxHaltedAtMs = nowMs;
            }
            inst.updatedAtMs = nowMs;
            inst.generation++;
            return true;
        }
        applyRate(inst, print.rateScaled(), print.token(), print.quotedAtMs(), false, nowMs, rules);
        return true;
    }

    /**
     * Verification helper (guarded by {@code allow-admin-price: true}): publishes an official-shaped
     * FX observation so real FX cutoff settlement can be verified deterministically without live HTTP.
     */
    public FxIngestResult adminPublishFx(String id, FxPrint print, MarketRules rules, long nowMs) {
        Inst inst = instrument(id);
        MarketCatalog.Def def = MarketCatalog.find(id);
        if (inst == null || !MarketCatalog.isFx(def) || print == null) {
            return FxIngestResult.NO_CHANGE;
        }
        inst.admin = false;
        inst.adminBaseline = 0L;
        return noteOfficialSeries(id, List.of(print), rules, nowMs);
    }

    public boolean adminFx(String id, String token, long nowMs, MarketRules rules) {
        Inst inst = instrument(id);
        MarketCatalog.Def def = MarketCatalog.find(id);
        if (inst == null || def == null || def.kind() == MarketCatalog.Kind.FICTION) {
            return false;
        }
        long scaled = MarketMath.scaleRate(token);
        inst.admin = true;
        inst.halted = false;
        inst.fxHaltedAtMs = 0L;
        if (inst.anchorRateScaled <= 0 && inst.adminBaseline <= 0) {
            inst.adminBaseline = scaled;
        }
        long anchor = inst.anchorRateScaled > 0 ? inst.anchorRateScaled : inst.adminBaseline;
        long index = anchor <= 0 ? MarketMath.INDEX_SCALE : MarketMath.fxIndex(anchor, scaled);
        inst.index = index;
        inst.rateScaled = scaled;
        inst.officialText = token;
        inst.quotedAtMs = nowMs;
        inst.updatedAtMs = nowMs;
        inst.generation++;
        push(inst, rules.historyLimit());
        return true;
    }

    /** Clears a fiction band halt. FX jump halts stay. False when it was not halted, or not fiction. */
    public boolean clearBandHalt(String id, long nowMs) {
        Inst inst = instrument(id);
        MarketCatalog.Def def = MarketCatalog.find(id);
        if (inst == null || def == null || def.kind() != MarketCatalog.Kind.FICTION) {
            return false;
        }
        if (inst.bandHaltUntilMs <= nowMs) {
            return false;
        }
        inst.bandHaltUntilMs = 0L;
        return true;
    }

    /** Clears an FX circuit-breaker halt and applies the latest official rate if present. */
    public boolean clearFxHalt(String id, long nowMs, MarketRules rules) {
        Inst inst = instrument(id);
        MarketCatalog.Def def = MarketCatalog.find(id);
        if (inst == null || def == null || def.kind() == MarketCatalog.Kind.FICTION || !inst.halted) {
            return false;
        }
        inst.halted = false;
        inst.fxHaltedAtMs = 0L;
        if (!inst.admin && inst.lastRealScaled > 0) {
            applyRate(inst, inst.lastRealScaled, inst.lastRealToken, inst.lastRealQuotedAt, false, nowMs, rules);
        } else {
            inst.updatedAtMs = nowMs;
            inst.generation++;
        }
        return true;
    }

    /** Auto-resumes FX circuit breakers once {@code fxHaltCooldownMinutes} has elapsed. */
    public boolean clearExpiredFxHalts(long nowMs, MarketRules rules) {
        if (rules == null || rules.fxHaltCooldownMinutes() <= 0) {
            return false;
        }
        boolean any = false;
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            if (def.kind() == MarketCatalog.Kind.FICTION) {
                continue;
            }
            Inst inst = instruments.get(def.id());
            if (inst != null && inst.halted && fxCooldownElapsed(inst, nowMs, rules)) {
                if (clearFxHalt(def.id(), nowMs, rules)) {
                    any = true;
                }
            }
        }
        return any;
    }

    private static boolean fxCooldownElapsed(Inst inst, long nowMs, MarketRules rules) {
        if (inst == null || !inst.halted || rules == null || rules.fxHaltCooldownMinutes() <= 0) {
            return false;
        }
        if (inst.fxHaltedAtMs <= 0L) {
            return false;
        }
        long cooldownMs = (long) rules.fxHaltCooldownMinutes() * 60_000L;
        return nowMs >= inst.fxHaltedAtMs + cooldownMs;
    }

    public boolean clearAdmin(String id, long nowMs, MarketRules rules) {
        Inst inst = instrument(id);
        if (inst == null || !inst.admin) {
            return false;
        }
        inst.admin = false;
        inst.adminBaseline = 0L;
        if (inst.lastRealScaled > 0) {
            applyRate(inst, inst.lastRealScaled, inst.lastRealToken, inst.lastRealQuotedAt, false, nowMs, rules);
            return true;
        }
        inst.index = 0L;
        inst.rateScaled = 0L;
        inst.officialText = "";
        inst.quotedAtMs = 0L;
        inst.halted = false;
        inst.updatedAtMs = nowMs;
        inst.generation++;
        return true;
    }

    public boolean markBuyHeld(UUID orderId, String holdOperationId) {
        Order order = expect(orderId, Status.BUY_OPEN);
        if (order == null || holdOperationId == null || holdOperationId.isBlank()) {
            return false;
        }
        order.holdOperationId = holdOperationId;
        order.status = Status.BUY_HELD;
        return true;
    }

    public boolean markDebited(UUID orderId) {
        Order order = orders.get(orderId);
        if (order == null
                || (order.status != Status.BUY_HELD
                        && order.status != Status.BUY_OPEN
                        && order.status != Status.REVERSING)) {
            return false;
        }
        order.status = Status.BUY_DEBITED;
        return true;
    }

    public boolean applyBuy(UUID orderId) {
        return applyBuy(orderId, System.currentTimeMillis());
    }

    public boolean applyBuy(UUID orderId, long nowMs) {
        Order order = orders.get(orderId);
        if (order == null || order.side != Side.BUY) {
            return false;
        }
        if (order.status == Status.APPLIED) {
            return true;
        }
        if (order.status != Status.BUY_DEBITED) {
            return false;
        }
        Pos pos = position(order.player, order.instrument);
        long oldCost = Math.max(0L, pos.costMinor);
        boolean firstPurchase = pos.unitsScaled <= 0 && oldCost <= 0;
        pos.unitsScaled += order.unitsScaled;
        pos.costMinor += order.amountMinor;
        if (firstPurchase || pos.firstBoughtAtMs <= 0L || pos.costMinor <= 0L) {
            pos.firstBoughtAtMs = nowMs;
        } else if (order.amountMinor > 0 && nowMs > pos.firstBoughtAtMs) {
            // Cost-weighted average acquisition timestamp defeats last-minute pre-dividend buy-in.
            long delta = nowMs - pos.firstBoughtAtMs;
            long shift = BigInteger.valueOf(delta)
                    .multiply(BigInteger.valueOf(order.amountMinor))
                    .divide(BigInteger.valueOf(pos.costMinor))
                    .longValueExact();
            pos.firstBoughtAtMs = pos.firstBoughtAtMs + shift;
        }
        escrowMinor += order.amountMinor;
        order.status = Status.APPLIED;
        return true;
    }

    public boolean markReversing(UUID orderId) {
        Order order = orders.get(orderId);
        if (order == null || (order.status != Status.BUY_DEBITED && order.status != Status.BUY_HELD)) {
            return false;
        }
        order.status = Status.REVERSING;
        return true;
    }

    public boolean markFailed(UUID orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            return false;
        }
        if (order.status != Status.BUY_OPEN
                && order.status != Status.BUY_HELD
                && order.status != Status.REVERSING) {
            return false;
        }
        order.status = Status.FAILED;
        clearCooldown(order);
        return true;
    }

    public boolean markSellEscrowPaid(UUID orderId) {
        Order order = expect(orderId, Status.SELL_RESERVED);
        if (order == null) {
            return false;
        }
        order.status = Status.SELL_ESCROW_PAID;
        return true;
    }

    public boolean markSellNetPaid(UUID orderId) {
        Order order = expect(orderId, Status.SELL_ESCROW_PAID);
        if (order == null) {
            return false;
        }
        order.status = Status.SELL_NET_PAID;
        return true;
    }

    public boolean failSell(UUID orderId) {
        Order order = expect(orderId, Status.SELL_RESERVED);
        if (order == null) {
            return false;
        }
        Pos pos = position(order.player, order.instrument);
        pos.unitsScaled += order.unitsScaled;
        pos.costMinor += order.amountMinor;
        escrowMinor += order.fromEscrowMinor;
        issuedMinor = Math.max(0L, issuedMinor - order.issueMinor);
        if (order.profitMinor > 0) {
            String profitKey = key(order.player, order.dayKey);
            long left = profitMinor.getOrDefault(profitKey, 0L) - order.profitMinor;
            if (left <= 0) {
                profitMinor.remove(profitKey);
            } else {
                profitMinor.put(profitKey, left);
            }
        }
        order.status = Status.FAILED;
        clearCooldown(order);
        return true;
    }

    /** @return surplus to collect, or 0 when the order is already terminal or another sweep is active */ 
    public long beginSweep(UUID orderId, MarketRules rules) {
        Order order = orders.get(orderId);
        if (order == null) {
            return 0L;
        }
        if (order.status == Status.APPLIED) {
            return 0L;
        }
        if (order.status != Status.SELL_NET_PAID
                && order.status != Status.SELL_GROSS_PAID
                && order.status != Status.SWEEP) {
            return 0L;
        }
        if (order.status == Status.SWEEP) {
            return order.sweepMinor;
        }
        if (hasActiveSweep()) {
            order.status = Status.APPLIED;
            return 0L;
        }
        long extra = MarketMath.surplusMinor(escrowMinor, openCost(), rules.surplusCeilingMinor());
        if (extra <= 0) {
            order.status = Status.APPLIED;
            return 0L;
        }
        escrowMinor -= extra;
        order.sweepMinor = extra;
        order.status = Status.SWEEP;
        return extra;
    }

    public void finishSweep(UUID orderId) {
        Order order = orders.get(orderId);
        if (order != null && order.status == Status.SWEEP) {
            order.status = Status.APPLIED;
        }
    }

    public void abortSweep(UUID orderId) {
        partialAbortSweep(orderId, 0L);
    }

    /**
     * Aborts a sweep while preserving partial deductions already committed to sink/treasury.
     * Only the uncollected remainder is restored to {@code escrowMinor}.
     */
    public void partialAbortSweep(UUID orderId, long settledMinor) {
        Order order = orders.get(orderId);
        if (order == null || order.status != Status.SWEEP) {
            return;
        }
        long clampedSettled = Math.max(0L, Math.min(order.sweepMinor, settledMinor));
        long uncollected = order.sweepMinor - clampedSettled;
        escrowMinor += uncollected;
        order.sweepMinor = 0L;
        order.status = Status.APPLIED;
    }

    public void clearCooldown(Order order) {
        if (order != null) {
            clearCooldownFor(order.player, order.instrument);
        }
    }

    private void clearCooldownFor(UUID player, String instrument) {
        if (player != null && instrument != null) {
            cooldownUntilMs.remove(key(player, instrument));
        }
    }

    public String changeLabel(Inst inst) {
        if (inst.history.size() < 2) {
            return inst.index > 0 ? "±0" : "—";
        }
        long prev = inst.history.get(inst.history.size() - 2);
        return MarketMath.formatChange(prev, inst.index);
    }

    private Attempt acceptBuy(UUID player, Inst inst, long amount, long nowMs, MarketRules rules) {
        if (effectiveBuyExposureOn(player, inst.id) + amount > rules.capInstrumentMinor()) {
            return Attempt.no(Refuse.CAP_INSTRUMENT);
        }
        if (effectiveBuyExposureOf(player) + amount > rules.capPlayerMinor()) {
            return Attempt.no(Refuse.CAP_PLAYER);
        }
        if (effectiveBuyExposureServer() + amount > rules.capServerMinor()) {
            return Attempt.no(Refuse.CAP_SERVER);
        }
        long unit = MarketMath.unitMinor(rules.baseUnitMinor(), inst.index);
        long units = MarketMath.unitsForCost(amount, unit);
        if (units <= 0) {
            return Attempt.no(Refuse.NO_UNITS);
        }
        long fee;
        try {
            fee = MarketMath.feeMinor(amount, rules.feeBps());
            Math.addExact(amount, fee);
        } catch (ArithmeticException ex) {
            return Attempt.no(Refuse.AMOUNT);
        }
        Order order = baseOrder(player, inst, Side.BUY, amount, nowMs);
        order.feeMinor = fee;
        order.unitsScaled = units;
        order.status = Status.BUY_OPEN;
        order.dayKey = issueDay;
        orders.put(order.id, order);
        return Attempt.yes(order);
    }

    private Attempt acceptSell(
            UUID player, Inst inst, long amount, long nowMs, String dayKey, MarketRules rules, long profitCapMinor) {
        Pos pos = positions.get(key(player, inst.id));
        if (pos == null || pos.costMinor < amount || pos.unitsScaled <= 0) {
            return Attempt.no(Refuse.POSITION);
        }
        long unit = MarketMath.unitMinor(rules.baseUnitMinor(), inst.index);
        long proceeds;
        long unitsOut;
        try {
            proceeds = MarketMath.proceedsMinor(pos.costMinor, pos.unitsScaled, amount, unit);
            unitsOut =
                    amount == pos.costMinor
                            ? pos.unitsScaled
                            : Math.multiplyExact(pos.unitsScaled, amount) / pos.costMinor;
        } catch (ArithmeticException ex) {
            return Attempt.no(Refuse.AMOUNT);
        }
        if (proceeds <= 0 || unitsOut <= 0) {
            return Attempt.no(Refuse.NO_UNITS);
        }
        long fee = MarketMath.feeMinor(proceeds, rules.feeBps());
        if (proceeds <= fee) {
            return Attempt.no(Refuse.NO_UNITS);
        }
        long profit = MarketMath.netProfitMinor(proceeds, fee, amount);
        long used = profitMinor.getOrDefault(key(player, dayKey), 0L);
        long cap = profitCapMinor < 0 ? 0L : profitCapMinor;
        if (profit > 0 && used + profit > cap) {
            return Attempt.no(Refuse.CAP_PROFIT);
        }
        long fromEscrow = Math.min(Math.max(0L, escrowMinor), proceeds);
        long issue = proceeds - fromEscrow;
        long room = rules.capIssueMinor() - issuedMinor;
        if (issue > room) {
            return Attempt.no(Refuse.CAP_ISSUE);
        }
        pos.unitsScaled -= unitsOut;
        pos.costMinor -= amount;
        if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
            positions.remove(key(player, inst.id));
        }
        escrowMinor -= fromEscrow;
        issuedMinor += issue;
        if (profit > 0) {
            profitMinor.merge(key(player, dayKey), profit, Long::sum);
        }
        Order order = baseOrder(player, inst, Side.SELL, amount, nowMs);
        order.proceedsMinor = proceeds;
        order.feeMinor = fee;
        order.fromEscrowMinor = fromEscrow;
        order.issueMinor = issue;
        order.profitMinor = profit;
        order.unitsScaled = unitsOut;
        order.dayKey = dayKey;
        order.status = Status.SELL_RESERVED;
        orders.put(order.id, order);
        return Attempt.yes(order);
    }

    private void applyRate(
            Inst inst, long scaled, String token, long quotedAtMs, boolean admin, long nowMs, MarketRules rules) {
        long nextIndex;
        if (inst.anchorRateScaled <= 0) {
            inst.anchorRateScaled = scaled;
            nextIndex = MarketMath.INDEX_SCALE;
        } else {
            nextIndex = MarketMath.fxIndex(inst.anchorRateScaled, scaled);
        }
        boolean changed = inst.index != nextIndex || inst.rateScaled != scaled || inst.halted || inst.admin != admin;
        inst.index = nextIndex;
        inst.rateScaled = scaled;
        inst.officialText = token == null ? "" : token;
        inst.quotedAtMs = quotedAtMs;
        inst.admin = admin;
        inst.halted = false;
        inst.fxHaltedAtMs = 0L;
        if (changed) {
            inst.updatedAtMs = nowMs;
            inst.generation++;
            push(inst, rules.historyLimit());
        }
    }

    public static long sellFeeFromEscrow(Order order) {
        return Math.min(Math.max(0L, order.fromEscrowMinor), Math.max(0L, order.feeMinor));
    }

    public static long sellFeeFromIssue(Order order) {
        return Math.max(0L, order.feeMinor) - sellFeeFromEscrow(order);
    }

    public static long sellEscrowToPlayer(Order order) {
        return Math.max(0L, order.fromEscrowMinor) - sellFeeFromEscrow(order);
    }

    public static long sellIssueToPlayer(Order order) {
        return Math.max(0L, order.issueMinor) - sellFeeFromIssue(order);
    }

    public static int signalBps(
            MarketCatalog.Def def, long mobKills, long jobsCoins, long salesCoins, MarketRules rules) {
        return signalBps(def, mobKills, jobsCoins, 0L, 0L, 0L, salesCoins, rules);
    }

    public static int signalBps(
            MarketCatalog.Def def,
            long mobKills,
            long jobsCoins,
            long transitEvents,
            long totalCommerceCoins,
            long arcaneEvents,
            long salesCoins,
            MarketRules rules) {
        int activity = activityBps(def, mobKills, jobsCoins, transitEvents, totalCommerceCoins, arcaneEvents, rules);
        if (!rules.salesSignalEnabled() || !MarketSales.themed(def.id())) {
            return activity;
        }
        return MarketSales.combine(
                activity, MarketSales.bps(salesCoins, rules.salesCoinsPerBp()), rules.signalCapBps());
    }

    public static int activityBps(MarketCatalog.Def def, long mobKills, long jobsCoins, MarketRules rules) {
        return activityBps(def, mobKills, jobsCoins, 0L, 0L, 0L, rules);
    }

    public static int activityBps(
            MarketCatalog.Def def,
            long mobKills,
            long jobsCoins,
            long transitEvents,
            long totalCommerceCoins,
            long arcaneEvents,
            MarketRules rules) {
        if (def.signal() == MarketCatalog.Signal.NONE || def.signalSign() == 0) {
            return 0;
        }
        int bps = switch (def.signal()) {
            case NONE -> 0;
            case MOB -> {
                long deltaMobs = mobKills - rules.mobBaselinePerPeriod();
                yield MarketMath.clampSignal(deltaMobs, rules.mobBpsPerKill(), rules.signalCapBps());
            }
            case JOBS -> {
                long deltaCoins = jobsCoins - rules.jobsBaselineCoinsPerPeriod();
                yield MarketMath.clampSignal(deltaCoins / 100L, rules.jobsBpsPer100(), rules.signalCapBps());
            }
            case TRANSIT -> {
                if (rules.mobBpsPerKill() <= 0 || transitEvents <= 0L) {
                    yield 0;
                }
                yield MarketMath.clampSignal(transitEvents, rules.mobBpsPerKill(), rules.signalCapBps());
            }
            case COMMERCE -> {
                if (rules.jobsBpsPer100() <= 0 || totalCommerceCoins <= 0L) {
                    yield 0;
                }
                yield MarketMath.clampSignal(totalCommerceCoins / 200L, rules.jobsBpsPer100(), rules.signalCapBps());
            }
            case ARCANE -> {
                if (rules.mobBpsPerKill() <= 0 || arcaneEvents <= 0L) {
                    yield 0;
                }
                yield MarketMath.clampSignal(arcaneEvents, rules.mobBpsPerKill(), rules.signalCapBps());
            }
        };
        return bps * def.signalSign();
    }

    public static int meanReversionBps(Inst inst, MarketCatalog.Def def, MarketRules rules) {
        if (inst == null || def == null || def.kind() != MarketCatalog.Kind.FICTION || rules == null) {
            return 0;
        }
        return MarketMath.meanReversionBps(
                inst.index,
                def.baseIndex(),
                rules.meanReversionDeadbandBps(),
                rules.meanReversionStrengthBps(),
                rules.meanReversionCapBps());
    }

    /** Removes profit tracking older than 30 days and expired per-instrument cooldowns. */
    public void pruneStaleData(long nowMs, String currentDayKey) {
        if (currentDayKey != null && !currentDayKey.isBlank()) {
            try {
                LocalDate cutoff = LocalDate.parse(currentDayKey).minusDays(30);
                profitMinor.entrySet().removeIf(entry -> isOlderProfitEntry(entry.getKey(), cutoff));
                dividendPayouts.entrySet().removeIf(entry -> {
                    DividendPayout dp = entry.getValue();
                    if (dp == null || dp.status == DividendStatus.PENDING_ESCROW || dp.status == DividendStatus.PENDING_ISSUE) {
                        return false;
                    }
                    try {
                        String dayPart = dp.dayKey != null && dp.dayKey.length() >= 10
                                ? dp.dayKey.substring(0, 10)
                                : dp.dayKey;
                        return LocalDate.parse(dayPart).isBefore(cutoff);
                    } catch (RuntimeException ex) {
                        return false;
                    }
                });
            } catch (RuntimeException ignored) {
                // keep entries if dayKey cannot be parsed
            }
        }
        cooldownUntilMs.entrySet().removeIf(entry -> entry.getValue() == null || entry.getValue() <= nowMs);
    }

    private static boolean isOlderProfitEntry(String compositeKey, LocalDate cutoff) {
        if (compositeKey == null) {
            return true;
        }
        int sep = compositeKey.indexOf('|');
        if (sep < 0 || sep >= compositeKey.length() - 1) {
            return true;
        }
        String dayPart = compositeKey.substring(sep + 1);
        try {
            return LocalDate.parse(dayPart).isBefore(cutoff);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void rollIssue(String dayKey) {
        if (!dayKey.equals(issueDay)) {
            issueDay = dayKey;
            issuedMinor = 0L;
        }
    }

    private boolean cooling(UUID player, String instrumentId, long nowMs, MarketRules rules) {
        if (rules.cooldownSeconds() <= 0) {
            return false;
        }
        Long until = cooldownUntilMs.get(key(player, instrumentId));
        return until != null && nowMs < until;
    }

    private void armCooldown(UUID player, String instrumentId, long nowMs, MarketRules rules) {
        if (rules.cooldownSeconds() <= 0) {
            return;
        }
        cooldownUntilMs.put(key(player, instrumentId), nowMs + rules.cooldownSeconds() * 1000L);
    }

    private long effectiveBuyExposureOn(UUID player, String instrumentId) {
        long sum = positionCost(player, instrumentId);
        for (Order order : orders.values()) {
            if (order.side == Side.BUY
                    && isOrderInFlight(order)
                    && player.equals(order.player)
                    && instrumentId.equals(order.instrument)) {
                sum += order.amountMinor;
            }
        }
        for (FxPending pending : fxPending.values()) {
            if (isPendingActive(pending)
                    && player.equals(pending.player)
                    && instrumentId.equals(pending.instrument)) {
                sum += pending.amountMinor;
            }
        }
        for (LimitOrder lo : limitOrders.values()) {
            if (isLimitActive(lo)
                    && player.equals(lo.player)
                    && instrumentId.equals(lo.instrument)) {
                sum += lo.amountMinor;
            }
        }
        return sum;
    }

    private long effectiveBuyExposureOf(UUID player) {
        long sum = costOf(player);
        for (Order order : orders.values()) {
            if (order.side == Side.BUY && isOrderInFlight(order) && player.equals(order.player)) {
                sum += order.amountMinor;
            }
        }
        for (FxPending pending : fxPending.values()) {
            if (isPendingActive(pending) && player.equals(pending.player)) {
                sum += pending.amountMinor;
            }
        }
        for (LimitOrder lo : limitOrders.values()) {
            if (isLimitActive(lo) && player.equals(lo.player)) {
                sum += lo.amountMinor;
            }
        }
        return sum;
    }

    // openCost() already includes positions + OPEN SELL FxPending + OPEN SELL LimitOrders; adding in-flight BUY Orders + active BUY FxPending + active LIMIT_BUY matches On/Of exposure.
    private long effectiveBuyExposureServer() {
        long sum = openCost();
        for (Order order : orders.values()) {
            if (order.side == Side.BUY && isOrderInFlight(order)) {
                sum += order.amountMinor;
            }
        }
        for (FxPending pending : fxPending.values()) {
            if (pending.side == Side.BUY && isPendingActive(pending)) {
                sum += pending.amountMinor;
            }
        }
        for (LimitOrder lo : limitOrders.values()) {
            if (lo.type == LimitType.LIMIT_BUY && isLimitActive(lo)) {
                sum += lo.amountMinor;
            }
        }
        return sum;
    }

    private long costOf(UUID player) {
        long sum = 0L;
        String prefix = player.toString() + "|";
        for (Map.Entry<String, Pos> entry : positions.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                sum += entry.getValue().costMinor;
            }
        }
        return sum;
    }

    private Pos position(UUID player, String instrumentId) {
        return positions.computeIfAbsent(key(player, instrumentId), k -> new Pos(player, instrumentId));
    }

    private Order expect(UUID orderId, Status status) {
        Order order = orders.get(orderId);
        if (order == null || order.status != status) {
            return null;
        }
        return order;
    }

    private static boolean isOrderInFlight(Order order) {
        return order != null && order.status != Status.APPLIED && order.status != Status.FAILED;
    }

    private static boolean isPendingActive(FxPending pending) {
        return pending != null
                && (pending.status == FxPendingStatus.HOLDING
                        || pending.status == FxPendingStatus.OPEN
                        || pending.status == FxPendingStatus.CANCELLING);
    }

    static boolean isLimitActive(LimitOrder lo) {
        return lo != null
                && (lo.status == LimitStatus.HOLDING
                        || lo.status == LimitStatus.OPEN
                        || lo.status == LimitStatus.CANCELLING
                        || lo.status == LimitStatus.EXPIRING);
    }

    private static Order baseOrder(UUID player, Inst inst, Side side, long amount, long nowMs) {
        Order order = new Order();
        order.id = UUID.randomUUID();
        order.player = player;
        order.instrument = inst.id;
        order.side = side;
        order.amountMinor = amount;
        order.generation = inst.generation;
        order.index = inst.index;
        order.createdAtMs = nowMs;
        return order;
    }

    private void push(Inst inst, int limit) {
        pushValue(inst, inst.index, limit);
    }

    private static void pushValue(Inst inst, long value, int limit) {
        if (!inst.history.isEmpty() && inst.history.get(inst.history.size() - 1) == value) {
            return;
        }
        inst.history.add(value);
        int cap = limit <= 0 ? 24 : limit;
        while (inst.history.size() > cap) {
            inst.history.remove(0);
        }
    }

    private void prune() {
        if (orders.size() > 40) {
            orders.entrySet().removeIf(e -> !isOrderInFlight(e.getValue()));
        }
        if (fxPending.size() > 40) {
            fxPending.entrySet().removeIf(e -> !isPendingActive(e.getValue()));
        }
        if (limitOrders.size() > 60) {
            limitOrders.entrySet().removeIf(e -> !isLimitActive(e.getValue()));
        }
    }

    private static Inst fresh(MarketCatalog.Def def, String dayKey) {
        Inst inst = new Inst(def.id());
        inst.dayKey = dayKey == null ? "" : dayKey;
        if (def.kind() == MarketCatalog.Kind.FICTION) {
            inst.index = MarketMath.INDEX_SCALE;
            inst.dayOpen = MarketMath.INDEX_SCALE;
            inst.generation = 1;
            inst.history.add((long) MarketMath.INDEX_SCALE);
        }
        return inst;
    }

    static String key(UUID player, String instrumentOrDay) {
        return player.toString() + "|" + instrumentOrDay;
    }
}
