# B-240: グルメ料理 Stage 2 — 案C 石造り Companion 6タブ専用UI・AI 24×24＆3Dボクセル対生成・自作PNG暗転ゼロ描画・経済導線統合

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md`

作成: 2026-12-13  
状態: **計画**（ユーザー全項目確定済み・Stage 1 `B-185` の `main` 統合後に着手）  
対象モジュール:
- **`fugu-cooking`**（`dev.fugu.cooking.visual.*` AI 見た目対生成＆PNG 正規化・`dev.fugu.cooking.companion.*` `FCK1`/`FCA1` 通信・`HubPanelProvider`・`TraderEquipmentProvider` 連携）
- **`fugu-companion-client`**（`dev.fugu.companion.client.cooking.*` コーデック・八角形 8 器プリセット＋32 パーツ 3D ボクセル＆立体 PNG プレートメッシュビルダー・6 タブ UI 状態＆ソフト 3D プレビュー）
- **`fugu-companion-fabric`**（`dev.fugu.companion.fabric.client.cooking.*` 案C `FuguCookingScreen`・`DynamicTexture`＋事前ベイク `QuadList` 144fps 暗転ゼロ描画 Mixin 5 種）
- **`fugu-command-hub`**（`/menu` `gear` カテゴリ `cooking` 枠＆`/kasegi` 稼ぎ方ガイド 3 タブへの料理導線追加）
- **`fugu-villager-bridge`**（食料品商「マロン」`food` の AI 会話ヒント・調理器具解放連動ハイブリッド販売整合）

推奨ブランチ / worktree: `feat/b240-cooking-ui-and-visual` / `fugu-wt/wt-b240-cooking-ui-and-visual`  
推奨レーン ID: `ses-b240-cooking-ui`  
前提・関連バッチ:
- Stage 1（料理コア統合）: [B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md](B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md)
- 導線再編 4 ウェーブ連携: [B-236](B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md)（`/menu` `gear` `cooking` 枠＆`H` キー）、[B-237](B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md)（共通 `← メニュー` デバウンス安全部品＆バニラかまど右横チップ）、[B-238](B-238-NAVIGATION-WAVE-C-TRADER-3D-CATALOG-AND-UNLOCK.md)（食料品商マロン 3D 調理器具集約＆`TraderStateService#isUnlocked` 連動）
- 前提プロトタイプ資産: Round 6〜8（24×24 ドット絵 × 八角形プリセット器＆AI ボクセル 3D、6 品ストレステスト合格仕様）

---

## 1. ゴール / 非ゴール

### ゴール
1. **`/cook` 丸ごと案C 石造り＋木目 Companion 専用UI（`FuguCookingScreen`）へ全面刷新**:
   - [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) v2（`McUiPalette` / `McGuiChrome`・`442×256` 論理 px・非ネオン・全 `1.0x` 日本語・WCAG AA `>= 4.5:1`）に完全準拠した浮遊 2 コンテナ画面 `FuguCookingScreen` を新設する。
   - 左スリムドック（木造キッチン露店＆ランタン暖光 **360° 回転 3D プレビューステージ**＋書見台羊皮紙インスペクタ）と、右チェスト石棚（上端一体型クリエイティブ式 **6 タブ**: `定番図鑑` / `AI創作図鑑` / `AIシェフ相談` / `見た目スタジオ` / `料理ショップ` / `食卓・設定`）へ全機能を集約する（2-Bot 自動検証・後方互換用に `/cook classic` 54 枠チェストも維持）。
   - AI 創作料理の完成時は既存の既定器でノンブロッキング即完成（キャッシュ一致時は 0ms・クォータ 0 消費で見た目即反映）とし、完成チャットボタン（`[見た目スタジオ]` / `[AIで見た目生成]` / `[自作PNG登録]`）または `FuguCookingScreen` タブ 4 から自在に見た目を設定できる。
