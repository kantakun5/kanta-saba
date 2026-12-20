# B-265 監査報告: BlockGen 生成最適化（Helium 既定化・プロンプト軽量化・家具形状ガイド・プレビュー視認性・比較ベンチ）

- **実施日**: 2026-12-19
- **対象ブランチ**: `feat/b265-blockgen-helium-opt`（基点 `feat/b264-block-mesh` commit `39a94169`、同一 worktree）
- **計画書**: [B-265-BLOCKGEN-HELIUM-OPT.md](../batches/B-265-BLOCKGEN-HELIUM-OPT.md)（CLOSED）
- **総合判定**: **PASS**（単体テスト 81/81、実 AI 最終ベンチ取得、独立パトロール初回 P1=1→修正後 再パトロール4体全員 P0=0/P1=0）

---

## 1. ユーザー確認済み方針と実装

| 項目 | 内容 |
|---|---|
| 既定モデル | `WorkerConfig.DEFAULT_AI_MODEL` を `gemini-4-hydrogen-high` → **`gemini-helium-medium`**（`--ai-model` 上書き・他検証は維持） |
| プロンプト軽量化 | 生成プロンプト **2,827字 → 1,748字**（机プロンプト時。テストfixture 1,756字、編集プロンプト 1,628字）。必須スキーマ・座標系・全上限・8種 texture op の kind 別許可キー・`Resolution edge:` 行・物理ヒント7項目・`Player prompt` を維持し、テストで ≤1,800字と必須語を担保 |
| 家具形状ガイド | 部材分割・左右対称/安定・底面 y=0、机は天板厚1〜2 units・天板高12〜16 units・脚2〜3 units 角/側板・任意で引出し/横梁/縁取り、素材3〜5種、40〜160ポリゴン目安・頂点再利用を生成/編集プロンプトへ追加 |
| プレビュー視認性 | 透明背景 → 不透明スタジオ縦グラデーション（`#D6DBDF→#AEB6BC`、α=255）。非対称3灯（key/fill/top）＋diffuseクランプ＋金属sheen/specularキャップで暗色ステンレスでも面の向き・部材・影を判別可能に。384×384・2×2 SSAA・透視3/4・auto-fit・Zバッファ・両面・平面投影・決定論・PNG 65,536 bytes 上限を維持 |
| 自動リトライ | **未実装（ユーザー選択外）**。既存の AI HTTP 60s / 推論60s / 全体75s・上限定数・`CustomModelAst` 契約・厳格パーサは不変 |
| 変更範囲 | `fugu-blockgen-worker` 3ファイル（`WorkerConfig.java`, `AgLocalChatClient.java`, `ModelPreviewRenderer.java`）＋テスト2ファイル＋`docs/` のみ。`fugu-contracts` / `fugu-blocks` / サーバー / 本番 / `distribution/` / `pins.json` / `STATUS.md` / `NEXT-CONTEXT.md` 非接触 |

### 事前調査（モデル別実測、実ローカル AI ブリッジ）

- `gemini-helium-high`: フル/コンパクトとも content 空（worker 422/504、直接ブリッジでも `content_len=0`）。
- `gemini-helium-xhigh`: 60秒タイムアウト。
- `gemini-helium-medium`: 有効時は 4×2・128〜168頂点/96〜126ポリ/4素材、18〜35秒。ただし約1/3〜1/2で `finish_reason=stop` かつ `content=""` の空応答が発生（温度0/0.3/0.8、`response_format` 追加でも同様）。
- `gemini-helium-low`: 15.6〜17秒・有効 4/4（直接3＋worker1）と高速安定だが、ユーザー選択により既定は medium。

---

## 2. 単体テスト

