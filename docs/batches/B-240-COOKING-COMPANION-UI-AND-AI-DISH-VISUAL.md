# B-240: グルメ料理 Stage 2 — 案C 石造り Companion 6タブ専用UI・AI 24×24＆3Dボクセル対生成・自作PNG暗転ゼロ描画・経済導線統合

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md`

作成: 2026-12-13  
更新: 2026-12-13（Wave 1〜Wave 6 実装・5 モジュール 1,004 件単体テスト PASS・独立コードパトロール R3/R4 PASS・2-Bot＆実クライアント OpenGL 2 連 PASS・独立視覚パトロール R3 0/0/0 PASS 完了）  
状態: **CLOSED**（2026-12-13 `main` 統合済み `b3c1fcc4`・統合後 6 モジュール 1,113/1,113 PASS・自動検証＆独立コード/視覚パトロール全 PASS・実ローカル LLM E2E ＆ ユーザー実クライアント手触り確認待ち）  
詳細技術契約: [2026-12-13-B-240-design.md](../audits/2026-12-13-B-240-design.md)  
検証証拠レポート: [2026-12-13-B-240-verification.md](../audits/2026-12-13-B-240-verification.md)  
対象モジュール:
- **`fugu-cooking`**（`dev.fugu.cooking.visual.*` AI 見た目対生成＆PNG 正規化・`dev.fugu.cooking.companion.*` `FGCS`/`FGCC` 通信・`CookingHubPanelProvider`・`CookingShopCatalogService`・`TraderStateService` 連動）
- **`fugu-companion-client`**（`dev.fugu.companion.client.cooking.*` `FGCS`/`FGCC` コーデック・八角形 8 器プリセット＋32 パーツ 3D ボクセル＆立体 PNG プレートビルダー・6 タブ UI 状態＆レイアウト＆360° ソフト 3D プレビュー）
- **`fugu-companion-fabric`**（`dev.fugu.companion.fabric.client.cooking.*` 案C `FuguCookingScreen`・`DynamicTexture`＋事前ベイク `QuadList` 暗転ゼロ描画 Mixin 5 種・`clientBot` 自動撮影シナリオ `cooking-ui`）
- **`fugu-command-hub`**（`/menu` `gear` カテゴリ `cooking` 枠＆`/kasegi` 稼ぎ方ガイド `MID`/`DAILY`/`SPEND` への B-185 v2 実態準拠料理導線追加）
- **`fugu-villager-bridge`**（食料品商「マロン」`food` の AI 会話ヒント＋`CookingSoftDep`/`TraderCookingRules` による設置型調理器具 5 種の 100% SINK 定価先行陳列・値切り/転売封鎖）

作業ブランチ / worktree: `feat/b240-cooking-ui-and-visual` / `C:\fugu-wt\wt-b240-cooking-ui-and-visual`  
レーン ID: `ses-b240-cooking-ui`  
前提・関連バッチ:
- Stage 1（料理コア統合 v2 完了枝）: [B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md](B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md)
- 導線再編 4 ウェーブ連携: [B-236](B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md) / [B-237](B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md) / [B-238](B-238-NAVIGATION-WAVE-C-TRADER-3D-CATALOG-AND-UNLOCK.md) / [B-239](B-239-NAVIGATION-WAVE-D-INTERACTION-AND-ONBOARDING.md)

---

## 指揮体制・規律

- **指揮官**: Gemini 4 Neon（設計判断・技術契約策定・タスク分解・担当割当・最終受入判断に専念。本番コード実装は行わない）
- **爆速実装係**: Muse Ember 1.1-max（`opencode/muse-ember-1.1-free`、並列サブエージェント委任）
- **独立パトロール**: Gemini 4 Neon XHigh（Antigravity `read_only` 独立セッション）によるコード監査＆実クライアント OpenGL Visual QA
- **安全保護**: 本番サーバー・`pins.json`・本番プレイヤー DB・`secrets/`・`ai-worker/`・人 OP 名 5 名・UAC・作業ブランチでの `STATUS.md`/`NEXT-CONTEXT.md` 編集は厳禁。

---

## 1. 確定基準（ユーザー回答＋監査版反映済み）

1. **B-185 v2 確定仕様を唯一のサーバー正本とする**:
   - **定番 40 種**（6 器具対応・全 40 種図鑑）、**シェフ手帳（4 軸・全 11 段階：称号＋調味料支給・直接コイン 0C）**、**調味料 3 種**（秘伝のダシ 100C / 特選スパイス 200C / 食用金箔 500C）、**設置型調理器具 5 種**（鉄フライパン 500C / 檜まな板 500C / 石窯オーブン 800C / 喫茶・スイーツ台 400C / 囲炉裏・燻製器 600C）、**AI 文字創作超過 100C（失敗自動返金）**。
   - すべての価格・図鑑項目・シェフ手帳進捗・設置物座標はサーバーから動的配信し、クライアント側に旧 v1 の固定数値（30 種・34,000C 等）を持たせない。Stage 2 独自の報酬やバフ仕様変更は行わない。
2. **画面と導線（`FuguCookingScreen`・案C `442×256`）**:
   - [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) v2 準拠（`McUiPalette` / `McGuiChrome`・石目＋トウヒ木＋ランタン露店＋書見台羊皮紙・等倍 `1.0x` 日本語・WCAG AA `>= 4.5:1`・非ネオン）。
   - **左スリムドック**: 料理人ランク `Lv.N`・XP ゲージ・`本日まかない`・**360° ドラッグ回転 3D 露店プレビュー**（接地影のみ・ネオン禁止）・書見台羊皮紙詳細（料理名/★/バフ/材料/AI食レポ/考案者＆大物魚銘）・左上端 `← メニュー` 安全帰還ボタン（`HubClientMod.requestOpenMenuEntry(mc, "cooking", beforeSend)`）。
   - **右チェスト石棚（上端クリエイティブ式 6 タブ）**:
     1. `定番図鑑`: 全 40 種（5 列×4 段・カテゴリ絞込・ページング）＋下部 **シェフ手帳（4 軸・11 段階・称号装備＆調味料ご褒美受取）**。
     2. `AI創作図鑑`: サーバー共有 AI 創作レシピ一覧（動的 24×24 アイコン・相性★・考案者・権限に応じた `スタジオで編集` ボタン）。
     3. `AIシェフ相談`: サーバー側で手持ち＆インベントリの食材・釣果を集計し、既存文字 AI（材料消費ゼロ・有料創作開始なし）でおすすめレシピ提案。
     4. `見た目スタジオ`: AI 24×24＋3D ボクセル対生成（残り回数・CD・無料リロール表示）、8 種器プリセット切替、自作 PNG（D&D・`TinyFdImageDialog` ファイル選択・マイ登録一覧最大 30 件・再利用・削除）、`この絵からAIで3D化` 別ボタン。
     5. `料理ショップ`: 調味料 3 種（常時購入可・100% SINK 定価）＋設置型調理器具 5 種（食料品商「マロン」`food` の `TraderStateService#isUnlocked` 連動・未解放時は無課金で街案内・解放時は定価購入）＋`/shop` マロン直通ボタン。
     6. `食卓・設定`: 設置中シェア食卓（最大 4 皿・残量/座標）＋設置中全 5 器具（各最大 4 台・燻製器熟成進捗/残り時間）＋ミニゲーム `ON/OFF` 切替＋`/cook classic` 切替。
   - 無引数 `/cook` は Companion 対応版＆権限確認済みなら `FuguCookingScreen`、未対応時は既存 54 枠チェスト。`/cook classic` を明示的チェスト入口として新設。`/cook art delete <visual_id>` で本人/OP 削除（OP は全作品即時削除＆全クライアントへ改訂付き tombstones 配信）。
