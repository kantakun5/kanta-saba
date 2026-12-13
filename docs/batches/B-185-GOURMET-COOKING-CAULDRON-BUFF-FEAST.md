# B-185: グルメ料理システム完全版（6大3D調理器具・定番40種・シェフ手帳・AI創作超過SINK・B-219統合リソパ・B-222安全補強・横断売却保護）

作成: 2026-12-06  
更新: 2026-12-13（v2 Step 1＋Wave 5 横断保護 3 点実装・3 モジュール 290/290 テスト PASS・`slot-3` 2 連 PASS・独立パトロール Round 9 反映）  
状態: **CLOSED**（2026-12-13 `main` 統合済み `33719eb8`・後続 `B-240` も `b3c1fcc4` で統合済み・ユーザー実クライアント手触り確認待ち）  
対象モジュール:
- **`fugu-cooking`**（新設 `#45`）
- **`fugu-minion-bridge`**（`MinionStackRules` における `fugu_cooking:*` 自動売却保護）
- **`fugu-villager-bridge`**（`TraderEnchantments` における `fugu_cooking:*` NPC 商人誤売却・転売封鎖）
- 共有最小変更: `settings.gradle.kts`, `distribution/scripts/stage-prod-26.2.ps1`, `distribution/resourcepack/fugu-cooking/`

作業ブランチ / worktree: `feat/b185-gourmet-cooking` / `C:\fugu-wt\wt-b185-cooking`  
レーン ID: `ses-b185-cooking`  
詳細技術契約: [2026-12-12-B-185-v2-design.md](../audits/2026-12-12-B-185-v2-design.md)（v1 履歴: [2026-12-06-B-185-design.md](../audits/2026-12-06-B-185-design.md)）  
後続バッチ（Stage 2）: [B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md](B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md)（案C 石造り Companion 6 タブ専用 UI・AI 24×24＆3D ボクセル・自作 PNG・`/menu`＆`/kasegi`＆食料品商マロン統合）  
> **B-240 着手前の必須引き継ぎ注記（Round 9 Part A P2-1 対応）**: `B-240` 計画書（L42, L46, L59, L63-64, L95）には `B-185` v1 時代の記述（定番 30 種・図鑑マイルストーン総額 34,000C・鉄フライパン 1 種）が残存しているため、`B-240` 着手前に必ず `B-185` v2 確定仕様（**定番 40 種・全 6 器具〔設置型 5 種〕・図鑑コイン報酬廃止 → シェフ手帳 0C〔称号＋調味料〕**）へ計画書を改定してから実装すること（`main` 側 `B-240` 未コミット変更との競合回避のため、本ブランチでは `B-240` 本体は非編集）。

---

## 指揮体制・規律

- **指揮官**: Gemini 4 Neon（設計判断・タスク分解・担当割当・進捗管理・最終受入判断に専念。本番実装は行わない）
- **爆速実装係**: Muse Ember 1.1-max（`opencode/muse-ember-1.1-free`、並列サブエージェント委任可）
- **独立パトロール**: Kimi K3.1 Pro Max-Morph（Visual QA #1・コード監査 Round 1〜6 0/0/0 PASS）、Claude Opus 5.5 High（Round 7）、Gemini 4 Neon XHigh（Antigravity `read_only` 独立セッション・Round 8 以降）
- **安全保護**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・人 OP 名 5 名・UAC は一切触れない。

---

## 1. ゴール / 非ゴール（Stage 1 = B-185 v2）

