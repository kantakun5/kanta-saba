# B-271 独立統合パトロール（受付e1916442対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付e1916442対応の最終提出パッケージ（計画書e191節、設計§12、検証記録§1末尾/§2/§3/§6/§7、`bundle-e191-final-1.txt`、before/after manifest、`unit-tests-e191-final-1.log`、`test-results-e191-final-1/` 260 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-e191-*.md` 3本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `A312B23FD9B9726F5DC8EAE2D9F0B712EC3FCB81A1BD29B7CC52C6012CD6CEBF` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。候補85ファイルも現物一致。
- `unit-tests-e191-final-1.log` はSHA `C7D257AFAF7B28A6A4840FA80071A9AB28C326E949623DF8098EFE192B2C8BE8` でbundle記載と一致し、全8モジュール`:test`実行・UP-TO-DATEなし・BUILD SUCCESSFUL。元XML260本を独立再集計して **2,511 tests / failures 0 / errors 0 / skipped 13**、モジュール別（bags128/cooking435/raid651/player-ux488/core-api199/villager225/enchant208/core-paper177）とXMLハッシュ束も再計算一致。
- 提出2文書SHA: 計画 `8415E5A11744B1039AC059A3BDCE5243CBA781728E2B99B8AF383B44762DEE0A` / 設計 `B34EE76BDD718BB429BB9D86787A0580FBEDE0B1B10BD47EF09CF13BE754E001` がbundle記載・現物一致。diff-manifest key53件・候補85ファイル・Core証拠5件がbundle/現物と一致。旧`f949-final-1`は最終証跡に未使用。
- skip13件は合格に含めず、XMLのskipped実名13件・`skip-breakdown.txt`・各文書の内訳（bags5=Registry3+codec2、player-ux8=ItemStack6+codec2）が一致。`mandatory-cases.md`の記載テスト名は最終XMLに全件実在（新規`VillagerPurchaseJournalTest`7件含む）。
- 受付e1916442の条件付き指摘3点（村人耐久注文・起動復元/返金義務、料理AI非2xx UNKNOWN、宴会trusted fileKey限定cleanup/権限変更）が計画・設計・検証記録・パトロール3本（Ember×3）で整合。追加P2修正（REFUND_PENDING固定化・順序統一、fileKeyなし時カスタムストア非呼出し）後の再確認もP0=0/P1=0/P2=0。残置P2/P3・未確認は§6/§7に明記。

## 指摘と修正（文書のみ）

- P2: `verification.md` の受付65da残置「共通」行が旧`f949-final-1`/skip13を最終束縛と記載→当時の`65da-final-2`/XML259/skip12の履歴へ修正し、f949/e191修正で更新済みと明記。料理AIの旧非2xx記述もe191でUNKNOWN修正済みと明記。
- P3/未確認: 実Bukkitサービス結合なし、fileKeyなし環境のpath確認→削除間TOCTOU、購入注文DB移行・復旧手順、field19・実ItemStack・RECOV本番codec、隔離ライブ2回連続・統合後回帰・ロード済みCore JAR同一版は未確認のまま。Dot結果は再提出前のため未記入。

## 再確認

- 修正後の読み取り再確認で残P0/P1なし（残P2はロード済みCore JAR同一版未証明の運用条件のみ）。提出2文書SHAはbundleと一致したまま不変。本判定は統合・CLOSED・ライブ・本番の承認ではない。
