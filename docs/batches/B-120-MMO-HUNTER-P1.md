# B-120 MMO戦闘プロトタイプ — Hunter P1

状態: **実装・検証済み（2026-11-01）。未コミット。**  
親: `MMO-JOBS-COMBAT.md` / `GLOSSARY.md`  
目的: 生活職＝戦闘ジョブのMMO層を、**Hunter 1職**で垂直スライスする。手触りを見てからFarmer / Minerへ広げる。

---

## 1. ゴール（達成）

- Hunterで以下が動く：
  - スキルアイテム **5枠＋Ult**
  - **ソウル**（Minecraft Dungeons式）とCD
  - **パッシブ5ノード**
  - **GUI中心**のクラス／ロードアウト／パッシブ／テスト湧きメニュー
  - **スキルアイテムのドロップ**（レアリティ／スキルレベル／固有効果／アーティファクト補正）
- Paperだけで動く。Companion HUDはP2以降。
- 既存のエンチャント／ガチャ／経済／ハントを壊さない。
- 本番 `26.2 - コピー` は触らない。

## 2. 初版からの変更

初版の「専用ボス／2フェーズ／ボスバー／40×40アリーナ」は**撤去**した。

- ボスは既存ハントと被らせない。
- **自然湧きのイカれモブ全部**を強化して精英扱いにする。
- 報酬は**参加者全員**に分配する。
- スキルアイテムは**インベントリ優先**。満杯／オフラインは**Coreの郵便**へ。
- `/elite` は**テスト湧き専用**。

## 3. 実装

### モジュール

- `fugu-combat`（core + paper）
- `fugu-core-plugin`：`EntitlementItemPayload` に `item_b64`（Base64 ItemStack）
- `fugu-mob-bridge`：`spawnCrazy(Location, EntityType)` 公開API
- `distribution/scripts/stage-prod-26.2.ps1`：`FuguCombat` を `-StageNext` に追加

### スキル

| ID | 名前 | 属性 | ソウル | CD | 効果 |
|---|---|---|---|---|---|
| `hunter_rapid` | 連射 | 雷 | 0 | 6s | クロスボウで3連射 |
| `hunter_trap` | 罠 | 自然 | 10 | 14s | 拘束＋出血 |
| `hunter_mark` | 狩人の印 | 闇 | 10 | 12s | マーク、与ダメ+15%（10s） |
| `hunter_backstep` | バックステップ | 雷 | 0 | 8s | 後方へ下がり、次の攻撃を強化 |
| `hunter_rain` | ボルトの雨 | 自然 | 20 | 20s | 範囲に継続ダメージ |
| `hunter_ult` | 百獣の斉射（Ult） | 雷・自然 | 50 | 90s | 前方一直線に10本のボルト |

- スキルレベル1〜5で倍率／CD／範囲が上がる。
- レアリティで固有効果I〜III＋基礎倍率。**Ultの固有効果はエピック以上**。
- スキルはドロップ式アイテム。右クリックで発動。`/fuguskill <1-5>` はテスト用。

### パッシブ

| ID | 名前 | 効果 |
|---|---|---|
| `hunter_quick` | 迅速 | 攻撃速度 +10% |
| `hunter_crit` | 急所 | スキルクリ率 +5% |
| `hunter_mark` | 狩人の印 | マーク与ダメ +10% |
| `hunter_combo` | 連撃 | 3連コンボ3段目 +15% |
| `hunter_ranged` | 遠距離の達人 | クロスボウ与ダメ +10% |

### 強化イカれモブ

- 対象：自然湧きの `fugu_crazy_mob`（レインボーモブは除外）。
- タグ：`fugu_combat_crazy_elite` / `fugu_elite`。
- `crazy.buff`：最大HP **+50%**、与ダメ **+20%**、移動 **+10%**。
- `AttributeModifier`（`fugu:crazy_elite_hp` / `_damage` / `_speed`）。
- `/elite` はテスト湧きGUI。`/elite spawn` はOP専用。
- 既存ハントのボスとはタグ・報酬・スポーンが別。

### 参加者分配

- 参加条件：**最大HPの1%以上**をそのモブに与えたプレイヤー。
- 1人ごとにコイン **20〜40**、スキルアイテム **12%**（個人抽選）、ピティ **20体**。
- クリエイティブ／スペクテイターのダメージは記録しない（不正防止）。
- 冪等キー：`combat:crazy:<mob UUID>:<player UUID>:coins` / `:skill`。
- オーバーキルは「残りHPまで」に丸める（`ParticipationRules.cappedDamage`）。

### ドロップ／郵便

- スキルアイテムはインベントリ優先。
- 満杯／オフラインはCoreの郵便へ。`item_b64` に ItemStack を Base64 で保存し、PDC（スキルID／レベル／レアリティ／固有効果／補正）を保持したまま復元する。
- 受け取りは `/fugu claim`。
- Core未接続時は、オンラインなら足元ドロップ、オフラインならログ警告。

## 4. 検証

### 単体

- `:fugu-combat:test` / `:fugu-core-plugin:test` / `:fugu-mob-bridge:test` PASS。
- ダメージ、クリ、ソウル、CD、ドロップ抽選、補正抽選、ピティ、参加判定。

### ライブ（検証サーバー）

ユーザー確認（1〜3, 5〜8）はすべて問題なし：

1. `/elite` → テスト湧きで強化イカれモブが出る
2. HP／与ダメが通常より強い
3. 倒すとコイン、12%でスキルアイテム
5. インベントリ満杯 → スキルが郵便に入る
6. `/fugu claim` で受け取れる（レアリティ／固有効果／補正が保持）
7. 自然湧きのイカれモブも強化されている
8. 既存のハントボスと混ざらない

4（2人分配）は自動シナリオで確認：

- シナリオ：`distribution/live-test/scenarios/combat-two.mjs`
- 証拠：`distribution/spikes/evidence/live-test/20261101-143938-combat-two.json`
- 同じモブUUID `4d2e3483-e3d5-43e5-be5a-60ce813ad71f` に対して
  - `fugubot1`: コイン **25**
  - `fugubot2`: コイン **24**
- Core DBにも2人分の `combat:crazy:...:coins` がCOMMITTED。

### 既知の制限・保留

- **LevelledMobsのテスト湧き**：`/elite spawn` の個体は、スポーン直後はHP+50%（例 30/30）だが、約1秒後にLevelledMobsが再レベルして最大HPを上書きする（例 47/47）。自然湧きは処理順が異なる可能性がある。今回は**保留**。必要なら `MobPostLevelEvent` で強化を再適用する。
- **クリエイティブ除外**：仕様。テスト中はサバイバルで倒す。
- **2人分配のスキル抽選**：コイン分配は確認済み。スキルは個人抽選のため、今回の1回では確定していない（ユーザーの1人プレイでチェックリスト3を確認済み）。
- **コミット**：まだ。B-120関連のファイルは作業ツリーに残っている。`distribution/resourcepack/FuguGachaTickets.zip` はコミット対象から外す。

## 5. 次の候補

- **B-121**：次のMMOジョブ（Farmer / Miner）またはHunter P2（Companion HUD／スキル追加）。
- **B-092**：本番配備。ユーザーの明示OK待ち。
- **B-110 / B-111**：実装・検証済み（2026-11-01）。次はB-121（次のMMOジョブ / Hunter P2）またはB-092本番配備（OK待ち）。
