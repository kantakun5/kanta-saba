# B-266 監査報告: BlockGen AI 応答の空・不正JSON限定 1回再試行

- **実施日**: 2026-12-19
- **対象ブランチ**: `feat/b266-blockgen-retry`（`feat/b265-blockgen-helium-opt` commit `f076567b` から分岐）
- **計画書**: [B-266-BLOCKGEN-RETRY.md](../batches/B-266-BLOCKGEN-RETRY.md)（CLOSED）
- **総合判定**: **PASS**（単体テスト 94/94、実 AI 隔離ベンチ **4/4 SUCCEEDED**、独立パトロール4体 **P0=0 / P1=0**）

---

## 1. 実装内容（`AgLocalChatClient.java` のみ、+65/−14行）

- `callAi` を `callAiOnce`（1試行実行）＋再試行制御へ分離。`generate` / `generateForEdit` は期待 `BlockResolution` を渡す。
- **再試行条件**: 1試行目が `WorkerException` で `code() == CustomBlockErrorCode.MODEL_AST_INVALID` の場合のみ、残り予算 > 0 なら **1回だけ** 2試行目を実行。
  - `MODEL_AST_INVALID` に集約されるもの: 空 content、壊れたJSON、スキーマ/validate違反、resolution不一致。
  - 2試行目の失敗はそのまま送出（3回目なし）。
  - 再試行しない: HTTP 500/503/3xx、通信エラー、timeout、応答256KiB超過、予算超過、割込み（割込みフラグ保持）。
- **予算**: 既存 `requestTimeout`（既定60秒）を**全試行合計予算**として扱う。単調時計（既定 `System::nanoTime`、テスト用 package-private コンストラクタで `LongSupplier` 注入可）で1試行目の経過を計測し、2試行目の HTTP timeout に残り時間を設定。残り ≤ 0 なら元の `MODEL_AST_INVALID` を送出。
- 1試行目は従来どおり `requestTimeout` を timeout に使用。既存の公開/パッケージprivateシグネチャ・`callAi(String)` 互換・ループバック固定・リダイレクト禁止・UTF-8厳格検査・秘密/プロンプト/AI本文非ログは維持。
- `WorkerConfig`（既定 `gemini-helium-medium`）、プロンプト、coordinator（60秒推論/75秒全体）、server、renderer、契約、`fugu-blocks`、他モジュールは不変。

## 2. 単体テスト