2. **AI 24×24 アイコン＆3D ボクセル対生成（`agy harness bus` 主系＋多段フォールバック）**:
   - 主系 `http://127.0.0.1:28895/v1`（ローカル `agy harness bus` / `gemini-4-hydrogen-high`、`reasoning-effort: high`）への 1 リクエストで、**24×24 ピクセルアイコン** と **八角形器プリセット 8 種（`board` / `plate` / `ramen` / `skillet` / `donabe` / `cauldron` / `parfait` / `none`）＋最大 32 パーツ（`box` / `disc`）3D ボクセルモデル** を配色完全同期で対生成する。
   - `config.yml` の `ai.visual.*`（予備 `fallback-base-url` / `fallback-model` / `fallback-api-key-file` 含む）を `CookingConfig.fromConfig` で完全読込し、ローカルバス不通時は予備外部 API（Kimi / Sarashina 等）へ自動フェイルオーバー、さらに失敗・未設定時は **クォータ・無料リロール枠を一切消費せず** 既存器モデル／立体 PNG プレートへ安全退避する。
3. **自作透過 PNG アップロード＆「文字ピクセルグリッド変換」による確実な AI 3D ボクセル化**:
   - `FuguCookingScreen` の `見た目スタジオ` タブから **ドラッグ＆ドロップ / OS ファイル選択 / マイ登録一覧（上限 30 件）** で透過 PNG を登録・再利用・削除できる。
   - サーバー側で厳格検証（PNG シグネチャ・展開前 IHDR 寸法上限 `2048×2048` による展開爆弾防御・上限 `64 KiB`・メタデータ除去再エンコード）を行い、`16×16` / `24×24` / `32×32` はドット原寸採用、**32×32 超は自動で 32×32 以下へ縮小** して保存する。
   - **`ag-local-bridge` テキスト専用仕様への完全適合**: `harness_bus/bridge.py` が `image_url` 画像添付を省略する仕様に対応し、サーバー側で正規化済み 32×32 以下 RGBA 画像を **「減色パレット表（最大 32 色 `#RRGGBBAA`）＋文字ピクセルグリッド（最大 32×32 文字）」** のテキストへシリアライズしてプロンプト送信する。これにより Vision 非対応経路でもドット絵と完全一致する AI 3D ボクセル化（`この絵からAIで3D化` ボタン）を実現する。
   - OP 即時モデレーション `/cook art delete <visual_id>` により、問題画像を DB および全オンラインクライアント画面・食卓から即時退避できる。
4. **リロード暗転ゼロ・144fps Companion 動的描画（Vanilla / Sodium / Iris 互換）**:
   - **2D（インベントリ・ホットバー・チェスト GUI・`FuguCookingScreen` 棚）**: `GuiGraphicsExtractor` Mixin により `DynamicTexture`（`FilterMode.NEAREST`）で即描画。
   - **3D（シェア食卓 `ItemDisplay`・1 人称手持ち・3 人称手持ち・ドロップ `ItemEntity`）**: 事前ベイク済み `QuadList`（`entityCutout` + `entityTranslucent`、カスタム GLSL ゼロ、144fps）で即描画。
   - 全オンライン Companion クライアントへ `fugu:cooking_s2c` でリアルタイム配信し、リソースパック再読込の暗転フリーズを一切発生させない。
5. **`/menu`・`/kasegi`・食料品商「マロン」（`food`）の横断生活導線統合**:
   - **`/menu`（`B-236` / `B-237` 整合）**: `HubCatalog` の `gear`（装備・クラフト・ペット）カテゴリに `cooking`（`/cook`・`FuguCooking`・Fail-Safe 動的表示）を統合し、`HubPanelProvider` インライン進捗要約と `McGuiChrome` 共通デバウンス安全 **`← メニュー`** 帰還ボタンを搭載する（バニラかまど/燻製器右横チップからの `/cook` 直行ともシームレス連携）。
   - **`/kasegi`（稼ぎ方ガイド）**: `EarningGuideCatalog` の `MID`（中盤・安定収入）/ `DAILY`（毎日 02:00 ルーティン）/ `SPEND`（コインの使い道）に、料理図鑑マイルストーン総額 `34,000 C`・本日のまかない XP 2 倍・レイド/ボス前のバフ飯＆調味料投資を追記する。
   - **食料品商「マロン」（`food`・`B-238` 整合）**: マロンの AI 会話プロファイルに基礎食材→料理鍋/フライパンへの案内を追加し、`B-238` 導入環境では `TraderStateService#isUnlocked(PlayerId, "food")` と連動したハイブリッド購入導線（マロン解放後は `/shop` でも `FuguCookingScreen` の `料理ショップ` タブでも 100% SINK 定価購入可・未解放時は街のマロン案内表示）に対応する。

