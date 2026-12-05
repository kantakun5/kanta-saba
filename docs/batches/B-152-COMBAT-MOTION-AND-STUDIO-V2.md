# B-152: Fugu Combat Motion & Web Studio V2（実機 VFX 表現拡張・全 6 職 96 モーション全面強化・Web 3D Studio 編集機能大幅強化）

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS（2026-12-05 検証・独立パトロール・実機 2 連続＆目視 QA 合格・本番未変更）**
- **対象モジュール・ディレクトリ**: `fugu-companion-client`, `fugu-companion-fabric`, `distribution/combat-studio/`, `docs/`
- **並列隔離確認**: 稼働中レーン（`B-149` / `B-150` / `B-151`）との変更ファイル重複 0 件（`FuguCompanionClient.java`・`raid/`・`fugu-villager-bridge` は一切触らない）
- **対象環境**: 検証スロット `slot-2` / `slot-3`（`-Target auto` 予約キュー経由）およびローカル `%APPDATA%\.minecraft\mods\`。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`FuguCore`・秘密・プレイヤー DB・`HelloC2S 0.1.0`・`fugu:media_*`・`FCS1`/`FCI1`/`FCM1`/`FCA1` プロトコルは一切変更しない**。

---

## 1. ゴールと 3 本柱

ユーザー合意済みの「フル強化パック＋全 6 職 96 クリップ一括底上げ」を、単一ソース JSON（`schemaVersion: 1` 後方互換維持）で実機と Web 3D Studio の双方に完全同期実装する。

### 柱 1: 実機 3D VFX・モーション表現エンジン V2（`fugu-companion-client` / `fugu-companion-fabric`）
1. **キレ用イージング 4 種追加（計 10 種・Java / JS 完全一致）**:
   - 既存 6 種: `linear`, `easeInQuad`, `easeOutQuad`, `easeInOutCubic`, `easeOutCubic`, `step`
   - 追加 4 種: `easeInExpo`（限界溜め）、`easeOutExpo`（爆発的一閃）、`easeOutBack`（振り抜きしなり反動）、`easeInOutBack`（大技メリハリ）
2. **武器軌跡 (`TrailEvent`) の実機リアル化＆方向自在化（`schemaVersion: 1` 後方互換）**:
   - オプショナル項目追加（未指定時は既存互換デフォルト）:
     - `tiltDeg`（`NaN` 時は自動推定、`-90°〜+90°` で水平薙ぎ・袈裟斬り・縦兜割りを指定）
     - `rollDeg`（既定 `0°`、斬撃面のひねり）
     - `style`（既定 `"crescent"`: `crescent`=武器追従リボン＋三日月斬撃波 / `ribbon`=武器追従リボン単体 / `ring`=360° 旋風斬撃 / `thrust`=前方突き貫通閃光）
     - `radiusScale`（既定 `1.0`、`[0.5, 2.2]` で大斧・大鎌・短剣のリーチ差を表現）
   - Web 側にのみ存在した **武器先端〜根元の実軌跡 Swept Ribbon** を実機 `PixelVfxMath.buildTrailQuads` に本格実装し、二重発光層（本体＋加算コア）で 3D 空間描画する。
3. **新パーティクル種 4 種（計 10 種）＋新アンカー 2 種（計 8 種）**:
   - 新種別: `pixel_shockwave`（地面水平衝撃波リング）、`pixel_pillar`（光の柱／雷柱／隕石柱／冥界柱）、`pixel_vortex`（螺旋上昇・収束オーラ渦）、`pixel_trail_dust`（踏み込み・回避の足元ダスト＆残像粒）
   - 新アンカー: `leftArm`（左手刃・盾・両手詠唱）、`feet`（足元地面 `y=0.08` 基準）
4. **性能・安全ガード**:
   - `reduceMotion` 時はセグメント・サンプル密度・パーティクル上限を確実に削減。
   - 1 アクターあたりクワッド数・パーティクル数に上限を設け、NaN/Infinity や極端値でもクラッシュ 0 を保証。

### 柱 2: Web 3D Combat Studio V2 編集機能大幅強化（`distribution/combat-studio/`）
1. **フル編集操作**:
   - トラック別 `+` 追加ボタン（現在フレームにボーンキー／軌跡／パーティクル／判定／カメラ／カットイン／SE を追加）。
   - インスペクタ上部に「複製」「削除」「現在フレームへ移動」操作、ボーン未キー時の「現在ポーズでキー作成」ボタン。
   - **Undo (`Ctrl+Z`) / Redo (`Ctrl+Y` / `Ctrl+Shift+Z`)** 履歴スタック（最大 50 段階）＋未保存 `*` バッジ＋「再読込」。
2. **タイムライン直感操作**:
   - 区間バーの横ドラッグ移動＆左右端ハンドルドラッグ伸縮、キーフレーム／SE ダイヤの横ドラッグ移動。
   - 骨格トラックの **7 ボーン個別展開トグル（`▸ 骨格`）**（既定は 1280x720 フィットのコンパクト表示、展開で各ボーン行を個別表示・選択可能）。
3. **3D ビューポート直接操作＆クリップ全体ツール**:
   - Three.js Raycaster による **3D ボーン直接クリック選択**＋選択ボーンのハイライト枠表示。
   - ボーン `rot` / `pos` のスライダー＋数値入力併用＆リセット。
   - 未選択インスペクタで **クリップ設定**（`name` / `totalFrames` / `weapon`）および **ワンクリック加工ツール**（強度倍率 `0.9x/1.1x`・全体速度リタイミング・左右ミラー）。
4. **V2 プレビュー完全一致＆二重同期**:
   - `motion-eval.js` / `viewer3d.js` を Java `PixelVfxMath` / `MotionTimelineEvaluator` と 100% 同期。
   - `server.mjs` は `127.0.0.1` ループバック限定・厳格 ID 検証を維持し、`syncClient=1`（マイクラ即ホットリロード）＋任意 `syncBundled=1`（リポジトリ resources 同期）に対応。

### 柱 3: 全 6 職 96 クリップのモーション＆VFX 全面強化
- 全 6 職（`hunter`, `warrior`, `mage`, `assassin`, `priest`, `necromancer`）× 16 クリップ = **96 クリップ** を以下方針で全面強化:
  1. **4 拍子アクション曲線**: 予備動作（`easeInExpo`/`easeInOutBack`）→ 爆発的振り抜き（`easeOutExpo`/`easeOutBack`）→ ヒット余韻 → 残心戻り（7〜10 キーフレーム高密度化）。
  2. **職別シルエットと新 VFX 最適化**:
     - `hunter`: 袈裟/逆袈裟斬撃角・ステップ `pixel_trail_dust`・必殺雷柱 `pixel_pillar`＆衝撃波
     - `warrior`: 縦兜割り (`tiltDeg: 78°〜86°`)・大薙ぎ (`radiusScale: 1.3+`)・旋風 `style: "ring"`＋`pixel_vortex`・粉砕/必殺 `pixel_shockwave`＆紅蓮 `pixel_pillar`
     - `mage`: 浮遊詠唱・魔導陣 `style: "ring"`・`leftArm` 両手収束・氷結/聖域 `pixel_shockwave`＋`pixel_vortex`・メテオ `pixel_pillar`
     - `assassin`: 低重心高速連撃・`weapon`＋`leftArm` 交差斬撃・貫通突き `style: "thrust"`・影歩 `pixel_trail_dust`＋`easeOutExpo` スナップ
     - `priest`: 聖光天柱 `pixel_pillar`・癒やし地面光輪 `pixel_shockwave`＋`pixel_vortex`・聖槍 `style: "thrust"`・セラフィム降臨演出
     - `necromancer`: 大鎌広域刈り取り (`radiusScale: 1.3`)・冥界召喚陣 `pixel_shockwave`＋`pixel_vortex`・氷獄縦斬り・死霊王二重 `pixel_pillar`
  3. **完全回帰互換契約**:
     - 96 クリップ全件で `distribution/combat-studio/motions/` ⇔ `fugu-companion-client/src/main/resources/fugu-companion/motions/` の **SHA-256 完全一致**。
     - 既存テスト期待窓（`hunter_ult` 14F カットイン `timeScale=0.35` / 30F ヒットボックス `hitstopFrames=4` / `electric_arc_01` `[6F〜38F]`、`hunter_basic_1` 12F `#06B6D4`/`#67E8F9`、4 職必殺 8F+ カットイン＋軌跡＋粒子、`mage_sanctuary` 12F+ 粒子、`assassin_flurry` 10F+ 軌跡）を 100% 維持。

