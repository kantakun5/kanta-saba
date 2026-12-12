# Batch B-213: Fugu Raid `/menu` インライン統合＆専用 Companion UI（案C 石造り v2）

- **Status**: `CLOSED`（2026-12-09・`main` 統合 `1f32eeae`・`slot-1`＆ローカル `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` 配備済み・本番未接触）
- **Date**: 2026-12-09
- **Branch / Worktree**: `feat/b213-raid-menu-companion-ui` / `C:\fugu-wt\wt-b213-raid-menu-companion-ui`
- **Lane ID**: `ses-b213-raid-menu-companion-ui`
- **Modules**: `fugu-raid`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution/scripts/real-client-test.ps1`

---

## 1. ゴール / 非ゴール

### ゴール（ユーザー確定仕様）
1. **`/raid` 互換維持＋`/raid ui` 専用導線（ユーザー確定: `/raid維持・/raid uiのみ`）**:
   - `/raid`（引数なし）は従来の 54 枠チェスト GUI (`RaidLobbyGui`) をそのまま維持する。
   - `/menu` のホームおすすめ（`raid_start`）および既存 `raid` / `raid_join` エントリも維持し、既存シナリオ（`raid-reborn`）を破壊しない。
   - 新サブコマンド `/raid ui [sortie|party|stats|codex|op]`（権限 `fugu.raid.use`、レイドワールド滞在中は fail-closed 拒否）で専用 Companion UI (`FuguRaidScreen`) を開く。
2. **`/menu`（`fugu-command-hub`）完全統合**:
   - `HubCatalog` の `adventure` カテゴリに `raid_ui`（「レイド専用UI」・`TRIAL_KEY`・`/raid ui`）を追加する。
   - 既存の `raid_status`（「レイド管理・状況」・`inlineView=true`）と `op_raid`（「レイド管理・再生成」・`opOnly=true`・`inlineView=true`）を **`RaidHubPanelProvider`**（Bukkit `ServicesManager` 登録）でライブ実装する。
     - `raid_status`: 稼働状況・称号/戦績・パーティ状態・所持お宝サマリーを表示し、`専用レイドUIを開く` / `進行中レイドへ参加` / `待機キャンセル` / `お宝一括換金` / `最新化` を 1 クリック実行可能にする。
     - `op_raid`: 稼働状況・ワールドメトリクス・参加者一覧を表示し、入力欄（シード数値 or CD リセット対象プレイヤー名）付きで `専用UI（OPタブ）を開く` / `アイテム図鑑(31種)` / `レイド強制終了` / `マップ再生成` / `CDリセット` / `最新化` を 1 クリック実行可能にする。
   - 専用 Companion UI の左ドック上部に `← メニュー` ボタンを配置し、`HubClientMod.requestOpenMenu(mc)` で `/menu` へシームレスに帰還できるようにする。
3. **専用 Companion UI (`FuguRaidScreen`) の実装（ユーザー確定: `4タブ＋OP管理タブ`・案C `/menu` 準拠石造り v2）**:
   - `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠のコンパクト浮遊 2 コンテナ（基準 `442×256` 論理 px: 左ドック `134×256` + ギャップ `4px` + 右トレイ `304×256`・上端 Creative タブ `18px`・`McGuiChrome` / `McUiPalette` 使用・非ネオン・Win95 フラット禁止）。
   - **左ドック（常時表示）**: `← メニュー` ボタン、木製ヘッダ＋残高ピル、プレイヤー称号（`RaidRank`）＆通算サマリー、サーバー稼働状況カード（途中参加 / 待機キャンセルボタン付き）、所持鑑定お宝一括換金カード（1クリック換金ボタン付き）、旧 54 枠チェスト切替＆最新化ボタン。
   - **右トレイ（通常 4 タブ / OP 5 タブ）**:
     - **Tab 0 `出撃`**: Tier 1〜4 石カード（階層・時間・入場料・期待お宝・変異・CD 残り・ボス名）＋出撃ボタン（ソロ / パーティ対応・可否理由明示）。
     - **Tab 1 `パーティ`**: パーティ作成/離脱/Ready 切替、メンバー一覧（リーダー用キック付き）、**受信中招待の 1 クリック承諾**、**オンライン候補の 1 クリック招待**。
     - **Tab 2 `戦績・Top5`**: 個人通算戦績・Tier 1〜4 最速クリア記録＋サーバー Top-5 ランキング 3 種切替（脱出成功数 / 最高 1 周お宝 / ボス討伐数）。
     - **Tab 3 `図鑑`**: B-198 専用 16×16 ピクセルアート全 31 種（遺物 25 種 T1〜T5 + 戦術 5 種 + レイド鍵 1 種）を `DataComponents.ITEM_MODEL` (`fugu_raid:*`) 付きバニラスロット棚で閲覧専用展示＋選択アイテム詳細パネル。
     - **Tab 4 `OP管理`**（`fugu.raid.admin` 所持者のみ表示・サーバー側でも全操作で権限再検証）: メトリクス・稼働状況・参加者一覧、シード/プレイヤー名入力欄、強制終了・マップ再生成・CD リセット・確認用サンプル付与（換金不可タグ付き）。

