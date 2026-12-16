package dev.fugu.core.operation;

import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.trader.TraderStateService.CoreNpcAuthority;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Core-owned control registry (B-238 design §3.1): the single in-memory authority for the
 * equipment-purchases emergency switch, verified {@link PrincipalHandle}s, provider epochs, player
 * connection epochs, the NPC authority mirror, and HMAC sealing of operation / reservation / proof
 * tokens. Pure Java (no Paper API): {@code FuguCorePlugin} (C0-3) does the Bukkit-side verification
 * (plugin type, {@code PluginManager}, {@code isEnabled()}) and feeds events into this registry;
 * every Core component shares the one instance wired through {@code FuguCore.open(..., registry)}.
 *
 * <p>Fail-closed defaults: purchases start disabled until synced from {@code FuguCore/config.yml},
 * unknown providers are inactive at epoch 0, unknown NPCs are absent, and offline players have no
 * connection epoch.
 */
public final class CoreOperationControlRegistry {

    /** TTL of a claim reservation token (design §3.4.3: 60 seconds). */
    public static final long CLAIM_RESERVATION_TTL_MS = 60_000L;

    /** TTL of a claim proof token minted by Core (design §3.4.5). */
    public static final long CLAIM_PROOF_TTL_MS = 120_000L;

    /** One provider's control state: active flag plus its monotonic epoch. */
    public record ProviderControlState(boolean active, long providerEpoch) {}

    /** Server-side record of an issued authorized-operation token (seal-keyed, per boot). */
    public record IssuedOperationToken(
            OperationAuthScope scope,
            ExpectedOperationContract contract,
            String providerIdOrNull,
            long expectedProviderEpoch,
            long expectedCoreControlEpoch,
            long expiresAtMs,
            String sealHex) {}

    private static final class PrincipalImpl implements PrincipalHandle {
        final Object pluginInstance;
        final String pluginClassName;
        final String pluginSimpleName;
        final String verifiedPluginNameOrNull;

        PrincipalImpl(Object pluginInstance) {
            this.pluginInstance = pluginInstance;
            this.pluginClassName = pluginInstance.getClass().getName();
            this.pluginSimpleName = pluginInstance.getClass().getSimpleName();
            this.verifiedPluginNameOrNull = captureVerifiedPluginName(pluginInstance);
        }

        /**
         * Bukkit plugins expose their {@code plugin.yml} name via {@code Plugin#getName()}; this
         * pure-Java registry reads it reflectively so no Paper API leaks into Core. Non-Bukkit
         * instances (unit-test fakes) yield {@code null} and fall back to strict class-name
         * matching in {@link #isPrincipalOwner}.
         */
        private static String captureVerifiedPluginName(Object pluginInstance) {
            try {
                var method = pluginInstance.getClass().getMethod("getName");
                if (method.getReturnType() != String.class) {
                    return null;
                }
                Object value = method.invoke(pluginInstance);
                if (value instanceof String name && !name.isBlank()) {
                    return name;
                }
                return null;
            } catch (ReflectiveOperationException | RuntimeException ex) {
                return null;
            }
        }
    }

    private static final class ReservationRecord {
        final PlayerId playerId;
        final EntitlementId entitlementId;
        final long expiresAtMs;
        volatile boolean disconnected;
        volatile boolean consumed;

