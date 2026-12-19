# B-296 ユーザー回答・着工承認記録（2026-12-20）

- 記録: 2026-12-20（指揮官セッション）
- 前提: Dot 監査 受付 `a3ba146449e9a3c138d88eebff9f7797fdb6c651bfefeaf08d116f8f6a84e539`（HEAD `d86d9b19`）の「監査保留記録（着工保留）」を正本 6 文書へ反映済み（コミット `042951e7`）。
- 監査保留記録の原文: `C:\Users\12100f\Desktop\監査\B-296-a3ba146449e9a3c138d88eebff9f7797fdb6c651bfefeaf08d116f8f6a84e539\監査保留記録.md`

## 1. ユーザー回答（2026-12-20 質問ツール）

| 論点 | ユーザー確定 |
|---|---|
| **本番の送信成功判定（保留記録 論点1「投稿の確認と出所」への回答）** | **UNKNOWN 維持・結果チャネルは別バッチ**。最新の裁定に従い、本番の送信成功は「信頼できるサーバー確定結果」ができるまで **UNKNOWN 維持**（保留して閉じるのみ、再送・破棄不可）。専用画面分離・録音/プレビュー・HUD ゲート・絵文字改修は先に実装し、**operationId 付きの確定結果チャネルは別バッチ（例: B-298）に切り出す** |
| **着工の承認（保留記録 論点3「権限・検証」への回答）** | **今回の回答で着工を明示承認**。範囲は「**L1〜L6 の実装＋単体テスト＋検証スロット（slot-2/slot-3）でのローカル実クライアント検証＋Visual QA まで**」。実マイク・実投稿・Discord/API・実 MediaGateway 送信・本番・G5 main 統合は別承認のまま |
| **文書の進め方** | **パトロールのみ**（追補 §20 は作成せず、Dot 再提出は行わない。保留記録反映済みの正本と本回答記録をパトロールで確認し、実装時に判断する） |

## 2. この回答による実装契約の確定事項

1. **本番アダプタの送信結果判定**:
   - 本番アダプタは、サーバーが当該投稿を確定した信頼できる結果を取得できないため、**publish 投入後は常に UNKNOWN（SEND_UNKNOWN）** とする。チャットの assetId 完全一致行は「候補の特定」に使うが、正当な送信完了（SENT）の確定には使わない（保留記録 論点1）。
   - `SENT`／`SENT_RETURN`／`NOT_SENT`（再確認経由）は **fake ポート注入（モデル単体テスト・ローカル模擬）専用** とし、本番到達はしない。
   - 送信前〜publish 未投入の確実な失敗は `NOT_SENT`→`SEND_FAILED`（プレビュー保持・再送可）。
   - **アンカー取得に失敗し送信呼出しを一度も行っていないと確実な場合は `NOT_SENT`→`SEND_FAILED`**（プレビュー保持、新規の held/pending/watch を作らない）（保留記録 論点2）。
   - 実際に送信呼出しを行った後の例外・結果不明のみ `INJECTION_UNKNOWN`→`SEND_UNKNOWN`（再送なし）。
   - `SEND_UNKNOWN` の出口は「**保留して閉じる**（二段確認）」・切断・world 変更。自動再送・破棄なし。held は SENT 確定（本番では発生しない）・明示破棄（NOT_SENT 確定後のみ）・切断・world 変更・`FORCED` で消去。60 秒満了で自動 scan 停止後も held を保持し、手動再確認（本番では常に UNKNOWN）のみ可能。
   - 本番での「成功時の元チャット復帰（SENT_RETURN）」は結果チャネル別バッチで有効化するまで到達しない。SEND_FAILED からの再送・破棄、未送信プレビューの破棄、IDLE 復帰は従来どおり。
2. **絵文字の読替え（保留記録 論点4）**:
   - 可視性取得不能時は、**開いた枠（パネル枠）だけを維持し、候補は描画・消費しない**。閉時は無描画・開かずバニラへ。開時の明示閉鎖（Escape・絵文字ボタン）だけを例外とし、NO_FIT 優先と現行復帰規則を維持する。**閉時に通常条件を満たした場合は開ける**。
   - 旧表の「存在しない行への参照」を規範にしない（§16.1 の行6 参照・—（不問）訂正を正とする）。
3. **権限・検証（保留記録 論点3）**:
   - 着工は本記録（ユーザー回答 2026-12-20）の明示承認と、上記の範囲・対象・環境で G1 を実施する。G5 main 統合・G6 本番等は別承認。
   - 完成候補は起動前に独立して HEAD・候補出力と SHA を固定し、実ロード SHA を照合する。実ロードから同一値を候補に採ったものは診断のみとし 2 Run の G4 合格に数えない。
   - 必須 HUD 代表の実観測ゼロ・対象一覧欠落は証跡不足。ゲート計数のみを実描画とみなさない（描画・音・入力は別途の観測・スクリーンショットで担保）。
   - 検証スロットは `slot-2`/`slot-3`（`slot-1`・本番は不可）。`fugu-coord.ps1` の予約・リース手順に従う。

## 3. 実装スコープ（承認済み・対象モジュール）

- 対象モジュール: `fugu-companion-client`, `fugu-companion-fabric`, `distribution`（検証シナリオ・スクリプトのみ）, `docs`
- 実装レーン（追補 §10・§12.7・§17.4/§18.2・§19 の確定事項）:
  - **L1** 音声画面 純ロジック（`fugu-companion-client` の voice モデル・レイアウト）
  - **L2** チャットアンカー（`fugu-companion-client` の `ChatOverlayAnchor`・`EmojiPickerLayout`）
  - **L3** HUD ゲート・状態分離（`FuguHudGate`・`FuguHudStateTicker`・live HUD 15 本・`MapClientMod` 等。`FuguCompanionClient.java` は L4 単独所有）
  - **L4** 音声専用画面・チャット配線（`VoiceMessageScreen`・`ChatVoiceUi`・`ChatEmojiUi`・`ChatInputEnhancements`・`ChatScreenMixin`・`FuguCompanionClient`・`VoicePlaybackService`・`VoiceMessages`・`VoiceUiLayout`・`MediaUploadClient` カウンタ・`mixins.json`）
  - **L5** ClientBot 検証（`ui-overlap-wave1` シナリオ・`FuguClientBotMod`・`real-client-test.ps1`）
  - **L6** 証跡・記録（検証記録・Visual QA・証跡・ユーザー確認チェックリスト）
- 非ゴール（別バッチ・別承認）: operationId 付き送信確定結果チャネルの追加（例: B-298）、B-297/B-298 本体、実マイク・実投稿・Discord/API・実 MediaGateway 送信、本番・`pins.json`・本番 DB・秘密・人 OP 名、`slot-1`。
