package dev.fugu.companion.client;

import dev.fugu.companion.bridge.CompanionHudContracts;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.companion.protocol.StateS2C;
import java.util.List;

/** Client-side HUD projection fed by Companion packets. */
public final class CompanionHudState {
    private static final CompanionHudState INSTANCE = new CompanionHudState();

    private final HudRendererModel model =
            new HudRendererModel(
                    CompanionHudContracts.CURRENCY_ID,
                    CompanionHudContracts.AMOUNT_CONTRACT_VERSION,
                    CompanionHudContracts.DISPLAY_METADATA_VERSION,
                    CompanionHudContracts.CURRENCY_SCALE,
                    CompanionHudContracts.STALE_AFTER_MILLIS);

    private final BalanceDeltaAnimator deltaAnimator = new BalanceDeltaAnimator();

    private volatile boolean moneyEnabled = true;
    private volatile boolean performanceDisplayEnabled = true;
    private volatile boolean combatStatsEnabled = true;
    private volatile String combatStatsLine = "";
    private volatile long combatStatsAtMillis = -1L;
    private volatile String lastDamageLine = "";
    private volatile long lastDamageAtMillis = -1L;
    private volatile String equipPanelText = "";
    private volatile String clientUpdateNotice = "";
    private volatile String slotOddsText = "";
    private volatile Runnable chatSoundListener;

    private CompanionHudState() {}

    public static CompanionHudState get() {
        return INSTANCE;
    }

    public void setChatSoundListener(Runnable listener) {
        this.chatSoundListener = listener;
    }

    public void onStateBytes(byte[] bytes) {
        StateS2C state = StateS2C.decode(bytes);
        long now = System.currentTimeMillis();
        Long previous = model.balanceMinor().orElse(null);
        if (!model.onState(state, now)) {
            return;
        }
        long current = model.balanceMinor().orElse(state.balanceMinor());
        if (previous != null && previous != current) {
            deltaAnimator.onDelta(
                    current - previous, CompanionHudContracts.CURRENCY_SCALE, now);
        }
    }

    public void reset() {
        model.reset();
        deltaAnimator.reset();
        combatStatsLine = "";
        combatStatsAtMillis = -1L;
        combatStatsEnabled = true;
        lastDamageLine = "";
        lastDamageAtMillis = -1L;
        equipPanelText = "";
        slotOddsText = "";
    }

    public void onNoticeBytes(byte[] bytes) {
        NoticeS2C notice = NoticeS2C.decode(bytes);
        long now = System.currentTimeMillis();
        if (ChatSoundCue.shouldPlay(notice)) {
            Runnable listener = this.chatSoundListener;
            if (listener != null) {
                listener.run();
            }
            return;
        }
        if ("balance_delta".equals(notice.noticeType()) && notice.deltaMinor().isPresent()) {
            // Absolute StateS2C snapshots already drive the float; skip to avoid double popups.
            return;
        }
        if ("hud_money_toggle".equals(notice.noticeType())) {
            setMoneyEnabled(!moneyEnabled);
            return;
        }
        if ("hud_stats_toggle".equals(notice.noticeType())) {
            combatStatsEnabled = !combatStatsEnabled;
            return;
        }
        if ("combat_stats".equals(notice.noticeType())) {
            combatStatsLine = notice.message() == null ? "" : notice.message();
            combatStatsAtMillis = now;
            return;
        }
        if ("balance_abs".equals(notice.noticeType())) {
            applyBalanceAbs(notice.message(), now);
            return;
        }
        if ("damage_dealt".equals(notice.noticeType())) {
            lastDamageLine = notice.message() == null ? "" : notice.message();
            lastDamageAtMillis = now;
            return;
        }
        if ("equip_enchants".equals(notice.noticeType())) {
            equipPanelText = notice.message() == null ? "" : notice.message();
            return;
        }
        if ("slot_odds".equals(notice.noticeType())) {
            slotOddsText = notice.message() == null ? "" : notice.message();
            return;
        }
        if ("hud_perf_toggle".equals(notice.noticeType())) {
            setPerformanceDisplayEnabled(!performanceDisplayEnabled);
        }
    }

    public void tick() {
        long now = System.currentTimeMillis();
        model.tick(now);
        deltaAnimator.tick(now, CompanionHudContracts.CURRENCY_SCALE);
    }

    public HudRendererModel model() {
        return model;
    }

    public List<BalanceDeltaAnimator.Line> deltaLines() {
        return deltaAnimator.visibleLines(System.currentTimeMillis());
    }

    public boolean isMoneyEnabled() {
        return moneyEnabled;
    }

    public boolean hasMoneyAmount() {
        return model.balanceMinor().isPresent() && !"--".equals(model.balanceText());
    }

    private void applyBalanceAbs(String message, long nowMillis) {
        if (message == null || message.isBlank()) {
            return;
        }
        try {
            model.refreshBalance(Long.parseLong(message.trim()), nowMillis);
        } catch (NumberFormatException ignored) {
            // keep last yen if a bad packet arrives
        }
    }

    public void setMoneyEnabled(boolean moneyEnabled) {
        this.moneyEnabled = moneyEnabled;
    }

    public boolean isPerformanceDisplayEnabled() {
        return performanceDisplayEnabled;
    }

    public void setPerformanceDisplayEnabled(boolean performanceDisplayEnabled) {
        this.performanceDisplayEnabled = performanceDisplayEnabled;
    }

    public boolean isCombatStatsEnabled() {
        return combatStatsEnabled;
    }

    public String combatStatsLine(long nowMillis) {
        if (!combatStatsEnabled || combatStatsLine.isEmpty()) {
            return "";
        }
        if (combatStatsAtMillis < 0
                || nowMillis - combatStatsAtMillis > CompanionHudContracts.STALE_AFTER_MILLIS) {
            return "";
        }
        return combatStatsLine;
    }

    public String lastDamagePopup(long nowMillis) {
        if (lastDamageLine.isEmpty() || lastDamageAtMillis < 0) {
            return "";
        }
        if (nowMillis - lastDamageAtMillis > CompanionHudContracts.DAMAGE_POP_MILLIS) {
            return "";
        }
        return lastDamageLine;
    }

    public List<String> slotOddsLines() {
        if (slotOddsText == null || slotOddsText.isEmpty()) {
            return List.of();
        }
        return List.of(slotOddsText.split("\n", -1));
    }

    public void clearEquipPanel() {
        equipPanelText = "";
    }

    public List<String> equipPanelLines() {
        if (equipPanelText == null || equipPanelText.isEmpty()) {
            return List.of();
        }
        return List.of(equipPanelText.split("\n", -1));
    }

    public String clientUpdateNotice() {
        return clientUpdateNotice == null ? "" : clientUpdateNotice;
    }

    public void setClientUpdateNotice(String clientUpdateNotice) {
        this.clientUpdateNotice = clientUpdateNotice == null ? "" : clientUpdateNotice;
    }
}
