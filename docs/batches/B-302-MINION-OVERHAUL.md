# B-302 — ミニオン周り総合改修（入手導線・アップグレード徴収・管理UI・自動売却5分・生活職XP・日本語化）

- **状態**: 計画・着工保留。現行B-302の静的差分監査案（HEAD c578e62bf6479a41b6d6e9a95cee0a8663d51a0c）。OpenCodeの正式受付は未着。文書だけを修正する。着工、実行、テストスロット起動、配備、外部接続、本番、統合、CLOSEDは承認しない。
- **作成日**: 2026-12-20
- **基準 main**: `13a2f10f`
- **監査対象**: 現行wt-b302-minion-overhaul。旧B-300ミニオン改修からの改番。計画・設計の安全条件は今回の差分では解消していない。
- **レーンID**: `ses_d700898dcffe3XdyhsvHUArn4E`
- **対象モジュール**: `fugu-minion-bridge`, `fugu-life`, `fugu-command-hub`, `fugu-companion-fabric`（`src/clientBot` 検証シナリオのみ）, `distribution`, `docs`
- **設計メモ / 分析**: [2026-12-20-minion-overhaul-analysis-and-design.md](../audits/2026-12-20-minion-overhaul-analysis-and-design.md)
- **実装契約追補**: [2026-12-20-B-302-implementation-contract-addendum.md](../audits/2026-12-20-B-302-implementation-contract-addendum.md)（監査返却 `blocked`・パトロール D・追加ユーザー確認への回答。個体 ID/世代、DB 読戻し、Core メール発行＋引渡し証明、XP 予約/帰属日、設定差分適用、検証マトリクス）
- **保護対象**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB/playerdata・`secrets/`・`ai-worker/`・人 OP 名 5 名は不接触（非出力）。他レーン（B-287/B-257/B-277/B-286/B-268e/B-269/B-271 等）の変更を削除・上書きしない。作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない。

---

## 1. 提出側の仕様記録（本監査で実行承認はしない）

| 項目 | 確定仕様（勝手に変更しない） |
|---|---|
| スコープ | **A〜G すべて**: A アップグレード徴収バグ修正 / B 入手導線 / C ガイド・日本語化・配置権限 / D ミニオン管理UI / E 自動売却調整 / F 生活職XP連携 / G 実機検証 |
| A 支払い | **Core台帳で確実に徴収**。提出側のLv2〜10の既存金額とアクション要件を維持する案。実効値の確認と表示額・徴収額の一致が承認後の検証条件 |
| B 入手ルール | **全職コンプリート型**: 生活職 7 職すべてが Lv10 に到達で 1 体、全職 Lv20 で 1 体、…全職 Lv100 で 1 体（最大 10 体/人）。達成数 = `floor(min(7職のレベル) / 10)`（0..10） |
| B 種類 | **受取時に 7 種から選ぶ**: Miner / Lumberjack / Farmer / Fisher / Crafter / Collector / Slayer。**seller は対象外** |
| B 受取 | **/menuから手動で7種を選択**。確実に未付与なら未消費、結果不明は引渡し権を保留し、消費確定・再付与を禁止 |
| C 配置権限 | 一般プレイヤーの配置を開く設計。配置済み上限5を維持する案で、所持・生涯受取上限や権限の実効上限とは区別。全経路で実効ルールを検証できなければ開放しない |
| D UI | 既存 /menu インライン minionsell を拡張。対応Companionの要件は§3Dを参照。新規のCompanion画面・チャネルなし |
| E 自動売却 | **5 分ごと**・対象は現行どおり**全非 seller ミニオン**（稼働状態は不問）・**日次上限なし（`daily-cap-coins: 0`）維持** |
| F 生活職XP | **アクション比例＋日次上限**: 対応職へアクション増分 1 回 = 1 XP、**1 日上限 500 XP/人**（base XP、超分は繰越なし）、既存のメイン +20% / サブ 50% ルール適用。Collector は対応職なし（XP なし） |
| G 検証 | 実配置・チェスト接続・実入金・アップグレード徴収・マイルストーン受取・パネル表示を実機検証し、**スクリーンショット等の証拠を `docs/audits/` に保存**（証拠のないものは未検証と明記） |

---

## 2. ゴール / 非ゴール

