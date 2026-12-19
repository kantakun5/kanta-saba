# B-268: チャット ボイスメッセージ（B-261）の KantaLab ショーケース反映

- **状態**: `実装中`
- **作成日**: 2026-12-19
- **関連**: [B-261-CHAT-VOICE-MESSAGES.md](./B-261-CHAT-VOICE-MESSAGES.md) / [B-263-KANTALAB-COOKING-GATHERING.md](./B-263-KANTALAB-COOKING-GATHERING.md) / [B-247-KANTALAB-COOKING-SHOWCASE.md](./B-247-KANTALAB-COOKING-SHOWCASE.md)
- **対象モジュール**: `docs`（計画・監査・検証記録）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外のため直接反映）
- **作業ブランチ / worktree**: `feat/b268-kantalab-voice-chat` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b268-kantalab-voice-chat`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コード（B-261 実装済み）は触らない。他レーンの KantaLab 変更（B-264 Fugu Map・B-267 作物/調理アニメーション）を削除・上書きしない。

---

## 1. ゴール / 非ゴール

### ゴール
1. B-261 で実装・検証済みの **チャット ボイスメッセージ（MC↔Discord 双方向）** を KantaLab の公開カタログへ最上位のプレイヤー向けショーケースとして追加する。
2. 公開メディアは実クライアント OpenGL 検証 run2 の **クリーンな 4 枚**（`01-chat-voice-button` / `02-recording` / `03-preview` / `04-preview-playing`）を使う。VLM 事前点検で 01〜04 は実在プレイヤー名・ボット名・内部コード・デバッグ行なしを確認済み。05〜08 は `fugubot1`・`DISCORD_DISABLED` 露出のため**公開メディアに使わない**（監査証跡のみ）。
3. `mc-live-hub` のカタログ／検索／コマンド辞書／仕様カード／テストを更新し、`pytest` 全件・`node --check lab.js`・実サービス再起動・ローカル／公開 API・実ブラウザ E2E・Visual QA を PASS させる。

### 非ゴール
- ゲーム側コード・数値・機能・リソースパック・本番・`pins.json` の変更。
- B-261 以外の未反映バッチの KantaLab 反映。
- 新しいアニメーション WebP の生成（静止画 4 枚のみ。`SHOWCASE_MEDIA_FEATURE_IDS` は変更しない）。
- Platform の他サービス・cloudflared・`.env` の変更。

---

## 2. 実装設計（外部 `Platform/services/mc-live-hub`）

### 2-1. 公開メディア（じさくリポジトリ既存）
- `docs/audits/2026-12-19-B-261-evidence/real-client-run2/` の 01〜04 PNG をそのまま参照（無加工・追加コピー不要。SHA-256 一致を確認）。
- キャプションは「既存画面」ではなく今回追加されたボイス UI の実写として、録音→プレビュー→再生の流れを正確に説明する（`fugubot1` 等の語は書かない）。

### 2-2. `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` 先頭に `"B-261"` を追加:
  - `id="feat-chat-voice-messages"`, `play="social"`, `stage="テスト公開中"`, `stage_class="is-blue"`
  - `title`: 「チャットでボイスメッセージ！最大30秒を録音してそのまま送信・Discordとも相互送受信（声ボタン）」
  - `summary` / `detail` / `specs` は一般プレイヤー向け日本語。内部語（バッチID・モジュール名・`MediaGateway`・`Companion`・`fugubot`・ポート・コードc・`Webhook`・`トークン` 等）を書かない。
  - 内容: チャット入力欄の「声」ボタン→最大30秒録音（停止/取消）→停止後プレビュー（波形・再生/停止・送信・破棄）→Minecraftチャットの `[ボイス] 名前 ▶ m:ss` 行＋Discord連携チャンネルへボイスメッセージ送信（Discord未設定時はゲーム内のみ）。Discordからのボイスメッセージもゲーム内チャット行で受信。クリックで本人だけに再生（自動再生なし・同時1件・停止ボタン・画面を閉じる/切断で停止）。7日保存で期限切れは再生不可、送信間隔10秒、全員送信可、画面を閉じたら録音/プレビュー破棄。未検証の実マイク/実Discord受信は「テスト公開中」表現に留める。
- `_CURATED_BATCH_DATES["B-261"] = "2026-12-19"`。
- `_CURATED_BATCH_COMMANDS["B-261"] = ("/media",)`（既存 `/media` コマンド辞書の説明を「画像・音楽・ボイスメッセージの共有とプレビュー機能」へ更新し、チップにボイス案内を追加。usage は `/media` のまま）。
- `_CURATED_BATCH_SHOT_SPECS["B-261"]` にクリーン 4 枚（下記）とキャプションを登録。05〜08 は登録しない。
  1. `docs/audits/2026-12-19-B-261-evidence/real-client-run2/01-chat-voice-button.png` — チャット入力欄右の「声」ボタン
  2. `.../02-recording.png` — 録音中（● 0:00 / 0:30・停止・取消）
  3. `.../03-preview.png` — プレビュー（波形・再生/送信/破棄・0:03）
  4. `.../04-preview-playing.png` — プレビュー再生中（■ 停止へ切替）
- `_collect_rates`:
  - `has_voice_chat = _has_batch("B-261*.md")` を追加（既存 early-return 条件にも追加）。
  - `rate-voice-chat-message`: 最大30秒・送信間隔10秒・7日保存、プレビュー（再生/送信/破棄）、Discord未設定時はゲーム内のみ。
  - `rate-voice-chat-playback`: クリックした本人だけに再生・自動再生なし・同時1件・停止操作・画面クローズ/切断で停止、対象は公開チャットの音声。

### 2-3. `src/mc_live_hub/services/ai_search.py`
- ボイスメッセージ用シノニムグループ `_VOICE_CHAT_SYNONYMS` を追加し `_SYNONYM_GROUPS` へ組込み: `ボイスメッセージ` / `ボイス` / `音声メッセージ` / `音声チャット` / `録音` / `マイク` / `声で送る` / `声ボタン` / `ボイス再生` / `クリック再生` / `Discordに音声` / `/media` 等。
- ひらがな正規化に `ぼいす` / `ろくおん` / `おんせい` / `まいく` 等を追加（既存検索を壊さない最小限）。
- 公開安全（禁止語・内部語・URL/ポートなし）を維持。

### 2-4. テスト（`tests/test_collector.py`, `tests/test_ai_search.py`）
- curated 件数は実状態に合わせて更新（現在 64。B-261 追加で 65。他レーン追加があれば**最終実数**に合わせる）。
- 新規 `test_collector_b261_voice_chat_curated_and_shots`: 一時リポジトリ（B-261 のみ）で `features[0].id == "feat-chat-voice-messages"`、日付、キー文言、関連コマンド `/media`、4 メディアの HTTP 200・`image/png`・nosniff、2 仕様カード、公開安全（禁止語・内部語・ポート）を検証。PNG は実ファイル（1×1 ではなく実画像）を読み込んで公開 API を叩くか、既存 B-262 テスト方式に合わせる。
- 新規 `test_ai_search_voice_chat_synonyms_match_and_stay_public_safe`: 「ボイスメッセージ」「録音」「声で送る」「マイク」「ろくおん」「ぼいす」等で `feat-chat-voice-messages` に一致し公開安全違反ゼロ、既存クエリ非破壊。
- 実行: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider` 全件、`node --check web/lab.js`。

