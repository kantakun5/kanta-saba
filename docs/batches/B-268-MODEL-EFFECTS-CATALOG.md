# B-268: BlockGen 発光・点滅LED・グロー・パーティクル・サーバー限定アイテムカタログ・品質向上

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・単体1,055件 PASS（既知環境skip 2）・実AI API medium＋CLI high SUCCEEDED・独立パトロール4体 PASS P0=0/P1=0・P2/P3修正後の再確認もPASS）
- **前提**: [B-267](B-267-EFFORT-PROFILES-TIMEOUTS.md) CLOSED（エフォート選択・可変タイムアウト、実AI high/xhigh動作）。B-267 ツリー実測の残課題「静的な色付きポリゴンのみで点滅/発光/パーティクル未表現」「サーバー限定アイテムのカタログ未注入」「形状品質が簡素」を解消する。
- **作業ブランチ**: `feat/b268-model-effects-catalog`（`feat/b267-effort-profiles` commit `8f56c5f0` から分岐、worktree 同一）

## 1. ユーザー確認済み判断（2026-12-19）

- **到達点 = モデル・プレビューまで**（実ゲーム内の点滅/パーティクル/カタログアイテム描画の実行は次バッチの Companion/サーバー実行系へ引き継ぐ。今回は契約・Worker・プレビュー・保存JSONまでを実装し、次バッチが解釈できる正本スキーマを確立）
- **カタログ入力 = API＋CLI両対応**:
  - HTTP API: `GenerateRequest` / `EditRequest` に任意の `itemCatalog`（`id`, `name`, `colorRgb`、最大32件）。
  - CLI: Worker `--item-catalog-file <path>`（同形式JSON配列、起動時読込）。
  - リクエストに非空 `itemCatalog` があればCLI既定より優先。空/未指定はCLI既定（空ならカタログなし）。
- **上限・品質 = さらに拡張**:
  - 素材最大 **16 → 32**、エフェクト最大 **64**
  - 頂点1024 / ポリゴン2048 / footprint16×16 / 高さ8セル / 素材模様32 op / モデルJSON 200,000字 / プレビュー384×384・PNG 65,536 bytes は維持
  - カタログ最大32件、`emissive` 0..255、エフェクト付随値は下記の範囲
  - 複雑形状向けプロンプト指針: 単純 40〜160、複雑 150〜400 ポリゴン目標（上限2048）。形状ガイド強化（階層ツリー/螺旋LED/オーナメント/星/ギフト等）
  - プレビュー: 発光シェーディング、決定論的ブルーム、`GLOW` ハロー、`PARTICLE` スパークル、`BLINK` は tick 位相で発光ON/OFF可能な描画APIを追加（静止プレビューはtick=0、テストで点滅差を検証）

## 2. 契約設計（`fugu-contracts`）

### 2.1 エフェクト・素材拡張（`CustomModelAst`）
- `AST_VERSION=1` 維持（追加フィールドは任意で後方互換。旧JSONはeffects空/emissive0/itemId nullとして受理）。
- `Material` を `(String id, int colorRgb, int metallic, int roughness, List<TextureOp> textureOps, int emissive, String itemId)` に拡張:
  - 旧5引数コンストラクタoverload維持（emissive=0, itemId=null）。
  - `emissive` 0..255（既定0）。`itemId` は nullable、非nullなら `ModelItemHint.isValidId`（namespaced item ID）を要求。
- トップレベル `List<Effect> effects` を末尾に追加（null→空、旧6引数コンストラクタoverload維持、`of(5引数)`はeffects空）。
- 新規 sealed `Effect`（implements共通 `EffectKind kind()`）:
  - `BlinkEffect(List<String> materials, int periodTicks, int dutyPercent, int phaseTicks)`（kind=BLINK）
    - materials 1..32件・重複なし・モデル内既存素材id参照（null/空要素拒否）
    - periodTicks 2..200、dutyPercent 1..99、phaseTicks 0..periodTicks-1（JSON省略時0）
  - `GlowEffect(int x, int y, int z, int colorRgb, int radius)`（kind=GLOW）
    - 座標は頂点と同じ範囲（x 0..width*16、y 0..128、z 0..depth*16）、color 0..0xFFFFFF、radius 1..64 units
  - `ParticleEffect(int x, int y, int z, String particleId, int count, int spread, int periodTicks)`（kind=PARTICLE）
    - 座標同範囲、particleId は `BlockScriptAst.ALLOWED_PARTICLES` の9種のみ、count 1..32、spread 0..32 units、periodTicks 2..200
  - effects 0..64件、null要素拒否、未知kind/余剰フィールド拒否。`ModelPreviewRenderer`/parser は `EffectKind` で分岐。