### ゴール
1. A: Coreの確定と同一操作のAx永続適用を分ける。適用の証拠なしに成功とせず、未適用・不明の権利は保持。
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
   1. Ax標準GUIの有償更新項目を無効化する案。構成の再展開、提供側連携不在、起動順、再起動・reload等で上位化が別経路から成立しないことを別承認後に確認。除去だけを証明としない。
   2. 独自EconomyIntegrationは登録の候補に留める。登録・選択・実効プロバイダを正に確認できなければFuguの課金/更新を無効とし、ネイティブも停止できないなら配置・使用の開放や本番導入を停止。ゼロ残高やno-opの副作用なしを断定しない。
  3. Fugu 側アップグレードを `/menu` パネルに実装:
     - 要件は AxMinions と同一: `minion.getType().getDouble("requirements.money", nextLevel)` / `"requirements.actions"`、`getActionAmount()` 比較、`minion.getType().hasReachedMaxLevel(minion)` / `nextLevel <= 10`。
     - 金額変換は `currency-scale`（既定 2、0..9 のみ）で major→minor 厳密整数化。不正 scale・端数・負値は fail-closed 拒否。
      - アップグレードは配置ごとに再利用不能な個体ID・設置世代と所有者、from/to、費用と通貨、取引キーを不変の意図として送出前に耐久保存。Core確定結果を同一操作に結び付ける。適用直前に同じ個体・世代と要件、現行レベルを主スレッドで再確認し、適用を証明できる手続がなければ徴収も適用も開始しない。AxMinionsの同一操作に対する永続読戻し、または同等の耐久証拠で確定するまで権利と意図を保持。高いレベル、同じ座標、インメモリ値、一般的なNOT_FOUNDだけでは確定としない。不明は再受付・再課金・変更・自動返金・記録削除なし。
      - 記録の消失、別世代、再照合の未確定時は同一権利を保留。取引キーは操作に固定し、起動後に新しいキーを発行しない。
      - in-flightロックは耐久記録・復元を置換しない。失敗表示は確実な失敗に限定し、未確定とは区別する。

### B: マイルストーン報酬の契約
- 達成数 = `min(7 職すべてのレベル) / 10` の切り捨て（Lv1 未満なし、0..10 にクランプ）。
- 受取数の管理案は、耐久な受取権と引渡し状態を保存する方式に置換する。破損・欠落・復元不明は空から再開せず停止。
- 達成段階・所有者・選択した種類・引渡し操作IDを一意な受取権として、生成や引渡しの前に耐久保存。引渡し前拒否の根拠と、引渡し中・結果不明を区別する。インベントリの空き確認は予約ではないため確定直前に再確認。本人限定の永続受取権は発行・保持の証拠であって受領の証拠ではない。同一操作で本人が品物を受領し耐久的に確認できたときだけ受取済みを確定。確認手段を実装仕様として示せるまでは新規引渡しをOFFにする。未付与が証明できた場合だけ権利を戻し、結果不明なら権利・種類を保持し再付与も消費もしない。受取数だけの先行加算・巻き戻しでは代替しない。 表示名LumberjackとAxの確認済みtype ID lumberは明示マッピングし、未確認IDを大文字小文字変換や別名推測で付与しない。
- アイテムは AxMinions 純正の配置可能アイテムと同一（PDC `Keys.MINION_TYPE` 等を含む）。Lv1・actions 0・storage 0。
- 確定後だけ成功通知。FuguLife不在・プロフィール不明は『未確認』表示にし、達成0や失効を断定せず現行権利を保持。

### E: 間隔 5 分
- `FuguMinionBridgePlugin` の既定フォールバックと同梱 `config.yml` を `interval-minutes: 5` に変更。テストの既定値期待も追随。
- 既存サーバー（検証スロット・本番）の既存 `config.yml` は自動では書き換わらないため、検証スロットではテスト時に 5 へ更新（終了時復元ルールに従う）、本番反映時の手動/config 差分は収束報告に明記。

### F: 生活職XP連携の契約
- `fugu-life`: 外部ソース `fugu_minions` を `RegisteredSourceRegistry` に登録（親仕様: domain `minion`, entityKind `action`, 3 components）。専用価格クラスを `LifeCompanionUiService` の production pricing に登録:
  - アクションキー: `minion_action_miner`（MINER）/ `minion_action_lumber`（HARVESTER_CHEF）/ `minion_action_farmer`（HARVESTER_CHEF）/ `minion_action_fisher`（ANGLER）/ `minion_action_crafter`（BLACKSMITH）/ `minion_action_slayer`（EXPLORER）。
  - `unitBaseMinor=0`、`unitBaseXp=1`、`maxCount=500`、`pricingVersion=1`、`taxPolicyVersion="v1"`、`eligibleBranches={JOB_XP}` のみ（COIN_PAYOUT / QUEST_PROGRESS / RUNE_XP / BYPRODUCT なし）、`firstDiscovery=false`。
