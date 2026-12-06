package dev.fugu.api.hub;

import java.util.Objects;
import java.util.UUID;

/**
 * Request passed to {@link HubPanelProvider#inspect(HubPanelRequest)} or {@link
 * HubPanelProvider#act(HubPanelRequest)}.
 */
public record HubPanelRequest(
        UUID playerId, String playerName, String entryId, String actionId, String input) {
    public HubPanelRequest {
        Objects.requireNonNull(playerId, "playerId");
        playerName = playerName == null ? "" : playerName;
        entryId = entryId == null ? "" : entryId;
        actionId = actionId == null ? "" : actionId;
        input = input == null ? "" : input;
    }

    public HubPanelRequest(
            UUID playerId, String playerName, String entryId, String actionId) {
        this(playerId, playerName, entryId, actionId, "");
    }

    public static HubPanelRequest inspect(UUID playerId, String playerName, String entryId) {
        return new HubPanelRequest(playerId, playerName, entryId, "", "");
    }

    public static HubPanelRequest action(
            UUID playerId, String playerName, String entryId, String actionId) {
        return new HubPanelRequest(playerId, playerName, entryId, actionId, "");
    }

    public static HubPanelRequest action(
            UUID playerId, String playerName, String entryId, String actionId, String input) {
        return new HubPanelRequest(playerId, playerName, entryId, actionId, input);
    }

    public boolean hasAction() {
        return !actionId.isEmpty();
    }

    public boolean hasInput() {
        return !input.isEmpty();
    }
}
