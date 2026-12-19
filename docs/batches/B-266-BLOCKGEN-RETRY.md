# B-266: BlockGen AI 応答の空・不正JSON限定 1回再試行（既存60秒/75秒予算内）

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・単体94件 PASS・実AI最終ベンチ 4/4 SUCCEEDED・独立パトロール4体 PASS P0=0/P1=0）
- **前提**: [B-265](B-265-BLOCKGEN-HELIUM-OPT.md) CLOSED（既定 `gemini-helium-medium`、プロンプト1,748字、プレビュー改善、最終ベンチ成功2/4・失敗は空応答系 `MODEL_AST_INVALID`）。本バッチは B-265 の次アクション案1をユーザーが「１」で選択したもの。
- **作業ブランチ**: `feat/b266-blockgen-retry`（`feat/b265-blockgen-helium-opt` commit `f076567b` から分岐、同じ worktree）

## 1. ユーザー確認済み方針

- 対象は **B-265 で実測した `gemini-helium-medium` の空応答・不正JSONによる失敗**。既定モデル・プロンプト・プレビュー・タイムアウト/上限/契約は変更しない。
- **空応答/不正JSON時のみ 1回再試行**（同一リクエスト内容・追加のユーザー操作なし）。
- **既存の 60秒推論 / 75秒全体期限は増やさない**。再試行は同じ推論予算の残り時間内に収める。
- HTTPエラー（非200・3xx）・通信断・タイムアウト・応答サイズ超過・キャンセル/割込みは**再試行しない**。
- 実 AI 隔離ベンチで再試行込みの成功率・時間を実測し、B-265（成功2/4）と比較する（ローカル AI ブリッジの利用は継続承認範囲、本番・共有ポート非接触）。

## 2. 実装設計（`fugu-blockgen-worker` のみ）

### 2.1 `AgLocalChatClient`
- 現在の `callAi` を「1試行実行（`callAiOnce`）」＋「再試行ループ」に分離。
- `generate` / `generateForEdit` は期待 `BlockResolution` を渡して `callAi(buildPrompt, resolution)` を呼ぶ。resolution 不一致も AI 応答不正として `MODEL_AST_INVALID` を送出し、1回再試行の対象に含める（最終的に一致しなければ従来どおり `MODEL_AST_INVALID`）。
- 再試行条件: **`WorkerException.code() == MODEL_AST_INVALID` かつ 1試行目のみ**。空 content・不正JSON・スキーマ/validate違反・resolution不一致が `parseAiResponse`/`callAiOnce` で `MODEL_AST_INVALID` に集約される既存経路を利用。2回目の失敗はそのまま送出（3回目なし）。
- **予算**:
  - `requestTimeout`（既定 60 秒、テスト用コンストラクタで変更可）を **1リクエストの全試行合計予算** として扱う。
  - 単調時計（既定 `System::nanoTime`、テスト用に package-private コンストラクタで `LongSupplier` 注入可）で経過を計測。
  - 1試行目は従来どおり `requestTimeout` を HTTP timeout に設定。1試行目が `MODEL_AST_INVALID` で返った時点で残り時間を計算し、**残り > 0 の場合のみ** 2試行目を実行し、HTTP timeout を残り時間に設定。残り ≤ 0 なら元の `MODEL_AST_INVALID` をそのまま送出。
  - 2試行目自体が timeout/通信エラー等になった場合はそのコードを送出（既存の coordinator 期限でも上限担保）。
  - 割込みフラグを保持し、キャンセル時は再試行しない。
- 再試行でも payload（model/messages/temperature）は同一。秘密・プロンプト・AI本文のログ出力なし、ループバック固定・リダイレクト禁止・256KiB応答上限・UTF-8厳格検査は不変。

### 2.2 変更しないもの
- `WorkerConfig`（既定モデル `gemini-helium-medium`・60秒/CLI）、`BlockGenCoordinator`（60秒推論/75秒全体/キャンセル/冪等/スロット）、`BlockGenWorkerServer`、プロンプト、`ModelPreviewRenderer`、`fugu-contracts`、`fugu-blocks`、サーバー/DB/ワイヤ、本番、`distribution/`、`pins.json`。

### 2.3 テスト（新規 `AgLocalChatClientRetryTest` 等）
ローカル loopback の台本付き HTTP サーバーで検証:
1. 1試行目が空 content → 2試行目が有効モデル → 成功（HTTP リクエスト数2、同一 payload、期待 AST）。
2. 1試行目が不正JSON（壊れた JSON / 不正 schema）→ 2試行目有効 → 成功（数2）。
3. 1試行目が resolution 不一致 → 2試行目正しい resolution → 成功（数2）。
4. 2回とも空/不正 → `MODEL_AST_INVALID`、リクエスト数は**2で打止め**。
5. 1試行目 HTTP 500 / 302 / 503 → 再試行せず `WORKER_UNAVAILABLE`、リクエスト数1。
6. timeout は再試行せず `TIMEOUT`（短い timeout と遅延台本で検証、リクエスト数1）。
7. 予算切れ: 注入時計で1試行目の後に合計予算超過 → 再試行せず元の `MODEL_AST_INVALID`、リクエスト数1。
8. 編集 `generateForEdit` でも空→有効の1回再試行が効く。
9. 正常な1試行目成功は再試行しない（リクエスト数1）。
- 既存81件（モデル既定・プロンプト・予告なし・secret非漏洩・全回帰）を維持。

## 3. 検証・証跡

