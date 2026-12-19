# B-268d 監査報告: BlockGen 高精細生成・時間予算拡大・プレビューSSAO

- **実施日**: 2026-12-19
- **ブランチ**: `feat/b268d-blockgen-hidef`（`feat/b268b-blockgen-quality` commit `afdf69d2` から分岐。B-268cの未コミット改善を統合）
- **使用Worker**: 隔離 Gradle ビルド `FuguBlockGenWorker-0.1.0-S9.jar`（**410,537 bytes** / SHA-256 `a69b2e698a38b6091bbf159483ab6ce25b03a7ac43b9480e0828455b6ad9e8c5`）
- **対象プロンプト**: 「3x3x6のクリスマスツリー…（光る星とエフェクト、多色チカチカLED、サーバー限定アイテムのオーナメント、ランダムサイズのプレゼント）」、`resolution=R16`、`fugu_raid` 実在カタログ8件、ローカルAIブリッジ（各試行のブリッジ実測 `actual_model` と整合）、隔離Worker（secretは証跡に不含）。

## 1. ユーザー承認済み仕様変更（2026-12-19）

- 複雑形状のポリゴン目安: 150〜400 → **300〜700**（上限2048・頂点1024は不変）。
- エフォート別タイムアウト（AI合計 / 推論 / 全体 / 依頼期限、ms）:

| effort | 旧 | 新 |
|---|---|---|
| low | 60,000 / 70,000 / 90,000 / 100,000 | 据え置き |
| medium | 90,000 / 100,000 / 120,000 / 130,000 | **120,000 / 130,000 / 150,000 / 160,000** |
| high | 180,000 / 190,000 / 210,000 / 220,000 | **240,000 / 250,000 / 270,000 / 280,000** |
| xhigh | 240,000 / 250,000 / 270,000 / 280,000 | **300,000 / 310,000 / 330,000 / 340,000** |

- Worker HTTPクライアント上限: 300,000 → **360,000 ms**。`CustomBlockContract`: `WORKER_INFERENCE_TIMEOUT_MS=310_000`、`WORKER_TOTAL_DEADLINE_MS=330_000`、`WORKER_CLIENT_HTTP_TIMEOUT_MS=360_000`。契約上限・既定effort medium・API/CLI・カタログ仕様は不変。詳細: [timeout-profiles.txt](2026-12-19-B-268d-blockgen-hidef/timeout-profiles.txt)。

## 2. 実装内容

### 2.1 契約・タイムアウト
- `BlockGenEffort` の medium/high/xhigh を上表へ更新（low不変）。`CustomBlockContract` の3エンベロープ更新。
- Blocks側（`JdkHttpTransportPort`/`WorkerLoopbackClient`/`WorkerGenerationDispatchPort`/Plugin HTTP timeout）は定数参照のため自動追随。関連テスト8ファイルの期待値を新値へ更新（`BlockGenEffortTest`, `CustomBlockContractTest`, `BlockGenCoordinatorTest`, `AgLocalChatClientRetryTest`, `WorkerConfigTest`, `BlockGenWorkerServerTest`, `ClientAndTokenServiceTest`, `Fix3PluginPortsTest`）。

### 2.2 プロンプト高精細化＋B-268c統合（`AgLocalChatClient`）
- 複雑形状 **総ポリ300〜700**（上限2048）、ツリーは **5〜6段×12〜16分割**＋各段縁に **12〜16片**の垂れ下がる三角形枝房、葉面に素材ごと **12〜20個**の小さなPIXEL/RECT葉斑（同系緑、大面積NOISE/CHECKER禁止）。
- オーナメント **10〜12個**・直径4〜6units・**16〜24ポリ**・外側シルエット・カタログ色を約20〜30%明るく＋emissive110〜170・浮かせない。LEDは1本の螺旋に18〜24個（5色交互、細い暗緑/金色ワイヤ任意、太い黒ケーブル禁止）。星は厚みのある3D五芒星（明るい金 `#FFD43B`〜`#FFE066`、emissive255、主GLOW rad14-22＋内側8-10）。ギフト4〜6個（サイズ8〜12、正面/左右、彩度高いHexパレット、リボン十字＋蝶結び）。雪は任意で上段縁に少数。葉パレット `#1E6B3A/#2F8F4E/#49A864`、雪 `#F2F6FA`。
- プロンプト長: generate **3,463字** / edit **3,458字**（32件カタログ込み 5,621 / 5,597字、[prompt-lengths.txt](2026-12-19-B-268d-blockgen-hidef/prompt-lengths.txt)）。寸法厳守（3x3x6等→高さ≤96・中央配置）維持。