実行: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-blockgen-worker:test --rerun-tasks --no-daemon`

- **BUILD SUCCESSFUL in 12s**、**81 tests / failures 0 / errors 0 / skipped 0**
  - `AgLocalChatClientPromptTest` 4（既定値・上書き・必須語・≤1,800字・家具ガイド・編集プロンプト）
  - `BlockGenCoordinatorTest` 16 / `BlockGenWorkerServerTest` 22 / `ModelAstParserTest` 19 / `ModelMaterialRasterizerTest` 8
  - `ModelPreviewRendererTest` 12（背景リテラル4隅・geometry-only前景・影専用・暗色3面代表輝度差≥6・白飛び・metallic/roughness単独・決定論・PNG往復・予算・tri/quad・invalid AST）
- Fat JAR: `FuguBlockGenWorker-0.1.0-S9.jar`（373,653 bytes、分離ビルド出力）
- ログ: [gradle-worker-test.log](2026-12-19-B-265-blockgen-helium-opt/gradle-worker-test.log)

---

## 3. 実 AI 最終ベンチ（最終 JAR・最終レンダラ・`--ai-model` 未指定）

隔離 Worker（`127.0.0.1:18815`、使い捨て WorkDir、secret は終了時削除、プロセス停止確認済み）→ ローカル AI ブリッジ（`127.0.0.1:28895/v1`）。自動リトライなし・4試行を順次実行。

| 試行 | プロンプト | 結果 | 時間 | footprint | 頂点/ポリ/素材 | プレビュー |
|---|---|---|---:|---|---:|---|
| desk-1 | 4x2マスのモダンな黒いステンレス机を生成して | SUCCEEDED | 37,287 ms | 4×2 | 184 / 138 / 5 | 384×384, 29,104 B, SHA `9342082f…` |
| desk-2 | 同上 | FAILED (`MODEL_AST_INVALID`, 422) | 21,166 ms | — | — | — |
| desk-3 | 同上 | SUCCEEDED | 19,360 ms | 4×2 | 112 / 84 / 4 | 384×384, 34,122 B, SHA `2abde1d2…` |
| chair-1 | 2x1マスの木製チェアを生成して | FAILED (`MODEL_AST_INVALID`, 422) | 24,305 ms | — | — | — |

- **成功率 2/4（机 2/3、チェア 0/1）**。失敗は worker の汎用 `MODEL_AST_INVALID`（空・不正JSON・スキーマ違反を同一コードへ集約）。事前直接調査の空 content 症状と整合。
- 事前調査の `gemini-helium-medium` 旧プロンプト（直接 3/4・worker 0/1）と同程度の空応答率が残る。**自動リトライなしのため再生成が必要な場合がある**。
- ベンチ比較: [benchmark-comparison.md](2026-12-19-B-265-blockgen-helium-opt/benchmark-comparison.md) / 生データ [bench-summary.json](2026-12-19-B-265-blockgen-helium-opt/bench-summary.json)。B-264 旧 `hydrogen-high` 基準（46.9s、168/99/4、32,930B）。成功時の生成速度は 19.4〜37.3s で必ずしも旧より速くないが、プロンプトは約38%減、形状ガイドで机らしい部材構成を確認。
- 隔離確認: worker ログは listening 行のみ、err 空、secret ファイル削除、18815 待受解放。

---

## 4. プレビュー視認性

- 同一 B-264 モデルの比較: 旧 [comparison-before-b264-preview.png](2026-12-19-B-265-blockgen-helium-opt/comparison-before-b264-preview.png)（透明背景、黒机が背景に沈む）→ 新 [b264-model-new-preview.png](2026-12-19-B-265-blockgen-helium-opt/b264-model-new-preview.png)（不透明スタジオ背景・ライティング・影、384×384・40,946 B）。
- 新規生成例: [desk-1-preview.png](2026-12-19-B-265-blockgen-helium-opt/desk-1-preview.png) / [desk-3-preview.png](2026-12-19-B-265-blockgen-helium-opt/desk-3-preview.png)。天板・脚・引出し・面の向き・接地影が判別可能。
- 暗色モデル `0x101014/metal220/rough60` の3面代表輝度: 修正前 **23.3 / 11.3 / 11.2**（側面差0.1）→ 修正後 **43.3 / 21.3 / 10.3**（最小ペア差11.0）。白色（rough255/128）は飽和画素0。
- 画像は目視確認済み（画像入力対応の自主確認）。P1修正後の最終レンダラでベンチを再取得し、B-264モデル旧/新比較も最終レンダラで再描画。

---

## 5. 独立パトロール

### 初回（4体: Muse Ember max ×3 + SubQ Savant max ×1、Read-Only）

- プロンプト/既定モデル: **PASS**（P0=0/P1=0、P2: 省略表現の曖昧さ・家具ガイドの無条件下限・編集テストのop網羅穴）。
- ベンチ証跡: **PASS**（P0=0/P1=0、P2: 既知残留未記録・比較メモ未作成・bench-summary項目不足・絶対パス）。
- 横断: **PASS**（P0=0/P1=0/P2=0）。
- **プレビュー描画: P1=1** — 暗色モデル側面同士がほぼ同色（輝度差~0.1）で、テストの前景集合に接地影/AAが混入し偽の安心を生んでいた。P2: 影混入・白飛び・背景テストの同語反復・PBR単独効果未分離 等。

### 修正（P1＋P2）

`ModelPreviewRenderer.java` / `ModelPreviewRendererTest.java` のみ修正。非対称3灯・diffuse1.0クランプ・shade上限0.94・金属sheen/specキャップ0.16、geometry-only前景（影は最大42%減衰として除外）・影専用テスト・暗色3面代表色差≥6・背景リテラル4隅・白飛び・metallic/roughness単独テスト追加。旧ライティングで新テストが失敗することを確認してから修正。

### 再パトロール（4体、最終コード・最終証跡）

| 担当 | 結果 | 確認 |
|---|---|---|
| レンダラ | **PASS** P0=0/P1=0/P2=0 | 暗色3面再計算で43.3/21.3/10.3、式の数値安全、テスト強化（影除外・3面色差・白飛び・PBR分離）・既存回帰維持 |
| ベンチ証跡 | **PASS** P0=0/P1=0/P2=2 | 4試行の実ファイル整合・staleなし・成功率2/4・プロンプト長・81件・秘密なし。P2（失敗備考の表現・修正前試行の保持ファイルなし）は比較メモを修正し解消 |
| スコープ/計画 | **PASS** P0=0/P1=0/P2=2 | 変更は worker4＋tests2＋docsのみ、既定モデル/プロンプト不変、契約・他モジュール非接触。P2（CLOSED/監査未作成・次バッチ候補記載）は本CLOSED化・監査で解消 |
| 横断/証跡 | **PASS** P0=0/P1=0/P2=2 | diff範囲・最終JAR/テスト/ベンチ整合・秘密なし・P1解消を静的確認。P2（テストログに件数印字なし・修正前試行の証跡なし）は本報告の件数記録・比較メモ修正で対応 |

---

## 6. 既知残留・次アクション提案（要ユーザー確認）

1. **`gemini-helium-medium` の空応答**: 約1/3〜1/2で `content=""` の空応答になり `422 MODEL_AST_INVALID`。ユーザー選択により自動リトライは未実装。
   - 案A: 同一モデルで空応答/不正JSON時のみ1回再試行（既存60s/75s期限内、残り予算内）。成功率改善見込みだがレイテンシ増。
   - 案B: 既定を `gemini-helium-low` へ変更（事前調査で15.6〜17s・有効4/4）。ただし高detailは減る傾向。
2. **プロンプト P2（任意）**: 省略表現のさらなる明確化、家具ガイドの「目安」表現、編集プロンプトのテスト網羅拡充。※ベンチ条件を維持するため今回はプロンプト未変更。
3. **描画 P2（任意）**: 上限2048ポリゴン×SSAAの理論計算量、割込み確認。通常モデルでは問題なし。
4. **B-264 既知残留は継続**: サーバー登録/DB/ワイヤ移行、複数セル配置・物理、Companion描画、P1-P3ハーネス移行。
5. **main 統合・push は未実施**: `feat/b265-blockgen-helium-opt` に commit するのみ。`main` には他セッションの未追跡26件が残るため、統合は別途確認。

---

## 7. 証跡一覧（`docs/audits/2026-12-19-B-265-blockgen-helium-opt/`）

- `bench-summary.json`（最終4試行、promptChars/model/JAR表記付き）
- `benchmark-comparison.md`（B-264基準・事前調査・最終比較）
- `desk-1-preview.png` / `desk-1-model.json` / `desk-3-preview.png` / `desk-3-model.json`
- `b264-model-new-preview.png` / `comparison-before-b264-preview.png`
- `gradle-worker-test.log`
- B-264 証跡 `docs/audits/2026-12-19-B-264-ai-block-trial/` は無変更。