### 非ゴール
- Stage 1（`B-185`）で確定した定番 30 種料理のレシピ・バフ上限キャップ・調理ミニゲーム判定ロジックの破壊的変更は行わない。
- 本番サーバー（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/` には触れない。
- 作業ブランチでは `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` を編集しない（`merge` 統合時のみ更新）。

---

## 2. 確定仕様・UI＆数値テーブル

### 2.1 `FuguCookingScreen`（`442×256` 論理 px・案C 2 コンテナ構成）

| 区画 / タブ | 確定レイアウト・機能仕様 |
|---|---|
| **左スリムドック（木造露店ステージ）** | 上部トウヒ木見出し（料理人ランク `Lv.N`・XP ゲージ・`本日まかない` 小札）＋中央ランタン暖光 **360° ドラッグ回転 3D ステージ**（接地影のみ・ネオン発光リング禁止）＋下部書見台羊皮紙（料理名・★品質・バフ効果・必要食材・AI 食レポ・初代考案者＆大物魚銘）＋左上端 `← メニュー` 安全帰還ボタン |
| **タブ 1: `定番図鑑`** | 全 30 種（5 列×4 段の高密度凹みスロット棚＋上部カテゴリ絞込ピル）＋図鑑マイルストーン報酬進捗バー（10種 `1,000 C` / 20種 `3,000 C` / 30種 `10,000 C` / 全★3 `20,000 C`＋称号） |
| **タブ 2: `AI創作図鑑`** | サーバー共有の発見済み AI 創作料理棚（動的 24×24 ドットアイコン即時描画・初代考案者・相性★・選択中料理の `スタジオで見た目編集` ボタン） |
| **タブ 3: `AIシェフ相談`** | プレイヤー手持ち＆インベントリ内の食材・釣果を自動集計して一覧表示し、ワンクリックで AI シェフのおすすめレシピ・相性ヒントを羊皮紙へ表示（既存 `ai` クォータ共有） |
| **タブ 4: `見た目スタジオ`** | 対象 AI 料理の見た目編集：① `AIで見た目生成`（残り回数・CD・無料リロール表示）、② `自作PNG登録`（D&D 受付枠 / `ファイル選択` / マイ登録一覧 30 件・削除）、③ 8 種器プリセット切替＆`この絵からAIで3D化` ボタン |
| **タブ 5: `料理ショップ`** | 秘伝のダシ（`100 C`）・特選スパイス（`200 C`）・金箔トッピング（`500 C`）・鉄フライパン（`500 C`）の 100% SINK 購入＋食料品商「マロン」（`/shop` `food`）直通ボタン（`B-238` 解放連動対応） |
| **タブ 6: `食卓・設定`** | 自分の設置中シェア食卓（最大 4 皿・残量表示）・設置中フライパン（最大 4 台）のワールド座標確認、火加減ミニゲーム `ON/OFF` 切替 |

### 2.2 AI 見た目生成・自作 PNG・プロトコル確定数値

| 項目 | 確定値 |
|---|---|
| **AI 見た目主系接続先** | `http://127.0.0.1:28895/v1` / `gemini-4-hydrogen-high`（`reasoning-effort: high`, `max-completion-tokens: 12288`, `timeout-seconds: 90`, `max-concurrent: 2`） |
| **AI 見た目予備退避** | `ai.visual.fallback-base-url` / `fallback-model` / `fallback-api-key-file`（任意設定）。主系・予備とも失敗時は **クォータ＆無料リロール消費 0** で既定 3D 器モデルまたは立体 PNG プレートへ自動退避 |
| **AI 見た目生成クォータ** | 1 日 **10 回**（JST 02:00 または日次境界）・**30 秒 CD**・**1 料理 1 回無料リロール**・同一レシピキャッシュ一致は **0 消費** |
| **器プリセット（8 種）** | `board`（寿司下駄／木ボード自動分岐）, `plate`, `ramen`, `skillet`, `donabe`（脚なし和風土鍋）, `cauldron`（4 本脚黒鉄大釜）, `parfait`, `none` |
| **3D ボクセルパーツ上限** | 八角形器プリセット＋最大 **32 パーツ**（`box` / `disc`、座標・寸法クランプ＆非 NaN/Infinity 厳格検証） |
| **自作 PNG 規格** | 透過 PNG・上限 **64 KiB**・展開前 IHDR 上限 **2048×2048**・1 人最大 **30 件**。`16×16`/`24×24`/`32×32` は原寸維持、32×32 超は自動で `32×32` 以下へ縮小＋メタデータ完全除去再エンコード |
| **自作 PNG → AI 3D 化方式** | 正規化済み `<= 32×32` RGBA をサーバー側で **減色パレット表（最大 32 色）＋文字グリッド** に変換してテキストプロンプト埋め込み（`image_url` 非依存） |
| **プロトコルチャネル** | `fugu:cooking_s2c`（`FCK1` v1、最大 `128 KiB`）／ `fugu:cooking_c2s`（`FCA1` v1、1 チャンク生データ最大 `16 KiB` で MC 32 KiB 制限を安全回避） |
| **PDC 追加キー** | `fugu_cooking:visual_id`（STRING、任意上書きキー `u_<16hex>`。未設定時は `fugu_cooking:ai_combo_hash` を `ai:<hash>` として自動参照） |
| **モデレーション** | `/cook art delete <visual_id>`（OP は全作品即時削除＋全クライアント即時退避、プレイヤー本人は自作分の削除可） |

