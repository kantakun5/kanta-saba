# B-253 独立パトロール 2 — 大釜クラフト・ガイド GUI・テスト

- **実施日**: 2026-12-18
- **担当モデル**: `meta/muse-ember-1.1#max`（Read-Only / 静的レビュー、Gradle 未実行）
- **対象**: commit `e2b9e755`（`RecipeMatcher`, `CauldronCookingManager`, `CookCompletionCallback`, `FuguCookingPlugin`, `CookingGui`, 関連テスト）
- **判定**: **PASS（P0: 0 / P1: 0 / P2: 2 / P3: 4）**

## 指摘一覧

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | `CauldronCookingManager.java:476-485,594-655` / `FuguCookingPlugin.java:2110-2123` | 煮込み完了（時間・空バケツ・産出数）・XP10・図鑑非登録の経路に単体テストなし（静的レビューでは正しい） | ライブテストで代表＋aged_cheese 回帰確認（実施済み）。将来はマネージャー分岐の単体テスト追加 |
| P2 | `CookingGui.java:339-373,688-725` | ページ送り・タブ切替 page リセット・クリック経路の単体テストなし（静的ヘルパーのみ検証、ライブテストで3ページ確認済み） | `Holder` の単体テストまたはライブ必須確認 |
| P3 | `CookingGui.java:754-756,682,731` | ガイド文言の細かな揺れ（たこ/えび/ほたての Looting 省略、見出し「採取36種」に大釜クラフト含む、列挙順ソート） | ロア追記・見出し「採取/討伐/クラフト36種」へ統一 |
| P3 | `B253...Test.java:430-437` | 標準料理との衝突テストがサブ優先順序に依存気味 | `matchesMultiset` 直接アサーション追加 |
| P3 | `B253...Test.java:407-416` | 誤器具/シーズニング併用の kind 検証が代表のみ | 全器具×全シーズニングへ拡張（任意） |
| P3 | `CauldronCookingManager.java:619-624` | `recipe==null` 時の aged_cheese 無言フォールバック（到達不能） | 警告ログ追加（任意） |

## 確認した具体的事実

- 大釜サブレシピ10種（材料 multiset・産出数・煮込み 1.6s/2.4s）は §1-3 と完全一致。順不同、WHEAT×2、BREAD 単品、シーズニング併用時の非サブ化、既存 `AGED_CHEESE_SUB_RECIPE` 互換維持。
- 標準料理40種と衝突なし（双方向テスト済み）。空バケツ返却は牛乳使用3種のみ、XP10・図鑑非登録・★3ジャーナル対象外、キャンセル/ログアウト/停止時は既存返金経路を共用。
- ガイド48件（種12＋非作物36）が18枠×3ページ（18/18/12）でスロット27〜44に配置、下部バー45〜53と非競合。タブ切替で page=0、RANK/CHEF は1ページ固定維持。
- 既存 DEX/AI_DEX/SHOP のページ挙動・既存 UI 作法（`createDisplayModelItem`/PDC/italics）に回帰なし。実装側の不具合は検出されなかった。
