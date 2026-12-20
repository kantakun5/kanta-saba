# B-271 独立統合パトロール（受付25e9f50a対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付25e9f50a対応の最終提出パッケージ（計画書25e9f50a節、設計§15、検証記録§1末尾/§2/§3/§6/§7、`bundle-25e9-final-1.txt`、before/after manifest、`unit-tests-25e9-final-1.log`、`test-results-25e9-final-1/` 261 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-25e9-*.md` 4本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `37500771DB6183A0B3FAEB39D24FC4BCD901F8D98FBBB12C56B3B7C03B8FB780` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。
- `unit-tests-25e9-final-1.log` はSHA `DBEDB21842C375AD63753BB2B2F89BC77FCE9E46D98C44BCDC1DE5651514B085` でbundle記載と一致し、全8モジュール`:test`実行・UP-TO-DATEなし・BUILD SUCCESSFUL。元XML261本を独立再集計して **2,553 tests / failures 0 / errors 0 / skipped 16**、モジュール別（bags128/skip5、villager267/skip3、player-ux488/skip8等）とXMLハッシュ束も再計算一致。
- 提出2文書SHA: 計画 `BA733B0BB34F6A8267ABDFB86E3F8569B81FDDD571A3063807DBE3EBC3EC64B7` / 設計 `905D3271535D9A1F90F46417B155D7F65DD953BE350D6D51904B6C3646E61812` がbundle記載・現物一致。diff-manifest全エントリ現物一致。旧`bf01-final-1`は最終証跡に未使用。
- skip16件は合格に含めず、XMLのskipped16件と`skip-breakdown.txt`が一致（villager3=ItemStack2+symlink1、bags5=Registry3+codec2、player-ux8=ItemStack6+codec2）。`mandatory-cases.md`の記載テスト名は最終XMLに全件実在し、旧最終RunID表現は修正済み。
- 受付25e9f50aの村人2点（承認V2環境/用途/nonce束縛＋独立耐久消費台帳＋CONSUMED検証、屋台材料snapshot/返却義務＋ensurePrepared再投入＋COMMIT後例外区別＋returnToPlayer例外化）が計画・設計・検証記録・パトロール4本で整合。全4体でP0=0/P1=0（SavantクロスチェックはP2=0、他3体は残置P2のみ）。残置P2/P3・未確認は§6/§7へ転記済み。

## 指摘と修正（文書のみ）

- P2: `mandatory-cases.md`の「現行最終は`bf01-final-1`」→`25e9-final-1`へ修正。
- P3: 検証記録§7へ、パトロール残置P2の未転記2件（初期化時の一時インスタンス未close・接続保持なし、barterのworld不在時は例外化で未確認保持）を追記。
- P3/未確認: 承認台帳/marker親dir fsyncなし、部分返却進捗の非永続・offline drop despawn、`samePreparedIdentity`のstate非比較（新規UUIDで実害なし）、`transitionToRefundPending`再試行の返却再実行余地（現状経路なし）、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、既存v2 DB移行なし、コイン0品物のみ交換対象外、field19・実ItemStack/RECOV本番codec、隔離ライブ2回連続・統合後回帰・ロード済みCore JAR同一版は未確認のまま。Dot結果は再提出前のため未記入。

## 再確認

- 修正後の読み取り確認で残P0/P1なし（残置P2はEmber3体分のみ、SavantクロスチェックP2=0）。提出2文書SHAはbundleと一致したまま不変。本判定は統合・CLOSED・ライブ・本番の承認ではない。
