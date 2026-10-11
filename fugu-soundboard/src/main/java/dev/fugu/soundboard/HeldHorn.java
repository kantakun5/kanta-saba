package dev.fugu.soundboard;

import org.bukkit.inventory.EquipmentSlot;

/** Which goat horn the menu was opened for. The hotbar index stays put if the player scrolls. */
final class HeldHorn {
    final EquipmentSlot hand;
    final int hotbarSlot;

    HeldHorn(EquipmentSlot hand, int hotbarSlot) {
        this.hand = hand;
        this.hotbarSlot = hotbarSlot;
    }
}
