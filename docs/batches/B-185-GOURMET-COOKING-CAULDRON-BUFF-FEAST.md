# B-185: グルメ料理＆ポイポイ大釜・マウス振りフライパン・AI創作レシピ・3D農業＆シェア食卓（Stage 1: コア統合）

作成: 2026-12-06  
更新: 2026-12-13（Stage 1 最新 `main` 適合・`B-219` 統合リソパ委譲・`B-222` 基準監査是正・横断保護反映）  
状態: **実装中**（`wt-b185-cooking` にて Wave 1〜5 コア実装・単体 55 件＆実機 2 連続 PASS 済 → Wave 6 最新 `main` 適合を経て先行統合）  
対象モジュール:
- **`fugu-cooking`**（新設 `#45`）
- **`fugu-minion-bridge`**（`MinionStackRules` における `fugu_cooking:*` 自動売却保護のみ）
- **`fugu-villager-bridge`**（`TraderEnchantments` における `fugu_cooking:*` 誤売却・転売封鎖のみ）
- `main` マージ時のみ最小反映: `settings.gradle.kts`, `distribution/scripts/stage-prod-26.2.ps1`

作業ブランチ / worktree: `feat/b185-gourmet-cooking` / `fugu-wt/wt-b185-cooking`  
レーン ID: `ses-b185-cooking`  
後続バッチ（Stage 2）: [B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md](B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md)（案C 石造り Companion 6 タブ専用 UI・AI 24×24＆3D ボクセル・自作 PNG・`/menu`＆`/kasegi`＆食料品商マロン統合）

---

## 1. ゴール / 非ゴール

### ゴール
1. **完全独立プラグイン `fugu-cooking`（`FuguCooking.jar`・第 45 モジュール）と 3D アセット（106 モデル、`fugu_cooking:*`、`pack_format 88`）の本流統合**:
   - `wt-b185-cooking` で実装・単体 55 件 PASS・実機ライブ 2 連続 PASS 済みの料理コア基盤を、最新 `main`（`B-219`〜`B-222`・`B-236`〜`B-239` 反映後）と完全整合させて先行統合する。
   - `wt-b185-cooking` 上に残っている未完成の Phase 2 WIP 差分（`CookingConfig.VisualConfig` / `CookingKeys.VISUAL_ID` / `config.yml` `ai.visual.*` / 旧未追跡 `B-214-*.md`）は Stage 2（`B-240`）側へ分離退避し、Stage 1 をクリーンに完結させる。
2. **自給自足ループ（3D 作物 6 種＋採取/討伐/自作素材 6 種）**:
   - 耕地で 4 段階成長する 3D カスタム作物 6 種（稲・トマト・たまねぎ・唐辛子・茶葉・ハーブ、骨粉対応・種ドロップ）＋素材 6 種（和牛サーロイン・豚骨ベーコン・岩塩・だし昆布・香りトリュフ・熟成チーズ）により全 30 種レシピを 100% 自給自足可能にする。
3. **2 大調理アクション体験**:
   - **BotW 風ポイポイ大釜**: 点火した焚き火（または魂の焚き火）上の水入り大釜へ食材を投げ込み／右クリック投入し、水面に浮かぶ 3D 具材＋湯気＆火加減タイミングミニゲームで調理する（`B-199` 専用 3D 錬金炉と完全非競合）。
   - **マウス振り 3D 鉄フライパン**: 焚き火上に 3D 鉄フライパンを設置し、「▲ 上に振れ！」の合図で視点ピッチを上振り（クリック補助対応）すると具材が空中一回転＋フランベ炎で調理される。
4. **`B-184` 釣り完全ソフト連携**:
   - `fugu_fishing:*` PDC をゼロ依存で読み取り、全 35 種カスタム魚のレア度・100cm 超大物・釣り人銘・優遇魚ボーナス・溶岩魚（火炎耐性）／エンド魚（暗視＋落下軽減）／伝説魚 2 種（★★★確定・全体告知・隠し称号）を反映する。Epic/Legendary 魚の誤調理防止確認ガードを備える。
5. **定番 30 種 × AI 無限創作レシピ帳（`sarashina3-nano`）**:
   - 定番 30 種（5 カテゴリ×6 種）に加え、定番外の組み合わせは調理中 5 秒の裏で `sarashina3-nano` が即席レシピ（料理名・食レポ・相性 1〜5・3D 器種別）を非同期生成し SQLite `ai_recipes` へ永続キャッシュ（2 回目以降 0ms・初代考案者クレジット・オフライン時は決定論ローカル生成フォールバック、ゲテモノは「珍味」）。
