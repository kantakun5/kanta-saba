package dev.fugu.lounge.lifegame.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static dev.fugu.lounge.lifegame.engine.LifeGameModels.*;

/**
 * B-235 Lane A1: static board graphs.
 *
 * <p>SHORT_36: 36 nodes, 2 branch points (out-degree 2), 2 life stops
 * (JOB_STOP 1 + MARRIAGE_STOP 1), 3 paydays, goal prizes 50k/30k/15k.</p>
 * <p>LONG_68: 68 nodes, 4 branch points, 4 life stops
 * (JOB_STOP 3 + MARRIAGE_STOP 1), 6 paydays, all 4 party-minigame kinds.</p>
 *
 * <p>Coordinate layout: nodes are placed along a rounded-rectangle perimeter
 * in normalized (u,v) space; branch alternates run on an inner parallel lane
 * (inset 0.11) sharing the same perimeter slot, so alternates never overlap
 * the main lane. Local table coords are the linear map
 * lx=(u-0.5)*2.3, lz=(v-0.5)*1.24, which keeps every point outside the
 * central roulette disc (radius 0.28 m).</p>
 */
public final class LifeGameBoardCatalog {

    public static final long GOAL_PRIZE_1ST = 50_000L;
    public static final long GOAL_PRIZE_2ND = 30_000L;
    public static final long GOAL_PRIZE_3RD = 15_000L;

    private static final double OUTER_MIN = 0.10;
    private static final double OUTER_MAX = 0.90;
    private static final double BRANCH_INSET = 0.11;

    private LifeGameBoardCatalog() {
    }

    public static long goalPrizeForRank(int rank) {
        return switch (rank) {
            case 1 -> GOAL_PRIZE_1ST;
            case 2 -> GOAL_PRIZE_2ND;
            case 3 -> GOAL_PRIZE_3RD;
            default -> 0L;
        };
    }

    public static LifeGameBoardGraph forCourse(CourseType course) {
        Objects.requireNonNull(course, "course");
        return course == CourseType.LONG_68 ? LONG : SHORT;
    }

    public static LifeGameBoardGraph shortCourse() {
        return SHORT;
    }

    public static LifeGameBoardGraph longCourse() {
        return LONG;
    }

    private static final LifeGameBoardGraph SHORT = buildShort();
    private static final LifeGameBoardGraph LONG = buildLong();

    // ---------------- builders ----------------

