# B-268e 監査報告: BlockGen エフォート二極化（medium=速さ／high=品質）＋細部ディテール

- **実施日**: 2026-12-19
- **ブランチ**: `feat/b268e-blockgen-effort-split`（`feat/b268d-blockgen-hidef` commit `62d5ca84` から分岐）
- **使用Worker**: 隔離 Gradle ビルド `FuguBlockGenWorker-0.1.0-S9.jar`（**412,193 bytes** / SHA-256 `a81527fe2c2f53014144e8447ca88836933633d4b25a5f8ad03de16433f3a1ab`）
- **対象プロンプト**: 「3x3x6のクリスマスツリー…（光る星とエフェクト、多色チカチカLED、サーバー限定アイテムのオーナメント、ランダムサイズのプレゼント）」、`resolution=R16`、`fugu_raid` 実在カタログ8件、ローカルAIブリッジ、隔離Worker（secretは証跡に不含）。

## 1. ユーザー承認済み仕様（2026-12-19）

### 1.1 タイムアウト再配分（AI合計 / 推論 / 全体 / 依頼期限、ms）

| effort | 旧（B-268d） | 新（B-268e） |
|---|---|---|
| low | 60,000 / 70,000 / 90,000 / 100,000 | 据え置き |
| medium | 120,000 / 130,000 / 150,000 / 160,000 | **90,000 / 100,000 / 120,000 / 130,000** |
| high | 240,000 / 250,000 / 270,000 / 280,000 | **300,000 / 310,000 / 330,000 / 340,000** |
| xhigh | 300,000 / 310,000 / 330,000 / 340,000 | **360,000 / 370,000 / 390,000 / 400,000** |

- Worker HTTPクライアント上限: 360,000 → **420,000 ms**。`CustomBlockContract`: `WORKER_INFERENCE_TIMEOUT_MS=370_000`、`WORKER_TOTAL_DEADLINE_MS=390_000`、`WORKER_CLIENT_HTTP_TIMEOUT_MS=420_000`。

### 1.2 実効エフォート別プロンプト配分

- **LOW（高速・簡易）**: 80〜250ポリ、3〜4段×6〜8分割、枝房6〜8、葉斑4〜8、飾り4〜6、LED8〜12、ギフト3〜4、雪なし。
- **MEDIUM（速さ重視・標準）**: **150〜350ポリ**（下限150〜200を誘導・4段×8の典型値）、4〜5段×8〜10分割、枝房8〜10、葉斑6〜10（small optional）、オーナメント6〜8個（直径3〜5・12〜20ポリ・外側・カタログ色20〜30%明るく・emissive110〜160）、LED12〜16（5色螺旋・細ワイヤ任意）、ギフト4〜5（8〜11units・Hexパレット・リボン＋簡潔な蝶結び）、**雪なし**、通常の厚みある3D星、GLOW主rad14-22＋内側8-10。
- **HIGH（品質重視）／XHIGH**: **500〜900ポリ**、**6〜7段×14〜20分割**、枝房**16〜24片**（重なり）、葉斑**16〜24個/葉素材**、オーナメント**12〜16個**（直径4〜7・**16〜32ポリ**の球/涙型/多面体/星型、**吊り糸**≈2ポリ、カタログ色25〜35%明るく・色相/itemId維持・emissive120〜180）、LED**24〜32**（5〜6色交互・連続する細い金/暗緑ワイヤ・計~80ポリ上限）、ギフト**5〜7**（9〜14units・蝶結び＋垂れリボン2片）、**雪帽** `#F2F6FA`、星は**内側面取り/放射リッジ**付き3D五芒星、GLOW主rad14-24＋内側8-10のみ。XHIGHは同じ品質プロファイル（360秒予算）。
- 共通: 配色Hex（葉 `#1E6B3A/#2F8F4E/#49A864`、雪 `#F2F6FA`、星 `#FFD43B〜#FFE066`、ギフト `#C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678`）、寸法厳守（3x3x6/2x2x6→高さ≤96units・中央配置）、大面積NOISE/CHECKER禁止、Unknown keys forbidden、9粒子、カタログ節/エスケープ、契約上限は不変。
- 実効エフォート = `request.effort != null ? request.effort : クライアント既定effort`。generate/edit の品質節のみ切替、スキーマ・検証/リトライ・モデル選択・タイムアウト計算は不変。
- プロンプト長（[prompt-lengths.txt](2026-12-19-B-268e-blockgen-effort-split/prompt-lengths.txt)）: LOW 3,350/3,357字、MEDIUM **3,224/3,243字**（32件込み5,399/5,418）、HIGH **3,648/3,654字**（32件込み5,823/5,829）。テスト上限はMEDIUM ≤3,300字（32件込み≤6,000）、HIGH ≤4,300字（32件込み≤6,500）。

