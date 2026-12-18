# 指揮官プロジェクト分析メモ（2026-12-18）

- 作成: 2026-12-18 23:45 JST 頃（指揮官セッション）
- 対象: リポジトリ全体の現状把握（`C:\Users\12100f\Desktop\じさく`、branch `main`）
- 読み込んだ正本: `AGENTS.md` / `docs/NEXT-CONTEXT.md` / `docs/STATUS.md` 冒頭 / `settings.gradle.kts` / `fugu-coord.ps1 status` / `docs/batches/README.md` / 未追跡のレイド関連分析・計画書 7 件
- 注意: このファイルは指揮官の分析記録であり、実装計画書（`docs/batches/`）ではない。実装着手時は対象バッチ計画書を正とする。

---

## 1. プロジェクト概要

- **Fugu Platform**: Minecraft 26.2 Paper サーバー向けプラグイン群 ＋ Fabric 26.2 Companion MOD。
- `settings.gradle.kts` のモジュール数は **53**（`fugu-contracts` 〜 `fugu-life`）。
- **Companion MOD 必須運用**: `companion-required: true` が既定。非 MOD クライアントは configuration フェーズで切断。`live-test.ps1` のみ検証時に一時 `false` 退避し SHA-256 復元。
- 実行環境:
  - JDK: `C:\fugu-work\tools\jdk-25` / Gradle home: `C:\gradle-home-fugu`
  - ビルドは `.\gradlew.bat <task> --no-daemon`。出力は `%LOCALAPPDATA%\Temp\fugu-build\<slug>-<hash8>` に自動分離。
  - 検証スロット: `slot-1` (`C:\Users\12100f\Desktop\26.2`, 1123/25575, prio 9) / `slot-2` (`%LOCALAPPDATA%\fugu-verify\slot-2`, 1124/25576, prio 1) / `slot-3` (1125/25577, prio 2)。
  - 本番: `C:\Users\12100f\Desktop\26.2 - コピー`（**その会話で明示 OK があるまで不可触**）。

### 主要モジュール分類（概観）

- 基盤: `fugu-contracts` / `fugu-core-api` / `fugu-core-paper` / `fugu-core-plugin` / `fugu-controller` / `fugu-identity-registry` / `fugu-audit-sink` / `fugu-preflight` / `fugu-test-harness`
- Companion: `fugu-companion-bridge` / `fugu-companion-client` / `fugu-companion-fabric`
- 経済・商店: `fugu-vault-bridge` / `fugu-rewards-bridge` / `fugu-bags` / `fugu-command-hub` / `fugu-trade` / `fugu-auction` / `fugu-holdings` / `fugu-sign-shop` / `fugu-villager-bridge` / `fugu-market` / `fugu-player-ux`
- 戦闘・RPG: `fugu-combat` / `fugu-rpg` / `fugu-mob-bridge` / `fugu-enchant-bridge` / `fugu-crafting` / `fugu-gacha` / `fugu-potions` / `fugu-minion-bridge`
- レイド: `fugu-raid`（本メモ §4）
- ライフ・アクティビティ: `fugu-life` / `fugu-life-core` / `fugu-fishing` / `fugu-fishing-core` / `fugu-cooking` / `fugu-lounge` / `fugu-jukebox` / `fugu-jukebox-core` / `fugu-tv-core` / `fugu-soundboard`
- メディア・地図・ワーカー: `fugu-media-gateway` / `fugu-media-bridge` / `fugu-map-core` / `fugu-map` / `fugu-map-gateway` / `fugu-blockgen-worker` / `fugu-economy-proposal-worker` / `fugu-proposal-*`
- その他: `fugu-discord-hub` / `fugu-jobs-bridge`

---

## 2. 現行 `main` の状態（2026-12-18 23:43 JST 時点）

