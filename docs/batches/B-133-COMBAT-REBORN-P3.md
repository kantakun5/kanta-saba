# B-133: Fugu Combat Reborn Phase 3 — Web 3D モーション＆VFX タイムラインビューア・肩越し三人称視点・`/combat studio`

- 作成日: 2026-12-04
- 親計画: `C:\Users\12100f\.opencode\plan\FUGU-COMBAT-REBORN-PLAN.md`（Phase 3）
- 前提完了: `docs/batches/B-131-COMBAT-REBORN-P1.md` / `docs/batches/B-132-COMBAT-REBORN-P2.md`（292/292 単体 PASS・ライブ 3 連続＋回帰全 PASS・実クライアント Bot 2 連続 PASS・目視 QA PASS）
- 対象モジュール・ディレクトリ: `distribution/combat-studio/`, `distribution/scripts/combat-studio.ps1`, `fugu-companion-client`, `fugu-companion-fabric`, `fugu-combat`
- 対象環境: 検証サーバー `C:\Users\12100f\Desktop\26.2`（本番 `26.2 - コピー`・`FuguCore`・秘密・プレイヤー DB・`HelloC2S 0.1.0`・`fugu:media_*` は一切触らない）

---

## 1. ゴールとスコープ

Phase 4（ハンター鳴潮風 60fps 骨格モーション＆専用ピクセルパーティクル本実装）に入る前に、**ユーザーが最短・最高精度でモーションと VFX をフレーム単位レビューでき、実機でも肩越し視点＆ホットリロード＆自動フレーム撮影で確認できる基盤**を完成させる。

1. **単一ソース・モーション＆VFX タイムライン JSON 仕様 (`schemaVersion: 1`, 60fps 基準)**
   - 1 技 = 1 JSON（`bones` / `trails` / `particles` / `hitboxes` / `camera` / `cutin` / `sounds` / `keyFrames`）。
   - Web 3D ビューアと `FuguCompanion` が同一 JSON を読み込み、同じイージング・フレーム時刻で評価する。
   - 初期サンプル兼実戦テンプレート 4 技（`hunter_basic_1`, `hunter_heavy`, `hunter_rapid`, `hunter_ult`）を `distribution/combat-studio/motions/` に格納し、Companion 側にもデフォルト同梱。
2. **動画編集ソフト風 Web 3D タイムラインビューア（`distribution/combat-studio/`、UAC・外部CDN 不要）**
   - 既存のローカル `three.module.js` / `OrbitControls.js` を `127.0.0.1` 限定ローカルサーバーから配信。
   - 3D プレビュー: マイクラ素体リグ（自スキン PNG 差し替え可）・武器・ピクセル斬撃軌跡・決定論的フレーム連動ピクセル粒子・ヒットボックス枠・必殺カットイン黒帯＆技名オーバーレイ・オニオンスキン（±2F / ±4F 残像）・7 視点プリセット（一人称／右肩三人称／左肩三人称／正面／真横／真上／自由オービット）。
   - マルチトラック・タイムライン: 7 トラック（骨格／武器軌跡／パーティクル／判定・ヒットストップ／カメラ／カットイン／SE）、Mute/Solo、再生/一時停止（`Space`）、1F 戻る・進む（`←`/`→`）、スロー（`0.1x / 0.25x / 0.5x / 1.0x`）、スクラブ直ドラッグ、A-B ループ、インスペクタ編集＆JSON 保存＆「ゲームへ即反映」同期。
   - 構造化レビュー指摘 1 クリック生成＆コピー（`[14F〜36F][particles: electric_arc_01] ...` 形式）。
3. **肩越し三人称カメラ（Fortnite / 鳴潮風）＋壁めり込み防止＋照準パララックス補正**
   - `CameraShoulderMixin`（MC 26.2 `Camera.alignWithEntity` TAIL 注入）により、戦闘モード三人称（またはスタジオ再生中）で右肩／左肩オフセット・高さ・距離（1.5〜4.5m）を滑らか補間で適用。
   - 8 コーナー 0.1m マージンの `ClipContext.Block.VISUAL` レイキャストで壁・床めり込みを防止。
   - プレイヤー視線レイ上の交点（3〜32m）へカメラを緩やかに収束させる照準パララックス補正で、クロスヘア中心とスキル／通常攻撃の当たり方向を一致させる。
   - 戦闘メニューに肩距離調整（`- / +`）を追加。
4. **JSON ホットリロード＆ゲーム内スタジオ（`/combat studio` ＋独立チャネル `fugu:combat_motion_s2c`）**
   - `fugu:combat_motion_s2c`（`FCM1` v1）を新規追加し、既存 `HelloC2S 0.1.0` / `FCS1` / `FCI1` / `fugu:media_*` は完全無変更。
   - `FuguCompanion` が `<gameDir>/config/fugu-companion/motions/`（および `combat.properties` の任意 `motionDir`）をクライアント再起動なしで自動ホットリロード。
   - 検証サーバーの `/combat studio [enter|exit|play <id> [speed]|pause|stop|frame <N>|speed <x>|reload|capture <id>|list]`（`fugu.combat.admin` 限定）でダミー設置・スロー／コマ再生・カットイン＆カメラ演出確認・要所フレーム自動スクショ保存を実行可能。

### 非ゴール（Phase 4〜6 へ送る）
- 全ハンター技（通常3〜4段・回避・全8スキル・全進化）の 60fps 骨格モデル描画・3D ワールド空間ピクセル粒子描画・他プレイヤー同期（Phase 4: B-134）
- 追加戦闘職（Phase 5）、ボス側モーション＆VFX（Phase 6）、本番配備（B-092）

---

