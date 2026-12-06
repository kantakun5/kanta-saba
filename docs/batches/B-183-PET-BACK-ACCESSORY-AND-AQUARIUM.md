# B-183: ペット バックアクセサリ刷新（ボーンジー風キャリー＆ウパルパ・熱帯魚ミニ水槽）

状態: **CLOSED（PASS）**（2026-12-06）  
前提: `B-169` CLOSED（`ba7d5a6` on `main`）  
対象モジュール: `fugu-player-ux`, `fugu-companion-client`, `fugu-companion-fabric`

## 1. 背景とゴール
- 従来のペットリュックは等身大モブをそのまま背中後方へ定期テレポートする実装で「貼り付けられた感」が強く、移動ラグ・スニーク非追従・キャリア造形なし・水棲ペット非対応という課題があった。
- Fortnite Season 6 の **Bonesy（ボーンジー）** のように、肩掛けストラップ付き専用キャリアからペットがひょっこり顔を出して生き生きと動く **144FPS 胴体ボーン直付け 3D バックアクセサリ** へ全面刷新し、**ウーパールーパー＆新対応の熱帯魚には透過ガラスの背負いミニ水槽**を実装する。

## 2. 決定事項（ユーザー承認済み: 1-A / 2-A / 3-A）
1. **1-A ハイブリッド描画**:
   - **専用クライアント（`FuguCompanion`）**: `AvatarRenderer` のプレイヤー胴体ボーン（`PlayerModel.body`）に直結する `PetBackAccessoryLayer` を新設。スニーク前傾・ダッシュ・ジャンプ・旋回に 0 遅延追従。周囲の全プレイヤーへ `fugu:pet_back_s2c`（`FPB1` v1）を同期配信し、マルチプレイでも互いの背中アクセサリが見える。専用クライアント側では重複するワールド実体・バニラ用簡易キャリアをローカル非表示化。
   - **バニラ接続フォールバック（Paper 側）**: Mod 未導入クライアントでも自然に見えるよう、`Attribute.SCALE` でミニ化＋非永続 `BlockDisplay`/`ItemDisplay` による小型キャリー／ガラス水槽＋泡パーティクルを表示。
2. **2-A 全種族フル対応＋熱帯魚ペット追加**:
   - `EntityType.TROPICAL_FISH`（熱帯魚）を 7 種目の契約ペットとして追加（コンブ／シーピクルス／名札でスニーク右クリック契約、種族パッシブ「アクアの癒し」、全 7 種族でバックパック対応）。
   - 5 スタイル造形:
     - `BONESY_CRATE`（狼）: オーク＆ダークオーク木枠キャリー＋肩掛け革ベルト＆真鍮バックル＋赤クッション＋横の骨＆ボウル飾り＋ミニ狼（実毛色・首輪色・まばたき・耳ピク・しっぽフリフリ・前足かけ・装備反映）
     - `AQUARIUM_TANK`（ウパルパ／熱帯魚）: 銅＆真鍮フレーム＋肩ベルト＋透過ガラス水槽＋青い水＋底砂・ミニサンゴ・揺れる昆布・上昇する 3D 泡＋実カラー反映の泳ぐウパルパ／熱帯魚
     - `WOVEN_BASKET`（猫／狐）: 編みかごリュック＋もこもこクッション＋毛糸／ベリー飾り＋実柄の猫／赤白狐
     - `PERCH_CAGE`（オウム）: 木製＋真鍮アーチのオープン止まり木ケージ＋実色のオウム
     - `FAIRY_LANTERN`（アレイ）: 暗鉄＆金の開放ランタン＋光るアメジスト結晶＋浮遊アレイ
3. **3-A 背負い中の安全保護**:
   - バックパック装着中はキャリー／水槽で安全に保護（ダメージ・窒息・落雷・爆発・乾燥すべて無効化、水棲ペットは空気残量を常時満タン維持）。
   - 解除・ログアウト・再起動・クラッシュ復旧（`recoverOrphanedBackpack`）時は必ず `Attribute.SCALE`・重力・当たり判定・静音・AI・非永続 Display を完全復元・掃討する。

