package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class SkillPointServiceTest {
    @Test
    void entrySevenGrantsThirteen() {
        LifetimeXpStore store =
                new LifetimeXpStore(java.nio.file.Path.of("build/tmp-test-xp.yml"), Logger.getGlobal());
        UUID id = UUID.randomUUID();
        store.add(id, 100_000);
        SkillPointService sp = new SkillPointService(store);
        assertEquals(13, sp.totalSpEarned(id));
    }
}
