# B-294 設計メモ: 手持ちチケット浮遊演出の実機アニメーション撮影＋KantaLab反映

- 作成日: 2026-12-20
- 計画書: [B-294-GACHA-HELD-TICKET-REAL-CLIENT-KANTALAB.md](../batches/B-294-GACHA-HELD-TICKET-REAL-CLIENT-KANTALAB.md)
- 対象: `fugu-companion-fabric`（ClientBot 新規シナリオ＋登録）、`distribution/scripts/real-client-test.ps1`、`docs`、KantaLab `Platform/services/mc-live-hub`
- 検証記録: [2026-12-20-B-294-verification.md](2026-12-20-B-294-verification.md)

## 1. 実機シナリオ `gacha-held-ticket-reveal`（実装確定版）

- クラス: `dev.fugu.companion.bot.GachaHeldTicketRevealBotScenario`（`fugu-companion-fabric/src/clientBot/java/...`）
- 登録: `FuguClientBotMod` の `b238-trader-ui` 分岐群の直後・`b234b-tv-showcase` の直前に独立ブロックで追加（B-287 の `adventure-guide-ui` 分岐と非重複）。`real-client-test.ps1` は `chat-input-ui` の直後に既定タイムアウト 300 秒の分岐を1行追加。
- 検証スロット: `slot-3`（B-292 実装済み `FuguGacha.jar`、SHA-256 `1FA0605A3A3F1B1E48DA86A4CB03D479599E4D2DE93653374C7BA8136DF91CC1`）。実行は `real-client-test.ps1 -Scenario gacha-held-ticket-reveal -Target <slot-3> -RequireCompanion -TimeoutSec 300 -EstimateMinutes 25`。
- **信号駆動のステートマシン**（`HARD_TIMEOUT_MS = 180_000L`、全フェーズに上限あり）:
  1. **WAIT_JOIN**: ワールド参加・画面なし待ち（最大400tick）。`PackConfirm` は閉じる。チャット/トースト/クライアント更新通知（`CompanionHudState.setClientUpdateNotice("")`）をクリアし、`clear`・`gamemode survival`・`effect clear`・`time set noon`・`weather clear`・`tp <user> 10000.5 150 10000.5 0 0` を送信。**`real-client-test.ps1` が RCON で forceload・整地済みのアリーナ（9990..10010、床 y=149）に留まる**（独自 fill なし）。200tick（約10秒）ウォームアップして冷間 TPS 低下を吸収。
  2. **RECOVER**: 前回中断で残った未完了セッションを自己復旧する。`/gacha resume` を送信し、「再開できるガチャはありません」なら `recover_none` で次へ。「未完了のガチャがあります — /gacha resume」等の復旧開封は結果チャット「受け取る」検出→`/gacha accept`→アイテム付与を待ち `recover_pending` として通常開封前に清算（最大700tick／accept待ち200tick）。「要復旧」は即失敗。
  3. **COMMON**: チャットクリア→`gacha ticket give common 1 <user>`→ホットバーの `PAPER` チケット（表示名「ガチャチケット」優先）を選択→右クリック直前にチャットクリア→`keyUse.setDown(true)` 1tick→`setDown(false)`。
  4. **LEGENDARY**: 同様に `gacha ticket give legendary 1 <user>`→選択→チャットクリア→右クリック。
