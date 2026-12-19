# B-302 — ミニオン周り総合改修（入手導線・アップグレード徴収・管理UI・自動売却5分・生活職XP・日本語化）

- **状態**: `計画`（最終監査官の計画検査待ち。**GO（P0/P1=0）まで実装に入らない**）
- **作成日**: 2026-12-20
- **基準 main**: `13a2f10f`
- **作業ブランチ / worktree**: `feat/b302-minion-overhaul` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b302-minion-overhaul`（B-300/B-301 は他レーンが使用済みのため B-302 へ改番。旧 B-300 計画は破棄）
- **レーンID**: `ses_d700898dcffe3XdyhsvHUArn4E`
- **対象モジュール**: `fugu-minion-bridge`, `fugu-life`, `fugu-command-hub`, `fugu-companion-fabric`（`src/clientBot` 検証シナリオのみ）, `distribution`, `docs`
- **設計メモ / 分析**: [2026-12-20-minion-overhaul-analysis-and-design.md](../audits/2026-12-20-minion-overhaul-analysis-and-design.md)
- **保護対象**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB/playerdata・`secrets/`・`ai-worker/`・人 OP 名 5 名は不接触（非出力）。他レーン（B-287/B-257/B-277/B-286/B-268e/B-269/B-271 等）の変更を削除・上書きしない。作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない。

---

## 1. ユーザー確定仕様（2026-12-20 質問ツール回答済み）

| 項目 | 確定仕様（勝手に変更しない） |
|---|---|
| スコープ | **A〜G すべて**: A アップグレード徴収バグ修正 / B 入手導線 / C ガイド・日本語化・配置権限 / D ミニオン管理UI / E 自動売却調整 / F 生活職XP連携 / G 実機検証 |
| A 支払い | **Core 台帳で確実に徴収**。現行 AxMinions の金額要件を維持（Lv2〜10: 1,000 / 3,000 / 10,000 / 20,000 / 50,000 / 150,000 / 500,000 / 1,000,000 / 5,000,000 ふぐコイン＝計 6,734,000）＋アクション数要件（累計 `getActionAmount`、AxMinions と同一判定） |
| B 入手ルール | **全職コンプリート型**: 生活職 7 職すべてが Lv10 に到達で 1 体、全職 Lv20 で 1 体、…全職 Lv100 で 1 体（最大 10 体/人）。達成数 = `floor(min(7職のレベル) / 10)`（0..10） |
| B 種類 | **受取時に 7 種から選ぶ**: Miner / Lumberjack / Farmer / Fisher / Crafter / Collector / Slayer。**seller は対象外** |
| B 受取 | **`/menu` ミニオン管理パネルから手動受取**。受取待ち件数を表示し、種類を選んで受取。インベントリ満杯・保存失敗・生成失敗は**未付与・未消費**（保留） |
| C 配置権限 | AxMinions `place-permissions: false` にして**誰でも配置可**（配置上限は AxMinions 既定 5 体のまま） |
| D UI | **既存 `/menu` インライン `minionsell` パネルを拡張**（新規 Companion 専用画面・新規チャネルは作らない） |
| E 自動売却 | **5 分ごと**・対象は現行どおり**全非 seller ミニオン**（稼働状態は不問）・**日次上限なし（`daily-cap-coins: 0`）維持** |
| F 生活職XP | **アクション比例＋日次上限**: 対応職へアクション増分 1 回 = 1 XP、**1 日上限 500 XP/人**（base XP、超分は繰越なし）、既存のメイン +20% / サブ 50% ルール適用。Collector は対応職なし（XP なし） |
| G 検証 | 実配置・チェスト接続・実入金・アップグレード徴収・マイルストーン受取・パネル表示を実機検証し、**スクリーンショット等の証拠を `docs/audits/` に保存**（証拠のないものは未検証と明記） |

---

## 2. ゴール / 非ゴール

### ゴール
1. **A**: ミニオンアップグレードで Core 台帳から現行金額が確実に引き落とされ、**支払いなしにレベルが上がらない**。支払い済みなのに未適用・二重課金が起きない（ジャーナル＋照会＋冪等）。
2. **B**: 全生活職コンプリート型マイルストーン（Lv10/20/…/100）で `/menu` からミニオンを 1 体受け取れる（7 種選択、生涯最大 10 体）。
3. **C**: 配置権限を開放し、`/kasegi`・`/menu`・プレイヤー文書・AxMinions メッセージ（日本語）で入手〜運用が説明されている。
4. **D**: `/menu` のミニオン管理パネルで、自分のミニオン一覧（種類/Lv/座標/稼働/警告/ツール/チェスト等）、自動売却設定、受取待ち、選択ミニオンのアップグレード要件・実行ができる。
5. **E**: 自動売却が 5 分間隔で動く（既存の保護・台帳契約は不変）。
6. **F**: ミニオン作業のアクション増分に応じて対応生活職へ XP が入る（1 日上限 500 XP/人）。
7. **G**: 単体テスト・独立パトロール・実機検証（2 回連続 PASS）・証跡・計画 CLOSED まで完了。

### 非ゴール（触らない・やらない）
- seller ミニオンの解禁（`AxSellerDenyListener` と `MinionBatchRunner` の seller スキップ維持）。
- AxMinions JAR そのものの改造・SHA ピン変更。
- 自動売却の価格式・保護対象（`MinionStackRules`）・台帳支給方式（`postSourceRewardAsync` / `minion_sell`）・ジャーナル v2 / B-238 契約の弱体化。
- 自動売却の日次上限・対象条件（稼働中限定など）の変更。
- 新規 Companion 専用画面・新規チャネル・クライアント Mod の本番配線（検証用 `clientBot` シナリオ追加を除く）。
- Jobs XP 連携、生活職コイン/クエスト進捗/ルーン XP の付与（F は **JOB_XP のみ**）。
- 本番配備・`pins.json`・本番 DB 変更・実 Discord/API 操作。
- B-296 関連（`docs/batches/B-296-*.md` 等）や他レーンの計画書・コードの変更。

---

## 3. ロックした判断（契約・互換性制約）

### 既存契約の維持
- `/minionsell [on|off|status|run]` と既存パネル actionId（`toggle_on` / `toggle_off` / `run_now` / `confirm_run` / `cancel_run`）の互換維持。
- `OwnerBook` / `SellJournal` v2 / `MinionTradeLog` / `MinionPriceMath` / `MinionSellPlanner` / `MinionDay` の既存会計契約は変更しない。
- `MinionStackRules` の保護（バッグ・ガチャ・極端ポーション・中身入り容器・ミニオンヘッド・呪い・レイド/料理/ボスライフ PDC・装備保護・取引購入印）は一切弱めない。
- `LifeSkillService` SPI の型・既存 `activityService` の原子性・重複検出・`main_bps`/`xpBps` ルールは変更しない。
- `HubPanelView` の上限（metrics 4 / sections 6 / rows/section 24 / actions 8 / input 1）と actionId 制約 `[a-z0-9_]{1,32}` を守る。`HubWireCodec` の既存仕様は変更しない。
- UI は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（`/menu` 準拠・非ネオン・既存パネル表現）に従い、生カラーコード・絵文字依存を避ける。

### A: アップグレード徴収の方式（コード確認済みの制約）
- AxMinions `MinionInventoryListener.onInventoryClickEvent` は `event.isCancelled()` を確認せず処理するため、**クリック cancel による横取りは不成立**。
- 採用方式:
  1. `distribution/configs/axminions/config.yml` から `gui.items.upgrade` を除去し、AxMinions GUI にアップグレード項目を出さない（起動時に自動復元されないことを実機確認。復元される場合は計画追補で代替を明記）。
  2. 防衛線として `FuguMinionBridge` が AxMinions API `getIntegrations().register(...)` で **fail-closed 独自 `EconomyIntegration`** を登録（`getBalance`→0.0、`giveBalance`/`takeBalance`→no-op＋FINE ログ）。seller は禁止済み・charge は無効のため他機能への影響なし。
  3. Fugu 側アップグレードを `/menu` パネルに実装:
     - 要件は AxMinions と同一: `minion.getType().getDouble("requirements.money", nextLevel)` / `"requirements.actions"`、`getActionAmount()` 比較、`minion.getType().hasReachedMaxLevel(minion)` / `nextLevel <= 10`。
     - 金額変換は `currency-scale`（既定 2、0..9 のみ）で major→minor 厳密整数化。不正 scale・端数・負値は fail-closed 拒否。
     - 課金は Core `CurrencyService.postSinkChargeAsync`（`IdempotencyKey` = `minion-upgrade-<uuid>`、reason `minion_upgrade`、player debit + system sink）。**COMMITTED 確認後のみ**メインスレッドで `minion.setLevel(nextLevel)`（永続化は AxMinions API の既存挙動に従う。必要なら `markDirty()` を確認して呼ぶ）。
     - **永続ジャーナル**（`plugins/FuguMinionBridge/upgrades/`）を課金前に書き、起動時・定期処理で復旧: COMMITTED かつ対象ミニオン（記録した owner / world / locationId / type / fromLevel）が同レベルで存在 → レベル適用、既に上レベル → 適用済みとして削除、ミニオン不在・矛盾 → 自動返金せず隔離ログ＋証跡保持。NOT_FOUND/UNKNOWN は `lookupSinkChargeAsync` で照合し、二重課金しない。
     - 同一ミニオンの in-flight ロックで連打・並行アップグレードを拒否。失敗・残高不足・照会不確定はレベル変更なし＋通知。

### B: マイルストーン報酬の契約
- 達成数 = `min(7 職すべてのレベル) / 10` の切り捨て（Lv1 未満なし、0..10 にクランプ）。
- 受取済み数（0..10）を `plugins/FuguMinionBridge/milestone-claims.txt` に原子的保存（一時ファイル＋置換、起動時検証、破損時は fail-closed で受取拒否・ログ）。
- 受取順序: オンライン確認 → プロフィール再取得 → `claimed < achieved` → 種類が 7 種の許可リスト（seller 拒否）→ インベントリ空き確認 → **claimed+1 を永続化** → AxMinions API `MinionTypes.valueOf(type).getItem(1, 0, 0)`（相当のシグネチャ、実装時に確認）でアイテム生成 → 付与。付与失敗・余り発生時はロールバック（claimed を戻す）し、未付与を保証。保存失敗時は付与しない。
- アイテムは AxMinions 純正の配置可能アイテムと同一（PDC `Keys.MINION_TYPE` 等を含む）。Lv1・actions 0・storage 0。
- 受取後はチャット／パネル通知 1 行。未接続（FuguLife 不在）は達成 0 扱いで案内表示。

### E: 間隔 5 分
- `FuguMinionBridgePlugin` の既定フォールバックと同梱 `config.yml` を `interval-minutes: 5` に変更。テストの既定値期待も追随。
- 既存サーバー（検証スロット・本番）の既存 `config.yml` は自動では書き換わらないため、検証スロットではテスト時に 5 へ更新（終了時復元ルールに従う）、本番反映時の手動/config 差分は収束報告に明記。

### F: 生活職XP連携の契約
- `fugu-life`: 外部ソース `fugu_minions` を `RegisteredSourceRegistry` に登録（親仕様: domain `minion`, entityKind `action`, 3 components）。専用価格クラスを `LifeCompanionUiService` の production pricing に登録:
  - アクションキー: `minion_action_miner`（MINER）/ `minion_action_lumber`（HARVESTER_CHEF）/ `minion_action_farmer`（HARVESTER_CHEF）/ `minion_action_fisher`（ANGLER）/ `minion_action_crafter`（BLACKSMITH）/ `minion_action_slayer`（EXPLORER）。
  - `unitBaseMinor=0`、`unitBaseXp=1`、`maxCount=500`、`pricingVersion=1`、`taxPolicyVersion="v1"`、`eligibleBranches={JOB_XP}` のみ（COIN_PAYOUT / QUEST_PROGRESS / RUNE_XP / BYPRODUCT なし）、`firstDiscovery=false`。
- `fugu-minion-bridge`: 5 分ごとの定期処理で、全配置ミニオン（seller は除外、オンライン/オフライン・自動売却 ON/OFF と無関係）の `getActionAmount()` 前回値からの増分を算出。初回観測は基準値保存のみで付与しない。
  - 対応職: miner→MINER, lumber/farmer→HARVESTER_CHEF, fisher→ANGLER, crafter→BLACKSMITH, slayer→EXPLORER, collector→XP なし。
  - 1 日（東京 02:00 区切り、`MinionDay` と同一）の **base XP 上限 500/人**。残り上限を超える増分は切り捨て（翌日繰越なし）。1 イベントの `count` は残上限以下（≤500）。
  - `LifeSkillService.recordActivity` を非同期（スレッド安全）で呼ぶ。冪等: `(minionKey, fromAction, toAction)` から決定的に operationId / parentId を生成し、クラッシュ再送でも二重付与しない。`parentId` は `CanonicalParentId("minion","action",List.of(ownerUuid, minionKeyShort, from+"_"+to))`（各要素 64 文字以内、`[A-Za-z0-9._-]` のみ）。
  - 前回アクション値・当日付与数は `plugins/FuguMinionBridge/life-xp-state.txt` に原子的保存。保存不能・破損時は付与しない（fail-closed、ログ）。ミニオン消滅・再設置で値が減少した場合は基準をリセット。
  - メイン +20% / サブ 50% は既存 `LifeActivityService` の `xpBps` が適用する（2 重適用しない）。

### C: 配置権限・日本語化・ガイド
- `distribution/configs/axminions/config.yml`: `place-permissions: false`、`gui.items.upgrade` 除去。`distribution/configs/axminions/messages.yml`（上流英語の全キーを日本語化、プレースホルダ `<...>` 保持）を追加し、`stage-prod-26.2.ps1` の AxMinions シードでコピー（既存挙動を壊さない）。AxMinions が既存 `messages.yml` を上書きしないことを実機確認。
- `fugu-command-hub`: `HubCatalog` の `minionsell` 表示名・説明、`EarningGuideCatalog` のミニオンカード更新（全職Lv10/20/…/100で1体・受取は `/menu`・5 分ごと自動売却・アップグレードは `/menu`）。テスト期待値更新。
- `docs/player/17-qol.md` / `02-commands.md` に入手〜運用を追記。`docs/ops/S5-4-AXMINIONS.md` 等の運用記述を現行方針（seller 禁止維持・place-permissions false・Fugu パネルでアップグレード）へ更新。

### D: パネル UI
- `MinionHubPanelProvider` を拡張し、以下を表示可能にする（上限内）:
  - メトリクス: 自動売却 ON/OFF、受取待ち数、本日の売却額、日次上限。
  - セクション: 設定と本日の状況 / 自分のミニオン一覧（種類・Lv・座標・稼働/警告・ツール有無・チェスト有無等。選択行 actionId `select_<n>`）/ 選択中ミニオンの詳細とアップグレード要件（次 Lv 費用・必要アクション・現在アクション・実行可否）/ 生活職マイルストーン（最小職レベル・達成数・受取済み・次目標）/ 受取 7 種の選択行（actionId `claim_<type>`、受取待ち > 0 かつ許可時のみ） / 通知・案内。
  - アクション: 既存互換の `toggle_on` / `toggle_off` / `run_now` / `confirm_run` / `cancel_run` に加え、`upgrade_selected`・`clear_selection`（受取 7 種は行 actionId で対応）。actionId は `[a-z0-9_]{1,32}`。
- 操作時は毎回最新のオンライン状態・所有者・レベル・要件を再検証（古い選択インデックスは無効化して通知のみ、副作用なし）。
- 自動売却・OP 実行・既存テスト API（`MinionHubPanelProviderTest` の既存契約）を壊さない。既存の 「今すぐ実行 (OP)」確認フロー維持。

---

## 4. 手順 / レーン分割

### 4.1 実装前（指揮官）
1. 本計画書と設計メモを最終監査官（Dot 監査 `bridge.ps1 -Mode submit`）へ提出し、判定を `docs/audits/2026-12-20-B-302-plan-audit.md` に記録。**GO（P0/P1=0）まで実装しない**。指摘は追補で反映し再監査。
2. GO 後に実装レーンを起動（Muse Ember 1.1-max、ファイル非重複）。

### 4.2 実装レーン（並列・担当ファイル非重複）
- **L1 `fugu-minion-bridge`**（Ember #1）:
  - 新規: アップグレード徴収サービス＋永続ジャーナル＋復旧、fail-closed `EconomyIntegration` 登録、マイルストーン受取簿＋受取処理、生活職 XP ブリッジ＋状態ファイル、`MinionHubPanelProvider` 拡張、既定間隔 5 分、関連テキスト・単体テスト。既存の会計/ジャーナルクラスは必要最小限の追加のみ。
- **L2 `fugu-life`**（Ember #2）:
  - 新規: ミニオンアクション価格テーブル登録＋`fugu_minions` ソース／親仕様登録（`LifeCompanionUiService` の構成箇所）＋単体テスト。SPI・既存価格・既存テストの回帰なし。
- **L3 導線・設定・文書**（Ember #3）:
  - `fugu-command-hub`（`HubCatalog` / `EarningGuideCatalog` とテスト）、`distribution/configs/axminions/{config.yml,messages.yml}`、`distribution/scripts/stage-prod-26.2.ps1` のシード処理、`docs/player/*`、`docs/ops/S5-4-AXMINIONS.md` 等。`docs/STATUS.md` / `NEXT-CONTEXT.md` は触らない。
- **L4 検証シナリオ**（L1 の API 契約確定後、Ember #4）:
  - `distribution/live-test/scenarios/` 新規シナリオ、`fugu-companion-fabric/src/clientBot` 実クライアントシナリオ（`FuguClientBotMod` 登録は既存分岐と非衝突位置へ追加）、`distribution/scripts/real-client-test.ps1` 等の限定分岐。
  - 既存シナリオ `minion-autosell.mjs` の回帰維持。

### 4.3 検証（実装後・指揮官が編成）
1. 対象モジュール単体テスト（`--rerun-tasks`）＋既知 2 件以外の失敗 0。結果を `docs/audits/2026-12-20-B-302-unit-tests.txt` に保存。
2. 独立パトロール 4 体（Muse Ember×3＋SubQ Savant×1、新規セッション・Read-Only・自己検証禁止）を観点分割:
   - P-A: アップグレード徴収・fail-closed Economy・ジャーナル復旧・二重課金防止。
   - P-B: マイルストーン受取・パネル UI 契約・既存パネル互換・権限/原子性。
   - P-C: 生活職 XP（ソース/価格/上限/冪等/倍率）・5 分間隔・distribution 設定/シード・日本語メッセージ・ガイド/文書。
   - P-D: 検証シナリオ・証跡・テスト網羅・他モジュール回帰・保護ルール（Savant 混成）。
   - 指摘 P0/P1 は修正→再パトロール、P2 は原則修正または記録。
3. ライブ検証（予約キュー経由・`slot-2`/`slot-3` 優先）: 対象シナリオ **2 回連続 PASS**。スロット変更前後 SHA 一致復元・リース解放。検証スロットの `config.yml` を 5 分/`place-permissions: false` 等へ変更した場合は復元を証跡化（本番・`slot-1` は触らない）。
4. 実クライアント検証（OpenGL・`gui-client` 予約）: パネル表示・受取・アップグレード・ミニオン配置/リンク/売却を **2 回連続 PASS**、スクリーンショットを `docs/audits/2026-12-20-B-302-evidence/` に保存。Visual QA（画像入力モデル）で目視確認し `docs/audits/2026-12-20-B-302-visual-qa.md` に記録。
5. 検証記録 `docs/audits/2026-12-20-B-302-verification.md`（実施・未実施・証跡パス・数値・SHA）とパトロール総括を作成。未検証は未検証と明記。
6. `main` 統合は `fugu-coord.ps1 acquire -Owner ses_d700898dcffe3XdyhsvHUArn4E -Resources merge -Wait` → `check-main-clean` → 1 本マージ → lease 解放 → `lane-done`。統合後に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新と計画書 CLOSED 化（統合担当が実施）。

---

## 5. 完了条件（すべて満たすまで CLOSED と報告しない）

- [ ] 最終監査官 GO（P0/P1=0）を得てから実装着手。
- [ ] A〜G の全確定仕様が実装されている（A 徴収 / B マイルストーン / C ガイド・日本語・配置権限 / D パネル / E 5 分 / F 生活職XP / G 検証）。
- [ ] アップグレード: 残高十分でも Core 台帳から正確に引き落ち、残高不足・失敗・不確定ではレベルが上がらない。二重課金・支払い済み未適用がない（単体＋実機）。
- [ ] マイルストーン: `min(7職レベル)/10` の達成数のみ受取可能、7 種選択、seller 拒否、満杯/保存失敗で未消費、二重受取なし（単体＋実機）。
- [ ] パネル: 一覧・状態・ON/OFF・受取・アップグレード・OP 実行が動作し、既存パネル互換テスト PASS。
- [ ] 生活職 XP: 対応職のみ・1 アクション=1XP・500XP/日上限・メイン/サブ倍率・冪等・初回遡及なし・Collector なし。
- [ ] 自動売却既定 5 分、対象条件・上限・保護・会計は不変。既存 `minion-autosell` 回帰 PASS。
- [ ] AxMinions `messages.yml` 日本語化、`place-permissions: false`、`gui.items.upgrade` 除去が実機で有効（自動復元なし）。
- [ ] 触ったモジュールの単体テスト全実行（`fugu-minion-bridge` / `fugu-life` / `fugu-command-hub`＋関連回帰）で既知環境依存 2 件以外の失敗 0、結果ファイル保存。
- [ ] 独立パトロール 4 体（Ember×3＋Savant×1）合格（P0/P1=0）＋指摘再確認。
- [ ] ライブ検証 2 回連続 PASS、実クライアント検証 2 回連続 PASS、スクリーンショット証跡保存、Visual QA 実施・記録。
- [ ] `docs/audits/2026-12-20-B-302-verification.md` / パトロール総括 / 計画書 CLOSED / main 統合・STATUS・NEXT-CONTEXT 更新。
- [ ] 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名・他レーン未接触。

---

## 6. 実装チャットへの依頼文（各レーン共通の前提）

- 日本語で簡潔に報告。結論先。生ログ貼付は最小限。
- 着手前に本計画書と設計メモを読む。仕様の数値（金額・上限・間隔・XP・種類）を変えない。迷う点は指揮官へ返す。
- 自分の担当ファイル以外を編集しない（L1〜L4 の範囲を厳守）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は編集しない。
- 自己検証のみで完了報告しない（検証は独立パトロールと指揮官が行う）。単体テストは実装者も実行して結果を添えるが、合格判定は独立パトロール。
- 実機検証は予約キュー経由（`live-test.ps1` / `real-client-test.ps1`）。スクリーンショットを `docs/audits/2026-12-20-B-302-evidence/` に保存。
- 保護対象（本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・人 OP 名）には一切触れない・出力しない。
- 不明点・危険な設計変更は実装を止めて指揮官に報告する。
