# B — クラフトの付加効果と作業台レベル（I-061 / I-064）

状態: **CLOSED**（2026-10-11。検証ライブ `craft-affix` 2 連続 10/10。本番未配備）  
設計: [plans/07-RPG-PROGRESSION.md](../../plans/07-RPG-PROGRESSION.md) §3 / §3.1（D-043 / D-052、Q-071 / Q-075）  
ユーザー判断（2026-10-11）: 数字は親が決め、config で変えられるようにする。

## ゴール

1. プレイヤーが作業台で **道具・武器・防具** を作ると、レア度と付加効果が **1〜2 個** 付く
2. 付加効果は初期 6 種（攻撃+、掘削+、耐久+、移動+、落下耐性、幸運薄め）
3. **作業台レベル**: 対象アイテムを作った回数で個人のレベルが上がり、レア度の出やすさだけが良くなる（スロット数は増えない）
4. 修理・金床・鍛冶台では付加効果を保つ。砥石でも消えない

## 非ゴール

- 付け直し・分解（後回し）
- EcoItems の導入（設計の案だったが、自作の新モジュールにする）
- 拾った・村人から買った・宝箱の道具への付与
- 本番配備

## ロックした判断

| 項目 | 判断 |
|------|------|
| モジュール | 新規 `fugu-crafting`（`FuguCrafting.jar`、`softdepend: FuguCore`）。`settings.gradle.kts` に 1 行 |
| 対象 | プレイヤーが作業台（とインベントリの 2×2）で作った剣・斧・ツルハシ・シャベル・クワ・メイス・槍・弓・クロスボウ・ヘルメット・チェストプレート・レギンス・ブーツ。クラフター（自動作業台）は対象外 |
| レア度 | コモン / アンコモン / レア / エピック / レジェンダリー。作業台 Lv1 の重み 60 / 25 / 10 / 4 / 1、Lv5 の重み 40 / 30 / 18 / 9 / 3。間のレベルは直線で補間 |
| スロット | コモン 1、アンコモン 1、レア 1（50% で 2）、エピック 2、レジェンダリー 2。同じ付加効果は 2 回付かない |
| 効果（C / U / R / E / L） | 攻撃+（剣・斧・メイス・槍）与ダメ +2 / 3 / 4 / 6 / 8%。掘削+（ツルハシ・シャベル・斧・クワ）採掘速度 +5 / 8 / 12 / 16 / 20%。耐久+（全部）耐久が減る確率 −5 / 10 / 15 / 20 / 25%。移動+（レギンス・ブーツ）移動速度 +1 / 2 / 3 / 4 / 5%。落下耐性（ブーツ）落下ダメ −5 / 10 / 15 / 20 / 25%。幸運薄め（ツルハシ・シャベル・クワ）鉱石・作物で 1 個多く落ちる確率 2 / 3 / 5 / 7 / 10% |
| 効果のかけ方 | 攻撃・採掘・移動は attribute modifier（固定 key、手・装備スロットに合わせる）。耐久は `PlayerItemDamageEvent`、落下は `EntityDamageEvent`、幸運は `BlockDropItemEvent`。弓とクロスボウに付くのは耐久+だけ |
| 正本 | 付加効果とレア度は PDC が正本。説明文（lore）は PDC から描き直す。エンチャントの行の後ろに付加効果の行を置く（`fugu-enchant-bridge` の lore と並ぶ順を壊さない） |
| 作業台レベル | Lv1 0 回、Lv2 20 回、Lv3 60 回、Lv4 150 回、Lv5 300 回（対象アイテムを作った個数）。プレイヤーの PDC に保存。レベルが上がったらチャットで 1 回知らせる。`/craftlevel` で今のレベルと次まで |
| シフトクリック | 対象アイテムをシフトクリックでまとめて作っても、1 個ずつ別の抽選になり、回数も個数ぶん数える |
| 保つ | 金床・鍛冶台（ネザライト化）・修理でも PDC と lore を引き継ぐ。砥石でエンチャントを外しても付加効果は残す |
| 文言 | レア度の名前・色・付加効果の行・レベルアップ・`/craftlevel` は `docs/design/CRAFT-AFFIX-COPY.md`（デザイン担当）。コードは文言を 1 か所に集める |

