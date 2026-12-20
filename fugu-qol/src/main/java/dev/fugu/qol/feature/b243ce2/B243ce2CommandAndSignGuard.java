package dev.fugu.qol.feature.b243ce2;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Command &amp; sign guard (B-243c-e2 §7, G0-5 + §4): WorldEditDisplay is WE/OP-only,
 * SignManager {@code /sign} is OP-only and never edits FuguSignShop/protected signs, and
 * OpenInv is OP-only. Sign clicks on protected signs are masked (never cancelled), so the
 * SignShop buy/sell click flow keeps working untouched.
 */
public final class B243ce2CommandAndSignGuard implements Listener {

    public static final String MSG_OP_ONLY = "§cこのコマンドは管理者（OP）専用です。";
    public static final String MSG_WE_ONLY = "§cWorldEditDisplay は管理者（WE/OP）専用です。";
    public static final String MSG_SIGN_PROTECTED = "§cFugu看板店および保護施設の看板は SignManager で編集できません。";

    /** WorldEditDisplay use nodes masked to {@code false} for non-holders. */
    public static final List<String> WE_DISPLAY_NODES = List.of(
            "worldeditdisplay.use",
            "worldeditdisplay.use.settings",
            "worldeditdisplay.use.share",
            "worldeditdisplay.use.share.invite",
            "worldeditdisplay.use.share.accept",
            "worldeditdisplay.use.share.revoke",
            "worldeditdisplay.use.share.unwatch",
            "worldeditdisplay.use.share.list",
            "worldeditdisplay.use.view.list",
            "worldeditdisplay.use.view.label",
            "worldeditdisplay.use.view.label.defaultenable",
            "worldeditdisplay.render.auto-enable");

    public static final String PERM_WE_ADMIN = "worldeditdisplay.admin";
    public static final String PERM_WE_STAR = "worldedit.*";
    public static final String PERM_WE_POS = "worldedit.selection.pos";
    public static final String PERM_WE_WAND = "worldedit.wand";
    public static final String PERM_SIGN_ADMIN = "signmanager.command.sign.admin";
    public static final String PERM_SIGN_CLICK = "signmanager.sign.click";
    public static final String PERM_OPENINV_ADMIN = "openinv.admin";

    private static final Set<String> WE_LABELS = Set.of("wedisplay", "worldeditdisplay", "wedisplayreload");
    private static final Set<String> SIGN_LABELS = Set.of("sign", "signmanager:sign");
    private static final Set<String> OPENINV_LABELS =
            Set.of("openinv", "opinv", "invsee", "inv", "invec", "offlineinv", "offlineec");

    private final B243ce2FacilityProbe probe;
    private final B243ce2TransientPermMask weMask;
    private final B243ce2TransientPermMask signMask;

    /** Live guard (two independent session masks: WE display + sign click). */
    public B243ce2CommandAndSignGuard(JavaPlugin owner, B243ce2FacilityProbe probe) {
        this(
                probe,
                new B243ce2TransientPermMask(owner),
                new B243ce2TransientPermMask(owner));
    }

    /** Seam constructor for unit tests. */
    B243ce2CommandAndSignGuard(
            B243ce2FacilityProbe probe, B243ce2TransientPermMask weMask, B243ce2TransientPermMask signMask) {
        this.probe = probe != null ? probe : new B243ce2FacilityProbe();
        this.weMask = weMask != null ? weMask : new B243ce2TransientPermMask((JavaPlugin) null);
        this.signMask = signMask != null ? signMask : new B243ce2TransientPermMask((JavaPlugin) null);
    }

    // ---- pure permission rules ----

    /** WorldEditDisplay holders: OP or any of the WE admin/selection/wand nodes. */
    public static boolean canUseWorldEditDisplay(Player player) {
        if (player == null) {
            return false;
        }
        return safeIsOp(player)
                || safeHasPermission(player, PERM_WE_ADMIN)
                || safeHasPermission(player, PERM_WE_STAR)
                || safeHasPermission(player, PERM_WE_POS)
                || safeHasPermission(player, PERM_WE_WAND);
    }

    /** SignManager {@code /sign} gate before the protected-sign check. */
    public static boolean canUseSignCommand(Player player) {
        return player != null && (safeIsOp(player) || safeHasPermission(player, PERM_SIGN_ADMIN));
    }

    /** OpenInv gate: OP or the explicit admin node (never {@code openinv.self}). */
    public static boolean canUseOpenInv(Player player) {
        return player != null && (safeIsOp(player) || safeHasPermission(player, PERM_OPENINV_ADMIN));
    }

    // ---- pure label rules ----

