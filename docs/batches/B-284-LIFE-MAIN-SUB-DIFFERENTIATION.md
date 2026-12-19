# B-284: 生活職 メイン／サブ格差（非メイン作業XP×0.5・高Lv報酬メイン限定）

- **状態**: `CLOSED PASS`（2026-12-19 単体2,012 tests・独立パトロール4体 P0/P1=0・ライブ2回連続PASS・実クライアント/Visual QA PASS・KantaLab公開反映確認・`main` 統合 `48b6be7f`・作業ブランチ `842be5d1`。詳細 [検証記録](../audits/2026-12-19-B-284-life-main-sub-verification.md)）
- **作成日**: 2026-12-19
- **ユーザー要望（2026-12-19）**: 「メインで職をもってる人と片手間で何でもやって勝手にレベル上がってる人の差をつけないとまずい」「Bがいいな」「一日一回でいいよ そのまま進めて」
- **関連**: [B-245-FUGU-LIFE-REBORN](./B-245-FUGU-LIFE-REBORN.md) / [B-245b-SLICE3-OTHER-JOBS-REWARDS](./B-245b-SLICE3-OTHER-JOBS-REWARDS.md) / [B-245c-LIFE-UI-HUD-WAVE3](./B-245c-LIFE-UI-HUD-WAVE3.md) / [B-245b-SLICE2B-CONTAINER-REWARDS](./B-245b-SLICE2B-CONTAINER-REWARDS.md)
- **作業ブランチ / worktree**: `feat/b284-life-main-sub-diff` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b284-life-main-sub-diff`（起点 `main` `4146c12e`）
- **担当モジュール**: `fugu-life-core`, `fugu-life`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution`（ライブシナリオ）, `docs`／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab 生活職説明更新）
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB/playerdata・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体の数値・コイン報酬・依頼固定報酬・税率・既存 DB スキーマは変更しない。検証スロット内のみでライブ検証し、実行前状態へ復元する。
- **並列注意**: `B-283` レーンが `fugu-life` 系モジュールを登録中。本バッチは専用 worktree で分離し、`merge` リースで順次統合する。KantaLab は他レーン共有のためバックアップ＋外科的編集のみ（全体復元禁止）。

---

## 1. 確定仕様（ユーザー選択: B）

| 項目 | いまの値 | 変更後（確定） |
|---|---|---|
| 全7職のレベル範囲 | Lv1〜100（全職常時育成） | **変更なし**（非メインもLv100到達可能） |
| メイン2枠の作業報酬・XP | +20%（12,000 bps） | **変更なし** |
| 非メインの作業XP | 100%（10,000 bps） | **50%（5,000 bps）**（新規） |
| 非メインの作業コイン報酬 | 100%（10,000 bps） | **変更なし**（100%のまま） |
| 依頼の固定XP | 250 / 600 / 1,200 / 500 | **変更なし**（メイン・非メイン共通で満額） |
| Lv40進化技・Lv60マルチ特典 | メイン限定（既存設計・実効果は準備中） | **維持**（既存仕様を明記・UI表示。実効果は準備中と明記） |
| 高Lvマイルストーン報酬 | Lv60=12,000C / Lv80=20,000C / Lv100=35,000C を全職表示 | **Lv60/80/100はメイン限定**。Lv10=1,500C / Lv25=3,500C / Lv40=7,000C は全職のまま |
| メイン切替 | 1日1回無料（有料切替はOFF） | **現行維持**（1日1回無料） |
| 既存のレベル・XP・進行度 | — | **減らさない**。受付済み・保留中の凍結報酬は旧値のまま、以後の新規作業XPから適用 |