- `HEAD`: **`a10a0302`** `docs(B-245b): Fugu Life Wave 2 Slice 1 の完了・検証結果を STATUS/NEXT-CONTEXT へ記録`（branch `main`）
- 直近の main 統合済み完了ライン:
  - **B-245b Slice 1** (`b6a4782b`): 採掘実 XP・依頼進捗・報酬受取・ルーン XP 還元・BulkMiningGuard。4 モジュール 881 テスト PASS・独立パトロール 4 班 `P0=0/P1=0`・`slot-3` ライブ 2 連続 PASS。
  - **B-256** (`0e512613`): Paper JVM 4GB/G1GC 単一ソース化・Cloudflare メディア経路 `media.knt5.com` 運用整備。
  - **B-253** (`b9fe93ad`): ごはん食材 48 種・新作物 6 種・RP190 モデル。
  - **B-254** (`f3785ee5`): ネットワーク安定化ツールキット・NIC 省電力監査/復元（PC 側適用済み）。
  - **B-245c** (`e1bd0538`) / 補遺 (`4b45b5f1`): Fugu Life Wave 3 専用 UI・HUD・FLV1 描画・実機ギャラリー。
  - 以前: B-238, B-248, B-209, B-242 全 Wave, B-249 全 6 職モーション, B-250/B-252, B-235, B-185/B-240/B-246/B-247, B-241, B-222, B-219 等。
  - 未マージとして言及されているブランチ: `feat/b251-boss-life-circulation` / `feat/b243-legacy-plugins`（B-230/B-258 の非ゴール）。

### 並列セッション・調整台帳

- `check-main-clean`: `clean=false dirtyCount=7`。**tracked 変更はなく、未追跡ドキュメント 7 件のみ**（§3）。
- 稼働レーン 13 件（STALE 多数）:
  - `ses-b210-lounge-world-roulette`, `ses-b215-tab-overhaul-pay`, `ses-b243-legacy-plugins`, `ses-b234b-fugu-tv-paper`, `ses-b233b-fugu-blocks-paper`, `ses_d8acd329...`(b251), `ses-b249h-kantalab-mocap-reel`, `ses-b242j-map-ui-final-polish`, `ses-b221-g2b`, `ses_d97ed0d3...`(b255-fish-67-species), `ses_d76bd375...`(b239-navigation-wave-d), `ses_d76b1186...`(b215r-tab-reintegration), `ses_d920bc79...`(b245b-life-slice2a)
- スロット: `slot-3` 使用中（b239 レーン、期限 00:14）、`slot-2`/`slot-1` 空き。`merge` / `gui-client` / `media-gw` は空き。
- 警告: レーン競合通知 15 件（既存レーン間のもの）。
- **レイド関連（`fugu-raid`）を担当するレーンは現状なし**。ただし B-257 対象の `fugu-combat` / `fugu-command-hub` / `fugu-companion-*` / `distribution` 等は他レーンと重なり得るため、着手時に `status` 再確認と競合確認が必要。
- main 未追跡の計画書は「基準 main `47fdde5a`」と記載されているが、現在の main は `a10a0302`。**着手時に最新 main へ再基準化・整合確認が必要**。
- 既存 worktree `C:/Users/12100f/.local/share/opencode/worktree/779a04/wt-b230-raid-hardening` が detached HEAD `406f80f9` で存在（中身は未追跡のレイド計画 5 件のみ、実装コミット・変更なし、レーン未登録）。再利用するか新規 worktree を作るかは着手時に判断。

---

## 3. 未コミットドキュメント 7 件の位置づけ（本日 22:32〜23:12 作成）

