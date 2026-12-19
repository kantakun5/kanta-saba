# B-268: チャット ボイスメッセージ（B-261）の KantaLab ショーケース反映

- **状態**: `CLOSED PASS`（2026-12-19。KantaLab 公開反映・main 統合 `c8628aa1`・PASS。詳細は [検証記録](../audits/2026-12-19-B-268-verification.md) / [Visual QA](../audits/2026-12-19-B-268-visual-qa.md)。Dot 監査は計画書提出済み・結果未返却）
- **作成日**: 2026-12-19
- **関連**: [B-261-CHAT-VOICE-MESSAGES.md](./B-261-CHAT-VOICE-MESSAGES.md) / [B-263-KANTALAB-COOKING-GATHERING.md](./B-263-KANTALAB-COOKING-GATHERING.md) / [B-247-KANTALAB-COOKING-SHOWCASE.md](./B-247-KANTALAB-COOKING-SHOWCASE.md)
- **対象モジュール**: `docs`（計画・監査・検証記録）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外のため直接反映）
- **作業ブランチ / worktree**: `feat/b268-kantalab-voice-chat` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b268-kantalab-voice-chat`
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コード（B-261 実装済み）は触らない。他レーンの KantaLab 変更（B-264 Fugu Map・B-267 作物/調理アニメーション）を削除・上書きしない。

---

## 1. ゴール / 非ゴール

### ゴール
1. B-261 で実装・検証済みの **チャット ボイスメッセージ（MC↔Discord 双方向）** を KantaLab の公開カタログへ最上位のプレイヤー向けショーケースとして追加する。
2. 公開メディアは実クライアント OpenGL 検証 run2 の **クリーンな 4 枚**（`01-chat-voice-button` / `02-recording` / `03-preview` / `04-preview-playing`）の **16:9 下部トリミング版**（1084×610）を使う。VLM 事前点検で 01〜04 は実在プレイヤー名・ボット名・内部コード・デバッグ行なしを確認済み。05〜08 は `fugubot1`・`DISCORD_DISABLED` 露出のため**公開メディアに使わない**（監査証跡のみ）。
3. `mc-live-hub` のカタログ／検索／コマンド辞書／仕様カード／Web UI オーバーレイ／テストを更新し、`pytest` 全件・`node --check lab.js`・実サービス再起動・ローカル／公開 API・実ブラウザ E2E・Visual QA を PASS させる。

### 非ゴール
- ゲーム側コード・数値・機能・リソースパック・本番・`pins.json` の変更。
- B-261 以外の未反映バッチの KantaLab 反映。
- 新しいアニメーション WebP の生成（静止画 4 枚のみ。`SHOWCASE_MEDIA_FEATURE_IDS` は変更しない）。
- Platform の他サービス・cloudflared・`.env` の変更。

---

## 2. 実装設計（外部 `Platform/services/mc-live-hub`）

### 2-1. 公開メディア（じさくリポジトリ・16:9 下部トリミング版）
- 実クライアント確認 run2 の 01〜04（元 1084×720）から下部 610px（1084×610 = 16:9）を切り出した公開用コピーを `docs/audits/2026-12-19-B-268-kantalab-voice-shots/` に保存して参照する（部分集合・再圧縮なし。元画像は `docs/audits/2026-12-19-B-261-evidence/real-client-run2/` に保持）。05〜08 は公開しない。
- カード右下の「全4枚」バッジとドロワー右下の「クリックで拡大」ヒントが「声」「絵」ボタンに重ならないよう、B-261 機能限定クラス `is-voice-chat` で両オーバーレイを右上へ退避する。
- キャプションは今回追加されたボイス UI の実写（画面下部の切り出し）として録音→プレビュー→再生の流れを正確に説明する（`fugubot1` 等の語は書かない）。

### 2-2. `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` 先頭に `"B-261"` を追加:
  - `id="feat-chat-voice-messages"`, `play="social"`, `stage="テスト公開中"`, `stage_class="is-blue"`
  - `title`: 「チャットでボイスメッセージ！最大30秒を録音してそのまま送信・Discord連携にも対応（声ボタン）」
  - `summary` / `detail` / `specs` は一般プレイヤー向け日本語。内部語（バッチID・モジュール名・`MediaGateway`・`Companion`・`fugubot`・ポート・`Webhook`・`トークン` 等）を書かない。
  - 内容: チャット入力欄の「声」ボタン→最大30秒録音（30秒で自動停止・停止/取消）→停止後プレビュー（波形・再生/停止・送信・破棄）→Minecraftチャットの `[ボイス] 名前 ▶ m:ss` 行＋Discord連携チャンネルへボイスメッセージ送信（Discord未設定時はゲーム内のみ）。Discord側からのボイスメッセージ受信は「（テスト公開中）」と留保。クリックで本人だけに再生（自動再生なし・同時1件・停止ボタン・画面を閉じる/切断/ワールド移動で停止）。7日保存で期限切れは再生不可、送信間隔10秒、全員送信可、画面を閉じたら録音/プレビュー破棄。未検証の実マイク/実Discord受信は「テスト公開中」表現に留める。
- `_CURATED_BATCH_DATES["B-261"] = "2026-12-19"`。
- `_CURATED_BATCH_COMMANDS["B-261"] = ("/media",)`（既存 `/media` コマンド辞書の説明を「画像・音楽・ボイスメッセージの共有とプレビュー機能」へ更新し、チップにボイス案内を追加。usage は `/media` のまま）。
- `_CURATED_BATCH_SHOT_SPECS["B-261"]` にクリーン 4 枚（下記）とキャプションを登録。05〜08 は登録しない。
  1. `docs/audits/2026-12-19-B-268-kantalab-voice-shots/01-chat-voice-button.png` — チャット入力欄右の「声」ボタン
  2. `docs/audits/2026-12-19-B-268-kantalab-voice-shots/02-recording.png` — 録音中（● 0:00 / 0:30・停止・取消）
  3. `docs/audits/2026-12-19-B-268-kantalab-voice-shots/03-preview.png` — プレビュー（波形・再生/送信/破棄・0:03）
  4. `docs/audits/2026-12-19-B-268-kantalab-voice-shots/04-preview-playing.png` — プレビュー再生中（■ 停止へ切替）
- `_collect_rates`:
  - `has_voice_chat = _has_batch("B-261*.md")` を追加（既存 early-return 条件にも追加）。
  - `rate-voice-chat-message`: 最大30秒・送信間隔10秒・7日保存、プレビュー（再生/送信/破棄）、Discord未設定時はゲーム内のみ。
  - `rate-voice-chat-playback`: クリックした本人だけに再生・自動再生なし・同時1件・停止操作・画面クローズ/切断/ワールド移動で停止、対象は公開チャットの音声。

### 2-2b. `src/mc_live_hub/web/lab.js` / `lab.css`
- B-261 機能（`feat-chat-voice-messages`）限定で wrapper/section に `is-voice-chat` クラスを付与し、`.feature-thumb-badge`（全4枚）と `.drawer-gallery-zoom-hint`（クリックで拡大）を右上へ移動（右下の「声」「絵」ボタンを隠さない）。他機能・アニメーション・ライトボックスは不変。

### 2-3. `src/mc_live_hub/services/ai_search.py`
- ボイスメッセージ用シノニムグループ `_VOICE_CHAT_SYNONYMS` を追加し `_SYNONYM_GROUPS` へ組込み: `ボイスメッセージ` / `ボイス` / `音声メッセージ` / `音声チャット` / `録音` / `マイク` / `声で送る` / `声ボタン` / `ボイス再生` / `クリック再生` / `Discordに音声` / `/media` 等。
- ボイス固有複合語 `_VOICE_CHAT_SPECIFIC_SYNONYMS` が成立したとき、`再生` 由来のジュークボックス／サウンドボード群を展開しない（Fugu Map 同型の抑制）。裸の「再生」「音楽」「ジュークボックス」等の既存検索は非破壊。
- ひらがな正規化に `ぼいす` / `ろくおん` / `おんせい` / `まいく` / `こえぼたん` / `ぼいすめっせーじ` 等を追加（既存検索を壊さない最小限）。
- 公開安全（禁止語・内部語・URL/ポートなし）を維持。

### 2-4. テスト（`tests/test_collector.py`, `tests/test_ai_search.py`）
- curated 件数は最終実数に合わせる（最終: 辞書 66 件・`_MAX_CURATED_FEATURES=80`・実カタログ公開 64 件は既存バッチの md 不在分を除くため。B-261 は先頭1位）。
- 新規 `test_collector_b261_voice_chat_curated_and_shots`: 一時リポジトリ（B-261 のみ）で `features[0].id == "feat-chat-voice-messages"`、日付、キー文言、関連コマンド `/media`、4 メディアの HTTP 200・`image/png`・nosniff、2 仕様カード、specs 4 件、公開安全（禁止語・内部語・ポート）を検証。PNG は B-264 方式の base64 1×1 PNG を temp repo に書き込むポータブル方式（実バイトは検証記録の verify-api で一致確認）。
- 新規 `test_ai_search_voice_chat_synonyms_match_and_stay_public_safe`: 競合フィーチャ（ジュークボックス/サウンドボード）を含む一時カタログで「ボイス再生」「クリック再生」「ぼいすめっせーじ」「voice」等が `feat-chat-voice-messages` に1位で一致し公開安全違反ゼロ、既存クエリ非破壊を検証。
- 実行: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider` 全件（**246 passed**）、`node --check web/lab.js` PASS。

