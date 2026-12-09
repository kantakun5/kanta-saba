# B-213 独立パトロール監査レポート（Round 2 再監査）

- **監査対象**: Batch B-213（Fugu Raid `/menu` インライン統合＋専用 Companion UI 案C 石造り v2）
- **作業ディレクトリ**: `C:\fugu-wt\wt-b213-raid-menu-companion-ui`（ブランチ `feat/b213-raid-menu-companion-ui`）
- **監査日**: 2026-12-09
- **総合判定**: **PASS（合格基準 `P0=0 / P1=0` を達成）**
- **検出件数**: `BLOCKER (P0): 0` / `MAJOR (P1): 0` / `MINOR (P2): 0` / `NIT (P3): 0`

> 判定根拠: Round 1 で検出した全 8 件（P1×4・P2×3・P3×1）がいずれも実装・単体テストともに適切に解消されていることを実コードで確認した。修正に伴う新規回帰・エッジケース不備はなく、4 モジュール全単体テスト（計 1,011 件、`--rerun-tasks`）・`compileClientBotJava`・`jar`・本番 JAR 非混入検査・スコープ規律のすべてに合格したため **PASS** と判定する。

---

## 1. Round 1 指摘事項の解消確認テーブル

| ID | 重要度 | 状態 | 検証箇所・根拠 | テスト証跡 |
|---|---|---|---|---|
| **P1-1** | MAJOR | **解消済み** | `RaidUiViewHelpers.java:15-74` で `RaidRunState` 全 5 値（`IDLE`/`STARTING`/`ACTIVE`/`FINISHING`/`ENDED`）と互換名（`RUNNING`/`ENDING`）を `formatRunStateJa` / `isRunInProgress` / `runStatusTextColor` / `runStatusAccentColor` へ集約。`FuguRaidScreen.java:702-732` がこれらを参照し、旧 `formatRunStateJa` を削除済み。 | `RaidUiFabricContractTest.runStateFormattingAndProgressMatchServerEnumValues` |
| **P1-2** | MAJOR | **解消済み** | `RaidUiViewHelpers.StickyNotice`（`79-124` 行、既定 TTL `4,500ms`）を新設し、非空 `notice` 受信時のみ上書き・TTL 更新、1 秒周期 `tickOpenViewers()` や `refreshBalanceAsync()` の空 `notice` では期限内バナーを保持。`FuguRaidScreen.java:135-136`（コンストラクタ初期投入）・`202-203`（更新時）・`1316-1335`（描画時）に統合済み。 | `RaidUiFabricContractTest.stickyNoticePersistsAcrossBlankSnapshotsOverwritesAndExpiresAfterTtl` |
| **P1-3** | MAJOR | **解消済み** | `FuguRaidScreen.triggerBackToMenu()`（`177-189` 行）を `HubClientMod.requestOpenMenuEntry(mc, null, beforeSend)` へ移行し、接続確認・`OPEN_DEBOUNCE_MS`（250ms）通過後の `beforeSend` 内でのみ `notifyServerCloseOnce()`（C2S `close`）を実行。さらに `RaidUiNetworking.java:72-75` は現在画面が `FuguRaidScreen` のときのみ S2C `open=false` で画面閉鎖するため、`HubMenuScreen` 遷移後の遅延 `open=false` とも競合しない。 | コード検査＋`HubClientMod.java:146-176` / `RaidUiNetworking.java:72-75` 競合経路トレース |
| **P1-4** | MAJOR | **解消済み** | `RaidMenuUiBotScenario.java` Cut 03（`377-417` 行）から `/raid ui` 自動フォールバックを完全撤去し、`open_ui` 単体で開かなければ `IllegalStateException` で明示 FAIL。Cut 08（`592, 596-629` 行）は Cut 07 後に `tickWait = 6`（300ms ≥ 250ms デバウンス）を確保し、`backRect` の `mouseClicked` 失敗または `HubMenuScreen` 未帰還時に `triggerBackToMenu()` へフォールバックせず明示 FAIL。 | `compileClientBotJava` 成功＋Cut 01〜09 状態遷移全行検査 |
| **P2-1** | MINOR | **解消済み** | `RaidCompanionBridge.refreshBalanceAsync()`（`621-653` 行）でオフスレッドかつ `!plugin.isEnabled()` 時に早期リターン、`apply` 内にも `!plugin.isEnabled()` ガードを追加。`RaidArtifactExchangeService.exchangeAllExtracted()`（`246-259` 行）および `runOnMainSafe()`（`273-284` 行）もオフスレッド＋停止時に `inFlight.remove(uuid)` のみ実施し Bukkit API を一切呼ばない。 | `RaidCompanionBridgeTest.refreshBalanceAsyncSkipsApplyOffThreadWhenPluginDisabled`、`RaidArtifactCatalogTest`（`410-482` 行） |
| **P2-2** | MINOR | **解消済み** | `RaidUiSnapshot.java:50-59, 82, 163-176` の上限を `RaidUiWireCodec.java:34-41, 90, 228-230` と完全一致化（`MAX_LINE_CHARS=512`、`MAX_BOSS_NAME_CHARS=96`、配列上限 `8/8/16/32/10/32`）。クライアント側での黙殺切り詰めが解消。 | `RaidUiProtocolCodecTest.longAdminLinesAndBossNameSurviveRoundTripWithoutTruncationAndCapsMatchServer` |
| **P2-3** | MINOR | **解消済み** | `RaidHubPanelProvider.java:73, 421, 587, 592, 987` で `OpSnapshot` に `inRaidWorld` を追加し、`ACT_OPEN_UI` / `ACT_OPEN_OP_UI` / `ACT_OPEN_CODEX_UI` を `!snap.inRaidWorld()` で事前無効化。`FuguRaidScreen.java:751-755` で換金カード高 `>= 60` かつボタン干渉なし（`exchangeBtn.y() >= exCard.y() + 49`）ガード、`991-1009` 行（招待「承諾」は `!inParty && !inRaidWorld`）・`1055-1076` 行（候補「招待」は `!alreadyInvited && !inRaidWorld && (!inParty || isPartyLeader)`）の事前無効化を実装。 | `RaidHubPanelProviderTest.openUiActionsAreDisabledWhenInRaidWorldAndRejectedOnClick` |
| **P3-1** | NIT | **解消済み** | `RaidCompanionBridge.java:230-239, 158-161` で権限・クールダウン検証を通過した非 `close` C2S 時に `openViewers.add(uuid)` を実行し、`suppressedSelfRefreshUuid` を `try/finally` でスコープ管理して本人の空 `notice` 重複スナップショットのみ抑止（他パーティメンバーの即時更新は維持）。`FuguRaidScreen.java:972` の冗長三項演算子も除去済み。 | `RaidCompanionBridgeTest.nonCloseC2SRegistersViewerAndSuppressesDuplicateSelfRefreshWhileUpdatingPartyMember` |

