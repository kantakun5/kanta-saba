# B-294: 手持ちチケット浮遊演出の実機アニメーション撮影＋KantaLab反映

- **状態**: `CLOSED PASS`（2026-12-20 01:25 JST：実機 run9/run10 2回連続 PASS・実機メディア生成・KantaLab 公開検証/E2E/Visual QA PASS・main 統合 `251166da` まで完了）
- **作成日**: 2026-12-20
- **基準 main**: `e7b1a2fa`（B-292 統合後）
- **ブランチ / worktree**: `feat/b294-gacha-real-client-kantalab` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b294-gacha-kantalab`
- **設計メモ**: [2026-12-20-B-294-gacha-held-ticket-reveal-design.md](../audits/2026-12-20-B-294-gacha-held-ticket-reveal-design.md)
- **対象モジュール**: `fugu-companion-fabric`（新規 ClientBot 実機シナリオ＋登録）、`distribution`（`real-client-test.ps1` タイムアウト／撮影パイプライン）、`docs`（計画・検証・実機メディア・証跡）、KantaLab `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（共有・git 管理外、変更前バックアップ）
- **保護境界**: 本番 `26.2 - コピー`、`pins.json`、本番 DB/playerdata、`secrets/`、`ai-worker/`、人 OP 名は未接触。KantaLab は作業前にバックアップし、他レーン（B-243A 等）の Platform 変更を壊さない。作業ブランチで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は編集しない。
- **他レーン重複**: `B-287` が `FuguClientBotMod.java` を編集（`AdventureGuideUiBotScenario` 登録）しているため、登録ブロックは既存分岐と重ならない位置（`b238-trader-ui` 付近）へ追加してマージ衝突を避ける。`B-243A` は KantaLab Platform を編集中のため、Platform 編集・サービス再起動は B-243A の作業完了/公開反映を確認してから行う。

---

## 1. ユーザー依頼（2026-12-20）

> 「実機アニメーション見せて それカンタラボに反映」

- B-292（手持ちチケット右クリック単体引き：チェストUI廃止・浮遊3Dアイテム・レベル溜め・下部クリックボタン）の**実際の Minecraft クライアント（Fabric Companion ClientBot / OpenGL）**で動く演出を連続フレーム撮影し、アニメーションとしてユーザーへ提示する。
- その実機アニメーションと実機スクリーンショットを **KantaLab（`Platform/services/mc-live-hub` / `https://knt5.com/progress/`）** に新フィーチャーとして反映する。

## 2. ゴール / 非ゴール

### ゴール
1. **実機シナリオ新規** `gacha-held-ticket-reveal`（`GachaHeldTicketRevealBotScenario`）:
   - `slot-3` の検証サーバー（B-292 版 `FuguGacha.jar` 配備済み）へ実クライアントで参加。
   - `fugubot1` にコモンチケット付与→右クリック→実機描画で浮遊アイテム・3段階タイトル・ボスバー・レベル溜め・結果チャット/下部ボタンを連続フレーム（`FUGU_BOT_FRAMES_DIR`）＋主要カット静止画で取得。
   - `/gacha accept` で受取確認、レジェンダリーチケットでも同様に撮影、`/gacha reroll` メニュー表示→`/gacha reroll cancel`→`/gacha accept` を確認。
   - PASS 条件: チェスト画面が一度も開かない／`Display.ItemDisplay` が演出中にクライアント側で観測できる／主要スクリーンショットが取得できる／`/gacha accept` でチケット消費・景品取得／サーバーログに新規エラーがない／`reportPass=true`・`fuguErrors=0`。
2. **実機メディア**を `docs/audits/2026-12-20-B-294-gacha-held-ticket-reveal/` に保存（Animated WebP 1本＋主要 PNG カット、実機アニメーションは 960×540 目安・12〜15fps・ループ・軽量）。ユーザー閲覧用コピーを `C:\Users\12100f\Desktop\b294-gacha-real-animation\` にも出力（WebM/WebP/GIF/PNG）。
3. **KantaLab 反映**: 新フィーチャーカード（最上位）を追加（`collector.py` `_CURATED_BATCH_FEATURES` / `_DATES` / `_COMMANDS` / `_SHOT_SPECS`、`lab.js` `SHOWCASE_MEDIA_FEATURE_IDS`、`ai_search.py` シノニム、`tests/test_collector.py` / `tests/test_ai_search.py` 更新）。`pytest` 全件・`node --check lab.js`・ローカル/公開カタログ/メディア HTTP 200/Content-Type/nosniff/バイト一致・AI検索・Playwright E2E（Desktop/Mobile）・独立 Visual QA を PASS し、共有 `:8002` を再起動して `https://knt5.com/progress/` に反映する。
4. 独立パトロール（Read-Only 4 体）で ClientBot シナリオ・KantaLab 変更・証跡・非破壊を確認し P0/P1=0。ドキュメント・証跡を整備し `main` へ統合。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。

