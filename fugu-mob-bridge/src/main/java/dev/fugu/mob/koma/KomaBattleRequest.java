package dev.fugu.mob.koma;

import java.util.List;
import java.util.Objects;

/** Immutable launch specification for a Koma Battle session. */
public record KomaBattleRequest(
        String encounterId,
        String title,
        KomaSourceKind sourceKind,
        List<KomaParticipant> participants,
        List<KomaEntry> entries,
        int autoOpenDelayTicks,
        int selectSeconds,
        int reselectSeconds,
        int consolationCoins,
        int consolationProofs,
        boolean soloDraft) {
    public KomaBattleRequest {
        Objects.requireNonNull(encounterId, "encounterId");
        title = (title == null || title.isBlank()) ? "コマバトル" : title;
        sourceKind = sourceKind == null ? KomaSourceKind.DEMO : sourceKind;
        participants = participants == null ? List.of() : List.copyOf(participants);
        entries = entries == null ? List.of() : List.copyOf(entries);
        autoOpenDelayTicks = Math.max(0, autoOpenDelayTicks);
        selectSeconds = Math.max(1, selectSeconds);
        reselectSeconds = Math.max(1, reselectSeconds);
        consolationCoins = Math.max(0, consolationCoins);
        consolationProofs = Math.max(0, consolationProofs);
    }
}