### 2.3 プレビュー描画強化（`ModelPreviewRenderer`）
- **B-268c統合**: 共有頂点法線のクリース角付きスムーズシェーディング（45°、面積重み、透視補正補間）、`packOpaqueRgb` 色相保持、`BLOOM_STRENGTH 0.32`。
- **SSAO追加**: SS解像度Zバッファを用い、ジオメトリ画素のみに固定8方向×2リング（SS=2で半径6px/16px、SS=1では半分）の遮蔽を計算。局所平面外挿バイアス（中心深度0.4%）・飽和レンジ（3%）で誤遮蔽を抑制し、`SSAO_STRENGTH=0.38`（最深0.62、直線接触辺≈0.86）。ブルーム/GLOW/PARTICLE前に適用し、背景・接地影（z=∞）は不変、α255維持、固定順で決定論的。
- **接地影**: 既存エリプスにソフトコア `0.42f+0.10f²(1-f)` を追加（上限0.42不変）。背景グラデーション `#D6DBDF→#AEB6BC` は不変。
- `packOpaqueRgb`、スムーズシェーディング、BLINK位相、遮蔽ブルームクリア、SS/量子化フォールバック、PNG65,536B予算、`render`/`renderAtTick` API維持。

## 3. 実AI検証結果（最終JAR・各1回・再試行なし・カタログ8件すべて採用）

| 経路 / effort | 実モデル | Worker / bridge / tokens | 頂点/ポリ/素材 | 葉ポリ / LED / オーナメント | bounds | PNG |
|---|---|---|---:|---|---|---|
| APIカタログ / 既定medium | `gemini-helium-medium` | 111,478 ms / 110,921 ms / 34,885 | 574 / 518 / 27 | 216 / 20（5色） / 160（8素材） | x2..46, y0..96, z3..46 | **45,770 B** `02be0cce…` |
| CLIカタログ / high | `gemini-helium-high` | 200,759 ms / 200,250 ms / 62,023 | 657 / 661 / 28 | 348 / 20（5色） / 160（8素材） | x3..45, y0..96, z3..45 | **46,245 B** `6df9727c…` |
| CLIカタログ / xhigh | `gemini-helium-xhigh` | 273,968 ms / 273,296 ms / 82,990 | 729 / 687 / 28 | 352 / 20（5色） / 176（8素材） | x1..48, y0..95, z1..48 | **51,986 B** `5c46d2a0…` |

- 全件 `httpStatus=200 / status=SUCCEEDED`、ブリッジ呼び出し1回・再試行0、`model==actual_model`、Worker応答 `previewSha256` と実PNG SHA-256 一致、384×384・alpha255・65,536B以内。
- 全件 `footprint=3×3`・高さ≤96units。カタログ8件すべて `itemId` に採用、カタログ外0件。effects 9（BLINK5/GLOW2/PARTICLE2）、星GLOW rad18〜20＋内側rad9、LED 5色BLINK、粒子2種（星上）。
- **葉テクスチャ**: 全件とも葉3素材は `GRADIENT`＋PIXEL/RECTのみで `NOISE`/`CHECKER` 0件。改善前B-268c r3（[before-api-medium-model.json](2026-12-19-B-268d-blockgen-hidef/before-api-medium-model.json) 葉72、[before-cli-high-model.json](2026-12-19-B-268d-blockgen-hidef/before-cli-high-model.json) 葉96、いずれも全276/337ポリ）から、medium 216 / high 348 / xhigh 352 へ葉ポリゴンが大幅増。highは `wire_gold`、xhighは `led_wire` を採用。
- **目視確認（[comparison-sheet.png](2026-12-19-B-268d-blockgen-hidef/comparison-sheet.png)）**:
  - medium: 改善前は細い段の少ないツリー＋散らばる飾りだったが、改善後は枝房と葉斑のある重厚なツリー、複数色の丸みあるオーナメント、明るい星、リボン付きギフト群。ギフトが左側に寄る点は残る。
  - high: 改善前より葉の層が厚く、金色ワイヤに沿った多色LED、複数のカタログオーナメント、リボン付きギフト、金色の3D星＋ハロー。SSAOで段の重なりや接地部に陰影。全3件で最もバランスが良い。
  - xhigh: highより葉・オーナメントがさらに多い（687ポリ）が、所要274秒でhigh比+73秒。視覚差は限定的で、時間対効果はhighが優位。
