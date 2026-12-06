# B-185: グルメ料理＆ポイポイ大釜・マウス振りフライパン・AI 無限創作レシピ・3D 農業＆シェア食卓（`fugu-cooking` 新設）

作成: 2026-12-06  
更新: 2026-12-06（全ゲート PASS・実機 2 回連続 PASS 完了）  
状態: **CLOSED（PASS）**  
対象モジュール: **`fugu-cooking` 新設単独**（他稼働レーンと完全ゼロ競合・共有編集は `settings.gradle.kts` と `stage-prod-26.2.ps1` のみ）  
作業ブランチ / worktree: `feat/b185-gourmet-cooking` / `C:\fugu-wt\wt-b185-cooking`  
レーン ID: `ses-b185-cooking`  
詳細技術契約: [2026-12-06-B-185-design.md](../audits/2026-12-06-B-185-design.md)

---

## 指揮体制・規律

- **指揮官**: Gemini 4 Neon（設計判断・タスク分解・担当割当・進捗管理・最終受入判断に専念）
- **爆速実装係**: `ag-local-bridge/gemini-4-hydrogen`（並列サブエージェントによるコード・3D アセット・テスト実装）
- **独立パトロール＆Visual QA**: `ag-local-bridge/gemini-4-neon`（実装担当と完全分離してコード監査・3D/実機スクショ監査を実施）
- **安全保護**: 本番 `26.2 - コピー`・`pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・人 OP 名 5 名・UAC は一切触れない。

---

## 1. ゴール / 非ゴール

### ゴール
1. 完全独立プラグイン **`fugu-cooking`（`FuguCooking.jar`）** と専用自動配信 3D リソースパック **`FuguCooking3D.zip`**（`fugu_cooking:*`, `pack_format 88`）を新設する。
2. **自給自足ループ**: 耕地で育つ 3D カスタム作物 6 種（稲・トマト・たまねぎ・唐辛子・茶葉・ハーブ、4 段階成長・骨粉対応・種ドロップ）＋採取/採掘/討伐/自作素材 6 種（和牛サーロイン・豚骨ベーコン・岩塩・だし昆布・香りトリュフ・熟成チーズ）を実装し、全 30 種レシピを 100% 自給自足可能にする。
3. **2 大調理体験**:
   - **BotW 風ポイポイ大釜**: 点火した焚き火（or 魂の焚き火）上の水入り大釜に食材を投げ込み/投入し、水面に浮かぶ 3D 具材＋湯気＆火加減ミニゲームで調理（スニーク右クリックは `B-187` 錬金釜へ譲る）。
   - **マウス振り鉄フライパン**: 焚き火上へ 3D フライパンを設置し、食材を乗せて「▲ 上に振れ！」の合図でマウス（視点ピッチ）を上に振る（クリック補助も対応）と、フライパン傾き＋具材の空中一回転＋フランベ炎で調理。
4. **`B-184` 釣り完全ソフト連携**: `fugu_fishing:*` PDC をゼロ依存で読み取り、全 35 種の魚レア度・100cm 超大物・釣り人銘・ドンピシャ魚種ボーナス・溶岩魚（火炎耐性）/エンド魚（暗視＋落下軽減）/伝説魚 2 種（★★★確定・全体告知・隠し称号）を反映。Epic/Legendary 魚の誤調理防止確認ガード付き。
5. **定番 30 種 × AI 無限創作レシピ帳（`sarashina3-nano`）**:
   - 定番 30 種（和食海鮮 6 / 麺ガッツリ 6 / 探索作業 6 / スイーツドリンク 6 / ごちそう大皿 6）は `/cook` 図鑑でレシピ確認可能。
   - 定番外の組み合わせは調理中 5 秒の裏で `sarashina3-nano` が即席レシピ（料理名・食レポ・相性 1〜5・3D 器タイプ）を非同期生成し、SQLite `ai_recipes` へ永続キャッシュ（2 回目以降 0ms・初代考案者クレジット・サーバー共有図鑑）。バフ上限はサーバー Java 側が決定論で厳格クランプし、オフライン時は自動ローカル生成フォールバック。ゲテモノ投入時はネタ食レポ付き「珍味」にする。
   - `/cook` に「AI シェフに手持ち食材で相談」機能を搭載。
6. **戦闘前メシ（`c-2`）＆食べ進み 3D シェア食卓**:
   - 料理バフ 1 枠制＋上位ポーション/ビーコン保護。上限: 攻 I / 耐 I / 採掘 II / 移動 II / 幸運 II ＋ 最大 HP +4（体力増強 I）/ 衝撃吸収 I / 腹持ち（空腹減少 50% 緩和）、持続 3〜10 分。
   - 大皿設置（1 人 4 皿、6 回取り分け）は残量 `6/6 → 3/6 → 1/6` で 3D モデルの盛り付けが実際に減る。2 人以上共有で「乾杯！団らんボーナス（+2 分）」。

### 非ゴール
- 他プラグインモジュール（`fugu-combat` / `fugu-raid` / `fugu-potions` / `fugu-fishing` / `fugu-command-hub` / `fugu-companion-*` / `fugu-villager-bridge` 等）は一切編集しない。
- 料理の NPC 店売り転売による無限コイン生成は禁止。
- 本番サーバー・`pins.json`・本番プレイヤーデータには触れない。`companion-required: false` を厳守する。
- 作業ブランチでは `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` を編集しない（`merge` 時のみ更新）。

---

## 2. ユーザー確定仕様＆数値テーブル（ロック済み）

| 項目 | 確定値 |
|---|---|
| **調理方式** | ポイポイ投入大釜（非スニーク）＋焚き火設置 3D 鉄フライパン（マウス上振り＋クリック補助） |
| **見た目** | 専用 3D リソースパック `FuguCooking3D.zip`（`fugu_cooking:*`, `pack_format 88`, `addResourcePack` 非強制配信、HTTP 自動ポート `8171/8271/8371`＋空ポートフォールバック）＋バニラフォールバック完全動作 |
| **作物 6 種** | 稲(`rice`)・トマト(`tomato`)・たまねぎ(`onion`)・唐辛子(`chili`)・茶葉(`tea_leaf`)・ハーブ(`herb`) — 耕地 4 段階 3D 成長・骨粉対応・草刈り/バニラ収穫で種ドロップ |
| **採取/討伐素材 6 種** | 和牛サーロイン(牛/ムーシュルーム)・豚骨ベーコン(豚/ホグリン)・岩塩(石/銅鉱石)・だし昆布(昆布/海草)・香りトリュフ(キノコ/ポドゾル)・熟成チーズ(大釜:牛乳+岩塩) |
| **バフ上限（`c-2`）** | 1 枠制・上位バフ保護。攻 I / 耐 I / 採掘 II / 移動 II / 幸運 II / 体力増強 I(+4HP) / 衝撃吸収 I / 火炎耐性 / 水中呼吸 / 暗視 / 落下軽減 / 跳躍 II / 腹持ち（空腹減 50% 緩和）、3〜10 分（★3 最大 10 分） |
| **AI 創作枠** | Sarashina `sarashina3-nano`（`../../ai-worker/sarashina-api-key.txt` / `SARASHINA_API_KEY`）。新規生成 1 人 10 秒 CD・1 日 30 回上限（キャッシュ一致は無制限、超過・不通時は決定論フォールバック）。ゲテモノは「珍味」 |
| **調味料・器具 SINK** | 秘伝のダシ 100 / 特選スパイス 200 / 金箔トッピング 500 / 鉄フライパン 500 コイン（鉄インゴット×3＋棒のクラフトも可） |
| **図鑑コンプ報酬（1 回限り）** | 定番 10 種 1,000 / 20 種 3,000 / 全 30 種 10,000 / 全 30 種 ★3 達成 20,000 コイン＋称号「伝説の三ツ星シェフ」 |
| **シェア食卓＆設置上限** | 大皿 1 人 4 皿・最大 6 回取り分け（ランク・希少魚で +1〜+2）・団らんボーナス 2 人以上で +2 分（最大 10 分）。フライパン 1 人 4 台、作物 1 人 64 株。レイドワールド `fugu_raid*` 設置禁止 |

---

## 3. ロックした契約

1. **PDC 契約**（詳細は設計メモ参照）:
   - `fugu_cooking:dish_id` (STRING) — 定番 ID または `ai:<hash12>`
   - `fugu_cooking:stars` (INTEGER `1..3`)
   - `fugu_cooking:servings` (INTEGER `1..8`)
   - `fugu_cooking:chef_uuid` / `fugu_cooking:chef_name` (STRING)
   - `fugu_cooking:feast_table` (BYTE `1`)
   - `fugu_cooking:ingredient_id` / `fugu_cooking:seed_id` / `fugu_cooking:seasoning_id` / `fugu_cooking:utensil_id` (STRING)
   - `fugu_cooking:ai_combo_hash` / `fugu_cooking:ai_vessel` / `fugu_cooking:fish_credit` / `fugu_cooking:fish_habitat` (STRING)
2. **永続化**: `plugins/FuguCooking/cooking.db`（SQLite WAL、`synchronous=FULL`、起動時 `integrity_check`）。テーブル: `cook_dex` / `cook_profile` / `placed_feasts` / `placed_skillets` / `planted_crops` / `ai_recipes` / `ai_daily_usage`。
3. **Display Entity 規律**: 全 `ItemDisplay`/`TextDisplay`/`Interaction` は `setPersistent(false)`＋PDC 識別タグ＋`EntitiesLoadEvent` 再同期＋`onDisable` 掃除で残留エンティティ 0。`BARRIER` ブロック不使用。
4. **GUI デザイン**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) 準拠（54 枠チェスト、`#3F3F3F` タイトル、非ネオン、BMP 記号統一）。
5. **コマンド**: `/cook [dex|ai|recipes|shop|rank|chef|feast|toggle|help]`（`fugu.cooking.use`）、`/cook admin <give|giveing|giveseed|giveskillet|givefish|setrank|clearfeasts|status|ai-test>`（`fugu.cooking.admin` `default: op`）。

