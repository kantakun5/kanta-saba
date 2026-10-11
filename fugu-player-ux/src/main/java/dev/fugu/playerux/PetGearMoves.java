package dev.fugu.playerux;

/** Whether a whole stack fits in storage slots. Partial moves are refused so a shift-click cannot split a copy. */
public final class PetGearMoves {
    private PetGearMoves() {}

    public static boolean fits(int amount, int maxStack, int[] amounts, boolean[] similar) {
        if (amount <= 0) {
            return true;
        }
        if (maxStack <= 0 || amounts == null) {
            return false;
        }
        int need = amount;
        for (int i = 0; i < amounts.length; i++) {
            int have = amounts[i];
            if (have <= 0) {
                need -= maxStack;
            } else if (similar != null && i < similar.length && similar[i] && have < maxStack) {
                need -= (maxStack - have);
            }
            if (need <= 0) {
                return true;
            }
        }
        return false;
    }
}
