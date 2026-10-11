package dev.fugu.crafting;

final class ShiftCraft {
    private ShiftCraft() {}

    static int craftsPossible(int[] ingredientAmounts) {
        if (ingredientAmounts == null || ingredientAmounts.length == 0) {
            return 0;
        }
        int min = Integer.MAX_VALUE;
        for (int amount : ingredientAmounts) {
            if (amount <= 0) {
                return 0;
            }
            min = Math.min(min, amount);
        }
        return min;
    }

    static int actionsThatFit(int possibleCrafts, int yield, int emptySlots) {
        if (possibleCrafts <= 0 || yield <= 0 || emptySlots <= 0) {
            return 0;
        }
        return Math.min(possibleCrafts, emptySlots / yield);
    }
}
