# 指揮官 現行リポジトリ分析・設計メモ v2（2026-12-19 深夜）

- 作成: 2026-12-19 23:54 JST
- 作成者: 指揮官セッション（DeepSeek V4.1 Flash 1214）
- 基準: `main` `f274934c`（B-292 統合記録コミット後・作業ツリー clean）
- 位置づけ: **ユーザーの具体的な機能指示を受領する前の現行把握メモ**。機能実装の設計契約ではない。タスク受領後に `docs/batches/B-xxx-*.md` 計画書と設計メモを作成し、計画書パスを提出して最終監査官の検査を経てから実装に入る。
- 前回メモ（履歴）: [2026-12-19-commander-repo-analysis-design-memo.md](2026-12-19-commander-repo-analysis-design-memo.md)（基準 `b48249ba`・55 モジュール時点） / [2026-12-19-commander-project-analysis.md](2026-12-19-commander-project-analysis.md) / [2026-12-19-commander-session-analysis.md](2026-12-19-commander-session-analysis.md)

---

## 1. 結論（要約）

1. **Fugu Platform** は Minecraft Java 26.2 / Paper 26.2-87 ＋ 必須 Fugu Companion（Fabric 26.2 Mod）の Gradle モノレポ。`settings.gradle.kts` の include は **57 モジュール**（前回メモの 55 から `fugu-blocks` / `fugu-chat-ai` 等を含む現行値。AGENTS.md の「44 モジュール」表記は旧値）。
2. `main` は 23:53 JST 時点で **clean**。直近の統合は **B-292（手持ちチケット開封：チェスト UI 廃止・浮遊 3D アイテム＋レベル溜め＋チャット下部ボタン）** `875fbab2` → 記録 `f274934c`。その前が B-282（サーバー運営 Web コンソール Phase 1）`d32da477` → 記録 `0ccb4d27`、B-291 `a25cf793`。
3. **他セッション 10 レーンが並列稼働中**（B-293 運営コンソール指標・B-287 チュートリアル・B-286 β ステージング・B-277 Companion インストーラ・B-271 P0 原本保全・B-243a KantaLab・B-257 レイド境界保護・B-268e blockgen・B-221-g2b pins・B-269 Fugu ページ）。着手タスクがこれらの担当モジュールと重複する場合は事前確認が必要。実装着手時は **worktree 隔離＋`fugu-coord.ps1 lane-register`** が必須。
4. **指揮官編成の運用**: 指揮官（本セッション）は設計判断・分解・割当・進捗・受入判断に専念。実装は `opencode-go/muse-ember-1.1#max`（`ember-max`）へ並列委譲。独立パトロールは `ember-patrol` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1 を対象単位で並列稼働。実装担当に自己検証させない。計画書パス提出→最終監査官検査→実装の順を守る。
5. **保護ルール（絶対厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit 設定はその会話の明示 OK なしに触らない。本番プレイヤー DB / `playerdata` / `bags.yml` をコピー・上書き・移行しない。`secrets/`・`*.secret`・API キー・webhook URL・`ai-worker/` は画面/ログ出力・git コミット禁止。人 OP 名 5 名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）をテストに使わない。ボットは `fugubot1`〜`fugubot3` のみ。

---

## 2. リポジトリ構成（現行コード確認）

### 2.1 モジュール群（`settings.gradle.kts`・57）

