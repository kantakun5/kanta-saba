# B-240（旧 B-214 / B-233 改番・Step 2）: `/cook` Companion 石造り UI・`/menu` 統合・AI 24×24＆3D ボクセル自動生成＋自作 PNG 暗転ゼロ描画

作成: 2026-12-09  
更新: 2026-12-13（`B-214` は KantaLab、`B-223`〜`B-232` は `B-222` 欠陥修正、`B-233`〜`B-239` は並列計画書で使用済みのため `B-240` へ改番。Step 1 = `B-185` 本体の `main` 統合後に正式着手）  
状態: **計画案（Step 2・B-185 統合後着手）**  
対象モジュール: `fugu-cooking`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`  
ユーザー確定方針（2026-12-12）: Step 2 で `/cook` Companion 石造り UI＋`/menu` 統合＋AI 24×24/3D 自動生成（無料 10 回/日・超過後 500C/回 SINK・config 差し替え前提）＋自作 PNG アップロード暗転ゼロ描画を一括実装する。  
前提プロトタイプ: Round 6〜8（24×24 ドット絵 × 八角形プリセット器＆AIボクセル3D、6品ストレステスト合格済み）

---

## 1. ゴール / 非ゴール

### ゴール
1. **料理完成後の非ブロッキング 3 択導線**:
   - AI創作料理はまず既存のお椀／既定器で即完成（キャッシュ済み見た目があれば 0ms・クォータ消費なしで即反映）。
   - 完成チャットボタン（`[見た目スタジオ]` / `[AIで見た目生成]` / `[自作PNG登録]`）および `/cook art` コマンドから見た目を選べる。
2. **AI 見た目対生成（`gemini-4-hydrogen-high` via local `agy harness bus` `http://127.0.0.1:28895/v1`）**:
   - 1 リクエストで **24×24 ピクセルアイコン** と **八角形プリセット器＋最大 32 パーツ（`box` / `disc`）3D ボクセルモデル** を配色完全同期で対生成する。
   - 器プリセット 8 種（`board`［寿司下駄／カフェ木ボード自動分岐］・`plate`・`ramen`・`skillet`・`donabe`［脚なし和風土鍋］・`cauldron`［4本脚黒鉄大釜］・`parfait`・`none`）を Round 8 ジオメトリ仕様 1:1 で再現する。
   - 任意の OpenAI 互換エンドポイントへ `config.yml`（`ai.visual.*`）から差し替え可能。ループバック接続時は API キー未設定でも安全動作し、非ループバック時はキー必須とする。
   - クォータ制御: 1日 10 回・30 秒 CD・1 料理 1 回無料リロール・同一レシピキャッシュ一致は 0 消費・失敗時はクォータ返還。
3. **自作 PNG テクスチャアップロード（案A 自動縮小＋AI 3D 化）**:
   - Companion ゲーム内画面（`CookingArtStudioScreen`）から **ドラッグ＆ドロップ / フォルダ一覧選択 / OS ファイル選択** で透過 PNG をアップロード可能にする。
   - サーバー側で厳密検証（PNG マジック・展開前寸法上限 2048×2048・64 KiB 上限・メタデータ除去再エンコード）を実施し、`16×16` / `24×24` / `32×32` はドットそのまま採用、**32×32 超は自動で 32×32 以下へ縮小（案A）**して保存する。
   - 1 人上限 30 件（自作一覧から再利用・削除可能）。OP 即時削除コマンド `/cook art delete <visual_id>` で全オンラインクライアントから即時除去する。
   - 3D 未生成の自作 PNG は **選択した 3D 器プリセット＋自作 PNG の厚み付き立体プレート** として表示し、ボタン 1 つで **`この絵からAIで3D化`** できる。
4. **リロード暗転ゼロの Companion 動的描画（Vanilla / Sodium / Iris 互換）**:
   - **2D（インベントリ・ホットバー・チェスト GUI・`/cook ai` 図鑑）**: `GuiGraphicsExtractor` Mixin により `DynamicTexture`（`FilterMode.NEAREST`）で即描画。
   - **3D（食卓 `ItemDisplay`・1 人称手持ち・3 人称手持ち・ドロップ `ItemEntity`）**: 事前ベイク済み `QuadList`（`entityCutout` + `entityTranslucent`、カスタム GLSL ゼロ、144fps）で即描画。
   - 全オンライン Companion プレイヤーへ `fugu:cooking_s2c` でリアルタイム配信し、リソースパック再読込暗転を一切発生させない。
5. **MC UI デザインシステム（案C `/menu` 準拠）**:
   - `CookingArtStudioScreen` は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（`McUiPalette` / `McGuiChrome` / 非ネオン / コンパクト浮遊ウィンドウ / 360°回転プレビューステージ）に完全準拠する。

### 非ゴール
- 定番 30 種料理のバランス・レシピ・バフ上限（`c-2`）や既存 `FuguCooking3D.zip` モデルは破壊しない。
- 本番サーバー（`26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/` は触れない。
- 作業ブランチでは `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` を編集しない。

---

## 2. 確定仕様・数値テーブル

