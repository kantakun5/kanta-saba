package dev.fugu.bags;

/** Virtual-count arithmetic. Vanilla ItemStacks never carry these values. */
public final class BagMath {
    public static final int VANILLA_STACK_CAP = 99;

    private BagMath() {}

    public static long room(long current, long max) {
        if (current < 0L || max <= 0L) {
            return 0L;
        }
        if (current >= max) {
            return 0L;
        }
        return max - current;
    }

    public static long accept(long current, long add, long max) {
        if (add <= 0L) {
            return 0L;
        }
        return Math.min(add, room(current, max));
    }

    public static int vanillaStackSize(int maxStackSize) {
        if (maxStackSize < 1) {
            return 1;
        }
        return Math.min(VANILLA_STACK_CAP, maxStackSize);
    }

    public static long mul(long unit, long count) {
        if (unit <= 0L || count <= 0L) {
            return 0L;
        }
        try {
            return Math.multiplyExact(unit, count);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    public static String formatCount(long count) {
        return String.format(java.util.Locale.US, "%,d", count);
    }
}
