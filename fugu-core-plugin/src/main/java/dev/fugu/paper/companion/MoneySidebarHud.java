package dev.fugu.paper.companion;

import io.papermc.paper.scoreboard.numbers.NumberFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

/**
 * Vanilla sidebar on the right. Independent of Fabric Companion packets.
 *
 * <p>Title is a single yen mark (sidebar hides if the title is empty). The amount is a dummy
 * score entry with a custom name so Unicode formatting stays stable.
 */
public final class MoneySidebarHud {
    static final String OBJECTIVE_NAME = "fugucoin";
    static final String ENTRY_NAME = "fugu_bal";
    private final Logger logger;
    private final Set<UUID> hidden = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Boolean> loggedOk = new ConcurrentHashMap<>();

    public MoneySidebarHud(Logger logger) {
        this.logger = logger;
    }

    public boolean toggleHidden(UUID playerId) {
        if (hidden.contains(playerId)) {
            hidden.remove(playerId);
            return false;
        }
        hidden.add(playerId);
        return true;
    }

    public void clear(UUID playerId) {
        hidden.remove(playerId);
        loggedOk.remove(playerId);
        removeDisplay(playerId);
    }

    public void removeDisplay(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            Objective obj = player.getScoreboard().getObjective(OBJECTIVE_NAME);
            if (obj != null) {
                obj.unregister();
            }
        }
    }

    public void update(Player player, String amountLine) {
        if (hidden.contains(player.getUniqueId())) {
            removeDisplay(player.getUniqueId());
            return;
        }
        try {
            Scoreboard board = player.getScoreboard();
            Objective obj = board.getObjective(OBJECTIVE_NAME);
            if (obj == null) {
                obj =
                        board.registerNewObjective(
                                OBJECTIVE_NAME,
                                Criteria.DUMMY,
                                Component.text("¥", NamedTextColor.GOLD));
            }
            obj.displayName(Component.text("¥", NamedTextColor.GOLD));
            obj.setDisplaySlot(DisplaySlot.SIDEBAR);

            Score score = obj.getScore(ENTRY_NAME);
            score.setScore(1);
            score.customName(Component.text(amountLine, NamedTextColor.GOLD));
            score.numberFormat(NumberFormat.blank());
            if (loggedOk.putIfAbsent(player.getUniqueId(), Boolean.TRUE) == null) {
                logger.info("Money sidebar shown for " + player.getName() + " line=" + amountLine);
            }
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Money sidebar update failed for " + player.getName(), ex);
        }
    }
}
