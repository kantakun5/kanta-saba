# B-279: ガチャ周り改修 — 堅牢化（A）・Companion 画面修正（B）・履歴/図鑑・本体整合・再抽選・再現性・台帳自動再開・履歴通知・設定検証（D）

- **状態**: `CLOSED PASS`（2026-12-19。`main` 統合 `3430cf62`。単体 2,472 tests PASS・統合後 2,609 tests PASS・再パトロール 4 体 PASS（P0=0/P1=0）・b175/b248 各 2 回連続 PASS・実クライアント OpenGL 2 回連続 PASS・Visual QA PASS。Dot 監査提出済み（受付 ID `1f13d6423f8d9d95bdbb44ebed6c2673c5541f4d1bcb53fa9db9139d1edee485`・結果未返却）。詳細 [検証記録](../audits/2026-12-19-B-279-verification.md)）
- **検証記録**: [2026-12-19-B-279-verification.md](../audits/2026-12-19-B-279-verification.md)
- **作成日**: 2026-12-19
- **基準 main**: `1d8c1192`
- **ブランチ / worktree**: `feat/b279-gacha-overhaul` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b279-gacha-overhaul`
- **設計メモ（契約正本）**: [2026-12-19-B-279-gacha-design.md](../audits/2026-12-19-B-279-gacha-design.md)
- **候補一覧**: [2026-12-19-gacha-improvement-candidates.md](../audits/2026-12-19-gacha-improvement-candidates.md)
- **関連バッチ**: [B-175](./B-175-GACHA-REBORN-CORE-AND-CASINO-LINK.md) / [B-177](./B-177-AUCTION-GACHA-COMPANION-UI.md) / [B-248](./B-248-GACHA-TICKET-PITY-AND-HARDENING.md)
- **対象モジュール**: `fugu-gacha`, `fugu-companion-client`, `fugu-companion-fabric`, `fugu-core-plugin`（券面文言のみ）, `fugu-core-api`（課金照会 API 契約）, `fugu-core-paper`（照会実装）, `distribution`（検証手順の最小追記）, `docs`
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 DB/`playerdata`/`bags.yml`、`secrets/`・`*.secret`・webhook URL、人 OP 名 5 名は未接触／非出力。他レーン（`feat/b272-actionbar-arbiter` 等）の変更を削除・上書きしない。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない。共有プロトコル `fugu-companion-bridge` version 1・hello `0.1.0` は不変。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| 改修領域 | ガチャ本体の仕様 / Companion UI・見た目 / 既知の不具合修正 / チケット入手経路・券保護 |
| 優先パッケージ | **A（券保護・入力競合・復旧）＋ B（Companion ガチャ画面修正）** |
| D 候補 | **D-1〜D-8 すべて実施**（D-6 を除く） |
| 数値・確率・価格・上限（D-6） | **現行維持（変更なし）**: 1 回 100C、本体天井 50 連、主帯 90 / 上振れ 10、Lv2048、日次購入 5 枚、無料+1 3.0%、極上 0.0001%、リロール料金 1500/1000/1000 minor×倍率、入手天井 宝箱10(既定OFF)/シルク10/釣り12〜50/イカれモブ10/スロット35 |
| 宝箱天井 | `drop-pity.chest.enabled: false` のまま（ON 化しない） |

### 確認結果（2026-12-19 回答）

| # | 項目 | 確定内容 |
|---|---|---|
| Q1 | D-1 履歴の保持件数・表示、図鑑の内容 | **保持 300 件/人**・画面 **直近 30 件を 10 件/ページ**。図鑑は レアリティ 11 種のレベル帯＋極上 4 種の当選済みマーク＋自分の当選済みユニーク景品（景品名×エンチャント名で集計） |
| Q2 | B-12（EC388 コモン店の日次境界） | **今回対象外**（東京 02:00 切替を現行仕様として維持） |
| Q3 | D-5 自動再開の範囲 | **さらに広く自動化**: `CurrencyService` に fail-closed の読み取り専用照会 API `lookupSinkChargeAsync` を新設し、起動 recovery の `PENDING_CHARGE` 凍結前に照会（`FOUND`(COMMITTED)→`CHARGE_CONFIRMED_PENDING_FULFILL`、`NOT_FOUND`→`CHARGE_REJECTED_DEFINITIVE`、`PAYLOAD_MISMATCH`→`LEDGER_CONTRADICTION_FROZEN`、`UNSUPPORTED`/`ERROR`/タイムアウト→凍結維持）。詳細は設計メモ §3.6 |
| Q4 | GUX10（幅 320 の閉じるボタン） | サポート最小 360×226 を維持し、360 未満は非対応と明記（320 対応は非ゴール） |

---

## 2. ゴール / 非ゴール

### ゴール
1. **パッケージ A（サーバー堅牢化）**: 入力競合の排他（EC105）、旧 classic GUI のクリック種別・取消済み遮断（GUX01）、旧「まとめて開封」の対象券種・枚数明示（GUX02）、模擬設置イベントで宝箱印を記録しない（CB131）、再構成不能セッションの上書き防止＋管理復旧コマンド（EC72）、極上景品表の空/重み 0 を Fail-Closed（EC86）、極上 Companion 失敗時の成功返却是正＋当選準備情報の永続化（EC78）、券面誤記修正（EC83・gacha/core 両方）。
2. **パッケージ B（Companion ガチャ画面）**: 券種切替保留ロック（GUX03）、失敗通知の優先表示（GUX04）、未受取件数の台帳化（GUX05）、残高取得成否の表示（GUX06）、画面遷移の保留統一（GUX07）、送信失敗の可視化＋音先行是正（GUX09）、コイン価格行の天井表示是正（EC87）、通貨桁・レベル案内の設定追従（EC93/EC94）、狭幅の仕様明記（GUX10・最小 360 維持）、上振れ通知の実値判定（EC89）、天井ラベルの誤付与修正（HNVS21）。
3. **パッケージ D**:
   - **D-1**: 抽選履歴・景品図鑑の新規追加（台帳スキーマ v2 の履歴テーブル＋Companion 3 タブ目＋後方互換 S2C 拡張）。
   - **D-2**: 極上券面・抽選説明の整合（EC84/EC85）。
   - **D-3**: 再抽選の不具合修正（EC90 無断引き直し、EC92 0 円再抽選の表示不整合、EC398 一括料金オーバーフロー検査）。
   - **D-4**: 景品再現性（EC395 正規キー化・末尾一致撤去、EC393 プール版記録・再構成制限）。
   - **D-5**: 台帳の自動再開（EC69/EC70/EC73。起動時の課金確定済み再履行・`PENDING_CHARGE` の Core 照会自動判定・ログイン時の消費再検証。Core 照会 API 新設を含む）。
   - **D-7**: 履歴・入手イベント（PL235 上振れレアの履歴、EC390 店購入の入手イベント）。
   - **D-8**: 設定検証の強化（EC396 重み 0 拒否、EC397 無料+1 確率検証）。
4. **スキーマ v2 とプロトコル後方互換**: `gacha-ledger.db` の v1→v2 移行、`FGC1`/`FGK1` v1 の末尾キー追加、新旧 4 組互換テスト PASS。
5. **検証**: 単体テスト全実行・結果保存、独立パトロール 4 体（ember×3＋savant×1）P0=0/P1=0、2-Bot ライブ回帰 2 回連続 PASS、実クライアント OpenGL 2 回連続 PASS＋スクリーンショット証跡、独立 Visual QA PASS、検証記録作成。

### 非ゴール
- カジノ側（Crash / Roulette / Blackjack / Coinflip / Slot 精算、スロット台の設置・撤去、Companion カジノ画面）の本体改修。
- 数値・確率・価格・上限・天井の変更（**D-6 は現行維持**）。
- パッケージ C（宝箱天井の ON 化・独立来歴証明、釣り表示 LFE03/LFE04、コマ→ガチャ配送 CB65、スロット台 EC95〜98 等）。
- B-12（EC388 日次境界）: 今回対象外（東京 02:00 切替を現行仕様として維持）。
- GUX10 の幅 320 対応: サポート最小 360×226 を維持し、360 未満は非対応（320 対応は非ゴール）。
- 本番配備・`pins.json` 更新・本番 DB 操作。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の作業ブランチ上での編集（`main` 統合時に更新）。
- 共有プロトコル `fugu-companion-bridge` version 1・hello `0.1.0` の変更、既存 `FGC1`/`FGK1` v1 キーの削除・意味変更。
- 既存台帳テーブルの列・意味・状態語彙の変更（追加のみ）。
- 他レーンの変更の削除・巻き戻し。

---

## 3. ロックした判断（このバッチで変えないこと・契約）

| 項目 | 固定内容 |
|---|---|
| 数値・仕様 | 現行の確率・価格・上限・天井・主帯/上振れ比・レベル帯は不変。新規数値は Q1（履歴保持件数）のみ |
| スキーマ | `gacha-ledger.db` は**追加のみ**で v2 へ。既存 19 テーブルの列・意味・状態語彙は不変。移行は起動時 TX で行い失敗は fail-closed |
| プロトコル | `FGC1`/`FGK1` version 1 固定。S2C 末尾キー追加（`historyPresent`, `history`, `codex`, `balanceOk`, `enchantMaxLevel`, `bandHints`）。`requireCore` 必須キーは増やさない。旧サーバー時は既定値で動作 |
| 既存成功挙動 | 成功時の既存フロー・既存コマンド `/gacha open10`（引数なし）等の挙動は維持。エラー文言の改善は可 |
| 設定検証 | 範囲外・空・重み 0 は起動時 fail-closed（`delivery.core-mail-transfer-enabled=true` と同様に disable＋ログ）。既存同梱 `config.yml` の値はすべて範囲内 |
| A-6 | 極上景品表の代替 4 品フォールバックは撤去（設定不備で続行しない） |
| A-7 | 極上当選の準備情報は消費履行 TX 前に永続化し、TX 失敗時も内容を追跡可能にする。Companion には TX 成功時のみ当選成功を返す |
| A-5/D-5 | 破損セッション・不明状態は自動で消さない。破損セッションの削除は証跡必須の管理コマンドのみ。自動再開は設計メモ §3.3 の限定リストのみで、二重履行防止の同一 TX 完了行チェックを必ず通す。Core 照会は読み取り専用（書込・残高変更・新規課金をしない）。タイムアウト・`UNSUPPORTED`・`ERROR` は `CHARGE_UNKNOWN_FROZEN` にフォールバックし起動を止めない |
| D-4 | `enchant_key` は `namespace:path` 正規キー保存。再構成は完全一致のみ（末尾一致フォールバック撤去）。旧 bare key は `minecraft:` 完全一致のみ互換 |
| 旧 GUI | A-2 で許可するのは通常クリック（LEFT/RIGHT）のみ。Shift・数字キー・DROP・SWAP・ドラッグ等は cancel のみで処理しない |
| 実装委譲 | 実装は `ember-max`（`opencode-go/muse-ember-1.1#max`）へファイル非重複で並列委譲。指揮官は実装しない。**自己検証禁止** |
| 独立パトロール | `ember-patrol` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1 の並列 4 体（新規セッション・Read-Only・観点/モジュール分割）。変更ファイル＋設計メモ該当節に限定 |
| 他レーン | `fugu-gacha` は `feat/b272-actionbar-arbiter`、Companion 系は `feat/b275/b260/b234b` とモジュール重複。**worktree 分離・ファイル非重複**で進め、`GachaPullService.java` の ActionBar 箇所（L4469 付近）は統合時に両方保持する |
| 検証証拠 | ゲーム内検証はスクリーンショット等の証拠付きのみ「検証済み」。証拠なしは未検証と明記。証跡は `docs/audits/2026-12-19-B-279-evidence/` |

