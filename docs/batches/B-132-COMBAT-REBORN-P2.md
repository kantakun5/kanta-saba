# B-132: Fugu Combat Reborn Phase 2 — 大型強化ツリー合体＆やり込み完成

- 作成日: 2026-12-04
- 親計画: `C:\Users\12100f\.opencode\plan\FUGU-COMBAT-REBORN-PLAN.md`（Phase 2）
- 前提完了: `docs/batches/B-131-COMBAT-REBORN-P1.md`（177/177 単体 PASS・検証ライブ 2 連続 PASS・実クライアント Bot 2 連続 PASS・目視監査 PASS）
- 対象モジュール: `fugu-rpg`, `fugu-combat`, `fugu-companion-client`, `fugu-companion-fabric`
- 対象環境: 検証サーバー `C:\Users\12100f\Desktop\26.2`（本番 `26.2 - コピー`・`FuguCore`・秘密・プレイヤー DB は一切触らない）

---

## 1. ゴールとスコープ

1. **`fugu-rpg` 攻撃ルーン (`ATK01–11`) / 生涯 XP の完全合体＋生活スキル分離**
   - `FuguCombat` 有効時、`FuguRpg` の `AttackEffectListener` / `AttackReachListener` / `AttackDirectionalReachListener` を自動委譲（二重ダメージ・二重リーチ完全防止）。`/runes` は統合ツリー `/passives` へシームレス誘導。
   - 既存の `plugins/FuguRpg/attack-tree.yml` と `lifetime-xp.yml` をプレイヤー単位で**無損失自動引き継ぎ**（元ファイルは削除しない）。生涯 XP（生活活動）＋戦闘 XP（精英・ハント・ボス）の両方から SP を供給。
   - `fugu-rpg` の生活職スキル（`/jobskill`, `/js1`, `/js2`）を生活モード専用サポートへ分離（戦闘モード中は誤発火防止、ハント時の強制戦闘スキル化を抑制可能）。
2. **大型 4 系統統合強化ツリー（29 ノード・3 キーストーン・3 箇所の 2 択排他分岐・戦闘外無料リスペック）**
   - **武器マスタリー（11 ノード）**: 旧 `ATK01〜11`（与ダメ・リーチ・剣気・突き・薙ぎ・会心ダメ・ボス・夜・アンデッド特効）を `fugu-combat` 側へバランス調整済みで全実装。
   - **狩猟（6 ノード）**: `hunter_quick` → `hunter_ranged` → `hunter_crit` → 2 択（`hunter_sniper` 精密狙撃 / `hunter_barrage` 弾幕展開）→ キーストーン `hunter_ks_deadeye`（死線の射手）。
   - **野性（6 ノード）**: `hunter_combo` → `hunter_soul_flow` → `hunter_heavy_master` → 2 択（`hunter_berserk` 狂嵐の牙 / `hunter_vanguard` 鋼の猟兵）→ キーストーン `hunter_ks_apex`（百獣の覇気）。
   - **追跡（6 ノード）**: `hunter_mark` → `hunter_agility` → `hunter_trapper` → 2 択（`hunter_shadow_step` 影踏み / `hunter_predator` 追撃の烙印）→ キーストーン `hunter_ks_phantom`（幻影の狩人）。
   - 4 タブ付き 54 枠ツリー GUI（`/passives`）＋戦闘外無料リスペック（`/passives reset`）。
3. **スキル鍛冶のやり込み拡張＆全スキル進化完成**
   - 誤分解防止ロック GUI/コマンド、コモン／レア以下の一括分解（装備中・ロック中は完全保護）、サブステ 1 枠リロール（証 2）、レアリティ昇格天井（Common→Rare 6 証 / Rare→Epic 12 証 / Epic→Legendary 24 証、既存ステ維持＋枠追加）、エピック Ult 鍛冶救済（15 証）。
   - 未進化だった 2 スキルを進化対応：**投網 →「縛雷網」**、**炸裂矢 →「連環爆矢」**（全 8 スキル進化コンプリート）。
4. **コンボマクロ（`C` キー、最大 5 スキル）**
   - 1 押し 1 実行（長押し自動連射禁止）、CD/ソウル不足・生活モード戻りで安全中断、再押しでキャンセル。`/combat macro` および GUI・Companion `OPEN:MACRO` から編集可能。
5. **6 属性システム・4 大属性反応・バイオームボーナス（ペナルティなし）＆ハント/ボス報酬連動**
   - 6 属性（火/氷/雷/自然/光/闇）と 4 反応（過負荷・激化・燃焼拡散・破魔、2.5 秒 ICD）、かかしへの反応回数計測、バイオーム相性ボーナス（+5〜8%、マイナスなし）。
   - 強化イカれモブ（+80 XP）・精英リーダー（+250 XP/+1 証）・ハントボス（+600 XP/+3 証）の戦闘 XP＆報酬連動。

