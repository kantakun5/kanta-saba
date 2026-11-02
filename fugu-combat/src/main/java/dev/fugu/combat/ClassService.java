package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import java.util.Map;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Job selection and starter kit. */
public final class ClassService {
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;
    private final PassiveService passives;

    public ClassService(
            PlayerCombatStore store, SkillItemFactory itemFactory, PassiveService passives) {
        this.store = store;
        this.itemFactory = itemFactory;
        this.passives = passives;
    }

    public boolean select(Player player, CombatJob job) {
        if (player == null || job == null) {
            return false;
        }
        if (!job.implemented()) {
            player.sendMessage("§e" + job.display() + " は準備中です。P1はハンターのみ。");
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.job(job);
        if (data.passivePoints() == 0 && data.passives().isEmpty()) {
            data.passivePoints(5);
        }
        data.ensureLoadout();
        if (data.loadout().stream().allMatch(String::isBlank)) {
            data.setLoadoutSlot(0, HunterSkills.RAPID);
            data.setLoadoutSlot(1, HunterSkills.TRAP);
            data.setLoadoutSlot(2, HunterSkills.MARK);
            data.setLoadoutSlot(3, HunterSkills.ULT);
        }
        if (!hasAnySkillItem(player)) {
            giveStarter(player);
        }
        passives.apply(player);
        store.save(data);
        player.sendMessage("§a戦闘ジョブ: " + job.display() + "。スキルアイテムを右クリックで発動。");
        return true;
    }

    public boolean hasAnySkillItem(Player player) {
        if (player == null) {
            return false;
        }
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && itemFactory.isSkillItem(stack)) {
                return true;
            }
        }
        return false;
    }

    public void giveStarter(Player player) {
        for (SkillDefinition definition : HunterSkills.starter()) {
            SkillItem item =
                    new SkillItem(definition.id(), 1, Rarity.COMMON, 0, Map.of());
            ItemStack stack = itemFactory.create(item);
            if (stack == null) {
                continue;
            }
            if (!player.getInventory().addItem(stack).isEmpty()) {
                player.getWorld().dropItemNaturally(player.getLocation(), stack);
            }
        }
    }

    public int points(Player player) {
        return store.getOrCreate(player).passivePoints();
    }

    public boolean unlock(Player player, String passiveId) {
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
