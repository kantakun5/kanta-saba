package dev.fugu.companion.client.combat;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummyShop;
import java.util.Optional;

/**
 * Thread-safe client state for Fugu Combat HUD, maintaining the latest {@link CombatStateSnapshot}
 * and smooth 60fps elapsed-time interpolation for cooldowns, combo window, and dodge timers.
 */
public final class CombatHudState {
    private static final CombatHudState INSTANCE = new CombatHudState();

    private CombatStateSnapshot current;
    private long receivedAtMs;

    private CombatHudState() {}

    public static CombatHudState get() {
        return INSTANCE;
    }

    public record StateUpdate(
            CombatStateSnapshot snapshot,
            boolean modeChanged,
            String previousMode,
            String currentMode) {}

    public StateUpdate onStateBytes(byte[] bytes) {
        return onStateBytes(bytes, System.currentTimeMillis());
    }

    public StateUpdate onStateBytes(byte[] bytes, long nowMs) {
        CombatStateSnapshot decoded = CombatProtocolCodec.decodeState(bytes);
        return onState(decoded, nowMs);
    }

    public synchronized StateUpdate onState(CombatStateSnapshot next, long nowMs) {
        if (next == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        String prevMode = current == null ? "" : current.mode();
        String nextMode = next.mode();
        boolean modeChanged = !nextMode.isEmpty() && !prevMode.equalsIgnoreCase(nextMode);
        this.current = next;
        this.receivedAtMs = nowMs;
        return new StateUpdate(next, modeChanged, prevMode, nextMode);
    }

    public synchronized void reset() {
        this.current = null;
        this.receivedAtMs = 0L;
    }

    public synchronized boolean hasState() {
        return current != null;
    }

    public synchronized Optional<CombatStateSnapshot> snapshot() {
        return Optional.ofNullable(current);
    }

    public synchronized long receivedAtMs() {
        return receivedAtMs;
    }

    public synchronized boolean isCombatMode() {
        return current != null && current.isCombatMode();
    }

    public synchronized long remainingCdMs(int slot, long nowMs) {
        if (current == null) {
            return 0L;
        }
        Optional<CombatStateSnapshot.SkillSlotState> found = current.slot(slot);
        if (found.isEmpty() || found.get().cdMs() <= 0L) {
            return 0L;
        }
        long elapsed = Math.max(0L, nowMs - receivedAtMs);
        return Math.max(0L, found.get().cdMs() - elapsed);
    }

    public synchronized long comboRemainMs(long nowMs) {
        if (current == null || current.comboRemainMs() <= 0L) {
            return 0L;
        }
        long elapsed = Math.max(0L, nowMs - receivedAtMs);
        return Math.max(0L, current.comboRemainMs() - elapsed);
    }

    public synchronized long dodgeRemainMs(long nowMs) {
        if (current == null || current.dodgeCdMs() <= 0L) {
            return 0L;
        }
        long elapsed = Math.max(0L, nowMs - receivedAtMs);
        return Math.max(0L, current.dodgeCdMs() - elapsed);
    }

    /** Latest B-238 dummy shop row, when the server sent one. */
    public synchronized Optional<DummyShop> dummyShop() {
        return current == null ? Optional.empty() : Optional.ofNullable(current.dummyShop());
    }

    /** True when the strict v2 dummy quote guard passes against the latest snapshot. */
    public synchronized boolean isDummyPurchasable() {
        if (current == null || current.dummyShop() == null) {
            return false;
        }
        DummyShop shop = current.dummyShop();
        return shop.hasUsableEquipmentQuote(current.equipmentContractVersion())
                && shop.unlocked()
                && shop.resolveRejectReason(current.equipmentContractVersion()) == null;
    }

    /** Player-facing dummy reject reason, or {@code null} when purchasable. */
    public synchronized EquipmentRejectReason dummyRejectReason() {
        if (current == null || current.dummyShop() == null) {
            return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
        }
        return current.dummyShop().resolveRejectReason(current.equipmentContractVersion());
    }

    public synchronized long justDodgeRemainMs(long nowMs) {
        if (current == null || current.justDodgeMs() <= 0L) {
            return 0L;
        }
        long elapsed = Math.max(0L, nowMs - receivedAtMs);
        return Math.max(0L, current.justDodgeMs() - elapsed);
    }
}
