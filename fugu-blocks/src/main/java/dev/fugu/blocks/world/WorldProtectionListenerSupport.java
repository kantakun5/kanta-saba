package dev.fugu.blocks.world;

import dev.fugu.blocks.compat.CoexistenceGate;
import dev.fugu.blocks.compat.ProtectionDecision;
import dev.fugu.blocks.compat.ProtectionProbe;
import dev.fugu.blocks.compat.ProtectionQuery;
import java.util.Map;
import java.util.Objects;

/**
 * Pure (Bukkit-free) listener-support decisions for world protection (B-233b design 1.2 rank 4,
 * 2.4 item 6): the sign-shop {@code LOW}-priority pre-protection question, the internal
 * coexistence stop, and the {@code PluginEnableEvent} secondary monitor. The plugin lane
 * adapts real Paper events onto these predicates; ordering obligations stay explicit here:
 *
 * <ul>
 *   <li>Sign-shop pre-protection runs at {@code LOW} — before any {@code HIGHEST} reservation —
 *       so a denied/unknown cell never reaches {@code BEGIN_BOUNDARY}.</li>
 *   <li>{@code UNKNOWN} protection is fail-closed (treated exactly like a denial).</li>
 *   <li>Any normally-enabled unproven copresence plugin stops everything with
 *       {@code GATE_INNER_COEXIST_DENY}; a merely present-but-invalid one is the rank-3
 *       {@code GATE_INNER_DEPENDENCY_INVALID}, never conflated with absence.</li>
 *   <li>A delayed enable after startup re-runs the same classification immediately
 *       ({@code PluginEnableEvent} secondary watch) and latches the stop.</li>
 * </ul>
 */
public final class WorldProtectionListenerSupport {

    /** Outcome of a coexistence evaluation (startup rank 4 or the secondary enable watch). */
    public record CoexistenceStop(
            boolean stop,
            String gateCode,
            CoexistenceGate.Decision decision,
            String pluginName) {

        public CoexistenceStop {
            Objects.requireNonNull(decision, "decision");
            if (stop && gateCode == null) {
                throw new IllegalArgumentException("a coexistence stop must carry its gate code");
            }
            if (!stop && gateCode != null) {
                throw new IllegalArgumentException("a passing coexistence check carries no gate code");
            }
        }

        public static CoexistenceStop pass() {
            return new CoexistenceStop(false, null, CoexistenceGate.Decision.PASS, null);
        }
    }

    private final ProtectionProbe signShopProbe;
    private volatile CoexistenceStop latchedStop;

    /**
     * @param signShopProbe LOW pre-protection probe, or {@code null} when the sign-shop adapter
     *        is not loaded (plugin absent or coexistence already denied): absence of the probe
     *        means no LOW pre-protection is owed by this support class.
     */
    public WorldProtectionListenerSupport(ProtectionProbe signShopProbe) {
        this.signShopProbe = signShopProbe;
    }

    public static WorldProtectionListenerSupport withoutSignShopProbe() {
        return new WorldProtectionListenerSupport(null);
    }

    public boolean hasSignShopProbe() {
        return signShopProbe != null;
    }

    public boolean isCoexistenceStopped() {
        return latchedStop != null && latchedStop.stop();
    }

    /** The latched stop from the secondary watch, or {@code null} when never stopped. */
    public CoexistenceStop latchedStop() {
        return latchedStop;
    }

    // ------------------------------------------------------- LOW sign-shop protection

    /**
     * LOW-priority pre-protection verdict for one cell. {@code DENY} and fail-closed
     * {@code UNKNOWN} both require protection; a {@code null} probe (adapter not loaded)
     * imposes none. Probe exceptions are contained as {@code UNKNOWN} — never as allow.
     */
    public ProtectionDecision evaluateLowPreProtection(ProtectionQuery query) {
        Objects.requireNonNull(query, "query");
        if (signShopProbe == null) {
            return ProtectionDecision.ALLOW;
        }
        try {
            ProtectionDecision decision = signShopProbe.evaluate(query);
            return decision == null ? ProtectionDecision.UNKNOWN : decision;
        } catch (RuntimeException ex) {
            return ProtectionDecision.UNKNOWN;
        }
    }

    /** True when the operation must be cancelled already at LOW (before any reservation). */
    public boolean isLowPreProtectionRequired(ProtectionQuery query) {
        if (isCoexistenceStopped()) {
            return true;
        }
        return evaluateLowPreProtection(query).isDenyOrUnknown();
    }

    /**
     * Combined pre-effect gate for a physical operation: coexistence stop first, then the LOW
     * sign-shop question. {@code true} means "cancel in the LOW handler; do not BEGIN the
     * boundary". (The {@code HIGHEST} handler still re-checks protection before cancelling
     * shop side effects — neither check alone may fabricate the other's evidence.)
     */
    public boolean shouldCancelBeforeReservation(ProtectionQuery query) {
        return isLowPreProtectionRequired(query);
    }

    // ------------------------------------------------------- coexistence / secondary watch

    /** Startup rank-4 evaluation over the three denied copresence plugins. */
    public CoexistenceStop checkInternalCoexistence(
            Map<String, dev.fugu.blocks.compat.OptionalPluginPresence> presenceByPlugin) {
        CoexistenceGate.Decision decision = CoexistenceGate.classify(presenceByPlugin);
        CoexistenceStop stop = toStop(decision, null);
        if (stop.stop()) {
            latchedStop = stop;
        }
        return stop;
    }

    /**
     * {@code PluginEnableEvent} secondary watch: a denied plugin enabling late (after the
     * startup classification passed) must close everything immediately. Non-denied plugins
     * never stop here — but an already-latched stop is always reported back unchanged.
     */
    public CoexistenceStop onPluginEnabled(
            String pluginName,
            Map<String, dev.fugu.blocks.compat.OptionalPluginPresence> presenceByPlugin) {
        Objects.requireNonNull(pluginName, "pluginName");
        Objects.requireNonNull(presenceByPlugin, "presenceByPlugin");
        if (isCoexistenceStopped()) {
            return latchedStop;
        }
        if (!CoexistenceGate.DENIED_COPRESENCE_PLUGINS.contains(pluginName)) {
            return CoexistenceStop.pass();
        }
        CoexistenceGate.Decision decision = CoexistenceGate.classify(presenceByPlugin);
        CoexistenceStop stop = toStop(decision, pluginName);
        if (stop.stop()) {
            latchedStop = stop;
        }
        return stop;
    }

    private static CoexistenceStop toStop(CoexistenceGate.Decision decision, String pluginName) {
        return switch (decision) {
            case PASS -> CoexistenceStop.pass();
            case DENY_COPRESENCE -> new CoexistenceStop(
                    true, CoexistenceGate.innerGateCode(decision), decision, pluginName);
            case DEPENDENCY_INVALID -> new CoexistenceStop(
                    true, CoexistenceGate.innerGateCode(decision), decision, pluginName);
        };
    }
}