---

## 3. ロックした判断（永続化・セキュリティ・VRAM・他バッチ整合契約）

1. **SQLite スキーマ拡張（`plugins/FuguCooking/cooking.db` 無損失マイグレーション）**:
   - `dish_visuals`: `visual_key TEXT PRIMARY KEY`, `source TEXT NOT NULL` (`ai`|`custom`), `owner_uuid TEXT`, `owner_name TEXT`, `dish_name TEXT`, `combo_hash TEXT`, `png_bytes BLOB NOT NULL`, `png_width INT NOT NULL`, `png_height INT NOT NULL`, `vessel TEXT NOT NULL`, `vessel_color TEXT`, `vessel_rim_color TEXT`, `fill_color TEXT`, `voxel_json TEXT`, `revision INT NOT NULL`, `reroll_count INT NOT NULL DEFAULT 0`, `created_at INT NOT NULL`, `updated_at INT NOT NULL`
   - `ai_visual_daily_usage`: `player_uuid TEXT NOT NULL`, `day_key TEXT NOT NULL`, `count INT NOT NULL`, `last_used_ms INT NOT NULL`, `PRIMARY KEY (player_uuid, day_key)`
   - `placed_feasts`: `visual_id TEXT NOT NULL DEFAULT ''` カラムを `ALTER TABLE` で後方互換追加。
2. **セキュリティ・Wire Codec ＆ VRAM ライフサイクル契約（`B-222 Pair 1 / Pair 7 / B-231` 教訓準拠）**:
   - `FCA1` C2S アップロードはプレイヤー単位の同時進行 1 件・レート制限・総チャンク上限（`<= 64 KiB`）・タイムアウト＆`PlayerQuitEvent` での未完バッファ即時破棄を強制し、メモリ枯渇を防止する。
   - サーバー側 PNG デコード前に必ず先頭 24 バイトの PNG シグネチャ＋`IHDR` 幅・高さ（`1..2048`）をバイナリ直接検査してから `ImageIO.read` を呼び、巨大寸法 PNG による OOM（Decompression Bomb）を Fail-Closed で遮断する。
   - クライアント側 `CookingVisualCache`（`DynamicTexture`＋事前ベイク `QuadList`）は最大件数 LRU 上限（例: 256 件）を設け、LRU 退避時・`visual_id` 削除通知受信時・`DISCONNECT` / `AFTER_CLIENT_LEVEL_CHANGE` 時に必ず `DynamicTexture#close()` を呼んで GPU VRAM リークをゼロにする。
