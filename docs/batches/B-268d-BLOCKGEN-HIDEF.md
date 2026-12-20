# B-268d: BlockGen 高精細生成・時間予算拡大・プレビューSSAO

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・単体1,064件 PASS（symlink skip 2）・実AI medium/high/xhigh SUCCEEDED（新予算内）・独立パトロール4体 PASS P0=0/P1=0）
- **前提**: [B-268b](B-268b-BLOCKGEN-QUALITY.md) CLOSED、[B-268c](B-268c-BLOCKGEN-RENDER-DETAIL.md) の未コミット改善（スムーズシェーディング・樹木ディテール指針・配色）を本バッチへ統合。ユーザー承認（2026-12-19）: **案1（高精細化＋時間予算拡大）と案3（プレビュー描画強化）を実施**。
- **作業ブランチ**: `feat/b268d-blockgen-hidef`（`feat/b268b-blockgen-quality` commit `afdf69d2` から分岐、B-268c作業を引き継ぎ）

## 1. ユーザー承認済み仕様変更（2026-12-19）

- **複雑形状のポリゴン目安**: 150〜400 → **300〜700**（契約上限 2048ポリ/1024頂点は不変）。葉（樹冠）を中心に枝段・枝房・装飾・葉斑を増やし、余力を活用する。
- **エフォート別タイムアウト増**（AI合計 / 推論 / 全体 / 依頼期限、ミリ秒）:

| effort | 旧 | 新 |
|---|---|---|
| low | 60,000 / 70,000 / 90,000 / 100,000 | **据え置き** |
| medium | 90,000 / 100,000 / 120,000 / 130,000 | **120,000 / 130,000 / 150,000 / 160,000** |
| high | 180,000 / 190,000 / 210,000 / 220,000 | **240,000 / 250,000 / 270,000 / 280,000** |
| xhigh | 240,000 / 250,000 / 270,000 / 280,000 | **300,000 / 310,000 / 330,000 / 340,000** |

- **Worker HTTPクライアント上限**: 300,000 → **360,000 ms**（xhigh依頼期限340秒＋余裕20秒）。`CustomBlockContract` エンベロープ: `WORKER_INFERENCE_TIMEOUT_MS=310_000`、`WORKER_TOTAL_DEADLINE_MS=330_000`、`WORKER_CLIENT_HTTP_TIMEOUT_MS=360_000`。
- 契約上限（ポリゴン2048/頂点1024/素材32/effects64/カタログ32/PNG65,536B）、既定effort=medium、API/CLI仕様、カタログ仕様は不変。

## 2. 実装内容

### 2.1 契約・タイムアウト（`fugu-contracts` / 参照テスト）
- `BlockGenEffort` の medium/high/xhigh の4値を上表へ更新（low不変）。
- `CustomBlockContract` の3エンベロープ値を更新（`WORKER_INFERENCE_TIMEOUT_MS=310_000L`, `WORKER_TOTAL_DEADLINE_MS=330_000L`, `WORKER_CLIENT_HTTP_TIMEOUT_MS=360_000L`）。
- 関連テスト・既定値検証（`BlockGenEffortTest`, `CustomBlockContractTest`, `BlockGenCoordinatorTest`, `AgLocalChatClientRetryTest`, `WorkerConfigTest`, `BlockGenWorkerServerTest`, `ClientAndTokenServiceTest` 等）を新値へ更新。Blocksの `WorkerGenerationDispatchPort` / `JdkHttpTransportPort` / Plugin HTTP timeout は定数参照のため自動追随（テストで確認）。