| ファイル | 役割 | 状態/備考 |
|---|---|---|
| `docs/audits/2026-12-18-raid-deep-analysis.md` (69.9KB) | `fugu-raid` 全域の深掘り分析レポート（結論サマリ・現行仕様・テスト現状・欠陥・要確認事項） | 分析資料 |
| `docs/audits/2026-12-18-raid-pvpve-redesign.md` (17.9KB) | レイド再構築 設計メモ（PVE/PVPVE マッチング・ネームタグ非表示・UI・要ユーザー確認数値） | 設計メモ。ユーザー確定仕様を反映 |
| `docs/audits/2026-12-18-raid-deep-analysis-gradle-test.log` (49KB) | 深掘り時の既存テスト実行ログ | 証跡 |
| `docs/audits/2026-12-18-B-215-merge-conflict-analysis.md` (13.6KB) | B-215（タブ再統合・`/pay`）実行 main 衝突・競合分析 | 参考資料 |
| `docs/batches/B-230-RAID-HARDENING-AND-CORE-BUGFIXES.md` (23.7KB) | **B-230 計画書**: `fugu-raid` 土台修復（B-222 Group7 12 件＋新規重大バグ＋経済保全＋テスト穴 8 件＋`b149` 追随） | 状態 `計画`。承認前は着手しない |
| `docs/batches/B-257-RAID-BOUNDARY-PROTECTION-CROSS-MODULE.md` (9.9KB) | **B-257 計画書**: レイド横断の保護・隔離欠陥 17 件修復（他モジュール群） | 状態 `計画`。B-230 と並行可（モジュール非重複） |
| `docs/batches/B-258-RAID-PVPVE-PVE-MATCHMAKING-NAMETAG.md` (17.2KB) | **B-258 計画書**: 新モード（ソロ PVPVE マッチング／パーティ PVE 個室／ネームタグ非表示） | 状態 `計画`。B-230・B-257 完了後に着手 |

計画書 3 本はいずれも **最終監査官 Dot 監査提出対象** と明記。ユーザー指示では「実装前に計画書のパス提出を必ず行う」とあるため、着手前に `jisaku-dot-audit` スキル経由で計画書パスを提出し、監査結果を確認する。

---

## 4. レイド計画 3 本の関係と要約

```
B-230 (fugu-raid 土台修復)
   ├─ 並行可: B-257 (他モジュール横断 保護・隔離 17 件)
   └─ 完了後: B-258 (新モード: ソロPVPVE / パーティPVE / ネームタグ非表示)
```

### B-230 の要旨
- 対象: `fugu-raid` 本体 ＋ `distribution/live-test/scenarios/b149-raid-reborn.mjs` ＋ `docs/audits/` 記録。
- 内容:
  - B-222 Group7 既知欠陥 12 件（`D026`, `D027`, `D186`〜`D193`, `D266`, `D267`）を全件修復。
  - 2026-12-18 深掘りの重大バグ: 主抽出 EXIT セーフゾーン問題・防衛ウェーブ毎回発動・ボスへの一方的攻撃防止・T4 テンプレ混入・モブ上限公平配分・ボス技修正・座標/設定修正。
  - 経済・精算・復旧: 通貨スケール統一（canonical 100 minor/coin）、決済中 `/raid leave`、オフライン 50% 保持、`outcomeUnknown` 恒久保留解消、Storage 破損局所化、パーティ決済中の脱退/キック、再 join、一時保管封印書、郵便エラー分類、クラッシュ窓。
  - テスト穴 8 件＋回帰テスト追加、`b149-raid-reborn.mjs` の `/menu` 位置追随。
- ロック判断: Tier 数値・確定数値・プロトコル（`FRH1`/`FRU1`/`FRA1` v1）・既存 PDC/アイテム ID 不変。数値バランス変更なし。検証は予約キュー経由、ゲーム内主張はスクショ証拠必須。
- レーン案 L1〜L8（L1 地上保護、L2 入場/返金、L3 換金 WAL、L4 ボス/遭遇、L5 生成/設定/座標、L6 ラン中核/配線、L7 復旧/精算/ストア、L8 検証シナリオ）。`RaidRunService`・`FuguRaidPlugin`・`RaidConfig` を共有するレーンは同時編集しない（L6 が統合）。
- 完了条件: 全件修復、`:fugu-raid:test --rerun-tasks --no-daemon` PASS、`compileClientBotJava` 等、ライブ `b149-raid-reborn`/`b173-raid-abyss-events` 各 2 連続 PASS、実クライアント `raid-reborn`/`raid-menu-ui` 回帰 2 連続 PASS＋スクショ保存、独立パトロール 4 体 `P0=0/P1=0`、監査記録と CLOSED 化、本番等未接触。

