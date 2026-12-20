# B-271 独立統合パトロール（受付318939f2対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付318939f2対応の最終提出パッケージ（計画書318939f2節、設計§17、検証記録§1末尾/§2/§3/§6/§7、`bundle-3189-final-1.txt`、before/after manifest、`unit-tests-3189-final-1.log`、`test-results-3189-final-1/` 261 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-3189-*.md` 4本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0 / P2=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `696B8A703731568CFF8854D270823E0CCC7D56CDFDC37D25BE783D94057A1B0F` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。
- `unit-tests-3189-final-1.log` はSHA `6CD50A8C307297E6DA32A7540AD9551E80F21172B7F19275C5F71CAC0738CD39`、元XML261本の結合SHA `1981229FC137C9C2E5725A3AC407DA2B8372BD5A7F34D4B0FD5F30164F2A7AF0` でbundle・現物再計算一致。全8モジュール`:test`実行・UP-TO-DATEなし・BUILD SUCCESSFUL、独立再集計 **2,566 tests / failures 0 / errors 0 / skipped 16**、モジュール別内訳も一致。
- 提出2文書SHA: 計画 `01F4DD51FCCCCA1B16230F3F2F1F74B529AC5FE2D355B171C54C711C698CBAEB` / 設計 `EE1CF13AEF70448C4ED3051DD9E52C45BDDE7A93D1DCB3D93C9F8BEAB9FE8648` がbundle記載・現物一致。Core証拠ソース5件も一致。
- `diff-manifest.txt` 全4,233エントリが現物とSHA一致、key 54件・候補86ファイルはbundle manifestと一致、生成後変更なし。旧`9c89-final-1`は歴史記述のみで最終証跡に未使用。
- skip16件は合格に含めず、XMLのskipped16名と`skip-breakdown.txt`が一致（villager3=ItemStack2+symlink1、bags5=Registry3+codec2、player-ux8=ItemStack6+codec2）。`mandatory-cases.md`の記載テスト名は最終XMLに全件実在し、履歴節は旧RunIDを「当時」と明記（現行最終は`3189-final-1`）。
- 受付318939f2のP1（`addItem`成功を耐久受領とみなさず、barter返却経路の在庫付与/地面ドロップ/残数縮小/RETURN_CONFIRMEDを除去、全量snapshot＋`ACQUIRED_PENDING_RETURN`＋固定理由`material_return_unconfirmed`の非終端hold、再起動後block・自動再付与/自動返金再送なし、返却完了を主張しない文言）が計画・設計§17・検証記録・パトロール4本で整合。コード上も`RETURN_CONFIRMED`書込なし、`beginMaterialReturn`はsnapshot非変更を確認。
- 4体判定: return-hold PASS（P0/P1=0）、refund P0/P1=0/P2=1、regression P0/P1=0/P2=3、crosscheck PASS（P0/P1=0/P2=0）で検証記録の記載と一致。残置P2/P3・未確認（実Bukkit結合、隔離ライブ、field19等）は§6/§7に明記。Dot結果は提出前のため未記入で整合。

## 注記

- 計画書の「残置P2のみ」はcrosscheckの残置P3を簡略化した表現（§7には明記）。本判定は統合・CLOSED・ライブ・本番の承認ではない。
