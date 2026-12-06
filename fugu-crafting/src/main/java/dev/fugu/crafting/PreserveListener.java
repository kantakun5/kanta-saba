package dev.fugu.crafting;

import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.GrindstoneInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.SmithingInventory;

final class PreserveListener implements Listener {
    private final AffixItems items;

    PreserveListener(AffixItems items) {
        this.items = items;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) 
    public void onAnvil(PrepareAnvilEvent event) {
        if (!(event.getView().getTopInventory() instanceof AnvilInventory inventory)) {
            return;
        }
        preserve(event.getResult(), event::setResult, inventory.getFirstItem(), inventory.getSecondItem(), PreserveStation.ANVIL);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSmithing(PrepareSmithingEvent event) {
        if (!(event.getView().getTopInventory() instanceof SmithingInventory inventory)) {
            return;
        }
        preserve(event.getResult(), event::setResult, inventory.getInputEquipment(), null, PreserveStation.SMITHING);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGrindstone(PrepareGrindstoneEvent event) {
        if (!(event.getView().getTopInventory() instanceof GrindstoneInventory inventory)) {
            return;
        }
        preserve(event.getResult(), event::setResult, inventory.getUpperItem(), inventory.getLowerItem(), PreserveStation.GRINDSTONE);
    }

    private void preserve(
            ItemStack result,
            Consumer<ItemStack> setResult,
            ItemStack primary,
            ItemStack secondary,
            PreserveStation station) {
        if (result == null || result.getType().isAir()) {
            return;
        }
        Material previousType = primary != null && !primary.getType().isAir() ? primary.getType() : null;
        boolean materialChanged = previousType != null && previousType != result.getType();
        AffixRecord primaryAffix = items.read(primary);
        AffixRecord secondaryAffix = items.read(secondary);
        AffixRecord kept = PreserveChoice.kept(station, primaryAffix, secondaryAffix);
        if (kept == null) {
            if (!items.has(result) && items.readRerolls(result) == 0) {
                return;
            }
            ItemStack stripped = result.clone();
            if (materialChanged) {
                items.stripForMaterialChange(stripped, previousType);
            } else {
                items.strip(stripped);
            }
            setResult.accept(stripped);
            return;
        }
        int keptRerolls = PreserveChoice.keptRerolls(
                station, primaryAffix, items.readRerolls(primary), secondaryAffix, items.readRerolls(secondary));
        if (!materialChanged && items.matches(result, kept) && items.readRerolls(result) == keptRerolls) {
            return;
        }
        ItemStack out = result.clone();
        if (materialChanged) {
            items.applyForMaterialChange(out, previousType, kept, keptRerolls);
        } else {
            items.apply(out, kept, keptRerolls);
        }
        setResult.accept(out);
    }
}
