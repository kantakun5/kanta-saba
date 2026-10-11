package dev.fugu.crafting;

import java.util.function.Consumer;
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
        AffixRecord kept = PreserveChoice.kept(station, items.read(primary), items.read(secondary));
        if (kept == null) {
            if (!items.has(result)) {
                return;
            }
            ItemStack stripped = result.clone();
            items.strip(stripped);
            setResult.accept(stripped);
            return;
        }
        if (items.matches(result, kept)) {
            return;
        }
        ItemStack out = result.clone();
        items.apply(out, kept);
        setResult.accept(out);
    }
}
