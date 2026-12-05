# B-145: ショップ専用 2 ペイン Companion UI・AI 自由交渉値切り・代表 3 商人 3D キャラデザ刷新（試作フェーズ）

- **状態**: **CLOSED PASS（試作フェーズ完了・2026-12-05 検証 PASS — 残り 6 人の 3D 展開はユーザー目視確認後に Phase 2 へ）** → [検証結果](../audits/2026-12-05-B-145-verification.md)
- **ユーザー確定仕様（2026-12-05 対話確認済み）**:
  1. **ショップ UI**: Fugu Companion 専用 2 ペイン画面（左：3D モデル実体プレビュー＋吹き出しセリフ＋自由交渉入力、右：商品一覧・購入・売却・納品・9 人ハブ／Mod 未導入・ボットは現行チェスト GUI へ自動フォールバック）。
  2. **左パネル表示**: **3D モデル実体プレビュー**（Minecraft 26.2 `GuiGraphicsExtractor.skin(Model.Simple, ...)` により、ワールド上の BetterModel と同一単一ソースの立体 3D モデルをドラッグ回転・視線追従・感情ポーズ付きで描画）。
  3. **会話・値切り方式**: **AI との自由テキスト交渉**（既存の OpenAI 互換 Kimi エンドポイント設定方式を踏襲。サーバー権威で割引率・機嫌・裁定下限を厳格クランプし、オフライン／キー不在時はキャラ性格別フォールバック交渉器へ安全切替）。
  4. **キャラデザ作り直し方針**: **代表 3 人試作 → 実機スクショ確認後に残り 6 人へ展開**
     - 代表 3 人: **旅商人 ポッケ (`general`)** / **闇市 ザン (`blackmarket`)** / **薬屋 リラ (`potion`)**
- **前提**: `B-140`〜`B-144`（Wave 0〜4 経済改修＆ショップ統合）CLOSED PASS。

---

## 1. 経済安全設計（絶対に壊さない不変条件）

1. **裁定・転売防止のハード価格下限（サーバー権威）**:
   - ティア割引（最大 8%）＋ AI 交渉割引（最大 `max-haggle-discount-bps: 1000`＝10%）を合算しても、**最終買値は必ず売却額より厳格に高く保つ**:
     - Oracle 品: `finalBuyUnitMinor >= ceil(oracleUnitMinor * 0.92)`（売却率 80% に対し最低 +12pt の安全マージン）
     - 固定価格品（バックパック・ポーション等）: `finalBuyMinor >= ceil(baseFixedMinor * 0.85)`（空バッグ 80% 買取より厳格に高い）
   - AI がプロンプトインジェクション等で異常値（例: 100% OFF や負数）を返しても、サーバー側で 1 ターンあたり `discount_delta_bps ∈ [-200, +400]`、当日累計 `bonusDiscountBps ∈ [-300, +1000]` に強制クランプする。
2. **交渉回数・機嫌・日次リセット**:
   - プレイヤー × トレーダー × 営業日（02:00 JST 区切り `TraderRestockService.dayKey`）単位で状態を永続化（`plugins/FuguVillagerBridge/haggle-state.yml` 原子的 tmp→replace 保存）。
   - 既定: 1 日最大 **4 ターン** / 初期機嫌 `50 + tier * 5`（0〜100）。機嫌が `<= 10` になると交渉決裂（当日ロック、最大 `+3%` 割高ペナルティまで）。
   - 1 プレイヤー同時 1 リクエスト制限＋クールダウン 2.5 秒＋最大同時 HTTP 6 本＋入力長 120 文字制限。
3. **秘密保護 & 既存凍結プロトコル不変**:
   - API キーはランタイムファイル（`ai.api-key-file` 既定 `../FuguDiscordHub/kimi-api-key.txt`）からのみ読取。ログ・エラー・コミットに一切出力しない。
   - 凍結チャネル（`HelloC2S` / `fugu:media_*` / `FCS1` / `FCI1` / `FCM1` / `FCA1` / `FCT1` / `FCR1`）は完全無変更。
   - 新規独立チャネル `fugu:shop_s2c`（`FSH1` v1）および `fugu:shop_c2s`（`FSA1` v1）を追加し、`player.getListeningPluginChannels().contains("fugu:shop_s2c")` で Companion 対応を自動判定。未対応クライアントは現行チェスト GUI をそのまま開く。

---

## 2. 代表 3 商人の 3D キャラデザ刷新仕様（単一ソース生成）

生成スクリプト: `distribution/spikes/villager-traders/v2/generate_v2_traders.py`  
出力先:
- BetterModel 用 `.bbmodel`（`128x128` 埋め込みテクスチャ＋`idle` アニメ付き）: `distribution/spikes/villager-traders/v2/models/{general,blackmarket,potion}.bbmodel`（検証 `26.2/plugins/BetterModel/models/` へ配置）
- Companion 3D プレビュー用単一ソース JSON＋PNG: `fugu-companion-fabric/src/client/resources/assets/fugu-companion/models/traders/{id}.json` および `textures/traders/{id}.png`
  - 代表 3 人（`general`, `blackmarket`, `potion`）は立体多パーツ v2 モデル。残り 6 人（`weapons`, `armor`, `food`, `ores`, `magic`, `blocks`）も v1 テクスチャ＋共通 3D ジオメトリを同梱し、全 9 人が 2 ペイン画面で破綻なく 3D 表示される状態を保証する。

