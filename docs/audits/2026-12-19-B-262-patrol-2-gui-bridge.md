# B-262 独立パトロール 2 — チェスト GUI・コマンド・Companion ブリッジ・シナリオ

- **実施日**: 2026-12-19
- **担当モデル**: `opencode-go/muse-ember-1.1#max`（Read-Only / 静的レビュー）
- **初回対象**: commit `31cde255`（差分 base `4481bb5a`） / 修正後再確認: `93115e2c`
- **初回判定**: **PASS — P0: 0 / P1: 0 / P2: 1 / P3: 6**

## 指摘一覧と対応

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| **P2** | `CookingCompanionBridge.java:2115-2141` | 種アイテムの `lockedByTrader/unlocked/lockedReason/description` が `config.requireFoodTraderUnlock` を無視し、`false` 設定時にサーバー購入可なのにUIロック表示 | `93115e2c` で `seedUnlocked = !gated || foodUnlocked` を全ロック系フィールドと description に反映。`shopSection` 統合テスト追加 |
| P3 | `CookingGui.java:914-921` / Bridge | `chargeSeed`・Bridge `proceed` の同期例外（LinkageError含む）で inFlight が残る可能性 | `93115e2c` で `RuntimeException | LinkageError` 捕捉＋ロック解放 |
| P3 | Bridge/GUI/Command | DB失敗時に `completed=false` で「納品できます」表示になり得る（実購入はサービス再検証で未消費） | 表示のみのためP3記録（消費・課金リスクなし） |
| P3 | `CookingCompanionBridge.java:1657` | スナップショット肥大化（guide48＋seed12＋ingredientSources） | クライアント側でフルサイズ encode 39,421B < 131,072B をテスト固定 |
| P3 | Bridge callback + afterChange | 完了時 refresh が二重実行（無害） | 任意最適化として記録 |
| P3 | `B262BridgeContractTest` | 種/依頼ルーティング・shopSection統合の検証不足 | `93115e2c` で `shopSection` 統合・契約テストを追加。privateルーティングはサービス/委譲テストで補完 |
| P3 | `CookingGui.java:1221-1227` | SEEDS画面でボトムバーのタブハイライト・ページ表示が不自然 | `93115e2c` で SEEDS 時 SHOP active 扱い＋page(0)リセット |

## 確認した具体的事実

- チェスト GUI: 既存54枠・既存タブ・既存配置（調味料10/12/14、器具16/19/21/23/25、ガイド26、要素27..44、ページ送り45..53）不変。新規は空き slot0（本日の依頼）・slot8（種ショップ導線）のみ。種ショップ画面は種9..20＋戻る22で非競合。`b253-cooking-ingredients` の3ページ・スロット検証・`page:next` を壊さない。
- 種購入: `require-food-trader-unlock=true` は `isFoodTraderUnlockedAsync` 失敗/不在/false で fail-closed（課金前拒否）、`false` は常時可。連打は inFlight で拒否、オフライン/死亡/停止時は pending delivery（種は `seed` kind、復元対応）。
- `/cook guide [page]` 1〜3クランプ・補完/ヘルプ追加、`/cook daily` の案内内容、`/cook admin status` の `daily_request=<id> required=3 rewardCoins=250` 形式を確認。
- Companion スナップショット: `shop.items` の種12件は調味料/器具と同一20フィールド、`dailyRequest` 11フィールド、ルート `guide` 48件、`classicDex.items[].ingredientSources` が `ingredients` と同順・同数。`handleShopBuy` の `daily_request`→`seed:`→`seasoning:`→器具strict v2の分岐順で既存契約不変。
- 停止時: Bridge await→GUI await→daily await→DBクローズの順で上限付き待機。配線は `FuguCookingPlugin` でGUI/Bridge生成後に完了。
- シナリオ `b262-cooking-gathering.mjs`: 表示文言・代表項目・PDCキー・残高差分・完了カード・二重クリック検証が実装と一致。FUGU_B262_BOT切替とDBクリア手順を明記。既存 b185/b253 の探索前提と非衝突。

## 再パトロール（修正後 `93115e2c`）

- **判定: PASS — P0: 0 / P1: 0 / P2: 0 / P3: 5**
- 前回 P2 解消: `seedUnlocked = !gated || foodUnlocked` を種アイテムの `lockedByTrader/unlocked/description/traderLocationHint/lockedReason` に反映。既定 true は従来と同一、器具・調味料は不変。クライアントのロック判定と一致。
- 確認: `shopSection`/`dailyRequest`/`guide`/`ingredientSources` のサーバー⇔クライアントJSON契約一致、フルサイズ39,421B < 131,072B、种子購入の例外捕捉＋inFlight解放、完了TX→即時配信/保留、停止時await順、SEEDS画面ページ/ハイライト、コマンド互換、保護対象・他レーン非混入。
- 残置 P3: REFUNDED行が「納品可」に見える表示（クリック後サーバー拒否で消費・課金なし）、種の100C文言の設定固定、即時配信時の「オフライン中のショップ購入品」通知、gate-off時の調味料テスト1点、`fugu-cooking` 側ガイド文言とgate設定の表示差。