### 2-5. 並列レーン配慮（重要）
- 同一 Platform ファイルを **B-264（feat/b264-kantalab-fugu-map）** と **B-267（feat/b267-kantalab-crop-cooking-animations）** が並行編集中。編集は対象箇所の最小差分に限定し、編集直前に現在のファイル内容を再読込して他レーンの追加（B-242/B-253 等）を消さない。
- 各テストの curated 件数・`features[0]` は孤立一時リポジトリ方式のためお互いを壊さないが、件数アサーションだけは最終実数へ合わせる。共同編集の途中状態で一時的にテストが落ちる場合は、落ち着いてから再実行して全件 PASS を確認する。
- Platform 変更前のファイルは `%LOCALAPPDATA%\Temp\opencode\b268-kantalab-backup\` 等へ退避（ロールバックは他レーン変更を失うため実施せず、最終状態のまま検証）。

### 2-6. サービス反映・検証
- `mc-live-hub` のプロセス（`127.0.0.1:8002` を listen する uvicorn）だけを `stop-platform.ps1 -Service mc-live-hub` で停止し、同じ `.env`・引数で **mc-live-hub のみ** 起動（他 Platform サービスは当時停止中だったため起動しない。cloudflared PID 16700 不変）。起動後 `/api/lab/catalog` で `features[0].id == "feat-chat-voice-messages"`・メディア 4 件 HTTP 200 を確認。
- 公開 `https://knt5.com/progress/`・`https://knt5.com/api/lab/catalog`・メディア URL・AI 検索 API を確認。実 Chromium（Chrome + Playwright）で Desktop 1440×900 / Mobile 390×844 の E2E（コンソール/ページ/失敗リクエスト/HTTP エラー 0、カード一覧、ドロワー、仕様リスト4項目、ライトボックス 1/4〜4/4、確率・数値一覧タブの仕様カード2件、横溢れ0、壊れ画像0）を確認。
- 独立パトロール 4 体（ember×3＋subq-savant×1）Read-Only で Platform 差分・公開安全・テスト・サービス状態を確認し、B の P1（ボイス再生/クリック再生で jukebox 群展開）を修正・再確認。Visual QA（`gemini-4-neon-high`）は P1 指摘（画像下部切れ・証跡不足→オーバーレイ重なり）を修正し最終 **PASS**。証跡・検証記録を `docs/audits/2026-12-19-B-268-*.md` に保存。
- 完了後、計画書を `CLOSED` 化し、`docs/` を `main` へ統合（競合時は merge リースで順次）。Platform は git 管理外のため直接反映状態を最終確認。

