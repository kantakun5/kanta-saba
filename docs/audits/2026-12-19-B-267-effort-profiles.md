# B-267 監査報告: BlockGen エフォート選択（CLI＋API）とエフォート別タイムアウト

- **実施日**: 2026-12-19
- **対象ブランチ**: `feat/b267-effort-profiles`（`feat/b266-blockgen-retry` commit `50d9bee7` から分岐）
- **計画書**: [B-267-EFFORT-PROFILES-TIMEOUTS.md](../batches/B-267-EFFORT-PROFILES-TIMEOUTS.md)（CLOSED）
- **総合判定**: **PASS**（単体978件PASS、実AI high/medium検証 SUCCEEDED、独立パトロール4体 P0=0/P1=0）

---

## 1. 仕様（ユーザー確認済み）

- 選択方法: Worker CLI `--ai-effort low|medium|high|xhigh`（既定 medium）＋ `GenerateRequest` / `EditRequest` の任意 `effort`（未指定はCLI既定）。既存 `--ai-model` 上書き維持。Minecraft内UI/コマンド/DB/wireは次バッチ。
- 4段階プロファイル:

| effort | モデル | AI合計（再試行込み） | 推論 | 全体 | 依頼期限 |
|---|---|---:|---:|---:|---:|
| low | `gemini-helium-low` | 60s | 70s | 90s | 100s |
| medium | `gemini-helium-medium` | 90s | 100s | 120s | 130s |
| high | `gemini-helium-high` | 180s | 190s | 210s | 220s |
| xhigh | `gemini-helium-xhigh` | 240s | 250s | 270s | 280s |

- Worker呼び出しHTTP上限 300秒（xhigh 280s + 20s）。B-266の1回再試行は各AI合計予算内で同一モデル・同一プロンプト。既定 `gemini-helium-medium`。その他上限/契約/秘密制約は不変。

## 2. 実装内容

### `fugu-contracts`
- 新規 `BlockGenEffort`（wireName/modelId/aiBudgetMs/inferenceTimeoutMs/totalDeadlineMs/requestDeadlineMs、厳格小文字 `fromWireName`、完全一致 `inferFromModel`）。
- `CustomBlockContract`: `WORKER_INFERENCE_TIMEOUT_MS=250_000`、`WORKER_TOTAL_DEADLINE_MS=270_000`（xhigh上限エンベロープ）、`WORKER_CLIENT_HTTP_TIMEOUT_MS=300_000` 追加。他定数不変。
- `BlockGenDtos`: GenerateRequest 9引数（末尾 nullable effort）＋旧8引数overload、EditRequest 10引数＋旧9引数overload。

### `fugu-blockgen-worker`
- `WorkerConfig`: 末尾 `aiEffort`（nullはモデルから推論/既定MEDIUM）、`--ai-effort`、モデル解決規則（effortのみ→heliumモデル、modelのみ→helium4種なら推論、両方helium不一致は固定文言IAE、非heliumカスタム+effortは予算のみ適用）、`toString` に `aiEffort`（秘密なし）、旧コンストラクタ互換。
- `AgLocalChatClient`: helium family設定時は実効effortの `modelId()` をペイロードに使用。`budgetFor` はrequest effort優先、未指定は固定Durationテストフック→CLI既定プロファイル。再試行は同一model/prompt/選択予算。
- `BlockGenCoordinator`: `BlockGenCoordinator(BlockGenEffort)` 追加、無引数はMEDIUM。既存9引数はrequest effort==null時のみ固定値互換。generate/editで推論・全体期限をプロファイル解決し `executeTask` に配線。
- `RunningWorker`: `new BlockGenCoordinator(config.aiEffort())`、`new AgLocalChatClient(config)`。
- `BlockGenWorkerServer`: `effort` キー追加（省略/null/小文字4種のみ、不正400）、deadline省略時 `now + effectiveEffort.requestDeadlineMs()`。

### `fugu-blocks`
- `WorkerLoopbackClient.DEFAULT_TIMEOUT`／`JdkHttpTransportPort` 既定／`FuguBlocksPlugin` Worker用明示2箇所を300秒へ（Gateway30秒不変）。
- `WorkerLoopbackClient.generate`: `request.effort()!=null` のときだけ `"effort": wireName` を送信（null時は旧キー完全同一）。
- `WorkerGenerationDispatchPort.dispatchGenerate`: 依頼期限を `now + BlockGenEffort.XHIGH.requestDeadlineMs()`（280秒）へ。effortは未指定（次バッチUI導線）、実効予算はWorkerプロファイルが決定。
- edit dispatcherのfail-closed等は不変。

## 3. 単体テスト

`$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test --rerun-tasks --no-daemon`

