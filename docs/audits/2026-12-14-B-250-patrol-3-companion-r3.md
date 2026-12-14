# B-250 独立 Read-Only パトロール監査レポート（R3・Vision QA P0/P1 解消差分）

- **実施日**: 2026-12-14
- **担当**: 独立 Read-Only パトロール担当（R3・新規セッション、ソースコード編集なし・Gradle 実行なし）
- **対象計画書**: `docs/batches/B-250-FRIEND-FISH-TEXTURES.md`
- **前回指摘**: `docs/audits/2026-12-14-B-250-visual-qa.md` [P0-1]（紫黒チェック全画面）/ [P1-1]（マイルストーンチップ文字切れ 5/6）/ [P2-1]（選択中チップ低コントラスト）
- **確認範囲（本レポートの判定対象）**: 下記2ファイルの修正差分のうち指定観点のみ
- **総合判定**: **FAIL**（ファイル1 PASS / ファイル2 FAIL。`P0=0 / P1=1 / P2=1`）

| # | 対象 | 観点 | 結果 |
|---|---|---|---|
| 1 | `FishingUiBotScenario.java` | パック自動受諾・適用判定・オーバーレイゲート・デッドロック回避・クリーンアップ保証 | **PASS**（P0/P1/P2 なし） |
| 2 | `FishingTerminalScreen.java` | `renderMilestoneStrip` 幅実測フィット3段階・高コントラスト・ホバーツールチップ維持・非ネオン準拠 | **FAIL**（P1 1件残存・P2 1件） |

---

## 1. `FishingUiBotScenario.java` — PASS

- **自動受諾 `acceptPackConfirmIfOpen`（L1595-1645）**: 旧 `dismissPackConfirmIfOpen`（「いいえ」を押して拒否＝P0 の根本原因）を置換。decline 系（いいえ/拒否/`no` 完全一致/decline/キャンセル/cancel/disconnect/切断）を除外し、accept 系（はい/yes/proceed/accept/download/承諾/同意）を優先、無ければ最初の非 decline ボタンへフォールバックする。受諾時に `packAccepted=true`＋`tickWait≥40` を記録。`CookingUiBotScenario.acceptPackConfirmIfOpen`（同 L2218-2267）と同型で、`download` キーワード追加分のみ Fishing 側が手厚い。
- **適用判定 `isFishingResourcePackLoaded`（L1576-1587）**: `overlay==null` かつ `fugu_fishing:textures/item/fish_funa.png` がリソースマネージャに存在する場合のみ真。Cooking 版（`items/cafe_counter.json`）と同型の「実適用」判定で、プロンプト受諾だけでは先へ進まない。
- **読込待ち（tickJoinAndPrepare、L305-333）**: 1000 tick 上限付きで適用完了まで待機（100 tick 毎にログ、超過時は `packAccepted`/オーバーレイ名付きで例外）。上限超過も静かに止まらず failAndStop 経由でクリーンアップ＋レポートが残る。
- **デッドロック回避**: 受諾は `onEndTick` で `runTick` より前に毎 tick 実行される（L207-209）ため、`tickJoinAndPrepare` の画面ガード（L286）に阻まれず立入直後のプロンプトも受諾できる。オーバーレイゲート（L217-232）は `packLoaded` 確定後のみ有効（到着前は JOIN 処理が動ける）、ゲートループもハードタイムアウト（L196-199、ゲートより前段）で 220 秒で打ち切られる。
- **オーバーレイゲート（L217-232）**: `packLoaded` 後・CLEANUP/FINISH/DONE 以外の全フェーズで、オーバーレイactive またはパック未適用の間は保持し `overlayClearTicks=0`（CLEAN_FRAME_WAIT 時は `cleanTicks` もリセットして撮り直し保証）、クリア後 40 tick 安定化してから再開する。Cooking 版ゲートとの差異は `showcaseMode` 条件のみで、本シナリオに mode 概念がないため同等と判定する。
- **クリーンアップ保証**: ゲートは CLEANUP/FINISH/DONE を除外するため `tickCleanup`（L967-977：画面クローズ・表示物除去＝`placedDisplayIds`∪スナップショット表示物 L1010-1024・ステージ復旧）はオーバーレイに阻まれない。失敗経路もゲート外で `failFlushTicks`（L178-190）→`bestEffortCleanup`（L1435-1454、接続ガード付き）→`shutdownClient` が保証され、表示物 ID 再取得窓（L1418-1431）も維持されている。

→ 対象観点に P0/P1/P2 なし。Vision QA [P0-1] のボット側根本原因（拒否していた）は解消されたことを確認（実機でのパック適用・再撮影は別途実機検証担当の領域）。

## 2. `FishingTerminalScreen.java` — FAIL（P1 残存）

### [P1-1] マイルストーン未受取チップの文字切れが 30/35/45/56 で残存

- 3段階候補（L802-814）と実測幅選択（L817：`font.width(candidate) <= w - 4`）自体は導入されたが、表示時に `trim(label, w - 6)`（L828、実体 L1922-1935）を再適用するため、**幅が (w-6, w-4] の候補は「選択→再省略」** になる。
- デフォルト幾何（`FishingLayoutMath`：442 面＝138+4+300、INNER_PAD 6 / WELL_PAD 4）ではストリップ幅 280px、チップは 44px×5＋末尾 45px。選択閾値 40/41px に対し trim 閾値は 38/39px。
- フォント幅の実測根拠（26.2 同梱 jar 静的検証）：数字・`k`・`¥` の advance は 6（ascii/nonlatin スプライト走査で右端不透明列 4 → `BitmapProvider$Definition.getActualGlyphWidth`=5、`advance`=5+1=6 を javap で確認）、space=4（`space.json`）、全角（種/受/取）=8、`…`=8。報酬額は `FishingConfig.defaultMilestones`（2k/5k/12k/30k/40k/60k）＋`formatMilestoneCompact`（L1859-1865）で確定。

