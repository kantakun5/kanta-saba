# B-171: ハンター回避距離+3B・怒涛五連射強化・VFXエンジンV3＆全6職54スキル外野判別差別化

- **状態**: `CLOSED PASS`（2026-12-06）
- **ブランチ**: `feat/b171-combat-vfx-v3-hunter-dodge`
- **ユーザー承認**: 案A（フル V3：ハンター回避+3ブロック＋怒涛五連射サーバー＆モーション刷新＋Java/JS 1:1 VFXエンジンV3拡張＋全6職54スキルJSON固有シルエット化＋サーバー側 `CombatSkillVfxEffects` 外野判別演出）。

## 1. ハンター回避距離 +3 ブロック（`fugu-combat` + `hunter_dodge` / `hunter_just_dodge`）

- `CombatModeService.java`:
  - 職業別の回避速度ヘルパー `dodgeHorizontalSpeed(CombatJob)` / `dodgeVerticalSpeed(CombatJob)` を新設。
  - **Hunter**: 水平 `1.62` / 垂直 `0.24`（現行 `1.05` / `0.22` 比で MC 空中減衰 `0.91/t` 物理計算上 **+3.0 ブロック延長**、平地約 8 ブロック）。回避時に `CLOUD`＋`END_ROD` の長い風斬り尾パーティクルを追加。
  - 他 5 職（Warrior / Mage / Assassin / Priest / Necromancer）: 現行 `1.05` / `0.22` を完全維持。
- `hunter_dodge.json` / `hunter_just_dodge.json`: 関節 `pos` 浮きを撤去し、長距離疾風ダッシュに合う前傾スライドフォーム＆風螺旋トレイルへ整備。

## 2. 怒涛五連射（`hunter_rapid`）五連射感の全面強化

- **サーバー側（`SkillService.rapid()` ＋ `CombatSkillVfxEffects.playRapidShot()`）**:
  - 通常 3 発／進化「怒涛五連射」5 発の **全発射ティックごとに個別演出** を発火（標的不在の空撃ちでも弾道・音・マズル火花が 5 連射で飛ぶ）。
  - 1〜4 発目: 鋭いシアン/水色 `DUST`＋`CRIT` 高速弾道ライン＋マズル火花＋ピッチ段階上昇のクロスボウ音（`1.05 → 1.15 → 1.25 → 1.38`）。
  - 5 発目フィニッシュ: 太い金白 `END_ROD`＋`ELECTRIC_SPARK`＋`FLAME` 貫通ライン＋重厚クリティカル音（pitch `1.55`）＋着弾衝撃火花。
- **3D モーション（`hunter_rapid.json`）**:
  - `totalFrames: 44`、5 発独立発射フレーム（`F6, F12, F18, F24, F31`）＋各発直後の鋭い反動キック（5 回リコイル、関節浮きゼロ）。
  - `trails`: **5 本の時間差 `thrust` ボルト**（`#38BDF8 → #22D3EE → #67E8F9 → #A5F3FC → #FDE047` 金白大型貫通弾）。
  - `particles`: 5 発同期マズルフラッシュ・高速矢線 (`pixel_arrows`)・5 発目破片バースト (`pixel_shards`)・足元反動砂煙。
  - `hitboxes` 5 発同期＆`sounds` 5 連射＋5 発目クリティカル音。

## 3. VFX エンジン V3（Java `PixelVfxMath` ＆ Web Studio `viewer3d.js` / `motion-eval.js` 1:1 拡張）

外野から 20 ブロック離れて見ても一目でスキル種別を識別できるよう、幾何学シルエットを大幅拡充する。

- **新 Trail スタイル 4 種追加（計 8 種: `crescent`, `ribbon`, `ring`, `thrust`, `helix`, `dome`, `grid`, `rain_bars`）**:
  1. `helix`: 進行軸または垂直軸に巻き上がる二重螺旋リボン（竜巻・追尾弾・吸収・祝福）。
  2. `dome`: 周囲を包む立体半ドーム結界メッシュ（イージス・聖域・鉄壁・煙幕・霊衣・アビス）。
  3. `grid`: 立体格子／檻／網メッシュ（投網・骨の檻・狩猟罠）。
  4. `rain_bars`: 上空から斜め／垂直に降り注ぐ複数本の光の矢柱・流星帯（ボルトの雨・メテオ・天罰・百獣斉射）。
- **新 Particle 種別 6 種追加（計 16 種）**:
  - `pixel_arrows`（上空／前方へ高速直進する矢・流星群）
  - `pixel_chains`（ジグザグ稲妻・鎖の連結ライン）
  - `pixel_petals`（ふんわり舞い上がる／舞い散る光の花弁・天使羽根）
  - `pixel_skulls`（ゆらゆら漂い上がる霊魂・骸骨オーブ群）
  - `pixel_runes`（足元／頭上に幾何学展開する魔法陣・標的レティクル）
  - `pixel_shards`（氷晶・岩片・爆風破片の鋭い放射飛散）
- Java (`MotionTimeline` / `PixelVfxMath`) と JS (`motion-eval.js` / `viewer3d.js` / `feedback.js` / `verify-studio.mjs`) を **1:1 決定論一致** で実装する。

## 4. 全 6 職 × 9 スキル（計 54 スキル JSON）固有シルエット刷新＋サーバー外野演出

- 同一職内で **(Trail 形状群 × Particle 種別群 × 空間アンカー × カラーテーマ)** が重複しないよう全 54 スキルを再設計し、Studio JSON と `fugu-companion-client` リソースを **96/96 SHA-256 完全一致（CRLF）** で同期する。
- `fugu-combat` に専用クラス `CombatSkillVfxEffects.java` を新設し、`SkillService.execute()` の 1 箇所から全 48+6 スキルの外野判別パーティクル（魔法陣・鎖・矢の雨・檻・花弁・ドーム・二重螺旋・ギロチン等）を自動再生する（他並列レーン `b169` が編集中の 5 個別 Executor へは非接触で競合最小化）。

## 5. 検証・完了基準

1. 全 96 モーション JSON の Studio ↔ Client Resources SHA-256 96/96 完全一致（CRLF 統一）＆ビルド JAR 同梱一致。
2. `:fugu-combat:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-companion-fabric:jar`（`BOT_HITS=0`）全 PASS（新設 V3 VFX＆回避＆五連射単体テスト含む）。
3. Web 3D Combat Studio `verify-studio.mjs` 全 PASS（新 4 トレイル＋新 6 粒子パリティ検査含む）。
4. 全 6 職の代表刷新スキル＋`hunter_rapid`（5連射複数フレーム）＋`hunter_dodge` の 3D スクリーンショットを撮影し、別モデル Visual QA（`claude-opus-5-5-high`）で外野判別性・5連射感・退行ゼロを PASS 確認。
5. 独立パトロール（read-only）PASS（`P0=0 / P1=0`）。
6. `main` マージ後、MOD JAR 再配置＆起動中 Web Studio (`http://127.0.0.1:4173`) で即反映確認。