- 倍率差: メイン `×1.2` 対 非メイン `×0.5` ＝ **2.4倍**（コイン報酬は従来どおりメイン/非メインで `1.2/1.0` のまま）。
- 非メインの `×0.5` で生じた端数は既存 `xp_carry_rem`（0〜9,999）で繰り越す。既存のメイン `×1.2` 端数繰越と同一機構。
- `life_job_progress` / `life_activity_parents` の DB スキーマは変更しない。`main_bps` カラムは従来どおりコイン倍率（10,000/12,000）を保持し、XP 用は `LifePayoutCalculator.xpBps(isMain)`（5,000/12,000）を新設して区別する（既存凍結行のコイン再計算・過去データ互換を壊さない）。
- **マイルストーン受取機能について**: 現行実装は受取処理自体が未実装（`milestone_claim` は無効）で、状態ページの行は到達時 `CLAIMABLE` 表示のみ。本バッチでは受取機能そのものは追加せず（既存無効状態を維持）、**Lv60/80/100を非メインで到達済みでも `LOCKED` 扱いにするサーバー判定**と、**UIで「メイン限定」と分かる表示**、および将来の受取実装が使える純ルール `isMainOnlyMilestone(level)` / `isMilestoneAllowedForJob(level, isMain)` を追加する。受取機能の実装は別バッチ（B-283/Wave C 等）の範囲。既存プレイヤーで非メインのままLv60/80/100に到達済みの職は、レベル・XPを保持したまま高Lvマイルストーンの表示が `CLAIMABLE` → `LOCKED`（メイン限定）へ変わるため、統合時は変更点として記録する。
- **ユーザー確認済みの範囲**: B選択（非メインXP×0.5・メイン+20%維持・進化/マルチ/高Lv報酬メイン限定）およびメイン切替1日1回維持は、2026-12-19 のユーザー発言「Bがいいな」「一日一回でいいよ そのまま進めて」で確定。依頼リロール・Lv40進化・Lv60マルチ特典の実効果・マイルストーン受取は現行未実装のため、KantaLabの公開文面では「準備中」と明記し、UIでは「メイン限定」表示と実画面での確認を行う（依頼リロールボタン等の既存UIの準備中表示化は本バッチ範囲外・残課題）。

---

## 2. 実装設計

### 2.1 `fugu-life-core`
- `LifePayoutCalculator`:
  - 既存 `NON_MAIN_BPS=10_000` / `MAIN_BPS=12_000` / `mainBps(boolean)` は**コイン倍率用**として維持。
  - 新規 `NON_MAIN_XP_BPS=5_000` / `xpBps(boolean isMain)`（main=12,000 / 非メイン=5,000）を追加。
  - `calculateWorkXp(...)` は `xpBps(isMain)` を使用（`calculateWorkEvent` 経由の `gainedXp`・`xpCarryRem`、および `reservedRune = gainedXp * 30 / 100` が連動）。`calculatePayout` は従来の `mainBps` のまま。
  - 新規 `isMainOnlyMilestoneLevel(int level)`（60/80/100でtrue）と `isMilestoneAllowedForJob(int level, boolean isMain)` を追加。`isMilestoneLevel` は既存どおり全6段階。
- 単体テスト更新: 非メイン作業XPが半分・コインは不変であること、端数繰越、メイン+20%維持、`mainBps` と `xpBps` の分離、マイルストーン純ルール。

### 2.2 `fugu-life`
- `LifeCompanionUiService.buildStatePages` のマイルストーン行:
  - 未達レベル → `status=0`（従来どおり）
  - 到達済みかつ `LifePayoutCalculator.isMainOnlyMilestoneLevel(level)` かつ対象職が非メイン → `status=0`（非表示・ロック扱い）
  - それ以外の到達済み → `status=1`（従来どおり `CLAIMABLE` 表示、受取送信は既存どおり無効）
- 既存 `LifeActivityService` の親行 `main_bps` はコイン倍率用の 12,000/10,000 を保持。新規 `JOB_XP` は新 `xpBps` で算定。既存テストの非メインXP期待値を新仕様へ更新し、メインXP・依頼固定XP・コイン報酬は不変である回帰を追加。
- ライブシナリオ `distribution/live-test/scenarios/b245b-life-slice2b.mjs` の非メインXP期待値（採掘・精錬・醸造・Rune XP）を新仕様へ更新し、コイン報酬（600C/1800C等）・依頼固定XP・国庫0は不変のまま検証。メイン/非メインのライブ検証は可能なら追加ステップまたは overlays でメイン職設定を検証（困難なら単体テストで担保し、シナリオは非メイン半減＋不変項目を厳密検証）。

