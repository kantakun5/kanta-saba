package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StoredSkill;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Aggregates artifact stats and resolves skills from virtual storage and inventory (highest score wins). */
public final class CombatStatsService {
    public record SkillEntry(
            String uid, int inventorySlot, SkillItem item, boolean locked, boolean virtual) {}

    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;

    public CombatStatsService(PlayerCombatStore store, SkillItemFactory itemFactory) {
        this.store = store;
        this.itemFactory = itemFactory;
    }

    public CombatStats stats(Player player) {
        return CombatStats.of(equipped(player));
    }

    public List<SkillItem> equipped(Player player) {
        List<SkillItem> raw = new ArrayList<>();
        if (player == null) {
            return raw;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        CombatJob activeJob = data.job();
        for (int slot = 0; slot < 6; slot++) {
            resolveSlot(player, slot)
                    .filter(item -> belongsToJob(item.skillId(), activeJob))
                    .ifPresent(raw::add);
        }
        return deduplicateSkills(raw);
    }

    /** Deduplicates equipped skills by skillId (keeping highest score per skillId) to prevent stat stacking. */
    public static List<SkillItem> deduplicateSkills(List<SkillItem> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        Map<String, SkillItem> unique = new LinkedHashMap<>();
        for (SkillItem item : items) {
            if (item == null) {
                continue;
            }
            SkillItem prev = unique.get(item.skillId());
            if (prev == null || StoredSkill.score(item) > StoredSkill.score(prev)) {
                unique.put(item.skillId(), item);
            }
        }
        return List.copyOf(unique.values());
    }

    public Optional<SkillItem> resolveSlot(Player player, int slot) {
        if (player == null || slot < 0 || slot >= 6) {
            return Optional.empty();
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        String skillId = data.loadout().get(slot);
        String uid = data.loadoutUid(slot);
        StoredSkill pinned = (uid != null && !uid.isBlank()) ? data.findSkill(uid) : null;
        SkillItem pinnedItem =
                (pinned != null
                                && (skillId == null
                                        || skillId.isBlank()
                                        || pinned.item().skillId().equals(skillId)))
                        ? pinned.item()
                        : null;
        String effectiveSkillId =
                (skillId != null && !skillId.isBlank())
                        ? skillId
                        : (pinnedItem != null ? pinnedItem.skillId() : "");
        if (effectiveSkillId.isBlank() || !belongsToJob(effectiveSkillId, data.job())) {
            return Optional.empty();
        }
        SkillItem best = findBestSkill(player, effectiveSkillId).orElse(null);
        return Optional.ofNullable(pickHigherScore(pinnedItem, best));
    }

    private static boolean belongsToJob(String skillId, CombatJob job) {
        if (job == null) {
            return true;
        }
        return CombatSkills.byId(skillId)
                .map(def -> def.jobId().equals(job.id()))
                .orElse(false);
    }

    public static SkillItem pickHigherScore(SkillItem pinned, SkillItem best) {
        if (pinned == null) {
            return best;
        }
        if (best == null || StoredSkill.score(pinned) >= StoredSkill.score(best)) {
            return pinned;
        }
        return best;
    }

    /** Finds the highest-score copy of skillId across virtual storage and inventory. */
    public Optional<SkillItem> findBestSkill(Player player, String skillId) {
        if (player == null || skillId == null || skillId.isBlank()) {
            return Optional.empty();
        }
        SkillItem best = null;
        long bestScore = Long.MIN_VALUE;

        CombatPlayer data = store.getOrCreate(player);
        for (StoredSkill stored : data.storage()) {
            if (!stored.item().skillId().equals(skillId)) {
                continue;
            }
            long score = StoredSkill.score(stored.item());
            if (best == null || score > bestScore) {
                best = stored.item();
                bestScore = score;
            }
        }

        if (itemFactory != null && player.getInventory() != null) {
            for (ItemStack stack : player.getInventory().getContents()) {
                Optional<SkillItem> parsed = itemFactory.read(stack);
                if (parsed.isEmpty() || !parsed.get().skillId().equals(skillId)) {
                    continue;
                }
                long score = StoredSkill.score(parsed.get());
                if (best == null || score > bestScore) {
                    best = parsed.get();
                    bestScore = score;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** Finds the highest-score matching ItemStack in inventory (legacy fallback). */
    public Optional<ItemStack> findItem(Player player, String skillId) {
        if (player == null || skillId == null || skillId.isBlank()) {
            return Optional.empty();
        }
        ItemStack bestStack = null;
        long bestScore = Long.MIN_VALUE;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            Optional<SkillItem> parsed = itemFactory.read(stack);
            if (parsed.isEmpty() || !parsed.get().skillId().equals(skillId)) {
                continue;
            }
            long score = StoredSkill.score(parsed.get());
            if (bestStack == null || score > bestScore) {
                bestStack = stack;
                bestScore = score;
            }
        }
        return Optional.ofNullable(bestStack);
    }

    public boolean owns(Player player, String skillId) {
        if (player == null || skillId == null || skillId.isBlank()) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.bestSkill(skillId) != null) {
            return true;
        }
        return findItem(player, skillId).isPresent();
    }

    public int countPaperSkills(Player player) {
        if (player == null) {
            return 0;
        }
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (itemFactory.isSkillItem(stack)) {
                count++;
            }
        }
        return count;
    }

    /** Lists all owned skills from virtual storage (best first) plus any un-migrated paper skills. */
    public List<SkillEntry> allEntries(Player player) {
        List<SkillEntry> out = new ArrayList<>();
        if (player == null) {
            return out;
        }
        CombatPlayer data = store.getOrCreate(player);
        List<StoredSkill> sorted = new ArrayList<>(data.storage());
        sorted.sort(StoredSkill.BEST_FIRST);
        for (StoredSkill stored : sorted) {
            out.add(new SkillEntry(stored.uid(), -1, stored.item(), stored.locked(), true));
        }
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            Optional<SkillItem> parsed = itemFactory.read(stack);
            if (parsed.isPresent()) {
                out.add(new SkillEntry(null, slot, parsed.get(), false, false));
            }
        }
        return out;
    }

    /** Moves all skill paper/star items from inventory into persistent virtual storage. */
    public int migratePaperSkills(Player player) {
        if (player == null || !store.ensureHealthy()) {
            return 0;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        List<String> prevLoadout = new ArrayList<>(data.loadout());
        List<String> prevLoadoutUids = new ArrayList<>(data.loadoutUids());
        List<Integer> targetSlots = new ArrayList<>();
        List<StoredSkill> addedSkills = new ArrayList<>();
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            Optional<SkillItem> parsed = itemFactory.read(stack);
            if (parsed.isEmpty()) {
                continue;
            }
            if (CombatEnchantGuard.hasBindingOrVanishingCurse(stack)
                    || CombatEnchantGuard.hasProtectedExternalState(stack)) {
                continue;
            }
            StoredSkill added = data.addSkill(parsed.get());
            addedSkills.add(added);
            targetSlots.add(slot);
        }
        if (addedSkills.isEmpty()) {
            return 0;
        }
        rebindLoadoutBestUids(data);
        store.save(data);
        if (!store.trySaveAll()) {
            for (StoredSkill added : addedSkills) {
                data.removeSkill(added.uid());
            }
            for (int slot = 0; slot < 6; slot++) {
                String skillId = slot < prevLoadout.size() ? prevLoadout.get(slot) : "";
                String uid = slot < prevLoadoutUids.size() ? prevLoadoutUids.get(slot) : "";
                data.setLoadoutBinding(slot, skillId, uid);
            }
            return 0;
        }
        for (int slot : targetSlots) {
            player.getInventory().setItem(slot, null);
        }
        return targetSlots.size();
    }

    /** Equips up to 6 unique skills prioritizing highest score. Returns filled slot count. */
    public int autoEquipBest(Player player) {
        if (player == null || !store.ensureHealthy()) {
            return 0;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        CombatJob activeJob = data.job();
        Map<String, SkillEntry> bestBySkill = new LinkedHashMap<>();
        for (SkillEntry entry : allEntries(player)) {
            String id = entry.item().skillId();
            if (activeJob != null) {
                Optional<SkillDefinition> def = CombatSkills.byId(id);
                if (def.isEmpty() || !def.get().jobId().equals(activeJob.id())) {
                    continue;
                }
            }
            SkillEntry prev = bestBySkill.get(id);
            if (prev == null || StoredSkill.score(entry.item()) > StoredSkill.score(prev.item())) {
                bestBySkill.put(id, entry);
            }
        }
        if (bestBySkill.isEmpty()) {
            return 0;
        }
        List<SkillEntry> sorted = new ArrayList<>(bestBySkill.values());
        sorted.sort(
                Comparator.comparing((SkillEntry e) -> CombatSkills.byId(e.item().skillId())
                                .map(SkillDefinition::ultimate)
                                .orElse(false))
                        .thenComparingLong((SkillEntry e) -> -StoredSkill.score(e.item())));

        Set<String> used = new LinkedHashSet<>();
        int count = 0;
        // First keep valid existing slots, upgrading to best uid.
        for (int slot = 0; slot < 6; slot++) {
            String existing = data.loadout().get(slot);
            if (existing != null && !existing.isBlank() && bestBySkill.containsKey(existing) && used.add(existing)) {
                SkillEntry best = bestBySkill.get(existing);
                data.setLoadoutBinding(slot, existing, best.uid());
                count++;
            } else {
                data.setLoadoutBinding(slot, "", "");
            }
        }
        // Fill remaining slots with best available skills.
        for (SkillEntry entry : sorted) {
            String id = entry.item().skillId();
            if (used.contains(id)) {
                continue;
            }
            boolean isUlt = CombatSkills.byId(id).map(SkillDefinition::ultimate).orElse(false);
            int targetSlot = -1;
            if (isUlt && data.loadout().get(5).isBlank()) {
                targetSlot = 5;
            } else {
                for (int slot = 0; slot < 6; slot++) {
                    if (data.loadout().get(slot).isBlank()) {
                        targetSlot = slot;
                        break;
                    }
                }
            }
            if (targetSlot < 0) {
                break;
            }
            data.setLoadoutBinding(targetSlot, id, entry.uid());
            used.add(id);
            count++;
        }
        store.save(data);
        return count;
    }

    public void rebindLoadoutBestUids(CombatPlayer data) {
        if (data == null) {
            return;
        }
        data.ensureLoadout();
        for (int slot = 0; slot < 6; slot++) {
            String skillId = data.loadout().get(slot);
            if (skillId == null || skillId.isBlank()) {
                data.setLoadoutUid(slot, "");
                continue;
            }
            StoredSkill best = data.bestSkill(skillId);
            if (best == null) {
                data.setLoadoutUid(slot, "");
                continue;
            }
            String currentUid = data.loadoutUid(slot);
            StoredSkill current =
                    (currentUid != null && !currentUid.isBlank()) ? data.findSkill(currentUid) : null;
            if (current == null
                    || !current.item().skillId().equals(skillId)
                    || StoredSkill.score(best.item()) > StoredSkill.score(current.item())) {
                data.setLoadoutUid(slot, best.uid());
            }
        }
    }
}
