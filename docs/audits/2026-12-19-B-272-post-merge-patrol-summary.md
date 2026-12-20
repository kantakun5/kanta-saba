# B-272 main 統合 再パトロール サマリ（4 体）

- 実施: 2026-12-19
- 基準: main `17073a3f` 取り込み（マージ `17052594`）＋統合修正 `a58da75e`／`8a18ae39`
- 体制: A/B/C = `ember-patrol`（Muse Ember 1.1 Max）、D = Savant 1.4 Free Max（すべて独立 Read-Only）

| 再パトロール | 対象 | VERDICT | P0 | P1 | P2 | P3 | 記録 |
|---|---|---|---:|---:|---:|---:|---|
| A | cooking 統合差分（StationListener 追加 2 件・両側変更 4 ファイル） | PASS | 0 | 0 | 0 | 1 | [post-merge-patrol-A](2026-12-19-B-272-post-merge-patrol-A.md) |
| B | potions（追加 3 件）・crafting（新規 1 件）統合差分 | PASS | 0 | 0 | 1 | 1 | [post-merge-patrol-B](2026-12-19-B-272-post-merge-patrol-B.md) |
| C | マージ全体の完全性（両側変更 7 ファイル・main/ブランチ保持・検証ツール） | PASS | 0 | 0 | 0 | 2 | [post-merge-patrol-C](2026-12-19-B-272-post-merge-patrol-C.md) |
| D | 包括監査（不変条件・移行カバレッジ・記録整合） | PASS | 0 | 0 | 0 | 5 | [post-merge-patrol-D](2026-12-19-B-272-post-merge-patrol-D.md) |
| **合計** | | **4/4 PASS** | **0** | **0** | **1** | **9** | |

## P2 と解消

- **B-P2: `BossToolCraftListener` の Core 不在時 `LinkageError` 捕捉漏れ** → `catch (RuntimeException | LinkageError ignored)` へ拡張済み（`8a18ae39`）。`:fugu-crafting:test` 169 件 PASS 再確認。他呼出箇所はロック抑止済みで fail-closed 維持。

## 残置 P3 の要点

- レポート/検証記録の件数・状態更新（対応済み）。
- `FuguCrafting` は main 追加の 14 番目 owner（固定正本の設計メモは編集せず台帳 §4.5・統合レポート・検証記録へ追記）。
- 統合 6 経路の実機未検証・専用単体 test seam なし（通知はロック抑止後・設計上は別承認の実機確認項目）。
- 台帳の互換境界件数 107 と実測 103 の差（lounge helper 集約 −4、検証記録に内訳注記）。
