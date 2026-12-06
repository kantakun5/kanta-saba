# B-172 Wave 1A サーバー側＆プロトコル整合 独立パトロール監査報告

- **監査日**: 2026-12-06
- **監査担当**: 独立パトロール（Gemini 4 Neon XHigh）
- **対象 worktree**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b172-menu-hub-extract`（`HEAD=977a800`）
- **対象範囲**: `fugu-core-api/`, `fugu-command-hub/`, `fugu-crafting/`, `distribution/live-test/scenarios/b135-menu-hub.mjs` および `fugu-companion-fabric` とのプロトコル整合
- **判定**: **PASS**（Round 2 再監査合格 ／ Round 1: FAIL）
- **指摘件数（Round 2 残存）**: **P0: 0 / P1: 0 / P2: 2**（Round 1: P0: 0 / P1: 3 / P2: 6）

---

## 1. 独立テスト実行結果

```powershell
Set-Location "C:\Users\12100f\.local\share\opencode\worktree\779a04\b172-menu-hub-extract"
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-core-api:test :fugu-command-hub:test :fugu-crafting:test --rerun-tasks --no-daemon
```

- **結果**: `BUILD SUCCESSFUL`（28s）
  - `:fugu-core-api:test`: **7/7 PASS**（失敗 0 / エラー 0 / スキップ 0）
  - `:fugu-command-hub:test`: **63/63 PASS**（失敗 0 / エラー 0 / スキップ 0）
  - `:fugu-crafting:test`: **92/92 PASS**（失敗 0 / エラー 0 / スキップ 0）

---

## 2. チェックリスト総括

| 監査項目 | 結果 | 要約 |
|---|---|---|
| `FuguServerShop\|servershop\|shop_search` 非復活 | **PASS** | 対象 4 領域＋`fugu-companion-fabric/**/hub/*` の全差分・新規ファイルで **0 件**（`HubCatalogTest.java` の旧ガード削除のみ P2-2）。 |
| 現行 `main` 機能保持（`fugu-command-hub`） | **要修正（P1-2, P1-3）** | `EarningGuide*`（`/kasegi`）・`PriceBasketHistoryStore`（`flushAndClose`＆同期化）・`kabu_news`・`casino`・`raid`・`craftlevel` v2・`shop`（`FuguVillagerBridge`）は全保持。一方 `quiet-wolf` 由来の未実装コマンド（`fugu_packs` / `fugu_pay`）混入と `minionsell` 実行差異あり。 |
| `HubChannelHandler` / `HubPanelService` Fail-Closed セキュリティ | **PASS** | レイドワールド拒否（全 6 種 C2S・非同期再検証含む）、OP 専用フィルタ（全 20 件の `plugin.yml` 権限 `default: op` 確認済）、コマンドインジェクション遮断、種別別クールダウン、動的 `hasProvider` ゲーティング（未登録時は `inlineView=false` & `keepOpen=false`）すべて堅牢。 |
| `HubWireCodec` ⇔ `HubProtocolClient` プロトコル整合 | **PASS** | C2S 6 種・S2C 4 種・全ネスト JSON キー集合（閉集合）・チャネル名・上限サイズ（4096B / 65536B / 32000B）・ID 正規表現が **100% 完全一致**。 |
| `CraftingHubPanelProvider` / `FuguCraftingPlugin` | **PASS（P2-1, P2-5）** | 全 12 種アフィックス網羅（`MAX_ROWS_PER_SECTION=24` 内に収まる）、`ACT_OPEN_GUI` のメインスレッド実行、`ServicesManager` 登録/解除、`softdepend: [FuguCore]` すべて確認済。 |
| `b135-menu-hub.mjs` Step 6（`fugu_raid` 検証） | **FAIL（P1-1）** | `FuguRaid` は起動時に `fugu_raid` を生成しないため、フレッシュな `slot-2` では Step 6 の `execute in minecraft:fugu_raid run tp` が確実に失敗する。 |

---

## 3. 指摘事項

### P1（マージ・Wave 3 ライブ検証前に要修正: 3 件）

#### [P1-1] `b135-menu-hub.mjs` Step 6 が `slot-2` 初回起動で確実に失敗する（`fugu_raid` 未ロード）
- **場所**: `distribution/live-test/scenarios/b135-menu-hub.mjs:518-523`
- **根拠**:
  - `FuguRaidPlugin.onEnable()`（`fugu-raid/src/main/java/dev/fugu/raid/FuguRaidPlugin.java:33-154`）は `world.ensureWorld()` を呼ばない。`WorldCreator("fugu_raid")` は `RaidWorldService.ensureWorld()`（`RaidWorldService.java:142-190`）経由で `/raid start`・`/raid rebuild`・`/raid test` 実行時に遅延生成される設計であり、Paper 起動直後は `fugu_raid` ディメンションが存在しない（実 `slot-2` ディレクトリにも `fugu_raid` フォルダは未生成）。
  - そのため `execute in minecraft:fugu_raid run tp fugubot1 0.5 120 0.5` は `Unknown dimension` で失敗し、`dim.includes("fugu_raid")` アサーションで落ちる。
  - なお `FuguRaid` 側の非参加者キック挙動も確認した：`RaidRunService.onPlayerJoin`（`RaidRunService.java:1425-1431`）は `PlayerJoinEvent` 時のみ退去させ、`RaidBuildGuardListener.onPlayerTeleport` は `PLACING` 中のみ遮断、`RaidSessionGuardListener.onRaidEscapeTeleport` は `isGuarded(player)`（参加中またはラン稼働中）のみ外部 TP を遮断する。
- **修正案**:
  - Step 6 で `fugu_raid` へ入る前に、`fugubot1` を一時 `op` して `/raid test` を実行（`/raid start` にすると `runService.isBusy()==true` となり `RaidSessionGuardListener.onCommandPreprocess` が先に `/menu` を横取りし `レイド中はそのコマンドを使用できません。` を返して文言検証に落ちるため、非ラン状態の `/raid test` を使うのが正しい）、`Dimension` が `fugu_raid` に切り替わるのを待ってから即 `deop fugubot1` し、`/menu` 拒否（`レイド中は /menu を開けません`）を確認する。終了時は `/raid leave` または `returnToOverworld()` で安全帰還する。

#### [P1-2] `HubCatalog.java` に `main` で存在しないコマンド（`fugu_packs` / `fugu_pay`）が残存
- **場所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java:1021-1033`（`fugu_packs`: `"fugu packs"`, `FuguCore`, `fugu.command`）
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java:343-355`（`fugu_pay`: `"pay"`, `FuguCore`, `fugu.pay.use`）
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubGui.java:401-405`（`pluginBacked` 時はコマンド実在チェックをスキップ）
- **根拠**:
  - `FuguCorePlugin.java:918-1027` の `/fugu` 分岐に `packs` サブコマンドは存在せず、実行すると `不明なサブコマンド` エラーになる。`fugu.command` は `default: true` のため**全プレイヤー**の `設定` タブに壊れたボタンが表示される。
  - `fugu-core-plugin/src/main/resources/plugin.yml` および全モジュールに `/pay` コマンドと `fugu.pay.use` 権限は存在しない。Bukkit 仕様上、未登録権限でも OP には `hasPermission(...) == true` となり、`HubGui.visible()` も `pluginBacked` で通してしまうため、OP の `経済` タブに壊れた `送金 (/pay)` が表示される。
- **修正案**:
  - `main` に実在しない `fugu_packs` と `fugu_pay` を `HubCatalog.java` から除去（または `main` 側実装まで除外）し、`HubCatalogTest` / `HubProtocolTest` / `HubWireCodecTest` の件数・テスト入力を整合させる。

#### [P1-3] Companion `EXECUTE` とバニラチェスト GUI で `minionsell` の実行コマンドが不一致
- **場所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubGuiListener.java:87-88`（`"minionsell"` → `"minionsell status"` へ変換）
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubChannelHandler.java:269`（`entry.command()` = `"minionsell"` をそのまま実行）
- **根拠**:
  - `MinionSellCommand.java:23-24` は引数なし `/minionsell` で自動売却 ON/OFF を**状態変更（トグル）**する。`minionsell` は `HubPanelProvider` 未登録のため Companion では `inlineView=false` となり、ボタン押下で `HubChannelHandler.execute()` が `/minionsell` を実行して意図せず設定を切り替えてしまう（バニラ GUI では安全な読み取り専用 `/minionsell status` を実行）。
- **修正案**:
  - `HubChannelHandler.execute()` でも `HubGuiListener` と同じ変換ヘルパを共有するか、`HubCatalog.java:449` のコマンド自体を `"minionsell status"` に統一する。

---

### P2（軽微・改善推奨: 6 件）

1. **[P2-1] `FuguCraftingPlugin.java:3,10,30-37,49-57` — Optional `HubPanelProvider` 参照の分離とログ出力**
   - `javap -c -p` で確認した限り、HotSpot JDK 25 の通常起動では `FuguCore` 不在／旧版時の `NoClassDefFoundError` は `onEnable()` の `catch (LinkageError ignored)` で捕捉される（`registerEvents(Listener, Plugin)` / `register(Class, Object, ...)` の検証では具象クラスロードは走らない）。ただし同クラス既存の `CoreEconomyBridge` + `isCoreApiPresent()`（L63-89）と同様に、内部ブリッジ＋`Class.forName(..., false, loader)` で型参照を完全隔離し、スキップ時に `INFO` ログを残す方がリフレクション耐性・運用診断性ともに高い。
   - ※配備注記: `fugu-core-api` は `FuguCore.jar` に同梱されるため、Wave 3 配備時は必ず再ビルドした `FuguCore.jar` も同時にステージすること。
2. **[P2-2] `HubCatalogTest.java:437-495` — `FuguServerShop` 非存在の明示アサーション復活**
   - `HEAD` にあった `assertTrue(!yml.contains("FuguServerShop"))` がテスト書き換え時に削除されている（27 件の `softdepend` 厳密照合で間接的には守られているが、`plugin.yml` と `HubCatalog.entries()` 双方に対する明示的な非存在アサーションを残すと B-142 回帰防止が確実になる）。
3. **[P2-3] `HubCatalog.java` — `main` と挙動差がある小項目（`deathkeep_upgrade` / `pet_upgrade` / `slot_play` / `/combat`）**
   - `DeathKeepCommand.java`・`PetCommand.java` は `upgrade` 引数を解釈せず通常コマンドと同じ動作になる。`SlotCommand.java:44-50` は引数なし `/slot` で usage を出すのみ（対話 UI は `/casino slot`）。また旧 `main` にあった `/combat` ハブボタンは 5 サブコマンド（`class`/`loadout`/`skillforge`/`passives`/`elite`）へ分割済み。
4. **[P2-4] `HubWireCodec.java:167` — `validPanelInput()` の C1 制御文字チェック**
   - クライアント側 `HubProtocolClient.java:163` は `Character.isISOControl(cp)`（`0x00..0x1F` + `0x7F..0x9F`）で除去しているが、サーバー側 `HubWireCodec.java:167` は `ch < 0x20 || ch == 0x7F` のみ拒否している。`Character.isISOControl(cp)` へ統一すると厳密一致する。
5. **[P2-5] `CraftingHubPanelProvider.java:101` — 非同期経路での例外時 Future 完了保証**
   - `Runnable task = () -> future.complete(handleOnMain(request, isAction));` は `runOnMain` 内で予期せぬ非検査例外が出ると `future` が 10 秒タイムアウトまで未完了になる。`try / catch (Throwable t) { future.completeExceptionally(t); }` で即座にエラービューへフォールバックできる。
6. **[P2-6] 既存回帰シナリオ＆ブランチ基準の申し送り（Wave 1A 範囲外）**
   - バニラ `/menu` チェストが 9 カテゴリタブ形式に刷新されたため、旧スロット番号を固定参照している既存シナリオ（例: `distribution/live-test/scenarios/b149-raid-reborn.mjs:519-527` の slot 50 確認）は今後再実行時に追従が必要。また worktree `HEAD`（`977a800`）は `main`（`ddda38f`、B-170 スクショ追加のみ）より 1 コミット前のため、マージ前に最新 `main` 確認を行うこと。

---

## 4. Round 1 判定

- **判定**: **FAIL**（P0: 0 / P1: 3 / P2: 6）
- **再監査条件**: P1-1（`b135-menu-hub.mjs` Step 6 の `fugu_raid` 確実ロード）、P1-2（`fugu_packs` / `fugu_pay` の整理）、P1-3（`minionsell` の `HubChannelHandler` / `HubGuiListener` 実行一致）の 3 点を修正し、単体テスト再実行が全 PASS となれば PASS 可。

---

## 5. Round 2 再監査結果（PASS）

- **再監査日時**: 2026-12-06
- **監査担当**: 独立パトロール（Gemini 4 Neon XHigh）
- **判定**: **PASS**（**P0: 0 / P1: 0 / P2: 2**）

### 5.1 修正確認マトリクス

| ID | 状態 | 検証結果・根拠 |
|---|---|---|
| **P1-1** | **解消確認済** | `distribution/live-test/scenarios/b135-menu-hub.mjs:510-583` を実読確認。`fugubot1` 一時 OP 後に `/raid test` を実行し、`RaidWorldService.join()`（`RaidWorldService.java:387-465,1143-1176`）の実出力（`レイドへ移動しました` / `レイドを生成中です` / `移動に失敗` / `使用できません`）を捕捉、最大 60 秒 `Dimension` の `fugu_raid` 遷移を待機。内側 `finally` で即時 `deop` し、非ラン状態（`RaidSessionGuardListener.isGuarded() == false` 確認済）で `/menu` 拒否（`レイド中は /menu を開けません`＋ウィンドウ未開放）を検証。外側 `finally` でも `deop` と `returnToOverworld()` を保証。`node --check` 終了コード `0`。 |
| **P1-2** | **解消確認済** | `HubCatalog.java` から `fugu_packs` / `fugu_pay` を完全除去。`HubCatalogTest.java:210-211` に非存在アサーション追加。総件数（78 件: プレイヤー 58 / OP 20、economy=8、settings=2、keepOpen=46）を `HubCatalogTest` / `HubWireCodecTest` / `HubProtocolTest` で整合確認。 |
| **P1-3** | **解消確認済** | `HubGuiListener.effectiveCommand(entry)`（`HubGuiListener.java:129-134`）を `HubChannelHandler.execute()`（`HubChannelHandler.java:269`）でも共有し、Companion / バニラ双方で `minionsell` → `minionsell status` へ統一。回帰テスト `HubCatalogTest.effectiveCommandMapsMinionsellToReadOnlyStatus()`（L220-227）追加確認。 |
| **P2-1** | **解消確認済** | `CraftingHubPanelBridge.java`（新規）へ `HubPanelProvider` 参照を隔離し、`FuguCraftingPlugin.java:52-77` は `Class.forName(..., false, loader)`＋スキップ時 `INFO` ログへ改修。ビルド済み `FuguCraftingPlugin.class` に対する `javap -v` で、定数プールに `HubPanelProvider` / `HubPanelRequest` / `HubPanelView` / `CraftingHubPanelProvider` の `Class`/`Methodref`/`Fieldref` 参照が **0 件**（`Class.forName` 用の `String` 定数 `#181/#187/#189` と `Class` `#168 CraftingHubPanelBridge` のみ）であることを確認。 |
| **P2-2** | **解消確認済** | `HubCatalogTest.java:467-486` に文字列結合による明示的 B-142 廃止ショップ非存在ガード（`plugin.yml`・`softdepend`・全 `HubCatalog.entries()`）を追加。静的 grep への偽陽性混入なし。 |
| **P2-3** | **解消確認済** | `HubCatalog.java` から `deathkeep_upgrade` / `pet_upgrade` を除去（`HubCatalogTest.java:212-213` で非存在検証）。`slot_play`（`HubCatalog.java:837-849`）を `command="casino slot"` / `keepOpen=false` へ修正し、`CasinoCommand.java:71-83,130` との整合を確認。 |
| **P2-4** | **解消確認済** | `HubWireCodec.validPanelInput()`（`HubWireCodec.java:161-173`）をコードポイント走査＋`Character.isISOControl(cp)` へ統一。`HubWireCodecTest.java:68-96` に C1 制御文字（`U+0080`, `U+0085`, `U+009B`, `U+009F`）拒否テスト追加確認。 |
| **P2-5** | **解消確認済** | `CraftingHubPanelProvider.dispatch()`（`CraftingHubPanelProvider.java:101-118`）で `handleOnMain` 実行を `try / catch (Throwable t)` で捕捉し `stoppedView` で完了保証。`CraftingHubPanelProviderTest.handlerExceptionCompletesFutureWithStoppedViewInsteadOfHanging()`（L170-189）で主スレッド／非同期双方の非ハングを検証確認。 |
| **クライアント不変＆非復活 grep** | **PASS** | `fugu-companion-fabric/` の最終更新時刻は `11:44:52`（Round 1 監査 `12:06:12`・Round 2 修正 `12:12:28`〜`12:14:42` より前）で修正パス中は完全未変更。`FuguServerShop\|servershop\|shop_search`（大小無視）は `fugu-command-hub/`・`fugu-crafting/`・`fugu-core-api/`・`b135-menu-hub.mjs` および `fugu-companion-fabric/` の B-172 変更範囲で **0 件**（`EconomyShopBotScenario.java:386` の `shop_search_backpack` は `main` 既存の無関係ボットシナリオで未変更）。 |

### 5.2 Round 2 独立テスト実行結果

```powershell
Set-Location "C:\Users\12100f\.local\share\opencode\worktree\779a04\b172-menu-hub-extract"
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-core-api:test :fugu-command-hub:test :fugu-crafting:test --rerun-tasks --no-daemon
```

- **結果**: `BUILD SUCCESSFUL`（1m 4s / exit 0 / 14 tasks executed）
  - `:fugu-core-api:test`: **7/7 PASS**（失敗 0 / エラー 0 / スキップ 0）
  - `:fugu-command-hub:test`: **64/64 PASS**（失敗 0 / エラー 0 / スキップ 0）
  - `:fugu-crafting:test`: **93/93 PASS**（失敗 0 / エラー 0 / スキップ 0）
  - **合計**: **164/164 PASS**

### 5.3 残存 P2（軽微・マージ／Wave 3 進行ブロッカーなし: 2 件）

1. **[P2-6]（Round 1 引き継ぎ・Wave 1A 範囲外）**: バニラ `/menu` 9 カテゴリ化に伴う既存 `b149-raid-reborn.mjs:519-527`（slot 50 固定参照）の将来追従、およびマージ前の最新 `main` 差分確認。
2. **[P2-7]（コミット前クリーンアップ推奨）**: worktree ルートに未追跡ファイル `fabric.mod.json`（mtime `1980-01-01`、JAR 検査時の一時展開物とみられる）が残存している。コミット前に削除すること。

### 5.4 Round 2 最終判定

- **判定**: **PASS**（**P0: 0 / P1: 0 / P2: 2**）
- 全 P1（3 件）および全コード P2（5 件）の修正・単体テスト全 164 件 PASS・`javap -v` 定数プール隔離・`node --check`・クライアント未改変・廃止ショップ非復活を確認済み。Wave 3 ライブ検証およびコミット準備（P2-7 のルート `fabric.mod.json` 削除含む）へ進んで問題なし。