---

## 2. 並列実行ウェーブ計画（ファイル重複 0）

- **Wave 1（並列 2 レーン）**:
  - `Lane 1A`（Hydrogen）: Java 側エンジン拡張（`fugu-companion-client` + `CombatWorldVfxRenderer.java` + 単体テスト）
  - `Lane 1B`（Hydrogen）: Web 3D Studio V2（`distribution/combat-studio/` 全体＋`verify-studio.mjs` 拡充）
- **Wave 2（並列 6 レーン・職別完全分離）**:
  - `Lane 2A`〜`Lane 2F`（Hydrogen × 6）: 各職 16 クリップを強化し、Studio 側・Bundled 側の両ディレクトリへ byte-identical 書き込み
- **Wave 3（検証・独立パトロール・実機＆目視 QA）**:
  - ワークツリー隔離 Gradle 単体テスト（`fugu-companion-client` + `fugu-companion-fabric`）＆ `remapJar` `BOT_HITS=0` 確認
  - Web Studio Playwright 自動検証（`verify-studio.mjs`）＋ スクショ保存
  - 独立パトロール（`agy-neon`、read-only）2 系統（Java＋Web Studio / 96 モーション品質）→ P0:0 / P1:0 まで修正
  - 実 Minecraft 26.2 クライアント Bot 検証（`real-client-test.ps1 -Scenario combat-p5 -Target auto -Owner ses-b152-motion-studio-v2` **2 回連続 PASS** ＋ `combat-p3` 回帰 PASS）
  - 独立 Visual QA（`claude-opus-5-5-high` / `claude-sonnet-5-5-high`、`read_only`）で Web Studio スクショ＋実クライアント 6 職スクショを目視合格判定