    private static LifeGameBoardGraph buildShort() {
        Builder b = new Builder(CourseType.SHORT_36, "S");
        Planned start = b.main(SpaceKind.START, "スタート", "フグ島一周の旅はここから。初期資金$100,000で出発！", null, 0);
        Planned p1 = b.main(SpaceKind.INCOME, "港の朝仕事", "フグ港で朝の荷揚げを手伝って+$12,000。", null, 12_000);
        Planned p2 = b.main(SpaceKind.EXPENSE, "朝食代", "腹ごしらえに-$6,000。", null, 6_000);
        Planned br1 = b.main(SpaceKind.BRANCH_STOP, "分岐①進路選択", "即就職ストリートか、専門修行ルートか。次の2マスが運命を分ける。", null, 0);
        Planned[] aResult = b.branchPair(
                spec(SpaceKind.INCOME, "即就職ストリート", "すぐ働けて+$10,000。即戦力ルート。", null, 10_000),
                spec(SpaceKind.INCOME, "看板店手伝い", "看板店を手伝って+$14,000。", null, 14_000),
                spec(SpaceKind.EXPENSE, "専門学校授業料", "授業料-$15,000を通過時に支払う。ただし熟練ランクで就職できる。", null, 15_000, java.util.Set.of(SpaceTag.TRAINING)),
                spec(SpaceKind.INCOME, "修行のバイト", "修行の合間のバイトで+$8,000。熟練就職の権利付き。", null, 8_000));
        Planned jobStop = b.main(SpaceKind.JOB_STOP, "就職STOP", "止まって就職・転職を選ぶ。ここでしか職種を選べない。", null, 0);
        Planned pay1 = b.main(SpaceKind.PAYDAY, "第1給料日", "職種とランクに応じた給料が入る。子どもがいれば養育手当も。", null, 0);
        Planned p10 = b.main(SpaceKind.INCOME, "看板店繁盛", "町の看板店が繁盛して+$16,000。", null, 16_000);
        Planned p11 = b.main(SpaceKind.INCOME, "釣り大会", "釣り大会で入賞+$18,000。釣り師なら大漁ボーナス！", null, 18_000, java.util.Set.of(SpaceTag.FISHING));
        Planned party1 = b.main(SpaceKind.PARTY_MINIGAME, "一斉チンチロ", "全員参加！一斉チンチロ1投。同率1位は賞金を分配し、敗者はディーラーへ手数料。", PartyMinigameKind.CHINCHIRO_ONE_ROLL, 0, 5_000, java.util.Set.of(SpaceTag.GAMBLE));
        Planned p13 = b.main(SpaceKind.EXPENSE, "料理試食会費", "三ツ星料理の試食会に-$8,000。", null, 8_000);
        Planned marry = b.main(SpaceKind.MARRIAGE_STOP, "結婚STOP", "止まって結婚するかどうか選ぶ。結婚すればパートナーピンが乗る。", null, 0);
        Planned br2 = b.main(SpaceKind.BRANCH_STOP, "分岐②街道選択", "堅実街道（3マス・安全側）か深淵レイド近道（2マス・短縮）。近道は遺物チャンスと罠が同居。", null, 0);
        // Short-cut branch: safe lane 3 nodes vs raid shortcut 2 nodes. Lane 0 (safe) is branch index 0.
        Planned[] bResult = b.branchLanes(
                java.util.List.of(
                        spec(SpaceKind.INCOME, "堅実街道", "堅実街道を進んで+$15,000。", null, 15_000),
                        spec(SpaceKind.INCOME, "郊外の畑仕事", "郊外の畑仕事で+$12,000。", null, 12_000),
                        spec(SpaceKind.PROPERTY_RELIC, "マイホーム検討", "マイホーム購入チャンス。買うかどうか選べる。", null, 0, 40_000, 34_000, false)),
                java.util.List.of(
                        spec(SpaceKind.RAID_EVENT, "深淵レイド門", "深淵レイド門に挑戦！成功すれば遺物と賞金、失敗すれば治療費。", null, 30_000),
                        spec(SpaceKind.PROPERTY_RELIC, "遺物スポット", "古代遺物を発掘できるスポット。購入（発掘）して査定額を狙う。", null, 0, 35_000, 42_000, true)));
        Planned pay2 = b.main(SpaceKind.PAYDAY, "第2給料日", "2回目の給料日。職種ランクで金額が変わる。", null, 0);
        Planned pet = b.main(SpaceKind.FAMILY_PET, "ペット保護", "迷子のペットを保護するか、子どもを迎えるか選べる。", null, 0);
        Planned stock = b.main(SpaceKind.STOCK_MARKET, "株券売買", "株で勝負するか見送るか選ぶ。トレーダーは配当2倍・損失1.5倍。", null, 15_000);
        Planned p23 = b.main(SpaceKind.EXPENSE, "生活費", "家賃と生活費に-$10,000。", null, 10_000);
        Planned promo = b.main(SpaceKind.CAREER_PROMOTE, "キャリア昇格", "昇格試験を受けるかどうか選ぶ。合格すればランクアップ。", null, 0);
        Planned raid = b.main(SpaceKind.RAID_EVENT, "アシュヴァルド襲来", "アシュヴァルド襲来イベント！討伐成功で賞金2倍チャンス。", null, 30_000);
        Planned p26 = b.main(SpaceKind.INCOME, "臨時収入", "臨時収入+$13,000。", null, 13_000);
        Planned home = b.main(SpaceKind.PROPERTY_RELIC, "マイホーム購入", "マイホームを購入できる。決算で査定額が資産に加わる。", null, 0, 55_000, 48_000, false);
        Planned party2 = b.main(SpaceKind.PARTY_MINIGAME, "ナブラ釣り", "全員参加のナブラ釣りルーレット。釣り師は+3補正と大漁賞。", PartyMinigameKind.NABURA_FISHING, 0, 5_000);
        Planned p29 = b.main(SpaceKind.EXPENSE, "事故・修理代", "装備の事故と修理代に-$12,000。鍛冶師なら無効化！", null, 12_000, java.util.Set.of(SpaceTag.ACCIDENT));
        Planned pay3 = b.main(SpaceKind.PAYDAY, "第3給料日", "最後の給料日。ゴール前の総仕上げ。", null, 0);
        Planned fam = b.main(SpaceKind.FAMILY_PET, "家族イベント", "家族イベント。新しい家族やペットを迎えるチャンス。", null, 0);
        Planned stock2 = b.main(SpaceKind.STOCK_MARKET, "市場ニュース", "市場の話題株で勝負。終盤の一発逆転を狙える。", null, 20_000);
        Planned p34 = b.main(SpaceKind.INCOME, "最後の追い込み", "ゴールを目前に追い込み+$11,000。", null, 11_000);
        Planned goal = b.main(SpaceKind.GOAL, "黄金城ゴール", "ゴール！着順賞金 1着$50,000 / 2着$30,000 / 3着$15,000。", null, 0);

        b.link(start, p1, p2, br1);
        b.link(br1, aResult[0], aResult[1]);
        b.link3(aResult[0], aResult[1], jobStop);
        b.link(br1, aResult[2], aResult[3]);
        b.link3(aResult[2], aResult[3], jobStop);
        b.link(jobStop, pay1, p10, p11, party1, p13, marry, br2);
        b.link(br2, bResult[0], bResult[1], bResult[2]);
        b.link(bResult[2], pay2);
        b.link(br2, bResult[3], bResult[4]);
        b.link(bResult[4], pay2);
        b.link(pay2, pet, stock, p23, promo, raid, p26, home, party2, p29, pay3, fam, stock2, p34, goal);
        return b.build(start, goal);
    }

