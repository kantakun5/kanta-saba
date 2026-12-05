package dev.fugu.market;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Positions, quotes, and in-flight orders. Money movement is outside this class. Callers save after
 * every status change and before the next ledger call.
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
        BAND
    }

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
    final Set<String> knownPlayers = new LinkedHashSet<>();
    long escrowMinor;
    String issueDay = "";
    long issuedMinor;
    String jobsDay = "";
    long jobsSampleMinor;
    long mobPending;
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

    public long openCost() {
        long sum = 0L;
        for (Pos pos : positions.values()) {
            sum += pos.costMinor;
        }
        return sum;
    }

    public long escrowMinor() {
        return escrowMinor;
    }

    public long issuedMinor() {
        return issuedMinor;
    }

    public Order inFlight() {
        for (Order order : orders.values()) {
            if (order.status != Status.APPLIED && order.status != Status.FAILED) {
                return order;
            }
        }
        return null;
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
        if (inFlight() != null) {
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

    public void tickFiction(long nowMs, String dayKey, long mobKills, long jobsCoins, MarketRules rules) {
        tickFiction(nowMs, dayKey, mobKills, jobsCoins, Map.of(), rules);
    }

    public void tickFiction(
            long nowMs,
            String dayKey,
            long mobKills,
            long jobsCoins,
            Map<String, Long> salesCoins,
            MarketRules rules) {
        clearExpiredFxHalts(nowMs, rules);
        pruneStaleData(nowMs, dayKey);
        Map<String, Long> sales = salesCoins == null ? Map.of() : salesCoins;
        MarketRandom random = new MarketRandom(seed);
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            if (def.kind() != MarketCatalog.Kind.FICTION) {
                continue;
            }
            int noise = random.nextSigned(rules.noiseBps());
            long coins = 0L;
            if (rules.salesSignalEnabled() && MarketSales.themed(def.id())) {
                Long found = sales.get(def.id());
                if (found != null && found > 0L) {
                    coins = found;
                }
            }
            int signal = signalBps(def, mobKills, jobsCoins, coins, rules);
            int reversion = meanReversionBps(instruments.get(def.id()), def, rules);
            move(def.id(), noise + signal + reversion, nowMs, dayKey, rules);
        }
        seed = random.state();
        rollIssue(dayKey);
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
        pos.unitsScaled += order.unitsScaled;
        pos.costMinor += order.amountMinor;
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

    /** @return surplus to collect, or 0 when the order is already terminal */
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
            cooldownUntilMs.remove(key(order.player, order.instrument));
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
        if (costOn(inst.id, player) + amount > rules.capInstrumentMinor()) {
            return Attempt.no(Refuse.CAP_INSTRUMENT);
        }
        if (costOf(player) + amount > rules.capPlayerMinor()) {
            return Attempt.no(Refuse.CAP_PLAYER);
        }
        if (openCost() + amount > rules.capServerMinor()) {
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
        Order order = baseOrder(player, inst, Side.BUY, amount);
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
        Order order = baseOrder(player, inst, Side.SELL, amount);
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
        int activity = activityBps(def, mobKills, jobsCoins, rules);
        if (!rules.salesSignalEnabled() || !MarketSales.themed(def.id())) {
            return activity;
        }
        return MarketSales.combine(
                activity, MarketSales.bps(salesCoins, rules.salesCoinsPerBp()), rules.signalCapBps());
    }

    public static int activityBps(MarketCatalog.Def def, long mobKills, long jobsCoins, MarketRules rules) {
        if (def.signal() == MarketCatalog.Signal.NONE || def.signalSign() == 0) {
            return 0;
        }
        int bps;
        if (def.signal() == MarketCatalog.Signal.MOB) {
            long deltaMobs = mobKills - rules.mobBaselinePerPeriod();
            bps = MarketMath.clampSignal(deltaMobs, rules.mobBpsPerKill(), rules.signalCapBps());
        } else {
            long deltaCoins = jobsCoins - rules.jobsBaselineCoinsPerPeriod();
            bps = MarketMath.clampSignal(deltaCoins / 100L, rules.jobsBpsPer100(), rules.signalCapBps());
        }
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

    private long costOn(String instrumentId, UUID player) {
        return positionCost(player, instrumentId);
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

    private static Order baseOrder(UUID player, Inst inst, Side side, long amount) {
        Order order = new Order();
        order.id = UUID.randomUUID();
        order.player = player;
        order.instrument = inst.id;
        order.side = side;
        order.amountMinor = amount;
        order.generation = inst.generation;
        order.index = inst.index;
        return order;
    }

    private void push(Inst inst, int limit) {
        if (!inst.history.isEmpty() && inst.history.get(inst.history.size() - 1) == inst.index) {
            return;
        }
        inst.history.add(inst.index);
        int cap = limit <= 0 ? 24 : limit;
        while (inst.history.size() > cap) {
            inst.history.remove(0);
        }
    }

    private void prune() {
        if (orders.size() <= 40) {
            return;
        }
        orders.entrySet().removeIf(e -> e.getValue().status == Status.APPLIED || e.getValue().status == Status.FAILED);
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
