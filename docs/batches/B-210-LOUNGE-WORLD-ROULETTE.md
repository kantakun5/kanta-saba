# B-210: Fugu Lounge 3D ワールド直接操作ルーレット（視線ベット・卓上スポット別チップ・2D UI リアルタイム同期）

- **Status**: `READY_FOR_USER_VERIFY`（単体テスト 136/136 PASS・独立パトロール R2 PASS・実機 OpenGL 回帰 7 枚 PASS。B-210 新規ワールド直接操作の実機目視＆2-Bot テストは未検証）
- **Date**: 2026-12-09
- **Branch**: `feat/b210-lounge-world-roulette`
- **Worktree**: `fugu-wt/wt-b210-lounge-world-roulette`
- **Target Modules**: `fugu-lounge`, `distribution/`
- **Out of Scope**: `fugu-companion-client`, `fugu-companion-fabric`, `fugu-gacha`, `fugu-core-*`, 本番サーバー (`Desktop/26.2 - コピー`), `pins.json`
- **Base Completed Batch**: `B-204`（3D ヨーロピアン・ルーレットテーブル＋Companion 60fps 2D UI・全 157 スポット・97.3% RTP・国庫直結・練習モード）

---

## 1. 確定要件（案1 / おすすめ案・ユーザー承認済み）

経済仕様（チップ単位 `100 / 500 / 1,000 / 5,000 / 10,000`・1 スピン上限 `50,000C`・JST 日次上限 `500,000C`・97.3% RTP・国庫直結・家具価格 `20,000C`）および既存 `B-204` Companion 2D UI (`FLR1`/`FLC1`) は一切変更せず、ワールド上の 3D テーブルを直接操作して遊べる体験を追加する。

### ユーザーに見える操作仕様

| 操作 | 視線先ゾーン | 動作 |
|---|---|---|
| **右クリック** | **ラシャ上（全 157 スポット）** | 視線先スポットへ選択中のチップ単価で直接ベット（未着席時は安全な**無料練習モード**で自動着席） |
| **右クリック** | **ホイール上** | 3D スピン開始（マルチ相乗り時は Ready 切替。未着席時は練習モード自動着席＋案内） |
| **右クリック** | **チップラック上** | 選択チップ単価を循環切替（`100 → 500 → 1,000 → 5,000 → 10,000 → 100`） |
| **`Shift + 右クリック`** | **テーブル全域** | テーブル設定（フェルト色・ランプ切替等）を開く（2D ルーレット UI は `/menu` カジノに集約し、3D テーブルはワールド直接操作専用とする — 2026-12-09 ユーザー承認） |
| **左クリック** | **ラシャ上（全 157 スポット）** | 視線先スポットから選択チップ額を 1 枚取消 (`removeBet`) |
| **左クリック** | **ホイール上** | ベットあり時は **Undo** (`undoBet`)、ベット 0 時は **Rebet** (`rebet`) |
| **左クリック** | **チップラック上** | **本番コイン ⇄ 無料練習モード** 切替 (`setMode`) |
| **`Shift + 左クリック`** | **テーブル全域** | 既存の所有者回収を維持 |

---

## 2. アーキテクチャ・詳細設計

### 2.1 純 Java ワールド幾何・視線ヒットテスト (`RouletteWorldGeometry.java`)

既存の `generate_lounge_models.py`（`build_roulette_table_half`・`generate_roulette_felt_texture`）と 1 ピクセルも狂わない厳密な座標契約を採用する。

- **テーブルローカル座標系 (`LoungeGeometry.rouletteWorldToLocal`)**:
  - 基準平面: `localY = 0.0`（床 + `0.88m` のラシャ上面）
  - 最大視線リーチ: `5.0m`
  - 視線レイ `(eyeLocal, dirLocal)` と平面 `y = 0.0` の交点 `(lx, lz)` を計算（`dirLocal.y() < -1e-4`、距離 `t ∈ [0.1, 5.0]`）。
