package dev.fugu.market;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Locale;

/** Player-facing copy. Wording is locked in docs/design/MARKET-COPY.md. */
public final class MarketTexts {
    private MarketTexts() {}

    public static String help1() {
        return "ドル円・ユーロ円・ユーロドルは、公表の数字です。";
    }

    public static String help2() {
        return "ほかの会社は、このサーバーの架空です。";
    }

    public static String help3() {
        return "遊び用の価格です。現実の為替の取引ではありません。";
    }

    public static String help4() {
        return "/kabu buy <銘柄> <コイン>  /  /kabu sell <銘柄> <コイン>";
    }

    public static String help5() {
        return "/kabu portfolio  /  /kabu pending  /  /kabu cancel <銘柄>  /  /kabu history";
    }

    public static String help6() {
        return "銘柄: " + MarketCatalog.ids();
    }

    public static String playersOnly() {
        return "このコマンドはプレイヤーだけです";
    }

    public static String noPerm() {
        return "権限がありません";
    }

    public static String usage() {
        return "使い方: /kabu help";
    }

    public static String bought(String name, long amountMinor, long feeMinor) {
        return "買った " + name + " " + MarketMath.formatMinor(amountMinor) + "（手数料 " + MarketMath.formatMinor(feeMinor) + "）";
    }

    public static String sold(String name, long amountMinor, long netMinor, long feeMinor, long profitMinor) {
        if (profitMinor > 0) {
            return "売った "
                    + name
                    + " "
                    + MarketMath.formatMinor(amountMinor)
                    + " 受け取り "
                    + MarketMath.formatMinor(netMinor)
                    + "（手数料 "
                    + MarketMath.formatMinor(feeMinor)
                    + "、利益 "
                    + MarketMath.formatMinor(profitMinor)
                    + "）";
        }
        return "売った "
                + name
                + " "
                + MarketMath.formatMinor(amountMinor)
                + " 受け取り "
                + MarketMath.formatMinor(netMinor)
                + "（手数料 "
                + MarketMath.formatMinor(feeMinor)
                + "）";
    }

    public static String fxPendingBuy(String name, long amountMinor, long feeMinor, long cutoffAtMs) {
        return "予約した "
                + name
                + " 買い "
                + MarketMath.formatMinor(amountMinor)
                + "（手数料 "
                + MarketMath.formatMinor(feeMinor)
                + "・締切 "
                + FxSchedule.formatJstShort(cutoffAtMs)
                + " JST。締切前は /kabu cancel で取消可）";
    }

    public static String fxPendingSell(String name, long amountMinor, long cutoffAtMs) {
        return "予約した "
                + name
                + " 売り "
                + MarketMath.formatMinor(amountMinor)
                + "（締切 "
                + FxSchedule.formatJstShort(cutoffAtMs)
                + " JST。締切前は /kabu cancel で取消可）";
    }

    public static String fxCancelled(String name, long amountMinor) {
        return "予約を取り消した " + name + " " + MarketMath.formatMinor(amountMinor);
    }

    public static String fxCancelCutoffPassed() {
        return "締切を過ぎたため取り消せません。次回公表値で約定します";
    }

    public static String noPendingFound() {
        return "対象の予約注文が見つかりません";
    }

    public static String noPendingOrders() {
        return "いま予約中の為替注文はありません";
    }

    public static String fxSettleSellRefunded(String name, MarketBook.Refuse refuse) {
        return "予約の売りを持ち分へ戻しました（" + name + "：" + refuse(refuse) + "）";
    }

    public static String fxSettleBuyCancelled(String name, MarketBook.Refuse refuse) {
        return "予約の買いを取り消しました（" + name + "：" + refuse(refuse) + "）";
    }

    public static String economy() {
        return "いまは売買できません。少し待って";
    }

    public static String notEnoughCoins() {
        return "コインが足りません";
    }