### 2.2 プロンプト高精細化（`AgLocalChatClient`）
- 複雑形状: **総ポリ目標 300〜700**（上限2048）。ツリーは主構造（葉）に十分なポリゴンを割り当てる:
  - 5〜6段の円錐台/多角錐（各段12〜16分割、下段ほど広い）＋各段の縁に12〜16片の垂れ下がる三角形枝房（緑2〜3色交互）。
  - 葉面: 素材ごとに12〜20個の小さな `PIXEL`/`RECT` 葉斑（同系緑の控えめな明暗）。大面積のNOISE/CHECKER禁止は維持。
  - オーナメント: 10〜12個、直径4〜6units、16〜24ポリの丸みある多面体/球、外側シルエット、高さをずらす、カタログ色を約20〜30%明るく＋emissive 110〜170、浮かせない（≤2units接する）。
  - LED: 1本の螺旋に沿って18〜24個の発光四角（5色交互、各3〜5）、細い暗緑/金色ワイヤ任意（太い黒ケーブル禁止）。小箱量産禁止・総~60ポリ上限。
  - 星: 厚みのある3D五芒星（表裏＋側面）、明るい金 `#FFD43B`〜`#FFE066`、emissive255、GLOW主1個(rad14-22)＋内側8-10まで。中腹等の追加GLOW禁止。
  - ギフト: 4〜6個、サイズ8〜12units、正面/左右から見える位置、彩度高い配色、リボン十字＋蝶結び（斜め四角2〜4）。雪は任意で上段縁に少数。
  - 配色: 葉 dark/mid/light `#1E6B3A/#2F8F4E/#49A864`、雪 `#F2F6FA`、ギフト `#C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678`、リボン金/白/赤。
- 寸法厳守（例 `3x3x6`/`2x2x6` → 高さ≤96units、中央配置）、軽量化の原則（冗長表現を避ける）は維持。プロンプト長はカタログなし≤3,900字・32件込み≤6,000字を目安に調整（テスト上限は実測に合わせ根拠コメント付きで更新）。editプロンプトも同趣旨の簡潔版。
- プロンプト長・指示量が生成時間を増やすため、実AI検証で新予算（medium 120s/high 240s/xhigh 300s）内に収まることを確認する。

### 2.3 プレビュー描画強化（`ModelPreviewRenderer`）
- **SSAO（スクリーンスペース・アンビエントオクルージョン）**:
  - 既存のSS解像度Zバッファを利用し、ジオメトリ画素（z有限）のみを対象に固定パターンの近傍サンプル（8〜12方向、半径はSS pxで固定）から遮蔽量を算出。近傍が有意に手前（近い）場合に重み付きで減衰し、RGBへ乗算（例 `ao=1-strength*occ`、控えめな強さ。
  - 背景・接地影（z=∞）には適用しない。α255維持。ブルーム合成前に適用し、発光バッファは従来どおり。固定サンプル・固定順で決定論的、O(画素×サンプル数)で軽量。
- **接地影/立体感の小幅強化**: 既存の接地影エリプスにソフトなコア（中心ほど濃い）を加える等、背景の `#D6DBDF→#AEB6BC` グラデーションは変えずに立体感を補強（既存テスト回帰に注意）。
- 既存のスムーズシェーディング（B-268c）、色相保持 `packOpaqueRgb`、`BLOOM_STRENGTH 0.32`、BLINK/GLOW/PARTICLE、遮蔽ブルームクリア、SS/量子化フォールバック、PNG予算、`render`/`renderAtTick` APIは維持。
- テスト追加: SSAOが接触/凹部で背景以外を暗くし、孤立面や背景を変えないこと、決定論・alpha255・PNG予算、既存全テスト回帰（閾値変更は根拠がある場合のみ最小限）。

## 3. 検証・完了条件

1. 単体テスト: `:fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test`（`--rerun-tasks --no-daemon`）PASS、worker JAR成功。
2. 実AI隔離検証（最終JAR・**3×3×6** ツリープロンプト・カタログ8件・secret削除・更新済みブリッジ）:
   - APIカタログ/既定medium（予算120s）と CLIカタログ/high（予算240s）がSUCCEEDED。可能なら xhigh（予算300s）も1回確認。
   - 形状: 総ポリゴン300〜700帯（実測518/661/687）、葉ポリゴンがB-268c r3（72/96）から216/348/352へ大幅増、寸法≤96、葉NOISE/CHECKER0、カタログ8件採用。
   - プレビュー目視で立体感（SSAO）、形状・装飾・配色・LED螺旋・ギフト・星がB-268cより向上。