- **Wave 4（統合・配置・片付け）**:
  - 監査レポート・目視 QA レポート・証跡 PNG 保存＆本計画書 `CLOSED PASS` 化
  - `fugu-coord.ps1 acquire -Resources merge -Wait` → `check-main-clean` → `main` マージ＆最終テスト → `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 更新 → `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` 配備（および `%APPDATA%\.minecraft\config\fugu-companion\motions\` 存在時の同期）→ `release` → `lane-done` → worktree＆ブランチ削除

---

## 3. 完了条件（Definition of Done）

- [x] Java 側・Web Studio 側で新イージング 10 種・新パーティクル 10 種・新アンカー 8 種・武器追従リボン＆傾斜/回転/突き軌跡が完全一致し単体テスト全 PASS（206/206）。
- [x] Web 3D Studio V2 の編集機能（追加/複製/削除、タイムラインドラッグ移動＆伸縮、ボーン別展開、3D ボーンクリック選択、スライダー、Undo/Redo、クリップ加工ツール、1280x720 オーバーフロー 0）が `verify-studio.mjs` 全 PASS。
- [x] 全 6 職 96 クリップが全面強化され、Studio ⇔ Bundled SHA-256 96/96 完全一致。
- [x] `FuguCompanion-0.1.6-S9.jar` の `BOT_HITS=0`、独立パトロール両系統 PASS（Patrol A Round 2 P0:0/P1:0・Patrol B P0:0/P1:0）。
- [x] 実 Minecraft 26.2 クライアント検証（`combat-p5` 2 連続 PASS ＋ `combat-p3` 回帰 PASS）および独立 Visual QA（Web Studio＋実機スクショ計 11 枚）PASS。
- [x] 本番 `26.2 - コピー`・秘密・プレイヤー DB・`FuguCore`・既存プロトコル・`FuguGachaTickets.zip` 未変更、`main` マージ・リース解放・worktree 片付け完了。

詳細証跡: [検証レポート](../audits/2026-12-05-B-152-verification.md) / [Visual QA レポート](../audits/2026-12-05-B-152-visual-qa.md)
