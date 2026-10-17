package dev.fugu.rpg.catchup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.LifetimeXpStore;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CatchUpBonusTest {
    @TempDir Path tmp;

    @Test
    void day11BonusesFadeAndNeverReduce() {
        Harness fresh = harness(11, CatchUpSettings.defaults());
        fresh.mark();
        assertEquals(4000L, fresh.bonus.snapshot(fresh.id).expectedXp);
        assertEquals(0.25d, fresh.bonus.snapshot(fresh.id).fraction, 1e-9);
        assertEquals(250, fresh.bonus.applyXp(fresh.id, 200, fresh.now, 0d));
        assertEquals(
                "追いつき +25% (進捗 0 / 目安 4000)",
                fresh.bonus.lines(fresh.id).get(0));

        fresh.lifetime.add(fresh.id, 2000);
        assertEquals(225, fresh.bonus.applyXp(fresh.id, 200, fresh.now, 0d));
        assertTrue(fresh.bonus.lines(fresh.id).get(0).contains("+12.5%"));

        fresh.lifetime.add(fresh.id, 2000);
        assertEquals(200, fresh.bonus.applyXp(fresh.id, 200, fresh.now, 0d));
        assertTrue(fresh.bonus.lines(fresh.id).get(0).startsWith("追いつき補正なし"));

        fresh.lifetime.add(fresh.id, 1000);
        assertEquals(200, fresh.bonus.applyXp(fresh.id, 200, fresh.now, 0d));
    }

    @Test
    void earlyDaysAndAMissingCurvePayNothing() {
        Harness early = harness(3, CatchUpSettings.defaults());
        early.mark();
        assertEquals(0L, early.bonus.snapshot(early.id).expectedXp);
        assertEquals(200, early.bonus.applyXp(early.id, 200, early.now, 0d));
        assertEquals(CatchUpTexts.EARLY, early.bonus.lines(early.id).get(0));
    }

    @Test
    void disabledSkipsBonusAndKillCredit() {
        CatchUpSettings off =
                new CatchUpSettings(false, 25, 500, 3, 60, 0.25d, true);
        Harness h = harness(11, off);
        h.mark();
        assertEquals(200, h.bonus.applyXp(h.id, 200, h.now, 0d));
        h.bonus.creditKill(h.id, 50);
        assertEquals(0L, h.bonus.snapshot(h.id).progressXp);
        assertEquals(CatchUpTexts.OFF, h.bonus.lines(h.id).get(0));
    }

    @Test
    void idleGetsNoBonusWhileKillCreditStillClosesTheGap() {
        Harness h = harness(11, CatchUpSettings.defaults());
        assertFalse(h.bonus.snapshot(h.id).active);
        assertEquals(200, h.bonus.applyXp(h.id, 200, h.now, 0d));
        assertEquals(CatchUpTexts.AFK, h.bonus.lines(h.id).get(2));
        assertEquals(CatchUpTexts.mobDamage(0.25d), h.bonus.lines(h.id).get(1));
        int[] before = h.bonus.extraCounts(h.id, new int[] {4}, h.now, new double[] {0.1d});
        assertEquals(0, before[0]);

        h.bonus.creditKill(h.id, 5);
        assertEquals(5L, h.bonus.snapshot(h.id).progressXp);
        h.bonus.creditKill(h.id, 3995);
        assertEquals(0d, h.bonus.snapshot(h.id).fraction, 0);
        h.mark();
        assertEquals(200, h.bonus.applyXp(h.id, 200, h.now, 0d));
    }

    @Test
    void activeDropBonusIsExactAtAQuarterAndIgnoresTheRoll() {
        Harness h = harness(11, CatchUpSettings.defaults());
        h.mark();
        int[] extras = h.bonus.extraCounts(h.id, new int[] {4, 1}, h.now, new double[] {0.99d, 0.99d});
        assertEquals(1, extras[0]);
        assertEquals(0, extras[1]);
        h.bonus.creditKill(h.id, 5);
        assertEquals(5L, h.bonus.snapshot(h.id).progressXp);
    }

    @Test
    void mobHitIsCutByHalfTheActiveBonus() {
        Harness idle = harness(11, CatchUpSettings.defaults());
        assertEquals(8d, idle.bonus.scaleMobDamage(idle.id, 8d, idle.now), 0);
        idle.mark();
        assertEquals(7d, idle.bonus.scaleMobDamage(idle.id, 8d, idle.now), 1e-9);
        assertEquals("モブから受けるダメージ -12.5%", idle.bonus.lines(idle.id).get(1));

        CatchUpSettings tenPercent = new CatchUpSettings(true, 10, 500, 3, 60, 0.25d, true);
        Harness ten = harness(11, tenPercent);
        ten.mark();
        assertEquals(0.10d, ten.bonus.snapshot(ten.id).fraction, 1e-9);
        assertEquals(95d, ten.bonus.scaleMobDamage(ten.id, 100d, ten.now), 1e-9);
        assertEquals("モブから受けるダメージ -5%", ten.bonus.lines(ten.id).get(1));

        ten.lifetime.add(ten.id, 4000);
        assertEquals(100d, ten.bonus.scaleMobDamage(ten.id, 100d, ten.now), 0);

        CatchUpSettings cutOff = new CatchUpSettings(true, 25, 500, 3, 60, 0.25d, false);
        Harness off = harness(11, cutOff);
        off.mark();
        assertEquals(8d, off.bonus.scaleMobDamage(off.id, 8d, off.now), 0);
        assertEquals(1, off.bonus.lines(off.id).size());
        assertEquals(250, off.bonus.applyXp(off.id, 200, off.now, 0d));
    }

    @Test
    void zeroAfkSecondsPaysWithoutARecentAction() {
        CatchUpSettings open = new CatchUpSettings(true, 25, 500, 3, 0, 0.25d, true);
        Harness h = harness(11, open);
        assertTrue(h.bonus.snapshot(h.id).active);
        assertEquals(250, h.bonus.applyXp(h.id, 200, h.now, 0d));
    }

    @Test
    void setProgressRewritesBothLedgers() throws Exception {
        Harness h = harness(11, CatchUpSettings.defaults());
        h.lifetime.add(h.id, 12);
        h.bonus.creditKill(h.id, 90);
        h.bonus.setProgress(h.id, 0);
        assertEquals(0L, h.bonus.snapshot(h.id).progressXp);

        LifetimeXpStore reloadedXp =
                new LifetimeXpStore(h.xpFile, Logger.getLogger("catch-up-test"));
        reloadedXp.load();
        CatchUpLedger reloaded = new CatchUpLedger(h.ledgerFile, Logger.getLogger("catch-up-test"));
        reloaded.load();
        assertEquals(0L, reloadedXp.get(h.id));
        assertEquals(0L, reloaded.get(h.id));

        h.bonus.setProgress(h.id, 4000);
        assertEquals(0d, h.bonus.snapshot(h.id).fraction, 0);
    }

    @Test
    void serverDayIsReadAgainEachSnapshot() {
        int[] day = {11};
        Harness h = harness(() -> day[0], CatchUpSettings.defaults());
        h.mark();
        assertEquals(4000L, h.bonus.snapshot(h.id).expectedXp);
        day[0] = 2;
        assertEquals(0L, h.bonus.snapshot(h.id).expectedXp);
        assertEquals(200, h.bonus.applyXp(h.id, 200, h.now, 0d));
    }

    @Test
    void configCanLowerTheCapAndCannotRaiseIt() {
        YamlConfiguration lower = new YamlConfiguration();
        lower.set("catch-up.max-bonus-percent", 10);
        Harness h = harness(11, CatchUpSettings.from(lower));
        h.mark();
        assertEquals(10, h.bonus.settings().maxBonusPercent());
        assertEquals(220, h.bonus.applyXp(h.id, 200, h.now, 0d));

        YamlConfiguration higher = new YamlConfiguration();
        higher.set("catch-up.max-bonus-percent", 40);
        assertEquals(25, CatchUpSettings.from(higher).maxBonusPercent());
    }

    @Test
    void missingKeysUseTheLockedDefaults() {
        CatchUpSettings settings = CatchUpSettings.from(new YamlConfiguration());
        assertTrue(settings.enabled());
        assertEquals(25, settings.maxBonusPercent());
        assertEquals(500L, settings.xpPerServerDay());
        assertEquals(3, settings.graceDays());
        assertEquals(60L, settings.afkSeconds());
        assertEquals(0.25d, settings.moveBlocks(), 0);
        assertTrue(settings.mobDamageReduction());
    }

    @Test
    void packagedConfigMatchesTheLockedDefaults() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        try (InputStream in = CatchUpBonusTest.class.getResourceAsStream("/config.yml")) {
            assertTrue(in != null, "config.yml missing from the plugin resources");
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (InvalidConfigurationException ex) {
            throw new AssertionError(ex);
        }
        CatchUpSettings settings = CatchUpSettings.from(yaml);
        assertTrue(settings.enabled());
        assertEquals(25, settings.maxBonusPercent());
        assertEquals(500L, settings.xpPerServerDay());
        assertEquals(3, settings.graceDays());
        assertEquals(60L, settings.afkSeconds());
        assertEquals(0.25d, settings.moveBlocks(), 0);
        assertTrue(settings.mobDamageReduction());
    }

    private Harness harness(int day, CatchUpSettings settings) {
        return harness(() -> day, settings);
    }

    private Harness harness(java.util.function.IntSupplier day, CatchUpSettings settings) {
        Path xpFile = tmp.resolve("lifetime-" + UUID.randomUUID() + ".yml");
        Path ledgerFile = tmp.resolve("catch-up-" + UUID.randomUUID() + ".yml");
        Logger logger = Logger.getLogger("catch-up-test");
        LifetimeXpStore lifetime = new LifetimeXpStore(xpFile, logger);
        CatchUpLedger ledger = new CatchUpLedger(ledgerFile, logger);
        CatchUpBonus bonus =
                new CatchUpBonus(
                        settings,
                        day::getAsInt,
                        lifetime,
                        ledger,
                        new CatchUpActivity(settings.afkSeconds()),
                        () -> 10_000L);
        return new Harness(UUID.randomUUID(), lifetime, bonus, xpFile, ledgerFile, 10_000L);
    }

    private static final class Harness {
        private final UUID id;
        private final LifetimeXpStore lifetime;
        private final CatchUpBonus bonus;
        private final Path xpFile;
        private final Path ledgerFile;
        private final long now;

        private Harness(
                UUID id,
                LifetimeXpStore lifetime,
                CatchUpBonus bonus,
                Path xpFile,
                Path ledgerFile,
                long now) {
            this.id = id;
            this.lifetime = lifetime;
            this.bonus = bonus;
            this.xpFile = xpFile;
            this.ledgerFile = ledgerFile;
            this.now = now;
        }

        private void mark() {
            bonus.markActive(id, now);
        }
    }
}
