package dev.fugu.companion.client.koma;

import java.util.List;
import java.util.UUID;

/**
 * Client-side immutable snapshot decoded from {@code fugu:koma_s2c} ({@code FKM1} v1).
 */
public record KomaSnapshot(
        boolean open,
        String encounterId,
        String title,
        String sourceKind,
        String phase,
        boolean soloDraft,
        int remainingSeconds,
        int totalPhaseSeconds,
        int consolationCoins,
        int consolationProofs,
        UUID viewerId,
        String viewerChoiceEntryId,
        boolean viewerConfirmed,
        List<ParticipantView> participants,
        List<EntryView> entries,
        BattleView activeBattle,
        ResultView result) {

    public static final UUID ZERO_UUID = new UUID(0L, 0L);

    public static final KomaSnapshot EMPTY =
            new KomaSnapshot(
                    false,
                    "",
                    "",
                    "DEMO",
                    "SELECTING",
                    false,
                    0,
                    0,
                    0,
                    0,
                    ZERO_UUID,
                    "",
                    false,
                    List.of(),
                    List.of(),
                    null,
                    null);

    public KomaSnapshot {
        encounterId = nonNull(encounterId);
        title = nonNull(title);
        sourceKind = nonNull(sourceKind);
        phase = nonNull(phase);
        viewerId = viewerId == null ? ZERO_UUID : viewerId;
        viewerChoiceEntryId = nonNull(viewerChoiceEntryId);
        participants = participants == null ? List.of() : List.copyOf(participants);
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    public boolean hasActiveBattle() {
        return activeBattle != null;
    }

    public boolean hasResult() {
        return result != null;
    }

    public record ParticipantView(
            UUID playerId,
            String name,
            float weight,
            String mvpLabel,
            int colorIndex,
            boolean confirmed,
            String choiceEntryId) {
        public ParticipantView {
            playerId = playerId == null ? ZERO_UUID : playerId;
            name = nonNull(name);
            mvpLabel = nonNull(mvpLabel);
            choiceEntryId = nonNull(choiceEntryId);
        }
    }

    public record EntryView(
            String id,
            String tier,
            String displayName,
            String iconMaterialKey,
            boolean enchantedGlint,
            int coins,
            int proofs,
            String ticketRarity,
            int ticketCount,
            int combatSkillRollTier,
            List<String> loreLines,
            UUID confirmedWinnerId,
            String confirmedWinnerName) {
        public EntryView {
            id = nonNull(id);
            tier = nonNull(tier);
            displayName = nonNull(displayName);
            iconMaterialKey = nonNull(iconMaterialKey);
            ticketRarity = nonNull(ticketRarity);
            loreLines = loreLines == null ? List.of() : List.copyOf(loreLines);
            confirmedWinnerName = confirmedWinnerId == null ? "" : nonNull(confirmedWinnerName);
        }

        public boolean hasWinner() {
            return confirmedWinnerId != null;
        }
    }

    public record BattleView(
            long battleSeed,
            String contestedEntryId,
            int battleIndex,
            int totalBattles,
            int durationMs,
            int elapsedMs,
            List<UUID> contenderIds,
            List<UUID> eliminationOrder) {
        public BattleView {
            contestedEntryId = nonNull(contestedEntryId);
            contenderIds = contenderIds == null ? List.of() : List.copyOf(contenderIds);
            eliminationOrder = eliminationOrder == null ? List.of() : List.copyOf(eliminationOrder);
        }
    }

    public record ResultView(
            String headline,
            boolean viewerLostAnyBattle,
            int consolationCoinsGranted,
            int consolationProofsGranted,
            List<OutcomeRow> outcomes) {
        public ResultView {
            headline = nonNull(headline);
            outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
        }
    }

    public record OutcomeRow(
            String entryId,
            String entryName,
            String tier,
            String iconMaterialKey,
            UUID winnerId,
            String winnerName) {
        public OutcomeRow {
            entryId = nonNull(entryId);
            entryName = nonNull(entryName);
            tier = nonNull(tier);
            iconMaterialKey = nonNull(iconMaterialKey);
            winnerId = winnerId == null ? ZERO_UUID : winnerId;
            winnerName = nonNull(winnerName);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
