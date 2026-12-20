# 指揮官 事前分析・設計メモ（2026-12-19）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 最終更新: 2026-12-19 12:36 JST（現行コード・`fugu-coord.ps1 status`・`git log`・ソース数を再計測して更新）
- 種別: 現行コード分析・作業開始前メモ（**機能実装の設計契約ではない**。ユーザーの具体的な機能指示を受領したら、別途 `docs/batches/B-xxx-*.md` 計画書と設計メモを作成し、計画書パスを提出してから実装へ入る）
- 基準: `main` `b48249ba`（作業ツリー: `C:\Users\12100f\Desktop\じさく`）

---

## 1. 結論（要約）

1. **Fugu Platform** は Minecraft Java 26.2 / Paper 26.2-87 + 必須 Fugu Companion（Fabric 26.2 Mod）の大規模モノレポ。`settings.gradle.kts` は **55 モジュール**（`include(...)` 22〜76 行目・ルート `fugu` 除く。AGENTS.md / README.md の「44」表記、`docs/STATUS.md` の「53 モジュール」表記は旧値で現行と不整合）。
2. ソースは `*.java` のみの再計測（`build`/`.git`/`.gradle` 除外・2026-12-19 12:35 JST）で `src/test` 配下 **1,248 ファイル**（うち `*Test.java` **1,230**）、`src/main` 配下 **2,416 ファイル**。直近の module 別単体は数千件規模（`NEXT-CONTEXT` の合算で 1 バッチ 2,000〜3,000 tests 超）。
3. 直近の完了ライン（`main` 統合済み・本番未配備）: **B-269 KantaLab Web 3D モーション ショーケース**（merge `506d73e6` / 記録 `b48249ba`、12:21、`pytest` 254 passed・独立パトロール 4 体＋Visual QA PASS）、**B-276 チャット入力ボタンのモノクロアイコン化**（`0d39ff80` / `3353e615`、12:09、fabric 481 tests・実クライアント 2 回 PASS）、**B-273 KantaLab 実調理アニメーション**（`4ee33ec4` / 記録 `b58228c0`）、**B-245b-SLICE4 FuguFishing SPI 接続**（`358e096f`）、**B-267 追加作物の成長画像・育成/調理アニメーション KantaLab 反映**（`5e77acad`）、**B-268 ボイスメッセージ KantaLab 反映**（`c8628aa1`）、**B-234b-2 Fugu TV 一般販売**、**B-261 チャット ボイスメッセージ**（`ec137439`）。
4. **並列セッション 12 レーンが登録中**（`fugu-coord.ps1 status` 12:35 JST 時点。うち `ses-b243-legacy-plugins` は `[STALE]`、実質稼働 11 レーン）。`slot-2` は 12:35 時点で空き・12:36:10〜13:16:10 に `ses_d76648e23ffeNobX5enamhEjoy` の予約あり、`slot-3` / `slot-1` は空き。`main` は未コミット 5 件（`M docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`、untracked: `docs/audits/2026-12-19-B-260-villager-headbang-investigation.md`、`docs/audits/2026-12-19-commander-repo-analysis-design-memo.md`、`docs/audits/2026-12-19-jinarashi-recheck/`、`distribution/spikes/cooking-models/__pycache__/`）で **`check-main-clean` は false**。B-260 関連の変更は別レーン（`feat/b260-jukebox-mob-headbang`）の作業と推定されるため触らない。→ 実装着手時は **worktree 隔離＋レーン登録** が必須。
5. 稼働中レーンとモジュールが重複する機能は、着手前にユーザー確認または担当モジュール調整が必要（特に `fugu-companion-fabric` / `fugu-jukebox` / `fugu-tv` / `fugu-life` / `fugu-fishing` / `fugu-cooking` / `fugu-rpg` / `fugu-raid` / `fugu-combat` / `distribution` / `docs` は複数レーンと重なる）。
6. **保護ルール（厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit 設定、`secrets/`・`*.secret`・webhook URL、本番プレイヤー DB/`playerdata`/`bags.yml`、人 OP 名 5 名は、その会話の明示 OK なしに触らない。

