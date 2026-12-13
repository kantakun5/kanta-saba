package dev.fugu.discord.hub.identity;

import dev.fugu.api.map.FuguIdentityLookupService.IdentityRevocationReason;
import dev.fugu.discord.hub.presence.PresenceBridge;
import java.lang.reflect.Constructor;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;

/**
 * 3-channel immediate identity revocation monitor:
 * <ol>
 *   <li>DiscordSRV {@code AccountUnlinkedEvent} (isolated {@link DiscordSrvUnlinkHook})</li>
 *   <li>JDA {@code GuildMemberRemoveEvent} (isolated {@link JdaGuildLeaveHook})</li>
 *   <li>{@link PlayerKickEvent} (ban / conflict kick) + 30-second active-set ban diff polling</li>
 * </ol>
 */
public final class IdentityRevocationMonitor implements Listener {
    private static final int MAX_BAN_STATE_CACHE = 2048;

    private final DiscordHubIdentityLookupService lookupService;
    private final String targetGuildId;
    private final Supplier<Optional<String>> mainGuildIdSupplier;
    private final Function<String, Optional<UUID>> discordToMcLookup;
    private final Logger logger;

    private final Object banStateLock = new Object();
    private final Map<UUID, Boolean> lastKnownBanState =
            Collections.synchronizedMap(
                    new LinkedHashMap<>(256, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<UUID, Boolean> eldest) {
                            return size() > MAX_BAN_STATE_CACHE;
                        }
                    });

    private volatile boolean stopped;
    private Object discordSrvApi;
    private Object unlinkHook;
    private Object attachedJda;
    private Object jdaLeaveHook;

    public IdentityRevocationMonitor(
            DiscordHubIdentityLookupService lookupService,
            String targetGuildId,
            Supplier<Optional<String>> mainGuildIdSupplier,
            Function<String, Optional<UUID>> discordToMcLookup,
            Logger logger) {
        this.lookupService = Objects.requireNonNull(lookupService, "lookupService");
        this.targetGuildId = targetGuildId == null ? "" : targetGuildId.strip();
        this.mainGuildIdSupplier =
                mainGuildIdSupplier == null ? Optional::empty : mainGuildIdSupplier;
        this.discordToMcLookup =
                discordToMcLookup == null
                        ? lookupService::findMinecraftUuidForRevocation
                        : discordToMcLookup;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Best-effort attachment to DiscordSRV's event bus and JDA event manager. Safe to call
     * repeatedly while waiting for DiscordSRV/JDA startup.
     *
     * @return {@code true} once both DiscordSRV unlink hook and JDA guild-leave hook are attached
     */
    public synchronized boolean tryAttachDiscordSrv() {
        if (stopped) {
            return false;
        }
        final Class<?> srv;
        final Object plugin;
        try {
            srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            plugin = srv.getMethod("getPlugin").invoke(null);
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine(
                    "DiscordSRV revocation hook attach deferred: "
                            + ex.getClass().getSimpleName());
            return false;
        }
        if (plugin == null) {
            return false;
        }

        Object apiObj = null;
        if (unlinkHook == null) {
            try {
                apiObj = srv.getField("api").get(null);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
                logger.fine("DiscordSRV api lookup deferred: " + ex.getClass().getSimpleName());
            }
        }

        Object jdaObj = null;
        try {
            jdaObj = invokeNoArgOptional(plugin, "getJda");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            logger.fine("DiscordSRV JDA lookup deferred: " + ex.getClass().getSimpleName());
        }

        if (unlinkHook != null && jdaObj != null && jdaObj == attachedJda && jdaLeaveHook != null) {
            return true;
        }

        Object nextUnlinkHook = null;
        if (apiObj != null && unlinkHook == null) {
            try {
                nextUnlinkHook =
                        instantiateHook(
                                "dev.fugu.discord.hub.identity.DiscordSrvUnlinkHook",
                                BiConsumer.class,
                                (BiConsumer<UUID, String>) this::handleAccountUnlinked);
            } catch (Throwable ex) {
                if (ex instanceof Error err && !(err instanceof LinkageError)) {
                    throw err;
                }
                logger.fine(
                        "DiscordSrvUnlinkHook init failed: " + ex.getClass().getSimpleName());
            }
        }

        Object nextJdaHook = null;
        if (jdaObj != null && jdaObj != attachedJda) {
            if (jdaLeaveHook != null) {
                nextJdaHook = jdaLeaveHook;
            } else {
                try {
                    nextJdaHook =
                            instantiateHook(
                                    "dev.fugu.discord.hub.identity.JdaGuildLeaveHook",
                                    BiConsumer.class,
                                    (BiConsumer<String, String>) this::handleGuildMemberLeave);
                } catch (Throwable ex) {
                    if (ex instanceof Error err && !(err instanceof LinkageError)) {
                        throw err;
                    }
                    logger.fine(
                            "JdaGuildLeaveHook init failed: " + ex.getClass().getSimpleName());
                }
            }
        }
        return tryAttachObjects(apiObj, nextUnlinkHook, jdaObj, nextJdaHook);
    }

    synchronized boolean tryAttachObjects(
            Object apiObj, Object nextUnlinkHook, Object jdaObj, Object nextJdaHook) {
        if (stopped) {
            return false;
        }
        if (unlinkHook != null && jdaObj != null && jdaObj == attachedJda && jdaLeaveHook != null) {
            return true;
        }
        boolean attachedUnlinkNow = false;
        if (apiObj != null && nextUnlinkHook != null && unlinkHook == null) {
            try {
                apiObj.getClass().getMethod("subscribe", Object.class).invoke(apiObj, nextUnlinkHook);
                this.discordSrvApi = apiObj;
                this.unlinkHook = nextUnlinkHook;
                attachedUnlinkNow = true;
            } catch (Throwable ex) {
                if (ex instanceof Error err && !(err instanceof LinkageError)) {
                    throw err;
                }
                logger.fine(
                        "DiscordSRV unlink subscribe failed: " + ex.getClass().getSimpleName());
            }
        }
        boolean replacedJda = false;
        boolean attachedJdaNow = false;
        if (jdaObj != null && nextJdaHook != null && jdaObj != attachedJda) {
            Object previousJda = this.attachedJda;
            Object previousJdaHook = this.jdaLeaveHook;
            if (previousJda != null && previousJdaHook != null) {
                removeJdaListener(previousJda, previousJdaHook);
                replacedJda = true;
            }
            if (addJdaListener(jdaObj, nextJdaHook)) {
                this.attachedJda = jdaObj;
                this.jdaLeaveHook = nextJdaHook;
                attachedJdaNow = true;
            } else if (replacedJda) {
                this.attachedJda = null;
            }
        }
        if (attachedUnlinkNow) {
            logger.info("Identity unlink hook subscribed");
        }
        if (attachedJdaNow) {
            logger.info(
                    replacedJda
                            ? "Identity JDA guild-leave hook re-attached to new JDA instance"
                            : "Identity JDA guild-leave hook attached");
        }
        return unlinkHook != null && attachedJda != null && jdaLeaveHook != null;
    }

    public synchronized void stop() {
        stopped = true;
        Object apiObj = this.discordSrvApi;
        Object hook = this.unlinkHook;
        this.discordSrvApi = null;
        this.unlinkHook = null;
        if (apiObj != null && hook != null) {
            try {
                apiObj.getClass().getMethod("unsubscribe", Object.class).invoke(apiObj, hook);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                logger.fine("DiscordSRV unlink unsubscribe failed");
            }
        }
        Object jda = this.attachedJda;
        Object jdaHook = this.jdaLeaveHook;
        this.attachedJda = null;
        this.jdaLeaveHook = null;
        if (jda != null && jdaHook != null) {
            removeJdaListener(jda, jdaHook);
        }
    }

    public boolean isStopped() {
        return stopped;
    }

    public synchronized boolean isUnlinkHookAttached() {
        return unlinkHook != null;
    }

    public synchronized boolean isJdaHookAttached() {
        return attachedJda != null && jdaLeaveHook != null;
    }

    public void handleAccountUnlinked(UUID mcUuid, String discordId) {
        if (stopped) {
            return;
        }
        Optional<String> normalizedDiscord = normalizeNonBlank(discordId);
        UUID resolvedMc = mcUuid;
        if (resolvedMc == null && normalizedDiscord.isPresent()) {
            resolvedMc = safeReverseLookup(normalizedDiscord.get()).orElse(null);
        }
        Optional<String> resolvedDiscord = normalizedDiscord;
        if (resolvedDiscord.isEmpty() && resolvedMc != null) {
            resolvedDiscord = safeResolveDiscordId(resolvedMc);
        }
        if (resolvedMc == null && resolvedDiscord.isEmpty()) {
            return;
        }
        lookupService.fireRevocation(
                Optional.ofNullable(resolvedMc), resolvedDiscord, IdentityRevocationReason.UNLINKED);
    }

    public void handleGuildMemberLeave(String guildId, String discordId) {
        if (stopped) {
            return;
        }
        Optional<String> incomingGuild = normalizeNonBlank(guildId);
        Optional<String> normalizedDiscord = normalizeNonBlank(discordId);
        if (incomingGuild.isEmpty() || normalizedDiscord.isEmpty()) {
            return;
        }
        Optional<String> expectedGuild = resolveExpectedGuildId();
        if (expectedGuild.isEmpty() || !expectedGuild.get().equals(incomingGuild.get())) {
            return;
        }
        String id = normalizedDiscord.get();
        Optional<UUID> mcUuid = safeReverseLookup(id);
        lookupService.fireRevocation(
                mcUuid, Optional.of(id), IdentityRevocationReason.GUILD_LEFT);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (stopped || event == null) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        handlePlayerJoin(player.getUniqueId());
    }

    public void handlePlayerJoin(UUID mcUuid) {
        if (stopped || mcUuid == null) {
            return;
        }
        lookupService.trackMcUuid(mcUuid);
        seedNonBannedIfAbsent(mcUuid);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerKick(PlayerKickEvent event) {
        if (stopped || event == null) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        handlePlayerKick(player.getUniqueId());
    }

    public void handlePlayerKick(UUID mcUuid) {
        if (stopped || mcUuid == null) {
            return;
        }
        lookupService.trackMcUuid(mcUuid);
        if (lookupService.isMinecraftBanned(mcUuid)) {
            synchronized (banStateLock) {
                lastKnownBanState.put(mcUuid, Boolean.TRUE);
            }
            Optional<String> discordId = safeResolveDiscordId(mcUuid);
            lookupService.fireRevocation(
                    Optional.of(mcUuid), discordId, IdentityRevocationReason.BANNED);
        } else {
            seedNonBannedIfAbsent(mcUuid);
        }
    }

    public void notifyConflictKick(UUID mcUuid, String discordId) {
        if (stopped) {
            return;
        }
        Optional<String> resolvedDiscord = normalizeNonBlank(discordId);
        if (resolvedDiscord.isEmpty() && mcUuid != null) {
            resolvedDiscord = safeResolveDiscordId(mcUuid);
        }
        if (mcUuid == null && resolvedDiscord.isEmpty()) {
            return;
        }
        lookupService.fireRevocation(
                Optional.ofNullable(mcUuid),
                resolvedDiscord,
                IdentityRevocationReason.KICKED_CONFLICT);
    }

    /**
     * Polls MC ban status for candidate UUIDs and fires {@link IdentityRevocationReason#BANNED}
     * once when a UUID transitions from non-banned to banned (supports unban -> re-ban).
     */
    public void pollBanDiff(Collection<UUID> candidateUuids) {
        if (stopped || candidateUuids == null || candidateUuids.isEmpty()) {
            return;
        }
        Set<UUID> uniqueCandidates = new LinkedHashSet<>(candidateUuids.size());
        for (UUID uuid : candidateUuids) {
            if (uuid != null) {
                uniqueCandidates.add(uuid);
            }
        }
        for (UUID uuid : uniqueCandidates) {
            if (stopped) {
                return;
            }
            boolean nowBanned = lookupService.isMinecraftBanned(uuid);
            final Boolean previous;
            synchronized (banStateLock) {
                previous = lastKnownBanState.put(uuid, nowBanned);
            }
            if (Boolean.FALSE.equals(previous) && nowBanned) {
                Optional<String> discordId = safeResolveDiscordId(uuid);
                lookupService.fireRevocation(
                        Optional.of(uuid), discordId, IdentityRevocationReason.BANNED);
            }
        }
    }

    public void seedNonBannedIfAbsent(UUID mcUuid) {
        if (mcUuid == null || stopped) {
            return;
        }
        synchronized (banStateLock) {
            lastKnownBanState.put(mcUuid, Boolean.FALSE);
        }
    }

    private Optional<String> resolveExpectedGuildId() {
        if (!targetGuildId.isEmpty()) {
            return Optional.of(targetGuildId);
        }
        try {
            Optional<String> mainGuild = mainGuildIdSupplier.get();
            if (mainGuild == null || mainGuild.isEmpty()) {
                return Optional.empty();
            }
            return normalizeNonBlank(mainGuild.get());
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "Main guild id supplier failed", ex);
            return Optional.empty();
        }
    }

    private Optional<UUID> safeReverseLookup(String discordId) {
        try {
            Optional<UUID> found = discordToMcLookup.apply(discordId);
            return found == null ? Optional.empty() : found;
        } catch (RuntimeException ex) {
            logger.fine(
                    "Revocation reverse lookup failed for discord="
                            + PresenceBridge.maskDiscordId(discordId));
            return Optional.empty();
        }
    }

    private Optional<String> safeResolveDiscordId(UUID mcUuid) {
        try {
            Optional<String> found = lookupService.findDiscordIdForRevocation(mcUuid);
            return found == null ? Optional.empty() : found;
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static Optional<String> normalizeNonBlank(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(raw.strip());
    }

    private static Object invokeNoArgOptional(Object target, String methodName)
            throws ReflectiveOperationException {
        try {
            return target.getClass().getMethod(methodName).invoke(target);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Object instantiateHook(String className, Class<?> paramType, Object arg)
            throws ReflectiveOperationException {
        Class<?> cls = Class.forName(className);
        Constructor<?> ctor = cls.getConstructor(paramType);
        return ctor.newInstance(arg);
    }

    private boolean addJdaListener(Object jdaObj, Object listener) {
        try {
            jdaObj.getClass()
                    .getMethod("addEventListener", Object[].class)
                    .invoke(jdaObj, (Object) new Object[] {listener});
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            logger.fine("JDA addEventListener failed: " + ex.getClass().getSimpleName());
            return false;
        }
    }

    private void removeJdaListener(Object jdaObj, Object listener) {
        try {
            jdaObj.getClass()
                    .getMethod("removeEventListener", Object[].class)
                    .invoke(jdaObj, (Object) new Object[] {listener});
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            logger.fine("JDA removeEventListener failed");
        }
    }
}