    private static LifeGameBoardGraph buildLong() {
        Builder b = new Builder(CourseType.LONG_68, "L");
        Planned start = b.main(SpaceKind.START, "スタート", "フグ大陸一周の旅はここから。初期資金$100,000で出発！", null, 0);
        Planned p1 = b.main(SpaceKind.INCOME, "港の朝仕事", "フグ港で朝の荷揚げを手伝って+$12,000。", null, 12_000);
        Planned p2 = b.main(SpaceKind.EXPENSE, "旅支度", "旅支度に-$7,000。", null, 7_000);
        Planned br1 = b.main(SpaceKind.BRANCH_STOP, "分岐①進路選択", "即就職ストリートか専門修行ルートか。", null, 0);
        Planned[] a = b.branchPair(
                spec(SpaceKind.INCOME, "即就職ストリート", "すぐ働けて+$10,000。", null, 10_000),
                spec(SpaceKind.INCOME, "看板店手伝い", "看板店を手伝って+$14,000。", null, 14_000),
                spec(SpaceKind.EXPENSE, "専門学校授業料", "授業料-$15,000を通過時に支払う。ただし熟練ランクで就職できる。", null, 15_000, java.util.Set.of(SpaceTag.TRAINING)),
                spec(SpaceKind.INCOME, "修行のバイト", "修行の合間のバイトで+$8,000。熟練就職の権利付き。", null, 8_000));
        Planned job1 = b.main(SpaceKind.JOB_STOP, "就職STOP", "止まって就職・転職を選ぶ。", null, 0);
        Planned pay1 = b.main(SpaceKind.PAYDAY, "第1給料日", "1回目の給料日。", null, 0);
        Planned p10 = b.main(SpaceKind.INCOME, "商店街の景気", "商店街の景気が良く+$15,000。", null, 15_000);
        Planned st1 = b.main(SpaceKind.STOCK_MARKET, "株券初購入", "初めての株券購入チャンス。勝負するか選ぶ。", null, 12_000);
        Planned party1 = b.main(SpaceKind.PARTY_MINIGAME, "一斉チンチロ", "全員参加！一斉チンチロ1投。同率1位は賞金を分配し、敗者はディーラーへ手数料。", PartyMinigameKind.CHINCHIRO_ONE_ROLL, 0, 5_000, java.util.Set.of(SpaceTag.GAMBLE));
        Planned p13 = b.main(SpaceKind.EXPENSE, "寄り道の出費", "寄り道の出費に-$9,000。", null, 9_000);
        Planned marry = b.main(SpaceKind.MARRIAGE_STOP, "結婚STOP", "止まって結婚するかどうか選ぶ。", null, 0);
        Planned br2 = b.main(SpaceKind.BRANCH_STOP, "分岐②商業か堅実か", "商業地区で投資するか堅実街道を進むか。", null, 0);
        // Safe side (index 0) = steady lane; commercial investment lane is index 1.
        Planned[] c = b.branchPair(
                spec(SpaceKind.INCOME, "堅実街道", "堅実街道を進んで+$14,000。", null, 14_000),
                spec(SpaceKind.FAMILY_PET, "家族団らん", "家族団らんのひととき。家族・ペットを迎えるチャンス。", null, 0),
                spec(SpaceKind.PROPERTY_RELIC, "店舗投資", "店舗物件への投資チャンス。決算で査定額が加わる。", null, 0, 45_000, 40_000, false),
                spec(SpaceKind.INCOME, "商業繁盛", "商業地区が繁盛して+$19,000。", null, 19_000));
        Planned pay2 = b.main(SpaceKind.PAYDAY, "第2給料日", "2回目の給料日。", null, 0);
        Planned pet = b.main(SpaceKind.FAMILY_PET, "ペット保護", "迷子のペットを保護するか、子どもを迎えるか選べる。", null, 0);
        Planned st2 = b.main(SpaceKind.STOCK_MARKET, "市場変動", "市場が大きく動く。トレーダーは配当2倍・損失1.5倍。", null, 18_000);
        Planned br3 = b.main(SpaceKind.BRANCH_STOP, "分岐③深淵か安全か", "深淵レイド探索ルートか安全ルートか。", null, 0);
        // Safe side (index 0) = safe mountain lane; abyss raid lane is index 1.
        Planned[] d = b.branchPair(
                spec(SpaceKind.INCOME, "安全ルート", "安全な山道を進んで+$12,000。", null, 12_000),
                spec(SpaceKind.EXPENSE, "山道通行料", "山道の通行料に-$8,000。", null, 8_000),
                spec(SpaceKind.RAID_EVENT, "深淵レイド入口", "深淵レイド入口に挑戦！探索者は生還判定+2。", null, 30_000),
                spec(SpaceKind.PROPERTY_RELIC, "Tier4遺物", "Tier4の古代遺物を発掘できる。査定額に期待。", null, 0, 50_000, 62_000, true));
        Planned job2 = b.main(SpaceKind.JOB_STOP, "転職STOP", "止まって転職を選ぶ。今の職種を変える大チャンス。", null, 0);
        Planned pay3 = b.main(SpaceKind.PAYDAY, "第3給料日", "3回目の給料日。", null, 0);
        Planned p30 = b.main(SpaceKind.INCOME, "臨時バイト", "臨時バイトで+$13,000。", null, 13_000);
        Planned party2 = b.main(SpaceKind.PARTY_MINIGAME, "闇市競り", "手番プレイヤーが入札する一発競り（観戦者は見守る）。高額入札ほど落札しやすい。失敗時はディーラーへ手数料。", PartyMinigameKind.BLACK_MARKET_AUCTION, 0, 0, java.util.Set.of(SpaceTag.GAMBLE));
        Planned p32 = b.main(SpaceKind.EXPENSE, "生活費", "家賃と生活費に-$11,000。", null, 11_000);
        Planned raid1 = b.main(SpaceKind.RAID_EVENT, "レイド遭遇", "レイドボスに遭遇！討伐成功で賞金、ハンターは報酬2倍。", null, 30_000);
        Planned relicId = b.main(SpaceKind.PROPERTY_RELIC, "遺物鑑定", "保有遺物を鑑定して査定額を1.5倍に引き上げられる。未保有なら新規発掘もできる。", null, 0, 38_000, 55_000, true, java.util.Set.of(SpaceTag.RELIC_APPRAISE));
        Planned promo1 = b.main(SpaceKind.CAREER_PROMOTE, "マスター昇格試験", "マスター昇格試験会場。合格すれば最高ランクへ。", null, 0);
        Planned br4 = b.main(SpaceKind.BRANCH_STOP, "分岐④決戦か債券か", "アシュヴァルド最終決戦か国庫債券の安定ルートか。", null, 0);
        // Safe side (index 0) = treasury bond lane; final-battle lane is index 1.
        Planned[] e = b.branchPair(
                spec(SpaceKind.STOCK_MARKET, "国庫債券", "安定した国庫債券で勝負。堅実な配当を目指す。", null, 14_000),
                spec(SpaceKind.INCOME, "安定運用", "安定運用の配当+$16,000。", null, 16_000),
                spec(SpaceKind.RAID_EVENT, "アシュヴァルド決戦", "最終決戦に挑む！成功すれば大きな賞金。", null, 40_000),
                spec(SpaceKind.PROPERTY_RELIC, "戦利品遺物", "決戦の戦利品遺物。査定額が決算を左右する。", null, 0, 45_000, 58_000, true));
        Planned pay4 = b.main(SpaceKind.PAYDAY, "第4給料日", "4回目の給料日。終盤戦への助走。", null, 0);
        Planned fam1 = b.main(SpaceKind.FAMILY_PET, "子ども誕生", "子ども誕生の報せ。家族ピンを迎えるチャンス。", null, 0);
        Planned job3 = b.main(SpaceKind.JOB_STOP, "転職STOP・終盤", "終盤の転職STOP。最後の職種変更チャンス。", null, 0);
        Planned p44 = b.main(SpaceKind.INCOME, "湖畔の釣り", "湖畔で大漁！釣り師なら大物追加収入、黄金フグなら小さな幸運。", null, 18_000, java.util.Set.of(SpaceTag.FISHING));
        Planned party3 = b.main(SpaceKind.PARTY_MINIGAME, "ボスレイド協力", "全員参加のボスレイド協力戦。全員の出目の合計が鍵。", PartyMinigameKind.BOSS_RAID_COOP, 0, 0);
        Planned p46 = b.main(SpaceKind.EXPENSE, "装備メンテナンス", "装備の整備・修理に-$9,000。鍛冶師なら無効化！", null, 9_000, java.util.Set.of(SpaceTag.ACCIDENT));
        Planned st3 = b.main(SpaceKind.STOCK_MARKET, "市場暴落注意", "市場暴落の噂。破竹の勝負か身を引くか。", null, 22_000);
        Planned home = b.main(SpaceKind.PROPERTY_RELIC, "マイホーム購入", "念願のマイホームを購入できる。", null, 0, 60_000, 52_000, false);
        Planned pay5 = b.main(SpaceKind.PAYDAY, "第5給料日", "5回目の給料日。", null, 0);
        Planned raid2 = b.main(SpaceKind.RAID_EVENT, "深淵の試練", "深淵の試練レイド。探索者ボーナスで挑みやすい。", null, 35_000);
        Planned p51 = b.main(SpaceKind.INCOME, "副業収入", "副業収入+$15,000。", null, 15_000);
        Planned fam2 = b.main(SpaceKind.FAMILY_PET, "家族旅行", "家族旅行イベント。家族・ペットを迎えるチャンス。", null, 0);
        Planned p53 = b.main(SpaceKind.EXPENSE, "事故・火災代", "事故と火災の損害に-$14,000。鍛冶師なら無効化！", null, 14_000, java.util.Set.of(SpaceTag.ACCIDENT));
        Planned promo2 = b.main(SpaceKind.CAREER_PROMOTE, "昇格チャンス", "一度きりの昇格チャンス。試験を受けるか選ぶ。", null, 0);
        Planned p55 = b.main(SpaceKind.INCOME, "ボーナス", "業績ボーナス+$20,000。", null, 20_000);
        Planned party4 = b.main(SpaceKind.PARTY_MINIGAME, "ナブラ釣り", "全員参加のナブラ釣りルーレット。釣り師は+3補正と大漁賞。", PartyMinigameKind.NABURA_FISHING, 0, 5_000);
        Planned st4 = b.main(SpaceKind.STOCK_MARKET, "最後の株", "最後の株取引。逆転の一手になるか。", null, 20_000);
        Planned relic2 = b.main(SpaceKind.PROPERTY_RELIC, "遺物の最終発掘", "旅の最後の遺物発掘スポット。", null, 0, 42_000, 60_000, true);
        Planned pay6 = b.main(SpaceKind.PAYDAY, "第6給料日", "最後の給料日。ゴールまであと少し。", null, 0);
        Planned p60 = b.main(SpaceKind.INCOME, "凱旋の準備", "凱旋の準備で+$13,000。", null, 13_000);
        Planned p61 = b.main(SpaceKind.EXPENSE, "旅の仕上げ費用", "旅の仕上げ費用に-$8,000。", null, 8_000);
        Planned p62 = b.main(SpaceKind.INCOME, "思いがけない収入", "思いがけない収入+$16,000。", null, 16_000);
        Planned raid3 = b.main(SpaceKind.RAID_EVENT, "最後のレイド", "最後のレイドイベント。賞金で順位がひっくり返るかも。", null, 35_000);
        Planned fam3 = b.main(SpaceKind.FAMILY_PET, "家族の門出", "家族の門出イベント。最後の家族・ペットチャンス。", null, 0);
        Planned p65 = b.main(SpaceKind.INCOME, "最終追い込み", "ゴール目前の最終追い込み+$12,000。", null, 12_000);
        Planned p66 = b.main(SpaceKind.INCOME, "決戦前夜の小遣い", "決戦前夜に+$9,000。", null, 9_000);
        Planned goal = b.main(SpaceKind.GOAL, "黄金城ゴール", "ゴール！着順賞金 1着$50,000 / 2着$30,000 / 3着$15,000。", null, 0);

        b.link(start, p1, p2, br1);
        b.link(br1, a[0], a[1]);
        b.link3(a[0], a[1], job1);
        b.link(br1, a[2], a[3]);
        b.link3(a[2], a[3], job1);
        b.link(job1, pay1, p10, st1, party1, p13, marry, br2);
        b.link(br2, c[0], c[1]);
        b.link3(c[0], c[1], pay2);
        b.link(br2, c[2], c[3]);
        b.link3(c[2], c[3], pay2);
        b.link(pay2, pet, st2, br3);
        b.link(br3, d[0], d[1]);
        b.link3(d[0], d[1], job2);
        b.link(br3, d[2], d[3]);
        b.link3(d[2], d[3], job2);
        b.link(job2, pay3, p30, party2, p32, raid1, relicId, promo1, br4);
        b.link(br4, e[0], e[1]);
        b.link3(e[0], e[1], pay4);
        b.link(br4, e[2], e[3]);
        b.link3(e[2], e[3], pay4);
        b.link(pay4, fam1, job3, p44, party3, p46, st3, home, pay5, raid2, p51, fam2, p53,
                promo2, p55, party4, st4, relic2, pay6, p60, p61, p62, raid3, fam3, p65, p66, goal);
        return b.build(start, goal);
    }