1. `:fugu-blockgen-worker:test --rerun-tasks --no-daemon` 全 PASS、`:fugu-blockgen-worker:jar --no-daemon` 成功（新 JAR サイズ記録）。
2. 最終 JAR + 既定モデル（`--ai-model` 未指定）で隔離 Worker（専用 loopback port・一時 secret 削除・本番/共有ポート非接触）→ローカル AI ブリッジ。B-265 と同条件の比較ベンチ4試行（机プロンプト3回＋チェアプロンプト1回）を実行し、成否・時間・footprint・頂点/ポリ/素材・PNG bytes/寸法/SHA を全件記録（失敗も隠蔽しない）。
3. 証跡先 `docs/audits/2026-12-19-B-266-blockgen-retry/`（`bench-summary.json`, 成功 preview/model, `benchmark-comparison.md`, `gradle-worker-test.log`）。秘密/Bearer/webhook/実在OP名なし。
4. 独立パトロール4体（Muse Ember 1.1 max ×3 + SubQ Savant 1.4 Free max ×1、Read-Only・異種混成）: 実装・テスト・証跡・横断スコープ。P0=0/P1=0 を必須、P2 は対処または記録。
5. 計画書 CLOSED 化、監査報告 `docs/audits/2026-12-19-B-266-blockgen-retry.md`、`feat/b266-blockgen-retry` へ commit（main 統合・push は別途、main の他セッション未追跡26件には触れない）。

## 4. 完了条件

- 再試行は `MODEL_AST_INVALID` の1試行目のみ・最大2試行・合計時間は既存 `requestTimeout`（60秒）以内。
- 単体テスト（新規再試行テスト含む全件）PASS、独立パトロール P0=0/P1=0。
- 実 AI ベンチ4試行の証跡と B-265（2/4）との比較、既知残留（空応答率そのものはモデル側挙動として残る）を監査報告へ記録。

## 5. 実装チャットへの依頼文

> `AGENTS.md` と `docs/batches/B-266-BLOCKGEN-RETRY.md` を読む。編集は `fugu-blockgen-worker/src/main/java/dev/fugu/blockgen/worker/AgLocalChatClient.java` と `fugu-blockgen-worker/src/test/java/dev/fugu/blockgen/worker/**` のみ。`requestTimeout` を合計予算として、`MODEL_AST_INVALID`（空応答・不正JSON・スキーマ違反・resolution不一致）の1試行目のみ残り予算内で1回再試行する。2回目失敗はそのまま、HTTPエラー/timeout/介入/サイズ超過は再試行しない。注入時計の package-private コンストラクタと台本付きloopbackサーバーテストを追加。既存の秘密非漏洩・リダイレクト禁止・256KiB上限・ループバック制約・既存81テストを維持。`:fugu-blockgen-worker:test --rerun-tasks --no-daemon` と `:jar` を PASS させ報告。

## 6. 結果（2026-12-19 完了・PASS）

- **実装**: `AgLocalChatClient` のみ変更（+65/−14行）。`callAi` を `callAiOnce`＋再試行制御に分離し、`MODEL_AST_INVALID`（空content・不正JSON・schema/validate違反・resolution不一致）の1試行目のみ残り予算>0で1回再試行。`requestTimeout`（既定60秒）を全試行合計予算とし、単調時計（注入可能）で経過を計測、2試行目は残り時間を HTTP timeout に設定。2回目失敗は即返却（3回目なし）、HTTP 500/3xx・通信エラー・timeout・256KiB超過・予算超過・割込みは再試行しない。既定モデル・プロンプト・coordinator・server・renderer・契約・他モジュールは不変。
- **単体テスト**: `:fugu-blockgen-worker:test --rerun-tasks --no-daemon` **BUILD SUCCESSFUL、94件 PASS**（既存81＋新規 `AgLocalChatClientRetryTest` 13、failures 0/errors 0）。JAR `FuguBlockGenWorker-0.1.0-S9.jar` **374,469 bytes**。ログ: [gradle-worker-test.log](../audits/2026-12-19-B-266-blockgen-retry/gradle-worker-test.log)。
- **実 AI 隔離ベンチ（B-265 と同条件、最終JAR・`--ai-model` 未指定・隔離 Worker 18815・secret削除/停止確認）**:
  - desk-1: SUCCEEDED 43.4s, 4×2, 128頂点/100ポリ/5素材, PNG 29,101B
  - desk-2: SUCCEEDED 24.7s, 4×2, 120/90/4, PNG 32,981B
  - desk-3: SUCCEEDED 30.8s, 4×2, 128/96/4, PNG 37,633B
  - chair-1: SUCCEEDED 38.8s, 2×1, 160/120/4, PNG 51,202B
  - **成功 4/4（机 3/3・チェア 1/1）**、最大43.4秒で既存60秒/75秒内。B-265（再試行なし）2/4（机2/3・チェア0/1、失敗は422 `MODEL_AST_INVALID`）から改善。詳細: [benchmark-comparison.md](../audits/2026-12-19-B-266-blockgen-retry/benchmark-comparison.md) / [bench-summary.json](../audits/2026-12-19-B-266-blockgen-retry/bench-summary.json)。
- **独立パトロール4体（Muse Ember max ×3 + SubQ Savant max ×1、Read-Only）**: **全員 PASS（P0=0 / P1=0）**。P2 は既存テスト `bodyTooLargeRejected413` の一度限りの接続リセット型 flake（再現せず・範囲外）と、302ケースのLocation到達不能でリダイレクト追従回帰は本テスト単体では検出しない点（`Redirect.NEVER`コンストラクタ検証＋既存テストで担保済み）のみ。詳細: [2026-12-19-B-266-blockgen-retry.md](../audits/2026-12-19-B-266-blockgen-retry.md)。
- **既知残留**: モデル側の空応答傾向自体は残る。初回が長時間化して残り予算が尽きる場合や再試行も不正な場合は従来どおり fail-closed（`MODEL_AST_INVALID`/`TIMEOUT`）。main 統合・push は未実施。