    public static String refuse(MarketBook.Refuse refuse) {
        return switch (refuse) {
            case STALE -> "更新待ちです";
            case HALTED -> "この銘柄は止まっています";
            case BLACKOUT -> "値動きの直後です。少し待って";
            case COOLDOWN -> "少し待ってからもう一度";
            case QUOTE_CHANGED -> "値段が変わったので、もう一度";
            case AMOUNT -> "数量が使えません";
            case POSITION -> "持ち分が足りません";
            case CAP_INSTRUMENT -> "この銘柄の上限です";
            case CAP_PLAYER -> "持ち分の合計が上限です";
            case CAP_SERVER -> "市場の上限です";
            case CAP_PROFIT -> "今日の利益の上限です";
            case CAP_ISSUE -> "今日の支払い上限です";
            case CAP_ORDER -> "一度に使える上限です";
            case BUSY -> "前の注文が終わっていません";
            case NO_UNITS -> "数量が小さすぎます";
            case UNKNOWN -> "その銘柄はありません";
            case BAND -> "取引停止中";
            case FICTION_ONLY -> "指値・逆指値は架空の会社だけです（為替は締切予約になります）";
            case LIMIT_DISABLED -> "いまは指値・逆指値を使えません";
            case LIMIT_COUNT_CAP -> "指値・逆指値の上限件数に達しています";
            case LIMIT_ALREADY_MET -> "いまの値段ですでに条件を満たしています。通常の売買を使ってください";
            case LIMIT_BAD_TARGET -> "目標株価が使えません";
            case OK -> "";
        };
    }

    public static String explain(MarketBook.Refuse refuse, long bandUntilMs, long profitCapMinor) {
        if (refuse == MarketBook.Refuse.BAND) {
            return bandHalt(bandUntilMs);
        }
        if (refuse == MarketBook.Refuse.CAP_PROFIT) {
            return profitCapRefuse(profitCapMinor);
        }
        return refuse(refuse);
    }

    public static String bandHalt(long untilMs) {
        return "取引停止中（1日の値幅の端。" + formatUntil(untilMs) + "まで）";
    }

    public static String profitCapRefuse(long capMinor) {
        return "今日の利益の上限です（上限 " + MarketMath.formatMinor(capMinor) + "）";
    }

    public static String profitCapStatus(long capMinor) {
        return "今日の利益の上限  " + MarketMath.formatMinor(capMinor);
    }

    public static String feeDestination() {
        return "手数料の半分は国庫へ、半分は消える";
    }

    public static String buyCustom() {
        return "金額を指定して買う";
    }

    public static String sellCustom() {
        return "金額を指定して売る";
    }

    public static String amountPrompt() {
        return "コインの数をチャットに入力（例 250）。cancel で戻る。";
    }

    public static String amountCancel() {
        return "金額入力をキャンセルしました";
    }

    public static String amountTimeout() {
        return "金額の入力が時間切れです";
    }

    public static String adminResumeUsage() {
        return "使い方: /kabu admin resume <銘柄>";
    }

    public static String adminFxResumeUsage() {
        return "使い方: /market fx-resume [USDJPY|EURJPY|EURUSD]";
    }

    public static String adminFxPublishUsage() {
        return "使い方: /kabu admin fx-publish <USDJPY|EURJPY|EURUSD> <値段> [yyyy-MM-dd]";
    }

    public static String adminFxPublished(String name, String token, String obsDate) {
        return "公表値を反映した " + name + " " + token + "（" + obsDate + "）";
    }

    public static String adminBandUsage() {
        return "使い方: /kabu admin band <銘柄>";
    }

    public static String adminFictionOnly() {
        return "これは架空の会社だけです";
    }

    public static String notHalted() {
        return "この銘柄は止まっていません";
    }

    public static String adminResumed(String name) {
        return "取引停止を消した " + name;
    }

    public static String adminBand(String name) {
        return "架空の値段を値幅の端まで動かした " + name;
    }

    public static String adminBandMiss() {
        return "値幅の端には届きませんでした";
    }

    private static String formatUntil(long epochMs) {
        ZonedDateTime zoned = Instant.ofEpochMilli(epochMs).atZone(MarketDay.ZONE);
        return String.format(
                Locale.US,
                "%04d-%02d-%02d %02d:%02d",
                zoned.getYear(),
                zoned.getMonthValue(),
                zoned.getDayOfMonth(),
                zoned.getHour(),
                zoned.getMinute());
    }