- **ゾーン判定 (`Zone`: `WHEEL`, `CHIP_RACK`, `FELT`, `NONE`)**:
  1. `WHEEL`: ホイールボウル中心 `(-0.90, 0.0)` からの距離 `<= 0.48m`（または `lx ∈ [-1.42, -0.38]` かつ `lz ∈ [-0.48, +0.48]`）
  2. `CHIP_RACK`: 北側チップラック `lx ∈ [0.06, 1.04]` かつ `lz ∈ [-0.76, -0.42]`
  3. `FELT`: ベッティングラシャ `lx ∈ [0.00, 1.2125]` かつ `lz ∈ [-0.375, +0.375]`
     - UV 変換: `u = (lx / 1.2125) * 416.0`, `v = ((lz + 0.375) / 0.750) * 256.0`
- **全 157 スポット逆引き (`resolveSpotAtUv(u, v)`) および中心座標 (`spotLocalPos(spotId)`)**:
  - `0` セル: `u ∈ [8, 36]`, `v ∈ [24, 150]`
    - 右境界 `u ∈ [30.5, 41.5]` のうち `v` 位置に応じて `H_0_3` / `H_0_2` / `H_0_1`、行境界交点で `ST_0_2_3` / `ST_0_1_2`、下端交点 `v ≈ 150` で `C_0_1_2_3`。
  - `1..36` 12×3 グリッド: `x0 = 36`, `colW = 28` (`u ∈ [36, 372]`), `y0 = 24`, `rowH = 42` (`v ∈ [24, 150]`)
    - 行 `row = 0` (`3..36`), `row = 1` (`2..35`), `row = 2` (`1..34`)
    - 境界スナップ許容幅: 横 `EDGE_U = 5.5px`、縦 `EDGE_V = 7.5px`
    - 下端境界 (`v ∈ [142.5, 155.0]`): 列中央なら **Street** (`ST_*`)、列境界なら **Six Line** (`L_*`)
    - 内部交点（縦境界 かつ 横境界）: **Corner** (`C_*`)
    - 縦境界のみ / 横境界のみ: **Split / Half** (`H_*`)
    - セル内部: **Straight** (`S_*`)
  - `2:1` コラム: `u ∈ [372, 408]`, `v ∈ [24, 150]`（row 0 = `COL_3`, row 1 = `COL_2`, row 2 = `COL_1`）
  - ダズン: `u ∈ [36, 372]`, `v ∈ [150, 192]`（幅 112px ごとに `DOZ_1`, `DOZ_2`, `DOZ_3`）
  - アウトサイド: `u ∈ [36, 372]`, `v ∈ [192, 234]`（幅 56px ごとに `LOW`, `EVEN`, `RED`, `BLACK`, `ODD`, `HIGH`）

### 2.2 卓上スポット別 3D チップ山描画 (`RouletteTableVisuals.java`)

- 従来の単一 `chipsDisplay` を拡張し、現在ベット中のスポットごと (`Map<String, Long> spotTotals`) に `RouletteWorldGeometry.spotLocalPos(spotId)` 上へ `ItemDisplay` チップ山を描画する（最大 `MAX_SPOT_CHIP_DISPLAYS = 24` でエンティティ数を安全上限に制限・余剰分は金額上位 24 スポットを表示）。
- スケールは `0.34f` とし、隣接スポット同士の過度なめり込みを防止しつつ、金額に応じて `poker_chip_pot_low` / `poker_chip_pot_mid` / `poker_chip_pot_high` モデルを切替。
- 既存の `despawn()` / `despawnWorldEntities()` と PDC タグ (`roulette_spot_chip_*`) で完全清掃・孤立エンティティゼロを保証する。

### 2.3 ワールド直接操作ルーティング＆視線ライブ HUD (`RouletteManager.java` & `LoungeProtectionListener.java`)

- `RouletteManager` にプレイヤー単位の選択チップ額 `selectedChipCoinsByPlayer`（既定 `100L`、ログアウト時クリーンアップ）と、ワールド操作ハンドラを追加：
  - `handleWorldInteract(Player player, InstallationRecord rec, boolean isLeftClick)`
  - 既存の `seatOrOpen`, `placeBet`, `removeBet`, `undoBet`, `rebet`, `setMode`, `spin` をそのまま再利用し、経済整合性・国庫ソルベンシー・2D Companion UI 同期 (`onTableUpdated`) を 100% 維持。
