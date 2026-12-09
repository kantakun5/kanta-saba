package dev.fugu.jobs;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.hub.HubPanelView;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Pure-Java view builder for the {@code tax} inline companion panel. */
final class JobsTaxPanelBuilder {
    static final String ENTRY_ID = "tax";
    static final String TITLE = "職業収入と累進税";
    static final String SUBTITLE = "本日の Jobs 収入と累進税率（毎日 02:00 JST リセット）";

    private JobsTaxPanelBuilder() {}

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                "fugu.tax.use",
                "職業税情報を閲覧する権限がありません");
    }

    static HubPanelView buildView(
            JobsTaxSettings settings,
            JobsDailyIncomeService.Snapshot snap,
            Duration untilReset) {
        return buildView(
                settings,
                snap,
                untilReset,
                java.util.OptionalLong.empty(),
                TreasurySettings.defaults(settings.scale()).goalMinor(),
                java.util.Optional.empty(),
                System.currentTimeMillis());
    }

    static HubPanelView buildView(
            JobsTaxSettings settings,
            JobsDailyIncomeService.Snapshot snap,
            Duration untilReset,
            java.util.OptionalLong treasuryBalOpt,
            long treasuryGoalMinor,
            java.util.Optional<TreasuryStateStore.ActiveBoost> activeBoostOpt,
            long nowMs) {
        int scale = settings.scale();
        long grossMinor = snap == null ? 0L : Math.max(0L, snap.grossMinor());
        long taxMinor = snap == null ? 0L : Math.max(0L, snap.taxMinor());
        List<JobsBracketTax.Bracket> brackets = settings.brackets();

        int activeIdx = activeBracketIndex(grossMinor, brackets);
        int activeRateBps = activeIdx >= 0 ? brackets.get(activeIdx).rateBps() : 0;
        String activeRateText = JobsBracketTax.percent(activeRateBps);

        String rateValue;
        String rateTone;
        String nextValue;
        String nextTone;
        String statusBadge;
        String statusTone;

        if (!settings.enabled()) {
            rateValue = "無効 (0%)";
            rateTone = HubPanelView.TONE_INFO;
            nextValue = "税制無効";
            nextTone = HubPanelView.TONE_INFO;
            statusBadge = "税制無効";
            statusTone = HubPanelView.TONE_INFO;
        } else {
            rateValue = activeRateText;
            rateTone = activeRateBps > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;
            JobsBracketTax.NextStage next = JobsBracketTax.nextStage(grossMinor, brackets);
            if (next == null) {
                nextValue = "最高段階";
                nextTone = HubPanelView.TONE_WARN;
            } else {
                nextValue =
                        JobsTaxMessages.coins(next.remainingMinor(), scale)
                                + " コイン ("
                                + JobsBracketTax.percent(next.nextRateBps())
                                + ")";
                nextTone = HubPanelView.TONE_INFO;
            }
            if (grossMinor == 0L) {
                statusBadge = "本日収入なし";
                statusTone = HubPanelView.TONE_INFO;
            } else {
                statusBadge = "適用税率 " + activeRateText;
                statusTone = activeRateBps > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;
            }
        }

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "本日の職業収入",
                                JobsTaxMessages.coins(grossMinor, scale) + " ふぐコイン",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("現在の税率", rateValue, rateTone),
                        new HubPanelView.Metric("次の税率まで", nextValue, nextTone),
                        new HubPanelView.Metric(
                                "次回リセット", formatReset(untilReset), HubPanelView.TONE_INFO));

        List<HubPanelView.Row> bracketRows = new ArrayList<>();
        long prevMinor = 0L;
        for (int i = 0; i < brackets.size(); i++) {
            JobsBracketTax.Bracket b = brackets.get(i);
            String rangeLabel = formatRange(prevMinor, b.upToMinorInclusive(), scale);
            String pct = JobsBracketTax.percent(b.rateBps());
            boolean isActive = settings.enabled() && i == activeIdx;
            String rowTone =
                    isActive
                            ? (b.rateBps() > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK)
                            : HubPanelView.TONE_INFO;
            bracketRows.add(
                    new HubPanelView.Row(
                            rangeLabel, pct, isActive ? "現在の適用段階" : "", rowTone));
            prevMinor = b.upToMinorInclusive();
        }

        int treasuryPct = settings.treasuryShareBps() / 100;
        int burnPct = 100 - treasuryPct;
        List<HubPanelView.Row> summaryRows =
                List.of(
                        new HubPanelView.Row(
                                "本日の納税額",
                                JobsTaxMessages.coins(taxMinor, scale) + " ふぐコイン",
                                "累進限界税率方式で算出",
                                taxMinor > 0L ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "税収の使途",
                                "国庫 " + treasuryPct + "% / 焼却 " + burnPct + "%",
                                "サーバー経済安定化のために配分されます",
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Row> treasuryRows = new ArrayList<>();
        if (treasuryBalOpt != null && treasuryBalOpt.isPresent()) {
            long bal = Math.max(0L, treasuryBalOpt.getAsLong());
            String gauge = TreasuryStateStore.formatGauge(bal, treasuryGoalMinor, 8);
            treasuryRows.add(
                    new HubPanelView.Row(
                            "サーバー国庫残高",
                            JobsTaxMessages.coins(bal, scale) + " ふぐコイン",
                            "目標 " + JobsTaxMessages.coins(treasuryGoalMinor, scale) + " " + gauge,
                            HubPanelView.TONE_OK));
        }
        if (activeBoostOpt != null && activeBoostOpt.isPresent()) {
            TreasuryStateStore.ActiveBoost b = activeBoostOpt.get();
            treasuryRows.add(
                    new HubPanelView.Row(
                            "★ 国庫ブースト発動中",
                            "Jobs +" + JobsBracketTax.percent(b.bonusBps()),
                            "残り予算 "
                                    + JobsTaxMessages.coins(b.remainingMinor(), scale)
                                    + " / 残り "
                                    + b.remainingMinutes(nowMs)
                                    + "分",
                            HubPanelView.TONE_OK));
        }
        treasuryRows.add(
                new HubPanelView.Row(
                        "サーバー主要税率",
                        "/pay・/trade 0% / 看板店・フリマ 2%",
                        "株・FX 0.5% — 詳細は /treasury で確認",
                        HubPanelView.TONE_INFO));

        List<HubPanelView.Section> sections =
                List.of(
                        new HubPanelView.Section("累進税率テーブル", List.copyOf(bracketRows)),
                        new HubPanelView.Section("本日の納税サマリー", summaryRows),
                        new HubPanelView.Section("サーバー国庫・還元", List.copyOf(treasuryRows)));

        return new HubPanelView(
                ENTRY_ID,
                TITLE,
                SUBTITLE,
                statusBadge,
                statusTone,
                metrics,
                sections,
                List.of(),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    static int activeBracketIndex(long grossMinor, List<JobsBracketTax.Bracket> brackets) {
        if (brackets == null || brackets.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < brackets.size(); i++) {
            long hi = brackets.get(i).upToMinorInclusive();
            if (hi == Long.MAX_VALUE || grossMinor <= hi) {
                return i;
            }
        }
        return brackets.size() - 1;
    }

    static String formatReset(Duration remaining) {
        long hours = 0L;
        int minutes = 0;
        if (remaining != null && !remaining.isNegative()) {
            hours = remaining.toHours();
            minutes = remaining.toMinutesPart();
        }
        return hours + "時間" + minutes + "分 (02:00 JST)";
    }

    private static String formatRange(long prevMinor, long upToMinorInclusive, int scale) {
        if (prevMinor <= 0L) {
            if (upToMinorInclusive == Long.MAX_VALUE) {
                return "全収入";
            }
            return "0 〜 " + JobsTaxMessages.coins(upToMinorInclusive, scale) + " ふぐコイン";
        }
        String low = JobsTaxMessages.coins(prevMinor, scale);
        if (upToMinorInclusive == Long.MAX_VALUE) {
            return low + " ふぐコイン超";
        }
        return low + " 超 〜 " + JobsTaxMessages.coins(upToMinorInclusive, scale) + " ふぐコイン";
    }
}
