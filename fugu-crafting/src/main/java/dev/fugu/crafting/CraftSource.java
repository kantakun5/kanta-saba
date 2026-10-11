package dev.fugu.crafting;

/** Player crafting grids roll affixes. The autocrafter does not. */
final class CraftSource {
    private CraftSource() {}

    static boolean grantsAffix(String inventoryType) {
        if (inventoryType == null) {
            return false;
        }
        return inventoryType.equals("WORKBENCH") || inventoryType.equals("CRAFTING");
    }
}