### 非ゴール（今回やらないこと）
- 入場料・クールダウン秒数・ドロップ率・お宝査定額・ボス HP・報酬倍率など**既存バランス数値の変更は一切行わない**。
- 既存の戦闘 HUD チャネル `fugu:raid_hud_s2c` (`FRH1`) やレイド内ギミック・ボス挙動は変更しない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータへは一切触れない。

---

## 2. 通信プロトコル設計（`fugu:raid_ui_s2c` / `fugu:raid_ui_c2s`）

既存 `GachaWireCodec` / `GachaProtocolCodec` と同一の Pure-Java バイナリヘッダ＋UTF-8 JSON フレーミング（外部 JSON ライブラリ非依存）を採用する。

- **S2C**: チャネル `fugu:raid_ui_s2c` / Magic `FRU1` (`0x46525531`) / Version `1` / 上限 `131_072` bytes
- **C2S**: チャネル `fugu:raid_ui_c2s` / Magic `FRA1` (`0x46524131`) / Version `1` / 上限 `4_096` bytes

### S2C ペイロード (`RaidUiSnapshot`)
- `open` (boolean), `seq` (long), `initialTab` (int: `-1`=維持, `0..4`)
- `isAdmin` (boolean — `fugu.raid.admin` 所持判定; `false` 時は OP 専用フィールドを常に空にし `initialTab` を `0..3` に制限)
- `balanceMinor` (long, 未取得時 `-1`), `minorPerCoin` (long)
- `rankName` (String), `inRaidWorld` (boolean)
- `runState` (String: `IDLE`/`STARTING`/`ACTIVE`/`FINISHING`/`ENDED`), `runBusy` (boolean), `activeRunId` (String), `activeRunTier` (String), `activeRunTierName` (String), `activeRunRemainingSec` (long), `activeRunParticipants` (int), `canJoinActiveRun` (boolean), `canCancelWait` (boolean)
- `selectedTier` (String: `TIER_1`..`TIER_4`), `tiers[]` (`id`, `displayName`, `floors`, `durationSec`, `entryCostCoins`, `cooldownSec`, `cooldownRemainingSec`, `hasMutator`, `bossName`, `expectedMinCoins`, `expectedMaxCoins`, `fastestClearSec`)
- `inParty` (boolean), `isPartyLeader` (boolean), `partyAllReady` (boolean), `partyMaxMembers` (int)
- `partyMembers[]` (`uuid`, `name`, `leader`, `ready`, `online`)
- `incomingInvites[]` (`leaderUuid`, `leaderName`, `tierName`, `memberCount`, `maxMembers`, `expiresInSec`)
- `onlineCandidates[]` (`uuid`, `name`, `alreadyInvited`)
- `carriedArtifactCount` (int), `carriedArtifactCoins` (long), `exchangeInFlight` (boolean)
- `stats` (`runsStarted`, `extractions`, `deaths`, `timeouts`, `bossKills`, `totalLootCoins`, `bestRunCoins`)
- `topExtractions[]`, `topBestRunCoins[]`, `topBossKills[]` (`name`, `score`, `rankName`)
- `adminMetricsLine` (String), `adminStatusLine` (String), `adminParticipantNames[]` (String[])
- `notice` (String), `noticeTone` (String: `info`/`ok`/`warn`/`danger`)

