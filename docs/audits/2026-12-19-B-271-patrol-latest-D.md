# B-271 受付442df3e2改訂版 独立パトロール D（Lane D: UX04+PET04・fugu-player-ux）— 2026-12-19

- 担当: general（`opencode-go/subq-savant-1.4-free#max`、読取専用・自己検証なし）
- 対象: 最新改訂（Dot受付 `442df3e2…`・design `0484D895…`）対応差分
- 初回: **FAIL（P0=0 / P1=1）**
  - P1: `PetRegistryStore` が `pets.yml` 未存在時に `pet-ops.tsv` 履歴や `pets.yml.corrupt-*` 兄弟を確認せず正常空起動し、journal 残存のまま pets.yml 消失→保存で空再生成・データ消失の恐れ（§8.5 PET04 / §2 strict first-run違反）。
- 修正後再パトロール: **PASS（P0=0 / P1=0）**
  - P1解消: 未存在時は `hasHistoryWithoutLedger()`（journal劣化/レコードあり/ファイル残存、`pets.yml.corrupt-*` 兄弟、親列挙不能）で `markLoadBlocked`。完全初回のみ正常。元ファイル不存在時の保全コピー短絡。テスト（CONFIRMED履歴後に削除→writeBlocked・saveSync/Async false・変異拒否・非再生成・再起動後も劣化、corrupt兄弟のみ劣化、完全初回対照）確認。
  - 併せて: `PetVisualService.recoverOrphanedBackpack` 遮断時PDC保持、`PetOperationJournal` の補償段階/親配下CONFIRMED検証・読込COMPENSATED検証/evidence必須・resolveUnknown(COMPENSATED)拒否。テスト追加。
  - D1維持確認: PREPAREDはjournalのみ・yml OPEN/CLOSED固定、未確定OPEN隔離、journal先行・force＋読戻し、strict first-run、既存正規OPEN不変。D2維持確認: 蘇生段階別子op・spawn前DENIED条件、COMPENSATED集約、既存P1/P2修正。
  - 範囲: Lane D1/D2列挙ファイル＋指定テスト（PetOperationLifecycleTest/PlayerUxStorePreservationTest/PetBackAccessoryTest/PetRegistryStoreTest）のみ。
- 残置: P3（初回証拠に `pet-ops.tsv.corrupt-*`/tmp残骸/dangling linkを含まない、stat不能ファイルの厳密な存在不明扱い、既定外ファイル名での兄弟検出/コピー名の不整合）、P2（保全コピーの読込世代SHA照合・アクセス制限、TOCTOU）、テスト未網羅（空journalのみ残存・親列挙不能）。
