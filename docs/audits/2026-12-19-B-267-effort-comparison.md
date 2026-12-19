# B-267 実AI エフォート比較テスト（同一プロンプト）

- **実施日**: 2026-12-19
- **対象**: `feat/b267-effort-profiles` commit `59000d5a` の最終 JAR `FuguBlockGenWorker-0.1.0-S9.jar`（379,385 bytes）＋更新済みローカル AI ブリッジ
- **条件**: 隔離 Worker `127.0.0.1:18831`（既定起動: `--ai-effort`/`--ai-model` 未指定 = medium）、使い捨て WorkDir、secret は終了時削除、プロセス停止済み。API `GenerateRequest` の `effort` のみを `low → medium → high → xhigh` と順に切替。プロンプトは B-265/B-266 と同一の **「4x2マスのモダンな黒いステンレス机を生成して」**、`resolution=R16`、物理ヒント同一、`deadlineEpochMs` 省略（Workerがeffort別既定期限を使用）。自動リトライは各試行1回のみ設定だが、今回4件ともブリッジ呼び出しは各1回で再試行未発動。
- **証跡**: [summary.json](2026-12-19-B-267-effort-comparison/summary.json) / [effort-comparison-sheet.png](2026-12-19-B-267-effort-comparison/effort-comparison-sheet.png) / 各effortの `*-preview.png`・`*-model.json`。

## 結果（全件 SUCCEEDED・4×2）

| effort | 実モデル（bridge実測） | Worker時間 | bridge時間 | output tokens | 頂点/ポリ/素材 | プレビュー PNG | SHA-256 |
|---|---|---:|---:|---:|---:|---|---|
| low | `gemini-helium-low` | 21,541 ms | 18,062 ms | 4,335 | 88 / 66 / 4 | 384×384, 32,988 B | `88fa0cf2…` |
| medium | `gemini-helium-medium` | 37,873 ms | 37,843 ms | 10,528 | 128 / 96 / 4 | 384×384, 33,619 B | `c4a1d95b…` |
| high | `gemini-helium-high` | 83,539 ms | 83,500 ms | 28,781 | 232 / 137 / 5 | 384×384, 34,534 B | `a7e546a7…` |
| xhigh | `gemini-helium-xhigh` | 146,958 ms | 146,922 ms | 46,373 | 214 / 148 / 5 | 384×384, 35,822 B | `bfb55d29…` |

- 全件で応答 `previewSha256` と実ファイル SHA-256 が一致、PNG は 65,536 bytes 以内、4素材/5素材の内訳も保存モデル JSON と一致。
- エフォート別タイムアウト内: low 21.5s（予算60s）、medium 37.9s（90s）、high 83.5s（180s）、xhigh 147.0s（240s）。

## 比較・所見

- **速度**: low が最速（約21.5秒）。medium は約37.9秒、high は約83.5秒（mediumの約2.2倍）、xhigh は約147.0秒（mediumの約3.9倍）。設定した4段階タイムアウトに収まり、xhigh も240秒予算内で完走。
- **形状・素材**: low は66ポリ/4素材のシンプルな机。medium は96ポリ/4素材で脚・パネルが整理され既定として扱いやすい。high は137ポリ/5素材で横梁・引出し風の立体感が増加。xhigh は148ポリ/5素材（`foot_pad` 含む）でレール・取っ手・足元の細部が最も多い。
- **視認性**: 全件、不透明スタジオ背景＋改善ライティングで黒ステンレス机の天板・脚・パネル・影を判別可能（[比較シート](2026-12-19-B-267-effort-comparison/effort-comparison-sheet.png)）。
- **実用判断**: 既定どおり **medium** が速度と形状のバランス良好。品質重視なら **high**（80秒前後）、細部最優先なら **xhigh**（2.5分前後）を用途別に選択可能。low は高速ラフ生成向け。今回の単一プロンプト比較（各n=1）であり、統計的優劣ではなく時間・出力規模・形状傾向の比較。