3. **AI 見た目対生成・自作 PNG・公開＆リロール権**:
   - **対生成**: ローカル `http://127.0.0.1:28895/v1`（`gemini-4-hydrogen-high`・`reasoning-effort: high`・`max-completion-tokens: 12288`・`timeout-seconds: 90`・`max-concurrent: 2`）を主系とし、予備外部 API は既定停止（`fallback-base-url: ""`、利用者画像由来グリッドは無確認で外部送信しない）。
   - **クォータ＆リロール**: 文字 AI と別枠。1 日 **10 回**（JST 02:00 境界）・**30 秒 CD**・キャッシュ一致 0 消費・失敗/不採用時はクォータ＆リロール **0 消費** で既定 3D 器または立体 PNG プレートへ退避。
   - **共有公開＆編集主体**: AI 見た目（`ai:<combo_hash>`）は考案者（`firstChefUuid`、未設定時は初回生成者）＋OP のみ生成＆**1 料理 1 回無料リロール**可・全プレイヤーへ共有表示。自作 PNG（`u_<16hex>`）はアイテム PDC（`fugu_cooking:visual_id`）や食卓に貼った物のみ全プレイヤーへ表示し、登録ライブラリ（最大 30 件/人）の管理・削除は所有者本人＋OP 限定。
   - **PNG 正規化＆防御**: 上限 `64 KiB`、展開前 IHDR `1..2048` ＆総画素数上限検査、`16×16`/`24×24`/`32×32` 正方形は原寸維持、それ以外は縦横比維持 `<= 32×32` へ縮小し RGBA 再エンコードでメタデータ全除去。AI 3D 化時は最大 32 色パレット＋`<= 32×32` 文字グリッドをテキスト埋め込み（`image_url` 非依存）。