---

## 4. 実装設計（概要。契約詳細は設計メモ §3）

- **A-1**: `GachaTicketListener`（着席中/スピン中の券使用拒否）と `SlotMachineListener`（ガチャ進行中のスロット操作拒否）の相互排他。
- **A-2**: `GachaMenusListener` / `GachaReelGuiListener` に `ignoreCancelled=true`・トップ Inventory 確認・`ClickType.LEFT/RIGHT` 限定。
- **A-3**: `GachaMenuGui` の open10 ボタン lore を動的生成（対象券種・所持数・最大枚数）。`pickBestAutoOpenRarity` と同一ロジックを共有。
- **A-4**: `GachaChestListener.onPlace` 冒頭で `RegionProbeContext.isProbing()` なら return。
- **A-5**: `GachaSessionStore` に破損セッション player 集合を追加し、全抽選入口で拒否。`/gacha admin ledger discard-corrupt-session <player|uuid> <evidence>` を追加（`admin_reconcile_audit` 記録）。
- **A-6**: `GokujoPrizePool.fromConfig` の代替 4 品補完・重み `max(1)` を撤去。空/重み 0/確率範囲外は例外→onEnable fail-closed。
- **A-7**: GOKUJO 分岐で `fulfillConsumption` の成否を判定し失敗時は成功結果を返さない。新テーブル `gokujo_prepare_attempts` に準備情報を TX 前に記録。
- **A-8**: gacha/core 両方の `GachaTicketItems` 非極上 lore を「1枚→1ランク下×9枚」へ。極上 lore は実装確認のうえ正確な文言へ。
- **B-1**: `FuguGachaScreen` に `pendingRaritySelection`（2 秒タイムアウト）。pending 中は有料系アクション無効、`activeSelectedRarity()` は pending を返す。
- **B-2**: SC 1039-1044 の結果差替を撤去し、失敗 notice を優先表示。
- **B-3**: `GachaLedgerDb.countPendingDeliveries(playerUuid)` を追加し、`pendingCount` と CLAIM 判定を台帳優先に。
- **B-4**: S2C 末尾 `balanceOk` 追加。取得失敗時は ok=false、SC は「残高取得失敗」表示。
- **B-5**: GN の画面分岐に `pendingGachaOpen` を追加し、他カスタム画面を閉じた後に開く。
- **B-6**: `GachaNetworking` の送信戻り値を結果種別にし、SC は成功時のみ音・失敗時は notice 表示。
- **B-7**: SC のコイン 1 回行は「コイン1回: 100C（コモン）」に変更し、選択中チケットの天井併記を撤去。
- **B-8**: SN `formatCoins` の scale クランプ撤去（0..6）。S2C 末尾に `enchantMaxLevel`・`bandHints` を追加し、SC の「排出目安」を実設定から生成（旧サーバーは固定文言フォールバック）。
- **B-9**: サポート最小 360×226 を維持し、360 未満は非対応と計画書・コードに明記（320 は非ゴール）。
- **B-10**: 再抽選後の上振れ通知を `upside` 実値で判定。
- **B-11**: 「天井」ラベルは `pityTriggered` 等の実発動時のみ。
- **D-1**: スキーマ v2 `gacha_pull_history`＋全抽選経路の同一 TX 記録＋**保持 300 件/人**超過時の削除＋S2C `historyPresent/history`（直近 30 件）/`codex`＋Companion 3 タブ目（履歴・図鑑、**10 件/ページ**、旧サーバー非表示）＋レイアウトテスト・撮影フック。
- **D-2**: `oddsLines` から GOKUJO を除外し極上説明を `GokujoPrizePool.oddsLines` に一本化。極上券面の確率固定値を撤去。
- **D-3**: `rerollSession` のフォールバック引き直しを撤去（解決不能は失敗・安全な返金）。0 円再抽選は「無料」表示へ統一。`GachaRerollCosts` にオーバーフロー・上限検査。
- **D-4**: `Prize.enchantKey` を `namespace:path` 正規化、`resolveEnchant`/`resolveEnchantByKey`/`enchantComponent` の末尾一致撤去、`gacha_sessions.prize_pool_version` 記録、`defaultRebuildPrize` は版一致時のみ。
- **D-5**: 起動時 recovery の `PENDING_CHARGE` 凍結より前に Core 照会（`lookupSinkChargeAsync`・同期待機上限 3 秒）を実行し、結果で `CHARGE_CONFIRMED_PENDING_FULFILL` / `CHARGE_REJECTED_DEFINITIVE` / `LEDGER_CONTRADICTION_FROZEN` / `CHARGE_UNKNOWN_FROZEN` へ分岐。課金確定済み（`CHARGE_CONFIRMED_PENDING_FULFILL` / `CHARGE_CONFIRMED_UNFULFILLED_FROZEN`）の自動再履行、ログイン時に `RESERVED` 消費の再検証と `CONSUMPTION_UNKNOWN_FROZEN` の再履行を追加（Q3 回答「さらに広く自動化」）。配送不明・矛盾凍結・`CHARGE_UNKNOWN_FROZEN` は凍結維持。executor 未開始タスクの回収・ログ。
- **Core 照会 API（設計メモ §3.6）**: `fugu-core-api` の `CurrencyService` に default fail-closed の `lookupSinkChargeAsync(ChargeLookupRequest)` を追加（`FOUND`/`NOT_FOUND`/`PAYLOAD_MISMATCH`/`UNSUPPORTED`/`ERROR`）。`fugu-core-paper` の `CurrencyCore` で `operations` を読み取り専用検索し payload hash を検証（書込・残高変更・新規 operation 作成をしない）。
- **D-7**: `LifeNotes.rareTicket` の判定を `upside` 実効分類へ。`fulfillTicketPurchase` 成功後に `LifeNotes.ticket` 1 回発行。
- **D-8**: `GachaLevelBands` 片側 0 重み拒否、`free-spin-chance-percent` 0..100 有限値検証＋検証済みフィールド参照。
- **スキーマ v2**: `gacha_pull_history`、`gokujo_prepare_attempts`、`gacha_sessions.prize_pool_version` 追加。v1 DB からの移行テスト必須。

