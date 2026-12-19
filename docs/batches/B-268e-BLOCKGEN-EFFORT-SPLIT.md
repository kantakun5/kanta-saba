# B-268e: BlockGen エフォート二極化（medium=速さ／high=品質）＋細部ディテール

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・単体1,069件 PASS（symlink skip 2）・実AI medium/high SUCCEEDED・独立パトロール4体 PASS P0=0/P1=0）
- **前提**: [B-268d](B-268d-BLOCKGEN-HIDEF.md) CLOSED（3×3×6で構造好評・細部ディテールとエフォート差別化が次課題）。ユーザー承認（2026-12-19）: 推奨案タイムアウト＋推奨配分。
- **作業ブランチ**: `feat/b268e-blockgen-effort-split`（`feat/b268d-blockgen-hidef` commit `62d5ca84` から分岐、worktree 同一）

## 1. ユーザー承認済み仕様（2026-12-19）

### 1.1 エフォート別タイムアウト（AI合計 / 推論 / 全体 / 依頼期限、ミリ秒）

| effort | 旧（B-268d） | 新（B-268e） |
|---|---|---|
| low | 60,000 / 70,000 / 90,000 / 100,000 | **据え置き** |
| medium | 120,000 / 130,000 / 150,000 / 160,000 | **90,000 / 100,000 / 120,000 / 130,000**（速さ特化） |
| high | 240,000 / 250,000 / 270,000 / 280,000 | **300,000 / 310,000 / 330,000 / 340,000**（品質特化） |
| xhigh | 300,000 / 310,000 / 330,000 / 340,000 | **360,000 / 370,000 / 390,000 / 400,000** |

- Worker HTTPクライアント上限: 360,000 → **420,000 ms**（xhigh依頼期限400秒＋20秒）。
- `CustomBlockContract`: `WORKER_INFERENCE_TIMEOUT_MS=370_000`、`WORKER_TOTAL_DEADLINE_MS=390_000`、`WORKER_CLIENT_HTTP_TIMEOUT_MS=420_000`。
- 契約上限（頂点1024/ポリ2048/素材32/effects64/カタログ32/PNG65,536B等）・既定effort medium・API/CLI仕様は不変。

### 1.2 生成プロファイル（実効エフォートでプロンプトを切替）

- **LOW（高速・簡易）**: 複雑形状 80〜250ポリ、3〜4段×6〜8分割、枝房6〜8、葉斑4〜8、オーナメント4〜6（簡素な多面体）、LED 8〜12、ギフト3〜4、雪なし。60秒予算内で安全に終わる軽量配分。
- **MEDIUM（速さ重視・標準）**: 複雑形状 **150〜350ポリ**、4〜5段×**8〜10分割**、枝房**8〜10**、葉斑**6〜10**、オーナメント**6〜8個**（直径3〜5、12〜20ポリ、カタログ色明るめ+emissive110〜160、外側）、LED **12〜16**（5色交互螺旋、細い金/暗緑ワイヤ任意）、ギフト**4〜5**（サイズ8〜11、彩度高Hex、リボン十字＋蝶結び）、**雪なし**、3D星＋GLOW主/内側。90秒予算内で60〜80秒目標。
- **HIGH（品質重視）**: 複雑形状 **500〜900ポリ**、**6〜7段×14〜20分割**、各段の枝房**16〜24片**、葉斑**16〜24個/葉素材**、オーナメント**12〜16個**（直径4〜7、**16〜32ポリ**の球/涙型/多面体/星型等バリエーション、吊り糸（細い金/暗緑の2ポリ程度）付き、外側、高さをずらす、カタログ色25〜35%明るく・色相/itemId維持、emissive120〜180）、LED **24〜32**（5〜6色交互、連続する細い金/暗緑ワイヤ、小箱量産禁止・計~80ポリ上限）、ギフト**5〜7**（サイズ9〜14、彩度高Hex、リボン十字＋蝶結び＋垂れリボン2片）、**雪**: 上段枝先に白 `#F2F6FA` の雪帽を数個、星: 厚みのある3D五芒星＋内側の面取り/放射リッジ表現・明るい金 `#FFD43B`〜`#FFE066`・emissive255、GLOW主rad14-24＋内側8-10のみ。300秒予算内で品質最大化。
- **XHIGH（最高品質）**: HIGHと同じ品質プロファイルを使用（360秒予算で余裕を確保）。必要ならプロンプト内で上限側（700〜900ポリ）を狙う表現はHIGHと共通化。
- **配色・寸法・契約ガード（共通）**: 葉 `#1E6B3A/#2F8F4E/#49A864`、雪 `#F2F6FA`、星 `#FFD43B-#FFE066`、ギフト `#C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678`、リボン金/白/赤。寸法厳守（`3x3x6`/`2x2x6`→footprint・高さ≤96units・中央配置、上限128units）。大面積NOISE/CHECKER禁止、Unknown keys forbidden、カタログ節・エスケープ・9粒子・物理ヒント・契約上限は維持。
- **細部ディテール（主にHIGH/XHIGH、MEDIUMにも軽量版）**: 吊り糸、蝶結び＋垂れリボン、雪帽、オーナメント形状バリエーションとサイズ差、3D星の面取り/リッジ、葉斑増、連続LEDワイヤ、枝房の重なり。
- **実効エフォート判定**: `request.effort != null ? request.effort : client既定effort`。プロンプト生成（generate/edit）が実効エフォート別プロファイルを選択。API/CLIの既存effort指定・null既定動作は不変。
- プロンプト長: MEDIUM（速さ）は実測3,224/3,243字に合わせテスト上限≤3,300字（32件込み≤6,000字）、HIGH（品質）は詳細追加で≤4,300字目安（32件込み≤6,500字目安、テスト上限は実測に合わせ根拠コメント付きで更新）。生成過多によるタイムアウトを避けるため簡潔に保つ。