## 2. 実装内容

- **契約**: `BlockGenEffort` medium/high/xhigh の4値と `CustomBlockContract` エンベロープを §1.1 へ更新（low不変）。関連テスト8ファイルを1:1で新値へ更新。Blocks/Worker本体は定数・enum参照で自動追随（旧値残存なし）。
- **プロンプト**: `AgLocalChatClient.buildGeneratePrompt` / `buildEditPrompt` が実効エフォートに応じて品質節を切替（LOW / MEDIUM / HIGH=XHIGH）。
  - 初回MEDIUM（3,353字・下限誘導なし、初回JAR 412,050B/`469d7e6a…`）は実AIブリッジ完了 **96,250ms / 30,174 tokens** で90秒予算を超過（Worker 90,023ms TIMEOUT、[timeout-attempt-summary.json](2026-12-19-B-268e-blockgen-effort-split/timeout-attempt-summary.json)）。承認範囲の数値は変えず、下限誘導（aim lower end ~150-200・typical 4 tiers×8/branch tips8/orns6/LED12/gifts4・no extra details）と冗長語圧縮で **3,224字** へ軽量化し、最終検証で成功した。
  - HIGHは詳細指針を追加（3,648字）。XHIGHはHIGHと共通。
- **Renderer**: B-268dのスムーズシェーディング・SSAO・色相保持・ブルーム0.32・接地影はコード変更なしで維持。
- **テスト**: `AgLocalChatClientPromptTest` をMEDIUM速さ語・HIGH/XHIGH品質語・LOW簡易語・実効effort優先（request優先、CLI既定HIGHでnull→品質）へ更新/追加。`AgLocalChatClientRetryTest` 等のタイムアウト期待値を新値へ更新。既存のスキーマ・カタログ・エスケープ・粒子・長さ上限・retry回帰維持。

## 3. 実AI検証結果（最終JAR・3×3×6・各1回・再試行なし）

| 経路 / effort | 実モデル | Worker / bridge / tokens | 頂点/ポリ/素材 | 葉 / LED / オーナメント / ギフト | 雪・ワイヤ | bounds | PNG |
|---|---|---|---:|---|---|---|---|
| APIカタログ / 既定**medium**（速さ） | `gemini-helium-medium` | 85,643 ms / 81,546 ms / 26,502 | 262 / 203 / 23 | 64 / 15（5素材） / 72（6素材） / 4色 | なし / なし | x4..44, y0..95, z4..44 | **35,258 B** `0298bba6…` |
| CLIカタログ / **high**（品質） | `gemini-helium-high` | 228,351 ms / 227,827 ms / 71,169 | 940 / 867 / 30 | 448 / 24（6素材） / 192（8素材） / 6色 | 雪あり / `gold_wire` | x1..47, y0..95, z1..48 | **53,191 B** `aac7fe1c…` |

- 両件 `httpStatus=200 / status=SUCCEEDED`、ブリッジ呼び出し1回・再試行0、`model==actual_model`、応答 `previewSha256` と実PNG SHA-256 が一致、384×384・alpha255・65,536B以内、`footprint=3×3`・高さ≤96。
- カタログ: mediumはオーナメント6個（6/8件採用）、highは12〜16個（**8/8件すべて採用**）、両件ともカタログ外ID 0。葉素材のNOISE/CHECKERは両件0。
- effects: medium 9（BLINK5/GLOW2/PARTICLE2）、high 8（BLINK3（2色ずつまとめ）/GLOW2/PARTICLE3）。星emissive255＋GLOW主rad18〜20＋内側rad9。
- **目視確認（[comparison-sheet.png](2026-12-19-B-268e-blockgen-effort-split/comparison-sheet.png)）**:
  - medium: B-268d比で4段のすっきりした軽量ツリー、葉の明るい緑と葉斑、疎らだが色の見える6オーナメント・5色LED・4個のギフト、雪なし。速さ特化らしく簡潔。
  - high: 448ポリの重なり合う密な枝房、雪帽、金色ワイヤに沿った6色LED、8種カタログオーナメント、蝶結び・リボン付き6色ギフト、金色の星＋ハロー。B-268d high（葉348・オーナメント160・LED20）から細部が明確に増え、品質特化として差別化できている。