---

## 5. 手順 / レーン分割（ファイル非重複・並列委譲）

実装は `ember-max` へ並列委譲（指揮官は実装しない・自己検証禁止）。

| Wave | レーン | 担当モデル | 対象（完全非重複） | 内容 |
|---|---|---|---|---|
| **Wave 0（先行・直列）** | Lane 0 契約・スキーマ | `ember-max` | `GachaLedgerDb.java`（v2 DDL・移行・新 API シグネチャ）, `GachaWireCodec.java`, `GachaCompanionBridge.java`（公開シグネチャ）, `fugu-companion-client` の `GachaSnapshot.java` / `GachaProtocolCodec.java` / `GachaAction.java` 契約, `GachaLayoutMath.java`（タブ n 等分契約）, 関連 codec テスト ／ `fugu-core-api` の `CurrencyService.java`（`lookupSinkChargeAsync` default メソッド＋`ChargeLookupRequest`/`ChargeLookupResult` 契約、default テスト） | スキーマ v2・S2C 末尾キー・新 API シグネチャ・Core 照会 API 契約を固定し、4 組互換テスト PASS |
| **Wave 1（並列）** | Lane S1 サーバー本体 | `ember-max` | `fugu-gacha`: `GachaPullService.java`, `GachaSessionStore.java`, `GokujoPrizePool.java`, `GachaPrizePool.java`, `GachaLevelBands.java`, `GachaRerollCosts.java`, `GachaTicketListener.java`, `SlotMachineListener.java`, `GachaChestListener.java`, `GachaMenusListener.java`, `GachaReelGuiListener.java`, `GachaMenuGui.java`, `GachaTicketItems.java`, `LifeNotes.java`, `GachaFishingOdds.java`, `GachaReelGui.java` ＋対応テスト。`fugu-core-plugin`: `GachaTicketItems.java` ＋テスト | A-1〜A-8, D-2, D-3, D-4, D-7, D-8 |
| **Wave 1（並列）** | Lane CORE Core 照会実装 | `ember-max` | `fugu-core-paper`: `CurrencyCore.java`（`lookupSinkChargeAsync` の読み取り専用実装・payload hash 検証・5 状態）＋対応単体テスト（`fugu-core-api` は Lane 0 担当のため触らない） | §3.6 Core 課金照会 API 実装。書込・残高変更・新規 operation 作成を一切しない |
| **Wave 1（並列）** | Lane S2 台帳・Bridge・コマンド・配線 | `ember-max` | `fugu-gacha`: `GachaLedgerDb.java` 実装, `GachaCompanionBridge.java` 実装, `GachaCommand.java`, `FuguGachaPlugin.java`, 新規履歴/極上準備クラス ＋対応テスト | D-1 記録 API・S2C データ、D-5 自動再開・ログイン復旧・起動時 Core 照会呼出（§3.6）、A-5 管理コマンド、A-7 永続化、B-3/B-4、設定検証配線 |
| **Wave 1（並列）** | Lane C1 Companion 画面 | `ember-max` | `fugu-companion-fabric`: `FuguGachaScreen.java`, `GachaNetworking.java`, `FuguGachaLayoutTest.java`, `AuctionGachaUiBotScenario.java` ＋`fugu-companion-client` の Wave 0 非接触ヘルパー（`formatCoins`/`rarityBandHintJa` 等）＋テスト | B-1, B-2, B-5, B-6, B-7, B-8, B-10, B-11, D-1 履歴・図鑑タブ UI、clientBot 撮影拡張 |
| **Wave 1（並列）** | Lane D1 検証手順 | `ember-max` | `distribution`: `real-client-test.ps1`（`auction-gacha-ui` 分岐の最小追記）, 必要なら `live-test/scenarios/*` の新規/追記 | 実クライアント撮影手順・ライブ回帰の拡張 |
| **Wave 2** | 単体全実行・独立パトロール 4 体・修正・再パトロール | 指揮官統括＋`ember-patrol`×3＋`subq-savant`×1 | 変更ファイル＋設計メモ該当節 | P0/P1 修正→再パトロール全員 PASS（P0=0/P1=0） |
| **Wave 3** | 実機検証 | 指揮官統括 | `slot-2`/`slot-3` 予約 | 2-Bot ライブ回帰 2 回連続、実クライアント OpenGL `auction-gacha-ui -RequireCompanion` 拡張 2 回連続、Visual QA、証跡保存 |
| **Wave 4** | 記録・完了 | 指揮官 | `docs/audits/`・計画書 | 検証記録、単体結果保存、計画書 CLOSED 化、`main` 統合は `acquire merge`＋`check-main-clean` 経由 |

