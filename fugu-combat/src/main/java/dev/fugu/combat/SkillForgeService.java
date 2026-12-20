package dev.fugu.combat;

import dev.fugu.combat.core.CombatEvolutions;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillForgeRules;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StatRoll;
import dev.fugu.combat.core.StoredSkill;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Proof economy + skill leveling/evolution/forge across virtual storage and legacy inventory slots. */
public final class SkillForgeService {
    static final String STORE_DEGRADED_MESSAGE = "戦闘データの読み込み異常により保護中のため操作できません";

    static final String STORE_SAVE_FAILED_MESSAGE = "戦闘データの保存に失敗したため操作を取り消しました";

    public record Result(boolean ok, String message) {}

    public record BulkDismantleResult(boolean ok, int count, int proofsGained, String message) {}

    public record BulkDismantlePreview(int count, int proofsGained) {}

    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final SkillItemFactory items;
    private final CombatStatsService statsService;
    private final PassiveService passives;

    public SkillForgeService(
            JavaPlugin plugin,
            PlayerCombatStore store,
            SkillItemFactory items,
            CombatStatsService statsService,
            PassiveService passives) {
        this.plugin = plugin;
        this.store = store;
        this.items = items;
        this.statsService = statsService;
        this.passives = passives;
    }

    public int proofs(Player player) {
        return store.getOrCreate(player).proofs();
    }

    public void setProofs(Player player, int amount) {
        if (player == null || !store.ensureHealthy()) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.proofs(amount);
        store.save(data);
    }

    public int countCopies(Player player, String skillId) {
        if (player == null || skillId == null || skillId.isBlank()) {
            return 0;
        }
        int count = 0;
        CombatPlayer data = store.getOrCreate(player);
        for (StoredSkill stored : data.storage()) {
            if (stored.item().skillId().equals(skillId)) {
                count++;
            }
        }
        for (ItemStack stack : player.getInventory().getContents()) {
            if (items.read(stack).map(SkillItem::skillId).filter(skillId::equals).isPresent()) {
                count++;
            }
        }
        return count;
    }

