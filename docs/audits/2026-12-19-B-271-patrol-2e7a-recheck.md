# B-271 独立パトロール再確認（受付2e7a8185対応・3修正の確認）

- 日時: 2026-12-19
- 対象: 料理原子的marker clear／宴会SQL例外UNKNOWN・前後像スナップショット／ペット同一世代登録検証
- モデル/担当: Muse Ember 1.1 max ×3（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-2e7a-1.log` / `bundle-2e7a-1.txt`（実行ID 2e7a-1、全8モジュール・2,387 tests・0/0/skip12、cooking 413、player-ux 436、core-paper 177、候補不変、XML259）

## 判定: PASS（P0=0 / P1=0 / P2=0）

- 料理（`patrol-2e7a-cooking-marker.md`）: `.next`原子的rename、失敗時pending残存・`.next`非削除・false/未反映、`.next` tri-state遮断、現行marker欠落`marker-missing-current`隔離とlegacy backfill分離を確認。P0–P3=0。
- 宴会（`patrol-2e7a-feast.md`）: DB段SQLException/Runtimeの親子UNKNOWN保持、明示falseのみDENIED、eat両分岐の前像＋期待後像スナップショット（保存失敗・不一致でDENIED/副作用0、再起動読戻し）、decField REPORT化を確認。P0=0/P1=0、P3残置（期待後像差分検証範囲、Error系捕捉、親op/kind不一致テスト）。
- ペット（`patrol-2e7a-pet.md`）: Currency/Control同一Plugin・classloader・Core control provider・非空version・status前後再取得一致、DISPATCH_BOUNDARY内検証済み同一インスタンスへの直接投稿、テストseam未証明既定、ソースSHA非承認を確認。P0=0/P1=0、P2残置はロード済みJAR同一版未証明をdocsで明記する条件、P3残置（control prefix、Bukkit経路モックテスト）。

## 判定根拠
P0/P1なし。P2は最終docs更新・最終RunID束縛で解消、P3は検証記録§7に残置。