補足:
- Wave 0 完了後に Wave 1 の S1 / S2 / C1 / D1 / CORE を並列起動する。各レーンは他レーンのファイルを編集しない。
- Lane CORE（`fugu-core-paper` の照会実装）は S2 の起動時照会の依存。Wave 0 の `CurrencyService` interface 追加後に並列実装し、S2 は確定シグネチャに従って呼び出す（タイムアウト・`UNSUPPORTED`・`ERROR` は凍結へフォールバック）。
- `fugu-core-plugin`（券面文言のみ）・`fugu-core-api`（`CurrencyService` default 追加）・`fugu-core-paper`（照会実装）をレーン登録に追加する（`feat/b272-actionbar-arbiter` は `FuguCorePlugin.java` 等のみで `GachaTicketItems.java` には触れていない）。
- 実装チャットは、作業ディレクトリを本 worktree（`feat/b279-gacha-overhaul`）とし、設計メモの契約に厳密に従う。

---

## 6. 完了条件

1. **単体テスト全実行・結果保存**: `:fugu-gacha:test`, `:fugu-companion-client:test`, `:fugu-companion-fabric:test`＋`compileClientBotJava`, `:fugu-core-plugin:test`, `:fugu-core-api:test`, `:fugu-core-paper:test` を `--rerun-tasks --no-daemon` で実行し、failures=0（既知環境依存 1 件 skip は明記）を `docs/audits/2026-12-19-B-279-unit-tests.txt` に保存。`BOT_HITS=0` / `JIJ_BOT_HITS=0`。
2. **独立パトロール 4 体**（`ember-patrol`×3 ＋ `opencode-go/subq-savant-1.4-free#max`×1、新規・Read-Only・観点分割）: 初回 → P0/P1 修正 → 再パトロールで全員 **P0=0 / P1=0**。記録 `docs/audits/2026-12-19-B-279-patrol-*.md`。
3. **2-Bot ライブ回帰**（予約キュー経由・`slot-2`/`slot-3`）: `b175-gacha-reborn-core` と `b248-gacha-ticket-pity` が各 2 回連続 PASS（`fuguVia=0`）。証跡を保存。
4. **実クライアント OpenGL**（`-RequireCompanion`）: `auction-gacha-ui` 拡張版を 2 回連続 PASS（`fuguErrors=0`・復元 SHA 一致・Companion ゲート検証）。履歴・図鑑タブ、券種切替ロック等のスクリーンショットを `docs/audits/2026-12-19-B-279-evidence/` に保存（日時・手順と対応づけ）。
5. **独立 Visual QA**: `gemini-4-neon-high` 等の画像対応モデルで新規ショットを目視し **P0=0 / P1=0**。記録 `docs/audits/2026-12-19-B-279-visual-qa.md`。
6. **検証記録**: `docs/audits/2026-12-19-B-279-verification.md` に単体・パトロール・ライブ・実クライアント・Visual QA の結果と未検証事項を明記。ゲーム内で動作したと主張する箇所はスクリーンショット等の証拠付きのみ「検証済み」とする。
7. **計画書 CLOSED 化**と `main` 統合（`fugu-coord.ps1 acquire merge`＋`check-main-clean`、他レーン変更との競合は両方保持）。統合後に `STATUS.md`/`NEXT-CONTEXT.md` を更新。

