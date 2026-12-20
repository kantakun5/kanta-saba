package dev.fugu.companion.fabric.client;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;

/**
 * B-296 Wave 1 common live-HUD gate: a live HUD may draw only when no screen is open, the
 * vanilla HUD is not hidden (F1), no CombatStudio cut-in is hiding other HUDs, and no external
 * editor suppression is active.
 *
 * <p>The probe counters only record gate decisions made at each live HUD entrance (the
 * probe-aware overloads below). They are <em>not</em> proof that anything was actually drawn,
 * sounded, or received input — drawing/sound/input must be observed separately (screenshots,
 * state reads, real input) during verification.
 */
public final class FuguHudGate {
    // Live HUD probe IDs (Identifier paths of the 15 registered HUD elements).
    public static final String ID_MONEY = "money_hud";
    public static final String ID_SLOT_ODDS = "slot_odds_hud";
    public static final String ID_COMBAT = "combat_hud";
    public static final String ID_LIFE = "life_hud";
    public static final String ID_RAID = "raid_hud";
    public static final String ID_ASHVALD_BOSS = "ashvald_boss_hud";
    public static final String ID_MARKET_NEWS_TOAST = "market_news_toast";
    public static final String ID_ONBOARDING_MINI = "onboarding_mini_hud";
    public static final String ID_ONBOARDING_TOAST = "onboarding_toast";
    public static final String ID_PET_STATUS = "pet_status_hud";
    public static final String ID_PET_PETTING = "pet_petting_gauge";
    public static final String ID_COMBAT_STUDIO = "combat_studio";
    public static final String ID_JUKEBOX = "jukebox_now_playing";
    public static final String ID_MINIMAP = "minimap_hud";
    public static final String ID_MAP_NAV = "map_nav_hud";

    /** Allowed/blocked gate-decision counts for one HUD ID (probe only; not a draw proof). */
    public record ProbeCounts(long allowed, long blocked) {}

    private static volatile boolean probeEnabled;
    private static final Map<String, long[]> PROBES = new LinkedHashMap<>();

    private FuguHudGate() {}

    /** Pure decision; unit-testable without Minecraft. True only when every input is false. */
    public static boolean allowLiveHud(
            boolean screenOpen, boolean hudHidden, boolean cutinHiding, boolean externalSuppressed) {
        return !screenOpen && !hudHidden && !cutinHiding && !externalSuppressed;
    }

    /** Null-safe client wrapper. A missing client/gui/hud fails closed (blocked). */
    public static boolean allowLiveHud(Minecraft client, boolean cutinHiding, boolean externalSuppressed) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return false;
        }
        return allowLiveHud(
                client.gui.screen() != null, client.gui.hud.isHidden(), cutinHiding, externalSuppressed);
    }

    /**
     * Probe-aware pure overload: the single choke point for per-HUD gate counting. Call only
     * from a live HUD entrance — never from preview/{@code renderAt} paths.
     */
    public static boolean allowLiveHud(
            String hudId,
            boolean screenOpen,
            boolean hudHidden,
            boolean cutinHiding,
            boolean externalSuppressed) {
        boolean allowed = allowLiveHud(screenOpen, hudHidden, cutinHiding, externalSuppressed);
        recordProbe(hudId, allowed);
        return allowed;
    }

    /** Probe-aware client wrapper used at live HUD entrances. */
    public static boolean allowLiveHud(
            String hudId, Minecraft client, boolean cutinHiding, boolean externalSuppressed) {
        boolean allowed = allowLiveHud(client, cutinHiding, externalSuppressed);
        recordProbe(hudId, allowed);
        return allowed;
    }

    /**
     * Dedicated CombatStudio branch (cut-in subject): {@code CombatStudioOverlay} itself stops
     * only when the vanilla HUD is hidden (F1). It is not stopped by its own cut-in state and
     * must not be folded into {@link #allowLiveHud} screen/cutin terms, so an open screen does
     * not stop the studio cut-in/badge (existing behaviour, contract §12.4 / §13.2). The probe
     * is recorded by the caller after its content-empty check.
     */
    public static boolean studioAllowLiveHud(Minecraft client) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return false;
        }
        return !client.gui.hud.isHidden();
    }

    /** Probe-aware dedicated studio branch; call after the content-empty check only. */
    public static boolean studioAllowLiveHud(String hudId, Minecraft client) {
        boolean allowed = studioAllowLiveHud(client);
        recordProbe(hudId, allowed);
        return allowed;
    }

    // ------------------------------------------------------------------ test probe (default OFF)

    public static void setProbeEnabledForTest(boolean enabled) {
        probeEnabled = enabled;
        if (!enabled) {
            resetProbesForTest();
        }
    }

    public static boolean isProbeEnabledForTest() {
        return probeEnabled;
    }

    public static void resetProbesForTest() {
        synchronized (PROBES) {
            PROBES.clear();
        }
    }

    /** Immutable copy of the current counts; empty while the probe is disabled. */
    public static Map<String, ProbeCounts> snapshotProbesForTest() {
        synchronized (PROBES) {
            Map<String, ProbeCounts> out = new LinkedHashMap<>();
            for (Map.Entry<String, long[]> entry : PROBES.entrySet()) {
                long[] counts = entry.getValue();
                out.put(entry.getKey(), new ProbeCounts(counts[0], counts[1]));
            }
            return Map.copyOf(out);
        }
    }

    public static long allowedCountForTest(String hudId) {
        synchronized (PROBES) {
            long[] counts = hudId == null ? null : PROBES.get(hudId);
            return counts == null ? 0L : counts[0];
        }
    }

    public static long blockedCountForTest(String hudId) {
        synchronized (PROBES) {
            long[] counts = hudId == null ? null : PROBES.get(hudId);
            return counts == null ? 0L : counts[1];
        }
    }

    private static void recordProbe(String hudId, boolean allowed) {
        if (!probeEnabled || hudId == null || hudId.isEmpty()) {
            return;
        }
        synchronized (PROBES) {
            long[] counts = PROBES.computeIfAbsent(hudId, key -> new long[2]);
            counts[allowed ? 0 : 1]++;
        }
    }
}
