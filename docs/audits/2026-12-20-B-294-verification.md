# B-294 検証記録: 手持ちチケット浮遊演出の実機アニメーション撮影＋KantaLab反映（2026-12-20）

- **状態**: `CLOSED PASS`
- **計画書**: [B-294-GACHA-HELD-TICKET-REAL-CLIENT-KANTALAB](../batches/B-294-GACHA-HELD-TICKET-REAL-CLIENT-KANTALAB.md)
- **設計メモ**: [2026-12-20-B-294-gacha-held-ticket-reveal-design.md](2026-12-20-B-294-gacha-held-ticket-reveal-design.md)
- **ブランチ / worktree**: `feat/b294-gacha-real-client-kantalab` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b294-gacha-kantalab`（基準 `main` `e7b1a2fa`）
- **main 統合**: `251166da`（`feat(B-294)` コミット `fbdb01c2`, `8ed32ca4` を `--no-ff` マージ）
- **実機メディア**: `docs/audits/2026-12-20-B-294-gacha-held-ticket-reveal/`（9メディア＝Animated WebP 2本＋PNG 7枚登録、PNG 11枚・コンタクトシート・manifest・ツール）
- **実機証跡**: `docs/audits/2026-12-20-B-294-evidence/run9|run10/`（report.json・done.flag・client/paperログ・frames-capture-summary）
- **KantaLab 証跡**: `docs/audits/2026-12-20-B-294-kantalab-shots/`（`api-ai-verify-public.json`, `e2e-public/e2e-result.json` とスクリーンショット・QAモンタージュ）
- **ユーザー閲覧用コピー**: `C:\Users\12100f\Desktop\b294-gacha-real-animation\`（`index.html`, `README.md`, WebM/WebP/GIF×2, PNG 11枚, コンタクトシート）

---

## 1. 実装内容

### 1.1 ClientBot 実機シナリオ `gacha-held-ticket-reveal`
- 新規 `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/GachaHeldTicketRevealBotScenario.java`、`FuguClientBotMod.java` に登録、`distribution/scripts/real-client-test.ps1` に既定タイムアウト 300 秒の分岐を追加（他レーン変更なし）。
- 実クライアント OpenGL 上で `fugubot1` が実際に `/gacha ticket give` → ホットバーのガチャチケットを選択 → `keyUse` 右クリック → 開封演出 → `/gacha accept` / `/gacha reroll` / `/gacha reroll cancel` を実行。
- **信号駆動**: ボスバー（`BossHealthOverlay` の `events` を反射）の段階（`✦ ガチャ抽選中…` → `① アイテム確定` → `② エンチャント確定` → `③ レベル抽選中…` → `③ レベル確定`）を単調検出し、3/3/4/3tick 後に主要カットを撮影。スピニング中はチャットをクリア。結果はチャット「受け取る/操作:」検出+8tick で撮影。レジェンダリーは結果確定から 68tick 待って `/gacha reroll` を送信し、メニュー（「やめる/費用:」）検出+3tick で `11-reroll-menu.png` を撮影。
- **環境適応**: `real-client-test.ps1` が RCON で整地・forceload 済みのアリーナ `10000.5,150,10000.5` に留まり（`time set noon`）、200tick ウォームアップ。一人称カメラを毎tick強制（`CameraType.FIRST_PERSON`。Companion 戦闘モードの三人称自動切替に上書きされない）。スキルバーHUDは正規の HUD 配置機能で左上へ退避（`HudPartConfig(0.60f, 0.85f, 0.01f, 0.015f)`）。クライアント更新通知は非表示。
- **中断セッション自己復旧 `RECOVER`**: 前回失敗で残った未完了セッションがあれば `/gacha resume` → 結果 → `/gacha accept` で清算してから通常開封へ進む。無ければ「再開できるガチャはありません」で続行。
- **PASS 条件**: `!chestScreenSeen && commonItemDisplaySeen && legendaryItemDisplaySeen && commonAcceptOk && legendaryAcceptOk && commonResultChatSeen && legendaryResultChatSeen && rerollMenuSeen && screenshots>=11（全非空）`。
- 保護: `fugu-gacha` 本体は無編集。本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は未接触。`keyUse.setDown(false)` は全経路で保証。

### 1.2 実機撮影の実行経過（すべて実クライアント・合成なし）
| run | 結果 | 内容 |
|---|---|---|
| run1 | FAIL | 舞台 12000 が未ロードで落下、固定tick撮影ズレ、`/gacha accept` 早すぎ拒否 |
| run2 | FAIL | 前回中断セッション残存で右クリックが `/gacha resume` 案内になりタイムアウト |
| run3 | PASS | 状態駆動＋RECOVER で PASS するが三人称カメラのプレイヤーモデルが浮遊アイテムを遮蔽 |
| run4 / run5 | PASS×2 | 一人称固定・スピニング中チャットクリア。ただし11のチャットがスキルバーHUD・アクションバーと重なる（Visual QA P1） |
| run6 | PASS | スキルバーHUDを左上退避。11にアクションバー要約が残る |
| run7 / run8 | PASS×2 | 再抽選カット待機を延長。アニメーション中もアクションバーが残る |
| **run9 / run10** | **PASS×2（最終コード）** | `/gacha reroll` 送信を結果確定+68tickへ遅延。11が完全にクリーン、アニメーションも結果保持→クリーンな再抽選メニュー |

### 1.3 実機メディア（run10＝2回連続 PASS の2回目から生成）
- `anim/01-common-reveal.webp`: フレーム 134〜159（26f）・960×638・9.441fps・2.754秒・461,842B・VP8X ANIM。
- `anim/02-legendary-result-reroll.webp`: フレーム 165〜231（67f）・960×638・10.235fps・6.546秒・1,816,860B（≤2MiB）・VP8X ANIM。
- PNG 11枚（1084×720、run10）。KantaLab 登録は 7枚（01 色あせた垂れ苔/①アイテム、02 落下耐性/②エンチャント、03 ③レベル抽選中…、04 Lv.6/③レベル確定、05 コモン結果、10 鞍／火炎耐性 Lv.620/レジェンダリー結果、11 再抽選メニュー）＋アニメ2本＝**計9メディア**。
- `media-manifest.json` に path・SHA-256・fps・秒数・フレーム範囲を記録。`tools/process_media.py` で report 時刻＋timing.tsv から範囲を動的算出して再生成可能。
- Desktop プレビュー: WebM(VP9)・WebP・GIF（2MiB未満）・PNG・コンタクトシート・`index.html`/`README.md`。

## 2. KantaLab 反映（`Platform/services/mc-live-hub`・git 管理外）

- 作業前に `%LOCALAPPDATA%\Temp\opencode\b294-kantalab-backup\` へ対象6ファイルをバックアップ（manifest 付き）。B-243A 完了・main統合・公開確認後に着手。
- `collector.py`: `_CURATED_BATCH_FEATURES` / `_DATES` / `_COMMANDS` / `_SHOT_SPECS` の先頭に `"B-292"` → `feat-gacha-held-ticket-floating-reveal`（play `gacha`、stage `テスト公開中`/`is-blue`、date `2026-12-20`、commands `/gacha`・`/menu`、9メディア、公開文面は日本語・内部ID/ツール名/パスなし）。既存78 curated・B-243A 5カード等は保持（79 curated）。
- `lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` 先頭に新 id 追加。
- `ai_search.py`: `_B292_GACHA_HELD_TICKET_SYNONYMS` を追加（パトロールP2対応で汎用語 `ふわふわ`・`3Dアイテム`・`浮かぶアイテム`・`操作ボタン` は除外）。
- テスト: `tests/test_collector.py`（件数 78→79・先頭一覧更新・B-292専用テスト）、`tests/test_ai_search.py`（B-292 14クエリ＋裸「ガチャ」非展開テスト）を追加。
- 検証: `pytest -q -p no:cacheprovider` **259 passed**、`node --check src/mc_live_hub/web/lab.js` PASS。
- 変更後ハッシュ:
  - `collector.py` `35960131398DBB735592882B7F6932CD5886F4392CDBF86E8EB53AA99080701A`
  - `ai_search.py` `DCA80F4B8C7B66B926FA25A3BFD64544CE57E470C7F124D6B5A9F9A394C5E66A`
  - `lab.js` `F3AFF52870B53452DAAC226D2C74661A6B3D5DCEE762139EF1F06DDE2466ECCF`
  - `lab.css` `C451AF835F8DA89AA4A54AE8E1A6123928C2CD2595400B2A1D0AAC885A7F3483`（不変）
  - `tests/test_collector.py` `4EDA50715835045DB295FD5C8ADE365CCA41EE0CAFB9DD82899FD9F2A54F252D`
  - `tests/test_ai_search.py` `E48DE27CD059793C72C3645658768876952E5EA116DF6B4465078A0BA6B37C9A`

## 3. 公開検証（`https://knt5.com/progress/`・`:8002` 再起動後）