- 証跡: [summary.json](2026-12-19-B-268d-blockgen-hidef/summary.json) / [xhigh-summary.json](2026-12-19-B-268d-blockgen-hidef/xhigh-summary.json)（検証スクリプト共通タグのため `tag:"cli-high"`、`requestedEffort:"xhigh"` で識別） / 各 `*-preview.png`・`*-model.json` / 改善前 `before-*`。secretは一時ファイルを使用後に削除し、証跡に不含。

## 4. 単体テスト・ビルド

- `:fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test :fugu-blockgen-worker:jar --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**。
- 内訳: contracts **192** / worker **185** / blocks **506**（既知symlink skip2）/ core-api **181** ＝ **合計1,064件 PASS、failures 0 / errors 0**。
- 追加・更新テスト: タイムアウト新値（contracts/worker/blocks 8ファイル）、プロンプト高精細指針と長さ上限（`AgLocalChatClientPromptTest`）、スムーズシェーディング3件＋SSAO 3件（`ModelPreviewRendererTest` 37件）。既存閾値変更なし（プロンプト長上限のみ実測に合わせ generate 3,300→3,500字、edit 3,600→3,500字）。
- 詳細: [test-counts.txt](2026-12-19-B-268d-blockgen-hidef/test-counts.txt) / [gradle-test.log](2026-12-19-B-268d-blockgen-hidef/gradle-test.log)。

## 5. 独立パトロール（Read-Only・4体混成）

- 編成: Muse Ember 1.1 max ×3（契約・タイムアウト / Prompt / Renderer・SSAO）＋ SubQ Savant 1.4 max ×1（証跡・セキュリティ）。
- 初回結果: **全4体 PASS（P0=0 / P1=0）**。
  - ① 契約・タイムアウト: PASS（P0=0 / P1=0 / P2=0 / P3=0）。承認値と本体・8テスト・定数追随・旧値残存なしを確認。
  - ② Prompt: PASS（P0=0 / P1=0 / P2=0 / P3=2）。新数値・配色・長さ・スキーマ・カタログ回帰を確認。P3はeditプロンプトの3×3時中心表記（`x=16,z=16`の無修飾）と、圧縮で落ちたBLINK一意性/GLOW色範囲の明記（契約側検証で担保）。
  - ③ Renderer・SSAO: PASS（P0=0 / P1=0 / P2=0 / P3=3）。法線計算・透視補正・SSAO数式/バイアス/適用順/背景不変・接地影上限・37テストを確認。P3は高多価頂点の継ぎ目テスト、負の隣接深度ガード、SS=1半径/接地影式の直接検証（本番経路では到達不能または仕様どおり）。
  - ④ 証跡・セキュリティ: PASS（P0=0 / P1=0 / P2=1 / P3=5）。JAR/PNG/モデル/テスト数/承認範囲/秘密非混入/保護パス不変を確認。P2はパトロール実行時点の「計画CLOSED/PASS」と本節PENDING・未コミットの一時的併存（本節確定とcommitで解消）。P3はプロンプト長上限の旧値表記、改善前葉ポリ数の出典、xhigh summaryのタグ、secret削除/bridge表記、`CustomBlockContract` javadocの旧「B-267」表記。
- **修正対応**: 改善前葉ポリ数を実証跡（before model JSON: medium72 / high96）へ訂正、プロンプト長上限の変更（generate 3,300→3,500、edit 3,600→3,500）を明記、xhigh summaryのタグを注記、§5を確定。コード変更なし（P3のedit中心表記・軽微コメントは非ブロッキング残として記録）。
- **修正後再確認**: ④証跡・セキュリティによる文書修正の再確認は **PASS（P0=0/P1=0/P2=0）**。

## 6. 残留・次への引き継ぎ

- **時間余裕**: medium 111.5秒/120秒（余裕8.5秒）、high 200.8秒/240秒（余裕39秒）、xhigh 274.0秒/300秒（余裕26秒）。複雑プロンプトでは依然予算際になり得るため、実運用では失敗時の再依頼/エフォート選択が重要。
- **推奨運用**: 3×3×6のクリスマスツリーでは **high（約200秒）** が品質・時間のバランス最良。xhighは約274秒で微増。mediumは約111秒で軽量版として実用。
- プレビューはSSAO/スムーズ陰影で立体感が向上したが、低ポリのスタイライズド表現であり写実的レンダリングではない。実ゲーム内描画・Companion実行・UI/DB/wireは次バッチ。main統合・push未実施。
