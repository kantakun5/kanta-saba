# B-268b 監査報告: BlockGen 複雑モデル生成・プレビュー品質改善

- **実施日**: 2026-12-19
- **ブランチ**: `feat/b268b-blockgen-quality`（`feat/b268-model-effects-catalog` commit `4f6890f0` から分岐）
- **使用Worker**: 隔離 Gradle ビルド `FuguBlockGenWorker-0.1.0-S9.jar`（**406,315 bytes** / SHA-256 `452ce64b6969dc58ec73e52e1f5059cda2dd72e50c2da947f96f6ed6fab3e22a`）
- **変更範囲**: `fugu-blockgen-worker` のプロンプト（`AgLocalChatClient`）とプレビュー描画（`ModelPreviewRenderer`）＋テスト、ドキュメントのみ。契約・API・上限（ポリゴン2048/素材32/effects64/PNG65,536B）・既定effort（medium）・タイムアウトは不変。
- **対象プロンプト**: B-268と同じ「2x2x6のクリスマスツリー…（光る星とエフェクト、多色チカチカLED、サーバー限定アイテムのオーナメント、ランダムサイズのプレゼント）」、`resolution=R16`、`fugu_raid` 実在カタログ8件。

## 1. 品質診断（改善前 = B-268 再テスト）

| 項目 | medium | high | 問題 |
|---|---:|---:|---|
| 全体ポリゴン | 358 | 537 | — |
| 葉ポリゴン | 80 | 192 | mediumは葉80（foliage_d60+foliage_l20）で細長く、LED/装飾にポリゴンを消費 |
| LEDポリゴン | 128 | 144 | 小箱の量産で葉の予算を圧迫 |
| 葉テクスチャ | FILL+CHECKER+NOISE | GRADIENT+NOISE+PIXEL(+RECT) | 高コントラストノイズで迷彩状にチラつく |
| 高さ | y0..104（6.5セル） | y0..96 | mediumが要求「2x2x6」を8単位超過 |
| 発光・GLOW | 星GLOW1 | 星GLOW2＋中腹GLOW4 | 加算クランプの白飛びで星の形・色が消える |

## 2. 実装内容

### 2.1 生成プロンプト（generate / edit）
- **寸法厳守**: 例えば `2x2x6` は footprint 2×2・高さ≤96units、x/zをfootprintいっぱい（0..32）に広げ中央（x=16,z=16）配置。
- **構造**: 複雑形状の総ポリ目安150〜400（上限2048）維持。ツリーは4〜5段の重なり合う円錐台/多角錐（各段8〜12分割、下段ほど広い）でボリュームを出し、細長い単一スパイクを避ける。LEDは螺旋の細い帯に沿った小四角（色ごと数枚、合計約60ポリ目安、小箱量産禁止）。オーナメントは直径2〜4単位・葉の外側、カタログ色＋emissive 60〜140。ギフト4〜6個＋リボン。
- **テクスチャ**: 大面積の葉・樹冠は `FILL` または穏やかな `GRADIENT`＋少数 `PIXEL`/`RECT`。高コントラストの `NOISE`/`CHECKER` を大面積に使わない。
- **光・エフェクト**: 星は emissive255＋主GLOW（radius14〜22）＋必要なら内側8〜10。中腹・全体への大きなGLOW重ねを禁止。オーナメントの過度なemissive（200超）を避け、パーティクルは星周辺中心で控えめ。
- **軽量化の経緯**: 初版プロンプト（主構造最低150ポリ、5〜6段×8〜16分割、JAR 406,535B / SHA-256 `4ac741b7…`）は品質意図に反して生成が過大化し、Workerは medium 90,025ms・high 180,028msでTIMEOUT（[timeout-attempt-summary.json](2026-12-19-B-268b-blockgen-quality/timeout-attempt-summary.json)、Worker側 `bridgeCalls` は空）。ブリッジ側では medium 90,891ms/29,855 tokens・high 197,219ms/63,119 tokensで完了しており、その記録を [timeout-bridge-calls.json](2026-12-19-B-268b-blockgen-quality/timeout-bridge-calls.json) に保存した。最低ポリ指定を撤廃し4〜5段×8〜12分割へ緩和した結果、プロンプト長はカタログなし **3,277字**（32件込み5,435字、[prompt-lengths.txt](2026-12-19-B-268b-blockgen-quality/prompt-lengths.txt)）となり、両件予算内で成功した。

