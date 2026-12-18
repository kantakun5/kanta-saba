# B-215（TAB 総合刷新＆`/pay`）現行 main 衝突・統合分析（2026-12-18）

読み取り専用調査。worktree・ブランチ・main のコードは変更していない。判定は git 2.55.0 の `git merge-tree --write-tree`（作業ツリー非変更）と実ファイル確認による。

## 1. 結論

- **現在の main にそのままマージすることはできない。** ブランチは 12/09〜10 の時点で停止し、そこから main が **206 コミット・3,314 ファイル**進んでいる。
- B-215 側は **236 ファイル変更**（新規 TAB/Pay 実装が大半）。両者が触ったファイルは **24 件**、うち **15 件が実際のマージコンフリクト**（テキスト 13＋バイナリ 2）。
- 最大の障害は **Core DB マイグレーション番号の衝突**。main の `V15` は B-238 が使用済みで、B-215 も `V15__player_directory` / `V16__pay` を持っている。番号振り直しと B-238 の V15 検証契約の維持が必須。
- 機能としては「重複実装」ではなく、**main に入っていない未統合機能**。main の `/pay` 関連は税率表示・無効化された導線・将来計画での言及のみで、`PayService` も `/pay` コマンドも存在しない。TAB も旧最小シード（`fugudiscord_presence` + `%player%`）のまま。
- ただし **ブランチ先端に既知のテスト失敗 1 件**があり、実機未検証範囲も残る。単純なマージではなく、最新 main への「再統合バッチ」として載せ替え・再検証が必要。

## 2. ブランチと main の現状差

| 項目 | 値 |
|---|---|
| B-215 ブランチ | `feat/b215-tab-overhaul-pay`（worktree `C:/fugu-wt/wt-b215-tab-overhaul-pay`） |
| B-215 先端 | `ae0e7243`（2026-12-10 05:57）「TAB 総合刷新・MC UI v2 overlay・/pay 送金」 |
| 共通祖先 | `322d9101`（2026-12-08 B-208 時点） |
| main との差 | ahead **2** / behind **206** |
| B-215 変更規模 | 236 ファイル（`fugu-core-plugin` 60、`companion-client` 31、`fugu-rpg` 25、`core-api` 24、`docs` 23、`core-paper` 21、`discord-hub` 16、`companion-fabric` 15、`combat` 8、`distribution` 7、`trade` 2 ほか） |
| main の共通祖先以降の変更 | 3,314 ファイル（TAB/Companion/Core 領域だけでも 254 ファイル） |

### B-215 が追加する主なもの
- **通常 TAB 強化**: `PlayerTabOverlayMixin`＋`NormalTabHudRenderer`＋`NormalTabLayout`。旧 `[Discord presence] 名前` を、顔・状態・名前・戦闘職・Jobs・現在地・Jukebox チップの 6 列表示へ。`distribution/configs/tab/groups.yml` 新シード＋`apply-tab-groups.ps1` / `tab-groups-diff.ps1` / `test-tab-seed.ps1`。
- **Companion 統合 TAB UI**: 左 Alt 長押しの `TabOverlayScreen`（一覧・検索・詳細・送金入力・取引入口）。`fugu:tab_s2c` / `fugu:tab_c2s` 専用チャネル。
- **サーバー TAB 集約**: `dev.fugu.paper.tab.*`（`TabAggregationService`、`TabSnapshotService`、`TabCompanionChannelHandler`、`FuguTabExpansion`、プライバシー/vanish/座標制御）、`fugu-core-api` の `dev.fugu.api.tab.*`。
- **データ源 SPI**: 戦闘職（`fugu-combat/tab`）、Jobs/AFK/進行（`fugu-rpg/tab`）、Discord presence/VC（`fugu-discord-hub/presence`）、取引入口（`fugu-trade`）。
- **`/pay` 送金**: `fugu-core-api` の `PayRequest`/`PayConfirmationWindow`、`fugu-core-paper` の `PayIntentStore`/`PayNotificationStore`/`PlayerDirectoryCore`、`fugu-core-plugin` の `PayService`/`PayCommand`/`PayConfirmGui`/`PayRuntime`/通知、DB `player_directory`・`pay_intent`・`pay_notification`、`/pay` コマンドと権限。

## 3. 現在の main にある関連実装（重複確認）

