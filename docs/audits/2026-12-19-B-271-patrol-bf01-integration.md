# B-271 独立統合パトロール（受付bf019c00対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付bf019c00対応の最終提出パッケージ（計画書bf019c00節、設計§14、検証記録§1末尾/§2/§3/§6/§7、`bundle-bf01-final-1.txt`、before/after manifest、`unit-tests-bf01-final-1.log`、`test-results-bf01-final-1/` 260 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-bf01-*.md` 4本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `160DB89313C8AF828F3ECDDC4FAE626BD9413C99BEE655A3CCC9CE3E419236CD` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。
- `unit-tests-bf01-final-1.log` はSHA `BE532F83FB1028333D4FFD86A9AA918E3E37CC7CF06BD1756224057EA51FAB38` でbundle記載と一致し、全8モジュール`:test`実行・UP-TO-DATEなし・BUILD SUCCESSFUL。元XML260本を独立再集計して **2,535 tests / failures 0 / errors 0 / skipped 14**、モジュール別（bags128/cooking435/raid651/player-ux488/core-api199/villager249/enchant208/core-paper177）とXMLハッシュ束も再計算一致。
- 提出2文書SHA: 計画 `973A84F41D7532FAA4FA63FD138E58C8B3AD7ADC5087FB911F514E58F8C24576` / 設計 `C289E86C39D8F373EBBAC310CEC701DA418620877F91DC16057190A995590310` がbundle記載・現物一致。diff-manifest全エントリ現物一致、key54件一致。旧`8eca-final-1`は最終証跡に未使用。
- skip14件は合格に含めず、XMLのskipped14件と`skip-breakdown.txt`が一致（villager1=symlink作成不可、bags5=Registry3+codec2、player-ux8=ItemStack6+codec2）。`mandatory-cases.md`の記載テスト名は最終XMLに全件実在し、旧最終RunID表現は修正済み。
- 受付bf019c00の村人2点（全不在時の運営承認付きinitializeNew分離・通常起動fail-closed、同一接続/トランザクション内世代照合・schema完全検証）が計画・設計・検証記録・パトロール4本で整合。全4体でP0=0/P1=0（SavantクロスチェックはP2=0、他3体は残置P2のみ）。残置P2/P3・未確認は§6/§7へ転記済み。

## 指摘と修正（文書のみ）

- P2: `mandatory-cases.md`の「現行最終は`8eca-final-1`」→`bf01-final-1`へ修正。
- P3: 検証記録§7の旧RunID節の「最終束縛」表現を当時表現へ修正し、bf01パトロールの残置P2（index_list代替、null引数時の世代照合省略、起動後schema/user_version改変の次回起動まで未検出、index_list/表SQL改変テスト一部未カバー、marker操作中不一致のCOMMIT後例外、Error系未捕捉、実Bukkit結合なし等）を§7へ転記。
- P3: 上記以外の残置（承認初期化部分失敗の孤児DB/未消費承認、同一generation tokenの別DB差替え限界、COMMIT後marker検査失敗、fsyncなし、手動照合/復旧手順、field19・実ItemStack/RECOV本番codec、隔離ライブ2回連続・統合後回帰・ロード済みCore JAR同一版）は未確認のまま。Dot結果は再提出前のため未記入。

## 再確認

- 修正後の読み取り確認で残P0/P1なし（残置P2はEmber3体分のみ、SavantクロスチェックP2=0）。提出2文書SHAはbundleと一致したまま不変。本判定は統合・CLOSED・ライブ・本番の承認ではない。