### 2-5. 並列レーン配慮（重要）
- 同一 Platform ファイルを **B-264（feat/b264-kantalab-fugu-map）** と **B-267（feat/b267-kantalab-crop-cooking-animations）** が並行編集中。編集は対象箇所の最小差分に限定し、編集直前に現在のファイル内容を再読込して他レーンの追加（B-242/B-253 等）を消さない。
- 各テストの curated 件数・`features[0]` は孤立一時リポジトリ方式のためお互いを壊さないが、件数アサーションだけは最終実数へ合わせる。共同編集の途中状態で一時的にテストが落ちる場合は、落ち着いてから再実行して全件 PASS を確認する。
- Platform 変更前の 4 ファイルは `%LOCALAPPDATA%\Temp\opencode\b268-kantalab-backup\` へ退避（ロールバック用）。

### 2-6. サービス反映・検証
- `mc-live-hub` のプロセス（`127.0.0.1:8002` を listen する uvicorn）を特定し、**そのサービスだけ**を安全に再起動（他 Platform サービス・cloudflared は触らない）。PID/コマンドラインを確認してから停止・起動し、起動後 `/api/lab/catalog` で `features[0].id == "feat-chat-voice-messages"`・メディア 4 件 HTTP 200・AI 検索を確認。
- 公開 `https://knt5.com/progress/`・`/api/lab/catalog`・メディア URL・AI 検索 API を確認（トンネル経由）。実 Chromium（Playwright）で Desktop/Mobile の E2E（コンソールエラー 0・壊れ画像 0・横溢れ 0・カード/詳細/ライトボックス）を可能な範囲で確認。
- 独立パトロール 4 体（ember×3＋subq-savant×1）Read-Only で Platform 差分・公開安全・テスト・サービス状態を確認、Visual QA（画像入力モデル）で公開 4 枚とページを確認。証跡・検証記録を `docs/audits/2026-12-19-B-268-*.md` に保存。
- 完了後、計画書を `CLOSED` 化し、`docs/` を `main` へ統合（競合時は merge リースで順次）。Platform は git 管理外のため直接反映状態を最終確認。

---

## 3. 完了条件
- [ ] KantaLab 先頭フィーチャに `feat-chat-voice-messages`（2026-12-19・公開安全・4 メディア・2 仕様カード・関連 `/media`）
- [ ] AI 検索シノニム一致・既存検索非破壊・公開安全テスト PASS
- [ ] `pytest` 全件 PASS、`node --check web/lab.js` PASS
- [ ] `mc-live-hub` 単独再起動後、ローカル／公開 API・メディア HTTP 200・AI 検索・実ブラウザ E2E PASS（他サービス/cloudflared 不変）
- [ ] 独立パトロール 4 体 PASS（P0=0/P1=0）、Visual QA PASS
- [ ] 検証記録・計画書 CLOSED・`main` 統合・worktree 片付け・保護対象非接触

## 4. 実装チャットへの依頼文
> B-268 の設計に従い `Platform/services/mc-live-hub` の KantaLab 反映（collector/ai_search/tests）を実装してください。並行レーン B-264/B-267 の変更を上書きしないよう、編集前に対象ファイルを再読込して最小差分で追記してください。実装後に pytest 全件・node --check を実行し、結果と変更ファイルを報告してください（自己検証を完了扱いにしない）。
