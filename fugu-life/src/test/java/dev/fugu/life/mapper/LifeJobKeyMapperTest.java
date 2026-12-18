package dev.fugu.life.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.life.core.LifeJobId;
import org.junit.jupiter.api.Test;

class LifeJobKeyMapperTest {

    @Test
    void roundTripsAllSevenJobsBothDirections() {
        assertEquals(7, LifeJobId.values().length);
        assertEquals(7, LifeJobKey.values().length);
        for (LifeJobId jobId : LifeJobId.values()) {
            LifeJobKey key = LifeJobKeyMapper.toKey(jobId);
            assertEquals(jobId.ordinal(), key.stableId());
            assertEquals(jobId, LifeJobKeyMapper.toId(key));
            assertEquals(jobId.ordinal(), LifeJobKeyMapper.stableId(jobId));
            assertEquals(jobId.ordinal(), LifeJobKeyMapper.wireOrdinal(key));
        }
        for (LifeJobKey key : LifeJobKey.values()) {
            assertEquals(key, LifeJobKeyMapper.toKey(LifeJobKeyMapper.toId(key)));
        }
    }

    @Test
    void namesAndOrdinalsStayAligned() {
        assertEquals(LifeJobKey.MINER, LifeJobKeyMapper.toKey(LifeJobId.MINER));
        assertEquals(LifeJobKey.HARVESTER_CHEF, LifeJobKeyMapper.toKey(LifeJobId.HARVESTER_CHEF));
        assertEquals(LifeJobKey.ANGLER, LifeJobKeyMapper.toKey(LifeJobId.ANGLER));
        assertEquals(LifeJobKey.BLACKSMITH, LifeJobKeyMapper.toKey(LifeJobId.BLACKSMITH));
        assertEquals(LifeJobKey.ALCHEMIST, LifeJobKeyMapper.toKey(LifeJobId.ALCHEMIST));
        assertEquals(LifeJobKey.ARCHITECT, LifeJobKeyMapper.toKey(LifeJobId.ARCHITECT));
        assertEquals(LifeJobKey.EXPLORER, LifeJobKeyMapper.toKey(LifeJobId.EXPLORER));
        assertEquals(LifeJobId.EXPLORER, LifeJobKeyMapper.toId(LifeJobKey.EXPLORER));
    }

    @Test
    void nullInputsAreRejected() {
        assertThrows(NullPointerException.class, () -> LifeJobKeyMapper.toKey(null));
        assertThrows(NullPointerException.class, () -> LifeJobKeyMapper.toId(null));
    }
}
