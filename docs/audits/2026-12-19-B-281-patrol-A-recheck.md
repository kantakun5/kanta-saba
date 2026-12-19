# B-281 パトロール A 再確認（テスト強化・ガード P2 解消確認）

- 担当: `ember-patrol`（Read-Only） / 実施: 2026-12-19
- **判定: PASS（P0=0 / P1=0 / P2=0 / P3=5）**
- 対象: 強化後 `VoiceInputSettingsContractTest`／`VoiceInputSettingsTest`（+2 件）、`VoiceInputSettingsScreen` の P3 対応 3 点、検証記録 §2・証跡サマリ

## 前回 P2 の解消確認
- **契約テスト強化の実効性**: `recorderPrefersSelectedDeviceThenFallsBackToSystemDefault` が `if (!selected.isEmpty())` から `AudioSystem.getTargetDataLine(format)` までの切片で `isLineSupported`／`getLine`／`open(format)`／`start()` を要求（フォールバック側の同文字列で誤検出しない）。`VoiceRecorder.start()` 内で `VoiceTestTone.isEnabled()` が `openMicrophone()` 呼び出しより前にあることを順序検証（呼出後へ移す改変を検出）。none メッセージ色は該当キー周辺 400 字の切片で `TEXT_PRIMARY` を要求し `TEXT_MUTED` を禁止。
- **`VoiceInputSettingsTest` 追加 2 件**（5→7）: Properties 特殊文字（`=`/`:`/`\`/`#`/`!`/タブ/日本語）の実 API 経由ラウンドトリップ、`voice.properties` ディレクトリ化による書込失敗時の非例外＋メモリ選択保持を実挙動で検証。
- **画面側 P3 対応**: `rowIndexAt` 負 index ガード、スクロールサム高 `listH` クランプ、`onClose` の `mc.gui != null` ガード。正常系非回帰。
- **実行結果**: 対象テスト再実行 BUILD SUCCESSFUL。証跡 XML `VoiceInputSettingsTest` 7／`VoiceInputDevicesTest` 7／`VoiceInputSettingsContractTest` 7＝**21 tests / 0 failures**、全件 **76 スイート / 502 tests / 0 failures**（13:59:07）と整合（500→+2）。

## 残置 P3（非ブロッキング）
1. 候補ライン部分失敗（`open` 成功後の `start` 失敗）時の close 未試行 — 稀・実害低。
2. `ensureLoaded` ライフサイクル防御（読込失敗時 `loaded=true` ラッチ、未ロード時 select の未永続化） — 本番順序（tick/mixin）で回避。
3. キー同一性エッジ（trim・同名同一 description の衝突・`" | "` 含有名の表示） — Java Sound の制約。
4. 境界テスト残部（`mixerKey` null 引数・dedupe の null 要素/blank ラベル等）＋文字列契約検証の理論的限界。
5. 検証記録の記載更新（本再確認後、指揮官が 502 件・最終 VQA P3=0・残置一覧へ更新済み）。