    public static String adminSet(String name, String token) {
        return "検証用の値段を入れた " + name + " " + token;
    }

    public static String adminClear(String name) {
        return "検証用の値段を消した " + name;
    }

    public static String adminOff() {
        return "検証用の値段は、検証サーバーだけで使えます";
    }

    public static String adminTick() {
        return "架空の値段を1回動かした";
    }

    public static String adminFetch() {
        return "公表を取りに行きました";
    }

    public static String adminUsage() {
        return "使い方: /kabu admin fx <USDJPY|EURJPY|EURUSD> <値段>";
    }

    public static String adminFxOnly() {
        return "検証用にできるのはドル円・ユーロ円・ユーロドルだけです";
    }

    public static String adminStatus(long escrowMinor, long issuedMinor) {
        return "市場の預かり " + MarketMath.formatMinor(escrowMinor) + "、今日の新しいコイン " + MarketMath.formatMinor(issuedMinor);
    }

    public static String adminStatusExtra(int inFlight, int pendingFx, int stuck, boolean dbOk) {
        return "処理中 " + inFlight + "件 / 為替予約 " + pendingFx + "件 / 要確認 " + stuck + "件 / DB " + (dbOk ? "OK" : "NG");
    }

    public static String listTitle() {
        return "株と為替";
    }

    public static String confirmTitle() {
        return "確認";
    }

    public static String portfolioTitle() {
        return "ポートフォリオ";
    }

    public static String pendingTitle() {
        return "為替の予約注文";
    }

    public static String historyTitle() {
        return "最近の取引履歴";
    }

    public static String portfolioEmpty() {
        return "いま保有している銘柄はありません";
    }

    public static String historyEmpty() {
        return "まだ取引履歴がありません";
    }

    public static String playPrice(long unitMinor) {
        return "遊び用の価格  " + (unitMinor <= 0 ? "—" : MarketMath.formatMinor(unitMinor));
    }

    public static String official(String token) {
        return "公表  " + (token == null || token.isBlank() ? "—" : token);
    }

    public static String creditBoj() {
        return "出所: 日本銀行";
    }

    public static String creditEcb() {
        return "Source: ECB statistics";
    }

    public static String fiction() {
        return "架空の会社";
    }

    public static String adminLabel() {
        return "検証用の値段";
    }

    public static String notRealFx() {
        return "現実の為替取引ではありません";
    }

    public static String change(String label) {
        return "動き  " + label;
    }

    public static String position(long costMinor) {
        return "あなたの持ち分  " + MarketMath.formatMinor(costMinor);
    }

    public static String positionValuation(long valueMinor, long pnlMinor) {
        return "評価額  " + MarketMath.formatMinor(valueMinor) + "（損益 " + MarketMath.formatSignedMinor(pnlMinor) + "）";
    }

    public static String fxCutoffNotice(long cutoffAtMs) {
        return "次回公表値で約定（締切 " + FxSchedule.formatJstShort(cutoffAtMs) + " JST）";
    }

    public static String chart(String spark) {
        return "チャート  " + spark;
    }

    public static String waiting() {
        return "更新待ち";
    }

    public static String halted() {
        return "止まっています";
    }

    public static String buy(long coinsMinor) {
        return "買う " + MarketMath.formatMinor(coinsMinor);
    }

    public static String sell(long coinsMinor) {
        return "売る " + MarketMath.formatMinor(coinsMinor);
    }

    public static String confirmBuy(long coinsMinor) {
        return MarketMath.formatMinor(coinsMinor) + " を買う";
    }

    public static String confirmSell(long coinsMinor) {
        return MarketMath.formatMinor(coinsMinor) + " を売る";
    }

    public static String feeLine(long feeMinor) {
        return "手数料 " + MarketMath.formatMinor(feeMinor);
    }

    public static String confirmYes() {
        return "この値段で確定";
    }

    public static String confirmFxReserve() {
        return "次回公表値で予約";
    }

    public static String confirmNo() {
        return "やめる";
    }

