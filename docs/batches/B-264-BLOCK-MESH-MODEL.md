# B-264: Fugu Block Studio 任意メッシュモデル化（多セル対応・BlockTextureAst 全面置換）

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・PASS。実装・単体テスト・実 AI 隔離試作・独立パトロール P0=0/P1=0）
- **前提**: [B-233 マスター計画](B-233-AI-CUSTOM-BLOCK-STUDIO.md) / [B-233b 設計](../design/B-233b-FUGU-BLOCKS-DESIGN.md) / 直前試作（1×1×1 キューブのテクスチャ生成のみ）を踏まえたユーザー指示「今あるブロックっていう概念を打ち壊して、4x2マスのモダンな黒いステンレス机を生成してっていうプロンプトにも対応できるようにしよう」
- **作業ブランチ / worktree**: `feat/b264-block-mesh` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b264-block-mesh`（`main 04f0e883` 起点）
- **ユーザー確認済み判断（2026-12-19）**:
  - 着手範囲 = **生成基盤＋実AI試作まで**（`fugu-contracts` / `fugu-blockgen-worker` 中心。サーバー登録・配置・Companion 描画は次バッチ）
  - 表現形式 = **任意メッシュ**（頂点＋3/4角形ポリゴン、素材別色・質感・任意のプロシージャル模様）
  - 互換方針 = **全面置換（破壊的）**。`BlockTextureAst` / 6面ストリップ / edit-region を廃止し新モデルへ一本化
  - 実 AI 試作 = ローカル AI ブリッジ（`127.0.0.1:28895/v1`）を隔離ループバック Worker からのみ使用可（本番・共有スロット・共有ポート非接触）
  - 上限 = **大きめ上限**（下表）
  - 編集 = **モデル編集 API（`/v1/blockgen/edit`）も今回実装**
  - `fugu-blocks` = コンパイル可能な**最小アダプタのみ**（ワイヤ・DB・登録・配置の大規模移行は次バッチ）

---

## 1. ゴール / 非ゴール

### ゴール
1. `fugu-contracts` に新しい正準モデル契約 `CustomModelAst` v1 を新設し、旧 `BlockTextureAst` を削除する。多セル footprint・任意メッシュ（頂点/3-4角形ポリゴン）・素材（色・metallic・roughness・最大32 op のタイル模様）を fail-closed で検証する。
2. `fugu-blockgen-worker` を全面刷新する:
   - AI スキーマ/プロンプトを新モデル用に書き換え（明示フィールド一覧・座標系・上限・footprint 指示を含む）。
   - `/v1/blockgen/generate`（新規生成）、`/v1/blockgen/edit`（ベースモデル JSON + プロンプトで全体改訂）、`/v1/blockgen/cancel`、`/v1/blockgen/validate-script` を提供。`/v1/blockgen/edit-region` は廃止。
   - 決定論的な素材タイル描画＋ソフトウェア 3D プレビュー描画（384×384 RGBA PNG、2×2 スーパーサンプル、透視 3/4 ビュー、Z バッファ、接地影、metallic/roughness 簡易シェーディング）を実装し、PNG 上限 65,536 bytes を維持。
   - 協調実行（推論2 / 描画8 / キュー32 / プレイヤー1）とキャンセル・タイムアウト・冪等性・秘密非漏洩を既存規律のまま維持。
3. `fugu-blocks` は新 DTO に追従する最小アダプタのみ更新して全単体テストを維持する（`previewSha256`/`modelAst` の受け取り、旧 edit-region ディスパッチは fail-closed で未対応化、旧カラムへの保存は次バッチまでの暫定）。
4. 実ローカル AI で「4×2マスのモダンな黒いステンレス机」を実際に生成し、`widthCells=4, depthCells=2`・妥当なメッシュ・プレビュー PNG・SHA-256 を証跡として保存する。
5. 単体テスト全実行＋独立パトロール合格後、計画書を CLOSED 化し、監査報告を `docs/audits/` へ記録する。

### 非ゴール（次バッチ以降）
- サーバー登録・注文・課金・DB スキーマ・ワイヤプロトコル（`BlockFace6`/`FaceRect` を使う既存 UI アクション）の新モデル移行。
- 複数セル占有・設置・破壊・ピストン/爆発保護の物理ロジック。
- Companion（Wave 3）でのメッシュ描画・3D 回転 UI。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集（作業ブランチでは更新しない）。
- 本番サーバー、`distribution/`、`pins.json`、共有スロット（slot-1..3）、共有ポート（8787 等）、通常利用開放、`C-ALLOW`、`CATALOG_BUY_PAID`。
- P1/P2/P3 隔離 E2E ハーネスの新モデル対応（旧契約前提の検証器は次バッチで移行。今回の合否は対象3モジュール単体テスト＋実 AI 隔離試作＋独立パトロールで判定し、P3 未再実行は残留事項として明記する）。

---

## 2. 数値・仕様（ユーザー確認済み）

| 項目 | 旧（いまの値） | 新（B-264） | 理由 |
|---|---|---|---|
| 形状概念 | 1×1×1 立方体・6面テクスチャ | footprint 1..16×1..16セル・高さ最大8セル・任意メッシュ | 「4×2マスの机」等の多セル家具に対応 |
| 座標 | 面ごと 0..edge-1 px | 1セル=16単位の整数座標。原点=footprint 最小角、+X=幅、+Z=奥行、+Y=上 | Minecraft モデルと整合、浮動小数誤差なし |
| footprint | なし | `{widthCells, depthCells}` 各 1..16 | 4×2 は `widthCells=4, depthCells=2` |
| 頂点 | なし | 3..1024 個、`x∈[0,width*16]`, `y∈[0,128]`, `z∈[0,depth*16]` | 大きめ上限（ユーザー選択） |
| ポリゴン | 6面固定 | 1..2048 個、3角形または4角形、重複インデックス禁止、非退化面積必須 | 同上 |
| 素材 | 面テクスチャ AST | 1..16 素材。`id`(`[a-z][a-z0-9_]{0,15}`)・`colorRgb`(0..0xFFFFFF)・`metallic`(0..255 既定0)・`roughness`(0..255 既定128)・`textureOps`(0..32、省略可) | 黒ステンレス等の質感差を表現 |
| 素材模様 | 6面各64 op（COPY_FACE 含む） | パレット op: `FILL,RECT,LINE,CHECKER,NOISE,BORDER,GRADIENT,PIXEL`（COPY_FACE 廃止）。`resolution` の edge×edge タイル | 面概念を廃止し素材タイルへ一本化 |
| resolution | 面テクスチャ解像度兼課金段階 | **素材タイル解像度**（R16/R32/R64）として維持（課金段階・DB 互換） | サーバー移行を次バッチに分離しても既存料金/DB と矛盾しない |
| プレビュー | 6面ストリップ `6*edge × edge` PNG | 384×384 RGBA PNG（3/4 透視・2×2 SSAA・Z バッファ・接地影）、上限 65,536 bytes 維持 | 多セル形状を目視確認可能、既存 PNG 予算維持 |
| AI 入出力 | `textureAst` / `textureSha256` | `modelAst` / `previewSha256`（結果 JSON のキーも改名） | 概念の全面置換 |
| 編集 | `/v1/blockgen/edit-region`（面上矩形） | `/v1/blockgen/edit`（`baseModelSha256` + `baseModelJson` + `prompt` + `resolution`） | メッシュ全体の改訂へ移行 |
| エラーコード | `TEXTURE_AST_INVALID` 等 | `MODEL_AST_INVALID(422)` / `MODEL_HASH_MISMATCH(422)` を新設し旧 AST/COPY_FACE 系を削除 | fail-closed を明確化 |

- プレビュー上限超過は `PNG_SIZE_LIMIT_EXCEEDED` で fail-closed（サイズ自動縮小はしない）。
- 実 AI 試作以外の実ネットワーク呼び出しは行わない。AI プロンプト/応答/秘密はログへ出さない。

---

## 3. 契約設計（`fugu-contracts`）

### 3.1 `CustomModelAst`（新規・`dev.fugu.contracts.blocks`）
```java
public record CustomModelAst(
    int astVersion, Footprint footprint, BlockResolution resolution,
    List<Material> materials, List<Vertex> vertices, List<Polygon> polygons) {
  public static final int AST_VERSION = 1;
  public record Footprint(int widthCells, int depthCells) {}
  public record Vertex(int x, int y, int z) {}
  public record Polygon(List<Integer> vertices, String material) {}
  public record Material(String id, int colorRgb, int metallic, int roughness,
                         List<TextureOp> textureOps) {}
  public enum TextureOpKind { FILL, RECT, LINE, CHECKER, NOISE, BORDER, GRADIENT, PIXEL }
  public record TextureOp(TextureOpKind kind, Integer x0, Integer y0, Integer x1, Integer y1,
                          Integer colorRgb, Integer color2Rgb, Long seed, Integer cellSize, Integer thickness) { ... }
  public void validate(); public boolean isValid();
}
```
- `validate()` は上表の全条件、素材 id 一意性、素材参照存在、ポリゴン頂点一意・範囲・非退化（Newell 法の long 面積≠0）、模様 op の厳密フィールド検査（旧 `BlockTextureAst` の `requireNoExtras` / rect/line/color 検査を踏襲）を fail-closed で行う。エラーメッセージに巨大入力を含めない。
- 相補ユーティリティ: `BlockResolution` は `edge()`/`fromEdge()` のみ残し `stripWidth/stripHeight` を削除、doc を素材タイル解像度へ更新。`CustomBlockContract` に上限定数を追加し `MAX_TEXTURE_OPS_PER_FACE` を削除。`CustomBlockErrorCode` を上表どおり更新（`PNG_*` は Gateway が使うため維持）。
- `BlockFace6` / `FaceRect` は旧ワイヤ/UI アクション・既存テストが参照するため**旧アダプタ専用として残置**（新モデルからは不使用。撤去は次バッチ）。

### 3.2 `BlockGenDtos`（全面更新）
- `GenerateRequest(requestId, draftId, playerKey, draftRev, prompt, resolution, physics, deadlineEpochMs)` は据え置き（既存バリデーション維持）。
- `EditRequest(requestId, draftId, playerKey, draftRev, baseModelSha256, baseModelJson, prompt, resolution, deadlineEpochMs)` を新設。`baseModelJson` は非空・`MAX_MODEL_JSON_CHARS`(200,000) 以下、SHA-256 形式検証、`resolution` 非 null。`EditRegionRequest` は削除。
- `BlockGenResult(requestId, status, previewSha256, resolution, modelAst, pngBase64, errorCode, errorMessage)` へ改名。`SUCCEEDED` は有効な `previewSha256`・非 null `resolution`・非 null `modelAst` を必須とし、`succeeded(...)` ファクトリを更新。
- 旧 `EditRegionRequest` を参照するテスト・呼び出しを削除/更新する。

### 3.3 契約テスト
- 新 `CustomModelAstTest`（旧 `BlockAstValidationTest` を置換）: 正常系（4×2 机フィクスチャ、全 op 種、最大近傍、3/4角形混在）、上界境界（footprint 1/16、height 128、verts 3/1024、poly 1/2048、materials 1/16、texture ops 32）、各上界超過、座標外、重複 id、未知 op kind、stray field、不正色/数値、indices 重複/範囲外/非退化違反、素材参照欠落、null / 空、version 違い、resolution 違い。
- DTO テスト（EditRequest/BlockGenResult の必須・境界・sha 形式）、`CustomBlockErrorCode`/`CustomBlockContract` 定数更新。

---

## 4. Worker 設計（`fugu-blockgen-worker`）

### 4.1 新規クラス / 置換
- `ModelAstParser`（新規）: `StrictJson` を使う厳格パーサ。トップキー `astVersion,footprint,resolution,materials,vertices,polys`→`polygons` を完全一致で許可し unknown/duplicate/型違いを拒否。素材の `metallic`/`roughness`/`texture` 省略時既定値（0/128/[]）。TextureOp は kind ごとの許容キーを検証し、`CustomModelAst` を構築して `validate()` する。結果 JSON 用の `toJsonMap(CustomModelAst)` も提供（`BlockGenWorkerServer.resultJson` で使用）。
- `ModelMaterialRasterizer`（新規、旧 `BlockTextureRasterizer` の op 描画を素材タイルへ移植）: `rasterizeTextureOps(List<TextureOp>, BlockResolution)` で `edge×edge` ARGB を返す。`noise` は SplitMix64(seed) で決定論的。`LINE` の太さ・`BORDER`・`CHECKER`・`GRADIENT` 等は旧実装の規則を踏襲。`encodeChecked` は PNG 上限 65,536 bytes を強制。
- `ModelPreviewRenderer`（新規）: `render(CustomModelAst)` → 384×384 ARGB、`renderToPng(CustomModelAst)` → `DeterministicPngCodec.encode` + 上限検査。2×2 SSAA、透視 3/4 ビュー、auto-fit（頂点が画面外に出ない）、深度バッファ、ポリゴンを三角形分割（quad はファン2枚）、両面描画、法線による Lambert＋metallic/roughness に応じた簡易ハイライト、素材模様は支配的法線軸に対する平面投影でタイルを最近傍サンプル、接地影（footprint に応じた楕円）を描画。完全決定論（乱数・時刻・ロケール非依存）。透明背景を含む RGBA。`y` はモデル通り上向き。描画結果が空/例外なら `MODEL_AST_INVALID` または `PNG_DIMENSION_INVALID` に map。`DishPreviewRasterizer` のフレーミング/SSAA/影の考え方を参考にしてよいが依存は追加しない。
- `AgLocalChatClient`: `BlockAstGenerator` を `CustomModelAst` 返却へ変更し `generateForEdit(EditRequest)` を実装。`callAi` のリダイレクト禁止・ループバック固定・応答 256KiB 上限・秘密/プロンプト非ログは維持。
  - 生成プロンプトに新スキーマ、座標系、上限、素材/テクスチャ op の使用可能フィールド（kind 別を明示）、`resolution` 固定、`footprint` はユーザープロンプトから判断（例: 「4x2マス」→ `widthCells=4, depthCells=2`）、出力は JSON のみ、を明記する。短いプロンプトでは旧試作で AST 不正が起きたため、フィールド一覧を必ず含める。
  - 編集プロンプトはベースモデル JSON を添え、同じスキーマで改訂後の全体モデルを返させる。パース後 `validate()` し、`resolution == request.resolution()` を必須化。
  - `parseAiResponse` は `ModelAstParser` を使用。旧 6面 AST パーサを削除。
- `BlockAstGenerator`: `CustomModelAst generate(GenerateRequest)` / `CustomModelAst generateForEdit(EditRequest)`。
- `BlockGenCoordinator`:
  - 推論タスク型を `CustomModelAst` に変更。生成後 `ast.resolution() != request.resolution()` は `MODEL_AST_INVALID`。
  - `edit(EditRequest, generator)` を新設（旧 `editRegion` 削除）。AI スロット消費前に `ModelAstParser.parse(baseModelJson)` と `validate()`、`baseModelSha256 == SHA-256(baseModelJson UTF-8)` を検証し、不通なら `MODEL_AST_INVALID`/`MODEL_HASH_MISMATCH` を返す。base の `resolution` が request と不一致なら `MODEL_AST_INVALID`。成功後は `ModelPreviewRenderer.renderToPng`。
  - 上限/キャンセル/タイムアウト/冪等キャッシュ/スロット解放/応答サイズの既存テスト規律を維持。描画は bounded raster pool (8)。
- `BlockGenWorkerServer`:
  - ルート: `/v1/blockgen/generate`, `/v1/blockgen/edit`, `/v1/blockgen/cancel`, `/v1/blockgen/validate-script`。`edit-region` は 404。
  - `GENERATE_KEYS` は現行維持。`EDIT_KEYS = {requestId,draftId,playerKey,draftRev,baseModelSha256,baseModelJson,prompt,resolution,deadlineEpochMs}`。`parseEdit` 実装。
  - `resultJson`: `textureSha256`→`previewSha256`、`textureAst`→`modelAst`（新 `toJsonMap`）。成功ステータス 200、エラー HTTP は既存 `CustomBlockErrorCode.httpStatus`。
  - 秘密・プロンプト・モデル本文のログ出力なし。
- `WorkerException.messageFor`: `MODEL_AST_INVALID` / `MODEL_HASH_MISMATCH` 文言追加、`TEXTURE_AST_INVALID` 削除。
- 旧 `BlockTextureRasterizer.java` / `BlockTextureRasterizerTest.java` を削除し、新テストへ置換。

### 4.2 Worker テスト
- `ModelAstParserTest`: 正常/全 op/省略既定値/unknown key/duplicate/型違い/範囲外/非整数/素材不明/不正 polygon/巨大入力拒否。
- `ModelMaterialRasterizerTest`: op 種ごとの描画、SplitMix64 決定論性、境界、stray field は validate 側で拒否。
- `ModelPreviewRendererTest`: 384×384、決定論（同 AST→バイト一致）、PNG 復号可能性、透視で 4×2 机フィクスチャが非透明画素を持つ、向き/スケール差で画像が変わる、上限超過モデルで `PNG_SIZE_LIMIT_EXCEEDED` または成功、透明背景の RGBA ビット保持、quad/tri 混在、テクスチャ素材の色反映（ざっくり画素ヒストグラム）。
- `BlockGenCoordinatorTest` 更新: 生成 success/failure、resolution mismatch、`edit` の base hash/shape 事前拒否で AI 未呼び出し、キャンセル/タイムアウト/スロット上限/冪等/レース回帰を新フィクスチャで維持。
- `BlockGenWorkerServerTest` 更新: `/generate` 成功応答に `modelAst`/`previewSha256`/`pngBase64` が含まれ秘密・プロンプト非漏洩、`/edit` 成功、`/edit-region` 404、不正 JSON/unknown key/sha mismatch、Host/secret/redirect/body cap/UTF-8 検証を維持。

---

## 5. `fugu-blocks` 最小アダプタ（次バッチまでの暫定）

- `WorkerLoopbackClient`:
  - `WorkerResult` の `textureSha256` を `previewSha256` へ改名し、`parseResult` は `previewSha256` を読む。定数 `PATH_EDIT_REGION` を削除。`editRegion` メソッドを削除（新 `edit` クライアントメソッドは今回のサーバー導線では未使用のため追加しない）。
- `WorkerGenerationDispatchPort`:
  - `generate` は `GenerateRequest` をそのまま送る。`onWorkerResultOnWriter` は `result.previewSha256()` で PNG SHA 検証し、`extractModelAstJson(rawBody)` で応答の `modelAst` オブジェクトを canonical JSON 化して既存 `current_texture_ast_json` カラムへ暫定保存（DB/登録移行は次バッチ）。
  - `dispatchEditRegion` は旧 API 廃止に伴い `IllegalStateException` を送出して fail-closed（呼び出し元 `DbStudioActionPort.editRegion` が `cancelSubmitted` して拒否する）。新 `/v1/blockgen/edit` へのサーバー導線は次バッチ。
- テスト更新: `Fix3PluginPortsTest` の `extractModelAstJson` テスト（`modelAst` キー、空 `{}`/欠落は null、canonical JSON 一致）、`WorkerResult` 参照箇所、`ClientAndTokenServiceTest` 等のコンパイル追従。wire/DB/注文テストは旧契約のまま通す。
- `fugu-blocks/src/harness/java/.../MockBlockGenAiServer.java` は `BlockTextureAst` 参照を新スキーマ JSON 返却へ最小更新して harness のコンパイルを維持する（P3 検証器の旧 PNG 寸法・旧編集前提は次バッチ対応として残留明記）。

---

## 6. 実装レーン分割（ファイル非重複）

1. **Lane C（契約・先行）**: `fugu-contracts/src/main/java/dev/fugu/contracts/blocks/**`、`fugu-contracts/src/test/java/dev/fugu/contracts/blocks/**`。`CustomModelAst` 新設、旧 `BlockTextureAst` 削除、`BlockResolution`/`CustomBlockContract`/`CustomBlockErrorCode`/`BlockGenDtos` 更新、テスト。完了後に他レーンへ着手。
2. **Lane W（Worker）**: `fugu-blockgen-worker/src/main/java/**`、`fugu-blockgen-worker/src/test/java/**`。§4 全部。
3. **Lane B（Blocks 最小アダプタ）**: `fugu-blocks/src/main/java/dev/fugu/blocks/client/WorkerLoopbackClient.java`、`fugu-blocks/src/main/java/dev/fugu/blocks/plugin/WorkerGenerationDispatchPort.java`、該当テスト、`fugu-blocks/src/harness/java/dev/fugu/blocks/harness/MockBlockGenAiServer.java`。§5。
4. **Lane P（独立パトロール）**: 実装完了後、Muse Ember ×3 + SubQ Savant ×1 を異種混成並列 4 体で起動（契約・Worker・Blocks/証跡の観点分割、Read-Only・自己検証禁止）。P0/P1/P2 を解消し再パトロール。
5. **指揮官**: 計画・調整・テスト実行・実 AI 隔離試作・証跡/監査報告・CLOSED 化・commit。実装コードは直接書かない。

---

## 7. 実 AI 隔離試作（承認済み範囲）

- ビルド成果物（`FuguBlockGenWorker-0.1.0-S9.jar`）を新 worktree から生成し、`%LOCALAPPDATA%\Temp\opencode\b264-ai-trial\` の使い捨て WorkDir で worker を起動（専用 loopback ポート例 `18789`、ランダム secret ファイルは終了時削除、ログに秘密/プロンプト/本文を出さない）。
- 対象プロンプト: 「4x2マスのモダンな黒いステンレス机を生成して」（必要なら新スキーマ明示の補足を付ける。上限は §2）。
- 実 AI ブリッジ `http://127.0.0.1:28895/v1` の既存モデル（`gemini-4-hydrogen-high` 既定）へ worker 経由で `/v1/blockgen/generate` を送信。1 回で `MODEL_AST_INVALID` 等になった場合はプロンプト/スキーマ記述を調整して再試行し、試行回数と理由を記録する。
- 成功時に取得・保存: 応答 JSON の `modelAst`（footprint が 4×2 であること、頂点数/ポリゴン数/素材数、プレビュー PNG の実寸法・SHA-256）、プレビュー PNG、可能なら別角度の拡大プレビュー。保存先 `docs/audits/2026-12-19-B-264-ai-block-trial/`（秘密・AI 内部情報なし）。ユーザーへ画像を表示。
- 本番・既存共有プロセス・ポート（1123-1125/25565/25575-25577/8787 等）には一切触れない。終了後に対象プロセス停止・秘密ファイル削除・ポート解放を確認する。

---

## 8. 完了条件 / 品質ゲート

1. 影響 3 モジュールの単体テスト全実行 PASS（`--rerun-tasks --no-daemon`、UTF-8 ログ保存）:
   - `:fugu-contracts:test`
   - `:fugu-blockgen-worker:test`
   - `:fugu-blocks:test`
   - 追加で `:fugu-core-api:test` のコンパイル/テスト影響確認（`BlockResolution` 変更のため）。既知環境依存 2 件のみ既知として扱う。
2. 旧 `BlockTextureAst` / `BlockTextureRasterizer` / `edit-region` への参照が本体・単体テストに残らないこと（旧ワイヤ用途の `BlockFace6`/`FaceRect` は除く）。`fugu-blocks` の旧 DB カラム名は次バッチ移行までの暫定と明記。
3. 実 AI 隔離試作で 4×2 机モデルの生成成功証跡（`modelAst`・プレビュー PNG・SHA・寸法・試行ログ）を保存。
4. 独立パトロール 4 体（異種混成）で `P0=0 / P1=0`（できれば P2=0、残留は明記）。指摘修正後の再確認 PASS。
5. `docs/batches/B-264-BLOCK-MESH-MODEL.md` を CLOSED 化し、`docs/audits/2026-12-19-B-264-block-mesh.md` に結果・証跡・既知残留（サーバー移行、Companion、P1-P3 ハーネス未移行、`BlockFace6`/`FaceRect` 残置、UI/DB 互換カラム）を記録。
6. 作業ブランチへ commit（`main` 統合・push は別途、`main` の未追跡 26 件には触れない）。

---

## 9. 結果（2026-12-19 完了・PASS）

- **実装**: 計画 §3-§5 のとおり完了。`fugu-contracts`（`CustomModelAst` 新設・旧 `BlockTextureAst` 削除・DTO/エラーコード更新）、`fugu-blockgen-worker`（`ModelAstParser` / `ModelMaterialRasterizer` / `ModelPreviewRenderer`、generate/edit プロンプト刷新、coordinator/server 更新、旧 `BlockTextureRasterizer` 削除）、`fugu-blocks`（`previewSha256`/`modelAst` 最小アダプタ、`dispatchEditRegion` fail-closed、Mock AI 新 JSON 化）。
- **単体テスト（4 モジュール、`--rerun-tasks --no-daemon`）**: `BUILD SUCCESSFUL`。`fugu-contracts` / `fugu-blockgen-worker` / `fugu-blocks` / `fugu-core-api` 合計 925 tests、failures=0 / errors=0 / skipped=2（既知環境依存のみ）。ログ: [gradle-test.log](../audits/2026-12-19-B-264-block-mesh/gradle-test.log)。
- **実 AI 隔離試作**: 隔離 Worker（`127.0.0.1:18789`）→ ローカル AI ブリッジ（`127.0.0.1:28895/v1`、承認済み範囲）。プロンプト「4x2マスのモダンな黒いステンレス机を生成して」で **1 回目から SUCCEEDED**（46,927 ms、R16、footprint **4×2**、頂点 168・ポリゴン 99・素材 4、プレビュー 384×384 PNG 32,930 bytes、SHA-256 `76a5e8bb06193ba4ee8b12d59104b854c673689759c4a7b91cc4f8e0b4af8733`）。証跡: [trial-summary.json](../audits/2026-12-19-B-264-ai-block-trial/trial-summary.json) / `preview.png` / `model-ast.json`（本番・共有スロット・共有ポート非接触、secret ファイルは終了時削除、worker 停止確認済み）。
- **独立パトロール（Muse Ember 1.1 max ×3 ＋ SubQ Savant 1.4 Free max ×1、Read-Only）**: 全 4 体 **PASS（P0=0 / P1=0）**。P2 は非ブロッキングの改善提案のみ（契約: `succeeded()` の任意 validate 等 / Worker: 明示 null の既定値扱い・描画割込み・テスト細部 / Blocks: 旧変数名・fixture と実プレビューの差 / 証跡: summary 形式は修正済み）。詳細: [2026-12-19-B-264-block-mesh.md](../audits/2026-12-19-B-264-block-mesh.md)。
- **既知の残留（次バッチ）**: サーバーのワイヤ/DB/登録/注文/物理配置の新モデル移行（旧 `current_texture_ast_json` カラムと `BlockFace6`/`FaceRect` は旧アダプタ専用として残置）、Companion 描画、P1-P3 隔離 E2E ハーネスの新契約移行（旧 PNG 寸法前提）、`WorkerGenerationDispatchPort.applyResult` の archetype 選択がプレビュー PNG の上行平均色依存のままである点。