    public static boolean isWorldEditDisplayCommandLabel(String label) {
        if (label == null) {
            return false;
        }
        String normalized = label.strip().toLowerCase(Locale.ROOT);
        return WE_LABELS.contains(normalized)
                || normalized.startsWith("worldeditdisplay:")
                || normalized.startsWith("wedisplay:");
    }

    public static boolean isSignManagerCommandLabel(String label) {
        return label != null && SIGN_LABELS.contains(label.strip().toLowerCase(Locale.ROOT));
    }

    public static boolean isOpenInvCommandLabel(String label) {
        if (label == null) {
            return false;
        }
        String normalized = label.strip().toLowerCase(Locale.ROOT);
        return OPENINV_LABELS.contains(normalized) || normalized.startsWith("openinv:");
    }

    /** True for sign-like materials (standing, wall and hanging signs). */
    public static boolean isSignMaterial(Material material) {
        return material != null && material.name().contains("SIGN");
    }

    /**
     * Protected-sign/protected-block edit check: any verdict other than UNOWNED (including
     * UNKNOWN and arena) protects the looked-at block from SignManager edits.
     */
    public boolean isProtectedForSignEdit(Block block, Player actor) {
        if (block == null) {
            return false;
        }
        Location location;
        try {
            location = block.getLocation();
        } catch (Throwable ex) {
            return true;
        }
        if (location == null) {
            return true;
        }
        return probe.classify(location, actor) != Verdict.UNOWNED;
    }

    // ---- WorldEditDisplay session sync ----

    /**
     * Syncs the WorldEditDisplay mask for one player: holders get the mask released, everyone
     * else gets every use node masked to {@code false}. Returns whether the player may use it.
     */
    public boolean syncWorldEditDisplay(Player player) {
        if (player == null) {
            return false;
        }
        if (canUseWorldEditDisplay(player)) {
            weMask.release(player);
            return true;
        }
        weMask.maskFalse(player, WE_DISPLAY_NODES);
        return false;
    }

    /** Syncs every online player (registration time). */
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
            syncWorldEditDisplay(player);
        }
    }

    // ---- events ----

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event != null) {
            try {
                syncWorldEditDisplay(event.getPlayer());
            } catch (Throwable ignored) {
                // WE sync retries on the next WE command; never break login.
            }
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
        if (player == null) {
            return;
        }
        String label = B243ce2ChestSorterGuard.commandLabel(message);

        if (isWorldEditDisplayCommandLabel(label)) {
            if (!syncWorldEditDisplay(player)) {
                event.setCancelled(true);
                B243ce2FacilityProbe.sendSafely(player, MSG_WE_ONLY);
            }
            return;
        }

        if (isSignManagerCommandLabel(label)) {
            if (!canUseSignCommand(player)) {
                event.setCancelled(true);
                B243ce2FacilityProbe.sendSafely(player, MSG_OP_ONLY);
                return;
            }
            Block target = safeTargetBlock(player);
            if (target != null && isProtectedForSignEdit(target, player)) {
                event.setCancelled(true);
                B243ce2FacilityProbe.sendSafely(player, MSG_SIGN_PROTECTED);
            }
            return;
        }

        if (isOpenInvCommandLabel(label)) {
            if (!canUseOpenInv(player)) {
                event.setCancelled(true);
                B243ce2FacilityProbe.sendSafely(player, MSG_OP_ONLY);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerInteractSignMask(PlayerInteractEvent event) {
        if (event == null) {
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
        if (isSignMaterial(type) && isProtectedForSignEdit(clicked, player)) {
            signMask.maskFalse(player, PERM_SIGN_CLICK);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerInteractRelease(PlayerInteractEvent event) {
        if (event == null) {
            return;
        }
        try {
            signMask.release(event.getPlayer());
        } catch (Throwable ignored) {
            // Release is best-effort; quit/cleanup are the safety net.
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event == null) {
            return;
        }
        try {
            Player player = event.getPlayer();
            weMask.release(player);
            signMask.release(player);
        } catch (Throwable ignored) {
            // Release is best-effort at quit.
        }
    }

    /** Releases every attachment held by this guard. */
    public void cleanup() {
        weMask.cleanup();
        signMask.cleanup();
    }

    /** WorldEditDisplay mask (diagnostics/tests). */
    public B243ce2TransientPermMask weMask() {
        return weMask;
    }

    /** Sign-click mask (diagnostics/tests). */
    public B243ce2TransientPermMask signMask() {
        return signMask;
    }

    private static Block safeTargetBlock(Player player) {
        try {
            return player.getTargetBlockExact(5);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static boolean safeIsOp(Player player) {
        try {
            return player != null && player.isOp();
        } catch (Throwable ex) {
            return false;
        }
    }

    private static boolean safeHasPermission(Player player, String permission) {
        try {
            return player != null && permission != null && player.hasPermission(permission);
        } catch (Throwable ex) {
            return false;
        }
    }
}