    private record Spec(SpaceKind kind, String label, String tooltip, PartyMinigameKind partyKind,
                        long amount, long optionPrice, long optionValue, boolean relicSpace,
                        java.util.Set<SpaceTag> tags) {
    }

    private static Spec spec(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                             long amount) {
        return new Spec(kind, label, tooltip, party, amount, 0L, 0L, false, java.util.Set.of());
    }

    private static Spec spec(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                             long amount, java.util.Set<SpaceTag> tags) {
        return new Spec(kind, label, tooltip, party, amount, 0L, 0L, false, tags);
    }

    private static Spec spec(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                             long amount, long price, long value, boolean relic) {
        return new Spec(kind, label, tooltip, party, amount, price, value, relic, java.util.Set.of());
    }

    private static final class Planned {
        final int index;
        final String id;
        final Spec spec;
        final int slot;
        final double inset;
        final List<Planned> next = new ArrayList<>();

        Planned(int index, String id, Spec spec, int slot, double inset) {
            this.index = index;
            this.id = id;
            this.spec = spec;
            this.slot = slot;
            this.inset = inset;
        }
    }

    private static final class Builder {
        private final CourseType course;
        private final String prefix;
        private final List<Planned> planned = new ArrayList<>();
        private int nextSlot = 0;

        Builder(CourseType course, String prefix) {
            this.course = course;
            this.prefix = prefix;
        }

