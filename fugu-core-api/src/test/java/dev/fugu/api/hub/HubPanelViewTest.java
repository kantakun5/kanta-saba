package dev.fugu.api.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HubPanelViewTest {
    @Test
    void hubPanelRequestNormalizesAndValidatesPlayerId() {
        assertThrows(
                NullPointerException.class,
                () -> HubPanelRequest.inspect(null, "Taro", "fugu_mailbox"));

        UUID id = UUID.randomUUID();
        HubPanelRequest inspect = HubPanelRequest.inspect(id, null, null);
        assertEquals(id, inspect.playerId());
        assertEquals("", inspect.playerName());
        assertEquals("", inspect.entryId());
        assertEquals("", inspect.actionId());
        assertFalse(inspect.hasAction());

        HubPanelRequest action = HubPanelRequest.action(id, "Taro", "fugu_claim", "claim_all");
        assertTrue(action.hasAction());
        assertEquals("claim_all", action.actionId());
        assertEquals("", action.input());
        assertFalse(action.hasInput());
        assertFalse(HubPanelRequest.action(id, "Taro", "fugu_claim", null).hasAction());

        HubPanelRequest withInput = HubPanelRequest.action(id, "Taro", "fugu_pay", "set_amount", "150");
        assertTrue(withInput.hasAction());
        assertTrue(withInput.hasInput());
        assertEquals("150", withInput.input());
        assertFalse(HubPanelRequest.action(id, "Taro", "fugu_pay", "set_amount", null).hasInput());
    }

    @Test
    void normalizesTonesStylesAndNullFields() {
        assertEquals(HubPanelView.TONE_OK, HubPanelView.normalizeTone("ok"));
        assertEquals(HubPanelView.TONE_WARN, HubPanelView.normalizeTone(" WARN "));
        assertEquals(HubPanelView.TONE_DANGER, HubPanelView.normalizeTone("danger"));
        assertEquals(HubPanelView.TONE_INFO, HubPanelView.normalizeTone("unknown"));
        assertEquals(HubPanelView.TONE_INFO, HubPanelView.normalizeTone(null));

        assertEquals(HubPanelView.STYLE_PRIMARY, HubPanelView.normalizeStyle("primary"));
        assertEquals(HubPanelView.STYLE_DANGER, HubPanelView.normalizeStyle(" DANGER "));
        assertEquals(HubPanelView.STYLE_SECONDARY, HubPanelView.normalizeStyle("other"));
        assertEquals(HubPanelView.STYLE_SECONDARY, HubPanelView.normalizeStyle(null));

        HubPanelView.Metric defaultMetric = new HubPanelView.Metric("件数", "3");
        assertEquals(HubPanelView.TONE_INFO, defaultMetric.tone());
        HubPanelView.Metric nullMetric = new HubPanelView.Metric(null, null, "invalid");
        assertEquals("", nullMetric.label());
        assertEquals("", nullMetric.value());
        assertEquals(HubPanelView.TONE_INFO, nullMetric.tone());

        HubPanelView.Row shortRow = new HubPanelView.Row("項目", "値", "warn");
        assertEquals("", shortRow.subtext());
        assertEquals(HubPanelView.TONE_WARN, shortRow.tone());

        HubPanelView.Action defaultAction = new HubPanelView.Action("act", "実行", null);
        assertEquals(HubPanelView.STYLE_SECONDARY, defaultAction.style());
        assertTrue(defaultAction.enabled());

        HubPanelView blank =
                new HubPanelView(
                        null, null, null, null, "bogus", null, null, null, null, null, false);
        assertEquals("", blank.entryId());
        assertEquals("", blank.title());
        assertEquals("", blank.subtitle());
        assertEquals("", blank.statusBadge());
        assertEquals(HubPanelView.TONE_INFO, blank.statusTone());
        assertEquals(List.of(), blank.metrics());
        assertEquals(List.of(), blank.sections());
        assertEquals(List.of(), blank.actions());
        assertEquals("", blank.notice());
        assertEquals(HubPanelView.TONE_INFO, blank.noticeTone());
        assertFalse(blank.refreshDashboard());
    }

    @Test
    void clampsListsAndReturnsImmutableDefensiveCopies() {
        List<HubPanelView.Metric> metrics = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            metrics.add(new HubPanelView.Metric("M" + i, String.valueOf(i)));
        }
        List<HubPanelView.Row> rows = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            rows.add(new HubPanelView.Row("R" + i, String.valueOf(i), HubPanelView.TONE_INFO));
        }
        List<HubPanelView.Section> sections = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            sections.add(new HubPanelView.Section("S" + i, rows));
        }
        List<HubPanelView.Action> actions = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            actions.add(new HubPanelView.Action("a" + i, "L" + i, HubPanelView.STYLE_PRIMARY));
        }

        HubPanelView view =
                new HubPanelView(
                        "fugu_mailbox",
                        "郵便受け",
                        "サブ",
                        "未受取",
                        HubPanelView.TONE_WARN,
                        metrics,
                        sections,
                        actions,
                        "",
                        HubPanelView.TONE_INFO,
                        false);

        metrics.clear();
        rows.clear();
        sections.clear();
        actions.clear();

        assertEquals(HubPanelView.MAX_METRICS, view.metrics().size());
        assertEquals(HubPanelView.MAX_SECTIONS, view.sections().size());
        assertEquals(HubPanelView.MAX_ROWS_PER_SECTION, view.sections().get(0).rows().size());
        assertEquals(HubPanelView.MAX_ACTIONS, view.actions().size());

        assertThrows(
                UnsupportedOperationException.class,
                () -> view.metrics().add(new HubPanelView.Metric("x", "y")));
        assertThrows(
                UnsupportedOperationException.class,
                () -> view.sections().get(0).rows().add(new HubPanelView.Row("x", "y", "info")));
        assertThrows(
                UnsupportedOperationException.class,
                () -> view.actions().add(new HubPanelView.Action("x", "y", "primary")));
    }

    @Test
    void messageAndWithNoticeBuildExpectedViews() {
        HubPanelView msg =
                HubPanelView.message(
                        "fugu_packs",
                        "リソースパック",
                        "管理",
                        "メンテナンス中",
                        "warn",
                        "状態",
                        "パック",
                        "取得完了",
                        "詳細テキスト");
        assertEquals("fugu_packs", msg.entryId());
        assertEquals(HubPanelView.TONE_WARN, msg.statusTone());
        assertEquals(1, msg.sections().size());
        assertEquals(1, msg.sections().get(0).rows().size());
        assertEquals("詳細テキスト", msg.sections().get(0).rows().get(0).subtext());
        assertEquals("", msg.notice());
        assertFalse(msg.refreshDashboard());

        HubPanelView noticed = msg.withNotice("再送信しました", "ok", true);
        assertEquals("再送信しました", noticed.notice());
        assertEquals(HubPanelView.TONE_OK, noticed.noticeTone());
        assertTrue(noticed.refreshDashboard());
        assertEquals(msg.title(), noticed.title());
        assertEquals(msg.sections(), noticed.sections());

        HubPanelView.Input input = new HubPanelView.Input("金額を入力", "100", " NUMBER ", 120);
        assertEquals("金額を入力", input.placeholder());
        assertEquals("100", input.value());
        assertEquals(HubPanelView.Input.MODE_NUMBER, input.mode());
        assertEquals(64, input.maxLength());

        HubPanelView.Input defaultInput = new HubPanelView.Input(null, null, "bogus");
        assertEquals("", defaultInput.placeholder());
        assertEquals("", defaultInput.value());
        assertEquals(HubPanelView.Input.MODE_TEXT, defaultInput.mode());
        assertEquals(48, defaultInput.maxLength());

        HubPanelView.Input playerInput = new HubPanelView.Input("プレイヤー名", "Steve", "player", 0);
        assertEquals(HubPanelView.Input.MODE_PLAYER, playerInput.mode());
        assertEquals(48, playerInput.maxLength());

        HubPanelView withInput = msg.withInput(input).withNotice("更新", "ok", false);
        assertEquals(input, withInput.input());
        assertEquals("更新", withInput.notice());
        assertEquals(null, withInput.withInput(null).input());

        HubPanelView.Row actionRow = new HubPanelView.Row("送金先", "Steve", "クリックで選択", "info", "select_steve");
        assertTrue(actionRow.hasAction());
        assertEquals("select_steve", actionRow.actionId());
        assertFalse(new HubPanelView.Row("a", "b", "info").hasAction());
        assertFalse(new HubPanelView.Row("a", "b", "c", "info", null).hasAction());
        assertEquals(8, HubPanelView.MAX_ACTIONS);
    }
}
