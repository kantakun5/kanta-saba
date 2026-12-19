# B-279: ガチャ周り改修 — 堅牢化（A）・Companion 画面修正（B）・履歴/図鑑・本体整合・再抽選・再現性・台帳自動再開・履歴通知・設定検証（D）

- **状態**: **`CLOSED PASS`（監査再提出待ち）** — Fix-5 監査対応 実装・単体・パトロール・実機・実クライアント・Visual QA 完了、`main` 統合済み（merge `fe6ff328`、基準 main `6509c10b`・作業ブランチ `fix/b279-audit-remediation`）。静的監査（受付 `47fd3588…`）の P1 4 件＋照合保留に対応済み。初回実装の `CLOSED PASS` は実装担当の記録であり Dot の承認ではない。詳細は §8・§9・検証記録と [監査対応記録](../audits/2026-12-19-B-279-audit-remediation.md)。
- **検証記録**: [2026-12-19-B-279-verification.md](../audits/2026-12-19-B-279-verification.md)
- **作成日**: 2026-12-19
- **基準 main**: `1d8c1192`
- **ブランチ / worktree**: `fix/b279-audit-remediation` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b279-audit-fix`（初回実装は `feat/b279-gacha-overhaul`）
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
| Q3 | D-5 自動再開の範囲 | 起動時に読み取り専用で照会するという提出側の回答記録。対象一致かつ COMMITTED の場合だけ課金確定。`NOT_FOUND` は §3.6 の未課金確定証拠が揃う場合のみ拒否確定、不十分なら凍結。その他の不明状態は安全側へ。 |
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
| A-7 | 同一消費attemptの極上準備結果を永続化し、同じ内容と読戻しを確認するまで消費履行・成功通知・再抽選を止める。結果不明は隔離し推測補償をしない |
| A-5/D-5 | 破損・不明は自動で消さない。管理復旧は原本と関係台帳を保全したうえで、権利・未確定効果を照合して別承認を得た同じ世代／版の隔離に限定。自動再開は設計 §3.3・§3.6 の立証済み経路のみ。完了行なし・課金行不在・券消費の指紋だけでは再履行や取消を確定しない |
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
- **A-5**: 全抽選入口で破損セッションを隔離。管理復旧コマンドは §3 の保全・権利照合・別承認を満たす場合のみ、同一状態を条件に履歴を残して隔離を変更する。原本を直接削除しない。
- **A-6**: `GokujoPrizePool.fromConfig` の代替 4 品補完・重み `max(1)` を撤去。空/重み 0/確率範囲外は例外→onEnable fail-closed。
- **A-7**: 準備結果を消費履行より先に記録して同一attemptの読戻しを確認し、失敗・不明なら履行しない。成功表示は確定結果からのみ。
- **A-8**: gacha/core 両方の `GachaTicketItems` 非極上 lore を「1枚→1ランク下×9枚」へ。極上 lore は実装確認のうえ正確な文言へ。
- **B-1**: `FuguGachaScreen` に `pendingRaritySelection`（2 秒タイムアウト）。pending 中は有料系アクション無効、`activeSelectedRarity()` は pending を返す。
- **B-2**: SC 1039-1044 の結果差替を撤去し、失敗 notice を優先表示。
- **B-3**: `GachaLedgerDb.countPendingDeliveries(playerUuid)` を追加し、`pendingCount` と CLAIM 判定を台帳優先に。
- **B-4**: S2C 末尾 `balanceOk` 追加。取得失敗時は ok=false、SC は「残高取得失敗」表示。
- **B-5**: GN の画面分岐に `pendingGachaOpen` を追加し、他カスタム画面を閉じた後に開く。
- **B-6**: `GachaNetworking` の送信戻り値を結果種別にし、SC は成功時のみ音・失敗時は notice 表示。
- **B-7**: コイン抽選は COMMON 固定。100C は既定値として、価格表示はサーバーの有効価格を用いる。取得不能なら不明を表示し有料操作を保留する。券の天井は券棚へ。
- **B-8**: SN `formatCoins` の scale クランプ撤去（0..6）。S2C 末尾に `enchantMaxLevel`・`bandHints` を追加し、SC の「排出目安」を実設定から生成（旧サーバーは固定文言フォールバック）。
- **B-9**: サポート最小 360×226 を維持し、360 未満は非対応と計画書・コードに明記（320 は非ゴール）。
- **B-10**: 再抽選後の上振れ通知を `upside` 実値で判定。
- **B-11**: 「天井」ラベルは `pityTriggered` 等の実発動時のみ。
- **D-1**: スキーマ v2 履歴保持300件/人、S2C直近30件・図鑑、Companion 10件/ページ。設計 §3.3 の独立取引の履歴は欠落し得るため全経路同一取引と称さない。保持・到着範囲を表示し、履歴や図鑑は権利判定の正本にしない。
- **D-2**: `oddsLines` から GOKUJO を除外し極上説明を `GokujoPrizePool.oddsLines` に一本化。極上券面の確率固定値を撤去。
- **D-3**: `rerollSession` のフォールバック引き直しを撤去（解決不能は失敗・安全な返金）。0 円再抽選は「無料」表示へ統一。`GachaRerollCosts` にオーバーフロー・上限検査。
- **D-4**: `Prize.enchantKey` を `namespace:path` 正規化、`resolveEnchant`/`resolveEnchantByKey`/`enchantComponent` の末尾一致撤去、`gacha_sessions.prize_pool_version` 記録、`defaultRebuildPrize` は版一致時のみ。
- **D-5**: 起動時の読み取り照会は全体3秒まで。同一attemptの決済・未提供が確定するか効果と完了記録を不可分に確定できる経路のみ回復可。既確定結果は復元し、未課金・提供の不明、配送不明、矛盾は保留。詳細は設計 §3.3・§3.6。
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

- **状態**: 以下は単独版の実機・統合版の単体を区別した実装担当の `CLOSED PASS` 申告。Dotの承認ではない。HEAD・配布物のSHA・各ログと独立QAの対象版が一致するまで実装合格・統合後検証を確定しない。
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

### 受付47fd3588：静的監査の未解消ゲート
- 既存ゲーム数値・権利・C2S契約は変更しない。天井の「50連」は閾値と確定回を区別し、B-248適用経路の連続未達50回／次の1回の境界を同じ候補で照合する。
- 履歴の独立取引は結果との原子性を保証しない。履歴・図鑑は保持範囲内の参照表示であり、受領権の判断は権威台帳による。
- 既設移行・復旧、4組互換（旧接続からの応答、順序逆転、取消、非既定価格）、永続化失敗、課金不在と未提供の証拠を必須受入に追加。今回試験・本番・配布物照合は行っていない。ゲームルール等の提出側の承認記録は今回追認しない。

提出側の検証記録194行で実機対象は単独成果物 fa6db178…、192行で統合後成果物は f3a31fb7… と区別。単独版の実機申告、統合版の単体申告、Dot静的判定を別々に記録し、未撮影のB-1/B-2/B-4/B-5/B-6を実機合格としない。 配布manifest更新は統合時の申告差分として別記し、保護pinsや本番操作を許可しない。

---

## 9. 受付 47fd3588 監査対応計画（Fix-5・2026-12-19）

静的監査の保留記録（P1 4 件・照合保留）を受け、以下のとおり実装・文書・検証を修正する。既存のゲーム数値・確率・価格・C2S 契約・保護対象は変更しない。

### 9.1 P1 対応（必須）
1. **A-7 極上準備の必須永続化**: `gokujo_prepare_attempts` への同一 attempt の準備結果（hit/miss・claimId・prize）を保存し、書込後の読戻し内容一致を確認するまで消費履行 TX・成功通知・再抽選を開始しない。書込・読戻し失敗時は `CONSUMPTION_UNKNOWN_FROZEN` 側で保留し、履行 TX に進まず、当選通知・結果演出も出さない。`fulfillConsumptionTx` 内でも準備行の存在・内容一致（hit/claim/prize/player）を検証し、不一致ならTXをロールバックする。ログイン復旧の極上は保存済み準備行のみを再利用し、行が無い場合は再抽選せず凍結維持する。
2. **D-5 未課金確定・再履行の証拠条件**: Core 照会の `NOT_FOUND` は照会時点の不在観測であり、未課金確定の証明が揃わないため `CHARGE_UNKNOWN_FROZEN` へフォールバックする（`CHARGE_REJECTED_DEFINITIVE` への自動遷移を停止）。Phase 2 の自動再履行は `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` のうち、記録済み `charge_op_id` が非空・`charge_status=COMMITTED`・許可した単一 TX 原子履行 action_kind（`TICKET_BUY`/`COIN_CLASSIC`/`COIN_COMPANION_NEW`/`COIN_COMPANION_LEGACY`/`REROLL_*`）に限定し、業務完了行が既にある場合は矛盾として再履行しない。ログイン時消費復旧は単一 TX で `ticket_consumptions` の状態CASと業務行を不可分に確定できる経路のみとし、開始前に既存業務行を照合して存在時は凍結、極上は上記準備行必須とする。
3. **A-5 破損セッション原本・権利保全**: `gacha_sessions` からの削除経路を無効化（DELETE を実行しない）。管理コマンド `discard-corrupt-session` は破損判定後も失敗応答を返し、原本行および関連する支払い・券・景品・配送台帳を変更しない。将来の復旧は原本保全・権利照合・別承認を満たすオフライン手順とし、本バッチでは自動削除しない。
4. **B-1/B-5 古い応答・タイムアウト・画面保留の防護**: S2C 末尾に任意キー `selectionEchoRequestId` を追加し、C2S の既存 `requestId` フィールドを用いた `SELECT_RARITY` の確定応答だけを一致判定（requestId・rarity・connectionEpoch・screenGen の一致）に使う。2 秒タイムアウトは直前の確定選択へ明示復帰し、未確認の選択で有料操作を有効化しない。画面保留 `pendingGachaOpen` は接続世代・screenGen・seq で同一スナップショットを識別し、最新要求のみ保持、`open=false`・切断・世代変更で破棄、ドレイン時に現行スナップショット一致を確認する。

### 9.2 その他の監査ゲート対応
- **B-7 価格表示**: サーバーの有効価格 `pullCostMinor` を表示し、スナップショット未受信（seq<=0）や価格不明時は「価格不明」表示・コイン有料操作を保留する（固定 100C フォールバックを置かない）。
- **Core 照会 API 契約**: `ChargeLookupRequest.currencyId` を必須化（空・null 拒否）し、`CurrencyCore` は明示 currencyId のみで payload hash を再計算する（保存 posting からの推測フォールバックを撤去）。不正・不一致は fail-closed。
- **天井境界**: 本体天井の閾値（50 連）と確定回の区別（streak 48/49/50 の境界）を単体テストで明示する。既存の B-248 経路の値を変更しない。
- **履歴・図鑑**: 履歴は独立取引で結果と原子性を保証せず、保持範囲内の参照表示であり受領権の判断は権威台帳による旨を文書化する（コードの権利判定に使わない）。
- **移行・互換・移行後復旧**: v1→v2 は追加のみの起動時取引・失敗時起動停止・v2 後の旧版起動禁止を維持し、4 組互換テストへ新末尾キー（旧サーバー欠落時既定・取消・順序逆転・非既定価格）を追加する。
- **検証記録の版分離**: 実機申告（単独版 FuguCore.jar `fa6db178…`）と統合後単体申告（統合版 `f3a31fb7…`）、Fix-5 後の検証を別々に記録し、未撮影の B-1/B-2/B-4/B-5/B-6 を実機合格としない。manifest 更新は申告差分として扱い、保護対象への操作許可ではない。

### 9.3 完了条件（Fix-5）— 結果（2026-12-19）
- [x] 単体テスト全実行（触った 6 モジュール＋`compileClientBotJava`）PASS — Fix-5 ブランチ版 **394 suites / 2,637 tests**、main `a6d7721d` 取り込み後 **405 suites / 2,773 tests / failures 0 / errors 0 / skipped 1（既知）**（[fix5-unit-tests-summary.txt](../audits/2026-12-19-B-279-fix5-unit-tests-summary.txt) / [merged-summary](../audits/2026-12-19-B-279-fix5-unit-tests-merged-summary.txt)）。
- [x] 独立パトロール 4 体（Ember×3＋Savant×1）**全員 PASS（P0=0 / P1=0）**。P2/P3 の実害防止小修正後、単体テスト再実行 PASS。
- [x] 実機再検証 2 回連続 PASS と証跡保存 — Fix-5 ブランチ版 FuguCore.jar `2e5805fe…` / deploymentId `9c4a0b98…`、slot-2: `b248` 15/15×2、`b175` 7/7×2、実クライアント `auction-gacha-ui -RequireCompanion` 15 枚×2（`fuguErrors=0`・ゲート検証・SHA 復元一致）、Visual QA **PASS（P0=0/P1=0/P2=0/P3=0）**。main 取り込み後は FuguCore.jar `b0d4b293…` / deploymentId `dc7dd225…` で `b248` 15/15×2・`b175` 7/7×2 PASS。統合版実クライアントは他レーンの `gui-client` 占有のため未再実行（Fix-5 ブランチ版の 2 回連続を証跡、検証記録 §10.3 に明記）。証跡 [fix5/](../audits/2026-12-19-B-279-evidence/fix5/) / [fix5-merged/](../audits/2026-12-19-B-279-evidence/fix5-merged/)。未実施項目は検証記録 §7 に未検証と明記。
- [x] 監査再提出用に計画書・設計メモ SHA と検証記録を更新（旧受付結果と混同しない）。
- [x] main 統合（merge `fe6ff328`）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を main 上で更新。
- [ ] 監査再提出（最終版をキューへ提出し、結果を検証記録 §11 に追記）。
