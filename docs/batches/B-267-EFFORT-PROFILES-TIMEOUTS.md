# B-267: BlockGen エフォート選択（CLI＋API）とエフォート別タイムアウト

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・単体978件 PASS・実AI high/medium検証 SUCCEEDED・独立パトロール4体 PASS P0=0/P1=0）
- **前提**: [B-266](B-266-BLOCKGEN-RETRY.md) CLOSED（既定 `gemini-helium-medium`＋1回再試行、bridge更新後 high 直接実測 54.0秒で有効JSON）。ブリッジ側はツールなしリクエストへの no-tools 警告・`denied_actions` 空応答の回復/502 化まで修正済み。
- **作業ブランチ**: `feat/b267-effort-profiles`（`feat/b266-blockgen-retry` commit `50d9bee7` から分岐、worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\b264-block-mesh`）

## 1. ユーザー確認済み仕様（2026-12-19）

- **選択場所 = CLI＋API任意指定（推奨案）**
  - Worker CLI: `--ai-effort low|medium|high|xhigh`（既定 `medium`）。`--ai-model` 上書きも維持。
  - 生成/編集API: `GenerateRequest` / `EditRequest` に任意の `effort` を追加（未指定はWorkerのCLI既定に従う）。
  - Minecraft内のプレイヤーUI・コマンド・DB/wire導線は次バッチ（今回の範囲外）。
- **4段階タイムアウト表（推奨案で確定）**

| effort | モデル | AI合計（再試行込み） | 推論 | 全体 | 依頼期限 |
|---|---|---:|---:|---:|---:|
| low | `gemini-helium-low` | 60s | 70s | 90s | 100s |
| medium | `gemini-helium-medium` | 90s | 100s | 120s | 130s |
| high | `gemini-helium-high` | 180s | 190s | 210s | 220s |
| xhigh | `gemini-helium-xhigh` | 240s | 250s | 270s | 280s |

- Worker呼び出しHTTPクライアント上限 = **300秒**（xhigh依頼期限280s＋余裕20s）。
- 再試行は各エフォートのAI合計予算内で従来どおり最大1回（B-266仕様）。既定エフォートは `medium`（既定モデル `gemini-helium-medium` 維持）。
- タイムアウト以外の上限・契約（footprint/頂点/ポリゴン/素材/PNG/プロンプト・AI応答256KiB/ループバック/リダイレクト禁止/秘密非ログ）は不変。

## 2. 契約（`fugu-contracts`）

### 2.1 新規 `BlockGenEffort`（`dev.fugu.contracts.blocks`）
```java
public enum BlockGenEffort {
  LOW("low", 60_000L, 70_000L, 90_000L, 100_000L),
  MEDIUM("medium", 90_000L, 100_000L, 120_000L, 130_000L),
  HIGH("high", 180_000L, 190_000L, 210_000L, 220_000L),
  XHIGH("xhigh", 240_000L, 250_000L, 270_000L, 280_000L);
  // wireName(), aiBudgetMs(), inferenceTimeoutMs(), totalDeadlineMs(), requestDeadlineMs()
  // modelId() = "gemini-helium-" + wireName()
  // fromWireName(String): 小文字ワイヤ名のみ受理、不正は入力を含めない IAE
  // inferFromModel(String): "gemini-helium-<low|medium|high|xhigh>" 完全一致なら該当、それ以外は null
}
```
- `CustomBlockContract`: `WORKER_INFERENCE_TIMEOUT_MS` を **250_000L**、`WORKER_TOTAL_DEADLINE_MS` を **270_000L**（xhigh上限エンベロープ）へ更新。新規 `WORKER_CLIENT_HTTP_TIMEOUT_MS = 300_000L` を追加。他定数・料金・予算は不変。
- `BlockGenDtos`:
  - `GenerateRequest` の末尾に `BlockGenEffort effort`（nullable）追加。既存8引数コンストラクタをオーバーロードとして維持（`effort=null` 委譲）。
  - `EditRequest` の末尾に `BlockGenEffort effort`（nullable）追加。既存9引数コンストラクタを維持。
  - `BlockGenResult`/他DTOは不変。
- テスト: 新規 `BlockGenEffortTest`（4段階の全数値・wireName・modelId・inferFromModel・不正/大文字/未知の拒否）、`CustomBlockContractTest` のタイムアウト期待値更新、DTOの新旧コンストラクタ・effort任意をテスト。

## 3. Worker（`fugu-blockgen-worker`）

### 3.1 `WorkerConfig`
- record に末尾 `BlockGenEffort aiEffort` を追加（nullable コンストラクタ入力時は `inferFromModel(aiModel)`、不一致なら `MEDIUM` に正規化）。既存の全コンストラクタ/`create` シグネチャはオーバーロードで維持。
- CLI `--ai-effort` 追加（大小文字は小文字化して解釈、未知は固定文言の IAE）。
  - `--ai-effort` のみ → モデルを `gemini-helium-<effort>` に設定。
  - `--ai-model` のみ → モデルが helium 4種に一致すれば effort をそのサフィックスへ推論、それ以外は MEDIUM。
  - 両方指定 → helium モデルと effort が不一致なら IAE（固定文言、引数非エコー）、カスタム非heliumモデルなら effort はタイムアウトプロファイルとして許可。
  - 両方なし → `gemini-helium-medium` / MEDIUM。
- `toString` に `aiEffort` を含める（秘密なし）。`DEFAULT_AI_EFFORT = BlockGenEffort.MEDIUM`。
- `RunningWorker.start`: `new BlockGenCoordinator(config.aiEffort())`、`new AgLocalChatClient(config)` を使用。

### 3.2 `AgLocalChatClient`
- 既定/明示のエフォートと固定タイムアウト上書きを分離:
  - `modelFor(requestEffort)`: 設定モデルが helium 4種に一致する場合は実効エフォート（request effort 優先、なければCLI既定）の `modelId()` に切替。非heliumカスタムモデルは固定。
  - `budgetFor(requestEffort)`: request effort 指定時はその `aiBudgetMs()`。未指定時は明示 `Duration` コンストラクタ（既存テスト用）ならその固定値、そうでなければ既定エフォートの `aiBudgetMs()`。
- `generate` / `generateForEdit` は `request.effort()` を渡す。`callAi` の1回再試行・合計予算方式（B-266）は、そのリクエストの実効予算を使用。再試行2回も同じモデル・同じプロンプト。payload以外の挙動（resolution検証・タイムアウト/HTTPエラー/256KiB/リダイレクト非追従/秘密非ログ）は不変。
- テスト: 既存 `AgLocalChatClientRetryTest`/`PromptTest` 回帰維持。エフォート別 `budgetFor`・`modelFor`、request effort優先、CLI既定フォールバック、非heliumモデル固定、実HTTP台本でのモデル切替（ペイロードの `"model"`）を追加。

### 3.3 `BlockGenCoordinator`
- `BlockGenCoordinator(BlockGenEffort defaultEffort)` と既存 `BlockGenCoordinator()`（MEDIUM委譲）を追加。既存9引数コンストラクタはテスト用の固定タイムアウト上書きとして維持（request effort 未指定時のみ固定値使用）。
- 実効エフォート = `request.effort()!=null ? request.effort() : defaultEffort`。`generate`/`edit` で `inferenceTimeoutMs` / `totalDeadlineMs` をプロファイルから解決し、`executeTask` の実効期限・推論予算へ適用。request effort 明示時はカスタム固定値よりプロファイル優先。
- 既存の同時実行/キュー/キャンセル/タイムアウト/冪等/スロット回帰を維持。テスト追加: プロファイル選択（低エフォートで時計を進めると低totalでTIMEOUT、xhigh既定では未タイムアウト等）、request effort優先、既存カスタムコンストラクタ互換、contractDefaults期待値更新。

### 3.4 `BlockGenWorkerServer`
- `GENERATE_KEYS` / `EDIT_KEYS` に `effort` 追加。`parseEffort` は省略/null/小文字4種のみ受理、それ以外は400 `INVALID_ARGUMENT`。
- deadline省略時の既定を `System.currentTimeMillis() + effectiveEffort.requestDeadlineMs()` に変更（effective = request effort または config.aiEffort）。
- テスト: 既存JSON（effortなし）互換、`"effort":"high"` 受理、不正effort 400、deadline省略時の既定、結果不変。

## 4. `fugu-blocks` アダプタ

- `WorkerLoopbackClient.DEFAULT_TIMEOUT` を `CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS`（300秒）へ。
- `JdkHttpTransportPort` 既定 timeout と `FuguBlocksPlugin` の Worker 用明示 `Duration.ofSeconds(80)`×2 を 300秒へ。
- `WorkerGenerationDispatchPort.dispatchGenerate` の `deadlineEpochMs` を `now + BlockGenEffort.XHIGH.requestDeadlineMs()`（280s）へ。（サーバーUIがeffortを渡すのは次バッチ。当面はWorker側CLI既定/プロファイルが上限を決める）
- `WorkerLoopbackClient.generate` は `request.effort()!=null` のときだけ JSON に `"effort": wireName` を追加（null時は従来キーと同一）。
- テスト: 既存回帰維持。timeout定数/Duration、dispatch deadline、effort付き送信ペイロード（付与時/省略時）を更新・追加。

## 5. 検証・完了条件

1. 単体テスト: `:fugu-contracts:test`, `:fugu-blockgen-worker:test`, `:fugu-blocks:test`, `:fugu-core-api:test`（`--rerun-tasks --no-daemon`）全 PASS。`:fugu-blockgen-worker:jar` 成功。
2. 実 AI 隔離検証（更新済みブリッジ・最終JAR・隔離Worker専用loopback・secret削除）:
   - 既定 Worker（CLI effort未指定=medium）へ API `effort:"high"` の4×2机生成 → `SUCCEEDED` かつ所要50〜90秒程度、ブリッジ側 `actual_model=gemini-helium-high`（メタデータで確認）。
   - 同条件で effort 未指定 → `gemini-helium-medium` で `SUCCEEDED`（回帰）。
   - CLI `--ai-effort` と `--ai-model` の解決は単体テストで担保（xhigh実機は長時間のため必須としない）。
3. エフォート別タイムアウト値が全層で一致（AI/推論/全体/依頼期限/HTTP300秒）、旧 `60/75/80/120` の取り残しがないこと。
4. 独立パトロール4体（Muse Ember max ×3 + SubQ Savant max ×1、Read-Only・異種混成）で P0=0/P1=0。修正後再確認。
5. 計画書 CLOSED 化、監査報告 `docs/audits/2026-12-19-B-267-effort-profiles.md`、証跡 `docs/audits/2026-12-19-B-267-effort-profiles/`、`feat/b267-effort-profiles` に commit（main統合・pushは別途、未追跡26件非接触）。

## 6. 実装レーン

1. **Lane C（契約・先行）**: `fugu-contracts/src/{main,test}/**`。`BlockGenEffort`/DTO/定数/テスト。
2. **Lane W（Worker）**: `fugu-blockgen-worker/src/{main,test}/**`。§3全部。
3. **Lane B（Blocks）**: `fugu-blocks/src/{main,test}/**` の §4 該当ファイル・テスト。
4. **指揮官**: 計画・統合テスト・実AI検証・証跡/監査・CLOSED・commit。
5. **独立パトロール4体**: 契約 / Worker / Blocks / 横断・証跡。

## 7. 結果（2026-12-19 完了・PASS）

- **契約**: `BlockGenEffort` 4段階（low 60/70/90/100、medium 90/100/120/130、high 180/190/210/220、xhigh 240/250/270/280秒）新設。`CustomBlockContract` は `WORKER_INFERENCE_TIMEOUT_MS=250_000`、`WORKER_TOTAL_DEADLINE_MS=270_000`、`WORKER_CLIENT_HTTP_TIMEOUT_MS=300_000`。`GenerateRequest`/`EditRequest` に nullable `effort` 末尾追加、旧8/9引数コンストラクタoverload維持。
- **Worker**: CLI `--ai-effort`（既定 medium、`--ai-model` 単独は helium 4種から推論・両方不一致は固定文言IAE・非heliumカスタムはeffortを予算のみに適用）。`AgLocalChatClient` は helium family を実効effortのモデルへ切替、request effort優先の合計予算でB-266の1回再試行を同一モデル・同一予算内で実行。`BlockGenCoordinator` は default effort / request effort から推論・全体期限を解決（既存9引数固定timeoutテスト互換はnull時のみ固定）。Serverは任意 `"effort"` を小文字4種のみ受理、不正400、deadline省略時は実効effortの `requestDeadlineMs`。
- **Blocks**: `WorkerLoopbackClient`/`JdkHttpTransportPort`/Plugin Worker HTTPを300秒へ、`WorkerGenerationDispatchPort` の依頼期限を280秒（XHIGH上限エンベロープ）へ。`WorkerLoopbackClient.generate` は effort 非null時のみ `"effort"` を送信（null時は旧JSON完全同一）。Gateway30秒・他挙動不変。
- **単体テスト**: 4モジュール合計 **978件 / failures 0 / errors 0 / skipped 2（既知のみ）** — contracts 176、worker 116、blocks 505、core-api 181。`:fugu-blockgen-worker:jar` 成功 **379,385 bytes**。ログ: [gradle-test.log](../audits/2026-12-19-B-267-effort-profiles/gradle-test.log) / [test-counts.txt](../audits/2026-12-19-B-267-effort-profiles/test-counts.txt)。
- **実AI隔離検証（更新済みブリッジ、最終JAR、隔離Worker 18830、secret削除済み）**:
  - 既定起動（CLI effort未指定=medium）＋API `effort:"high"` → **SUCCEEDED / 77,924ms**、bridge実測 **actual_model=gemini-helium-high**、4×2・192頂点/120ポリ/4素材、384×384 PNG 42,104B SHA `fe336491…`。
  - 同Worker＋effort省略 → **SUCCEEDED / 29,318ms**、**actual_model=gemini-helium-medium**、4×2・144/108/4、PNG 39,160B SHA `545f4216…`。
  - 証跡: [summary.json](../audits/2026-12-19-B-267-effort-profiles/summary.json) / `high-api-preview.png` / `medium-default-preview.png` / model JSON。
- **独立パトロール4体（Read-Only・異種混成）**: **全員 PASS（P0=0 / P1=0）**。P2 は非ブロッキングのみ（blocks source guardの脆さ・dispatch上限コメント、worker非MEDIUM既定の統合テスト1本、証跡件数ログ/CLOSEDは本項・test-counts・監査報告で解消）。詳細: [2026-12-19-B-267-effort-profiles.md](../audits/2026-12-19-B-267-effort-profiles.md)。
- **既知残留・次バッチ**: Minecraftプレイヤー向けUI/コマンド/wire/DBでeffortを選択・保存・送信する導線（今回はCLI＋HTTP APIまで）。blocks adapterはeffort未指定＋280秒上限で、実効予算はWorker側プロファイルが決定。xhigh実機検証は長時間のため未実施（CLI/API解決・予算は単体テストで担保）。main統合・push未実施。
