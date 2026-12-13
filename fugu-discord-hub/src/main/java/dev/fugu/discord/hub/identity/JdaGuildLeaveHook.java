package dev.fugu.discord.hub.identity;

import github.scarsz.discordsrv.dependencies.jda.api.events.GenericEvent;
import github.scarsz.discordsrv.dependencies.jda.api.events.guild.member.GuildMemberRemoveEvent;
import github.scarsz.discordsrv.dependencies.jda.api.hooks.EventListener;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * Isolated JDA {@link EventListener} for {@link GuildMemberRemoveEvent} so hub core classes do not
 * eagerly link against shaded JDA types when DiscordSRV is absent in unit tests.
 */
public final class JdaGuildLeaveHook implements EventListener {
    private final BiConsumer<String, String> onGuildLeave;

    public JdaGuildLeaveHook(BiConsumer<String, String> onGuildLeave) {
        this.onGuildLeave = Objects.requireNonNull(onGuildLeave, "onGuildLeave");
    }

    @Override
    public void onEvent(GenericEvent event) {
        if (!(event instanceof GuildMemberRemoveEvent removeEvent)) {
            return;
        }
        try {
            String guildId =
                    removeEvent.getGuild() == null ? null : removeEvent.getGuild().getId();
            String discordId =
                    removeEvent.getUser() == null ? null : removeEvent.getUser().getId();
            if ((discordId == null || discordId.isBlank()) && removeEvent.getMember() != null) {
                discordId = removeEvent.getMember().getId();
            }
            onGuildLeave.accept(guildId, discordId);
        } catch (RuntimeException ex) {
            // Never break JDA's event dispatcher.
        }
    }
}