- `CustomBlockContract`: `MAX_MODEL_MATERIALS=32`、`MAX_MODEL_EFFECTS=64`、`MAX_MODEL_CATALOG_ITEMS=32`、`MAX_MODEL_EMISSIVE=255`、`MAX_MODEL_EFFECT_RADIUS=64`、`MAX_MODEL_PARTICLE_COUNT=32`、`MAX_MODEL_PARTICLE_SPREAD=32`、`MIN/MAX_MODEL_EFFECT_PERIOD_TICKS=2/200`、`MAX_MODEL_DUTY_PERCENT=99`、`MAX_MODEL_ITEM_ID_CHARS=96` 等を追加。他定数/料金/タイムアウト不変。

### 2.2 アイテムカタログ（`ModelItemHint`）
- 新規 `ModelItemHint(String id, String name, int colorRgb)`:
  - `id`: namespaced `[a-z0-9_.-]+:[a-z0-9_./-]+`、長さ≤96、`isValidId(String)` 公開。例 `fugu_raid:t5_abyssal_lens`
  - `name`: 非空、コードポイント1..64、制御文字（C0/C1/DEL等）禁止（プロンプト注入防止）
  - `colorRgb`: 0..0xFFFFFF
  - canonical constructorでfail-closed検証（不正入力をエコーしない固定文言IAE）
- `GenerateRequest` / `EditRequest` の末尾に `List<ModelItemHint> itemCatalog`（nullable→空、≤32、null要素・id重複拒否、List.copyOf）を追加。
  - 既存コンストラクタ互換: GenerateRequest は 10引数 canonical＋旧9引数(effort) overload＋旧8引数 overload。EditRequest は 11引数 canonical＋旧10引数 overload＋旧9引数 overload。
- テスト: 既存の BlockGenEffort/ModelItemHint/Effect/limits/DTO/parser互換を網羅。`CustomModelAstTest` に effects全種・境界/超過/stray・素材32/emissive/itemId検証・旧JSON既定値、ModelItemHint不正/非エコー、旧コンストラクタ互換を追加。

## 3. Worker 設計（`fugu-blockgen-worker`）

### 3.1 カタログ読み込み
- `ModelAstParser` を拡張: トップキー `effects`（任意）・素材キー `emissive`/`itemId`（任意）を厳格parse、`toJsonMap` も対応（emissiveは常に出力、itemId非nullのみ、effectsは常に配列として出力）。旧JSON（effects/emissive/itemIdなし）を受理。
- 新規 `WorkerItemCatalog`（または同等のloader/parser）:
  - JSON配列 `[{"id":..,"name":..,"colorRgb":..}]` を StrictJson で厳格parse（未知キー・重複id・null・型違い・33件以上・64KiB超ファイル拒否、固定文言、内容非ログ）。CLIファイルは UTF-8 厳格検査。
