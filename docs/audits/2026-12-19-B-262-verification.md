# B-262 検証レポート — 料理材料集め導線強化（種ショップ・マロンのデイリー食材依頼・食材ガイド）

- **実施日**: 2026-12-19
- **対象ブランチ**: `feat/b262-cooking-gathering`（実装＋パトロール修正 `1b8b796b`。旧 B-260 作業時の `1b8b796b` ＋ `1b8b796b` を B-262 として再採番・履歴統合。base `4481bb5a`、main 統合時 `b73c3f2c` 取込）
- **計画書**: [B-262-COOKING-GATHERING-FLOW.md](../batches/B-262-COOKING-GATHERING-FLOW.md)
- **総合判定**: **PASS** — 単体テスト **1,361件**、ライブテスト `b262-cooking-gathering`（実行時名 `b260`、改番前）2回連続 PASS・回帰 `b185-cooking` 2回連続 PASS・`b253-cooking-ingredients` 2回連続 PASS、独立パトロール4体＋再パトロール4体すべて **P0=0 / P1=0**
- **注記**: 証跡ファイル名（`...-b260-cooking-gathering.json` 形式）は改番前の実行名のまま残しています。パトロールログ内のコミット表記 `1b8b796b` / `1b8b796b` は再採番前の作業コミットを指し、最終ブランチでは `1b8b796b` に統合しています（B-260 は別レーン Jukebox が使用、B-261 も別レーン使用中のため B-262 へ再採番）。

---

## 1. 実装サマリ（ユーザー確定仕様 2026-12-19）

- **種ショップ（種のみ販売）**: 全 12 作物種を **100C/個**で販売。`shop.require-food-trader-unlock: true`（既定）はマロン解放後のみ購入可、未解放・解放状態取得失敗・サービス不在は fail-closed で課金しない。`false` は常時購入可（GUI/Companion のロック表示も設定に追従）。購入上限なし。既存の種ドロップ（草8%/成熟バニラ作物15%）・収穫時返却は不変。食材・魚の販売なし。
- **マロンのデイリー食材依頼**: **1日1件・02:00 JST更新**（`DailySpecial.effectiveDate` を再利用）・**非作物食材36種**から日付決定的に日替わり1種（全プレイヤー共通・前日非重複）・必要 **3個**納品 → 報酬 **250C＋おまかせ種1個**（12種から一様）。`/cook shop` 本日の依頼カード、Companion ショップタブ「種・デイリー」、`/cook daily` チャット案内から導線。同日完了後は再納品不可。
  - 報酬は既存 Core SOURCE 投稿（冪等キー `cook-daily-request-<dayKey>-<uuid>`、reason `cooking_daily_request`）。報酬OK→所持再検証→必要数消費→DB単一TXで `COMPLETED`＋おまかせ種の保留配信行（`seed` kind・確定的ID）を原子的登録→即時配信（オフライン/死亡/停止時はjoin時配信で復元）。
  - 消費/TX失敗時は食材返却または未消費のまま SINK clawback（冪等キー `cook-daily-request-refund-<dayKey>-<uuid>`、reason `cooking_daily_request_refund`）。返金成功後は `REFUNDED` を残し同日再実行不可（翌日02:00以降に再挑戦可）。返金結果が `COMMIT_UNKNOWN`/メンテナンス時は `REFUND_PENDING` として次回同じ返金キーで照合し、確定済みなら `REFUNDED`、確定的未課金なら `PENDING` に戻して完了処理を再開。
  - 再開行は保存済みの食材ID・必要数・報酬額・報酬種を権威として使用。非同期コールバック全体を例外保護し、inFlight は `finally` で必ず解放。
- **ガイド・案内強化**: 既存6タブ構成は維持（新規ボトムタブなし）。`/cook guide [1-3]`（既存3ページ自給自足ガイドへ直行・クランプ）、`/cook daily`、`/cook` ヘルプ・タブ補完、`/cook admin status` に `daily_request=<id> required=3 rewardCoins=250` を追加。共有 `IngredientGuideCatalog` に48件（作物12＋非作物36）＋`DISH` 全トークンの入手先を一元化（`GOLDEN_APPLE`/`GLOW_BERRIES` 含む具体文言、魚は釣り案内）。
  - チェスト GUI: 既存54枠・配置（調味料10/12/14、器具16/19/21/23/25、ガイド26、ガイド要素27..44、ページ送り45..53）を維持し、空き slot0 に本日の依頼カード、slot8 に種ショップ導線を追加。種ショップ画面（種9..20・戻る22）で12種を表示・購入。
  - Companion: 定番レシピ詳細・ツールチップに入手先を表示（`classicDex.items[].ingredientSources`）。ショップタブ内にサブビュー切替（`調味料・器具` 既定／`種・デイリー`／`食材ガイド`）。食材ガイドは画面高に応じ動的ページサイズ（442×256=4件/ページ・360×226=3件/ページ・240×180=2件/ページ）で、先頭`入手: `を除き折り返し表示。インスペクター要約は2エントリ行＋残件数、小画面の器具名表示も確保。