---

## 3. 完了条件（すべて達成・2026-12-19）
- [x] KantaLab 先頭フィーチャに `feat-chat-voice-messages`（2026-12-19・公開安全・トリミング 4 メディア・2 仕様カード・関連 `/media`）
- [x] AI 検索シノニム一致（ボイス再生/クリック再生も1位）・既存検索非破壊・公開安全テスト PASS
- [x] `pytest` 全件 PASS（246 passed）、`node --check web/lab.js` PASS
- [x] `mc-live-hub` 単独再起動後、ローカル／公開 API・メディア 4 件 HTTP 200/png/nosniff/SHA一致・AI 検索 8/8・実ブラウザ E2E PASS（コンソール/ページ/失敗/HTTP エラー 0・Desktop/Mobile・ライトボックス1/4〜4/4・仕様カード2件）
- [x] 独立パトロール 4 体＋再パトロール PASS（最終 P0=0/P1=0）。Visual QA 最終 **PASS（P0=0/P1=0/P2=0/P3=1）**
- [x] 検証記録・計画書 CLOSED・`main` 統合・worktree 片付け・保護対象非接触（最終統合は検証記録 §6）

## 4. 実装チャットへの依頼文
> B-268 の設計に従い `Platform/services/mc-live-hub` の KantaLab 反映（collector/ai_search/web/tests）を実装してください。並行レーン B-264/B-267 の変更を上書きしないよう、編集前に対象ファイルを再読込して最小差分で追記してください。実装後に pytest 全件・node --check を実行し、結果と変更ファイルを報告してください（自己検証を完了扱いにしない）。