6. **戦闘前バフ飯（1 枠制）＆食べ進み 3D シェア食卓**:
   - 料理バフ 1 枠制＋上位ポーション/ビーコン保護、持続 3〜10 分。大皿設置（1 人 4 皿、6〜8 回取り分け）は残量に応じて 3D 盛り付け段階（`full -> mid -> low`）が変化し、2 人以上共有で「乾杯！団らんボーナス（+2 分）」が付与される。
7. **Wave 6 最新 `main` 適合＆`B-222` 基準ハードニング（必須ゲート）**:
   - **`B-219` 統合リソースパック単一ホスト委譲**: `CookingResourcePackService` を `UnifiedResourcePackService`（`fugu-core-api`）委譲に対応させ、`FuguUnifiedPack.zip`（単一ポート `8165/8265/8365`）へ `distribution/resourcepack/fugu-cooking` を自動統合して重複 HTTP 起動＆二重 `addResourcePack` を抑止する。
   - **`B-222 Pair 5` 型 DB スレッド競合・デッドロック防止**: `CookingEconomy.checkAndClaimMilestonesAsync` の完了コールバックが `fugu-sqlite-writer` スレッド上で `CookingDatabase` ロックを取得しないよう非同期分離し、メインスレッドの設置/取り分け永続化もメモリ即時反映＋非同期単一ライタ（停止時 `flush` 待機）へ整える。
   - **`B222-D021` 型 領域・闘技場設置ガード**: シェア食卓・鉄フライパン・3D 作物の設置時に `fugu_raid*` と **`fugu_hunt_arena`（ハント闘技場）** を禁止し、対象座標へプレイヤー名義の `BlockPlaceEvent` 権限検査を通してキャンセル時は設置拒否（Fail-Closed）とする。
   - **横断アイテム保護（`B222-D022` 先行対応）＆UI 文言修正**: `MinionStackRules` と `TraderEnchantments.hasBlockedCustomPdc` で `fugu_cooking:*` 名前空間を一括保護（ミニオン自動売却・NPC 誤売却を封鎖、フレンド間 `/trade` は許可維持）。`CookingGui.java` 内の内部 ID 表記 `優遇魚(B-184):` を `相性の良い魚:` へ修正する。