- 証跡: [summary.json](2026-12-19-B-268e-blockgen-effort-split/summary.json) / 各 `*-preview.png`・`*-model.json` / 改善前(B-268d) `before-*`。

## 4. 単体テスト・ビルド

- `:fugu-contracts:test :fugu-blockgen-worker:test :fugu-blocks:test :fugu-core-api:test :fugu-blockgen-worker:jar --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**。
- 内訳: contracts **192** / worker **190** / blocks **506**（既知symlink skip2）/ core-api **181** ＝ **合計1,069件 PASS、failures 0 / errors 0**。
- Worker JAR **412,193 bytes**（SHA-256 `a81527fe2c2f53014144e8447ca88836933633d4b25a5f8ad03de16433f3a1ab`）。
- 詳細: [test-counts.txt](2026-12-19-B-268e-blockgen-effort-split/test-counts.txt) / [gradle-test.log](2026-12-19-B-268e-blockgen-effort-split/gradle-test.log)。

## 5. 独立パトロール（Read-Only・4体混成）

- 編成: Muse Ember 1.1 max ×3（契約・タイムアウト / Promptプロファイル / 横断コード）+ SubQ Savant 1.4 max ×1（証跡・セキュリティ）。
- 初回結果: **全4体 PASS（P0=0 / P1=0）**。
  - ① 契約・タイムアウト: PASS（P0=0 / P1=0 / P2=0 / P3=0）。承認値・エンベロープ370k/390k/420k・関連8テスト・派生追随・旧値残存なしを確認。
  - ② Promptプロファイル: PASS（P0=0 / P1=0 / P2=0 / P3=3）。実効effort切替・共通スキーマ/カタログ不変・LOW/MEDIUM/HIGH数値と承認仕様一致・MEDIUMへのHIGH専用要素混入なし・プロンプト長一致を確認。P3はテストメソッド名の旧称（`Within3500Chars`、実cap3,300）、初回タイムアウト記録の証跡、監査§5確定待ち。
  - ③ 横断コード: PASS（P0=0 / P1=0 / P2=1 / P3=1）。変更範囲・契約上限不変・テスト1,069件・JAR/実AI整合・xhigh未実施注記を確認。P2は監査§5 PENDINGと計画CLOSED/PASSの一時的併存、P3は初回タイムアウト証跡。
  - ④ 証跡・セキュリティ: PASS（P0=0 / P1=0 / P2=1 / P3=5）。JAR/PNG/model/テスト/承認範囲/秘密非混入/保護パス不変を確認。P2は③と同じ§5併存。P3はprompt-lengthsの測定条件表記、MEDIUM上限の計画≤3,500と実装≤3,300の差、完了条件「カタログ8件すべて」とmedium6/8の整合、初回タイムアウト証跡、監査ログとXML時刻差（パトロール再実行による上書き）。
- **修正対応**: `timeout-attempt-summary.json`（初回Worker 90,023ms TIMEOUT・bridge 96,250ms/30,174 tokens・初回JAR 412,050B）を追加、`prompt-lengths.txt` のテンプレート実測とJUnit fixture実測の条件を明記、本節を確定、計画書のMEDIUM上限（≤3,300）・カタログ条件（medium6〜8/high8件）を実装・実測へ整合。コード変更なし（テストメソッド旧称は非ブロッキング残）。
- **修正後再確認**: ③④による文書・証跡の再確認は **PASS（P0=0 / P1=0 / P2=0）**。

## 6. 残留・次への引き継ぎ

- **medium余裕**: 85.6秒/90秒（余裕4.4秒）。B-268d比で111.5→85.6秒へ短縮し、highは200.8→228.4秒（300秒予算、余裕71.6秒）で品質向上。mediumはモデル応答のばらつきで稀に90秒を超える可能性が残るため、タイムアウト時は再依頼または high を推奨。
- **highの上限近接**: 940/1024頂点（使用率92%）・867/2048ポリ。これ以上の詳細化は頂点1024上限に当たるため、契約上限変更（要ユーザー確認）が必要。
- **XHIGH**: HIGHと同じ品質プロファイル・360秒予算。実AI検証は未実施（プロファイル選択は単体テストで担保、HIGH実測で品質を確認）。
- 実ゲーム内描画/Companion実行/UI/DB/wireは次バッチ。main統合・push未実施。