        Planned main(SpaceKind kind, String label, String tooltip, PartyMinigameKind party, long amount) {
            return add(new Spec(kind, label, tooltip, party, amount, 0L, 0L, false, java.util.Set.of()),
                    nextSlot++, 0.0);
        }

        Planned main(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                     long amount, java.util.Set<SpaceTag> tags) {
            return add(new Spec(kind, label, tooltip, party, amount, 0L, 0L, false, tags),
                    nextSlot++, 0.0);
        }

        Planned main(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                     long amount, long stake) {
            // party spaces: amount unused (0), stake carried as amount for documentation
            return add(new Spec(kind, label, tooltip, party, stake, 0L, 0L, false, java.util.Set.of()),
                    nextSlot++, 0.0);
        }

        Planned main(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                     long amount, long stake, java.util.Set<SpaceTag> tags) {
            return add(new Spec(kind, label, tooltip, party, stake, 0L, 0L, false, tags),
                    nextSlot++, 0.0);
        }

        Planned main(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                     long amount, long price, long value, boolean relic) {
            return add(new Spec(kind, label, tooltip, party, amount, price, value, relic, java.util.Set.of()),
                    nextSlot++, 0.0);
        }

        Planned main(SpaceKind kind, String label, String tooltip, PartyMinigameKind party,
                     long amount, long price, long value, boolean relic, java.util.Set<SpaceTag> tags) {
            return add(new Spec(kind, label, tooltip, party, amount, price, value, relic, tags),
                    nextSlot++, 0.0);
        }

