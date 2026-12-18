package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-251 レイド残滓付与（{@code B-251 §3.2.1}）の単体テスト。配送は偽メールボックスゲートウェイで検証する。 */
final class RaidResidueGrantTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000701");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000702");
    private static final UUID P3 = UUID.fromString("00000000-0000-0000-0000-000000000703");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    /** Core の冪等コミットを模した偽ゲートウェイ（同一キーは1回だけコミット）。 */
    private static final class FakeMailbox implements RaidMailboxFallback.MailGateway {
        RaidMailboxFallback.DeliveryOutcome mode = RaidMailboxFallback.DeliveryOutcome.DELIVERED;
        final List<String> calls = new ArrayList<>();
        final Map<String, String> commitsByKey = new HashMap<>();

        @Override
        public RaidMailboxFallback.DeliveryOutcome send(
                UUID playerId, String idempotencyKey, String itemB64, int count) {
            calls.add(idempotencyKey);
            if (mode == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
                commitsByKey.putIfAbsent(idempotencyKey, itemB64);
            }
            return mode;
        }

        // テスト用フェイク ItemStack の serializeAsBytes は "TYPE:amount" 形式（meta/PDCは含まない）。
        // PDC等の内容検証はファクトリ側テストで行い、ここでは配送された素材種別までを確認する。
        String decodedText(String mailKey) {
            String b64 = commitsByKey.get(mailKey);
            assertNotNull(b64, "コミット済みメールキー: " + mailKey);
            return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
        }
    }

    private static RaidResidueService newService(Path file, FakeMailbox fake, RaidResidueStore[] storeOut) {
        RaidResidueStore store =
                new RaidResidueStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        if (storeOut != null) {
            storeOut[0] = store;
        }
        RaidMailboxFallback mailbox =
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), fake);
        return new RaidResidueService(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), store, mailbox);
    }

    // 1. 参加者全員 1 個（メールボックス）・表示MVP（全カテゴリ）+1（表示と付与対象が一致）
    @Test
    void extractedParticipantsGetOneAndDisplayedMvpsGetExtra(@TempDir Path tempDir) {
        assertEquals(
                List.of(RaidResidueRules.GrantKind.BASE),
                RaidResidueRules.grantsFor(RaidParticipantState.EXTRACTED, false));
        assertEquals(
                List.of(RaidResidueRules.GrantKind.BASE, RaidResidueRules.GrantKind.MVP),
                RaidResidueRules.grantsFor(RaidParticipantState.EXTRACTED, true));

        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            FakeMailbox fake = new FakeMailbox();
            RaidResidueService service = newService(tempDir.resolve("raid-residue.yml"), fake, null);

            List<String> messages = new ArrayList<>();
            Player p1 = mockPlayer(P1, "Alpha", new ArrayList<>(), false, messages);
            Player p2 = mockPlayer(P2, "Bravo", new ArrayList<>(), false, messages);
            Player p3 = mockPlayer(P3, "Charlie", new ArrayList<>(), false, messages);
            installPlayerServer(Map.of(P1, p1, P2, p2, P3, p3));

            String runId = "R-mvp-1";
            assertTrue(service.grantBaseOnExtracted(p1, runId, RaidTier.TIER_2, RaidParticipantState.EXTRACTED));
            assertTrue(service.grantBaseOnExtracted(p2, runId, RaidTier.TIER_2, RaidParticipantState.EXTRACTED));
            assertTrue(service.grantBaseOnExtracted(p3, runId, RaidTier.TIER_2, RaidParticipantState.EXTRACTED));
            assertEquals(3, fake.commitsByKey.size(), "基本分は参加者全員へメールボックス配送");
            String baseKeyP1 =
                    RaidResidueRules.mailKey(runId, P1, "lich_bone_residue", RaidResidueRules.GrantKind.BASE);
            assertEquals("BONE:1", fake.decodedText(baseKeyP1));

            // 表示MVPはカテゴリ毎に別人物: ダメージ P1 / お宝 P2 / 救助 P3
            RaidMvpTracker tracker = new RaidMvpTracker();
            tracker.recordDamage(P1, "Alpha", 900.0);
            tracker.recordDamage(P2, "Bravo", 100.0);
            tracker.recordDamage(P3, "Charlie", 200.0);
            tracker.recordExtractedCoins(P1, "Alpha", 42_000L);
            tracker.recordExtractedCoins(P2, "Bravo", 95_000L);
            tracker.recordExtractedCoins(P3, "Charlie", 1_000L);
            tracker.recordRevive(P1, "Alpha");
            tracker.recordRevive(P3, "Charlie");
            tracker.recordRevive(P3, "Charlie");
            tracker.recordRevive(P3, "Charlie");

            RaidMvpTracker.MvpSummary summary = tracker.summarize();
            assertEquals(P1, summary.damageMvp().playerId());
            assertEquals(P2, summary.lootMvp().playerId());
            assertEquals(P3, summary.rescueMvp().playerId());
            List<String> lines = tracker.formatSummaryLines(RaidTier.TIER_2, runId);
            assertTrue(lines.get(1).contains("Alpha"), lines.get(1));
            assertTrue(lines.get(2).contains("Bravo"), lines.get(2));
            assertTrue(lines.get(3).contains("Charlie"), lines.get(3));
            assertEquals(List.of(P1, P2, P3), tracker.displayedMvpPlayerIds());
            assertEquals(tracker.displayedMvpPlayerIds(), RaidResidueRules.displayedMvpIds(summary));

            Map<UUID, RaidParticipantState> states =
                    Map.of(
                            P1, RaidParticipantState.EXTRACTED,
                            P2, RaidParticipantState.EXTRACTED,
                            P3, RaidParticipantState.EXTRACTED);
            List<UUID> recipients = RaidResidueRules.bonusRecipients(summary, states::get);
            assertEquals(List.of(P1, P2, P3), recipients);
            for (UUID mvpId : recipients) {
                assertTrue(service.grantMvpBonus(runId, RaidTier.TIER_2, mvpId, true));
            }
            assertEquals(6, fake.commitsByKey.size(), "基本3 + MVP特典3（表示MVP全員）");
            assertEquals(
                    "BONE:1",
                    fake.decodedText(
                            RaidResidueRules.mailKey(
                                    runId, P2, "lich_bone_residue", RaidResidueRules.GrantKind.MVP)));

            // 未抽出の表示MVPには付与しない
            int callsBefore = fake.calls.size();
            assertFalse(service.grantMvpBonus("R-mvp-2", RaidTier.TIER_2, P1, false));
            assertEquals(callsBefore, fake.calls.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 表示MVPが複数カテゴリで同一人物でも特典は1回のみ（重複加算なし）
    @Test
    void displayedMvpDedupesSamePlayerAcrossCategories(@TempDir Path tempDir) {
        RaidMvpTracker tracker = new RaidMvpTracker();
        tracker.recordDamage(P1, "Alpha", 900.0);
        tracker.recordDamage(P2, "Bravo", 100.0);
        tracker.recordExtractedCoins(P1, "Alpha", 50_000L);
        tracker.recordExtractedCoins(P2, "Bravo", 1_000L);
        tracker.recordRevive(P1, "Alpha");
        tracker.recordRevive(P1, "Alpha");
        tracker.recordRevive(P2, "Bravo");

        RaidMvpTracker.MvpSummary summary = tracker.summarize();
        assertEquals(P1, summary.damageMvp().playerId());
        assertEquals(P1, summary.lootMvp().playerId());
        assertEquals(P1, summary.rescueMvp().playerId());
        assertEquals(List.of(P1), tracker.displayedMvpPlayerIds(), "3カテゴリ同一人物は1件にまとまる");
        assertEquals(List.of(P1), RaidResidueRules.displayedMvpIds(summary));

        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            FakeMailbox fake = new FakeMailbox();
            RaidResidueService service = newService(tempDir.resolve("raid-residue.yml"), fake, null);
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, new ArrayList<>());
            installPlayerServer(Map.of(P1, player));

            String runId = "R-mvp-dedup";
            assertTrue(
                    service.grantBaseOnExtracted(player, runId, RaidTier.TIER_1, RaidParticipantState.EXTRACTED));
            for (UUID mvpId : RaidResidueRules.bonusRecipients(
                    summary, id -> RaidParticipantState.EXTRACTED)) {
                assertTrue(service.grantMvpBonus(runId, RaidTier.TIER_1, mvpId, true));
            }
            assertEquals(2, fake.commitsByKey.size(), "基本1 + 特典1（カテゴリ重複でも加算しない）");
            int callsBefore = fake.calls.size();
            assertFalse(service.grantMvpBonus(runId, RaidTier.TIER_1, P1, true), "冪等キーで再呼び出しを無効化");
            assertEquals(callsBefore, fake.calls.size());
            assertEquals(2, fake.commitsByKey.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // P2-7: 参加者状態→付与対象の純関数（未抽出MVPは除外・順序維持・null安全）＋ P2-2 ティア既定補完
    @Test
    void bonusRecipientsFiltersByParticipantStateAndTierDefault() {
        RaidMvpTracker tracker = new RaidMvpTracker();
        tracker.recordDamage(P1, "Alpha", 900.0);
        tracker.recordExtractedCoins(P2, "Bravo", 95_000L);
        tracker.recordRevive(P3, "Charlie");
        RaidMvpTracker.MvpSummary summary = tracker.summarize();
        assertEquals(List.of(P1, P2, P3), RaidResidueRules.displayedMvpIds(summary));

        Map<UUID, RaidParticipantState> states =
                Map.of(
                        P1, RaidParticipantState.EXTRACTED,
                        P2, RaidParticipantState.DEAD,
                        P3, RaidParticipantState.EXTRACTED);
        assertEquals(
                List.of(P1, P3),
                RaidResidueRules.bonusRecipients(summary, states::get),
                "死亡した表示MVP（お宝）は除外し表示順を保つ");
        assertTrue(RaidResidueRules.bonusRecipients(null, states::get).isEmpty());
        assertTrue(RaidResidueRules.bonusRecipients(summary, null).isEmpty());
        assertTrue(RaidResidueRules.bonusRecipients(summary, id -> null).isEmpty());

        assertEquals(RaidTier.TIER_1, RaidResidueRules.effectiveTier(null));
        assertEquals(RaidTier.TIER_4, RaidResidueRules.effectiveTier(RaidTier.TIER_4));
    }

    // 2. 失敗/中断/時間切れでは付与 0
    @Test
    void nonExtractedOutcomesGrantNothing(@TempDir Path tempDir) {
        for (RaidParticipantState state :
                List.of(
                        RaidParticipantState.DEAD,
                        RaidParticipantState.TIMED_OUT,
                        RaidParticipantState.LEFT,
                        RaidParticipantState.QUIT,
                        RaidParticipantState.ACTIVE,
                        RaidParticipantState.SETTLING)) {
            assertEquals(List.of(), RaidResidueRules.grantsFor(state, true), state.name());
            assertFalse(RaidResidueRules.grantsBase(state), state.name());
        }

        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            FakeMailbox fake = new FakeMailbox();
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(tempDir.resolve("raid-residue.yml"), fake, storeBox);
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, new ArrayList<>());

            assertFalse(
                    service.grantBaseOnExtracted(player, "R-dead", RaidTier.TIER_1, RaidParticipantState.DEAD));
            assertFalse(
                    service.grantBaseOnExtracted(
                            player, "R-timeout", RaidTier.TIER_1, RaidParticipantState.TIMED_OUT));
            assertFalse(
                    service.grantBaseOnExtracted(player, "R-left", RaidTier.TIER_1, RaidParticipantState.LEFT));
            assertTrue(fake.calls.isEmpty(), "メールボックスへも送らない");
            assertEquals(0, storeBox[0].awardedCount());
            assertTrue(storeBox[0].pendingOf(P1).isEmpty());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 3. 同一 runId × 同一プレイヤーの二重付与なし（冪等・再起動後も・メールボックス同一キーでも）
    @Test
    void sameRunPlayerCannotDoubleGrantEvenAfterReload(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Path file = tempDir.resolve("raid-residue.yml");
            FakeMailbox fake = new FakeMailbox();
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(file, fake, storeBox);
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, new ArrayList<>());

            assertTrue(
                    service.grantBaseOnExtracted(player, "R-idem", RaidTier.TIER_1, RaidParticipantState.EXTRACTED));
            assertFalse(
                    service.grantBaseOnExtracted(player, "R-idem", RaidTier.TIER_1, RaidParticipantState.EXTRACTED),
                    "同一 runId × 同一プレイヤーの二度目は付与しない");
            assertEquals(1, fake.commitsByKey.size());
            assertEquals(1, fake.calls.size());

            String baseKey =
                    RaidResidueRules.awardKey(
                            "R-idem", P1, "warden_iron_residue", RaidResidueRules.GrantKind.BASE);
            String mvpKey =
                    RaidResidueRules.awardKey(
                            "R-idem", P1, "warden_iron_residue", RaidResidueRules.GrantKind.MVP);
            assertTrue(storeBox[0].hasAwarded(baseKey));
            assertFalse(storeBox[0].hasAwarded(mvpKey));

            // 再起動相当: 別インスタンスでロードしても二重付与しない（ローカル冪等キー）
            RaidResidueService service2 = newService(file, fake, storeBox);
            assertTrue(storeBox[0].hasAwarded(baseKey));
            assertFalse(
                    service2.grantBaseOnExtracted(player, "R-idem", RaidTier.TIER_1, RaidParticipantState.EXTRACTED));
            assertEquals(1, fake.calls.size());

            // ローカルキーを失った再起動でも、同一メールボックスキーで再送され二重にならない
            Path lostFile = tempDir.resolve("lost-raid-residue.yml");
            RaidResidueService service3 = newService(lostFile, fake, null);
            assertTrue(
                    service3.grantBaseOnExtracted(player, "R-idem", RaidTier.TIER_1, RaidParticipantState.EXTRACTED));
            assertEquals(2, fake.calls.size(), "再送は試みるが同一キー");
            assertEquals(fake.calls.get(0), fake.calls.get(1));
            assertEquals(1, fake.commitsByKey.size(), "Core側の同一キー冪等で二重配送されない");

            // 別ランなら付与できる
            assertTrue(
                    service2.grantBaseOnExtracted(player, "R-idem-2", RaidTier.TIER_1, RaidParticipantState.EXTRACTED));
            assertEquals(2, fake.commitsByKey.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 4. レイド 4 ボスすべて対象・未知 ID は no-op
    @Test
    void allFourRaidBossesTargetedAndUnknownNoOp(@TempDir Path tempDir) {
        assertEquals("iron_warden", RaidResidueRules.residueForTier(RaidTier.TIER_1).orElseThrow().bossId());
        assertEquals("arch_lich", RaidResidueRules.residueForTier(RaidTier.TIER_2).orElseThrow().bossId());
        assertEquals("forge_titan", RaidResidueRules.residueForTier(RaidTier.TIER_3).orElseThrow().bossId());
        assertEquals("void_sovereign", RaidResidueRules.residueForTier(RaidTier.TIER_4).orElseThrow().bossId());

        assertTrue(RaidResidueRules.residueForBossId("iron_warden").isPresent());
        assertTrue(RaidResidueRules.residueForBossId("unknown_boss").isEmpty());
        assertTrue(RaidResidueRules.residueForBossId("nikillum").isEmpty(), "ハント区分はレイド付与対象外");
        assertTrue(RaidResidueRules.residueForBossId(null).isEmpty());
        assertTrue(RaidResidueRules.residueForTier(null).isEmpty());

        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            FakeMailbox fake = new FakeMailbox();
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(tempDir.resolve("raid-residue.yml"), fake, storeBox);
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, new ArrayList<>());
            assertFalse(service.grantBaseOnExtracted(player, "R-x", null, RaidParticipantState.EXTRACTED));
            assertTrue(fake.calls.isEmpty());
            assertEquals(0, storeBox[0].awardedCount());

            // 4ボスすべてメールボックス経由で1個ずつ届く
            Map<RaidTier, String> expectedResidue =
                    Map.of(
                            RaidTier.TIER_1, "warden_iron_residue",
                            RaidTier.TIER_2, "lich_bone_residue",
                            RaidTier.TIER_3, "titan_core_residue",
                            RaidTier.TIER_4, "sovereign_void_residue");
            for (Map.Entry<RaidTier, String> e : expectedResidue.entrySet()) {
                String runId = "R-" + e.getKey().name();
                assertTrue(
                        service.grantBaseOnExtracted(
                                player, runId, e.getKey(), RaidParticipantState.EXTRACTED),
                        e.getKey().name());
                String bossId =
                        BossResidueCatalog.byResidueId(e.getValue()).orElseThrow().bossId();
                String expectedText =
                        RaidResidueItems.materialForBossId(bossId).orElseThrow().name() + ":1";
                assertEquals(
                        expectedText,
                        fake.decodedText(
                                RaidResidueRules.mailKey(
                                        runId, P1, e.getValue(), RaidResidueRules.GrantKind.BASE)));
            }
            assertEquals(4, fake.commitsByKey.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 5. カタログのレイド 4 件（tier・上限なし・追加抽選なし）＋ PDC 定数
    @Test
    void raidCatalogMatchesPlanTierAndUnlimitedCap() {
        List<BossResidueCatalog.Residue> raid = BossResidueCatalog.raid();
        assertEquals(4, raid.size());
        assertEquals("iron_warden", raid.get(0).bossId());
        assertEquals(1, raid.get(0).tier());
        assertEquals("arch_lich", raid.get(1).bossId());
        assertEquals(2, raid.get(1).tier());
        assertEquals("forge_titan", raid.get(2).bossId());
        assertEquals(3, raid.get(2).tier());
        assertEquals("void_sovereign", raid.get(3).bossId());
        assertEquals(4, raid.get(3).tier());
        for (BossResidueCatalog.Residue residue : raid) {
            assertEquals(BossResidueCatalog.Category.RAID, residue.category());
            assertEquals(0, residue.dailyCap(), residue.bossId() + " は上限なし");
            assertEquals(Integer.MAX_VALUE, BossResidueCatalog.remainingToday(residue, 999));
            assertEquals(0, residue.extraChancePercent());
        }
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        assertEquals("residue_boss", BossResidueCatalog.PDC_BOSS_ID);
        assertEquals("residue_id", BossResidueCatalog.PDC_RESIDUE_ID);
        assertEquals("residue_tier", BossResidueCatalog.PDC_TIER);
        assertEquals("boss_only", BossResidueCatalog.PDC_BOSS_ONLY);
        // メールボックス冪等キーの形式固定
        assertEquals(
                "raid-residue-mail:R-9:" + P1 + ":warden_iron_residue:mvp",
                RaidResidueRules.mailKey("R-9", P1, "warden_iron_residue", RaidResidueRules.GrantKind.MVP));
    }

    // アイテム仕様: Material 固定・表示名・Lore・PDC・戦利品タグなし
    @Test
    void factoryCreatesTaggedResidueWithPlannedMaterialLoreAndPdc() {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Map<String, Material> expectedMaterials =
                    Map.of(
                            "iron_warden", Material.NETHERITE_INGOT,
                            "arch_lich", Material.BONE,
                            "forge_titan", Material.MAGMA_CREAM,
                            "void_sovereign", Material.ENDER_EYE);
            for (BossResidueCatalog.Residue residue : BossResidueCatalog.raid()) {
                ItemStack stack = RaidResidueItems.createResidue(residue);
                assertEquals(1, stack.getAmount());
                assertEquals(expectedMaterials.get(residue.bossId()), stack.getType(), residue.bossId());
                assertTrue(RaidResidueItems.isResidue(stack));
                assertEquals(residue.bossId(), RaidResidueItems.readBossId(stack));
                assertEquals(residue.residueId(), RaidResidueItems.readResidueId(stack));
                assertEquals(residue.tier(), RaidResidueItems.readTier(stack));
                assertFalse(RaidLootTag.isRaidLoot(stack), "帰還後の所持品のため戦利品タグは付けない");
                assertFalse(RaidLootTag.isCurrentRunLoot(stack, "R-any-run"));

                var meta = stack.getItemMeta();
                assertNotNull(meta);
                assertEquals(
                        residue.displayName(),
                        PlainTextComponentSerializer.plainText().serialize(meta.displayName()));
                List<String> lore =
                        meta.lore().stream()
                                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                                .toList();
                assertEquals(
                        List.of("ボス残滓 — 生活職の加工素材（B-251）", "取引不可・売却不可"), lore);
                var pdc = meta.getPersistentDataContainer();
                assertEquals(
                        (byte) 1, (byte) pdc.get(RaidResidueItems.BOSS_ONLY_KEY, PersistentDataType.BYTE));
                assertFalse(pdc.has(RaidLootTag.RAID_LOOT_KEY, PersistentDataType.BYTE));
                assertFalse(pdc.has(RaidLootTag.RAID_RUN_ID_KEY, PersistentDataType.STRING));
            }
            assertFalse(RaidResidueItems.isResidue(new ItemStack(Material.BONE)));
            assertTrue(RaidResidueItems.materialForBossId("unknown").isEmpty());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 6. メールボックス不可時は保存先行で保留→再ログインで同一キー再配送（1個だけ）
    @Test
    void mailboxUnavailableFallsBackToPersistedPendingThenRedeliversOnce(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Path file = tempDir.resolve("raid-residue.yml");
            FakeMailbox fake = new FakeMailbox();
            fake.mode = RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(file, fake, storeBox);
            List<String> messages = new ArrayList<>();
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, messages);

            assertTrue(
                    service.grantBaseOnExtracted(player, "R-pending", RaidTier.TIER_3, RaidParticipantState.EXTRACTED),
                    "保留の永続化に成功した場合は受理扱い");
            assertEquals(0, fake.commitsByKey.size());
            String mailKey =
                    RaidResidueRules.mailKey(
                            "R-pending", P1, "titan_core_residue", RaidResidueRules.GrantKind.BASE);
            assertEquals(List.of("titan_core_residue|" + mailKey), storeBox[0].pendingOf(P1));
            assertTrue(
                    messages.stream().anyMatch(m -> m.contains("保留")),
                    "保存確定後にのみ保留を通知する: " + messages);

            // 再起動相当でも保留トークンが残る
            RaidResidueService service2 = newService(file, fake, storeBox);
            assertEquals(List.of("titan_core_residue|" + mailKey), storeBox[0].pendingOf(P1));

            // メールボックス復旧までは再配送できない（保留維持・消失しない）
            assertEquals(0, service2.deliverPending(player));
            assertEquals(List.of("titan_core_residue|" + mailKey), storeBox[0].pendingOf(P1));

            // 復旧後は同一キーで1個だけ届き、保留が消える
            fake.mode = RaidMailboxFallback.DeliveryOutcome.DELIVERED;
            assertEquals(1, service2.deliverPending(player));
            assertEquals(1, fake.commitsByKey.size());
            assertEquals("MAGMA_CREAM:1", fake.decodedText(mailKey));
            assertTrue(storeBox[0].pendingOf(P1).isEmpty());
            assertEquals(0, service2.deliverPending(player), "二度目は配布しない");
            assertEquals(1, fake.commitsByKey.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 保存失敗時は成功通知しない（保留フォールバックでも）
    @Test
    void pendingSaveFailureDoesNotNotifySuccess(@TempDir Path tempDir) throws Exception {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Path blocker = tempDir.resolve("blocker");
            Files.writeString(blocker, "not-a-directory", StandardCharsets.UTF_8);
            Path impossibleFile = blocker.resolve("raid-residue.yml");
            FakeMailbox fake = new FakeMailbox();
            fake.mode = RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
            RaidResidueService service = newService(impossibleFile, fake, null);
            List<String> messages = new ArrayList<>();
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, messages);

            assertFalse(
                    service.grantBaseOnExtracted(player, "R-nosave", RaidTier.TIER_1, RaidParticipantState.EXTRACTED),
                    "保存できない場合は成功扱いにしない");
            assertTrue(messages.isEmpty(), "成功・保留の通知を送らない: " + messages);
            assertEquals(0, fake.commitsByKey.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 旧形式の素の residueId 保留はインベントリ直接配布へフォールバックする
    @Test
    void legacyPlainPendingTokenDeliversDirectlyToInventory(@TempDir Path tempDir) throws Exception {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            FakeMailbox fake = new FakeMailbox();
            fake.mode = RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(tempDir.resolve("raid-residue.yml"), fake, storeBox);
            storeBox[0].addPending(P1, "lich_bone_residue");
            assertTrue(storeBox[0].save());

            List<ItemStack> captured = new ArrayList<>();
            Player player = mockPlayer(P1, "Alpha", captured, false, new ArrayList<>());
            assertEquals(1, service.deliverPending(player));
            assertEquals(1, captured.size());
            assertEquals(Material.BONE, captured.get(0).getType());
            assertEquals("lich_bone_residue", RaidResidueItems.readResidueId(captured.get(0)));
            assertTrue(storeBox[0].pendingOf(P1).isEmpty());
            assertTrue(fake.calls.isEmpty(), "旧形式はメールボックスを経由しない");
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // B-251 パトロール: 保留保存失敗時は award キーと pending を巻き戻し、回復後に再試行できること
    @Test
    void fallbackSaveFailureRollsBackAwardAndPendingThenRetrySucceedsOnce(@TempDir Path tempDir)
            throws Exception {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Path blocker = tempDir.resolve("blocker");
            Files.writeString(blocker, "not-a-directory", StandardCharsets.UTF_8);
            Path impossibleFile = blocker.resolve("raid-residue.yml");
            FakeMailbox fake = new FakeMailbox();
            fake.mode = RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(impossibleFile, fake, storeBox);
            List<String> messages = new ArrayList<>();
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, messages);
            String awardKey =
                    RaidResidueRules.awardKey(
                            "R-nosave-retry", P1, "warden_iron_residue", RaidResidueRules.GrantKind.BASE);

            assertFalse(
                    service.grantBaseOnExtracted(
                            player, "R-nosave-retry", RaidTier.TIER_1, RaidParticipantState.EXTRACTED));
            assertFalse(storeBox[0].hasAwarded(awardKey), "保存失敗時は award キーを巻き戻すこと");
            assertTrue(storeBox[0].pendingOf(P1).isEmpty(), "保存失敗時は pending も巻き戻すこと");
            assertTrue(messages.isEmpty(), messages.toString());

            // 保存先を回復すると同一 runId で再試行でき、保留が1件だけ作られる。
            Files.delete(blocker);
            Files.createDirectories(blocker);
            assertTrue(
                    service.grantBaseOnExtracted(
                            player, "R-nosave-retry", RaidTier.TIER_1, RaidParticipantState.EXTRACTED),
                    "巻き戻し後は再試行可能であること");
            assertTrue(storeBox[0].hasAwarded(awardKey));
            assertEquals(1, storeBox[0].pendingOf(P1).size());

            // メールボックス復旧後は同一キーで1回だけ届き、二度目は冪等キーで弾かれる。
            fake.mode = RaidMailboxFallback.DeliveryOutcome.DELIVERED;
            assertEquals(1, service.deliverPending(player));
            assertEquals(1, fake.commitsByKey.size());
            assertFalse(
                    service.grantBaseOnExtracted(
                            player, "R-nosave-retry", RaidTier.TIER_1, RaidParticipantState.EXTRACTED));
            assertEquals(1, fake.commitsByKey.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 旧形式直接配布: 配布前に pending 除去が永続化されていること（保存→配布の順）
    @Test
    void legacyDirectDeliveryPersistsRemovalBeforeAddItem(@TempDir Path tempDir) throws Exception {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Path file = tempDir.resolve("raid-residue.yml");
            FakeMailbox fake = new FakeMailbox();
            fake.mode = RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(file, fake, storeBox);
            storeBox[0].addPending(P1, "lich_bone_residue");
            assertTrue(storeBox[0].save());

            AtomicBoolean persistedEmptyAtAddTime = new AtomicBoolean(false);
            List<ItemStack> captured = new ArrayList<>();
            PlayerInventory inventory =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) -> {
                                if ("addItem".equals(m.getName())) {
                                    RaidResidueStore onDisk =
                                            new RaidResidueStore(
                                                    file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
                                    onDisk.load();
                                    persistedEmptyAtAddTime.set(onDisk.pendingOf(P1).isEmpty());
                                    captured.add(((ItemStack[]) a[0])[0].clone());
                                    return new HashMap<>();
                                }
                                return null;
                            });
            Player player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> {
                                if ("sendMessage".equals(m.getName()) && a.length == 1) {
                                    return null;
                                }
                                return switch (m.getName()) {
                                    case "getUniqueId" -> P1;
                                    case "getName" -> "Alpha";
                                    case "isOnline" -> true;
                                    case "getInventory" -> inventory;
                                    default -> null;
                                };
                            });

            assertEquals(1, service.deliverPending(player));
            assertTrue(persistedEmptyAtAddTime.get(), "addItem 時点で除去がディスクへ永続化されていること");
            assertEquals(1, captured.size());
            assertEquals(Material.BONE, captured.get(0).getType());
            assertTrue(storeBox[0].pendingOf(P1).isEmpty());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 旧形式直接配布: 除去保存が失敗したら配布せず保留を維持すること
    @Test
    void legacyDirectDeliverySkipsAddItemWhenRemovalSaveFails(@TempDir Path tempDir) throws Exception {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Path sub = tempDir.resolve("sub");
            Files.createDirectories(sub);
            Path file = sub.resolve("raid-residue.yml");
            FakeMailbox fake = new FakeMailbox();
            fake.mode = RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(file, fake, storeBox);
            storeBox[0].addPending(P1, "lich_bone_residue");
            assertTrue(storeBox[0].save());

            // 保存先を書けない状態にして除去保存を失敗させる。
            Files.delete(file);
            Files.delete(sub);
            Files.writeString(sub, "blocker", StandardCharsets.UTF_8);

            List<ItemStack> captured = new ArrayList<>();
            List<String> messages = new ArrayList<>();
            Player player = mockPlayer(P1, "Alpha", captured, false, messages);
            assertEquals(0, service.deliverPending(player));
            assertTrue(captured.isEmpty(), "除去保存失敗時は addItem しないこと");
            assertEquals(
                    List.of("lich_bone_residue"),
                    storeBox[0].pendingOf(P1),
                    "配布できなかった保留はメモリ上に残ること");
            assertTrue(messages.isEmpty(), messages.toString());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 旧形式直接配布: インベントリ満杯で配布失敗した場合は再格納され、次回に配布できること
    @Test
    void legacyDirectDeliveryFailureRestoresPending(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            FakeMailbox fake = new FakeMailbox();
            fake.mode = RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(tempDir.resolve("raid-residue.yml"), fake, storeBox);
            storeBox[0].addPending(P1, "lich_bone_residue");
            assertTrue(storeBox[0].save());

            List<ItemStack> capturedFull = new ArrayList<>();
            Player fullPlayer = mockPlayer(P1, "Alpha", capturedFull, true, new ArrayList<>());
            assertEquals(0, service.deliverPending(fullPlayer));
            assertTrue(capturedFull.isEmpty());
            assertEquals(List.of("lich_bone_residue"), storeBox[0].pendingOf(P1), "失敗分は再格納される");

            List<ItemStack> captured = new ArrayList<>();
            Player player = mockPlayer(P1, "Alpha", captured, false, new ArrayList<>());
            assertEquals(1, service.deliverPending(player));
            assertEquals(1, captured.size());
            assertTrue(storeBox[0].pendingOf(P1).isEmpty());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 未知の residueId は退避ファイルへ記録してから除去され、消失しないこと
    @Test
    void unknownPendingIsRecordedToRetireFileBeforeDropping(@TempDir Path tempDir) throws Exception {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            Path file = tempDir.resolve("raid-residue.yml");
            FakeMailbox fake = new FakeMailbox();
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(file, fake, storeBox);
            storeBox[0].addPending(P1, "totally_unknown_residue");
            assertTrue(storeBox[0].save());

            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, new ArrayList<>());
            assertEquals(0, service.deliverPending(player));
            assertTrue(storeBox[0].pendingOf(P1).isEmpty(), "記録後の未知保留は除去される");
            assertTrue(fake.calls.isEmpty());

            Path retireFile = tempDir.resolve("raid-residue.unknown-pending.txt");
            assertTrue(Files.exists(retireFile), "退避ファイルが作られること");
            String body = Files.readString(retireFile, StandardCharsets.UTF_8);
            assertTrue(body.contains("totally_unknown_residue"), body);
            assertTrue(body.contains(P1.toString()), body);

            RaidResidueStore reloaded =
                    new RaidResidueStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            reloaded.load();
            assertTrue(reloaded.pendingOf(P1).isEmpty());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 末尾保存失敗でディスクに残ったメールボックス保留も、同一 mailKey の冪等性で二重付与にならないこと
    @Test
    void mailboxRedeliveryWithSameKeyIsIdempotentWhenTokenRemainsOnDisk(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            FakeMailbox fake = new FakeMailbox();
            RaidResidueStore[] storeBox = new RaidResidueStore[1];
            RaidResidueService service = newService(tempDir.resolve("raid-residue.yml"), fake, storeBox);
            String mailKey =
                    RaidResidueRules.mailKey(
                            "R-redeliver", P1, "titan_core_residue", RaidResidueRules.GrantKind.BASE);
            String token = "titan_core_residue|" + mailKey;
            Player player = mockPlayer(P1, "Alpha", new ArrayList<>(), false, new ArrayList<>());

            storeBox[0].addPending(P1, token);
            assertTrue(storeBox[0].save());
            assertEquals(1, service.deliverPending(player));
            assertEquals(1, fake.commitsByKey.size());

            // 末尾保存に失敗してディスクの保留が残った状況を再現し、再ログインで再送する。
            storeBox[0].addPending(P1, token);
            assertTrue(storeBox[0].save());
            assertEquals(1, service.deliverPending(player), "再送自体は試みられる");
            assertEquals(2, fake.calls.size(), "同一キーで再送される");
            assertEquals(mailKey, fake.calls.get(0));
            assertEquals(mailKey, fake.calls.get(1));
            assertEquals(1, fake.commitsByKey.size(), "Core 側の同一キー冪等で二重付与にならない");
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    // 7. 直近 500 件保持のリングバッファ
    @Test
    void awardedKeysRingKeepsLatest500(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("raid-residue.yml");
        RaidResidueStore store =
                new RaidResidueStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        for (int i = 0; i < 505; i++) {
            assertTrue(store.tryClaimAward("k" + i));
        }
        assertEquals(500, store.awardedCount());
        assertFalse(store.hasAwarded("k0"), "古いキーは捨てる");
        assertFalse(store.hasAwarded("k4"));
        assertTrue(store.hasAwarded("k5"));
        assertTrue(store.hasAwarded("k504"));

        assertTrue(store.save());
        RaidResidueStore reloaded =
                new RaidResidueStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        reloaded.load();
        assertEquals(500, reloaded.awardedCount());
        assertEquals("k504", reloaded.awardedKeysSnapshot().get(499));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(1, yaml.getInt("version"));
        assertEquals(500, yaml.getStringList("awarded_runs").size());
    }

    // 破損時は退避＋空上書きしない
    @Test
    void corruptStoreIsQuarantinedNotOverwritten(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("raid-residue.yml");
        Files.writeString(file, "version: 99\npending: broken\n", StandardCharsets.UTF_8);
        RaidResidueStore store =
                new RaidResidueStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        assertFalse(store.isDegraded());
        assertNotNull(store.lastQuarantinedPath());
        assertTrue(Files.exists(store.lastQuarantinedPath()));
        assertEquals(
                "version: 99\npending: broken\n",
                Files.readString(store.lastQuarantinedPath(), StandardCharsets.UTF_8),
                "破損ファイル自体は退避先に保持する");
        assertFalse(Files.exists(file), "退避後は元の場所に残さない");
        assertEquals(0, store.awardedCount());

        assertTrue(store.tryClaimAward("k-after"));
        assertTrue(store.save(), "退避後は新規保存できる");
        assertTrue(Files.exists(file));
    }

    private static Player mockPlayer(
            UUID id, String name, List<ItemStack> capturedAdds, boolean inventoryFull, List<String> messages) {
        PlayerInventory inventory =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) -> {
                            if ("addItem".equals(m.getName())) {
                                ItemStack stack = ((ItemStack[]) a[0])[0];
                                HashMap<Integer, ItemStack> result = new HashMap<>();
                                if (inventoryFull) {
                                    result.put(0, stack);
                                    return result;
                                }
                                capturedAdds.add(stack.clone());
                                return result;
                            }
                            return null;
                        });
        return BukkitServerTestSupport.proxy(
                Player.class,
                (m, a) -> {
                    if ("sendMessage".equals(m.getName()) && a.length == 1 && a[0] instanceof String s) {
                        if (messages != null) {
                            messages.add(s);
                        }
                        return null;
                    }
                    return switch (m.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> name;
                        case "isOnline" -> true;
                        case "isDead" -> false;
                        case "getInventory" -> inventory;
                        default -> null;
                    };
                });
    }

    private static void installPlayerServer(Map<UUID, Player> playersById) {
        Server server =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getPlayer".equals(m.getName())
                                    && a.length == 1
                                    && a[0] instanceof UUID uuid) {
                                return playersById.get(uuid);
                            }
                            try {
                                return m.invoke(RaidLootTagVanillaTest.PaperRuntime.defaultServer(), a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        BukkitServerTestSupport.install(server);
    }
}