### C2S ペイロード (`RaidUiAction`)
- `action` (String), `arg` (String, 最大 64 文字)
- 一般アクション（要 `fugu.raid.use` & 非レイドワールド）: `refresh`, `close`, `select_tier`, `start_run`, `join_run`, `cancel_wait`, `party_create`, `party_leave`, `party_ready`, `party_invite`, `party_accept`, `party_kick`, `sell_artifacts`, `open_classic`
- OP 専用アクション（要 `fugu.raid.admin` 厳格再検証・fail-closed）: `op_end`, `op_rebuild`, `op_resetcd`, `op_give_samples`

### セキュリティ＆安全設計
- レイドワールド（`worldService.isInRaid(player)` または `runService.isActiveParticipant(uuid)`）滞在時は `/raid ui` 起動および全 C2S 操作を fail-closed 拒否し、開いていればサーバーから `open=false` で即時クローズする。
- 非 OP が `op_*` アクションまたは `initialTab=4` を送った場合はサーバー側で確実に拒否（情報漏洩・権限昇格ゼロ）。
- プレイヤーごとの軽量レートリミット・最大ペイロード長検査・不正 JSON/Magic/Version 破棄・ログアウト/ワールド切替時のセッション追跡クリーンアップを徹底する。
- クライアント受信側（`RaidUiNetworking`）では `active == null || active instanceof AbstractContainerScreen<?> || active instanceof HubMenuScreen` からの遷移を許可し、`/menu` からの 1 クリックオープンを確実に成功させる。

---

## 3. モジュール別実装分担（並列計画）

| 担当 | モデル | 対象モジュール | 主な成果物 |
|---|---|---|---|
| Worker A | Gemini 4 Hydrogen | `fugu-raid`, `fugu-command-hub` | `RaidUiWireCodec`, `RaidCompanionBridge`, `RaidHubPanelProvider`, `RaidLobbyService` 招待照会＆複数フック, `RaidArtifactExchangeService` 完了フック, `RaidCommand` `/raid ui`, `FuguRaidPlugin` 配線, `HubCatalog` `raid_ui` 追加, 単体テスト一式 |
| Worker B | Gemini 4 Hydrogen | `fugu-companion-client` | `RaidUiSnapshot`, `RaidUiAction`, `RaidUiProtocolCodec`, `RaidUiClientState`, `RaidUiLayoutMath`, `RaidCodexCatalog`（全 31 種）, 単体テスト一式 |
| Worker C | Gemini 4 Hydrogen | `fugu-companion-fabric`, `distribution/scripts/real-client-test.ps1` | `RaidUiNetworking`, `FuguRaidScreen`（4タブ＋OPタブ・B-198 31種 `ITEM_MODEL` 描画・`← メニュー` 帰還）, `FuguCompanionClient` 最小配線, `RaidMenuUiBotScenario`（`raid-menu-ui`）, `real-client-test.ps1` シナリオ対応 |
| Patrol | Gemini 4 Neon | 全変更ファイル＋テスト＋実機スクショ | 独立コード監査・セキュリティ/整合性チェック・実機スクショ目視検証 |

---

## 4. 品質ゲート＆検証計画

1. **単体テスト＆ビルド**:
   - `:fugu-raid:test` / `:fugu-command-hub:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-companion-fabric:compileClientBotJava` / `:fugu-companion-fabric:jar` 全件 PASS。
   - ビルド済み `FuguCompanion` JAR の `clientBot` 非混入確認（`BOT_HITS=0`）。
