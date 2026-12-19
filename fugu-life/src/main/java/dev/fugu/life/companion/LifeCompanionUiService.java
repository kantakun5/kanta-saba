package dev.fugu.life.companion;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import dev.fugu.api.combat.LifeRuneXpSpi;
import dev.fugu.api.life.AttributedActivityRequest;
import dev.fugu.api.life.AttributedActivityResult;
import dev.fugu.api.life.LifeActivityAcceptanceQuery;
import dev.fugu.api.life.LifeStoreGenerationQuery;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.life.activity.ActionPricingTable;
import dev.fugu.life.activity.LifeActivityService;
import dev.fugu.life.activity.LifeArchitectRules;
import dev.fugu.life.activity.LifeBlacksmithRules;
import dev.fugu.life.activity.LifeBossProcessingPricing;
import dev.fugu.life.activity.LifeContainerPricing;
import dev.fugu.life.activity.LifeFishingPricing;
import dev.fugu.life.activity.LifeHarvestRules;
import dev.fugu.life.activity.LifeActivityAcceptanceQueryImpl;
import dev.fugu.life.activity.LifeStoreGenerationQueryImpl;
import dev.fugu.life.activity.LifeMinionPricing;
import dev.fugu.life.activity.LifeMiningPricing;
import dev.fugu.life.activity.LifeMiningRules;
import dev.fugu.life.activity.LifeOtherJobsPricing;
import dev.fugu.life.activity.RegisteredSourceRegistry;
import dev.fugu.life.consent.BindingKey;
import dev.fugu.life.consent.ConsentDecision;
import dev.fugu.life.consent.ConsentIssueRequest;
import dev.fugu.life.consent.ConsentRecord;
import dev.fugu.life.consent.ConsentResponseRequest;
import dev.fugu.life.consent.ConsentService;
import dev.fugu.life.consent.ConsentStatusEvent;
import dev.fugu.life.consent.PartyMembershipSnapshot;
import dev.fugu.life.consent.SafetyRevocationStore;
import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.core.LifeMasteryCatalog;
import dev.fugu.life.core.LifePayoutCalculator;
import dev.fugu.life.core.LifeQuestDrawer;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.core.LifeXpCurve;
import dev.fugu.life.db.LifeDatabase;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.mastery.LifeMasteryRepository;
import dev.fugu.life.ledger.RequestJournalService;
import dev.fugu.life.placed.LifeContainerLotModel;
import dev.fugu.life.quest.QuestClaimService;
import dev.fugu.life.quest.QuestPayloadJson;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator;
import dev.fugu.life.skill.LifeSkillCatalog;

/**
 * Wave 3 server-side Companion UI service for Fugu Life (B-245c Lane 4a):
 * pure Java, Bukkit-independent. Owns one {@link LifeSingleWriterSqliteEngine}
 * over the sandbox SQLite file and serves FLF1/FLH1/FLV1 encodings plus FLK1
 * handling for the Companion Life UI/HUD.
 *
 * <p>Simplifications fixed for Wave 3 (all documented, no fabrication):
 * <ul>
 *   <li>Server settings ({@code hudEnabled}, {@code wandPreviewMode},
 *       {@code autoConsentDeny}, {@code pinnedQuestSlot}) are memory-only and
 *       reset to defaults on process restart; only {@code state_version}
 *       (+ journal) is persisted by TOGGLE_SETTING.</li>
 *   <li>{@code hasPendingSwitch} is always {@code false} and
 *       {@code featureFlagsMask} is {@code 0x00000000} (paid switch OFF).</li>
 *   <li>QuestBonusStatus (section 4) is omitted; MilestoneList derives only
 *       LOCKED/CLAIMABLE from job levels (no milestone-claim table exists).</li>
 *   <li>Real skill effects, quest reroll/bonus query and milestone claim stay
 *       OFF ({@code FEATURE_DISABLED}); paid main switch is
 *       {@code FEATURE_DISABLED_PAID_SWITCH}. Quest claim is real since B-245b
 *       Slice 1 (production catalog v1, no fixture required).</li>
 *   <li>Consent verification adaptation uses an in-memory safety store and a
 *       synthetic two-member party; it assumes no session reset between
 *       issue and response (Wave 3 verification scope).</li>
 * </ul>
 *
 * <p>Ordering inside a mutating {@code handleC2S} transaction: clock-regression
 * gate first (before any bootstrap write; a regressed request writes nothing
 * and is rejected) → bootstrap (profile/7 jobs) → journal idempotency →
 * feature-disabled / version / business validation → mutation. Successful
 * mutations only are journaled ({@code c2s:<requestId>}); rejections never bump
 * {@code state_version}. Read paths ({@code encodeStatePages},
 * {@code encodeHudSnapshot}, SYNC_STATE_REQUEST) are strictly read-only
 * ({@code engine.read}): they never bootstrap/seed and throw/return
 * {@link UiStateUnavailableException} when unbootstrapped. The only deferred
 * write entry point is {@link #openUi(UUID)} (called from {@code /life} and
 * join initialisation), which bootstraps profile/jobs/verification quest set
 * in one clock-gated transaction. {@code SwitchMainJobs} job ids are
 * normalised to ascending sorted order (duplicates/out-of-range rejected)
 * before fingerprint/journal/DB update, so {@code [3,0]} and {@code [0,3]}
 * are the same request. CONSENT_RESPONSE delegates idempotency/clock
 * handling to {@link ConsentService} (REVOKE is exempt from the clock gate
 * there); caster-directed CONSENT_STATUS frames are produced from
 * {@code ConsentService.drainConsentStatusEvents()} and addressed to the
 * caster via {@link OutboundFrame}.
 */
public final class LifeCompanionUiService implements AutoCloseable {

    public static final int OUTCOME_CONFIRMED = 1;
    public static final int OUTCOME_REJECTED = 3;

    public static final String REASON_OK = "OK";
    public static final String REASON_CLOCK_REGRESSION_BLOCKED = "CLOCK_REGRESSION_BLOCKED";
    public static final String REASON_STALE_STATE_VERSION = "STALE_STATE_VERSION";
    public static final String REASON_REQUEST_ID_CONFLICT = "REQUEST_ID_CONFLICT";
    public static final String REASON_FEATURE_DISABLED = "FEATURE_DISABLED";
    public static final String REASON_FEATURE_DISABLED_PAID_SWITCH = "FEATURE_DISABLED_PAID_SWITCH";
    public static final String REASON_FREE_SWITCH_ALREADY_USED = "FREE_SWITCH_ALREADY_USED";
    public static final String REASON_DAY_KEY_MISMATCH = "DAY_KEY_MISMATCH";
    public static final String REASON_INVALID_JOB_IDS = "INVALID_JOB_IDS";
    public static final String REASON_SKILL_NOT_UNLOCKED = "SKILL_NOT_UNLOCKED";
    public static final String REASON_CONSENT_NOT_FOUND = "CONSENT_NOT_FOUND";
    public static final String REASON_STALE_QUEST_DEF_VERSION = "STALE_QUEST_DEF_VERSION";
    public static final String REASON_STALE_QUEST_SLOT_VERSION = "STALE_QUEST_SLOT_VERSION";
    public static final String REASON_EXPIRED_DAY_ROLLOVER = "EXPIRED_DAY_ROLLOVER";
    public static final String REASON_SLOT_NOT_COMPLETED = "SLOT_NOT_COMPLETED";
    public static final String REASON_QUEST_SET_NOT_FOUND = "QUEST_SET_NOT_FOUND";
    public static final String REASON_QUEST_SET_QUARANTINED = "QUEST_SET_QUARANTINED";
    public static final String REASON_QUEST_CATALOG_UNAVAILABLE = "QUEST_CATALOG_VERSION_UNAVAILABLE";
    public static final String REASON_CORE_MAINTENANCE_BLOCKED = "CORE_MAINTENANCE_BLOCKED";
    public static final String REASON_INVALID_SLOT = "INVALID_SLOT";
    public static final String REASON_PENDING_OUTCOME_UNKNOWN = "PENDING_OUTCOME_UNKNOWN";
    public static final String REASON_INVALID_TRIAL_JOB = "INVALID_TRIAL_JOB";
    public static final String REASON_INVALID_TRIAL_ACTION = "INVALID_TRIAL_ACTION";
    public static final String REASON_INVALID_DELIVERY_KIND = "INVALID_DELIVERY_KIND";
    public static final String REASON_NO_VALID_BOSS_ITEM = "NO_VALID_BOSS_ITEM";
    public static final String REASON_TRIAL_ALREADY_CHOSEN = "TRIAL_ALREADY_CHOSEN";
    public static final String REASON_TRIAL_NOT_CHOSEN = "TRIAL_NOT_CHOSEN";
    public static final String REASON_TRIAL_NOT_COMPLETE = "TRIAL_NOT_COMPLETE";
    public static final String REASON_TRIAL_ALREADY_CLAIMED = "TRIAL_ALREADY_CLAIMED";
    public static final String REASON_TRIAL_JOB_NOT_MAIN = "TRIAL_JOB_NOT_MAIN";
    public static final String REASON_TRIAL_MASTERY_LOCKED = "TRIAL_MASTERY_LOCKED";
    public static final String REASON_TRIAL_MAX_SLOTS_REACHED = "TRIAL_MAX_SLOTS_REACHED";

    public static final int VERIFICATION_QUEST_DEF_VERSION = 1;
    public static final String VERIFICATION_TAX_POLICY_VERSION = "v1";
    public static final int PRODUCTION_QUEST_DEF_VERSION = 1;
    public static final String PRODUCTION_TAX_POLICY_VERSION = "v1";

    private static final int[] MILESTONE_LEVELS = {10, 25, 40, 60, 80, 100};

    /** Immutable per-player server settings (memory-only; see class doc). */
    public record ServerSettings(boolean hudEnabled, int wandPreviewMode,
                                 boolean autoConsentDeny, int pinnedQuestSlot) {
        public static final ServerSettings DEFAULTS = new ServerSettings(true, 0, false, -1);
    }

    /**
     * One outgoing frame plus its intended recipient. {@code handleC2S} and
     * consent issuance return these so the bridge can deliver each frame to
     * the correct player (e.g. CONSENT_PROMPT to the beneficiary and
     * CONSENT_STATUS to the caster) and drop stale frames after a
     * session/world change instead of sending them to the requester.
     */
    public record OutboundFrame(UUID recipientId, byte[] frame) {
        public OutboundFrame {
            Objects.requireNonNull(recipientId, "recipientId");
            Objects.requireNonNull(frame, "frame");
            frame = frame.clone();
        }

        @Override
        public byte[] frame() {
            return frame.clone();
        }
    }

    /**
     * Result of {@link #handleC2SDetailed}: the outbound frames plus whether a
     * weekly-trial boss-item delivery was freshly consumed. {@code deliveryAccepted}
     * is true only for a first-time successful WeeklyTrialAction action 0 (never
     * for replays, rejections or other message types), so the bridge keeps the
     * temporarily removed item exactly in that case. {@code deliveryOutcomeUnknown}
     * is true when the DB commit outcome is unknown (B-251: never assume an
     * uncommitted rejection): the bridge must then hold the removed item as
     * consumed instead of returning it, to avoid a double grant.
     */
    public record C2SReply(List<OutboundFrame> frames, boolean deliveryAccepted,
                           boolean deliveryOutcomeUnknown) {
        public C2SReply {
            frames = frames == null ? List.of() : List.copyOf(frames);
        }

        /** Compatibility constructor: outcome known (not unknown). */
        public C2SReply(List<OutboundFrame> frames, boolean deliveryAccepted) {
            this(frames, deliveryAccepted, false);
        }
    }

    /**
     * Result of {@link #openUi(UUID)}: on success the STATE_PAGE frames for
     * the player; otherwise an explicit refusal ({@code UI_STATE_NOT_AVAILABLE}
     * when unbootstrapped without a fixture quest set, or
     * {@code CLOCK_REGRESSION_BLOCKED}) with no frames and no DB writes for
     * the unavailable case.
     */
    public record OpenUiResult(boolean success, String reasonCode, long stateVersion,
                               List<OutboundFrame> frames) {
        public OpenUiResult {
            Objects.requireNonNull(reasonCode, "reasonCode");
            frames = frames == null ? List.of() : List.copyOf(frames);
        }

        public static OpenUiResult opened(long stateVersion, List<OutboundFrame> frames) {
            return new OpenUiResult(true, REASON_OK, stateVersion, frames);
        }

        public static OpenUiResult unavailable(long stateVersion) {
            return new OpenUiResult(false, UiStateUnavailableException.REASON_CODE,
                    stateVersion, List.of());
        }

        public static OpenUiResult clockBlocked(long stateVersion) {
            return new OpenUiResult(false, REASON_CLOCK_REGRESSION_BLOCKED,
                    stateVersion, List.of());
        }
    }

    /**
     * Result of a verification consent issuance: prompt frame, the tuple a C2S
     * response needs, and every addressed outbound frame (CONSENT_PROMPT to
     * the beneficiary plus the drained PENDING CONSENT_STATUS to the caster).
     */
    public record ConsentIssueVerification(byte[] promptFrame, String consentId,
                                           long consentGen, long effectBindingEpoch,
                                           List<OutboundFrame> frames) {
        public ConsentIssueVerification {
            Objects.requireNonNull(promptFrame, "promptFrame");
            promptFrame = promptFrame.clone();
            Objects.requireNonNull(consentId, "consentId");
            frames = frames == null ? List.of() : List.copyOf(frames);
        }

        public ConsentIssueVerification(byte[] promptFrame, String consentId,
                                        long consentGen, long effectBindingEpoch) {
            this(promptFrame, consentId, consentGen, effectBindingEpoch, List.of());
        }

        @Override
        public byte[] promptFrame() {
            return promptFrame.clone();
        }
    }

    private record ProfileData(Integer mainJob0, Integer mainJob1, long stateVersion,
                               long mainJobsVersion) {
    }

    private record JobData(int jobId, int level, long xpInLevel, long totalXp,
                           int slot1SkillOrd, int slot2SkillOrd, long skillAssignVersion) {
    }

    private record QuestSetData(int questDefVersion, int bonusTargetJob,
                                int rerollUsed, Integer rerolledSlot) {
    }

    private record QuestData(int slot, int tier, int jobId, String templateId, int goal,
                             int progress, long rewardMinor, long rewardXp, int status,
                             long questSlotVersion) {
    }

    private record SnapshotData(ProfileData profile, List<JobData> jobs, QuestSetData questSet,
                                List<QuestData> quests, boolean freeSwitchUsedToday,
                                long dailyGrossMinor, long dailyTaxMinor,
                                List<LifeMasteryRepository.MasteryState> masteryRows,
                                List<LifeMasteryRepository.TrialRow> weeklyTrials,
                                int[] collectionMasks) {
    }

    private record StatePagesResult(List<byte[]> frames, long stateVersion) {
    }

    private record MutationOutcome(int outcome, String reasonCode, long latestVersion,
                                   boolean changed, boolean confirmed) {
        static MutationOutcome rejected(String reason, long latest) {
            return new MutationOutcome(OUTCOME_REJECTED, reason, latest, false, false);
        }

        static MutationOutcome confirmed(long latest, boolean changed) {
            return new MutationOutcome(OUTCOME_CONFIRMED, REASON_OK, latest, changed, true);
        }
    }

    private static final class SessionState {
        private SessionGens gens;
        private final AtomicLong hudSeq = new AtomicLong(0L);
        private final AtomicLong vfxSeq = new AtomicLong(0L);

        SessionState(SessionGens gens) {
            this.gens = gens;
        }

        synchronized SessionGens gens() {
            return gens;
        }

        synchronized void replaceGens(SessionGens next) {
            this.gens = next;
        }

        void resetSequences() {
            hudSeq.set(0L);
            vfxSeq.set(0L);
        }
    }

    private final LifeSingleWriterSqliteEngine engine;
    private final LifeClock clock;
    private final boolean verificationFixture;
    private final LifeRuneXpSpi runeXpSpi;
    private final Runnable onOutboxChanged;
    private final ActionPricingTable productionPricing;
    private final LifeActivityService activityService;
    private final LifeActivityAcceptanceQueryImpl acceptanceQuery;
    private final LifeStoreGenerationQueryImpl generationQuery;
    private volatile LifeSkillService externalSkillServiceProvider;
    private final QuestClaimService questClaimService;
    private final ConsentService consentService;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong consentSerial = new AtomicLong(0L);
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, ServerSettings> settingsByPlayer = new ConcurrentHashMap<>();