- `:8002` 旧 uvicorn（PID 13388 / 親 37828・起動 00:25:06）停止 → `b280-start-mc-live-hub.ps1` で再起動（新 listener **PID 24048** / pidfile PID 42024・起動 01:09:30）。`site_hub`（PID 19088）は不変。ローカル `/api/lab/catalog` 77件・先頭 B-292（9点）。
- **API/AI検証** `tools/verify_kantalab.py --base https://knt5.com --repo <main>` → `docs/audits/2026-12-20-B-294-kantalab-shots/api-ai-verify-public.json`:
  - `ok=true`、catalog `v-9ac31dabd27dd6ec`・**77 features**・先頭 `feat-gacha-held-ticket-floating-reveal`（index 0）＋B-243A 1〜5が index 1〜5。
  - B-292 9メディア kinds `[animation×2, image×7]`・caption完全一致、全34メディア（B-292 9＋B-243A回帰 25）HTTP 200・Content-Type一致・nosniff・SHA一致・VP8X ANIM。
  - 禁止語ヒット 0。AI検索 **19/19 クエリで top4 かつ 1位**（B-292 14クエリ＋B-243A 回帰5クエリ）。
- **実ブラウザ E2E** `tools/kantalab-e2e-b292.mjs --baseUrl=https://knt5.com` → `docs/audits/2026-12-20-B-294-kantalab-shots/e2e-public/e2e-result.json`:
  - `ok=true`。Desktop 1440×900: カード77件・先頭6件（B-292＋QoL5カード）順序一致、画像欠け0・横はみ出し0。B-292 ドロワー9サムネイル／ライトボックス 1/9〜9/9（アニメ1/9→画像9/9）全ロード、既存5カードも回帰確認。
  - アニメーション一覧「その他のモーション・動画」: 対象14本（B-292 2＋QoL 12）すべて一致・ロード、B-292 2本を個別スクロール撮影（`kantalab-desktop-animations-b292-1/-2.png`）。
  - Mobile 390×844: 1カラム・横はみ出し0・6カード順序一致・各ドロワー（B-292 9枚含む）正常。
  - console/page/http/failedRequest エラーすべて 0。
