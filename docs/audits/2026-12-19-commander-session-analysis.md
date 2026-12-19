# 指揮官 セッション開始時分析メモ（2026-12-19 16:58 JST）

- 作成: 2026-12-19 16:58 JST（指揮官: DeepSeek V4.1 Flash 1214）
- 再確認: 2026-12-19 17:14 JST（新セッション開始時スナップショットを §8 に追記。`main` HEAD・モジュール数・レーン・スロット・未コミットは §8 が最新）
- 種別: プロジェクト分析・現状スナップショット（**機能実装の設計契約ではない**。具体的なタスク指示を受領したら、別途 `docs/audits/YYYY-MM-DD-B-xxx-design.md` と `docs/batches/B-xxx-*.md` を作成し、計画書パスを提出してから実装に入る）
- 基準: `main` `6509c10b`（`C:\Users\12100f\Desktop\じさく`）
- 読了正本: `AGENTS.md` / `docs/NEXT-CONTEXT.md` / `docs/STATUS.md` 冒頭 / `docs/batches/README.md` / `settings.gradle.kts` / `B-284` 計画書 / `fugu-coord.ps1 status` / `git status` / `git log` / `git worktree list`

---

## 1. 結論（要約）

1. **Fugu Platform** は Minecraft Java 26.2 / Paper 26.2-87 ＋ 必須 **Fugu Companion**（Fabric 26.2 Mod）の大規模モノレポ。`settings.gradle.kts` の `include(...)` は **55 モジュール**（`fugu-contracts` 〜 `fugu-blocks`）。`AGENTS.md` 等の「44」表記は旧値。
2. 現在の `main` は **B-284（生活職 メイン／サブ格差）CLOSED PASS** まで統合済み（merge `48b6be7f`、記録 `6509c10b`）。直近の主な完了: B-284 / B-279（ガチャ改修）/ B-272（アクションバー仲裁）/ B-275（ボス Wave B）/ B-281（マイク設定）/ B-274（KantaLab ショーケース）/ B-276（チャットアイコン）/ B-268-BOSS-LIFE / B-273 / B-245b Slice 4 など。本番 `26.2 - コピー` は未配備のまま。
3. `main` は未クリーン（`check-main-clean` false / dirtyCount=2、いずれも untracked の他レーン生成物）。**実装着手時は worktree 隔離＋`lane-register` が必須**。
4. 並列レーンは **12 件登録中**（うち `ses-b243-legacy-plugins` は `[STALE]`）。`distribution` / `docs` はほぼ全レーンと重複警告あり。着手前にモジュール重複を必ず確認する。
5. 進行中レーンの主なもの: **B-283 Life Wave C**（`feat/b283-life-wave-c`、実装・修正中）、**B-282 サーバー運営Webコンソール**（`feat/b282-server-admin-console`、再パトロール修正・231 tests PASS）、**B-277 Companionインストーラー**（Stage1-2 完了・公開ゲート待ち）、**B-270 チャットAI**（L0 骨格・Dot 再監査済み）、**B-260 ジュークボックス×モブ**（main 統合保留メモ）、**B-268 BlockGen カタログ**、**B-280 Fugu TV Wave 3 計画**（`feat/b234b-tv-showcase`）等。
6. 保護ルール（絶対厳守）: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit 設定、本番プレイヤー DB/`playerdata`/`bags.yml`、`secrets/`・`*.secret`・API キー・webhook URL、人 OP 名 5 名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）、`ai-worker/` は、その会話の明示 OK なしに触らない・出力しない。

---

## 2. アーキテクチャ概要（現行コード確認）