### 2.3 `fugu-companion-client` / `fugu-companion-fabric`（UI表記）
- スキル＆熟練タブのヘッダー表記を `（メイン +20%）` / `（サブ XP 50%）` に変更（従来の `（メイン）/（非メイン）` を置換）。進化形表示 `Lv40＋メイン` は維持。
- 左ドックのメイン枠表示に `+20%` を明記（収まらない場合はレイアウトを崩さない範囲で表記調整）。
- 実績＆マルチ特典タブ:
  - Lv60/80/100で、対象職が非メインかつ到達済みのロック行は `メイン限定` と表示（それ以外の未達は従来どおり `ロック中`）。
  - フッターに「Lv60/80/100の報酬はメイン限定」を簡潔に表示（既存「安全委託工房はWave4予定」と両立、文字切れ・重なりなし）。
- 既存レイアウト・クリック判定・キー・他タブ・HUDは変更しない。UI文言テスト／画面モデルテストを更新・追加。Visual QA で崩れ・切れ・重なりがないこと。

### 2.4 KantaLab 生活職カード説明の詳細化（外部 Platform）
- `services/mc-live-hub/src/mc_live_hub/catalog/collector.py` の `_CURATED_BATCH_FEATURES["B-245c"]` の `title` / `summary` / `detail` / `specs` を、生活職の内容が初見でも分かる文面へ更新（17枚のメディア・キャプション・既存3ショーケースの構造は不変）:
  - 生活職＝戦わずに稼ぐ7職であること、7職それぞれの仕事内容（採掘師／農林料理師／漁師／鍛冶職人／錬金術師／建築士／探検家）
  - 全7職Lv1〜100、メイン2枠 `作業報酬・XP +20%`、非メイン `作業XP 50%`（コインはそのまま）、依頼固定XPはメイン/サブ共通、Lv40進化・Lv60マルチ・Lv60/80/100マイルストーンはメイン限定
  - 依頼3枠（初級/中級/熟練＋完走ボーナス、02:00更新、受取即時反映、固定XPはメイン/サブ共通、**リロールは準備中**）、5タブ、生活HUD、`/life`・`/life1`・`/life2`・`/hud`・`/menu`
  - 現行で動いている範囲（バニラ行動報酬＋漁師のFuguFishing接続、レベル・メイン2枠のXP/報酬倍率、依頼受取、5タブ、HUD等）と準備中（14アクティブ技の実効果、同意の実スキル接続、Lv40進化・Lv60マルチ特典の実効果、依頼リロール、建築ワンド実施工、修理・錬金共鳴等の実作用、マイルストーン受取機能）を正確に区別して記載。マイルストーンはLv60/80/100がメイン限定ルール（表示・判定に反映済み）、Lv10/25/40は全職対象。受取機能自体は準備中と明記。