### 非ゴール（Stage 1 でやらないこと → Stage 2 `B-240` で実施）
- `/cook` の案C 石造り Companion 6 タブ専用 UI（`FuguCookingScreen`）、AI 24×24 アイコン＆3D ボクセル対生成、自作 PNG アップロード、`/menu`・`/kasegi`・食料品商マロン連携はすべて次段階の **[B-240](B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md)** で実装する。
- `fugu-companion-client` / `fugu-companion-fabric` / `fugu-command-hub` は本バッチでは一切編集しない（他並列レーンとの競合極小化）。
- 本番サーバー（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/` には触れない。
- 作業ブランチでは `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` を編集しない（`merge` 統合時のみ更新）。

---

## 2. 確定仕様＆数値テーブル（ユーザー確定済み）

| 項目 | 確定値 |
|---|---|
| **調理方式** | ポイポイ投入大釜（焚き火/魂の焚き火直上の水入り大釜・非スニーク）＋焚き火設置 3D 鉄フライパン（マウス上振り＋クリック補助） |
| **3D リソースパック配信** | `distribution/resourcepack/fugu-cooking`（106 モデル・`pack_format 88`）を `build-unified-resourcepack.ps1` で **`FuguUnifiedPack.zip`** へ統合。`UnifiedResourcePackService` 稼働時は `FuguCore` 単一ホストへ委譲し、非稼働時のみ `FuguCooking3D.zip` 単独 HTTP フォールバック |
| **作物 6 種** | 稲(`rice`)・トマト(`tomato`)・たまねぎ(`onion`)・唐辛子(`chili`)・茶葉(`tea_leaf`)・ハーブ(`herb`) — 耕地 4 段階 3D 成長・骨粉対応・種ドロップ |
| **採取/討伐/自作素材 6 種** | 和牛サーロイン(牛/ムーシュルーム)・豚骨ベーコン(豚/ホグリン)・岩塩(石/銅鉱石)・だし昆布(昆布/海草)・香りトリュフ(キノコ/ポドゾル)・熟成チーズ(大釜:牛乳+岩塩) |
| **バフ上限（1 枠制）** | 上位バフ保護付き。攻 I / 耐 I / 採掘 II / 移動 II / 幸運 II / 体力増強 I(+4HP) / 衝撃吸収 I / 火炎耐性 / 水中呼吸 / 暗視 / 落下軽減 / 跳躍 II / 腹持ち（空腹減 50% 緩和）、持続 3〜10 分 |
| **AI 創作レシピ枠** | `sarashina3-nano`（`../../ai-worker/sarashina-api-key.txt` / `SARASHINA_API_KEY`）。新規生成 1 人 10 秒 CD・1 日 30 回上限（キャッシュ一致は無制限、超過・不通時は決定論フォールバック） |
| **調味料・器具 SINK** | 秘伝のダシ 100 C / 特選スパイス 200 C / 金箔トッピング 500 C / 鉄フライパン 500 C（鉄インゴット×3＋棒のクラフトも可） |
| **図鑑コンプ報酬（1 回限り）** | 定番 10 種 1,000 C / 20 種 3,000 C / 全 30 種 10,000 C / 全 30 種 ★3 達成 20,000 C（計 34,000 C）＋称号「伝説の三ツ星シェフ」 |
| **設置上限＆領域保護** | 大皿 1 人 4 皿（最大 6〜8 回取り分け・団らんボーナス 2 人以上で +2 分）、フライパン 1 人 4 台、作物 1 人 64 株。`fugu_raid*` / `fugu_hunt_arena` 設置禁止＋`BlockPlaceEvent` 保護準拠 |

---

## 3. ロックした判断（契約・互換性・安全制約）

1. **PDC 契約（不変）**:
   - `fugu_cooking:dish_id` (STRING: 定番 ID または `ai:<hash12>`)
   - `fugu_cooking:stars` (INTEGER `1..3`), `fugu_cooking:servings` (INTEGER `1..8`)
   - `fugu_cooking:chef_uuid` / `fugu_cooking:chef_name` (STRING)
   - `fugu_cooking:feast_table` (BYTE `1`)
   - `fugu_cooking:ingredient_id` / `fugu_cooking:seed_id` / `fugu_cooking:seasoning_id` / `fugu_cooking:utensil_id` (STRING)
   - `fugu_cooking:ai_combo_hash` / `fugu_cooking:ai_vessel` / `fugu_cooking:fish_credit` / `fugu_cooking:fish_habitat` (STRING)
2. **SQLite 永続化＆スレッド安全契約**:
   - `plugins/FuguCooking/cooking.db`（WAL、`synchronous=FULL`、起動時 `integrity_check`）。テーブル: `cook_dex` / `cook_profile` / `placed_feasts` / `placed_skillets` / `planted_crops` / `ai_recipes` / `ai_daily_usage`。
   - `FuguCore` の `fugu-sqlite-writer` 完了スレッドから `CookingDatabase` の同期ロックを直接取得することを禁止する（`B-222 Pair 5` AB-BA デッドロック根絶）。
3. **Display Entity ＆ 領域保護規律**:
   - 全 `ItemDisplay` / `TextDisplay` / `Interaction` は `setPersistent(false)`＋PDC 識別タグ＋`EntitiesLoadEvent` 再同期＋`onDisable` 掃除で残留エンティティ 0。`BARRIER` ブロック不使用。
   - 設置時は必ず対象ブロックに対して擬似 `BlockPlaceEvent`（または建築可否検証）を通し、保護拠点やスポーン・闘技場への無断設置を Fail-Closed で拒否する。
4. **横断経済・アイテム保護契約**:
   - `fugu_cooking` 名前空間の PDC を 1 つでも持つ `ItemStack` は、`MinionStackRules.skip(stack) == true`（ミニオン自動売却対象外）かつ `TraderEnchantments.hasBlockedCustomPdc(...) == true`（闇市含む全 NPC 商人への売却不可）とする。

---

## 4. 手順 / レーン分割

1. **Wave 1〜5（`wt-b185-cooking` にて実装・検証完了済）**:
   - 3D リソースパック 106 モデル生成、定番 30 種カタログ、`B-184` 釣り PDC 連携、Sarashina AI 創作レシピ＆SQLite ストア、3D 作物＆素材ドロップ、ポイポイ大釜＆マウス振り鉄フライパン、1 枠バフ＆食べ進みシェア食卓、54 枠 `/cook` GUI、単体 55 テスト PASS、旧 `main` 基準ライブテスト 2 連続 PASS 完了。
2. **Wave 6A — WIP 分離＆最新 `main` 同期（`wt-b185-cooking`）**:
   - `fugu-coord.ps1 status` / `check-main-clean` で `fugu-minion-bridge`・`fugu-villager-bridge` のレーン非重複を確認し、レーン登録を更新する。
   - `wt-b185-cooking` 上の未コミット Phase 2 WIP（`CookingConfig.java` / `CookingKeys.java` / `config.yml` の `ai.visual` 追記分、および未追跡 `docs/batches/B-214-*.md`）を退避・削除し、最新 `main` を取り込む。
3. **Wave 6B — 最新 `main` 適合＆`B-222` 基準ハードニング実装**:
   - `CookingResourcePackService`: `UnifiedResourcePackService` SPI 委譲（`FuguPotions` / `FuguLounge` 同パターン）を実装。
   - `CookingEconomy` / `CookingDatabase` / 各設置 Manager: `fugu-sqlite-writer` スレッド分離、非同期 DB 書込＆`onDisable` フラッシュ、`fugu_hunt_arena` 除外＋`BlockPlaceEvent` 設置検査を実装。
   - `CookingGui`: `優遇魚(B-184):` → `相性の良い魚:` 修正。
   - `fugu-minion-bridge`（`MinionStackRules`）＆ `fugu-villager-bridge`（`TraderEnchantments`）: `fugu_cooking:*` 一括保護＋回帰単体テスト追加。
   - `stage-prod-26.2.ps1`: `FuguCooking.jar` ステージングおよび `build-unified-resourcepack.ps1` による `fugu-cooking` アセット統合を確認。
4. **Wave 6C — 単体テスト・独立パトロール・実機ライブ 2 連続検証**:
   - `:fugu-cooking:test :fugu-minion-bridge:test :fugu-villager-bridge:test --rerun-tasks --no-daemon` 全 PASS。
   - `build-unified-resourcepack.ps1` を実行し、`FuguUnifiedPack.zip` に `fugu_cooking` 全モデルが重複エラー 0・`\` 混入 0 で統合されることを検証。
   - 独立コードパトロール実施 → `docs/audits/YYYY-MM-DD-B-185-wave6-patrol.md`（`P0: 0 / P1: 0`）。
   - `fugu-coord.ps1` 予約キュー経由で検証スロット（`slot-2` / `slot-3`）へ配備し、`b185-cooking`（統合パック単一ポート配信確認を含む）**2 回連続 PASS**（`fuguVia=0`・残留エンティティ 0）。
5. **Wave 6D — `main` 統合＆片付け**:
   - `merge` リース取得 → `check-main-clean` → `main` マージ → `docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（45 モジュール化記録）＆本計画書 `CLOSED` 更新 → マージ後テスト → リース解放・`lane-done`。

