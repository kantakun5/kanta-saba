# B-261 再パトロール C — `fugu-companion-client` + `fugu-companion-fabric` 修正確認

- 1 回目対象: `148a0ccd` → **FAIL**（P1=1 / P2=1）
- 2 回目対象: **`4499cb98`**（差分 `fugu-companion-fabric` 4 ファイル）
- 担当: `ember-patrol`（Read-Only）
- **最終判定: PASS**（P0=0 / P1=0 / P2=0 / P3=6）

## 解消状況（148a0ccd → 4499cb98）

| 指摘 | 結果 | 根拠 |
|---|---|---|
| P2 OpenAL caps/失敗通知/解放 | 解消 | `VoiceAudioEngine.java:234` で `AL.createCapabilities(ALC.createCapabilities(device))`、`play()` 成否返却、失敗時 `onFailed`→通知、`close()` 解放 |
| P2 送信中破棄/クローズ時キャンセル | 解消 | SENDING 中の破棄ガード、`MediaUploadClient` キャンセル版、`cancelInFlightSend` で disconnect/interrupt |
| P2 プレビュー確定フロー | **P1→解消** | 4499cb98 で新着先頭(index 0)走査＋送信前アンカー方式に修正（`ChatVoiceUi.java:776-895`, `VoiceMessages.confirmScanCount/scanConfirm`）。確認成立→IDLE、拒否→プレビュー保持、5 秒タイムアウト後も 60 秒後追い確認。境界/旧行無視/assetId 不一致テストあり |
| P2 clientBot 実クリック経路＋停止証跡 | 概ね解消→ゲート追加 | `handleComponentClicked` 反射（失敗は致命）、停止は実 `[■ 停止]` 行を再生中クリック、`gatewayRequired` 時 `uploadOk && gatewayPathOk && sendConfirmed && previewGoneAfterSend` を PASS 条件に追加（`:602-620`） |
| P2 モーダル/クローズ停止 | 解消 | `onChatRemoved` 即停止＋`ChatScreen` 以外の画面で `tick` 停止 |
| P2/P3 描画スレッドの Opus 処理 | 解消 | マイク open/close・encode・decode を worker へ、状態更新のみ client スレッド |
| P3 `MediaUploadClient` 互換 | 確認 | 旧シグネチャ委譲で互換、既存画像経路へ影響なし |
| P3 recorder/候補フォールバック/URI 例外/狭幅/エンジン解放 | 解消 | 各対応・テスト追加 |
| Fix-C2 ENCODING 世代管理・discard 世代ガード・後追い確認 | 解消 | 世代 CAS/`CAPTURE_GEN`/60 秒後追い。高速破棄→再録音でも詰まらない |

## 残置 P3（4499cb98）

- 確認走査: 新着順の先行一致のため、自分の行より新しい拒否行が混ざると拒否優先でプレビュー保持（誤確定は assetId 完全一致ガードで防止）。
- `VoicePlaybackService` / `VoiceAudioEngine`: 世代チェックと engine 起動の間の狭い競合（陳腐化通知の無条件 close、`client.options` の worker 読み）。
- `ChatVoiceUi`: マイク開始保留中に discard された場合の最終停止が開始コールバック依存。
- `VoiceUiLayout`: ピッカーオープン時の幅制限が `cap < 24` では効かず幅 200 未満で重なり。
- デコード展開量の上限なし（fetch 2MB 上限のみ、Gateway 30 秒検証に依拠）。
- テスト残り: 255 セグメント超/255 倍数 lacing、fetch 実 HTTP（REDIRECT/OVERSIZED/Content-Type）。
