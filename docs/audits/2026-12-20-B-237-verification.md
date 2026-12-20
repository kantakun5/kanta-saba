# B-237 検証記録 — 導線再編 Wave B（全 Companion 専用 UI `← メニュー` 表示成功確定帰還 ＆ バニラ 3 設備右横石造りチップ）

- **検証日**: 2026-12-20 〜 2026-12-21
- **状態**: `CLOSED PASS`（2026-12-21 `main` 統合 `dc99f461`・作業ブランチ `0ac3ae78`・統合後結合単体テスト PASS）
- **対象バッチ**: [B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md](../batches/B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md)
- **技術設計書**: [2026-12-20-B-237-navigation-wave-b-design.md](2026-12-20-B-237-navigation-wave-b-design.md)
- **独立コード監査記録**: [2026-12-20-B-237-patrol.md](2026-12-20-B-237-patrol.md)（異種混成 4 体 ＋ Delta 2 班全員 **`PASS` / `P0=0・P1=0`**）
- **独立 Visual QA 記録**: [2026-12-20-B-237-visual-qa.md](2026-12-20-B-237-visual-qa.md)（全 3 班 **`PASS` / `P0=0・P1=0・P2=0`**）
- **作業ブランチ / 基準 `main` / レーン**: `feat/b237-navigation-wave-b` / `8c4fc449` / `ses_d7440dce5ffezgR7753Igm09mv`
- **`main` 統合コミット**: `dc99f461`（作業ブランチコミット `0ac3ae78`・`B-304` 統合済み `main` 上で `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-enchant-bridge:test` 全件 PASS 確認済み）
- **対象リリース段階（B-307 4段階フロー）**: **Stage 1（専用 worktree ＋ 隔離検証スロット `slot-2` での実機 2 クライアント OpenGL ＆ ライブ検証 ＋ SHA-256 完全原状回復）**。実ベータ・本番未接触。

---

## 1. 実装サマリ

1. **`fugu-companion-client`（純 Java 確定帰還状態機械・レイアウト数学・外投げ遮断ガード）**:
   - `MenuReturnCoordinator`: `← メニュー` 押下や未対応コマンドフォールバックでは遷移元画面を一切閉じず、同一 `(connectionGen, worldGen, screenToken)` の `OPEN_MENU` 到着かつ到着時点 `canLeave == true` のみ `confirmedExitHook` を厳密に 1 回だけ実行して `HubMenuScreen` へ遷移（元機能カードを選択フォーカスのみ・自動実行なし、`ImagePickScreen` 等は `null`=ホームタブ）。250ms デバウンス、時刻飽和・時計逆行耐性、`H` キー追撃時の未期限 `confirmedExitHook` 保持を実装。
   - `BackToMenuButtonMath` / `VanillaStationChipLayout` / `VanillaStationChipState` / `ContainerSideChipInputGuard` / `ForgeAction.OPEN_CURRENT_ANVIL(12)`: 全画面対応の `← メニュー` 矩形計算、金床・醸造台・かまど／燻製器（溶鉱炉除外）の右横チップ 4 モード（`EXPANDED` / `COLLAPSED_MANUAL` / `COLLAPSED_AUTO` / `HIDDEN`）、料理 3 状態分岐（同期済み時のみ件数表示・未同期/`CLASSIC_ONLY` は汎用文言・未導入時は `HIDDEN`）、原子的設定保存、およびボタン `0..7` ごとの press 起点ラッチによる `slot -999` カーソル保持アイテム誤ドロップ遮断を純 Java で実装。
2. **`fugu-enchant-bridge`（サーバー権威の現在開放中 `AnvilInventory` 実座標検証）**:
   - `ForgeWireCodec` (`OPEN_CURRENT_ANVIL = 12`) / `ForgeSessionService.tryOpenFromCurrentAnvilContainer` / `ForgeCompanionBridge` / `ForgeCommand` (`/forge open-current` ＋ タブ補完): 視線や近傍ブロック探索を一切使わず、`player.getOpenInventory().getTopInventory() instanceof AnvilInventory` と `top.getLocation()` から同一ワールド・非レイドワールド・金床ブロック実在・距離 `<= 6.5m`・権限・使用中ロックを検証。拒否時は `AnvilScreen` を閉じず案内のみ返し、Companion 成功遷移時は先に `player.closeInventory()` で金床内アイテムを返却させてから `openAtAnvil(player, block, false)` で初回スナップショットを送出（`ForgeEligibility.java` 未接触）。