- `WorkerConfig`: 末尾に `List<ModelItemHint> itemCatalog` を追加（null→空、List.copyOf）。既存コンストラクタ/`create`シグネチャはoverloadで互換維持。`--item-catalog-file <path>` 追加、起動時に読み込み失敗は固定文言IAE（パス/内容はエラーに含めない）。`toString` は件数のみ（`itemCatalogSize=N`）。
- `AgLocalChatClient`:
  - コンストラクタでCLI既定カタログを保持。`getGeneratePrompt`/`getEditPrompt` は実効カタログ（request.itemCatalog非空ならそれ、さもなくばCLI既定）を注入。
  - プロンプト: カタログ行 `- "id" | "name" | #RRGGBB (colorRgb=N)` を最大32件。指示: オーナメントに使う場合のみ material の `itemId` にカタログidを設定し colorRgb を近い色に、カタログ外itemId禁止、カタログなしならitemId省略。
  - スキーマ・ルール更新: 素材32・emissive(0..255既定0)・itemId(任意)・effects最大64・各エフェクトのkind別完全キー一覧・ALLOWED_PARTICLES 9種・BLINK/GLOW/PARTICLE値範囲・効果説明（点滅LED/光る星/パーティクル）を明記。品質ガイド: 複雑形状は150〜400ポリ目標、階層/螺旋LED/オーナメント/星/ギフト等の形状チェックリスト、単純形状40〜160。プロンプト長テスト: カタログなし ≤3,600字、最大32件カタログ込み ≤6,000字を目安に上限テスト（旧≤1,800字テストは更新）。
  - 応答検証: parse/validate後、全material.itemIdが実効カタログに存在することを確認。存在しない/カタログなしでitemIdありは `MODEL_AST_INVALID` とし既存の1回再試行対象に含める。
- `BlockGenWorkerServer`:
  - `GENERATE_KEYS` / `EDIT_KEYS` に `itemCatalog` 追加。省略/null→空、配列は各オブジェクトキー `id,name,colorRgb` 完全一致でparseしDTOへ。件数/型/ID検証失敗は400 `INVALID_ARGUMENT`（入力をエコーしない）。
  - 既存 effort/deadline/結果JSON不変。

### 3.2 プレビュー描画（`ModelPreviewRenderer`）
- 既存の384×384・2×2 SSAA・透視3/4・auto-fit・Zバッファ・両面・平面投影・背景/影・決定論・65,536 bytes上限を維持。
- `render(CustomModelAst ast)` は tick=0。package-private `renderAtTick(CustomModelAst ast, int tick)` を追加（または同等API）し、BLINK効果のON/OFF位相をテスト可能にする。
- 発光（emissive）: 素材の実効emissive（BLINK対象はtick位相に応じONでmaterial.emissive、OFFで0）をシェーディングへ反映。LED/星が暗所でも明るく発色する。白飛びテスト既存（emissive0）互換。
- ブルーム: 発光ピクセルの発光バッファを決定論的ボックスブラー（SS領域、小さめ半径）で加算合成。PNG 65,536B上限を維持し、超過時は既存どおり `PNG_SIZE_LIMIT_EXCEEDED`。
- `GLOW`: 投影アンカーへ効果colorの放射状ハローを加算描画（radiusから投影スケールで半径算出、deterministic）。
- `PARTICLE`: 投影アンカー周辺に count 個の決定論的スパークル（seeded index、spread内、particleId別の固定色、明るい点/小グロー）を描画。
- `BLINK`: renderAtTick(0)とOFF位相でLED領域の画像が変化することをテスト。GLOW/PARTICLEは画像に明確な差分・非決定論なし・キャッシュ不要。
- テスト: emissive単独で色/輝度変化、BLINK ON/OFF差、GLOW/PARTICLE画像差分、全effect種を含むツリーフィクスチャが384×384/PNG予算内、既存の全renderer回帰・決定論・PNG往復・影/BG/PBR/白飛びテスト維持。新規fixture（BLINK/GLOW/PARTICLE/emissive/catalog itemId/big material）を追加。
- **PNG予算補強（実AI high 初回超過のため追加）**:
  - `DeterministicPngCodec.encode` は全画素不透明なら colour type 2 (RGB)、透明画素を含む場合のみ type 6 (RGBA) とし、PNGフィルタ候補（None/Sub/Up/Average/Paeth固定＋行ごとMSAD適応）のうち最小バイト数を決定論的に採用（ロスレス、透過RGBビット保持）。
  - `ModelPreviewRenderer.renderToPng` は SS=2→最適化encodeで予算内なら従来同一。超過時のみ①SS=1再描画→②RGB下位ビット段階量子化を決定論的に適用し、384×384・alpha255・65,536B以内へ収める。最終手段のみ `PNG_SIZE_LIMIT_EXCEEDED`。`render`/`renderAtTick` と `ModelMaterialRasterizer.encodeChecked` の既存契約は不変。

