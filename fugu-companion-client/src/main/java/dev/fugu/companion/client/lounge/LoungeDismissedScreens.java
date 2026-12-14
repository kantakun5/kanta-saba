package dev.fugu.companion.client.lounge;

import java.util.Locale;

/**
 * Pure-Java record of the last lounge screen the player closed locally (ESC / close button /
 * forced screen switch), used by {@code LoungeNetworking} to suppress the 1-RTT delayed
 * re-popup race: after a local CLOSE, a late non-{@code "OPEN"} snapshot for the same
 * {@code (screenKind, installId)} must not auto-reopen the screen over {@code null}/container
 * screens. An explicit {@code "OPEN"} event, a different kind, or a different install is
 * always allowed through. The record is cleared on disconnect/level change and whenever the
 * matching screen actually opens.
 */
public final class LoungeDismissedScreens {
    private String dismissedKind = "";
    private String dismissedInstallId = "";

    /**
     * Pure decision for whether a CLOSE about to be sent may be recorded as a local dismissal:
     * the target install must match the currently open snapshot's install, and the CLOSE must
     * not be an old-generation one ({@code 0 < closeGeneration < stateBannerSeq}) left over
     * from a previous screen of the same table. Generation 0 (legacy CLOSE without a
     * generation) is treated as current.
     */
    public static boolean shouldRecordLocalClose(
            String targetInstallId,
            long closeGeneration,
            boolean stateOpen,
            String stateInstallId,
            long stateBannerSeq) {
        String install = targetInstallId == null ? "" : targetInstallId.trim();
        String stateInstall = stateInstallId == null ? "" : stateInstallId.trim();
        if (install.isEmpty() || !install.equals(stateInstall) || !stateOpen) {
            return false;
        }
        return !(closeGeneration > 0L && closeGeneration < stateBannerSeq);
    }

    /**
     * Records a local close only when {@link #shouldRecordLocalClose} accepts it, so a delayed
     * old-generation CLOSE (or one for another install / a closed state) cannot pollute the
     * dismissal record. Returns whether the close was recorded.
     */
    public synchronized boolean recordLocalCloseIfCurrent(
            String screenKind,
            String targetInstallId,
            long closeGeneration,
            boolean stateOpen,
            String stateInstallId,
            long stateBannerSeq) {
        if (!shouldRecordLocalClose(
                targetInstallId, closeGeneration, stateOpen, stateInstallId, stateBannerSeq)) {
            return false;
        }
        recordLocalClose(screenKind, targetInstallId);
        return true;
    }

    /** Records a locally closed screen. Empty install ids are ignored (cannot match safely). */
    public synchronized void recordLocalClose(String screenKind, String installId) {
        String kind = normalizeKind(screenKind);
        String install = installId == null ? "" : installId.trim();
        if (kind.isEmpty() || install.isEmpty()) {
            return;
        }
        this.dismissedKind = kind;
        this.dismissedInstallId = install;
    }

    /**
     * @return {@code true} when an auto-open for this snapshot must be suppressed because it is
     *     a delayed non-OPEN update of the locally closed screen
     */
    public synchronized boolean shouldSuppressAutoOpen(
            String screenKind, String installId, String eventKind) {
        if (dismissedInstallId.isEmpty() || isOpenEvent(eventKind)) {
            return false;
        }
        String install = installId == null ? "" : installId.trim();
        return dismissedKind.equals(normalizeKind(screenKind))
                && dismissedInstallId.equals(install);
    }

    /** Clears the record when it matches the screen that is opening now. */
    public synchronized void clearDismissedFor(String screenKind, String installId) {
        String install = installId == null ? "" : installId.trim();
        if (dismissedKind.equals(normalizeKind(screenKind))
                && dismissedInstallId.equals(install)) {
            clear();
        }
    }

    public synchronized void clear() {
        dismissedKind = "";
        dismissedInstallId = "";
    }

    public synchronized boolean hasDismissed() {
        return !dismissedInstallId.isEmpty();
    }

    public synchronized String dismissedKind() {
        return dismissedKind;
    }

    public synchronized String dismissedInstallId() {
        return dismissedInstallId;
    }

    static boolean isOpenEvent(String eventKind) {
        return eventKind != null && "OPEN".equals(eventKind.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * Pure roulette auto-open gate: when neither the roulette screen nor the launcher is open,
     * only an explicit {@code "OPEN"} snapshot may auto-open the roulette screen. Background
     * updates (empty event kind, bet/spin/result notifications) must never pop it open — e.g.
     * after the server auto-unseats the player for a dimension switch.
     */
    public static boolean shouldAutoOpenRoulette(String lastEventKind) {
        return lastEventKind != null && "OPEN".equalsIgnoreCase(lastEventKind.trim());
    }

    static String normalizeKind(String screenKind) {
        return screenKind == null ? "" : screenKind.trim().toUpperCase(Locale.ROOT);
    }
}
