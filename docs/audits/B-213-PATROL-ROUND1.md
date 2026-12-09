# B-213 独立パトロール監査レポート（Round 1）

- **監査対象**: Batch B-213（Fugu Raid `/menu` インライン統合＋専用 Companion UI 案C 石造り v2）
- **作業ディレクトリ**: `C:\fugu-wt\wt-b213-raid-menu-companion-ui`（ブランチ `feat/b213-raid-menu-companion-ui`）
- **監査日**: 2026-12-09
- **総合判定**: **FAIL（P1 修正後 Round 2 再監査要）**
- **検出件数**: `BLOCKER (P0): 0` / `MAJOR (P1): 4` / `MINOR (P2): 3` / `NIT (P3): 1`

> 判定根拠: 権限境界・双方向ワイヤ契約・31種図鑑モデル整合・単体テスト・スコープ規律（本番不可触／`bot/` 非混入）は良好（P0=0）である一方、**進行中レイドの状態表示バグ**、**1秒周期スナップショットによる操作通知バナーの即座消去**、**`← メニュー` 帰還時のデバウンス競合**、および **実クライアント検証シナリオのサイレントフォールバック** の 4 件の MAJOR（P1）を検出したため、計画書の合格基準（`P0=0 / P1=0`）に照らし FAIL とする。

---

## 1. 検出事項一覧