    public static String back() {
        return "戻る";
    }

    public static String listHint() {
        return "クリックで売買";
    }

    public static String newsTitle() {
        return "市場NEWS板";
    }

    public static String newsEmpty() {
        return "まだ市場NEWSはありません";
    }

    public static String newsNotifyLabel(boolean enabled) {
        return enabled ? "NEWS通知: ON" : "NEWS通知: OFF";
    }

    public static String newsNotifyToggled(boolean enabled) {
        return enabled ? "市場NEWS通知を ON にしました" : "市場NEWS通知を OFF にしました";
    }

    public static String newsChatLine(String headline) {
        return "[市場NEWS] " + headline + "（/kabu news で一覧）";
    }

    public static String newsActionBar(String headline) {
        return "[市場速報] " + headline;
    }

    public static String sectorAndRegime(MarketCatalog.Sector sector, MarketRegime regime) {
        if (sector == null || sector == MarketCatalog.Sector.FX) {
            return "";
        }
        return "業種: " + sector.label() + " / 相場: " + (regime == null ? MarketRegime.NORMAL.label() : regime.label());
    }

    public static String limitBuyReserved(String name, long amountMinor, long targetUnitMinor, long feeMinor) {
        return "指値買いを予約した "
                + name
                + " "
                + MarketMath.formatMinor(amountMinor)
                + "（目標 "
                + MarketMath.formatMinor(targetUnitMinor)
                + " 以下・手数料 "
                + MarketMath.formatMinor(feeMinor)
                + "）";
    }

    public static String limitSellReserved(String name, long amountMinor, long targetUnitMinor) {
        return "指値売りを予約した "
                + name
                + " "
                + MarketMath.formatMinor(amountMinor)
                + "（目標 "
                + MarketMath.formatMinor(targetUnitMinor)
                + " 以上）";
    }

    public static String stopSellReserved(String name, long amountMinor, long targetUnitMinor) {
        return "逆指値売りを予約した "
                + name
                + " "
                + MarketMath.formatMinor(amountMinor)
                + "（目標 "
                + MarketMath.formatMinor(targetUnitMinor)
                + " 以下）";
    }

    public static String limitCancelled(String name, long amountMinor) {
        return "指値を取り消した " + name + " " + MarketMath.formatMinor(amountMinor);
    }

    public static String limitExpired(String name, long amountMinor) {
        return "指値が期限切れになりました " + name + " " + MarketMath.formatMinor(amountMinor);
    }

    public static String limitCountCap(int max) {
        return "指値・逆指値の上限件数（" + max + "件）に達しています";
    }

    public static String limitTypeLabel(MarketBook.LimitType type) {
        if (type == null) {
            return "指値";
        }
        return switch (type) {
            case LIMIT_BUY -> "指値買い";
            case LIMIT_SELL -> "指値売り";
            case STOP_SELL -> "逆指値売り";
        };
    }

    public static String limitUsage() {
        return "使い方: /kabu limit <buy|sell> <銘柄> <コイン> <目標株価>  /  /kabu limit list  /  /kabu limit cancel <ID|銘柄>";
    }

    public static String stopUsage() {
        return "使い方: /kabu stop sell <銘柄> <コイン> <目標株価>";
    }

    public static String dividendReceived(long amountMinor, int instrumentCount) {
        return "日次配当を受け取りました +" + MarketMath.formatMinor(amountMinor) + "（対象 " + instrumentCount + "銘柄）";
    }

    public static String specialDividendReceived(String instrumentName, long amountMinor) {
        return "決算特別配当を受け取りました（" + instrumentName + "）+" + MarketMath.formatMinor(amountMinor);
    }

    public static String dividendTitle() {
        return "日次配当（毎日 02:00 JST）";
    }

    public static String adminDividendDone(String dayKey, int players, long totalMinor) {
        return "日次配当を処理した（" + dayKey + " / 対象 " + players + "名 / 合計 " + MarketMath.formatMinor(totalMinor) + "）";
    }

    public static String adminPriceUsage() {
        return "使い方: /kabu admin price <架空銘柄> <株価>";
    }

