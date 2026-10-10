package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AttackTreeServiceTest {
    @TempDir Path tmp;

    @Test
    void unlocksAtk01ThenBlocksAtk03WithoutChain() {
        LifetimeXpStore xp = new LifetimeXpStore(tmp.resolve("xp.yml"), Logger.getGlobal());
        xp.add(UUID.randomUUID(), 0); // touch store
        UUID id = UUID.randomUUID();
        xp.add(id, 100_000);
        SkillPointService sp = new SkillPointService(xp);
        AttackTreeService tree = new AttackTreeService(tmp.resolve("atk.yml"), Logger.getGlobal());
        assertTrue(tree.tryUnlock(id, "ATK01", sp).startsWith("OK"));
        assertEquals("前提 ATK02 が必要", tree.tryUnlock(id, "ATK03", sp));
        assertTrue(tree.tryUnlock(id, "ATK02", sp).startsWith("OK"));
        assertTrue(tree.tryUnlock(id, "ATK03", sp).startsWith("OK"));
    }
}