        /** Two parallel 2-node lanes sharing perimeter slots. Returns [outer1, outer2, inner1, inner2]. Index 0 lane = safe side. */
        Planned[] branchPair(Spec outer1, Spec outer2, Spec inner1, Spec inner2) {
            return branchLanes(java.util.List.of(outer1, outer2), java.util.List.of(inner1, inner2));
        }

        /**
         * Two parallel lanes of possibly unequal length (e.g. safe 3 nodes vs
         * shortcut 2 nodes) sharing perimeter slots. Returns lane0 nodes
         * followed by lane1 nodes. Lane 0 is the safe side (branch index 0).
         */
        Planned[] branchLanes(java.util.List<Spec> lane0, java.util.List<Spec> lane1) {
            int slots = Math.max(lane0.size(), lane1.size());
            List<Planned> out = new ArrayList<>();
            List<Planned> lane0Planned = new ArrayList<>();
            List<Planned> lane1Planned = new ArrayList<>();
            for (int i = 0; i < slots; i++) {
                int slot = nextSlot + i;
                if (i < lane0.size()) {
                    lane0Planned.add(add(lane0.get(i), slot, 0.0));
                }
                if (i < lane1.size()) {
                    lane1Planned.add(add(lane1.get(i), slot, BRANCH_INSET));
                }
            }
            nextSlot += slots;
            out.addAll(lane0Planned);
            out.addAll(lane1Planned);
            return out.toArray(new Planned[0]);
        }