- **演出の観測と撮影（固定 tick ではなくクライアント観測駆動）**:
  - クライアントの一人称カメラを毎tick強制（`CameraType.FIRST_PERSON`。Companion の戦闘モード自動三人称切替に上書きされない）。参加時に `CombatClientSettings.setHudLayout(HudPart.SKILL_BAR, 0.60f / 0.85f / x=0.01 / y=0.015)` で正規のHUD配置機能によりスキルバーを左上へ小さく退避し、チャットと重ならないようにする。
  - 毎tick `client.gui.screen()` が null か（`PackConfirm` 除く）を確認し、非null なら `chestScreenSeen=true`。`client.level.entitiesForRendering()` の `Display.ItemDisplay`（10m以内）を検出し `commonItemDisplaySeen` / `legendaryItemDisplaySeen` を立てる。
  - `BossHealthOverlay` の `events` を反射し各ボスバーの `getName()` を読む。段階を単調判定（最高優先から）: `③ レベル確定`=4、`③ レベル抽選中…`(U+2026)=3、`② エンチャント確定`=2、`① アイテム確定`=1、`ガチャ抽選中`=0。
  - stage 1〜4 は初回検出 tick から **3 / 3 / 4 / 3 tick** 後に主要カットを撮影（タイトルのフェードイン後・保持中に合わせる）。スピニング段階（stage 0、未確定）は毎tickチャットをクリアし、右クリック直後の自動通知を結果画面に残さない。
  - 結果はチャット「受け取る」または「操作:」を検出し、**+8 tick** 後に結果カットを撮影。共通開封は次tick `/gacha accept` を送信し、最大200tickで `countTicketItems==0 && countAllItems>=1` を確認して `commonAcceptOk`。レジェンダリーは結果確定から **68 tick（約3.4秒）待って**（結果タイトル・アクションバー要約の消滅を待つ）から `/gacha reroll` を送信し、チャット「やめる」または「費用:」検出 → **+3 tick** で再抽選メニューを撮影 → `/gacha reroll cancel` → 4tick → `/gacha accept` → 最大200tickで `legendaryAcceptOk`。
  - カット: コモン `01-common-item.png`(stage1) / `02-common-enchant.png`(2) / `03-common-level-tease.png`(3) / `04-common-level-reveal.png`(4) / `05-common-result.png`(結果)。レジェンダリー `06-legendary-item.png`〜`09-legendary-level.png` / `10-legendary-result.png` / `11-reroll-menu.png`。Screenshot は in-flight 管理中は状態機械を一時停止し、失敗は `fuguErrors` に記録して FAIL レポート。
  - `keyUse.setDown(false)` は cleanup/finish/fail の全経路で保証。終了時は `clear`・`effect clear`・チャット/トーストクリアのみ（アリーナは壊さない）。
- PASS 条件: `!chestScreenSeen && commonItemDisplaySeen && legendaryItemDisplaySeen && commonAcceptOk && legendaryAcceptOk && commonResultChatSeen && legendaryResultChatSeen && rerollMenuSeen && screenshots.size() >= 11 && 全PNGが非空`。
- report.json / summary.json / done.flag に既存シナリオ準拠の形式で出力。追加メトリクス: `commonResultChatSeen`, `legendaryResultChatSeen`, `rerollMenuSeen`, `commonStagesSeen`, `legendaryStagesSeen`, `commonBarTexts`, `legendaryBarTexts` と各時刻。

### 1.1 演出タイムライン（B-292 実装値・参考）
- 通常(44t): item 8t / enchant 17t / tease 26t / levelReveal 34t / finish 43t。最高峰(60t): levelReveal 44t / finish 59t。タイトル保持: 段階 80/280/90ms、溜め 100/500/150ms、Lv 100/280/100ms、結果 250/1900/500ms。ボスバー: `✦ ガチャ抽選中…`→`① アイテム確定`→`② エンチャント確定`→`③ レベル抽選中…`→`③ レベル確定`。

## 2. 実機撮影・実機メディア（実績）

