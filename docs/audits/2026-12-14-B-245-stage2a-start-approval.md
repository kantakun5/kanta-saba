# B-245a-sandbox 段階 2A 独立着工許可票（別票）

- **許可日時**: 2026-12-14 17:25 JST
- **許可主体**: ユーザー（本会話での明示承認「１」）
- **対象範囲**: **`B-245a-sandbox`（単体・隔離基盤）のみ**（実サーバー接続・実経済・実クライアント・本番操作はすべて対象外・OFF 固定）
- **段階 1 参照判定票**: Dot 独立再監査（受付 ID `80fbdad0c5bfbfad0d047ab47a9610a7da834a3d7eb8557c5efcec26246cb7ab`）
  - `C:\Users\12100f\Desktop\監査\OpenCode-80fbdad0c5bfbfad0d047ab47a9610a7da834a3d7eb8557c5efcec26246cb7ab\判定票.md`
- **明示採用した凍結 3 ファイル SHA-256（作業ツリー反映後実測一致）**:
  1. `docs/batches/B-245-FUGU-LIFE-REBORN.md`: `2A0D2A0986CA08874DE9131BC4A45FE6274420177333A3EF8C87F254AD4050A2`
  2. `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md`: `660E9584B80C81D1D74F6A360AC13A6828A846CB418A6E6F5CB51BD7797CB3A8`
  3. `docs/audits/2026-12-14-B-245-v9-resubmit-manifest.md`: `55DF49F2124D7605DBE04C43CAF45F75AC63C9D724681FF5FCC2D1DD4A17249F`
- **着工前無変更照合＆承認後同期・登録再照合**:
  - 着工前作業枝 `HEAD`: `1189582bf0ce51ac61e553fb93e7179ac866f7d5`（既存追跡ファイル変更 `0` 件）
  - 承認後 `main` 同期（`git merge --ff-only main`）: `a241d972f969632f58383b407791665952fa5243`（`check-main-clean` = `clean=true`）
  - 承認後レーン登録（`fugu-coord.ps1 lane-register`）: `ses-b245-life-jobs-revival` / `feat/b245-life-jobs-revival` / `modules=fugu-core-api,fugu-life-core,fugu-life,docs`
  - 共有モジュール再照合: `fugu-core-api` は `ses-b238-navigation-wave-c` と重複（2026-12-13 21:35 JST ユーザー事前調整済・既存ファイル無変更＋新規 5 SPI のみ追加）。`fugu-life-core`・`fugu-life`・`settings.gradle.kts` 競合 `0` 件。
- **段階 2B 方針（ユーザー承認済）**:
  - **実装先行・RUN 前に 2B 確定**。本段階では OS/VM 設定変更・管理者権限操作・隔離 RUN（Gradle テスト/JAR 検証実行）を行わず、ソース実装および 4 体独立パトロールによる静的検証を先行する。RUN 実行直前に段階 2B 隔離構成を別途確定し、独立 2B 適用記録票を作成する。
- **実装＆パトロール体制**:
  - 実装係: `meta/muse-ember-1.1#max`（ファイル非重複並列・自己検証禁止）
  - 独立パトロール: `meta/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1（計 4 体・新規セッション・Read-Only・モジュール/観点分割）