3. **`← メニュー` 安全遷移＆経済非裁定契約（`B-237` / `B-238` 整合）**:
   - `FuguCookingScreen` の `← メニュー` は `HubClientMod.requestOpenMenuEntry(mc, "cooking", () -> notifyServerCloseOnce())` の `beforeSend` コールバック契約を守り、デバウンス弾かれ時のワールド落下を起こさない。
   - 調味料 3 種・鉄フライパンの購入価格は `100% SINK` 定価固定（商人なじみ度・AI 値切り割引の対象外、かつ全商人売却不可）とし、`TraderCatalogTest` で裁定取引（無限コイン）が成立しないことを検証する。

---

## 4. 手順 / レーン分割

1. **事前準備**:
   - Stage 1（`B-185`）が `main` に統合済みであることを確認する。
   - `fugu-coord.ps1 status` / `check-main-clean` を実行し、`fugu-companion-*`・`fugu-command-hub`・`fugu-villager-bridge` を触る他稼働レーン（`B-231`・`B-236`〜`B-239` 等）との排他を確認してから専用 worktree `wt-b240-cooking-ui-and-visual` とレーン `ses-b240-cooking-ui` を登録する。
2. **Wave 1 — `fugu-cooking` サーバー側ビジュアル基盤＆Companion 双方向ブリッジ**:
   - `CookingConfig.fromConfig` の `ai.visual.*`（および `fallback-*`）完全読込、SQLite マイグレーション（`dish_visuals` / `ai_visual_daily_usage` / `placed_feasts.visual_id`）。
   - `CookingVisualAiClient`（`http://127.0.0.1:28895/v1` 主系＋予備 API フェイルオーバー＋クォータ保護退避、Round 8 8 種器＆32 パーツ JSON 厳格パーサ、PNG 減色パレット＋文字グリッド変換プロンプト生成器）。
   - `CustomPngProcessor`（IHDR 事前検証・64 KiB 上限・`<= 32×32` 自動縮小・メタデータ除去再エンコード・1 人 30 件上限）。
   - `FCK1` / `FCA1` コーデック＆チャンク受信、`/cook`（Companion 起動 / `/cook classic` 分岐）・`/cook art`（OP `delete` 含む）、食卓 `visual_id` 連携、単体テスト。
3. **Wave 2 — `fugu-command-hub` ＆ `fugu-villager-bridge` 横断生活導線**:
   - `HubCatalog` の `gear` カテゴリ `cooking` エントリ整合（`B-236` 先行済みの場合はそのまま活用し `CookingHubPanelProvider` インライン要約のみ接続）、`EarningGuideCatalog`（`/kasegi` 3 タブ）への料理ガイド追記。
   - 食料品商「マロン」（`food`）の AI 会話ヒント追記＆`TraderStateService#isUnlocked` ハイブリッド購入連携（`B-238` SPI 先行済みの場合は `TraderEquipmentProvider` 実装接続）、単体テスト。
4. **Wave 3 — `fugu-companion-client` 純 Java コーデック・3D メッシュ・UI 状態**:
   - `CookingProtocolCodec`（`FCK1` / `FCA1` 往復・境界異常防御）、`CookingClientState`（6 タブ状態・スタジオ状態）。
   - `DishVoxelMeshBuilder`（Round 8 忠実八角形器プリセット 8 種＋`box`/`disc` 32 パーツ頂点生成＋自作 PNG 厚み付き立体プレート生成＋360° ステージ用プレビューモデル）、単体テスト。
