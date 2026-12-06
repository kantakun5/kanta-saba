package dev.fugu.discord.hub.eventlog;

import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.AchievementMessagePreProcessEvent;
import github.scarsz.discordsrv.api.events.DeathMessagePreProcessEvent;
import github.scarsz.discordsrv.api.events.DiscordReadyEvent;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Subscribes to DiscordSRV's event bus to:
 * <ol>
 *   <li>Suppress duplicate achievement/death posts to the text chat channel when dedicated
 *       event-log routing is configured (fail-closed).</li>
 *   <li>Trigger one-shot startup notification and duplicate-config diagnostics on
 *       {@link DiscordReadyEvent}.</li>
 * </ol>
 */
public final class DiscordSrvEventSuppressor {
    private final Logger logger;
    private final EventLogService service;
    private Object api;
    private Object listener;

    public DiscordSrvEventSuppressor(Logger logger, EventLogService service) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.service = Objects.requireNonNull(service, "service");
    }

    /** @return false when DiscordSRV is not ready yet */ 
    public boolean trySubscribe() {
        if (listener != null) {
            return true;
        }
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            if (srv.getMethod("getPlugin").invoke(null) == null) {
                return false;
            }
            Object apiObj = srv.getField("api").get(null);
            if (apiObj == null) {
                return false;
            }
            HookListener hook = new HookListener(service);
            apiObj.getClass().getMethod("subscribe", Object.class).invoke(apiObj, hook);
            this.api = apiObj;
            this.listener = hook;
            return true;
        } catch (ReflectiveOperationException | LinkageError ex) {
            throw new IllegalStateException("eventlog hook", ex);
        }
    }

    public void unsubscribe() {
        Object apiObj = this.api;
        Object hook = this.listener;
        this.api = null;
        this.listener = null;
        if (apiObj == null || hook == null) {
            return;
        }
        try {
            apiObj.getClass().getMethod("unsubscribe", Object.class).invoke(apiObj, hook);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("eventlog unsubscribe failed");
        }
    }

    public boolean isSubscribed() {
        return listener != null;
    }

    static boolean shouldCancelAchievement(EventLogService service, boolean alreadyCancelled) {
        if (service == null || alreadyCancelled) {
            return false;
        }
        if (service.shouldSuppressDiscordSrvAchievement()) {
            service.recordDiscordSrvSuppressed();
            return true;
        }
        return false;
    }

    static boolean shouldCancelDeath(EventLogService service, boolean alreadyCancelled) {
        if (service == null || alreadyCancelled) {
            return false;
        }
        if (service.shouldSuppressDiscordSrvDeath()) {
            service.recordDiscordSrvSuppressed();
            return true;
        }
        return false;
    }

    public static final class HookListener {
        private final EventLogService service;

        public HookListener(EventLogService service) {
            this.service = Objects.requireNonNull(service, "service");
        }

        @Subscribe(priority = ListenerPriority.HIGHEST)
        public void onAchievementPreProcess(AchievementMessagePreProcessEvent event) {
            if (event != null
                    && shouldCancelAchievement(service, event.isCancelled())) {
                event.setCancelled(true);
            }
        }

        @Subscribe(priority = ListenerPriority.HIGHEST)
        public void onDeathPreProcess(DeathMessagePreProcessEvent event) {
            if (event != null && shouldCancelDeath(service, event.isCancelled())) {
                event.setCancelled(true);
            }
        }

        @Subscribe(priority = ListenerPriority.NORMAL)
        public void onDiscordReady(DiscordReadyEvent event) {
            service.onDiscordReadyOrPoll();
        }
    }
}