---

## 7. 実装チャットへの依頼文

### Wave 0（Lane 0: 契約・スキーマ）
```
あなたは B-279 の Lane 0（契約・スキーマ）担当です。作業ディレクトリは feat/b279-gacha-overhaul の worktree。
必ず docs/audits/2026-12-19-B-279-gacha-design.md の §3.4・§3.6・§4・§5 を読んでから着手。
実装対象: 設計メモ Wave 0 のとおり、GachaLedgerDb スキーマ v2（gacha_pull_history / gokujo_prepare_attempts / gacha_sessions.prize_pool_version、v1→v2 移行、新 API シグネチャ）、GachaWireCodec/GachaSnapshot/GachaProtocolCodec/GachaAction の S2C 末尾キー契約、GachaLayoutMath のタブ n 等分契約、fugu-core-api の CurrencyService.lookupSinkChargeAsync 契約（§3.6、default fail-closed メソッド＋ChargeLookupRequest/ChargeLookupResult、default テスト）、両側 codec テスト。
他レーンのファイルは編集しない。自己検証（テスト・ビルド）は禁止。完了報告に変更ファイル一覧と新 API シグネチャを書くこと。コミットはしない。
```

### Wave 1（Lane S1: サーバー本体）
```
あなたは B-279 の Lane S1（サーバー本体）担当です。作業ディレクトリは feat/b279-gacha-overhaul の worktree。
設計メモ §3.1・§3.3 と §3.5 を読み、A-1〜A-8 / D-2 / D-3 / D-4 / D-7 / D-8 を実装すること。Wave 0 の確定シグネチャに従う。
対象は設計メモ §4 の S1 ファイルのみ（GachaPullService, GachaSessionStore, GokujoPrizePool, GachaPrizePool, GachaLevelBands, GachaRerollCosts, GachaTicketListener, SlotMachineListener, GachaChestListener, GachaMenusListener, GachaReelGuiListener, GachaMenuGui, GachaTicketItems, LifeNotes, GachaFishingOdds, GachaReelGui, fugu-core-plugin/GachaTicketItems と対応テスト）。
GachaLedgerDb/GachaCompanionBridge/GachaCommand/FuguGachaPlugin は編集しない（S2 担当）。FuguGachaPlugin への配線が必要なら設計メモのシグネチャ経由にし、S2 への依頼事項を完了報告に書く。
既存数値・確率・価格・上限は変更禁止。単体テストを追加し、既存テストは新仕様に合わせて更新（削除禁止）。自己検証は禁止。コミットしない。
```

