package dev.fugu.qol.feature.b243ce2;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * EnderChest progression guard (B-243c-e2 §5, G0-3): FuguLife explorer levels unlock extra
 * ender-chest boxes (Lv30 -&gt; 2 boxes, Lv60 -&gt; 3, Lv100 -&gt; 4; everyone starts with 1).
 *
 * <p>Granted box counts are monotonic within a session: a later lower/unreadable level never
 * revokes boxes already granted. Grants are additive {@code true} session permissions only
 * ({@code enderchest.boxes.2/3/4}); {@code false} is never set, so LuckPerms grants coexist.
 * The live level lookup goes through the package-private {@link B243ce2LifeBridgeHelper}
 * inside {@code try/catch (LinkageError | RuntimeException)} (Profile S isolation).
 */
public final class B243ce2EnderchestProgressionGuard implements Listener {

    public static final String PERM_BOXES_2 = "enderchest.boxes.2";
    public static final String PERM_BOXES_3 = "enderchest.boxes.3";
    public static final String PERM_BOXES_4 = "enderchest.boxes.4";

    private static final Set<String> ENDER_COMMANDS =
            Set.of("ec", "enderchest", "enderchest:ec", "enderchest:enderchest");

    /** Explorer-level source seam (live impl delegates to the life bridge helper). */
    public interface ExplorerLevelSource {
        int explorerLevel(UUID playerId);
    }

    private final B243ce2TransientPermMask mask;
    private final ExplorerLevelSource levelSource;
    private final ConcurrentHashMap<UUID, Integer> grantedBoxes = new ConcurrentHashMap<>();

    /** Live guard (level source via {@link B243ce2LifeBridgeHelper}). */
    public B243ce2EnderchestProgressionGuard(JavaPlugin owner) {
        this(new B243ce2TransientPermMask(owner), B243ce2EnderchestProgressionGuard::liveExplorerLevel);
    }

    /** Seam constructor for unit tests. */
    B243ce2EnderchestProgressionGuard(B243ce2TransientPermMask mask, ExplorerLevelSource levelSource) {
        this.mask = mask != null ? mask : new B243ce2TransientPermMask((JavaPlugin) null);
        this.levelSource = levelSource != null ? levelSource : playerId -> -1;
    }

    private static int liveExplorerLevel(UUID playerId) {
        try {
            return B243ce2LifeBridgeHelper.liveExplorerLevel(playerId);
        } catch (LinkageError | RuntimeException ex) {
            // Profile S: life-skill SPI classes may be absent; degrade to "unregistered".
            return -1;
        }
    }

    // ---- pure progression ----

    /** Boxes for an explorer level: {@code >=100 -> 4, >=60 -> 3, >=30 -> 2, otherwise 1}. */
    public static int boxesForExplorerLevel(int explorerLevel) {
        if (explorerLevel >= 100) {
            return 4;
        }
        if (explorerLevel >= 60) {
            return 3;
        }
        if (explorerLevel >= 30) {
            return 2;
        }
        return 1;
    }

    /** Cumulative grant nodes for a box count (2..4 maps to boxes.2 .. boxes.N). */
    public static List<String> permissionNodesForBoxes(int boxes) {
        List<String> nodes = new ArrayList<>();
        if (boxes >= 2) {
            nodes.add(PERM_BOXES_2);
        }
        if (boxes >= 3) {
            nodes.add(PERM_BOXES_3);
        }
        if (boxes >= 4) {
            nodes.add(PERM_BOXES_4);
        }
        return List.copyOf(nodes);
    }

    /** True for the ender-chest command labels ({@code /ec}, {@code /enderchest}, namespaced). */
    public static boolean isEnderChestCommandLabel(String label) {
        return label != null && ENDER_COMMANDS.contains(label.strip().toLowerCase(Locale.ROOT));
    }

    // ---- sync ----

    /**
     * Syncs one player: resolves the explorer level, applies the monotonic session maximum,
     * and grants the cumulative box nodes as {@code true}. Returns the granted box count
     * (1 when nothing extra was ever granted this session).
     */
    public int syncPlayer(Player player) {
        if (player == null) {
            return 1;
        }
        UUID playerId;
        try {
            playerId = player.getUniqueId();
        } catch (Throwable ex) {
            return 1;
        }
        if (playerId == null) {
            return 1;
        }
        int level;
        try {
            level = levelSource.explorerLevel(playerId);
        } catch (LinkageError | RuntimeException ex) {
            level = -1;
        }
        return applyLevel(player, playerId, level);
    }

    /** Level-explicit sync core (unit-test seam). */
    int applyLevel(Player player, UUID playerId, int explorerLevel) {
        int attained = boxesForExplorerLevel(explorerLevel);
        int current = grantedBoxes.getOrDefault(playerId, 1);
        int merged = Math.max(current, attained);
        grantedBoxes.put(playerId, merged);
        if (merged >= 2) {
            mask.grantTrue(player, permissionNodesForBoxes(merged));
        }
        return merged;
    }

    /** Syncs every currently online player (called at registration). */
    public void syncAllOnline() {
        Collection<? extends Player> online;
        try {
            online = Bukkit.getOnlinePlayers();
        } catch (Throwable ex) {
            return;
        }
        if (online == null) {
            return;
        }
        for (Player player : online) {
            syncPlayer(player);
        }
    }

    /** Session-granted box count for one player (1 = baseline, never granted extra). */
    public int grantedBoxes(UUID playerId) {
        return playerId == null ? 1 : grantedBoxes.getOrDefault(playerId, 1);
    }

    /** Drops the session cache + attachment for one player (quit path). */
    public void releasePlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        grantedBoxes.remove(playerId);
        mask.release(playerId);
    }

    // ---- events ----

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event != null) {
            try {
                syncPlayer(event.getPlayer());
            } catch (Throwable ignored) {
                // Sync is additive-only; a failure here retries on the next interact/command.
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked;
        Player player;
        try {
            clicked = event.getClickedBlock();
            player = event.getPlayer();
        } catch (Throwable ex) {
            return;
        }
        if (clicked == null || player == null) {
            return;
        }
        Material type;
        try {
            type = clicked.getType();
        } catch (Throwable ex) {
            return;
        }
        if (type == Material.ENDER_CHEST) {
            syncPlayer(player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (event == null) {
            return;
        }
        String message;
        Player player;
        try {
            message = event.getMessage();
            player = event.getPlayer();
        } catch (Throwable ex) {
            return;
        }
        if (player != null && isEnderChestCommandLabel(B243ce2ChestSorterGuard.commandLabel(message))) {
            syncPlayer(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event == null) {
            return;
        }
        try {
            Player player = event.getPlayer();
            if (player != null) {
                releasePlayer(player.getUniqueId());
            }
        } catch (Throwable ignored) {
            // Quit release is best-effort; cleanup() is the safety net.
        }
    }

    /** Releases every session attachment and clears the monotonic cache. */
    public void cleanup() {
        mask.cleanup();
        grantedBoxes.clear();
    }

    /** Attached mask (diagnostics/tests). */
    public B243ce2TransientPermMask mask() {
        return mask;
    }
}
