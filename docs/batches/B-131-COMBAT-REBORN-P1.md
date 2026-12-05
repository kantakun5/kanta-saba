# B-131 Fugu Combat Reborn — Phase 1（基盤修復＆操作・UI刷新）

状態: **実装・自動検証済み（2026-12-03、実クライアント目視待ち）**  
親計画: `C:\Users\12100f\.opencode\plan\FUGU-COMBAT-REBORN-PLAN.md`  
対象モジュール: レーンA `fugu-combat`・`fugu-command-hub` ／ レーンB `fugu-companion-client`・`fugu-companion-fabric`

---

## 1. ゴール / 非ゴール

### ゴール
1. **現行 `fugu-combat` の実バグ＋監査指摘（計 17 件）をすべて修正する**
   - `CombatDamageListener` の `EventPriority.MONITOR` ダメージ改変を `HIGH` へ修正
   - 同名スキル複数所持時にインベントリ先頭（低レア）が優先される問題を解消（仮想ストレージ＋最高スコア優先）
   - パッシブ `hunter_mark` の未マーク敵への常時発動バグ修正
   - 死にステータス 6 種（`SOUL_DAMAGE`, `ELEMENT_DAMAGE`, `SKILL_RANGE`, `CAST_SPEED`, `HEALING`, `CC_RESIST`）を全実装
   - `DropTable.rollUltimate()` 接続による高レア Ult ドロップ開通
   - `fugu_elite_leader` タグ不一致を修正し、強化イカれモブ撃破時のエリートソウル +50 を実働化
   - ボルトの雨の 500ms 窓二重ヒット修正（`BUG-035`）、0 ダメ/キャンセル時のソウル加算防止（`BUG-034`）、チャンク `UNLOAD` での参加台帳消失防止（`BUG-033`）、オフライン報酬消失防止（`BUG-032`）
   - 進化 Ult 2〜3 波の無敵時間リセット＋密着敵ヒット修正＋多段斉射威力改善、投網密着敵ヒット修正、罠固有 III 爆発の `runSkillDamage` 経由化、連射固有 II マークティア整理、空撃ちルール統一
   - 分解後の属性再計算・ロードアウト整理、クロスボウ必須縛り撤廃、LevelledMobs による HP +50% 上書き対策
   - 装備武器の攻撃力・エンチャント・作業台付加をソフトキャップ付きでスキル基礎火力へ反映
2. **仮想スキルストレージ＋既存紙スキルの無損失移行**
   - スキルを紙で持ち歩かず `players.yml` の仮想ストレージ（`uid`・`SkillItem`・`locked`）へ収納。既存紙スキルは `/combat migrate`・GUI から無損失取り込み可能
3. **Fortnite 式「生活 ↔ 戦闘」ワンボタン切替＋ボタンヒント＋コンボ改善**
   - 既定キー: モード切替 `G`、スキル 1〜5 `Q/E/R/Z/X`、回避 `F`、必殺 `V`、マクロ `C`、戦闘画面 `I`、視点切替 `K`、左右肩入替 `L`（すべて Controls 変更可）
   - 戦闘モード中のみ `Q`/`E`/`F` のバニラ誤爆を抑止。コンボ猶予を `1.8秒` へ拡大＋クライアント側先行入力（220ms）＋回避（無敵フレーム＆ジャスト回避反撃）＋ハンター重撃
4. **通常インベントリ直結の戦闘切替ボタン＋自スキン武器ポーズ＋視点記憶＆生活/戦闘 FOV 分離**
   - バニラ・インベントリ（`E`）に「戦闘画面」切替ボタンを常設し、1 クリックで専用戦闘画面へ遷移（自キャラがメイン武器を持ってポーズ表示、通常インベントリへ 1 クリック復帰）
   - `/menu` にも補助入口「戦闘（`/combat`）」を追加
   - 戦闘モードで最後に使っていた視点設定を記憶・自動復元し、生活モード用 FOV と戦闘モード用 FOV を別々に保持・自動切替（既存ポーション FOV 倍率と競合しない）
5. **ブロック設置型の「訓練かかし」**
   - アイテムとして入手し好きな場所へ右クリック設置・シフト右クリック回収・シフト左クリックでプロファイル切替（通常/精英/ボス）。頭上ホログラム＋戦闘 HUD にリアルタイム DPS・累計・最大単発を表示