### ゴール
1. **6 大 3D 調理器具システム（既存 2 種＋新規 4 種）**:
   - 既存: **ポイポイ大釜**（`CAULDRON`・非スニーク、`B-187` / `B-199` 錬金炉と完全分離）＋**3D 鉄フライパン**（`SKILLET`・500C・クラフト可・1 人 4 台・マウス上振りフランベ）。
   - 新規 4 種（全種クラフト可＋ショップ購入可＋各 1 人 4 台上限＋全 3D モデル 2 状態）:
     1. **3D 檜まな板＆包丁台（`CUTTING_BOARD`・500C）**: リズム切り 3 拍ミニゲーム。
     2. **3D レンガ石窯オーブン（`STONE_OVEN`・800C）**: 焼き色ゲージ取り出しミニゲーム（焦げロスト無し）。
     3. **3D 喫茶・スイーツ台（`CAFE_COUNTER`・400C）**: 盛り付け＆シェイク 3 段階ミニゲーム。
     4. **3D 囲炉裏・燻製器（`SMOKER_HEARTH`・600C）**: 放置熟成型（**120秒→★1 / 240秒→★2 / 360秒→★3**・放置焦げロスト無し・SQLite `smoker_jobs` 永続化でログアウト/再起動を跨いで熟成継続）。
2. **定番 30→40 種拡充＋全 40 種の推奨器具最適配分**:
   - 新規 10 種（特上握り寿司・鮮魚のカルパッチョ・石窯マルゲリータ・濃厚シーフードドリア・香りハーブフォカッチャ・特製抹茶ラテ・フルーツクレープ・いちごショートケーキ・熟成スモークサーモン・熟成燻製ベーコン）を追加。
   - 既存 30 種も含めた **全 40 種の推奨器具を 6 器具へ最適再配分** し、40 種すべての一意食材マルチセット無衝突を JUnit で証明する。バフ上限は現行 `c-2`（1 枠制・上位保護・最大 10 分）を厳守。
3. **案 B「シェフ手帳」導入＆図鑑大金報酬の廃止**:
   - 定番図鑑のコイン大金報酬（計 34,000C）を撤廃し、作業埋めの金策化を防ぐ。定番 40 種図鑑は「お手本レシピ帳（思い出アルバム）」として閲覧・発見記録を維持する。
   - 代わりに **シェフ手帳（4 軸・全 11 段階）** を導入: ①AI オリジナル初考案（珍味除く 3/10/25 品）、②丁寧な★★★調理（5/20/50 回）、③他プレイヤーへの大皿振る舞い（3/15/40 人・自演/連打防止）、④全 6 器具★★★熟練（3 器具 / 全 6 器具）。
   - 達成ご褒美は **称号解放 ＋ 調味料アイテム（秘伝のダシ / 特選スパイス / 食用金箔）支給**（コイン発行 0・オフライン/満杯時は `pending_deliveries` 安全配送）。
4. **AI テキスト創作の超過後コイン生成（100C/回 SINK）**:
   - 現行 `sarashina3-nano`（無料 30 回/日・CD 10 秒・キャッシュ一致無料）を維持しつつ、30 回超過後も **100C/回（100% SINK）** で追加 AI 生成可能にする。
   - 課金後に AI 通信が失敗・タイムアウトした場合は決定論的 `IdempotencyKey` で自動返金し、返金失敗時は SQLite `pending_refunds` へ永続退避して起動時/次回ログイン時に自動再試行する（`B-222` 基準）。
5. **`B-219` 統合リソースパック単一ホスト委譲＆全 124 モデル化**:
   - `CookingResourcePackService` は `FuguCore` の `UnifiedResourcePackService` 稼働時に自動委譲し、重複 HTTP ポート起動・二重パック送信を抑止する（未稼働時のみ単独フォールバック）。
   - `generate_cooking_models.py` を 106→**124 モデル**（新器具 4 種×2 状態＋新料理 10 種）へ拡張し、`FuguCooking3D.zip` と `FuguUnifiedPack.zip` の両方をビルド検証する。