---

## 2. リポジトリ構成（現行コード確認結果）

### 2.1 モジュール群（`settings.gradle.kts`・55）

| 区分 | 主なモジュール |
|---|---|
| Core / 基盤 | `fugu-contracts`, `fugu-core-api`, `fugu-core-paper`, `fugu-core-plugin`, `fugu-controller`, `fugu-identity-registry`, `fugu-audit-sink`, `fugu-preflight` |
| Companion / Media | `fugu-companion-bridge`, `fugu-companion-client`（純 Java 契約・UI モデル）, `fugu-companion-fabric`（Fabric Mod 本体・`src/clientBot` 隔離）, `fugu-media-gateway`, `fugu-media-bridge` |
| 経済・店舗・取引 | `fugu-vault-bridge`, `fugu-rewards-bridge`, `fugu-jobs-bridge`, `fugu-villager-bridge`, `fugu-sign-shop`, `fugu-trade`, `fugu-auction`, `fugu-market`, `fugu-gacha`, `fugu-holdings`, `fugu-minion-bridge`, `fugu-bags` |
| 経済 AI Proposal | `fugu-proposal-contract`, `fugu-economy-proposal-worker`, `fugu-proposal-bridge` |
| 戦闘・RPG・UX | `fugu-combat`, `fugu-raid`, `fugu-rpg`, `fugu-mob-bridge`, `fugu-enchant-bridge`, `fugu-player-ux`, `fugu-command-hub`, `fugu-crafting`, `fugu-potions`, `fugu-discord-hub`, `fugu-soundboard` |
| コンテンツ新設 | `fugu-lounge`, `fugu-fishing`, `fugu-fishing-core`, `fugu-cooking`, `fugu-life-core`, `fugu-life`, `fugu-jukebox-core`, `fugu-jukebox`, `fugu-map-core`, `fugu-map`, `fugu-map-gateway`, `fugu-tv-core`, `fugu-tv`, `fugu-blockgen-worker`, `fugu-blocks`, `fugu-test-harness` |

### 2.2 直近の大きな設計パターン（コード・設計メモから確認）

- **Companion UI は案 C 石造り＋木目・非ネオン**: 正本 `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`。`McUiPalette` / `McGuiChrome` を使用し、Companion 画面・チェスト GUI・HUD は `/menu` 準拠。専用画面は `442×256` 2 ペイン＋`← メニュー` 帰還が定番。
- **通信契約**: 純 Java `fugu-companion-client` にフレーム codec（magic + version + big-endian）を置き、サーバー（Paper プラグイン）とクライアント（`fugu-companion-fabric`）が同一フレームを共有。共有プロトコル `fugu-companion-bridge` の version 1 と hello `0.1.0` は不変。
- **データ保全**: 通貨・報酬は Core の SQLite WAL / 冪等キー / outbox（`PENDING_SEND→IN_FLIGHT→CONFIRMED` / `UNKNOWN_PENDING` 再照会）が基本。SINK/SOURCE 分離、Fail-Closed、所有確認（`MediaOwnership.owns` 等）を徹底。
- **検証証跡**: `distribution/live-test.ps1`（2-Bot ライブ、2 回連続 PASS）、`distribution/real-client-test.ps1 -RequireCompanion`（実クライアント OpenGL、2 回連続 PASS、`fuguErrors=0`、スクショ保存）、独立パトロール（`ember-max` ×3 ＋ `subq-savant` ×1 の並列 4 体）、独立 Visual QA（画像対応モデル）、単体結果・証跡を `docs/audits/` に保存。ゲーム内検証はスクリーンショット等の証拠があるものだけを「検証済み」とし、証拠なしは未検証と明記。
- **並列開発**: `fugu-coord.ps1` の `status` / `lane-register` / `reserve` / `acquire merge` / `check-main-clean` / `release` / `lane-done`。worktree ごとにビルド出力先が自動分離。検証スロットは `slot-2`（prio 1）→ `slot-3`（prio 2）→ `slot-1`（prio 9）。本番は対象外。作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集せず、計画書と `docs/audits/` のみ更新する。

