package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-251 Slice 1（レーン A1）: ハント残滓の日キー・付与判定・冪等・保留永続化と B222-D016 判定。 */
class HuntResidueSliceTest {
    private static final Logger LOGGER = Logger.getLogger(HuntResidueSliceTest.class.getName());

    private static BossResidueCatalog.Residue residue(String bossId) {
        return BossResidueCatalog.byBossId(bossId).orElseThrow();
    }

    // 1. dayKey: Asia/Tokyo 02:00 境界
    @Test
    void dayKeyUsesTokyoTwoAmBoundary() {
        assertEquals(
                "2026-12-14",
                HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 12, 15, 1, 59, 59, 999_000_000)));
        assertEquals(
                "2026-12-15", HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 12, 15, 2, 0, 0)));
        assertEquals(
                "2026-12-14", HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 12, 15, 0, 0, 0)));
        assertEquals(
                "2026-12-15", HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 12, 15, 23, 59, 59)));
    }

    @Test
    void dayKeyCrossesMonthLeapAndYear() {
        assertEquals(
                "2026-02-28", HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 3, 1, 1, 0)));
        assertEquals(
                "2026-03-01", HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 3, 1, 2, 0)));
        assertEquals(
                "2024-02-29", HuntResidueDayKey.dayKey(LocalDateTime.of(2024, 3, 1, 1, 0)));
        assertEquals(
                "2025-12-31", HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 1, 1, 1, 59, 59)));
        assertEquals(
                "2026-01-01", HuntResidueDayKey.dayKey(LocalDateTime.of(2026, 1, 1, 2, 0, 0)));
    }

    @Test
    void dayKeyInstantMatchesTokyoBoundary() {
        // 2026-12-14T17:00:00Z = 2026-12-15 02:00 JST
        assertEquals("2026-12-15", HuntResidueDayKey.dayKey(Instant.parse("2026-12-14T17:00:00Z")));
        // 2026-12-14T16:59:59.999Z = 2026-12-15 01:59:59.999 JST
        assertEquals(
                "2026-12-14", HuntResidueDayKey.dayKey(Instant.parse("2026-12-14T16:59:59.999Z")));
    }

    // 2. 付与判定: 初回確定 / 2回目以降25%
    @Test
    void firstGrantIsGuaranteedAndLaterGrantsUse25PercentRoll() {
        BossResidueCatalog.Residue nikillum = residue("nikillum");
        assertEquals(1, HuntResidueGrantPlanner.grantCount(nikillum, 0, false, 99));
        assertEquals(1, HuntResidueGrantPlanner.grantCount(nikillum, 0, false, 0));
        assertEquals(1, HuntResidueGrantPlanner.grantCount(nikillum, 1, false, 0));
        assertEquals(1, HuntResidueGrantPlanner.grantCount(nikillum, 1, false, 24));
        assertEquals(0, HuntResidueGrantPlanner.grantCount(nikillum, 1, false, 25));
        assertEquals(0, HuntResidueGrantPlanner.grantCount(nikillum, 1, false, 99));
        assertEquals(1, HuntResidueGrantPlanner.grantCount(nikillum, 2, false, 10));
        // カタログ正本側の境界も固定する。
        assertTrue(BossResidueCatalog.extraGrantOnRoll(nikillum, 0));
        assertTrue(BossResidueCatalog.extraGrantOnRoll(nikillum, 24));
        assertFalse(BossResidueCatalog.extraGrantOnRoll(nikillum, 25));
        assertFalse(BossResidueCatalog.extraGrantOnRoll(nikillum, 99));
    }

    // 3. 上限（ashvald は2、他は3）
    @Test
    void dailyCapStopsGrants() {
        BossResidueCatalog.Residue nikillum = residue("nikillum");
        BossResidueCatalog.Residue ashvald = residue("ashvald");
        assertEquals(3, BossResidueCatalog.remainingToday(nikillum, 0));
        assertEquals(0, BossResidueCatalog.remainingToday(nikillum, 3));
        assertEquals(2, BossResidueCatalog.remainingToday(ashvald, 0));
        assertEquals(0, BossResidueCatalog.remainingToday(ashvald, 2));

        assertEquals(0, HuntResidueGrantPlanner.grantCount(nikillum, 3, false, 0));
        assertEquals(0, HuntResidueGrantPlanner.grantCount(nikillum, 3, true, 0));
        assertEquals(0, HuntResidueGrantPlanner.grantCount(ashvald, 2, false, 0));
        assertEquals(0, HuntResidueGrantPlanner.grantCount(ashvald, 2, true, 0));
        assertEquals(1, HuntResidueGrantPlanner.grantCount(ashvald, 1, false, 0));
    }

    // 5. MVP +1 が上限を超えない
    @Test
    void mvpBonusDoesNotExceedDailyCap() {
        BossResidueCatalog.Residue nikillum = residue("nikillum");
        BossResidueCatalog.Residue ashvald = residue("ashvald");
        assertEquals(2, HuntResidueGrantPlanner.grantCount(nikillum, 0, true, 99));
        assertEquals(2, HuntResidueGrantPlanner.grantCount(ashvald, 0, true, 99));
        assertEquals(1, HuntResidueGrantPlanner.grantCount(ashvald, 1, true, 0));
        assertEquals(1, HuntResidueGrantPlanner.grantCount(nikillum, 2, true, 0));
        // 抽選外れでも MVP +1 は入る（ただし上限内）。2回目: base0 + mvp1。
        assertEquals(1, HuntResidueGrantPlanner.grantCount(nikillum, 1, true, 99));
    }

    // 6. 5ハントIDすべて対象 / 未知IDは no-op
    @Test
    void allFiveHuntBossesAreResidueTargetsAndUnknownIsNoop() {
        List<String> huntIds =
                BossResidueCatalog.hunt().stream().map(BossResidueCatalog.Residue::bossId).toList();
        assertEquals(
                List.of("nikillum", "chogath", "ignis_rex", "glacies_mech", "ashvald"), huntIds);
        for (String bossId : huntIds) {
            assertTrue(HuntResidueGrantPlanner.isHuntResidueBoss(bossId), bossId);
            assertEquals(1, HuntResidueGrantPlanner.grantCountForBossId(bossId, 0, false, 99), bossId);
        }
        assertEquals(0, HuntResidueGrantPlanner.grantCountForBossId("unknown_boss", 0, false, 0));
        assertEquals(0, HuntResidueGrantPlanner.grantCountForBossId("iron_warden", 0, false, 0));
        assertEquals(0, HuntResidueGrantPlanner.grantCountForBossId(null, 0, false, 0));
        assertEquals(0, HuntResidueGrantPlanner.grantCountForBossId("  ", 0, true, 0));
        assertFalse(HuntResidueGrantPlanner.isHuntResidueBoss("void_sovereign"));
    }

    @Test
    void materialMappingIsFixedForHuntResidues() {
        assertEquals(Material.IRON_INGOT, HuntResidueItems.materialFor("nikillum").orElseThrow());
        assertEquals(Material.AMETHYST_SHARD, HuntResidueItems.materialFor("chogath").orElseThrow());
        assertEquals(Material.BLAZE_POWDER, HuntResidueItems.materialFor("ignis_rex").orElseThrow());
        assertEquals(Material.BLUE_ICE, HuntResidueItems.materialFor("glacies_mech").orElseThrow());
        assertEquals(
                Material.NETHERITE_SCRAP, HuntResidueItems.materialFor("ashvald").orElseThrow());
        assertTrue(HuntResidueItems.materialFor("unknown").isEmpty());
        assertEquals(
                BossResidueCatalog.PDC_NAMESPACE,
                HuntResidueItems.key(BossResidueCatalog.PDC_BOSS_ID).getNamespace());
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
    }

    // B222-D016: 未解決は報酬なし中断、撃破精算は死亡確認済みのみ
    @Test
    void bossTickActionAbortsWithoutRewardWhenBossUnresolved() {
        assertEquals(
                HuntService.BossTickAction.ABORT_NO_REWARD,
                HuntService.bossTickAction(false, false));
        assertEquals(
                HuntService.BossTickAction.ABORT_NO_REWARD,
                HuntService.bossTickAction(false, true));
        assertEquals(
                HuntService.BossTickAction.SETTLE_DEFEAT, HuntService.bossTickAction(true, true));
        assertEquals(
                HuntService.BossTickAction.CONTINUE, HuntService.bossTickAction(true, false));
    }

    // 4. 冪等: 同一 encounter × player の二重付与なし / 日跨ぎで granted リセット
    @Test
    void storeAwardIsIdempotentPerEncounterAndPlayer(@TempDir Path dir) {
        HuntResidueStore store = new HuntResidueStore(dir.resolve("hunt-residue.yml"), LOGGER);
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertTrue(store.markAwarded(player, "enc-1234", "2026-12-14"));
        assertFalse(store.markAwarded(player, "enc-1234", "2026-12-14"));
        assertTrue(store.hasAwarded(player, "enc-1234"));
        assertFalse(store.hasAwarded(player, "enc-9999"));
        assertTrue(store.markAwarded(other, "enc-1234", "2026-12-14"));

        store.addGranted(player, "nikillum", "2026-12-14", 3);
        assertEquals(3, store.grantedToday(player, "nikillum", "2026-12-14"));
        assertEquals(0, store.grantedToday(player, "nikillum", "2026-12-15"));
        // 翌日（前日バケット）は冪等キーが保持される（再送で再抽選させない）。
        assertTrue(store.hasAwarded(player, "enc-1234"));
    }

    // 7. 保留リストの永続化ラウンドトリップ（YAML文字列化→復元、ファイル再読込）
    @Test
    void pendingAndGrantedSurviveYamlRoundTrip(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID player = UUID.randomUUID();
        store.addPending(player, "base64-one");
        store.addPending(player, "base64-two");
        store.addGranted(player, "ashvald", "2026-12-15", 2);
        assertTrue(store.markAwarded(player, "enc-7777", "2026-12-15"));
        assertTrue(store.save());

        // YAML文字列として復元できること。
        YamlConfiguration parsed = new YamlConfiguration();
        parsed.loadFromString(store.toYamlString());
        assertEquals(
                List.of("base64-one", "base64-two"),
                parsed.getStringList("players." + player + ".pending"));
        assertEquals(2, parsed.getInt("players." + player + ".granted.ashvald"));
        assertEquals(
                List.of("enc-7777"),
                parsed.getStringList("players." + player + ".awarded.2026-12-15"));

        // ファイルから再構築しても復元されること。
        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertEquals(List.of("base64-one", "base64-two"), reloaded.pendingEncoded(player));
        assertEquals(2, reloaded.grantedToday(player, "ashvald", "2026-12-15"));
        assertTrue(reloaded.hasAwarded(player, "enc-7777"));

        reloaded.replacePending(player, List.of("base64-two"));
        assertTrue(reloaded.save());
        HuntResidueStore again = new HuntResidueStore(file, LOGGER);
        assertEquals(List.of("base64-two"), again.pendingEncoded(player));
    }

    @Test
    void corruptStoreFileIsBackedUpNotOverwrittenSilently(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("hunt-residue.yml");
        Files.writeString(file, "players:\n\t- tab-indented-corrupt\n");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID player = UUID.randomUUID();
        assertEquals(List.of(), store.pendingEncoded(player));
        boolean backupExists =
                Files.list(dir).anyMatch(p -> p.getFileName().toString().contains(".corrupt-"));
        assertTrue(backupExists, "破損ファイルの退避が見つからない");
        // 退避後は空から保存できる。
        store.addPending(player, "after-corrupt");
        assertTrue(store.save());
        assertEquals(
                List.of("after-corrupt"), new HuntResidueStore(file, LOGGER).pendingEncoded(player));
    }

    // B-251 追修正: File コンストラクタは dataFolder ディレクトリを受け取り
    // <dir>/hunt-residue.yml へ保存する（hunt-residue.yml/hunt-residue.yml の二重ネスト禁止）。
    @Test
    void fileConstructorSavesUnderDataFolderWithoutNesting(@TempDir Path dir) {
        File dataFolder = dir.toFile();
        HuntResidueStore store = new HuntResidueStore(dataFolder, LOGGER);
        UUID player = UUID.randomUUID();
        store.addPending(player, "file-ctor-token");
        assertTrue(store.save());

        Path expected = dir.resolve(HuntResidueStore.FILE_NAME);
        assertEquals(expected, store.file());
        assertTrue(Files.isRegularFile(expected), "保存先は通常ファイルであること");
        assertFalse(Files.isDirectory(expected), "hunt-residue.yml がディレクトリ化しないこと");
        assertFalse(
                Files.exists(expected.resolve(HuntResidueStore.FILE_NAME)),
                "hunt-residue.yml/hunt-residue.yml の二重ネストが作られないこと");

        HuntResidueStore reloaded = new HuntResidueStore(dataFolder, LOGGER);
        assertEquals(List.of("file-ctor-token"), reloaded.pendingEncoded(player));
    }

    // B-251 パトロール P2: 旧レイアウト（hunt-residue.yml ディレクトリ＋内部ファイル）が
    // 正規パスへ移行され、pending/granted/awarded が保持されること。
    @Test
    void legacyNestedDirectoryLayoutIsMigratedToProperFile(@TempDir Path dir) throws Exception {
        Path legacyDir = dir.resolve(HuntResidueStore.FILE_NAME);
        Files.createDirectories(legacyDir);
        UUID player = UUID.randomUUID();
        String innerYaml =
                "version: 1\n"
                        + "players:\n"
                        + "  \""
                        + player
                        + "\":\n"
                        + "    day: \"2026-12-15\"\n"
                        + "    granted:\n"
                        + "      nikillum: 2\n"
                        + "    awarded:\n"
                        + "      \"2026-12-15\":\n"
                        + "        - \"enc-legacy\"\n"
                        + "    pending:\n"
                        + "      - \"legacy-token\"\n";
        Files.writeString(legacyDir.resolve(HuntResidueStore.FILE_NAME), innerYaml);

        HuntResidueStore store = new HuntResidueStore(dir.toFile(), LOGGER);

        assertTrue(Files.isRegularFile(legacyDir), "正規パスが通常ファイルになること");
        assertEquals(List.of("legacy-token"), store.pendingEncoded(player));
        assertEquals(2, store.grantedToday(player, "nikillum", "2026-12-15"));
        assertTrue(store.hasAwarded(player, "enc-legacy"));
        try (var stream = Files.list(dir)) {
            assertTrue(
                    stream.noneMatch(p -> p.getFileName().toString().contains(".legacy-dir-")),
                    "移行後、退避ディレクトリが残らないこと");
        }
        // 移行後は保存も成功し、再ロードでも読める。
        store.addPending(player, "after-migration");
        assertTrue(store.save());
        HuntResidueStore reloaded = new HuntResidueStore(legacyDir, LOGGER);
        assertEquals(List.of("legacy-token", "after-migration"), reloaded.pendingEncoded(player));
        assertEquals(2, reloaded.grantedToday(player, "nikillum", "2026-12-15"));
    }

    // B-251 パトロール P2: 移行できない旧レイアウトは原本を保持し、書込を拒否すること（例外なし）。
    @Test
    void unmigratableLegacyDirectoryIsPreservedAndWritesDisabled(@TempDir Path dir) throws Exception {
        // ケース1: ディレクトリ内にファイルがない。
        Path emptyCase = dir.resolve("empty-case");
        Path emptyLegacyDir = emptyCase.resolve(HuntResidueStore.FILE_NAME);
        Files.createDirectories(emptyLegacyDir);

        HuntResidueStore emptyStore = new HuntResidueStore(emptyCase.toFile(), LOGGER);
        assertTrue(Files.isDirectory(emptyLegacyDir), "元のディレクトリが維持されること");
        emptyStore.addPending(UUID.randomUUID(), "must-not-save");
        assertFalse(emptyStore.save(), "移行不可時は保存を拒否すること");
        assertFalse(emptyStore.flush(), "移行不可時は flush も拒否すること");
        assertTrue(Files.isDirectory(emptyLegacyDir), "保存拒否後もディレクトリが残ること");

        // ケース2: 内部ファイルに加えて他ファイルが混在する。
        Path mixedCase = dir.resolve("mixed-case");
        Path mixedLegacyDir = mixedCase.resolve(HuntResidueStore.FILE_NAME);
        Files.createDirectories(mixedLegacyDir);
        Files.writeString(mixedLegacyDir.resolve(HuntResidueStore.FILE_NAME), "version: 1\n");
        Files.writeString(mixedLegacyDir.resolve("other.txt"), "keep-me");

        HuntResidueStore mixedStore = new HuntResidueStore(mixedCase.toFile(), LOGGER);
        assertTrue(Files.isDirectory(mixedLegacyDir), "混在時は元のディレクトリが維持されること");
        assertEquals("keep-me", Files.readString(mixedLegacyDir.resolve("other.txt")));
        assertEquals(
                "version: 1\n",
                Files.readString(mixedLegacyDir.resolve(HuntResidueStore.FILE_NAME)));
        mixedStore.addPending(UUID.randomUUID(), "must-not-save");
        assertFalse(mixedStore.save(), "移行不可時は保存を拒否すること");
    }
}
