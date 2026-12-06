# B-184: 本格釣り＆フィッシング大会・魚図鑑・拠点水槽ディスプレイ（`fugu-fishing` 新設）

作成: 2026-12-06  
状態: **計画**（独立セッション着手用・数値提案あり／実装前にユーザー確認）  
対象モジュール: **`fugu-fishing` 新設単独**（他稼働レーンと完全ゼロ競合・`settings.gradle.kts` への 1 行追加はマージ時に統合）  
推奨ブランチ / worktree: `feat/b184-fishing-zukan-tank` / `wt-b184-fishing`  
推奨レーン ID: `ses-b184-fishing`

---

## 1. ゴール / 非ゴール

### ゴール
- マイクラの釣り体験を「まったりソロ収集 × 拠点装飾 × みんなで大会」の 3 軸で一気にリッチ化する完全独立プラグイン **`fugu-fishing`** を新設する。
- 既存の釣りガチャチケット抽選（`fugu-gacha` の `GachaFishingListener`）を一切壊さず、100% 共存させる。
- バニラ参加でもフル機能が遊べる `/menu` 準拠の 54 枠チェスト GUI（`/fish`）と ActionBar ミニゲームを提供する。

### 非ゴール（このバッチでやらないこと）
- `fugu-gacha` / `fugu-command-hub` / `fugu-villager-bridge` / `fugu-companion-*` / `fugu-combat` 等、他モジュールのコードは編集しない（`/menu` へのボタン追加は別バッチまたは後続統合で対応）。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・Discord 進捗報告には触れない。
- `companion-required: false` を厳守する。

---

## 2. 仕様案と数値テーブル（提案値：着手前にユーザー最終確認）

### 2.1 カスタム魚カタログ（全 35 種・5 レア度）
バイオーム（海・暖かい海・冷たい海・川・沼・ジャングル・氷原・洞窟/地下水面・ネザー溶岩/エンド除外）・時間帯（朝/昼/夕/夜）・天候（晴/雨/雷雨）で出現魚種が変化する。

| レア度 | 種類数 | 基本出現率 | サイズ幅 (cm) | 基本売値目安 (コイン) | 代表魚の例 |
|---|---:|---:|---|---:|---|
| **Common** | 12 種 | 52% | 15〜55 cm | 40〜90 | フナ・アジ・イワシ・川フグ・カサゴ等 |
| **Uncommon** | 10 種 | 27% | 30〜90 cm | 120〜240 | サーモン大・マダイ・ウナギ・ヒラメ・トラフグ等 |
| **Rare** | 7 種 | 14% | 50〜150 cm | 350〜650 | クロマグロ・イトウ・チョウチンアンコウ・黄金鯉等 |
| **Epic** | 4 種 | 5.5% | 90〜260 cm | 1,000〜1,800 | リュウグウノツカイ・メガロドン幼体・深海クラーケン等 |
| **Legendary** | 2 種 | 1.5% | 180〜450 cm | 3,500〜6,000 | 伝説の黄金フグ王・星海のクジラ（雨夜・特定バイオーム限定） |

- **サイズ倍率査定**: 同魚種の基準中央サイズ比 `0.7x〜1.8x`（最大記録更新時は「NEW RECORD!」演出＆称号進捗）。
- **既存バニラ宝/ゴミ枠**: バニラのエンチャント本・サドル・名札等はそのまま保持し、魚系（`COD` / `SALMON` / `TROPICAL_FISH` / `PUFFERFISH`）を釣った時のみカスタム魚抽選を行う。

### 2.2 引き上げミニゲーム＆釣り餌（任意・バニラ完全対応）
- **引き上げミニゲーム（Rare 以上で発動、Common/Uncommon はテンポ重視で即時釣獲）**:
  - 浮きを引き上げた瞬間、ActionBar に 15 マスの緑ターゲットゾーンと動くカーソルが表示（最大 6 秒・3 回ヒットで成功）。
  - 緑ゾーンで右クリック成功すると **サイズ +15%〜+35% ＆ 売値 +25%** ボーナス。失敗しても魚は消えず通常サイズで釣れる（ストレスゼロ設計）。
  - `/fish toggle minigame` でミニゲーム ON/OFF 切替可（OFF 時は通常サイズで即時釣獲）。
- **専用釣り餌（SINK 要素・`/fish shop` で購入）**:
  - ミミズ餌（50 コイン / 10 個：Rare 以上率 +3%）、発光ルアー（250 コイン / 10 個：夜・深海魚率 +8%）、黄金撒き餌（800 コイン / 5 個：サイズ平均 +20%＆Legendary 枠 +1%）。