| 区分 | 主なモジュール |
|---|---|
| Core / 基盤 | `fugu-contracts`, `fugu-core-api`, `fugu-core-paper`, `fugu-core-plugin`, `fugu-controller`, `fugu-identity-registry`, `fugu-audit-sink`, `fugu-preflight` |
| Companion / Media | `fugu-companion-bridge`, `fugu-companion-client`（純 Java 契約・UI モデル）, `fugu-companion-fabric`（Fabric Mod 本体）, `fugu-media-gateway`, `fugu-media-bridge` |
| 経済・店舗・取引 | `fugu-vault-bridge`, `fugu-rewards-bridge`, `fugu-jobs-bridge`, `fugu-villager-bridge`, `fugu-sign-shop`, `fugu-trade`, `fugu-auction`, `fugu-market`, `fugu-gacha`, `fugu-holdings`, `fugu-minion-bridge`, `fugu-bags` |
| 経済 AI Proposal | `fugu-proposal-contract`, `fugu-economy-proposal-worker`, `fugu-proposal-bridge` |
| 戦闘・RPG・UX | `fugu-combat`, `fugu-raid`, `fugu-rpg`, `fugu-mob-bridge`, `fugu-enchant-bridge`, `fugu-player-ux`, `fugu-command-hub`, `fugu-crafting`, `fugu-potions`, `fugu-discord-hub`, `fugu-soundboard`, `fugu-chat-ai` |
| コンテンツ | `fugu-lounge`, `fugu-fishing`, `fugu-fishing-core`, `fugu-cooking`, `fugu-life-core`, `fugu-life`, `fugu-jukebox-core`, `fugu-jukebox`, `fugu-map-core`, `fugu-map`, `fugu-map-gateway`, `fugu-tv-core`, `fugu-tv`, `fugu-blockgen-worker`, `fugu-blocks`, `fugu-test-harness`, `fugu-qol` |

### 2.2 主要ディレクトリ

- `docs/batches/` — 作業計画書（実装前に必ず作成・必須セクション: 状態 / ゴール・非ゴール / ロックした判断 / 手順・レーン分割 / 完了条件 / 実装チャットへの依頼文）。作業ブランチでは計画書と `docs/audits/` のみ更新し、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は merge 統合時に更新。
- `docs/audits/` — 設計メモ（`*-design.md`）、検証記録（`*-verification.md`）、パトロール記録、Visual QA、証跡フォルダ（スクリーンショット・ログ）。今回の分析メモもここ。
- `docs/ops/` — 運用 docs（`SERVER-CONSOLE.md`, `LIVE-TEST.md`, `PARALLEL-SESSIONS.md`, `VISUAL-CHECKS.md` 等）。
- `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` — ゲーム内 UI / Companion 画面 / チェスト GUI の正本（`/menu` 準拠・非ネオン・`McUiPalette` / `McGuiChrome`）。
- `distribution/` — `live-test.ps1`（2-Bot ライブ）、`real-client-test.ps1`（実クライアント OpenGL）、`fugu-coord.ps1`（並列調整台帳）、`stage-prod-26.2.ps1` / `rollback-26.2.ps1`、`server-console/`（B-282）、`scripts/start-server-console.ps1` 他。

### 2.3 直近の大きな設計パターン

- **Companion UI**: 案 C 石造り＋木目・非ネオン。`McUiPalette` / `McGuiChrome` 使用、専用画面は `442×256` 2 ペイン＋`← メニュー` 帰還が定番。
- **通信契約**: 純 Java `fugu-companion-client` にフレーム codec（magic + version + big-endian）。サーバーと `fugu-companion-fabric` が同一フレームを共有。`fugu-companion-bridge` version 1・hello `0.1.0` は不変。
- **データ保全**: Core の SQLite WAL / 冪等キー / outbox（`PENDING_SEND→IN_FLIGHT→CONFIRMED` / `UNKNOWN_PENDING` 再照会）、SINK/SOURCE 分離、Fail-Closed、所有確認、write-ahead＋読戻しが定着。
- **B-282 運営 Web コンソール**: `distribution/server-console/`（Node.js 24・標準モジュールのみ・外部依存 0）。`slot-2`/`slot-3` 限定・`127.0.0.1:8899`・起動時トークン→Cookie・Host/Origin/CSRF・CSP・秘密マスク・監査 JSONL・許可 8 アクション。Phase 2（AI 提案＋承認）・Phase 3（プレイヤー復旧）は別バッチ未着手。進行中レーン `feat/b293-server-console-metrics` あり。
- **B-292 ガチャ開封演出**: チェスト GUI を廃止し、浮遊 3D `ItemDisplay`＋大きな文字の 3 段階開示（アイテム→エンチャント→レベル溜め→結果）＋チャット下部クリックボタン（`/gacha accept` / `/gacha reroll`）。抽選確率・価格・天井・景品・台帳・再抽選料金・`/gacha resume` 契約は不変。残課題・未検証は検証記録参照。