- **B-215 の TAB/Pay 本体は main に未マージ**。以下はすべて `main` に存在しない:
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/pay/**`
  - `fugu-core-api/src/main/java/dev/fugu/api/pay/**`
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/tab/**`
  - `fugu-companion-fabric/.../client/tab/**`
  - `fugu-rpg/src/main/java/dev/fugu/rpg/tab/**`
- main の `fugu-core-plugin/plugin.yml` に `pay:` コマンドはない。`HubCatalogTest` は `HubCatalog.byId("fugu_pay").isEmpty()` を明示的に検証しており、現状は送金導線を出さない扱い。
- main に残るのは旧 TAB シード（`distribution/configs/tab/groups.yml`: `%fugudiscord_presence%` / `%player%`）、`FuguDiscordExpansion`、`PlayerTabOverlayMixin`（Jukebox 聴取チップ）と、税率表示・台帳上の `/pay 0%` 文言のみ。
- `docs/batches/B-236`（Wave A）と `B-239`（Wave D）は **B-215 合流を前提**に `/pay` / `PayService` 有効時のみ導線を活性化する設計。つまり B-215 は将来導線の待ち部品。

## 4. マージコンフリクト（実測 15 件）

`git merge-tree --write-tree main feat/b215-tab-overhaul-pay` の結果:

### 4.1 Core / DB（最重要）
1. `fugu-core-paper/src/main/java/dev/fugu/core/FuguCore.java`
2. `fugu-core-paper/src/main/java/dev/fugu/core/migration/MigrationRunner.java`
3. `fugu-core-paper/src/test/java/dev/fugu/core/MigrationV2UpgradeTest.java`
4. `fugu-core-paper/src/test/java/dev/fugu/core/economy/ItemHoldingsCoreTest.java`
5. `fugu-core-paper/src/test/java/dev/fugu/core/economy/ItemTradeLogCoreTest.java`
6. `fugu-core-paper/src/test/java/dev/fugu/core/economy/JobsDailyIncomeCoreTest.java`

**V15 衝突の詳細**
- main: `MAX_SCHEMA_VERSION = 15`、`V15_DESCRIPTION = "V15__b238_claim_intent_and_npc_encounter"`、`V15__b238_claim_intent_and_npc_encounter.sql`。履歴 description 厳密検証・V15 3 表/列の構造検証（fail-closed）付き。
- B-215: `V15__player_directory.sql`、`V16__pay.sql`、`MAX_SCHEMA_VERSION` や構造検証は未導入の旧 MigrationRunner 形式。
- そのまま解決すると「同じ version=15 に別 description」または B-238 の検証剥がれが起きる。**B-215 側を `V16__player_directory` / `V17__pay` に繰り下げ、B-238 の V15 検証と `MAX_SCHEMA_VERSION=17` を統合**する必要がある。関連テスト 4 本も version 期待値を追随。

### 4.2 Paper プラグイン／配線
7. `fugu-core-plugin/src/main/java/dev/fugu/paper/FuguCorePlugin.java`
8. `fugu-core-plugin/src/main/resources/plugin.yml`
9. `fugu-combat/src/main/java/dev/fugu/combat/FuguCombatPlugin.java`
10. `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/FuguDiscordHubPlugin.java`
11. `fugu-discord-hub/build.gradle.kts`

### 4.3 Companion / Bot
12. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java`
13. `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java`

### 4.4 バイナリ
14. `distribution/resourcepack/FuguGachaTickets.zip`
15. `distribution/resourcepack/FuguLounge3D.zip`

※ `FuguPotions3D.zip` は B-215 側のみ変更。現在は B-219 統合リソースパック運用があるため、旧個別 ZIP をそのまま採るのではなく現行の生成・統合手順で再生成/照合が必要。

## 5. コンフリクト表示されないが要注意の意味的衝突

1. **`CurrencyCore.java`（自動マージだが要レビュー）**: B-215 が `lookupOperation` / `transferPayloadHash` を追加。main 側は B-238 の 1-TX 購入・claim・operation 契約が追加済み。自動マージ結果で既存の payload hash 互換・operation 照会・監査が壊れないか全 Core テスト必須。
2. **`FuguRpgPlugin.java` / `CombatConfig.java` / 各 `config.yml`**: 自動マージでも登録順・データ源登録・既存機能との重複を実コード確認する必要。B-215 は `FuguRpgPlugin` にタブ用データ源を追加し、main 側は B-242 Map など多数の拡張が入っている。
3. **現在の Companion 登録群**: main は Cooking/Fishing/Life/Forge/Casino/Map 等の Networking/Screen が大量に増えた。`FuguCompanionClient` の登録・tick・切断処理へ Tab を差し込む必要（コンフリクト解消だけでは終わらない）。
4. **HUD/UI 世代**: B-215 は 12/09 時点の UI（`McUiPalette`/`McGuiChrome` は現行 v2 と同じ系）だが、その後 HUD 11 パーツ（B-242c/B-245c）や専用画面が追加済み。通常 TAB・Alt 統合画面・HUD エディタ・Jukebox チップの共存を再検証する必要。
5. **TAB シードと stage**: 現行 `stage-prod-26.2.ps1` は旧ログ「`Seeded TAB groups.yml with %fugudiscord_presence%`」のまま。B-215 の `test-tab-seed.ps1` はこの旧ログを禁止しているが、**ブランチ先端でも `stage log no longer claims the old presence seed` が FAIL（RESULT FAIL (1)）のまま**（`docs/audits/2026-12-09-B-215-test-results.md`）。統合時に stage 側ログ/テストを整合させる必要。
6. **既存サーバーの `plugins/TAB/groups.yml`**: stage はファイルが無い時のみシードをコピーする設計。既存環境には `apply-tab-groups.ps1` の明示適用が必要で、自動上書きされない点に注意。
7. **進行中の B-239（Navigation Wave D）との関係**: 22:32 時点で別レーン `feat/b239-navigation-wave-d` が着手済み（設計メモ作成段階）。B-239 は「B-215 合流前でも単独稼働、`/pay` ボタンは `PayService`（または `pay` コマンド）有効時のみ活性化する疎結合設計」を掲げ、`fugu-command-hub` / Companion UI を触る。B-215 の TAB 画面・送金導線と実装順序の調整が必要（B-239 が先に進むと `FuguCompanionClient` 等の再コンフリクト要因になる）。

## 6. B-215 自体の検証状態（ブランチ資料より）

- 独立パトロール: 最終 Round 6 は `PASS (P0/P1/P2/P3=0)`。Round 2 時点の P1 2 件は修正済み記録。
- 実クライアント: 2026-12-10 に `tab-overhaul-ui` が PASS、4 スクリーンショット（通常 TAB・一覧・詳細・送金入力）。2 回連続の記録は確認できる範囲では 12/10 05:09 と 05:36 の再撮影。
- テスト: `test-tab-seed.ps1` は上記 1 件 FAIL が残る（先端未修正）。
- 未検証（当時の文書に明記）:
  - 物理 Left Alt 長押し 300ms ラッチ・Alt 解放・フォーカス喪失クローズ
  - 狭幅（`wide=false`）1 ペイン切替表示
  - 複数プレイヤー接続時の他者行選択・スクロール・**実 `/pay` 確定（残高増減・確認 GUI・オフライン通知・取引連携）**
  - `coords-visible-worlds` に通常ワールドを設定した座標表示
- 最新 main 上での単体テスト・ライブ 2 連・実クライアント 2 連・4 体パトロールは当然ながら未実施（ベースが 206 コミット古い）。

## 7. 統合方針の選択肢

### 案 A（推奨）: 最新 main へ載せ替える「B-215 再統合バッチ」を新規に立てる
- B-215 の worktree を直接触らず、最新 main から新 worktree/ブランチを切る（または B-215 から統合専用ブランチを作る）。
- 作業順:
  1. `player_directory` を V16、`pay` を V17 に繰り下げ、B-238 の V15 検証・構造検証を維持した MigrationRunner に統合。
  2. Core/plugin/Companion/Combat/Discord/RPG の 15 コンフリクトを解消し、登録・配線・Bot シナリオを現行構成へ移植。
  3. リソースパックは現行ソース＋統合パック手順で再生成。TAB シードは stage ログとテストを整合し、既存 `groups.yml` を上書きしない契約を維持。
  4. 単体テスト一式（Core/paper/plugin/companion/combat/discord/rpg/trade 等）→ 独立 4 体パトロール → 2-Bot 2 連 → 実クライアント 2 連＋スクショ → 独立 Visual QA → main 統合。
- 分割するなら **B-215a: TAB 表示・データ源・`player_directory`（V16）** と **B-215b: `/pay`（V17）＋確認 GUI/通知/取引連携** に分けると、Core 台帳リスクと UI 検証を切り離せる。ただし TS/Pay は `TabPayEntry` 等で接続するため、先に TAB を入れ、次に `/pay` を有効化する順が安全。

### 案 B: 参考実装として手動ポート
- 旧ブランチのテスト済みロジック（純 Java の `fugu-core-api`/`tab`/`pay`、`TabOverlayLayout`、`CurrencyCore` 追加メソッド等）を現行 main に再適用する。
- 差分 3 万行・236 ファイルのうち新規ファイルが大半なので、履歴を捨ててトピック単位で再コミットする選択肢。ただし再検証コストは案 A と同等以上。

### やらない方がよいこと
- `git merge` をそのまま実行して 15 コンフリクトを場当たり解決するだけ → V15 衝突・登録漏れ・旧リソースパック・未検証 `/pay` が残るため不可。
- `/pay` だけ先に有効化 → `player_directory` と送金確認・通知・TabPay 導線の整合が崩れるため不可。

## 8. 次に必要なユーザー判断（実装する場合）

1. B-215 を今の main に統合し直すか（案 A / B / 保留）。
2. 一括（TAB＋`/pay`）か、TAB 先行・`/pay` 後続の 2 段階に分割するか。
3. `/pay` の数値・仕様（1 回上限 100 万 C・日次上限なし・税 0%・3 秒最終確認・オフライン通知・履歴）は B-215 の確定仕様を維持するか変更するか。
4. TAB の外部 TAB プラグイン用 `groups.yml` を既存検証サーバーへ適用するか（stage は新規のみコピー、既存は明示適用）。
