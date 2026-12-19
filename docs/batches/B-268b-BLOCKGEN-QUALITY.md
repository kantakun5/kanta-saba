# B-268b: BlockGen 複雑モデル生成・プレビュー品質改善

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・単体1,058件 PASS（symlink skip 2）・実AI API medium＋CLI high SUCCEEDED・独立パトロール4体 PASS P0=0/P1=0（文書P2修正・再確認済み））
- **前提**: [B-268](B-268-MODEL-EFFECTS-CATALOG.md) CLOSED（発光・BLINK/GLOW/PARTICLE・カタログ・PNG予算補強）。実AI再テスト（同一ツリープロンプト）の品質所見を受けた改善バッチ。契約・API・上限・既定effort（medium）・タイムアウトは変更しない。
- **作業ブランチ**: `feat/b268b-blockgen-quality`（`feat/b268-model-effects-catalog` commit `4f6890f0` から分岐、worktree 同一）

## 1. 品質診断（実AI再テスト 2026-12-19・同一プロンプト/カタログ8件）

証跡: `%LOCALAPPDATA%\Temp\opencode\b268-generation-recheck\`（medium: 322頂点/358ポリ/23素材、high: 419頂点/537ポリ/26素材）。

| 項目 | medium | high | 問題 |
|---|---:|---:|---|
| 全体ポリゴン | 358 | 537 | — |
| **葉（foliage）ポリゴン** | **80** | **192** | mediumは葉80（foliage_d60+foliage_l20）で細長く、LED/装飾にポリゴンを消費 |
| LEDポリゴン | 128 | 144 | LEDが多数の小箱でポリゴン予算を圧迫 |
| 葉のテクスチャ | FILL+CHECKER+NOISE | GRADIENT+NOISE+PIXEL(+RECT) | R16の高コントラストノイズで迷彩状にチラつく |
| 高さ | y0..104（6.5セル） | y0..96（6セル） | mediumが「2x2x6」を8単位超過（契約上限8セル内なので成功扱い） |
| GLOW/発光 | 星GLOW 1 | 星GLOW 2＋中腹等GLOW 4 | 高密度LED＋GLOW多重＋加算クランプで中央・星が白飛び |

根本原因:
1. プロンプトの形状指針が「complex 150-400 polygons, layered tiers…」と抽象的で、**葉・LED・装飾・ギフトへのポリゴン配分**、**要求寸法の厳守**、**大面積へのNOISE/CHECKER禁止**、**GLOW過多の抑制**を指示できていない。
2. プレビューの加算合成がチャネル独立クランプのため、明るい黄色/赤/緑が白へ飽和し、星・LEDの色形が失われる。ブルーム強度0.50も高密度発光で過剰。

## 2. 改善方針（ユーザー確認済みの契約・上限は不変）

### 2.1 生成プロンプト改善（`AgLocalChatClient` generate/edit）
- **寸法厳守**: プロンプトの寸法指定（例: `2x2x6`）から footprint と高さ上限（6セル=96単位）を読み、x/z は footprint いっぱい（0..32）、y は上限以内に収める。モデル中心を footprint 中央（例 x=16,z=16）に置く。
- **構造品質**:
  - 複雑形状は既存目安（総ポリ150〜400、上限2048）を維持。ツリーは4〜5段の重なり合う円錐台/多角錐（各段8〜12分割、下段ほど広い）でボリュームを出し、細長い単一スパイクを避ける（実AIタイムアウト対策で「主構造最低150ポリ」「5〜6段×8〜16分割」から軽量化）。
  - LEDは「薄い帯・紐」に沿った少数の小さな四角形（色ごとに数枚〜十数枚）で螺旋配置し、色数を活かす。LEDだけで大量の箱を作らない。
  - オーナメントは直径2〜4単位程度で葉の外側にはっきり見えるよう配置。カタログの代表色に一致させ、emissive 60〜140 程度を目安に発光。埋もれさせない。
  - ギフトは足元に4〜6個、サイズ・色を変え、リボン/帯を付け、互いに重なりすぎない。
- **テクスチャ/マテリアル**:
  - 葉など大面積には `NOISE`/`CHECKER` を使わず、`FILL` または穏やかな `GRADIENT` を基本に、少数の `PIXEL`/`RECT` アクセント。高コントラストのノイズでチラつかせない。
  - 素材数は葉2〜3色＋装飾/ギフト/LEDで構成し、過度な分割を避ける。
- **光・エフェクト節度**:
  - 星: emissive 255＋GLOWは主1個（radius 14〜22）＋必要なら内側1個（radius 8〜10）まで。中腹・全体に大きなGLOWを重ねない。
  - オーナメント/樹全体の過度なemissive（200超）を避け、LEDはblinkで変化を付ける。パーティクルは星周辺を中心に控えめ（count/spread過多にしない）。
- **編集プロンプト**も同趣旨の簡潔版を反映。
- プロンプト長は旧テスト上限（カタログなし≤3,600字、32件込み≤6,000字）を上限に圧縮。最終実測はカタログなし3,277字（generate）／32件込み5,435字、テスト上限はgenerate 3,300字・edit 6,000字系で維持（プロンプト長はユーザー向け契約上限ではない）。

### 2.2 プレビュー描画改善（`ModelPreviewRenderer`）
- **色相保持の明部処理**: ブルーム加算・GLOW/パーティクル加算・emissiveシェーディングで、いずれかのチャネルが255を超える場合は最大チャネル基準でRGBを比例縮小（またはソフトニー）し、黄色→白・緑→白の色抜けを防ぐ。α=255は維持。
- **ブルーム調整**: `BLOOM_STRENGTH` を下げ（0.50→目安0.30〜0.35）、星の形とLED色が残るようにする。半径/パスの基本構成は維持し、決定論・384×384・PNG予算を維持。
- 既存の `render`/`renderAtTick` の契約・BLINK位相・遮蔽クリア・量子化フォールバックは不変。必要に応じて既存テストの閾値を根拠付きで調整。色抜け防止・過曝抑制の回帰テストを追加。

### 2.3 対象外
- 契約値・上限（ポリゴン2048/素材32/effects64/PNG65,536B等）、API/CLI仕様、既定effort medium、タイムアウトは不変。
- 実ゲーム内実行、Companion描画、UI/DB/wireは引き続き次バッチ。

## 3. 検証・完了条件

1. 単体テスト: `:fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test`（`--rerun-tasks --no-daemon`）PASS、worker JAR 成功。
2. 実AI隔離検証（最終JAR・同一ツリープロンプト・カタログ8件・secret削除・更新済みブリッジ）:
   - APIカタログ/既定medium と CLIカタログ/high を実行し、両件SUCCEEDED。
   - 改善確認: 高さ≤96（寸法厳守）、葉のNOISE/CHECKER 0件、星・LED・オーナメントが色を保ち白飛びしない、プレビュー目視で形状・彩度・視認性が前回より向上、両件が各effortの時間予算内でSUCCEEDED。
   - 必要ならプロンプトを再調整して再実行（過度な反復はせず最大2〜3巡）。
3. 独立パトロール（Muse Ember max×3＋SubQ Savant max×1、Read-Only）で P0=0/P1=0。
4. 監査報告 `docs/audits/2026-12-19-B-268b-blockgen-quality.md`、証跡 `docs/audits/2026-12-19-B-268b-blockgen-quality/`（比較用に前回画像は再生成・保存）、計画書 CLOSED化、`feat/b268b-blockgen-quality` に commit（未マージ）。

## 4. レーン分割

1. **Lane P（Prompt）**: `fugu-blockgen-worker/src/main/java/dev/fugu/blockgen/worker/AgLocalChatClient.java`、`AgLocalChatClientPromptTest.java`。
2. **Lane R（Renderer）**: `ModelPreviewRenderer.java`、`ModelPreviewRendererTest.java`。
3. **指揮官**: 統合テスト・実AI再検証・目視・証跡/監査・パトロール・CLOSED・commit。

## 5. 結果（2026-12-19 完了・PASS）

- **プロンプト**: generate/editに寸法厳守、4〜5段×8〜12分割の円錐台、LED帯、オーナメント外側/径/emissive、大面積NOISE/CHECKER禁止、星GLOW節度、粒子控えめを追加。初版（主構造最低150ポリ）は実AIがmedium 90,025ms/high 180,028msでTIMEOUTしたため撤廃・軽量化し、最終プロンプト長はカタログなし3,277字（32件込み5,435字）。
- **Renderer**: `packOpaqueRgb` 色相保持パックを3経路（シェーディング/ブルーム/GLOW・粒子）へ適用、`BLOOM_STRENGTH` 0.50→0.32。契約・決定論・フォールバック・BLINK/遮蔽は不変。
- **単体テスト**: 4モジュール合計 **1,058件 PASS**（contracts192 / worker179 / blocks506（symlink skip2）/ core-api181、failures 0 / errors 0）。Worker JAR **406,315 bytes**（SHA-256 `452ce64b…`）。
- **実AI（最終JAR・同一ツリープロンプト・カタログ8件）**:
  - APIカタログ/既定medium → **SUCCEEDED** 82,159ms（bridge 78,516ms / 24,962 tokens）、2×2・高さ95、361頂点/301ポリ/25素材、effects 8、カタログ8件採用、PNG 25,714B。
  - CLIカタログ/high → **SUCCEEDED** 161,531ms（bridge 161,125ms / 55,312 tokens）、2×2・高さ96、499/382/28、effects 9、カタログ8件採用、PNG 29,045B。
  - 両件とも葉はGRADIENT+PIXELのみ（NOISE/CHECKER 0）、星は金色の形を保持、プレビュー目視で改善前より明瞭。改善前→後でmedium高さ104→95、葉80→80、high葉192→55。証跡: [監査報告](../audits/2026-12-19-B-268b-blockgen-quality.md) / [comparison-sheet.png](../audits/2026-12-19-B-268b-blockgen-quality/comparison-sheet.png)。
- **独立パトロール4体（Muse Ember max×3＋SubQ Savant max×1、Read-Only）**: **全4体 PASS（P0=0/P1=0）**。文書P2（改善前葉ポリ数、タイムアウトbridge証跡、テクスチャ表記、プロンプト長証跡）を修正し、証跡を補完。再確認結果は監査報告§5に記載。
- **残り・次バッチ**: medium 78.5秒/90秒・high 161.1秒/180秒で予算際のため、複雑形状の更なる高精細化や安定余裕には時間予算・既定effortの仕様判断が必要。実ゲーム内描画/Companion/UI/DB/wireは次バッチ。main統合・push未実施。