- 実行経過: run1（12000 未ロード舞台で落下・固定tickズレで FAIL）→ run2（前回中断セッション残存で FAIL）→ run3（状態駆動＋RECOVER で PASS だが三人称カメラのためプレイヤーモデルが浮遊アイテムを遮蔽）→ run4 PASS・run5 PASS（一人称固定・スピニング中チャットクリア、2回連続 PASS）→ run6 PASS（Visual QA P1 対応でスキルバーHUDを左上退避）→ run7 PASS・run8 PASS（再抽選カット待機を延長した版）→ 再抽選送信自体を結果68tick後に遅らせる最終方式へ変更 → **run9 PASS・run10 PASS（最終コードで2回連続 PASS、`recover_none`）**。
- 最終証跡: `docs/audits/2026-12-20-B-294-evidence/run9/`・`run10/`（`report.json`, `done.flag`, `client.stdout.log`, `paper.stdout.log`, `frames-capture-summary.txt`）。run9=249フレーム/errors=0、run10=242フレーム/errors=0（15fps指定・実効約10fps）。`distribution/spikes/evidence/real-client/` 配下の実行ログは git 管理外。
- メディア生成: `docs/audits/2026-12-20-B-294-gacha-held-ticket-reveal/tools/process_media.py`（report 時刻＋timing.tsv からクリップ範囲を動的算出）。**run10 の連続フレーム・静止画のみ**を素材に使用。
  - `anim/01-common-reveal.webp`: フレーム 134〜159（26f）・960×638・9.441fps・2.754秒・461,842B。
  - `anim/02-legendary-result-reroll.webp`: フレーム 165〜231（67f）・960×638・10.235fps・6.546秒・1,816,860B（≤2MiB）。
  - 静止画 PNG 11枚（1084×720、run10）。うち KantaLab 登録は 7枚（01〜05, 10, 11）で、計9メディア（anim 2＋img 7）。登録カットの実内容: 01 色あせた垂れ苔（①アイテム）、02 落下耐性（②エンチャント）、03 ③レベル抽選中…（経験値瓶）、04 Lv.6（③レベル確定）、05 コモン結果、10 鞍／火炎耐性 Lv.620（レジェンダリー結果）、11 再抽選メニュー。
  - `media-manifest.json` に path・SHA-256・fps・秒数・フレーム範囲、`contacts/contact-b292.jpg` にコンタクトシート。
- ユーザー閲覧用コピー: `C:\Users\12100f\Desktop\b294-gacha-real-animation\`（`index.html`, `README.md`, WebM/WebP/GIF×2, PNG 11枚, コンタクトシート）。

## 3. KantaLab 反映（実装確定版）

- 変更前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b294-kantalab-backup\`（collector.py / ai_search.py / lab.js / lab.css / tests/test_collector.py / tests/test_ai_search.py と SHA-256 manifest）。
- `collector.py`: `_CURATED_BATCH_FEATURES` / `_CURATED_BATCH_DATES` / `_CURATED_BATCH_COMMANDS` / `_CURATED_BATCH_SHOT_SPECS` の先頭に `"B-292"`（id `feat-gacha-held-ticket-floating-reveal`、play `gacha`、stage `テスト公開中`/`is-blue`、date `2026-12-20`、commands `/gacha`・`/menu`、メディア9点: anim2→img7）。既存の B-243A 5カード・他カードは不変。
- `lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` 先頭に新 id を追加。
- `ai_search.py`: `_B292_GACHA_HELD_TICKET_SYNONYMS` を追加し `_SYNONYM_GROUPS` 末尾へ登録。汎用語の誤爆を避けるため `ふわふわ`・`3Dアイテム`・`浮かぶアイテム`・`操作ボタン` は除外（パトロールC P2対応）。
- テスト: 既存件数 78→79、先頭一覧更新、B-292 専用テスト（collector: 9メディア配信・kind・caption・禁止語・必須語、ai_search: 14クエリ＋裸「ガチャ」非展開）を追加。`pytest -q -p no:cacheprovider` **259 passed**、`node --check lab.js` PASS。
- 公開検証: `tools/verify_kantalab.py`（カタログ・34メディア HTTP/Content-Type/nosniff/SHA/VP8X ANIM・B-243A 25メディア回帰・AI検索19クエリ・禁止語）と `tools/kantalab-e2e-b292.mjs`（Desktop 1440×900 / Mobile 390×844 のカード・ドロワー・全9メディア・ライトボックス・アニメーション一覧・回帰5カード）。結果は `docs/audits/2026-12-20-B-294-kantalab-shots/` と検証記録に保存。`:8002` 再起動後にローカル/公開 `https://knt5.com/progress/` を確認。