### [MAJOR / P1-1] `FuguRaidScreen.formatRunStateJa()` の状態名不一致により進行中・精算中が「待機中」と誤表示される

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java:1540-1550`
  - サーバー正本: `fugu-raid/src/main/java/dev/fugu/raid/RaidRunState.java:4-10`, `fugu-raid/src/main/java/dev/fugu/raid/RaidCompanionBridge.java:799`
- **詳細**:
  - サーバーが送信する `runState` は `RaidRunState.name()`（`IDLE`, `STARTING`, `ACTIVE`, `FINISHING`, `ENDED`）。
  - しかし `FuguRaidScreen.formatRunStateJa()` は `"RUNNING"` / `"ENDING"` を比較しており、実際の `"ACTIVE"` と `"FINISHING"` が `default -> "待機中"` にフォールバックする。
  - なお `RaidHubPanelProvider.java:626-632` は正しく `STARTING / ACTIVE / FINISHING / ENDED` を扱っている。
- **再現条件**: 他プレイヤーがレイドを進行中（`ACTIVE`）または精算中（`FINISHING`）のときに専用 UI を開く。
- **影響**: 左ドックの稼働カードに「稼働: 待機中（緑文字）」と同時に「残り MM:SS · N人」という矛盾した状態が表示される。
- **推奨修正案**:
  - `formatRunStateJa()` を `"STARTING" -> "準備中"`、`"ACTIVE", "RUNNING" -> "探索中"`、`"FINISHING", "ENDING" -> "精算終了中"`、`"ENDED" -> "終了済み"` に修正し、単体テストで `RaidRunState` 全値のマッピングを検証する。

---

### [MAJOR / P1-2] 1秒周期 `tickOpenViewers()` と非同期残高取得が操作直後の `notice` バナーを即座に消去する

- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidCompanionBridge.java:91-92, 587-604, 620-622`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java:188-212, 1292-1309`
- **詳細**:
  - `RaidCompanionBridge.tickOpenViewers()` は 20 tick（1 秒）ごとに `sendSnapshot(player, -1, true, "", "info")` を送信する。
  - また `refreshBalanceAsync()` の完了コールバックも `refreshIfOpen(uuid)` 経由で `notice=""` を送信する。
  - 一方 `FuguRaidScreen.onSnapshotUpdated()` は `this.snapshot = updated` で単純置換し、`renderNoticeBar()` は `snap.notice().isBlank()` のとき規定文言 `"Fugu Raid Companion UI"` を描画する（クライアント／サーバーいずれにも通知保持 TTL がない）。
- **再現条件**: 専用 UI 上で Tier 選択・パーティ作成・招待・Ready 切替・換金・エラー発生（例: リーダー以外が開始／OP 権限拒否）などのアクションを実行する。
- **影響**: 操作結果や警告メッセージが 0〜1000ms（平均 0.5 秒、残高更新直後なら数十 ms）で即座に上書き消去され、プレイヤーが通知を読めない。
- **推奨修正案**:
  - `FuguRaidScreen` 側に `stickyNotice` / `stickyNoticeTone` / `stickyNoticeUntilMs`（例: 4,000〜5,000ms）を持たせ、非空の `notice` を受信したときのみ更新し、空の `notice` を伴う定期スナップショットでは期限内は既存バナーを維持する（サーバー側でも `notice` 保持 TTL を持つか、空 `notice` は「変更なし」の意味に明確化する）。

---

### [MAJOR / P1-3] `FuguRaidScreen.triggerBackToMenu()` が Hub デバウンス判定前に `close` を送信し、帰還失敗時に画面が閉じる

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java:173-181`
  - 参照先: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubClientMod.java:146-176`
- **詳細**:
  - `triggerBackToMenu()` は無条件に `notifyServerCloseOnce()`（C2S `close` 送信・`closeNotified = true`）を先に実行し、その後に `HubClientMod.requestOpenMenu(mc)` を呼んでいる。
  - `/menu` から専用 UI を開いた直後や `← メニュー` の連打で `HubClientMod.requestOpenMenu()` がデバウンス（`OPEN_DEBOUNCE_MS`）により `false` を返した場合、`/menu` 要求は破棄されるのに `fugu-raid` サーバー側はすでに `close` を処理して S2C `open=false` を返すため、`FuguRaidScreen` が閉じてワールド画面へ落ちてしまう。
- **再現条件**: `/menu` → 専用 UI を開いてすぐ `← メニュー` を押下、または `← メニュー` を短時間に連続クリックする。
- **推奨修正案**:
  - `HubClientMod.requestOpenMenuEntry(mc, null, () -> { notifyServerCloseOnce(); if (!HubClientMod.state().isServerSupported() && mc != null) { mc.gui.setScreen(parent); } })` を使用し、接続確認およびデバウンス通過後の `beforeSend` コールバック内でのみ `close` 送信と画面閉鎖を行う。

---

### [MAJOR / P1-4] `RaidMenuUiBotScenario` の Cut 03・Cut 08 にサイレントフォールバックがあり導線故障を PASS 扱いしてしまう

- **箇所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/RaidMenuUiBotScenario.java:378-399`（Cut 03）
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/RaidMenuUiBotScenario.java:603-628`（Cut 08）
- **詳細**:
  - **Cut 03**: `HubNetworking.sendPanelAction("raid_status", "open_ui", "")` の応答が 30 tick 来ない場合、自動で画面を閉じて `/raid ui` へフォールバックし、そのまま `03_raid_ui_tab0_sortie` を **PASS** として記録する。`/menu` インラインパネルの `open_ui` アクションが機能不全でも自動検証が通過してしまう。
  - **Cut 08**: `backToMenuBtn` への `mouseClicked` が 25 tick 反応しない場合に `raidScreen.triggerBackToMenu()` を直接呼び出して続行するため、ボタンの描画矩形／クリック判定不整合を黙殺して PASS となり得る。
- **再現条件**: `/menu` の `open_ui` アクションや `← メニュー` ボタンのクリック判定が壊れた状態で `real-client-test.ps1 -Scenario raid-menu-ui` を実行する。
- **推奨修正案**:
  - Cut 03 の `/raid ui` 自動フォールバックを削除し、`open_ui` 単体で開かなければ明示的に FAIL させる（`/raid ui` の検証は別ステップまたは明示確認に分離）。
  - Cut 08 も `mouseClicked` で遷移しない場合は `triggerBackToMenu()` へフォールバックせず FAIL とする。

---

### [MINOR / P2-1] 非同期完了時にプラグイン停止済みだった場合のオフスレッド実行ガード不足

- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidCompanionBridge.java:624-631`
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidArtifactExchangeService.java:246-253`
- **詳細**:
  - `if (plugin.isEnabled() && ... && !Bukkit.isPrimaryThread()) { runTask(...); } else { apply.run(); }` の構造のため、プラグイン停止（`onDisable()` 後）に非同期 Future が完了すると `else` 分岐へ入り、**非同期スレッド上で** `apply.run()` / `finish.run()` が実行される。`RaidCompanionBridge` では `shutdown()` 後に `cachedBalanceMinor` が再書き込みされ得、`RaidArtifactExchangeService` では停止中に非メインスレッドから Bukkit API を触るリスクがある。
- **推奨修正案**:
  - `!Bukkit.isPrimaryThread()` かつ `!plugin.isEnabled()` の場合、`RaidCompanionBridge` では早期リターンし、`RaidArtifactExchangeService` では `inFlight.remove(uuid)` のみ行って Bukkit 呼び出しをスキップする。

---

### [MINOR / P2-2] サーバー／クライアント間の文字列上限キャップ不一致

- **箇所**:
  - サーバー: `fugu-raid/src/main/java/dev/fugu/raid/RaidUiWireCodec.java:41, 90, 228-229`（`MAX_LINE_CHARS = 512`, `bossName = 96`）
  - クライアント: `fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidUiSnapshot.java:56-57, 80, 172-173`（`MAX_TEXT_CHARS = 256`, `MAX_NAME_CHARS = 64`）
- **詳細**:
  - デコード失敗は起きないが、`adminStatusLine` / `adminMetricsLine` が 256 文字を超えるとクライアント側で末尾が黙って切り詰められる（配列上限もサーバー `8/16/32/32` に対しクライアント `16/32/64/64` と緩い）。
- **推奨修正案**:
  - `RaidUiSnapshot` に `MAX_LINE_CHARS = 512` と `bossName` 上限 96 を揃え、サーバー側 `RaidUiWireCodec` と完全一致させる。

---

### [MINOR / P2-3] 一部ボタンの事前無効化ガードおよび小型画面でのテキスト重なり対策

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java:740-742`（左ドック `exchangeCard` が高さ `< 60px` に縮小された場合、4 行目 `"脱出後に換金可"` (`y+39`) が下部 `exchangeBtn` の上端と重なる）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java:980, 1034`（パーティ所属済みでも招待の「承諾」が押下可能、非リーダー時でも候補の「招待」が押下可能 — サーバー側で正しく拒否されるが UI 側でも `!snap.inParty()` / `(!snap.inParty() || snap.isPartyLeader())` で制御すると親切）
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidHubPanelProvider.java:416-417, 579-588`（`inRaidWorld=true` のときも `ACT_OPEN_UI` / `ACT_OPEN_OP_UI` / `ACT_OPEN_CODEX_UI` が `enabled=true` のまま。クリック時にサーバー側で拒否されるが `!snap.inRaidWorld()` で無効化表示すると一貫性が高い）
- **推奨修正案**: 各描画／有効化条件に最小限の事前ガードを追加する。