- **独立 Visual QA（`gemini-4-neon-high`・画像目視）**:
  - R1: FAIL（P1=1: `11-reroll-menu.png` のチャットがスキルバーHUD・アクションバーと重なり読みにくい）→ HUD配置退避・再抽選送信遅延・再撮影で修正。
  - R2: FAIL（P0=1: アニメーション一覧の証跡スクショのスクロール位置に B-292 が写っていない。実メディアP1は解消確認済み）→ E2E に B-292 アニメカード個別スクロール撮影を追加。
  - **R3（最終）: PASS（P0=0 / P1=0 / P2=3）**。P2 は 03 の「…」コントラスト、アニメ開始フレームの直前アクションバー残像（本編支障なし）、Mobile ドロワーのタイトル行数（レイアウト崩れなし）。

## 4. 独立パトロール（Read-Only 4体: Ember Max×3＋SubQ Savant Max×1）

- A（ClientBot シナリオ・安全性）: **PASS**（P0/P1なし。P2: 設計メモと実装の同期→完了記録で同期済み、stage取りこぼし時はFAIL寄り、ItemDisplay 10m判定、tickFinish書込み例外）。
- B（実機証跡・メディア）: **PASS**（P0/P1なし。P2: Desktop GIFサイズ→縮小、検証スクリプトの脆い式→修正、証跡絶対パスはローカル監査のみ）。当時 run4/run5 を審査。最終コードは run9/run10 で同等検証を指揮官が再実施（下記 §5）。
- C（KantaLab 変更）: **PASS**（P0/P1なし。P2: 汎用シノニム4語→除外、収録フォールバックは docs/batches 依存、`top_twelve` 変数名等）。
- D（非破壊・ドキュメント）: 初回 **FAIL**（P0=0・P1=3: KantaLab未公開・E2E/Visual QA証跡なし・main統合/CLOSED未了）→ §3・§5 の完了後に最終再確認（結果は下記に追記）。
- 初回指摘の P1 が示すとおり、パトロールは統合・公開・CLOSED 完了後に最終 PASS を確認する運用とした。

## 5. 最終確認・後片付け

- main 統合 `251166da` 後、main リポジトリで `:fugu-companion-fabric:compileClientBotJava` **BUILD SUCCESSFUL**。
- KantaLab: 公開検証（§3）PASS、`pytest` 259 passed（最終キャプション更新後も再実行）、`node --check lab.js` PASS。
- 保護対象確認: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB/playerdata・`secrets/`・`ai-worker/`・人 OP 名は未接触。他レーンのファイル（B-295 計画書等）は未編集（main の B-295 変更は当方コミットに含めない）。
- slot-3 / gui-client の予約・lease は各実行後に解放済み。Platform `:8002` は新 PID 24048 で稼働。
- **独立パトロールD 最終再確認: PASS（P0=0 / P1=0 / P2は記録済み軽微のみ）**。main統合（`251166da`）・計画書 CLOSED 化・検証記録/STATUS/NEXT-CONTEXT（`f5c68281`）・KantaLab 公開（`:8002` PID 24048・77 features・B-292 index 0・9 shots・メディア HTTP 200/SHA 一致・AI検索1位）・証跡（`api-ai-verify-public.json` `ok=true`・`e2e-result.json` `ok=true`・Visual QA R3 PASS）・保護/非破壊（本番/pins/secrets 未接触、Platform 変更5ファイルのみ・lab.css不変）を独立に再確認し、前回 P1 3件すべて解消を確認。
