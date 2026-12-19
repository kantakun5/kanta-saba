package dev.fugu.companion.fabric.client.life;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.life.LifeHudClientState;
import dev.fugu.companion.client.life.LifeScreenModel;
import dev.fugu.companion.client.life.LifeVfxPreviewState;
import dev.fugu.companion.client.life.LifeVfxPreviewState.SonarPointView;
import dev.fugu.companion.client.life.LifeVfxPreviewState.WandCellView;
import dev.fugu.life.core.LifeConsentClientState;
import dev.fugu.life.core.LifeHudSyncState;
import dev.fugu.life.core.LifePayoutCalculator;
import dev.fugu.life.core.LifeStatePageAssembler;
import dev.fugu.life.core.LifeVfxSyncState;
import dev.fugu.life.core.LifeWireCodec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Fabric-side singleton holding the four {@code fugu-life-core} receive state machines
 * (page assembler / HUD sync / VFX sync / consent) plus the Lane 1 display states
 * ({@link LifeHudClientState} / {@link LifeVfxPreviewState}) and the current
 * {@link LifeScreenModel}. Pure Java (no Minecraft types) so unit tests can feed
 * encoded frames directly.
 *
 * <p>Generation handling: before feeding a frame, the owning state machine is
 * confirmed through {@code onWorldChanged(sessionGen, worldId, worldTransitionGen)}.
 * Page/HUD/consent use a stable derived non-null UUID (those machines only test
 * {@code activeWorldId != null}); VFX uses the message {@code worldId} (its machine
 * compares equality). Disconnect recreates every machine; a level change does the
 * same and additionally barriers the previous generation (see
 * {@link #clearForLevelChange()}).
 */
public final class LifeClientState {
    private static final LifeClientState INSTANCE = new LifeClientState();

    public static LifeClientState get() {
        return INSTANCE;
    }

    private LifeStatePageAssembler pageAssembler = new LifeStatePageAssembler();
    private LifeHudSyncState hudSync = new LifeHudSyncState();
    private LifeVfxSyncState vfxSync = new LifeVfxSyncState();
    private LifeConsentClientState consent = new LifeConsentClientState();
    private LifeHudClientState hudClient = new LifeHudClientState();
    private LifeVfxPreviewState vfxPreview = new LifeVfxPreviewState();

    private LifeScreenModel screenModel = LifeScreenModel.EMPTY;
    private LifeWireCodec.ActionResult lastActionResult;
    private long lastActionLatestVersion;

    // Screen visibility lifecycle (separate from the assembler's SYNCED display flag):
    // noteScreenOpened/Closed are driven by FuguLifeScreen onClose/removed and by the
    // networking open path; screenOpenRequestPending is the explicit reopen signal
    // consumed by LifeClientNetworking after a STATE_PAGE adoption/valid resend or an
    // actionable CONSENT_PROMPT (never by ACTION_RESULT/CONSENT_STATUS late frames).
    private boolean screenVisible;
    private boolean screenManuallyClosed;
    private boolean screenOpenRequestPending;
    private boolean hasAdoptedPage;
    // Whether the life screen was first opened from the hub menu. Networking retains
    // only this fact (no Screen instance): a reopen with no active screen then gets a
    // fresh HubMenuScreen parent instead of losing the hub return path. Cleared with
    // every lifecycle reset / page-generation change below.
    private boolean screenOpenedFromHub;

    // Stale-generation barrier armed by clearForLevelChange: the known-generation
    // triples below are zeroed, but frames at or below the barrier generation are
    // rejected until a strictly newer generation first confirms each machine. Without
    // this barrier a delayed old-world frame would be adopted as the first frame of
    // the next world (the ensure*World helpers confirm a machine from the frame
    // itself). Disconnect reset() clears the barrier (new connection, new session).
    private long staleBarrierPageSession;
    private long staleBarrierPageWorld;
    private long staleBarrierHudSession;
    private long staleBarrierHudWorld;
    private long staleBarrierConsentSession;
    private long staleBarrierConsentWorld;
    private long staleBarrierVfxSession;
    private long staleBarrierVfxWorld;
    private boolean awaitingNextPageGeneration;
    private boolean awaitingNextHudGeneration;
    private boolean awaitingNextConsentGeneration;
    private boolean awaitingNextVfxGeneration;

    // Locally sent consent responses (beneficiary side): CONSENT_STATUS is
    // caster-only, so the beneficiary's consent bar would stay PENDING after an
    // approval unless the matching ACTION_RESULT is reflected locally here by
    // requestId. Cleared with every consent generation change / reset.
    private final Map<String, String> pendingConsentResponseByRequestId = new HashMap<>();
    private final Set<String> locallyResolvedConsentIds = new LinkedHashSet<>();
    private static final Set<String> TERMINAL_CONSENT_REASON_CODES =
            Set.of(
                    "CONSENT_EXPIRED",
                    "CONSENT_NOT_PENDING",
                    "CONSENT_NOT_FOUND",
                    "STALE_CONSENT_OR_EPOCH",
                    "CONSENT_ALREADY_TERMINAL",
                    "CONSENT_DENIED",
                    "CONSENT_REVOKED",
                    "CONSENT_REVOKED_STOPPED");

    private final Map<Integer, LifeWireCodec.JobProgressRow> jobRowsById = new HashMap<>();
    private final Map<Integer, LifeWireCodec.QuestRow> questRowsBySlot = new HashMap<>();
    private LifeWireCodec.QuestBonusStatus questBonus;

    // Per-machine confirmed (sessionGen, worldTransitionGen, worldId) triples.
    private long pageKnownSession;
    private long pageKnownWorld;
    private UUID pageKnownWorldId;
    private long hudKnownSession;
    private long hudKnownWorld;
    private UUID hudKnownWorldId;
    private long consentKnownSession;
    private long consentKnownWorld;
    private UUID consentKnownWorldId;
    private long vfxKnownSession;
    private long vfxKnownWorld;
    private UUID vfxKnownWorldId;

    private LifeClientState() {}

    /** Stable non-null world id for the page/HUD/consent machines (null-check only). */
    static UUID fallbackWorldId(long sessionGen, long worldTransitionGen) {
        return new UUID(0x4C494645_00000000L ^ sessionGen, worldTransitionGen);
    }

    public static long monoMsNow() {
        return System.nanoTime() / 1_000_000L;
    }

    // ---------- world confirmation ----------

    private static boolean isStale(long sessionGen, long worldGen, long knownSession, long knownWorld) {
        return sessionGen < knownSession
                || (sessionGen == knownSession && worldGen < knownWorld);
    }

    private void ensurePageWorld(long sessionGen, long worldGen) {
        if (isStale(sessionGen, worldGen, pageKnownSession, pageKnownWorld)) {
            return;
        }
        UUID worldId = fallbackWorldId(sessionGen, worldGen);
        if (sessionGen == pageKnownSession
                && worldGen == pageKnownWorld
                && worldId.equals(pageKnownWorldId)) {
            return;
        }
        pageAssembler.onWorldChanged(sessionGen, worldId, worldGen);
        pageKnownSession = sessionGen;
        pageKnownWorld = worldGen;
        pageKnownWorldId = worldId;
        awaitingNextPageGeneration = false;
    }

    private void ensureHudWorld(long sessionGen, long worldGen) {
        if (isStale(sessionGen, worldGen, hudKnownSession, hudKnownWorld)) {
            return;
        }
        UUID worldId = fallbackWorldId(sessionGen, worldGen);
        if (sessionGen == hudKnownSession
                && worldGen == hudKnownWorld
                && worldId.equals(hudKnownWorldId)) {
            return;
        }
        hudSync.onWorldChanged(sessionGen, worldId, worldGen);
        hudKnownSession = sessionGen;
        hudKnownWorld = worldGen;
        hudKnownWorldId = worldId;
        awaitingNextHudGeneration = false;
    }

    private void ensureConsentWorld(long sessionGen, long worldGen) {
        if (isStale(sessionGen, worldGen, consentKnownSession, consentKnownWorld)) {
            return;
        }
        UUID worldId = fallbackWorldId(sessionGen, worldGen);
        if (sessionGen == consentKnownSession
                && worldGen == consentKnownWorld
                && worldId.equals(consentKnownWorldId)) {
            return;
        }
        // Consent generation changed: locally-resolved bookkeeping belongs to the
        // old generation (its active entries are dropped by the machine below).
        pendingConsentResponseByRequestId.clear();
        locallyResolvedConsentIds.clear();
        consent.onWorldChanged(sessionGen, worldId, worldGen);
        consentKnownSession = sessionGen;
        consentKnownWorld = worldGen;
        consentKnownWorldId = worldId;
        awaitingNextConsentGeneration = false;
    }

    private void ensureVfxWorld(long sessionGen, long worldGen, UUID worldId) {
        if (isStale(sessionGen, worldGen, vfxKnownSession, vfxKnownWorld)) {
            return;
        }
        UUID effective = worldId != null ? worldId : fallbackWorldId(sessionGen, worldGen);
        if (sessionGen == vfxKnownSession
                && worldGen == vfxKnownWorld
                && effective.equals(vfxKnownWorldId)) {
            return;
        }
        vfxSync.onWorldChanged(sessionGen, effective, worldGen);
        vfxKnownSession = sessionGen;
        vfxKnownWorld = worldGen;
        vfxKnownWorldId = effective;
        awaitingNextVfxGeneration = false;
    }

    /**
     * External world confirmation (join / level change with known generations).
     * Confirms every machine with the given world id and closes transient HUD/VFX
     * display data; stale generations are ignored by the machines themselves.
     */
    public synchronized void onWorldChanged(long sessionGen, UUID worldId, long worldGen) {
        UUID effective = worldId != null ? worldId : fallbackWorldId(sessionGen, worldGen);
        boolean pageGenerationChanged =
                sessionGen != pageKnownSession
                        || worldGen != pageKnownWorld
                        || awaitingNextPageGeneration;
        boolean consentGenerationChanged =
                sessionGen != consentKnownSession
                        || worldGen != consentKnownWorld
                        || awaitingNextConsentGeneration;
        if (!isStale(sessionGen, worldGen, pageKnownSession, pageKnownWorld)
                && !isAtOrBelowBarrier(
                        awaitingNextPageGeneration, staleBarrierPageSession, staleBarrierPageWorld,
                        sessionGen, worldGen)) {
            pageAssembler.onWorldChanged(sessionGen, effective, worldGen);
            pageKnownSession = sessionGen;
            pageKnownWorld = worldGen;
            pageKnownWorldId = effective;
            awaitingNextPageGeneration = false;
        }
        if (!isStale(sessionGen, worldGen, hudKnownSession, hudKnownWorld)
                && !isAtOrBelowBarrier(
                        awaitingNextHudGeneration, staleBarrierHudSession, staleBarrierHudWorld,
                        sessionGen, worldGen)) {
            hudSync.onWorldChanged(sessionGen, effective, worldGen);
            hudKnownSession = sessionGen;
            hudKnownWorld = worldGen;
            hudKnownWorldId = effective;
            awaitingNextHudGeneration = false;
        }
        if (!isStale(sessionGen, worldGen, consentKnownSession, consentKnownWorld)
                && !isAtOrBelowBarrier(
                        awaitingNextConsentGeneration,
                        staleBarrierConsentSession,
                        staleBarrierConsentWorld,
                        sessionGen,
                        worldGen)) {
            if (consentGenerationChanged) {
                pendingConsentResponseByRequestId.clear();
                locallyResolvedConsentIds.clear();
            }
            consent.onWorldChanged(sessionGen, effective, worldGen);
            consentKnownSession = sessionGen;
            consentKnownWorld = worldGen;
            consentKnownWorldId = effective;
            awaitingNextConsentGeneration = false;
        }
        if (!isStale(sessionGen, worldGen, vfxKnownSession, vfxKnownWorld)
                && !isAtOrBelowBarrier(
                        awaitingNextVfxGeneration, staleBarrierVfxSession, staleBarrierVfxWorld,
                        sessionGen, worldGen)) {
            vfxSync.onWorldChanged(sessionGen, effective, worldGen);
            vfxKnownSession = sessionGen;
            vfxKnownWorld = worldGen;
            vfxKnownWorldId = effective;
            awaitingNextVfxGeneration = false;
        }
        hudClient.clear();
        vfxPreview.clearAll();
        if (pageGenerationChanged) {
            lastActionResult = null;
            lastActionLatestVersion = 0L;
            screenVisible = false;
            screenManuallyClosed = false;
            screenOpenRequestPending = false;
            screenOpenedFromHub = false;
        }
        rebuildScreenModelFromAssembler();
    }

    private static boolean isAtOrBelowBarrier(
            boolean awaiting,
            long barrierSession,
            long barrierWorld,
            long sessionGen,
            long worldGen) {
        return awaiting
                && (sessionGen < barrierSession
                        || (sessionGen == barrierSession && worldGen <= barrierWorld));
    }

    /**
     * Client level change (no generations known): full lifecycle reset equivalent to a
     * disconnect reset — every receive machine and both display states are recreated,
     * {@code screenModel}/{@code lastActionResult}/job+quest rows are dropped, the known
     * generation triples are zeroed, and the screen-visible/manual-close/open-request
     * flags are cleared. Manual-close suppression therefore does <em>not</em> carry into
     * the next world: a close in the old world neither blocks the first adopted page of
     * the new world nor counts as a manual close there. The previous generation is kept
     * only as a stale barrier (see the barrier fields): frames at or below it are
     * rejected until a strictly newer generation confirms each machine, so delayed
     * old-world STATE_PAGE/ACTION_RESULT/CONSENT/HUD/VFX frames cannot be adopted in the
     * next world.
     */
    public synchronized void clearForLevelChange() {
        recreateMachines(true);
    }

    /** Full reset for disconnect: every machine is recreated and display data dropped. */
    public synchronized void reset() {
        recreateMachines(false);
    }

    private void recreateMachines(boolean retainStaleBarrier) {
        long barrierPageSession = retainStaleBarrier ? pageKnownSession : 0L;
        long barrierPageWorld = retainStaleBarrier ? pageKnownWorld : 0L;
        long barrierHudSession = retainStaleBarrier ? hudKnownSession : 0L;
        long barrierHudWorld = retainStaleBarrier ? hudKnownWorld : 0L;
        long barrierConsentSession = retainStaleBarrier ? consentKnownSession : 0L;
        long barrierConsentWorld = retainStaleBarrier ? consentKnownWorld : 0L;
        long barrierVfxSession = retainStaleBarrier ? vfxKnownSession : 0L;
        long barrierVfxWorld = retainStaleBarrier ? vfxKnownWorld : 0L;

        pageAssembler = new LifeStatePageAssembler();
        hudSync = new LifeHudSyncState();
        vfxSync = new LifeVfxSyncState();
        consent = new LifeConsentClientState();
        hudClient = new LifeHudClientState();
        vfxPreview = new LifeVfxPreviewState();
        screenModel = LifeScreenModel.EMPTY;
        lastActionResult = null;
        lastActionLatestVersion = 0L;
        jobRowsById.clear();
        questRowsBySlot.clear();
        questBonus = null;
        pendingConsentResponseByRequestId.clear();
        locallyResolvedConsentIds.clear();
        hasAdoptedPage = false;
        screenVisible = false;
        screenManuallyClosed = false;
        screenOpenRequestPending = false;
        screenOpenedFromHub = false;
        pageKnownSession = 0L;
        pageKnownWorld = 0L;
        pageKnownWorldId = null;
        hudKnownSession = 0L;
        hudKnownWorld = 0L;
        hudKnownWorldId = null;
        consentKnownSession = 0L;
        consentKnownWorld = 0L;
        consentKnownWorldId = null;
        vfxKnownSession = 0L;
        vfxKnownWorld = 0L;
        vfxKnownWorldId = null;

        staleBarrierPageSession = barrierPageSession;
        staleBarrierPageWorld = barrierPageWorld;
        staleBarrierHudSession = barrierHudSession;
        staleBarrierHudWorld = barrierHudWorld;
        staleBarrierConsentSession = barrierConsentSession;
        staleBarrierConsentWorld = barrierConsentWorld;
        staleBarrierVfxSession = barrierVfxSession;
        staleBarrierVfxWorld = barrierVfxWorld;
        awaitingNextPageGeneration = barrierPageSession >= 1L;
        awaitingNextHudGeneration = barrierHudSession >= 1L;
        awaitingNextConsentGeneration = barrierConsentSession >= 1L;
        awaitingNextVfxGeneration = barrierVfxSession >= 1L;
    }

    // ---------- screen visibility lifecycle ----------

    /** The life screen became the active screen (init/open path). */
    public synchronized void noteScreenOpened() {
        screenVisible = true;
        screenManuallyClosed = false;
        screenOpenRequestPending = false;
    }

    /**
     * The player closed the life screen (ESC / back / direct-command close). Lowers the
     * visible flag and cancels any pending open request; the adopted page model is kept
     * so a later valid {@code STATE_PAGE} resend of the current generation can reopen
     * the screen showing it. Consent entries likewise stay in the consent machine (the
     * consent bar is part of the closed screen, so it disappears with it and reappears
     * on reopen).
     */
    public synchronized void noteScreenClosed() {
        screenVisible = false;
        screenManuallyClosed = true;
        screenOpenRequestPending = false;
    }

    /** The screen instance was removed/replaced without a manual close (disconnect etc.). */
    public synchronized void noteScreenRemoved() {
        screenVisible = false;
        screenOpenRequestPending = false;
    }

    public synchronized boolean isScreenVisible() {
        return screenVisible;
    }

    public synchronized boolean wasScreenManuallyClosed() {
        return screenManuallyClosed;
    }

    /**
     * Records whether the screen now being opened was reached from the hub menu.
     * Networking passes the active hub screen itself as the new life screen's
     * parent on that path, and consults this flag on a later reopen with no active
     * screen so a fresh hub parent can be supplied then too.
     */
    public synchronized void noteScreenOpenedFromHub(boolean fromHub) {
        screenOpenedFromHub = fromHub;
    }

    public synchronized boolean wasScreenOpenedFromHub() {
        return screenOpenedFromHub;
    }

    public synchronized boolean hasScreenOpenRequest() {
        return screenOpenRequestPending;
    }

    /** Consumes (and returns) the pending explicit screen-open request, if any. */
    public synchronized boolean consumeScreenOpenRequest() {
        boolean pending = screenOpenRequestPending;
        screenOpenRequestPending = false;
        return pending;
    }

    /** Alias of {@link #reset()} matching other client states' {@code clear()}. */
    public synchronized void clear() {
        reset();
    }

    // ---------- locally resolved consent (beneficiary side) ----------

    /**
     * Records a locally sent FLK1 consent response so the matching
     * {@code ACTION_RESULT} can resolve the consent bar locally: on the
     * beneficiary client no {@code CONSENT_STATUS} arrives for its own response
     * (status frames are caster-only), so without this the bar would stay
     * PENDING with approve/deny buttons after an approval. Null/blank ids are
     * ignored; callers must only call this after a successful send.
     */
    public synchronized void noteConsentResponseSent(String requestId, String consentId) {
        if (requestId == null || requestId.isBlank() || consentId == null || consentId.isBlank()) {
            return;
        }
        pendingConsentResponseByRequestId.put(requestId, consentId);
    }

    /** Whether {@code consentId} was resolved by a locally sent consent response. */
    public synchronized boolean isConsentLocallyResolved(String consentId) {
        return consentId != null && !consentId.isBlank() && locallyResolvedConsentIds.contains(consentId);
    }

    /**
     * Reflects an accepted {@code ACTION_RESULT} for a locally sent consent
     * response: {@code CONFIRMED} (outcome 1) and terminal consent reason codes
     * mark the consent locally resolved (and drop any other pending request for
     * the same consent); transient errors (e.g. {@code CLOCK_REGRESSION_BLOCKED},
     * {@code INTERNAL_ERROR}) only drop the pending entry without resolving, so
     * the player can retry. Caller holds the monitor ({@link #handleMessage}).
     */
    private void resolveConsentResponse(LifeWireCodec.ActionResult result) {
        String requestId = result.requestId();
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        String consentId = pendingConsentResponseByRequestId.remove(requestId);
        if (consentId == null) {
            return;
        }
        String reasonCode = result.reasonCode();
        boolean terminal =
                reasonCode != null && TERMINAL_CONSENT_REASON_CODES.contains(reasonCode);
        if (result.outcome() == 1 || terminal) {
            locallyResolvedConsentIds.add(consentId);
            pendingConsentResponseByRequestId.values().removeIf(consentId::equals);
        }
    }

    // ---------- frame intake ----------

    /** Decodes one wire frame and feeds it to the owning machine. */
    public synchronized boolean handleBytes(byte[] frame, long nowMonoMs) {
        if (frame == null) {
            return false;
        }
        LifeWireCodec.WireMessage message = LifeWireCodec.decode(frame);
        return handleMessage(message, nowMonoMs);
    }

    public synchronized boolean handleBytes(byte[] frame) {
        return handleBytes(frame, monoMsNow());
    }

    /** Feeds one decoded message; returns whether the owning machine applied it. */
    public synchronized boolean handleMessage(LifeWireCodec.WireMessage message, long nowMonoMs) {
        if (message == null) {
            return false;
        }
        if (message instanceof LifeWireCodec.StatePage page) {
            if (isAtOrBelowBarrier(
                    awaitingNextPageGeneration,
                    staleBarrierPageSession,
                    staleBarrierPageWorld,
                    page.sessionGen(),
                    page.worldTransitionGen())) {
                return false;
            }
            ensurePageWorld(page.sessionGen(), page.worldTransitionGen());
            boolean adopted = pageAssembler.onStatePage(page, nowMonoMs);
            if (adopted) {
                rebuildScreenModelFromAssembler();
                // Explicit open/update trigger: a newly adopted page of the current
                // generation may open (or refresh) the life screen.
                screenOpenRequestPending = true;
            } else if (isCurrentGenerationResend(page)) {
                // Assembler rejects a same-version resend while SYNCED (e.g. the server
                // answering /life after the player ESC-closed the screen), but the held
                // model is current-generation and current-version, so it may reopen.
                screenOpenRequestPending = true;
            }
            return adopted;
        }
        if (message instanceof LifeWireCodec.ActionResult result) {
            if (isAtOrBelowBarrier(
                    awaitingNextPageGeneration,
                    staleBarrierPageSession,
                    staleBarrierPageWorld,
                    result.sessionGen(),
                    result.worldTransitionGen())) {
                return false;
            }
            ensurePageWorld(result.sessionGen(), result.worldTransitionGen());
            boolean accepted = pageAssembler.onActionResult(result);
            if (accepted) {
                lastActionResult = result;
                lastActionLatestVersion = Math.max(lastActionLatestVersion, result.latestVersion());
                resolveConsentResponse(result);
            }
            return accepted;
        }
        if (message instanceof LifeWireCodec.ConsentPrompt prompt) {
            if (isAtOrBelowBarrier(
                            awaitingNextPageGeneration,
                            staleBarrierPageSession,
                            staleBarrierPageWorld,
                            prompt.sessionGen(),
                            prompt.worldTransitionGen())
                    || isAtOrBelowBarrier(
                            awaitingNextConsentGeneration,
                            staleBarrierConsentSession,
                            staleBarrierConsentWorld,
                            prompt.sessionGen(),
                            prompt.worldTransitionGen())) {
                return false;
            }
            ensurePageWorld(prompt.sessionGen(), prompt.worldTransitionGen());
            pageAssembler.onConsentPrompt(prompt);
            ensureConsentWorld(prompt.sessionGen(), prompt.worldTransitionGen());
            boolean applied = consent.onConsentPrompt(prompt);
            if (applied) {
                LifeConsentClientState.TrackedConsentEntry entry =
                        consent.activeEntry(LifeConsentClientState.bindingKeyOf(prompt));
                if (entry != null && entry.consentState() == 1) {
                    // Explicit need: an actionable pending consent may open the screen
                    // so the player can approve/deny it. Late STATUS frames may not.
                    screenOpenRequestPending = true;
                }
            }
            return applied;
        }
        if (message instanceof LifeWireCodec.ConsentStatus status) {
            if (isAtOrBelowBarrier(
                            awaitingNextPageGeneration,
                            staleBarrierPageSession,
                            staleBarrierPageWorld,
                            status.sessionGen(),
                            status.worldTransitionGen())
                    || isAtOrBelowBarrier(
                            awaitingNextConsentGeneration,
                            staleBarrierConsentSession,
                            staleBarrierConsentWorld,
                            status.sessionGen(),
                            status.worldTransitionGen())) {
                return false;
            }
            ensurePageWorld(status.sessionGen(), status.worldTransitionGen());
            pageAssembler.onConsentStatus(status);
            ensureConsentWorld(status.sessionGen(), status.worldTransitionGen());
            // Never an open trigger: a late status must not steal the screen.
            return consent.onConsentStatus(status);
        }
        if (message instanceof LifeWireCodec.HudSnapshot snapshot) {
            if (isAtOrBelowBarrier(
                    awaitingNextHudGeneration,
                    staleBarrierHudSession,
                    staleBarrierHudWorld,
                    snapshot.sessionGen(),
                    snapshot.worldTransitionGen())) {
                return false;
            }
            ensureHudWorld(snapshot.sessionGen(), snapshot.worldTransitionGen());
            boolean applied = hudSync.onHudSnapshot(snapshot);
            if (applied) {
                hudClient.applySnapshot(
                        convertMains(snapshot.mains()),
                        convertCooldowns(snapshot.cooldowns(), nowMonoMs),
                        snapshot.hasPinnedQuest() ? convertPinned(snapshot.pinnedQuest()) : null,
                        convertFloats(snapshot.floats(), nowMonoMs),
                        nowMonoMs);
            } else if (!hudSync.isHudOpen()) {
                hudClient.clear();
            }
            return applied;
        }
        if (message instanceof LifeWireCodec.HudDelta delta) {
            if (isAtOrBelowBarrier(
                    awaitingNextHudGeneration,
                    staleBarrierHudSession,
                    staleBarrierHudWorld,
                    delta.sessionGen(),
                    delta.worldTransitionGen())) {
                return false;
            }
            ensureHudWorld(delta.sessionGen(), delta.worldTransitionGen());
            boolean applied = hudSync.onHudDelta(delta);
            if (applied) {
                boolean updatePinned = (delta.deltaMask() & 0x04) != 0;
                hudClient.applyDelta(
                        (delta.deltaMask() & 0x01) != 0 ? convertMains(delta.mains()) : null,
                        (delta.deltaMask() & 0x02) != 0
                                ? convertCooldowns(delta.cooldownOps(), nowMonoMs)
                                : null,
                        updatePinned,
                        updatePinned && Boolean.TRUE.equals(delta.hasPinnedQuest())
                                ? convertPinned(delta.pinnedQuest())
                                : null,
                        (delta.deltaMask() & 0x08) != 0 ? convertFloats(delta.floats(), nowMonoMs) : null,
                        nowMonoMs);
            } else if (!hudSync.isHudOpen()) {
                hudClient.clear();
            }
            return applied;
        }
        if (message instanceof LifeWireCodec.HudClear clear) {
            if (isAtOrBelowBarrier(
                    awaitingNextHudGeneration,
                    staleBarrierHudSession,
                    staleBarrierHudWorld,
                    clear.sessionGen(),
                    clear.worldTransitionGen())) {
                return false;
            }
            ensureHudWorld(clear.sessionGen(), clear.worldTransitionGen());
            boolean applied = hudSync.onHudClear(clear);
            if (applied) {
                hudClient.applyClearWire(clear.clearReason());
            } else if (!hudSync.isHudOpen()) {
                hudClient.clear();
            }
            return applied;
        }
        if (message instanceof LifeWireCodec.SonarPoints sonar) {
            if (isAtOrBelowBarrier(
                    awaitingNextVfxGeneration,
                    staleBarrierVfxSession,
                    staleBarrierVfxWorld,
                    sonar.sessionGen(),
                    sonar.worldTransitionGen())) {
                return false;
            }
            ensureVfxWorld(sonar.sessionGen(), sonar.worldTransitionGen(), sonar.worldId());
            boolean applied = vfxSync.onSonarPoints(sonar, nowMonoMs);
            syncSonarPreview(applied, sonar, nowMonoMs);
            return applied;
        }
        if (message instanceof LifeWireCodec.WandGhost wand) {
            if (isAtOrBelowBarrier(
                    awaitingNextVfxGeneration,
                    staleBarrierVfxSession,
                    staleBarrierVfxWorld,
                    wand.sessionGen(),
                    wand.worldTransitionGen())) {
                return false;
            }
            ensureVfxWorld(wand.sessionGen(), wand.worldTransitionGen(), wand.worldId());
            boolean applied = vfxSync.onWandGhost(wand, nowMonoMs);
            syncWandPreview(applied, wand, nowMonoMs);
            return applied;
        }
        if (message instanceof LifeWireCodec.VfxClear clear) {
            if (isAtOrBelowBarrier(
                    awaitingNextVfxGeneration,
                    staleBarrierVfxSession,
                    staleBarrierVfxWorld,
                    clear.sessionGen(),
                    clear.worldTransitionGen())) {
                return false;
            }
            ensureVfxWorld(clear.sessionGen(), clear.worldTransitionGen(), null);
            boolean applied = vfxSync.onVfxClear(clear, nowMonoMs);
            if (!vfxSync.sonarActive()) {
                vfxPreview.clearSonar();
            }
            if (!vfxSync.wandActive()) {
                vfxPreview.clearWand();
            }
            return applied;
        }
        // Outbound FLK1 messages are never fed back into the receive machines.
        return false;
    }

    /**
     * A {@code STATE_PAGE} the assembler rejected only because its version is already
     * applied, but which is a valid reopen trigger: same session/world generation as
     * the held page, same {@code stateVersion} as the held model, and the assembler is
     * still {@code SYNCED}. Older generations/versions, partial assemblies, and pages
     * from before a level-change reset ({@code hasAdoptedPage == false}) never qualify.
     */
    private boolean isCurrentGenerationResend(LifeWireCodec.StatePage page) {
        return hasAdoptedPage
                && page.sessionGen() == pageKnownSession
                && page.worldTransitionGen() == pageKnownWorld
                && page.stateVersion() == screenModel.stateVersion()
                && !screenModel.roster().isEmpty()
                && pageAssembler.isDisplayOpen();
    }

    private void syncSonarPreview(boolean applied, LifeWireCodec.SonarPoints sonar, long nowMonoMs) {
        if (applied) {
            List<SonarPointView> points = new ArrayList<>();
            for (LifeWireCodec.SonarPoint point : sonar.points()) {
                points.add(SonarPointView.of(point.x(), point.y(), point.z(), point.sonarTier()));
            }
            vfxPreview.setSonarPoints(points, sonar.ttlMs(), nowMonoMs);
        } else if (!vfxSync.sonarActive()) {
            vfxPreview.clearSonar();
        }
    }

    private void syncWandPreview(boolean applied, LifeWireCodec.WandGhost wand, long nowMonoMs) {
        if (applied) {
            List<WandCellView> cells = new ArrayList<>();
            for (LifeWireCodec.WandCell cell : wand.cells()) {
                cells.add(WandCellView.of(cell.x(), cell.y(), cell.z(), cell.wandCellStatus()));
            }
            vfxPreview.setWandGhost(cells, wand.wandMode(), wand.ttlMs(), nowMonoMs);
        } else if (!vfxSync.wandActive()) {
            vfxPreview.clearWand();
        }
    }

    private static List<LifeHudClientState.MainJobView> convertMains(
            List<LifeWireCodec.MainJobEntry> mains) {
        if (mains == null) {
            return null;
        }
        List<LifeHudClientState.MainJobView> out = new ArrayList<>(mains.size());
        for (LifeWireCodec.MainJobEntry main : mains) {
            out.add(new LifeHudClientState.MainJobView(
                    main.jobId(), main.level(), main.xpInLevel(), main.xpToNext()));
        }
        return out;
    }

    private static List<LifeHudClientState.CooldownView> convertCooldowns(
            List<LifeWireCodec.CooldownEntry> cooldowns, long nowMonoMs) {
        if (cooldowns == null) {
            return null;
        }
        List<LifeHudClientState.CooldownView> out = new ArrayList<>(cooldowns.size());
        for (LifeWireCodec.CooldownEntry cd : cooldowns) {
            out.add(LifeHudClientState.CooldownView.at(
                    cd.jobId(), cd.slot(), cd.remainingMs(), cd.totalMs(), nowMonoMs));
        }
        return out;
    }

    private static LifeHudClientState.PinnedQuestView convertPinned(LifeWireCodec.PinnedQuest pinned) {
        return pinned == null
                ? null
                : new LifeHudClientState.PinnedQuestView(
                        pinned.slot(), pinned.progress(), pinned.goal(), pinned.questStatus());
    }

    private static List<LifeHudClientState.FloatView> convertFloats(
            List<LifeWireCodec.FloatEntry> floats, long nowMonoMs) {
        if (floats == null) {
            return null;
        }
        List<LifeHudClientState.FloatView> out = new ArrayList<>(floats.size());
        for (LifeWireCodec.FloatEntry entry : floats) {
            out.add(LifeHudClientState.FloatView.at(
                    entry.floatKind(), entry.jobId(), entry.amountMinorOrXp(), nowMonoMs));
        }
        return out;
    }

    /** Tick-driven TTL expiry for page assembly, HUD floats, and VFX previews. */
    public synchronized void tick(long nowMonoMs) {
        pageAssembler.checkTimeout(nowMonoMs);
        hudClient.checkTimeout(nowMonoMs);
        vfxSync.checkTimeout(nowMonoMs);
        vfxPreview.checkTimeout(nowMonoMs);
    }

    public synchronized void tick() {
        tick(monoMsNow());
    }

    // ---------- screen model ----------

    private void rebuildScreenModelFromAssembler() {
        List<LifeWireCodec.SectionEntry> sections = pageAssembler.appliedSections();
        if (sections == null || sections.isEmpty()) {
            screenModel = LifeScreenModel.EMPTY;
            hasAdoptedPage = false;
            jobRowsById.clear();
            questRowsBySlot.clear();
            questBonus = null;
            return;
        }
        screenModel = buildScreenModel(sections, pageAssembler.appliedStateVersion());
        hasAdoptedPage = true;
    }

    /**
     * Converts adopted sections into the Lane 1 display model. Pass-through only:
     * no new balance numbers are introduced (amounts stay in minor).
     */
    private LifeScreenModel buildScreenModel(List<LifeWireCodec.SectionEntry> sections, long stateVersion) {
        LifeWireCodec.ProfileHeader profile = null;
        List<Integer> mainJobIds = List.of();
        List<LifeWireCodec.JobProgressRow> jobRows = new ArrayList<>();
        LifeWireCodec.QuestList questList = null;
        LifeWireCodec.QuestBonusStatus bonus = null;
        List<LifeWireCodec.MilestoneRow> milestoneRows = new ArrayList<>();
        LifeWireCodec.SettingsAndFlags settings = null;
        LifeWireCodec.MasteryList masteryList = null;
        LifeWireCodec.WeeklyTrialList weeklyTrialList = null;
        LifeWireCodec.CodexList codexList = null;
        for (LifeWireCodec.SectionEntry entry : sections) {
            switch (entry.sectionKind()) {
                case 1 -> {
                    profile = (LifeWireCodec.ProfileHeader) entry.payload();
                    mainJobIds = profile.mainJobIds() == null ? List.of() : profile.mainJobIds();
                }
                case 2 -> jobRows.addAll(((LifeWireCodec.JobProgressList) entry.payload()).rows());
                case 3 -> questList = (LifeWireCodec.QuestList) entry.payload();
                case 4 -> bonus = (LifeWireCodec.QuestBonusStatus) entry.payload();
                case 5 -> milestoneRows.addAll(((LifeWireCodec.MilestoneList) entry.payload()).rows());
                case 6 -> settings = (LifeWireCodec.SettingsAndFlags) entry.payload();
                case 7 -> masteryList = (LifeWireCodec.MasteryList) entry.payload();
                case 8 -> weeklyTrialList = (LifeWireCodec.WeeklyTrialList) entry.payload();
                case 9 -> codexList = (LifeWireCodec.CodexList) entry.payload();
                default -> {
                    // Unknown sections cannot occur in adopted pages (codec-validated).
                }
            }
        }
        jobRowsById.clear();
        for (LifeWireCodec.JobProgressRow row : jobRows) {
            jobRowsById.put(row.jobId(), row);
        }
        questRowsBySlot.clear();
        questBonus = bonus;

        List<LifeScreenModel.LifeRosterView> roster = new ArrayList<>();
        List<LifeScreenModel.SkillSlotView> skillSlots = new ArrayList<>();
        List<LifeWireCodec.JobProgressRow> sortedJobs = new ArrayList<>(jobRows);
        sortedJobs.sort(Comparator.comparingInt(LifeWireCodec.JobProgressRow::jobId));
        for (LifeWireCodec.JobProgressRow row : sortedJobs) {
            roster.add(LifeScreenModel.LifeRosterView.of(
                    row.jobId(), row.level(), row.rankTier(), row.xpInLevel(), row.xpToNext(),
                    mainJobIds));
            skillSlots.add(LifeScreenModel.SkillSlotView.of(row.jobId(), 1, row.slot1SkillOrd(), true));
            skillSlots.add(LifeScreenModel.SkillSlotView.of(
                    row.jobId(), 2, row.slot2SkillOrd(), row.slot2Unlocked()));
        }

        List<LifeScreenModel.QuestRowView> quests = new ArrayList<>();
        String dayKey = profile == null ? "" : profile.dayKey();
        if (questList != null) {
            List<LifeWireCodec.QuestRow> sortedQuests = new ArrayList<>(questList.rows());
            sortedQuests.sort(Comparator.comparingInt(LifeWireCodec.QuestRow::slot));
            for (LifeWireCodec.QuestRow row : sortedQuests) {
                questRowsBySlot.put(row.slot(), row);
                if (dayKey.isEmpty()) {
                    dayKey = row.dayKey();
                }
                quests.add(LifeScreenModel.QuestRowView.of(
                        row.slot(), row.tier(), row.jobId(), row.templateId(), row.progress(), row.goal(),
                        row.rewardMinor(), row.rewardXp(), row.questStatus(),
                        questList.dailyRerollUsed()));
            }
        }

        LifeScreenModel.EconomyView economy =
                profile == null
                        ? LifeScreenModel.EMPTY.economy()
                        : new LifeScreenModel.EconomyView(
                                profile.dailyGrossMinor(), profile.dailyTaxMinor(), profile.taxTier(),
                                profile.freeSwitchUsedToday(), profile.hasPendingSwitch());

        List<LifeScreenModel.MilestoneRowView> milestones = new ArrayList<>();
        List<LifeWireCodec.MilestoneRow> sortedMilestones = new ArrayList<>(milestoneRows);
        sortedMilestones.sort(Comparator
                .comparingInt(LifeWireCodec.MilestoneRow::jobId)
                .thenComparingInt(LifeWireCodec.MilestoneRow::milestoneLevel));
        for (LifeWireCodec.MilestoneRow row : sortedMilestones) {
            milestones.add(LifeScreenModel.MilestoneRowView.of(
                    row.jobId(), row.milestoneLevel(), row.rewardMinor(), row.milestoneStatus()));
        }

        LifeScreenModel.SettingsFlagsView settingsView =
                settings == null
                        ? LifeScreenModel.EMPTY.settings()
                        : LifeScreenModel.SettingsFlagsView.of(
                                settings.hudEnabled(), settings.wandPreviewMode(),
                                settings.autoConsentDeny(), settings.pinnedQuestSlot(),
                                settings.featureFlagsMask());

        // B-283 sections 7/8/9 (missing on old servers -> empty/EMPTY fallback).
        List<LifeScreenModel.MasteryView> mastery = new ArrayList<>();
        if (masteryList != null && masteryList.rows() != null) {
            List<LifeWireCodec.MasteryRow> sortedMastery = new ArrayList<>(masteryList.rows());
            sortedMastery.sort(Comparator.comparingInt(LifeWireCodec.MasteryRow::jobId));
            for (LifeWireCodec.MasteryRow row : sortedMastery) {
                mastery.add(LifeScreenModel.MasteryView.of(
                        row.jobId(), row.masteryXp(), row.masteryRank(), row.proofCount()));
            }
        }

        LifeScreenModel.WeeklyTrialView weeklyTrial = LifeScreenModel.WeeklyTrialView.EMPTY;
        if (weeklyTrialList != null) {
            List<LifeScreenModel.WeeklyTrialRowView> weeklyRows = new ArrayList<>();
            if (weeklyTrialList.rows() != null) {
                List<LifeWireCodec.WeeklyTrialRow> sortedWeekly =
                        new ArrayList<>(weeklyTrialList.rows());
                sortedWeekly.sort(Comparator.comparingInt(LifeWireCodec.WeeklyTrialRow::jobId));
                for (LifeWireCodec.WeeklyTrialRow row : sortedWeekly) {
                    weeklyRows.add(LifeScreenModel.WeeklyTrialRowView.of(
                            row.jobId(), row.choice(), row.status(), row.progressXp(), row.eligible()));
                }
            }
            weeklyTrial = new LifeScreenModel.WeeklyTrialView(
                    weeklyTrialList.weekKey() == null ? "" : weeklyTrialList.weekKey(),
                    List.copyOf(weeklyRows));
        }

        List<LifeScreenModel.CodexJobView> codex = new ArrayList<>();
        if (codexList != null && codexList.rows() != null) {
            List<LifeWireCodec.CodexRow> sortedCodex = new ArrayList<>(codexList.rows());
            sortedCodex.sort(Comparator.comparingInt(LifeWireCodec.CodexRow::jobId));
            for (LifeWireCodec.CodexRow row : sortedCodex) {
                codex.add(LifeScreenModel.CodexJobView.of(row.jobId(), row.slotMask()));
            }
        }

        return new LifeScreenModel(
                List.copyOf(roster),
                List.copyOf(skillSlots),
                List.copyOf(quests),
                economy,
                List.copyOf(milestones),
                settingsView,
                dayKey == null ? "" : dayKey,
                Math.max(0L, stateVersion),
                List.copyOf(mastery),
                weeklyTrial,
                List.copyOf(codex));
    }

    // ---------- queries ----------

    public synchronized LifeScreenModel screenModel() {
        return screenModel;
    }

    public synchronized LifeHudClientState hudClient() {
        return hudClient;
    }

    public synchronized LifeVfxPreviewState vfxPreview() {
        return vfxPreview;
    }

    public synchronized LifeConsentClientState consentState() {
        return consent;
    }

    public synchronized LifeStatePageAssembler pageAssembler() {
        return pageAssembler;
    }

    public synchronized LifeHudSyncState hudSync() {
        return hudSync;
    }

    public synchronized LifeVfxSyncState vfxSync() {
        return vfxSync;
    }

    public synchronized boolean isScreenOpen() {
        return pageAssembler.isDisplayOpen();
    }

    public synchronized boolean isInputOpen() {
        return pageAssembler.isInputOpen();
    }

    public synchronized Optional<LifeWireCodec.ActionResult> lastActionResult() {
        return Optional.ofNullable(lastActionResult);
    }

    /** Latest ACTION_RESULT display text: server message when present, else reason code. */
    public synchronized String lastActionMessage() {
        if (lastActionResult == null) {
            return "";
        }
        if (lastActionResult.hasMessage()
                && lastActionResult.message() != null
                && !lastActionResult.message().isBlank()) {
            return lastActionResult.message();
        }
        return lastActionResult.reasonCode() == null ? "" : lastActionResult.reasonCode();
    }

    public synchronized Optional<LifeWireCodec.JobProgressRow> jobProgress(int jobId) {
        return Optional.ofNullable(jobRowsById.get(jobId));
    }

    public synchronized Optional<LifeWireCodec.QuestRow> questRow(int slot) {
        return Optional.ofNullable(questRowsBySlot.get(slot));
    }

    public synchronized Optional<LifeWireCodec.QuestBonusStatus> questBonus() {
        return Optional.ofNullable(questBonus);
    }

    public synchronized long pageSessionGen() {
        return pageKnownSession;
    }

    public synchronized long pageWorldTransitionGen() {
        return pageKnownWorld;
    }

    /** Server state version to send as FLK1 {@code expectedVersion}. */
    public synchronized long expectedVersion() {
        return Math.max(screenModel.stateVersion(), lastActionLatestVersion);
    }

    /**
     * Life HUD display decision: synced FLH1 snapshot held, HUD setting enabled,
     * not in combat mode, and no snapshot timeout. The legacy chip shows whenever
     * this is {@code false} in life mode.
     */
    public synchronized boolean isHudOpen(long nowMonoMs, boolean combatMode) {
        if (combatMode) {
            return false;
        }
        if (!hudSync.isHudOpen()) {
            return false;
        }
        if (!screenModel.settings().hudEnabled()) {
            return false;
        }
        return hudClient.isActive(nowMonoMs);
    }

    public synchronized boolean isHudOpen(long nowMonoMs) {
        return isHudOpen(nowMonoMs, CombatHudState.get().isCombatMode());
    }

    public synchronized boolean isHudOpen() {
        return isHudOpen(monoMsNow());
    }

    public synchronized boolean shouldShowLegacyChip(long nowMonoMs, boolean combatMode) {
        return !combatMode && !isHudOpen(nowMonoMs, combatMode);
    }

    public synchronized boolean shouldShowLegacyChip() {
        return shouldShowLegacyChip(monoMsNow(), CombatHudState.get().isCombatMode());
    }

    // ---------- FLK1 builders (pure; sending lives in LifeClientNetworking) ----------

    public static String newRequestId() {
        return UUID.randomUUID().toString();
    }

    private boolean hasPageGeneration() {
        // Requires an adopted page in the current lifecycle, not merely a confirmed
        // generation triple: after a level-change reset the known triples are zeroed
        // (and after an authoritative world confirmation alone no page is held yet).
        // Page-dependent actions (claims/toggles/switch) keep this stricter gate;
        // only the read-only recovery sync below may use a confirmed generation
        // without an adopted page.
        return hasAdoptedPage && pageKnownSession >= 1L && pageKnownWorld >= 1L;
    }

    /**
     * A page generation confirmed by the server (a received frame's
     * {@code sessionGen}/{@code worldTransitionGen} or an authoritative world
     * confirmation), regardless of whether a page has been adopted yet. After
     * {@code reset()}/{@code clearForLevelChange()} the known triples are zeroed
     * (and the stale barrier is armed), so this stays {@code false} until a
     * strictly newer generation confirms the page machine again.
     */
    private boolean hasConfirmedPageGeneration() {
        return !awaitingNextPageGeneration
                && pageKnownSession >= 1L
                && pageKnownWorld >= 1L;
    }

    public synchronized LifeWireCodec.QuestClaim buildQuestClaim(int slot) {
        LifeWireCodec.QuestRow row = questRowsBySlot.get(slot);
        if (row == null || !hasPageGeneration() || screenModel.dayKey().isEmpty()) {
            return null;
        }
        return new LifeWireCodec.QuestClaim(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(), 0L,
                screenModel.dayKey(), slot, row.questDefVersion(), row.questSlotVersion());
    }

    public synchronized LifeWireCodec.QuestReroll buildQuestReroll(int slot) {
        LifeWireCodec.QuestRow row = questRowsBySlot.get(slot);
        if (row == null || !hasPageGeneration() || screenModel.dayKey().isEmpty()) {
            return null;
        }
        return new LifeWireCodec.QuestReroll(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(), 0L,
                screenModel.dayKey(), slot, row.questDefVersion(), row.questSlotVersion(), true);
    }

    public synchronized LifeWireCodec.MilestoneClaim buildMilestoneClaim(int jobId, int milestoneLevel) {
        if (!LifePayoutCalculator.isMilestoneLevel(milestoneLevel) || !hasPageGeneration()) {
            return null;
        }
        boolean known = screenModel.milestones().stream()
                .anyMatch(m -> m.jobId() == jobId && m.milestoneLevel() == milestoneLevel);
        if (!known) {
            return null;
        }
        return new LifeWireCodec.MilestoneClaim(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(), 0L,
                jobId, milestoneLevel);
    }

    /**
     * B-283 weekly-trial action (0=deliver boss item, 1=select JOB_XP, 2=claim).
     * Mirrors the other FLK1 builders: requires an adopted page generation and
     * rejects out-of-range job/action instead of clamping (null when invalid).
     */
    public synchronized LifeWireCodec.WeeklyTrialAction buildWeeklyTrialAction(int jobId, int action) {
        if (jobId < 0 || jobId > 6 || action < 0 || action > 2 || !hasPageGeneration()) {
            return null;
        }
        return new LifeWireCodec.WeeklyTrialAction(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(), 0L,
                jobId, action);
    }

    /** settingKey 1..4 with wire value ranges mirroring the codec (null when invalid). */
    public synchronized LifeWireCodec.ToggleSetting buildToggleSetting(int settingKey, int desiredValue) {
        boolean ok =
                switch (settingKey) {
                    case 1, 3 -> desiredValue >= 0 && desiredValue <= 1;
                    case 2 -> desiredValue >= 0 && desiredValue <= 2;
                    case 4 -> desiredValue >= -1 && desiredValue <= 2;
                    default -> false;
                };
        if (!ok || !hasPageGeneration()) {
            return null;
        }
        return new LifeWireCodec.ToggleSetting(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(), 0L,
                settingKey, desiredValue);
    }

    public synchronized LifeWireCodec.AssignSkill buildAssignSkill(int jobId, int slot, int skillOrdinal) {
        LifeWireCodec.JobProgressRow row = jobRowsById.get(jobId);
        if (row == null || !hasPageGeneration()) {
            return null;
        }
        if (slot < 1 || slot > 2 || skillOrdinal < 0 || skillOrdinal > 1) {
            return null;
        }
        if (slot == 2 && !row.slot2Unlocked()) {
            return null;
        }
        return new LifeWireCodec.AssignSkill(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(), 0L,
                jobId, slot, skillOrdinal);
    }

    /** Free main-job switch (no quote); job ids are de-duplicated and sorted ascending. */
    public synchronized LifeWireCodec.SwitchMainJobs buildSwitchMainJobs(List<Integer> jobIds) {
        if (!hasPageGeneration() || screenModel.dayKey().isEmpty() || jobIds == null) {
            return null;
        }
        List<Integer> sorted = new ArrayList<>(new LinkedHashSet<>(jobIds));
        if (sorted.size() > 2) {
            return null;
        }
        for (Integer jobId : sorted) {
            if (jobId == null || jobId < 0 || jobId > 6) {
                return null;
            }
        }
        sorted.sort(Comparator.naturalOrder());
        return LifeWireCodec.SwitchMainJobs.free(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(),
                screenModel.dayKey(), sorted);
    }

    public synchronized LifeWireCodec.ConsentResponse buildConsentResponse(
            LifeConsentClientState.BindingKey key, int decision) {
        if (key == null || decision < 1 || decision > 3) {
            return null;
        }
        LifeConsentClientState.TrackedConsentEntry entry = consent.activeEntry(key);
        if (entry == null || consentKnownSession < 1L) {
            return null;
        }
        return new LifeWireCodec.ConsentResponse(
                consentKnownSession, consentKnownWorld, newRequestId(), expectedVersion(), 0L,
                entry.consentId(), entry.consentGen(), entry.effectBindingEpoch(), decision);
    }

    /**
     * Read-only recovery sync. Unlike the page-dependent FLK1 builders this only
     * needs a confirmed generation, not an adopted page: a screen opened by an
     * actionable consent prompt before any {@code STATE_PAGE} must still be able
     * to request the page ({@code expectedVersion} is then {@code 0}; the server
     * {@code handleSync} path only requires the generation to match). After a
     * disconnect/level-change reset no generation is confirmed, so this is null.
     */
    public synchronized LifeWireCodec.SyncStateRequest buildSyncStateRequest(int syncScope) {
        if (syncScope < 1 || syncScope > 3 || !hasConfirmedPageGeneration()) {
            return null;
        }
        return new LifeWireCodec.SyncStateRequest(
                pageKnownSession, pageKnownWorld, newRequestId(), expectedVersion(), 0L, syncScope);
    }

    /** Sorted snapshot of quest metadata by slot (def/slot versions for FLK sends). */
    public synchronized Map<Integer, LifeWireCodec.QuestRow> questRowsBySlot() {
        return new TreeMap<>(questRowsBySlot);
    }
}
