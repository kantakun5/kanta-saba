# B-271 独立統合パトロール（受付9c895062対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付9c895062対応の最終提出パッケージ（計画書9c895062節、設計§16、検証記録§1末尾/§2/§3/§6/§7、`bundle-9c89-final-1.txt`、before/after manifest、`unit-tests-9c89-final-1.log`、`test-results-9c89-final-1/` 261 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-9c89-*.md` 4本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `DB7F9D18A27C70CE38FCE0936972D6CE870FEB1D4CCA922AB2D4B210DE5FEE5B` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。
- `unit-tests-9c89-final-1.log` はSHA `D0D0E48F631BBB97CA56AC0B510B93D4F939FD881EB3664CD6AE6380AD6C8521` でbundle記載と一致し、全8モジュール`:test`実行・UP-TO-DATEなし・BUILD SUCCESSFUL。元XML261本を独立再集計して **2,564 tests / failures 0 / errors 0 / skipped 16**、モジュール別とXMLハッシュ束も再計算一致。
- 提出2文書SHA: 計画 `897B07AE2488D110CAD95DD7C2B98B36617B7E4F4E4F42FCFB595B2877B5745B` / 設計 `F33CC20A4C079A0EB308AF34805B6B1BC5726806F31B64834EF33141D9EB0093` がbundle記載・現物一致。diff-manifest全エントリ現物一致。旧`25e9-final-1`は最終証跡に未使用。
- skip16件は合格に含めず、XMLのskipped16件と`skip-breakdown.txt`が一致（villager3=ItemStack2+symlink1、bags5=Registry3+codec2、player-ux8=ItemStack6+codec2）。`mandatory-cases.md`の記載テスト名は最終XMLに全件実在。
- 受付9c895062の屋台2点（除去前PREPARED/材料snapshot/取得状態耐久化・コイン0交換も同様、オンライン完全収納時のみ返却確認・ドロップ不使用・未確認残数耐久狭窄）が計画・設計・検証記録・パトロール4本で整合。全4体でP0=0/P1=0（SavantクロスチェックはP2=0、他3体は残置P2のみ）。残置P2/P3・未確認は§6/§7へ転記済み。

## 指摘と修正（文書のみ）

- P2: 検証記録§2のskip一覧の旧テスト名`materialReturnThrowsWhenUnreturnableInsteadOfSilentSuccess`→最終XML実在の`materialReturnRequiresFullOwnerInventoryFitAndNeverDrops`へ修正。
- P2: `mandatory-cases.md`修正後に`diff-manifest.txt`を再生成し全SHAを最終版へ一致。
- P3: `mandatory-cases.md`履歴節の「現行最終」表記を`9c89-final-1`へ更新。
- P3/未確認: 物理付与後〜RETURN_CONFIRMED/残数書込失敗時は照合時に在庫突合が必要（自動再付与なし）、addItem例外/null leftover/実配線直接テストなし、返却確認済み再試行ガードなし（自動経路なし）、返却不能時のコイン返金も保留、`PENDING_RETURN`v4実質到達不能、v3 DB移行なし、全消去後に旧承認を台帳ごと戻す原理的限界、親dir fsyncなし、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、field19・実ItemStack/RECOV本番codec、隔離ライブ2回連続・統合後回帰・ロード済みCore JAR同一版は未確認のまま。Dot結果は再提出前のため未記入。

## 再確認

- 修正後の読み取り確認で残P0/P1なし（残置P2はEmber3体分のみ、SavantクロスチェックP2=0）。提出2文書SHAはbundleと一致したまま不変。本判定は統合・CLOSED・ライブ・本番の承認ではない。