- **対象外・不変**: ドロップ率、作物生育180秒、定番レシピ40種、料理バフ・好み魚、既存価格。旧 `config.yml`（新キーなし）でも既定 100C/3個/250C で動作。既存 `cooking.db` は非破壊追加のみ。

## 2. 単体テスト・ビルド

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-cooking:test :fugu-cooking:jar :fugu-companion-client:test `
  :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon
```

- 結果: **BUILD SUCCESSFUL**（56秒）。`compileClientBotJava` PASS。
- テスト件数（failures=0 / errors=0 / skipped=0）:

| モジュール | テスト数 | 主な追加検証 |
|---|---:|---|
| `fugu-cooking` | 279 | ガイド48件・DishCatalog全トークン、デイリー選出、種購入、完了TX＋食材返却/返金、REFUND_PENDING照合、例外保護/解放、再開行値、コマンド、snapshot契約 |
| `fugu-companion-client` | 694 | 新スナップショットフィールドのパース/欠落既定値/ラウンドトリップ、ロック種生JSON、フルサイズ encode 39,421B < 131,072B |
| `fugu-companion-fabric` | 388 | 既存契約維持、ガイド動的ページ/全文表示、インスペクター入手先、小画面器具カード高、デイリー/種カード文言 |
| **合計** | **1,361** | — |

- `FuguCooking-0.1.0-COOKING.jar`: **804,670 bytes**、SHA-256 `F27911D4158E5837C160C3FAAE4ED5988B4612B530A963025AD63C1BF09563C2`（2026-12-19 01:42:40）。

## 3. ライブテスト（`slot-2`・予約キュー経由）

- 実行者: `-Owner ses-b262-cooking`、予約は `fugu-coord.ps1 reserve -Slot slot-2`。テスト前に一時 prep で難易度/昼夜を調整（`minecraft:difficulty peaceful` 等）、テスト後は `minecraft:difficulty easy` へ復帰し一時シナリオ削除。検証中のみ FuguMobBridge 無効化・FuguDiscordHub イベントログ停止（バックアップ復元済み）、`slot-2` の `FuguCooking.jar` は検証後バックアップへ復元。テスト用 `daily_request_claims` 行は実行前にテスト側でクリア。
- 同一日連続実行のため、1回目 `FUGU_B262_BOT=fugubot2`、2回目 `FUGU_B262_BOT=fugubot3`（別プレイヤー扱いで Core 報酬キーを新規化）。

| シナリオ | 回 | evidence（`distribution/spikes/evidence/live-test/`） | 結果 |
|---|---|---|---|
| `b262-cooking-gathering` | 1 | `20261219-014751-slot-2-p2352-b260-cooking-gathering.json` | **pass=true** steps=4, errors=1（ProposalBridge dev-secret 想定）, fuguVia=0 |
| `b262-cooking-gathering` | 2 | `20261219-015026-slot-2-p33440-b260-cooking-gathering.json` | **pass=true** steps=4, errors=1, fuguVia=0 |
| `b185-cooking`（回帰） | 1 | `20261219-015630-slot-2-p30548-b185-cooking.json` | **pass=true** steps=10, errors=1, fuguVia=0 |
| `b185-cooking`（回帰） | 2 | `20261219-020001-slot-2-p6532-b185-cooking.json` | **pass=true** steps=10, errors=1, fuguVia=0 |
| `b253-cooking-ingredients`（回帰） | 1 | `20261219-020345-slot-2-p20836-b253-cooking-ingredients.json` | **pass=true** steps=6, errors=1, fuguVia=0 |
| `b253-cooking-ingredients`（回帰） | 2 | `20261219-020535-slot-2-p19096-b253-cooking-ingredients.json` | **pass=true** steps=6, errors=1, fuguVia=0 |

- `b262-cooking-gathering` 確認内容（4ステップ全PASS）:
  1. `/cook admin status` の `db=ok`＋`daily_request=scallop required=3 rewardCoins=250` 取得、`/cook daily` の食材名/必要数/所持数/報酬/入手先/状態案内、`/cook guide 2`・`3` で既存3ページガイドの代表項目表示。
  2. `fuguvillager unlock fugubotX food b238-live-test-fixture` 後、`/cook shop` の種ショップ導線から12種表示、トマトの種を1個購入（残高 -100C、PDC `fugu_cooking:seed_id=tomato`）。
  3. 本日の依頼食材（ほたて）を3個付与 → 依頼カードから納品（残高 +250C、食材3→0、おまかせ種+1、完了通知）→ 再オープンで「本日完了/完了済み」表示、再クリックで残高・種・食材が不変（二重納品なし）。
  4. `/cook guide 1` の3ページ構成・種ショップ100C文言、`/cook shop` の本日のマロン依頼・種ショップ導線・自給自足ガイド表示を回帰確認。
