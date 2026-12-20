package dev.fugu.qol.feature.b243ce2;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Session-scoped {@link PermissionAttachment} holder for B-243c-e2 guards.
 *
 * <p>One attachment per player per guard instance is created lazily, permission nodes are set
 * ({@code false} for transient event masking, {@code true} for session grants), and
 * {@link #release} removes the whole attachment so the player's underlying permissions are
 * restored untouched. Event handlers mask at LOW/LOWEST and release at MONITOR (always with
 * {@code ignoreCancelled = false}); {@link PlayerQuit} and {@link #cleanup()} release as a
 * safety net. Distinct guard instances own distinct attachments, so releasing one guard's
 * mask never strips another guard's session grant.
 */
public final class B243ce2TransientPermMask {

    /** Minimal attachment surface used by this mask (live adapter wraps PermissionAttachment). */
    public interface AttachmentHandle {
        void setPermission(String node, boolean value);

        void remove();
    }

    /** Creates one attachment handle for a player; {@code null} means "cannot attach". */
    public interface AttachmentFactory {
        AttachmentHandle attach(Player player);
    }

    private static final class Entry {
        final AttachmentHandle handle;
        final Set<String> nodes = ConcurrentHashMap.newKeySet();

        Entry(AttachmentHandle handle) {
            this.handle = handle;
        }
    }

    private final AttachmentFactory factory;
    private final ConcurrentHashMap<UUID, Entry> entries = new ConcurrentHashMap<>();

    /** Live mask backed by {@code player.addAttachment(owner)}. */
    public B243ce2TransientPermMask(JavaPlugin owner) {
        this(factoryFor(owner));
    }

    /** Test seam: mask backed by an injected attachment factory. */
    B243ce2TransientPermMask(AttachmentFactory factory) {
        this.factory = factory;
    }

    private static AttachmentFactory factoryFor(JavaPlugin owner) {
        return player -> {
            if (owner == null || player == null) {
                return null;
            }
            PermissionAttachment attachment = player.addAttachment(owner);
            if (attachment == null) {
                return null;
            }
            return new AttachmentHandle() {
                @Override
                public void setPermission(String node, boolean value) {
                    attachment.setPermission(node, value);
                }

                @Override
                public void remove() {
                    attachment.remove();
                }
            };
        };
    }

    /** Temporarily sets every node to {@code false} on this guard's attachment for the player. */
    public boolean maskFalse(Player player, Collection<String> nodes) {
        return apply(player, nodes, false);
    }

    /** Temporarily sets every node to {@code false} on this guard's attachment for the player. */
    public boolean maskFalse(Player player, String... nodes) {
        return apply(player, nodes == null ? null : java.util.Arrays.asList(nodes), false);
    }

    /** Grants every node as {@code true} on this guard's session attachment for the player. */
    public boolean grantTrue(Player player, Collection<String> nodes) {
        return apply(player, nodes, true);
    }

    /** Grants every node as {@code true} on this guard's session attachment for the player. */
    public boolean grantTrue(Player player, String... nodes) {
        return apply(player, nodes == null ? null : java.util.Arrays.asList(nodes), true);
    }

    private boolean apply(Player player, Collection<String> nodes, boolean value) {
        if (player == null || nodes == null || nodes.isEmpty()) {
            return false;
        }
        UUID playerId;
        try {
            playerId = player.getUniqueId();
        } catch (Throwable ex) {
            return false;
        }
        if (playerId == null) {
            return false;
        }
        List<String> valid = new ArrayList<>();
        for (String node : nodes) {
            if (node != null && !node.isBlank()) {
                valid.add(node.strip());
            }
        }
        if (valid.isEmpty()) {
            return false;
        }
        Entry entry = entries.get(playerId);
        if (entry == null) {
            AttachmentHandle handle;
            try {
                handle = factory == null ? null : factory.attach(player);
            } catch (Throwable ex) {
                return false;
            }
            if (handle == null) {
                return false;
            }
            Entry created = new Entry(handle);
            Entry raced = entries.putIfAbsent(playerId, created);
            entry = raced != null ? raced : created;
            if (raced != null) {
                // Lost the race: drop the redundant attachment we just created.
                try {
                    handle.remove();
                } catch (Throwable ignored) {
                    // Best effort; the winning entry stays authoritative.
                }
            }
        }
        boolean ok = true;
        for (String node : valid) {
            try {
                entry.handle.setPermission(node, value);
                entry.nodes.add(node);
            } catch (Throwable ex) {
                ok = false;
            }
        }
        return ok;
    }

    /** Removes this guard's attachment for the player (underlying permissions restored). */
    public void release(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId;
        try {
            playerId = player.getUniqueId();
        } catch (Throwable ex) {
            return;
        }
        release(playerId);
    }

    /** Removes this guard's attachment for the player id (quit/cleanup path). */
    public void release(UUID playerId) {
        if (playerId == null) {
            return;
        }
        Entry entry = entries.remove(playerId);
        if (entry != null) {
            try {
                entry.handle.remove();
            } catch (Throwable ignored) {
                // Attachment removal is best effort during quit/shutdown.
            }
        }
    }

    /** Releases every attachment owned by this mask instance. */
    public void cleanup() {
        for (UUID playerId : List.copyOf(entries.keySet())) {
            release(playerId);
        }
        entries.clear();
    }

    /** True when this mask currently holds an attachment for the player. */
    public boolean isAttached(UUID playerId) {
        return playerId != null && entries.containsKey(playerId);
    }

    /** Snapshot of the nodes set on this mask's attachment for the player. */
    public Set<String> attachedNodes(UUID playerId) {
        if (playerId == null) {
            return Set.of();
        }
        Entry entry = entries.get(playerId);
        return entry == null ? Set.of() : Set.copyOf(entry.nodes);
    }

    /** Number of players this mask currently holds an attachment for. */
    public int size() {
        return entries.size();
    }
}