### 2.4 直近の完了ライン（`main` 統合済み・本番未配備）

- **B-292** 手持ちチケット開封のチェスト UI 廃止・浮遊 3D アイテム＋下部ボタン化（`875fbab2` / `f274934c`）
- **B-282** サーバー運営 Web コンソール Phase 1（`d32da477` / `0ccb4d27`）: 250 tests PASS、パトロール 4 体 P0/P1=0、Visual QA PASS、実機 `slot-2`/`slot-3` 確認・スクショ 14 枚
- **B-291** 手持ちチケット開封の大きな文字 3 段階開示リニューアル（`a25cf793`）
- **B-290** 3 リール演出強化（`948eb93f`）
- **B-288** チャット複数行入力（Shift+Enter）＋Ctrl+V 画像貼り付け・U キー廃止（`156351f9`）
- **B-289** スロット告知の最低倍率フィルタ（`d6960aa3`）
- **B-285** Discord ホワイトリスト自動追加＋送出ゲート・DiscordSRV 設定スクリプト厳格化（`4c4af8f1`）
- **B-283** ボス×生活職 Wave C（達人マスタリー・週次巨匠試練・達人図鑑）（`a7f27ffe`）
- **B-284** 生活職メイン/サブ格差（`48b6be7f`）
- **B-280** Fugu TV Wave 3 実 YouTube 再生（`fc3bfb9b`）
- **B-279** ガチャ周り改修 Fix-5 監査対応（`fe6ff328`）
- 以降は `docs/NEXT-CONTEXT.md` / `docs/STATUS.md` を正本とする。

### 2.5 未着手・残課題・進行中（把握事項）

- **進行中レーン（23:53 JST 時点の `fugu-coord.ps1 status`）**:
  - `feat/b293-server-console-metrics` — 運営コンソールのメトリクス拡張（`distribution`, `docs`）。`slot-2` を 00:13:39 まで予約済み。`gui-client` も `b243a-showcase` が 00:13:39 まで使用中。
  - `feat/b287-tutorial-guide` — チュートリアルガイド（ほぼ全モジュール横断・`distribution`, `docs`）
  - `feat/b286-beta-staging` — β ステージング（`distribution`, `docs`, `fugu-sign-shop`）
  - `feat/b277-companion-installer` — Companion インストーラ（`fugu-companion-*`, `distribution`, `docs`）
  - `feat/b271-p0-data-preservation` — じならし監査 P0 8 件の原本保全（`fugu-bags`, `fugu-cooking`, `fugu-potions`, `fugu-rpg`, `fugu-raid`, `fugu-player-ux`, `docs`）
  - `feat/b243a-kantalab-showcase` — KantaLab ショーケース（`fugu-companion-fabric`, `docs`, `distribution`）
  - `feat/b257-raid-boundary-protection` — レイド境界保護（多数モジュール）
  - `feat/b268e-blockgen-effort-split` — blockgen 効率分割（`fugu-contracts`, `fugu-blockgen-worker`, `fugu-blocks`, `docs`）
  - `feat/b221-g2b-pins` — pins 関連（[STALE]）
  - `feat/b269-fugu-page-current` — Fugu ページ（`docs`）