3. **`fugu-companion-fabric`（全 35 具象 `Screen` 照合・対象 27 画面統一・バニラ 3 設備チップ・2クライアント Bot）**:
   - `HubClientMod`, `HubMenuReturnGuard`, `HubBackButtons`, `VanillaStationOverlay`, `ForgeNetworking`, `AlchemyNetworking`, `CookingNetworking`: MC UI デザイン原則 v2 準拠（石ボタン＋木ヘッダ＋羊皮紙＋区切り文字優先改行、ネオン禁止・カジノのみ専用 VIP テーマ、`WithInactiveMessage` 暗転二重描画回避）、`containerMenu == getMenu()` 一致時のみコンテナクローズ、ロック中 `H` キー／外部 `OPEN_MENU`／`ESC`（鍛造中・コマアニメ中・ガチャ演出中・カジノ進行中・ラウンジ対局中）遮断を実装（`FuguRaidScreen` のみ 3D 戦闘復帰のため `ESC` クローズを維持し `inRaidWorld` ロックを連動）。
   - 対象 27 専用画面すべてに確定帰還契約・一回性クローズ通知・固有副作用保護（`CombatHudLayoutScreen` 自動 flush & ドラッグ解除、`ImagePickScreen` 未送信時のみチケット破棄、`TvControlScreen` URL 保持等）を配線し、`NavigationWaveBScreenLocksTest` で全 35 具象 `Screen`（対象 27 ＋ 監査明記除外 8 ＝ 未分類 0）を機械検査。
   - `NavigationWaveBBotScenario` ＋ `NavigationWaveBPeerBotScenario`（`clientBot` 専用、`fugubot1..3` allowlist fail-closed ガード・`LoadingOverlay` 連続 50 tick 消滅ゲート付き）を追加。

---

## 2. 単体テスト＆本番配布 JAR クリーン検査（`--rerun-tasks`）

- **実行コマンド**:
  ```powershell
  .\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-enchant-bridge:test :fugu-enchant-bridge:jar --rerun-tasks --no-daemon
  ```
- **証跡**:
  - ログ: [unit-tests-b237-final.log](2026-12-20-B-237-evidence/unit-tests-b237-final.log)（24,880 bytes / SHA-256: `42fb82446d8b512fbd2329621d29af2469b5ff565979b0f32c8d4135a8790056`）
  - マニフェスト: [junit-manifest.json](2026-12-20-B-237-evidence/junit-manifest.json)（SHA-256: `3c18eb610022bdf2da2b7f2b8eae8b7746219d90ca0528648e52a7c350b3f4cd`）
- **JUnit XML 集計結果（計 290 suites / 2,144 tests PASS / 失敗 0・エラー 0・スキップ 0）**:
  - `fugu-companion-client`: **148 suites / 1,096 tests PASS**（failures=0 / errors=0 / skipped=0）
  - `fugu-companion-fabric`: **101 suites / 733 tests PASS**（failures=0 / errors=0 / skipped=0）
  - `fugu-enchant-bridge`: **41 suites / 315 tests PASS**（failures=0 / errors=0 / skipped=0）
- **本番配布 JAR 汚染検査**:
  - `FuguCompanion-0.1.6-S9.jar`（17,890,718 bytes / SHA-256: `64ec1ad4eeae8924f6e54f3ab04679a75f56de53594bd4ecd53350682dea9181`）→ **`botHits = 0` / `jijBotHits = 0`**
  - `FuguEnchantBridge-0.1.0-S10.jar`（570,817 bytes / SHA-256: `4d2ce938a04216b0f3e00a45cca439b664271f3071b6ba36858ec65dfbc7e361`）

---

## 3. 隔離検証スロット（`slot-2`）実機 2 クライアント OpenGL ＆ サーバーライブ検証・完全原状回復

- **排他リース**: `slot-2`（port `1124` / RCON `25576`）＋ `gui-client`（`lease-4ecacf631c29`、owner `ses_d7440dce5ffezgR7753Igm09mv`）。
- **事前フルミラーバックアップ＆一括ステージング**:
  - `slot-2` 全 5,386 ファイルおよび外部 infra root / external claim-proof 台帳を事前ミラー＆SHA-256 記録後、`stage-prod-26.2.ps1 -StageNext -StageS5 -StageS6F -StageS9 -StageS10`（[stage-slot2-b237.log](2026-12-20-B-237-evidence/stage-slot2-b237.log)、SHA-256: `aa54f4640c8c62e9e4178417882ffe55285dc06c78a53471f91228fed085dbd2`）＋ `issue-villager-purchase-init-approval.ps1` で最新サーバー JAR 群をステージング。

### 3.1 実クライアント 2 プレイヤー OpenGL 検証（`navigation-wave-b -RequireCompanion`）2 回連続 PASS

| ラン | Run ID | 結果 | ステップ | スクショ | `fuguErrors` | `companionGateVerified` | 証跡 |
|---|---|---|---:|---:|---:|---|---|
| **Run 1** | `20261221-001154-slot-2-p34304-navigation-wave-b` | **PASS (`EXIT 0`)** | `27/27` (peer `5/5`) | `12 + 1` | **0** | `true` | [run1/](2026-12-20-B-237-evidence-shots/run1/) / [log](2026-12-20-B-237-evidence/real-client-run1.log) |
| **Run 2** | `20261221-001345-slot-2-p66580-navigation-wave-b` | **PASS (`EXIT 0`)** | `27/27` (peer `5/5`) | `12 + 1` | **0** | `true` | [run2/](2026-12-20-B-237-evidence-shots/run2/) / [log](2026-12-20-B-237-evidence/real-client-run2.log) |

