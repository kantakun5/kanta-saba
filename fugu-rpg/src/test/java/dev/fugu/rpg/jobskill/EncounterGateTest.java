package dev.fugu.rpg.jobskill;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EncounterGateTest {
    @Test
    void membersAreOnlyParticipants() {
        UUID a = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        UUID b = UUID.fromString("00000000-0000-0000-0000-00000000000b");
        EncounterGate gate = new EncounterGate();
        gate.startMembers(List.of(a));
        assertTrue(gate.isInEncounter(a));
        assertFalse(gate.isInEncounter(b));
        gate.add(b);
        assertTrue(gate.isInEncounter(b));
        gate.clear();
        assertFalse(gate.isInEncounter(a));
        assertFalse(gate.isInEncounter(b));
    }
}
