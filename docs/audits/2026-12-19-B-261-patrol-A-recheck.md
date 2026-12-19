# B-261 再パトロール A — `fugu-media-gateway` 修正確認

- 対象: `148a0ccd`（前回 `b62bd9e4`、差分 `fugu-media-gateway` 7 ファイル）
- 担当: `ember-patrol`（Read-Only）
- **判定: PASS**（P0=0 / P1=0 / P2=0 / P3=3）

## 前回指摘の解消

| 指摘 | 結果 | 根拠 |
|---|---|---|
| [P2] `VoiceOggParser` 波形コメント境界例外 | 解消 | `VoiceOggParser.java:154-160` で `len >= prefix.length()` かつコメント範囲内判定。境界跨ぎ回帰テスト追加 |
| [P3] `jsonString` 制御文字 | 解消 | `<0x20` を `\n` `\r` `\t` `\uXXXX` へ。テスト追加 |
| [P3] 復元時に不正 `.ogg` 登録 | 解消 | 512KiB 超・解析失敗・30500ms 超をスキップ。テスト追加 |
| [P3] TTL 上限なし・加算 overflow | 解消 | 366 日上限・既定フォールバック・`saturatingAdd`。テスト追加 |
| `/v1/inspect` 400 互換 | 解消 | inspect は 400、upload は 413 維持。テスト確認 |
| 512KiB 境界テスト | 解消 | ちょうど許容・+1 拒否のテスト追加 |
| `rawBytes` 名称 | 解消（Javadoc 明確化） | 画像はプレビュー PNG 返却を明記 |

## 残置 P3

- `GatewayActions.java:60-63` — import の OVERSIZED が 413（inspect は 400 へ復旧）。既存テスト影響なし。
- `AssetStore.java:294-300` — 復元スキップした `.ogg` はディスクに残る（再走査のみ）。
- テスト残り: HTTP `/v1/discord/import` 音声の統合テスト、`saturatingAdd` 負オーバーフロー分岐。
