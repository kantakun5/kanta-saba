# B-271 独立統合パトロール（受付8ecaa77c対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付8ecaa77c対応の最終提出パッケージ（計画書8ecaa節、設計§13、検証記録§1末尾/§2/§3/§6/§7、`bundle-8eca-final-1.txt`、before/after manifest、`unit-tests-8eca-final-1.log`、`test-results-8eca-final-1/` 260 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-8eca-*.md` 4本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `1A348CBCB668C2E21188DF557DCD918D94446E12D4DB1D4B8321029282162AC1` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。候補ファイルSHA全件再計算で不一致なし。
- `unit-tests-8eca-final-1.log` はSHA `07E62C2449F7CD51728421DC1D5BA51315CD8FC3F73A3FAD7105ECD22308CE0D` でbundle記載と一致し、全8モジュール`:test`実行・UP-TO-DATEなし・BUILD SUCCESSFUL。元XML260本を独立再集計して **2,523 tests / failures 0 / errors 0 / skipped 13**、モジュール別とXMLハッシュ束も再計算一致。
- 提出2文書SHA: 計画 `1A473DEF021376E3F4FBCB1E8AA915F91A903A3C7ADA9047DA44613235316266` / 設計 `D60BADA4A7D3136DFDA252ADE12FB083C01F15E14D6A68BCC4D64BC3391A209B` がbundle記載・現物一致。diff-manifest全エントリ現物一致。旧`e191-final-1`は最終証跡に未使用。
- skip13件は合格に含めず、XMLのskipped実名13件・`skip-breakdown.txt`・各文書の内訳（bags5=Registry3+codec2、player-ux8=ItemStack6+codec2）が一致。`mandatory-cases.md`の8eca追加12テスト名を含む記載テスト名は最終XMLに全件実在。
- 受付8ecaa77cの村人2点（DB欠落/真正初回分離・openExisting非作成、COMPLETED失敗時の配布済み保留/成功副作用停止）が計画・設計・検証記録・パトロール4本（Ember×3＋Savant×1）で整合。全4体でP0=0/P1=0（SavantクロスチェックはP2=0、他3体は残置P2のみ）。残置P2/P3・未確認は§6/§7に明記。

## 指摘と修正（文書のみ）

- P2: 計画232行・設計§13.2のパトロール判定が「全4体P2=0」となっていた→「全4体でP0=0/P1=0（SavantクロスチェックはP2=0、他3体は残置P2のみ）」へ修正し、提出2文書SHA変更に伴い`8eca-final-1`を再実行してbundle/manifest/log/XML/検証記録§2を更新。
- 参考所見: 再実行前のdiff-manifest記載のbundle系SHA不一致→再実行後にdiff-manifestを再生成して現物一致へ更新。
- P3/未確認: 実Bukkitサービス結合なし、破損/孤立wal/shm・世代不一致の運用復旧手順、delivered-pending/REFUND_PENDINGの手動照合手段・無期限ブロック、COMPLETED済み再コールバックの副作用再実行可能性、delivered-pending記録自体の失敗時はDB上未配布と区別不能、余分index/view/trigger未検証・検証後TOCTOU、field19・実ItemStack/RECOV本番codec、隔離ライブ2回連続・統合後回帰・ロード済みCore JAR同一版は未確認のまま。Dot結果は再提出前のため未記入。

## 再確認

- 修正後の読み取り再確認で残P0/P1なし（P2はEmber3体の残置P2のみで新規阻害なし、SavantクロスチェックP2=0）。提出2文書SHAはbundleと一致したまま不変。本判定は統合・CLOSED・ライブ・本番の承認ではない。