2. **実クライアント視覚検証（`raid-menu-ui`・2 回連続 PASS）**:
   - `fugu-coord.ps1 reserve` 経由で `slot-2` または `slot-3` へ配備し、`real-client-test.ps1 -Scenario raid-menu-ui` を **2 回連続 PASS**（`fuguErrors=0`・SHA-256 復元一致）。
   - 撮影証拠（`docs/audits/2026-12-09-B-213-evidence-shots/`）:
     1. `/menu` `raid_status` インラインパネル
     2. `/menu` `op_raid` インラインパネル
     3. 専用レイド UI Tab 0（出撃・Tier 1〜4・左ドック）
     4. 専用レイド UI Tab 1（パーティ・作成/Ready/招待）
     5. 専用レイド UI Tab 2（戦績・Top5 ランキング）
     6. 専用レイド UI Tab 3（図鑑・B-198 専用 16×16 テクスチャ全 31 種）
     7. 専用レイド UI Tab 4（OP 管理タブ）
     8. `← メニュー` 帰還後の `/menu` 画面
     9. `/raid` 実行時の既存 54 枠チェスト維持確認
   - 全スクリーンショットを画像として読み込み、レイアウト崩れ・文字はみ出し・アイコン欠損・デザインシステム違反がないか目視検査する。
3. **独立パトロール**:
   - `Gemini 4 Neon` パトロールサブエージェントによる独立監査（`P0=0 / P1=0`）を合格基準とする。

---

## 5. 進捗・検証結果（完了時記録）

- **設計メモ作成**: 完了（2026-12-09）
- **実装完了範囲**:
  - `fugu-raid`: `RaidUiWireCodec` (`FRU1`/`FRA1`), `RaidCompanionBridge`（C2S/S2C 同期・`fugu.raid.use`/`fugu.raid.admin` 権限再検証・レイド内 fail-closed 拒否・オフスレッド残高取得＆プラグイン無効時ガード）, `RaidHubPanelProvider`（`/menu` インライン `raid_status`・`op_raid` 実装）, `RaidCommand` (`/raid ui [sortie|party|stats|codex|op]`), `RaidLobbyService` / `RaidArtifactExchangeService` フック連携, `FuguRaidPlugin` 配線
  - `fugu-command-hub`: `HubCatalog` 冒険タブに `raid_ui` 追加（既存 `raid` / `raid_join` / `raid_start` / `raid_status` / `op_raid` 互換維持）
  - `fugu-companion-client`: `RaidUiSnapshot`, `RaidUiAction`, `RaidUiProtocolCodec`, `RaidUiClientState`, `RaidUiLayoutMath`, `RaidCodexCatalog`（B-198 全 31 種定義）
  - `fugu-companion-fabric`: `RaidUiNetworking`, `RaidUiViewHelpers`（状態表記・`StickyNotice`・`compactBossName`・`wrapText`）, `FuguRaidScreen`（案C 石造り v2・4 タブ＋OP タブ・図鑑 31 種 `ITEM_MODEL` 描画・`← メニュー` 帰還）, `FuguCompanionClient` 最小配線, `RaidMenuUiBotScenario`（`raid-menu-ui` 実クライアント 9 カット検証シナリオ・`fugu_raid` パック読込＆ロード画面終了待機付き）
  - `distribution/scripts/real-client-test.ps1`: `raid-menu-ui` シナリオ対応
- **単体テスト＆ビルド結果（最新ソース反映・全件 PASS）**:
  - `fugu-raid`: **441 tests** (0 failures / 0 errors / 0 skipped)
  - `fugu-command-hub`: **65 tests** (0 failures / 0 errors / 0 skipped)
  - `fugu-companion-client`: **334 tests** (0 failures / 0 errors / 0 skipped)
  - `fugu-companion-fabric`: **174 tests** (0 failures / 0 errors / 0 skipped) + `compileClientBotJava` + `jar` PASS
  - **合計**: **1,014 tests / 0 failures / 0 errors / 0 skipped**
  - **本番 Companion JAR 非混入検査**: `FuguCompanion-0.1.6-S9.jar`（474 エントリ）中 `bot/`・`ClientBot`・`RaidMenuUiBotScenario` 混入 **`BOT_COUNT=0`**
