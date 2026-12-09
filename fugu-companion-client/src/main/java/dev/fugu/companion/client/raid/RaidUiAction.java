package dev.fugu.companion.client.raid;

import java.util.Locale;
import java.util.Set;

/**
 * Client-to-server action payload for {@code fugu:raid_ui_c2s} ({@code FRA1} v1).
 * Validation rules mirror server {@code dev.fugu.raid.RaidUiWireCodec} byte-for-byte.
 */
public record RaidUiAction(String action, String arg) {
    public static final int MAX_ARG_CHARS = 64;

    public static final Set<String> VALID_ACTIONS =
            Set.of(
                    "refresh",
                    "close",
                    "select_tier",
                    "start_run",
                    "join_run",
                    "cancel_wait",
                    "party_create",
                    "party_leave",
                    "party_ready",
                    "party_invite",
                    "party_accept",
                    "party_kick",
                    "sell_artifacts",
                    "open_classic",
                    "op_end",
                    "op_rebuild",
                    "op_resetcd",
                    "op_give_samples");

    public RaidUiAction {
        action = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        arg = arg == null ? "" : arg.trim();
    }

    public boolean isValid() {
        return VALID_ACTIONS.contains(action) && arg.length() <= MAX_ARG_CHARS;
    }

    public static RaidUiAction refresh() {
        return new RaidUiAction("refresh", "");
    }

    public static RaidUiAction close() {
        return new RaidUiAction("close", "");
    }

    public static RaidUiAction selectTier(String tierId) {
        return new RaidUiAction("select_tier", tierId);
    }

    public static RaidUiAction startRun() {
        return new RaidUiAction("start_run", "");
    }

    public static RaidUiAction joinRun() {
        return new RaidUiAction("join_run", "");
    }

    public static RaidUiAction cancelWait() {
        return new RaidUiAction("cancel_wait", "");
    }

    public static RaidUiAction partyCreate() {
        return new RaidUiAction("party_create", "");
    }

    public static RaidUiAction partyLeave() {
        return new RaidUiAction("party_leave", "");
    }

    public static RaidUiAction partyReady() {
        return new RaidUiAction("party_ready", "");
    }

    public static RaidUiAction partyInvite(String target) {
        return new RaidUiAction("party_invite", target);
    }

    public static RaidUiAction partyAccept(String leader) {
        return new RaidUiAction("party_accept", leader);
    }

    public static RaidUiAction partyKick(String targetUuid) {
        return new RaidUiAction("party_kick", targetUuid);
    }

    public static RaidUiAction sellArtifacts() {
        return new RaidUiAction("sell_artifacts", "");
    }

    public static RaidUiAction openClassic() {
        return new RaidUiAction("open_classic", "");
    }

    public static RaidUiAction opEnd() {
        return new RaidUiAction("op_end", "");
    }

    public static RaidUiAction opRebuild(String seedArg) {
        return new RaidUiAction("op_rebuild", seedArg);
    }

    public static RaidUiAction opResetCooldown(String playerArg) {
        return new RaidUiAction("op_resetcd", playerArg);
    }

    public static RaidUiAction opGiveSamples() {
        return new RaidUiAction("op_give_samples", "");
    }
}