### B-257 の要旨
- 対象: `fugu-command-hub`, `fugu-player-ux`, `fugu-fishing`, `fugu-trade`, `fugu-auction`, `fugu-bags`, `fugu-combat`, `fugu-rpg`, `fugu-mob-bridge`, `fugu-potions`, `fugu-crafting`, `distribution/live-test/scenarios`（新規検証）。
- 内容: レイド境界の保護・隔離・移転・テレポート漏れ 17 件（`B222-D149` 等）。fail-closed、既存 API/PDC/コマンド非破壊、数値・報酬変更なし。
- レーンはモジュール単位 L1〜L8。完了条件は変更全モジュールのテスト PASS、新規 `raid-boundary-guards` ライブ 2 連続 PASS＋既存レイド回帰、独立パトロール 4 班、`docs/audits/` 記録と CLOSED 化。

### B-258 の要旨
- 対象: `fugu-raid` / `fugu-command-hub` / `fugu-companion-client` / `fugu-companion-fabric` / `distribution`。
- ユーザー確定仕様: ソロ PVPVE（Tier 別、2〜6 人・最低 2 人、FIFO、60 秒未満自動キャンセル課金なし、安全地帯 PvP 無効・それ以外自由 PvP、死亡で loot ロスト・移転なし、戦利品 +30%、人数スケール 6 人まで、主抽出中 EXIT 保護解除、ダウン 15 秒・誰でも救助可）、パーティ PVE 個室（2〜4 人、全員オンライン/Ready、リーダー開始、外部参加不可、PvP 無効、現行数値、主抽出中は EXIT モブ保護のみ解除）、レイド内全員ネームタグ非表示、UI/コマンド/プロトコル後方互換更新、ホーム即ソロ T1 課金廃止。
- 完了条件: 単体・`compileClientBotJava`、新規ライブ＋既存回帰 2 連続 PASS、実クライアント＋スクショ＋Visual QA、独立パトロール 4 体、CLOSED 化。

---

## 5. `fugu-raid` 現行コードの概況