---

## 2. 新規回帰・エッジケース監査結果

| チェック項目 | 結果 | 詳細 |
|---|---|---|
| `FuguRaidScreen` コンストラクタ vs `init()` の `StickyNotice` 挙動 | **OK** | コンストラクタ（`135-136` 行）で初期スナップショットの非空 `notice` を 1 回だけ投入し、`init()`（リサイズや `adminChanged` による `rebuildWidgets()` 時）では `stickyNotice` を再初期化しないため、表示中バナーの消失や期限リセットが起きない。 |
| `suppressedSelfRefreshUuid` の例外安全性・再入性 | **OK** | `prevSuppressed` の退避・`try / finally` 復元（`233-239` 行）および `shutdown()` でのクリア（`121` 行）を確認。`notice` が空の自己更新のみ抑止するため、`handleSellArtifacts` 等の通知付きコールバックは抑止されない。 |
| `OpSnapshot` シグネチャ変更の影響範囲 | **OK** | `RaidHubPanelProvider.PluginRuntime.readOpSnapshot`（`987, 1006` 行）および `RaidHubPanelProviderTest` を含む全呼び出し側が整合しコンパイル・全テスト通過。 |
| `RaidMenuUiBotScenario` Cut 02 → Cut 03 の状態・レート制限整合 | **OK** | `HubChannelHandler.java:134-143` で `INSPECT`（`inspectTimes`）と `PANEL_ACTION`（`panelActionTimes`）のレート制限マップが分離されており、Cut 02 の `op_raid` inspect 直後に Cut 03 が `raid_status` の `open_ui` を送信してもスロットルやタブ不一致による拒否は発生しない。 |
| S2C `open=false` と `HubMenuScreen` 遷移のレース安全性 | **OK** | `open=false` 先着時は `FuguRaidScreen` を閉じた直後に Hub `OpenMenu` が `HubMenuScreen` を開き、`OpenMenu` 先着時は `client.gui.screen()` がすでに `HubMenuScreen` になっているため `RaidUiNetworking.java:72` の `instanceof FuguRaidScreen` 判定で安全に無視される。 |

---

## 3. ビルド・単体テスト・成果物・スコープ検証証跡

### 3.1 Gradle フレッシュ検証（`--no-daemon --rerun-tasks`）

実行コマンド:
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-raid:test :fugu-command-hub:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --no-daemon --rerun-tasks
```

- **結果**: `BUILD SUCCESSFUL in 1m 22s`（`38 actionable tasks: 38 executed`）
- **JUnit 集計（失敗 0 / エラー 0 / スキップ 0）**:
  - `:fugu-raid:test`: **441 tests / 0 failures / 0 errors / 0 skipped**
  - `:fugu-command-hub:test`: **65 tests / 0 failures / 0 errors / 0 skipped**
  - `:fugu-companion-client:test`: **334 tests / 0 failures / 0 errors / 0 skipped**
  - `:fugu-companion-fabric:test`: **171 tests / 0 failures / 0 errors / 0 skipped**
  - **合計**: **1,011 tests / 0 failures / 0 errors / 0 skipped**

### 3.2 本番 Companion JAR `bot/` 非混入検査

- **対象 JAR**: `C:\Users\12100f\AppData\Local\Temp\fugu-build\wt-b213-raid-menu-compan-10255367\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`
- **結果**: `TOTAL_ENTRIES=474` / **`BOT_ENTRIES=0`**（`bot/` および `ClientBot` エントリ 0 件を確認）

### 3.3 スコープ規律確認（`git status -s`）

- `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` の変更なし
- 本番サーバーパス（`26.2 - コピー`）・`distribution/client-installer/pins.json`・本番設定への接触なし
- 変更範囲は B-213 対象 4 モジュール（`fugu-raid` / `fugu-command-hub` / `fugu-companion-client` / `fugu-companion-fabric`）、`distribution/scripts/real-client-test.ps1`、計画書および監査ログに厳密に限定

---

## 4. 最終結論

**Batch B-213 Round 2 独立パトロール監査: PASS（`P0=0 / P1=0 / P2=0 / P3=0`）**

次工程（検証スロットでの `real-client-test.ps1 -Scenario raid-menu-ui` 実クライアント 9 カット検証およびライブテスト 2 回連続 PASS）へ進行可能です。
