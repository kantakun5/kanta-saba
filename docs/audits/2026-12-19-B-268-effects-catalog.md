# B-268 実AI検証・監査報告: モデル発光・点滅LED・グロー・パーティクル・サーバー限定アイテムカタログ・プレビュー品質向上

- **実施日**: 2026-12-19
- **ブランチ**: `feat/b268-model-effects-catalog`（`feat/b267-effort-profiles` commit `8f56c5f0` から分岐）
- **使用Worker**: 隔離 Gradle ビルド `FuguBlockGenWorker-0.1.0-S9.jar`（**405,916 bytes** / SHA-256 `fa25ae9ef512a3ce66aa1308cb357e8dd35ca3a749cd147838724f12f561203f`）
- **AI経路**: 更新済みローカルAIブリッジ（`http://127.0.0.1:28895/v1`、no-tools 指示＋拒否時1回回復）。各試行は隔離Worker（`127.0.0.1:18833` / `18834`）、使い捨て WorkDir、secret は終了時削除、プロセス停止・ポート解放確認済み。
- **上限・仕様**: ユーザー確認済み（2026-12-19）。到達点はモデル・プレビューまで（実ゲーム内の点滅/パーティクル/カタログアイテム描画実行は次バッチの Companion/サーバー実行系へ引き継ぎ）。素材最大32、effects最大64、カタログ最大32件、頂点1024/ポリゴン2048、プレビュー384×384・PNG 65,536 bytes上限維持。

## 1. 実AI検証条件（同一プロンプト・B-267 と同じ依頼文）

- プロンプト: 「2x2x6のクリスマスツリーを作って　足元にはランダムサイズのプレゼントボックス このサーバーでしか見られないアイテムをたちをオーナメント風に飾り付け　てっぺんには光る星とエフェクトを、そしてツリーに巻き付けるようにライティングを色んな色でチカチカするLEDをつけて」
- `resolution=R16`、物理ヒントは既存ツリー検証と同一、`deadlineEpochMs` 省略（Workerが実効effortの依頼期限を使用）。
- カタログ: サーバー実在 `fugu_raid` アーティファクト8件（[item-catalog.json](2026-12-19-B-268-effects-catalog/item-catalog.json)）。ID/表示名は `RaidArtifactCatalog`、代表色は `distribution/resourcepack/fugu-gacha/assets/fugu_raid/textures/item/artifact/*.png` の不透明画素平均色。
  - `fugu_raid:t1_brass_gyro` 旧式ジャイロ機構 / `fugu_raid:t2_chrono_prism` 時の屈折プリズム / `fugu_raid:t3_vault_crown` 金庫守護者の宝冠 / `fugu_raid:t3_abyssal_pearl` 深淵の真珠コア / `fugu_raid:t4_astral_star` 星砕きの残光 / `fugu_raid:t4_forge_igniter` 永遠燃焼の種火 / `fugu_raid:t5_abyssal_lens` 深淵の観測レンズ / `fugu_raid:t5_singularity_core` 深淵特異点の核
- **APIカタログ経路**: `generate` リクエストへ `itemCatalog` 配列を直接指定（`effort` 省略 = 既定 medium）。CLIカタログなし Worker。
- **CLIカタログ経路**: Worker 起動時 `--item-catalog-file item-catalog.json` を指定。リクエストは `itemCatalog` なし・`effort:"high"`。

## 2. 結果（両経路とも SUCCEEDED・再試行なし・ブリッジ実測モデル一致）

| 経路 | 実効effort / 実モデル | Worker時間 | bridge時間 | output tokens | 頂点/ポリ/素材 | effects (BLINK/GLOW/PARTICLE) | プレビューPNG | SHA-256 |
|---|---|---:|---:|---:|---|---|---|---|
| API `itemCatalog` | 既定 `gemini-helium-medium` | 71,862 ms | 68,203 ms | 20,289 | 284 / 348 / 21 | 9 (5 / 1 / 3) | 384×384, **37,057 B** | `3a47f9b9…` |
| CLI `--item-catalog-file` + `effort:"high"` | `gemini-helium-high` | 139,861 ms | 139,375 ms | 45,719 | 411 / 401 / 24 | 17 (6 / 5 / 6) | 384×384, **49,463 B** | `cd3cfaf0…` |

