package dev.fugu.combat.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Persisted player combat state. */
public final class CombatPlayer {
    private final UUID playerId;
    private CombatJob job;
    private int souls;
    private int passivePoints;
    private int proofs;
    private final Set<String> passives = new LinkedHashSet<>();
    private final List<String> loadout = new ArrayList<>();
    private int pity;
    private boolean firstClear;

    public CombatPlayer(UUID playerId) {
        this.playerId = playerId;
        ensureLoadout();
    }

    public UUID playerId() {
        return playerId;
    }

    public CombatJob job() {
        return job;
    }

    public void job(CombatJob job) {
        this.job = job;
    }

    public boolean hasJob() {
        return job != null;
    }

    public int souls() {
        return souls;
    }

    public void souls(int souls) {
        this.souls = Math.max(0, souls);
    }

    public int passivePoints() {
        return passivePoints;
    }

    public void passivePoints(int passivePoints) {
        this.passivePoints = Math.max(0, passivePoints);
    }

    public void addPassivePoints(int amount) {
        long next = (long) passivePoints + (long) amount;
        passivePoints = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, next));
    }

    public int proofs() {
        return proofs;
    }

    public void proofs(int proofs) {
        this.proofs = Math.max(0, proofs);
    }

    public void addProofs(int amount) {
        long next = (long) proofs + (long) amount;
        proofs = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, next));
    }

    public Set<String> passives() {
        return passives;
    }

    public boolean hasPassive(String id) {
        return passives.contains(id);
    }

    public boolean unlockPassive(String id) {
        return passives.add(id);
    }

    public List<String> loadout() {
        ensureLoadout();
        return loadout;
    }

    public void setLoadoutSlot(int slot, String skillId) {
        ensureLoadout();
        if (slot < 0 || slot >= loadout.size()) {
            return;
        }
        loadout.set(slot, skillId == null ? "" : skillId);
    }

    public void ensureLoadout() {
        while (loadout.size() < 6) {
            loadout.add("");
        }
        while (loadout.size() > 6) {
            loadout.remove(loadout.size() - 1);
        }
    }

    public int pity() {
        return pity;
    }

    public void pity(int pity) {
        this.pity = Math.max(0, pity);
    }

    public int incrementPity() {
        long next = (long) pity + 1L;
        pity = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, next));
        return pity;
    }

    public boolean firstClear() {
        return firstClear;
    }

    public void firstClear(boolean firstClear) {
        this.firstClear = firstClear;
    }
}