---

## 4. 実装・検証ウェーブ

1. **Wave 1（並列 Hydrogen）**:
   - `Lane 1A`: Python 3D リソースパック生成（`generate_cooking_models.py`、`FuguCooking3D.zip`、`build-cooking-resourcepack.ps1`、多角度プレビュー 3 枚）。
   - `Lane 1B`: `fugu-cooking` コア・30 種定番カタログ・食材/作物定義・B-184 釣りソフト連携ロジック・AI クライアント＆フォールバック・SQLite WAL ストア・経済/リソパ配信サービス＋単体テスト。
2. **Visual QA ゲート #1（独立 Neon）**: 3D プレビュー 3 枚・JSON モデル規格・ZIP スラッシュ検証・Wave 1 コア監査。
3. **Wave 2（並列 Hydrogen）**:
   - `Lane 2A`: アイテムビルダー（`FoodProperties.canAlwaysEat(true)`・`item_model`）・3D 作物成長/収穫・採取/討伐ドロップ。
   - `Lane 2B`: ポイポイ大釜（浮遊 3D 具材＋火加減ミニゲーム）＆設置 3D フライパン（マウスピッチ上振り＋空中一回転＆フランベ＋クリック補助）＆Epic/Legendary 魚確認ガード。
   - `Lane 2C`: 料理バフ 1 枠制/上位保護/腹持ち・食べ進み 3D シェア食卓＆団らんボーナス＆保護・`/cook` 54 枠 GUI（定番/AI 図鑑/ショップ/ランク/AI 相談）・プラグイン本体・コマンド・`stage-prod-26.2.ps1`・単体テスト。