- **設定**: `settings.gradle.kts` 55 モジュール（例: `fugu-core-api` / `fugu-core-plugin` / `fugu-companion-client` / `fugu-companion-fabric` / `fugu-life` / `fugu-life-core` / `fugu-fishing` / `fugu-cooking` / `fugu-raid` / `fugu-combat` / `fugu-rpg` / `fugu-blocks` 等）。`fugu-chat-ai` は B-270 ブランチ側で新設予定（main 未マージ）。
- **Companion MOD 必須**: `companion-required: true` が既定。configuration-phase hello（`fugu:hello_s2c`/`c2s`）。非 MOD は切断。新機能 UI は Companion 前提で設計。
- **UI 正本**: ゲーム内 UI・Companion 画面・チェスト GUI は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（`/menu` 準拠・非ネオン・`McUiPalette`/`McGuiChrome`）。
- **通信・データ**: 純 Java `fugu-companion-client` にフレーム codec（magic+version+big-endian）を置き Paper と Fabric で共有。通貨・報酬は Core SQLite WAL・冪等キー・outbox・SINK/SOURCE 分離・Fail-Closed が基本。
- **環境**:
  - JDK `C:\fugu-work\tools\jdk-25`、`GRADLE_USER_HOME=C:\gradle-home-fugu`、`.\gradlew.bat <task> --no-daemon`
  - 検証スロット: `slot-2`（prio 1, port 1124 / RCON 25576）、`slot-3`（prio 2, 1125 / 25577）、`slot-1`（prio 9, 1123 / 25575・人間確認用）。予約は `fugu-coord.ps1 reserve` 経由。
  - 本番: `C:\Users\12100f\Desktop\26.2 - コピー`（25565）＝保護。
  - 既知環境依存テスト 2 件: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`。
  - 非 ASCII パス起因で一部モジュールは `FUGU_ARTIFACTS_DIR` を ASCII パスへ指定する場合あり（じならし再検証 §6）。

---

## 3. 編成・規律（ユーザー指定）

| 役割 | 担当・運用 |
|---|---|
| 指揮官 | 本セッション。設計判断・タスク分解・割り当て・進捗管理・最終受け入れ判断。**自分では実装しない** |
| 爆速実装係 | `ember-max`（Muse Ember 1.1 / max）サブエージェント。**ファイル非重複で並列化可**。自己検証禁止 |
| パトロール | `ember-patrol` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1 の異種混成 **並列 4 体**。対象バッチ／モジュール／ファイル単位に分割、リポジトリ全体や複数バッチを 1 体に任せない。Read-Only・自己検証禁止 |
| 最終監査官 | 計画書を検査する別担当。**実装前に計画書パスを提出**（Dot 監査スキル等） |
| ゲーム内検証 | 実機スクショ必須。検証手順・日時と対応づけて `docs/audits/` に保存。証拠なしは「未検証」と明記 |

### 1 バッチの標準フロー
1. ユーザー指示受領 → `fugu-coord.ps1 status` / `check-main-clean` → 対象モジュール重複確認 → 必要なら専用 worktree（`opencode.worktree_create` ＋ `opencode.session.move`）と `lane-register`。
2. 現行コード確認 → **設計メモ**（`docs/audits/`）と **計画書**（`docs/batches/B-xxx-*.md`）作成 → **計画書パスを提出**。
3. レーン分割（ファイル非重複）→ `ember-max` 並列実装委譲。
4. 変更モジュールの単体テスト一式＋ビルドを実行し、結果をファイル保存。
5. 独立パトロール 4 体並列（ember×3 ＋ savant×1）→ P0/P1 修正 → 再パトロール。
6. 必要なら `slot-2`/`slot-3` 予約 → 2-Bot ライブ **2 回連続 PASS** → 実クライアント `-RequireCompanion` **2 回連続 PASS**＋スクショ → Visual QA。
7. 検証記録・証跡を `docs/audits/` に保存 → 計画書 CLOSED 化 → 要約報告。`main` 統合は `acquire merge` ＋ `check-main-clean` 経由。
- 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（merge 統合時に更新）。計画書と `docs/audits/` のみ更新。
- 数値・仕様（値段・確率・上限・倍率・時間・友達に見える変更）は毎回ユーザー確認（質問ツール）。勝手に決めない。
- セッション品質低下時は `HANDOFF.md` に現状と次の一手を書いて区切る。

---

## 4. 現行 main の状態（2026-12-19 16:58 JST）

- `HEAD 6509c10b`（`docs(B-284): main統合・公開最終確認を記録し計画書CLOSED化・STATUS/NEXT-CONTEXT更新`）
- 未コミット（untracked のみ・他レーン生成物とみられ触らない）:
  - `distribution/spikes/cooking-models/__pycache__/`
  - `docs/audits/2026-12-19-jinarashi-recheck/`（じならし第20集 現行 main 再検証・読取専用。P0 8 件は未修正: LB01 バッグ原本 / LCO01 料理DB救済記録 / LP10 進捗・炉の正本 / CB05 戦闘プロフィール / CB101 RPG成長記録3表 / CB210 レイド戦績 / UX04 死亡保管台帳 / PET04 ペット台帳）
- 最新完了: **B-284** 生活職 メイン／サブ格差（非メイン作業XP×0.5・Lv60/80/100 マイルストーン メイン限定・コイン報酬不変・DBスキーマ不変。単体 2,012 tests PASS、パトロール4体 P0/P1=0、ライブ2連・実クライアント/Visual QA PASS）。
- 参考: `B-222` マスター欠陥台帳（P0 36 / P1 179 / P2 57）は `B-092` 本番配備前の必須ゲート。

---

## 5. 並列レーン状況（`fugu-coord.ps1 status` 16:58 JST・12 件）

| レーン（session） | ブランチ | モジュール | 直近の様子 |
|---|---|---|---|
| `ses-b243-legacy-plugins` [STALE] | `feat/b243-legacy-plugins` | fugu-qol, fugu-sign-shop, fugu-raid, fugu-jukebox, docs | 4e6386d7: B-243a Gate3 実機隔離検証 PASS |
| `ses-b221-g2b` | `feat/b221-g2b-pins` | distribution, docs | 8ea84f22: 配布マニフェスト installer 1.0.6 / Companion 0.1.6-S9 |
| `ses_d76648e23ffeNobX5enamhEjoy` | `feat/b260-jukebox-mob-headbang` | fugu-jukebox, fugu-companion-fabric, distribution, docs | 170dcca0: main統合保留メモ（main dirty 4件で merge 未実施） |
| `ses_d930d34c8ffev4NMM5f3eXahKp` | `feat/b268-model-effects-catalog` | fugu-contracts, fugu-blockgen-worker, fugu-blocks, docs | 4f6890f0: BlockGen 発光・点滅LED・グロー・粒子カタログ |
| `ses_d76b85cb5ffeK1yb0Qj1burzCp` | `feat/b257-raid-boundary-protection` | 多数（command-hub, player-ux, fishing, trade, auction, bags, combat, rpg, mob-bridge, potions, crafting, distribution, docs） | 6089f3d8: KantaLab 反映・検証記録 |
| `ses_d7446c9f8ffe4AIPCPedQuTfJM` | `feat/b269-fugu-page-current` | docs | c627cacf: STATUS/NEXT-CONTEXT 更新 |
| `ses_d930c9b24ffeJDlKciYo8wo2mG` | `feat/b234b-tv-showcase` | fugu-companion-fabric, distribution, docs | 400729ab: B-280 Fugu TV Wave 3 計画書追加 |
| `ses_d7440dce5ffezgR7753Igm09mv` | `feat/b271-p0-data-preservation` | fugu-bags, fugu-cooking, fugu-potions, fugu-rpg, fugu-raid, fugu-player-ux, docs | P0 原本保全レーン |
| `ses_d73c282a9ffeOv07DxG7i5dXqN` | `feat/b277-companion-installer` | fugu-companion-fabric, fugu-companion-client, distribution, docs | 971650a3: セルフアップデート・自動再入室（Stage1-2完了・公開ゲート待ち） |
| `ses_d76b1186effe0wZKjSHOzXnzy5` | `feat/b283-life-wave-c` | fugu-life-core, fugu-life, fugu-companion-client, fugu-companion-fabric, distribution, docs | 688318d0: COMMIT_UNKNOWN 返却化・reduceMotion 証跡・RCON ポーリング化 |
| `ses_d743adcafffej0wUBxywdtZ6Ff` | `feat/b270-chat-ai` | fugu-chat-ai, fugu-companion-fabric, distribution, docs | a0b7e5bc: L0 骨格＋Dot 再監査（受付 b9641d23） |
| `ses_d73665bddffeP0LJEzmlILecty` | `feat/b282-server-admin-console` | distribution, docs | b4227081: 再パトロール修正・231 tests PASS |

- スロット: 16:58 時点で slot-2 / slot-3 / slot-1 空き。`slot-2` 17:07:48〜17:22:48、`slot-3` 17:00:35〜17:10:35 に `ses_d76648e23ffeNobX5enamhEjoy`（B-260）の予約あり。`gui-client` / `merge` / `media-gw` は空き。
- 警告: レーン競合検知 55 件（`distribution` / `docs` の共有が大半）。担当モジュールが重複する場合は事前確認・調整が必要。
- レーン未登録の worktree も複数残存（`wt-b272-actionbar-arbiter` 等）。触らない。

---

## 6. 未着手・残課題（主なもの）

- **B-283 Life Wave C**（マスタリー M1〜M10・週次巨匠試練・達人図鑑）: 別レーンが実装中。重複着手しない。
- **B-282 サーバー運営 Web コンソール Phase 1**: 別レーンが実装・修正中。
- **B-277 Companion インストーラー安全化・UX**: 別レーンが Stage1-2 完了・公開ゲート待ち。
- **B-270 チャット AI**: 別レーンが L0 骨格実装済み。
- **B-280 Fugu TV Wave 3**（実 YouTube 再生・KantaLab 実機ショーケース）: 計画書あり（`feat/b234b-tv-showcase` レーン）。
- **B-260 ジュークボックス×モブ・ヘドバン拡張**: main 統合保留（main dirty のため）。
- **じならし再検証 P0 8 件**: `feat/b271-p0-data-preservation` レーンが原本保全に着手中。重複着手しない。
- **B-245b Wave 2 SPI 接続続き**（FuguCooking / FuguPotions / FuguCrafting / `/forge` / FuguBlocks / FuguMap）、実スキル 14 技、`TreasuryBoostSpi`、Jobs/RPG 切替、Wave 4 委託。
- **B-234 Fugu TV Wave 3〜4**（Companion 3D 描画・実動画デコード・`V` ビュー・Fire TV UI・個人認可）。
- **B-233 Block Studio Wave 2〜4**（無限カタログ・BlockScript・Companion 3D UI 等）。
- **B-222 マスター欠陥台帳**（P0 36 / P1 179 / P2 57）＝ B-092 本番配備前必須ゲート。
- **B-215 Phase 2 `/pay`**（Core DB V17）。
- その他: 本番配備系はすべて別承認。ユーザー実機手触り確認待ちが多数。

---

## 7. 次の一手（ユーザー指示待ち）

1. ユーザーから具体的なタスク指示を受領する。
2. 対象モジュールと稼働中レーンの重複を `fugu-coord.ps1 status` で確認 → 必要なら専用 worktree ＋ `lane-register`。
3. 現行コードを確認し、**設計メモ**と**計画書（`docs/batches/B-xxx-*.md`）**を作成、計画書パスを提出（最終監査官）。
4. 監査 OK 後、`ember-max` へファイル非重複レーンで実装委譲 → 単体テスト → 独立パトロール 4 体 → ライブ/実クライアント検証（スクショ証跡）→ `docs/audits/` 記録 → 統合。
5. 仕様の数値・優先度・友人に見える仕様変更は着手前に質問ツールで「いまの値 / 案 / 理由」を確認する。

---

## 8. 17:14 JST 再確認スナップショット（新セッション開始時）

- 現在時刻: 2026-12-19 17:14 JST。基準 `main` = `6509c10b`（変更なし・`git log` 最新15件は B-284 まで）。
- `settings.gradle.kts` `include(...)` = **55 モジュール**（再計測一致）。`docs/batches/B-*.md` = **244 ファイル**。
- 未コミット（`check-main-clean` false / dirtyCount=3、untracked のみ・触らない）:
  - `distribution/spikes/cooking-models/__pycache__/`
  - `docs/audits/2026-12-19-commander-session-analysis.md`（本メモ）
  - `docs/audits/2026-12-19-jinarashi-recheck/`（じならし第20集 現行 main 再検証・読取専用。P0 8 件は未修正のまま）
- レーン登録 **13 件**（`fugu-coord.ps1 status` 17:14 時点・`ses-b243-legacy-plugins` は `[STALE]`）:
  - `ses-b243-legacy-plugins` [STALE] / `feat/b243-legacy-plugins` / fugu-qol, fugu-sign-shop, fugu-raid, fugu-jukebox, docs
  - `ses-b221-g2b` / `feat/b221-g2b-pins` / distribution, docs
  - `ses_d76648e23ffeNobX5enamhEjoy` / `feat/b260-jukebox-mob-headbang` / fugu-jukebox, fugu-companion-fabric, distribution, docs
  - `ses_d930d34c8ffev4NMM5f3eXahKp` / `feat/b268-model-effects-catalog` / fugu-contracts, fugu-blockgen-worker, fugu-blocks, docs
  - `ses_d76b85cb5ffeK1yb0Qj1burzCp` / `feat/b257-raid-boundary-protection` / fugu-command-hub, fugu-player-ux, fugu-fishing, fugu-trade, fugu-auction, fugu-bags, fugu-combat, fugu-rpg, fugu-mob-bridge, fugu-potions, fugu-crafting, distribution, docs
  - `ses_d7446c9f8ffe4AIPCPedQuTfJM` / `feat/b269-fugu-page-current` / docs
  - `ses_d930c9b24ffeJDlKciYo8wo2mG` / `feat/b234b-tv-showcase` / fugu-companion-fabric, distribution, docs
  - `ses_d7440dce5ffezgR7753Igm09mv` / `feat/b271-p0-data-preservation` / fugu-bags, fugu-cooking, fugu-potions, fugu-rpg, fugu-raid, fugu-player-ux, docs
  - `ses_d73c282a9ffeOv07DxG7i5dXqN` / `feat/b277-companion-installer` / fugu-companion-fabric, fugu-companion-client, distribution, docs
  - `ses_d76b1186effe0wZKjSHOzXnzy5` / `feat/b283-life-wave-c` / fugu-life-core, fugu-life, fugu-companion-client, fugu-companion-fabric, distribution, docs
  - `ses_d743adcafffej0wUBxywdtZ6Ff` / `feat/b270-chat-ai` / fugu-chat-ai, fugu-companion-fabric, distribution, docs
  - `ses_d73665bddffeP0LJEzmlILecty` / `feat/b282-server-admin-console` / distribution, docs
  - `ses_d72b0fdefffeptpbuHp76UH7Lj` / `feat/b285-discord-whitelist-bot-tidy` / **新規**（17:14 時点）fugu-discord-hub, fugu-gacha, distribution, docs
- スロット（17:14 時点）: `slot-2` 予約中 `ses_d73665bddffeP0LJEzmlILecty` 17:13:08〜17:28:08（B-282）、`slot-3` 次予約 `ses_d76b1186effe0wZKjSHOzXnzy5` 17:26:34〜17:56:34（B-283）、`slot-1` 空き。`gui-client` / `merge` / `media-gw` 空き。待ちキュー 0 件。レーン競合警告 66 件（distribution/docs 共有が大半）。
- ツール・モデル確認:
  - 実装サブエージェント: `ember-max`（Muse Ember 1.1 / max）利用可。
  - パトロール: `ember-patrol`（Ember 1.1 / max・Read-Only）を 3 並列、＋`opencode-go/subq-savant-1.4-free#max` を `subagent` の `general`+model 指定または `harness_bus_call_opencode` で 1 並列（異種混成 4 体）。Visual QA は `agy-neon-xhigh` / `harness_bus_call_agy`（`gemini-4-neon-high` 等）。
  - 最終監査官への計画書提出: スキル `jisaku-dot-audit` の `bridge.ps1 -Mode submit -Paths @('docs/batches/B-xxx-*.md','docs/audits/...-design.md')`（相対パス・結果取得は `-Mode result -Id <受付ID>`）。提出は明示依頼時のみ実行。
- 次の一手: ユーザーの具体的タスク指示を受領 → 対象モジュールとレーン重複確認 → 専用 worktree（`opencode.worktree_create` + `opencode.session.move`）＋ `lane-register` → 現行コード確認 → 設計メモ＋計画書（`docs/batches/B-xxx-*.md`）作成 → 計画書パスを提出 → 監査後 `ember-max` で実装。

※ §8 追記時点でも実装コード・既存ファイル・本番・秘密・保護対象への変更は行っていない（本メモの編集のみ）。