- `fugu-minion-bridge`: 5 分ごとの定期処理で、全配置ミニオン（seller は除外、オンライン/オフライン・自動売却 ON/OFF と無関係）の `getActionAmount()` 前回値からの増分を算出。初回観測は基準値保存のみで付与しない。
  - 対応職: miner→MINER, lumber/farmer→HARVESTER_CHEF, fisher→ANGLER, crafter→BLACKSMITH, slayer→EXPLORER, collector→XP なし。
  - 東京02:00区切りでbase XP500/人。帰属を確定できた当日分だけ処理し、上限超過を翌日に流用しない。
  - ミニオンの個体ID・設置世代・所有者・職・連続アクション区間・帰属日で操作を固定する。置換や所有者変更など連続性が不明なら基準のみ保存。東京02:00で増分の帰属日を判定できない区間は推測で当日付与しない。送出前に同一所有者・日で耐久的に上限を予約し、予約・履歴・活性接続を同じ直列境界で管理。操作IDと内容を保ち、成功や同一結果を記録できたときだけ確定し、不明は水位を進めず予約を保持。失敗を未付与と推定して別名で再送しない。
  - 状態不明・外部照合不可では連携を停止。日ごとの予約と照合結果から復旧し、同じ区間の再観測・別サイズ再送で二重計上しない。 Life側の実受理日と予約日がずれる可能性があるため、日が変わった後に別日付として遅延再送しない。権威側で同一日を保証できなければ付与停止。
  - メイン +20% / サブ 50% は既存 `LifeActivityService` の `xpBps` が適用する（2 重適用しない）。

### C: 配置権限・日本語化・ガイド
- 配置・アップグレード表示・日本語訳は別承認後の設定変更案。実効対象キーのみ型・重複・文字コード・プレースホルダを確認し反映。既存調整や訳を一括上書きしない。原本と元不在を世代別に保存し、同世代にだけ差分復元、二度適用で無変更。起動後の自動再展開・配置上限は未検証。
- `fugu-command-hub`: `HubCatalog` の `minionsell` 表示名・説明、`EarningGuideCatalog` のミニオンカード更新（全職Lv10/20/…/100で1体・受取は `/menu`・5 分ごと自動売却・アップグレードは `/menu`）。テスト期待値更新。
- `docs/player/17-qol.md` / `02-commands.md` に入手〜運用を追記。`docs/ops/S5-4-AXMINIONS.md` 等の運用記述を現行方針（seller 禁止維持・place-permissions false・Fugu パネルでアップグレード）へ更新。

### D: パネル UI
- 表示上限内で構成。自動売却ONにする前に、自分で収納に入れた保護対象外の物も売却され得ることを示す。生涯受取最大10と同時配置の既定5は違う上限と表示。
  - メトリクス: 自動売却 ON/OFF、受取待ち数、本日の売却額、日次上限。
  - セクション：状況・一覧・固定選択・詳細/強化・マイルストーン・種類選択と案内。所有者の行だけを表示し、確定に使用する対象・元先レベル・表示金額は後述の一度限りの操作に固定。
  - アクション: 既存互換の `toggle_on` / `toggle_off` / `run_now` / `confirm_run` / `cancel_run` に加え、`upgrade_selected`・`clear_selection`（受取 7 種は行 actionId で対応）。actionId は `[a-z0-9_]{1,32}`。
- 選択は表示行の番号ではなく、表示時に固定した所有者・接続/パネル世代・不変の個体ID・設置世代に結び付ける。一覧変動・再接続・別画面・権限失効なら選択や確認を破棄し、副作用なし。受取/アップグレードの最終実行は現在の操作権・対象・要件・再実行抑止を確認。既存アクション/配線は維持し、新規アクションが既存パネルの操作可能領域に収まることを隔離検証まで未確認とする。 一度限りの確認を、所有者・接続・画面世代・固定個体・元/先Lv・表示価格または受取対象段階/種類へ結び付ける。古いクリックを次の段階や別個体に読み替えない。照合できなければ操作OFF。
- 自動売却・OP 実行・既存テスト API（`MinionHubPanelProviderTest` の既存契約）を壊さない。既存の 「今すぐ実行 (OP)」確認フロー維持。
- 本人決定（05:50 JST）：受取・育成は対応Companionを使い、かつ既存の売却権限 fugu.minion.sell が有効なプレイヤーに限定。既存の所有者・資格・接続検証も維持。バニラ /menu は既存の状態表示のみ。非対応や権限なしは理由と必要条件を案内し、取得済み・未取得の権利を消さない。売却運用・管理者権限・既存コマンドを広げない。
---

## 4. 手順 / レーン分割

### 4.1 実装前（指揮官）
1. 静的判定、未確定の前提、解消に必要な証拠を記録する。
2. 着工は承認済みの対象とゲートを別途確認した後。文書返却を実装GOに流用しない。

