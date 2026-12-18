package dev.fugu.life.consent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Party membership snapshot bound into a consent (spec 3.6.5). The hash is the
 * single canonical SHA-256 over the fixed {@code life-party:v1:} encoding.
 */
public record PartyMembershipSnapshot(UUID partyId, long partyCreatedAtMs,
                                      List<UUID> members, long membershipEpoch,
                                      long casterJoinIncarnation, long beneficiaryJoinIncarnation) {

    public PartyMembershipSnapshot {
        Objects.requireNonNull(partyId, "partyId");
        members = List.copyOf(Objects.requireNonNull(members, "members"));
        if (partyCreatedAtMs < 0 || membershipEpoch < 1
            || casterJoinIncarnation < 1 || beneficiaryJoinIncarnation < 1) {
            throw new IllegalArgumentException("party snapshot generations invalid");
        }
    }

    public List<UUID> sortedMembersLowerAscii() {
        List<String> lowered = new ArrayList<>(members.size());
        for (UUID member : members) {
            lowered.add(member.toString().toLowerCase(Locale.ROOT));
        }
        lowered.sort(null);
        List<UUID> sorted = new ArrayList<>(lowered.size());
        for (String value : lowered) {
            sorted.add(UUID.fromString(value));
        }
        return sorted;
    }

    public String membershipSnapshotHash() {
        List<UUID> sorted = sortedMembersLowerAscii();
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                joined.append(',');
            }
            joined.append(sorted.get(i).toString().toLowerCase(Locale.ROOT));
        }
        String canonical = "life-party:v1:" + partyId.toString().toLowerCase(Locale.ROOT)
            + ":" + partyCreatedAtMs
            + ":" + casterJoinIncarnation
            + ":" + beneficiaryJoinIncarnation
            + ":" + membershipEpoch
            + ":" + sorted.size()
            + ":" + joined;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