### 非ゴール（Phase 3〜6 へ送る）
- Web 3D タイムラインビューア・肩越しカメラオフセット Mixin・`/combat studio`（Phase 3: B-133）
- 60fps 骨格アニメ・専用ピクセルパーティクル・必殺カットイン（Phase 4: B-134）
- 追加戦闘職（Phase 5）、ボス側モーション（Phase 6）、本番配備（B-092）

---

## 2. プロトコル後方互換・安全契約

- `HelloC2S`（`0.1.0`）、`fugu:media_*`、`fugu:combat_state_s2c`（`FCS1` v1）の既存フィールドはすべて維持。
- `fugu:combat_input_c2s`（`FCI1` v1）には `OPEN:MACRO` のみ安全追加（未知アクションは従来どおり無視）。
- `FuguCore` は無変更（`FuguCombat` が `softdepend: [..., FuguRpg]` で `FuguRpg` と型安全に連携）。

---

## 3. 並列レーン編成

- **Wave 1 — レーン A（Hydrogen）**: `fugu-rpg` 委譲・生活スキル分離、`fugu-combat` の `CombatPassiveTree` / `CombatXpCurve` / `CombatTreeService` / `RpgTreeBridge` / `PassiveService` / `CombatPlayer` / `PlayerCombatStore` ＋単体テスト。
- **Wave 1 — レーン B（Hydrogen）**: `fugu-combat` の `SkillForgeRules` / `HunterEvolutions` / `SkillForgeService` / `SkillForgeGui` / `ElementType` / `ElementSystem` / `ElementalReactionService` / `ComboMacroService` / `TrainingDummyMetrics` ＋単体テスト。
- **Wave 2 — レーン C（Hydrogen）**: `FuguCombatPlugin` / `SkillService` / `CombatDamageListener` / `CombatGui` / `CombatCommand` / `CombatParticipationService` / `CombatCompanionBridge` / `CombatProtocolCodec` / `TrainingDummyService` / `CombatMenuScreen` の全体結線＋テスト。
- **独立検証（パトロール: Gemini 4 Neon）**: コード監査・移行無損失確認・二重乗算ゼロ確認・ビルド＆テスト実行。
- **実機検証**: 検証サーバーへ `FuguCombat.jar` / `FuguRpg.jar` 反映 → サーバーライブテスト（`combat-reborn-p2` 2 回連続 PASS＋既存回帰 PASS）＋実クライアント Bot（`real-client-test.ps1`）再確認。

---

## 4. 完了条件

- [x] `fugu-rpg` `ATK01–11` / 生涯 XP の無損失移行＆二重適用ゼロを単体＋実機テストで証明。
- [x] 29 ノード 4 系統ツリー（排他分岐・キーストーン・戦闘外リスペック・4 タブ GUI）が実働し単体＋実機検証 PASS。
- [x] 鍛冶拡張（ロック・一括分解・リロール・レア昇格・全 8 進化・Ult 鍛冶）、コンボマクロ（`C`）、属性反応＆バイオームボーナス、ハント/精英 XP 連動が単体＋実機検証 PASS。
- [x] `:fugu-rpg:test`, `:fugu-combat:test`, `:fugu-companion-client:test`, `:fugu-companion-fabric:test`, `:fugu-companion-fabric:jar` が全 PASS（`clientBot` 混入 0 件）。
- [x] 独立パトロール PASS、ライブテスト 2 回連続 PASS、実クライアント Bot PASS（スクショ証拠保存）。
- [x] 本番 `26.2 - コピー`・秘密・プレイヤー DB・`FuguCore` 未変更。

---

## 5. 検証結果（2026-12-04 PASS）

- クリーン単体テスト: **292/292 PASS**（`fugu-rpg` 86 / `fugu-combat` 82 / `fugu-command-hub` 30 / `fugu-companion-client` 46 / `fugu-companion-fabric` 48、`docs/audits/2026-12-04-B-132-gradle-test.log`）。`FuguCompanion-0.1.6-S9.jar` 98 エントリ中 bot 混入 0 件。
- 独立パトロール（`agy-neon` Round 2）: 前半 (`patrol-tree-rpg.md`)・後半 (`patrol-forge-combat.md`) とも **PASS（P0: 0 / P1: 0）**。
- 検証サーバーライブ（`live-test.ps1`）: `combat-reborn-p2` **3 回連続 PASS（6/6）**、回帰 3 本（`combat-reborn-p1` 8/8 / `hunter-p2-forge` 8/8 / `hunter-p1-fixes` 9/9）全 PASS、`fuguOrVia=0`、`properties`/`ops` SHA-256 復元一致。
- 実 Minecraft 26.2 クライアント Bot（`real-client-test.ps1 -Scenario combat-p1`）: **2 回連続 PASS（7/7）**、`fuguErrors=0`、Sonnet 5.5 目視 QA Round 2 **PASS（P0: 0 / P1: 0）**。
- 詳細レポート・スクショ証拠: `docs/audits/2026-12-04-B-132-verification.md` / `docs/audits/2026-12-04-B-132-evidence-shots/`。