### 2.3 環境・ビルド

- JDK: `C:\fugu-work\tools\jdk-25`、`GRADLE_USER_HOME=C:\gradle-home-fugu`。
- ビルド: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat <task> --no-daemon`
- 本番/検証スロット:
  - 本番: `C:\Users\12100f\Desktop\26.2 - コピー`（25565）— **保護**
  - `slot-1`: `C:\Users\12100f\Desktop\26.2`（1123 / RCON 25575 / 8165-8167）
  - `slot-2`: `%LOCALAPPDATA%\fugu-verify\slot-2`（1124 / RCON 25576 / 8265-8267）
  - `slot-3`: `%LOCALAPPDATA%\fugu-verify\slot-3`（1125 / RCON 25577 / 8365-8367）
- 既知環境依存テスト 2 件（落ちても既知扱い）: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`。
- 非 ASCII パス起因で一部モジュール（`:fugu-companion-fabric:test` 等）は `FUGU_ARTIFACTS_DIR` を ASCII パスへ指定する必要がある場合がある（じならし再検証 §6 参照）。

### 2.4 直近の残課題・未着手（`NEXT-CONTEXT` / `STATUS` / じならし再検証より）

- **じならし監査 現行 main 再検証（`docs/audits/2026-12-19-jinarashi-recheck/00-総括.md`・読取専用）**: P0 8 件はすべて未修正（LB01 バッグ原本 / LCO01 料理DB救済記録 / LP10 進捗・炉の正本 / CB05 戦闘プロフィール / CB101 RPG成長記録3表 / CB210 レイド戦績 / UX04 死亡保管台帳 / PET04 ペット台帳）。P1 472 件は FIXED 28 / PARTIAL 35 / UNFIXED 409。**B-271 系レーン（`feat/b271-p0-data-preservation`）が P0 8 件の原本保全に着手中**と推測されるため、重複着手前に必ず調整する。
- **B-245b（Fugu Life Wave 2）**: Slice 4（FuguFishing SPI 接続）まで完了。精錬・生活職 Lv10/30 解禁は `B-268-BOSS-LIFE` で完了済み。残る候補は Wave 2 SPI 接続（FuguCooking・FuguPotions・FuguCrafting・`/forge`・FuguBlocks・FuguMap）、実スキル 14 技、`TreasuryBoostSpi`、Jobs/RPG 切替、Wave 4 委託、Wave B（弱点・体勢ゲージ深化）、Wave C（マスタリー M1〜M10・週次巨匠試練・達人図鑑）。
- **B-234（Fugu TV）**: Wave 2B（一般販売・建築士トビ棚統合・`/menu` 公開・`FTC1` 購入配線）まで完了。Wave 3〜4（Companion 実クライアント 3D 描画・実動画デコード・`V` ビュー・Fire TV UI・個人認可）が未着手。
- **B-233（Fugu Block Studio）**: Wave 1 完了（`B-233a`）。`fugu-blocks` / `B-233b`〜`B-233d`（無限カタログ・BlockScript・Companion 3D UI・効率化連鎖・`/menu`）が残。`feat/b268-model-effects-catalog` レーンあり。
- **B-222 マスター欠陥台帳**: P0 36 / P1 179 / P2 57。**B-092 本番配備前の必須ゲート**。
- **B-215 Phase 2**: `/pay`（Core DB V17・PayService・TAB 送金 UI）。
- **その他稼働レーン（12:35 JST 時点・12 レーン）**: `feat/b243-legacy-plugins`（STALE）、`feat/b221-g2b-pins`、`feat/b260-jukebox-mob-headbang`、`feat/b268-model-effects-catalog`、`feat/b257-raid-boundary-protection`、`feat/b269-fugu-page-current`、`feat/b234b-tv-showcase`、`feat/b271-p0-data-preservation`、`feat/b272-actionbar-arbiter`、`feat/b274-kantalab-life-combat-boss-showcase`、`feat/b277-companion-installer`、`feat/b275-boss-wave-b`。直近完了した `feat/b269-kantalab-web3d-motion`・`feat/b272-chat-button-icons`・`feat/b251-refining-unlock` はレーン一覧から外れている。
- **B-254 / B-256**: ネットワーク安定化・Cloudflare メディア経路の残り（本番 `26.2 - コピー` の URL 切替要相談）。
- ユーザー実機手触り確認待ちが多数（B-261 の Discord→MC 実受信 E2E・実マイク、B-239 の再撮影、B-276 のアイコン実機目視、等）。

