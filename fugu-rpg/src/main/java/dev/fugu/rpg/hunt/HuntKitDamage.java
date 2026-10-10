package dev.fugu.rpg.hunt;

/**
 * Distinguishes HuntBossKit hits from vanilla zombie melee. Both use the boss as
 * damager, so cancelling every boss→player hit would also eat telegraph impacts.
 */
final class HuntKitDamage {
    private static final ThreadLocal<Boolean> KIT = ThreadLocal.withInitial(() -> false);

    private HuntKitDamage() {}

    static void run(Runnable action) {
        KIT.set(true);
        try {
            action.run();
        } finally {
            KIT.remove();
        }
    }

    static boolean isKitHit() {
        return Boolean.TRUE.equals(KIT.get());
    }
}
