# B-169: ペット総合刷新（本格RPG育成・魂保管＆素材蘇生・アレイ/ウーパー対応・Combat誤爆防止・Companion石造りUI＆ミニHUD）

- **状態**: `CLOSED (PASS)`（2026-12-06 着手 → 2026-12-06 13:05 JST 完了・検証全合格）
- **ブランチ / worktree**: `feat/b169-pet-reborn` / `b169-pet-reborn`
- **対象モジュール（4 モジュール）**: `fugu-player-ux`, `fugu-combat`, `fugu-companion-client`, `fugu-companion-fabric`
- **前提**: `B-069` / `B-088`（ペット装備基盤）、`B-156`（Lv2048・呪い保護・非破壊Lore）、`B-160`（クラフト付加効果 v2）、`B-157`（Companion 石造り UI・`MINECRAFT-UI-DESIGN-SYSTEM.md` v2）

---

## 1. ゴール / 非ゴール

### ゴール
1. **魂保管（Soul Sanctuary）＆新素材アイテム「魂の結晶」による蘇生**:
   - ペット死亡時にペット本体（種族・外見・名前・絆 Lv/XP・行動モード）と装備（消滅呪い除外）を原子的永続ストア（`plugins/FuguPlayerUx/pets.yml`）の魂控えへ自動保護。
   - 新カスタム素材アイテム「**魂の結晶**」（専用 PDC `fuguplayerux:pet_revive_shard=1` 付き・金床改名偽造不可）を敵対モブ撃破 3%（ドロップ増加で微増・上限 8%）、ボス級（ウィザー・エンドラ・ウォーデン・エルダーガーディアン・エヴォーカー・ラヴェジャー・イカれモブ・レイドボス）100% でドロップ。
   - 魂の結晶 ×1 消費（CD 30 秒）で完全蘇生。蘇生せずに魂控えから装備だけ無料回収・ペット手放しも可能。
2. **本格 RPG 育成（主力相棒型・絆 Lv1〜20＋6 種族パッシブ）＆行動モード**:
   - 戦闘参加（+15〜30 XP）・飼い主の近距離撃破（+8 XP）・好物おやつ給餌（60 秒 CD で +25 XP＆HP 30% 回復）で絆 Lv1〜20 まで成長。
   - Lv20 時点の上限強化（主力相棒型）: 最大 HP **+150%**、与ダメ **+100%**、移動速度 **+20%**（Lv5/10/15/20 段階）。
   - 6 種族固有パッシブ（Lv5 解放、Lv10/15/20 で Rank 1→4 強化）:
     - **狼 (`WOLF`)**: 牙の出血（攻撃時 30/40/50/60% で 2.0/3.0/4.0/5.5 ダメ×3 秒）＆群れ結束（半径 10m 味方狼ごとに与ダメ +6%・最大 +24%）。
     - **猫 (`CAT`)**: 招き猫の幸運（同行中の飼い主敵撃破 XP +15/25/35/50%・追加ドロップ運 8/14/20/28%）＆警戒オーラ（飼い主被弾時スピード I 3 秒・CD 15 秒）。
     - **狐 (`FOX`)**: 疾風ステップ（攻撃時 30/40/50/60% で 1.5 倍強会心＆被弾時 15/20/25/30% 回避・同行中飼い主へ微加速）。
     - **オウム (`PARROT`)**: 癒しのさえずり（8 秒ごとに半径 12m の飼い主＆味方ペットを 1.5/2.5/3.5/5.0 HP 回復）。
     - **アレイ (`ALLAY`)**: 妖精の収集＆守護（半径 12/14/16/20m ドロップ自動回収→飼い主へ配送、12 秒ごとに一時吸収ハート 2/4/6/8 HP・上限キャップ付き）。
     - **ウーパールーパー (`AXOLOTL`)**: 清流の加護（陸上乾燥タイマー自動保護、水中/雨天で与ダメ +20/30/40/50%＆被ダメ -15/20/25/30%、飼い主へ水中呼吸＆戦闘時再生 I 4 秒・CD 12 秒）。
   - 行動モード 4 種: `AGGRESSIVE`（積極攻撃）/ `DEFENSIVE`（防衛・既定）/ `PASSIVE`（非戦闘）/ `STAY`（待機）。