### 代表 3 人のデザイン要件（各 25〜45 キューブ・陰影付き 128×128 ドットテクスチャ）
1. **旅商人 ポッケ（`general`）**:
   - つば広旅人帽（左つば跳ね上げ＋羽根飾り＋革帯）、首元クリーム色スカーフ（背中垂れ尾付き）、肩掛けベルト＆真鍮バックル＆小銭袋、**背中の巨大な多層バックパック（上に巻いた青緑の寝袋＋横に吊るした発光ランタン＋巻き物）**、親しみやすい栗髪前髪と明るい笑顔。
   - `traders.yml` の `general.model` を `"general"` に設定し、ワールド上でも BetterModel 専用モデルを適用。
2. **闇市 ザン（`blackmarket`）**:
   - 深い立体フード（頭巾の縁＋背中垂れ）、**右目の金色モノクル（片眼鏡＋鎖）**と鋭い紅色の左目、深紅裏地の立て襟＆片肩アシンメトリーマント、金縁コート、腰の隠し短剣柄＆紫発光小瓶、不敵な笑み。
3. **薬屋 リラ（`potion`）**:
   - **先端が曲がった立体魔女風とんがり帽（つば＋3 段円錐＋紫リボン＋水色クリスタル飾り）**、銀紫のサイドカール髪、クリーム色エプロン＆コルセット紐＆ベルスリーブ、**腰ベルトに吊るした 3 色の立体ポーション瓶（水色・翠・紅紫、コルク栓付き）**＋革サッチェル、好奇心旺盛な笑顔。

---

## 3. モジュール別実装レーン（非重複並列）

- **Lane A（3D モデル＆テクスチャ生成基盤）**: `distribution/spikes/villager-traders/v2/generate_v2_traders.py` 作成・実行、BetterModel 3 種 `.bbmodel` と Companion 全 9 種 JSON/PNG アセット生成＋検証。
- **Lane B（プロトコル契約＋サーバー橋渡し＋AI 自由交渉）**:
  - `fugu-companion-client`: `dev.fugu.companion.client.shop.*`（`ShopProtocolCodec`, `ShopSnapshot`, `ShopAction`, `TraderModelSpec`, `ShopLayoutMath`）＋単体テスト。
  - `fugu-villager-bridge`: `ShopCompanionBridge`, `TraderHaggleService`, `TraderHaggleStore`, `TraderAiClient`, `TraderPersonality`, `config.yml` AI 設定, `traders.yml` `general.model: general`, `/shop classic` 切替, 購入時の交渉割引＋ハード下限適用＋単体テスト。
- **Lane C（Companion 2 ペイン 3D ショップ画面）**:
  - `fugu-companion-fabric`: `ShopNetworking` (`fugu:shop_s2c`/`fugu:shop_c2s`), `TraderBbModelLoader`（単一ソース JSON → MC 26.2 `ModelPart` / `Model.Simple` 構築＆感情別ボーンアニメーション）, `TraderShopScreen`（左 3D プレビュー＋機嫌＆割引バッジ＋吹き出しタイプライター＋自由入力 `EditBox`＆クイック発話チップ、右 9 人ハブ／購入／売却／納品＆検索バー＆ツールチップ）, `FuguCompanionClient` 登録＋単体テスト。

---

## 4. 受け入れ・検証基準

1. 全変更モジュール単体テスト PASS（`fugu-villager-bridge` / `fugu-companion-client` / `fugu-companion-fabric`）＋`FuguCompanion-0.1.6-S9.jar` `BOT_HITS=0`。
2. 独立パトロール（Gemini 4 Neon）2 班 **PASS（P0: 0 / P1: 0）**。
3. 検証サーバー `26.2` へ `FuguVillagerBridge.jar`・`traders.yml`・3 種 `.bbmodel` をバックアップ付き配置、Companion JAR を `%APPDATA%\.minecraft\mods\`（退避付き）へ配置。
4. 既存 mineflayer 回帰（`b142-shop-unification` / `trader-progression`）PASS（非 Companion フォールバック非破壊確認）。
5. 実 Minecraft 26.2 クライアント自動テスト `shop-ui-v2` **2 回連続 PASS（`fuguErrors=0`）**＋実 OpenGL スクショ 6 枚の独立 Visual QA **PASS（P0: 0 / P1: 0）**。
6. 本番 `C:\Users\12100f\Desktop\26.2 - コピー` 完全未変更、残留プロセス 0、検証報告 `docs/audits/2026-12-05-B-145-verification.md` 作成。
