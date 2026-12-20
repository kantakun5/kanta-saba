# B-271 独立統合パトロール（受付d62765a7対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付d62765a7対応の最終提出パッケージ（計画書d62765a7節、設計§18、検証記録§1末尾/§2/§3/§6/§7、`bundle-d627-final-2.txt`、before/after manifest、`unit-tests-d627-final-2.log`、`test-results-d627-final-2/` 262 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-d627-*.md` 5本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0 / P2=0

## 確認済み

- 初回統合パトロールで計画・設計のパトロール判定（「初回4体は全4体P0=0/P1=0」と「ゲートP1 1件」の併記）の自己矛盾P2を指摘→「ゲート担当は初回P1 1件＋P2 2件、返金/回帰/クロスチェックは初回P0=0/P1=0、修正後の再確認P0=0/P1=0、全4体最終P0=0/P1=0」へ修正し、`d627-final-2` で再束縛。
- `bundle-d627-final-2.txt` のbefore/after manifest SHA-256は両方 `6CA2D8FECD8B598B5E34DD0966EA2A922710B245D6A516E640A15C9B0707A574` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。
- `unit-tests-d627-final-2.log` はSHA `4C8EC681F509F86565F4A86D59EDC69CD786E343A7C4BD6689B99FCEB8B008CB`、元XML262本の結合SHA `3D20EB7D28BBAE221E775E8C402B4B758F647CC94EDA0C2278CF0CE82A1D1EC7` でbundle・現物再計算一致。全8モジュール`:test`実行・UP-TO-DATE/FROM-CACHEなし・BUILD SUCCESSFUL、独立再集計 **2,589 tests / failures 0 / errors 0 / skipped 16**。
- 提出2文書SHA: 計画 `9BD524953AE86B839CE59B1E62A84983E4022E09B6388889F72CCC9051E9AE5F` / 設計 `A27D4D17D532BC07152FFFA43D1DD7939D37913CF6C3B809CE61F1CCB52E2307` がbundle・現物一致。Core証拠ソース5件も一致。
- `diff-manifest.txt` 4,777エントリ（??4709/M68）全件現物SHA一致・欠落なし、キー束縛54件もmanifest一致。旧`d627-final-1`は最終bundle・提出2文書・検証記録から参照0（証跡フォルダ内の履歴のみ）。
- skip16件は合格に含めず、XMLのskipped16名と`skip-breakdown.txt`が名前まで一致（villager3/bags5/player-ux8）。`mandatory-cases.md`のメソッド名は最終XMLに全件実在（未一致3件はクラス名のみの参照）。
- 受付d62765a7のP1対応（`tryBuy`/`tryCompanionBuy`＋`ShopCompanionBridge` strict装備・quote＋private装備経路、inFlight/予約/除去/PREPARED/課金前拒否、既存`VillagerPurchaseJournal`保留は登録のみ、schema v5コイン確定の別耐久状態・注文/所有者/固定キー/金額SQL束縛・冪等、材料終端拒否でもコイン確定をUNKNOWNにしない、固定キー不明/COMMIT不明はUNKNOWN・自動再送/解除なし、旧RETURN_CONFIRMED非流用・終端拒否、再受付時の「材料の返却は照合待ち」＋確定/不明/混在表示・識別子非公開、装備コーディネータ起動回復は別台帳/mailbox権利で対象外の明記、監査訂正文の反映）が計画・設計§18・検証記録・パトロール5本で整合。
- 4体判定: ゲート初回P0=0/P1=1/P2=2→再確認P0=0/P1=0/P2=1、返金P0/P1=0/P2=3、回帰P0/P1=0/P2=2、SavantクロスチェックP0/P1=0/P2=3で、各記録・検証記録と一致。残置P2/P3・未確認は§6/§7に明記。Dot結果未記入は提出前として妥当。

## 残置（文書記載どおり未解消）

- コイン0次元の一部混在表示、コイン確定済み行の再記録false・述語のstate/符号非検証、callback/markCoin COMMIT不明の直接テストなし、`deliverItem`死蔵、手動照合/解除コマンドなし、実Bukkit本人受領・復旧・配備、隔離ライブ2回連続・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。
- 本判定は統合・CLOSED・ライブ・本番の承認ではない。