    /**
     * Opens the single-writer engine over {@code dbFile} (creating schema on a
     * fresh file in the verify/sandbox slot only; never touches production).
     */
    public LifeCompanionUiService(java.nio.file.Path dbFile, LifeClock clock,
                                  boolean verificationFixture) throws SQLException {
        this(dbFile, clock, verificationFixture, LifeRuneXpSpi.NOOP, () -> { });
    }

    /**
     * B-245b Slice 1 constructor: {@code null} rune SPI / outbox callback are
     * normalised to {@link LifeRuneXpSpi#NOOP} / a no-op. Builds the shared-engine
     * {@link LifeActivityService} (source {@code fugu_life}) and the versioned
     * {@link QuestClaimService} used by mining recording and quest claims.
     */
    public LifeCompanionUiService(java.nio.file.Path dbFile, LifeClock clock,
                                  boolean verificationFixture, LifeRuneXpSpi runeXpSpi,
                                  Runnable onOutboxChanged) throws SQLException {
        Objects.requireNonNull(dbFile, "dbFile");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.verificationFixture = verificationFixture;
        this.runeXpSpi = runeXpSpi == null ? LifeRuneXpSpi.NOOP : runeXpSpi;
        this.onOutboxChanged = onOutboxChanged == null ? () -> { } : onOutboxChanged;
        this.engine = LifeSingleWriterSqliteEngine.open(dbFile);
        this.productionPricing = LifeMiningPricing.productionTable();
        LifeContainerPricing.registerInto(this.productionPricing);
        LifeOtherJobsPricing.registerInto(this.productionPricing);
        LifeBossProcessingPricing.registerInto(this.productionPricing);
        LifeFishingPricing.registerInto(this.productionPricing);
        LifeMinionPricing.registerInto(this.productionPricing);
        RegisteredSourceRegistry registry = new RegisteredSourceRegistry();
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "mined_block", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "smelt_batch", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "brew_batch", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "harvest_crop", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "harvest_log", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "harvest_bamboo", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "livestock", 3));
        registry.register("fugu_fishing",
                new RegisteredSourceRegistry.AllowedParentSpec("fishing", "cast", 1));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fishing", "cast", 1));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "craft_batch", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "arch_place", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "loot_chest", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "brush_relic", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("fugu_life", "boss_processing", 3));
        registry.register("fugu_life",
                new RegisteredSourceRegistry.AllowedParentSpec("explorer", "chunk", 3));
        registry.register("fugu_minions",
                new RegisteredSourceRegistry.AllowedParentSpec("minion", "xp", 3));
        QuestSetIntegrityEvaluator.CatalogResolver catalogResolver =
                version -> version == 1 ? Optional.of(productionCatalog()) : Optional.empty();
        this.activityService = new LifeActivityService(this.engine, registry, this.productionPricing,
                this.clock, catalogResolver, () -> false);
        this.acceptanceQuery = new LifeActivityAcceptanceQueryImpl(this.engine);
        this.generationQuery = new LifeStoreGenerationQueryImpl(this.engine);
        this.questClaimService = new QuestClaimService(this.engine, this.clock, catalogResolver,
                () -> false);
        final LifeSingleWriterSqliteEngine engineRef = this.engine;
        final LifeClock clockRef = this.clock;
        // Bridge the ledger clock (Instant based) to the consent skill clock.
        // Reads run on the caller thread via engine.read(); this service never
        // invokes ConsentService from inside an engine transaction.
        dev.fugu.life.skill.LifeClock consentClock = new dev.fugu.life.skill.LifeClock() {
            @Override
            public long nowMs() {
                return clockRef.now().toEpochMilli();
            }

            @Override
            public boolean isRegressionBlocked() {
                try {
                    Instant now = clockRef.now();
                    return Boolean.TRUE.equals(engineRef.read(conn ->
                            LifeDatabase.isClockRegressed(conn, now.toEpochMilli(),
                                    LifePayoutCalculator.dayKey(now))).get());
                } catch (Exception e) {
                    return true;
                }
            }

            @Override
            public long maxAcceptedAtMs() {
                try {
                    LifeDatabase.ClockWatermark watermark = engineRef.read(
                            LifeDatabase::readClock).get();
                    return watermark == null ? 0L : watermark.maxAcceptedAtMs();
                } catch (Exception e) {
                    return clockRef.now().toEpochMilli();
                }
            }
        };
        this.consentService = new ConsentService(consentClock, new SafetyRevocationStore.InMemory());
    }

    public LifeSingleWriterSqliteEngine engine() {
        return engine;
    }

    /**
     * The shared-engine {@link LifeSkillService} ({@code activityService})
     * backing every activity recording in this service. B-268 registers this
     * instance in the Bukkit {@code ServicesManager} so other plugins can
     * resolve life levels / record XP-only boss-processing activities
     * through the SPI; tests use it to drive {@code BossProcessingRewards}.
     */
    public LifeSkillService lifeSkillService() {
        return activityService;
    }

    /** Typed activity service (verification admin conduit, e.g. {@code /lifeadmin}). */
    public LifeActivityService activityService() {
        return activityService;
    }

    /**
     * Read-only acceptance inquiry over the same engine (B-302 R5-F), registered with the Bukkit
     * {@code ServicesManager} by {@code FuguLifePlugin} for the provider's lifetime so attributed
     * recordings can be reconciled by {@code (sourceId, operationId)}.
     */
    public LifeActivityAcceptanceQuery acceptanceQuery() {
        return acceptanceQuery;
    }

    /**
     * Read-only store-generation inquiry over the same engine (B-302 patrol D P1-2), registered
     * with the Bukkit {@code ServicesManager} by {@code FuguLifePlugin} for the provider's
     * lifetime so restore/generation reconciliation can verify the Life side instead of treating
     * an unknown generation as matching.
     */
    public LifeStoreGenerationQuery storeGenerationQuery() {
        return generationQuery;
    }

    public boolean verificationFixture() {
        return verificationFixture;
    }

    public boolean isClosed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            engine.close();
        }
    }

    private void requireOpen() {
        if (closed.get()) {
            throw new IllegalStateException("life companion ui service closed");
        }
    }

    // ---------- sessions ----------

    /**
     * Registers (or idempotently returns) the player's session. First call
     * yields {@code sessionGen=1, worldTransitionGen=1}; repeat calls with the
     * same world keep both generations, a different world advances the world
     * generation by one (see {@link #onWorldChanged}).
     */
    public SessionGens onPlayerSession(UUID playerId, UUID worldId) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        SessionState existing = sessions.get(playerId);
        if (existing == null) {
            SessionGens created = new SessionGens(playerId, worldId, 1L, 1L);
            SessionState fresh = new SessionState(created);
            SessionState raced = sessions.putIfAbsent(playerId, fresh);
            if (raced == null) {
                registerConsentPlayer(created);
                return created;
            }
            existing = raced;
        }
        SessionGens current = existing.gens();
        if (current.worldId().equals(worldId)) {
            return current;
        }
        return onWorldChanged(playerId, worldId);
    }

    /** Same world keeps the world generation; a different world increments it by one. */
    public SessionGens onWorldChanged(UUID playerId, UUID worldId) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        SessionState state = sessions.computeIfAbsent(playerId,
                id -> new SessionState(new SessionGens(id, worldId, 1L, 1L)));
        SessionGens current = state.gens();
        if (current.worldId().equals(worldId)) {
            return current;
        }
        SessionGens next = new SessionGens(playerId, worldId,
                current.sessionGen(), Math.addExact(current.worldTransitionGen(), 1L));
        state.replaceGens(next);
        registerConsentPlayer(next);
        return next;
    }

    /**
     * Explicit reconnect: {@code sessionGen + 1}, world generation restarts at
     * 1, HUD/VFX sequences restart (client watermarks reset on session switch).
     */
    public SessionGens resetPlayerSession(UUID playerId, UUID worldId) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        SessionState state = sessions.get(playerId);
        if (state == null) {
            SessionGens created = new SessionGens(playerId, worldId, 1L, 1L);
            state = new SessionState(created);
            SessionState raced = sessions.putIfAbsent(playerId, state);
            if (raced == null) {
                registerConsentPlayer(created);
                return created;
            }
            state = raced;
        }
        SessionGens current = state.gens();
        SessionGens next = new SessionGens(playerId, worldId,
                Math.addExact(current.sessionGen(), 1L), 1L);
        state.replaceGens(next);
        state.resetSequences();
        registerConsentPlayer(next);
        return next;
    }

    public Optional<SessionGens> findSession(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        SessionState state = sessions.get(playerId);
        return state == null ? Optional.empty() : Optional.of(state.gens());
    }

    /** Current server settings for the player (defaults until toggled; memory-only). */
    public ServerSettings settingsOf(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return settingsByPlayer.getOrDefault(playerId, ServerSettings.DEFAULTS);
    }

    private SessionState requireSessionState(UUID playerId) {
        SessionState state = sessions.get(playerId);
        if (state == null) {
            // Encoding fallback: generations 1/1 with a fresh world id. Callers
            // serving a real client must register the true world first via
            // onPlayerSession/onWorldChanged (VFX world checks depend on it).
            SessionGens created = new SessionGens(playerId, UUID.randomUUID(), 1L, 1L);
            state = new SessionState(created);
            SessionState raced = sessions.putIfAbsent(playerId, state);
            if (raced != null) {
                state = raced;
            } else {
                registerConsentPlayer(created);
            }
        }
        return state;
    }

    private void registerConsentPlayer(SessionGens gens) {
        try {
            consentService.registerPlayerSession(gens.playerId(), gens.sessionGen(),
                    gens.worldTransitionGen());
        } catch (IllegalArgumentException ignored) {
            // Downgrade (e.g. world generation restart after an explicit session
            // reset): the consent adapter keeps its last registration. Wave 3
            // verification assumes no reset between consent issue and response.
        }
    }

    // ---------- state pages / HUD / VFX encoding ----------

    /**
     * The single write entry point for UI initialisation (called from
     * {@code /life} and join handling only). In one clock-gated transaction it
     * bootstraps profile + 7 jobs and seeds today's quest set from the
     * production catalog v1 when absent (qgen bumps {@code state_version} by 1
     * and upserts the clock watermark in the same transaction), regardless of
     * {@code verificationFixture} (B-245b Slice 1: the former verification
     * catalog became production catalog v1). During clock regression it writes
     * nothing and returns {@code CLOCK_REGRESSION_BLOCKED}.
     */
    public OpenUiResult openUi(UUID playerId) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        SessionState session = requireSessionState(playerId);
        String player = playerId.toString();
        OpenSnapshot opened;
        try {
            opened = engine.execute(conn -> {
                Instant acceptedAt = clock.now();
                long acceptedMs = acceptedAt.toEpochMilli();
                String dayKey = LifeClock.dayKey(acceptedAt);
                ProfileData before = loadProfile(conn, player);
                if (LifeDatabase.isClockRegressed(conn, acceptedMs, dayKey)) {
                    return new OpenSnapshot(null, REASON_CLOCK_REGRESSION_BLOCKED,
                            before.stateVersion());
                }
                ensureBootstrap(conn, player, acceptedMs);
                boolean seeded = seedProductionSetIfAbsent(conn, playerId, player, dayKey,
                        acceptedMs);
                if (!seeded) {
                    LifeDatabase.upsertClock(conn, acceptedMs, dayKey);
                }
                SnapshotData snapshot = loadSnapshot(conn, player, dayKey);
                if (snapshot.questSet() == null || snapshot.quests().size() != 3) {
                    return new OpenSnapshot(null, UiStateUnavailableException.REASON_CODE,
                            snapshot.profile().stateVersion());
                }
                return new OpenSnapshot(snapshot, REASON_OK, snapshot.profile().stateVersion());
            });
        } catch (Exception e) {
            throw new IllegalStateException("life companion ui openUi failed", e);
        }
        if (opened.snapshot() == null) {
            if (REASON_CLOCK_REGRESSION_BLOCKED.equals(opened.reasonCode())) {
                return OpenUiResult.clockBlocked(opened.stateVersion());
            }
            return OpenUiResult.unavailable(opened.stateVersion());
        }
        StatePagesResult pages = buildStatePages(playerId, session, opened.snapshot());
        List<OutboundFrame> frames = new ArrayList<>(pages.frames().size());
        for (byte[] frame : pages.frames()) {
            frames.add(new OutboundFrame(playerId, frame));
        }
        return OpenUiResult.opened(pages.stateVersion(), frames);
    }

    /** Alias kept readable at call sites that mean player initialisation. */
    public OpenUiResult preparePlayer(UUID playerId) {
        return openUi(playerId);
    }

    private record OpenSnapshot(SnapshotData snapshot, String reasonCode, long stateVersion) {
    }

    private static boolean existsQuestSet(Connection conn, String player, String dayKey)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT EXISTS(SELECT 1 FROM life_daily_quest_sets "
                        + "WHERE player_uuid=? AND day_key=?)")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) != 0;
            }
        }
    }

    /**
     * Verification-only main-job setter for {@code /lifeadmin setmain} (and
     * tests): bootstraps the profile, then in the single-writer transaction
     * stores 1-2 distinct jobs ascending into {@code main_job_0/1}, bumps
     * {@code state_version} and {@code main_jobs_version} by 1, aligns any
     * Lv25+ target job whose skill ordinals coincide to (0,1) with a
     * skill-assign bump, and upserts the clock watermark. Returns
     * {@code false} on any validation or DB failure (exception-safe).
     */
    public boolean adminSetMainJobs(UUID playerId, List<LifeSkillService.LifeJobKey> jobs) {
        if (closed.get() || playerId == null || jobs == null
                || jobs.isEmpty() || jobs.size() > 2) {
            return false;
        }
        List<Integer> jobIds = new ArrayList<>(jobs.size());
        for (LifeSkillService.LifeJobKey job : jobs) {
            if (job == null || jobIds.contains(job.stableId())) {
                return false;
            }
            jobIds.add(job.stableId());
        }
        jobIds.sort(Integer::compareTo);
        String player = playerId.toString();
        Integer main0 = jobIds.get(0);
        Integer main1 = jobIds.size() > 1 ? jobIds.get(1) : null;
        try {
            engine.execute(conn -> {
                Instant now = clock.now();
                long nowMs = now.toEpochMilli();
                String dayKey = LifeClock.dayKey(now);
                ensureBootstrap(conn, player, nowMs);
                ProfileData profile = loadProfile(conn, player);
                long postState = Math.addExact(profile.stateVersion(), 1L);
                long postMainJobs = Math.addExact(profile.mainJobsVersion(), 1L);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_profiles SET main_job_0=?, main_job_1=?, state_version=?, "
                                + "main_jobs_version=?, updated_at_ms=? WHERE player_uuid=?")) {
                    setNullableInt(ps, 1, main0);
                    setNullableInt(ps, 2, main1);
                    ps.setLong(3, postState);
                    ps.setLong(4, postMainJobs);
                    ps.setLong(5, nowMs);
                    ps.setString(6, player);
                    ps.executeUpdate();
                }
                for (int jobId : jobIds) {
                    JobData job = loadJob(conn, player, jobId);
                    if (job.level() >= 25 && job.slot1SkillOrd() == job.slot2SkillOrd()) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE life_job_progress SET slot1_skill_ord=0, slot2_skill_ord=1, "
                                        + "skill_assign_version=skill_assign_version+1 "
                                        + "WHERE player_uuid=? AND job_id=?")) {
                            ps.setString(1, player);
                            ps.setInt(2, jobId);
                            ps.executeUpdate();
                        }
                    }
                }
                LifeDatabase.upsertClock(conn, nowMs, dayKey);
                return Boolean.TRUE;
            });
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Current business week key (Monday 02:00 JST rollover) from the service clock. */
    public String currentWeekKey() {
        requireOpen();
        return LifePayoutCalculator.weekKey(clock.now());
    }

    /**
     * Verification-only mastery seed for {@code /lifeadmin setmasteryxp}:
     * bootstraps, sets the rank-consistent mastery XP (no ledger row), and
     * upserts the clock watermark. Returns {@code false} outside 0..250000
     * or on any DB failure.
     */
    public boolean adminSetMasteryXp(UUID playerId, LifeSkillService.LifeJobKey job, long xp) {
        if (closed.get() || playerId == null || job == null || xp < 0L
                || xp > LifeMasteryCatalog.MAX_XP) {
            return false;
        }
        String player = playerId.toString();
        int jobId = job.stableId();
        try {
            engine.execute(conn -> {
                Instant now = clock.now();
                long nowMs = now.toEpochMilli();
                ensureBootstrap(conn, player, nowMs);
                LifeMasteryRepository.adminSetMasteryXp(conn, player, jobId, xp, nowMs);
                LifeDatabase.upsertClock(conn, nowMs, LifeClock.dayKey(now));
                return Boolean.TRUE;
            });
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Verification-only JOB_XP grant for {@code /lifeadmin grantxp}: rejected
     * (no writes) unless the job is Lv100; otherwise credits through the same
     * ledger path as real JOB_XP claims with a fresh {@code admin_grant:} key.
     */
    public boolean adminGrantMasteryXp(UUID playerId, LifeSkillService.LifeJobKey job, long amount) {
        if (closed.get() || playerId == null || job == null || amount <= 0L) {
            return false;
        }
        String player = playerId.toString();
        int jobId = job.stableId();
        try {
            return Boolean.TRUE.equals(engine.execute(conn -> {
                JobData current = loadJob(conn, player, jobId);
                if (current.level() < 100) {
                    return Boolean.FALSE;
                }
                Instant now = clock.now();
                long nowMs = now.toEpochMilli();
                ensureBootstrap(conn, player, nowMs);
                LifeMasteryRepository.adminGrantXp(conn, player, jobId, amount,
                        LifePayoutCalculator.weekKey(now), nowMs);
                LifeDatabase.upsertClock(conn, nowMs, LifeClock.dayKey(now));
                return Boolean.TRUE;
            }));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Verification-only cleanup for {@code /lifeadmin resetmastery}: deletes
     * the player's rows from the four B-283 tables only.
     */
    public boolean adminResetMastery(UUID playerId) {
        if (closed.get() || playerId == null) {
            return false;
        }
        String player = playerId.toString();
        try {
            engine.execute(conn -> {
                LifeMasteryRepository.adminResetPlayer(conn, player);
                return Boolean.TRUE;
            });
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Current persisted {@code state_version} (read-only; 0 when no profile row). */
    public long latestStateVersion(UUID playerId) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        return readStateVersionOrZero(playerId.toString());
    }

    /**
     * Encodes the full current STATE_PAGE set (single page) for the player.
     * Read-only: never bootstraps or seeds.
     *
     * @throws UiStateUnavailableException when the player is not bootstrapped
     *         or no quest set exists for today (never fabricates)
     */
    public List<byte[]> encodeStatePages(UUID playerId) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        return buildStatePages(playerId).frames();
    }

    private StatePagesResult buildStatePages(UUID playerId) {
        SessionState session = requireSessionState(playerId);
        SnapshotData snapshot = loadSnapshotReadOnly(playerId);
        return buildStatePages(playerId, session, snapshot);
    }

    private StatePagesResult buildStatePages(UUID playerId, SessionState session,
                                             SnapshotData snapshot) {
        if (snapshot.questSet() == null || snapshot.quests().size() != 3) {
            throw new UiStateUnavailableException(playerId.toString(),
                    LifeClock.dayKey(clock.now()), snapshot.profile().stateVersion());
        }
        SessionGens gens = session.gens();
        SnapshotData s = snapshot;
        List<Integer> mains = mainJobIds(s.profile());
        Set<Integer> mainSet = new HashSet<>(mains);
        List<LifeWireCodec.JobProgressRow> jobRows = new ArrayList<>(7);
        for (JobData job : s.jobs()) {
            jobRows.add(new LifeWireCodec.JobProgressRow(job.jobId(), job.level(),
                    LifeXpCurve.rankTier(job.level()), job.xpInLevel(),
                    LifeXpCurve.xpToNextLevel(job.level()), job.totalXp(),
                    mainSet.contains(job.jobId()), job.slot1SkillOrd(), job.slot2SkillOrd(),
                    LifeSkillCatalog.isSlot2Unlocked(job.level()), job.skillAssignVersion()));
        }
        List<LifeWireCodec.QuestRow> questRows = new ArrayList<>(3);
        String dayKey = LifeClock.dayKey(clock.now());
        for (QuestData q : s.quests()) {
            questRows.add(new LifeWireCodec.QuestRow(dayKey, q.slot(), q.tier(), q.jobId(),
                    q.templateId(), s.questSet().questDefVersion(), q.questSlotVersion(),
                    q.progress(), q.goal(), q.rewardMinor(), q.rewardXp(), q.status()));
        }
        LifeWireCodec.QuestList questList = new LifeWireCodec.QuestList(
                s.questSet().rerollUsed() == 1,
                s.questSet().rerolledSlot() == null ? -1 : s.questSet().rerolledSlot(),
                questRows);
        List<LifeWireCodec.MilestoneRow> milestoneRows = new ArrayList<>(42);
        for (JobData job : s.jobs()) {
            for (int level : MILESTONE_LEVELS) {
                int status;
                if (job.level() < level) {
                    status = 0;
                } else if (LifePayoutCalculator.isMainOnlyMilestoneLevel(level)
                        && !mainSet.contains(job.jobId())) {
                    status = 0;
                } else {
                    status = 1;
                }
                milestoneRows.add(new LifeWireCodec.MilestoneRow(job.jobId(), level,
                        LifePayoutCalculator.milestoneRewardMinor(level), status));
            }
        }
        ServerSettings settings = settingsOf(playerId);
        // B-283 sections 7/8/9 (read-only snapshot data; virtual weekly rows are
        // derived from profile mains + job levels, never persisted here).
        Map<Integer, LifeMasteryRepository.MasteryState> masteryByJob = new java.util.HashMap<>();
        if (s.masteryRows() != null) {
            for (LifeMasteryRepository.MasteryState row : s.masteryRows()) {
                masteryByJob.put(row.jobId(), row);
            }
        }
        List<LifeWireCodec.MasteryRow> masteryRows = new ArrayList<>(7);
        for (int jobId = 0; jobId <= 6; jobId++) {
            LifeMasteryRepository.MasteryState state = masteryByJob.get(jobId);
            if (state == null) {
                masteryRows.add(new LifeWireCodec.MasteryRow(jobId, 0L, 0, 0));
            } else {
                masteryRows.add(new LifeWireCodec.MasteryRow(jobId, state.masteryXp(),
                        state.rank(), state.proofCount()));
            }
        }
        Map<Integer, JobData> jobsById = new java.util.HashMap<>();
        for (JobData job : s.jobs()) {
            jobsById.put(job.jobId(), job);
        }
        String weekKey = LifePayoutCalculator.weekKey(clock.now());
        List<LifeWireCodec.WeeklyTrialRow> trialRows = new ArrayList<>(2);
        Set<Integer> persistedTrialJobs = new HashSet<>();
        if (s.weeklyTrials() != null) {
            for (LifeMasteryRepository.TrialRow trial : s.weeklyTrials()) {
                persistedTrialJobs.add(trial.jobId());
                JobData job = jobsById.get(trial.jobId());
                boolean eligible = mainSet.contains(trial.jobId())
                        && job != null && job.level() >= 100;
                trialRows.add(new LifeWireCodec.WeeklyTrialRow(trial.jobId(),
                        trialChoiceCode(trial.choice()), trialStatusCode(trial.status()),
                        trial.progressXp(), eligible));
            }
        }
        for (int mainJobId : mains) {
            if (trialRows.size() >= LifeMasteryCatalog.MAX_WEEKLY_TRIALS) {
                break;
            }
            if (persistedTrialJobs.contains(mainJobId)) {
                continue;
            }
            JobData job = jobsById.get(mainJobId);
            if (job != null && job.level() >= 100) {
                trialRows.add(new LifeWireCodec.WeeklyTrialRow(mainJobId, 0, 0, 0, true));
            }
        }
        trialRows.sort(java.util.Comparator.comparingInt(LifeWireCodec.WeeklyTrialRow::jobId));
        List<LifeWireCodec.CodexRow> codexRows = new ArrayList<>(7);
        int[] masks = s.collectionMasks();
        for (int jobId = 0; jobId <= 6; jobId++) {
            int mask = masks != null && jobId < masks.length ? masks[jobId] & 0x1F : 0;
            codexRows.add(new LifeWireCodec.CodexRow(jobId, mask));
        }
        LifeWireCodec.StatePage page = new LifeWireCodec.StatePage(
                gens.sessionGen(), gens.worldTransitionGen(), s.profile().stateVersion(), 0, 1,
                List.of(
                        new LifeWireCodec.SectionEntry(1, new LifeWireCodec.ProfileHeader(
                                dayKey, s.freeSwitchUsedToday(), mains,
                                s.dailyGrossMinor(), s.dailyTaxMinor(),
                                LifePayoutCalculator.taxTier(s.dailyGrossMinor()), false)),
                        new LifeWireCodec.SectionEntry(2,
                                new LifeWireCodec.JobProgressList(jobRows)),
                        new LifeWireCodec.SectionEntry(3, questList),
                        new LifeWireCodec.SectionEntry(5,
                                new LifeWireCodec.MilestoneList(milestoneRows)),
                        new LifeWireCodec.SectionEntry(6, new LifeWireCodec.SettingsAndFlags(
                                settings.hudEnabled(), settings.wandPreviewMode(),
                                settings.autoConsentDeny(), settings.pinnedQuestSlot(), 0L)),
                        new LifeWireCodec.SectionEntry(7,
                                new LifeWireCodec.MasteryList(masteryRows)),
                        new LifeWireCodec.SectionEntry(8, new LifeWireCodec.WeeklyTrialList(
                                weekKey, trialRows)),
                        new LifeWireCodec.SectionEntry(9,
                                new LifeWireCodec.CodexList(codexRows))));
        return new StatePagesResult(List.of(LifeWireCodec.encode(page)),
                s.profile().stateVersion());
    }

    /**
     * Encodes one HUD snapshot (monotone per-session seq; see class doc).
     * Read-only: never bootstraps.
     *
     * @throws UiStateUnavailableException when the player has no bootstrapped
     *         profile/7 jobs yet (call {@link #openUi(UUID)} from /life/join)
     */
    public byte[] encodeHudSnapshot(UUID playerId) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        SessionState session = requireSessionState(playerId);
        SnapshotData s = loadSnapshotReadOnly(playerId);
        if (s.jobs().size() != 7) {
            throw new UiStateUnavailableException(playerId.toString(),
                    LifeClock.dayKey(clock.now()), s.profile().stateVersion());
        }
        Map<Integer, JobData> byJob = new java.util.HashMap<>();
        for (JobData job : s.jobs()) {
            byJob.put(job.jobId(), job);
        }
        List<LifeWireCodec.MainJobEntry> mains = new ArrayList<>();
        for (int jobId : mainJobIds(s.profile())) {
            JobData job = byJob.get(jobId);
            if (job != null) {
                mains.add(new LifeWireCodec.MainJobEntry(jobId, job.level(), job.xpInLevel(),
                        LifeXpCurve.xpToNextLevel(job.level())));
            }
        }
        boolean hasPinned = false;
        LifeWireCodec.PinnedQuest pinned = null;
        int pinnedSlot = settingsOf(playerId).pinnedQuestSlot();
        if (pinnedSlot >= 0 && pinnedSlot <= 2) {
            for (QuestData q : s.quests()) {
                if (q.slot() == pinnedSlot) {
                    hasPinned = true;
                    pinned = new LifeWireCodec.PinnedQuest(q.slot(), q.progress(), q.goal(),
                            q.status());
                    break;
                }
            }
        }
        SessionGens gens = session.gens();
        LifeWireCodec.HudSnapshot snapshot = new LifeWireCodec.HudSnapshot(
                gens.sessionGen(), gens.worldTransitionGen(),
                session.hudSeq.incrementAndGet(), mains, List.of(), hasPinned, pinned, List.of());
        return LifeWireCodec.encode(snapshot);
    }

    /** Encodes one HUD clear; {@code reason} must be the wire range 1..4. */
    public byte[] encodeHudClear(UUID playerId, int reason) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        if (reason < 1 || reason > 4) {
            throw new IllegalArgumentException("hud clear reason must be 1..4: " + reason);
        }
        SessionState session = requireSessionState(playerId);
        SessionGens gens = session.gens();
        return LifeWireCodec.encode(new LifeWireCodec.HudClear(
                gens.sessionGen(), gens.worldTransitionGen(),
                session.hudSeq.incrementAndGet(), reason));
    }

    /** Encodes SONAR_POINTS for the player's current world (shared monotone vfxSeq). */
    public List<byte[]> encodeVfxSonar(UUID playerId, List<LifeWireCodec.SonarPoint> points,
                                       int ttlMs) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        SessionState session = requireSessionState(playerId);
        SessionGens gens = session.gens();
        LifeWireCodec.SonarPoints message = new LifeWireCodec.SonarPoints(
                gens.sessionGen(), gens.worldTransitionGen(),
                session.vfxSeq.incrementAndGet(), gens.worldId(), ttlMs,
                points == null ? List.of() : List.copyOf(points));
        return List.of(LifeWireCodec.encode(message));
    }

    /** Encodes WAND_GHOST for the player's current world (shared monotone vfxSeq). */
    public List<byte[]> encodeWandGhost(UUID playerId, List<LifeWireCodec.WandCell> cells,
                                        int ttlMs, int wandMode) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        SessionState session = requireSessionState(playerId);
        SessionGens gens = session.gens();
        LifeWireCodec.WandGhost message = new LifeWireCodec.WandGhost(
                gens.sessionGen(), gens.worldTransitionGen(),
                session.vfxSeq.incrementAndGet(), gens.worldId(), ttlMs, wandMode,
                cells == null ? List.of() : List.copyOf(cells));
        return List.of(LifeWireCodec.encode(message));
    }

    /** Convenience overload with {@code wandMode=0}. */
    public List<byte[]> encodeWandGhost(UUID playerId, List<LifeWireCodec.WandCell> cells,
                                        int ttlMs) {
        return encodeWandGhost(playerId, cells, ttlMs, 0);
    }

    /** Encodes VFX_CLEAR ({@code kind} 0=all, 1=sonar, 2=wand; shared monotone vfxSeq). */
    public List<byte[]> encodeVfxClear(UUID playerId, int kind) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        SessionState session = requireSessionState(playerId);
        SessionGens gens = session.gens();
        LifeWireCodec.VfxClear message = new LifeWireCodec.VfxClear(
                gens.sessionGen(), gens.worldTransitionGen(),
                session.vfxSeq.incrementAndGet(), kind);
        return List.of(LifeWireCodec.encode(message));
    }

    // ---------- C2S handling ----------

    /** Handles one FLK1 frame without a world check (generation check still applies). */
    public List<OutboundFrame> handleC2S(UUID playerId, byte[] frame) {
        return handleC2S(playerId, null, frame);
    }

    /**
     * Handles one FLK1 frame and returns recipient-addressed outbound frames.
     * Undecodable frames, non-C2S frames, unknown sessions and
     * session/world generation mismatches (including a non-null
     * {@code worldId} different from the registered world) are discarded as an
     * empty list; no exception escapes. Successful/confirmed handling returns
     * {@code [ACTION_RESULT, STATE_PAGE..., HUD_SNAPSHOT]} addressed to the
     * requester (pages/HUD omitted only when that read-only state is
     * unavailable); rejections return the single ACTION_RESULT. Consent
     * responses additionally return caster-addressed CONSENT_STATUS frames
     * drained from {@link ConsentService}.
     */
    public List<OutboundFrame> handleC2S(UUID playerId, UUID worldId, byte[] frame) {
        return handleC2SDetailed(playerId, worldId, frame, -1).frames();
    }

    /**
     * Detailed variant used by the bridge for weekly-trial boss-item delivery:
     * {@code deliveryKind} (0..2, or -1 when no valid item was found/removed)
     * is consumed only by a fresh WeeklyTrialAction action 0, and the reply's
     * {@code deliveryAccepted} is true only in that freshly-consumed case.
     * When the DB commit outcome is unknown the reply instead carries
     * {@code deliveryOutcomeUnknown=true} with no frames (never a plain rejection).
     * All other behaviour matches {@link #handleC2S(UUID, UUID, byte[])}.
     */
    public C2SReply handleC2SDetailed(UUID playerId, UUID worldId, byte[] frame, int deliveryKind) {
        if (closed.get() || playerId == null || frame == null) {
            return new C2SReply(List.of(), false);
        }
        LifeWireCodec.WireMessage decoded;
        try {
            decoded = LifeWireCodec.decode(frame);
        } catch (RuntimeException e) {
            return new C2SReply(List.of(), false);
        }
        if (decoded.channel() != LifeWireCodec.Channel.C2S) {
            return new C2SReply(List.of(), false);
        }
        SessionState session = sessions.get(playerId);
        if (session == null) {
            return new C2SReply(List.of(), false);
        }
        SessionGens gens = session.gens();
        if (decoded.sessionGen() != gens.sessionGen()
                || decoded.worldTransitionGen() != gens.worldTransitionGen()) {
            return new C2SReply(List.of(), false);
        }
        if (worldId != null && !worldId.equals(gens.worldId())) {
            return new C2SReply(List.of(), false);
        }
        try {
            if (decoded instanceof LifeWireCodec.SyncStateRequest m) {
                return new C2SReply(handleSync(playerId, gens, m), false);
            }
            if (decoded instanceof LifeWireCodec.ToggleSetting m) {
                return new C2SReply(handleToggle(playerId, gens, m), false);
            }
            if (decoded instanceof LifeWireCodec.SwitchMainJobs m) {
                return new C2SReply(handleSwitch(playerId, gens, m), false);
            }
            if (decoded instanceof LifeWireCodec.AssignSkill m) {
                return new C2SReply(handleAssign(playerId, gens, m), false);
            }
            if (decoded instanceof LifeWireCodec.CastSkill m) {
                return new C2SReply(handleDisabled(playerId, gens, m.requestId(), m.expectedVersion(),
                        "cast_skill", castFingerprint(playerId, m)), false);
            }
            if (decoded instanceof LifeWireCodec.QuestClaim m) {
                return new C2SReply(handleQuestClaim(playerId, gens, m), false);
            }
            if (decoded instanceof LifeWireCodec.QuestReroll m) {
                return new C2SReply(handleDisabled(playerId, gens, m.requestId(), m.expectedVersion(),
                        "quest_reroll", LedgerSqlSupport.sha256Hex("quest_reroll:v1:"
                                + playerId + ":" + m.dayKey() + ":" + m.slot() + ":"
                                + m.questDefVersion() + ":" + m.targetVersion() + ":"
                                + m.confirmDiscardProgress())), false);
            }
            if (decoded instanceof LifeWireCodec.QuestBonusQuery m) {
                return new C2SReply(handleDisabled(playerId, gens, m.requestId(), m.expectedVersion(),
                        "quest_bonus_query", LedgerSqlSupport.sha256Hex("quest_bonus_query:v1:"
                                + playerId + ":" + m.dayKey())), false);
            }
            if (decoded instanceof LifeWireCodec.MilestoneClaim m) {
                return new C2SReply(handleDisabled(playerId, gens, m.requestId(), m.expectedVersion(),
                        "milestone_claim", LedgerSqlSupport.sha256Hex("milestone_claim:v1:"
                                + playerId + ":" + m.jobId() + ":" + m.milestoneLevel())), false);
            }
            if (decoded instanceof LifeWireCodec.ConsentResponse m) {
                return new C2SReply(handleConsent(playerId, gens, m), false);
            }
            if (decoded instanceof LifeWireCodec.WeeklyTrialAction m) {
                return handleWeeklyTrialAction(playerId, gens, m, deliveryKind);
            }
            return new C2SReply(List.of(), false);
        } catch (UiStateUnavailableException unavailable) {
            return new C2SReply(List.of(new OutboundFrame(playerId,
                    actionResultFrame(gens, requestIdOf(decoded),
                    OUTCOME_REJECTED, unavailable.reasonCode(), unavailable.latestVersion()))), false);
        } catch (RuntimeException e) {
            // COMMIT_UNKNOWN (engine OutcomeUnknownException) must never be
            // treated as a plain rejection: flag it so the bridge holds any
            // temporarily removed delivery item instead of returning it.
            return new C2SReply(List.of(), false, isOutcomeUnknown(e));
        }
    }

    /**
     * True when {@code failure}'s cause chain carries a commit-outcome-unknown
     * signal: an engine {@link LifeSingleWriterSqliteEngine.OutcomeUnknownException}
     * or any cause whose message contains {@code LOCAL_COMMIT_OUTCOME_UNKNOWN}.
     */
    static boolean isOutcomeUnknown(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof LifeSingleWriterSqliteEngine.OutcomeUnknownException) {
                return true;
            }
            String message = cause.getMessage();
            if (message != null && message.contains("LOCAL_COMMIT_OUTCOME_UNKNOWN")) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    private static String requestIdOf(LifeWireCodec.WireMessage message) {
        String requestId = LifeWireCodec.requestIdOf(message);
        return requestId == null ? "unknown" : requestId;
    }

    private static String castFingerprint(UUID playerId, LifeWireCodec.CastSkill m) {
        return LedgerSqlSupport.sha256Hex("cast_skill:v1:" + playerId + ":" + m.jobId()
                + ":" + m.slot() + ":" + m.expectedSkillId() + ":"
                + m.expectedSkillAssignVersion());
    }

    private byte[] actionResultFrame(SessionGens gens, String requestId, int outcome,
                                     String reasonCode, long latestVersion) {
        return LifeWireCodec.encode(new LifeWireCodec.ActionResult(
                gens.sessionGen(), gens.worldTransitionGen(), requestId, outcome,
                reasonCode, latestVersion, false, null));
    }

    private List<OutboundFrame> framesWithState(UUID playerId, SessionGens gens, String requestId,
                                                MutationOutcome outcome, boolean includeState) {
        List<OutboundFrame> out = new ArrayList<>(4);
        out.add(new OutboundFrame(playerId, actionResultFrame(gens, requestId, outcome.outcome(),
                outcome.reasonCode(), outcome.latestVersion())));
        if (includeState && outcome.confirmed()) {
            try {
                for (byte[] frame : buildStatePages(playerId).frames()) {
                    out.add(new OutboundFrame(playerId, frame));
                }
            } catch (UiStateUnavailableException unavailable) {
                // No quest catalog state: ACTION_RESULT + HUD only (never fabricate pages).
            }
            try {
                out.add(new OutboundFrame(playerId, encodeHudSnapshot(playerId)));
            } catch (UiStateUnavailableException unavailable) {
                // Unbootstrapped profile: ACTION_RESULT (+pages if any) only.
            }
        }
        return List.copyOf(out);
    }

    private List<OutboundFrame> handleSync(UUID playerId, SessionGens gens,
                                           LifeWireCodec.SyncStateRequest m) {
        StatePagesResult pages = buildStatePages(playerId);
        MutationOutcome outcome = MutationOutcome.confirmed(pages.stateVersion(), false);
        List<OutboundFrame> out = new ArrayList<>(4);
        out.add(new OutboundFrame(playerId, actionResultFrame(gens, m.requestId(), outcome.outcome(),
                outcome.reasonCode(), outcome.latestVersion())));
        for (byte[] frame : pages.frames()) {
            out.add(new OutboundFrame(playerId, frame));
        }
        out.add(new OutboundFrame(playerId, encodeHudSnapshot(playerId)));
        return List.copyOf(out);
    }

    private List<OutboundFrame> handleToggle(UUID playerId, SessionGens gens,
                                             LifeWireCodec.ToggleSetting m) {
        String player = playerId.toString();
        String fingerprint = LedgerSqlSupport.sha256Hex("toggle_setting:v1:" + player + ":"
                + m.settingKey() + ":" + m.desiredValue());
        MutationOutcome outcome = executeMutation(conn -> {
            Instant acceptedAt = clock.now();
            long acceptedMs = acceptedAt.toEpochMilli();
            String acceptedDay = LifeClock.dayKey(acceptedAt);
            if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
                return MutationOutcome.rejected(REASON_CLOCK_REGRESSION_BLOCKED,
                        profileVersion(conn, player));
            }
            ensureBootstrap(conn, player, acceptedMs);
            long current = profileVersion(conn, player);
            String prefixed = RequestJournalService.c2sRequestId(m.requestId());
            RequestJournalService.JournalRow existing =
                    RequestJournalService.loadInTx(conn, player, prefixed);
            RequestJournalService.JournalMatch match =
                    RequestJournalService.classify(existing, "toggle_setting", fingerprint);
            if (match == RequestJournalService.JournalMatch.MATCH) {
                return replayOutcome(existing, current);
            }
            if (match == RequestJournalService.JournalMatch.CONFLICT) {
                insertConflictAudit(conn, prefixed, player);
                return MutationOutcome.rejected(REASON_REQUEST_ID_CONFLICT, current);
            }
            if (m.expectedVersion() != current) {
                return MutationOutcome.rejected(REASON_STALE_STATE_VERSION, current);
            }
            long post = Math.addExact(current, 1L);
            updateProfileVersion(conn, player, post, acceptedMs);
            insertJournal(conn, player, prefixed, "toggle_setting", fingerprint, current, post,
                    acceptedMs, acceptedDay, REASON_OK,
                    "{\"outcome\":1,\"reasonCode\":\"" + REASON_OK + "\",\"postVersion\":" + post
                            + ",\"settingKey\":" + m.settingKey()
                            + ",\"desiredValue\":" + m.desiredValue() + "}");
            LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
            return MutationOutcome.confirmed(post, true);
        });
        if (outcome.confirmed()) {
            settingsByPlayer.put(playerId, applyToggle(settingsOf(playerId), m));
        }
        return framesWithState(playerId, gens, m.requestId(), outcome, true);
    }

    private List<OutboundFrame> handleSwitch(UUID playerId, SessionGens gens,
                                             LifeWireCodec.SwitchMainJobs m) {
        String player = playerId.toString();
        // Normalise once: ascending order, duplicates/out-of-range/size>2 invalid.
        // Fingerprint, journal, DB update and response all use this list, so
        // [3,0] and [0,3] are the same request (idempotent replay).
        Optional<List<Integer>> normalized = normalizeJobIds(m.jobIds());
        String jobCsv = normalized.map(LifeCompanionUiService::joinJobIds)
                .orElseGet(() -> joinJobIds(m.jobIds()));
        String fingerprint = LedgerSqlSupport.sha256Hex("switch_main_jobs:v1:" + player + ":"
                + m.switchMode() + ":" + m.targetDayKey() + ":" + jobCsv);
        MutationOutcome outcome = executeMutation(conn -> {
            Instant acceptedAt = clock.now();
            long acceptedMs = acceptedAt.toEpochMilli();
            String acceptedDay = LifeClock.dayKey(acceptedAt);
            if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
                return MutationOutcome.rejected(REASON_CLOCK_REGRESSION_BLOCKED,
                        profileVersion(conn, player));
            }
            ensureBootstrap(conn, player, acceptedMs);
            ProfileData profile = loadProfile(conn, player);
            long current = profile.stateVersion();
            String prefixed = RequestJournalService.c2sRequestId(m.requestId());
            String kind = m.switchMode() == 1 ? "paid_main_switch_quote" : "free_main_switch";
            RequestJournalService.JournalRow existing =
                    RequestJournalService.loadInTx(conn, player, prefixed);
            RequestJournalService.JournalMatch match =
                    RequestJournalService.classify(existing, kind, fingerprint);
            if (match == RequestJournalService.JournalMatch.MATCH) {
                return replayOutcome(existing, current);
            }
            if (match == RequestJournalService.JournalMatch.CONFLICT) {
                insertConflictAudit(conn, prefixed, player);
                return MutationOutcome.rejected(REASON_REQUEST_ID_CONFLICT, current);
            }
            if (m.switchMode() == 1) {
                return MutationOutcome.rejected(REASON_FEATURE_DISABLED_PAID_SWITCH, current);
            }
            if (m.expectedVersion() != current) {
                return MutationOutcome.rejected(REASON_STALE_STATE_VERSION, current);
            }
            if (!acceptedDay.equals(m.targetDayKey())) {
                return MutationOutcome.rejected(REASON_DAY_KEY_MISMATCH, current);
            }
            if (normalized.isEmpty()) {
                return MutationOutcome.rejected(REASON_INVALID_JOB_IDS, current);
            }
            List<Integer> jobIds = normalized.get();
            List<Integer> currentMains = mainJobIds(profile);
            if (currentMains.equals(jobIds)) {
                return MutationOutcome.confirmed(current, false);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_free_switch_usage(player_uuid, day_key, request_id, "
                            + "accepted_at_ms) VALUES(?,?,?,?)")) {
                ps.setString(1, player);
                ps.setString(2, acceptedDay);
                ps.setString(3, prefixed);
                ps.setLong(4, acceptedMs);
                ps.executeUpdate();
            } catch (SQLException duplicate) {
                if (isUniqueViolation(duplicate)) {
                    return MutationOutcome.rejected(REASON_FREE_SWITCH_ALREADY_USED, current);
                }
                throw duplicate;
            }
            Set<Integer> affected = new HashSet<>(currentMains);
            for (int jobId : jobIds) {
                if (!affected.remove(jobId)) {
                    affected.add(jobId);
                }
            }
            Integer main0 = jobIds.size() > 0 ? jobIds.get(0) : null;
            Integer main1 = jobIds.size() > 1 ? jobIds.get(1) : null;
            long post = Math.addExact(current, 1L);
            long postMainJobs = Math.addExact(profile.mainJobsVersion(), 1L);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE life_profiles SET main_job_0=?, main_job_1=?, state_version=?, "
                            + "main_jobs_version=?, updated_at_ms=? WHERE player_uuid=?")) {
                setNullableInt(ps, 1, main0);
                setNullableInt(ps, 2, main1);
                ps.setLong(3, post);
                ps.setLong(4, postMainJobs);
                ps.setLong(5, acceptedMs);
                ps.setString(6, player);
                ps.executeUpdate();
            }
            for (int jobId : affected) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_job_progress SET skill_assign_version="
                                + "skill_assign_version+1 WHERE player_uuid=? AND job_id=?")) {
                    ps.setString(1, player);
                    ps.setInt(2, jobId);
                    ps.executeUpdate();
                }
            }
            insertJournal(conn, player, prefixed, "free_main_switch", fingerprint, current, post,
                    acceptedMs, acceptedDay, REASON_OK,
                    "{\"outcome\":1,\"reasonCode\":\"" + REASON_OK + "\",\"postVersion\":" + post
                            + ",\"jobIds\":\"" + jobCsv + "\"}");
            LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
            return MutationOutcome.confirmed(post, true);
        });
        return framesWithState(playerId, gens, m.requestId(), outcome, true);
    }

    private List<OutboundFrame> handleAssign(UUID playerId, SessionGens gens,
                                             LifeWireCodec.AssignSkill m) {
        String player = playerId.toString();
        String fingerprint = LedgerSqlSupport.sha256Hex("assign_skill:v1:" + player + ":"
                + m.jobId() + ":" + m.slot() + ":" + m.skillOrdinal());
        MutationOutcome outcome = executeMutation(conn -> {
            Instant acceptedAt = clock.now();
            long acceptedMs = acceptedAt.toEpochMilli();
            String acceptedDay = LifeClock.dayKey(acceptedAt);
            if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
                return MutationOutcome.rejected(REASON_CLOCK_REGRESSION_BLOCKED,
                        profileVersion(conn, player));
            }
            ensureBootstrap(conn, player, acceptedMs);
            long current = profileVersion(conn, player);
            String prefixed = RequestJournalService.c2sRequestId(m.requestId());
            RequestJournalService.JournalRow existing =
                    RequestJournalService.loadInTx(conn, player, prefixed);
            RequestJournalService.JournalMatch match =
                    RequestJournalService.classify(existing, "assign_skill", fingerprint);
            if (match == RequestJournalService.JournalMatch.MATCH) {
                return replayOutcome(existing, current);
            }
            if (match == RequestJournalService.JournalMatch.CONFLICT) {
                insertConflictAudit(conn, prefixed, player);
                return MutationOutcome.rejected(REASON_REQUEST_ID_CONFLICT, current);
            }
            if (m.expectedVersion() != current) {
                return MutationOutcome.rejected(REASON_STALE_STATE_VERSION, current);
            }
            JobData job = loadJob(conn, player, m.jobId());
            // Catalog validation (spec 3.6.2 ASSIGN_SKILL business rule).
            int resolved = LifeSkillCatalog.resolvedSkillId(m.jobId(), m.skillOrdinal());
            if (resolved < 0 || resolved > 13) {
                return MutationOutcome.rejected(REASON_SKILL_NOT_UNLOCKED, current);
            }
            if (!LifeSkillCatalog.isSlot2Unlocked(job.level())
                    && (m.slot() == 2 || m.skillOrdinal() == 1)) {
                return MutationOutcome.rejected(REASON_SKILL_NOT_UNLOCKED, current);
            }
            int currentOrd = m.slot() == 1 ? job.slot1SkillOrd() : job.slot2SkillOrd();
            int otherOrd = m.slot() == 1 ? job.slot2SkillOrd() : job.slot1SkillOrd();
            if (m.skillOrdinal() == currentOrd) {
                return MutationOutcome.confirmed(current, false);
            }
            String setOther;
            int newOtherOrd;
            boolean swap = LifeSkillCatalog.isSlot2Unlocked(job.level())
                    && m.skillOrdinal() == otherOrd;
            if (swap) {
                setOther = m.slot() == 1 ? "slot2_skill_ord=?" : "slot1_skill_ord=?";
                newOtherOrd = currentOrd;
            } else {
                setOther = null;
                newOtherOrd = otherOrd;
            }
            String setTarget = m.slot() == 1 ? "slot1_skill_ord=?" : "slot2_skill_ord=?";
            String sql = "UPDATE life_job_progress SET " + setTarget
                    + (setOther == null ? "" : ", " + setOther)
                    + ", skill_assign_version=skill_assign_version+1 "
                    + "WHERE player_uuid=? AND job_id=?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                int idx = 1;
                ps.setInt(idx++, m.skillOrdinal());
                if (setOther != null) {
                    ps.setInt(idx++, newOtherOrd);
                }
                ps.setString(idx++, player);
                ps.setInt(idx, m.jobId());
                ps.executeUpdate();
            }
            long post = Math.addExact(current, 1L);
            updateProfileVersion(conn, player, post, acceptedMs);
            insertJournal(conn, player, prefixed, "assign_skill", fingerprint, current, post,
                    acceptedMs, acceptedDay, REASON_OK,
                    "{\"outcome\":1,\"reasonCode\":\"" + REASON_OK + "\",\"postVersion\":" + post
                            + ",\"jobId\":" + m.jobId() + ",\"slot\":" + m.slot()
                            + ",\"skillOrdinal\":" + m.skillOrdinal() + "}");
            LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
            return MutationOutcome.confirmed(post, true);
        });
        return framesWithState(playerId, gens, m.requestId(), outcome, true);
    }

    /**
     * Real {@code QUEST_CLAIM} handling (B-245b Slice 1): delegates to
     * {@link QuestClaimService#claimSlotInTx} inside this service's single
     * transaction (journal idempotency -&gt; integrity -&gt; clock -&gt; state /
     * quest-def / slot version checks -&gt; deadline + COMPLETED -&gt; atomic
     * acceptance). Only fresh {@code ACCEPTED} claims trigger the 30% life-rune
     * XP grant (from the slot's frozen {@code reward_xp}) and the outbox-change
     * callback; duplicate replays never re-fire either.
     */
    private List<OutboundFrame> handleQuestClaim(UUID playerId, SessionGens gens,
                                                 LifeWireCodec.QuestClaim m) {
        String player = playerId.toString();
        QuestClaimService.ClaimResult result = executeMutation(conn ->
                questClaimService.claimSlotInTx(conn, player, m.dayKey(), m.slot(),
                        m.requestId(), m.expectedVersion(), m.questDefVersion(),
                        m.targetVersion()));
        long latest = result.postStateVersion() >= 0L
                ? result.postStateVersion() : readStateVersionOrZero(player);
        MutationOutcome outcome;
        switch (result.outcome()) {
            case ACCEPTED -> {
                outcome = MutationOutcome.confirmed(result.postStateVersion(), true);
                if (result.rewardXp() > 0L) {
                    long runeAmount = result.rewardXp() * 30L / 100L;
                    try {
                        runeXpSpi.grantLifeRuneXp(playerId, runeAmount, "life_quest",
                                "life_quest:" + m.dayKey() + ":" + m.slot());
                    } catch (RuntimeException failure) {
                        // Post-commit notification: never fail the accepted claim on it.
                    }
                }
                try {
                    onOutboxChanged.run();
                } catch (RuntimeException failure) {
                    // Post-commit notification: never fail the accepted claim on it.
                }
            }
            case DUPLICATE_REPLAY -> outcome = MutationOutcome.confirmed(latest, false);
            default -> outcome = MutationOutcome.rejected(
                    questClaimReasonCode(result.outcome()), latest);
        }
        return framesWithState(playerId, gens, m.requestId(), outcome, true);
    }

    private static String questClaimReasonCode(QuestClaimService.Outcome outcome) {
        return switch (outcome) {
            case REQUEST_ID_CONFLICT -> REASON_REQUEST_ID_CONFLICT;
            case CLOCK_REGRESSION_BLOCKED -> REASON_CLOCK_REGRESSION_BLOCKED;
            case STALE_STATE_VERSION -> REASON_STALE_STATE_VERSION;
            case STALE_QUEST_DEF_VERSION -> REASON_STALE_QUEST_DEF_VERSION;
            case STALE_QUEST_SLOT_VERSION -> REASON_STALE_QUEST_SLOT_VERSION;
            case EXPIRED_DAY_ROLLOVER -> REASON_EXPIRED_DAY_ROLLOVER;
            case SLOT_NOT_COMPLETED -> REASON_SLOT_NOT_COMPLETED;
            case SET_NOT_FOUND -> REASON_QUEST_SET_NOT_FOUND;
            case QUEST_SET_QUARANTINED -> REASON_QUEST_SET_QUARANTINED;
            case CATALOG_UNAVAILABLE -> REASON_QUEST_CATALOG_UNAVAILABLE;
            case MAINTENANCE_BLOCKED -> REASON_CORE_MAINTENANCE_BLOCKED;
            case INVALID_SLOT -> REASON_INVALID_SLOT;
            case PENDING_UNKNOWN -> REASON_PENDING_OUTCOME_UNKNOWN;
            default -> outcome.name();
        };
    }

    /**
     * B-283 weekly-trial handling: action 0 delivers one boss-processed item
     * (the bridge removes it on the main thread and passes its kind here;
     * {@code deliveryAccepted} is true only on a fresh consume), action 1
     * selects the JOB_XP trial (progress from this week's mastery ledger),
     * action 2 claims a COMPLETED trial (+5,000 mastery XP and one proof).
     * Follows the toggle/assign flow: clock gate -> bootstrap -> journal
     * idempotency -> stale-version -> business validation; only successes are
     * journaled and bump {@code state_version}.
     */
    private C2SReply handleWeeklyTrialAction(UUID playerId, SessionGens gens,
                                             LifeWireCodec.WeeklyTrialAction m, int deliveryKind) {
        String player = playerId.toString();
        String fingerprint = LedgerSqlSupport.sha256Hex("weekly_trial:v1:" + player + ":"
                + m.jobId() + ":" + m.action());
        String kind = switch (m.action()) {
            case 0 -> "weekly_trial_boss_item";
            case 1 -> "weekly_trial_job_xp";
            default -> "weekly_trial_claim";
        };
        MutationOutcome outcome = executeMutation(conn -> {
            Instant acceptedAt = clock.now();
            long acceptedMs = acceptedAt.toEpochMilli();
            String acceptedDay = LifeClock.dayKey(acceptedAt);
            String weekKey = LifePayoutCalculator.weekKey(acceptedAt);
            if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
                return MutationOutcome.rejected(REASON_CLOCK_REGRESSION_BLOCKED,
                        profileVersion(conn, player));
            }
            ensureBootstrap(conn, player, acceptedMs);
            long current = profileVersion(conn, player);
            String prefixed = RequestJournalService.c2sRequestId(m.requestId());
            RequestJournalService.JournalRow existing =
                    RequestJournalService.loadInTx(conn, player, prefixed);
            RequestJournalService.JournalMatch match =
                    RequestJournalService.classify(existing, kind, fingerprint);
            if (match == RequestJournalService.JournalMatch.MATCH) {
                return replayOutcome(existing, current);
            }
            if (match == RequestJournalService.JournalMatch.CONFLICT) {
                insertConflictAudit(conn, prefixed, player);
                return MutationOutcome.rejected(REASON_REQUEST_ID_CONFLICT, current);
            }
            if (m.expectedVersion() != current) {
                return MutationOutcome.rejected(REASON_STALE_STATE_VERSION, current);
            }
            if (m.jobId() < 0 || m.jobId() > 6) {
                return MutationOutcome.rejected(REASON_INVALID_TRIAL_JOB, current);
            }
            if (m.action() < 0 || m.action() > 2) {
                return MutationOutcome.rejected(REASON_INVALID_TRIAL_ACTION, current);
            }
            if (m.action() == 2) {
                LifeMasteryRepository.TrialRow trial = LifeMasteryRepository.loadTrial(
                        conn, player, weekKey, m.jobId());
                if (trial == null) {
                    return MutationOutcome.rejected(REASON_TRIAL_NOT_CHOSEN, current);
                }
                if ("CLAIMED".equals(trial.status())) {
                    return MutationOutcome.rejected(REASON_TRIAL_ALREADY_CLAIMED, current);
                }
                if (!"COMPLETED".equals(trial.status())) {
                    return MutationOutcome.rejected(REASON_TRIAL_NOT_COMPLETE, current);
                }
                if (!LifeMasteryRepository.applyWeeklyClaim(conn, player, m.jobId(), weekKey,
                        acceptedMs)) {
                    return MutationOutcome.rejected(REASON_TRIAL_ALREADY_CLAIMED, current);
                }
                long post = Math.addExact(current, 1L);
                updateProfileVersion(conn, player, post, acceptedMs);
                insertJournal(conn, player, prefixed, kind, fingerprint, current, post,
                        acceptedMs, acceptedDay, REASON_OK,
                        "{\"outcome\":1,\"reasonCode\":\"" + REASON_OK + "\",\"postVersion\":" + post
                                + ",\"jobId\":" + m.jobId() + ",\"action\":2"
                                + ",\"weekKey\":\"" + weekKey + "\"}");
                LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
                return MutationOutcome.confirmed(post, true);
            }
            LifeMasteryRepository.TrialRow existingTrial = LifeMasteryRepository.loadTrial(
                    conn, player, weekKey, m.jobId());
            if (existingTrial != null) {
                return MutationOutcome.rejected(REASON_TRIAL_ALREADY_CHOSEN, current);
            }
            ProfileData profile = loadProfile(conn, player);
            if (!mainJobIds(profile).contains(m.jobId())) {
                return MutationOutcome.rejected(REASON_TRIAL_JOB_NOT_MAIN, current);
            }
            JobData job = loadJob(conn, player, m.jobId());
            if (job.level() < 100) {
                return MutationOutcome.rejected(REASON_TRIAL_MASTERY_LOCKED, current);
            }
            if (LifeMasteryRepository.countTrialsForWeek(conn, player, weekKey)
                    >= LifeMasteryCatalog.MAX_WEEKLY_TRIALS) {
                return MutationOutcome.rejected(REASON_TRIAL_MAX_SLOTS_REACHED, current);
            }
            long post = Math.addExact(current, 1L);
            String payload;
            if (m.action() == 0) {
                if (deliveryKind < 0 || deliveryKind > 2) {
                    return MutationOutcome.rejected(deliveryKind < 0
                            ? REASON_NO_VALID_BOSS_ITEM : REASON_INVALID_DELIVERY_KIND, current);
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, "
                                + "status, delivered_kind, progress_xp, chosen_at_ms, "
                                + "completed_at_ms, claimed_at_ms) "
                                + "VALUES(?,?,?, 'BOSS_ITEM', 'COMPLETED', ?, 0, ?, ?, NULL)")) {
                    ps.setString(1, player);
                    ps.setString(2, weekKey);
                    ps.setInt(3, m.jobId());
                    ps.setInt(4, deliveryKind);
                    ps.setLong(5, acceptedMs);
                    ps.setLong(6, acceptedMs);
                    ps.executeUpdate();
                }
                LifeMasteryRepository.ensureCollectionSlot(conn, player, m.jobId(), deliveryKind,
                        acceptedMs);
                payload = "{\"outcome\":1,\"reasonCode\":\"" + REASON_OK + "\",\"postVersion\":" + post
                        + ",\"jobId\":" + m.jobId() + ",\"action\":0"
                        + ",\"weekKey\":\"" + weekKey + "\",\"deliveredKind\":" + deliveryKind + "}";
            } else {
                long weekXp = LifeMasteryRepository.weekJobXp(conn, player, m.jobId(), weekKey);
                int progress = (int) Math.min(
                        (long) LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL, weekXp);
                boolean complete = progress >= LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL;
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, "
                                + "status, delivered_kind, progress_xp, chosen_at_ms, "
                                + "completed_at_ms, claimed_at_ms) "
                                + "VALUES(?,?,?, 'JOB_XP', ?, NULL, ?, ?, ?, NULL)")) {
                    ps.setString(1, player);
                    ps.setString(2, weekKey);
                    ps.setInt(3, m.jobId());
                    ps.setString(4, complete ? "COMPLETED" : "ACTIVE");
                    ps.setInt(5, progress);
                    ps.setLong(6, acceptedMs);
                    if (complete) {
                        ps.setLong(7, acceptedMs);
                    } else {
                        ps.setNull(7, java.sql.Types.INTEGER);
                    }
                    ps.executeUpdate();
                }
                payload = "{\"outcome\":1,\"reasonCode\":\"" + REASON_OK + "\",\"postVersion\":" + post
                        + ",\"jobId\":" + m.jobId() + ",\"action\":1"
                        + ",\"weekKey\":\"" + weekKey + "\",\"progressXp\":" + progress + "}";
            }
            updateProfileVersion(conn, player, post, acceptedMs);
            insertJournal(conn, player, prefixed, kind, fingerprint, current, post,
                    acceptedMs, acceptedDay, REASON_OK, payload);
            LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
            return MutationOutcome.confirmed(post, true);
        });
        boolean deliveryAccepted = m.action() == 0 && outcome.confirmed() && outcome.changed();
        return new C2SReply(framesWithState(playerId, gens, m.requestId(), outcome, true),
                deliveryAccepted);
    }

    /**
     * Records one mined block through the shared-engine
     * {@link LifeActivityService} (B-245b Slice 1). {@code materialName} is a
     * Bukkit Material name classified by {@link LifeMiningRules}; unrewardable
     * materials raise {@link IllegalArgumentException}. Each call uses a fresh
     * nonce/canonical parent, so repeated breaks of distinct blocks never
     * collide. On {@code ACCEPTED} the outbox-change callback fires (a
     * {@code COIN_PAYOUT} outbox row may now exist). Players without a quest
     * set still gain job XP / payout: quest progress simply applies to nothing.
     */
    public LifeSkillService.ActivityRecordResult recordMiningActivity(
            UUID playerId, String materialName, String worldId, int x, int y, int z,
            Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        String actionKey = LifeMiningRules.actionKeyFor(materialName);
        if (actionKey == null) {
            throw new IllegalArgumentException("material is not rewardable: " + materialName);
        }
        Set<LifeSkillService.RewardBranch> branches = productionPricing.find(actionKey)
                .map(ActionPricingTable.Pricing::eligibleBranches)
                .orElseGet(() -> LifeMiningPricing.MINING_BRANCHES);
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "mined_block",
                        List.of(worldId, x + "_" + y + "_" + z, nonce));
        String operationId = "mine:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("mined_block:v1:" + playerId + ":"
                + actionKey + ":" + worldId + ":" + x + ":" + y + ":" + z + ":" + nonce + ":"
                + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.MINER, actionKey, 1, completedAt, 1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        if (result.status() == LifeSkillService.ActivityRecordStatus.ACCEPTED) {
            try {
                onOutboxChanged.run();
            } catch (RuntimeException failure) {
                // Post-commit notification: the activity grant already landed.
            }
        }
        return result;
    }

    /**
     * Records one hand-claimed smelting batch through the shared-engine
     * {@link LifeActivityService} (B-245b Slice 2B, frozen design section
     * 3.2.2). {@code inputMaterialName} must be one of
     * {@link LifeContainerLotModel#DEFAULT_FURNACE_INPUTS} (trimmed /
     * upper-cased before lookup; anything else, including {@code null},
     * raises {@link IllegalArgumentException}) and {@code count} must be
     * 1..64. Each call uses a fresh nonce/canonical parent. On
     * {@code ACCEPTED} the outbox-change callback fires and, when the
     * {@code RUNE_XP} branch completed, the frozen reserved rune XP (30% of
     * gained job XP) is granted via {@code LifeRuneXpSpi} under source key
     * {@code life_smelt}; non-ACCEPTED results fire neither.
     */
    public LifeSkillService.ActivityRecordResult recordSmeltingActivity(
            UUID playerId, String inputMaterialName, String worldId, int x, int y, int z,
            int count, Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        String normalizedInput = inputMaterialName == null ? null
                : inputMaterialName.trim().toUpperCase(Locale.ROOT);
        if (normalizedInput == null
                || !LifeContainerLotModel.DEFAULT_FURNACE_INPUTS.contains(normalizedInput)) {
            throw new IllegalArgumentException(
                    "input material is not smeltable: " + inputMaterialName);
        }
        if (count < 1 || count > LifeContainerPricing.SMELT_MAX_COUNT) {
            throw new IllegalArgumentException("smelt count must be 1.."
                    + LifeContainerPricing.SMELT_MAX_COUNT + ": " + count);
        }
        String actionKey = LifeContainerPricing.SMELT_ACTION_KEY;
        Set<LifeSkillService.RewardBranch> branches = productionPricing.find(actionKey)
                .orElseThrow().eligibleBranches();
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "smelt_batch",
                        List.of(worldId, x + "_" + y + "_" + z, nonce));
        String operationId = "smelt:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("smelt_batch:v1:" + playerId + ":"
                + actionKey + ":" + normalizedInput + ":" + worldId + ":" + x + ":" + y + ":"
                + z + ":" + count + ":" + nonce + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.MINER, actionKey, count, completedAt, 1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        if (result.status() == LifeSkillService.ActivityRecordStatus.ACCEPTED) {
            try {
                onOutboxChanged.run();
            } catch (RuntimeException failure) {
                // Post-commit notification: the activity grant already landed.
            }
            grantReservedRuneXp(playerId, parent.canonicalString(), "life_smelt",
                    operationId, result);
        }
        return result;
    }

    /**
     * Records one hand-claimed brewing batch through the shared-engine
     * {@link LifeActivityService} (B-245b Slice 2B, frozen design section
     * 3.2.2). {@code count} must be 1..3. Each call uses a fresh
     * nonce/canonical parent. On {@code ACCEPTED} the outbox-change callback
     * fires and, when the {@code RUNE_XP} branch completed, the frozen
     * reserved rune XP (30% of gained job XP) is granted via
     * {@code LifeRuneXpSpi} under source key {@code life_brew};
     * non-ACCEPTED results fire neither.
     */
    public LifeSkillService.ActivityRecordResult recordBrewingActivity(
            UUID playerId, String worldId, int x, int y, int z, int count,
            Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        if (count < 1 || count > LifeContainerPricing.BREW_MAX_COUNT) {
            throw new IllegalArgumentException("brew count must be 1.."
                    + LifeContainerPricing.BREW_MAX_COUNT + ": " + count);
        }
        String actionKey = LifeContainerPricing.BREW_ACTION_KEY;
        Set<LifeSkillService.RewardBranch> branches = productionPricing.find(actionKey)
                .orElseThrow().eligibleBranches();
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "brew_batch",
                        List.of(worldId, x + "_" + y + "_" + z, nonce));
        String operationId = "brew:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("brew_batch:v1:" + playerId + ":"
                + actionKey + ":" + worldId + ":" + x + ":" + y + ":" + z + ":" + count + ":"
                + nonce + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.ALCHEMIST, actionKey, count, completedAt, 1,
                evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        if (result.status() == LifeSkillService.ActivityRecordStatus.ACCEPTED) {
            try {
                onOutboxChanged.run();
            } catch (RuntimeException failure) {
                // Post-commit notification: the activity grant already landed.
            }
            grantReservedRuneXp(playerId, parent.canonicalString(), "life_brew",
                    operationId, result);
        }
        return result;
    }

    /**
     * Records one mature crop harvest (B-245b Slice 3). {@code materialName}
     * must pass {@link LifeHarvestRules#isCropMaterial}; each call uses a
     * fresh nonce/canonical parent and there is no {@code RUNE_XP} branch
     * (covered by LifeRuneListener).
     */
    public LifeSkillService.ActivityRecordResult recordCropHarvestActivity(
            UUID playerId, String materialName, String worldId, int x, int y, int z,
            Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        if (!LifeHarvestRules.isCropMaterial(materialName)) {
            throw new IllegalArgumentException("material is not a rewardable crop: " + materialName);
        }
        String normalizedMaterial = materialName.trim().toUpperCase(Locale.ROOT);
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("farm_crop_harvest");
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "harvest_crop",
                        List.of(worldId, x + "_" + y + "_" + z, nonce));
        String operationId = "harvest_crop:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("harvest_crop:v1:" + playerId
                + ":farm_crop_harvest:" + normalizedMaterial + ":" + worldId + ":" + x + ":"
                + y + ":" + z + ":" + nonce + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.HARVESTER_CHEF, "farm_crop_harvest", 1, completedAt,
                1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), null, operationId);
        return result;
    }

    /**
     * Records one natural log/wood/stem break (B-245b Slice 3).
     * {@code materialName} must pass {@link LifeHarvestRules#isRewardableLog};
     * no {@code RUNE_XP} branch (covered by LifeRuneListener).
     */
    public LifeSkillService.ActivityRecordResult recordLogBreakActivity(
            UUID playerId, String materialName, String worldId, int x, int y, int z,
            Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        if (!LifeHarvestRules.isRewardableLog(materialName)) {
            throw new IllegalArgumentException("material is not a rewardable log: " + materialName);
        }
        String normalizedMaterial = materialName.trim().toUpperCase(Locale.ROOT);
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("farm_log_break");
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "harvest_log",
                        List.of(worldId, x + "_" + y + "_" + z, nonce));
        String operationId = "harvest_log:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("harvest_log:v1:" + playerId
                + ":farm_log_break:" + normalizedMaterial + ":" + worldId + ":" + x + ":" + y
                + ":" + z + ":" + nonce + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.HARVESTER_CHEF, "farm_log_break", 1, completedAt,
                1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), null, operationId);
        return result;
    }

    /**
     * Records one bamboo break (B-245b Slice 3, listener-side 40/min guard
     * applied). On {@code ACCEPTED} with a completed {@code RUNE_XP} branch
     * the frozen reserved rune XP is granted under source key
     * {@code life_bamboo}.
     */
    public LifeSkillService.ActivityRecordResult recordBambooBreakActivity(
            UUID playerId, String worldId, int x, int y, int z, Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("farm_bamboo_break");
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "harvest_bamboo",
                        List.of(worldId, x + "_" + y + "_" + z, nonce));
        String operationId = "harvest_bamboo:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("harvest_bamboo:v1:" + playerId
                + ":farm_bamboo_break:" + worldId + ":" + x + ":" + y + ":" + z + ":" + nonce
                + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.HARVESTER_CHEF, "farm_bamboo_break", 1, completedAt,
                1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), "life_bamboo", operationId);
        return result;
    }

    /**
     * Records one livestock action (breed/shear/milk, B-245b Slice 3).
     * {@code kind} must pass {@link LifeHarvestRules#isLivestockKind} and
     * {@code entityUuid} must be non-blank; the kind is part of the
     * evidence. Rune source key {@code life_livestock}.
     */
    public LifeSkillService.ActivityRecordResult recordLivestockActivity(
            UUID playerId, String kind, String worldId, String entityUuid, Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(entityUuid, "entityUuid");
        Objects.requireNonNull(completedAt, "completedAt");
        if (!LifeHarvestRules.isLivestockKind(kind)) {
            throw new IllegalArgumentException("livestock kind is not rewardable: " + kind);
        }
        if (entityUuid.isBlank()) {
            throw new IllegalArgumentException("entityUuid must be non-blank");
        }
        String normalizedKind = kind.trim().toLowerCase(Locale.ROOT);
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("farm_livestock");
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "livestock",
                        List.of(worldId, entityUuid, nonce));
        String operationId = "livestock:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("livestock:v1:" + playerId
                + ":farm_livestock:" + normalizedKind + ":" + worldId + ":" + entityUuid + ":"
                + nonce + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.HARVESTER_CHEF, "farm_livestock", 1, completedAt,
                1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), "life_livestock", operationId);
        return result;
    }

    /**
     * Records one vanilla water catch (B-245b Slice 3, Slice 4 common cast
     * parent). The parent is the shared {@code fishing:cast} shape keyed
     * only by {@code castId} (the hook entity UUID) — the same shape
     * FuguFishing custom catches use under source {@code fugu_fishing} —
     * and the evidence stays deterministic in {@code castId}/{@code worldId},
     * so re-sending the same cast is a {@code DUPLICATE} (or a mixed
     * partial while {@code QUEST_PROGRESS} is still reserved) with no
     * second grant. No {@code RUNE_XP} branch (covered by LifeRuneListener).
     * When FuguFishing handles the same cast as a custom catch, the
     * listener skips this vanilla recording entirely (dedicated priority).
     */
    public LifeSkillService.ActivityRecordResult recordVanillaFishingActivity(
            UUID playerId, String worldId, String castId, Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(castId, "castId");
        Objects.requireNonNull(completedAt, "completedAt");
        if (worldId.isBlank()) {
            // The Slice 4 parent no longer carries worldId (kept in the
            // deterministic evidence below); reject blanks explicitly.
            throw new IllegalArgumentException("worldId must be non-blank");
        }
        if (castId.isBlank()) {
            throw new IllegalArgumentException("castId must be non-blank");
        }
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("fish_vanilla_catch");
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fishing", "cast",
                        List.of(castId));
        String operationId = "fish:" + playerId + ":" + castId;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("fish_catch:v1:" + playerId
                + ":fish_vanilla_catch:" + worldId + ":" + castId);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.ANGLER, "fish_vanilla_catch", 1, completedAt,
                1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), null, operationId);
        return result;
    }

    /**
     * Records one equipment crafting batch (B-245b Slice 3). The tier is
     * derived from the result material by {@link LifeBlacksmithRules};
     * {@code count} must be 1..16. Rune source key {@code life_craft}.
     */
    public LifeSkillService.ActivityRecordResult recordCraftingActivity(
            UUID playerId, String resultMaterialName, String worldId, int count,
            Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        String actionKey = LifeBlacksmithRules.actionKeyFor(resultMaterialName);
        if (actionKey == null) {
            throw new IllegalArgumentException(
                    "craft result is not rewardable equipment: " + resultMaterialName);
        }
        if (count < 1 || count > LifeBlacksmithRules.MAX_CRAFT_COUNT) {
            throw new IllegalArgumentException("craft count must be 1.."
                    + LifeBlacksmithRules.MAX_CRAFT_COUNT + ": " + count);
        }
        String normalizedResult = resultMaterialName.trim().toUpperCase(Locale.ROOT);
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor(actionKey);
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "craft_batch",
                        List.of(worldId, normalizedResult, nonce));
        String operationId = "craft:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("craft_batch:v1:" + playerId + ":"
                + actionKey + ":" + normalizedResult + ":" + worldId + ":" + count + ":"
                + nonce + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.BLACKSMITH, actionKey, count, completedAt, 1,
                evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), "life_craft", operationId);
        return result;
    }

    /**
     * Records one rewarded building-block placement (B-245b Slice 3,
     * listener-side anti-farm guard applied). {@code materialName} must
     * pass {@link LifeArchitectRules#isBuildingBlock}; no {@code RUNE_XP}
     * branch (covered by LifeRuneListener).
     */
    public LifeSkillService.ActivityRecordResult recordArchitectPlacementActivity(
            UUID playerId, String materialName, String worldId, int x, int y, int z,
            Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        if (!LifeArchitectRules.isBuildingBlock(materialName)) {
            throw new IllegalArgumentException(
                    "material is not a rewardable building block: " + materialName);
        }
        String normalizedMaterial = materialName.trim().toUpperCase(Locale.ROOT);
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("arch_modern_place");
        String nonce = UUID.randomUUID().toString();
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "arch_place",
                        List.of(worldId, x + "_" + y + "_" + z, nonce));
        String operationId = "arch_place:" + playerId + ":" + nonce;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("arch_place:v1:" + playerId
                + ":arch_modern_place:" + normalizedMaterial + ":" + worldId + ":" + x + ":"
                + y + ":" + z + ":" + nonce + ":" + completedAt);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.ARCHITECT, "arch_modern_place", 1, completedAt,
                1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), null, operationId);
        return result;
    }

    /**
     * Records a first chunk discovery (B-245b Slice 3) through
     * {@link LifeActivityService#recordFirstDiscovery}: the same player in
     * the same chunk is a {@code DUPLICATE} with no second grant. Parent,
     * operation and evidence are deterministic. Rune source key
     * {@code life_explore_chunk}.
     */
    public LifeSkillService.ActivityRecordResult recordFirstDiscoveryActivity(
            UUID playerId, UUID worldUuid, int chunkX, int chunkZ, Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldUuid, "worldUuid");
        Objects.requireNonNull(completedAt, "completedAt");
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("explore_chunk");
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("explorer", "chunk",
                        List.of(playerId.toString(), worldUuid.toString(),
                                chunkX + "_" + chunkZ));
        String operationId = "explore_chunk:" + playerId + ":" + worldUuid + ":"
                + chunkX + "_" + chunkZ;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("explore_chunk:v1:" + playerId
                + ":explore_chunk:" + worldUuid + ":" + chunkX + "_" + chunkZ);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.EXPLORER, "explore_chunk", 1, completedAt, 1,
                evidenceDigest);
        LifeSkillService.ActivityRecordResult result =
                activityService.recordFirstDiscovery(event, worldUuid, chunkX, chunkZ);
        notifyAccepted(playerId, result, parent.canonicalString(), "life_explore_chunk",
                operationId);
        return result;
    }

    /**
     * Records a first natural loot-chest opening at a coordinate
     * (B-245b Slice 3). Parent, operation and evidence are deterministic,
     * so re-sending the same player/world/coordinate is a
     * {@code DUPLICATE}. Rune source key {@code life_explore_chest}.
     */
    public LifeSkillService.ActivityRecordResult recordLootChestActivity(
            UUID playerId, String worldId, int x, int y, int z, Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("explore_loot_chest");
        String coord = x + "_" + y + "_" + z;
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "loot_chest",
                        List.of(playerId.toString(), worldId, coord));
        String operationId = "explore_chest:" + playerId + ":" + worldId + ":" + coord;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("loot_chest:v1:" + playerId
                + ":explore_loot_chest:" + worldId + ":" + x + ":" + y + ":" + z);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.EXPLORER, "explore_loot_chest", 1, completedAt,
                1, evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), "life_explore_chest",
                operationId);
        return result;
    }

    /**
     * Records one completed suspicious-block brush at a coordinate
     * (B-245b Slice 3). Parent, operation and evidence are deterministic,
     * so re-sending the same player/world/coordinate is a
     * {@code DUPLICATE}. Rune source key {@code life_explore_brush}.
     */
    public LifeSkillService.ActivityRecordResult recordBrushActivity(
            UUID playerId, String worldId, int x, int y, int z, Instant completedAt) {
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(completedAt, "completedAt");
        Set<LifeSkillService.RewardBranch> branches = eligibleBranchesFor("explore_brush");
        String coord = x + "_" + y + "_" + z;
        LifeSkillService.CanonicalParentId parent =
                new LifeSkillService.CanonicalParentId("fugu_life", "brush_relic",
                        List.of(playerId.toString(), worldId, coord));
        String operationId = "explore_brush:" + playerId + ":" + worldId + ":" + coord;
        String evidenceDigest = LedgerSqlSupport.sha256Hex("brush_relic:v1:" + playerId
                + ":explore_brush:" + worldId + ":" + x + ":" + y + ":" + z);
        LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                "fugu_life", operationId, parent, branches, playerId,
                LifeSkillService.LifeJobKey.EXPLORER, "explore_brush", 1, completedAt, 1,
                evidenceDigest);
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        notifyAccepted(playerId, result, parent.canonicalString(), "life_explore_brush",
                operationId);
        return result;
    }

    // ---------- external SPI (B-245b Slice 4: FuguFishing connection) ----------

    /**
     * Returns the external {@link LifeSkillService} provider registered with
     * Bukkit's {@code ServicesManager} by {@code FuguLifePlugin} (cached:
     * repeated calls return the same provider). Queries delegate to the
     * internal {@link LifeActivityService}; {@code recordActivity} routes
     * through {@link #recordExternalActivity} and
     * {@code backfillReservedBranches} through
     * {@link #backfillExternalBranches}, so the outbox-change callback and
     * reserved rune-XP return fire exactly once per accepted external
     * activity (Slice 4 custom fishing catches carry no {@code RUNE_XP}
     * branch, so the rune return simply never fires for them).
     */
    public LifeSkillService externalSkillService() {
        LifeSkillService provider = externalSkillServiceProvider;
        if (provider == null) {
            synchronized (this) {
                provider = externalSkillServiceProvider;
                if (provider == null) {
                    provider = new ExternalSkillServiceProvider();
                    externalSkillServiceProvider = provider;
                }
            }
        }
        return provider;
    }

    /**
     * Records one external-plugin activity (Slice 4) through the shared
     * {@link LifeActivityService}. Only an {@code ACCEPTED} result fires
     * the outbox-change callback (exceptions swallowed: the activity grant
     * already landed) and, when the {@code RUNE_XP} branch completed with
     * {@code reserved_rune_xp > 0} (both re-checked inside
     * {@link #grantReservedRuneXp}), grants the frozen rune XP under source
     * key {@code "life_" + event.actionKey()}.
     */
    public LifeSkillService.ActivityRecordResult recordExternalActivity(
            LifeSkillService.LifeActivityEvent event) {
        requireOpen();
        Objects.requireNonNull(event, "event");
        LifeSkillService.ActivityRecordResult result = activityService.recordActivity(event);
        if (result.status() == LifeSkillService.ActivityRecordStatus.ACCEPTED) {
            try {
                onOutboxChanged.run();
            } catch (RuntimeException failure) {
                // Post-commit notification: the activity grant already landed.
            }
            grantReservedRuneXp(event.playerId(), event.parentId().canonicalString(),
                    "life_" + event.actionKey(), event.operationId(), result);
        }
        return result;
    }

    /**
     * Backfills previously reserved branches for an external-plugin
     * activity (Slice 4) through the shared {@link LifeActivityService}.
     * Only an {@code ACCEPTED} result fires the outbox-change callback.
     */
    public LifeSkillService.ActivityRecordResult backfillExternalBranches(
            LifeSkillService.BackfillRequest request) {
        requireOpen();
        Objects.requireNonNull(request, "request");
        LifeSkillService.ActivityRecordResult result =
                activityService.backfillReservedBranches(request);
        if (result.status() == LifeSkillService.ActivityRecordStatus.ACCEPTED) {
            try {
                onOutboxChanged.run();
            } catch (RuntimeException failure) {
                // Post-commit notification: the activity grant already landed.
            }
        }
        return result;
    }

    /**
     * Records one strict attributed activity (B-302 R4-F/R5-F, currently the {@code fugu_minions}
     * JOB_XP-only path) through the shared {@link LifeActivityService}. Only a {@code CONFIRMED}
     * result fires the outbox-change callback; duplicates and every non-confirming outcome
     * (day mismatch, rejection, temporary block, quarantine) fire neither the callback nor any
     * rune grant, because the attributed path is JOB_XP-only by contract.
     */
    public AttributedActivityResult recordAttributedExternalActivity(
            AttributedActivityRequest request) {
        requireOpen();
        Objects.requireNonNull(request, "request");
        AttributedActivityResult result =
                activityService.recordAttributedActivity(request);
        if (result.status() == AttributedActivityResult.Status.CONFIRMED) {
            try {
                onOutboxChanged.run();
            } catch (RuntimeException failure) {
                // Post-commit notification: the activity grant already landed.
            }
        }
        return result;
    }

    /** {@link LifeSkillService} provider handed to other plugins (Slice 4). */
    private final class ExternalSkillServiceProvider implements LifeSkillService {

        /**
         * External providers return 0 on DB failure/close so callers can
         * disable bonuses (fail-closed); the internal {@code getJobLevel}
         * default-Lv1 contract is unchanged.
         */
        @Override
        public int getJobLevel(UUID playerId, LifeSkillService.LifeJobKey job) {
            return activityService.getJobLevelOrZero(playerId, job);
        }

        @Override
        public boolean isMainJob(UUID playerId, LifeSkillService.LifeJobKey job) {
            return activityService.isMainJob(playerId, job);
        }

        @Override
        public List<LifeSkillService.LifeJobKey> getMainJobs(UUID playerId) {
            return activityService.getMainJobs(playerId);
        }

        @Override
        public LifeSkillService.LifeProfileSnapshot getProfile(UUID playerId) {
            return activityService.getProfile(playerId);
        }

        @Override
        public LifeSkillService.ActivityRecordResult recordActivity(
                LifeSkillService.LifeActivityEvent event) {
            return recordExternalActivity(event);
        }

        @Override
        public LifeSkillService.ActivityRecordResult backfillReservedBranches(
                LifeSkillService.BackfillRequest request) {
            return backfillExternalBranches(request);
        }

        @Override
        public AttributedActivityResult recordAttributedActivity(
                AttributedActivityRequest request) {
            return recordAttributedExternalActivity(request);
        }
    }

    private Set<LifeSkillService.RewardBranch> eligibleBranchesFor(String actionKey) {
        return productionPricing.find(actionKey).orElseThrow().eligibleBranches();
    }

    /**
     * Shared post-commit handling for Slice 3 recordings: only an
     * {@code ACCEPTED} result fires the outbox callback and (when a rune
     * source key is given) the frozen 30% rune XP grant; duplicates and
     * rejections fire neither, preventing double grants.
     */
    private void notifyAccepted(UUID playerId, LifeSkillService.ActivityRecordResult result,
                                String canonicalParentId, String runeSourceKey,
                                String operationId) {
        if (result.status() != LifeSkillService.ActivityRecordStatus.ACCEPTED) {
            return;
        }
        try {
            onOutboxChanged.run();
        } catch (RuntimeException failure) {
            // Post-commit notification: the activity grant already landed.
        }
        if (runeSourceKey != null) {
            grantReservedRuneXp(playerId, canonicalParentId, runeSourceKey, operationId, result);
        }
    }

    /**
     * Grants the frozen 30% life-rune XP for an ACCEPTED container activity
     * whose {@code RUNE_XP} branch completed (Slice 2B): reads
     * {@code reserved_rune_xp} from the same DB and forwards it via
     * {@link LifeRuneXpSpi}. A failed/zero read skips the grant and an SPI
     * failure never fails the already-recorded activity.
     */
    private void grantReservedRuneXp(UUID playerId, String canonicalParentId,
                                     String sourceKey, String operationId,
                                     LifeSkillService.ActivityRecordResult result) {
        LifeSkillService.BranchOutcome runeOutcome =
                result.branchOutcomes().get(LifeSkillService.RewardBranch.RUNE_XP);
        if (runeOutcome == null
                || runeOutcome.state() != LifeSkillService.BranchState.COMPLETED) {
            return;
        }
        long amount;
        try {
            Long reserved = engine.read(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT reserved_rune_xp FROM life_activity_branch_reservations "
                                + "WHERE canonical_parent_id=? AND reward_branch='RUNE_XP'")) {
                    ps.setString(1, canonicalParentId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getLong(1) : 0L;
                    }
                }
            }).get();
            amount = reserved == null ? 0L : reserved;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception failure) {
            return;
        }
        if (amount <= 0L) {
            return;
        }
        try {
            runeXpSpi.grantLifeRuneXp(playerId, amount, sourceKey, operationId);
        } catch (RuntimeException failure) {
            // Post-commit notification: the activity grant already landed.
        }
    }

    private List<OutboundFrame> handleDisabled(UUID playerId, SessionGens gens, String requestId,
                                               long expectedVersion, String kind, String fingerprint) {
        String player = playerId.toString();
        MutationOutcome outcome = executeMutation(conn -> {
            Instant acceptedAt = clock.now();
            long acceptedMs = acceptedAt.toEpochMilli();
            String acceptedDay = LifeClock.dayKey(acceptedAt);
            if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
                return MutationOutcome.rejected(REASON_CLOCK_REGRESSION_BLOCKED,
                        profileVersion(conn, player));
            }
            ensureBootstrap(conn, player, acceptedMs);
            long current = profileVersion(conn, player);
            String prefixed = RequestJournalService.c2sRequestId(requestId);
            RequestJournalService.JournalRow existing =
                    RequestJournalService.loadInTx(conn, player, prefixed);
            RequestJournalService.JournalMatch match =
                    RequestJournalService.classify(existing, kind, fingerprint);
            if (match == RequestJournalService.JournalMatch.MATCH) {
                return replayOutcome(existing, current);
            }
            if (match == RequestJournalService.JournalMatch.CONFLICT) {
                insertConflictAudit(conn, prefixed, player);
                return MutationOutcome.rejected(REASON_REQUEST_ID_CONFLICT, current);
            }
            return MutationOutcome.rejected(REASON_FEATURE_DISABLED, current);
        });
        return framesWithState(playerId, gens, requestId, outcome, false);
    }

    // ---------- consent verification adapter ----------

    /**
     * Issues one verification consent (Wave 3 UI check only; effects stay OFF).
     * Requires both players to have registered sessions. Returned frames are
     * recipient-addressed: CONSENT_PROMPT to the beneficiary and the drained
     * PENDING CONSENT_STATUS to the caster.
     *
     * @throws IllegalStateException when issuance is rejected (already active,
     *         clock blocked, sessions missing, ...)
     */
    public ConsentIssueVerification issueConsentForVerification(UUID caster, UUID beneficiary,
                                                                int jobId, int slot) {
        requireOpen();
        Objects.requireNonNull(caster, "caster");
        Objects.requireNonNull(beneficiary, "beneficiary");
        if (caster.equals(beneficiary)) {
            throw new IllegalArgumentException("caster and beneficiary must differ");
        }
        BindingKey key = new BindingKey(caster, beneficiary, jobId, slot);
        SessionGens casterGens = sessions.get(caster) == null ? null : sessions.get(caster).gens();
        SessionGens beneficiaryGens = sessions.get(beneficiary) == null ? null
                : sessions.get(beneficiary).gens();
        if (casterGens == null || beneficiaryGens == null) {
            throw new IllegalStateException(
                    "consent verification requires registered sessions for caster and beneficiary");
        }
        String casterStr = caster.toString();
        long acceptedMs = clock.now().toEpochMilli();
        JobData job;
        ProfileData profile;
        try {
            JobData[] holder = new JobData[1];
            ProfileData[] profileHolder = new ProfileData[1];
            boolean[] clockBlocked = new boolean[1];
            engine.execute(conn -> {
                Instant acceptedAt = clock.now();
                if (LifeDatabase.isClockRegressed(conn, acceptedAt.toEpochMilli(),
                        LifeClock.dayKey(acceptedAt))) {
                    clockBlocked[0] = true;
                    return null;
                }
                ensureBootstrap(conn, casterStr, acceptedMs);
                holder[0] = loadJob(conn, casterStr, jobId);
                profileHolder[0] = loadProfile(conn, casterStr);
                return null;
            });
            if (clockBlocked[0]) {
                throw new IllegalStateException(
                        "consent verification issuance rejected: CLOCK_REGRESSION_BLOCKED");
            }
            job = holder[0];
            profile = profileHolder[0];
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("consent verification bootstrap failed", e);
        }
        boolean isMain = mainJobIds(profile).contains(jobId);
        boolean evolved = LifeSkillCatalog.isEvolved(job.level(), isMain);
        int currentOrd = slot == 1 ? job.slot1SkillOrd() : job.slot2SkillOrd();
        int resolvedSkillId = LifeSkillCatalog.resolvedSkillId(jobId, currentOrd);
        UUID partyId = UUID.nameUUIDFromBytes(("life-party-verify:" + caster + ":" + beneficiary)
                .getBytes(StandardCharsets.UTF_8));
        long partyCreatedAt = Math.max(1L, acceptedMs);
        PartyMembershipSnapshot party = new PartyMembershipSnapshot(partyId, partyCreatedAt,
                List.of(caster, beneficiary), 1L, 1L, 1L);
        String targetRef = "player:" + beneficiary;
        String consentId = "con-verify-" + consentSerial.incrementAndGet();
        ConsentIssueRequest request = new ConsentIssueRequest(key, consentId,
                casterGens.sessionGen(), beneficiaryGens.sessionGen(),
                casterGens.worldTransitionGen(), beneficiaryGens.worldTransitionGen(),
                resolvedSkillId, evolved, job.skillAssignVersion(), 1, targetRef,
                beneficiaryGens.worldId(), party, ConsentService.DEFAULT_CONSENT_TTL_MS,
                false, 0L);
        ConsentService.IssueResult result;
        try {
            result = consentService.issueConsent(request);
        } catch (RuntimeException e) {
            throw new IllegalStateException("consent verification issuance failed: "
                    + e.getMessage(), e);
        }
        if (result.outcome() != ConsentService.Outcome.CONFIRMED || result.record() == null) {
            throw new IllegalStateException("consent verification issuance rejected: "
                    + result.reasonCode());
        }
        ConsentRecord record = result.record();
        LifeWireCodec.ConsentPrompt prompt = new LifeWireCodec.ConsentPrompt(
                beneficiaryGens.sessionGen(), beneficiaryGens.worldTransitionGen(),
                record.casterSessionGen(), record.casterWorldTransitionGen(),
                record.consentId(), record.consentGen(), record.effectBindingEpoch(),
                record.casterUuid(), record.beneficiaryUuid(), record.jobId(), record.slot(),
                record.resolvedSkillId(), record.skillAssignVersion(), record.targetKind(),
                record.targetRef(), record.membershipSnapshotHash(), record.expiresAtMs());
        byte[] promptFrame = LifeWireCodec.encode(prompt);
        List<OutboundFrame> frames = new ArrayList<>();
        frames.add(new OutboundFrame(beneficiary, promptFrame));
        frames.addAll(drainConsentStatusFrames());
        return new ConsentIssueVerification(promptFrame, record.consentId(),
                record.consentGen(), record.effectBindingEpoch(), frames);
    }

    /**
     * Drains caster-directed consent status events and encodes each as a
     * CONSENT_STATUS frame addressed to that event's caster, enclosed in the
     * caster's current session/world generations.
     */
    private List<OutboundFrame> drainConsentStatusFrames() {
        List<ConsentStatusEvent> events = consentService.drainConsentStatusEvents();
        List<OutboundFrame> out = new ArrayList<>(events.size());
        for (ConsentStatusEvent event : events) {
            SessionState casterState = sessions.get(event.casterUuid());
            SessionGens casterGens = casterState == null ? null : casterState.gens();
            long envSession = casterGens != null ? casterGens.sessionGen()
                    : event.casterSessionGen();
            long envWorld = casterGens != null ? casterGens.worldTransitionGen()
                    : event.casterWorldTransitionGen();
            LifeWireCodec.ConsentStatus status = new LifeWireCodec.ConsentStatus(
                    envSession, envWorld, event.consentId(), event.consentGen(),
                    event.effectBindingEpoch(), event.casterUuid(), event.beneficiaryUuid(),
                    event.jobId(), event.slot(), event.resolvedSkillId(),
                    event.skillAssignVersion(), event.consentState(),
                    event.expiresAtMs(), event.effectExpiresAtMs());
            out.add(new OutboundFrame(event.casterUuid(), LifeWireCodec.encode(status)));
        }
        return List.copyOf(out);
    }

    private List<OutboundFrame> handleConsent(UUID playerId, SessionGens gens,
                                              LifeWireCodec.ConsentResponse m) {
        long latest = readStateVersionOrZero(playerId.toString());
        Optional<ConsentRecord> found = consentService.findByConsentId(m.consentId());
        if (found.isEmpty()) {
            return List.of(new OutboundFrame(playerId, actionResultFrame(gens, m.requestId(),
                    OUTCOME_REJECTED, REASON_CONSENT_NOT_FOUND, latest)));
        }
        ConsentDecision decision;
        try {
            decision = ConsentDecision.fromWire(m.decision());
        } catch (IllegalArgumentException e) {
            return List.of(new OutboundFrame(playerId, actionResultFrame(gens, m.requestId(),
                    OUTCOME_REJECTED, REASON_CONSENT_NOT_FOUND, latest)));
        }
        ConsentService.ResponseResult result;
        try {
            result = consentService.handleConsentResponse(new ConsentResponseRequest(
                    playerId, m.requestId(), m.consentId(), m.consentGen(),
                    m.expectedEffectBindingEpoch(), decision));
        } catch (RuntimeException e) {
            return List.of(new OutboundFrame(playerId, actionResultFrame(gens, m.requestId(),
                    OUTCOME_REJECTED, "INTERNAL_ERROR", latest)));
        }
        int outcomeWire = result.outcome() == ConsentService.Outcome.CONFIRMED
                ? OUTCOME_CONFIRMED : OUTCOME_REJECTED;
        List<OutboundFrame> out = new ArrayList<>(3);
        out.add(new OutboundFrame(playerId, actionResultFrame(gens, m.requestId(), outcomeWire,
                result.reasonCode(), latest)));
        // Caster-directed status (APPROVE/DENY/REVOKE transitions) goes to the
        // caster, never to the responder unless the responder is the caster.
        out.addAll(drainConsentStatusFrames());
        return List.copyOf(out);
    }

    // ---------- production catalog v1 (former verification catalog) ----------

    /**
     * Production quest catalog v1 (B-245b Slice 1: the Wave 3 verification
     * catalog promoted unchanged): tier goals/rewards are the frozen amounts
     * (tier0 10 / 100000 minor / 250 XP, tier1 5 / 250000 / 600, tier2
     * 3 / 400000 / 1200) under {@code questDefVersion=1} /
     * {@code taxPolicyVersion="v1"}. Template ids follow the existing
     * {@code b_}/{@code i_}/{@code e_} pattern and cover every job per tier so
     * deterministic drawing never starves.
     */
    public static List<LifeQuestDrawer.QuestCandidate> productionCatalog() {
        return List.of(
                candidate(0, 0, "b_miner_coal", 10, 100_000L, 250L),
                candidate(0, 0, "b_miner_stone", 10, 100_000L, 250L),
                candidate(0, 1, "b_chef_wheat", 10, 100_000L, 250L),
                candidate(0, 2, "b_fish_perch", 10, 100_000L, 250L),
                candidate(0, 3, "b_smith_coal", 10, 100_000L, 250L),
                candidate(0, 4, "b_alch_herb", 10, 100_000L, 250L),
                candidate(0, 5, "b_arch_stone", 10, 100_000L, 250L),
                candidate(0, 6, "b_explore_map", 10, 100_000L, 250L),
                candidate(1, 0, "i_miner_iron", 5, 250_000L, 600L),
                candidate(1, 1, "i_chef_feast", 5, 250_000L, 600L),
                candidate(1, 2, "i_fish_koi", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_anvil", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_iron", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_repair", 5, 250_000L, 600L),
                candidate(1, 4, "i_alch_elixir", 5, 250_000L, 600L),
                candidate(1, 5, "i_arch_bridge", 5, 250_000L, 600L),
                candidate(1, 6, "i_explore_relic", 5, 250_000L, 600L),
                candidate(2, 0, "e_miner_diamond", 3, 400_000L, 1_200L),
                candidate(2, 1, "e_chef_golden", 3, 400_000L, 1_200L),
                candidate(2, 2, "e_fish_leviathan", 3, 400_000L, 1_200L),
                candidate(2, 3, "e_smith_meteor", 3, 400_000L, 1_200L),
                candidate(2, 4, "e_alch_brew", 3, 400_000L, 1_200L),
                candidate(2, 5, "e_arch_build", 3, 400_000L, 1_200L),
                candidate(2, 6, "e_explore_abyss", 3, 400_000L, 1_200L));
    }

    /** The verification catalog is the production catalog (same 24 candidates). */
    public static List<LifeQuestDrawer.QuestCandidate> verificationCatalog() {
        return productionCatalog();
    }

    public static String productionCatalogFingerprint() {
        return LifeQuestDrawer.catalogFingerprintSha256(
                PRODUCTION_QUEST_DEF_VERSION, productionCatalog());
    }

    public static String verificationCatalogFingerprint() {
        return productionCatalogFingerprint();
    }

    private static LifeQuestDrawer.QuestCandidate candidate(int tier, int job, String template,
                                                            int goal, long rewardMinor,
                                                            long rewardXp) {
        return new LifeQuestDrawer.QuestCandidate(
                LifeQuestDrawer.QuestTier.fromOrdinal(tier), LifeJobId.fromOrdinal(job),
                template, goal, rewardMinor, rewardXp);
    }

    // ---------- DB helpers (writer-thread only) ----------

    private interface TxBody<T> {
        T run(Connection conn) throws Exception;
    }

    private <T> T executeMutation(TxBody<T> body) {
        try {
            return engine.execute(body::run);
        } catch (Exception e) {
            throw new IllegalStateException("life companion ui transaction failed", e);
        }
    }

    /** Read-only snapshot load ({@code engine.read}); never bootstraps or seeds. */
    private SnapshotData loadSnapshotReadOnly(UUID playerId) {
        String player = playerId.toString();
        String dayKey = LifeClock.dayKey(clock.now());
        try {
            return engine.read(conn -> loadSnapshot(conn, player, dayKey)).get();
        } catch (Exception e) {
            throw new IllegalStateException("life companion ui snapshot load failed", e);
        }
    }

    private static void ensureBootstrap(Connection conn, String player, long acceptedMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, payout_carry_rem, updated_at_ms) "
                        + "VALUES(?,0,0,0,?)")) {
            ps.setString(1, player);
            ps.setLong(2, acceptedMs);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_job_progress(player_uuid, job_id, level, "
                        + "xp_in_level, total_xp, xp_carry_rem, slot1_skill_ord, "
                        + "slot2_skill_ord, skill_assign_version) "
                        + "VALUES(?, ?,1,0,0,0,0,0,0)")) {
            for (int jobId = 0; jobId <= 6; jobId++) {
                ps.setString(1, player);
                ps.setInt(2, jobId);
                ps.executeUpdate();
            }
        }
    }

    /**
     * Seeds today's production quest set if absent. On seeding, the same
     * transaction bumps {@code life_profiles.state_version} by 1, journals
     * {@code qgen:<dayKey>} with the real prev/post versions, and upserts
     * {@code life_clock_state}. Returns {@code true} when seeded.
     */
    private static boolean seedProductionSetIfAbsent(Connection conn, UUID playerUuid,
                                                       String player, String dayKey,
                                                       long acceptedMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM life_daily_quest_sets "
                        + "WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(1) > 0L) {
                    return false;
                }
            }
        }
        ProfileData profile = loadProfile(conn, player);
        LifeJobId initialMain0 = profile.mainJob0() == null ? null
                : LifeJobId.fromOrdinal(profile.mainJob0());
        LifeJobId initialMain1 = profile.mainJob1() == null ? null
                : LifeJobId.fromOrdinal(profile.mainJob1());
        List<LifeQuestDrawer.QuestCandidate> drawn = LifeQuestDrawer.drawInitial(
                dayKey, playerUuid, PRODUCTION_QUEST_DEF_VERSION,
                initialMain0, initialMain1, productionCatalog());
        int bonusTarget = LifeQuestDrawer.bonusTargetJob(
                initialMain0, drawn.get(0).jobId()).ordinal();
        String fingerprint = productionCatalogFingerprint();
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_daily_quest_sets(player_uuid, day_key, quest_def_version, "
                        + "catalog_fingerprint_sha256, tax_policy_version, initial_main_job_0, "
                        + "initial_main_job_1, bonus_target_job) VALUES(?,?,?,?,?,?,?,?)")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            ps.setInt(3, PRODUCTION_QUEST_DEF_VERSION);
            ps.setString(4, fingerprint);
            ps.setString(5, PRODUCTION_TAX_POLICY_VERSION);
            setNullableInt(ps, 6, profile.mainJob0());
            setNullableInt(ps, 7, profile.mainJob1());
            ps.setInt(8, bonusTarget);
            ps.executeUpdate();
        }
        StringBuilder templates = new StringBuilder();
        for (int slot = 0; slot <= 2; slot++) {
            LifeQuestDrawer.QuestCandidate c = drawn.get(slot);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, job_id, "
                            + "initial_template_id, template_id, goal, progress, reward_minor, "
                            + "reward_xp, status) VALUES(?,?,?,?,?,?,?,?,?,?,?,0)")) {
                ps.setString(1, player);
                ps.setString(2, dayKey);
                ps.setInt(3, slot);
                ps.setInt(4, slot);
                ps.setInt(5, c.jobOrdinal());
                ps.setString(6, c.templateId());
                ps.setString(7, c.templateId());
                ps.setInt(8, c.goal());
                ps.setInt(9, 0);
                ps.setLong(10, c.rewardMinor());
                ps.setLong(11, c.rewardXp());
                ps.executeUpdate();
            }
            if (slot > 0) {
                templates.append(',');
            }
            templates.append('"').append(QuestPayloadJson.escape(c.templateId())).append('"');
        }
        String payload = "{\"dayKey\":\"" + QuestPayloadJson.escape(dayKey)
                + "\",\"questDefVersion\":" + PRODUCTION_QUEST_DEF_VERSION
                + ",\"catalogFingerprintSha256\":\"" + fingerprint + "\""
                + ",\"taxPolicyVersion\":\"" + PRODUCTION_TAX_POLICY_VERSION + "\""
                + ",\"initialTemplateIds\":[" + templates + "]"
                + ",\"bonusTargetJob\":" + bonusTarget + "}";
        long prevVersion = profile.stateVersion();
        long postVersion = Math.addExact(prevVersion, 1L);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_profiles SET state_version=?, updated_at_ms=? "
                        + "WHERE player_uuid=?")) {
            ps.setLong(1, postVersion);
            ps.setLong(2, acceptedMs);
            ps.setString(3, player);
            ps.executeUpdate();
        }
        RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                player, RequestJournalService.qgenRequestId(dayKey), "quest_generate",
                LedgerSqlSupport.newTxAttemptToken(),
                LedgerSqlSupport.sha256Hex("qgen:" + dayKey + ":" + player + ":" + fingerprint),
                prevVersion, postVersion, acceptedMs, dayKey, "ACCEPTED", payload));
        LifeDatabase.upsertClock(conn, acceptedMs, dayKey);
        return true;
    }

    private static SnapshotData loadSnapshot(Connection conn, String player, String dayKey)
            throws SQLException {
        ProfileData profile = loadProfile(conn, player);
        List<JobData> jobs = new ArrayList<>(7);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT job_id, level, xp_in_level, total_xp, slot1_skill_ord, "
                        + "slot2_skill_ord, skill_assign_version FROM life_job_progress "
                        + "WHERE player_uuid=? ORDER BY job_id")) {
            ps.setString(1, player);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    jobs.add(new JobData(rs.getInt(1), rs.getInt(2), rs.getLong(3),
                            rs.getLong(4), rs.getInt(5), rs.getInt(6), rs.getLong(7)));
                }
            }
        }
        QuestSetData set = null;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT quest_def_version, bonus_target_job, reroll_used, rerolled_slot "
                        + "FROM life_daily_quest_sets WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    set = new QuestSetData(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                            LedgerSqlSupport.getNullableInt(rs, 4));
                }
            }
        }
        List<QuestData> quests = new ArrayList<>(3);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT slot, tier, job_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status, quest_slot_version FROM life_daily_quests "
                        + "WHERE player_uuid=? AND day_key=? ORDER BY slot")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    quests.add(new QuestData(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                            rs.getString(4), rs.getInt(5), rs.getInt(6), rs.getLong(7),
                            rs.getLong(8), rs.getInt(9), rs.getLong(10)));
                }
            }
        }
        boolean freeUsed;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT EXISTS(SELECT 1 FROM life_free_switch_usage "
                        + "WHERE player_uuid=? AND day_key=?)")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                freeUsed = rs.next() && rs.getInt(1) != 0;
            }
        }
        long gross = 0L;
        long tax = 0L;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(SUM(gross_minor),0), COALESCE(SUM(tax_delta_minor),0) "
                        + "FROM life_payout_outbox WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    gross = rs.getLong(1);
                    tax = rs.getLong(2);
                }
            }
        }
        // B-283 read-only mastery/trial/codex snapshot (SELECTs only).
        String weekKey = mondayOfDayKey(dayKey);
        List<LifeMasteryRepository.MasteryState> masteryRows =
                LifeMasteryRepository.loadMasteryRows(conn, player);
        List<LifeMasteryRepository.TrialRow> weeklyTrials =
                LifeMasteryRepository.loadTrialsForWeek(conn, player, weekKey);
        int[] collectionMasks = LifeMasteryRepository.loadCollectionMasks(conn, player);
        return new SnapshotData(profile, List.copyOf(jobs), set, List.copyOf(quests),
                freeUsed, gross, tax, masteryRows, weeklyTrials, collectionMasks);
    }

    private static String mondayOfDayKey(String dayKey) {
        return java.time.LocalDate.parse(dayKey)
                .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
                .toString();
    }

    private static int trialChoiceCode(String choice) {
        if ("BOSS_ITEM".equals(choice)) {
            return 1;
        }
        if ("JOB_XP".equals(choice)) {
            return 2;
        }
        return 0;
    }

    private static int trialStatusCode(String status) {
        if ("COMPLETED".equals(status)) {
            return 1;
        }
        if ("CLAIMED".equals(status)) {
            return 2;
        }
        return 0;
    }

    private static ProfileData loadProfile(Connection conn, String player) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT main_job_0, main_job_1, state_version, main_jobs_version "
                        + "FROM life_profiles WHERE player_uuid=?")) {
            ps.setString(1, player);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new ProfileData(null, null, 0L, 0L);
                }
                return new ProfileData(LedgerSqlSupport.getNullableInt(rs, 1),
                        LedgerSqlSupport.getNullableInt(rs, 2), rs.getLong(3), rs.getLong(4));
            }
        }
    }

    private static JobData loadJob(Connection conn, String player, int jobId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT job_id, level, xp_in_level, total_xp, slot1_skill_ord, "
                        + "slot2_skill_ord, skill_assign_version FROM life_job_progress "
                        + "WHERE player_uuid=? AND job_id=?")) {
            ps.setString(1, player);
            ps.setInt(2, jobId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new JobData(jobId, 1, 0L, 0L, 0, 0, 0L);
                }
                return new JobData(rs.getInt(1), rs.getInt(2), rs.getLong(3), rs.getLong(4),
                        rs.getInt(5), rs.getInt(6), rs.getLong(7));
            }
        }
    }

    private long readStateVersionOrZero(String player) {
        try {
            return engine.read(conn -> profileVersion(conn, player)).get();
        } catch (Exception e) {
            return 0L;
        }
    }

    private static long profileVersion(Connection conn, String player) throws SQLException {
        return loadProfile(conn, player).stateVersion();
    }

    private static void updateProfileVersion(Connection conn, String player, long post,
                                             long acceptedMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_profiles SET state_version=?, updated_at_ms=? "
                        + "WHERE player_uuid=?")) {
            ps.setLong(1, post);
            ps.setLong(2, acceptedMs);
            ps.setString(3, player);
            ps.executeUpdate();
        }
    }

    private static void insertJournal(Connection conn, String player, String prefixed,
                                      String kind, String fingerprint, long prev, long post,
                                      long acceptedMs, String dayKey, String status,
                                      String payload) throws SQLException {
        RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                player, prefixed, kind, LedgerSqlSupport.newTxAttemptToken(), fingerprint,
                prev, post, acceptedMs, dayKey, status, payload));
    }

    private void insertConflictAudit(Connection conn, String prefixed, String player)
            throws SQLException {
        LedgerSqlSupport.insertAudit(conn, "S3_REQUEST_ID_CONFLICT", prefixed, player,
                REASON_REQUEST_ID_CONFLICT, "{}", clock.diagnosticNowMs());
    }

    private static MutationOutcome replayOutcome(RequestJournalService.JournalRow existing,
                                                 long currentVersion) {
        Integer outcome = QuestPayloadJson.extractInt(existing.resultPayloadJson(), "outcome");
        String reason = QuestPayloadJson.extractString(existing.resultPayloadJson(), "reasonCode");
        Long post = QuestPayloadJson.extractLong(existing.resultPayloadJson(), "postVersion");
        long latest = post != null ? post.longValue()
                : existing.postStateVersion() != null ? existing.postStateVersion()
                : currentVersion;
        int wire = outcome != null ? outcome.intValue() : OUTCOME_CONFIRMED;
        return new MutationOutcome(wire, reason == null || reason.isEmpty() ? REASON_OK : reason,
                latest, false, wire == OUTCOME_CONFIRMED);
    }

    private static List<Integer> mainJobIds(ProfileData profile) {
        List<Integer> out = new ArrayList<>(2);
        if (profile.mainJob0() != null) {
            out.add(profile.mainJob0());
        }
        if (profile.mainJob1() != null) {
            out.add(profile.mainJob1());
        }
        return List.copyOf(out);
    }

    private static ServerSettings applyToggle(ServerSettings base,
                                              LifeWireCodec.ToggleSetting m) {
        return switch (m.settingKey()) {
            case 1 -> new ServerSettings(m.desiredValue() == 1, base.wandPreviewMode(),
                    base.autoConsentDeny(), base.pinnedQuestSlot());
            case 2 -> new ServerSettings(base.hudEnabled(), m.desiredValue(),
                    base.autoConsentDeny(), base.pinnedQuestSlot());
            case 3 -> new ServerSettings(base.hudEnabled(), base.wandPreviewMode(),
                    m.desiredValue() == 1, base.pinnedQuestSlot());
            case 4 -> new ServerSettings(base.hudEnabled(), base.wandPreviewMode(),
                    base.autoConsentDeny(), m.desiredValue());
            default -> base;
        };
    }

    /**
     * Normalises switch job ids to ascending sorted order. Empty when the
     * request is invalid: null/oversized (&gt;2), duplicate, or outside 0..6.
     * Received order is never preserved: {@code [3,0]} normalises to
     * {@code [0,3]}.
     */
    private static Optional<List<Integer>> normalizeJobIds(List<Integer> jobIds) {
        if (jobIds == null || jobIds.size() > 2) {
            return Optional.empty();
        }
        List<Integer> sorted = new ArrayList<>(jobIds.size());
        for (Integer jobId : jobIds) {
            if (jobId == null || jobId < 0 || jobId > 6) {
                return Optional.empty();
            }
            sorted.add(jobId);
        }
        sorted.sort(Integer::compareTo);
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).equals(sorted.get(i - 1))) {
                return Optional.empty();
            }
        }
        return Optional.of(List.copyOf(sorted));
    }

    private static String joinJobIds(List<Integer> jobIds) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < jobIds.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(jobIds.get(i));
        }
        return sb.toString();
    }

    private static void setNullableInt(PreparedStatement ps, int index, Integer value)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setInt(index, value.intValue());
        }
    }

    private static boolean isUniqueViolation(SQLException e) {
        String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        return message.contains("unique") || message.contains("constraint");
    }
}