- **BUILD SUCCESSFUL in 3m 10s**、合計 **978 tests / failures 0 / errors 0 / skipped 2（既知のみ）**
  - `fugu-contracts` 176（BlockGenEffort 4、CustomBlockContract 10、CustomModelAst 20 等）
  - `fugu-blockgen-worker` 116（WorkerConfig 9、Coordinator 21、Server 24、Retry 19 等）
  - `fugu-blocks` 505（skip 2）
  - `fugu-core-api` 181
- Fat JAR: `FuguBlockGenWorker-0.1.0-S9.jar` **379,385 bytes**
- ログ: [gradle-test.log](2026-12-19-B-267-effort-profiles/gradle-test.log) / [test-counts.txt](2026-12-19-B-267-effort-profiles/test-counts.txt)

## 4. 実AI隔離検証（更新済みブリッジ・最終JAR）

隔離Worker（`127.0.0.1:18830`、専用WorkDir、一時secret終了時削除、プロセス停止済み）、既存ローカルブリッジ（更新済み）。Workerは既定起動（`--ai-effort`/`--ai-model` 未指定 = medium）。

| 試行 | リクエスト | 結果 | Worker時間 | ブリッジ実測 | モデル | 出力 | プレビュー |
|---|---|---|---:|---:|---|---|---|
| high-api | 4×2黒ステンレス机 + `effort:"high"`（deadline省略） | SUCCEEDED | 77,924 ms | 77,735 ms | **gemini-helium-high** | 4×2, 192頂点/120ポリ/4素材 | 384×384, 42,104 B, SHA `fe336491…` |
| medium-default | 同プロンプト + effort省略 | SUCCEEDED | 29,318 ms | 29,266 ms | **gemini-helium-medium** | 4×2, 144/108/4 | 384×384, 39,160 B, SHA `545f4216…` |

- `actual_model` は `/api/v1/bridge/calls` メタデータで確認。PNG SHAは応答 `previewSha256` と実ファイル再計算で一致。
- 証跡: [summary.json](2026-12-19-B-267-effort-profiles/summary.json)、`high-api-preview.png`、`high-api-model.json`、`medium-default-preview.png`、`medium-default-model.json`。画像は目視確認済み（机の天板・脚・引出し・影が判別可能）。

## 5. 独立パトロール（4体、Read-Only・異種混成）

| 担当 | 結果 | 主な確認 |
|---|---|---|
| 契約 | **PASS** P0=0/P1=0/P2=0 | 4段階値・契約定数一致、wireName/modelId/fromWireName/inferFromModel厳格性、DTO新旧コンストラクタ互換・検証、テスト網羅 |
| Worker | **PASS** P0=0/P1=0/P2=1 | CLI解決全分岐、AgLocalChatClient model/budget/retry同一性、Coordinatorプロファイル配線・固定テスト互換、Server effort/deadline/400、境界off-by-oneなし。P2は非MEDIUM既定の伝播統合テスト1本不足（実装は正） |
| Blocks | **PASS** P0=0/P1=0/P2=2 | 300秒全経路（Gateway30秒不変）、280秒deadline、effort optional送信（null時旧body同一）、テスト妥当性、Worker未指定時整合。P2はplugin source guardの脆さとdispatch上限コメント不足（現行コードは実読で正） |
| 横断/証跡 | **PASS** P0=0/P1=0/P2=2 | 変更範囲・タイムアウト全層一致・証跡SHA/サイズ/model JSON整合・秘密なし。P2はテスト件数ログ未出力とCLOSED/監査未作成（test-counts.txt・本報告・CLOSED化で解消） |

- 追加対応: 証跡 `summary.json` のJAR表記を相対化し、`test-counts.txt` を追加。実装P2（コメント・統合テスト1本）は非ブロッキング残留として記録。

## 6. 既知残留・次バッチ

1. **Minecraftプレイヤー向け導線**: UI/コマンド/wire/DBでeffortを選択・保存・送信する処理は次バッチ（今回はCLI＋HTTP APIまで）。`fugu-blocks` はeffort未指定で送信し、Worker CLI既定/プロファイルが実効値を決める。
2. **xhigh実機**: CLI/API解決・予算値は単体テストで担保。実AI xhighは80〜99秒超の長時間のため今回未実施（必要なら別途隔離検証）。
3. **P2候補**: 非MEDIUM WorkerConfigでのサーバー→coordinator/client伝播統合テスト追加、plugin source guardの実配線寄せ、dispatch上限の現場コメント。
4. **継続残留（B-264〜266）**: サーバー登録/DB/wire移行、複数セル配置・物理、Companion描画、P1-P3ハーネス移行。main統合・pushは未実施（他セッション未追跡26件あり）。