---

### [NIT / P3-1] 軽微な冗長コード・二重スナップショット送信

- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/FuguRaidPlugin.java:146` ＋ `RaidCompanionBridge.java:245-298, 405-495`（`lobbyService` の refresh hook 経由の S2C 送信直後に、`RaidCompanionBridge` 側で notice 付き S2C を再度送信するため、操作本人へ 2 連続スナップショットが飛ぶ。`seq` 単調増加により破綻はしないが冗長）
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidCompanionBridge.java:200-238`（`openViewers` 未登録状態で `refresh` 以外の C2S アクションを受信した場合、S2C `open=true` を返すが `openViewers` へ登録されない）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/FuguRaidScreen.java:971-973`（常に真となる `RaidUiLayoutMath.Rect.class != null` 三項演算子）

---

## 2. 重点監査観点別チェック表

| 観点 | 判定 | 確認内容・根拠 |
|---|---|---|
| 1. 双方向ワイヤ契約一致 | **PASS**（軽微な文字列上限差のみ P2） | S2C `fugu:raid_ui_s2c` (`FRU1` v1, 131,072B) / C2S `fugu:raid_ui_c2s` (`FRA1` v1, 4,096B)、全 38 トップレベルキー＋ネストキー、18 アクション名（`RaidUiWireCodec:24-65, 248-427` vs `RaidUiProtocolCodec:29-340`, `RaidUiAction:11-32`, `RaidUiNetworking:27-30`）が完全一致。`RaidUiClientState:22-28` の `seq` 逆転ガードおよび `open=false` 非ブロック動作も適切。 |
| 2. セキュリティ・Fail-Closed・権限境界 | **PASS** | OP 専用 4 アクションは `RaidCompanionBridge:219-223` で `fugu.raid.admin` 検証＋拒否。非 OP 時は `RaidCompanionBridge:781-788` と `RaidUiWireCodec:223-226` の二重で `admin*` を空化。`op_raid` パネルは `RaidHubPanelProvider:452-463`、`/raid ui op` は `RaidCommand:336-341` と `RaidCompanionBridge:138-140` で保護。レイド内／アクティブ参戦中は `isInRaidOrActive()`（`RaidCompanionBridge:130, 161, 183, 205, 597` / `RaidCommand:319` / `RaidHubPanelProvider:752, 811`）で遮断。入場料・CD・パーティ Ready・showcase 換金不可タグ（`RaidItemShowcaseGui:26, 119-144`）への破壊なし。 |
| 3. UI 挙動・レイアウト・デザインシステム準拠 | **FAIL (P1×3)** | `McUiPalette` / `McGuiChrome`（石造り＋トウヒ木枠・非ネオン・`442x256` 2コンテナ案C）準拠は良好。図鑑 31 種（25 遺物＋5 戦術＋1 鍵）の `fugu_raid:<modelKey>`・名称・価格帯・フレーバーは `RaidItemModels.java`・`RaidArtifactCatalog.java`・`RaidTacticalItems.java`・リソースパック `assets/fugu_raid/items/*.json`（31 ファイル）と **31/31 完全一致**。標準サイズでの描画矩形とクリック矩形も一致。ただし **P1-1（`ACTIVE`→`待機中`誤表示）**、**P1-2（1秒周期で `notice` 消去）**、**P1-3（`← メニュー` デバウンス競合）** を要修正。 |
| 4. ライフサイクル・スレッド安全性・後方互換 | **CONDITIONAL (P2×1)** | `FuguRaidPlugin.onDisable()`（288-301行）で `HubPanelProvider` 登録解除・`companionBridge.shutdown()`（タスク停止・チャンネル解除・マップ全クリア）。`PlayerQuitEvent` / `PlayerChangedWorldEvent` クリーンアップ、`FuguCompanionClient` 切断時 `RaidUiClientState.reset()`＆画面閉鎖、換金 `inFlight` 連打対策（`RaidArtifactExchangeService:145` / `RaidCompanionBridge:503`）、既存 `/raid`（引数なし→54枠チェスト GUI、`RaidCommand:165-184`）後方互換はいずれも良好。プラグイン停止時の非同期完了オフスレッド実行のみ P2-1 で要改善。 |
| 5. 実クライアント自動検証シナリオ妥当性 | **FAIL (P1×1)** | `real-client-test.ps1` の 240 秒タイムアウト（30-31行）および `op fugubot1` 自動付与・終了時 `deop`、リソースパック確認モーダル承認（`RaidMenuUiBotScenario:737-783`）、9 カット完走・各 PNG `>=10KB` 検査・異常時 `FAIL` 出力とクリーンアップは適切。ただし **P1-4（Cut 03 の `/raid ui` 自動フォールバックと Cut 08 の `triggerBackToMenu()` フォールバック）** が本来の UI 導線故障を隠蔽するため要修正。 |
| 6. スコープ規律・テスト実行確認 | **PASS** | `git status -s` で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 未変更、本番パス（`26.2 - コピー` / `pins.json` 等）未接触を確認。`fugu-companion-fabric/build.gradle.kts:23-31` で `clientBot` は独立ソースセット／別 mod 定義のため本番 `FuguCompanion` JAR へ `bot/` は未混入。Gradle 実行（`:fugu-raid:test :fugu-command-hub:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --no-daemon`）は **BUILD SUCCESSFUL** を確認。 |

---

## 3. Round 2 合格に向けた優先対応チェックリスト

1. **[必須 / P1-1]** `FuguRaidScreen.formatRunStateJa()` に `ACTIVE` / `FINISHING` / `ENDED` を追加し、単体テストを追加する。
2. **[必須 / P1-2]** `FuguRaidScreen`（および必要に応じサーバー側）に `notice` の表示 TTL を実装し、`tickOpenViewers()` / `refreshBalanceAsync()` の空 `notice` で操作結果バナーが消えないようにする。
3. **[必須 / P1-3]** `FuguRaidScreen.triggerBackToMenu()` を `HubClientMod.requestOpenMenuEntry(..., beforeSend)` 経由に変更し、デバウンス時に画面が閉じないよう修正する。
4. **[必須 / P1-4]** `RaidMenuUiBotScenario` の Cut 03（`/raid ui` フォールバック）および Cut 08（`triggerBackToMenu()` フォールバック）を除去し、UI 導線失敗時に確実に FAIL させる。
5. **[推奨 / P2]** 非同期完了時の `!plugin.isEnabled()` ガード（`RaidCompanionBridge` / `RaidArtifactExchangeService`）、文字列キャップ統一（`RaidUiSnapshot`）、小型画面・権限状態の UI 事前ガードを併せて反映する。