### Wave 1（Lane S2: 台帳・Bridge・コマンド・配線）
```
あなたは B-279 の Lane S2（台帳・Bridge・コマンド・配線）担当です。作業ディレクトリは feat/b279-gacha-overhaul の worktree。
設計メモ §3.1〜§3.6 を読み、対象は GachaLedgerDb 実装、GachaCompanionBridge 実装、GachaCommand、FuguGachaPlugin、新規履歴/極上準備クラスと対応テスト。
内容: D-1 履歴記録 API・S2C データ、D-5 自動再開・ログイン復旧・起動時 Core 照会呼出（§3.6、Q3 の範囲）、A-5 管理コマンド、A-7 極上準備永続化、B-3/B-4 スナップショット、設定検証の onEnable 配線、FGC1 契約の最終整合。
S1/C1/CORE のファイルは編集しない。二重履行防止・Fail-Closed・秘密非出力を守る。自己検証は禁止。コミットしない。
```

### Wave 1（Lane CORE: Core 照会実装）
```
あなたは B-279 の Lane CORE（Core 課金照会実装）担当です。作業ディレクトリは feat/b279-gacha-overhaul の worktree。
設計メモ §3.6 を読み、fugu-core-paper の CurrencyCore.java に lookupSinkChargeAsync の読み取り専用実装（operations の検索・payload hash 検証・FOUND/NOT_FOUND/PAYLOAD_MISMATCH/UNSUPPORTED/ERROR）と単体テストを追加すること。fugu-core-api は Lane 0 の変更を前提とし、ファイルを編集しない。
書込・残高変更・新規 operation 作成を一切しないこと。自己検証は禁止。コミットしない。
```