6. **`B-222` 基準の安全補強＆横断アイテム保護**:
   - 共有 `CookingRegionGuard` を導入し、大皿・作物・鉄フライパン・新 4 器具のすべての設置経路で `fugu_raid*`・`fugu_hunt_arena` 禁止＋擬似 `BlockPlaceEvent`（再入防止付き）による保護領域判定を実施する。
   - SQLite `CookingDatabase` の `synchronized` を非同期経済/HTTP 完了待ちと完全分離し、`DurabilityJournal` fsync 耐久保証・起動時自動スキーママイグレーションを実装する。
   - **横断保護（`3fcf4c45` 整合・`B222-D022` 先行対応）**: `MinionStackRules` と `TraderEnchantments.hasBlockedCustomPdc` で `fugu_cooking:*` 名前空間を一括保護（ミニオン自動売却・NPC 商人誤売却を封鎖、フレンド間 `/trade` は許可維持）。また `CookingGui` の内部バッチ ID 表記 `優遇魚(B-184):` を `相性の良い魚:` へ修正する。

### 非ゴール（Stage 2 `B-240` へ分離）
- `/cook` の案C 石造り Companion 6 タブ専用 UI（`FuguCookingScreen`）、AI 24×24 アイコン＆3D ボクセル対生成、自作 PNG アップロード、`/menu`・`/kasegi`・食料品商マロン連携は次段階の **[B-240](B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md)** で実装する（着手前に同計画書内の v1 旧仕様記述〔30 種・34,000C 報酬・フライパン 1 種〕を本 v2 確定仕様〔40 種・全 6 器具・シェフ手帳 0C〕へ改定必須）。
- `fugu-companion-client` / `fugu-companion-fabric` / `fugu-command-hub` は本バッチでは一切編集しない。
- 本番サーバー・`pins.json`・本番 DB・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` は作業ブランチ上で編集しない（`main` 側未コミットにも非接触）。

---

## 2. ユーザー確定仕様・数値テーブル（2026-12-12 ロック済み）

| 項目 | 確定値 |
|---|---|
| **調理器具（全 6 種）** | 大釜(`CAULDRON`) / 鉄フライパン(`SKILLET` 500C) / 檜まな板＆包丁台(`CUTTING_BOARD` 500C) / レンガ石窯オーブン(`STONE_OVEN` 800C) / 喫茶・スイーツ台(`CAFE_COUNTER` 400C) / 囲炉裏・燻製器(`SMOKER_HEARTH` 600C)。全設置型器具はバニラ素材クラフト可・各 1 人 4 台上限 |
| **囲炉裏・燻製器 熟成時間** | **120 秒→★1 / 240 秒→★2 / 360 秒→★3**（放置焦げロスト無し・SQLite `smoker_jobs` 永続化・未熟成時はスニーク右クリックでキャンセル＆素材返却可） |
| **定番レシピ＆バフ** | **定番 40 種**（既存 30＋新規 10）を全 6 器具へ最適配分（大釜 7 / フライパン 5 / まな板 6 / 石窯 8 / 喫茶台 9 / 囲炉裏 5）。バフ上限は現行 `c-2`（1 枠制・最大 10 分・上位保護・腹持ち）維持 |
| **シェフ手帳（案 B）** | 定番図鑑コイン報酬廃止（0C）。4 軸（AI 珍味除外初考案 3/10/25、★3 調理 5/20/50、他者大皿振る舞い 3/15/40、器具★3 熟練 3/6 器具）全 11 段階。ご褒美は **称号＋調味料アイテム支給**（コイン 0） |
| **AI 創作モデル＆上限** | `sarashina3-nano`（config 差し替え可）・無料 30 回/日・10 秒 CD・キャッシュ無料・**30 回超過後は 100C/回 SINK で追加生成可**（失敗時は自動返金＋`pending_refunds` 保証、残高不足/非設定時は決定論フォールバック） |
| **リソースパック** | `B-219` `UnifiedResourcePackService` 優先委譲（`FuguUnifiedPack.zip` 統合配信、全 124 モデル `pack_format 88`）＋未稼働時のみ単独 HTTP フォールバック |
| **安全補強（`B-222` 基準）** | 全設置物（大皿・作物・フライパン・新 4 器具）に `CookingRegionGuard`（`fugu_raid*`・`fugu_hunt_arena`・擬似 `BlockPlaceEvent`）適用、SQLite ロック非ブロッキング化、`pending_refunds`＆`DurabilityJournal` 永続化、`MinionStackRules`/`TraderEnchantments` による `fugu_cooking:*` 一括売却保護 |

---

## 3. 実装・検証ウェーブ

1. **Wave 0（指揮官）**: `main` 同期、後続 Stage 2 計画案を `B-240` へ分離、本計画書＋詳細設計書 `docs/audits/2026-12-12-B-185-v2-design.md` 作成。
2. **Wave 1〜2（並列 Muse Ember 1.1）**: 3D 124 モデル生成・`FuguUnifiedPack.zip` 統合、6 器具・定番 40 種・シェフ手帳・AI 超過 100C＆自動返金・`B-219` 委譲・`B-222` 領域保護＆耐久ジャーナル実装。
3. **Wave 3（ビルド＆単体テスト＋独立パトロール Round 1〜6）**: Visual QA ゲート #1（Kimi K3.1 Pro Max: 0/0/0 PASS）・コード監査 Round 1〜6（Kimi K3.1 Pro Max: 0/0/0 PASS）。
4. **Wave 4（実機 2-Bot ライブテスト＆Round 7〜8 最終監査）**: `station_utensil` 誤チャット抑止・Round 7（Claude Opus 5.5）P2 全 5 件＋I-1 解消 → 単体 144/144 PASS・`slot-3` ライブ 2 回連続 10/10 PASS・Round 8（Gemini 4 Neon XHigh）0/0/0 PASS。
5. **Wave 5（`main` `3fcf4c45` 整合＆横断保護 3 点追加・最終再検証）**:
   - `main` (`e6e25c13`) を作業ブランチへ統合して `B-185`/`B-240` 計画書を無競合化（重複 `B-240` ドラフト削除）。
   - `MinionStackRules` ＆ `TraderEnchantments` へ `fugu_cooking:*` 名前空間一括売却保護＋単体テストを追加、`CookingGui` の `優遇魚(B-184):` → `相性の良い魚:` を修正。
   - 3 モジュール全単体テスト PASS（`:fugu-cooking:test :fugu-minion-bridge:test :fugu-villager-bridge:test --rerun-tasks`）→ `slot-3` 最終 JAR 実機 2 回連続 PASS → 独立最終パトロール Round 9（Gemini 4 Neon XHigh・0/0/0 PASS）→ 検証証拠更新（`main` は未コミット 5 件非接触のためブランチ待機）。

---

## 4. 完了条件

- [x] 3D モデル 124 種（`FuguCooking3D.zip` ＆ `FuguUnifiedPack.zip`）生成・整合性チェック・Visual QA ゲート #1 PASS（`docs/audits/2026-12-12-B-185-v2-visual-qa.md`）。
- [x] Wave 1〜4 `fugu-cooking` 単体 144/144 PASS・独立パトロール Round 1〜8 0/0/0 PASS・`slot-3` ライブ 2 連 PASS。
- [x] Wave 5 横断保護 3 点（`MinionStackRules`・`TraderEnchantments`・`CookingGui`）実装＆3 モジュール全単体テスト PASS（42 スイート・290/290 PASS、`docs/audits/2026-12-12-B-185-v2-unit-tests.txt`）。
- [x] Wave 5 最終 JAR での `slot-3` 実 Paper 2-Bot ライブテスト `b185-cooking` 2 回連続 PASS（`20261213-093203` / `20261213-093733`、`fuguVia=0`・残留エンティティ 0・スクショ 12 枚更新）。
- [x] Wave 5 独立最終パトロール Round 9（Gemini 4 Neon XHigh）PASS（**P0: 0 / P1: 0 / P2: 0**、`docs/audits/2026-12-13-B-185-v2-code-patrol-r9-final.md`）。
- [x] `main` (`e6e25c13`) との無競合マージ準備完了（`git merge-tree --write-tree main HEAD` 競合 0・`main` 未コミット非接触でブランチ待機）。