3. 独立パトロール（Muse Ember max×3＋SubQ Savant max×1、Read-Only）で P0=0/P1=0、修正後再確認。
4. 監査報告 `docs/audits/2026-12-19-B-268d-blockgen-hidef.md`、証跡 `docs/audits/2026-12-19-B-268d-blockgen-hidef/`（Before/After比較含む）、計画書CLOSED化、`feat/b268d-blockgen-hidef` に commit（未マージ）。

## 4. レーン分割

1. **Lane T（契約・タイムアウト）**: `BlockGenEffort`, `CustomBlockContract` と関連テスト（contracts/worker/blocks）。
2. **Lane P3（プロンプト高精細化）**: `AgLocalChatClient.java`, `AgLocalChatClientPromptTest.java`。
3. **Lane R3（Renderer SSAO）**: `ModelPreviewRenderer.java`, `ModelPreviewRendererTest.java`。
4. **指揮官**: 統合テスト・実AI検証・目視・証跡/監査・パトロール・CLOSED・commit。

## 5. 結果（2026-12-19 完了・PASS）

- **契約・タイムアウト**: `BlockGenEffort` medium 120/130/150/160秒、high 240/250/270/280秒、xhigh 300/310/330/340秒、low据え置き。`CustomBlockContract` 310k/330k/360k。関連テスト8ファイル更新、Blocksは定数参照で自動追随。
- **プロンプト**: 複雑形状300〜700ポリ、5〜6段×12〜16分割、枝房12〜16片、葉斑12〜20個、オーナメント10〜12個×16〜24ポリ/emissive110〜170、LED螺旋18〜24個、3D星、蝶結び付きギフト、明るい配色。長さ generate 3,463字 / edit 3,458字（32件込み5,621/5,597字）。
- **Renderer**: B-268cのスムーズシェーディング・色相保持・ブルーム0.32を統合し、SSAO（8方向×2リング、strength0.38、局所平面バイアス）と接地影ソフトコアを追加。背景・契約・決定論・予算不変。
- **単体テスト**: 合計 **1,064件 PASS**（contracts192 / worker185 / blocks506 skip2 / core-api181、failures0/errors0）。Worker JAR **410,537 bytes**（SHA-256 `a69b2e69…`）。
- **実AI（最終JAR・3×3×6・カタログ8件・各1回）**:
  - API/既定medium: **SUCCEEDED** 111,478ms（bridge 110,921ms / 34,885 tokens）、574頂点/518ポリ/27素材、葉216ポリ、bounds y0..96、effects9、PNG 45,770B。
  - CLI/high: **SUCCEEDED** 200,759ms（200,250ms / 62,023 tokens）、657/661/28、葉348ポリ、bounds y0..96、effects9、PNG 46,245B（金ワイヤLED）。
  - CLI/xhigh: **SUCCEEDED** 273,968ms（273,296ms / 82,990 tokens）、729/687/28、葉352ポリ、bounds y0..95、effects9、PNG 51,986B。
  - 全件カタログ8件採用・カタログ外0件、葉NOISE/CHECKER0、アルファ255・65,536B以内。プレビュー目視で枝房・葉斑・オーナメント・LED・ギフト・SSAO陰影が向上。品質/時間バランスは **high推奨**。
- **独立パトロール4体（Muse Ember max×3＋SubQ Savant max×1、Read-Only）**: **PASS（P0=0/P1=0）**、詳細・修正・再確認は [監査報告](../audits/2026-12-19-B-268d-blockgen-hidef.md)。
- **残り・次バッチ**: medium余裕8.5秒・xhigh余裕26秒のため予算際の可能性は残る。実ゲーム内描画/Companion/UI/DB/wireは次バッチ。main統合・push未実施。