### 2.5 直近追加ドキュメント（参考）

- `docs/audits/2026-12-19-B-261-voice-chat-design.md` — 設計メモの書式見本（確定仕様表 → 現行コード調査（接続点・行番号）→ 全体フロー → 契約詳細 → レーン分割）。
- `docs/batches/B-261-CHAT-VOICE-MESSAGES.md` — 計画書の書式見本（状態 / ユーザー確定仕様 / 非ゴール / ロックした判断 / 実装設計 / レーン分割 / 検証）。
- `docs/batches/B-269-KANTALAB-WEB3D-MOTION-SHOWCASE.md` — 最新完了バッチ（KantaLab Web 3D モーション検証・ショーケース）。証跡は `docs/audits/2026-12-19-B-269-web3d-motion-shots/` と `docs/audits/2026-12-19-B-269-kantalab-web/`。
- `docs/batches/B-276-CHAT-BUTTON-ICONS.md` / `docs/audits/2026-12-19-B-276-verification.md` — 直近のゲーム内 UI バッチ（モノクロアイコン、実クライアント 2 回連続 PASS・Visual QA PASS・証跡 `docs/audits/2026-12-19-B-276-evidence/`）。
- `docs/batches/README.md` — 計画書の必須セクション（状態・ゴール/非ゴール・ロックした判断・手順/レーン分割・完了条件・実装チャットへの依頼文）。
- `docs/audits/2026-12-19-jinarashi-recheck/00-総括.md` — じならし第20集の現行 main 再検証（P0 8 件・P1 472 件・P2/P3 2,513 件の判定、読取専用）。

---

## 3. ユーザーの編成・規律と指揮官の進め方（合意済み運用）

| 役割 | 担当・運用 |
|---|---|
| 指揮官 | 本セッション（ds v4.1 flash 1214）。設計判断・タスク分解・割り当て・進捗管理・最終受け入れ判断。**自分では実装しない** |
| 爆速実装係 | `ember-max`（Muse Ember 1.1 / max 相当）サブエージェント。ファイル非重複で並列化可。**自己検証禁止** |
| パトロール | `ember-patrol` ×3 ＋ Savant 系 ×1 の異種混成 **並列 4 体**（新規セッション・Read-Only・自己検証禁止）。対象バッチ／モジュール／ファイル単位に分割。リポジトリ全体や複数バッチを 1 体に任せない |
| 最終監査官 | 計画書を検査する別担当。**実装前に計画書パスを提出**する |
| ゲーム内検証 | 実機スクショ必須。証拠なしは「未検証」と明記。検証手順・日時と対応づけて結果ドキュメントと同じ場所に保存 |

※ 本環境で利用可能なサブエージェント種別（システム一覧）: `ember-max`, `ember-patrol`, `agy-neon`, `agy-neon-xhigh`, `agy-claude`, `agy-hydrogen`, `agy-flash`, `explore`, `general`。Savant 系はサブエージェント一覧に直接無いが、`harness_bus_list_harness_models` で `opencode-go/subq-savant-1.4-free`（variants: low/high/max）が利用可能と確認済み。パトロール 4 体目は `harness_bus_call_opencode`（`opencode-go/subq-savant-1.4-free` + effort `max`）等で起動する（実装係は `ember-max`、パトロールは `ember-patrol` ×3＋Savant ×1）。画像入力対応モデル（例: `gemini-4-neon-high`）は Visual QA 用に併用する。

### 3.1 1 バッチの標準フロー

