package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.hub.EarningGuideCatalog.Card;
import dev.fugu.hub.EarningGuideCatalog.Tab;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class EarningGuideCatalogTest {
    @Test
    void allTabsHaveUniqueNavSlotsValidMaterialsAndNonOverlappingCards() {
        Set<Integer> navSlots = new HashSet<>();
        for (Tab tab : Tab.values()) {
            assertTrue(tab.navSlot() >= 1 && tab.navSlot() <= 8, "navSlot " + tab);
            assertTrue(navSlots.add(tab.navSlot()), "duplicate navSlot " + tab);
            assertNotNull(Material.valueOf(tab.iconMaterial()));
            assertFalse(tab.label().isBlank());
            assertFalse(tab.subtitle().isBlank());

            List<Card> cards = EarningGuideCatalog.cardsFor(tab);
            assertTrue(cards.size() >= 6, "expected >=6 cards for " + tab);
            Set<Integer> cardSlots = new HashSet<>();
            for (Card card : cards) {
                assertTrue(card.slot() >= 9 && card.slot() <= 44, "card slot out of body: " + card.slot());
                assertTrue(cardSlots.add(card.slot()), "duplicate card slot in " + tab + ": " + card.slot());
                assertNotNull(Material.valueOf(card.material()), "bad material " + card.material());
                assertFalse(card.title().isBlank());
                assertFalse(card.lines().isEmpty());
                String joined = card.title() + " " + String.join(" ", card.lines());
                assertFalse(joined.contains("-10%"), "no haggle max spoiler: " + card.title());
                assertFalse(joined.contains("3D回転"), "no 3D drag spoiler: " + card.title());
                assertFalse(joined.contains("ドラッグ"), "no drag spoiler: " + card.title());
                assertFalse(joined.toLowerCase().contains("sarashina"), "no internal model name: " + card.title());
            }
        }
    }

    @Test
    void tabParserHandlesAliasesAndDefaultsToWalk() {
        assertEquals(Tab.WALK, Tab.parse(null));
        assertEquals(Tab.WALK, Tab.parse(""));
        assertEquals(Tab.WALK, Tab.parse("unknown"));
        assertEquals(Tab.WALK, Tab.parse("walk"));
        assertEquals(Tab.WALK, Tab.parse("guide"));
        assertEquals(Tab.WALK, Tab.parse("basic"));
        assertEquals(Tab.WALK, Tab.parse("歩き方"));
        assertEquals(Tab.WALK, Tab.parse("基本操作"));
        assertEquals(Tab.BEGINNER, Tab.parse("beginner"));
        assertEquals(Tab.MID, Tab.parse("mid"));
        assertEquals(Tab.MID, Tab.parse("中盤"));
        assertEquals(Tab.ENDGAME, Tab.parse("endgame"));
        assertEquals(Tab.ENDGAME, Tab.parse("上級"));
        assertEquals(Tab.DAILY, Tab.parse("daily"));
        assertEquals(Tab.DAILY, Tab.parse("ルーティン"));
        assertEquals(Tab.SPEND, Tab.parse("spend"));
        assertEquals(Tab.SPEND, Tab.parse("使い道"));
        assertEquals(EarningGuideCatalog.cardsFor(Tab.WALK), EarningGuideCatalog.cardsFor(null));
    }

    @Test
    void walkIsFirstTabWithConsecutiveNavSlotsOneThroughSix() {
        assertEquals(6, Tab.values().length);
        assertEquals(Tab.WALK, Tab.values()[0]);
        assertEquals("walk", Tab.WALK.key());
        assertEquals("歩き方・基本操作", Tab.WALK.label());
        assertTrue(Tab.WALK.subtitle().contains("初期スポーン街"));
        assertTrue(Tab.WALK.subtitle().contains("3D家具"));
        assertTrue(Tab.WALK.subtitle().contains("デスキープ"));
        assertTrue(Tab.WALK.subtitle().contains("鏡"));
        assertEquals(1, Tab.WALK.navSlot());
        assertEquals(2, Tab.BEGINNER.navSlot());
        assertEquals(3, Tab.MID.navSlot());
        assertEquals(4, Tab.ENDGAME.navSlot());
        assertEquals(5, Tab.DAILY.navSlot());
        assertEquals(6, Tab.SPEND.navSlot());
        assertNotNull(Material.valueOf(Tab.WALK.iconMaterial()));
    }

    @Test
    void walkTabCardsCoverWalkBasicsFurnitureRecoveryAndReturnFlow() {
        List<Card> walk = EarningGuideCatalog.cardsFor(Tab.WALK);
        assertTrue(walk.size() >= 6, "WALK needs at least 6 cards");
        String joined =
                walk.stream()
                        .map(
                                c ->
                                        c.title()
                                                + " "
                                                + c.tag()
                                                + " "
                                                + String.join(" ", c.lines()))
                        .reduce("", (a, b) -> a + " " + b);
        String commands =
                walk.stream().flatMap(c -> java.util.stream.Stream.of(c.command(), c.plugin())).reduce("", (a, b) -> a + " " + b);

        // Basic keys and how to change them.
        assertTrue(joined.contains("Hキー"), joined);
        assertTrue(joined.contains("ふぐメニュー"), joined);
        assertTrue(joined.contains("Gキー"), joined);
        assertTrue(joined.contains("戦闘モード"), joined);
        assertTrue(joined.contains("操作設定で変更"), joined);
        assertTrue(walk.stream().anyMatch(c -> "menu".equals(c.command())));
        // Spawn town walk and trader unlock.
        assertTrue(joined.contains("初期スポーン街"), joined);
        assertTrue(joined.contains("商人"), joined);
        assertTrue(joined.contains("解放"), joined);
        assertTrue(walk.stream().anyMatch(c -> "shop".equals(c.command())));
        // 3D furniture: unlock -> /shop -> purchase -> /fugu claim.
        assertTrue(joined.contains("3D家具"), joined);
        assertTrue(joined.contains("/shop"), joined);
        assertTrue(joined.contains("/fugu claim"), joined);
        assertTrue(walk.stream().anyMatch(c -> "fugu claim".equals(c.command())));
        // Trouble helpers.
        assertTrue(joined.contains("/deathkeep"), joined);
        assertTrue(
                walk.stream()
                        .anyMatch(
                                c ->
                                        "deathkeep".equals(c.command())
                                                && "FuguPlayerUx".equals(c.plugin())));
        assertTrue(joined.contains("/mirror"), joined);
        assertTrue(
                walk.stream()
                        .anyMatch(
                                c -> "mirror".equals(c.command()) && "FuguPlayerUx".equals(c.plugin())));
        // /kasegi itself and the return flow.
        assertTrue(joined.contains("/kasegi"), joined);
        assertTrue(walk.stream().anyMatch(c -> "kasegi".equals(c.command())));
        assertTrue(joined.contains("/matome"), joined);
        assertTrue(joined.contains("/fugu claim"), joined);
        assertTrue(joined.contains("/fugushop sales"), joined);
        // B-287 adventure guide card.
        assertTrue(joined.contains("冒険ガイド：次の一歩"), joined);
        assertTrue(joined.contains("/guide"), joined);
        assertTrue(
                walk.stream()
                        .anyMatch(
                                c -> "guide".equals(c.command()) && "FuguPlayerUx".equals(c.plugin())));
        // Every WALK card must point at a real command (no invented ones).
        assertTrue(
                walk.stream()
                        .allMatch(
                                c ->
                                        Set.of(
                                                        "menu",
                                                        "shop",
                                                        "fugu claim",
                                                        "deathkeep",
                                                        "mirror",
                                                        "kasegi", "hub",
                                                        "matome",
                                                        "guide")
                                                .contains(c.command())),
                commands);
        // B-304 plaza card: honest facility guide at /hub.
        assertTrue(joined.contains("冒険者広場"), joined);
        assertTrue(joined.contains("最大9商人［登録状況による］"), joined);
        assertTrue(joined.contains("/hub back"), joined);
        assertTrue(joined.contains("3秒静止詠唱"), joined);
        assertTrue(
                walk.stream()
                        .anyMatch(
                                c -> "hub".equals(c.command()) && "FuguPlayerUx".equals(c.plugin())));
        // Forbidden spoiler words stay out (also covered generically by the all-tabs test).
        assertFalse(joined.contains("-10%"), joined);
        assertFalse(joined.contains("3D回転"), joined);
        assertFalse(joined.contains("ドラッグ"), joined);
        assertFalse(joined.toLowerCase().contains("sarashina"), joined);
    }

    @Test
    void walkTabHasAdventureGuideCardInAnUnusedSlot() {
        List<Card> walk = EarningGuideCatalog.cardsFor(Tab.WALK);
        assertEquals(9, walk.size());
        Card guide =
                walk.stream().filter(c -> "guide".equals(c.command())).findFirst().orElseThrow();
        assertEquals(37, guide.slot());
        assertEquals("COMPASS", guide.material());
        assertEquals("冒険ガイド：次の一歩", guide.title());
        assertEquals("チュートリアル", guide.tag());
        assertEquals("FuguPlayerUx", guide.plugin());
        String lines = String.join(" ", guide.lines());
        assertTrue(lines.contains("7章で基本操作〜やり込みを案内"), lines);
        assertTrue(lines.contains("各ステップ達成で実績報酬（コイン＋チケット）"), lines);
        assertTrue(lines.contains("次の一歩は /guide で確認"), lines);
        // No slot collisions across the WALK tab.
        Set<Integer> slots = new HashSet<>();
        for (Card card : walk) {
            assertTrue(slots.add(card.slot()), "duplicate WALK slot " + card.slot());
        }
    }

    @Test
    void walkTabHasPlazaCardAtSlot39WithHubGate() {
        List<Card> walk = EarningGuideCatalog.cardsFor(Tab.WALK);
        assertEquals(9, walk.size());
        Card plaza =
                walk.stream().filter(c -> "hub".equals(c.command())).findFirst().orElseThrow();
        assertEquals(39, plaza.slot());
        assertEquals("LODESTONE", plaza.material());
        assertEquals("冒険者広場：体験設備と商店街", plaza.title());
        assertEquals("練習・拠点", plaza.tag());
        assertEquals("FuguPlayerUx", plaza.plugin());
        String joined =
                plaza.title() + " " + plaza.tag() + " " + String.join(" ", plaza.lines());
        assertTrue(joined.contains("最大9商人［登録状況による］"), joined);
        assertTrue(joined.contains("調理"), joined);
        assertTrue(joined.contains("釣り"), joined);
        assertTrue(joined.contains("かかし"), joined);
        assertTrue(joined.contains("ラウンジ"), joined);
        assertTrue(joined.contains("ペット牧場"), joined);
        assertTrue(joined.contains("ハント/レイド出発案内"), joined);
        assertTrue(joined.contains("無料"), joined);
        assertTrue(joined.contains("3秒静止詠唱"), joined);
        assertTrue(joined.contains("/hub"), joined);
        assertTrue(joined.contains("/hub back"), joined);
        assertFalse(joined.contains("必ず9人"), joined);
        assertFalse(joined.contains("全章ここで達成"), joined);

        // EarningGuideGui.hubGateAllows: SPI + 権限の純粋ゲート（OFF 時は停止中表示になる前提）。
        java.util.UUID id = java.util.UUID.randomUUID();
        dev.fugu.api.plaza.PlazaAvailabilitySpi on =
                new dev.fugu.api.plaza.PlazaAvailabilitySpi() {
                    @Override
                    public boolean isPlazaAvailable() {
                        return true;
                    }

                    @Override
                    public boolean isPlazaAvailableFor(java.util.UUID playerId) {
                        return true;
                    }
                };
        assertTrue(EarningGuideGui.hubGateAllows(on, id, true));
        assertFalse(EarningGuideGui.hubGateAllows(on, id, false));
        assertFalse(EarningGuideGui.hubGateAllows(null, id, true));
        assertFalse(EarningGuideGui.hubGateAllows(on, null, true));
    }

    @Test
    void guiTitleIsServerGeneralGuideWithWalkAndEarning() {
        Object title = EarningGuideGui.TITLE;
        assertTrue(title instanceof net.kyori.adventure.text.TextComponent);
        assertEquals(
                "サーバー総合ガイド（歩き方＆稼ぎ方）",
                ((net.kyori.adventure.text.TextComponent) title).content());
    }

    @Test
    void guideReflectsLatestCasinoCraftBoardAuctionAndSignShopCommands() {
        List<Card> endgame = EarningGuideCatalog.cardsFor(Tab.ENDGAME);
        assertTrue(endgame.stream().anyMatch(c -> "casino".equals(c.command())));
        assertTrue(endgame.stream().anyMatch(c -> String.join(" ", c.lines()).contains("付加効果")));
        List<Card> mid = EarningGuideCatalog.cardsFor(Tab.MID);
        assertTrue(mid.stream().anyMatch(c -> "fugushop gui".equals(c.command())));
        assertTrue(mid.stream().anyMatch(c -> String.join(" ", c.lines()).contains("/auction post")));
        List<Card> spend = EarningGuideCatalog.cardsFor(Tab.SPEND);
        assertTrue(spend.stream().anyMatch(c -> "craftlevel".equals(c.command())));
        assertTrue(spend.stream().anyMatch(c -> String.join(" ", c.lines()).contains("/kabu board")));
        assertTrue(spend.stream().anyMatch(c -> String.join(" ", c.lines()).contains("/gacha open10")));
    }

    @Test
    void cookingCardsReflectB185V2WithoutLegacyReward() {
        // Legacy v1 reward must never be advertised (split literal avoids a false grep hit).
        String legacyReward = "34" + "," + "000";

        Card mid =
                EarningGuideCatalog.cardsFor(Tab.MID).stream()
                        .filter(c -> "cook".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("CAMPFIRE", mid.material());
        assertEquals("バフ飯＆大皿団らんで作業効率UP", mid.title());
        assertEquals("FuguCooking", mid.plugin());
        String midLines = String.join(" ", mid.lines());
        assertTrue(midLines.contains("40種"));
        assertTrue(midLines.contains("6大調理器具"));
        assertTrue(midLines.contains("2人以上"));
        assertTrue(midLines.contains("バフ飯"));

        Card daily =
                EarningGuideCatalog.cardsFor(Tab.DAILY).stream()
                        .filter(c -> "cook".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("COOKED_BEEF", daily.material());
        assertEquals("STEP 7：本日のまかない＆シェフ手帳", daily.title());
        assertEquals("FuguCooking", daily.plugin());
        String dailyLines = String.join(" ", daily.lines());
        assertTrue(dailyLines.contains("02:00"));
        assertTrue(dailyLines.contains("料理XP 2倍"));
        assertTrue(dailyLines.contains("シェフ手帳4軸"));
        assertTrue(dailyLines.contains("称号＆調味料"));

        Card spend =
                EarningGuideCatalog.cardsFor(Tab.SPEND).stream()
                        .filter(c -> "cook shop".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("IRON_SHOVEL", spend.material());
        assertEquals("グルメ料理の器具＆調味料＆AI創作", spend.title());
        assertEquals("FuguCooking", spend.plugin());
        String spendLines = String.join(" ", spend.lines());
        assertTrue(spendLines.contains("設置型5器具"));
        assertTrue(spendLines.contains("400〜800C"));
        assertTrue(spendLines.contains("調味料3種"));
        assertTrue(spendLines.contains("100〜500C"));
        assertTrue(spendLines.contains("30回"));
        assertTrue(spendLines.contains("100C/回"));

        for (Tab tab : Tab.values()) {
            for (Card card : EarningGuideCatalog.cardsFor(tab)) {
                String joined = card.title() + " " + String.join(" ", card.lines());
                assertFalse(joined.contains(legacyReward), "legacy reward leaked: " + card.title());
            }
        }
    }

    @Test
    void spendCardsStayInInnerColumnsWithoutDuplicates() {
        // B-240 A2 P2-6: the cooking card used to sit on the right-edge column (slot 35,
        // col 8) while every other card uses inner columns 1-7 (slot % 9).
        List<Card> spend = EarningGuideCatalog.cardsFor(Tab.SPEND);
        assertFalse(spend.isEmpty());
        Set<Integer> slots = new HashSet<>();
        for (Card card : spend) {
            int col = card.slot() % 9;
            assertTrue(
                    col >= 1 && col <= 7,
                    "SPEND card outside inner columns 1-7: slot="
                            + card.slot()
                            + " ("
                            + card.title()
                            + ")");
            assertTrue(slots.add(card.slot()), "duplicate SPEND card slot: " + card.slot());
        }
        Card cooking =
                spend.stream()
                        .filter(c -> "cook shop".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(37, cooking.slot());
    }

    @Test
    void lifeCardInMidTabMatchesB245cContractWithoutUnconfirmedNumbers() {
        // Exactly one life card, in MID; its plugin field drives the GUI availability
        // check (EarningGuideGui greys the card out when FuguLife is absent).
        long lifeCardCount =
                java.util.Arrays.stream(Tab.values())
                        .flatMap(tab -> EarningGuideCatalog.cardsFor(tab).stream())
                        .filter(card -> "life".equals(card.command()))
                        .count();
        assertEquals(1, lifeCardCount);

        Card life =
                EarningGuideCatalog.cardsFor(Tab.MID).stream()
                        .filter(card -> "life".equals(card.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(37, life.slot());
        assertEquals("WHEAT", life.material());
        assertEquals("生活職（FuguLife）で7職＋依頼を回す", life.title());
        assertEquals("FuguLife", life.plugin());

        String joined = life.title() + " " + life.tag() + " " + String.join(" ", life.lines());
        for (String job :
                new String[] {"採掘師", "農林料理師", "漁師", "鍛冶職人", "錬金術師", "建築士", "探検家"}) {
            assertTrue(joined.contains(job), "missing life job " + job);
        }
        assertTrue(joined.contains("7職"), "must mention the 7 life jobs");
        assertTrue(joined.contains("メイン専門職2枠"), "must mention 2 main-job slots");
        assertTrue(joined.contains("+20%"), "must mention the +20% bonus");
        assertTrue(joined.contains("無料切替は1日1回"), "must mention the free daily switch");
        assertTrue(joined.contains("ギルド依頼3枠"), "must mention the 3 guild quests");
        assertTrue(joined.contains("税引前額面"), "must label amounts as pre-tax face value");
        assertTrue(joined.contains("10,000C"), "must mention the 10,000C quest total");
        assertTrue(joined.contains("1,000C+250XP"), "missing quest reward 1");
        assertTrue(joined.contains("2,500C+600XP"), "missing quest reward 2");
        assertTrue(joined.contains("4,000C+1,200XP"), "missing quest reward 3");
        assertTrue(joined.contains("2,500C+500XP"), "missing completion bonus");
        assertTrue(joined.contains("目標時給10,000〜20,000C"), "must mention the target hourly band");
        assertTrue(joined.contains("/life"), "must guide players to /life");
        assertTrue(joined.contains("← メニュー"), "must mention returning via the menu button");

        // OFF features (paid switch / extra payouts) must never be advertised as usable.
        assertFalse(joined.contains("有料切替できます"), "paid switch must not be advertised");
        assertFalse(joined.contains("有料切替が利用可能"), "paid switch must not be advertised");
        assertFalse(joined.contains("実支給できます"), "extra payouts must not be advertised");
        assertFalse(joined.contains("利用可能"), "life card must not claim OFF features are usable");
        assertTrue(joined.contains("有料切替は案内していません"), "paid switch disclaimer must stay");
        // B-P2-1: actual payout is likewise OFF (Wave 2) and must not read as available.
        assertTrue(
                joined.contains("報酬の実支給はWave 2まで準備中（OFF）"),
                "payout must be labelled preparation/OFF until Wave 2");
        assertTrue(
                joined.contains("報酬の実支給はWave 2まで準備中（OFF）のため案内していません"),
                "payout disclaimer must stay explicit");

        // Every number in the life card must be one of the confirmed B-245c values.
        Set<Long> allowed =
                Set.of(1L, 2L, 3L, 7L, 20L, 250L, 500L, 600L, 1_000L, 1_200L, 2_500L, 4_000L, 10_000L, 20_000L);
        java.util.regex.Matcher numbers =
                java.util.regex.Pattern.compile("\\d[\\d,]*").matcher(joined);
        boolean sawNumber = false;
        while (numbers.find()) {
            sawNumber = true;
            long value = Long.parseLong(numbers.group().replace(",", ""));
            assertTrue(allowed.contains(value), "unconfirmed number in life card: " + value);
        }
        assertTrue(sawNumber, "life card must carry the confirmed numbers");
    }

    @Test
    void minionCardInMidTabMatchesB302Contract() {
        long minionCardCount =
                java.util.Arrays.stream(Tab.values())
                        .flatMap(tab -> EarningGuideCatalog.cardsFor(tab).stream())
                        .filter(card -> "minionsell".equals(card.command()))
                        .count();
        assertEquals(1, minionCardCount);

        Card minion =
                EarningGuideCatalog.cardsFor(Tab.MID).stream()
                        .filter(card -> "minionsell".equals(card.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(21, minion.slot());
        assertEquals("HOPPER", minion.material());
        assertEquals("ミニオンで自動売却＆受取・強化", minion.title());
        assertEquals("5分ごとに自動売却", minion.tag());
        assertEquals("FuguMinionBridge", minion.plugin());

        String joined = minion.title() + " " + minion.tag() + " " + String.join(" ", minion.lines());
        assertTrue(joined.contains("生活職7職"), "must mention all 7 life jobs: " + joined);
        assertTrue(joined.contains("Lv10"), "must mention Lv10 milestone: " + joined);
        assertTrue(joined.contains("Lv20"), "must mention Lv20 milestone: " + joined);
        assertTrue(joined.contains("Lv100"), "must mention Lv100 milestone: " + joined);
        assertTrue(joined.contains("最大10体"), "must mention the lifetime 10 cap: " + joined);
        assertTrue(joined.contains("7種から選択"), "must mention choosing among 7 types: " + joined);
        assertTrue(joined.contains("/menu"), "must route receive/upgrade via /menu: " + joined);
        assertTrue(joined.contains("対応Companion＋売却権限"), "must state Companion+permission gate: " + joined);
        assertTrue(joined.contains("5分ごと"), "must mention the 5-minute auto-sell cycle: " + joined);
        assertTrue(joined.contains("自分で入れた"), "must warn about self-stored items being sold: " + joined);
        assertTrue(joined.contains("保護対象外"), "must scope the warning to unprotected items: " + joined);
        assertTrue(joined.contains("配置上限5体"), "must distinguish the 5 placement cap: " + joined);
        assertTrue(joined.contains("/minionsell"), "must guide players to /minionsell: " + joined);
    }

    @Test
    void pluginYmlRegistersKasegiCommandWithoutForbiddenKeywords() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(yml.contains("kasegi:"));
        assertTrue(yml.contains("[guide, earn, moneyguide]"));
        assertTrue(yml.contains("fugu.guide.use"));
        assertTrue(yml.contains("usage: /kasegi [walk|beginner|mid|endgame|daily|spend|text]"));
        assertTrue(yml.contains("サーバー総合ガイド（歩き方＆稼ぎ方）"));
        assertFalse(yml.contains("時給"));
    }
}
