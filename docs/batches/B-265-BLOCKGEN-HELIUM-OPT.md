# B-265: BlockGen 生成最適化（Helium 既定化・プロンプト軽量化・家具形状ガイド・プレビュー視認性・比較ベンチ）

- **作成日**: 2026-12-19
- **状態**: CLOSED（2026-12-19 完了・単体81件PASS・実AI最終ベンチ取得・独立パトロール再確認 P0=0/P1=0）
- **前提**: [B-264](B-264-BLOCK-MESH-MODEL.md) CLOSED（任意メッシュ `CustomModelAst` / Worker / 実 AI 試作まで完了）。本バッチは B-264 の後続で、`feat/b264-block-mesh`（commit `39a94169`）から分岐した `feat/b265-blockgen-helium-opt`（同一 worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\b264-block-mesh`）で実施。
- **ユーザー確認済み判断（2026-12-19）**:
  - 既定 AI モデル = **`gemini-helium-medium`**（`--ai-model` による上書きは維持）
  - 最適化内容 = **プロンプト軽量化 / 家具形状ガイド強化 / プレビュー視認性改善 / 比較ベンチ証跡**
  - **自動リトライは実装しない**（ユーザー選択外。1 リクエスト = AI 呼び出し 1 回・既存期限不変）
  - 実ローカル AI ブリッジ（`127.0.0.1:28895/v1`）を隔離 Worker から使用可（B-264 承認範囲を継続、本番・共有スロット・共有ポート非接触）

---

## 1. 実測した現状（2026-12-19 事前調査）

| モデル / 条件 | 結果 | 時間 | 出力 | 備考 |
|---|---|---:|---|---|
| `gemini-4-hydrogen-high`（B-264 既定・フルプロンプト） | SUCCEEDED 1/1 | 46.9s | 4×2, 168頂点/99ポリ/4素材 | B-264 基準 |
| `gemini-helium-high`（フル/コンパクト） | 実質失敗 | 33–62s | content 空（worker 422/504） | 直接ブリッジでも content_len=0 を再現 |
| `gemini-helium-xhigh` | TIMEOUT | 60s | — | 現行 60 秒推論期限超過 |
| `gemini-helium-medium`（旧フルプロンプト） | 有効 3/4・空 1/4（直接）、worker は 422 1 回 | 18–35s | 有効時 4×2, 128–168頂点/96–126ポリ/4素材 | 空 response は finish_reason=stop・content 空 |
| `gemini-helium-medium`（コンパクトプロンプト） | 有効 2/3・空 1/3（直接） | 24–32s | 4×2, 120–144頂点/90–108ポリ/4素材 | プロンプト短縮の効果・失敗率は残る |
| `gemini-helium-low`（コンパクトプロンプト） | 有効 3/3（直接）＋worker 1/1 | 15.6–17s | 4×2, 64–136頂点/48–102ポリ/3–4素材 | 高速・安定だがユーザー選択により既定は medium |

- 現行プロンプトは生成 2,827 字（+ スキーマ例・説明）で、helium 系では推論トークンが多く空応答・長時間化しやすい。
- 現行プレビューは透明背景＋暗い黒ステンレスで視認性が低い（黒背景上でほぼ黒）。

---

## 2. ゴール / 非ゴール

### ゴール
1. `WorkerConfig.DEFAULT_AI_MODEL` を `gemini-helium-medium` に変更し、既定起動・テスト・関連記述を更新する（CLI `--ai-model` 上書きは維持）。
2. 生成・編集プロンプトを軽量化（生成プロンプト **≤1,800 字目安**、旧 2,827 字から削減）しつつ、必須スキーマ・座標系・上限・kind 別許可キー・`Resolution edge:` 行・物理ヒント・`Player prompt` を欠落させない。家具（机等）の比率・部材・素材の形状ガイドを追加する。
3. プレビュー描画の視認性を改善する: 不透明のニュートラルなスタジオ背景（明るめグレーの縦グラデーション等）＋キー/フィル/リムライト＋metallic ハイライトにより、黒ステンレスでも形状・素材差が判別できるようにする。384×384 RGBA・決定論・PNG 65,536 bytes 上限は維持。
4. 比較ベンチ証跡を残す: 旧プロンプト/旧描画と新プロンプト/新描画の比較、`hydrogen-high` 基準 vs `helium-medium` 最適化後の実測（速度・成功率・頂点数/ポリゴン数/素材数・PNG bytes/SHA・プレビュー画像）。ベンチは隔離 Worker で実施し、秘密・本番非接触。
5. 単体テスト全実行＋独立パトロール合格後、計画書を CLOSED 化し監査報告を記録・commit。

### 非ゴール（ロック）
- 自動リトライ・リクエスト再送・フォールバックモデル切替は実装しない（ユーザー未選択）。
- 既存の時間予算（AI HTTP 60s / 推論 60s / 全体 75s）・上限（footprint 16×16、高さ 8セル、頂点1024、ポリゴン2048、素材16、模様32、PNG 65,536 bytes）・`CustomModelAst` 契約・厳格パーサは変更しない。
- `fugu-contracts` / `fugu-blocks` / サーバー登録・DB・ワイヤ・Companion / 本番 / `distribution/` / `pins.json` / 共有スロット・共有ポートは触らない。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは編集しない。

---

## 3. 実装設計（`fugu-blockgen-worker` のみ）

### 3.1 既定モデル
- `WorkerConfig.DEFAULT_AI_MODEL = "gemini-helium-medium"`。
- `BlockGenWorkerServerTest` 等で既定値・`--ai-model` 上書き・`WorkerConfig.toString()` 非秘密を確認。

### 3.2 プロンプト軽量化＋家具形状ガイド（`AgLocalChatClient`）
- 生成プロンプトを約 1,300〜1,800 字へ圧縮。必須要素:
  - 1 JSON オブジェクトのみ・prose/markdown 禁止（system メッセージ維持）
  - `Resolution edge: <edge>` 行（MockBlockGenAiServer 規約）
  - `astVersion=1`、`resolution` は要求値と完全一致
  - トップキー完全一覧、footprint キーと範囲、`widthCells*16` 等の座標境界、上限
  - `vertices` 形式、`polygons` の 3/4 頂点・重複禁止・非退化・素材参照
  - `materials` の必須/任意キーと既定値・id 正規表現・色/PBR 範囲
  - 8 種 texture op の許可キー（不明キーは拒否）・座標/色範囲
  - footprint 判断例（`4x2` → widthCells=4, depthCells=2）
  - **家具形状ガイド**: 単一の塊にせず部材分割、机は天板厚 1〜2 units・天板高 12〜16 units・脚 2〜3 units 角または側板、必要なら引出し/横梁/縁取り、左右対称・安定、底面 y=0、素材 3〜5 種（天板/脚/パネル/アクセント）、40〜160 ポリゴン目安・頂点再利用
  - 物理ヒント 7 項目、`Player prompt: <原文>`
- 編集プロンプトも同様に軽量化し、ベースモデル JSON と改訂指示を渡す（家具ガイドは簡潔に、`Resolution edge:` 行・resolution 固定・完全モデル返却を明記）。
- テスト容易化のため、プロンプト組み立てを package-private メソッド（例 `buildGeneratePrompt(...)` / `buildEditPrompt(...)`）に切り出し、文字数上限・必須キーワード・`Resolution edge:`・家具ガイド・要求 resolution/player prompt 取り込み・旧「6面/faces」表現の不在を単体テストで検証する（実際の AI 転送内容は既存の loopback リクエストで非秘密を維持）。

### 3.3 プレビュー視認性改善（`ModelPreviewRenderer`）
- 背景を不透明のニュートラルなスタジオ背景（上 `#D6DBDF` 程度→下 `#AEB6BC` 程度の縦グラデーション、α=255）へ変更。透明背景前提のテストは新仕様へ更新。
- ライティング: キーライト（左上）＋フィル（右）＋リム（奥）を加え、拡散/金属反射/roughness のコントラストを上げ、暗色モデルでも面の向きと素材差が見えるようにする。接地影は背景上で自然に見えるよう調整。
- 決定論（乱数・時刻・ロケール非依存）・384×384・RGBA・`DeterministicPngCodec`・`MAX_PNG_BYTES=65,536` 上限・自動フィット・Z バッファ・両面描画・平面投影テクスチャは維持。
- テスト: 384×384・角画素が不透明背景・暗色モデルでも前景と背景のコントラスト/輝度差が出る・決定論・PNG 往復・予算内（ノイズ大モデルは成功または明示的 `PNG_SIZE_LIMIT_EXCEEDED`）・metallic/roughness/テクスチャ差を維持。
- 既存 B-264 実 AI モデル（`docs/audits/2026-12-19-B-264-ai-block-trial/model-ast.json`）を新レンダラで描画し、旧 `preview.png` と比較して黒ステンレス机の視認性が改善したことを目視確認する。