- `settings.gradle.kts` に含まれる独立モジュール。`fugu-raid/build.gradle.kts` は `java-library`、version `0.1.0-RAID`、JAR 名 `FuguRaid-0.1.0-RAID.jar`。
- main Java **105 本** / test Java **61 本**、リソースは `plugin.yml` と `config.yml`。
- `plugin.yml`: `name: FuguRaid`, main `dev.fugu.raid.FuguRaidPlugin`, `api-version: 1.21`, softdepend `[FuguCore, FuguBags, FuguAuction, FuguPlayerUx, FuguCombat, FuguPotions, FuguGacha, FuguCrafting, FuguVillagerBridge, BetterModel]`, コマンド `/raid`、権限 `fugu.raid.use`（default true）/ `fugu.raid.admin`（default op）。
- `config.yml` 主要値: `world: fugu_raid`、layout 3×4×3 フロア、`duration-seconds: 1200`、`extract-seconds: 5`、`primary-extract-seconds: 15`、`secondary-extract-seconds: 8`、`extract-radius: 3.0`、`timeout-keep-ratio: 0.5`、entry `charge-enabled/cooldown-enabled: true`、`currency-scale: 2`、`mobs.max-per-floor: 12`、boss telegraph tier1〜4。
- B-230 の対象として計画書が挙げるクラスはすべて現存: `RaidRunService`, `RaidRunSession`, `RaidRunState`, `RaidEntryBillingService`, `RaidArtifactExchangeService`, `RaidBossService`, `RaidEncounterService`, `RaidRoomCatalog`, `RaidLayoutGenerator`, `RaidModuleSynthesizer`, `RaidCoordinates`, `RaidConfig`, `RaidDownedService`, `RaidGimmickService`, `RaidCompanionBridge`, `RaidCommand`, `RaidLobbyGui`, `RaidHubPanelProvider`, `RaidExtractionTracker`, `RaidProtectionListener`, `RaidRecoveryReconciler`, `RaidRecoveryStore`, `RaidMailboxFallback`, `RaidStatsStore`, `FuguRaidPlugin` 等。
- その他の主要クラス群: セッション/ライフサイクル（`RaidBuildLifecycle`, `RaidBuildPlan`, `RaidBuildState`, `RaidBuildGuardListener`, `RaidSessionGuardListener`）、ボス（`RaidBossArchetype`, `RaidBossTelegraphMath`, `RaidBossFx`, `RaidBossSpawn`）、モブ（`RaidMobArchetype`, `RaidMobRole`, `RaidMobService`, `RaidMobSpec`）、戦利品（`RaidArtifactCatalog`, `RaidLootSettlement`, `RaidLootTag`, `RaidLootTier`, `RaidTreasureGenerator`, `RaidWave4LootPopulator`, `RaidSealedTomeItems`, `RaidTacticalItems`）、抽出（`RaidExtractionTracker`, `RaidExtractPoint`）、UI（`RaidLobbyGui*`, `RaidStatsGui*`, `RaidPeddlerGui*`, `RaidItemShowcaseGui*`, `RaidHudBridge`, `RaidHudWireCodec`, `RaidUiWireCodec`, `RaidMapEventProvider`）、生成（`RaidLayout*`, `RaidRoom*`, `RaidCell`, `RaidDecorPlan`, `RaidDecorDisplayService`, `RaidBlockBatcher`, `PaperRaidBlockApplier`, `RaidLiftService`, `RaidElevatorGraph`）等。
- 既存テスト 61 本には `RaidExtractionDefenseTest`, `RaidExtractionTrackerTest`, `RaidEntryBillingTest`, `RaidRecoveryStoreTest`, `RaidRecoveryReconcilerTest`, `RaidMailboxFallbackTest`, `RaidStatsStoreTest`, `RaidBossServiceTest`, `RaidBossArenaTest`, `RaidConfigTest`, `RaidDifficultyMathTest`, `RaidCompanionBridgeTest`, `RaidHubPanelProviderTest`, `RaidLobbyGuiTest` 相当（`RaidPartyAndLobbyGuiTest`）等が存在。B-222 深掘りログは `2026-12-18-raid-deep-analysis-gradle-test.log`。
- 既存ライブシナリオ: `b149-raid-reborn.mjs` (37.8KB), `b173-raid-abyss-events.mjs` (33.0KB), `b159-raid-decor-tour.mjs`, `hunt-*`, `raidmap-*` 等。B-257 の `raid-boundary-guards`、B-258 の `b258-raid-pvpve-pve-matchmaking` は未作成。
- 未コミットの深掘り分析には現行 `fugu-raid` の仕様詳細（Tier 表・部屋・ボス・変異・報酬・UI・テスト現状・既知欠陥）が記録済み。実装着手時は対象レーンごとに必要節を参照する。

---

## 6. 指揮・品質ゲート手順（ユーザー編成準拠）

