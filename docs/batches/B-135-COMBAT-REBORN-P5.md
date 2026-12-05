# B-135: Fugu Combat Reborn Phase 5（全 6 戦闘職体制 — ウォーリアー・メイジ・アサシン・プリースト・ネクロマンサー一括並列実装）

- **作成日**: 2026-12-04
- **状態**: **CLOSED PASS（2026-12-04 検証完了・ユーザー帰宅後の実機手触り確認待ち・本番未変更）**
- **対象モジュール**: `fugu-combat` / `fugu-companion-client` / `fugu-companion-fabric` / `distribution/combat-studio` / `distribution/scripts`
- **対象環境**: 検証サーバー `C:\Users\12100f\Desktop\26.2`（ポート 1123）および `%APPDATA%\.minecraft\mods\` のみ。**本番 `26.2 - コピー` は一切触らない**。
- **互換性制約**:
  - 既存の `HelloC2S (0.1.0)`・`fugu:media_*`・`FCS1 v1`・`FCI1 v1`・`FCM1 v1`・`FCA1 v1` プロトコルは **完全無変更**。
  - 既存の **ハンター（8 スキル・8 進化・16 モーション・既存 `players.yml`・全既存テスト）** を 100% 互換維持。
  - Bot テストコードは `fugu-companion-fabric/src/clientBot/` に完全隔離し、本番 JAR の `bot/`・`Scenario` 混入 0 件を維持。

---

## 1. 全 6 戦闘職カタログ（48 スキル・48 進化・96 クリップ）

| # | 職 ID | 表示名 | アイコン | 主武器 | 主属性 | 固有アイデンティティ |
|---|---|---|---|---|---|---|
| 1 | `hunter` | ハンター（既存） | `CROSSBOW` | クロスボウ／剣 | 雷・自然・火・闇 | 機動連射・罠拘束・狩人の印・3波斉射 |
| 2 | `warrior` | ウォーリアー | `NETHERITE_AXE` | 剣／斧／盾 | 火・光・雷 | 広範囲薙ぎ払い・突進・挑発吸収盾・カウンター・天裂覇王断 |
| 3 | `mage` | メイジ | `BLAZE_ROD` | 杖・本・トライデント／剣 | 火・氷・雷・光・闇 | 遠距離魔法弾・単独属性反応連発・**聖域の結界（回復陣）**・メテオストーム |
| 4 | `assassin` | アサシン | `DIAMOND_SWORD` | 双剣・剣 | 闇・自然・雷 | 高速連撃・背後ワープ＆バックスタブ・猛毒→毒刃起爆・無敵幻影斬 |
| 5 | `priest` | プリースト | `MACE` | メイス・杖／剣 | 光・自然 | 味方全体回復＆吸収バリア（支援でソウル獲得）・アンデッド特効聖光・セラフィム降臨 |
| 6 | `necromancer` | ネクロマンサー | `NETHERITE_HOE` | 鎌（クワ）・トライデント／剣 | 闇・氷 | 安全制御の死霊ミニオン召喚（最大4体）・呪印・魂吸収・死霊起爆・死霊王降臨 |

### 各職 8 スキル＆進化（スターター 4 枠は ★ 印）

#### ウォーリアー (`warrior`)
1. `warrior_cleave` ★ **豪剣薙ぎ** (`火`, 0 soul, 6s) → 進化: **紅蓮大薙ぎ**
2. `warrior_charge` ★ **突撃突破** (`雷`, 8 soul, 9s) → 進化: **迅雷破城**
3. `warrior_guard` ★ **鉄壁の構え** (`光`, 10 soul, 14s) → 進化: **金剛不壊**
4. `warrior_slam` **大地粉砕** (`火`, 14 soul, 12s) → 進化: **マグマ裂震**
5. `warrior_whirlwind` **旋風乱舞** (`雷`, 18 soul, 14s) → 進化: **嵐刃暴風**
6. `warrior_warcry` **覇者の咆哮** (`光`, 12 soul, 16s) → 進化: **戦神の鼓舞**
7. `warrior_counter` **破岩のカウンター** (`火`, 10 soul, 11s) → 進化: **業火一閃**
8. `warrior_ult` ★ **天裂・覇王断** (`火`, 50 soul, 85s, ULT) → 進化: **終焉・紅蓮覇王斬**

#### メイジ (`mage`)
1. `mage_fireball` ★ **紅蓮火球** (`火`, 0 soul, 5.5s) → 進化: **爆炎流星球**
2. `mage_frost_nova` ★ **氷結ノヴァ** (`氷`, 10 soul, 11s) → 進化: **絶対零度界**
3. `mage_sanctuary` ★ **聖域の結界** (`光`, 14 soul, 16s / 回復結界) → 進化: **星穹の大聖域**
4. `mage_chain_lightning` **連鎖雷撃** (`雷`, 12 soul, 9s) → 進化: **天雷六連鎖**
5. `mage_blink` **空間転移** (`雷`, 8 soul, 10s) → 進化: **次元跳躍**
6. `mage_arcane_orb` **魔力追尾弾** (`光`, 10 soul, 8s) → 進化: **星屑五連弾**
7. `mage_gravity` **重力崩壊** (`闇`, 18 soul, 15s) → 進化: **深淵ブラックホール**
8. `mage_ult` ★ **星墜・メテオストーム** (`火`, 50 soul, 90s, ULT) → 進化: **創世・星辰大崩壊**

#### アサシン (`assassin`)
1. `assassin_shadow_step` ★ **影歩・背後襲撃** (`闇`, 0 soul, 7s) → 進化: **幽影連閃**
2. `assassin_venom` ★ **猛毒の刃** (`自然`, 8 soul, 8s) → 進化: **劇毒紫煙**
3. `assassin_flurry` ★ **千刃乱舞** (`雷`, 12 soul, 10s) → 進化: **雷光七連刃**
4. `assassin_smoke` **煙幕隠身** (`闇`, 10 soul, 15s) → 進化: **霧隠の極意**
5. `assassin_shuriken` **影手裏剣** (`闇`, 6 soul, 6s) → 進化: **五連雷手裏剣**
6. `assassin_detonate` **毒刃起爆** (`自然`, 14 soul, 12s) → 進化: **厄災連鎖爆破**
7. `assassin_cull` **処刑の一閃** (`闇`, 15 soul, 13s) → 進化: **断罪の死神**
8. `assassin_ult` ★ **無影・幻影斬** (`闇`, 50 soul, 85s, ULT) → 進化: **絶影・百花繚乱斬**

#### プリースト (`priest`)
1. `priest_heal` ★ **癒やしの光** (`光`, 0 soul, 6.5s) → 進化: **大聖癒**
2. `priest_smite` ★ **天罰の閃光** (`光`, 0 soul, 5.5s) → 進化: **裁きの天柱**
3. `priest_aegis` ★ **聖盾イージス** (`光`, 12 soul, 13s) → 進化: **不滅の聖壁**
4. `priest_bloom` **生命の祈り** (`自然`, 12 soul, 14s) → 進化: **世界樹の祝福**
5. `priest_purify` **浄化の波動** (`光`, 10 soul, 11s) → 進化: **聖域の大浄化**
6. `priest_blessing` **戦女神の祝福** (`光`, 14 soul, 16s) → 進化: **天啓の賛歌**
7. `priest_lance` **聖槍ジャッジメント** (`光`, 14 soul, 10s) → 進化: **天穿の双聖槍**
8. `priest_ult` ★ **天光・セラフィム降臨** (`光`, 50 soul, 90s, ULT) → 進化: **神域・ミカエル聖審判**

#### ネクロマンサー (`necromancer`)
1. `necromancer_summon` ★ **死霊召喚** (`闇`, 10 soul, 12s) → 進化: **冥府騎士団**
2. `necromancer_curse` ★ **衰弱の呪印** (`闇`, 0 soul, 7s) → 進化: **深淵の疫病**
3. `necromancer_drain` ★ **魂魄吸収** (`闇`, 0 soul, 6s) → 進化: **大冥界吸収**
4. `necromancer_frost_scythe` **氷獄の大鎌** (`氷`, 10 soul, 9s) → 進化: **絶凍刈り取り**
5. `necromancer_bone_prison` **骨の檻** (`氷`, 12 soul, 13s) → 進化: **氷骨の監獄**
6. `necromancer_corpse_burst` **死霊起爆** (`闇`, 16 soul, 11s) → 進化: **連鎖冥爆**
7. `necromancer_wraith_armor` **冥府の霊衣** (`闇`, 12 soul, 15s) → 進化: **不死王の外套**
8. `necromancer_ult` ★ **冥界・死霊王降臨** (`闇`, 50 soul, 90s, ULT) → 進化: **終焉・アビスロード**

---

## 2. アーキテクチャ設計 & 並列レーン分割

### 2-1. 職切替・ロードアウト・データ互換
- `CombatPlayer` に職別ロードアウト保存マップ（`jobLoadouts` / `jobLoadoutUids`）を追加し、ジョブ変更時に旧職の 6 枠を保存→新職の 6 枠を復元（未所持ならその職のスターター 4 枠を付与）。既存 `players.yml` のトップレベル `loadout`/`loadout-uids` は完全互換で読み込み。
- `CombatSkills` / `CombatEvolutions` を全 6 職マスター定義とし、既存の `HunterSkills` / `HunterEvolutions` は全定数・全メソッド 100% 維持。
- `WeaponPowerMath` に杖（`BLAZE_ROD`, `BREEZE_ROD`）と鎌（`*_HOE`）を追加し、メイジ・プリースト・ネクロマンサーも武器強化値・エンチャント・FuguCrafting アフィックスが正しく反映。
- `NecroMinionManager` により死霊従者を厳格管理（1人最大4体、寿命20〜25秒、オーナー・他プレイヤー・村人への攻撃禁止、ドロップ/経験値0、ログアウト/生活モード/転職/プラグイン停止で完全回収）。

### 2-2. 並列実行ウェーブ
- **Wave 1（6 レーン並列・ファイル重複 0）**:
  - `Lane 1A`: `fugu-combat` コア定義・永続化・ブロードキャスター・スタジオクリップ一覧＋単体テスト
  - `Lane 1B`: `warrior_*.json` 16 クリップ（Client resources ＋ Web Studio 同期）
  - `Lane 1C`: `mage_*.json` 16 クリップ
  - `Lane 1D`: `assassin_*.json` 16 クリップ
  - `Lane 1E`: `priest_*.json` 16 クリップ
  - `Lane 1F`: `necromancer_*.json` 16 クリップ
- **Wave 2（3 レーン並列・ファイル重複 0）**:
  - `Lane 2A`: 5 職スキル実行エンジン（`Warrior/Mage/Assassin/Priest/NecromancerSkillExecutor` ＋ `NecroMinionManager`）＋ `SkillService` / `CombatModeService` / `CombatDamageListener` / `FuguCombatPlugin`
  - `Lane 2B`: 多職対応サービス・GUI・鍛冶・ドロップ・コマンド・ブリッジ（`ClassService`, `CombatGui`, `CombatCommand`, `CombatStatsService`, `CombatParticipationService`, `SkillForgeService`, `SkillForgeGui`, `SkillItemFactory`, `CombatCompanionBridge`, `CombatHud`, `PassiveService`）
  - `Lane 2C`: `fugu-companion-client`（96 クリップ登録＋SHA-256検証）・`fugu-companion-fabric`（6職プレビュー/カラー＋`CombatP5BotScenario`）・Web 3D Studio（6職フィルタ＋武器メッシュ拡充）・`live-test.ps1` / `real-client-test.ps1` シナリオ追加
- **Wave 3（独立検証）**:
  - 全モジュール Gradle クリーンテスト（`fugu-combat` / `fugu-companion-client` / `fugu-companion-fabric`）＋ 96/96 JSON SHA-256 完全一致 ＋ `botHits=0`
  - 独立 Patrol（`agy-neon`）2 系統並列監査
  - Web Studio 全 96 クリップ自動検証
  - 検証サーバー 2-Bot ライブテスト `combat-reborn-p5` 2 回連続＋`combat-reborn-p4` 回帰
  - 実 Minecraft 26.2 クライアント Bot `combat-p5`（全 5 新職の実戦スキル・必殺カットイン・6 職 GUI 撮影）2 回連続＋`combat-p4` 回帰
  - Claude Sonnet 5.5 目視 Visual QA（全 `combat-p5` 実機スクショ検証）

---

## 3. 完了条件（Definition of Done）
- [x] 6 職すべて（48 スキル・48 進化・96 モーション JSON）が稼働し、既存ハンター 100% 無退行。
- [x] 全単体テスト PASS（265/265）・96/96 SHA-256 完全一致・`botHits=0`・既存プロトコル無変更。
- [x] 独立 Patrol 両系統 PASS（Patrol A R2 P0:0/P1:0・Patrol B P0:0/P1:0）。
- [x] 2-Bot ライブテスト（`combat-reborn-p5`）& 実クライアント（`combat-p5`）各 2 回連続 PASS ＋ `p4` 回帰 PASS ＋ Sonnet 5.5 Visual QA PASS。
- [x] 検証サーバー `26.2`・クライアント MOD 配置完了、本番 `26.2 - コピー` 未変更、残留プロセス 0（`PORT1123=0 JAVAW=0`）。詳細は [検証結果](../audits/2026-12-04-B-135-verification.md)。