3. **`B-160` クラフト付加効果完全連動＆メイス・槍対応**:
   - `PetAffixBody` で `attack` に加え `defense`（頭/胴/脚合算上限 20%）・`health`（最大 HP `ADD_SCALAR`）・`knockback`（KB 耐性 `ADD_NUMBER`）・`crit`（会心確率・1.35 倍）をすべてペットに適用。
   - 武器スロットへメイス（`MACE`）および槍（`*_SPEAR`）を追加対応。
4. **アレイ・ウーパールーパー契約＆管理・移動同行・誤爆防止**:
   - アレイ（アメジストの欠片を Shift+右クリックで 1 個消費）、ウーパールーパー（熱帯魚または熱帯魚バケツを Shift+右クリックで契約・バケツは水バケツ返却）を PDC オーナー紐づけでペット化。武器装備は **狼・狐・猫・ウーパールーパー** が可能（オウム・アレイは防具 3 枠＋サポート専念）。
   - 1 人あたり登録上限 **12 匹**、遠隔呼び寄せ CD **15 秒**（アンロードチャンク安全復帰・UUID 二重生成防止）。
   - `/mirror` および `/rtp` 成功時に抱っこ/リュック中のペット＋半径 16m 以内の追従中ペットを自動同行。
   - 飼い主による通常攻撃/投射物の誤爆防止、抱っこ/リュック中の攻撃抑止、さらに **`fugu-combat` の `SkillService.isHostileTarget` / `ElementalReactionService.applySplash` から飼いペット（`Tameable`・信頼 `Fox`・PDC 契約ペット）を完全除外**。
5. **ワールド見た目演出（狼の口武器 `ItemDisplay`＋おすわり系ペットリュック）**:
   - 武器装備中の狼に `ItemDisplay` を追従表示（死亡・アンロード・停止・装備解除で確実除去、ドロップ 0）。
   - おすわり系（狼・猫・オウム・狐）向けの背中リュックモード（抱っこと排他、GUI/Companion から切替、Shift+F で下ろす、D-069 どおり被弾・窒息は通す）。