| 項目 | 確定値 |
|---|---|
| **既定 AI 見た目生成先** | `http://127.0.0.1:28895/v1` / `gemini-4-hydrogen-high`（`reasoning-effort: high`, `timeout-seconds: 90`, `max-concurrent: 2`） |
| **AI 見た目生成上限** | 1 日 **10 回**（JST 日次）・**30 秒 CD**・**1 料理 1 回無料リロール**・キャッシュ再利用 0 消費・失敗時消費なし |
| **自作 PNG 規格（案A）** | 透過 PNG・上限 **64 KiB**・1 人 **30 件**。`16×16`/`24×24`/`32×32` は原寸採用、32×32 超は自動縮小して 32×32 以下へ正規化 |
| **自作 PNG 3D 表現** | 選択した器プリセット（8種）＋自作 PNG 立体プレート（厚み付き）／ボタン 1 つで AI 3D ボクセル化 |
| **器プリセット（8種）** | `board`, `plate`, `ramen`, `skillet`, `donabe`, `cauldron`, `parfait`, `none` |
| **モデレーション** | `/cook art delete <visual_id>`（OP は全作品即時削除＋全クライアント即時退避、本人は自作削除可） |
| **プロトコルチャネル** | `fugu:cooking_s2c`（`FCK1` v1、最大 128 KiB）／ `fugu:cooking_c2s`（`FCA1` v1、チャンク最大 16 KiB 生バイトで MC 32 KiB 制限を安全回避） |
| **PDC 契約追記** | `fugu_cooking:visual_id`（STRING、任意上書きキー `u_<16hex>`）。未設定時は既存 `fugu_cooking:ai_combo_hash` を `ai:<hash>` として自動参照 |

---

## 3. 永続化・アーキテクチャ契約

1. **SQLite（`plugins/FuguCooking/cooking.db`）追加テーブル／カラム**:
   - `dish_visuals`: `visual_key TEXT PRIMARY KEY`, `source TEXT` (`ai`|`custom`), `owner_uuid TEXT`, `owner_name TEXT`, `dish_name TEXT`, `combo_hash TEXT`, `png_bytes BLOB`, `png_width INT`, `png_height INT`, `vessel TEXT`, `vessel_color TEXT`, `vessel_rim_color TEXT`, `fill_color TEXT`, `voxel_json TEXT`, `revision INT`, `reroll_count INT`, `created_at INT`, `updated_at INT`
   - `ai_visual_daily_usage`: `(player_uuid, day_key)` PK, `count INT`, `last_used_ms INT`
   - `placed_feasts`: `visual_id TEXT NOT NULL DEFAULT ''`（自動マイグレーション）
2. **モジュール分離（他レーン競合極小化）**:
   - `fugu-cooking`: `dev.fugu.cooking.visual.*`（クライアント・プロンプト・検証・PNG リサイズ・サービス・Companion ブリッジ・プロトコルコーデック）＋既存クラスへの最小接続。
   - `fugu-companion-client`: `dev.fugu.companion.client.cooking.*`（プロトコルコーデック・モデル・Round 8 忠実 3D ジオメトリ＆立体 PNG プレートビルダー・クライアント状態・ソフト 3D プレビューラスタライザ）。
   - `fugu-companion-fabric`: `dev.fugu.companion.fabric.client.cooking.*`（ネットワーキング・GPU テクスチャ＆3D メッシュキャッシュ・スタジオ画面・5 専用 Mixin）＋`FuguCompanionClient.java` / `fugu-companion.client.mixins.json` への最小登録のみ。

---

## 4. 実装・検証計画

1. **Wave 1**: `fugu-cooking` サーバー基盤（DB スキーマ・設定・AI 見た目生成クライアント＆Round 8 プロンプト・PNG 厳密検証＆自動リサイズ・クォータ/リロール管理・プロトコル＆ブリッジ・`/cook art` コマンド・食卓/図鑑連携・単体テスト）。
2. **Wave 2**: `fugu-companion-client`（プロトコルコーデック・Round 8 3D ボクセル＋立体 PNG プレートジオメトリ・状態キャッシュ・単体テスト）。
3. **Wave 3**: `fugu-companion-fabric`（`fugu:cooking_*` ネットワーキング・`DynamicTexture`＋3D メッシュキャッシュ・5 専用 Mixin・案C 準拠 `CookingArtStudioScreen`・単体テスト）。
4. **Wave 4**: 全対象モジュール単体テスト PASS・ビルド（`:fugu-cooking:jar` / `:fugu-companion-fabric:remapJar`）・独立パトロール。
5. **Wave 5**: 検証スロット（`slot-2` / `slot-3`）配備 → ライブテスト 2 回連続 PASS（実 `gemini-4-hydrogen-high` 疎通＋自作 PNG アップロード＋削除＋再起動永続化）→ 実 Fabric クライアント（`clientBot`）スクショ撮影＆独立 Visual QA。
6. **Wave 6**: `main` 順次マージ＆後片付け・本計画書 `CLOSED` 化。

---

## 5. 完了条件

- [ ] `:fugu-cooking:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` 全 PASS
- [ ] 独立コードパトロール PASS（P0: 0 / P1: 0）
- [ ] ライブテスト `b214-cooking-visual` 2 回連続 PASS（実 AI 生成・自作 PNG 自動リサイズ・OP 削除・再起動永続化・残留エンティティ 0）
- [ ] 実クライアントスクショ証拠付き独立 Visual QA PASS（2D インベントリ/ホットバー・3D 食卓/手持ち・自作 PNG 立体プレート・スタジオ画面）
- [ ] `main` マージ・`STATUS.md` / `NEXT-CONTEXT.md` 更新・本計画書 `CLOSED` 化