### 2.3 魚図鑑・市場買取・経済安全上限
- **魚市場買取（`/fish sell` / `/fish` GUI 内）**:
  - 釣った魚を一括または個別売却し、`CurrencyService`（`fugu-core-api`）経由でコイン付与。
  - **インフレ防止（提案値）**: 魚売却の日次コイン上限 **15,000 コイン/日**（02:00 JST リセット、上限到達後は図鑑・水槽・保管は継続可）。
  - **AFK 釣り対策**: 同一座標・完全同一視点（yaw/pitch 変化 0）の連続釣獲が 15 回を超えるとカスタム魚＆大会スコアを一時停止（少し動けば即時解除）。
- **魚図鑑コンプ報酬（1 回限り・称号＆コイン）**:
  - 10 種（1,000 コイン）・20 種（3,000 コイン）・30 種（8,000 コイン）・全 35 種コンプリート（20,000 コイン＋称号「海神の釣り師」）。

### 2.4 拠点水槽＆魚拓ディスプレイ（Display Entity）
- `/fish display` または専用アイテム「魚拓フレーム / ガラス水槽キット」（SINK：魚拓 1,500 コイン / 水槽 5,000 コイン）を拠点の壁・床に設置し、手に持ったカスタム魚を右クリックで展示。
- `ItemDisplay`（回転/泳ぎ揺れ 10-tick 補間アニメ）＋ `TextDisplay`（魚名・サイズ cm・釣獲者名・レア色）で立体表示。
- **上限・保護**: 1 人最大 **6 台**、レイドワールド（`fugu_raid*`）設置禁止、非所有者・爆発・ピストン・背面ブロック破壊から Fail-Closed 保護、Shift+左クリックで安全回収（魚アイテム返却）、`setPersistent(false)`＋PDC 管理＋`EntitiesLoadEvent` 再同期で孤立エンティティ 0。

### 2.5 10 分間フィッシング大会（`/fish tourney`）
- **開催方式**: 毎時 00 分の自動開催（オンライン 2 名以上で開始、設定で 1 名ソロ開催もテスト可）または `/fish tourney vote` 投票開始（CD 30 分）。
- **種目ローテーション**: ①最大サイズ部門（1 匹の最大 cm）／ ②合計レアポイント部門 ／ ③指定魚種ハンティング部門。
- **演出＆報酬**: BossBar で残り時間＆ライブ Top 3 表示、終了時に花火＆結果発表。1 位 **3,000 コイン** / 2 位 **1,500 コイン** / 3 位 **800 コイン** / 参加賞 **300 コイン**（最低 1 匹釣獲）。

---

## 3. ロックした判断（契約・互換性・安全制約）

1. **他モジュール完全非接触**: `fugu-fishing` モジュール単独で完結させる。`fugu-gacha` の `GachaFishingListener` は `PlayerFishEvent` をそのまま通過させ、イベントをキャンセルしない（`EventPriority.HIGH` 以降・非破壊でカスタム魚アイテムをドロップ/付与）。
2. **PDC 契約（他バッチ連携用・不変キー）**:
   - `fugu_fishing:fish_id` (STRING, 例: `golden_fugu_king`)
   - `fugu_fishing:rarity` (STRING: `COMMON` / `UNCOMMON` / `RARE` / `EPIC` / `LEGENDARY`)
   - `fugu_fishing:size_cm` (DOUBLE)
   - `fugu_fishing:weight_kg` (DOUBLE)
   - `fugu_fishing:catcher_uuid` (STRING)
   - `fugu_fishing:caught_at` (LONG epoch ms)
   - ※ `B-185`（料理）はこれら PDC を参照するだけのソフト連携とし、強依存を作らない。
3. **永続化**: `plugins/FuguFishing/fishing.db`（SQLite WAL、`synchronous=FULL`、起動時 `PRAGMA integrity_check`、原子保存）。テーブル：`fish_dex`（プレイヤー別発見＆最大サイズ）、`fish_displays`（水槽/魚拓座標・魚データ）、`tourney_history`、`player_daily_sell`。
4. **GUI デザイン**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) 準拠（54 枠チェスト、`#3F3F3F` タイトル、非ネオン、BMP 記号統一、クリック保護＆連打デバウンス）。
5. **経済整合**: コイン増減は必ず `CurrencyService`（`fugu-core-api`）＋一意 `operationId` を使用し、売却時のアイテム削除→入金失敗時ロールバックを保証する。
6. **コマンド設計**: プレイヤー向け `/fish [dex|sell|shop|rank|tourney|display|toggle|help]`、OP 検証用 `/fish admin <starttourney|endtourney|give|resetdaily>`（`fugu.fishing.admin` `default: op`）。

