package dev.fugu.chatai.consent;

import dev.fugu.chatai.ChatAiConfig;
import dev.fugu.chatai.store.ChatAiDatabase;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Consent lifecycle (additional-design section 1): single-use 300-second chat-button nonces
 * bound to player, login generation, latest policy hash and selected categories; grant/deny
 * handling; durable revocation that needs only the player's identity (never use permission or
 * a running route) and is never resurrected after restart/reload without authoritative proof.
 *
 * <p>Threading: challenge/cache maps are concurrent. {@link #grant}/{@link #deny}/
 * {@link #revokeAll} perform the durable write through the async database API and wait for it
 * (bounded), so callers must invoke them off the main thread ({@link #closeLocally} is the
 * synchronous main-thread local closure used first by the revoke command).
 * {@link #hasValidConsent} and {@link #currentStatus} are cache-only and never block; use
 * {@link #refreshAsync} from an async worker to (re)load the durable row.
 *
 * <p>Revocations are write-ahead tombstoned to a durable file (when a path is supplied, as in
 * production wiring) <em>before</em> the database revoke is attempted: the file is rewritten
 * atomically with {@code force} sync, independently of the database queue. A tombstone blocks
 * every consent granted at or before its timestamp, in this runtime and after restarts, until
 * a new grant has been durably saved to the database <em>and</em> the tombstone entry has been
 * cleared. A revocation that cannot be persisted keeps the player closed in this runtime and
 * reports no success.
 */
public final class ConsentService {

    /** One-time challenge. The nonce is redacted from {@link #toString()} and never logged. */
    public record Challenge(
            String nonce,
            ConsentPolicy.Policy policy,
            Set<ConsentPolicy.Category> selectedCategories,
            Instant expiresAt) {
        public Challenge {
            selectedCategories =
                    selectedCategories == null ? Set.of() : Set.copyOf(selectedCategories);
        }

        @Override
        public String toString() {
            return "ConsentChallenge(redacted)";
        }
    }

    public record Status(
            ConsentPolicy.Policy policy,
            String consentId,
            Instant grantedAt,
            Instant expiresAt,
            boolean revoked) {}

    /**
     * Persistence seam (addition, L1b): the production implementation delegates to
     * {@link ChatAiDatabase}; unit tests substitute an in-memory fake. All methods are async
     * exactly like the database API.
     */
    public interface ConsentStore {
        CompletableFuture<Optional<ChatAiDatabase.ConsentRow>> findAsync(
                UUID playerId, String policyHash);

        CompletableFuture<Void> saveAsync(ChatAiDatabase.ConsentRow row);

        CompletableFuture<Void> revokeAsync(UUID playerId, long revokedAtMs);
    }

    private record ChallengeState(
            UUID playerId,
            long loginGeneration,
            ConsentPolicy.Policy policy,
            Set<ConsentPolicy.Category> selectedCategories,
            Instant expiresAt,
            boolean consumed) {}

    private record CachedConsent(ChatAiDatabase.ConsentRow row, ConsentPolicy.Policy policy) {}

    private static final Logger LOG = Logger.getLogger(ConsentService.class.getName());
    private static final long STORE_WAIT_SECONDS = 10L;

    private final ConsentStore store;
    private final Path tombstoneFile;
    private final Object tombstoneLock = new Object();
    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, ChallengeState> challengesByNonce =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<String>> noncesByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, CachedConsent> cache = new ConcurrentHashMap<>();
    /** Player -> revocation epoch ms of the durable write-ahead tombstone. */
    private final ConcurrentHashMap<UUID, Long> tombstoneRevokedAtMs = new ConcurrentHashMap<>();
    private volatile boolean tombstoneUnavailable;
    private final Set<UUID> loadClosedPlayers = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Instant> deniedAt = new ConcurrentHashMap<>();

    private volatile ChatAiConfig config;
    private volatile ConsentPolicy policyFactory;

    public ConsentService(ChatAiConfig config, ConsentPolicy policyFactory, ChatAiDatabase database) {
        this(config, policyFactory, databaseStore(database), null);
    }

    /** Production constructor with a durable tombstone file (patrol A-1). */
    public ConsentService(
            ChatAiConfig config,
            ConsentPolicy policyFactory,
            ChatAiDatabase database,
            Path tombstoneFile) {
        this(config, policyFactory, databaseStore(database), tombstoneFile);
    }

    /** Seam constructor (addition): same lifecycle over an explicit store, in-memory tombstones. */
    public ConsentService(ChatAiConfig config, ConsentPolicy policyFactory, ConsentStore store) {
        this(config, policyFactory, store, null);
    }

    /** Seam constructor with a durable tombstone file (patrol A-1; used by production/tests). */
    public ConsentService(
            ChatAiConfig config,
            ConsentPolicy policyFactory,
            ConsentStore store,
            Path tombstoneFile) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
        this.policyFactory =
                policyFactory == null ? new ConsentPolicy(this.config) : policyFactory;
        this.store = store;
        this.tombstoneFile = tombstoneFile;
        loadTombstones();
    }

    private static ConsentStore databaseStore(ChatAiDatabase database) {
        if (database == null) {
            return null;
        }
        return new ConsentStore() {
            @Override
            public CompletableFuture<Optional<ChatAiDatabase.ConsentRow>> findAsync(
                    UUID playerId, String policyHash) {
                return database.findConsentAsync(playerId, policyHash);
            }

            @Override
            public CompletableFuture<Void> saveAsync(ChatAiDatabase.ConsentRow row) {
                return database.saveConsentAsync(row);
            }

            @Override
            public CompletableFuture<Void> revokeAsync(UUID playerId, long revokedAtMs) {
                return database.revokeConsentsAsync(playerId, revokedAtMs);
            }
        };
    }

    /** Re-points this service at reloaded config/policy (addition used by reload). */
    public void reconfigure(ChatAiConfig newConfig, ConsentPolicy newPolicyFactory) {
        if (newConfig != null) {
            this.config = newConfig;
        }
        if (newPolicyFactory != null) {
            this.policyFactory = newPolicyFactory;
        } else if (newConfig != null) {
            this.policyFactory = new ConsentPolicy(newConfig);
        }
        invalidateAllChallenges();
    }

    /** Issues a fresh single-use nonce for the exact policy and category selection shown. */
    public Challenge issueChallenge(
            UUID playerId,
            long loginGeneration,
            ConsentPolicy.Policy policy,
            Set<ConsentPolicy.Category> selectedCategories,
            Instant now) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(policy, "policy");
        Instant effectiveNow = now == null ? Instant.now() : now;
        invalidateChallenges(playerId);
        String nonce = newNonce();
        Set<ConsentPolicy.Category> selected =
                selectedCategories == null ? Set.of() : Set.copyOf(selectedCategories);
        Instant expiresAt = effectiveNow.plusSeconds(nonceTtlSeconds());
        ChallengeState state =
                new ChallengeState(playerId, loginGeneration, policy, selected, expiresAt, false);
        challengesByNonce.put(nonce, state);
        noncesByPlayer
                .computeIfAbsent(playerId, ignored -> ConcurrentHashMap.newKeySet())
                .add(nonce);
        return new Challenge(nonce, policy, selected, expiresAt);
    }

    /**
     * Consumes the nonce and durably stores consent. Returns true only after both the single
     * use and the persistence have succeeded for the same player, connection generation,
     * unexpired nonce and latest policy.
     */
    public boolean grant(
            UUID playerId,
            long loginGeneration,
            String nonce,
            ConsentPolicy.Policy currentPolicy,
            Instant now) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        ChallengeState state = takeChallengeForValidation(playerId, loginGeneration, nonce, effectiveNow);
        if (state == null) {
            return false;
        }
        // The nonce is single-use from this point, even if the checks below fail: a stale or
        // mismatched confirmation must never be replayable.
        consumeChallenge(nonce, state);
        if (currentPolicy == null
                || !Objects.equals(currentPolicy.policyHash(), state.policy().policyHash())
                || !Objects.equals(
                        normalizeCategories(currentPolicy.approvedCategories()),
                        normalizeCategories(state.selectedCategories()))) {
            return false;
        }
        if (store == null) {
            return false;
        }
        long grantedAtMs = effectiveNow.toEpochMilli();
        long expiresAtMs = grantedAtMs + Math.max(0L, validityDays()) * 86_400_000L;
        ChatAiDatabase.ConsentRow row =
                new ChatAiDatabase.ConsentRow(
                        playerId,
                        UUID.randomUUID().toString(),
                        state.policy().policyHash(),
                        state.policy().provider(),
                        state.policy().scope().configValue(),
                        joinCategories(state.selectedCategories()),
                        state.policy().destination(),
                        state.policy().model(),
                        state.policy().policyVersion(),
                        String.join("\n", policyFactory.consentTextLines(state.policy())),
                        grantedAtMs,
                        expiresAtMs,
                        null);
        try {
            await(store.saveAsync(row));
        } catch (RuntimeException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // Fail closed: nothing is cached, no tombstone is cleared, caller reports failure.
            return false;
        }
        cache.put(playerId, new CachedConsent(row, state.policy()));
        // Only now that the DB save has succeeded may the tombstone be cleared. If the file
        // rewrite fails, the stale entry remains but cannot block this row: it was granted
        // after the tombstone timestamp (see isTombstoneBlocking).
        clearTombstone(playerId);
        loadClosedPlayers.remove(playerId);
        deniedAt.remove(playerId);
        return true;
    }

    /**
     * Grants using the policy captured at issuance, revalidated against the latest factory
     * policy for the same scope/selection (addition used by the command layer).
     */
    public boolean grantIssued(UUID playerId, long loginGeneration, String nonce, Instant now) {
        ChallengeState peek = peekChallenge(playerId, loginGeneration, nonce, now);
        if (peek == null) {
            return false;
        }
        ConsentPolicy.Policy latest =
                policyFactory.policyFor(peek.policy().scope(), peek.selectedCategories());
        return grant(playerId, loginGeneration, nonce, latest, now);
    }

    /** Records denial and invalidates that guidance nonce. Guidance only, never consent. */
    public boolean deny(UUID playerId, long loginGeneration, String nonce, Instant now) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        ChallengeState state = takeChallengeForValidation(playerId, loginGeneration, nonce, effectiveNow);
        if (state == null) {
            return false;
        }
        consumeChallenge(nonce, state);
        invalidateChallenges(playerId);
        deniedAt.put(playerId, effectiveNow);
        return true;
    }

    /**
     * Synchronous local closure for the main-thread revoke path (patrol A-4): invalidates
     * challenges, drops the cached consent and records the write-ahead tombstone (including
     * its durable file rewrite when a path is configured) before any async work starts.
     * Returns whether the tombstone is durably persisted (always true for in-memory wiring).
     */
    public boolean closeLocally(UUID playerId, Instant now) {
        if (playerId == null) {
            return false;
        }
        Instant effectiveNow = now == null ? Instant.now() : now;
        invalidateChallenges(playerId);
        cache.remove(playerId);
        loadClosedPlayers.remove(playerId);
        return persistTombstone(playerId, effectiveNow.toEpochMilli());
    }

    /**
     * Durably revokes every consent of this player. Identity-only: no use-permission or
     * route-on requirement. The write-ahead tombstone is persisted (fsync) before the
     * database revoke is attempted. If that file write fails, the in-memory tombstone still
     * closes this runtime and the database revoke is attempted anyway as the fallback durable
     * path (patrol A-r1): a successful database revoke durably revokes the row (including its
     * generation anchor), so success may be reported. Only when every durable path fails (or
     * no store exists) does this return false, keeping the player closed with no success claim;
     * a persisted tombstone likewise survives restarts even when the database revoke fails.
     */
    public boolean revokeAll(UUID playerId, Instant now) {
        if (playerId == null) {
            return false;
        }
        Instant effectiveNow = now == null ? Instant.now() : now;
        // Close first, tombstone second, database last: from this instant the player is
        // unusable for sending, displaying or committing, whatever happens next.
        invalidateChallenges(playerId);
        cache.remove(playerId);
        loadClosedPlayers.remove(playerId);
        // Write-ahead attempt: the in-memory entry is registered even if the file write
        // fails, and the DB revoke below is the fallback durable path in that case.
        persistTombstone(playerId, effectiveNow.toEpochMilli());
        if (store == null) {
            return false;
        }
        try {
            await(store.revokeAsync(playerId, effectiveNow.toEpochMilli()));
            return true;
        } catch (RuntimeException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    public Optional<Status> currentStatus(UUID playerId, ConsentPolicy.Policy currentPolicy) {
        if (playerId == null) {
            return Optional.empty();
        }
        CachedConsent cached = cache.get(playerId);
        if (cached != null) {
            return Optional.of(toStatus(cached));
        }
        if (tombstoneRevokedAtMs.containsKey(playerId) || tombstoneUnavailable) {
            ConsentPolicy.Policy policy = currentPolicy != null ? currentPolicy : policyFactory.currentPolicy();
            return Optional.of(new Status(policy, "", null, null, true));
        }
        return Optional.empty();
    }

    /** True only for an unexpired, unrevoked consent whose hash matches {@code policy}. */
    public boolean hasValidConsent(UUID playerId, ConsentPolicy.Policy policy, Instant now) {
        if (playerId == null || policy == null || tombstoneUnavailable) {
            return false;
        }
        CachedConsent cached = cache.get(playerId);
        if (cached == null || cached.row().revokedAtMs() != null) {
            return false;
        }
        if (isTombstoneBlocking(playerId, cached.row().grantedAtMs())) {
            return false;
        }
        if (!Objects.equals(cached.row().policyHash(), policy.policyHash())) {
            return false;
        }
        Instant effectiveNow = now == null ? Instant.now() : now;
        return cached.row().expiresAtMs() > effectiveNow.toEpochMilli();
    }

    /**
     * Cache-only validity for a scope, reconstructing the latest policy from the stored
     * category selection so a config/destination/model/items change invalidates the consent
     * even though the stored row is unchanged (addition used by the service gates).
     */
    public boolean hasValidConsentFor(UUID playerId, ConsentPolicy.Scope scope, Instant now) {
        if (playerId == null || scope == null || tombstoneUnavailable) {
            return false;
        }
        CachedConsent cached = cache.get(playerId);
        if (cached == null || cached.row().revokedAtMs() != null) {
            return false;
        }
        if (isTombstoneBlocking(playerId, cached.row().grantedAtMs())) {
            return false;
        }
        if (cached.policy() == null || cached.policy().scope() != scope) {
            return false;
        }
        ConsentPolicy.Policy latest =
                policyFactory.policyFor(scope, parseCategories(cached.row().approvedCategories()));
        if (!Objects.equals(cached.row().policyHash(), latest.policyHash())) {
            return false;
        }
        Instant effectiveNow = now == null ? Instant.now() : now;
        return cached.row().expiresAtMs() > effectiveNow.toEpochMilli();
    }

    /**
     * Loads the durable row for one exact policy hash into the cache (addition). A revoked or
     * unreadable row keeps the player closed; an absent row never clears a tombstone.
     */
    public CompletableFuture<Optional<Status>> refreshAsync(UUID playerId, ConsentPolicy.Policy policy) {
        if (playerId == null || policy == null || store == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        CompletableFuture<Optional<ChatAiDatabase.ConsentRow>> future;
        try {
            future = store.findAsync(playerId, policy.policyHash());
        } catch (RuntimeException ex) {
            loadClosedPlayers.add(playerId);
            return CompletableFuture.completedFuture(Optional.empty());
        }
        if (future == null) {
            loadClosedPlayers.add(playerId);
            return CompletableFuture.completedFuture(Optional.empty());
        }
        return future
                .handle(
                        (rowOpt, error) -> {
                            if (error != null) {
                                loadClosedPlayers.add(playerId);
                                return Optional.empty();
                            }
                            loadClosedPlayers.remove(playerId);
                            if (rowOpt.isEmpty()) {
                                return currentStatus(playerId, policy);
                            }
                            ChatAiDatabase.ConsentRow row = rowOpt.get();
                            ConsentPolicy.Policy reconstructed = reconstructPolicy(row);
                            if (row.revokedAtMs() != null) {
                                cache.remove(playerId);
                                tombstoneRevokedAtMs.merge(
                                        playerId, row.revokedAtMs(), Math::max);
                            } else if (tombstoneUnavailable
                                    || isTombstoneBlocking(playerId, row.grantedAtMs())) {
                                // A write-ahead tombstone (or an unreadable tombstone file)
                                // wins over a DB row that still looks valid and was granted
                                // before the revocation: never resurrect it after a restart.
                                cache.remove(playerId);
                            } else {
                                cache.put(playerId, new CachedConsent(row, reconstructed));
                            }
                            return currentStatus(playerId, policy);
                        });
    }

    /** Drops outstanding nonces for a player (re-guidance, disconnect, reload, revoke). */
    public void invalidateChallenges(UUID playerId) {
        if (playerId == null) {
            return;
        }
        Set<String> nonces = noncesByPlayer.remove(playerId);
        if (nonces != null) {
            for (String nonce : nonces) {
                challengesByNonce.remove(nonce);
            }
        }
        challengesByNonce.values().removeIf(state -> playerId.equals(state.playerId()));
    }

    /** Drops every outstanding nonce (reload/disable). */
    public void invalidateAllChallenges() {
        challengesByNonce.clear();
        noncesByPlayer.clear();
    }

    public ChatAiConfig config() {
        return config;
    }

    public ConsentPolicy policyFactory() {
        return policyFactory;
    }

    /**
     * A tombstone blocks every consent granted at or before the revocation instant. A newer
     * grant (only possible via a fresh durable save, which then clears the tombstone, or via
     * a DB row loaded after a crash between save and file-clear) is not blocked.
     */
    private boolean isTombstoneBlocking(UUID playerId, long grantedAtMs) {
        Long revokedAtMs = tombstoneRevokedAtMs.get(playerId);
        return revokedAtMs != null && grantedAtMs <= revokedAtMs.longValue();
    }

    /** Records a tombstone in memory and rewrites the durable file. False = file write failed. */
    private boolean persistTombstone(UUID playerId, long revokedAtMs) {
        synchronized (tombstoneLock) {
            tombstoneRevokedAtMs.merge(playerId, revokedAtMs, Math::max);
            if (tombstoneFile == null) {
                return true;
            }
            boolean written = writeTombstoneFileLocked();
            if (written) {
                tombstoneUnavailable = false;
            }
            return written;
        }
    }

    /** Removes a tombstone after a successful DB grant save; restores it if the rewrite fails. */
    private void clearTombstone(UUID playerId) {
        synchronized (tombstoneLock) {
            Long removed = tombstoneRevokedAtMs.remove(playerId);
            if (tombstoneFile == null) {
                return;
            }
            if (writeTombstoneFileLocked()) {
                tombstoneUnavailable = false;
            } else if (removed != null) {
                tombstoneRevokedAtMs.put(playerId, removed);
            }
        }
    }

    /** Loads tombstones at construction. Missing file = first run; unreadable file = closed. */
    private void loadTombstones() {
        if (tombstoneFile == null) {
            return;
        }
        try {
            if (!Files.exists(tombstoneFile)) {
                return;
            }
            for (String line : Files.readAllLines(tombstoneFile, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String[] parts = trimmed.split("\\s+");
                if (parts.length != 2) {
                    // Fail closed (patrol A-r1): a malformed line means the file cannot be
                    // trusted, so the whole load is discarded into the unavailable state
                    // below instead of silently skipping the corrupt entry.
                    throw new IllegalArgumentException("malformed consent tombstone line");
                }
                UUID playerId = UUID.fromString(parts[0]);
                long revokedAtMs = Long.parseLong(parts[1]);
                tombstoneRevokedAtMs.merge(playerId, revokedAtMs, Math::max);
            }
        } catch (IOException | RuntimeException ex) {
            tombstoneRevokedAtMs.clear();
            tombstoneUnavailable = true;
            LOG.warning("consent tombstone file could not be loaded; consents fail closed");
        }
    }

    /** Atomic rewrite: temp file + force(true), atomic move, best-effort parent fsync. */
    private boolean writeTombstoneFileLocked() {
        try {
            Path parent = tombstoneFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            TreeMap<String, Long> sorted = new TreeMap<>();
            for (var entry : tombstoneRevokedAtMs.entrySet()) {
                sorted.put(entry.getKey().toString(), entry.getValue());
            }
            StringBuilder content = new StringBuilder();
            for (var entry : sorted.entrySet()) {
                content.append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
            }
            byte[] bytes = content.toString().getBytes(StandardCharsets.UTF_8);
            Path temp = tombstoneFile.resolveSibling(tombstoneFile.getFileName() + ".tmp");
            try (FileChannel channel =
                    FileChannel.open(
                            temp,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE)) {
                channel.write(ByteBuffer.wrap(bytes));
                channel.force(true);
            }
            try {
                Files.move(
                        temp,
                        tombstoneFile,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicMoveUnsupported) {
                Files.move(temp, tombstoneFile, StandardCopyOption.REPLACE_EXISTING);
            }
            fsyncParentBestEffort(parent);
            return true;
        } catch (IOException | RuntimeException ex) {
            LOG.warning("consent tombstone file could not be persisted; revocation stays closed");
            return false;
        }
    }

    private static void fsyncParentBestEffort(Path parent) {
        if (parent == null) {
            return;
        }
        try (FileChannel channel = FileChannel.open(parent, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Directory fsync is unsupported on some platforms (e.g. Windows); file force
            // already completed above.
        }
    }

    /** Package-private test/diagnostic snapshot: whether a nonce is currently outstanding. */
    boolean hasOutstandingChallenge(UUID playerId) {
        Set<String> nonces = noncesByPlayer.get(playerId);
        return nonces != null && !nonces.isEmpty();
    }

    private ChallengeState peekChallenge(
            UUID playerId, long loginGeneration, String nonce, Instant now) {
        if (playerId == null || nonce == null || nonce.isBlank()) {
            return null;
        }
        ChallengeState state = challengesByNonce.get(nonce);
        if (state == null || state.consumed()) {
            return null;
        }
        Instant effectiveNow = now == null ? Instant.now() : now;
        if (!effectiveNow.isBefore(state.expiresAt())
                || !playerId.equals(state.playerId())
                || loginGeneration != state.loginGeneration()) {
            return null;
        }
        return state;
    }

    /**
     * Atomically validates and consumes a matching player's nonce, so concurrent grants can
     * never spend it twice. Foreign nonces are left untouched (probing another player cannot
     * burn the owner's single use); matching-player mismatches (stale generation, expired)
     * drop the challenge.
     */
    private ChallengeState takeChallengeForValidation(
            UUID playerId, long loginGeneration, String nonce, Instant now) {
        if (playerId == null || nonce == null || nonce.isBlank()) {
            return null;
        }
        synchronized (challengesByNonce) {
            ChallengeState state = challengesByNonce.get(nonce);
            if (state == null || state.consumed()) {
                return null;
            }
            if (!playerId.equals(state.playerId())) {
                return null;
            }
            challengesByNonce.remove(nonce);
            Set<String> owned = noncesByPlayer.get(state.playerId());
            if (owned != null) {
                owned.remove(nonce);
            }
            if (!now.isBefore(state.expiresAt()) || loginGeneration != state.loginGeneration()) {
                return null;
            }
            return state;
        }
    }

    private void consumeChallenge(String nonce, ChallengeState state) {
        challengesByNonce.computeIfPresent(
                nonce,
                (ignored, current) ->
                        new ChallengeState(
                                current.playerId(),
                                current.loginGeneration(),
                                current.policy(),
                                current.selectedCategories(),
                                current.expiresAt(),
                                true));
        // Remove eagerly: a consumed nonce must never validate twice, even concurrently.
        challengesByNonce.remove(nonce);
        Set<String> owned = noncesByPlayer.get(state.playerId());
        if (owned != null) {
            owned.remove(nonce);
        }
    }

    private String newNonce() {
        byte[] bytes = new byte[24];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private long nonceTtlSeconds() {
        ChatAiConfig.Consent consent = config == null ? null : config.consent();
        if (consent == null || consent.nonceTtlSeconds() <= 0) {
            return 300L;
        }
        return consent.nonceTtlSeconds();
    }

    private long validityDays() {
        ChatAiConfig.Consent consent = config == null ? null : config.consent();
        return consent == null ? 90L : Math.max(0L, consent.validityDays());
    }

    private static <T> T await(CompletableFuture<T> future) throws InterruptedException {
        if (future == null) {
            throw new IllegalStateException("consent store returned no future");
        }
        try {
            return future.get(STORE_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new IllegalStateException("consent store failed", ex.getCause());
        } catch (java.util.concurrent.TimeoutException ex) {
            throw new IllegalStateException("consent store timed out", ex);
        }
    }

    private Status toStatus(CachedConsent cached) {
        ChatAiDatabase.ConsentRow row = cached.row();
        boolean revoked =
                row.revokedAtMs() != null
                        || tombstoneUnavailable
                        || isTombstoneBlocking(row.playerId(), row.grantedAtMs());
        return new Status(
                cached.policy(),
                row.consentId() == null ? "" : row.consentId(),
                Instant.ofEpochMilli(row.grantedAtMs()),
                Instant.ofEpochMilli(row.expiresAtMs()),
                revoked);
    }

    private ConsentPolicy.Policy reconstructPolicy(ChatAiDatabase.ConsentRow row) {
        ConsentPolicy.Scope scope = ConsentPolicy.Scope.fromConfigValue(row.scope());
        if (scope == null) {
            scope = ConsentPolicy.Scope.LOCAL_VERIFIED;
        }
        Set<ConsentPolicy.Category> categories = parseCategories(row.approvedCategories());
        ConsentPolicy.Policy derived = policyFactory.policyFor(scope, categories);
        String hash = row.policyHash() == null ? derived.policyHash() : row.policyHash();
        // Display fields come from the stored row; send items/retention are deterministic
        // derivations. Validity never trusts this object: it compares hashes fresh.
        return new ConsentPolicy.Policy(
                row.provider() == null ? derived.provider() : row.provider(),
                scope,
                row.destination() == null ? derived.destination() : row.destination(),
                row.model() == null ? derived.model() : row.model(),
                categories,
                derived.sendItems(),
                derived.retentionTerms(),
                row.policyVersion() == null ? derived.policyVersion() : row.policyVersion(),
                derived.consentTextVersion(),
                hash);
    }

    static Set<ConsentPolicy.Category> parseCategories(String joined) {
        if (joined == null || joined.isBlank()) {
            return Set.of();
        }
        EnumSet<ConsentPolicy.Category> parsed = EnumSet.noneOf(ConsentPolicy.Category.class);
        List<String> tokens = new ArrayList<>();
        for (String token : joined.split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                tokens.add(trimmed);
            }
        }
        for (String token : tokens) {
            try {
                parsed.add(ConsentPolicy.Category.valueOf(token));
            } catch (IllegalArgumentException ignored) {
                // Unknown stored tokens are ignored for display; the hash check still fails
                // closed because the fresh policy cannot reproduce the stored hash safely.
            }
        }
        return parsed.isEmpty() ? Set.of() : Set.copyOf(parsed);
    }

    public static String joinCategories(Set<ConsentPolicy.Category> categories) {
        if (categories == null || categories.isEmpty()) {
            return "";
        }
        List<String> names = new ArrayList<>();
        for (ConsentPolicy.Category category : categories) {
            names.add(category.name());
        }
        names.sort(null);
        return String.join(",", names);
    }

    private static Set<ConsentPolicy.Category> normalizeCategories(
            Set<ConsentPolicy.Category> categories) {
        if (categories == null || categories.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(categories);
    }
}