1. ユーザー指示受領 → 対象モジュールと稼働レーン重複を確認（`fugu-coord.ps1 status`）→ 必要なら worktree 隔離＋`lane-register`。
2. 現行コード確認 → **設計メモ**（`docs/audits/YYYY-MM-DD-B-xxx-design.md`）と **計画書**（`docs/batches/B-xxx-*.md`）を作成 → **計画書パスを提示**（最終監査官へ）。
3. レーン分割（ファイル非重複）→ `ember-max` 並列実装依頼。
4. 単体テスト一式・ビルドを実行し結果をファイル保存。
5. 独立パトロール 4 体（ember ×3 ＋ savant ×1）並列 → P0/P1 修正 → 再パトロール。
6. 必要に応じて `slot-2`/`slot-3` 予約 → 2-Bot ライブ 2 回連続 → 実クライアント `-RequireCompanion` 2 回連続＋スクショ → Visual QA。
7. 検証記録・証跡を `docs/audits/` に保存 → 計画書 CLOSED 化 → ユーザーへ要約報告。`main` 統合は `acquire merge` + `check-main-clean` 経由（他セッション稼働中のため競合注意）。

---

## 4. 実装着手時の注意（今回の分析で判明したリスク）

1. **main 未クリーン**: `check-main-clean` false（`dirtyCount=5`: 計画書 1 件変更＋untracked 4 件、うち本メモ含む）。他レーンの生成物を消さない。worktree 隔離で進める。
2. **稼働レーンとのモジュール重複**: 12 レーン登録（STALE 1 件含む）で 55 件の競合警告（`distribution`/`docs` はほぼ全レーンと重複）。`docs/batches/` と `docs/audits/` は新規ファイル名で衝突を避ける。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集せず `merge` 統合時に更新する。
3. **P0 原本保全レーンとの重複**: `feat/b271-p0-data-preservation` が bags/cooking/potions/rpg/raid/player-ux を担当中。じならし再検証の P0 8 件へ着手する場合は必ず先に重複確認する。
4. **モジュール数表記の陳腐化**: `AGENTS.md` / `README.md` / `docs/README.md` / `docs/progress/ROUTE-VS-NOW.md` の「44 モジュール」表記は現行 55 モジュールと不整合。`docs/STATUS.md` の「現行モジュール一覧（53 モジュール）」も #1〜#53 の表で止まっており、55 モジュールのうち `fugu-blocks`・`fugu-tv` の行が表に無い（本文中の言及はあり）。今回の機能作業とは別に、必要ならユーザー確認のうえ是正。
5. **秘密・本番保護**: 本番フォルダ・`pins.json`・秘密・人 OP 名は非接触。実 Discord/実 Gateway の操作は事前確認。
6. **日本語出力の文字化け**: PowerShell で UTF-8 ファイルを表示すると文字化けする場合がある（`read` ツールまたは `-Encoding UTF8` 指定で確認）。
7. **検証スロット予約**: 12:35 JST 時点で `slot-2` は 12:36:10〜13:16:10 に別レーン予約済み。実機検証が必要になったら早めに `fugu-coord.ps1 reserve` で予約する（`slot-3` 優先）。

---

## 5. 次の一手（ユーザー指示待ち）

- ユーザーの具体的な機能指示を受領したら、本メモ §3.1 の手順で **設計メモ＋計画書（`docs/batches/B-xxx-*.md`）** を作成し、計画書パスを提出してから実装へ入る。
- 仕様の数値・優先度・友達に見える変更は、着手前に質問ツールで「いまの値 / 案 / 理由」を並べて確認する。
- この時点で実装コード・本番・既存ファイルへの変更は **一切行っていない**（本メモの更新のみ）。ツリー上にある未コミット変更・untracked（B-260 計画書改訂、`docs/audits/2026-12-19-B-260-villager-headbang-investigation.md`、`docs/audits/2026-12-19-jinarashi-recheck/`、`distribution/spikes/cooking-models/__pycache__/`）は他レーン生成物と推定し、本セッションでは触れていない。