- **じならし監査 P0 8 件**（LB01 バッグ原本 / LCO01 料理 DB 救済記録 / LP10 進捗・炉の正本 / CB05 戦闘プロフィール / CB101 RPG 成長記録 3 表 / CB210 レイド戦績 / UX04 死亡保管台帳 / PET04 ペット台帳）は B-271 レーンが対応中。重複着手前に要調整。
- **B-282 Phase 2（AI 提案＋承認）・Phase 3（プレイヤー復旧）** は未着手。
- **B-245b Wave 2 SPI 接続の残候補**（FuguCooking / FuguPotions / FuguCrafting / `/forge` / FuguBlocks / FuguMap 等）、**B-233 Block Studio** 残波、**B-222 マスター欠陥台帳**（B-092 本番配備前の必須ゲート）等は `docs/NEXT-CONTEXT.md` 参照。

---

## 3. 環境・コマンド・品質ゲート

- JDK: `C:\fugu-work\tools\jdk-25` / Gradle home: `C:\gradle-home-fugu`。ビルドは worktree ごとに `%LOCALAPPDATA%\Temp\fugu-build\<slug>-<hash8>` へ自動分離。
- ビルド: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat <タスク> --no-daemon`
- 検証スロット（`fugu-coord.ps1 reserve` 経由で予約）:
  - `slot-1`: `C:\Users\12100f\Desktop\26.2`（1123 / RCON 25575 / 8165-8167・priority=9、人間確認用に温存）
  - `slot-2`: `%LOCALAPPDATA%\fugu-verify\slot-2`（1124 / 25576 / 8265-8267・priority=1、AI 第 1 候補）
  - `slot-3`: `%LOCALAPPDATA%\fugu-verify\slot-3`（1125 / 25577 / 8365-8367・priority=2）
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー`（25565）— 保護対象
- 既知の環境依存テスト 2 件（落ちても既知扱い）: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`
- 品質ゲート: 触ったモジュールの単体テスト全実行 → 独立パトロール合格（P0/P1=0）→ 可能ならライブテスト 2 回連続 PASS・実クライアント検証 2 回連続 PASS（`fuguErrors=0`・Companion ゲート検証・SA 復元）。**ゲーム内検証はスクリーンショット等の証拠付きのみ「検証済み」**、証拠なしは未検証と明記。完了報告前にビルドと単体テスト一式を実行し結果をファイルに残す。
- 並列ルール: 開始時 `fugu-coord.ps1 status` と `check-main-clean` を確認。他セッション稼働中または main 未コミット時は worktree 隔離＋`lane-register`。merge は `acquire -Owner <id> -Resources merge -Wait` → `check-main-clean` → 1 本ずつ統合 → `release` → `lane-done`。本セッションの分析メモ記録時も merge リースで安全に 1 コミットした。

---

## 4. 追加タスク受領時の指揮官手順（チェックリスト）

1. 指示内容を現行コード・`docs/NEXT-CONTEXT.md`・`docs/STATUS.md`・稼働レーンと照合し、曖昧点・数値・見た目の仕様は **質問ツール**でユーザーに確認（勝手に決めない）。
2. 対象バッチ ID を既存の最大番号（現時点 B-293 が進行中）と重複しないよう確認し、`docs/batches/B-xxx-*.md` 計画書と `docs/audits/2026-12-19-B-xxx-*-design.md` 設計メモを作成。
3. **計画書パスを提出し、最終監査官の検査を受ける**（前例: `docs/audits/2026-12-19-B-282-plan-audit.md` の GO 判定）。
4. 実装は `ember-max` サブエージェントへファイル非重複の並列タスクとして委譲。計画書・設計メモのパスと対象ファイル境界を明示。
5. 実装完了後、変更ファイルと関連設計書の該当節に限定した独立パトロールを `ember-patrol` ×3 ＋ Savant ×1 で並列実行。実装担当に自己検証させない。
6. 検証（単体・ライブ・実クライアント・Visual QA）の証拠を `docs/audits/` に保存。指摘を修正したら差分再パトロール。
7. 合格後に merge リース経由で `main` へ統合し、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を更新（merge 統合時のみ）。計画書を CLOSED 化。