- 両件とも Worker 応答 `previewSha256` と実PNGファイル SHA-256 が一致、alpha 255 不透明、65,536 bytes 以内。
- 両件とも `footprint={widthCells:2, depthCells:2}`、bounds は medium `x1..31 / y0..96 / z1..31`、high `x1..31 / y0..96 / z3..31` で高さ6セル（96単位）以内・2×2 footprint内に収まり「2×2×6」を満たす。
- カタログ8件すべてが素材の `itemId` に採用され、**カタログ外IDは0件**（`itemIdsAllInCatalog=true`）。
- 発光・エフェクト内訳:
  - **medium**: `star` emissive 255 ＋ 星GLOW(radius18)、LED 4色（赤/黄/青/緑）emissive 240＋各色BLINK（周期40、duty55%、位相0/10/20/30）、オーナメント8素材に `itemId`＋emissive 0〜180（`orn_gyro` は0）＋`orn_astral/orn_core` にBLINK（周期60、duty75%、位相15）、星上に `end_rod`/`glow`、ツリー中腹に `happy_villager` のパーティクル3種。プレゼント4色。
  - **high**: `star_gold` emissive 255 ＋ 星GLOW(radius22)＋内側GLOW(radius10)＋中腹/下部/側面GLOW 3件、LED 5色（赤/金/シアン/桃/緑）emissive 245＋各色BLINK（周期20、duty55%、位相0/4/8/12/16）、オーナメント8素材に `itemId`＋emissive 0〜200（`orn_gyro` は0）＋`orn_astral/orn_sing` にBLINK（周期40、duty75%、位相10）、`end_rod`/`glow`/`crit`/`happy_villager`/`flame` パーティクル6件（`glow` 2箇所）。プレゼント4色＋リボン2色。
- **目視確認（プレビュー画像）**: 両件とも段重ねの2×2×6ツリー、足元の色・サイズ違いのランダムプレゼント（リボン付き）、多色オーナメント、頂点の光る星＋淡黄色の放射ハロー、周囲のスパークル粒子、多色LEDの配置を確認。high は星・中腹・下部のグローがより強く、オーナメント/リボン/ギフトの色分けが増えている。BLINKは静止プレビュー tick=0 のため、OFF位相との画像差分は単体テストで担保（下記）。
- **証跡**: [summary.json](2026-12-19-B-268-effects-catalog/summary.json) / [item-catalog.json](2026-12-19-B-268-effects-catalog/item-catalog.json) / [api-medium-preview.png](2026-12-19-B-268-effects-catalog/api-medium-preview.png) / [api-medium-model.json](2026-12-19-B-268-effects-catalog/api-medium-model.json) / [cli-high-preview.png](2026-12-19-B-268-effects-catalog/cli-high-preview.png) / [cli-high-model.json](2026-12-19-B-268-effects-catalog/cli-high-model.json)。

### プレビューPNG予算の補強（実AI high 初回超過への対応）

- 初回の high 実行は生成自体は成功したが、詳細化したモデルのPNGが65,536Bを超え `PNG_SIZE_LIMIT_EXCEEDED`（413）となった。上限は維持したまま、以下を追加実装した：
  - `DeterministicPngCodec.encode`: 全画素不透明なら colour type 2 (RGB)、透明画素を含む場合のみ type 6 (RGBA) とし、PNGフィルタ候補（None/Sub/Up/Average/Paeth固定＋行ごとMSAD適応）のうち最小バイト数を決定論的に採用（ロスレス・透過RGBビット保持）。
  - `ModelPreviewRenderer.renderToPng`: 2×2 SSAA→最適化encodeで予算内なら従来と同一。超過時のみ①等倍SS=1再描画→②RGB下位ビット段階量子化の順で決定論的にフォールバックし、384×384・alpha255・65,536B以内へ収める。病理的入力のみ `PNG_SIZE_LIMIT_EXCEEDED`。`render`/`renderAtTick` の画素・既存 `encodeChecked` の「縮小しない」契約は不変。
- フィルタ/フォールバック検証: `DeterministicPngCodecTest` で不透明画像のcolour type 2・透明混在のtype 6往復・複数フィルタ候補を検証、`ModelPreviewRendererTest` でSS=2からSS=1フォールバック・段階量子化フォールバック・ブルーム遮蔽クリア・SS=1粒子/グロー半径・奇数周期BLINK duty境界と予算内収束を検証。最終JARでは実AI medium 37,057B / high 49,463B で成功。

## 3. 単体テスト・ビルド

