# LCO01 独立再検証（savant クロスチェック）

- 対象: `じさく` main HEAD `c627cacf`（静的読取のみ）
- 基準: じならし監査 main `c3898bb5`（2026-12-15）
- 原票: `docs` 外の監査票 生活18 の LCO01、round2 再判定 生活01 第2節

## LCO01 判定: UNFIXED

- 現行根拠: `fugu-cooking/src/main/java/dev/fugu/cooking/db/CookingDatabase.java:760-762,772`（整合性検査成功後に無条件で圧縮）、同 `:898-921`（圧縮集合は DB 3 表の有効 ID のみで、ジャーナル全行の取込照合はない）、`fugu-cooking/src/main/java/dev/fugu/cooking/db/DurabilityJournal.java:600-662`（読取失敗は警告して return、破損・未知行は捨てて `lastReadOffset` を進める 660 行）、同 `:415-419,470-524`（得られたメモリ状態だけで一時ファイルを fsync し、原子的置換で元を置換）。
- 基準からの変更: `DurabilityJournal.java` は `c3898bb5..c627cacf` で無変更（diff --stat に現れない）。`CookingDatabase.java` と `FuguCookingPlugin.java` は B-251/B-253/B-262/B-238 等で変更されているが、起動時の圧縮呼出しと読取完全性の扱いに変更はない（差分は日次依頼テーブル等の追加が中心）。
- 成立条件: DB は健全。ジャーナルが全行解釈不能、または初回と圧縮時の読取失敗が重なり、同ディレクトリでの一時ファイル作成・置換が成功する。1 行破損ならその行のみ、全行なら救済台帳全体が対象。未対応の行種別も破損扱い。読取失敗時の置換成功を主張するものではない。
- 確信度: 高（根拠コードが基準から不変。静的判定であり、実損・外部退避の有無は未確認）
