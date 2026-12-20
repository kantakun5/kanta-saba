package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.SkillDefinition;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Action-bar soul/cooldown display. Paper-only fallback. */
public final class CombatHud {
    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final SoulService souls;
    private final CooldownService cooldowns;
    private BukkitTask task;

    public CombatHud(
            JavaPlugin plugin,
            PlayerCombatStore store,
            SoulService souls,
            CooldownService cooldowns) {
        this.plugin = plugin;
        this.store = store;
        this.souls = souls;
        this.cooldowns = cooldowns;
    }

    public void start() {
        if (task != null) {
            return;
        }
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private void tick() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (player.getListeningPluginChannels().contains(dev.fugu.combat.core.CombatProtocolCodec.CHANNEL_STATE_S2C)) {
                continue;
            }
            CombatPlayer data = store.get(player.getUniqueId());
            if (data == null || data.job() == null) {
                continue;
            }
            ActionBarOutbox.show("FuguCombat", player, Component.text(line(player, data), NamedTextColor.GOLD));
        }
    }

    private String line(Player player, CombatPlayer data) {
        StringBuilder out = new StringBuilder();
        out.append("ソウル ").append(souls.souls(player)).append('/').append(souls.cap(player));
        data.ensureLoadout();
        for (int slot = 0; slot < 6; slot++) {
            String skillId = data.loadout().get(slot);
            if (skillId == null || skillId.isBlank()) {
                continue;
            }
            Optional<SkillDefinition> definition = CombatSkills.byId(skillId);
            if (definition.isEmpty()) {
                continue;
            }
            long remaining = cooldowns.remainingMillis(player.getUniqueId(), skillId);
            out.append("  ")
                    .append(definition.get().name())
                    .append(' ')
                    .append(remaining <= 0 ? "OK" : String.format(java.util.Locale.ROOT, "%.1f", remaining / 1000.0));
        }
        return out.toString();
    }
}