---

## 5. 完了条件

- [ ] Phase 2 用 WIP がクリーンに分離され、最新 `main` と競合ゼロで統合されていること。
- [ ] `:fugu-cooking:test` / `:fugu-minion-bridge:test` / `:fugu-villager-bridge:test` 全スイート PASS。
- [ ] `FuguUnifiedPack.zip` 統合ビルド PASS（`fugu_cooking` アセット衝突 0・単独 HTTP 重複ポート非リッスン確認）。
- [ ] 独立コードパトロール **PASS（`P0: 0 / P1: 0`）**（DB デッドロック・設置保護貫通・カスタム品売却漏れ・内部 ID 露出すべて 0 件）。
- [ ] 検証スロットでの実 Paper 2-Bot ライブテスト `b185-cooking` **2 回連続 PASS**（`fuguVia=0`、残留エンティティ 0）。
- [ ] `docs/audits/YYYY-MM-DD-B-185-verification.md` 最新化、`main` 統合＆後片付け完了。

---

## 6. 実装チャットへの依頼文

```text
docs/batches/B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md に従って、wt-b185-cooking（feat/b185-gourmet-cooking）の Stage 1（Wave 6：最新 main 同期・B-219 統合リソパ委譲・B-222 基準 DB/設置保護ハードニング・ミニオン＆村人売却保護・main 先行統合）を完了させてください。
最初に AGENTS.md の並列ルールに従い fugu-coord.ps1 status と check-main-clean を確認し、未完成の ai.visual 系 WIP と旧 B-214 未追跡ドラフトを退避・整理してから最新 main を取り込んでください。
実装後は対象 3 モジュール単体テスト全 PASS・FuguUnifiedPack 統合検証・独立パトロール（P0=0/P1=0）・空き検証スロットでの b185-cooking ライブテスト 2 回連続 PASS を通し、merge リース経由で main 統合まで完結させてください。本番サーバー・pins.json は非接触厳守。
```