### Wave 1（Lane C1: Companion 画面）
```
あなたは B-279 の Lane C1（Companion ガチャ画面）担当です。作業ディレクトリは feat/b279-gacha-overhaul の worktree。
設計メモ §3.2・§3.3 D-1（UI 部分）を読み、B-1/B-2/B-5/B-6/B-7/B-8/B-10/B-11 のクライアント側、D-1 履歴・図鑑タブ UI、レイアウトテスト・clientBot 撮影フックを実装。
対象は fugu-companion-fabric の Gacha 画面・GachaNetworking・FuguGachaLayoutTest・AuctionGachaUiBotScenario、および Wave 0 が未編集の client ヘルパー。MINECRAFT-UI-DESIGN-SYSTEM.md に従い石造り・非ネオン・既存寸法（442×256・最小 360×226）を維持。
旧サーバー互換（historyPresent=false 等）を維持。自己検証は禁止。コミットしない。
```

### Wave 1（Lane D1: 検証手順）
```
あなたは B-279 の Lane D1（検証手順）担当です。作業ディレクトリは feat/b279-gacha-overhaul の worktree。
設計メモ §5 を読み、distribution/scripts/real-client-test.ps1 の auction-gacha-ui 分岐への最小追記、必要なら live-test シナリオの拡張を実装。既存シナリオの挙動を壊さない。自己検証は禁止。コミットしない。
```