- 失敗・環境要因の記録（製品不具合ではない）:
  - b262 初回 `20261219-014447-slot-2-p22640-b260-cooking-gathering.json` は全ステップPASSだったが、平和難易度で FuguMobBridge の CrazyPackSpawner がモンスター生成に失敗し `fuguVia=2` で harness 判定 false。検証中のみ FuguMobBridge を無効化して再実行し 2 回連続 PASS。
  - b185 初回 `20261219-015311-slot-2-p28456-b185-cooking.json` は既存 step 5B のまな板設置待ちがタイムアウト（環境フレーク）。再実行で 2 回連続 PASS。
  - 別レーンが `slot-3` の FuguCore DB をリセットし claim-proof 不整合エラーを出していたため、final 検証は `slot-2` で実施。

## 4. 独立パトロール（初回4体＋修正後再パトロール4体）

| # | 担当モデル | 観点 | 初回 | 再パトロール（`1b8b796b`） | ログ |
|---|---|---|---|---|---|
| 1 | `opencode-go/muse-ember-1.1#max` | サーバー核心（デイリー状態機械・DB・経済・ガイド） | **FAIL** P1=2/P2=6/P3=8 | **PASS** P0=0/P1=0/P2=2/P3=4 | [patrol-1-core](2026-12-19-B-262-patrol-1-core.md) |
| 2 | `opencode-go/muse-ember-1.1#max` | チェストGUI・コマンド・Bridge・シナリオ | **PASS** P2=1/P3=6 | **PASS** P0=0/P1=0/P2=0/P3=5 | [patrol-2-gui-bridge](2026-12-19-B-262-patrol-2-gui-bridge.md) |
| 3 | `opencode-go/muse-ember-1.1#max` | Companion 画面・Codec・レイアウト | **FAIL** P1=1/P2=2/P3=4 | **PASS** P0=0/P1=0/P2=0/P3=3 | [patrol-3-companion](2026-12-19-B-262-patrol-3-companion.md) |
| 4 | `opencode-go/subq-savant-1.4-free#max` | 敵対的統合監査 | **PASS** P2=5/P3=13 | **PASS** P0=0/P1=0/P2=0/P3=16 | [patrol-4-subq](2026-12-19-B-262-patrol-4-subq.md) |

- 初回 P1: サーバー2件（完了マーク失敗の握り潰し・非同期コールバック例外のinFlightリーク）、Companion1件（食材ガイド行の2行目欠落）→ `1b8b796b` で修正。
- 初回 P2: 種ロックのゲート設定不整合、停止時返金の成否無視、返金COMMIT_UNKNOWNの250C消失、種保留退避失敗、再開行値無視、ガイド素材2種の汎用文言、実ポートテスト、インスペクター要約切れ、小画面器具名消失 → すべて `1b8b796b` で修正。
- 再パトロール残置 P2（サーバー核心のみ）: (1) TX失敗時の `tryRestore` に返却済みCASガードがなく Error 級例外後の emergency で二重返却し得る（通常経路は捕捉済み）、(2) 返金後に `REFUNDED` mark が失敗/停止で消えた場合の再開で種のみ成立し得る（返金前 `REFUND_PENDING` 遷移で解消可能）。いずれも低確率の障害時のみで、通常経路の二重付与・二重消費・種消失・永久BUSYはない。P3 は 240×180 ガイドのツールチップ依存、即時配信時の通知文言、フルサイズsnapshotのstress test形状、REFUNDED表示、保持期間なし等を残課題として記録。

## 5. 互換性・保護対象

- 既存 `/cook classic` 54枠・ガイド3ページ・スロット27..44・既存タブ・既存コマンド互換は b185/b253 の2回連続回帰で確認。
- Companion 既存6タブ・既存JSON互換（旧コンストラクタ/欠落フィールド既定値）・`compileClientBotJava` 整合を確認。
- 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・他レーン文書には未接触。バッチIDは別レーン B-259 との衝突を避け B-262 に統一（旧 B-259 の成果物なし）。

## 6. 残課題

- 再パトロール残置 P2 2件（食材返却CAS・返金前REFUND_PENDING遷移）と P3 群（障害時クラッシュ窓、240×180ガイドのツールチップ依存、即時配信通知文言、`seedSourceText` の価格固定、日次行保持期間、`CookingGui` 完了後 refresh 二重実行、等）。
- ユーザー実機クライアントでの目視・手触り確認（Companion ガイド/種/依頼カード、小画面レイアウト）。
- 本番配備は別承認（今回のバッチは検証スロットのみ）。

## 7. 統合

- 本監査ログ・パトロールログ・計画書 CLOSED 化をブランチへコミットし、`main` をブランチへマージ後に `main` へ統合。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 統合時に `main` 上で更新（作業ブランチでは編集しない並列ルール遵守）。