5. **Wave 4 — `fugu-companion-fabric` 案C `FuguCookingScreen` ＆ 144fps 暗転ゼロ描画**:
   - `CookingNetworking`、`CookingVisualCache`（`DynamicTexture` NEAREST＋事前ベイク `QuadList`＋LRU/切断 `close()`）。
   - 5 専用 Mixin（2D `GuiGraphicsExtractor`、3D `ItemDisplay` / 1P 手持ち / 3P 手持ち / ドロップ `ItemEntity` — カスタム GLSL ゼロ、Sodium/Iris 互換）。
   - 案C 石造り＋木目 `FuguCookingScreen`（`442×256`・左 360° 回転露店ドック＋右 6 タブ・D&D＆OS ファイル選択 PNG アップロード・`← メニュー` 安全帰還）＋`clientBot` 自動撮影シナリオ。
6. **Wave 5 — 単体テスト・ビルド・独立コードパトロール**:
   - 対象 5 モジュール単体テスト全 PASS、`BOT_HITS=0` / `JIJ_BOT_HITS=0` 確認、独立コードパトロール（`P0: 0 / P1: 0`）。
7. **Wave 6 — 実機ライブ検証 2 連続 PASS・実クライアント Visual QA・`main` 統合**:
   - 検証スロット（`slot-2` / `slot-3`）にてライブテスト `b240-cooking-visual` **2 回連続 PASS**（実 `127.0.0.1:28895/v1` AI 対生成・自作 PNG 自動縮小＆文字グリッド AI 3D 化・OP 削除・再起動永続化・`/kasegi`＆マロン導線・残留エンティティ 0）。
   - 実 Fabric クライアント（`-RequireCompanion`）で全 6 タブ＋2D インベントリ＋3D 食卓/手持ち＋自作 PNG 立体プレートを OpenGL 撮影し、独立 Visual QA **PASS（`P0: 0 / P1: 0`）** → `merge` リース経由で `main` 統合＆本計画書 `CLOSED` 化。

---

## 5. 完了条件

- [ ] `:fugu-cooking:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-command-hub:test` / `:fugu-villager-bridge:test` 全 PASS（かつ `BOT_HITS=0` / `JIJ_BOT_HITS=0`）。
- [ ] 独立コードパトロール **PASS（`P0: 0 / P1: 0`）**（PNG 展開爆弾防御・C2S チャンク上限・VRAM `DynamicTexture#close()`・`← メニュー` デバウンス安全・非裁定検証を含む）。
- [ ] 検証スロットでのライブテスト `b240-cooking-visual` **2 回連続 PASS**（実 AI 生成・PNG 自動リサイズ＆文字グリッド 3D 化・不通時クォータ非消費退避・OP 即時削除・再起動復元・残留エンティティ 0）。
- [ ] 実クライアント OpenGL スクショ証拠付き独立マルチモーダル Visual QA **PASS（`P0: 0 / P1: 0`）**（案C 石造り 6 タブ・非ネオン・WCAG AA・豆腐/見切れ 0・2D/3D 暗転ゼロ描画）。
- [ ] `docs/audits/YYYY-MM-DD-B-240-verification.md` 作成、`main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 更新・本計画書 `CLOSED` 化。

---

## 6. 実装チャットへの依頼文

```text
docs/batches/B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md に従って B-240（グルメ料理 Stage 2：案C 石造り Companion 6タブ専用UI FuguCookingScreen・AI 24×24＆3Dボクセル対生成・自作PNGアップロード＆文字グリッドAI 3D化・暗転ゼロ描画・/menu＆/kasegi＆食料品商マロン統合）を実装してください。
最初に AGENTS.md の並列ルールに従い fugu-coord.ps1 status と check-main-clean を確認し、B-185 が main 統合済みであることと他稼働レーン（fugu-companion-* / fugu-command-hub / fugu-villager-bridge）との非重複を確認したうえで専用 worktree（wt-b240-cooking-ui-and-visual）とレーン ses-b240-cooking-ui を作成してください。
Wave 1〜4 実装後、5 モジュール単体テスト全 PASS・独立パトロール（P0=0/P1=0）・空き検証スロットでのライブテスト 2 回連続 PASS・実クライアント OpenGL スクショ撮影＆独立 Visual QA PASS を通し、merge リース経由で main 統合まで完結させてください。本番サーバー・pins.json は非接触厳守。
```