### 2.2 プレビュー描画（`ModelPreviewRenderer`）
- **色相保持パック**: `packOpaqueRgb` を新設し、最大チャネルが255を超える場合はRGB全体を比例縮小（例 `(600,480,120)→(255,204,51)`）。シェーディング最終RGB・ブルーム加算・GLOW/パーティクル加算の3経路に適用し、黄色/赤/緑が白へ脱色しないようにした。αは255維持。
- **ブルーム強度**: `BLOOM_STRENGTH` 0.50→**0.32**（半径4・2パス・強度定数は不変）。高密度LED＋GLOWでも星の形と色・樹のディテールが残るようにした。
- 決定論・384×384・PNG65,536B予算・SSフォールバック・BLINK位相・遮蔽クリア・`render`/`renderAtTick`契約は不変。既存テストの閾値変更なし。

## 3. 実AI検証結果（最終JAR・各1回・再試行なし）

| 経路 | 実モデル | Worker時間 / bridge / tokens | 頂点/ポリ/素材 | effects | bounds | PNG |
|---|---|---|---:|---|---|---|
| API `itemCatalog`（既定medium） | `gemini-helium-medium` | 82,159 ms / 78,516 ms / 24,962 | 361 / 301 / 25 | 8（BLINK4/GLOW2/PARTICLE2） | x1..31, y0..95, z1..31 | **25,714 B** `13c2b2ce…` |
| CLI `--item-catalog-file`＋`high` | `gemini-helium-high` | 161,531 ms / 161,125 ms / 55,312 | 499 / 382 / 28 | 9（BLINK5/GLOW2/PARTICLE2） | x1..32, y0..96, z1..31 | **29,045 B** `b4c5f64d…` |

- 両件とも `footprint=2×2`・高さ≤96units（medium 95 / high 96）で寸法を厳守。カタログ8件すべて `itemId` に採用、カタログ外ID 0件。Worker応答 `previewSha256` と実PNG SHA-256 が一致、alpha255、65,536B以内。
- **葉テクスチャ**: 両件とも葉3素材（dark/mid/light）は `GRADIENT`＋少数 `PIXEL` のみで、`NOISE`/`CHECKER` は0件。mediumの葉ポリゴン80（pine_dark32+mid32+light16）、LED24（4色各6）、オーナメント各16×8素材。highは葉55（17+22+16）、LED49（led_wire24＋5色各5）、オーナメント8〜16×8素材。
- **発光・エフェクト**: mediumは星emissive255＋GLOW r18/r9、LED4色emissive180＋BLINK（周期30/24/36/28、duty50〜60%、位相0/6/12/18）、星上にend_rod/glowパーティクル。highは星emissive255＋GLOW r18/r9、LED5色emissive180〜190＋BLINK（周期20〜36）、星上にend_rod/glow。
- **目視確認（[comparison-sheet.png](2026-12-19-B-268b-blockgen-quality/comparison-sheet.png)）**:
  - medium: 改善前は暗くノイズだらけの細長い三角＋白飛び星だったが、改善後は滑らかな3色グラデーションの重ね段ツリー、金色の形が分かる光る星、赤/金/青/緑のLEDと吊り飾り、リボン付き5色プレゼント。浮遊気味の小オーナメントはあるが視認性は大きく向上。
  - high: 改善前は中央の白濁とノイズで形状が崩れて見えたが、改善後は明るい緑の段重ねツリー、黒いLEDワイヤに沿った5色LED、吊り下げオーナメント8種、6色プレゼント＋金/白/赤リボン、金色の星＋淡いハロー。星・葉・装飾の色が保たれている。
- 証跡: [summary.json](2026-12-19-B-268b-blockgen-quality/summary.json) / [api-medium-preview.png](2026-12-19-B-268b-blockgen-quality/api-medium-preview.png) / [api-medium-model.json](2026-12-19-B-268b-blockgen-quality/api-medium-model.json) / [cli-high-preview.png](2026-12-19-B-268b-blockgen-quality/cli-high-preview.png) / [cli-high-model.json](2026-12-19-B-268b-blockgen-quality/cli-high-model.json) / 改善前証跡 `before-*`。

