package dev.fugu.qol.feature.dragon;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Payment ranking and the payment-vector perturbation inspection (§4.4 (1)).
 *
 * <p>Tie-break is the lexicographic order of the canonical UUID string
 * ({@code a.toString().compareTo(b.toString())}); {@code UUID#compareTo} is forbidden because its
 * signed-MSB ordering would place a leading {@code 8}-{@code f} UUID below the all-zero phantom.
 * The phantom {@code 00000000-0000-0000-0000-000000000000} is therefore always the mathematical
 * minimum of the tie-break.
 */
public final class DragonPayoutPlanner {

    public static final double EPS = 1e-4;
    public static final UUID PHANTOM_UUID = UUID.fromString("00000000-0000-0000-0000-000000000000");
    public static final long AMOUNT_RANK_1_MINOR = 300_000L;
    public static final long AMOUNT_RANK_2_MINOR = 150_000L;
    public static final long AMOUNT_RANK_3_MINOR = 50_000L;
    public static final double MIN_QUALIFYING_DAMAGE = 1.0;

    private DragonPayoutPlanner() {}

    public record Participant(UUID playerUuid, double damage, int crystals) {
        public Participant {
            Objects.requireNonNull(playerUuid, "playerUuid");
            if (!Double.isFinite(damage) || damage < 0.0) {
                throw new IllegalArgumentException("damage must be finite and >= 0: " + damage);
            }
            if (crystals < 0) {
                throw new IllegalArgumentException("crystals must be >= 0: " + crystals);
            }
        }
    }

    public record Ranked(UUID playerUuid, int rank, long amountMinor, double damage, int crystals) {}

    /**
     * @param paymentVectorInvariant true iff no worst-case single-recipient perturbation changes any
     *                               recorded player's payment (the FROZEN precondition)
     * @param baselineVector payment of every recorded player in the unperturbed ranking
     * @param perturbedVector payment vector of the first changing worst case (or the baseline)
     * @param worstCasePlayer the candidate that was boosted for {@code perturbedVector}
     */
    public record PerturbationResult(
            boolean paymentVectorInvariant,
            Map<UUID, Long> baselineVector,
            Map<UUID, Long> perturbedVector,
            UUID worstCasePlayer,
            String detail) {
        public boolean frozenEligible() {
            return paymentVectorInvariant;
        }

        public boolean trackingGapRequired() {
            return !paymentVectorInvariant;
        }
    }

    /** Damage desc, then crystals desc, then UUID-string lexicographic asc. Never UUID#compareTo. */
    public static final Comparator<Participant> RANK_COMPARATOR =
            (a, b) -> {
                int byDamage = Double.compare(b.damage(), a.damage());
                if (byDamage != 0) {
                    return byDamage;
                }
                int byCrystals = Integer.compare(b.crystals(), a.crystals());
                if (byCrystals != 0) {
                    return byCrystals;
                }
                return a.playerUuid().toString().compareTo(b.playerUuid().toString());
            };

    public static List<Participant> merged(Collection<Participant> participants) {
        Map<UUID, Participant> byPlayer = new LinkedHashMap<>();
        if (participants != null) {
            for (Participant participant : participants) {
                if (participant == null) {
                    continue;
                }
                byPlayer.merge(
                        participant.playerUuid(),
                        participant,
                        (left, right) ->
                                new Participant(
                                        left.playerUuid(),
                                        left.damage() + right.damage(),
                                        left.crystals() + right.crystals()));
            }
        }
        List<Participant> result = new ArrayList<>(byPlayer.values());
        result.sort(Comparator.comparing(participant -> participant.playerUuid().toString()));
        return result;
    }

    public static boolean eligible(Participant participant) {
        return participant != null
                && (participant.damage() >= MIN_QUALIFYING_DAMAGE - 1e-9 || participant.crystals() >= 1);
    }

    public static long amountForRank(int rank) {
        return switch (rank) {
            case 1 -> AMOUNT_RANK_1_MINOR;
            case 2 -> AMOUNT_RANK_2_MINOR;
            case 3 -> AMOUNT_RANK_3_MINOR;
            default -> 0L;
        };
    }

    /** Top-3 payments among qualifying participants; ranks are gapless 1..3. */
    public static List<Ranked> rankPayments(Collection<Participant> participants) {
        List<Participant> sorted = new ArrayList<>(merged(participants));
        sorted.sort(RANK_COMPARATOR);
        List<Ranked> ranked = new ArrayList<>();
        for (Participant participant : sorted) {
            if (ranked.size() >= 3) {
                break;
            }
            if (!eligible(participant)) {
                continue;
            }
            int rank = ranked.size() + 1;
            ranked.add(new Ranked(participant.playerUuid(), rank, amountForRank(rank), participant.damage(), participant.crystals()));
        }
        return List.copyOf(ranked);
    }

    /** Top-5 display order over every recorded participant (qualification is a payment rule only). */
    public static List<Participant> top5(Collection<Participant> participants) {
        List<Participant> sorted = new ArrayList<>(merged(participants));
        sorted.sort(RANK_COMPARATOR);
        return List.copyOf(sorted.subList(0, Math.min(5, sorted.size())));
    }

    /**
     * Payment of every recorded participant (0 for unqualified / rank &gt; 3), keyed in UUID-string
     * order for deterministic output.
     */
    public static Map<UUID, Long> paymentVector(Collection<Participant> participants) {
        Map<UUID, Long> vector = new LinkedHashMap<>();
        for (Participant participant : merged(participants)) {
            vector.put(participant.playerUuid(), 0L);
        }
        for (Ranked ranked : rankPayments(participants)) {
            vector.put(ranked.playerUuid(), ranked.amountMinor());
        }
        return Map.copyOf(vector);
    }

    /**
     * Worst-case perturbation inspection (§4.4): every recorded player (including unqualified
     * {@code < 1.0} participants) and the phantom each receive {@code +(unattributedDamage + ε)}
     * damage and {@code +unattributedCrystals} crystals, one candidate at a time. The encounter may
     * freeze only when no recorded player's payment changes under every single-candidate boost.
     * The phantom's own payment is never compared — only recorded players count.
     */
    public static PerturbationResult inspect(
            Collection<Participant> participants, double unattributedDamage, int unattributedCrystals) {
        Objects.requireNonNull(participants, "participants");
        if (!Double.isFinite(unattributedDamage) || unattributedDamage < 0.0 || unattributedCrystals < 0) {
            throw new IllegalArgumentException("unattributed values must be finite and >= 0");
        }
        List<Participant> recorded = merged(participants);
        Map<UUID, Long> baseline = paymentVector(recorded);
        double boostDamage = unattributedDamage + EPS;

        List<UUID> candidates = new ArrayList<>();
        for (Participant participant : recorded) {
            candidates.add(participant.playerUuid());
        }
        boolean phantomRecorded = baseline.containsKey(PHANTOM_UUID);
        if (!phantomRecorded) {
            candidates.add(PHANTOM_UUID);
        }

        for (UUID candidate : candidates) {
            List<Participant> perturbed = new ArrayList<>();
            boolean replaced = phantomRecorded && PHANTOM_UUID.equals(candidate);
            for (Participant participant : recorded) {
                if (participant.playerUuid().equals(candidate)) {
                    perturbed.add(new Participant(
                            candidate, participant.damage() + boostDamage, participant.crystals() + unattributedCrystals));
                    replaced = true;
                } else {
                    perturbed.add(participant);
                }
            }
            if (!replaced) {
                perturbed.add(new Participant(PHANTOM_UUID, boostDamage, unattributedCrystals));
            }
            Map<UUID, Long> perturbedVector = new LinkedHashMap<>(paymentVector(perturbed));
            if (!phantomRecorded) {
                perturbedVector.remove(PHANTOM_UUID);
            }
            for (Map.Entry<UUID, Long> entry : baseline.entrySet()) {
                long before = entry.getValue();
                long after = perturbedVector.getOrDefault(entry.getKey(), 0L);
                if (before != after) {
                    return new PerturbationResult(
                            false,
                            baseline,
                            Map.copyOf(perturbedVector),
                            candidate,
                            "worst-case boost of " + candidate + " changes payment of " + entry.getKey()
                                    + ": " + before + " -> " + after);
                }
            }
        }
        return new PerturbationResult(
                true, baseline, baseline, null, "payment vector invariant under every single-candidate worst-case boost");
    }

    // ---- deterministic payout identity fields (§4.4 (2), CurrencyCore-compatible) ----

    public static String idempotencyKey(String encounterId, int rank, UUID playerUuid) {
        return "fuguqol:dragon_payout:" + encounterId + ":rank" + rank + ":" + playerUuid;
    }

    public static String reasonForRank(int rank) {
        return "fuguqol.dragon_dmg.rank_" + rank;
    }

    public static String sinkAccountId(UUID playerUuid) {
        return "player:" + playerUuid + ":fugu_coin";
    }

    public static String payloadHash(String idempotencyKey, UUID playerUuid, long amountMinor, String reason) {
        return sha256HexUtf8(idempotencyKey + "|" + playerUuid + "|fugu_coin|" + amountMinor + "|" + reason);
    }

    public static String sha256HexUtf8(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
