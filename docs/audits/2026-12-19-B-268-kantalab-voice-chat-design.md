# B-268 設計メモ: チャット ボイスメッセージ KantaLab 反映

- 日付: 2026-12-19
- 計画書: [B-268-KANTALAB-VOICE-CHAT.md](../batches/B-268-KANTALAB-VOICE-CHAT.md)（CLOSED PASS）
- 反映元: [B-261 検証記録](2026-12-19-B-261-verification.md) / [Visual QA](2026-12-19-B-261-visual-qa.md)
- 対象: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（git 管理外）

## 1. 公開メディア選定（VLM 点検・16:9 下部トリミング済み）
| 公開ファイル（`docs/audits/2026-12-19-B-268-kantalab-voice-shots/`） | 元画像 | 内容 | 公開可否 |
|---|---|---|---|
| `01-chat-voice-button.png` | run2/01 | チャット入力欄右の `声` ボタン（下部 610px 切り出し） | 公開可 |
| `02-recording.png` | run2/02 | `● 0:00 / 0:30`・停止・取消 | 公開可 |
| `03-preview.png` | run2/03 | 波形・`▶ 再生`・`送信`・`破棄`・`0:03` | 公開可 |
| `04-preview-playing.png` | run2/04 | プレビュー再生中（`■ 停止` へ切替） | 公開可 |
| run2/05〜08 | — | `fugubot1`・`DISCORD_DISABLED` 露出 | 公開不可（監査証跡のみ） |

- 元画像 1084×720 → 下部 610px（1084×610 = 16:9）を PIL で無再圧縮トリミング（元画像の部分集合）。元画像は `docs/audits/2026-12-19-B-261-evidence/real-client-run2/` に保持。
- コンテナは `.feature-thumb-wrap`/`.drawer-gallery-stage` とも `aspect-ratio:16/9` で画像自体の切れはない。VLM が指摘した「声ボタン切れ」は右下オーバーレイ（`全4枚` バッジ・`クリックで拡大` ヒント）の重なりが原因 → B-261 限定 `is-voice-chat` クラスで両者を右上へ退避。
- 元画像 01〜04 は VLM 事前点検で実在プレイヤー名・ボット名・内部コード・デバッグ行なしを確認（HUD 座標は検証フラット足場）。05〜08 は不適切のため不使用。

## 2. 公開文言方針
- 一般プレイヤー向け・内部語なし。禁止語（sanitizer.py）に注意: `fugubot` · `MediaGateway` · `Companion` · `DiscordSRV` · `OpenAL` · `Concentus` · `Webhook` · `トークン` · `シークレット` · `secret` · URL · ポート · バッチID · パス。
- 未検証事項（実マイク・Discord→MC の実 Discord 受信・聴感）は断定せず「テスト公開中」の表現に留める。タイトルは「Discord連携にも対応（声ボタン）」。
- `/media` コマンド辞書: 既存機能（画像/音楽）にボイスを追記するのみ。usage は `/media` のまま。

## 3. データ構造とテスト
- `_CURATED_BATCH_FEATURES` 先頭に `"B-261"`（id `feat-chat-voice-messages`、play `social`）。
- `_CURATED_BATCH_DATES["B-261"]="2026-12-19"`、`_CURATED_BATCH_COMMANDS["B-261"]=("/media",)`。
- `_CURATED_BATCH_SHOT_SPECS["B-261"]`: 上記トリミング 4 枚・キャプション付き。
- `_collect_rates`: `has_voice_chat = _has_batch("B-261*.md")`（early-return 条件追加）で 2 カード（`rate-voice-chat-message` / `rate-voice-chat-playback`）。
- `ai_search.py`: `_VOICE_CHAT_SYNONYMS`、`_VOICE_CHAT_SPECIFIC_SYNONYMS`（ボイス固有複合語）＋ jukebox/soundboard 群抑制、ひらがな正規化追加。`/media`・裸「音声」は特定語に含めず既存挙動を維持。
- `lab.js`/`lab.css`: B-261 限定 `is-voice-chat` でバッジ/ヒントを右上へ（`top:8px/10px; bottom:auto`）。
- テスト: B-262/B-242 同型の孤立一時リポジトリテスト＋競合 jukebox/soundboard を含む AI 検索テスト。curated 件数は最終実数（66 件、`_MAX_CURATED_FEATURES=80`、API 公開 64 件）。実 PNG は base64 1×1 PNG を temp に書き込むポータブル方式（実バイトは verify-api で一致確認）。

## 4. サービス・検証結果
1. `pytest -q -p no:cacheprovider`: **246 passed**、`node --check web/lab.js` PASS（[pytest-final.log](2026-12-19-B-268-evidence/pytest-final.log)）。
2. `mc-live-hub` のみ `stop-platform.ps1 -Service mc-live-hub` → 専用起動スクリプトで再起動。他 Platform サービスは当時停止中のまま、cloudflared PID 16700 不変。`.env` 不変。
3. ローカル／公開 `/api/lab/catalog` 200・同一 `catalog_version`・features[0]=`feat-chat-voice-messages`（2026-12-19）。メディア 4 件 local/public 200・`image/png`・`nosniff`・ソースとバイト一致。AI 検索 8 クエリ（ボイスメッセージ/ボイス再生/クリック再生/録音/声で送る/ろくおん/声ボタン/ぼいす）すべて 200・feature 一致（[verify-api.json](2026-12-19-B-268-evidence/verify-api.json)）。
4. 実ブラウザ E2E（公開 https://knt5.com/progress/、Chrome+Playwright、Desktop 1440×900 / Mobile 390×844）: **PASS**（`ok=true`、console/page/requestfailed/httpErrors=0、横溢れ0、壊れ画像0、オーバーレイ右上退避確認、仕様リスト4項目、ライトボックス 1/4〜4/4 すべてロード、確率・数値一覧タブ「ボイス」絞り込みで仕様カード2件 Desktop/Mobile）。[e2e-result.json](2026-12-19-B-268-evidence/e2e-result.json) / [e2e-console.log](2026-12-19-B-268-evidence/e2e-console.log)。
5. 独立パトロール 4 体（ember×3＋subq-savant×1）: A PASS / B 初回 FAIL(P1)→抑制修正→再パトロール PASS / C PASS / D PASS。Visual QA: 初回 FAIL(P1)→トリミング→FAIL(P1:オーバーレイ)→CSS 修正→モバイル rates 撮り直し→最終 **PASS（P0=0/P1=0/P2=0/P3=1）**。