- **両 Run 実測証明項目**:
  - 複数金床環境（東 `10002,150,10000` ＋ 北 `10000,150,9998`）で東側金床を開いて右横チップ `鍛造を開く` を押下 → 北側金床に誤爆せず `anvil=(10002,150,10000) world=world phase=PREP` で `EnchantForgeScreen` が起動し、`← メニュー` で `/menu` の `enchant_forge` カード選択状態で帰還。
  - 醸造台右横チップ → `FuguAlchemyScreen` → `← メニュー` 帰還、かまど右横チップ → バニラレシピ本オープンで `leftPos 183→260` 右シフト追従・`料理 ▶` 自動折りたたみ、燻製器右横チップ → `FuguCookingScreen` → `← メニュー` 帰還、溶鉱炉 `BlastFurnaceScreen` チップ非表示（`cookingChipCount=0`）。
  - `TraderShopScreen`・`FuguCasinoScreen`・`CombatHudLayoutScreen` 各画面からの `← メニュー` 確定帰還。
  - 2 クライアント（`fugubot1` + `fugubot2`）での人生ゲーム確定対局中および UNO 対局中の `← メニュー` クリック・`H` キー・実 `ESC` `KeyEvent` 全拒否（`screenRetained=true`）と、対向ピア `fugubot2` の対局無影響継続（`peer_lock_survived=PASS`）。
  - スロット設定 SHA-256（`FuguCore/config.yml` / `server.properties` / `ops.json`）両 Run とも `match=True`。
- **途中試行の透明性記録**:
  1. ステージング前初回試行: `slot-2` 既存 `FuguCore.jar` が B-271 以前世代だったため `CompanionSessionService` 不在で `Hub hello` 未成立 → `stage-prod-26.2.ps1` 一括ステージで解消。
  2. 試行 2: Cut 01〜09 通過後、`FuguCasinoScreen` がカスタム `HitZone` 描画のため `Button` 探索が不一致 → `backToMenuRect()` 実座標クリック対応で解消。
  3. 試行 3: 前回 Cut 07 のバニラかまどレシピ本開放状態が `playerdata` に残り次回 Cut 06 開始時に自動折りたたみ状態で起動 → 撮影後のレシピ本クローズ後片付け＋開始時リセットで冪等化。
  4. 試行 4: Cut 01〜11 通過後、前半テスト設備ブロックが人生ゲーム卓（3×2×2）空間に残り設置拒否 → 前半完了後の設備ブロック消去とカード卓座標分離で解消し 2 回連続 PASS。その後 Visual QA 初回指摘（入室直後 `LoadingOverlay` 赤透け・羊皮紙 1 文字折返し）を修正し、最終 Run 1 / Run 2 とも 2 回連続 PASS＆Visual QA 全班 PASS。

### 3.2 サーバーライブ回帰（`b202-enchant-forge`）2 回連続 PASS

| ラン | 結果 | ステップ | `fuguOrViaErrorCount` | 証跡 |
|---|---|---:|---:|---|
| **Run 1** | **PASS (`EXIT 0`)** | `4/4` | **0** | [live-b202-enchant-forge-run1.json](2026-12-20-B-237-evidence/live-b202-enchant-forge-run1.json)（SHA-256: `63b3f2333f3a52b88f814c1e184a7bf75487fd30a04b56e02725b166e008abdd`） |
| **Run 2** | **PASS (`EXIT 0`)** | `4/4` | **0** | [live-b202-enchant-forge-run2.json](2026-12-20-B-237-evidence/live-b202-enchant-forge-run2.json)（SHA-256: `a2a848cc0f7e1da135781f242129449288cad26308857d2c6a97a8c3d0d27e28`） |

### 3.3 `slot-2` 完全原状回復＆リース解放

- 事前ミラーから `slot-2`・外部 infra root・外部 claim-proof 台帳を `robocopy /MIR` で完全復元し、全 5,386 ファイルの SHA-256 を検証後にリース `lease-4ecacf631c29` を解放、一時バックアップを削除。
- 証跡: [slot2-restore-verification.json](2026-12-20-B-237-evidence/slot2-restore-verification.json)（SHA-256: `f31e3e917e9747fa499a8458172375c5bc6e3aff974453d56243bd318f6100b1`）:
  - **`ok = true` / `leaseReleased = true` / `entryCount = 5386` / `checkedCount = 5386` / `verifyMismatch = 0` / `missingAfter = 0` / `strayAfter = 0` / `maintenanceState = "CLEAR"`**

---

## 4. 保護境界・並列レーン遵守

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）、実ベータ（`C:\Users\12100f\Desktop\26.2 beta`）、`slot-1`（`Desktop\26.2`）、`distribution/client-installer/`（`pins.json`）、本番 DB、`secrets/`、`ai-worker/`、人 OP 名 5 名すべて未接触。
- 並行稼働中 `B-304` 編集ファイル（`AdventureGuideScreen.java`, `GuideUiLayout.java`, `ForgeEligibility.java` 等）および `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は一切未接触。
- 人間確認項目を `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` §9 に追記済み。