### 非ゴール
- ゲーム本体（`fugu-gacha` 等）の挙動・見た目・確率・価格の変更（B-292 実装は変更しない）。
- 本番サーバー・`pins.json`・本番 DB・Companion 配布物の変更。
- KantaLab の既存機能・既存メディア・B-243A 等他レーンのショーケースの削除・改変（先頭への新規1件追加と最小限のテスト/検索追随のみ）。
- 実機クライアント以外の合成プレビューを実機として扱うこと（B-292 の既存仕様再現プレビューは実機撮影と明確に区別する）。

## 3. 実装概要（詳細は設計メモ）

### 3.1 ClientBot シナリオ `GachaHeldTicketRevealBotScenario`（実装確定）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/GachaHeldTicketRevealBotScenario.java` 新規、`FuguClientBotMod.java` に `"gacha-held-ticket-reveal"` 登録、`distribution/scripts/real-client-test.ps1` の既定タイムアウトを 300 秒へ。
- 実クライアントの実コマンド（`/gacha resume`・`/gacha ticket give`・`/gacha accept`・`/gacha reroll` 等）と `keyUse` 右クリックで実演出を発火。**固定 tick ではなくクライアント観測駆動**で撮影する: ボスバー反射（`BossHealthOverlay` の `events`→`getName()`）で段階（抽選中→①→②→③溜め→③確定）を単調判定し検出から 3/3/4/3tick 後に主要カット、結果チャット「受け取る/操作:」検出+8tick で結果カット、再抽選メニュー「やめる/費用:」検出+3tick で `11-reroll-menu.png`。連続フレームは既存 `FrameCaptureRecorder`（`FUGU_BOT_FRAMES_DIR` / `FUGU_BOT_FRAMES_FPS`）で取得。
- ウォームアップ: `real-client-test.ps1` が RCON で forceload・整地済みのアリーナ `10000.5,150,10000.5` に留まり（`time set noon`）、200tick 待機して冷間 TPS 低下を吸収。一人称カメラを毎tick固定（`CameraType.FIRST_PERSON`）。スキルバーHUDは正規のHUD配置で左上へ小さく退避。スピニング中はチャットクリアで右クリック直後の通知を結果画面に残さない。`/gacha reroll` は結果確定から68tick（約3.4秒）後に送信し、結果タイトル・アクションバー要約が消えてから再抽選メニューを表示・撮影する。
- 中断セッション自己復旧 `RECOVER`: `/gacha resume` で前回失敗の未完了セッションがあれば復旧開封→結果→`/gacha accept` で清算し、なければ「再開できるガチャはありません」で通常開封へ進む。
- クライアント側検証: `client.gui.screen() == null`（チェスト画面非表示）、`Display.ItemDisplay` の存在、`/gacha accept` 後のインベントリ変化（チケット0・アイテム1以上）、`report.json`/`summary.json` の PASS。

### 3.2 実機撮影・エンコード（実績）
- 実機実行: `real-client-test.ps1 -Scenario gacha-held-ticket-reveal -Target <slot-3> -RequireCompanion -TimeoutSec 300 -EstimateMinutes 25`（slot-3 + gui-client を予約）。実行経過: run1/run2 FAIL（未ロード舞台・固定tickズレ・中断セッション残存）→ run3 PASS（三人称カメラで遮蔽）→ run4/run5 PASS → Visual QA P1 対応（スキルバーHUD左上退避・再抽選送信を結果68tick後へ）→ run6〜run8 PASS → **最終コードで run9 PASS・run10 PASS（2回連続 PASS）**。
- 撮影環境変数: `FUGU_BOT_FRAMES_DIR=<temp>\b294-frames-run10`、`FUGU_BOT_FRAMES_FPS=15`（15fps指定・実効約10fps）。run9=249f / run10=242f、errors=0。
- 連続フレーム（run10）から **実機アニメーション** Animated WebP 2本（960×638・9.441fps・2.754秒／10.235fps・6.546秒、2MiB未満）と WebM/GIF（ユーザー提示用）を生成。主要カット PNG 11枚（1084×720）を保存し、うち7枚＋アニメ2本＝計9メディアを KantaLab 登録。
- 証跡を `docs/audits/2026-12-20-B-294-evidence/run9|run10/` へ保存（report.json・done.flag・ログ・frames-capture-summary）。

### 3.3 KantaLab 反映（実績）
- B-243A の Platform 変更完了（main 統合・公開確認済み）を確認し、編集直前に `collector.py` / `ai_search.py` / `lab.js` / `lab.css` / テストを `%LOCALAPPDATA%\Temp\opencode\b294-kantalab-backup\` へバックアップ（manifest 付き）。
- `collector.py`: 先頭に `B-292` カード（id `feat-gacha-held-ticket-floating-reveal`、play `gacha`、実機アニメーション2本＋実機スクリーンショット7枚の specs、公開コマンド `/gacha`・`/menu`）。既存 78 curated・B-243A 5 カード・B-274 等は保持（79 curated）。
- `lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` 先頭に新 id を追加。
- `ai_search.py`: ガチャ演出・手持ちチケット・右クリック・浮遊アイテム・3段階開示・レベル溜め・再抽選ボタン等のシノニム追加（汎用語4語はパトロールP2対応で除外、既存クエリ非破壊）。
- テスト: `pytest -q -p no:cacheprovider` **259 passed**、`node --check lab.js` PASS、ローカル一時起動 API/メディア検証、実ブラウザ E2E（Desktop/Mobile）、独立 Visual QA。
- 共有 `:8002` 再起動後、公開 `https://knt5.com/progress/` のカタログ先頭カード・全メディア HTTP 200/SHA 一致・AI検索・E2E を確認（結果は検証記録へ追記）。