4. **Wave 3（単体テスト＆独立パトロール）**:
   - `:fugu-cooking:test :fugu-cooking:jar --rerun-tasks --no-daemon` 全 PASS（ログ保存）。
   - 独立 Gemini 4 Neon コードパトロール → `docs/audits/2026-12-06-B-185-patrol.md`（P0: 0 / P1: 0）。
5. **Wave 4（実機 2-Bot ライブ 2 回連続 PASS＆実機スクショ Visual QA）**:
   - `distribution/live-test/scenarios/b185-cooking.mjs` 新設、空きスロット配備 → 2 回連続 PASS（`fuguVia=0`・残留エンティティ 0）。
   - スクショ証拠取得＆独立 Gemini 4 Neon Visual QA → `docs/audits/2026-12-06-B-185-visual-qa.md`・`docs/audits/2026-12-06-B-185-verification.md`。
6. **Wave 5（`main` 安全統合＆片付け）**:
   - `merge` リース取得 → `main` マージ → `STATUS.md` / `NEXT-CONTEXT.md` / 本計画書 `CLOSED` → マージ後テスト → リース解放・`lane-done`・worktree 片付け。

---

## 5. 完了条件

- [x] 3D プレビュー Visual QA ゲート #1 PASS（Round 2: P0: 0 / P1: 0 / P2: 3、全 106 モデル整合）。
- [x] `:fugu-cooking:test` 全スイート PASS（12 スイート / 55 件全 PASS、`docs/audits/2026-12-06-B-185-unit-test.log`）。
- [x] 独立コードパトロール **PASS（Round 3: P0: 0 / P1: 0 / P2: 0）**（`docs/audits/2026-12-06-B-185-patrol.md`）。
- [x] 実 Paper 2-Bot ライブテスト `b185-cooking` **2 回連続 PASS**（Run #1 81.8s / Run #2 84.1s、各 9/9 PASS・`fuguVia=0`・残留エンティティ 0）。
- [x] 実機証拠付き独立 Visual QA **PASS（Gate #1 + Gate #2: P0: 0 / P1: 0）**（`docs/audits/2026-12-06-B-185-visual-qa.md`）。
- [x] `docs/audits/2026-12-06-B-185-verification.md` 作成、`main` 統合＆後片付け完了。