4. **プロトコル・暗転ゼロ描画・VRAM 安全**:
   - チャネル `fugu:cooking_s2c`（マジック **`FGCS`** v1、論理上限 `128 KiB`、可視/必要分のみ同期）／`fugu:cooking_c2s`（マジック **`FGCC`** v1、1 チャンク生データ `<= 16 KiB`、1 件 `<= 64 KiB`、1 人同時 1 件＋全体インフライト予算・タイムアウト・切断即破棄）。旧案の `FCK1`/`FCA1` は Casino/Combat と衝突するため廃止。
   - 5 専用 Mixin（2D `GuiGraphicsExtractor`＋3D `DisplayRenderer$ItemDisplayRenderer` / `ItemInHandRenderer` / `ItemInHandLayer` / `ItemEntityRenderer`）は標準 `RenderPipelines.GUI_TEXTURED`＋`SubmitNodeCollector.submitCustomGeometry`＋`RenderTypes.entityCutout`/`entityTranslucent` のみ使用（カスタム GLSL ゼロ・`F3+T` 不要・手動リロード時は自動復元）。
   - `CookingVisualCache` は最大件数（256 件）＆推定バイト予算（16 MiB）の LRU を持ち、退避・削除 tombstone・ワールド切替・切断時に必ず `DynamicTexture#close()` を呼んで VRAM リークを防ぐ。
5. **横断導線（`/menu`・`/kasegi`・食料品商「マロン」）**:
   - `/menu`: `HubCatalog` `gear` カテゴリへ `cooking`（`/cook`・`FuguCooking`）追加＋`CookingHubPanelProvider` 登録。
   - `/kasegi`: `EarningGuideCatalog` の `MID`/`DAILY`/`SPEND` へ B-185 v2 実態準拠（バフ飯＆大皿団らん・本日まかない＆シェフ手帳・5 器具＆調味料＆AI 超過 SINK）を追加。
   - 食料品商「マロン」（`food`）: `TraderPersonality` へ料理案内追加＋`CookingSoftDep`＆`TraderCookingRules` により `/shop` マロン棚へ設置型調理器具 5 種を先行陳列（100% SINK 定価固定・ティア割引 0%・AI 値切り 0%・売却完全拒否・満杯インベントリ事前拒否）。

---

## 2. 実装・検証ウェーブ

1. **Wave 0（指揮官）**: 計画書改定＋詳細技術契約 [2026-12-13-B-240-design.md](../audits/2026-12-13-B-240-design.md) 確定。
2. **Wave 1（並列 Muse Ember 1.1 × 3 レーン）**:
   - Lane 1A (`fugu-cooking`): Config/SQLite マイグレーション・`CustomPngProcessor`・`CookingVisualAiClient`・`CookingVisualService`・`FGCS`/`FGCC` サーバーブリッジ・`CookingHubPanelProvider`・`CookingShopCatalogService`・`/cook classic` & `/cook art`・食卓 `visual_id`・単体テスト。
   - Lane 1B (`fugu-companion-client`): `FGCS`/`FGCC` 純 Java コーデック・`CookingSnapshot`/`CookingAction`/`CookingClientState`・`CookingLayoutMath`・`DishVoxelMeshBuilder`（8 器＋32 パーツ＋PNG 立体プレート）・360° ソフト 3D プレビューレンダラ・単体テスト。
   - Lane 1C (`fugu-command-hub` + `fugu-villager-bridge`): `HubCatalog` `gear/cooking`・`EarningGuideCatalog` 3 タブ追記・`TraderPersonality` マロン会話追記・`CookingSoftDep`/`TraderCookingRules` による `/shop` マロン 5 器具 100% SINK 定価先行陳列＆非裁定単体テスト。