### 非ゴール（Phase 2〜6 へ送る）
- `fugu-rpg` 攻撃ルーン（`ATK01〜11`）の合体＆3 系統大型パッシブツリー（Phase 2: B-132）
- 鍛冶のサブステ再抽選・レア昇格・全スキル進化・コンボマクロ本実装（Phase 2: B-132）
- Web 3D タイムラインビューア＆ゲーム内モーションスタジオ＆本格肩越しオフセット Mixin（Phase 3: B-133）
- 鳴潮風 60fps 骨格モーション・専用ピクセルパーティクル・必殺カットイン（Phase 4: B-134）
- 新規戦闘職の追加（Phase 5）、ボス側モーション強化（Phase 6）
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー` への配備・秘密・プレイヤー DB 変更

---

## 2. ロックした判断（プロトコル契約＆安全境界）

1. **既存プロトコル無変更**: `HelloC2S` mod 版 `0.1.0`、`fugu:media_offer` v1、`fugu:media_config` v1 は一切触らない。
2. **戦闘専用独立チャネル（レーンA・B 共通契約）**:
   - **S2C `fugu:combat_state_s2c`**: 4B Magic `0x46435331` (`FCS1`) + 2B uint16 version `1` + 4B int32 UTF-8 JSON 長（上限 32,768B）+ UTF-8 JSON 本文。
     - JSON フィールド: `v`, `job`, `jobDisplay`, `weaponIcon`, `mode` (`LIFE`/`COMBAT`), `souls`, `soulCap`, `comboIndex`, `comboRemainMs`, `comboMaxMs`, `proofs`, `passivePoints`, `dodgeCdMs`, `dodgeMaxMs`, `justDodgeMs`, `slots` (`slot`, `id`, `name`, `evolved`, `level`, `rarity`, `element`, `soulCost`, `cdMs`, `cdMaxMs`, `ult`, `ready`), `storageCount`, `paperSkillsCount`, `stats` (`damagePct`, `skillDamagePct`, `critChancePct`, `critDamagePct`, `cooldownPct`, `maxHealthPct`, `moveSpeedPct`, `damageReductionPct`, `soulDamagePct`, `elementDamagePct`, `skillRange`, `castSpeedPct`, `healingPct`, `ccResistPct`), `dummy` (`active`, `dps5s`, `total`, `maxHit`, `hits`, `profile`), `notice`。
   - **C2S `fugu:combat_input_c2s`**: 4B Magic `0x46434931` (`FCI1`) + 2B uint16 version `1` + 2B uint16 UTF-8 長（上限 256B）+ UTF-8 アクション文字列。
     - アクション文字列: `MODE:TOGGLE` / `MODE:COMBAT` / `MODE:LIFE` / `SKILL:0`..`SKILL:5` / `DODGE` / `HEAVY` / `MACRO` / `OPEN:HUB` / `OPEN:LOADOUT` / `OPEN:FORGE` / `OPEN:PASSIVES` / `OPEN:CLASS` / `MIGRATE_PAPER` / `AUTO_EQUIP` / `GIVE_DUMMY`。
   - サーバー権威厳守: ダメージ・CD・ソウル・位置・モード切替 CD はすべて Paper 側で検証する。
3. **Companion 安全規約**: `gui.setScreen` のみ使用（`setScreenAndShow` 禁止）、描画例外捕捉、`extractBackground` 二重呼び出し禁止、設定は `config/fugu-companion/combat.properties` へ保存。
4. **編成と自己検証禁止**:
   - レーンA（Paper）: 爆速実装係（`ag-local-bridge/gemini-4-hydrogen#high`）
   - レーンB（Companion）: 爆速実装係（`ag-local-bridge/gemini-4-hydrogen#high`）
   - 独立検証（コード監査・整合性・テスト実行）: パトロール（`ag-local-bridge/gemini-4-neon`）

---

## 3. 手順

