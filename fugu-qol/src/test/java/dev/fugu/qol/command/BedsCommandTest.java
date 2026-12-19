package dev.fugu.qol.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.store.PlayerBedStore;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BedsCommandTest {

    @TempDir Path tempDir;

    private QolDatabase db;
    private PlayerBedStore bedStore;
    private final UUID playerUuid = UUID.randomUUID();
    private static final String WORLD_UUID = "00000000-0000-0000-0000-0000000000aa";

    @BeforeEach
    void openDb() throws Exception {
        db = new QolDatabase(tempDir.resolve("qol-beds-cmd.db"));
        db.open();
        bedStore = new PlayerBedStore(db);
    }

    @AfterEach
    void closeDb() {
        if (db != null) {
            db.onDisable(false);
        }
    }

    @Test
    void parseIndexBounds() {
        assertEquals(1, BedsCommand.parseIndex("1"));
        assertEquals(5, BedsCommand.parseIndex("5"));
        assertEquals(-1, BedsCommand.parseIndex("0"));
        assertEquals(-1, BedsCommand.parseIndex("6"));
        assertEquals(-1, BedsCommand.parseIndex("abc"));
        assertEquals(-1, BedsCommand.parseIndex(""));
        assertEquals(-1, BedsCommand.parseIndex(null));
    }

    @Test
    void listShowsNewestFirstWithWorldAndCoords() throws Exception {
        bedStore.recordBed(playerUuid, WORLD_UUID, 10, 64, 20, 1_000L).get(5, TimeUnit.SECONDS);
        bedStore.recordBed(playerUuid, WORLD_UUID, 30, 65, 40, 2_000L).get(5, TimeUnit.SECONDS);

        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        new BedsCommand(bedStore, null).onCommand(fake.asPlayer(), null, "beds", new String[] {"list"});
        assertTrue(fake.awaitMessage("登録済みベッド", 5_000L), fake.joined());
        String joined = fake.joined();
        // Newest (30,65,40) must be index [1], older (10,64,20) index [2].
        assertTrue(joined.contains("[1]"), joined);
        assertTrue(joined.contains("30,65,40"), joined);
        assertTrue(joined.contains("[2]"), joined);
        assertTrue(joined.contains("10,64,20"), joined);
        assertTrue(joined.indexOf("30,65,40") < joined.indexOf("10,64,20"), joined);
    }

    @Test
    void removeDeletesDisplayedIndex() throws Exception {
        bedStore.recordBed(playerUuid, WORLD_UUID, 10, 64, 20, 1_000L).get(5, TimeUnit.SECONDS);
        bedStore.recordBed(playerUuid, WORLD_UUID, 30, 65, 40, 2_000L).get(5, TimeUnit.SECONDS);

        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        new BedsCommand(bedStore, null).onCommand(fake.asPlayer(), null, "beds", new String[] {"remove", "2"});
        assertTrue(fake.awaitMessage("を削除しました", 5_000L), fake.joined());

        var rows = bedStore.listBeds(playerUuid).get(5, TimeUnit.SECONDS);
        assertEquals(1, rows.size());
        assertEquals(30, rows.getFirst().x());
    }

    @Test
    void clearRequiresConfirmThenDeletesAll() throws Exception {
        bedStore.recordBed(playerUuid, WORLD_UUID, 10, 64, 20, 1_000L).get(5, TimeUnit.SECONDS);
        bedStore.recordBed(playerUuid, WORLD_UUID, 30, 65, 40, 2_000L).get(5, TimeUnit.SECONDS);

        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        BedsCommand cmd = new BedsCommand(bedStore, null);
        cmd.onCommand(fake.asPlayer(), null, "beds", new String[] {"clear"});
        assertTrue(fake.awaitMessage("clear confirm", 5_000L), fake.joined());
        // First invocation must not delete anything.
        assertEquals(2, bedStore.listBeds(playerUuid).get(5, TimeUnit.SECONDS).size());

        fake.messages.clear();
        cmd.onCommand(fake.asPlayer(), null, "beds", new String[] {"clear", "confirm"});
        assertTrue(fake.awaitMessage("2 件を削除しました", 5_000L), fake.joined());
        assertTrue(bedStore.listBeds(playerUuid).get(5, TimeUnit.SECONDS).isEmpty());
    }

    @Test
    void consoleSenderRejected() {
        var console = new FakeSenders.FakeConsole();
        new BedsCommand(bedStore, null).onCommand(console.asConsole(), null, "beds", new String[] {"list"});
        assertTrue(console.joined().contains("プレイヤーのみ"), console.joined());
    }

    @Test
    void tabCompletionOffersSubcommandsAndIndices() {
        var player = new FakeSenders.FakePlayer(playerUuid, false, Set.of()).asPlayer();
        BedsCommand cmd = new BedsCommand(bedStore, null);
        var root = cmd.onTabComplete(player, null, "beds", new String[] {""});
        assertTrue(root.contains("list") && root.contains("remove") && root.contains("clear"), root.toString());
        var indices = cmd.onTabComplete(player, null, "beds", new String[] {"remove", ""});
        assertEquals(java.util.List.of("1", "2", "3", "4", "5"), indices);
        assertFalse(
                cmd.onTabComplete(player, null, "beds", new String[] {"remove", "9"}).stream()
                        .anyMatch("9"::equals));
    }
}
