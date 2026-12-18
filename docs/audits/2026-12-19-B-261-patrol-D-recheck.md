# B-261 再パトロール D（SubQ Savant 敵対的統合監査）

- 対象: `b62bd9e4..148a0ccd`（修正差分 41 ファイル + L5 検証物 `32464455`）
- 担当: `opencode-go/subq-savant-1.4-free#max`（Read-Only）
- **判定: PASS**（P0=0 / P1=0 / 新規 P2=0 / P3=15 残置・新規）
- 注: この再パトロールは `4499cb98`（Fix-C2）前の監査。Fix-C2 は再々パトロール C で PASS 確認済み。

## 前回 P2 9 件（一意）の解消

| # | 指摘 | 結果 |
|---|---|---|
| 1 | 波形コメント境界例外 | 解消（範囲内判定＋回帰テスト） |
| 2 | `voice-max-seconds` 未配線 | 解消（`VoiceChat` 共通検証、公開/受信で使用、境界テスト） |
| 3 | 受信 mime 未検証 | 解消（`BAD_MIME` ログのみ、show も mime ゲート） |
| 4 | OpenAL caps・無音成功表示 | 解消（caps 作成、play 成否、失敗通知、デバイス選択・close） |
| 5 | 送信中破棄・アップロード中断 | 解消（ハンドラガード、キャンセル版、interrupt/disconnect） |
| 6 | プレビュー早期破棄 | 解消（行/拒否監視して確定、拒否時保持）※監視窓は P3 |
| 7 | モーダル/クローズで再生継続 | 解消（非 ChatScreen で停止、onChatRemoved 停止） |
| 8 | 描画スレッドで Opus 処理 | 解消（worker へ分離） |
| 9 | clientBot 迂回・甘い PASS | 解消（実クリック経路・uploadOk/行/再生/停止クリック必須） |

主要 P3 も解消: `/v1/inspect` 400 復帰、TTL 上限＋飽和加算、不正 `.ogg` 復元スキップ、`jsonString` 制御文字、`VoiceOfferFrame` 負値、show の main-thread ガード、Recorder running 残留、`URI.create` 例外、tautology テスト、狭幅レイアウト。

## 新規 P3（148a0ccd 時点）

- `ChatVoiceUi` 非同期エンコードの世代競合（ENCODING 単一スロット）→ **4499cb98 で世代管理修正済み**。
- `VoicePlaybackService` の古い `onEngineStarted` による `ENGINE.close()` が新しい再生を閉じ得る狭い競合。
- 送信確定の監視窓 5 秒が Discord 投稿タイムアウト（最大 20 秒）より短い → 4499cb98 で 60 秒後追い監視追加。
- `AssetStore` 復元スキップ `.ogg` のディスク残置。
- OpenAL デバイスを再生ごとに開閉（初回遅延・最大 3 秒待機の可能性）。
- `MediaUploadClient` cancel 経路の単体テストなし。
- clientBot の `sendConfirmed` ゲート → **4499cb98 で必須化済み**。

## 残置 P3（受容・継続）

- クールダウンが検証前に消費（Gateway 保護のため意図的、コメント明記）。
- 30 秒 encode→decode 往復テストなし（L5 fixture 実 Gateway 検証で相互運用を実証）。
- `AssetStore` 再起動時 subject=`restored`（既存制約）。
- 共有 `discord-voice` subject の 32MB クォータ（設計で許容）。DiscordSRV 自身の relay との二重行は実機確認待ち。
- Discord→MC 取り込みは L5 モック対象外（単体テストのみ。実 Discord 確認は別途）。
- `FUGU_VOICE_TEST_SOURCE` 環境変数は実質未使用（system property 優先）。
- 未使用コード（`VoiceUiLayout.Geometry.input`、空 `ChatVoiceUi.onChatInit` 等）。
- 受信 author は Discord username（設計の「表示名」との差）。

## 検証スクリプト安全性・整合チェック（L5）

| 観点 | 結果 |
|---|---|
| 本番パス拒否 | OK（verify は全入力、ライブは `26.2 - `・`コピー` 拒否） |
| 秘密/Webhook/トークン非出力 | OK（ライブは assertNoLeak、verify は値非表示） |
| ポート衝突時の安全停止 | OK（bind 確認／EADDRINUSE で停止・実 GW 非 kill） |
| finally 後始末 | OK（プロセス kill・環境変数復元・Temp のみ削除／モック close） |
| 実 Discord テスト投稿削除 | OK（best effort、ID 不明・失敗は警告） |
| テスト音源ゲート | OK（`fugu.voice.testSource` 明示時のみ、clientBot 隔離） |
| CLI/引数整合 | OK（Gateway 実装一致、real-client-test は argfile/環境変数両対応） |
| モック Gateway と `GatewayClient` | OK（JSON キー・期待文言一致） |
