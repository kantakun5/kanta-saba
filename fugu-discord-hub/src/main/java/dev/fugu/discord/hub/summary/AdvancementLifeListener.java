package dev.fugu.discord.hub.summary;

import dev.fugu.api.summary.LifeKind;
import io.papermc.paper.advancement.AdvancementDisplay;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;

/** Records chat-announced advancements. Recipe advancements stay out. */
public final class AdvancementLifeListener implements Listener {
    private final LifeLog life;

    public AdvancementLifeListener(LifeLog life) {
        this.life = life;
    }

    @EventHandler
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        if (life == null || !life.enabled(LifeKind.ACHIEVEMENT) || event.getPlayer() == null) {
            return;
        }
        Advancement advancement = event.getAdvancement();
        if (advancement == null) {
            return;
        }
        NamespacedKey key = advancement.getKey();
        String full = key == null ? "" : key.toString();
        AdvancementDisplay display = advancement.getDisplay();
        boolean announce = display != null && display.doesAnnounceToChat();
        if (!AdvancementSummary.include(full, display != null, announce)) {
            return;
        }
        String title = "";
        try {
            if (display.title() != null) {
                title = PlainTextComponentSerializer.plainText().serialize(display.title());
            }
        } catch (RuntimeException ex) {
            title = "";
        }
        try {
            life.record(
                    event.getPlayer().getUniqueId(),
                    LifeKind.ACHIEVEMENT,
                    AdvancementSummary.line(event.getPlayer().getName(), title),
                    System.currentTimeMillis());
        } catch (RuntimeException ex) {
            // the advancement still completes
        }
    }
}