1. レーンA・レーンB を並列で実装する（触るモジュールが完全非重複）。
2. パトロール（Gemini 4 Neon）でコード監査・プロトコル整合性検査・Gradle ビルド＆単体テスト実行（結果をファイルへ保存）を行う。
3. 指摘があれば爆速実装係で修正し、パトロールで再確認する。
4. 検証サーバー `C:\Users\12100f\Desktop\26.2` へ `FuguCombat.jar` / `FuguCommandHub.jar` を反映し、ライブテストシナリオ（`combat-reborn-p1.mjs` ＋既存回帰）を **2 回連続 PASS**＋ボット視点スクショ証拠を取得する。
5. `FuguCompanion` JAR をビルドし、検証ステージ `C:\Users\12100f\Desktop\26.2\client-mods\FuguCompanion.jar` へ配置（実クライアント起動中なら `.minecraft/mods` は差し替えず案内）。
6. 結果表・証拠パス・未検証（実クライアント目視項目）を本ファイルと `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` へ記録する。

---

## 4. 完了条件

- [x] `fugu-combat` のバグ 17 件すべてに修正と単体テストが入っている。
- [x] `:fugu-combat:test`, `:fugu-command-hub:test`, `:fugu-companion-client:test`, `:fugu-companion-fabric:test`, `:fugu-companion-fabric:jar` がすべて PASS し、結果をファイルへ保存済み（`docs/audits/2026-12-03-B-131-gradle-test.log`、計 177/177 PASS）。
- [x] パトロールによる独立レビューで重大バグ・プロトコル不一致ゼロ（Lane A/B ともに 2 回目 PASS）。
- [x] 検証サーバーで `combat-reborn-p1` が **2 回連続 PASS** し、訓練かかし設置・仮想ストレージ・モード切替・スキル発動のスクショ証拠が保存されている（`docs/audits/2026-12-03-B-131-evidence-shots/`）。
- [x] 本番 `26.2 - コピー`・秘密・プレイヤー DB・`FuguGachaTickets.zip` を触っていない。
- [x] 実 Minecraft 26.2 Fabric クライアント Bot（`:fugu-companion-fabric:runClientBot` + `distribution/scripts/real-client-test.ps1`）で全 7 ステップが **2 回連続 PASS** し、実 OpenGL スクショ 5 枚の目視監査（P0: 0 / P1: 0）まで完了済み。

---

## 5. 実装・検証結果（2026-12-03）

- 詳細検証報告書: `docs/audits/2026-12-03-B-131-verification.md`
- パトロール報告書: `docs/audits/2026-12-03-B-131-patrol-lane-a.md` / `docs/audits/2026-12-03-B-131-patrol-lane-b.md`（追加 Bot/Mixin 監査も PASS）
- Gradle ビルド＆テスト生ログ: `docs/audits/2026-12-03-B-131-gradle-test.log`（177/177 PASS）
- サーバー側ライブテスト証拠: `20261203-215052-combat-reborn-p1.json` / `20261203-215406-combat-reborn-p1.json`（2回連続 PASS）、既存回帰 `hunter-p2-forge` / `hunter-p1-fixes` も PASS。
- 実 Minecraft 26.2 クライアント Bot 検証証拠: `distribution/spikes/evidence/real-client/20261203-233832-combat-p1/`・`20261203-233942-combat-p1/`（全 7 ステップ **2回連続 PASS**、`lifeFov=70.00` / `combatFov=100.00` / 視点記憶復元 / `Q/E/F/L` バニラ抑止 / かかし右クリック重撃単独命中＋DPS HUD）。
- 実機スクリーンショット証拠: `docs/audits/2026-12-03-B-131-real-client-shots/`（5 枚、`01`〜`05`、Sonnet 目視監査 PASS P0:0/P1:0）および `docs/audits/2026-12-03-B-131-evidence-shots/`。
- **文言: デザイン待ち**（`CombatGui.java`, `SkillForgeGui.java`, `TrainingDummyService.java`, `CombatMenuScreen.java`, `CombatHudOverlay.java`, `ja_jp.json` の仮文言）。
- **ブランチ注意**: 検証フォルダ `26.2` には別ブランチ `b130-b132-complete` 由来の `FuguCommandHub.jar`（144KB）および `FuguCompanion.jar`（1.1MB）が入っていたため、検証サーバーには `FuguCombat.jar` を反映し、Companion は `26.2\client-mods\FuguCompanion-B131-combat.jar` および `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar`（SHA256 `F3A86A3486FAACD1EC9D9B5364B162C60A0D756699D6A9A99DD8D5B93126252A`）へ配置した。
