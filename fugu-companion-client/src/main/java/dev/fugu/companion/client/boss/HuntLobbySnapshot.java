package dev.fugu.companion.client.boss;

import java.util.List;

/**
 * Immutable pure-Java snapshot of the {@code /hunt} lobby received over {@code fugu:hunt_lobby_s2c}
 * ({@code FHL1} v1).
 */
public record HuntLobbySnapshot(
        boolean open,
        boolean active,
        boolean isAdmin,
        boolean inArena,
        String selectedBossId,
        List<String> statusLines,
        List<BossEntry> bosses) {

    public static final String CHANNEL_S2C = "fugu:hunt_lobby_s2c";
    public static final String CHANNEL_C2S = "fugu:hunt_lobby_c2s";
    public static final byte VERSION = 1;

    public static final HuntLobbySnapshot EMPTY =
            new HuntLobbySnapshot(false, false, false, false, "", List.of(), List.of());

    public record BossEntry(
            String id,
            String displayName,
            String difficulty,
            int difficultyColorRgb,
            String recommendedPlayers,
            long soloHp,
            long partyHp,
            boolean virtualHp,
            float hpMultiplier,
            String iconItemId,
            List<String> moveLoreLines) {
        public BossEntry {
            id = id == null ? "" : id;
            displayName = displayName == null ? "" : displayName;
            difficulty = difficulty == null ? "" : difficulty;
            recommendedPlayers = recommendedPlayers == null ? "" : recommendedPlayers;
            hpMultiplier = Float.isFinite(hpMultiplier) ? hpMultiplier : 1.0f;
            iconItemId = iconItemId == null ? "" : iconItemId;
            moveLoreLines = moveLoreLines == null ? List.of() : List.copyOf(moveLoreLines);
        }
    }

    public HuntLobbySnapshot {
        selectedBossId = selectedBossId == null ? "" : selectedBossId;
        statusLines = statusLines == null ? List.of() : List.copyOf(statusLines);
        bosses = bosses == null ? List.of() : List.copyOf(bosses);
    }

    /**
     * Returns the currently selected {@link BossEntry}, falling back to the first boss when
     * {@code selectedBossId} is empty or unmatched, or {@code null} when no bosses are present.
     */
    public BossEntry selectedBoss() {
        if (bosses.isEmpty()) {
            return null;
        }
        if (!selectedBossId.isEmpty()) {
            for (BossEntry boss : bosses) {
                if (selectedBossId.equals(boss.id())) {
                    return boss;
                }
            }
            for (BossEntry boss : bosses) {
                if (selectedBossId.equalsIgnoreCase(boss.id())) {
                    return boss;
                }
            }
        }
        return bosses.get(0);
    }
}
