# B-268 設計メモ: チャット ボイスメッセージ KantaLab 反映

- 日付: 2026-12-19
- 計画書: [B-268-KANTALAB-VOICE-CHAT.md](../batches/B-268-KANTALAB-VOICE-CHAT.md)
- 反映元: [B-261 検証記録](2026-12-19-B-261-verification.md) / [Visual QA](2026-12-19-B-261-visual-qa.md)
- 対象: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（git 管理外）

## 1. 公開メディア選定（VLM 点検済み）
| 画像 | 内容 | 公開可否 |
|---|---|---|
| 01-chat-voice-button.png | チャット入力欄右の `声` ボタン（履歴なし） | 公開可 |
| 02-recording.png | `● 0:00 / 0:30`・停止・取消（履歴なし） | 公開可 |
| 03-preview.png | 波形・`▶ 再生`・`送信`・`破棄`・`0:03`（履歴なし） | 公開可 |
| 04-preview-playing.png | `■ 停止` へ切替（履歴なし） | 公開可 |
| 05〜08 | `fugubot1`・`DISCORD_DISABLED` 露出 | 公開不可（監査証跡のみ） |

- 01〜04 は HUD（座標 `10000, 150, 10000`・スキル名・小ミニマップ）を含むが実在プレイヤー名/秘密/デバッグ行なし。座標は検証フラット足場。微細なミニマップ上端切れは P3（既存 HUD）。
- 参照元: `docs/audits/2026-12-19-B-261-evidence/real-client-run2/`（B-261 で main 統合済み）。無加工・コピーしない。

## 2. 公開文言方針
- 一般プレイヤー向け・内部語なし。禁止語（sanitizer.py）に注意: `fugubot` · `MediaGateway` · `Companion` · `DiscordSRV` · `OpenAL` · `Concentus` · `Webhook` · `トークン` · `シークレット` · `secret` · `PII` · URL · ポート · バッチID · パス。
- 未検証事項（実マイク・Discord→MC の実 Discord 受信・聴感）は「テスト公開中」の表現に留め、断定しない。
- `/media` コマンド辞書: 既存機能（画像/音楽）にボイスを追記するのみ。usage は `/media` のまま。

## 3. データ構造とテスト
- `_CURATED_BATCH_FEATURES`: 先頭に `"B-261"`（id `feat-chat-voice-messages`、play `social`）。
- `_CURATED_BATCH_DATES["B-261"]="2026-12-19"`、`_CURATED_BATCH_COMMANDS["B-261"]=("/media",)`。
- `_CURATED_BATCH_SHOT_SPECS["B-261"]`: 上記 4 枚・キャプション付き。
- `_collect_rates`: `has_voice_chat = _has_batch("B-261*.md")`（early-return 条件追加）で 2 カード。
- `ai_search.py`: `_VOICE_CHAT_SYNONYMS`＋既存 `_SYNONYM_GROUPS` へ組込み・ひらがな正規化追加。
- テスト: B-262/B-242 と同型の孤立一時リポジトリテスト（features[0]/日付/コマンド/4 メディア/2 カード/公開安全）＋AI 検索シノニムテスト。curated 件数は最終実数へ。
- 並行レーン B-264/B-267 が同じ Platform ファイルを編集中。対象箇所の最小差分のみ・編集前再読込・他レーン feature を保持。

## 4. サービス・検証手順
1. 4 ファイルを `%LOCALAPPDATA%\Temp\opencode\b268-kantalab-backup\` へ退避。
2. 実装→`pytest -q -p no:cacheprovider` 全件→`node --check web/lab.js`。
3. `127.0.0.1:8002` を listen する `mc-live-hub` uvicorn だけを停止・再起動（PID/コマンドライン確認、他サービス/cloudflared 不変）。起動後 `/api/lab/catalog` を確認。
4. 公開 `https://knt5.com/progress/`・`/api/lab/catalog`・メディア 4 件・AI 検索 API を確認。実 Chromium で Desktop/Mobile E2E（可能なら）。
5. 独立パトロール 4 体＋Visual QA。結果を `docs/audits/2026-12-19-B-268-verification.md` 等へ保存。