- `LoungeProtectionListener`:
  - `onPlayerInteractEntity` (`ROULETTE_TABLE`):
    - `player.isSneaking()` (`Shift + 右クリック`): 従来の 2D Companion UI / バニラメニューを開く。
    - 非スニーク（通常右クリック）: `rouletteManager.handleWorldInteract(player, rec, false)` を実行。
  - `onEntityDamageByEntity` (`ROULETTE_TABLE`):
    - `player.isSneaking()` (`Shift + 左クリック`): 既存の所有者回収を維持。
    - 非スニーク（通常左クリック）: `rouletteManager.handleWorldInteract(player, rec, true)` を実行。
- リアルタイム視線ガイド（`RouletteManager.tick()` 内、2 tick 間隔で近傍 `<= 5.0m` のオンラインプレイヤーを走査）:
  - テーブル平面に視線が当たっている間だけ ActionBar に狙い先・倍率・選択チップ・練習/本番モード・操作ガイドを表示。
  - `FELT` スポット照準中は 4 tick ごとに `player.spawnParticle` で対象スポット位置に極小のゴールド粒子を本人のみに表示（他プレイヤーの視界を汚さない）。
  - スピン中 (`Phase.SPINNING`) は視線ガイドでベット操作を誤認させないよう「スピン中...」表示に切替。

---

## 3. タスク分解・担当割り当て

| 担当 | 作業内容 | 対象ファイル |
|---|---|---|
| **実装係 A（幾何＆ビジュアル）** | `RouletteWorldGeometry` 新設（レイキャスト・3 ゾーン・全 157 スポット往復）、`RouletteTableVisuals` のスポット別 3D チップ山描画拡張、単体テスト `RouletteWorldGeometryTest` | `fugu-lounge/.../roulette/RouletteWorldGeometry.java`, `RouletteTableVisuals.java`, `RouletteWorldGeometryTest.java` |
| **実装係 B（操作＆HUD＆保護）** | `RouletteManager` のワールド操作・チップ単価切替・視線 ActionBar/粒子ガイド、`LoungeProtectionListener` の右/左クリック＆Shift 導線ルーティング、単体テスト `RouletteWorldInteractionTest` | `fugu-lounge/.../roulette/RouletteManager.java`, `LoungeProtectionListener.java`, `RouletteWorldInteractionTest.java` |
| **独立パトロール（別担当）** | 実装完了後の全差分・設計整合・バグ・エッジケース・競合/セキュリティ監査、指摘ファイル出力 | `docs/audits/2026-12-09-B-210-patrol.md` |
| **指揮官（ビルド・テスト・実機検証管理）** | 全単体テスト実行・結果記録、実機検証（スロット予約キュー経由・スクショ証拠）、最終受け入れ判断 | `docs/audits/2026-12-09-B-210-verification.md` |

---

## 4. Definition of Done

- [x] `RouletteWorldGeometry` で全 157 スポットの `spotLocalPos` → `resolveSpotAtUv` 往復 100% 一致＆4 方位レイキャスト単体テスト PASS
- [x] `fugu-lounge` 全単体テスト（既存＋新規）100% PASS（24 スイート 136/136・結果を `docs/audits/2026-12-09-B-210-verification.md` へ保存）
- [x] 独立パトロール合格（R2 `PASS`・`P0=0 / P1=0 / P2=0`・指摘を `docs/audits/2026-12-09-B-210-patrol.md` へ保存）
- [x] `fugu-lounge` + `docs/` 以外のモジュール非接触を確認
- [ ] 実機検証（既存 OpenGL 回帰 `lounge-roulette-ui` 7 枚は `slot-2` で証拠付き PASS。B-210 新規ワールド直接操作の実機目視＆2-Bot テストは未検証）