### 4.2 実装レーン（並列・担当ファイル非重複）
- **L1 `fugu-minion-bridge`**（Ember #1）:
  - 新規: アップグレード徴収サービス＋永続ジャーナル＋復旧、fail-closed `EconomyIntegration` 登録、マイルストーン受取簿＋受取処理、生活職 XP ブリッジ＋状態ファイル、`MinionHubPanelProvider` 拡張、既定間隔 5 分、関連テキスト・単体テスト。既存の会計/ジャーナルクラスは必要最小限の追加のみ。
- **L2 `fugu-life`**（Ember #2）:
  - 新規: ミニオンアクション価格テーブル登録＋`fugu_minions` ソース／親仕様登録（`LifeCompanionUiService` の構成箇所）＋単体テスト。SPI・既存価格・既存テストの回帰なし。
- **L3 導線・設定・文書**（Ember #3）:
  - Hubガイド、Ax設定・日本語訳、段階適用の候補。段階スクリプトの全面置換を使わない。所有者承認済みの個別パス・対象キー以外は変更しない。
- **L4 検証シナリオ**（L1 の API 契約確定後、Ember #4）:
  - `distribution/live-test/scenarios/` 新規シナリオ、`fugu-companion-fabric/src/clientBot` 実クライアントシナリオ（`FuguClientBotMod` 登録は既存分岐と非衝突位置へ追加）、`distribution/scripts/real-client-test.ps1` 等の限定分岐。
  - 既存シナリオ `minion-autosell.mjs` の回帰維持。

### 4.3 検証（実装後・指揮官が編成）
1. 承認後の対象テストはケースID・結果・候補SHA・環境を紐付ける。過去の既知例外は同一ケース/同一失敗理由を対照版で一致確認した場合だけ別記し、必須ケースの失敗・skipをPASSに含めない。
2. 独立パトロール 4 体（Muse Ember×3＋SubQ Savant×1、新規セッション・Read-Only・自己検証禁止）を観点分割:
   - P-A: アップグレード徴収・fail-closed Economy・ジャーナル復旧・二重課金防止。
   - P-B: マイルストーン受取・パネル UI 契約・既存パネル互換・権限/原子性。
   - P-C: 生活職 XP（ソース/価格/上限/冪等/倍率）・5 分間隔・distribution 設定/シード・日本語メッセージ・ガイド/文書。
   - P-D: 検証シナリオ・証跡・テスト網羅・他モジュール回帰・保護ルール（Savant 混成）。
   - 指摘 P0/P1 は修正→再パトロール、P2 は原則修正または記録。
3. ライブ検証は別承認後に、隔離されたslot-2/3等と合成データのみ。二回の結果を同一候補・実効環境・復元の証跡と結び付ける。
4. 実クライアント検証・Visual QAは別承認後。候補とロード済み実体を照合し、表示だけで支払い/権利を証明しない。未検証は未検証。
5. 検証記録 `docs/audits/2026-12-20-B-302-verification.md`（実施・未実施・証跡パス・数値・SHA）とパトロール総括を作成。未検証は未検証と明記。
6. main統合、CLOSED、STATUS/NEXT-CONTEXT更新は、対象・証跡・別承認を確認してから。

---

## 5. 完了条件（すべて満たすまで CLOSED と報告しない）

- [ ] 着工前に、文書監査と別承認、未解消の条件がないことを確認。
- [ ] A〜G の全確定仕様が実装されている（A 徴収 / B マイルストーン / C ガイド・日本語・配置権限 / D パネル / E 5 分 / F 生活職XP / G 検証）。
- [ ] 徴収確定、同一個体・同操作の永続読戻し、保留の復元、実効ネイティブ停止を確認。要求未達・不確定時は進めず、成功扱いしない。
- [ ] マイルストーンの種類・資格・所有者・一回の権利を固定。保存前停止と引渡し後・確定前停止、満杯・再送・復元で欠損/二重が起きない設計と実測証拠。
- [ ] パネル: 一覧・状態・ON/OFF・受取・アップグレード・OP 実行が動作し、既存パネル互換テスト PASS。
- [ ] 生活職 XP: 対応職のみ・1 アクション=1XP・500XP/日上限・メイン/サブ倍率・冪等・初回遡及なし・Collector なし。
- [ ] 自動売却既定 5 分、対象条件・上限・保護・会計は不変。既存 `minion-autosell` 回帰 PASS。
- [ ] AxMinions `messages.yml` 日本語化、`place-permissions: false`、`gui.items.upgrade` 除去が実機で有効（自動復元なし）。
- [ ] 対象モジュールの必須ケースを承認後に全て実施し、記録に残す。識別不能な既知件数を免除せず、skipは未検証。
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
- 実機は別承認後に隔離枠・合成データだけ。ここに記載があっても各スクリプトを実行しない。
- 保護対象（本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・人 OP 名）には一切触れない・出力しない。
- 不明点・危険な設計変更は実装を止めて指揮官に報告する。
