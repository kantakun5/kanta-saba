package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StoredSkill;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Job selection and starter kit. */
public final class ClassService {
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;
    private final PassiveService passives;
    private SoulService souls;
    private Consumer<Player> onJobChanged;

    public ClassService(
            PlayerCombatStore store, SkillItemFactory itemFactory, PassiveService passives) {
        this.store = store;
        this.itemFactory = itemFactory;
        this.passives = passives;
    }

    public void setSoulService(SoulService souls) {
        this.souls = souls;
    }

    public void setOnJobChanged(Consumer<Player> onJobChanged) {
        this.onJobChanged = onJobChanged;
    }

    public boolean select(Player player, CombatJob job) {
        if (player == null || job == null) {
            return false;
        }
        if (!store.ensureHealthy()) {
            player.sendMessage("§c戦闘データの読み込み異常により保護中のため操作できません。");
            return false;
        }
        if (!job.implemented()) {
            player.sendMessage("§e" + job.display() + " は準備中です。");
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        CombatJob prev = data.job();
        data.switchJobLoadout(job);
        if (prev != job && onJobChanged != null) {
            onJobChanged.accept(player);
        }
        if (data.passivePoints() == 0 && data.passives().isEmpty()) {
            data.passivePoints(5);
        }
        data.ensureLoadout();
        boolean hasOwned = hasAnySkillForJob(player, job);
        if (!data.hasClaimedStarter(job) && !hasOwned) {
            giveStarter(player, job);
            data.markStarterClaimed(job);
        } else {
            if (hasOwned) {
                data.markStarterClaimed(job);
            }
            if (hasOwned && data.loadout().stream().allMatch(String::isBlank)) {
                bindBestOwnedSkillsForJob(player, data, job);
            }
        }
        if (passives != null) {
            passives.apply(player);
        }
        if (souls != null) {
            data.souls(Math.min(data.souls(), souls.cap(player)));
        }
        store.save(data);
        store.flush();
        player.sendMessage(
                "§a戦闘ジョブ: "
                        + job.display()
                        + "（"
                        + job.weapons()
                        + "）。/combat または 戦闘モードでスキル発動。");
        return true;
    }

    public boolean hasAnySkillItem(Player player) {
        if (player == null) {
            return false;
        }
        if (!store.getOrCreate(player).storage().isEmpty()) {
            return true;
        }
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && itemFactory.isSkillItem(stack)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasAnySkillForJob(Player player, CombatJob job) {
        if (player == null || job == null) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.hasAnySkillForJob(job)) {
            return true;
        }
        if (itemFactory == null || player.getInventory() == null) {
            return false;
        }
        String targetJobId = job.id();
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null) {
                continue;
            }
            if (itemFactory
                    .read(stack)
                    .flatMap(item -> CombatSkills.byId(item.skillId()))
                    .map(def -> def.jobId().equals(targetJobId))
                    .orElse(false)) {
                return true;
            }
        }
        return false;
    }

    private void bindBestOwnedSkillsForJob(Player player, CombatPlayer data, CombatJob job) {
        String targetJobId = job.id();
        Map<String, OwnedCandidate> bestBySkill = new LinkedHashMap<>();
        for (StoredSkill stored : data.storage()) {
            Optional<SkillDefinition> def = CombatSkills.byId(stored.item().skillId());
            if (def.isEmpty() || !def.get().jobId().equals(targetJobId)) {
                continue;
            }
            String id = stored.item().skillId();
            OwnedCandidate prev = bestBySkill.get(id);
            if (prev == null || StoredSkill.score(stored.item()) > StoredSkill.score(prev.item())) {
                bestBySkill.put(id, new OwnedCandidate(id, stored.uid(), stored.item(), def.get().ultimate()));
            }
        }
        if (itemFactory != null && player.getInventory() != null) {
            for (ItemStack stack : player.getInventory().getContents()) {
                if (stack == null) {
                    continue;
                }
                Optional<SkillItem> parsed = itemFactory.read(stack);
                if (parsed.isEmpty()) {
                    continue;
                }
                SkillItem item = parsed.get();
                Optional<SkillDefinition> def = CombatSkills.byId(item.skillId());
                if (def.isEmpty() || !def.get().jobId().equals(targetJobId)) {
                    continue;
                }
                OwnedCandidate prev = bestBySkill.get(item.skillId());
                if (prev == null || StoredSkill.score(item) > StoredSkill.score(prev.item())) {
                    bestBySkill.put(item.skillId(), new OwnedCandidate(item.skillId(), "", item, def.get().ultimate()));
                }
            }
        }
        if (bestBySkill.isEmpty()) {
            return;
        }
        List<OwnedCandidate> regulars = new ArrayList<>();
        OwnedCandidate ult = null;
        for (OwnedCandidate candidate : bestBySkill.values()) {
            if (candidate.ultimate()) {
                if (ult == null || StoredSkill.score(candidate.item()) > StoredSkill.score(ult.item())) {
                    ult = candidate;
                }
            } else {
                regulars.add(candidate);
            }
        }
        regulars.sort(Comparator.comparingLong((OwnedCandidate c) -> StoredSkill.score(c.item())).reversed());
        if (ult != null) {
            int ultSlot = regulars.size() >= 4 ? 5 : 3;
            data.setLoadoutBinding(ultSlot, ult.skillId(), ult.uid());
        }
        int[] slotOrder = {0, 1, 2, 4, 3, 5};
        int index = 0;
        for (int slot : slotOrder) {
            if (index >= regulars.size()) {
                break;
            }
            if (!data.loadout().get(slot).isBlank()) {
                continue;
            }
            OwnedCandidate next = regulars.get(index++);
            data.setLoadoutBinding(slot, next.skillId(), next.uid());
        }
    }

    private record OwnedCandidate(String skillId, String uid, SkillItem item, boolean ultimate) {}

    public void giveStarter(Player player) {
        if (player == null) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        giveStarter(player, data.job() == null ? CombatJob.HUNTER : data.job());
    }

    public void giveStarter(Player player, CombatJob job) {
        if (player == null || job == null) {
            return;
        }
        if (!store.ensureHealthy()) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        int slot = 0;
        for (SkillDefinition definition : CombatSkills.starterForJob(job)) {
            SkillItem item =
                    new SkillItem(definition.id(), 1, Rarity.COMMON, 0, Map.of());
            var stored = data.addSkill(item);
            if (slot < 6 && (data.loadout().get(slot).isBlank() || data.loadout().get(slot).equals(definition.id()))) {
                data.setLoadoutBinding(slot, definition.id(), stored.uid());
            }
            slot++;
        }
        data.markStarterClaimed(job);
    }

    public int points(Player player) {
        return store.getOrCreate(player).passivePoints();
    }

    public boolean unlock(Player player, String passiveId) {
        if (player == null) {
            return false;
        }
        if (!store.ensureHealthy()) {
            player.sendMessage("§c戦闘データの読み込み異常により保護中のため操作できません。");
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.hasPassive(passiveId)) {
            player.sendMessage("§eすでに取得済みです。");
            return false;
        }
        if (data.passivePoints() <= 0) {
            player.sendMessage("§cパッシブポイントが足りません。");
            return false;
        }
        data.unlockPassive(passiveId);
        data.passivePoints(data.passivePoints() - 1);
        passives.apply(player);
        store.save(data);
        player.sendMessage("§aパッシブを取得: " + passiveId);
        return true;
    }
}