1. **指揮官（本セッション）**: 設計判断・タスク分解・担当割当・進捗管理・最終受入判断。自分では実装しない。
2. **計画書先行**: 実装・改修前に `docs/batches/` へ計画書。**実装前に計画書のパスを最終監査官 Dot へ提出**（`jisaku-dot-audit` スキル）。承認前は着手しない。
3. **爆速実装係**: `ember-max`（`meta/muse-ember-1.1#max`）にレーン単位で並列委譲。**ファイル非重複**。実装担当に自己検証させない。
4. **独立パトロール**: `ember-patrol`（Muse Ember 1.1 max）×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1 の異種混成 4 体並列。**対象バッチ／モジュール／観点単位に分割**し、1 体にリポジトリ全体や複数バッチをまとめて任せない。Read-Only・新規セッション。指摘はファイルへ記録し、修正後は該当単体再実行＋再パトロールで `P0=0/P1=0` を確認。
5. **証拠規律**: 設計メモ・実装・検証結果・パトロール指摘は必ずファイル化。ゲーム内検証はスクリーンショット等を検証結果と同じ場所へ保存し、対応づけ。証拠のない主張は「未検証」。
6. **完了前**: ビルドと既存単体テスト一式を実行し結果をファイルに残す。落ちたまま完了報告しない。対象モジュールの単体テストは `--rerun-tasks --no-daemon`。ライブ 2 回連続 PASS、実クライアント 2 回連続 PASS、独立 Visual QA、独立パトロール `P0=0/P1=0`、`docs/audits/` 記録、計画書 CLOSED 化。
7. **並列運用**: 専用 worktree 隔離＋`fugu-coord.ps1 lane-register`。検証は `reserve` 経由（slot-2/slot-3 優先）。統合は `acquire -Resources merge -Wait`＋`check-main-clean` で 1 本ずつ。作業ブランチでは `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 編集禁止（計画書と `docs/audits/` のみ）。
8. **保護**: 本番 `26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、本番プレイヤーデータ・`bags.yml`、OP 名 5 名、ボット名は `fugubot1`〜`fugubot3` のみ。`offline-mode` は `127.0.0.1` 限定。UAC は事前確認。
9. **迷い**: 仕様確認は `question` ツールでユーザーへ（スマホ回答可）。品質低下時は `HANDOFF.md`。

---

## 7. リスク・要確認・次の一手

- **計画書の基準 main ずれ**: 未追跡計画書は基準 `47fdde5a` だが現行 main は `a10a0302`。着手時に最新 main へ再基準化し、B-245b/B-256/B-253/B-254 等の変更（`fugu-command-hub`・`fugu-companion-*`・`distribution` 等を含む）との整合を確認する。
- **main 未追跡 7 件の扱い**: 勝手にコミット・削除しない。実装開始時は専用 worktree に必要な計画書・分析書を引き継ぐ。
- **他レーンとのモジュール競合**: B-257 は `fugu-combat` / `fugu-command-hub` / `fugu-companion-*` / `distribution` 等で他レーンと重なり得る。着手時に `fugu-coord status` を再確認し、必要なら競合モジュールのレーン分離・待機・リース調整を行う。
- **既存 `wt-b230-raid-hardening` worktree**: detached HEAD 406f80f9、未追跡計画 5 件のみ、レーン未登録。再利用または新規 worktree 作成は着手時に判断（再利用時も計画書の最新 main 反映を確認）。
- **Dot 監査提出**: 対象計画書パスを確定し、`jisaku-dot-audit` で提出・結果確認後に実装開始。
- **未マージブランチ** `feat/b251-boss-life-circulation` / `feat/b243-legacy-plugins` は B-230/B-258 の非ゴールとして混入させない。

### ユーザー指示を受けた後の想定フロー
1. 対象バッチ計画書を Dot 監査へ提出し、結果をファイル記録。
2. 専用 worktree 作成・ブランチ・`lane-register`（対象モジュール・バッチ ID 明記）。計画書の基準 main を最新化。
3. レーン分割（ファイル非重複）→ `ember-max` へ並列実装委譲。
4. 実装完了ごとに変化を集約し、独立パトロール 4 体（観点・モジュール分割）を並列実行。指摘記録→修正→再パトロール。
5. 単体テスト一式（`--rerun-tasks --no-daemon`）・ライブ 2 回連続・実クライアント 2 回連続＋スクショ証拠・独立 Visual QA。
6. 完了条件チェック→計画書 CLOSED 化→`docs/audits/` 記録→ merge リース経由で `main` 統合（あるいはユーザー指示に従う）。
7. 結果をファイルに残し、チャットは要約のみ報告。