## 4. 単体テスト・ビルド

- `:fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test :fugu-blockgen-worker:jar --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**。
- 内訳: contracts **192** / worker **179** / blocks **506**（symlink不可skip 2）/ core-api **181** ＝ **合計1,058件 PASS、failures 0 / errors 0**。
- 追加: `ModelPreviewRendererTest` 3件（`packOpaqueRgb` 色相保持・黄emissive＋GLOW多重で黄色相維持・赤/緑の優色維持、計31件）、`AgLocalChatClientPromptTest` 新指針のgenerate/edit検証・長さ上限generate3,300字。既存テスト回帰維持。
- 詳細: [test-counts.txt](2026-12-19-B-268b-blockgen-quality/test-counts.txt) / [gradle-test.log](2026-12-19-B-268b-blockgen-quality/gradle-test.log)。

## 5. 独立パトロール（Read-Only・4体混成）

- 編成: Muse Ember 1.1 max ×3（Prompt / Renderer / 横断・契約）+ SubQ Savant 1.4 max ×1（証跡・セキュリティ）。
- 初回結果: **全4体 PASS（P0=0 / P1=0）**。
  - ① Prompt: PASS（P0=0 / P1=0 / P2=0 / P3=3）。スキーマ・契約上限・カタログ・長さ上限・「主構造≥150」撤廃の整合を確認。P3は圧縮で落ちた修飾語（`exactly`等）、テストassert網羅性、文書の葉ポリゴン数記述（本報告で修正）。
  - ② Renderer: PASS（P0=0 / P1=0 / P2=0 / P3=2）。`packOpaqueRgb` の数式・3経路適用・決定論・予算/契約不変を確認（31テストPASS）。P3は統合テストの旧実装検出力とNaN等境界テスト（単体テストで白飛び検出は可能、実害なし）。
  - ③ 横断・契約: PASS（P0=0 / P1=0 / P2=2 / P3=0）。変更範囲・契約不変・テスト1,058件・主要証跡を確認。P2は文書のみ（タイムアウト試行のbridge実測値が証跡に無い、改善前mediumの葉ポリ数60→正しくは80）。
  - ④ 証跡・セキュリティ: PASS（P0=0 / P1=0 / P2=2 / P3=2）。PNG/SHA/model JSON/報告の突合・保護ルール・秘密非混入を確認。P2は③と同じ文書2件、P3はプロンプト長の証跡なし・改善前テクスチャ表記の省略。
- **修正対応**: `before-api-medium-model.json` の再集計に合わせ葉ポリゴンをmedium 80（foliage_d60+foliage_l20）へ訂正、テクスチャ表記を実体どおりに修正、`timeout-bridge-calls.json`（bridge実測 90,891ms/29,855 tokens、197,219ms/63,119 tokens）と `prompt-lengths.txt` を追加、タイムアウト節に初回JAR（406,535B/`4ac741b7…`）とWorker TIMEOUT時間を明記。
- **修正後再確認**: ③④による文書・証跡の再確認は **PASS**（P0=0/P1=0/P2=0。残P3はコード非変更の軽微なテスト改善提案のみ）。

## 6. 残留・次への引き継ぎ

- mediumはbridge 78.5秒（予算90秒）、highは161.1秒（予算180秒）で成功したが、複雑プロンプトでは確率的に予算際になる。既定effort・タイムアウトはユーザー確認済み仕様のため変更していない。安定余裕が必要なら medium 予算拡大または複雑形状で high 選択の仕様判断が次候補。
- 葉のポリゴン数は medium 80→80（横ばい）、high 192→55（減少）だが、テクスチャとシルエットの整理・色相保持で目視品質は向上した。より高精細な葉形状（150〜200ポリ超）を狙う場合は、生成時間予算の再確認が必要。
- 実ゲーム内描画、Companion実行、UI/DB/wire導線は次バッチのまま。main統合・push未実施（mainに他セッションの未コミット作業あり）。
