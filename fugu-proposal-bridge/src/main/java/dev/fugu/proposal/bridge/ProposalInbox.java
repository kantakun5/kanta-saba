package dev.fugu.proposal.bridge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory proposal inbox — apply goes through PriceOracleService. */
public final class ProposalInbox {
    public enum Status {
        PENDING,
        APPROVED_PARTIAL,
        ACCEPTED_STUB,
        APPLIED,
        REJECTED,
        APPLY_FAILED
    }

    public record Entry(
            String proposalId,
            String json,
            Status status,
            Set<UUID> approvers,
            long notedAtEpochMs,
            String applyDetail) {}

    private final Map<String, Entry> byId = new ConcurrentHashMap<>();

    public void putPending(String proposalId, String json) {
        byId.put(
                proposalId,
                new Entry(
                        proposalId,
                        json,
                        Status.PENDING,
                        ConcurrentHashMap.newKeySet(),
                        System.currentTimeMillis(),
                        ""));
    }

    public Optional<Entry> get(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    public List<Entry> list() {
        return new ArrayList<>(byId.values());
    }

    public Optional<Entry> approve(String id, UUID actor) {
        return approve(id, actor, 2);
    }

    /** @param requiredApprovers 1 = single OP enough; 2 = dual (S10-3 default). */
    public Optional<Entry> approve(String id, UUID actor, int requiredApprovers) {
        Entry e = byId.get(id);
        if (e == null) {
            return Optional.empty();
        }
        if (e.status() == Status.ACCEPTED_STUB
                || e.status() == Status.APPLIED
                || e.status() == Status.REJECTED
                || e.status() == Status.APPLY_FAILED) {
            return Optional.of(e);
        }
        int need = Math.max(1, requiredApprovers);
        Set<UUID> next = new LinkedHashSet<>(e.approvers());
        next.add(actor);
        Status st = next.size() >= need ? Status.ACCEPTED_STUB : Status.APPROVED_PARTIAL;
        Entry updated =
                new Entry(
                        e.proposalId(),
                        e.json(),
                        st,
                        Set.copyOf(next),
                        e.notedAtEpochMs(),
                        e.applyDetail());
        byId.put(id, updated);
        return Optional.of(updated);
    }

    public Optional<Entry> markApplied(String id, String detail) {
        Entry e = byId.get(id);
        if (e == null) {
            return Optional.empty();
        }
        Entry updated =
                new Entry(
                        e.proposalId(),
                        e.json(),
                        Status.APPLIED,
                        e.approvers(),
                        e.notedAtEpochMs(),
                        detail == null ? "" : detail);
        byId.put(id, updated);
        return Optional.of(updated);
    }

    public Optional<Entry> markApplyFailed(String id, String detail) {
        Entry e = byId.get(id);
        if (e == null) {
            return Optional.empty();
        }
        Entry updated =
                new Entry(
                        e.proposalId(),
                        e.json(),
                        Status.APPLY_FAILED,
                        e.approvers(),
                        e.notedAtEpochMs(),
                        detail == null ? "" : detail);
        byId.put(id, updated);
        return Optional.of(updated);
    }

    public void reject(String id) {
        Entry e = byId.get(id);
        if (e == null) {
            return;
        }
        byId.put(
                id,
                new Entry(
                        e.proposalId(),
                        e.json(),
                        Status.REJECTED,
                        e.approvers(),
                        e.notedAtEpochMs(),
                        e.applyDetail()));
    }

    public int size() {
        return byId.size();
    }
}
