package dev.fugu.discord.hub.eventlog;

import dev.fugu.discord.hub.summary.AdvancementSummary;
import io.papermc.paper.advancement.AdvancementDisplay;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.GameRule;
import org.bukkit.GameRules;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Captures Bukkit/Paper player lifecycle events on the event thread and dispatches delivery
 * asynchronously to {@link EventLogService}.
 */
public final class EventLogBukkitListener implements Listener {
    static final String RULE_SHOW_DEATH_MESSAGES = "show_death_messages";
    static final String RULE_SHOW_ADVANCEMENT_MESSAGES = "show_advancement_messages";

    private final EventLogService service;
    private final Consumer<Runnable> asyncRunner;
    private final BiPredicate<World, String> booleanGameRuleChecker;

    public EventLogBukkitListener(EventLogService service, Consumer<Runnable> asyncRunner) {
        this(service, asyncRunner, EventLogBukkitListener::readPaperBooleanGameRule);
    }

    EventLogBukkitListener(
            EventLogService service,
            Consumer<Runnable> asyncRunner,
            BiPredicate<World, String> booleanGameRuleChecker) {
        this.service = Objects.requireNonNull(service, "service");
        this.asyncRunner = Objects.requireNonNull(asyncRunner, "asyncRunner");
        this.booleanGameRuleChecker =
                Objects.requireNonNull(booleanGameRuleChecker, "booleanGameRuleChecker");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event == null || event.getPlayer() == null || !service.config().active()) {
            return;
        }
        boolean joinMessagePresent = event.joinMessage() != null;
        if (!joinMessagePresent) {
            return;
        }
        Player player = event.getPlayer();
        boolean hasPlayedBefore = player.hasPlayedBefore();
        EventLogMessage.EventKind kind =
                hasPlayedBefore
                        ? EventLogMessage.EventKind.JOIN
                        : EventLogMessage.EventKind.FIRST_JOIN;
        if (!service.config().enabled(kind)) {
            return;
        }
        String playerName = player.getName();
        UUID playerUuid = player.getUniqueId();
        asyncRunner.accept(
                () -> service.handleJoin(playerName, playerUuid, hasPlayedBefore, true));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event == null
                || event.getPlayer() == null
                || !service.config().enabled(EventLogMessage.EventKind.LEAVE)) {
            return;
        }
        if (event.quitMessage() == null) {
            return;
        }
        Player player = event.getPlayer();
        String playerName = player.getName();
        UUID playerUuid = player.getUniqueId();
        asyncRunner.accept(() -> service.handleQuit(playerName, playerUuid, true));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (event == null
                || event.getEntity() == null
                || !service.config().enabled(EventLogMessage.EventKind.DEATH)) {
            return;
        }
        Component deathComponent = event.deathMessage();
        if (deathComponent == null) {
            return;
        }
        Player player = event.getEntity();
        boolean showRule =
                event.getShowDeathMessages()
                        && booleanGameRuleChecker.test(
                                player.getWorld(), RULE_SHOW_DEATH_MESSAGES);
        if (!showRule) {
            return;
        }
        String playerName = player.getName();
        UUID playerUuid = player.getUniqueId();
        @SuppressWarnings("deprecation")
        String plainDeath =
                renderComponentPlainText(deathComponent, () -> event.getDeathMessage());
        if (plainDeath.isEmpty()) {
            return;
        }
        asyncRunner.accept(
                () -> service.handleDeath(playerName, playerUuid, plainDeath, showRule));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerAdvancementDone(PlayerAdvancementDoneEvent event) {
        if (event == null
                || event.getPlayer() == null
                || event.getAdvancement() == null
                || !service.config().enabled(EventLogMessage.EventKind.ACHIEVEMENT)) {
            return;
        }
        Advancement advancement = event.getAdvancement();
        NamespacedKey key = advancement.getKey();
        if (key == null) {
            return;
        }
        AdvancementDisplay display;
        try {
            display = advancement.getDisplay();
        } catch (RuntimeException ex) {
            display = null;
        }
        boolean hasDisplay = display != null;
        boolean announceToChat = hasDisplay && display.doesAnnounceToChat() && event.message() != null;
        String keyString = key.asString();
        if (!AdvancementSummary.include(keyString, hasDisplay, announceToChat)) {
            return;
        }
        Player player = event.getPlayer();
        boolean showRule =
                booleanGameRuleChecker.test(player.getWorld(), RULE_SHOW_ADVANCEMENT_MESSAGES);
        if (!showRule) {
            return;
        }
        String title = resolveAdvancementTitle(display.title(), advancement, key);
        String playerName = player.getName();
        UUID playerUuid = player.getUniqueId();
        asyncRunner.accept(
                () ->
                        service.handleAdvancement(
                                playerName,
                                playerUuid,
                                keyString,
                                hasDisplay,
                                announceToChat,
                                title,
                                showRule));
    }

    static boolean readPaperBooleanGameRule(World world, String ruleKey) {
        if (world == null || ruleKey == null) {
            return true;
        }
        try {
            GameRule<Boolean> rule =
                    switch (ruleKey) {
                        case RULE_SHOW_DEATH_MESSAGES -> GameRules.SHOW_DEATH_MESSAGES;
                        case RULE_SHOW_ADVANCEMENT_MESSAGES -> GameRules.SHOW_ADVANCEMENT_MESSAGES;
                        default -> null;
                    };
            if (rule == null) {
                return true;
            }
            Boolean value = world.getGameRuleValue(rule);
            return !Boolean.FALSE.equals(value);
        } catch (LinkageError | RuntimeException ex) {
            return true;
        }
    }

    static String resolveAdvancementTitle(
            Component titleComponent, Advancement advancement, NamespacedKey key) {
        String rendered =
                renderComponentPlainText(
                        titleComponent,
                        () -> tryDiscordSrvAdvancementTitle(advancement));
        if (!rendered.isEmpty()) {
            return rendered;
        }
        return humanizeAdvancementKey(key == null ? "" : key.getKey());
    }

    static String renderComponentPlainText(Component component, Supplier<String> fallbackSupplier) {
        if (component == null) {
            return "";
        }
        String rawKey = component instanceof TranslatableComponent tc ? tc.key() : null;
        String jp = serializeRendered(component, Locale.JAPANESE);
        if (!jp.isEmpty() && !jp.equals(rawKey)) {
            return jp;
        }
        String en = serializeRendered(component, Locale.US);
        if (!en.isEmpty() && !en.equals(rawKey)) {
            return en;
        }
        if (fallbackSupplier != null) {
            try {
                String fb = fallbackSupplier.get();
                if (fb != null && !fb.isBlank()) {
                    String clean = EventLogMessage.sanitizeText(fb, EventLogMessage.MAX_EMBED_AUTHOR_LENGTH);
                    if (!clean.isEmpty() && !clean.equals(rawKey)) {
                        return clean;
                    }
                }
            } catch (RuntimeException ex) {
                // ignore fallback error
            }
        }
        return "";
    }

    private static String serializeRendered(Component component, Locale locale) {
        try {
            Component rendered = GlobalTranslator.render(component, locale);
            String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
            return EventLogMessage.sanitizeText(plain, EventLogMessage.MAX_EMBED_AUTHOR_LENGTH);
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static String tryDiscordSrvAdvancementTitle(Advancement advancement) {
        if (advancement == null) {
            return "";
        }
        try {
            Class<?> cls =
                    Class.forName("github.scarsz.discordsrv.listeners.PlayerAdvancementDoneListener");
            Method m = cls.getMethod("getTitle", Advancement.class);
            Object res = m.invoke(null, advancement);
            return res == null ? "" : String.valueOf(res);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return "";
        }
    }

    static String humanizeAdvancementKey(String keyPath) {
        if (keyPath == null || keyPath.isBlank()) {
            return "";
        }
        String segment = keyPath.strip();
        int slash = segment.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < segment.length()) {
            segment = segment.substring(slash + 1);
        }
        segment = segment.replace('_', ' ').strip();
        return EventLogMessage.sanitizeText(segment, 128);
    }
}