## 4. `fugu-blocks` アダプタ

- `WorkerLoopbackClient.generate`: `request.itemCatalog()` が非空ならJSON `"itemCatalog":[{"id","name","colorRgb"}...]` を追加（null/空はキーなしで既存body完全同一）。`WorkerResult`/timeouts/effort送信は不変。
- テスト: カタログ付き送信・空/未指定時キーなし・既存フィールド不変、DTO旧コンストラクタ互換。他サーバーUI/wire/DBは次バッチ（カタログ/エフェクトの実ゲーム実行も次バッチ）。

## 5. 実AI検証・完了条件

1. 単体テスト: `:fugu-contracts:test`, `:fugu-blockgen-worker:test`, `:fugu-blocks:test`, `:fugu-core-api:test`（`--rerun-tasks --no-daemon`）PASS、worker JAR 成功。
2. 実AI隔離検証（更新済みブリッジ、最終JAR、隔離Worker、secret削除）:
   - サーバー実在アイテム由来のサンプルカタログ（例: `fugu_raid` のアーティファクト8件、`distribution/resourcepack` の既存ID/表示名を使用、色は代表色）を用意。
   - ユーザーのクリスマスツリープロンプト（2×2×6、ランダムプレゼント、サーバー限定アイテムオーナメント、光る星とエフェクト、巻き付く多色チカチカLED）を **カタログ付き** で生成（まず既定medium、可能ならhighも比較）。出力 `effects` にBLINK/GLOW/PARTICLEが含まれること、material `itemId` がカタログ内であること、2×2×6寸法・プレビュー発光/グロー/粒子を確認。カタログなし旧プロンプト互換も1回確認可。
   - API `itemCatalog` と CLI `--item-catalog-file` の両経路を実測または単体テストで担保（実測はAPIカタログ＋CLIカタログの少なくとも一方、他方は単体テスト）。
   - 証跡 `docs/audits/2026-12-19-B-268-effects-catalog/`（summary JSON、preview PNG、model JSON、カタログJSON、必要なら比較シート）。秘密・実在OP名なし。
3. 独立パトロール4体（Muse Ember max ×3＋SubQ Savant max ×1、Read-Only・異種混成）で P0=0/P1=0。修正後再確認。
4. 計画書 CLOSED 化、監査報告 `docs/audits/2026-12-19-B-268-effects-catalog.md`、`feat/b268-model-effects-catalog` に commit（main統合・pushは別途、未追跡26件非接触）。

## 6. レーン分割

1. **Lane C（契約・先行）**: `fugu-contracts/src/{main,test}/**`。
2. **Lane W（Worker/描画）**: `fugu-blockgen-worker/src/{main,test}/**`。
3. **Lane B（Blocks）**: `fugu-blocks/src/{main,test}/**` の `WorkerLoopbackClient` とテストのみ。
4. **指揮官**: 統合テスト・実AI検証・証跡/監査・CLOSED・commit。
5. **独立パトロール4体**: 契約 / Worker・parser・prompt / Renderer / 横断・証跡。

## 7. 結果（2026-12-19 完了・PASS）

