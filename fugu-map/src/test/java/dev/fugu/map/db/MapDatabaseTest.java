package dev.fugu.map.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.party.PartyService;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapDatabaseTest {
    @TempDir
    Path tempDir;

    private Path dbPath() {
        return tempDir.resolve("map.db");
    }

    private static MapDatabase.PersonalPinRow personalPin(UUID owner, long createdAtMs) {
        return new MapDatabase.PersonalPinRow(
                UUID.randomUUID(), owner, "world", 1.0, 64.0, 2.0,
                "ピン", "pin", "forest_green", createdAtMs, createdAtMs);
    }

    private static MapDatabase.DeathRecordRow deathRecord(
            UUID player, String state, long diedAtMs) {
        return new MapDatabase.DeathRecordRow(
                UUID.randomUUID(), player, "world", 10.0, 64.0, 20.0, "fall",
                state, UUID.randomUUID(), 999_999L,
                3, 2, 40, 1, 0, "[]", 6000, true, diedAtMs, diedAtMs);
    }

    @Test
    void createsAllNineTablesAndSevenIndexesWithWal() throws Exception {
        MapDatabase db = new MapDatabase(dbPath());
        db.close();

        Set<String> tables = new HashSet<>();
        Set<String> indexes = new HashSet<>();
        String journalMode;
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath());
                Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            try (ResultSet rs = st.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'idx_%'")) {
                while (rs.next()) {
                    indexes.add(rs.getString(1));
                }
            }
            try (ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                rs.next();
                journalMode = rs.getString(1);
            }
        }
        assertEquals(
                Set.of("schema_meta", "player_profiles", "parties", "party_members", "party_pins",
                        "personal_pins", "death_records", "admin_events", "chunk_revisions"),
                tables);
        assertEquals(7, indexes.size(), "expected 7 explicit indexes but got " + indexes);
        assertEquals("wal", journalMode);
    }

    @Test
    void newerSchemaVersionIsRejectedFailClosed() throws Exception {
        MapDatabase db = new MapDatabase(dbPath());
        db.close();
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath());
                Statement st = conn.createStatement()) {
            st.execute("INSERT INTO schema_meta(version, applied_at_ms) VALUES (99, 1)");
        }
        assertThrows(IllegalStateException.class, () -> new MapDatabase(dbPath()));
    }

    @Test
    void playerProfileUpsertFindAndLoadAll() {
        UUID uuid = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            assertTrue(db.findPlayerProfile(uuid).isEmpty());
            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(
                    uuid, "Steve", "steve-discord", "https://example/skin.png", "classic", 100L));
            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(
                    uuid, "SteveRenamed", null, null, "slim", 200L));
            var found = db.findPlayerProfile(uuid).orElseThrow();
            assertEquals("SteveRenamed", found.mcName());
            assertEquals("slim", found.skinModel());
            assertEquals(200L, found.updatedAtMs());
            assertEquals(1, db.loadAllPlayerProfiles().size());
        }
    }

    @Test
    void partyCrudAndLoadAllPartiesResolvesProfileNames() {
        UUID partyId = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(
                    leader, "LeaderName", null, null, "classic", 1L));
            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(
                    member, "MemberName", null, null, "classic", 1L));
            db.saveParty(partyId, leader, 1000L);
            db.upsertPartyMember(partyId, leader, 1000L);
            db.upsertPartyMember(partyId, member, 2000L);

            List<PartyService.PartySnapshot> loaded = db.loadAllParties();
            assertEquals(1, loaded.size());
            var snapshot = loaded.get(0);
            assertEquals(partyId, snapshot.partyId());
            assertEquals(leader, snapshot.leaderUuid());
            assertEquals(2, snapshot.members().size());
            assertEquals("LeaderName", snapshot.members().get(0).lastKnownName());
            assertEquals("MemberName", snapshot.members().get(1).lastKnownName());
            assertEquals(2000L, snapshot.members().get(1).joinedAtMs());

            db.updatePartyLeader(partyId, member);
            assertEquals(member, db.loadAllParties().get(0).leaderUuid());

            db.deletePartyMember(member);
            var afterDelete = db.loadAllParties().get(0);
            assertEquals(1, afterDelete.members().size());
            // Stored leader (member) was deleted: leadership falls back to the oldest
            // remaining member instead of dropping the party.
            assertEquals(leader, afterDelete.leaderUuid());
        }
    }

    @Test
    void deletePartyCascadesMembersAndPins() {
        UUID partyId = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.saveParty(partyId, leader, 1000L);
            db.upsertPartyMember(partyId, leader, 1000L);
            db.upsertPartyPin(new MapDatabase.PartyPinRow(
                    UUID.randomUUID(), partyId, leader, "world", 1, 2, 3, "label", "forest_green", 5L));
            assertEquals(1, db.loadAllPartyPins().size());
            db.deleteParty(partyId);
            assertTrue(db.loadAllParties().isEmpty());
            assertTrue(db.loadAllPartyPins().isEmpty());
        }
    }

    @Test
    void partyPinCrud() {
        UUID partyId = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        UUID pinId = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.saveParty(partyId, owner, 1L);
            db.upsertPartyPin(new MapDatabase.PartyPinRow(
                    pinId, partyId, owner, "world", 1, 2, 3, "first", "crimson_red", 5L));
            db.upsertPartyPin(new MapDatabase.PartyPinRow(
                    pinId, partyId, owner, "world", 9, 2, 3, "renamed", "crimson_red", 5L));
            var pins = db.loadAllPartyPins();
            assertEquals(1, pins.size());
            assertEquals("renamed", pins.get(0).label());
            assertEquals(9.0, pins.get(0).x());

            db.upsertPartyPin(new MapDatabase.PartyPinRow(
                    UUID.randomUUID(), partyId, owner, "world", 0, 0, 0, "second", "steel_blue", 6L));
            assertEquals(2, db.loadAllPartyPins().size());
            db.deletePartyPin(pinId);
            assertEquals(1, db.loadAllPartyPins().size());
            db.deletePartyPinsByParty(partyId);
            assertTrue(db.loadAllPartyPins().isEmpty());
        }
    }

    @Test
    void personalPinInsertEnforcesLimitTransactionally() {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            for (int i = 0; i < 3; i++) {
                assertTrue(db.insertPersonalPinIfUnderLimit(personalPin(owner, i), 3));
            }
            assertFalse(db.insertPersonalPinIfUnderLimit(personalPin(owner, 99L), 3));
            assertEquals(3, db.loadPersonalPins(owner).size());
            // The limit is per owner.
            assertTrue(db.insertPersonalPinIfUnderLimit(personalPin(other, 0L), 3));
            assertEquals(4, db.loadAllPersonalPins().size());
        }
    }

    @Test
    void personalPinUpdateAndDeleteRequireOwner() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            var row = personalPin(owner, 10L);
            assertTrue(db.insertPersonalPinIfUnderLimit(row, 50));
            assertFalse(db.updatePersonalPin(row.pinId(), stranger, "x", "pin", "forest_green", 20L));
            assertTrue(db.updatePersonalPin(row.pinId(), owner, "renamed", "star", "crimson_red", 20L));
            var loaded = db.loadPersonalPins(owner).get(0);
            assertEquals("renamed", loaded.name());
            assertEquals("star", loaded.icon());
            assertEquals("crimson_red", loaded.dyeColorId());
            assertEquals(20L, loaded.updatedAtMs());
            assertFalse(db.deletePersonalPin(row.pinId(), stranger));
            assertTrue(db.deletePersonalPin(row.pinId(), owner));
            assertTrue(db.loadPersonalPins(owner).isEmpty());
        }
    }

    @Test
    void deathRecordCrudBatchDespawnAndActiveFilter() {
        UUID player = UUID.randomUUID();
        var dropped = deathRecord(player, "DROPPED_ON_GROUND", 3000L);
        var escrow = deathRecord(player, "ESCROW_HELD", 2000L);
        var recovered = deathRecord(player, "RECOVERED", 1000L);
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.upsertDeathRecord(dropped);
            db.upsertDeathRecord(escrow);
            db.upsertDeathRecord(recovered);

            var mine = db.loadDeathRecords(player);
            assertEquals(3, mine.size());
            assertEquals(dropped.deathId(), mine.get(0).deathId(), "ordered by died_at_ms DESC");

            var active = db.loadAllActiveDeathRecords();
            assertEquals(2, active.size());
            assertTrue(active.stream().allMatch(
                    r -> r.state().equals("DROPPED_ON_GROUND") || r.state().equals("ESCROW_HELD")));

            db.batchUpdateDespawnTicks(Map.of(
                    dropped.deathId(), new MapDatabase.DespawnSnapshot(1234, false, 5000L),
                    escrow.deathId(), new MapDatabase.DespawnSnapshot(0, true, 5000L)));
            var after = db.loadDeathRecords(player);
            var droppedAfter = after.stream()
                    .filter(r -> r.deathId().equals(dropped.deathId()))
                    .findFirst()
                    .orElseThrow();
            assertEquals(1234, droppedAfter.despawnRemainingTicks());
            assertFalse(droppedAfter.chunkLoaded());
            assertEquals(5000L, droppedAfter.updatedAtMs());

            db.deleteDeathRecord(escrow.deathId());
            assertEquals(2, db.loadDeathRecords(player).size());
            assertEquals(1, db.loadAllActiveDeathRecords().size());
        }
    }

    @Test
    void deathRecordRoundTripsNullableEscrowFields() {
        UUID player = UUID.randomUUID();
        var row = new MapDatabase.DeathRecordRow(
                UUID.randomUUID(), player, "world_nether", 1, 2, 3, "lava",
                "EMPTY_DEATH", null, null, 0, 0, 0, 0, 0, "[]", 0, false, 42L, 42L);
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.upsertDeathRecord(row);
            var loaded = db.loadDeathRecords(player).get(0);
            assertEquals(null, loaded.escrowId());
            assertEquals(null, loaded.escrowExpiresAtMs());
            assertFalse(loaded.chunkLoaded());
        }
    }

    @Test
    void adminEventActiveWindowAndDelete() {
        var row = new MapDatabase.AdminEventRow(
                "evt-1", "祭り", "説明", "LANDMARK_ADMIN", "world", 1, 2, 3, 10.0, 1000L, 2000L, "admin");
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.upsertAdminEvent(row);
            assertTrue(db.loadActiveAdminEvents(999L).isEmpty(), "before start");
            assertEquals(1, db.loadActiveAdminEvents(1000L).size(), "at start");
            assertEquals(1, db.loadActiveAdminEvents(1999L).size(), "just before expiry");
            assertTrue(db.loadActiveAdminEvents(2000L).isEmpty(), "at expiry");
            assertFalse(db.deleteAdminEvent("evt-missing"));
            assertTrue(db.deleteAdminEvent("evt-1"));
            assertTrue(db.loadActiveAdminEvents(1500L).isEmpty());
        }
    }

    @Test
    void chunkRevisionsIncrementIndependently() {
        try (MapDatabase db = new MapDatabase(dbPath())) {
            assertEquals(1L, db.incrementChunkRevision("world", 3, -2, 100L));
            assertEquals(2L, db.incrementChunkRevision("world", 3, -2, 200L));
            assertEquals(1L, db.incrementChunkRevision("world", 4, -2, 200L));
            assertEquals(1L, db.incrementChunkRevision("world_nether", 3, -2, 200L));
            Map<String, Long> all = db.loadAllChunkRevisions();
            assertEquals(3, all.size());
            assertEquals(2L, all.get("world:3:-2"));
            assertEquals(1L, all.get("world:4:-2"));
            assertEquals(1L, all.get("world_nether:3:-2"));
        }
    }

    @Test
    void flushMakesQueuedWritesVisibleAndCloseIsIdempotent() {
        UUID owner = UUID.randomUUID();
        MapDatabase db = new MapDatabase(dbPath());
        db.insertPersonalPinIfUnderLimit(personalPin(owner, 1L), 50);
        db.flush();
        assertEquals(1, db.loadPersonalPins(owner).size());
        db.checkpointWal();
        db.close();
        db.close();
        assertThrows(IllegalStateException.class, () -> db.loadPersonalPins(owner));
        assertThrows(IllegalStateException.class, () -> db.insertPersonalPinIfUnderLimit(personalPin(owner, 2L), 50));
    }

    @Test
    void createPartyAtomicPersistsPartyMemberAndLeaderName() {
        UUID partyId = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.createPartyAtomic(partyId, leader, "AtomicLeader", 1000L);
            db.flush();
            var parties = db.loadAllParties();
            assertEquals(1, parties.size());
            var snapshot = parties.get(0);
            assertEquals(partyId, snapshot.partyId());
            assertEquals(leader, snapshot.leaderUuid());
            assertEquals(1, snapshot.members().size());
            assertEquals("AtomicLeader", snapshot.members().get(0).lastKnownName());
            assertEquals(1000L, snapshot.members().get(0).joinedAtMs());
            assertEquals("AtomicLeader", db.findPlayerProfile(leader).orElseThrow().mcName());
        }
    }

    @Test
    void addPartyMemberAtomicInsertsMemberAndPreservesProfileColumns() {
        UUID partyId = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.saveParty(partyId, leader, 1000L);
            db.upsertPartyMember(partyId, leader, 1000L);
            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(
                    member, "OldName", "member-discord", "https://example/skin.png", "slim", 100L));

            db.addPartyMemberAtomic(partyId, member, "NewName", 2000L);
            db.flush();

            var parties = db.loadAllParties();
            assertEquals(1, parties.size());
            var members = parties.get(0).members();
            assertEquals(2, members.size());
            assertEquals("NewName", members.get(1).lastKnownName());
            assertEquals(2000L, members.get(1).joinedAtMs());

            var profile = db.findPlayerProfile(member).orElseThrow();
            assertEquals("NewName", profile.mcName());
            assertEquals("member-discord", profile.discordName(),
                    "existing profile columns must be preserved");
            assertEquals("https://example/skin.png", profile.skinUrl());
            assertEquals("slim", profile.skinModel());
            assertEquals(2000L, profile.updatedAtMs());
        }
    }

    @Test
    void removePartyMemberAtomicTransfersLeaderAndDisbands() {
        UUID partyId = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.saveParty(partyId, leader, 1000L);
            db.upsertPartyMember(partyId, leader, 1000L);
            db.upsertPartyMember(partyId, member, 2000L);
            db.upsertPartyPin(new MapDatabase.PartyPinRow(
                    UUID.randomUUID(), partyId, leader, "world", 1, 2, 3, "l", "forest_green", 5L));

            db.removePartyMemberAtomic(partyId, member, leader);
            db.flush();
            var afterKick = db.loadAllParties().get(0);
            assertEquals(leader, afterKick.leaderUuid());
            assertEquals(1, afterKick.members().size());

            db.removePartyMemberAtomic(partyId, leader, null);
            db.flush();
            assertTrue(db.loadAllParties().isEmpty(), "null new leader must disband the party");
            assertTrue(db.loadAllPartyPins().isEmpty(), "party pins must cascade away on disband");
        }
    }

    @Test
    void orphanEmptyPartyIsSkippedAndCleanedUp() throws Exception {
        UUID partyId = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.saveParty(partyId, UUID.randomUUID(), 1000L);
            db.flush();
            assertTrue(db.loadAllParties().isEmpty(), "memberless party row must be skipped");
        }
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath());
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM parties")) {
            rs.next();
            assertEquals(0, rs.getInt(1), "orphan party row must be deleted during load");
        }
    }

    @Test
    void loadAllDeathRecordsReturnsAllStatesOldestFirst() {
        UUID player = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.upsertDeathRecord(deathRecord(player, "RECOVERED", 1000L));
            db.upsertDeathRecord(deathRecord(player, "DROPPED_ON_GROUND", 3000L));
            db.upsertDeathRecord(deathRecord(player, "EMPTY_DEATH", 2000L));
            var all = db.loadAllDeathRecords();
            assertEquals(3, all.size());
            assertEquals(1000L, all.get(0).diedAtMs());
            assertEquals(2000L, all.get(1).diedAtMs());
            assertEquals(3000L, all.get(2).diedAtMs());
            assertEquals("RECOVERED", all.get(0).state());
            assertEquals("EMPTY_DEATH", all.get(1).state());
        }
    }

    @Test
    void loadPartyPinsAndFindPartyPin() {
        UUID partyId = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        UUID firstPin = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(dbPath())) {
            db.saveParty(partyId, owner, 1L);
            db.upsertPartyPin(new MapDatabase.PartyPinRow(
                    firstPin, partyId, owner, "world", 1, 2, 3, "first", "forest_green", 5L));
            db.upsertPartyPin(new MapDatabase.PartyPinRow(
                    UUID.randomUUID(), partyId, owner, "world", 4, 5, 6, "second", "steel_blue", 6L));
            assertEquals(2, db.loadPartyPins(partyId).size());
            assertTrue(db.loadPartyPins(UUID.randomUUID()).isEmpty());
            var found = db.findPartyPin(firstPin);
            assertTrue(found.isPresent());
            assertEquals("first", found.get().label());
            assertTrue(db.findPartyPin(UUID.randomUUID()).isEmpty());
        }
    }

    @Test
    void concurrentWritersAndReadersStayConsistent() throws Exception {
        UUID owner = UUID.randomUUID();
        int threadCount = 4;
        int writesPerThread = 25;
        try (MapDatabase db = new MapDatabase(dbPath())) {
            var failures = new java.util.concurrent.atomic.AtomicInteger();
            Thread[] threads = new Thread[threadCount];
            for (int t = 0; t < threadCount; t++) {
                int threadIndex = t;
                threads[t] = new Thread(() -> {
                    try {
                        for (int i = 0; i < writesPerThread; i++) {
                            UUID uuid = UUID.randomUUID();
                            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(
                                    uuid, "P" + threadIndex + "-" + i, null, null, "classic", i));
                            if (db.findPlayerProfile(uuid).isEmpty()) {
                                failures.incrementAndGet();
                            }
                            db.loadPersonalPins(owner);
                        }
                    } catch (RuntimeException e) {
                        failures.incrementAndGet();
                    }
                });
            }
            for (Thread thread : threads) {
                thread.start();
            }
            for (Thread thread : threads) {
                thread.join();
            }
            db.flush();
            assertEquals(0, failures.get());
            assertEquals(threadCount * writesPerThread, db.loadAllPlayerProfiles().size());
        }
    }

    @Test
    void reopenedDatabaseSeesPersistedRows() {
        UUID owner = UUID.randomUUID();
        var row = personalPin(owner, 7L);
        try (MapDatabase db = new MapDatabase(dbPath())) {
            assertTrue(db.insertPersonalPinIfUnderLimit(row, 50));
        }
        try (MapDatabase db = new MapDatabase(dbPath())) {
            assertEquals(1, db.loadPersonalPins(owner).size());
            assertEquals(row.pinId(), db.loadPersonalPins(owner).get(0).pinId());
        }
    }
}