6. **Companion 石造り UI＆同行ペットミニ HUD ＋ 非 Mod 54/27 枠 GUI**:
   - `MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠 `442×256` 2 コンテナ石造り `/pet` 端末（`PetTerminalScreen`、4 タブ: 概要・指示 / 装備・能力 / 絆・スキル / 魂の控え）と左上コンパクト同行ペットミニ HUD（`PetStatusHudOverlay`、最大 3 匹、ON/OFF 永続化）。
   - 非 Mod / `/pet classic` 利用者向けに 54 枠 `/pet` 管理ハブ GUI（`PetHubGui`）と 27 枠拡張装備 GUI（`PetGearGui`）を完備（`companion-required: false` 厳守）。

### 非ゴール
- 馬系・オウムガイ系の装備・抱っこ対応（D-069 維持）
- `fugu-command-hub` の変更（`/menu` スロット 41 は既存のまま `/pet` に接続済みのため競合回避）
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータの変更
- 作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の編集

---

## 2. ロックした判断（ユーザー確認済み 2026-12-06）

| 項目 | 確定値 / 仕様 |
|---|---|
| 蘇生方式 | 魂保管（Soul Sanctuary）＋新素材「魂の結晶」×1 消費（CD 30 秒）、無料装備回収・手放し可 |
| 魂の結晶ドロップ | 通常敵対モブ 3%（Looting +1%/Lv・上限 8%）、ボス級・イカれモブ・レイドボス 100%、専用 PDC 必須 |
| RPG 成長（Lv1〜20） | 主力相棒型: Lv20 で最大 HP +150% / 与ダメ +100% / 移動 +20% ＋ 6 種族パッシブ（Lv5/10/15/20） |
| アレイ・ウーパー契約 | アレイ=アメジストの欠片 Shift+右クリ / ウーパー=熱帯魚 or 熱帯魚バケツ Shift+右クリ |
| 武器装備可能種 | 狼・狐・猫・ウーパールーパー（剣・斧・メイス・槍）。オウム・アレイは防具 3 枠のみ |
| 登録上限 / 呼び寄せ CD / おやつ CD | 12 匹 / 15 秒 / 60 秒（すべて `config.yml` で調整可能） |
| 見た目演出 | 狼武器 `ItemDisplay`＋おすわり系ペットリュック（抱っこと排他） |
| 互換性 | `companion-required: false` 厳守。非 Mod・`/pet classic` は 54/27 枠チェスト GUI で全機能操作可能 |
| 既存 PDC 保護 | `fuguplayerux:pet_gear_head|chest|legs|weapon` 互換維持、Lv2048 クランプ＆束縛/消滅呪い拒否＆非破壊 Lore 維持 |

---

## 3. 凍結ワイヤープロトコル（v1）

| チャネル | 方向 | マジック（4B） | バージョン | 最大サイズ | 用途 |
|---|---|---|---|---:|---|
| `fugu:pet_s2c` | S→C | `0x46505431` (`FPT1`) | `0x01` | 262,144 B | ペット端末スナップショット（UTF-8 JSON） |
| `fugu:pet_c2s` | C→S | `0x46504131` (`FPA1`) | `0x01` | 4,096 B | 端末アクション（UTF-8 JSON） |
| `fugu:pet_hud_s2c` | S→C | `0x46504831` (`FPH1`) | `0x01` | 8,192 B | 同行ペットミニ HUD（最大 3 匹・UTF-8 JSON） |

### `fugu:pet_s2c` (`FPT1`) JSON キー
- ルート: `open`(bool), `generation`(long), `tab`(`OVERVIEW`|`GEAR`|`SKILL`|`SOUL`), `selectedPetId`(string), `maxPets`(int), `reviveShards`(int), `hudEnabled`(bool), `callCooldownSec`(int), `reviveCooldownSec`(int), `notice`(string), `pets`(array)
- `pets[]`: `id`, `name`, `species`, `speciesLabel`, `iconMaterial`, `status`(`FOLLOWING`|`SITTING`|`CARRIED`|`BACKPACK`|`REMOTE`|`SOUL`), `statusLabel`, `behavior`(`AGGRESSIVE`|`DEFENSIVE`|`PASSIVE`|`STAY`), `behaviorLabel`, `bondLevel`(int), `bondXp`(int), `bondNextXp`(int), `hp`(double), `maxHp`(double), `worldName`(string), `x`(int), `y`(int), `z`(int), `canHoldWeapon`(bool), `backpackEligible`(bool), `treatCooldownSec`(int), `treatHint`(string), `armorPoints`(double), `armorToughness`(double), `epfTotal`(int), `affixDefensePct`(int), `affixHealthPct`(int), `affixKnockbackPct`(int), `weaponBonus`(double), `affixCritPct`(int), `bondHpPct`(int), `bondAtkPct`(int), `bondSpeedPct`(int), `passiveName`(string), `passiveRank`(int), `passiveDesc`(string), `passiveNextUnlock`(string), `gear`(array of 4)
- `gear[]`: `slot`(`HEAD`|`CHEST`|`LEGS`|`WEAPON`), `occupied`(bool), `material`(string), `displayName`(string), `summary`(string), `affixLine`(string)

### `fugu:pet_c2s` (`FPA1`) JSON キー
- `type`: `SELECT_PET` | `SET_TAB` | `SET_BEHAVIOR` | `TOGGLE_SIT` | `CALL_PET` | `CARRY` | `BACKPACK` | `DISMOUNT` | `FEED_TREAT` | `OPEN_GEAR` | `REVIVE_PET` | `RECLAIM_SOUL_GEAR` | `RELEASE_PET` | `TOGGLE_HUD` | `SWITCH_CLASSIC` | `CLOSE`
- `petId`(string), `arg`(string), `generation`(long)

### `fugu:pet_hud_s2c` (`FPH1`) JSON キー
- `visible`(bool), `entries`(array of up to 3): `id`, `name`, `species`, `iconMaterial`, `bondLevel`(int), `hp`(double), `maxHp`(double), `status`(string), `behavior`(string)

---

## 4. 実装レーン分割（Wave 並列・ファイル非重複）

| Wave | レーン | 担当モデル | 所有範囲 |
|---|---|---|---|
| Wave 1 | L1A | `gemini-4-hydrogen` | `fugu-player-ux` コア RPG（`PetRegistryStore`, `PetRpgMath`, `PetReviveShard`, `PetRpgService`, `PetVisualService`, `PetSpecies`, `PetOwnership`, `PetGearKeys`, `PetGearRules`, `PetAffixBody`, `PetGearItems`, `PetGearCombat`, `PetWeaponMath`, `PetGearSettings`, `RtpService`, `MirrorService`, `config.yml`）＋単体テスト |
| Wave 1 | L2 | `gemini-4-hydrogen` | `fugu-combat` 飼いペット誤爆防止（`SkillService.isHostileTarget`, `ElementalReactionService.applySplash` ほか全ターゲット判定）＋単体テスト |
| Wave 1 | L3 | `gemini-4-hydrogen` | `fugu-companion-client` 純 Java `pet` パッケージ（`PetSnapshot`, `PetAction`, `PetHudSnapshot`, `PetProtocolCodec`, `PetClientState`, `PetLayoutMath`）＋単体テスト |
| Wave 2 | L1B | `gemini-4-hydrogen` | `fugu-player-ux` UI/コマンド/ブリッジ（`PetHubGui`, `PetGearGui`, `PetGearMenu`, `PetGearClicks`, `PetGearListener`, `PetInteractListener`, `PetGearTexts`, `PetCommand`, `PetWireCodec`, `PetCompanionBridge`, `FuguPlayerUxPlugin`, `plugin.yml`）＋単体テスト |
| Wave 2 | L4 | `gemini-4-hydrogen` | `fugu-companion-fabric` 石造り端末＆ミニ HUD（`PetNetworking`, `PetTerminalScreen`, `PetStatusHudOverlay`, `FuguCompanionClient` 登録、`src/clientBot/PetUiBotScenario`＆`FuguClientBotMod`） |
| Wave 3 | Patrol | `agy-neon-xhigh` | 独立パトロール監査（自己検証禁止・P0/P1 ゼロ合格） |
| Wave 3 | Verify | 指揮官＋予約キュー | 4 モジュール単体テスト全実行、`BOT_HITS=0`、2-Bot ライブ `b169-pet-reborn` 2 連続 PASS、実クライアント OpenGL `pet-ui` 2 連続 PASS＋独立 Visual QA |

---

## 5. 完了条件

- [x] 4 モジュール単体テスト＆JAR ビルド全 PASS（471/471 PASS、`fugu-player-ux`:71 / `fugu-combat`:150 / `fugu-companion-client`:180 / `fugu-companion-fabric`:70、`BOT_HITS=0`/`JIJ_BOT_HITS=0`）
- [x] 独立パトロール（`agy-neon-xhigh`）R2 P0:0 / P1:0 合格（`docs/audits/2026-12-06-B-169-patrol-server.md` / `2026-12-06-B-169-patrol-client.md`）
- [x] 検証スロット（`slot-3`）で 2-Bot ライブテスト `b169-pet-reborn` **最終 R2 JAR で 2 回連続 PASS**（計 4/4 PASS、`fuguVia=0`、スクショ 4 枚証拠付き）
- [x] 実クライアント OpenGL `pet-ui` **最終 R2 JAR で 2 回連続 PASS**（`fuguErrors=0`、全 7 枚スクショ）＆独立マルチモーダル Visual QA R2（`claude-opus-5-5-high`）**P0:0 / P1:0 PASS**
- [x] 検証総括レポート（`docs/audits/2026-12-06-B-169-verification.md`）および Visual QA 監査書（`docs/audits/2026-12-06-B-169-visual-qa.md`）作成
- [x] `merge` リース確保のうえ `main` へ安全統合、本計画書を `CLOSED (PASS)` 化、レーン＆worktree 片付け
- [x] 本番サーバー・`pins.json`・本番プレイヤーデータ完全未変更