    public Result toggleLockByUid(Player player, String uid) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        if (player == null || uid == null || uid.isBlank()) {
            return new Result(false, "スキルが見つかりません");
        }
        CombatPlayer data = store.getOrCreate(player);
        StoredSkill stored = data.findSkill(uid);
        if (stored == null) {
            return new Result(false, "スキルが見つかりません");
        }
        boolean next = !stored.locked();
        data.setSkillLocked(uid, next);
        store.save(data);
        return new Result(true, displayName(stored.item()) + (next ? " をロックしました" : " のロックを解除しました"));
    }

    public Result dismantleByUid(Player player, String uid) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        if (player == null || uid == null || uid.isBlank()) {
            return new Result(false, "スキルが見つかりません");
        }
        CombatPlayer data = store.getOrCreate(player);
        StoredSkill stored = data.findSkill(uid);
        if (stored == null) {
            return new Result(false, "スキルが見つかりません");
        }
        if (stored.locked()) {
            return new Result(false, "ロック中のスキルは分解できません");
        }
        SkillItem item = stored.item();
        int gain = SkillForgeRules.proofsFor(item.rarity());
        String name = displayName(item);
        data.removeSkill(uid);
        data.addProofs(gain);
        cleanupAfterDismantle(player, data, uid, item.skillId());
        applyPassives(player);
        store.save(data);
        return new Result(
                true,
                "分解: " + name + " → 狩人の証 " + gain + "（所持 " + data.proofs() + "）");
    }

    public Result upgradeByUid(Player player, String uid) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        if (player == null || uid == null || uid.isBlank()) {
            return new Result(false, "スキルが見つかりません");
        }
        CombatPlayer data = store.getOrCreate(player);
        StoredSkill stored = data.findSkill(uid);
        if (stored == null) {
            return new Result(false, "スキルが見つかりません");
        }
        SkillItem item = stored.item();
        if (item.level() >= SkillForgeRules.MAX_LEVEL) {
            return new Result(false, "Lv5が上限です");
        }
        int cost = SkillForgeRules.upgradeCost(item.level());
        if (data.proofs() < cost) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 " + cost + " / 所持 " + data.proofs() + "）");
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level() + 1,
                        item.rarity(),
                        item.uniqueTier(),
                        item.stats(),
                        item.evolved());
        data.replaceSkill(uid, next);
        data.proofs(data.proofs() - cost);
        applyPassives(player);
        store.save(data);
        return new Result(
                true,
                "強化: "
                        + displayName(next)
                        + " Lv."
                        + next.level()
                        + "（証 -"
                        + cost
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public Result evolveByUid(Player player, String uid) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        if (player == null || uid == null || uid.isBlank()) {
            return new Result(false, "スキルが見つかりません");
        }
        CombatPlayer data = store.getOrCreate(player);
        StoredSkill stored = data.findSkill(uid);
        if (stored == null) {
            return new Result(false, "スキルが見つかりません");
        }
        SkillItem item = stored.item();
        if (!CombatEvolutions.has(item.skillId())) {
            return new Result(false, "このスキルはまだ進化できません");
        }
        if (item.evolved()) {
            return new Result(false, "すでに進化済みです");
        }
        if (item.level() < SkillForgeRules.MAX_LEVEL) {
            return new Result(false, "Lv5まで強化してください");
        }
        if (data.proofs() < SkillForgeRules.EVOLUTION_COST) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 "
                            + SkillForgeRules.EVOLUTION_COST
                            + " / 所持 "
                            + data.proofs()
                            + "）");
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level(),
                        item.rarity(),
                        item.uniqueTier(),
                        item.stats(),
                        true);
        data.replaceSkill(uid, next);
        data.proofs(data.proofs() - SkillForgeRules.EVOLUTION_COST);
        applyPassives(player);
        store.save(data);
        return new Result(
                true,
                "進化: "
                        + displayName(next)
                        + "（証 -"
                        + SkillForgeRules.EVOLUTION_COST
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public BulkDismantlePreview previewBulkDismantle(Player player, Rarity maxRarity) {
        if (player == null || maxRarity == null) {
            return new BulkDismantlePreview(0, 0);
        }
        CombatPlayer data = store.getOrCreate(player);
        List<StoredSkill> candidates = bulkDismantleCandidates(data, maxRarity);
        int gained = 0;
        for (StoredSkill stored : candidates) {
            gained += SkillForgeRules.proofsFor(stored.item().rarity());
        }
        return new BulkDismantlePreview(candidates.size(), gained);
    }

    public BulkDismantleResult bulkDismantle(Player player, Rarity maxRarity) {
        if (!store.ensureHealthy()) {
            return new BulkDismantleResult(false, 0, 0, STORE_DEGRADED_MESSAGE);
        }
        if (player == null || maxRarity == null) {
            return new BulkDismantleResult(false, 0, 0, "対象が見つかりません");
        }
        CombatPlayer data = store.getOrCreate(player);
        List<StoredSkill> candidates = bulkDismantleCandidates(data, maxRarity);
        if (candidates.isEmpty()) {
            return new BulkDismantleResult(
                    false, 0, 0, "一括分解できるスキルがありません（装備中・保護中を除く）");
        }
        int gained = 0;
        for (StoredSkill stored : candidates) {
            data.removeSkill(stored.uid());
            gained += SkillForgeRules.proofsFor(stored.item().rarity());
        }
        data.addProofs(gained);
        applyPassives(player);
        store.save(data);
        String msg =
                "一括分解: "
                        + candidates.size()
                        + "個 → 狩人の証 +"
                        + gained
                        + "（所持 "
                        + data.proofs()
                        + "）";
        return new BulkDismantleResult(true, candidates.size(), gained, msg);
    }

    public Result rerollStatByUid(Player player, String uid, int statIndex) {
        return rerollStatByUid(player, uid, statIndex, ThreadLocalRandom.current());
    }

    public Result rerollStatByUid(
            Player player, String uid, int statIndex, RandomGenerator rng) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        if (player == null || uid == null || uid.isBlank()) {
            return new Result(false, "スキルが見つかりません");
        }
        RandomGenerator random = rng == null ? ThreadLocalRandom.current() : rng;
        CombatPlayer data = store.getOrCreate(player);
        StoredSkill stored = data.findSkill(uid);
        if (stored == null) {
            return new Result(false, "スキルが見つかりません");
        }
        SkillItem item = stored.item();
        List<Map.Entry<StatKey, Integer>> entries = new ArrayList<>(item.stats().entrySet());
        if (entries.isEmpty() || statIndex < 0 || statIndex >= entries.size()) {
            return new Result(false, "再抽選できるサブステがありません");
        }
        if (!SkillForgeRules.canReroll(entries.size(), data.proofs())) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 "
                            + SkillForgeRules.REROLL_COST
                            + " / 所持 "
                            + data.proofs()
                            + "）");
        }
        StatKey oldKey = entries.get(statIndex).getKey();
        Set<StatKey> otherKeys = new LinkedHashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            if (i != statIndex) {
                otherKeys.add(entries.get(i).getKey());
            }
        }
        List<StatKey> candidates = new ArrayList<>();
        for (StatKey key : StatKey.values()) {
            if (!otherKeys.contains(key) && key != oldKey && key.value(item.rarity()) > 0) {
                candidates.add(key);
            }
        }
        if (candidates.isEmpty()) {
            for (StatKey key : StatKey.values()) {
                if (!otherKeys.contains(key) && key.value(item.rarity()) > 0) {
                    candidates.add(key);
                }
            }
        }
        if (candidates.isEmpty()) {
            return new Result(false, "再抽選可能なステータスがありません");
        }
        StatKey nextKey = candidates.get(random.nextInt(candidates.size()));
        int nextValue = nextKey.value(item.rarity());
        Map<StatKey, Integer> nextStats = new LinkedHashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            if (i == statIndex) {
                nextStats.put(nextKey, nextValue);
            } else {
                Map.Entry<StatKey, Integer> entry = entries.get(i);
                nextStats.put(entry.getKey(), entry.getValue());
            }
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level(),
                        item.rarity(),
                        item.uniqueTier(),
                        nextStats,
                        item.evolved());
        data.replaceSkill(uid, next);
        data.proofs(data.proofs() - SkillForgeRules.REROLL_COST);
        applyPassives(player);
        store.save(data);
        return new Result(
                true,
                "再抽選: "
                        + oldKey.display()
                        + " → "
                        + nextKey.display()
                        + " +"
                        + nextValue
                        + (nextKey.flat() ? "" : "%")
                        + "（証 -"
                        + SkillForgeRules.REROLL_COST
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public Result promoteRarityByUid(Player player, String uid) {
        return promoteRarityByUid(player, uid, ThreadLocalRandom.current());
    }

    public Result promoteRarityByUid(Player player, String uid, RandomGenerator rng) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        if (player == null || uid == null || uid.isBlank()) {
            return new Result(false, "スキルが見つかりません");
        }
        RandomGenerator random = rng == null ? ThreadLocalRandom.current() : rng;
        CombatPlayer data = store.getOrCreate(player);
        StoredSkill stored = data.findSkill(uid);
        if (stored == null) {
            return new Result(false, "スキルが見つかりません");
        }
        SkillItem item = stored.item();
        Rarity nextRarity = SkillForgeRules.nextRarity(item.rarity());
        if (nextRarity == null) {
            return new Result(false, "すでに最高レアリティです");
        }
        int cost = SkillForgeRules.promoteCost(item.rarity());
        if (!SkillForgeRules.canPromote(item.rarity(), data.proofs())) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 " + cost + " / 所持 " + data.proofs() + "）");
        }
        Map<StatKey, Integer> nextStats = new LinkedHashMap<>(item.stats());
        int targetLines = nextRarity.statLines();
        List<StatKey> candidates = new ArrayList<>();
        for (StatKey key : StatKey.values()) {
            if (!nextStats.containsKey(key) && key.value(nextRarity) > 0) {
                candidates.add(key);
            }
        }
        while (nextStats.size() < targetLines && !candidates.isEmpty()) {
            StatKey picked = candidates.remove(random.nextInt(candidates.size()));
            nextStats.put(picked, picked.value(nextRarity));
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level(),
                        nextRarity,
                        nextRarity.uniqueTier(),
                        nextStats,
                        item.evolved());
        data.replaceSkill(uid, next);
        data.proofs(data.proofs() - cost);
        applyPassives(player);
        store.save(data);
        return new Result(
                true,
                "昇格: "
                        + displayName(next)
                        + " ["
                        + nextRarity.display()
                        + "]（証 -"
                        + cost
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public Result craftEpicUlt(Player player) {
        return craftEpicUlt(player, ThreadLocalRandom.current());
    }

    public Result craftEpicUlt(Player player, RandomGenerator rng) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        if (player == null) {
            return new Result(false, "プレイヤーが見つかりません");
        }
        RandomGenerator random = rng == null ? ThreadLocalRandom.current() : rng;
        CombatPlayer data = store.getOrCreate(player);
        if (!SkillForgeRules.canCraftUlt(data.proofs())) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 "
                            + SkillForgeRules.ULT_CRAFT_COST
                            + " / 所持 "
                            + data.proofs()
                            + "）");
        }
        CombatJob job = data.job() == null ? CombatJob.HUNTER : data.job();
        SkillDefinition ultDef = CombatSkills.ultForJob(job).orElse(null);
        if (ultDef == null) {
            return new Result(false, "必殺スキルが見つかりません");
        }
        Map<StatKey, Integer> stats = StatRoll.roll(Rarity.EPIC, random);
        SkillItem ult =
                new SkillItem(
                        ultDef.id(),
                        1,
                        Rarity.EPIC,
                        Rarity.EPIC.uniqueTier(),
                        stats,
                        false);
        data.addSkill(ult);
        data.proofs(data.proofs() - SkillForgeRules.ULT_CRAFT_COST);
        applyPassives(player);
        store.save(data);
        return new Result(
                true,
                "鍛造: ["
                        + Rarity.EPIC.display()
                        + "] "
                        + displayName(ult)
                        + " Lv.1（証 -"
                        + SkillForgeRules.ULT_CRAFT_COST
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    private static List<StoredSkill> bulkDismantleCandidates(CombatPlayer data, Rarity maxRarity) {
        Set<String> protectedUids = protectedUids(data);
        List<StoredSkill> out = new ArrayList<>();
        for (StoredSkill stored : data.storage()) {
            if (stored.locked()) {
                continue;
            }
            if (protectedUids.contains(stored.uid())) {
                continue;
            }
            if (stored.item().rarity().ordinal() > maxRarity.ordinal()) {
                continue;
            }
            out.add(stored);
        }
        return out;
    }

    private static Set<String> protectedUids(CombatPlayer data) {
        data.ensureLoadout();
        Set<String> protectedUids = new LinkedHashSet<>();
        addProtectedBindings(data, data.loadout(), data.loadoutUids(), protectedUids);
        for (CombatJob job : CombatJob.values()) {
            List<String> jobSkills = data.jobLoadouts().get(job);
            List<String> jobUids = data.jobLoadoutUids().get(job);
            if (jobSkills != null || jobUids != null) {
                addProtectedBindings(data, jobSkills, jobUids, protectedUids);
            }
        }
        return protectedUids;
    }

    private static void addProtectedBindings(
            CombatPlayer data, List<String> skills, List<String> uids, Set<String> out) {
        int maxSlots =
                Math.max(skills == null ? 0 : skills.size(), uids == null ? 0 : uids.size());
        for (int s = 0; s < maxSlots; s++) {
            String uid = (uids != null && s < uids.size()) ? uids.get(s) : "";
            if (uid != null && !uid.isBlank()) {
                out.add(uid);
            }
            String skillId = (skills != null && s < skills.size()) ? skills.get(s) : "";
            if (skillId != null && !skillId.isBlank()) {
                StoredSkill best = data.bestSkill(skillId);
                if (best != null) {
                    out.add(best.uid());
                }
            }
        }
    }

    public Result dismantle(Player player, int slot) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return new Result(false, "スキルアイテムがありません");
        }
        ItemStack raw = player.getInventory().getItem(slot);
        if (CombatEnchantGuard.hasBindingOrVanishingCurse(raw)
                || CombatEnchantGuard.hasProtectedExternalState(raw)) {
            return new Result(false, "エンチャント・呪い・保護効果付きアイテムは分解できません");
        }
        SkillItem item = optional.get();
        int gain = SkillForgeRules.proofsFor(item.rarity());
        String name = displayName(item);
        CombatPlayer data = store.getOrCreate(player);
        int prevProofs = data.proofs();
        data.ensureLoadout();
        List<String> prevLoadout = new ArrayList<>(data.loadout());
        List<String> prevLoadoutUids = new ArrayList<>(data.loadoutUids());
        Map<CombatJob, List<String>> prevJobLoadouts = new EnumMap<>(CombatJob.class);
        Map<CombatJob, List<String>> prevJobLoadoutUids = new EnumMap<>(CombatJob.class);
        for (CombatJob job : CombatJob.values()) {
            List<String> savedSkills = data.jobLoadouts().get(job);
            if (savedSkills != null) {
                prevJobLoadouts.put(job, new ArrayList<>(savedSkills));
            }
            List<String> savedUids = data.jobLoadoutUids().get(job);
            if (savedUids != null) {
                prevJobLoadoutUids.put(job, new ArrayList<>(savedUids));
            }
        }
        StoredSkill replacement = data.bestSkill(item.skillId());
        boolean hasVirtualReplacement = replacement != null;
        boolean hasOtherPaper = false;
        if (items != null && player.getInventory() != null) {
            for (int s = 0; s < 36 && !hasOtherPaper; s++) {
                if (s == slot) {
                    continue;
                }
                ItemStack other = player.getInventory().getItem(s);
                if (other != null
                        && items.read(other)
                                .map(SkillItem::skillId)
                                .filter(item.skillId()::equals)
                                .isPresent()) {
                    hasOtherPaper = true;
                }
            }
        }
        boolean stillOwnsOther = hasVirtualReplacement || hasOtherPaper;
        cleanupLoadoutAfterSlotDismantle(
                data,
                item.skillId(),
                stillOwnsOther,
                hasVirtualReplacement ? replacement.uid() : "",
                hasVirtualReplacement);
        data.addProofs(gain);
        store.save(data);
        if (!store.trySaveAll()) {
            data.proofs(prevProofs);
            data.ensureLoadout();
            for (int i = 0; i < Math.min(6, prevLoadout.size()); i++) {
                String prevUid = i < prevLoadoutUids.size() ? prevLoadoutUids.get(i) : "";
                data.setLoadoutBinding(i, prevLoadout.get(i), prevUid);
            }
            for (Map.Entry<CombatJob, List<String>> entry : prevJobLoadouts.entrySet()) {
                List<String> prevUids =
                        prevJobLoadoutUids.getOrDefault(entry.getKey(), List.of());
                data.putJobLoadout(entry.getKey(), entry.getValue(), prevUids);
            }
            return new Result(false, STORE_SAVE_FAILED_MESSAGE);
        }
        player.getInventory().setItem(slot, null);
        applyPassives(player);
        return new Result(
                true,
                "分解: "
                        + name
                        + " → 狩人の証 "
                        + gain
                        + "（所持 "
                        + data.proofs()
                        + "）");
    }

    public Result upgrade(Player player, int slot) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return new Result(false, "スキルアイテムがありません");
        }
        ItemStack raw = player.getInventory().getItem(slot);
        SkillItem item = optional.get();
        if (item.level() >= SkillForgeRules.MAX_LEVEL) {
            return new Result(false, "Lv5が上限です");
        }
        int cost = SkillForgeRules.upgradeCost(item.level());
        CombatPlayer data = store.getOrCreate(player);
        if (data.proofs() < cost) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 "
                            + cost
                            + " / 所持 "
                            + data.proofs()
                            + "）");
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level() + 1,
                        item.rarity(),
                        item.uniqueTier(),
                        item.stats(),
                        item.evolved());
        ItemStack stack = items.create(next);
        if (stack == null) {
            return new Result(false, "スキルアイテムの生成に失敗しました");
        }
        CombatEnchantGuard.preserveExternalState(
                raw, stack, SkillItemFactory.legacySkillLorePlainLines(item));
        int prevProofs = data.proofs();
        data.proofs(prevProofs - cost);
        store.save(data);
        if (!store.trySaveAll()) {
            data.proofs(prevProofs);
            return new Result(false, STORE_SAVE_FAILED_MESSAGE);
        }
        player.getInventory().setItem(slot, stack);
        applyPassives(player);
        return new Result(
                true,
                "強化: "
                        + displayName(next)
                        + " Lv."
                        + next.level()
                        + "（証 -"
                        + cost
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public Result evolve(Player player, int slot) {
        if (!store.ensureHealthy()) {
            return new Result(false, STORE_DEGRADED_MESSAGE);
        }
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return new Result(false, "スキルアイテムがありません");
        }
        ItemStack raw = player.getInventory().getItem(slot);
        SkillItem item = optional.get();
        if (!CombatEvolutions.has(item.skillId())) {
            return new Result(false, "このスキルはまだ進化できません");
        }
        if (item.evolved()) {
            return new Result(false, "すでに進化済みです");
        }
        if (item.level() < SkillForgeRules.MAX_LEVEL) {
            return new Result(false, "Lv5まで強化してください");
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.proofs() < SkillForgeRules.EVOLUTION_COST) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 "
                            + SkillForgeRules.EVOLUTION_COST
                            + " / 所持 "
                            + data.proofs()
                            + "）");
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level(),
                        item.rarity(),
                        item.uniqueTier(),
                        item.stats(),
                        true);
        ItemStack stack = items.create(next);
        if (stack == null) {
            return new Result(false, "スキルアイテムの生成に失敗しました");
        }
        CombatEnchantGuard.preserveExternalState(
                raw, stack, SkillItemFactory.legacySkillLorePlainLines(item));
        int prevProofs = data.proofs();
        data.proofs(prevProofs - SkillForgeRules.EVOLUTION_COST);
        store.save(data);
        if (!store.trySaveAll()) {
            data.proofs(prevProofs);
            return new Result(false, STORE_SAVE_FAILED_MESSAGE);
        }
        player.getInventory().setItem(slot, stack);
        applyPassives(player);
        return new Result(
                true,
                "進化: "
                        + displayName(next)
                        + "（証 -"
                        + SkillForgeRules.EVOLUTION_COST
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public String status(Player player, int slot) {
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return "held=none proofs=" + proofs(player);
        }
        SkillItem item = optional.get();
        return "held="
                + item.skillId()
                + " name="
                + displayName(item)
                + " level="
                + item.level()
                + " rarity="
                + item.rarity().id()
                + " unique="
                + item.uniqueTier()
                + " evolved="
                + item.evolved()
                + " proofs="
                + proofs(player);
    }

    public String displayName(SkillItem item) {
        if (item == null) {
            return "?";
        }
        if (item.evolved()) {
            String evolved = CombatEvolutions.name(item.skillId());
            if (evolved != null) {
                return evolved;
            }
        }
        SkillDefinition definition = CombatSkills.byId(item.skillId()).orElse(null);
        return definition == null ? item.skillId() : definition.name();
    }

    private static void cleanupLoadoutAfterSlotDismantle(
            CombatPlayer data,
            String skillId,
            boolean stillOwnsOther,
            String replacementUid,
            boolean hasVirtualReplacement) {
        data.ensureLoadout();
        for (int s = 0; s < 6; s++) {
            String equippedId = data.loadout().get(s);
            if (!stillOwnsOther && skillId.equals(equippedId)) {
                data.setLoadoutBinding(s, "", "");
                continue;
            }
            if (hasVirtualReplacement && skillId.equals(equippedId)) {
                data.setLoadoutUid(s, replacementUid);
            }
        }
        for (CombatJob job : CombatJob.values()) {
            List<String> savedSkills = data.jobLoadouts().get(job);
            List<String> savedUids = data.jobLoadoutUids().get(job);
            if (savedSkills == null && savedUids == null) {
                continue;
            }
            List<String> nextSkills = new ArrayList<>(6);
            List<String> nextUids = new ArrayList<>(6);
            boolean changed = false;
            for (int s = 0; s < 6; s++) {
                String equippedId =
                        (savedSkills != null && s < savedSkills.size() && savedSkills.get(s) != null)
                                ? savedSkills.get(s)
                                : "";
                String equippedUid =
                        (savedUids != null && s < savedUids.size() && savedUids.get(s) != null)
                                ? savedUids.get(s)
                                : "";
                if (!stillOwnsOther && skillId.equals(equippedId)) {
                    nextSkills.add("");
                    nextUids.add("");
                    if (!equippedId.isEmpty() || !equippedUid.isEmpty()) {
                        changed = true;
                    }
                    continue;
                }
                if (hasVirtualReplacement && skillId.equals(equippedId)) {
                    nextSkills.add(equippedId);
                    nextUids.add(replacementUid);
                    if (!replacementUid.equals(equippedUid)) {
                        changed = true;
                    }
                    continue;
                }
                nextSkills.add(equippedId);
                nextUids.add(equippedUid);
            }
            if (changed) {
                data.putJobLoadout(job, nextSkills, nextUids);
            }
        }
    }

    private void cleanupAfterDismantle(
            Player player, CombatPlayer data, String dismantledUid, String skillId) {
        data.ensureLoadout();
        boolean stillOwns =
                (player != null && statsService != null)
                        ? statsService.owns(player, skillId)
                        : data.bestSkill(skillId) != null;
        StoredSkill replacement = data.bestSkill(skillId);
        String replacementUid = replacement == null ? "" : replacement.uid();
        for (int s = 0; s < 6; s++) {
            String equippedId = data.loadout().get(s);
            String equippedUid = data.loadoutUid(s);
            if (!stillOwns && skillId.equals(equippedId)) {
                data.setLoadoutBinding(s, "", "");
                continue;
            }
            if (dismantledUid != null && dismantledUid.equals(equippedUid)) {
                data.setLoadoutUid(s, replacementUid);
            }
        }
        for (CombatJob job : CombatJob.values()) {
            List<String> savedSkills = data.jobLoadouts().get(job);
            List<String> savedUids = data.jobLoadoutUids().get(job);
            if (savedSkills == null && savedUids == null) {
                continue;
            }
            List<String> nextSkills = new ArrayList<>(6);
            List<String> nextUids = new ArrayList<>(6);
            boolean changed = false;
            for (int s = 0; s < 6; s++) {
                String equippedId =
                        (savedSkills != null && s < savedSkills.size() && savedSkills.get(s) != null)
                                ? savedSkills.get(s)
                                : "";
                String equippedUid =
                        (savedUids != null && s < savedUids.size() && savedUids.get(s) != null)
                                ? savedUids.get(s)
                                : "";
                if (!stillOwns && skillId.equals(equippedId)) {
                    nextSkills.add("");
                    nextUids.add("");
                    if (!equippedId.isEmpty() || !equippedUid.isEmpty()) {
                        changed = true;
                    }
                    continue;
                }
                if (dismantledUid != null && dismantledUid.equals(equippedUid)) {
                    nextSkills.add(equippedId);
                    nextUids.add(replacementUid);
                    if (!replacementUid.equals(equippedUid)) {
                        changed = true;
                    }
                    continue;
                }
                nextSkills.add(equippedId);
                nextUids.add(equippedUid);
            }
            if (changed) {
                data.putJobLoadout(job, nextSkills, nextUids);
            }
        }
    }

    private void applyPassives(Player player) {
        if (passives != null) {
            passives.apply(player);
        }
    }

    private Optional<SkillItem> readAt(Player player, int slot) {
        if (player == null || slot < 0 || slot >= 36) {
            return Optional.empty();
        }
        return items.read(player.getInventory().getItem(slot));
    }
}
