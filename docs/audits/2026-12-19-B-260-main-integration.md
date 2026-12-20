# B-260 main 統合記録（2026-12-19）

- **対象**: `feat/b260-jukebox-mob-headbang`（HEAD `170dcca0`）→ `main`
- **統合コミット**: `3b28679b`（parents: `9eafe1de` = main 統合前 / `170dcca0` = B-260 ブランチ先端）
- **merge リース**: `lease-5e77f8441978`（取得 → 統合・検証・記録後に解放）
- **ユーザー承認**: 2026-12-19「進める（branch最新版優先）」— 他レーン未追跡 3 件は非接触のまま、コンフリクト 2 ファイルはブランチ最新版を採用して統合

## コンフリクト解決

main に保全コミット `1790616e` として取り込まれていた B-260 の古いスナップショットと add/add コンフリクトした以下 2 ファイルを、ブランチ最新版（`git checkout feat/b260-jukebox-mob-headbang -- <path>`）で解決した。

- `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`
- `docs/audits/2026-12-19-B-260-renumber-note.md`

その他のコンフリクトはなし。main 作業ツリーの他レーン未追跡 3 件は未接触・未コミット。

- `distribution/spikes/cooking-models/__pycache__/`
- `docs/audits/2026-12-19-commander-session-analysis.md`
- `docs/audits/2026-12-19-jinarashi-recheck/`

## 統合後検証（main / `3b28679b`）

| 項目 | 結果 |
|---|---|
| `:fugu-jukebox:test` | **184 tests PASS**（failures=0 / errors=0） |
| `:fugu-companion-fabric:compileClientBotJava` | **PASS** |
| `:fugu-companion-fabric:test` | 既存 main の `PetBackAccessoryGeometryTest` 初期化エラー 1 件のみ（`com/mojang/blaze3d/vertex/VertexConsumer` 未解決・B-208/B-183 由来・`docs/audits/2026-12-19-B-270-verification.md` §9 で既存 main 事象として記録済み・B-260 変更外） |
| B-260 変更の完全性 | ブランチ先端からの B-260 変更パスについて `git diff main^2 HEAD -- <paths>` が空（欠落・改変なし） |
| main^1 既存ファイルの保全 | `git diff --diff-filter=D main^1 HEAD` が空（マージによる削除なし） |
| `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` | B-260 からは未編集（保護ルール遵守・統合時の変更なし） |

ブランチ側の事前検証（単体 592 PASS・実クライアント `jukebox-v2` 2 回連続 PASS・b165 ライブ 2 回連続 PASS・4 シナリオ回帰・`/mspt` 計測・独立パトロール A/B/C 全 PASS）は [2026-12-19-B-260-final-verification-summary.md](2026-12-19-B-260-final-verification-summary.md) を参照。

## 残置・注意

- 未追跡の生フレーム `docs/audits/2026-12-19-B-260-evidence-shots/frames-run{1,3,4}/` は容量が大きいため main 未コミット（作業 worktree ローカル保管のみ、`docs/audits/2026-12-19-B-260-evidence-shots/README.md` に扱いを記載）。
- 本番環境・`pins.json`・本番データ・秘密・人 OP 名・他レーン計画書には未接触。
- 検証スロットは B-260 ライブ検証後に元 config / JAR へ復元済み（詳細は最終検証サマリ参照）。
