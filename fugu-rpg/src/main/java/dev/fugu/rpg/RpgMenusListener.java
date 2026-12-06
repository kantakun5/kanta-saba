package dev.fugu.rpg;

import dev.fugu.rpg.hunt.HuntGui;
import dev.fugu.rpg.jobskill.JobSkillGui;
import dev.fugu.rpg.jobskill.JobSkillService;
import dev.fugu.rpg.jobskill.JobSkillType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;

public final class RpgMenusListener implements Listener {
    private final RunesGui runes;
    private final JobSkillGui jobSkills;
    private final HuntGui hunt;

    public RpgMenusListener(RunesGui runes, JobSkillGui jobSkills, HuntGui hunt) {
        this.runes = runes;
        this.jobSkills = jobSkills;
        this.hunt = hunt;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof RunesGui.Holder)
                && !(holder instanceof JobSkillGui.Holder)
                && !(holder instanceof HuntGui.Holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (holder instanceof RunesGui.Holder) {
            handleRunes(player, runes.readAction(event.getCurrentItem()));
        } else if (holder instanceof HuntGui.Holder huntHolder) {
            handleHunt(player, huntHolder, hunt.readAction(event.getCurrentItem()));
        } else {
            handleJob(player, (JobSkillGui.Holder) holder, jobSkills.readAction(event.getCurrentItem()));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof RunesGui.Holder
                || holder instanceof JobSkillGui.Holder
                || holder instanceof HuntGui.Holder) {
            event.setCancelled(true);
        }
    }

    private void handleRunes(Player player, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        RpgGuiItems.click(player);
        if (RunesGui.CLOSE.equals(action)) {
            RpgGuiItems.closeToHub(runes.plugin(), player);
            return;
        }
        if (action.startsWith(RunesGui.UNLOCK_PREFIX)) {
            String id = action.substring(RunesGui.UNLOCK_PREFIX.length());
            String result = runes.tryUnlock(player, id);
            player.sendMessage((result.startsWith("OK:") ? "§a" : "§c") + result);
            runes.refresh(player);
        }
    }

    private void handleHunt(Player player, HuntGui.Holder holder, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        RpgGuiItems.click(player);
        switch (action) {
            case HuntGui.CLOSE -> RpgGuiItems.closeToHub(hunt.plugin(), player);
            case HuntGui.CYCLE_KIT -> {
                holder.kitChoice = holder.kitChoice.next();
                hunt.refresh(player);
            }
            case HuntGui.MAILBOX -> RpgGuiItems.run(hunt.plugin(), player, "fugu mailbox");
            case HuntGui.JOIN -> {
                player.sendMessage(hunt.hunt().join(player));
                hunt.refresh(player);
            }
            case HuntGui.START -> {
                player.sendMessage(hunt.hunt().start(player.getName(), holder.kitChoice.resolve()));
                hunt.refresh(player);
            }
            case HuntGui.VOTE -> {
                player.sendMessage(hunt.hunt().vote(player));
                hunt.refresh(player);
            }
            case HuntGui.STOP -> {
                if (!player.hasPermission("fugu.hunt.admin")) {
                    player.sendMessage("§cOP のみ");
                    return;
                }
                player.sendMessage(hunt.hunt().stop("admin"));
                hunt.refresh(player);
            }
            default -> {}
        }
    }

    private void handleJob(Player player, JobSkillGui.Holder holder, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        RpgGuiItems.click(player);
        switch (action) {
            case JobSkillGui.CLOSE -> RpgGuiItems.closeToHub(jobSkills.plugin(), player);
            case JobSkillGui.BIND1 -> {
                holder.bindSlot = 1;
                jobSkills.refresh(player, holder);
            }
            case JobSkillGui.BIND2 -> {
                holder.bindSlot = 2;
                jobSkills.refresh(player, holder);
            }
            case JobSkillGui.TARGET_CYCLE -> {
                List<Player> allies = JobSkillGui.nearbyAllies(player);
                holder.targetPlayerId = nextAllyTarget(holder.targetPlayerId, allies);
                jobSkills.refresh(player, holder);
            }
            case JobSkillGui.USE1 -> {
                Player target = JobSkillGui.resolveTarget(player, holder.targetPlayerId);
                JobSkillService.UseResult result = jobSkills.service().useSlot(player, 1, target);
                player.sendMessage((result.ok() ? "§a" : "§c") + "[JobSkill] " + result.message());
                jobSkills.refresh(player, holder);
            }
            case JobSkillGui.USE2 -> {
                Player target = JobSkillGui.resolveTarget(player, holder.targetPlayerId);
                JobSkillService.UseResult result = jobSkills.service().useSlot(player, 2, target);
                player.sendMessage((result.ok() ? "§a" : "§c") + "[JobSkill] " + result.message());
                jobSkills.refresh(player, holder);
            }
            default -> {
                if (!action.startsWith(JobSkillGui.JOB_PREFIX)) {
                    return;
                }
                Optional<JobSkillType> skill =
                        JobSkillType.fromJobName(action.substring(JobSkillGui.JOB_PREFIX.length()));
                if (skill.isEmpty()
                        && "Generic".equalsIgnoreCase(action.substring(JobSkillGui.JOB_PREFIX.length()))) {
                    skill = Optional.of(JobSkillType.GENERIC);
                }
                if (skill.isEmpty()) {
                    return;
                }
                JobSkillService.UseResult result;
                if (holder.bindSlot == 1 || holder.bindSlot == 2) {
                    result = jobSkills.service().bind(player, holder.bindSlot, skill.get());
                    holder.bindSlot = 0;
                } else {
                    Player target = JobSkillGui.resolveTarget(player, holder.targetPlayerId);
                    result = jobSkills.service().use(player, target, skill.get());
                }
                player.sendMessage((result.ok() ? "§a" : "§c") + "[JobSkill] " + result.message());
                jobSkills.refresh(player, holder);
            }
        }
    }

    static UUID nextAllyTarget(UUID current, List<Player> allies) {
        if (allies == null || allies.isEmpty()) {
            return null;
        }
        if (current == null) {
            return allies.get(0).getUniqueId();
        }
        for (int i = 0; i < allies.size(); i++) {
            if (allies.get(i).getUniqueId().equals(current)) {
                return (i + 1 < allies.size()) ? allies.get(i + 1).getUniqueId() : null;
            }
        }
        return allies.get(0).getUniqueId();
    }
}