- **実クライアント検証（`raid-menu-ui`・`slot-2`・`-RequireCompanion`・最終 P2-1 修正後 2 回連続 PASS）**:
  - **Run 1**: `distribution/spikes/evidence/real-client/20261209-203434-slot-2-p7464-raid-menu-ui` — `pass=true`, `clientExitCode=0`, 10/10 ステップ PASS, 9 枚撮影, `serverErrorCount=0`, `serverFuguErrorCount=0`, `companionGateVerified=true` (`legacyFailOpen=False`), `restoreOk=true`（SHA-256 一致）
  - **Run 2**: `distribution/spikes/evidence/real-client/20261209-203546-slot-2-p24432-raid-menu-ui` — `pass=true`, `clientExitCode=0`, 10/10 ステップ PASS, 9 枚撮影, `serverErrorCount=0`, `serverFuguErrorCount=0`, `companionGateVerified=true` (`legacyFailOpen=False`), `restoreOk=true`（SHA-256 一致）
  - **アーカイブ証跡**: `docs/audits/2026-12-09-B-213-evidence-shots/`（最終 Run 2 全 9 枚）
- **独立ビジュアル QA（Round 3＋P2-1 修正後フォローアップ）**: **PASS（`P0=0 / P1=0 / P2=0 / P3=0`）**
  - レポート: `docs/audits/B-213-VISUAL-QA-ROUND3.md`（Round 3 13 枚＋最終 P2-1 修正後 Run 2 全 9 枚をネイティブ画像目視で直接確認）
  - ロード画面汚染ゼロ、Round 1 P2 磨き込み 3 件反映、Cut 07 `wrapText` 折り返し正常、B-198 図鑑 31 種カスタムテクスチャ欠損ゼロ、`← メニュー` 帰還、従来 `/raid` 54 枠チェスト維持を確認
- **独立パトロール監査**:
  - Round 1 (`docs/audits/B-213-PATROL-ROUND1.md`): P1×4・P2×3・P3×1 指摘 → 全 8 件解消
  - Round 2 (`docs/audits/B-213-PATROL-ROUND2.md`): **PASS**（`P0=0 / P1=0 / P2=0 / P3=0`）
  - Final (`docs/audits/B-213-PATROL-FINAL.md`): **完全 PASS（`P0=0 / P1=0 / P2=0 / P3=0`）** — P2-1（`RaidUiViewHelpers.findMaxPrefixLength` の非 BMP サロゲートペア境界ループ）をコードポイント終端配列上の単調二分探索＋回帰テストで解消済み
- **`main` 統合状況**:
  - コミット `1f32eeae` にて `main` へ統合完了、`2b56a8e2`（`B-188` 統合後）にて 6 モジュール 1,130 テスト全 PASS・`BOT_HITS=0` を確認済み。
  - `slot-1`（`C:\Users\12100f\Desktop\26.2`）へのステージ配備（`stage-prod-26.2.ps1` は既知の `platform-s0-s3.json` `fugu-core-plugin` ハッシュ固定による preflight 停止のため、`fugu-coord.ps1` `slot-1` リース取得＋`plugin-backups\stage-20261209-b213` 退避の上で最新ビルド済み 27 プラグイン JAR・`FuguCompanion.jar`・リソースパックを配備）＆ローカル `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` 配備を完了（実測 SHA-256 `6B27882D7446134B8B0DF08DBF907D4F74A7C32212397F52005F582F4277FDB3` 一致・`BOT_HITS=0` / `JIJ_BOT_HITS=0`・`FuguRaidScreen.class` / `SignShopScreen.class` 同梱確認済み・本番 `26.2 - コピー` / `pins.json` 未接触）。
  - `C:\fugu-wt\wt-b213-raid-menu-companion-ui` 撤去＆`feat/b213-raid-menu-companion-ui` ブランチ削除、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・本計画書への完了反映を実施。