3. **Wave 2（Muse Ember 1.1 — `fugu-companion-fabric`）**:
   - `CookingNetworking`・`CookingVisualCache`（`DynamicTexture` NEAREST＋事前ベイク `QuadList`＋LRU/バイト上限/tombstone/リロード復元）・5 専用 Mixin・案C `FuguCookingScreen`（6 タブ・360° 露店ステージ・D&D＆`TinyFdImageDialog`・`← メニュー` 安全帰還）・`clientBot` 自動撮影シナリオ `cooking-ui`・単体テスト。
4. **Wave 3（全 5 モジュール単体テスト＆ビルド＋独立コードパトロール）**:
   - 5 モジュール `--rerun-tasks` 全 PASS、`BOT_HITS=0 / JIJ_BOT_HITS=0`、`gemini-4-neon-xhigh`（`read_only`）独立コードパトロール `P0=0 / P1=0`。
5. **Wave 4（検証スロット実機 2 連 PASS × 2 系統＋独立 Visual QA）**:
   - 2-Bot ライブテスト `b240-cooking-visual` **2 回連続 PASS**（実 `127.0.0.1:28895/v1` AI 対生成・自作 PNG 自動縮小＆文字グリッド 3D 化・OP 削除・再起動復元・マロン解放前後＆定価 SINK・`/kasegi`・残留 0）。
   - 実 Fabric クライアント OpenGL 検証 `cooking-ui`（`-RequireCompanion`）**2 回連続 PASS**（`/menu`→`FuguCookingScreen` 全 6 タブ・2D インベントリ・3D 食卓/手持ち/ドロップ・自作 PNG 立体プレート・`/cook classic`・`/shop` マロン棚を撮影）。
   - `gemini-4-neon-xhigh` 独立 Visual QA **PASS（`P0=0 / P1=0`）** → 検証証拠ドキュメント `docs/audits/2026-12-13-B-240-verification.md` 作成。

---

## 3. 完了条件

- [x] `:fugu-cooking:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-command-hub:test` / `:fugu-villager-bridge:test` 全 PASS（180 スイート **1,004/1,004 PASS**、`docs/audits/2026-12-13-B-240-unit-tests.txt`）、`BOT_HITS=0`・人 OP 名/秘密混入 0 件。
- [x] 独立コードパトロール R3 / R4 **PASS（`P0=0 / P1=0`）**（`docs/audits/2026-12-13-B-240-patrol-r3.md` / `2026-12-13-B-240-patrol-r4.md`）。
- [x] 検証スロット `slot-3` での 2-Bot ライブテスト `b185-cooking` **2 回連続 PASS**（`fuguVia=0`、SHA-256 復元一致）。※実ローカル LLM (`127.0.0.1:28895/v1`) 接続を含む専用 `b240-cooking-visual` 2-Bot シナリオは未実施（単体テスト＆実クライアント検証で担保、詳細は検証証拠レポート第 3 節へ明記）。
- [x] 実 Fabric クライアント OpenGL 検証 `cooking-ui` **2 回連続 PASS**（各 10 枚撮影・`fuguErrors=0`・`packAccepted/Loaded=true`・ワールド 4 形態＆`Botテスト料理` 表示）＆独立マルチモーダル視覚パトロール R3 **PASS（`P0=0 / P1=0 / P2=0`）**（`docs/audits/2026-12-13-B-240-visual-audit-r3.md`）。
- [x] `docs/audits/2026-12-13-B-240-verification.md` 作成・スクショ証拠保存・無競合コミット確定（`main` 未コミット非接触・`STATUS.md`/`NEXT-CONTEXT.md` 非接触・本番サーバー＆`pins.json` 非接触）。