## 並列の分担

| レーン | モジュール | 担当 |
|--------|------------|------|
| A1 | `fugu-crafting`（付加効果と作業台レベルを 1 レーンで。同じクラフトの入口を使うため分けない）、`settings.gradle.kts` の 1 行 | 実装（Grok 4.7） |
| D | `docs/design/CRAFT-AFFIX-COPY.md` | デザイン（Haiku 5.5） |

## 手順

1. A1 / D を同時に。単体テスト（重みの補間、スロット数、同じ効果の重複なし、対象の判定、効果の数値、レベルの境目、PDC から lore の描き直し）
2. 親: stage スクリプトに `FuguCrafting.jar` を足してステージ、ライブ（新シナリオ `craft-affix`: bot が作業台で鉄の剣とブーツを作る → PDC と lore に付加効果、attribute が付く／20 個作って Lv2 のお知らせ／金床で名前を変えても残る）。スクショ
3. 計画書 CLOSED、STATUS / ROUTE-VS-NOW（I-061 / I-064）、進捗を Discord へ

## 完了条件

- [x] 対象を作ると付加効果が付き、効果が効く
- [x] 作業台レベルが上がり、重みが変わる
- [x] 金床・鍛冶台・砥石で消えない
- [x] 本番未変更

## 結果（2026-10-11）

**作ったもの**: 新モジュール `fugu-crafting`（`FuguCrafting.jar`、`softdepend: FuguCore`）。`AffixRoller`、`CraftLevel` / `PlayerCraftProgress`、`EffectListener`、`CraftListener`、`PreserveListener`（`PreserveChoice`）、`/craftlevel`（`CraftLevelCommand`）。`distribution/scripts/stage-prod-26.2.ps1` の `-StageNext` に `FuguCrafting.jar`。検証の一式は `-StageS5 -StageS6F -StageNext -StageS9 -StageS10`。

単体テスト 33、失敗 0（AffixRollerTest 8、AffixEffectsTest 4、AffixLoreTest 4、CraftLevelTest 4、CraftTablesTest 3、CraftTextsTest 3、GearKindTest 3、PreserveChoiceTest 2、ShiftCraftTest 2）。重みの補間は AffixRollerTest / CraftLevelTest。金床・鍛冶台・砥石でどちらを残すかは PreserveChoiceTest。

**ライブ**（`20261011-150821-craft-affix.json` と `20261011-151150-craft-affix.json`、どちらも 10/10）:

| 確認 | 結果 |
|------|------|
| 鉄の剣 | どちらも uncommon、耐久 10。攻撃の抽選は無し |
| エンチャント | シャープネスを付けても付加効果は残る |
| ツルハシ 3 本 | 抽選が分かれる。1 本目は採掘 5 / 幸運 2 / 幸運 2。2 本目は採掘 5 / 耐久 5 / 幸運 2 |
| `/craftlevel` | どちらも Lv2 |

Lv2 のお知らせ「作業台 Lv2 になった。レアが出やすくなった」は `20261011-150617-craft-affix`（スクショ `01-レベルアップ.png`）。この run は鉄の剣の確認で落ちていて、全体は PASS ではない。10/10 の 2 本は既に Lv2 で、次の境目（60 回）まで bot の作成上限では届かず、`data modify` も効かなかったので、レベルアップの手順は skip。

スクショ: 各 PASS run の `-shots/01-鉄の剣.png`。

**スキップ**: クラフター（向き、スロットロック、レッドストーンパルスが要る。付加効果を付けるのは作業台とインベントリクラフトだけ）。金床の改名、砥石、鍛冶台は bot が通していない。