## 2. 実装レーン

### 2.1 Lane T（契約・タイムアウト）
- `BlockGenEffort` の medium/high/xhigh を §1.1 の値へ更新（low不変）。`CustomBlockContract` エンベロープ 370k/390k/420k とコメント更新。
- 関連テストの期待値・コメント・メソッド名を更新（`BlockGenEffortTest`, `CustomBlockContractTest`, `BlockGenCoordinatorTest`, `AgLocalChatClientRetryTest`, `WorkerConfigTest`, `BlockGenWorkerServerTest`, `ClientAndTokenServiceTest`, `Fix3PluginPortsTest` 等）。Blocks本体は定数参照で自動追随。旧値の取り残しなし。

### 2.2 Lane P（エフォート別プロンプト・細部）
- `AgLocalChatClient`: 実効エフォートを解決し、generate/edit の品質・構造・ディテール節を LOW/MEDIUM（速さプロファイル）と HIGH/XHIGH（品質プロファイル）で切り替える。JSONスキーマ・カタログ節/エスケープ・物理ヒント・9粒子・Unknown keys・既存検証/リトライは共通・不変。モデル名/タイムアウト選択・既定effortの既存挙動不変。
- `AgLocalChatClientPromptTest`: MEDIUM（既定/null）で高速配分（150-350、4-5段×8-10、枝房8-10、オーナメント6-8、LED12-16、雪なし）を検証。HIGH（`effort=HIGH` 等）で品質配分（500-900、6-7段×14-20、枝房16-24、葉斑16-24、オーナメント12-16×16-32、吊り糸、LED24-32、雪、蝶結び＋垂れリボン、3D星面取り）を検証。XHIGHも品質プロファイル。editプロンプトのプロファイル切替も検証。長さ上限・カタログ・エスケープ・既存回帰維持。カタログ節/共通部分が実効カタログ優先のまま不変であること。
- `AgLocalChatClientRetryTest` 等の既存retryテストがデフォルトmediumプロファイル変更後もPASSすること（必要なら最小の期待文言更新のみ）。

### 2.3 Renderer
- B-268dのスムーズシェーディング・SSAO・色相保持・ブルーム0.32を維持（今回コード変更なし）。細部形状（吊り糸・雪・リボン）は既存描画で表現されることを実AIプレビューで確認。

## 3. 検証・完了条件

