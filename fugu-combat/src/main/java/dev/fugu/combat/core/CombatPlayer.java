package dev.fugu.combat.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
    private final List<String> loadoutUids = new ArrayList<>();
    private final Map<CombatJob, List<String>> jobLoadouts = new EnumMap<>(CombatJob.class);
    private final Map<CombatJob, List<String>> jobLoadoutUids = new EnumMap<>(CombatJob.class);
    private final Set<CombatJob> starterClaimedJobs = EnumSet.noneOf(CombatJob.class);
    private final List<StoredSkill> storage = new ArrayList<>();
    private CombatMode mode = CombatMode.LIFE;
    private int pity;
    private boolean firstClear;
    private long combatXp;
    private long lifeXp;
    private final Map<CombatJob, Long> jobXp = new EnumMap<>(CombatJob.class);
    private final Set<String> globalRunes = new LinkedHashSet<>();
    private final Set<String> equippedGlobalRunes = new LinkedHashSet<>();
    private final Map<CombatJob, Set<String>> jobRunes = new EnumMap<>(CombatJob.class);
    private final Map<CombatJob, Set<String>> equippedJobRunes = new EnumMap<>(CombatJob.class);
    private boolean rpgMigrated;
    private long migratedLifetimeXp;
    private final List<Integer> macro = new ArrayList<>();

    public CombatPlayer(UUID playerId) {
        this.playerId = playerId;
        ensureLoadout();
        ensureRuneCores();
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
        passivePoints = Math.max(0, passivePoints + amount);
    }

    public int proofs() {
        return proofs;
    }

    public void proofs(int proofs) {
        this.proofs = Math.max(0, proofs);
    }

    public void addProofs(int amount) {
        proofs = Math.max(0, proofs + amount);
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

    public void clearPassives() {
        passives.clear();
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
        String next = skillId == null ? "" : skillId;
        String prev = loadout.get(slot);
        loadout.set(slot, next);
        if (next.isBlank() || !next.equals(prev)) {
            loadoutUids.set(slot, "");
        }
    }

    public void setLoadoutBinding(int slot, String skillId, String uid) {
        ensureLoadout();
        if (slot < 0 || slot >= loadout.size()) {
            return;
        }
        loadout.set(slot, skillId == null ? "" : skillId);
        loadoutUids.set(slot, uid == null ? "" : uid);
    }

    public List<String> loadoutUids() {
        ensureLoadout();
        return loadoutUids;
    }

    public String loadoutUid(int slot) {
        ensureLoadout();
        if (slot < 0 || slot >= loadoutUids.size()) {
            return "";
        }
        return loadoutUids.get(slot);
    }

    public void setLoadoutUid(int slot, String uid) {
        ensureLoadout();
        if (slot < 0 || slot >= loadoutUids.size()) {
            return;
        }
        loadoutUids.set(slot, uid == null ? "" : uid);
    }

    public void ensureLoadout() {
        while (loadout.size() < 6) {
            loadout.add("");
        }
        while (loadout.size() > 6) {
            loadout.remove(loadout.size() - 1);
        }
        while (loadoutUids.size() < 6) {
            loadoutUids.add("");
        }
        while (loadoutUids.size() > 6) {
            loadoutUids.remove(loadoutUids.size() - 1);
        }
    }

    public void saveCurrentLoadoutForJob() {
        if (job == null) {
            return;
        }
        ensureLoadout();
        jobLoadouts.put(job, List.copyOf(loadout));
        jobLoadoutUids.put(job, List.copyOf(loadoutUids));
    }

    public void switchJobLoadout(CombatJob target) {
        saveCurrentLoadoutForJob();
        this.job = target;
        ensureLoadout();
        List<String> savedSkills = target == null ? null : jobLoadouts.get(target);
        List<String> savedUids = target == null ? null : jobLoadoutUids.get(target);
        for (int i = 0; i < 6; i++) {
            String skill = savedSkills != null && i < savedSkills.size() ? savedSkills.get(i) : "";
            String uid = savedUids != null && i < savedUids.size() ? savedUids.get(i) : "";
            loadout.set(i, skill == null ? "" : skill);
            loadoutUids.set(i, uid == null ? "" : uid);
        }
    }

    public boolean hasSavedLoadout(CombatJob targetJob) {
        return targetJob != null && jobLoadouts.containsKey(targetJob);
    }

    public Map<CombatJob, List<String>> jobLoadouts() {
        return Collections.unmodifiableMap(jobLoadouts);
    }

    public Map<CombatJob, List<String>> jobLoadoutUids() {
        return Collections.unmodifiableMap(jobLoadoutUids);
    }

    public void putJobLoadout(CombatJob targetJob, List<String> skills, List<String> uids) {
        if (targetJob == null) {
            return;
        }
        List<String> normalizedSkills = new ArrayList<>(6);
        List<String> normalizedUids = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            String skill = skills != null && i < skills.size() && skills.get(i) != null ? skills.get(i) : "";
            String uid = uids != null && i < uids.size() && uids.get(i) != null ? uids.get(i) : "";
            normalizedSkills.add(skill);
            normalizedUids.add(uid);
        }
        jobLoadouts.put(targetJob, List.copyOf(normalizedSkills));
        jobLoadoutUids.put(targetJob, List.copyOf(normalizedUids));
    }

    public boolean hasClaimedStarter(CombatJob targetJob) {
        return targetJob != null && starterClaimedJobs.contains(targetJob);
    }

    public void markStarterClaimed(CombatJob targetJob) {
        if (targetJob != null) {
            starterClaimedJobs.add(targetJob);
        }
    }

    public Set<CombatJob> starterClaimedJobs() {
        return Collections.unmodifiableSet(starterClaimedJobs);
    }

    public boolean hasAnySkillForJob(CombatJob targetJob) {
        if (targetJob == null) {
            return false;
        }
        String targetJobId = targetJob.id();
        for (StoredSkill skill : storage) {
            if (CombatSkills.byId(skill.item().skillId())
                    .map(def -> def.jobId().equals(targetJobId))
                    .orElse(false)) {
                return true;
            }
        }
        return false;
    }

    public CombatMode mode() {
        return mode == null ? CombatMode.LIFE : mode;
    }

    public void mode(CombatMode mode) {
        this.mode = mode == null ? CombatMode.LIFE : mode;
    }

    public List<StoredSkill> storage() {
        return storage;
    }

    public StoredSkill addSkill(SkillItem item) {
        StoredSkill stored = new StoredSkill(UUID.randomUUID().toString(), item, false);
        storage.add(stored);
        return stored;
    }

    public void addStoredSkill(StoredSkill stored) {
        if (stored == null) {
            return;
        }
        removeSkill(stored.uid());
        storage.add(stored);
    }

    public StoredSkill findSkill(String uid) {
        if (uid == null || uid.isBlank()) {
            return null;
        }
        for (StoredSkill skill : storage) {
            if (skill.uid().equals(uid)) {
                return skill;
            }
        }
        return null;
    }

    public StoredSkill bestSkill(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return null;
        }
        StoredSkill best = null;
        long bestScore = Long.MIN_VALUE;
        for (StoredSkill skill : storage) {
            if (!skill.item().skillId().equals(skillId)) {
                continue;
            }
            long score = StoredSkill.score(skill.item());
            if (best == null || score > bestScore) {
                best = skill;
                bestScore = score;
            }
        }
        return best;
    }

    public boolean replaceSkill(String uid, SkillItem nextItem) {
        if (uid == null || uid.isBlank() || nextItem == null) {
            return false;
        }
        for (int i = 0; i < storage.size(); i++) {
            StoredSkill current = storage.get(i);
            if (current.uid().equals(uid)) {
                storage.set(i, current.withItem(nextItem));
                return true;
            }
        }
        return false;
    }

    public boolean setSkillLocked(String uid, boolean locked) {
        if (uid == null || uid.isBlank()) {
            return false;
        }
        for (int i = 0; i < storage.size(); i++) {
            StoredSkill current = storage.get(i);
            if (current.uid().equals(uid)) {
                storage.set(i, current.withLocked(locked));
                return true;
            }
        }
        return false;
    }

    public StoredSkill removeSkill(String uid) {
        if (uid == null || uid.isBlank()) {
            return null;
        }
        for (int i = 0; i < storage.size(); i++) {
            if (storage.get(i).uid().equals(uid)) {
                return storage.remove(i);
            }
        }
        return null;
    }

    public int pity() {
        return pity;
    }

    public void pity(int pity) {
        this.pity = Math.max(0, pity);
    }

    public int incrementPity() {
        pity = Math.max(0, pity + 1);
        return pity;
    }

    public boolean firstClear() {
        return firstClear;
    }

    public void firstClear(boolean firstClear) {
        this.firstClear = firstClear;
    }

    public long combatXp() {
        return combatXp;
    }

    public void combatXp(long combatXp) {
        this.combatXp = Math.max(0L, combatXp);
    }

    public void addCombatXp(long delta) {
        if (delta > 0L) {
            this.combatXp =
                    delta > Long.MAX_VALUE - this.combatXp
                            ? Long.MAX_VALUE
                            : this.combatXp + delta;
        }
    }

    public boolean rpgMigrated() {
        return rpgMigrated;
    }

    public void rpgMigrated(boolean rpgMigrated) {
        this.rpgMigrated = rpgMigrated;
    }

    public long migratedLifetimeXp() {
        return migratedLifetimeXp;
    }

    public void migratedLifetimeXp(long migratedLifetimeXp) {
        this.migratedLifetimeXp = Math.max(0L, migratedLifetimeXp);
    }

    public List<Integer> macro() {
        return Collections.unmodifiableList(macro);
    }

    public void macro(List<Integer> values) {
        macro.clear();
        if (values == null) {
            return;
        }
        for (Integer value : values) {
            if (value != null && value >= 0 && value <= 5) {
                macro.add(value);
                if (macro.size() >= 5) {
                    break;
                }
            }
        }
    }

    public List<Integer> effectiveMacro() {
        return macro.isEmpty() ? List.of(2, 0, 1) : List.copyOf(macro);
    }

    public void ensureRuneCores() {
        globalRunes.remove(RuneTreeRegistry.CORE_ORIGIN_ID);
        equippedGlobalRunes.remove(RuneTreeRegistry.CORE_ORIGIN_ID);
        globalRunes.add(RuneTreeRegistry.COMBAT_CORE_ID);
        globalRunes.add(RuneTreeRegistry.LIFE_CORE_ID);
        equippedGlobalRunes.add(RuneTreeRegistry.COMBAT_CORE_ID);
        equippedGlobalRunes.add(RuneTreeRegistry.LIFE_CORE_ID);
        equippedGlobalRunes.retainAll(globalRunes);
        for (CombatJob targetJob : CombatJob.values()) {
            String jobCore = RuneTreeRegistry.jobCoreId(targetJob);
            Set<String> unlocked =
                    jobRunes.computeIfAbsent(targetJob, ignored -> new LinkedHashSet<>());
            unlocked.add(jobCore);
            Set<String> equipped =
                    equippedJobRunes.computeIfAbsent(targetJob, ignored -> new LinkedHashSet<>());
            equipped.add(jobCore);
            equipped.retainAll(unlocked);
        }
    }

    public long lifeXp() {
        return lifeXp;
    }

    public void lifeXp(long lifeXp) {
        this.lifeXp = Math.max(0L, lifeXp);
    }

    public void addLifeXp(long delta) {
        if (delta > 0L) {
            this.lifeXp =
                    delta > Long.MAX_VALUE - this.lifeXp
                            ? Long.MAX_VALUE
                            : this.lifeXp + delta;
        }
    }

    public long jobXp(CombatJob targetJob) {
        if (targetJob == null) {
            return 0L;
        }
        return Math.max(0L, jobXp.getOrDefault(targetJob, 0L));
    }

    public void jobXp(CombatJob targetJob, long xp) {
        if (targetJob != null) {
            jobXp.put(targetJob, Math.max(0L, xp));
        }
    }

    public void addJobXp(CombatJob targetJob, long delta) {
        if (targetJob == null || delta <= 0L) {
            return;
        }
        long current = jobXp(targetJob);
        long next = delta > Long.MAX_VALUE - current ? Long.MAX_VALUE : current + delta;
        jobXp.put(targetJob, next);
    }

    public Map<CombatJob, Long> allJobXp() {
        return Collections.unmodifiableMap(jobXp);
    }

    public Set<String> globalRunes() {
        ensureRuneCores();
        return Collections.unmodifiableSet(globalRunes);
    }

    public Set<String> equippedGlobalRunes() {
        ensureRuneCores();
        return Collections.unmodifiableSet(equippedGlobalRunes);
    }

    public boolean hasGlobalRune(String id) {
        ensureRuneCores();
        return id != null && globalRunes.contains(id);
    }

    public boolean isGlobalRuneEquipped(String id) {
        ensureRuneCores();
        return id != null && equippedGlobalRunes.contains(id);
    }

    public boolean hasNonCoreCombatRune() {
        ensureRuneCores();
        for (String id : equippedGlobalRunes) {
            if (isCoreRuneId(id)) {
                continue;
            }
            RuneTreeRegistry.RuneNode node = RuneTreeRegistry.byId(id).orElse(null);
            if (node != null && node.pool() == RuneTreeRegistry.Pool.COMBAT) {
                return true;
            }
        }
        return false;
    }

    public boolean unlockGlobalRune(String id) {
        ensureRuneCores();
        if (id == null || id.isBlank() || RuneTreeRegistry.CORE_ORIGIN_ID.equals(id)) {
            return false;
        }
        boolean added = globalRunes.add(id);
        if (added) {
            setGlobalRuneEquipped(id, true);
        }
        return added;
    }

    public boolean setGlobalRuneEquipped(String id, boolean equipped) {
        ensureRuneCores();
        if (id == null || id.isBlank() || !globalRunes.contains(id)) {
            return false;
        }
        if (isCoreRuneId(id)) {
            if (!equipped) {
                return false;
            }
            equippedGlobalRunes.add(id);
            return true;
        }
        if (equipped) {
            unequipExclusiveConflicts(equippedGlobalRunes, id);
            equippedGlobalRunes.add(id);
        } else {
            equippedGlobalRunes.remove(id);
        }
        return true;
    }

    public boolean toggleGlobalRuneEquipped(String id) {
        ensureRuneCores();
        if (id == null || id.isBlank() || !globalRunes.contains(id)) {
            return false;
        }
        if (isCoreRuneId(id)) {
            return true;
        }
        boolean next = !equippedGlobalRunes.contains(id);
        setGlobalRuneEquipped(id, next);
        return next;
    }

    public void clearNonCoreEquippedGlobalRunes() {
        ensureRuneCores();
        equippedGlobalRunes.removeIf(id -> !isCoreRuneId(id));
    }

    public void clearGlobalCombatRunes() {
        clearGlobalPool(RuneTreeRegistry.Pool.COMBAT);
    }

    public void clearGlobalLifeRunes() {
        clearGlobalPool(RuneTreeRegistry.Pool.LIFE);
    }

    public void resetGlobalRunes(RuneTreeRegistry.Pool pool) {
        if (pool == null) {
            resetGlobalRunes();
            return;
        }
        if (pool == RuneTreeRegistry.Pool.COMBAT || pool == RuneTreeRegistry.Pool.LIFE) {
            clearGlobalPool(pool);
        }
    }

    public void resetGlobalRunes() {
        globalRunes.clear();
        equippedGlobalRunes.clear();
        ensureRuneCores();
    }

    private void clearGlobalPool(RuneTreeRegistry.Pool pool) {
        ensureRuneCores();
        globalRunes.removeIf(
                id ->
                        !isCoreRuneId(id)
                                && RuneTreeRegistry.byId(id)
                                        .map(n -> n.pool() == pool)
                                        .orElse(false));
        equippedGlobalRunes.retainAll(globalRunes);
    }

    public Set<String> jobRunes(CombatJob targetJob) {
        if (targetJob == null) {
            return Set.of();
        }
        ensureRuneCores();
        return Collections.unmodifiableSet(jobRunes.get(targetJob));
    }

    public Set<String> equippedJobRunes(CombatJob targetJob) {
        if (targetJob == null) {
            return Set.of();
        }
        ensureRuneCores();
        return Collections.unmodifiableSet(equippedJobRunes.get(targetJob));
    }

    public boolean hasJobRune(CombatJob targetJob, String id) {
        if (targetJob == null || id == null || id.isBlank()) {
            return false;
        }
        ensureRuneCores();
        return jobRunes.get(targetJob).contains(id);
    }

    public boolean isJobRuneEquipped(CombatJob targetJob, String id) {
        if (targetJob == null || id == null || id.isBlank()) {
            return false;
        }
        ensureRuneCores();
        return equippedJobRunes.get(targetJob).contains(id);
    }

    public boolean unlockJobRune(CombatJob targetJob, String id) {
        if (targetJob == null || id == null || id.isBlank()) {
            return false;
        }
        ensureRuneCores();
        boolean added = jobRunes.get(targetJob).add(id);
        if (added) {
            setJobRuneEquipped(targetJob, id, true);
        }
        return added;
    }

    public boolean setJobRuneEquipped(CombatJob targetJob, String id, boolean equipped) {
        if (targetJob == null || id == null || id.isBlank()) {
            return false;
        }
        ensureRuneCores();
        Set<String> unlocked = jobRunes.get(targetJob);
        Set<String> eq = equippedJobRunes.get(targetJob);
        if (!unlocked.contains(id)) {
            return false;
        }
        if (isCoreRuneId(id) || RuneTreeRegistry.jobCoreId(targetJob).equals(id)) {
            if (!equipped) {
                return false;
            }
            eq.add(id);
            return true;
        }
        if (equipped) {
            unequipExclusiveConflicts(eq, id);
            eq.add(id);
        } else {
            eq.remove(id);
        }
        return true;
    }

    public boolean toggleJobRuneEquipped(CombatJob targetJob, String id) {
        if (targetJob == null || id == null || id.isBlank()) {
            return false;
        }
        ensureRuneCores();
        if (!jobRunes.get(targetJob).contains(id)) {
            return false;
        }
        if (isCoreRuneId(id) || RuneTreeRegistry.jobCoreId(targetJob).equals(id)) {
            return true;
        }
        boolean next = !equippedJobRunes.get(targetJob).contains(id);
        setJobRuneEquipped(targetJob, id, next);
        return next;
    }

    public void clearNonCoreEquippedJobRunes(CombatJob targetJob) {
        if (targetJob == null) {
            return;
        }
        ensureRuneCores();
        String coreId = RuneTreeRegistry.jobCoreId(targetJob);
        equippedJobRunes.get(targetJob).removeIf(id -> !coreId.equals(id) && !isCoreRuneId(id));
    }

    public void resetJobRunes(CombatJob targetJob) {
        if (targetJob == null) {
            return;
        }
        String coreId = RuneTreeRegistry.jobCoreId(targetJob);
        Set<String> set = jobRunes.computeIfAbsent(targetJob, ignored -> new LinkedHashSet<>());
        set.clear();
        set.add(coreId);
        Set<String> eq =
                equippedJobRunes.computeIfAbsent(targetJob, ignored -> new LinkedHashSet<>());
        eq.clear();
        eq.add(coreId);
    }

    public Map<CombatJob, Set<String>> allJobRunes() {
        ensureRuneCores();
        Map<CombatJob, Set<String>> out = new EnumMap<>(CombatJob.class);
        for (Map.Entry<CombatJob, Set<String>> entry : jobRunes.entrySet()) {
            out.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }

    public Map<CombatJob, Set<String>> allEquippedJobRunes() {
        ensureRuneCores();
        Map<CombatJob, Set<String>> out = new EnumMap<>(CombatJob.class);
        for (Map.Entry<CombatJob, Set<String>> entry : equippedJobRunes.entrySet()) {
            out.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }

    private static boolean isCoreRuneId(String id) {
        if (RuneTreeRegistry.COMBAT_CORE_ID.equals(id)
                || RuneTreeRegistry.LIFE_CORE_ID.equals(id)
                || RuneTreeRegistry.CORE_ORIGIN_ID.equals(id)) {
            return true;
        }
        return RuneTreeRegistry.byId(id)
                .map(n -> n.tier() == RuneTreeRegistry.NodeTier.CORE)
                .orElse(false);
    }

    private static void unequipExclusiveConflicts(Set<String> equippedSet, String candidateId) {
        RuneTreeRegistry.RuneNode candidate = RuneTreeRegistry.byId(candidateId).orElse(null);
        if (candidate == null
                || candidate.exclusiveGroup() == null
                || candidate.exclusiveGroup().isBlank()) {
            return;
        }
        equippedSet.removeIf(
                existingId -> {
                    if (existingId.equals(candidate.id())) {
                        return false;
                    }
                    RuneTreeRegistry.RuneNode existing =
                            RuneTreeRegistry.byId(existingId).orElse(null);
                    return existing != null
                            && candidate.treeId().equals(existing.treeId())
                            && candidate.exclusiveGroup().equals(existing.exclusiveGroup());
                });
    }
}
