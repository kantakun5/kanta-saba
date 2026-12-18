package dev.fugu.tv.playback;

import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import java.util.UUID;

/**
 * Permission matrix for TV viewing / playback / queue operations (design
 * section 5.1 table). {@code permission_mode} is re-read inside the writer
 * transaction, so a mode change takes effect immediately for the next
 * transaction; the Paper-side {@code fugu.tv.admin} bit is a main-thread
 * snapshot supplied by the caller (dynamic mid-transaction revocation by an
 * external permission plugin is a documented non-goal of Wave 2A).
 *
 * <p>Viewing interpretation (Wave 2A): {@code OWNER_ONLY} TVs are private
 * (owner/admin may view); {@code QUEUE_ONLY} and {@code EVERYONE} TVs may be
 * viewed by any holder of {@code fugu.tv.use}. Operation rights follow the
 * section 5.1 table exactly.</p>
 */
public final class TvPlaybackPermissions {

    private TvPlaybackPermissions() {}

    public static boolean isOwner(TvPlaybackManager.PlaybackSnapshot tv, UUID actor) {
        return tv != null && actor != null && actor.toString().equals(tv.ownerUuid());
    }

    public static boolean canView(TvPlaybackManager.PlaybackSnapshot tv, UUID actor, boolean isAdmin) {
        if (tv == null || actor == null) {
            return false;
        }
        return switch (tv.permissionMode()) {
            case OWNER_ONLY -> isOwner(tv, actor) || isAdmin;
            case QUEUE_ONLY, EVERYONE -> true;
        };
    }

    /** PLAY / PAUSE / STOP / SEEK / SET_RATE / NEXT. */
    public static boolean canOperatePlayback(TvPlaybackManager.PlaybackSnapshot tv, UUID actor, boolean isAdmin) {
        if (tv == null || actor == null) {
            return false;
        }
        return switch (tv.permissionMode()) {
            case OWNER_ONLY, QUEUE_ONLY -> isOwner(tv, actor) || isAdmin;
            case EVERYONE -> true;
        };
    }

    public static boolean canEnqueue(TvPlaybackManager.PlaybackSnapshot tv, UUID actor, boolean isAdmin) {
        if (tv == null || actor == null) {
            return false;
        }
        return switch (tv.permissionMode()) {
            case OWNER_ONLY -> isOwner(tv, actor) || isAdmin;
            case QUEUE_ONLY, EVERYONE -> true;
        };
    }

    /**
     * @param entryAddedByUuid {@code added_by_uuid} of the queue entry being removed
     * @param entryAlreadyPlayed true when the entry is the currently playing media
     *     (a played entry can never be removed through this path)
     */
    public static boolean canRemoveAt(TvPlaybackManager.PlaybackSnapshot tv, UUID actor, boolean isAdmin,
            String entryAddedByUuid, boolean entryAlreadyPlayed) {
        if (tv == null || actor == null || entryAlreadyPlayed) {
            return false;
        }
        boolean ownerOrAdmin = isOwner(tv, actor) || isAdmin;
        return switch (tv.permissionMode()) {
            case OWNER_ONLY -> ownerOrAdmin;
            case QUEUE_ONLY -> ownerOrAdmin || actor.toString().equals(entryAddedByUuid);
            case EVERYONE -> true;
        };
    }

    public static boolean canClear(TvPlaybackManager.PlaybackSnapshot tv, UUID actor, boolean isAdmin) {
        if (tv == null || actor == null) {
            return false;
        }
        return switch (tv.permissionMode()) {
            case OWNER_ONLY, QUEUE_ONLY -> isOwner(tv, actor) || isAdmin;
            case EVERYONE -> true;
        };
    }

    public static boolean canSetPermissionMode(TvPlaybackManager.PlaybackSnapshot tv, UUID actor, boolean isAdmin) {
        if (tv == null) {
            return false;
        }
        // Console path passes actor == null with isAdmin == true (console-checked by caller).
        return isAdmin || isOwner(tv, actor);
    }

    public static TvStateAnchorFrame.PermissionMode parseMode(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return TvStateAnchorFrame.PermissionMode.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