## 3. プロトコル契約（`fugu:pet_back_s2c` / `FPB1` v1）
- エンベロープ: `FPB1` (4B) + version `1` (1B) + big-endian length (4B, `<= 32768`) + UTF-8 JSON
- エントリ上限 64 人、1 エントリあたり `fallbackDisplayUuids` 上限 16 件。
- フィールド: `playerUuid`, `petEntityUuid`, `species`, `carrierStyle`, `petName`, `bondLevel`, `primaryColor`, `secondaryColor`, `accentColor`, `variantKey`, `hasHelmet`, `helmetColor`, `hasWeapon`, `weaponMaterial`, `fallbackDisplayUuids`

## 4. 検証ゲート
- 単体テスト: `:fugu-companion-client:test`, `:fugu-player-ux:test`, `:fugu-companion-fabric:test` + `compileClientBotJava` 全 PASS
- 独立パトロール（Server / Client の 2 本並列）: `P0=0 / P1=0`
- 実機 2-Bot ＆ 実クライアント OpenGL 撮影（狼ボーンジー風 3 人称＋ウパルパ水槽 3 人称＋熱帯魚水槽 3 人称＋スニーク前傾＋既存ペット UI 回帰）2 連続 PASS
- 独立マルチモーダル Visual QA（`gemini-4-neon-high`）全枚 `PUBLISHABLE`
- `main` マージ＋統合 `FuguCompanion-0.1.6-S9.jar` 更新＋カンタラボ（`mc-live-hub`）へ新スクショ＆解説反映

## 5. 追記: ペットミニHUD 自由配置・拡縮・透明度対応（2026-12-06）
- **対応内容**:
  - `CombatHudLayout.HudPart` に `PET_HUD`（`petHud` / 「ペットHUD」・既定 `scale=1.00 / opacity=1.00 / x=0.004 / y=0.014`）を追加し、`CombatClientSettings`（`combat.properties` の `hudPetScale`/`hudPetOpacity`/`hudPetX`/`hudPetY`・旧設定ファイル後方互換・個別/全リセット対応）で永続化。
  - `PetLayoutMath.computeHudBaseSize(...)` と `PetStatusHudOverlay.renderAt / renderPreviewAt / measureBase / setExternalEditorSuppressed` を整備し、`CombatHudLayoutScreen` および将来の `/menu` HUD 編集画面の両方から自由配置・拡縮・透明度・プレビュー表示・ライブ重複抑止を共通利用可能に統合。
  - `CombatHudLayoutScreen` のツールバー幅を `DRAW_ORDER.length <= 4 ? 350 : 436`（および狭幅クランプ）へ調整し、`640x360` で既定 `PET_HUD` とツールバーの干渉 0・全解像度でボタン重畳 0 を確保。
- **検証結果（PASS）**:
  - 単体テスト: `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `compileClientBotJava` 全 PASS、`BOT_HITS=0` / `JIJ_BOT_HITS=0`。
  - 独立コードパトロール（`gemini-4-neon-medium`）: R1 で検出の P1×1（ツールバー幅干渉）・P2×2（`Double.isFinite`・狭幅クランプ）を全修正し R2 **PASS（P0=0 / P1=0 / P2=0）**。
  - 実クライアント OpenGL `pet-ui`（`slot-2`、既定 HUD＋`CombatHudLayoutScreen` での `PET_HUD` ドラッグ/拡縮/透明度/永続化＋カスタム位置ライブ描画＋リセット復帰を含む 10/10 ステップ）**2 連続 PASS（`fuguErrors=0`）**。
  - 独立マルチモーダル Visual QA（`gemini-4-neon-high`）: 対象 4 枚（`01-pet-world-hud-wolf-weapon.png` / `09-pet-hud-layout-editor.png` / `10-pet-world-hud-custom.png` / `02-pet-world-backpack.png`）全 **PASS（P0=0 / P1=0 / P2=0）**。