        private Planned add(Spec spec, int slot, double inset) {
            int idx = planned.size();
            String id = prefix + String.format("%02d", idx);
            Planned p = new Planned(idx, id, spec, slot, inset);
            planned.add(p);
            return p;
        }

        void link(Planned... chain) {
            for (int i = 0; i + 1 < chain.length; i++) {
                addEdge(chain[i], chain[i + 1]);
            }
        }

        void link3(Planned a, Planned b, Planned c) {
            addEdge(a, b);
            addEdge(b, c);
        }

        private static void addEdge(Planned from, Planned to) {
            if (!from.next.contains(to)) {
                from.next.add(to);
            }
        }

        LifeGameBoardGraph build(Planned start, Planned goal) {
            int totalSlots = nextSlot;
            List<BoardSpace> spaces = new ArrayList<>();
            for (Planned p : planned) {
                double[] uv = perimeterPoint(p.slot, totalSlots, p.inset);
                double u = uv[0];
                double v = uv[1];
                double lx = (u - 0.5) * 2.3;
                double lz = (v - 0.5) * 1.24;
                List<String> nextIds = new ArrayList<>();
                for (Planned n : p.next) {
                    nextIds.add(n.id);
                }
                Spec s = p.spec;
                spaces.add(new BoardSpace(p.id, p.index, s.kind(), s.label(), s.tooltip(),
                        u, v, lx, lz, nextIds, s.partyKind(), s.amount(),
                        s.optionPrice(), s.optionValue(), s.relicSpace(), s.tags()));
            }
            return new LifeGameBoardGraph(course, spaces, start.id, goal.id);
        }
    }

    private static double[] perimeterPoint(int slot, int totalSlots, double inset) {
        double progress = totalSlots <= 1 ? 0.04 : 0.02 + (slot / (double) (totalSlots - 1)) * 0.91;
        double min = OUTER_MIN + inset;
        double max = OUTER_MAX - inset;
        double range = max - min;
        double u;
        double v;
        if (progress < 0.25) {
            double f = progress / 0.25;
            u = min + f * range;
            v = min;
        } else if (progress < 0.50) {
            double f = (progress - 0.25) / 0.25;
            u = max;
            v = min + f * range;
        } else if (progress < 0.75) {
            double f = (progress - 0.50) / 0.25;
            u = max - f * range;
            v = max;
        } else {
            double f = (progress - 0.75) / 0.25;
            u = min;
            v = max - f * range;
        }
        return new double[]{u, v};
    }
}
