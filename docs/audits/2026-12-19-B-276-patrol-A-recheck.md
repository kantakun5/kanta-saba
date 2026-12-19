# B-276 パトロール A 再確認（テスト強化 P2 解消確認）

- 担当: `ember-patrol`（Read-Only） / 実施: 2026-12-19
- **判定: PASS（P0=0 / P1=0 / P2=0 / P3=3）**
- 対象: `ChatInputIconsTest.java` 追加分（`micAndFacesMatchGoldenRows`・引数完全一致契約・`compact()`）、`ChatInputIcons.java`/`ChatVoiceUi.java`/`ChatEmojiUi.java` 現行定義、証跡 XML/サマリー

## 前回 P2 の解消
- **ゴールデン行**: 実装定義の全 48 行（マイク 8＋顔 5 種×8）とテスト期待配列 48 行が完全一致（機械照合）。`assertArrayEquals` により 1 ピクセル変更・行入替・顔順序入替・保持アーム欠落・顔の追加削除を検出可能。
- **引数契約**: 空白除去後の完全一致により、色ハードコード・インデックス固定・引数欠落/順序変更・矩形取り違えを検出可能。本番側 2 呼び出しが期待文字列と一致。
- **実行結果**: 対象テスト再実行 BUILD SUCCESSFUL。証跡 XML `12 tests / 0 failures`（`micAndFacesMatchGoldenRows` 含む）・`fabric-tests-summary.txt` `481 tests / 0 failures / files=73` と整合。件数増（480→481 / 11→12）は追加 1 テスト分と一致、時刻も同一実行窓。

## 残置（P3・非ブロッキング）
- `clampFaceIndex` は本番未使用で `floorMod` 正規化と意味が非対称（設計書記載の仕様内）。
- マイクの保持アームがカプセル/台座から離れて見える（Visual QA PASS 済み・任意改善）。
- 実機 2 run とも再オープン後同 index（コード・単体テストで再抽選を担保、1/25 の偶然の範囲）。
