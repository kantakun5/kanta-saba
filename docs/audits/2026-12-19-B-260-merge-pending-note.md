# B-260 main 統合保留メモ（2026-12-19）

- ブランチ `feat/b260-jukebox-mob-headbang` は実装・検証・最終独立パトロール A/B/C PASS まで完了（HEAD `f4bcb75e`、作業ツリーの追跡変更なし、未追跡は生フレーム `docs/audits/2026-12-19-B-260-evidence-shots/frames-run{1,3,4}` のみ）。
- `fugu-coord.ps1 check-main-clean` が `clean=false dirtyCount=4` を返したため、並列ルール「`main` 汚れ時は無理せず merge リースを解放して報告」に従い **main 統合は実施しなかった**（merge リース未取得）。
- main 作業ツリーの残存 dirty（すべて他レーン/他作業の成果物で B-260 無関係、未接触）:
  - `distribution/spikes/cooking-models/__pycache__/`
  - `docs/audits/2026-12-19-commander-repo-analysis-design-memo.md`
  - `docs/audits/2026-12-19-gacha-improvement-candidates.md`
  - `docs/audits/2026-12-19-jinarashi-recheck/`
- なお main にあった B-260 の古い未コミット計画書コピー（Dot 監査提出時のもの）は `git checkout --` で main HEAD に戻し、B-260 の未追跡 `docs/audits/2026-12-19-B-260-villager-headbang-investigation.md`（ブランチ追跡版と SHA-256 一致）は merge 時の上書き衝突回避のため削除した。これらは B-260 自身の作業コピーであり他レーンの作業には触れていない。
- main が clean になった後、`fugu-coord.ps1 acquire -Owner ses_d76648e23ffeNobX5enamhEjoy -Resources merge -Wait` → `check-main-clean` → `git -C "C:\Users\12100f\Desktop\じさく" merge --no-ff feat/b260-jukebox-mob-headbang` → `release` → `lane-done` の順で統合可能。

## 追記（2026-12-19 統合完了）

- ユーザー承認「進める（branch最新版優先）」に基づき、他レーン未追跡 3 件は非接触のままコンフリクト 2 件（計画書・改番メモ）をブランチ最新版で解決し、main へ統合済み（merge `3b28679b`、統合記録 `cf689be5`）。詳細は [2026-12-19-B-260-main-integration.md](2026-12-19-B-260-main-integration.md) を参照。本書は統合前の保留記録として保存する。
