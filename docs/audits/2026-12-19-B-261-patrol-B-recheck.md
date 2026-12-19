# B-261 再パトロール B — `fugu-media-bridge` 修正確認

- 対象: `148a0ccd`（差分 `fugu-media-bridge`）
- 担当: `ember-patrol`（Read-Only）
- **判定: PASS**（P0=0 / P1=0 / P2=0 / P3=4）

## 解消状況

| 前回指摘 | 結果 | 根拠 |
|---|---|---|
| [P2] `voice-max-seconds` 未接続・公開時の長さ/サイズ未検証 | 解消 | `VoiceChat.java:29-46` に上限検証（clamp 1..30、+500ms、512KiB）。公開 `VoicePublishService:187-195`・受信 `VoiceInbound:144-155` で検証、境界テストあり |
| [P2] 受信 mime 未検証 | 解消 | `VoiceInbound.java:144-155` で `audio/ogg` 以外は BAD_MIME ログのみ |
| [P3] show の mime 未検証 | 解消 | `VoiceShowCommands.java:133-140` で非 `audio/ogg` は offer せず BAD_MIME |
| [P3] `VoiceOfferFrame` 負値 | 解消 | encode/decode 双方で負値拒否、テストあり |
| [P3] show のメインスレッド無効化ガード | 解消 | `runOnMainThread` と同型ガード追加 |
| `VoiceAttachmentFilter` Ogg/Opus 限定 | 解消 | `audio/ogg` または `.ogg/.opus`＋許容 mime のみ選択。mp3 等でゲート非消費をテスト |
| ルーティング/配線の単体テスト | 一部残置 | L5 ライブ検証で実測 |

## 整合確認

- 既存画像フロー非破壊（差分に画像経路ファイルなし）。
- clamp と Gateway 上限（30.5s/512KiB）一致。レート消費タイミングはコメント明記のうえ維持。

## 残置 P3

- `VoiceShowCommands` の show 経路は duration/bytes 再検証なし（Gateway 保存時保証に依拠）。
- `VoiceChat` の bytes 欠落(-1) は超過扱い（fail-closed）。
- 512KiB 定数の二重定義（`VoiceChat` / `VoiceAttachmentFilter`）。
- コマンド振り分け・チャンネル登録/解除・DiscordSRV 統合の単体テストなし（L5 で実測）。
