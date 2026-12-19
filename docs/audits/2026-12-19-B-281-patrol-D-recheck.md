# B-281 パトロール D 再確認（部分表示行ヒット判定 P2 解消確認）

- 担当: `opencode-go/subq-savant-1.4-free#max`（Read-Only・編集/commit なし） / 実施: 2026-12-19
- 対象: 前回 D の **[P2] リスト下端の部分表示行をクリックできる（`rowIndexAt` と `rowRect` の不一致）** への対応
- **判定: PASS（P0=0 / P1=0 / P2=0 / P3=2）**

## P2 の解消確認
- **実装**: `VoiceInputSettingsScreen.rowIndexAt` は index を `0..totalRows-1` に限定したうえで `rowRect(layout, index, scrollOffset) != null` を要求し、描画されない端数帯は `-1` を返す。描画側 `rowRect` と判定が一致。
- **手計算整合**: 540×360 は `listH=224`・可視 10 行・端数 4px。`scroll=0` で端数帯（index 10）は `rowRect==null` → `-1`、最終完全行 9 は非 null → `9`。`scroll=2` でも完全行 11 は非 null でクリック可能（過剰拒否なし）。最大スクロール時も最終行は完全表示され取りこぼしなし。
- **テスト**: `rowIndexAtRejectsPartialRowBandAtViewportBottom` を確認（`listH=224`・端数存在・`rowRect(10)==null`・端数 `-1`・完全行 `9`・`scroll=2` 端数 `-1` / 完全行 `11`）。証跡 XML `VoiceInputSettingsContractTest tests="8" failures="0"`。

## 独立確認（新規回帰なし）
- 独立実行 `cleanTest :fugu-companion-fabric:test` → **76 XML / 503 tests / 0 failures / 0 errors / 0 skipped（BUILD SUCCESSFUL）**、ソース独立計数 **76 ファイル / `@Test` 503** と一致（502→+1）。
- 実クライアント `20261219-141150-slot-3-p36940` / `20261219-141239-slot-3-p6164`: 両 Run `pass=true`/`reportPass=true`/`clientExitCode=0`/`timedOut=false`/`requireCompanion/companionGateVerified=true`/`serverErrorCount=0`/`serverFuguErrorCount=0`/復元 SHA 一致。`pressedViaButton=true`・`realDeviceCount=1`・`screenshot01〜04Ok=true`・選択保存/既定復帰 true。8 枚 PNG 1084×720・docs コピー原本 SHA 一致。
- 14:09 以降の差分は `VoiceInputSettingsScreen`（当該ガード）と `VoiceInputSettingsContractTest` のみ。Jukebox・FOV・録音フロー・他画面・言語に変更なし。

## 新規残置 P3（非ブロッキング）
- 追加テストの `scroll=2` 端数ケースは `totalRows=12` だと上限チェックで `-1` になり新ガード自体は通らない（`totalRows=13` がより直接的な検証）。`assert listH==224` は定数変更に脆い。どちらもテスト堅牢性のみの指摘で実装は正しい。
- `visibleRowCount` の floor により viewport 20〜21px で 1 行が可視 0（極小ウィンドウのみ・描画と判定は一致）。
- 前回 D の P3 8 件（利用不可デバイス表示・保存失敗時表示/全書換・ロケール依存キー・`TEXT_SECONDARY` 4.36:1・一覧固定/操作制約・VQA 拡大/生出力なし・public テストフック・04 自己検証性）は未変更・残置。

## 残置・未検証
- 実マイク録音・実デバイス切替は本 PC に録音ミキサーが無く未検証（検証記録 §5 に明記済み）。`slot-3` 復元一致、保護対象非接触。