- **契約**: `ModelItemHint`（namespaced id・1..64 code point name・制御文字禁止・色0..0xFFFFFF・非エコー）、`CustomModelAst.Material` に `emissive` 0..255・`itemId` 任意追加（旧5引数互換）、`EffectKind`＋sealed `Effect`（`BlinkEffect`/`GlowEffect`/`ParticleEffect`）、トップレベル `effects`（最大64、旧6引数/`of`互換）。`MAX_MODEL_MATERIALS=32`、カタログ最大32、BLINK/GLOW/PARTICLEの全範囲を検証。`GenerateRequest`/`EditRequest` 末尾に `itemCatalog`（null→空・32件・重複/null拒否・旧引数overload維持）。
- **Worker**: `ModelAstParser` が新フィールドを厳格parse・安定serialize（旧JSON互換）。`WorkerItemCatalog` が厳格配列parse/UTF-8/64KiB/32件/重複/未知キーを固定文言拒否。`WorkerConfig --item-catalog-file`＋toString件数のみ。`AgLocalChatClient` は実効カタログ（request優先→CLI既定fallback）をgenerate/editプロンプトへ注入（名前エスケープ済み）し、カタログ外/空カタログのitemIdを `MODEL_AST_INVALID` としてB-266の1回再試行対象に含める。新スキーマ・9粒子・品質指針（単純40〜160/複雑150〜400ポリ）、プロンプト長 カタログなし3,027字・32件込み5,185字。`BlockGenWorkerServer` は任意 `itemCatalog` を厳格受理し不正400。
- **Renderer/Codec**: `ModelPreviewRenderer` に emissiveシェーディング、決定論的ブルーム、`renderAtTick` のBLINK位相ゲート、GLOWハロー、PARTICLEスパークル（9種）、遮蔽時のブルームクリア、SS=1フォールバック（粒子/グロー半径スケール含む）を実装。`DeterministicPngCodec` は不透明画像をcolour type 2、透明混在をtype 6とし、複数フィルタ候補の最小バイト数を決定論採用（ロスレス）。65,536B超過時はSS=1→段階量子化で予算内へ。`render`/`renderAtTick` のSS=2画素・`encodeChecked`契約は不変。
- **Blocks**: `WorkerLoopbackClient.generate` が `itemCatalog` 非空時のみ配列を送信し、空/未指定は旧JSON完全同一。
- **単体テスト**: 4モジュール合計 **1,055件 / failures 0 / errors 0 / skipped 2（symlink不可の既知環境依存）** — contracts 192、worker 176、blocks 506、core-api 181。`:fugu-blockgen-worker:jar` 成功 **405,916 bytes**（SHA-256 `fa25ae9ef512a3ce66aa1308cb357e8dd35ca3a749cd147838724f12f561203f`）。証跡: [test-counts.txt](../audits/2026-12-19-B-268-effects-catalog/test-counts.txt) / [gradle-test.log](../audits/2026-12-19-B-268-effects-catalog/gradle-test.log)。
- **実AI隔離検証（同一ツリープロンプト・更新済みブリッジ・最終JAR・secret削除）**:
  - API `itemCatalog`（effort省略=既定medium）→ **SUCCEEDED / 71,862ms**、実モデル `gemini-helium-medium`、2×2×6、284頂点/348ポリ/21素材、effects 9（BLINK5/GLOW1/PARTICLE3）、カタログ8件すべて `itemId` 採用、PNG 37,057B SHA `3a47f9b9…`。
  - CLI `--item-catalog-file`＋`high` → **SUCCEEDED / 139,861ms**、実モデル `gemini-helium-high`、2×2×6、411/401/24、effects 17（BLINK6/GLOW5/PARTICLE6）、カタログ8件すべて採用、PNG 49,463B SHA `cd3cfaf0…`。
  - 初回highのPNG予算超過はコーデック最適化＋決定論的フォールバックで解消。プレビュー目視で光る星＋ハロー、粒子、多色オーナメント、ランダムサイズのプレゼント、グローを確認。証跡: [summary.json](../audits/2026-12-19-B-268-effects-catalog/summary.json) / 同ディレクトリのPNG・model JSON・[item-catalog.json](../audits/2026-12-19-B-268-effects-catalog/item-catalog.json)。
- **独立パトロール4体（Muse Ember max ×3＋SubQ Savant max ×1、Read-Only）**: **初回全員 PASS（P0=0/P1=0）**、P2（Rendererのブルーム遮蔽クリア・SS1半径スケール、証跡のSHA転記・medium BLINK記述）とP3のカタログ名エスケープを修正し、**修正後再確認もPASS（P0=0/P1=0、P2=0）**。残P3は非ブロッキングのみ（フィルタ全種明示assert・最大カタログ時プロンプト長・ローカルファイル読込競合）。詳細は [監査報告](../audits/2026-12-19-B-268-effects-catalog.md)。
- **既知残留・次バッチ**: 実ゲーム内の点滅/発光/グロー/パーティクル/カタログアイテム描画実行、Companion/サーバー実行系、プレイヤー向けUI/コマンド/DB/wire導線、サーバー登録・DB/wire移行。プレビューは静止画（tick0）で、点滅差は単体テストのみ。main統合・push未実施。