---

## 8. 完了記録（2026-12-19）

- **状態**: `CLOSED PASS`。
- **実装**: Wave 0（契約・スキーマ）→ Wave 1（S1/S2/CORE/C1/D1 並列）→ Fix-1/2/3（パトロール対応）→ Fix-4（Visual QA 対応）。
- **単体テスト**: `:fugu-core-api:test` `:fugu-core-paper:test` `:fugu-gacha:test` `:fugu-companion-client:test` `:fugu-companion-fabric:test` `:fugu-companion-fabric:compileClientBotJava` `:fugu-core-plugin:test` → **375 suites / 2,472 tests / failures 0 / errors 0 / skipped 1（既知 `PlayerdataPathsTest`）**。`BOT_HITS=0`。
- **独立パトロール**: 初回（A PASS / B FAIL P1 B-01 / C FAIL P1 C-01 / D 初回タイムアウト→再実行）→ 修正 → **再パトロール 4 体すべて PASS（P0=0 / P1=0）**（[A 再](../audits/2026-12-19-B-279-patrol-A-recheck.md) / [B 再](../audits/2026-12-19-B-279-patrol-B-recheck.md) / [C 再](../audits/2026-12-19-B-279-patrol-C-recheck.md) / [D](../audits/2026-12-19-B-279-patrol-D-savant.md)）。
- **2-Bot ライブ回帰**: `b175-gacha-reborn-core`（slot-3）**2 回連続 PASS**（7/7、`fuguVia=0`）、`b248-gacha-ticket-pity`（slot-2）**2 回連続 PASS**（15/15、`fuguVia=0`）。検証中の環境要因（slot-3 国庫残高不足、slot-2 旧残存セッション）は切り分け・対処済み（検証記録 §4）。
- **実クライアント OpenGL**: `auction-gacha-ui -RequireCompanion` **2 回連続 PASS**（各 15 枚・`fuguErrors=0`・Companion ゲート検証・SHA 復元一致、Fix-4 後）。
- **Visual QA**: 初回 FAIL（P0=0/P1=3/P2=2/P3=1）→ Fix-4 → 再判定 **PASS（P0=0/P1=0/P2=0/P3=2）**。
- **検証記録**: [2026-12-19-B-279-verification.md](../audits/2026-12-19-B-279-verification.md) / [Visual QA](../audits/2026-12-19-B-279-visual-qa.md) / 証跡 [2026-12-19-B-279-evidence/](../audits/2026-12-19-B-279-evidence/)。
- **保護**: 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は未接触。`distribution/manifests/platform-s0-s3.json` は FuguCore.jar 変更に伴い sha256/deploymentId を更新。
- **残置・未検証**: 検証記録 §7〜§8（D-5 実機再起動自動再開、A-1/A-4/A-7 実機、B-1/B-2/B-4/B-5/B-6 実機カット等は未検証／単体のみ。パトロール P2 3 件、Visual QA P3 2 件）。
- **main 統合**: `3430cf62`（2026-12-19、`4146c12e` へ `--no-ff` マージ。manifest コンフリクトは統合後 FuguCore.jar 再ビルドの sha256 `f3a31fb7…` / deploymentId `b7c5bced…` で解消。統合後単体 393 suites / 2,609 tests PASS、詳細は検証記録 §9）