実行: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-blockgen-worker:test --rerun-tasks --no-daemon`

- **BUILD SUCCESSFUL in 32s**、**94 tests / failures 0 / errors 0 / skipped 0**
  - 新規 `AgLocalChatClientRetryTest` **13件**: 空content→有効、壊れJSON→有効、schema不正→有効、resolution不一致→有効、edit空→有効、初回成功は1回、2回失敗で打止め（3回目が成功する台本で検出）、HTTP500/503/302は再試行なし、256KiB超過は再試行なし、timeout（500ms対3秒遅延）は再試行なし、注入時計で予算超過は再試行なし、非正timeout拒否。同一payload（model/messages/temperature）を検証。
  - 既存81件: Prompt 4 / Coordinator 16 / WorkerServer 22 / Parser 19 / MaterialRasterizer 8 / PreviewRenderer 12。
- Fat JAR: `FuguBlockGenWorker-0.1.0-S9.jar` **374,469 bytes**
- ログ: [gradle-worker-test.log](2026-12-19-B-266-blockgen-retry/gradle-worker-test.log)
- 注: パトロール中のフル再実行で既存 `bodyTooLargeRejected413`（`BlockGenWorkerServerTest`）が一度接続リセット型で失敗。単独3回・フル再実行とも PASS し、B-266差分外（AI呼び出し前のHTTP body cap経路）の既存 flake として記録。

## 3. 実 AI 隔離ベンチ（最終JAR・既定 `gemini-helium-medium`・`--ai-model` 未指定）

隔離 Worker `127.0.0.1:18815`（使い捨て WorkDir、secret は終了時削除、停止・ポート解放確認済み）→ ローカル AI ブリッジ `127.0.0.1:28895/v1`。B-265 と同一プロンプト・同一4試行（机3回＋チェア1回）。本番・共有ポート非接触。

| 試行 | 結果 | 時間 | footprint | 頂点/ポリ/素材 | プレビュー |
|---|---|---|---:|---|---:|
| desk-1 | SUCCEEDED | 43,391 ms | 4×2 | 128 / 100 / 5 | 384×384, 29,101 B, SHA `4d4c4c20…` |
| desk-2 | SUCCEEDED | 24,726 ms | 4×2 | 120 / 90 / 4 | 384×384, 32,981 B, SHA `36228bd0…` |
| desk-3 | SUCCEEDED | 30,833 ms | 4×2 | 128 / 96 / 4 | 384×384, 37,633 B, SHA `128a263d…` |
| chair-1 | SUCCEEDED | 38,791 ms | 2×1 | 160 / 120 / 4 | 384×384, 51,202 B, SHA `dc3616fb…` |

- **成功 4/4（机 3/3、チェア 1/1）**、最大 43.4 秒で既存60秒推論/75秒全体内。PNG は全件65,536 bytes以内・不透明背景。画像は目視確認済み（机の天板・脚・引出し・影、チェアの背もたれ・座面・脚が判別可能）。
- B-265（再試行なし）は **2/4**（机2/3・チェア0/1、失敗2件は 422 `MODEL_AST_INVALID`・21.2s/24.3s）。B-266 は同一条件・n=4 の小規模比較で失敗0。応答からは試行回数を特定しない（最大2試行は単体テストで担保）。
- 生データ: [bench-summary.json](2026-12-19-B-266-blockgen-retry/bench-summary.json) / 比較: [benchmark-comparison.md](2026-12-19-B-266-blockgen-retry/benchmark-comparison.md)

## 4. 独立パトロール（4体、Read-Only・異種混成）

| 担当 | 結果 | 主な確認 |
|---|---|---|
| 再試行実装 | **PASS** P0=0/P1=0/P2=0 | `MODEL_AST_INVALID` 1試行目のみ・最大2試行、合計予算/残り時間timeout、残り≤0で元エラー、HTTPエラー/timeout/通信断/サイズ超過/割込み非再試行、generate/edit両経路、既存互換・安全制約維持 |
| 再試行テスト | **PASS** P0=0/P1=0/P2=2 | loopback限定・close・残余スレッドなし、13ケース全実効（3回目成功台本で打止め検出）、payload同一、94件整合。P2: 既存 `bodyTooLargeRejected413` flake 1件（範囲外・再現せず）、302ケースのLocation到達不能（`Redirect.NEVER`強制＋既存テストで担保） |
| ベンチ証跡 | **PASS** P0=0/P1=0/P2=0 | 4試行のpreview実測（サイズ/SHA/384×384/全画素α255）・model.json（サイズ/footprint/頂点/ポリ/素材ID）がsummaryと一致、比較メモのB-265 2/4→B-266 4/4・n=4限定・試行回数非特定の正直な記述、94件ログ、秘密/絶対パス/実在OP名なし、staleなし・旧証跡無変更 |
| 横断/差分 | **PASS** P0=0/P1=0/P2=1 | diffは `AgLocalChatClient.java`＋新規テスト＋docsのみ、既定モデル/プロンプト/タイムアウト定数/上限/契約/他モジュール不変、再試行要点、証跡整合、BUILD SUCCESSFUL。P2: JAR 374,469 bytes は隔離ビルド出力のためworktree内実体なし（summaryと比較メモで表記一致、ログPASS） |

## 5. 既知残留・次アクション

1. **モデル側の空応答傾向自体は残る**: 再試行は残り予算内の1回のみ。初回が長時間化して残り予算が尽きる場合や2回目も不正な場合は従来どおり `MODEL_AST_INVALID`/`TIMEOUT` で fail-closed。
2. **B-265 からの継続残留**: サーバー登録/DB/ワイヤ移行、複数セル配置・物理、Companion描画、P1-P3ハーネス移行。`main` 統合・push は未実施（他セッションの未追跡26件があるため別途確認）。
3. **任意の改善候補**: 既存 `bodyTooLargeRejected413` のテスト安定化、302ケースのLocationを到達可能URLにして追従回帰を直接検出、再試行を含む実測の成功率をさらにサンプル数拡大で確認（現状 n=4）。
