# B-279 検証証跡置き場

Wave 3 の実機検証で得た証跡をここへ写す（手順は
[../2026-12-19-B-279-verification-plan.md](../2026-12-19-B-279-verification-plan.md) §3〜§5）。

- `run1/` `run2/`: 実クライアント `auction-gacha-ui -RequireCompanion` の各回分
  （`*.png` + `report.json` + `summary.json`。元は
  `distribution/spikes/evidence/real-client/<stamp>-<slot>-auction-gacha-ui/`）
- `live/`: 2-Bot ライブ回帰（`b175-gacha-reborn-core` / `b248-gacha-ticket-pity`）のサマリー写し

証跡のない項目は「検証済み」と記録しない（検証計画 §7）。