- 実行: `:fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test :fugu-blockgen-worker:jar --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**。
- 内訳: contracts **192** / worker **176** / blocks **506** / core-api **181** ＝ **合計1,055件 PASS、failures 0 / errors 0**。skip 2件は `fugu-blocks` の `InitialEmptyEligibilityTest#manifestMissingOrSymlinkFails` / `gatewaySymlinkEntryFails`（この環境で symlink 作成不可のため `assumeTrue`、既知の環境依存）。
- 新規/更新テスト: `ModelItemHintTest`、`CustomModelAstTest`（effects全種・境界/超過・emissive/itemId・旧コンストラクタ互換）、`CustomBlockContractTest`、`ModelAstParserTest`、`WorkerItemCatalogTest`、`WorkerConfigTest`、`AgLocalChatClientPromptTest`（新スキーマ・カタログ・品質指針・長さ上限・カタログ名エスケープ）、`AgLocalChatClientRetryTest`（カタログ外itemId→`MODEL_AST_INVALID`→1回再試行）、`BlockGenWorkerServerTest`（itemCatalog受理/不正400）、`ModelPreviewRendererTest`（emissive輝度、BLINK ON/OFF・奇数周期境界、GLOW/PARTICLE差分、9種粒子、ブルーム遮蔽、SS1/量子化フォールバック、PNG往復、計28件）、`DeterministicPngCodecTest`（type2/type6・フィルタ候補・境界）、`ClientAndTokenServiceTest`（itemCatalog非空時のみ送信）。
- 詳細: [test-counts.txt](2026-12-19-B-268-effects-catalog/test-counts.txt) / [gradle-test.log](2026-12-19-B-268-effects-catalog/gradle-test.log)。

## 4. 独立パトロール（Read-Only・4体混成）

- 編成: Muse Ember 1.1 max ×3（契約 / Worker・Blocks / Renderer・Codec）＋ SubQ Savant 1.4 max ×1（横断・証跡）。
- 初回結果: **全4体 PASS（P0=0 / P1=0）**。
  - ① 契約: PASS（P0=0 / P1=0 / P2=0 / P3=0）。
  - ② Worker・Blocks: PASS（P0=0 / P1=0 / P2=0 / P3=3）。P3のうちカタログ名の `"`/`\` エスケープを修正（PromptTest追加）。残P3は契約最大カタログ時のプロンプト長（6,000字は目安）と起動時ローカルファイル読込のサイズ検査競合で、いずれも非ブロッキング。
  - ③ Renderer・Codec: PASS（P0=0 / P1=0 / P2=2 / P3=2）。P2の「ブルーム遮蔽後に非発光ポリゴンが勝った際のクリア漏れ」と「SS=1フォールバック時の粒子/グロー固定半径スケール」を修正し、遮蔽回帰・SS1半径・奇数周期duty境界テストを追加。P3の監査報告誤記を修正。
  - ④ 横断・証跡: PASS（P0=0 / P1=0 / P2=2 / P3=2）。P2の `test-counts.txt` JAR SHA転記ミス・監査報告のmediumオーナメントBLINK誤記を修正。P3の根拠なし圧縮率数値は削除し、skip内訳を証跡へ追記。
- 修正後再確認: ③ Renderer・Codec **PASS（P0=0 / P1=0 / P2=0 / P3=1）** — 前回P2 2件の解消と最終JAR・PNG・モデルJSON・数値の一致を確認。残P3はテストでの使用フィルタ全種明示assertのみ（実装・往復テストは正常）。④ 横断・証跡 **PASS（P0=0 / P1=0 / P2=0 / P3=1）** — 前回P2 2件とP3 2件の解消、JAR SHA・PNGバイト数/SHA・effects内訳・bounds・カタログ整合・保護ルールを確認。残P3のパーティクル位置表現（`happy_villager` は中腹）は本報告で修正済み。
- 残P3（非ブロッキング）: フィルタ全種の明示assert（コード正常）、契約最大カタログ時のプロンプト長（6,000字は目安）、起動時ローカルファイル読込のサイズ検査競合。
- 総括: **Batch B-268 独立パトロール: PASS（P0=0 / P1=0）**。

## 5. 限界・次バッチへの引き継ぎ

- 本バッチはユーザー確認済みどおり「モデル契約・生成・編集・プレビュー・保存JSON」まで。Minecraft内での実際の点滅、発光、グロー、パーティクル、サーバー限定アイテム外観での描画は Companion/サーバー実行系が `effects`・`material.emissive`・`material.itemId` を解釈する次バッチで実装する。
- プレビューは静止画（tick=0）。点滅差は `renderAtTick` の単体テストで検証しており、UIでの時間アニメーション再生は未実装。
- プレイヤー向けUI/コマンド/DB/wireから `itemCatalog`・effectsを編集・選択する導線、およびサーバー登録・DB/wire移行は未実施。
- 実AI検証は同一プロンプトの経路別 n=1 比較であり、統計的優劣評価ではない。main統合・pushは別途。