- 実装前に Platform 対象ファイルをバックアップ（`%LOCALAPPDATA%\Temp\opencode\b284-kantalab-backup\`）。他レーン変更を保持した外科的編集のみ。
- `tests/test_collector.py` の B-245c 関連期待フレーズ・新規テストを追随。公開安全・禁止語・AI検索への影響なしを確認。`pytest` 全件・`node --check lab.js`・ローカル/公開 API・カード表示を確認。
- 外部 Platform は他レーン共有のため、`:8002` 再起動は B-275/B-278 等の他レーン状態を確認して実施し、`.env` は不変。

---

## 3. 非ゴール
- 14アクティブ技の実効果、同意による実スキル作用、建築ワンド実施工、フィールド修理・錬金共鳴等の実作用。
- マイルストーン受取機能そのものの新規実装。
- 非メインのコイン報酬減額、依頼固定XPの減額、メイン切替回数・有料切替の変更。
- 既存プレイヤーのレベル・XP・進行度の巻き戻し、DBスキーマ変更、本番プレイヤーデータ・`pins.json`・本番サーバー接触。
- 他レーン B-275/B-276/B-278 等の変更・巻き戻し。

---

## 4. 検証・完了ゲート
1. `fugu-life-core` / `fugu-life` の単体テスト全実行 PASS（既知環境依存2件は除外扱い、他失敗0）。`:fugu-life:verifyLifeArtifacts` PASS。
2. `fugu-companion-client` / `fugu-companion-fabric` の関連単体テスト PASS、`:fugu-companion-fabric:compileClientBotJava` PASS。
3. 独立 Read-Only パトロール4体（ember×3＋subq-savant×1）で **P0=0 / P1=0**（指摘修正→再確認）。
4. ライブテスト（slot 予約・`live-test.ps1` 経由）`b245b-life-slice2b`（更新後）**2回連続 PASS**、スロット完全復元を確認。
5. 実クライアント OpenGL（`b245c-life-ui` 可能なら 2 回連続）で `/life` 5タブ・スキル表記・マイルストーン表示を実測し、スクリーンショット＋独立 Visual QA（`gemini-4-neon-high`）PASS。スロット復元。
6. KantaLab `pytest` 全件 PASS・`node --check lab.js` PASS、ローカル/公開 API・カード文面・17メディア HTTP 200/SHA一致・公開 E2E 相当の確認。
7. 監査ログ `docs/audits/2026-12-19-B-284-life-main-sub-verification.md` 作成、計画書 `CLOSED` 化、コミット、`main` 統合（merge lease、他レーン dirty 未接触）、`STATUS.md` / `NEXT-CONTEXT.md` は main 側で統合後更新、片付け。

## 5. 完了条件
- [x] 非メイン作業XP×0.5・メイン+20%・コイン不変・依頼固定XP不変が実装されテストPASS
- [x] Lv60/80/100マイルストーンのメイン限定判定・表示、Lv10/25/40は全職のまま
- [x] UI表記（メイン +20% / サブ XP 50% / メイン限定）が実機で確認可能
- [x] 独立パトロール4体 PASS（P0=0/P1=0）
- [x] ライブテスト2回連続PASS・スロット復元・Visual QA PASS
- [x] KantaLab生活職説明更新・公開反映確認
- [x] 計画書CLOSED化・監査ログ・`main`統合・STATUS/NEXT-CONTEXT更新・片付け

## 6. 実施結果（2026-12-19）

- **単体／静的**: `fugu-life-core` 129・`fugu-life` 462・`fugu-companion-client` 905・`fugu-companion-fabric` 516＝**2,012 tests / 278 suites / 失敗0**、`verifyLifeArtifacts` PASS、`compileClientBotJava` PASS、シナリオ6本 `node --check` PASS。Platform `pytest` **254 passed**・`node --check lab.js` PASS。
- **独立パトロール**: A PASS（P2=2修正）、B PASS（P2=2修正）、C 初回P1=1（`isMainOnlyMilestoneLevel` の厳密一致）→修正→再確認PASS、D 初回P1=2（KantaLabのリロール・Lv40/60実効果の断定）→修正→再確認PASS。最終 **P0=0 / P1=0**。
- **ライブ**: `b245b-life-slice2b`（slot-3）**2回連続PASS**（9/9ステップ・`fuguOrViaErrorCount=0`・非メイン石2XP/精錬4XP・rune1/醸造12XP・rune3、コイン600/1800と依頼固定XP・treasury=0は不変）。
- **実クライアント**: `b245c-life-ui -RequireCompanion` PASS（`20261219-164626-slot-3-p45536-b245c-life-ui`、19/19 host＋7/7 peer、スクリーンショット12枚、`fuguErrors=0`）。`gemini-4-neon-high` Visual QAでスキル「メイン +20%」、左ドック「メイン1 +20%」、フッター「Lv60/80/100はメイン限定」を確認（P0/P1=0、既知の省略P2のみ）。
- **KantaLab公開反映**: 共有 `:8002` を `main` 参照で再起動し、公開 `https://knt5.com/progress/` でカタログ71件・先頭3件（生活職17/戦闘職15/ボス20）・新タイトル/本文・17点・E2E `ok:true` を確認。他Platformサービス（site_hub `:8780` PID 25384/19088）は不変。
- **スロット／保護**: slot-3を2,437ファイルSHA-256一致で完全復元（`ok=2437/diff=0/missing=0/extra=0`）、バックアップ・台帳削除、lease解放。本番・`pins.json`・秘密・人OP名・DBスキーマ未接触。残置P2は検証記録 §3。