---

## 4. 手順 / レーン分割

1. **事前準備**:
   - `fugu-coord.ps1 status` / `check-main-clean` 確認 → 専用 worktree（`wt-b184-fishing`, `feat/b184-fishing-zukan-tank`）を作成し `fugu-coord.ps1 lane-register -Session ses-b184-fishing -Modules fugu-fishing -Batch B-184` を登録。
   - ユーザーへ §2 の数値・仕様提案を確認してから実装開始。
2. **Wave 1 — コア＆カタログ＆永続化**:
   - `fugu-fishing` Gradle モジュール雛形、`FishCatalog`（35 種＋バイオーム/時間/天候テーブル）、決定論サイズ計算、`FishingDatabase`（SQLite WAL）、`FishItems`（PDC 契約）。
3. **Wave 2 — 釣りリスナー・ミニゲーム・餌・経済＆AFK ガード**:
   - `FishingListener`（`GachaFishingListener` 非干渉）、ActionBar 引き上げミニゲーム、`FishingSellService`（日次上限 15,000・原子ロールバック）、AFK 検知、`BaitShopService`。
4. **Wave 3 — 54 枠 GUI・水槽/魚拓 Display・フィッシング大会**:
   - `/fish` 54 枠 GUI（図鑑/売却/餌ショップ/サイズランキング/大会/設定）、`FishDisplayManager`（`ItemDisplay`/`TextDisplay`＋チャンク再同期＋保護）、`FishingTournamentService`（BossBar＋3 種目＋報酬）。
5. **Wave 4 — 単体テスト・独立パトロール・ライブ検証・Visual QA**:
   - `:fugu-fishing:test :fugu-fishing:jar --rerun-tasks --no-daemon` 全 PASS。
   - 独立コードパトロール（`P0:0 / P1:0`）。
   - ライブシナリオ `distribution/live-test/scenarios/b184-fishing.mjs` 新設＆空きスロット（`slot-2`/`slot-3`）で **2 回連続 PASS**（釣獲・ミニゲーム・売却＆上限・水槽設置＆再読込復元＆保護・大会開始→終了報酬・既存 `fugu-gacha` 釣りチケ共存・`fuguVia=0`）。
   - スクショ撮影＆独立マルチモーダル Visual QA PASS（水槽/魚拓の視認性・図鑑 GUI・豆腐 0）。
6. **Wave 5 — `main` 統合＆片付け**:
   - `merge` リース取得 → `settings.gradle.kts` / `stage-prod-26.2.ps1` 登録確認 → `main` マージ → `STATUS.md` / `NEXT-CONTEXT.md` / 本計画書 `CLOSED` 更新 → マージ後 `:fugu-fishing:test` → リース解放・`lane-done`・worktree 片付け。

---

## 5. 完了条件

- [ ] `:fugu-fishing:test` 全スイート PASS（35 種カタログ・バイオーム/時間抽選・SQLite 永続化・日次売却上限＆ロールバック・AFK 検知・水槽保護・大会集計）。
- [ ] 独立コードパトロール **PASS（P0: 0 / P1: 0）**（`docs/audits/YYYY-MM-DD-B-184-patrol.md`）。
- [ ] 実 Paper ライブテスト `b184-fishing` **2 回連続 PASS**（`fuguVia=0`、孤立エンティティ 0、既存釣りチケ非干渉確認）。
- [ ] 独立マルチモーダル Visual QA **PASS（P0: 0 / P1: 0）**（`docs/audits/YYYY-MM-DD-B-184-visual-qa.md` + 精選スクショ保存）。
- [ ] `docs/audits/YYYY-MM-DD-B-184-verification.md` 作成、`main` 統合＆後片付け完了。

---

## 6. 実装チャットへの依頼文（別セッション開始用コピペ）

```text
docs/batches/B-184-FISHING-TOURNAMENT-ZUKAN-TANK.md に従って B-184（fugu-fishing 新設：本格釣り＆フィッシング大会・魚図鑑・拠点水槽ディスプレイ）を進めてください。
最初に AGENTS.md の並列ルールに従い fugu-coord.ps1 status と check-main-clean を確認し、専用 worktree とレーン ses-b184-fishing を作成してください。
着手前に §2 の数値提案（レア率・日次売却上限・大会報酬・水槽上限）を確認し、OK が出たら実装→単体テスト→独立パトロール→空きスロットで実機ライブ 2 回連続 PASS→Visual QA PASS→main 統合まで完結させてください。
他モジュール・本番サーバー・pins.json には一切触れないこと。
```