### 3.4 比較ベンチマーク証跡
- 実施: 隔離 Worker（専用 loopback ポート・一時 secret ファイル削除・WorkDir `%LOCALAPPDATA%\Temp\opencode\b265-ai-bench\`）＋ローカル AI ブリッジ。
- 計測（合計 4 回まで、失敗も含め全記録）:
  1. 新プロンプト × `gemini-helium-medium` × 机プロンプト 3 回
  2. 新プロンプト × `gemini-helium-medium` × 別プロンプト（例: 2×1 木製チェア）1 回
- 比較対象: B-264 の `hydrogen-high` 旧プロンプト実測（46.9s, 4×2, 168/99/4, PNG 32,930B）および事前調査の helium-medium 旧プロンプト実測（有効 3/4・18–35s）。
- 記録項目: 試行ごとの成否・errorCode・所要ms・footprint・頂点数/ポリゴン数/素材数・PNG bytes/寸法/SHA-256、プロンプト文字数、モデル名。証跡先 `docs/audits/2026-12-19-B-265-blockgen-helium-opt/`（trial-summary JSON・代表 preview.png・比較メモ）。秘密・Bearer・実在 OP 名は残さない。
- 旧 B-264 証跡ディレクトリは変更しない（参照のみ）。

---

## 4. レーン / ファイル

1. **実装レーン（Muse Ember 1.1 max サブエージェント）**: `fugu-blockgen-worker/src/main/java/dev/fugu/blockgen/worker/{WorkerConfig.java,AgLocalChatClient.java,ModelPreviewRenderer.java}` と該当テスト（`src/test/java/**`）のみ。
2. **指揮官**: 計画・テスト実行・実 AI 比較ベンチ・証跡/監査報告・CLOSED 化・commit。
3. **独立パトロール（完了後）**: 異種混成 4 体（Muse Ember max ×3 + SubQ Savant max ×1、Read-Only）。範囲は本バッチ変更ファイル・ベンチ証跡・計画整合に限定。

---

## 5. 完了条件

1. `:fugu-blockgen-worker:test --rerun-tasks --no-daemon` 全 PASS（既知環境依存以外の失敗 0）＋ Fat JAR ビルド成功。
2. 新プロンプト文字数が旧 2,827 字より明確に短く（目安 ≤1,800 字）、必須スキーマ/`Resolution edge:`/家具形状ガイド/resolution/player prompt を単体テストで担保。
3. プレビューが不透明ニュートラル背景＋改善ライティングで 384×384・65,536 bytes 以内・決定論をテストで担保し、B-264 実 AI モデルの旧/新比較画像を目視確認。
4. 実 AI 比較ベンチ 4 回分（成否含む）の証跡を保存し、B-264 基準と比較表を作成。
5. 独立パトロール **P0=0 / P1=0**（P2 は記録・可能なものは対処）。
6. 計画書 CLOSED 化、監査報告 `docs/audits/2026-12-19-B-265-blockgen-helium-opt.md` 作成、`feat/b265-blockgen-helium-opt` へ commit（main 統合・push は別途、main の未追跡 26 件には触れない）。

---

## 6. 実装チャットへの依頼文（Lane W）

> `AGENTS.md` と `docs/batches/B-265-BLOCKGEN-HELIUM-OPT.md` §1–§3, §5 を読む。編集は `fugu-blockgen-worker/src/main/java/dev/fugu/blockgen/worker/{WorkerConfig.java,AgLocalChatClient.java,ModelPreviewRenderer.java}` と `fugu-blockgen-worker/src/test/java/dev/fugu/blockgen/worker/**` のみ。既定モデルを `gemini-helium-medium` に変更し、生成/編集プロンプトを軽量化＋家具形状ガイド追加（必須要素を欠落させない）、プロンプト組み立てを package-private 化して単体テスト追加、プレビューを不透明ニュートラル背景＋改善ライティングへ変更しテスト更新。自動リトライ・タイムアウト・上限・契約は変更しない。`:fugu-blockgen-worker:test --rerun-tasks --no-daemon` と `:fugu-blockgen-worker:jar` を PASS させ報告。

---

## 7. 結果（2026-12-19 完了・PASS）

- **実装**: `WorkerConfig.DEFAULT_AI_MODEL = "gemini-helium-medium"`。生成プロンプトは 2,827→**1,748字**（机プロンプト時、≤1,800字をテスト担保）、編集プロンプトも軽量化し必須スキーマ・`Resolution edge:`・物理ヒント・`Player prompt`・家具形状ガイドを維持。`ModelPreviewRenderer` は不透明スタジオ背景（`#D6DBDF→#AEB6BC`）＋非対称3灯＋白飛び防止クランプ＋金属sheenで、暗色モデル（0x101014/metal220/rough60）の3面代表輝度を 23.3/11.3/11.2 → **43.3/21.3/10.3**（最小差11.0）へ改善。テストは影を前景に数えない geometry-only 判定＋影専用・暗色3面・白飛び・metallic/roughness単独・背景リテラル4隅を追加。自動リトライ・タイムアウト・上限・契約・他モジュールは不変。
- **単体テスト**: `:fugu-blockgen-worker:test --rerun-tasks --no-daemon` **BUILD SUCCESSFUL、81件 PASS**（Prompt4 / Coordinator16 / Server22 / Parser19 / MaterialRasterizer8 / PreviewRenderer12、失敗0）。JAR `FuguBlockGenWorker-0.1.0-S9.jar` 373,653 bytes。ログ: [gradle-worker-test.log](../audits/2026-12-19-B-265-blockgen-helium-opt/gradle-worker-test.log)。
- **最終ベンチ（最終JAR・最終レンダラ、`--ai-model` 未指定）**: 4回中成功2・失敗2（desk-1 37.3s 4×2 184/138/5 PNG29,104B / desk-2 21.2s 422 / desk-3 19.4s 4×2 112/84/4 PNG34,122B / chair-1 24.3s 422）。失敗は `MODEL_AST_INVALID` 汎用コードで、事前直接調査の helium-medium 空content症状と整合。自動リトライなしのため再生成が必要な場合がある。詳細: [benchmark-comparison.md](../audits/2026-12-19-B-265-blockgen-helium-opt/benchmark-comparison.md) / `bench-summary.json`。
- **プレビュー視認性**: 同一 B-264 モデルの旧透明背景 [comparison-before-b264-preview.png](../audits/2026-12-19-B-265-blockgen-helium-opt/comparison-before-b264-preview.png) と新不透明背景 [b264-model-new-preview.png](../audits/2026-12-19-B-265-blockgen-helium-opt/b264-model-new-preview.png)、新規生成 `desk-1-preview.png` / `desk-3-preview.png` で机上・脚・引出し・影の視認性改善を目視確認。
- **独立パトロール**: 初回4体で P1=1（暗色側面分離不良＋テストの影混入）を検出→修正。再パトロール4体（Muse Ember max ×3 ＋ SubQ Savant max ×1）で **全員 PASS（P0=0 / P1=0）**。残る P2 は文書・証跡の表記細部のみ（ベンチ失敗の汎用コード表現と修正前試行の保持ファイルなしは本項・比較メモへ反映済み）。
- **既知残留・おすすめの次アクション（要ユーザー確認）**: `gemini-helium-medium` は約1/3〜1/2で空応答（`MODEL_AST_INVALID`）になるため、次バッチで「1回再試行」の追加または既定を `gemini-helium-low`（事前調査: 有効4/4・15.6〜17s）へ切替を検討。自動リトライなしは今回のユーザー選択どおり維持。