## 2. プロトコル後方互換・安全契約

- `HelloC2S`（`0.1.0`）・`fugu:media_*`・`fugu:combat_state_s2c`（`FCS1` v1）・`fugu:combat_input_c2s`（`FCI1` v1）は一切変更しない。
- 新規独立チャネル `fugu:combat_motion_s2c`（`FCM1` v1）のみでスタジオ制御・モーション再生指示を送る（非対応クライアントには送信しない）。
- Web ビューアサーバーは `127.0.0.1` ループバック限定、ファイル名は `^[a-z0-9_-]+$` の厳格検証（パストラバーサル完全遮断）。

---

## 3. 並列レーン編成

- **Wave 1 — レーン A（Hydrogen）**: `distribution/combat-studio/`（単一ソース JSON 4 種・ローカルサーバー・Web 3D タイムラインビューア UI・Playwright 検証スクリプト）＋ `distribution/scripts/combat-studio.ps1`。
- **Wave 1 — レーン B（Hydrogen）**: `fugu-companion-client`（`MotionTimeline` / `MotionTimelineJson` / `MotionTimelineEvaluator` / `MotionTimelineLibrary` / `CombatMotionCodec` / `ShoulderCameraMath` / `CombatClientSettings` 拡張＋単体テスト）。
- **Wave 1 — レーン C（Hydrogen）**: `fugu-combat`（`CombatMotionCodec` / `CombatStudioService` / `CombatCommand` `/combat studio` / `FuguCombatPlugin` 配線＋単体テスト）。
- **Wave 2 — レーン D（Hydrogen）**: `fugu-companion-fabric`（`CameraShoulderMixin` / `FovEffect` 連携 / `CombatMotionNetworking` / `CombatStudioController` / `CombatStudioOverlay` / `CombatMenuScreen` 距離操作 / デフォルト JSON 同梱 / `clientBot` `combat-p3` シナリオ）＋ サーバーライブテスト `combat-reborn-p3.mjs`。
- **独立パトロール（`agy-neon`）**: コード・セキュリティ（パストラバーサル／権限／メモリリーク）・プロトコル互換・テスト監査。
- **実機＆目視検証**: Web ビューア Playwright 検証（3 枚スクショ）＋ 検証ライブ `combat-reborn-p3` 2 連続 PASS ＋ 既存回帰 PASS ＋ 実 Minecraft 26.2 クライアント Bot（`combat-p3` & `combat-p1`）PASS ＋ Sonnet 5.5 目視 QA PASS。

---

## 4. 完了条件

- [x] 単一ソース JSON 4 種が Web 3D ビューアと `fugu-companion-client` Java パーサの両方で完全互換・テスト PASS。
- [x] Web 3D タイムラインビューア（3D 素体・7 視点・オニオンスキン・7 トラック・1F コマ送り・スロー・A-B ループ・Mute/Solo・指摘 1 クリックコピー・JSON 保存/同期）が Playwright 自動検証＋目視 QA PASS。
- [x] 肩越し三人称カメラ（右/左肩切替・滑らか補間・距離設定・壁めり込み防止・照準パララックス補正・一人称切替）が単体テスト＋実クライアント Bot（`combat-p3`）＋目視 QA PASS。
- [x] `/combat studio`＋`fugu:combat_motion_s2c`＋JSON ホットリロード（再起動不要）＋カットイン＆カメラ演出＋自動キーフレーム撮影がライブ 2 連続 PASS＋実クライアント Bot PASS。
- [x] クリーンビルド＆全単体テスト PASS、`FuguCompanion-0.1.6-S9.jar` への `clientBot` 混入 0 件、独立パトロール PASS。
- [x] 本番 `26.2 - コピー`・秘密・プレイヤー DB・`FuguCore`・`HelloC2S 0.1.0`・`fugu:media_*` 未変更。

---

## 5. 検証結果（2026-12-04 PASS）

- クリーン単体テスト: **323/323 PASS**（`fugu-rpg` 86 / `fugu-combat` 92 / `fugu-command-hub` 30 / `fugu-companion-client` 61 / `fugu-companion-fabric` 54、`docs/audits/2026-12-04-B-133-gradle-test.log`）。`FuguCompanion-0.1.6-S9.jar` 108 エントリ中 bot 混入 0 件。
- 独立パトロール（`agy-neon`）: Java 側 Round 2（`patrol-java.md` **PASS, P0:0/P1:0/P2:0**）・Web Studio＆ライブ側（`patrol-studio.md` **PASS, P0:0/P1:0**）。
- Web 3D タイムラインビューア: `verify-studio.mjs` **ALL CHECKS PASSED**（`console.error` 0件）＋ Sonnet 5.5 目視 QA Round 3 **PASS（P0:0/P1:0）**。
- 検証サーバーライブ（`live-test.ps1`）: `combat-reborn-p3` **2 回連続 PASS（5/5）**＋ `combat-reborn-p1` 回帰 **PASS（8/8）**（`fuguOrVia=0`、`properties`/`ops` SHA-256 復元一致）。
- 実 Minecraft 26.2 クライアント Bot（`real-client-test.ps1`）: `combat-p3` **2 回連続 PASS（6/6）**（`rightDot=+0.680` / `leftDot=-0.680` / `wallClipFraction=0.154` / ホットリロード `百獣の斉射【改】` / 自動キーフレーム撮影 4 枚）＋ `combat-p1` 回帰 **PASS（7/7）**（`fuguErrors=0`）＋ Sonnet 5.5 目視 QA **PASS**。
- 詳細レポート・スクショ証拠: `docs/audits/2026-12-04-B-133-verification.md` / `docs/audits/2026-12-04-B-133-evidence-shots/`。
