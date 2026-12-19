package dev.fugu.paper.tab;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Book-keeping for the hide calls this plugin owns (B-134 F-3).
 *
 * <p>Bukkit's {@code hidePlayer(plugin, target)} is per-owner and idempotent in practice, but the
 * plugin still needs to know which pairs <em>it</em> hid so that it never calls hide twice, never
 * calls show for a pair it did not hide, and can restore everything on disable. The ledger is pure
 * in-memory state and has no Bukkit dependency, so the negative-count / double-hide rules are unit
 * tested.
 *
 * <p>Only the pair this plugin hid is written here. A hide owned by another plugin is invisible to
 * this ledger: showing our pair never overrides another owner, and another owner's show never
 * cancels ours.
 */
public final class VanishHideLedger {
    public enum Action {
        HIDE,
        SHOW,
        NONE
    }

    public record Edge(UUID viewerId, UUID targetId) {
        public Edge {
            Objects.requireNonNull(viewerId, "viewerId");
            Objects.requireNonNull(targetId, "targetId");
        }
    }

    private final Map<UUID, Set<UUID>> hiddenByViewer = new HashMap<>();

    /**
     * Returns the transition needed for this pair. Calling it twice with the same input returns
     * {@link Action#NONE} the second time, so the caller never issues a duplicate hide or a
     * negative show.
     */
    public Action reconcile(UUID viewerId, UUID targetId, boolean shouldHide) {
        if (viewerId == null || targetId == null || viewerId.equals(targetId)) {
            return Action.NONE;
        }
        Set<UUID> targets = hiddenByViewer.get(viewerId);
        boolean hidden = targets != null && targets.contains(targetId);
        if (shouldHide) {
            if (hidden) {
                return Action.NONE;
            }
            hiddenByViewer.computeIfAbsent(viewerId, ignored -> new LinkedHashSet<>()).add(targetId);
            return Action.HIDE;
        }
        if (!hidden) {
            return Action.NONE;
        }
        targets.remove(targetId);
        if (targets.isEmpty()) {
            hiddenByViewer.remove(viewerId);
        }
        return Action.SHOW;
    }

    /**
     * Reverts a transition whose Bukkit call failed, so the next tick retries instead of silently
     * believing the pair is hidden or visible.
     */
    public void revert(Action action, UUID viewerId, UUID targetId) {
        if (action == null || viewerId == null || targetId == null || viewerId.equals(targetId)) {
            return;
        }
        switch (action) {
            case HIDE -> remove(viewerId, targetId);
            case SHOW ->
                    hiddenByViewer
                            .computeIfAbsent(viewerId, ignored -> new LinkedHashSet<>())
                            .add(targetId);
            case NONE -> {
                // Nothing was changed.
            }
        }
    }

    public boolean isHidden(UUID viewerId, UUID targetId) {
        if (viewerId == null || targetId == null) {
            return false;
        }
        Set<UUID> targets = hiddenByViewer.get(viewerId);
        return targets != null && targets.contains(targetId);
    }

    /** Number of viewer/target pairs this plugin currently hides. For /fugu tab status. */
    public int pairCount() {
        int count = 0;
        for (Set<UUID> targets : hiddenByViewer.values()) {
            count += targets.size();
        }
        return count;
    }

    /**
     * Drops every pair where {@code playerId} is the viewer. The viewer's connection is gone, so no
     * show call is required; the next join starts from an empty ledger and is re-hidden by the next
     * tick.
     */
    public List<Edge> forgetViewer(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        Set<UUID> targets = hiddenByViewer.remove(playerId);
        if (targets == null || targets.isEmpty()) {
            return List.of();
        }
        List<Edge> edges = new ArrayList<>(targets.size());
        for (UUID targetId : targets) {
            edges.add(new Edge(playerId, targetId));
        }
        return List.copyOf(edges);
    }

    /**
     * Drops every pair where {@code playerId} is the target (quit or a rejoin). The hidden entity is
     * gone with the old connection, and the next join must be hidden again.
     */
    public List<Edge> forgetTarget(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        List<Edge> edges = new ArrayList<>();
        for (Map.Entry<UUID, Set<UUID>> entry : hiddenByViewer.entrySet()) {
            if (entry.getValue().remove(playerId)) {
                edges.add(new Edge(entry.getKey(), playerId));
            }
        }
        hiddenByViewer.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        return List.copyOf(edges);
    }

    /**
     * Removes and returns every pair. Used by {@code stop()} to restore all hides while this plugin
     * is still enabled; Paper does not clear hide state when the owning plugin is disabled.
     */
    public List<Edge> drain() {
        List<Edge> edges = new ArrayList<>();
        for (Map.Entry<UUID, Set<UUID>> entry : hiddenByViewer.entrySet()) {
            for (UUID targetId : entry.getValue()) {
                edges.add(new Edge(entry.getKey(), targetId));
            }
        }
        hiddenByViewer.clear();
        return List.copyOf(edges);
    }

    private void remove(UUID viewerId, UUID targetId) {
        Set<UUID> targets = hiddenByViewer.get(viewerId);
        if (targets == null) {
            return;
        }
        targets.remove(targetId);
        if (targets.isEmpty()) {
            hiddenByViewer.remove(viewerId);
        }
    }
}