    public static String adminPriceSet(String name, long unitMinor) {
        return "検証用の株価を入れた " + name + " " + MarketMath.formatMinor(unitMinor);
    }

    public static String adminNewsUsage() {
        return "使い方: /kabu admin news <見出し> | <本文>";
    }

    public static String adminNewsPublished(String headline) {
        return "市場NEWSを投稿した: " + headline;
    }

    public static String help7() {
        return "/kabu limit <buy|sell> <銘柄> <額> <目標>  /  /kabu stop sell <銘柄> <額> <目標>  /  /kabu news [notify on|off]  /  /kabu dividend";
    }

    public static String help8() {
        return "/kabu board buy <1x1|2x2|4x4|6x2|2x6> [銘柄]  /  /kabu board list|set|remove（壁掛けリアルタイム株価ボード）";
    }

    public static String boardUsage() {
        return "使い方: /kabu board buy <1x1|2x2|4x4|6x2|2x6> [銘柄|auto]  /  /kabu board list  /  /kabu board set <ID|near> <銘柄|auto|10m|1h|1d|candle|line>  /  /kabu board remove <ID|near>";
    }

    public static String adminBoardUsage() {
        return "使い方: /kabu admin board <give <player> <1x1|2x2|4x4|6x2|2x6> [銘柄]|list|remove <ID|near>|refresh>";
    }

    public static String help9() {
        return "/kabu perk [銘柄]  /  /kabu rank  /  /kabu earnings（株主優待・筆頭株主番付・定期決算）";
    }

    public static String perksTitle() {
        return "株主優待（1日1社1回・02:00リセット）";
    }

    public static String rankingTitle() {
        return "筆頭株主＆投資家番付";
    }

    public static String earningsTitle() {
        return "決算スケジュール＆実績";
    }

    public static String perkUsage() {
        return "使い方: /kabu perk [list | claim <架空銘柄> | <架空銘柄>]";
    }

    public static String adminEarningsUsage() {
        return "使い方: /kabu admin earnings <preview <架空銘柄> | announce <架空銘柄> [beat_big|beat|inline|miss]>";
    }

    public static String adminPerkUsage() {
        return "使い方: /kabu admin perk reset <player>";
    }

    public static String perkRefuse(MarketPerks.Eligibility eval, MarketRules rules) {
        if (eval == null) {
            return "株主優待を受け取れません";
        }
        return switch (eval.reason()) {
            case DISABLED -> "いまは株主優待を利用できません";
            case UNKNOWN -> "その銘柄はありません";
            case FICTION_ONLY -> "株主優待は架空8社のみ対象です（為替は対象外）";
            case NO_POSITION -> "この会社の株を保有していません（基準額 "
                    + MarketMath.formatMinor(eval.requiredMinor()) + " 以上）";
            case BELOW_MIN_BASIS -> "保有基準額が不足しています（現在 "
                    + MarketMath.formatMinor(eval.basisMinor())
                    + " / 必要 "
                    + MarketMath.formatMinor(eval.requiredMinor())
                    + " 以上）";
            case HOLD_TIME_SHORT -> "継続保有時間が足りません（あと " + formatDurationShort(eval.holdRemainingMs()) + "）";
            case ALREADY_CLAIMED -> "本日のこの会社の株主優待は受取済みです（翌 02:00 JST リセット）";
            case DISALLOWED_WORLD -> "このワールドでは株主優待を発動できません";
            case OK -> "";
        };
    }

    public static String perkClaimed(MarketPerks.PerkDef def, MarketPerks.Tier tier) {
        return "【株主優待】" + def.companyName() + "「" + def.perkTitle() + "」（" + tier.label() + "）を発動: " + def.summarizeEffects(tier);
    }

    public static String formatDurationShort(long ms) {
        long totalMin = Math.max(1L, (ms + 59_999L) / 60_000L);
        long hours = totalMin / 60L;
        long mins = totalMin % 60L;
        if (hours > 0L && mins > 0L) {
            return hours + "時間" + mins + "分";
        }
        if (hours > 0L) {
            return hours + "時間";
        }
        return mins + "分";
    }
}