## 4. 検証計画

1. `:fugu-companion-fabric:compileClientBotJava` PASS、`real-client-test.ps1` 構文確認。
2. 実機 `gacha-held-ticket-reveal` **2 回連続 PASS**（`slot-3`、実クライアント/Companion ゲート/`fuguErrors=0`/`reportPass=true`）、主要 PNG と連続フレーム取得、実機メディア生成。
3. 独立パトロール 4 体（Ember×3＋Savant×1）で ClientBot シナリオ・実機証跡/メディア・KantaLab 変更・ドキュメント/非破壊を確認、P0/P1=0。
4. KantaLab: `pytest` 全件 PASS、`node --check`、ローカル/公開 API・メディア検証、AI検索、Playwright E2E（Desktop 1440×900 / Mobile 390×844）、独立 Visual QA（`gemini-4-neon-high`）。
5. `main` 統合（実機メディア・docs・ClientBot コード）→ KantaLab Platform 変更は main のメディアパスを参照して適用・`:8002` 再起動。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。
6. 保護対象（本番・`pins.json`・秘密・本番 DB・人 OP 名）非接触。KantaLab バックアップ保存。

## 5. 完了結果（2026-12-20）

- **成果物**: 実機シナリオ `gacha-held-ticket-reveal`（`GachaHeldTicketRevealBotScenario.java`、`FuguClientBotMod` 登録、`real-client-test.ps1` 300秒分岐）。実機メディア `docs/audits/2026-12-20-B-294-gacha-held-ticket-reveal/`（Animated WebP 2本＋PNG 11枚、KantaLab 登録9点）、証跡 `docs/audits/2026-12-20-B-294-evidence/run9|run10/`。Desktop 閲覧用 `C:\Users\12100f\Desktop\b294-gacha-real-animation\`。
- **実機検証**: `slot-3` で最終コード **run9 PASS・run10 PASS（2回連続 PASS）**（`reportPass=true`・`fuguErrors=0`・`chestScreenSeen=false`・両開封で `ItemDisplay` 検出・両 `/gacha accept` 成功・結果チャット/操作ボタン・再抽選メニュー・段階 `0,1,2,3,4`・スクリーンショット 11/11）。`compileClientBotJava` は統合後 main でも BUILD SUCCESSFUL。
- **メディア**: run10 から `anim/01-common-reveal.webp`（26f・960×638・9.441fps・2.754秒・461,842B）と `anim/02-legendary-result-reroll.webp`（67f・960×638・10.235fps・6.546秒・1,816,860B）を生成（VP8X ANIM・2MiB未満）。静止画の実内容は 01 色あせた垂れ苔、02 落下耐性、04 Lv.6、05 コモン結果、10 鞍／火炎耐性 Lv.620、11 再抽選メニュー。
- **KantaLab**: `collector.py`/`lab.js`/`ai_search.py`/テストへ B-292 カード（`feat-gacha-held-ticket-floating-reveal`、9メディア）を追加。`pytest` **259 passed**・`node --check` PASS。`:8002` 再起動（新 PID 24048）後、公開 `https://knt5.com/progress/` で **カタログ77件・先頭 B-292 index 0**、B-292 9＋既存QoL 25＝**34/34メディア HTTP 200/SHA一致**、**AI検索 19/19 で1位**、**公開 E2E `ok=true`**（Desktop/Mobile・ドロワー9点・ライトボックス1/9〜9/9・アニメーション一覧に B-292 2本・エラー0）、**独立 Visual QA 最終 PASS（P0=0/P1=0/P2=3）**。
- **独立パトロール**: Ember Max×3＋SubQ Savant Max×1。A/B/C **PASS**（P0/P1=0、P2は同期・修正済み）、Dは初回 FAIL（未公開・証跡・統合未了のP1）→ 完了後の最終再確認で **PASS**。詳細は [検証記録](../audits/2026-12-20-B-294-verification.md)。
- **保護・非破壊**: 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名未接触。KantaLab はバックアップ `%LOCALAPPDATA%\Temp\opencode\b294-kantalab-backup\` 保存済み。`fugu-gacha` 本体・B-243A 5カード・他レーンファイルは不変。
- 残 P2（非ブロッキング）: 03 の「…」コントラスト、アニメ開始フレームの直前アクションバー残像、Mobile ドロワーのタイトル行数、独立パトロールの軽微所見（検証記録参照）。