1. 単体テスト: `:fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test`（`--rerun-tasks --no-daemon`）PASS、worker JAR成功。
2. 実AI隔離検証（最終JAR・3×3×6ツリープロンプト・カタログ8件・secret削除・更新済みブリッジ）:
   - **MEDIUM（既定、APIカタログ）**: 新予算90秒内SUCCEEDED、目安 150〜350ポリ・4〜5段・高速（60〜80秒台）、雪なし、カタログオーナメント6〜8、LED12〜16、ギフト4〜5、寸法≤96。
   - **HIGH（CLIカタログ＋effort:"high"）**: 新予算300秒内SUCCEEDED、目安 500〜900ポリ・6〜7段、オーナメント12〜16、LED24〜32、吊り糸・雪・蝶結び・3D星面取り、寸法≤96、細部ディテールがB-268dより明確に増加。
   - **XHIGH（可能なら）**: 品質プロファイルで予算360秒内SUCCEEDED（未実施ならテストとHIGH実測で担保と明記）。
   - カタログ外0件（HIGHは8/8件採用、MEDIUMはオーナメント6〜8個の範囲で6/8件採用）、葉NOISE/CHECKER0、alpha255・65,536B以内・SHA一致。
3. 独立パトロール（Muse Ember max×3＋SubQ Savant max×1、Read-Only）で P0=0/P1=0、修正後再確認。
4. 監査報告 `docs/audits/2026-12-19-B-268e-blockgen-effort-split.md`、証跡 `docs/audits/2026-12-19-B-268e-blockgen-effort-split/`（Before/After比較含む）、計画書CLOSED化、`feat/b268e-blockgen-effort-split` に commit（未マージ）。

## 4. 結果（2026-12-19 完了・PASS）

- **タイムアウト**: `BlockGenEffort` medium **90k/100k/120k/130k**、high **300k/310k/330k/340k**、xhigh **360k/370k/390k/400k**（low据え置き）、`CustomBlockContract` エンベロープ **370k/390k/420k**。関連8テストを新値へ更新、Blocks/Worker本体は定数追随。
- **プロンプト**: 実効effort別に品質節を切替（LOW簡易、MEDIUM速さ150〜350、HIGH=XHIGH品質500〜900＋雪・吊り糸・3D星面取り・垂れリボン・LED24〜32・オーナメント12〜16×16〜32）。初回MEDIUMは90秒予算に対しWorker 90,023ms TIMEOUT（bridge完了96.25秒/30,174 tokens、[timeout-attempt-summary.json](../audits/2026-12-19-B-268e-blockgen-effort-split/timeout-attempt-summary.json)）だったため、数値範囲を変えず下限誘導・圧縮で3,353→**3,224字**へ軽量化し成功。HIGHは3,648字。
- **単体テスト**: 合計 **1,069件 PASS**（contracts192 / worker190 / blocks506 skip2 / core-api181、failures0/errors0）。Worker JAR **412,193 bytes**（SHA-256 `a81527fe…`）。プロファイル切替・優先順位・LOW/HIGH語・retry等のテスト追加/更新。
- **実AI（最終JAR・3×3×6・カタログ8件・各1回）**:
  - API/既定medium（速さ）: **SUCCEEDED** 85,643ms（bridge 81,546ms / 26,502 tokens）、262頂点/203ポリ/23素材、葉64、オーナメント6素材（カタログ6/8件）、LED15（5色）、ギフト4、雪なし、bounds y0..95、effects9、PNG 35,258B。
  - CLI/high（品質）: **SUCCEEDED** 228,351ms（227,827ms / 71,169 tokens）、940頂点/867ポリ/30素材、葉448、オーナメント8素材×24=192（カタログ8/8件）、LED24（6色）、ギフト6色、雪・`gold_wire`、星面取り/リッジ、bounds y0..95、effects8、PNG 53,191B。
  - 両件カタログ外0・葉NOISE/CHECKER0・alpha255・上限内、目視で medium=簡潔な高速モデル／high=細部豊かな品質モデルへ明確に二極化。xhighはHIGH共通品質プロファイル（実AI未実施・単体テストで選択を担保）。
- **独立パトロール4体（Muse Ember max×3＋SubQ Savant max×1、Read-Only）**: **PASS（P0=0/P1=0）**、詳細は [監査報告](../audits/2026-12-19-B-268e-blockgen-effort-split.md)。
- **残り・次バッチ**: medium余裕4.4秒（85.6/90秒）のため応答ばらつきで稀にタイムアウトの可能性。highは940/1024頂点と上限近接のため、これ以上の詳細化は頂点上限変更（要確認）が必要。実ゲーム内描画/Companion/UI/DB/wireは次バッチ。main統合・push未実施。
