package dev.fugu.rpg;

import dev.fugu.rpg.hunt.HuntGui;
import dev.fugu.rpg.jobskill.JobSkillGui;
import dev.fugu.rpg.jobskill.JobSkillService;
import dev.fugu.rpg.jobskill.JobSkillType;
import java.util.Optional;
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
        if (holder instanceof RunesGui.Holder && runes.redirectIfDelegated(player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (holder instanceof RunesGui.Holder) {
            handleRunes(player, runes.readAction(event.getCurrentItem()));
        } else if (holder instanceof HuntGui.Holder) {
            handleHunt(player, hunt.readAction(event.getCurrentItem()));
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
        if (runes.redirectIfDelegated(player)) {
            return;
        }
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
            if (!runes.isDelegated()) {
                runes.refresh(player);
            }
        }
    }

    private void handleHunt(Player player, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        RpgGuiItems.click(player);
        if (action.startsWith(HuntGui.SELECT_PREFIX)) {
            String raw = action.substring(HuntGui.SELECT_PREFIX.length());
            dev.fugu.rpg.hunt.HuntKitKind.parse(raw)
                    .ifPresent(
                            kind -> {
                                hunt.hunt().selectKit(player, kind);
                                player.sendMessage(
                                        dev.fugu.rpg.hunt.HuntService.PREFIX
                                                + "討伐対象を "
                                                + kind.displayName()
                                                + " に選択した");
                                hunt.refresh(player);
                            });
            return;
        }
        switch (action) {
            case HuntGui.CLOSE -> RpgGuiItems.closeToHub(hunt.plugin(), player);
            case HuntGui.JOIN -> {
                player.closeInventory();
                player.sendMessage(hunt.hunt().join(player));
            }
            case HuntGui.LEAVE -> {
                player.closeInventory();
                player.sendMessage(hunt.hunt().leave(player));
            }
            case HuntGui.START -> {
                dev.fugu.rpg.hunt.HuntKitKind selected =
                        hunt.hunt().selectedKit(player.getUniqueId());
                String result = hunt.hunt().start(player.getName(), selected);
                player.sendMessage(result);
                if (hunt.hunt().active()) {
                    player.closeInventory();
                } else {
                    hunt.refresh(player);
                }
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
            case JobSkillGui.USE1 -> {
                JobSkillService.UseResult result = jobSkills.service().useSlot(player, 1, null);
                player.sendMessage((result.ok() ? "§a" : "§c") + "[JobSkill] " + result.message());
                jobSkills.refresh(player, holder);
            }
            case JobSkillGui.USE2 -> {
                JobSkillService.UseResult result = jobSkills.service().useSlot(player, 2, null);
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
                    result = jobSkills.service().use(player, null, skill.get());
                }
                player.sendMessage((result.ok() ? "§a" : "§c") + "[JobSkill] " + result.message());
                jobSkills.refresh(player, holder);
            }
        }
    }
}