| チップ | 状態 | 候補の実測幅 | 結果 |
|---|---|---|---|
| 10 | 未受取 | `10種 ¥2k`=42 ✗ → `10 ¥2k`=34 | 両閾値内 ✔ 表示 |
| 20 | 未受取 | `20種 ¥5k`=42 ✗ → `20 ¥5k`=34 | ✔ 表示 |
| 30 | 未受取 | `30種 ¥12k`=48 ✗ → `30 ¥12k`=**40**（選択閾値 40 以下で選択） | trim 38 超え → **`30 ¥1…`** |
| 35 | 未受取 | `35 ¥30k`=**40** | → **`35 ¥3…`** |
| 45 | 未受取 | `45 ¥40k`=**40** | → **`45 ¥4…`** |
| 56 | 未受取 | `56 ¥60k`=**40**（末尾 w=45、選択閾値 41） | trim 39 超え → **`56 ¥6…`** |
| （例）20 | 受取可 | `20種 受取!`=42 ✗ → `20 受取!`=34 | ✔ 表示 |
| （例）10 | 受取済 | `10種 ✓`=32（第1候補） | ✔ 表示 |

- よって [P1-1] は受取済／受取可では解消したが、**未受取の 30/35/45/56 ではチップ上で報酬額が判読できない症状が残存**し、`02-fishing-dex.png` 再撮影でも切断が再現する見込み。ホバー詳細（後述）で補完可能とはいえ、要件「チップ上で種数と報酬額が判読できる」には未達のため P1 とする。
- 解消方向（参考）：選択閾値を trim と同じ `w - 6` に揃える（第3候補 `30 12k`=34px は 38 以下で収まる）か、trim 側を `w - 4` に合わせる。

### 高コントラスト配色 — PASS

- 受取可チップは `INK_AMBER`（0xFF7A3B00）→`INK_DARK_AMBER`（0xFF5A2B00、L826）へ濃色化し、`PARCHMENT_BG`（0xFFECE4D0）／ホバー時 `SLOT_TILE_HOVER`（0xFFDAD4C2）に `TAB_ACTIVE_GOLD` 枠を組み合わせており、Vision QA [P2-1] の対象チップを改善している。受取済 `TEXT_ON_DISABLED`（0xFF333333 on `CARD_BG_DISABLED` 0xFFA4A4A4）は既存踏襲の完了状態の減衰表現、未受取 `INK_PRIMARY`（0xFF1E1E1E on `CARD_BG` 0xFFC6C6C6）は高コントラスト。いずれも `McUiPalette` 定数のみで新規の生 hex はなく、非ネオン準拠も維持されている。

### ホバーツールチップ維持 — PASS

- 全チップに無条件で `hoverTooltips.add(...)`（L841）され、`buildMilestoneTooltip`（L1569-1586）が種数・全額（`formatComma`）・特典称号・状態（受取済／クリック受取／残り種数）を保持している。省略時もホバーで全額確認できる（ただし上記 P1 のとおりチップ面での判読は別問題）。

### [P2-1] 空状態文言がデフォルト幅でも省略され得る

- `milestones` 空時の案内文（L762-768、新文言「10 / 20 / 30 / 35 / 45 / 56種で報酬解放」）は全角・数字・記号込みで概算 276px となり、上限 `strip.width - 12` = 268px（デフォルト幅）を超えて末尾が `…` で省略され得る。サーバー設定で milestones が空のときのみ到達する低頻度経路のため P2 とする。

---

## P0（致命）— 0件

なし（対象2ファイルの指定観点内）。

## P1（要修正）— 1件

- **[P1-1]** `FishingTerminalScreen.renderMilestoneStrip`：選択閾値（`w-4`）と trim 閾値（`w-6`）の 2px 不整合により、未受取の 30/35/45/56 チップが再省略される（上記表参照）。Vision QA [P1-1] は部分解消に留まる。

## P2（軽微）— 1件

- **[P2-1]** `FishingTerminalScreen.renderMilestoneStrip` 空状態文言の末尾省略（概算 276px > 上限 268px、デフォルト幅時）。

## スコープ注記

- 本判定は指定2ファイルの指定観点のみに対するものである。同じ差分内の bot の seed コマンド追加・dex 閾値 56 化、および Terminal の `resolveFishStack(fishId, material)` 化は対象観点外として判定していない（呼び出し先 `FishingCustomModels.MODEL_NAMESPACE` / `modelPathForFishId` の存在のみ spot-check 済み）。
- Gradle・実機再撮影は指示どおり実行していない。チップ幅の数値は 26.2 同梱 jar のフォント定義・スプライト・クラス実装からの静的実測換算に基づく。P1-1 の最終確定には実機 `02-fishing-dex.png` 再撮影での目視確認を推奨する（静的換算では再現見込み）。
- パトロールによるソース変更なし（本レポートの新規作成のみ）。