        ReservationRecord(PlayerId playerId, EntitlementId entitlementId, long expiresAtMs) {
            this.playerId = playerId;
            this.entitlementId = entitlementId;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final byte[] secret;
    /** Boot-scoped VerifiedItemPayload seal secret shared with the Paper verifier; null until wired. */
    private volatile byte[] itemPayloadSealSecret;
    /** Test-only seal opt-in; default false = fail-closed when no secret is wired. */
    private volatile boolean allowUnsealedItemPayloadForTesting;
    private final AtomicBoolean globalEquipmentPurchasesEnabled = new AtomicBoolean(false);
    private final AtomicLong coreControlEpoch = new AtomicLong(0L);
    private final AtomicLong connectionEpochCounter;

    /**
     * Single lock guarding both principal maps. Every register / revoke / lookup takes this lock
     * (never a map monitor), so no ABBA lock order can form between {@link #principalsByInstance}
     * and {@link #principalsByHandle}; composite updates stay consistent as one critical section.
     */
    private final Object principalLock = new Object();
    private final Map<Object, PrincipalImpl> principalsByInstance =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<PrincipalHandle, PrincipalImpl> principalsByHandle =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<String, ProviderControlState> providerStates = new ConcurrentHashMap<>();
    /** Last seen provider instance per providerId (reference identity; replacement detection, §3.2). */
    private final Map<String, Object> providerInstances = new ConcurrentHashMap<>();
    private final Map<String, Long> playerConnectionEpochs = new ConcurrentHashMap<>();
    private final Map<String, CoreNpcAuthority> npcAuthorityMirror = new ConcurrentHashMap<>();
    private final Map<String, IssuedOperationToken> issuedOperationTokens = new ConcurrentHashMap<>();
    private final Map<String, ReservationRecord> reservationRecords = new ConcurrentHashMap<>();
    // Seal -> expiresAtMs (the bound token expiry), so expired seals can be swept by the same
    // rule as every other token store: only once now > expiresAtMs (after the token itself is
    // already expired and rejected), never inside the in-TTL replay window.
    private final Map<String, Long> consumedClaimProofSeals = new ConcurrentHashMap<>();
    private final Map<String, Long> issuedClaimProofSeals = new ConcurrentHashMap<>();

    public CoreOperationControlRegistry() {
        this.secret = new byte[32];
        new SecureRandom().nextBytes(this.secret);
        // Restart-crossing monotonic base: (now & mask) << 20, then +1 per connection (design §3.1.4).
        this.connectionEpochCounter =
                new AtomicLong((System.currentTimeMillis() & 0x7FFF_FFFF_FFFL) << 20);
    }

    // -------------------------------------------------------------------------------------------------
    // Emergency switch + core control epoch
    // -------------------------------------------------------------------------------------------------

    public boolean isGlobalEquipmentPurchasesEnabled() {
        return globalEquipmentPurchasesEnabled.get();
    }

    public long coreControlEpoch() {
        return coreControlEpoch.get();
    }

    /** Syncs {@code equipment-shop.purchases-enabled}; every actual change bumps {@link #coreControlEpoch}. */
    public synchronized void setGlobalEquipmentPurchasesEnabled(boolean enabled) {
        if (globalEquipmentPurchasesEnabled.getAndSet(enabled) != enabled) {
            coreControlEpoch.incrementAndGet();
        }
    }

    /** Alias for {@link #setGlobalEquipmentPurchasesEnabled(boolean)}. */
    public void setEquipmentPurchasesEnabled(boolean enabled) {
        setGlobalEquipmentPurchasesEnabled(enabled);
    }

    // -------------------------------------------------------------------------------------------------
    // Principals (PrincipalHandle issuance, StackWalker caller class-loader verification)
    // -------------------------------------------------------------------------------------------------

    /**
     * Registers a plugin instance and issues its handle. The direct caller (outside this package) is
     * found via {@link StackWalker}; its class loader must equal the plugin instance's class loader.
     * Re-registration of the same instance is rejected.
     */
    public PrincipalHandle registerPrincipal(Object pluginInstance) {
        Class<?> caller = directExternalCaller();
        return registerPrincipalVerified(pluginInstance, caller);
    }

    /**
     * Registration entry point for a caller that already captured the true external caller class
     * (e.g. {@code FuguCorePlugin}'s service wrapper, which must skip its own frames). A {@code
     * null} direct caller is always rejected: registration without a verified caller class loader
     * would let any code mint a principal for an arbitrary instance.
     */
    public PrincipalHandle registerPrincipalVerified(Object pluginInstance, Class<?> directCaller) {
        Objects.requireNonNull(pluginInstance, "pluginInstance");
        if (directCaller == null) {
            throw new SecurityException("registerPrincipal requires a verified direct caller class");
        }
        ClassLoader callerLoader = directCaller.getClassLoader();
        ClassLoader instanceLoader = pluginInstance.getClass().getClassLoader();
        if (!Objects.equals(callerLoader, instanceLoader)) {
            throw new SecurityException(
                    "registerPrincipal caller class loader does not match plugin instance class loader (caller="
                            + directCaller.getName() + ", plugin=" + pluginInstance.getClass().getName() + ")");
        }
        // Built before the lock: PrincipalImpl reflectively calls Plugin#getName() on the plugin
        // instance, and no external plugin callback may run while principalLock is held.
        PrincipalImpl impl = new PrincipalImpl(pluginInstance);
        synchronized (principalLock) {
            if (principalsByInstance.containsKey(pluginInstance)) {
                throw new SecurityException("plugin instance already registered: " + pluginInstance.getClass().getName());
            }
            principalsByInstance.put(pluginInstance, impl);
            principalsByHandle.put(impl, impl);
            return impl;
        }
    }

    private static Class<?> directExternalCaller() {
        List<Class<?>> frames =
                StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                        .walk(s -> s.map(StackWalker.StackFrame::getDeclaringClass).toList());
        for (Class<?> frame : frames) {
            String name = frame.getName();
            // Skip this registry, the authorization core, and JDK walker frames; the first remaining
            // frame is the direct external caller.
            if (name.startsWith("java.lang.StackWalker")
                    || name.startsWith("dev.fugu.core.operation.")
                    || name.equals(CoreOperationControlRegistry.class.getName())) {
                continue;
            }
            return frame;
        }
        return null;
    }

    /** Verifies a handle by reference identity; throws {@link SecurityException} when unknown/revoked. */
    public PrincipalImpl requirePrincipal(PrincipalHandle principal) {
        if (principal == null) {
            throw new SecurityException("principal must not be null");
        }
        synchronized (principalLock) {
            PrincipalImpl impl = principalsByHandle.get(principal);
            if (impl == null) {
                throw new SecurityException("unknown or revoked principal handle");
            }
            return impl;
        }
    }

    public boolean isPrincipalValid(PrincipalHandle principal) {
        if (principal == null) {
            return false;
        }
        synchronized (principalLock) {
            return principalsByHandle.containsKey(principal);
        }
    }

    /** {@code PluginDisableEvent} path: the handle stops working immediately. */
    public void revokePrincipal(PrincipalHandle principal) {
        if (principal == null) {
            return;
        }
        synchronized (principalLock) {
            PrincipalImpl removed = principalsByHandle.remove(principal);
            if (removed != null) {
                principalsByInstance.remove(removed.pluginInstance);
            }
        }
    }

    /** Revokes by plugin instance identity (disable event for a plugin that never presented its handle). */
    public void revokePrincipalByInstance(Object pluginInstance) {
        if (pluginInstance == null) {
            return;
        }
        synchronized (principalLock) {
            PrincipalImpl removed = principalsByInstance.remove(pluginInstance);
            if (removed != null) {
                principalsByHandle.remove(removed);
            }
        }
    }

    public String principalPluginClassName(PrincipalHandle principal) {
        return requirePrincipal(principal).pluginClassName;
    }

    public String principalPluginSimpleName(PrincipalHandle principal) {
        return requirePrincipal(principal).pluginSimpleName;
    }

    /** Whether the verified principal's plugin class carries the given simple-name fragment (owner check). */
    public boolean principalPluginSimpleNameContains(PrincipalHandle principal, String fragment) {
        return requirePrincipal(principal).pluginSimpleName.contains(fragment);
    }

    /** The Bukkit-verified {@code plugin.yml} name captured at registration, or {@code null} for non-Bukkit fakes. */
    public String principalVerifiedPluginNameOrNull(PrincipalHandle principal) {
        return requirePrincipal(principal).verifiedPluginNameOrNull;
    }

    /**
     * Strict owner check (design §3.1 permission table): a Bukkit-verified principal must match
     * {@code expectedPluginName} exactly; a non-Bukkit fake must match by exact class simple name
     * ({@code expected} or {@code expected + "Plugin"}). Substring/partial matches never pass.
     */
    public boolean isPrincipalOwner(PrincipalHandle principal, String expectedPluginName) {
        PrincipalImpl impl = requirePrincipal(principal);
        Objects.requireNonNull(expectedPluginName, "expectedPluginName");
        return matchesOwner(impl, expectedPluginName);
    }

    private static boolean matchesOwner(PrincipalImpl impl, String expectedPluginName) {
        if (impl.verifiedPluginNameOrNull != null) {
            return expectedPluginName.equals(impl.verifiedPluginNameOrNull);
        }
        return impl.pluginSimpleName.equals(expectedPluginName)
                || impl.pluginSimpleName.equals(expectedPluginName + "Plugin")
                || impl.pluginClassName.equals(expectedPluginName)
                || impl.pluginClassName.endsWith("." + expectedPluginName)
                || impl.pluginClassName.endsWith("." + expectedPluginName + "Plugin");
    }

    /**
     * Whether any currently registered (not revoked) principal is owned by {@code
     * expectedPluginName} under the same strict {@link #isPrincipalOwner} rule. Used by legacy
     * no-handle entry points to fail closed unless the owning plugin actually registered.
     */
    public boolean hasRegisteredPrincipalOwner(String expectedPluginName) {
        Objects.requireNonNull(expectedPluginName, "expectedPluginName");
        synchronized (principalLock) {
            for (PrincipalImpl impl : principalsByHandle.values()) {
                if (matchesOwner(impl, expectedPluginName)) {
                    return true;
                }
            }
            return false;
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Provider states (single owner of providerEpoch, monotonic)
    // -------------------------------------------------------------------------------------------------

    public ProviderControlState providerState(String providerId) {
        Objects.requireNonNull(providerId, "providerId");
        return providerStates.getOrDefault(providerId, new ProviderControlState(false, 0L));
    }

    /** Current provider epoch for {@code providerId} (0 for unknown/null providers). */
    public long providerEpoch(String providerId) {
        if (providerId == null) {
            return 0L;
        }
        return providerState(providerId).providerEpoch();
    }

    public boolean isProviderActive(String providerId, long expectedEpoch) {
        ProviderControlState state = providerState(providerId);
        return state.active() && state.providerEpoch() == expectedEpoch;
    }

    /** Service registration path: first activation is epoch 1; reactivation after inactivity bumps it. */
    public synchronized ProviderControlState setProviderActive(String providerId, boolean active) {
        Objects.requireNonNull(providerId, "providerId");
        ProviderControlState prev = providerStates.get(providerId);
        long epoch;
        if (prev == null) {
            epoch = 1L;
        } else if (prev.active() != active) {
            epoch = prev.providerEpoch() + 1L;
        } else {
            epoch = prev.providerEpoch();
        }
        ProviderControlState next = new ProviderControlState(active, epoch);
        providerStates.put(providerId, next);
        return next;
    }

    /**
     * Instance-aware service-event path (design §3.2): the caller passes the latest registered
     * provider instance (reference identity) for {@code providerId}. Re-registering a <em>different</em>
     * instance under the same providerId is a replacement and bumps {@code providerEpoch} even when
     * the active flag itself does not change, so tokens minted against the old instance go stale. A
     * stale unregister event for an already-replaced instance is ignored (the replacement stays
     * active); unregistering the tracked instance clears it and deactivates with a bumped epoch.
     */
    public synchronized ProviderControlState recordProviderInstance(
            String providerId, Object providerInstance, boolean active) {
        Objects.requireNonNull(providerId, "providerId");
        if (providerInstance == null) {
            return setProviderActive(providerId, active);
        }
        ProviderControlState prev = providerStates.get(providerId);
        Object prevInstance = providerInstances.get(providerId);
        boolean replacement =
                prevInstance != null && prevInstance != providerInstance && prev != null && prev.active();
        if (!active && replacement) {
            // Stale unregister for a replaced instance: the live replacement registration wins.
            return prev;
        }
        if (active) {
            providerInstances.put(providerId, providerInstance);
        } else if (prevInstance == providerInstance) {
            providerInstances.remove(providerId, providerInstance);
        }
        long epoch;
        if (prev == null) {
            epoch = 1L;
        } else if (prev.active() != active || replacement) {
            epoch = prev.providerEpoch() + 1L;
        } else {
            epoch = prev.providerEpoch();
        }
        ProviderControlState next = new ProviderControlState(active, epoch);
        providerStates.put(providerId, next);
        return next;
    }

    /** Catalog reload / deregistration path: inactive with a bumped epoch (idempotent-safe, monotonic). */
    public synchronized ProviderControlState invalidateProvider(String providerId) {
        Objects.requireNonNull(providerId, "providerId");
        ProviderControlState prev = providerStates.get(providerId);
        long epoch = prev == null ? 1L : prev.providerEpoch() + 1L;
        ProviderControlState next = new ProviderControlState(false, epoch);
        providerStates.put(providerId, next);
        return next;
    }

    // -------------------------------------------------------------------------------------------------
    // Player connection epochs (single source; +1 per join from the time-based base)
    // -------------------------------------------------------------------------------------------------

    public long recordPlayerJoin(UUID playerId) {
        return recordPlayerJoin(Objects.requireNonNull(playerId, "playerId").toString());
    }

    public long recordPlayerJoin(String playerId) {
        Objects.requireNonNull(playerId, "playerId");
        long epoch = connectionEpochCounter.incrementAndGet();
        playerConnectionEpochs.put(playerId, epoch);
        return epoch;
    }

    /** Alias used by {@code FuguCorePlugin} join handling in C0-3. */
    public long onPlayerJoin(String playerId) {
        return recordPlayerJoin(playerId);
    }

    public OptionalLong currentConnectionEpoch(UUID playerId) {
        return currentConnectionEpoch(Objects.requireNonNull(playerId, "playerId").toString());
    }

    public OptionalLong currentConnectionEpoch(String playerId) {
        Long epoch = playerConnectionEpochs.get(playerId);
        return epoch == null ? OptionalLong.empty() : OptionalLong.of(epoch);
    }

    /** Quit: drop the epoch and flag every live reservation of this player disconnected (design §3.4.3). */
    public void recordPlayerQuit(UUID playerId) {
        recordPlayerQuit(Objects.requireNonNull(playerId, "playerId").toString());
    }

    public void recordPlayerQuit(String playerId) {
        Objects.requireNonNull(playerId, "playerId");
        playerConnectionEpochs.remove(playerId);
        for (ReservationRecord record : reservationRecords.values()) {
            if (record.playerId.value().equals(playerId)) {
                record.disconnected = true;
            }
        }
    }

    /** Alias used by {@code FuguCorePlugin} quit handling in C0-3. */
    public void onPlayerQuit(String playerId) {
        recordPlayerQuit(playerId);
    }

    // -------------------------------------------------------------------------------------------------
    // NPC authority mirror
    // -------------------------------------------------------------------------------------------------

    public void syncNpcAuthority(CoreNpcAuthority authority) {
        Objects.requireNonNull(authority, "authority");
        if (authority.active()) {
            npcAuthorityMirror.put(authority.traderId(), authority);
        } else {
            npcAuthorityMirror.remove(authority.traderId());
        }
    }

    public Optional<CoreNpcAuthority> npcAuthority(String traderId) {
        return Optional.ofNullable(npcAuthorityMirror.get(traderId));
    }

    // -------------------------------------------------------------------------------------------------
    // Authorized operation tokens (HMAC seal + server-side issued record)
    // -------------------------------------------------------------------------------------------------

    public AuthorizedOperationToken issueAuthorizedOperationToken(
            OperationAuthScope scope,
            ExpectedOperationContract contract,
            String providerIdOrNull,
            long expectedProviderEpoch,
            long expectedCoreControlEpoch,
            long ttlMillis) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(contract, "contract");
        if (ttlMillis <= 0L) {
            throw new IllegalArgumentException("ttlMillis must be positive");
        }
        long nowMs = System.currentTimeMillis();
        sweepExpiredOperationTokens(nowMs);
        long expiresAtMs = nowMs + ttlMillis;
        String seal = sealAuthorized(scope, contract, providerIdOrNull, expectedProviderEpoch,
                expectedCoreControlEpoch, expiresAtMs);
        AuthorizedOperationToken token = new AuthorizedOperationToken(
                scope,
                contract.kind().name(),
                contract.idempotencyKey(),
                contract.playerId(),
                contract.expectedPayloadHash(),
                providerIdOrNull,
                expectedProviderEpoch,
                expectedCoreControlEpoch,
                expiresAtMs,
                seal);
        issuedOperationTokens.put(
                seal,
                new IssuedOperationToken(
                        scope, contract, providerIdOrNull, expectedProviderEpoch, expectedCoreControlEpoch,
                        expiresAtMs, seal));
        return token;
    }

    public Optional<IssuedOperationToken> issuedOperationToken(AuthorizedOperationToken token) {
        if (token == null) {
            return Optional.empty();
        }
        IssuedOperationToken issued = issuedOperationTokens.get(token.sealHex());
        if (issued != null && System.currentTimeMillis() > issued.expiresAtMs()) {
            // Lazy expiry: an expired issued record is dropped on lookup and never resurfaces
            // (every verify path already rejects expired tokens, so this only bounds growth).
            issuedOperationTokens.remove(token.sealHex(), issued);
            return Optional.empty();
        }
        if (issued == null
                || issued.scope() != token.scope()
                || !issued.contract().kind().name().equals(token.contractKind())
                || !issued.contract().idempotencyKey().equals(token.idempotencyKey())
                || !issued.contract().playerId().equals(token.playerId())
                || !issued.contract().expectedPayloadHash().equals(token.expectedPayloadHash())
                || !Objects.equals(issued.providerIdOrNull(), token.providerIdOrNull())
                || issued.expectedProviderEpoch() != token.expectedProviderEpoch()
                || issued.expectedCoreControlEpoch() != token.expectedCoreControlEpoch()
                || issued.expiresAtMs() != token.expiresAtMs()) {
            return Optional.empty();
        }
        return Optional.of(issued);
    }

    /** Seal, expiry, issued-record, and contract-binding verification (no epoch/state checks here). */
    public boolean verifyAuthorizedOperationToken(AuthorizedOperationToken token, ExpectedOperationContract contract) {
        if (token == null || contract == null) {
            return false;
        }
        Optional<IssuedOperationToken> issued = issuedOperationToken(token);
        if (issued.isEmpty()) {
            return false;
        }
        if (!token.contractKind().equals(contract.kind().name())
                || !token.idempotencyKey().equals(contract.idempotencyKey())
                || !token.playerId().equals(contract.playerId())
                || !token.expectedPayloadHash().equals(contract.expectedPayloadHash())) {
            return false;
        }
        return verifyAuthorizedSeal(token);
    }

    public boolean verifyAuthorizedSeal(AuthorizedOperationToken token) {
        if (token == null || token.isExpiredAt(System.currentTimeMillis())) {
            return false;
        }
        String expected = sealAuthorized(
                token.scope(), token.contractKind(), token.idempotencyKey(), token.playerId(),
                token.expectedPayloadHash(), token.providerIdOrNull(), token.expectedProviderEpoch(),
                token.expectedCoreControlEpoch(), token.expiresAtMs());
        return constantTimeEquals(expected, token.sealHex());
    }

    private String sealAuthorized(
            OperationAuthScope scope,
            ExpectedOperationContract contract,
            String providerIdOrNull,
            long expectedProviderEpoch,
            long expectedCoreControlEpoch,
            long expiresAtMs) {
        return sealAuthorized(scope, contract.kind().name(), contract.idempotencyKey(), contract.playerId(),
                contract.expectedPayloadHash(), providerIdOrNull, expectedProviderEpoch,
                expectedCoreControlEpoch, expiresAtMs);
    }

    private String sealAuthorized(
            OperationAuthScope scope,
            String contractKind,
            String idempotencyKey,
            String playerId,
            String expectedPayloadHash,
            String providerIdOrNull,
            long expectedProviderEpoch,
            long expectedCoreControlEpoch,
            long expiresAtMs) {
        return hmacHex(String.join(
                "|",
                "authorized-operation",
                scope.name(),
                contractKind,
                idempotencyKey,
                playerId,
                expectedPayloadHash,
                providerIdOrNull == null ? "" : providerIdOrNull,
                String.valueOf(expectedProviderEpoch),
                String.valueOf(expectedCoreControlEpoch),
                String.valueOf(expiresAtMs)));
    }

    // -------------------------------------------------------------------------------------------------
    // Claim reservation tokens (60s TTL, disconnected logical flag, terminal consumption)
    // -------------------------------------------------------------------------------------------------

    public ClaimReservationToken issueClaimReservationToken(
            PlayerId playerId, EntitlementId entitlementId, long connectionEpoch) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        String tokenId = UUID.randomUUID().toString();
        long controlEpoch = coreControlEpoch();
        long nowMs = System.currentTimeMillis();
        sweepExpiredReservationRecords(nowMs);
        long expiresAtMs = nowMs + CLAIM_RESERVATION_TTL_MS;
        String seal = sealReservation(tokenId, playerId, entitlementId, connectionEpoch, controlEpoch, expiresAtMs);
        ClaimReservationToken token = new ClaimReservationToken(
                tokenId, playerId, entitlementId, connectionEpoch, controlEpoch, expiresAtMs, seal);
        reservationRecords.put(tokenId, new ReservationRecord(playerId, entitlementId, expiresAtMs));
        return token;
    }

    public boolean verifyClaimReservationSeal(ClaimReservationToken token) {
        if (token == null || token.isExpiredAt(System.currentTimeMillis())) {
            return false;
        }
        String expected = sealReservation(
                token.tokenId(), token.playerId(), token.entitlementId(), token.connectionEpoch(),
                token.coreControlEpoch(), token.expiresAtMs());
        return constantTimeEquals(expected, token.sealHex());
    }

    /**
     * Full reservation validation for a delivery step. {@code allowDisconnected} is {@code true} only
     * for the terminal safety steps (pre-start cancel / quarantine), which a disconnected session may
     * still complete within TTL; the forward steps (record intent / grant) are refused once the player
     * has quit or the connection epoch moved on.
     */
    public boolean isClaimReservationUsable(ClaimReservationToken token, boolean allowDisconnected) {
        if (token == null || !verifyClaimReservationSeal(token)) {
            return false;
        }
        if (token.coreControlEpoch() != coreControlEpoch()) {
            return false;
        }
        ReservationRecord record = reservationRecords.get(token.tokenId());
        if (record == null || record.consumed) {
            return false;
        }
        if (!record.playerId.equals(token.playerId()) || !record.entitlementId.equals(token.entitlementId())) {
            return false;
        }
        if (allowDisconnected) {
            return true;
        }
        if (record.disconnected) {
            return false;
        }
        OptionalLong current = currentConnectionEpoch(token.playerId().value());
        return current.isEmpty() || current.getAsLong() == token.connectionEpoch();
    }

    public boolean isClaimReservationDisconnected(ClaimReservationToken token) {
        if (token == null) {
            return false;
        }
        ReservationRecord record = reservationRecords.get(token.tokenId());
        if (record != null && record.disconnected) {
            return true;
        }
        OptionalLong current = currentConnectionEpoch(token.playerId().value());
        return current.isPresent() && current.getAsLong() != token.connectionEpoch();
    }

    /** Terminal consumption: cancelled / completed / quarantined reservations can never be reused. */
    public void consumeClaimReservation(ClaimReservationToken token) {
        if (token == null) {
            return;
        }
        ReservationRecord record = reservationRecords.get(token.tokenId());
        if (record != null) {
            record.consumed = true;
        }
        // Only already-expired records drop out; a just-consumed record inside its TTL is
        // retained, so the consumed (single-use) verdict survives until token expiry.
        sweepExpiredReservationRecords(System.currentTimeMillis());
    }

    /** Revokes every live reservation for one entitlement (used on claim completion). */
    public void consumeClaimReservationsForEntitlement(EntitlementId entitlementId) {
        if (entitlementId == null) {
            return;
        }
        for (ReservationRecord record : reservationRecords.values()) {
            if (record.entitlementId.equals(entitlementId)) {
                record.consumed = true;
            }
        }
        sweepExpiredReservationRecords(System.currentTimeMillis());
    }

    private String sealReservation(
            String tokenId, PlayerId playerId, EntitlementId entitlementId, long connectionEpoch,
            long controlEpoch, long expiresAtMs) {
        return hmacHex(String.join(
                "|",
                "claim-reservation",
                tokenId,
                playerId.value(),
                entitlementId.value(),
                String.valueOf(connectionEpoch),
                String.valueOf(controlEpoch),
                String.valueOf(expiresAtMs)));
    }

    // -------------------------------------------------------------------------------------------------
    // Claim proof tokens (Core-minted only, single-use consumption)
    // -------------------------------------------------------------------------------------------------

    public ClaimProofToken sealClaimProofToken(ClaimProofToken.ProofRequest request) {
        Objects.requireNonNull(request, "request");
        long nowMs = System.currentTimeMillis();
        sweepExpiredClaimProofSeals(nowMs);
        long expiresAtMs = nowMs + CLAIM_PROOF_TTL_MS;
        String seal = sealProof(
                request.playerUuid(), request.entitlementId(), request.claimAttemptId(), request.operationId(),
                request.payloadSha256(), request.saveGeneration(), request.savedDatSha256(),
                request.restoreCheckpointId(), request.datasetFingerprintSha256(), expiresAtMs);
        ClaimProofToken token = new ClaimProofToken(
                request.playerUuid(), request.entitlementId(), request.claimAttemptId(), request.operationId(),
                request.payloadSha256(), request.saveGeneration(), request.savedDatSha256(),
                request.restoreCheckpointId(), request.datasetFingerprintSha256(), expiresAtMs, seal);
        issuedClaimProofSeals.put(seal, expiresAtMs);
        return token;
    }

    public boolean verifyClaimProofSeal(ClaimProofToken token) {
        if (token == null || token.isExpiredAt(System.currentTimeMillis())) {
            return false;
        }
        if (!issuedClaimProofSeals.containsKey(token.sealHex())) {
            return false;
        }
        String expected = sealProof(
                token.playerUuid(), token.entitlementId(), token.claimAttemptId(), token.operationId(),
                token.payloadSha256(), token.saveGeneration(), token.savedDatSha256(),
                token.restoreCheckpointId(), token.datasetFingerprintSha256(), token.expiresAtMs());
        return constantTimeEquals(expected, token.sealHex());
    }

    public boolean isClaimProofConsumed(ClaimProofToken token) {
        return token != null && consumedClaimProofSeals.containsKey(token.sealHex());
    }

    /** Single-use consumption on terminal completion. */
    public void consumeClaimProofToken(ClaimProofToken token) {
        if (token != null) {
            sweepExpiredClaimProofSeals(System.currentTimeMillis());
            consumedClaimProofSeals.put(token.sealHex(), token.expiresAtMs());
        }
    }

    private String sealProof(
            String playerUuid, EntitlementId entitlementId, dev.fugu.contracts.ids.ClaimAttemptId attemptId,
            String operationId, String payloadSha256, long saveGeneration, String savedDatSha256,
            String restoreCheckpointId, String datasetFingerprintSha256, long expiresAtMs) {
        return hmacHex(String.join(
                "|",
                "claim-proof",
                playerUuid,
                entitlementId.value(),
                attemptId.value(),
                operationId,
                payloadSha256,
                String.valueOf(saveGeneration),
                savedDatSha256,
                restoreCheckpointId,
                datasetFingerprintSha256,
                String.valueOf(expiresAtMs)));
    }

    // -------------------------------------------------------------------------------------------------
    // VerifiedItemPayload seal secret (shared with PaperMailboxItemPayloadVerifier)
    // -------------------------------------------------------------------------------------------------

    /**
     * Wires the boot-scoped item-seal secret generated by {@code FuguCorePlugin} (the same secret
     * handed to {@code PaperMailboxItemPayloadVerifier}). Writer paths that grant entitlements
     * from a {@link VerifiedItemPayload} re-verify the HMAC seal at TX begin through {@link
     * #verifyVerifiedItemSealGate}: with no secret wired the gate is <b>fail-closed</b> (reject)
     * unless the explicit test-only opt-in {@link #setAllowUnsealedItemPayloadForTesting(boolean)}
     * was set — production/default wiring never silently skips seal verification.
     */
    public void setItemPayloadSealSecret(byte[] secret) {
        if (secret == null || secret.length == 0) {
            this.itemPayloadSealSecret = null;
            return;
        }
        this.itemPayloadSealSecret = secret.clone();
    }

    public boolean hasItemPayloadSealSecret() {
        byte[] current = itemPayloadSealSecret;
        return current != null && current.length > 0;
    }

    /** True only when a secret is wired and {@code payload.verifySeal(secret)} passes. */
    public boolean verifyVerifiedItemSeal(VerifiedItemPayload payload) {
        if (payload == null || !hasItemPayloadSealSecret()) {
            return false;
        }
        return payload.verifySeal(itemPayloadSealSecret);
    }

    /**
     * Test-only opt-in (default {@code false}): allows entitlement-granting TXs to accept a
     * {@link VerifiedItemPayload} without a wired seal secret so headless unit tests can use fake
     * seals. Never set this in production wiring; {@code FuguCorePlugin} always wires a secret
     * and leaves the flag {@code false}, so an unwired production core rejects every payload.
     */
    public void setAllowUnsealedItemPayloadForTesting(boolean allow) {
        this.allowUnsealedItemPayloadForTesting = allow;
    }

    public boolean allowUnsealedItemPayloadForTesting() {
        return allowUnsealedItemPayloadForTesting;
    }

    /**
     * The seal gate applied at TX begin by every entitlement-granting writer path: passes only
     * when the wired secret verifies the payload, or when no secret is wired <i>and</i> the
     * explicit test-only opt-in above is set. An unwired default core therefore fails closed.
     */
    public boolean verifyVerifiedItemSealGate(VerifiedItemPayload payload) {
        if (hasItemPayloadSealSecret()) {
            return verifyVerifiedItemSeal(payload);
        }
        return allowUnsealedItemPayloadForTesting && payload != null;
    }

    // -------------------------------------------------------------------------------------------------
    // Expiry sweeps (opportunistic, on issue / reserve / consume paths)
    // -------------------------------------------------------------------------------------------------

    /**
     * Drops expired entries from the token/reservation/proof stores so they cannot grow without
     * bound. An entry is removed only when {@code nowMs > expiresAtMs} — the same rule every
     * token's {@code isExpiredAt} uses — so a swept token was already rejected by all verify
     * paths, and the in-TTL replay/consumption window (consumed flags/seals) is never weakened.
     */
    private void sweepExpiredOperationTokens(long nowMs) {
        issuedOperationTokens.values().removeIf(issued -> nowMs > issued.expiresAtMs());
    }

    private void sweepExpiredReservationRecords(long nowMs) {
        reservationRecords.values().removeIf(record -> nowMs > record.expiresAtMs);
    }

    private void sweepExpiredClaimProofSeals(long nowMs) {
        issuedClaimProofSeals.values().removeIf(expiresAtMs -> nowMs > expiresAtMs);
        consumedClaimProofSeals.values().removeIf(expiresAtMs -> nowMs > expiresAtMs);
    }

    // -------------------------------------------------------------------------------------------------
    // HMAC helpers
    // -------------------------------------------------------------------------------------------------

    private String hmacHex(String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] ab = a.getBytes(StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(StandardCharsets.UTF_8);
        if (ab.length != bb.length) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < ab.length; i++) {
            diff |= ab[i] ^ bb[i];
        }
        return diff == 0;
    }

    // Kept for binary/debug convenience in tests that reflect over issued records.
    List<String> issuedOperationSealsSnapshot() {
        return new ArrayList<>(issuedOperationTokens.keySet());
    }
}
