# B-132 Phase 2 独立監査報告書（鍛冶・全8進化・属性反応・マクロ・Companion連携）

- 実施日: 2026-12-04
- 担当: 独立パトロール（Gemini 4 Neon）
- 対象設計書: `docs/batches/B-132-COMBAT-REBORN-P2.md`
- 監査範囲: `fugu-combat`（鍛冶拡張・全8進化・6属性/4反応/バイオーム・コンボマクロ・かかし反応計測・GUI/コマンド/ブリッジ）, `fugu-companion-client`, `fugu-companion-fabric`
- **総合判定: FAIL（要修正）** — P0: **0件** / P1: **4件** / P2: **7件**

---

## 1. クリーンビルド・単体テスト・JAR隔離検証結果

### 1.1 Gradle 実行コマンド＆結果
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-combat:clean :fugu-companion-client:clean :fugu-companion-fabric:clean :fugu-combat:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-combat:jar :fugu-companion-fabric:jar --no-daemon --console=plain
```
- **結果: BUILD SUCCESSFUL（18s）— 全単体テスト PASS**

| モジュール | テストクラス数 | 総テスト数 | 失敗 | エラー | スキップ | 生成 JAR | サイズ |
|---|---:|---:|---:|---:|---:|---|---:|
| `fugu-combat` | 22 | 77 | 0 | 0 | 0 | `FuguCombat-0.1.0-COMBAT.jar` | 309,465 bytes |
| `fugu-companion-client` | 16 | 46 | 0 | 0 | 0 | — | — |
| `fugu-companion-fabric` | 8 | 48 | 0 | 0 | 0 | `FuguCompanion-0.1.6-S9.jar` | 372,805 bytes |
| **合計** | **46** | **171** | **0** | **0** | **0** | — | — |

### 1.2 `FuguCompanion-0.1.6-S9.jar` の `clientBot` 隔離確認
- 対象: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`
- `jar tf` 全 98 エントリ検査: `bot` / `clientBot` / `scenario` 一致 **0件（完全隔離維持）**。
- `fugu-companion-fabric/build.gradle.kts:22-30` で `fugu-companion` は `main` + `client` のみ、`clientBot` は別モッド `fugu-client-bot`（`clientBot` run 専用）として分離維持。
- 同梱 JiJ JAR: `FuguCompanionClient-0.1.0-S0.jar`, `fugu-companion-bridge-0.1.0-S0.jar`, `fugu-contracts-0.1.0-S0.jar`。

---

## 2. 重点チェック観点別サマリー

| 重点観点 | 判定 | 要点 |
|---|---|---|
| 1. 鍛冶の経済・アイテム保全 | **要修正（P1あり）** | 一括分解の装備中・ロック済み完全保護、証不足チェック、GUI 二重クリック増殖・ドラッグ防止、`replaceSkill` によるロック状態保持はすべて良好。しかし **レアリティ昇格（`promoteRarityByUid`）で `StatRoll.roll` の重複合算値がそのまま 1 枠として挿入され、約 30% の確率で範囲外（2〜4倍）ステータスが生成される重大バグあり（P1-1）**。 |
| 2. 属性反応＆バイオーム・全8進化 | **要修正（P1あり）** | 全8進化（縛雷網・連環爆矢含む）の定義と効果、反応スプラッシュの無限再帰防止（`ThreadLocal`＋直接 `runSkillDamage`）、他プレイヤー除外、訓練かかし自体の不死保護、バイオームボーナスの非負保証（`>= 0.0`）は良好。一方、**(a) 訓練かかしでの無限ソウル稼ぎ経路（重撃 `heavy_master` 実働＋`SHATTER` 還元の `!isDummy` 欠落）（P1-2）、(b) スプラッシュによる非かかし装飾 `ArmorStand` 破壊＆保護確認前着火（P1-3）、(c) 4大反応の「破魔」が実戦到達不能（`mark()` が `DARK` オーラ未付与）および炸裂矢/進化後スキルの属性表示不一致（P1-4）** あり。 |
| 3. コンボマクロ安全性 | **合格** | 1押し1実行（`KeyMapping#consumeClick()`＋`ComboMacroService` 非ループ）、再押しキャンセル、生活モード/死亡/切断/CD・ソウル不足での確実停止、タスク参照の安全な解放、`onQuit`/`onDisable` での停止、コマンド・GUI・YAML ロード全段での 0〜5・最大 5 枠サニタイズを確認。タスクリークなし。 |
| 4. プロトコル後方互換＆JAR隔離 | **合格** | `FCS1` S2C v1（ルート21項目・slot12・stats14・dummy6）および `FCI1` C2S v1 が Paper/Client 間で完全一致。`OPEN:MACRO` のみ安全追加され、`fugu.combat.use` 権限・`C2sRateLimiter`（>=40ms, <=20件/s, `onQuit` 解放）・`isValidAction` ホワイトリストの全段を通過。`FuguCompanion-0.1.6-S9.jar` の `clientBot` 混入 0 件。 |
| 5. コマンド権限 | **合格** | `/combat xp add` は実行（`CombatCommand.java:244`）およびタブ補完（`587-589, 601-606`）の双方で `fugu.combat.admin`（`plugin.yml`: `default: op`）に厳格限定。数値検証（`<= 0`・非数値拒否）も適切。 |

---

## 3. 指摘一覧（P0 / P1 / P2）

### P0（クリティカル・即時ブロッカー）

なし（**0件**）。

---

### P1（重要修正：仕様逸脱・経済/バランス崩壊・誤爆バグ）

#### [P1-1] `SkillForgeService.promoteRarityByUid` の範囲外ロール（昇格時に単一枠へ 2〜4 倍の合算ステータスが混入）
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillForgeService.java:375-399`
  - `fugu-combat/src/main/java/dev/fugu/combat/core/StatRoll.java:11-24`
- **問題**:
  - `promoteRarityByUid` は不足サブステ枠を補う際に `StatRoll.roll(nextRarity, random)` を呼び出し、返却された `Map` から `!nextStats.containsKey(entry.getKey())` な要素の **`entry.getValue()` をそのまま 1 枠として格納**している（379〜386行目）。
  - しかし `StatRoll.roll` は `nextRarity.statLines()` 回ロールし、同一 `StatKey` が重複当選すると `out.merge(key, value, Integer::sum)` で値を合算する仕様。
  - このため `EPIC → LEGENDARY`（4枠抽選 / 全18種）では誕生日のパラドックスにより **約 30.0%**（`1 - 18×17×16×15 / 18^4`）の確率で同一キーが 2〜4 回合算された異常値（例: 全体CD +74%、与ダメ +18〜36%、ソウル上限 +300〜600%）が「1枠」として挿入され、さらに合計 4 枠埋まるまで追加される（実質 6〜10 枠分のステータスが 1 個のスキルに載る）。`RARE → EPIC` でも 5.6%（1/18）で 2 倍値が混入する。
- **修正要否**: **必須**
- **修正指示**:
  - `promoteRarityByUid` で `StatRoll.roll(...)` の合算済み値を使わず、`rerollStatByUid`（295〜312行目）と同様に未所持 `StatKey` の候補リストからランダム抽選し、単枠正規値 `key.value(nextRarity)` を追加する。
  - 昇格後の全サブステ値が `<= key.value(nextRarity)`（既存枠は昇格前値維持）かつ枠数が `nextRarity.statLines()` 以内であることを検証する単体テストを追加する。

#### [P1-2] 訓練かかしによる無限ソウル稼ぎ経路（`heavyAttack` の `hunter_heavy_master` 実働＋`triggerElementalReaction` の `SHATTER` 還元に `!isDummy` 欠落）
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatModeService.java:294-298`
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:248-302, 959-961, 981-1016`
- **問題**:
  1. **実働中の無限ソウル稼ぎ**: `CombatModeService.heavyAttack`（295〜298行目）は `skillService.executeHeavyAttackWithHits(...)` が `hits > 0` を返すと `souls.add(player, 6)` を加算する。しかし `executeHeavyAttackWithHits`（281〜297行目）は `dealDirectCombatDamage` の成否（`hitLanded`）やかかし判定を見ず `primary != null` だけで `hits = 1` と数えるため、`hunter_heavy_master` 習得プレイヤーは**訓練かかし（または保護領域モブ）に 0 ソウル消費の重撃を 3 秒おきに当てるだけで無限にソウルを満タンにできる**。
  2. **属性反応の `!isDummy` 欠落**: `SkillService.triggerElementalReaction`（1010〜1012行目）は `if (outcome.soulRefund() > 0) souls.add(player, outcome.soulRefund());` に `!isDummy` 判定が無い。`dealCombatDamage`（959行目）および `triggerTrap`（1262行目）は `hitLanded || isDummy` で反応を呼び出すため、後述 P1-4 で `DARK`（`SHATTER`: ソウル +8）が実戦発火可能になった瞬間に、かかし殴りでの無限ソウル稼ぎが追加で成立する。
- **修正要否**: **必須**
- **修正指示**:
  - `SkillService.dealCombatDamage` が実ダメージ成立（`hitLanded`、かかし・キャンセル時は `false`）を返すようにし、`executeHeavyAttackWithHits` は実ダメージ成立対象のみを `hits` としてカウントする（または `isDummy` を除外）。
  - `SkillService.triggerElementalReaction` に `boolean isDummy` を渡し、`if (!isDummy && outcome.soulRefund() > 0)` のときのみ `souls.add(...)` を実行する。

#### [P1-3] `ElementalReactionService.applySplash` が非かかし防具立て（装飾用 `ArmorStand`）を破壊＆ダメージ許可前に着火する
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/ElementalReactionService.java:150-180`
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:981-1001`
- **問題**:
  1. `applySplash`（162〜176行目）は `entity instanceof Player` のみ除外しており、**訓練かかし以外の通常 `ArmorStand` を除外していない**（対照的に `SkillService.triggerPhantomFollowUp` 1399〜1402行目では非かかし `ArmorStand` を明示除外済み）。
  2. 拠点・ショップ・建築物付近で訓練かかしやモブに対して「過負荷（半径 3.0m）」「燃焼拡散（半径 2.5m）」を起こすと、周囲の装飾用 `ArmorStand` が `splashTarget.damage(...)` で破壊される。特に **訓練かかし起源の反応スプラッシュが周囲の通常エンティティ（装飾防具立て・村人・ペット等）に飛ぶ**のは事故リスクが高い。
  3. `BURN_SPREAD` は `splashHandler.accept(...)` より前に `living.setFireTicks(Math.max(living.getFireTicks(), 60))` を呼ぶため、ダメージイベントが保護プラグイン等でキャンセルされる対象も着火してしまう。
- **修正要否**: **必須**
- **修正指示**:
  - `applySplash` で `living instanceof ArmorStand` のうち訓練かかしでないエンティティを除外する（また `originTarget` が訓練かかしの場合は周囲の実エンティティへスプラッシュさせない、あるいはかかし間のみに限定する）。
  - `BURN_SPREAD` の `setFireTicks` は `splashHandler` で実ダメージがキャンセルされなかった（かつ非かかし）対象にのみ適用する。

#### [P1-4] 4大属性反応のうち「破魔（`SHATTER`）」が実戦到達不能＆炸裂矢・進化後スキルの属性表示不一致
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:388-421`（`mark()`）
  - `fugu-combat/src/main/java/dev/fugu/combat/core/ElementType.java:22-37`
  - `fugu-combat/src/main/java/dev/fugu/combat/core/HunterSkills.java:81-90`（`BLAST` の `element` が `"雷"`）
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillForgeGui.java:60`, `CombatGui.java:849,870`, `SkillItemFactory.java:66`, `CombatCompanionBridge.java:328`
- **問題**:
  1. **「破魔（`SHATTER`）」が実戦で一度も発火できない**: `ElementType.forSkill` で `DARK` を持つのは `hunter_mark` のみ（`ICE`/`LIGHT` は現行 8 スキルに未割当）。しかし `SkillService.mark()` は非ダメージスキルのため `dealCombatDamage` を経由せず、`elementalReactions.recordHit` も一切呼ばない。結果、B-132 仕様の 4 大反応（過負荷・激化・燃焼拡散・破魔）のうち「破魔」は実戦でもかかし計測でも絶対に発火しない。
  2. **UI/Lore/Companion の属性表示と実判定の不一致**: `HunterSkills.BLAST`（炸裂矢）の `SkillDefinition.element()` が `"雷"` のまま残っており、実判定の `ElementType.FIRE`（火）と真っ向から矛盾している。プレイヤーが鍛冶 GUI・ロードアウト・Companion HUD を見て「雷」と思い込んで組んでも実際は「火」として反応する。また進化後の `雷嵐`（`hunter_rain`）と `縛雷網`（`hunter_net`）も GUI/Lore/S2C で旧 `"自然"` が表示されたままになっている。
- **修正要否**: **必須**
- **修正指示**:
  - `SkillService.mark()` でマーク付与対象（主対象、進化/固有II伝播対象も含むかは設計方針に合わせる）に対して `ElementType.DARK` オーラを `elementalReactions` に適用（または `recordHit(..., baseDamage=0 または軽微ダメージ)` で反応判定）し、「狩人の印（闇）→ 連射（雷）」等で確実に「破魔」が発動するようにする（※同時に P1-2 の `!isDummy` ガード適用が必須）。
  - `HunterSkills.BLAST` の `element` を `"火"` に修正し、`SkillForgeGui` / `CombatGui` / `SkillItemFactory` / `CombatCompanionBridge` では `ElementType.forSkill(item.skillId(), item.evolved())`（存在時はその `display()`）を参照して進化後の属性変化（雷嵐・縛雷網 → `雷`）も正確に反映する。

---

### P2（軽微・改善推奨）

1. **[P2-1] `SkillForgeService.craftEpicUlt` 後の `applyPassives(player)` 呼び出し漏れ** (`SkillForgeService.java:453-456`)
   - 既に低レアの `hunter_ult` をロードアウトへ装備中にエピック必殺を鍛造した場合、`resolveSlot` は即時新スキルを優先するが、`MAX_HEALTH` / `MOVE_SPEED` の属性適用は次回 `passives.apply` まで遅延する。`applyPassives(player)` 呼び出し追加を推奨。
2. **[P2-2] 重複マージ済みサブステのリロール時劣化エッジケース** (`SkillForgeService.java:275-321`, `StatRoll.java:20`)
   - ドロップ等で `StatRoll.roll` により同一 `StatKey` が 2 枠分合算された 1 エントリ（例: Epic `与ダメ +12%`）を `rerollStatByUid` で再抽選すると単枠値（1 枠分）に置き換わり、合算されていた 1 枠分が失われる。仕様注記または合算倍率保持／`StatRoll` 重複抑止の検討を推奨。
3. **[P2-3] `SkillForgeGui.openList` の 45 件上限（ページング未実装）** (`SkillForgeGui.java:50-54`)
   - B-131 P2-5 からの継続事項。仮想倉庫に 46 個以上のスキルが溜まると下位スキルが GUI 一覧から溢れ、個別のロック・昇格・再抽選が行えない（一括分解の対象には含まれるため軽減はされている）。
4. **[P2-4] `ElementSystem.classifyBiome` の `"mangrove_swamp"` 誤分類＆`Biome#toString()` 依存** (`ElementSystem.java:114-126`, `ElementalReactionService.java:130-132`)
   - `"mangrove_swamp"` に部分文字列 `"grove"` が含まれるため、`COLD` 判定が `WET_STORM`（`"swamp"`）より先に一致してしまう。また `biome.toString()` より `biome.getKey().getKey()` の方が Paper API の将来変更に対して堅牢（いずれも負値にはならず非負保証は維持）。
5. **[P2-5] `ComboMacroService` の死亡時・生活モード切替時の即時 `stop` 連携** (`SoulListener.java:100-104`, `CombatModeService.java:128-138`)
   - 次ステップ（最大 8 tick 以内）の `checkStepSafety` で確実に停止・タスク解放されるためタスクリークは起きないが、`PlayerDeathEvent` および `LIFE` モード切替時に即時 `macroService.stop(playerId)` を呼ぶと、極短時間の死亡→リスポーンやモード往復時の挙動がさらに明快になる。
6. **[P2-6] 訓練かかしへの `BLAST` 後の見た目炎上残留＆`rain` ティックのワールド一致チェック** (`SkillService.java:600-602, 675-677, 1133-1160`)
   - `blast` が `damageSkill` の後に `setFireTicks` を呼ぶため、訓練かかしが 3〜5 秒間見た目だけ燃え続ける（実ダメージは `onDummyDamage` がキャンセルするため無害）。
   - `rain` ティックで `owner.getWorld().equals(rain.center().getWorld())` 未確認のため、別ワールド移動後に `dealCombatDamage` 内の `player.getWorld().spawnParticle(...)` が異ワールド座標へ発行される（`victim.getWorld()` 参照＋ワールド一致チェック推奨）。
7. **[P2-7] `CombatPlayer.addCombatXp` の `long` 加算オーバーフロー対策** (`CombatPlayer.java:287-291`, `CombatCommand.java:254-267`)
   - OP 専用コマンド `/combat xp add` で極大値を渡した場合に `this.combatXp + delta` がオーバーフローして負になり `Math.max(0L, ...)` で `0` にリセットされる可能性がある。飽和加算（`delta > Long.MAX_VALUE - this.combatXp ? Long.MAX_VALUE : this.combatXp + delta`）を推奨。

---

## 4. 重点確認エビデンス（合格項目）

- **鍛冶の一括分解・保全・二重クリック防止**:
  - `SkillForgeService.bulkDismantleCandidates`（469〜504行目）は `stored.locked()`・`loadoutUid(0..5)`・`bestSkill(loadout.get(0..5))`・`rarity > maxRarity` を厳格除外。`/skillforge bulk` と GUI とも上限は `COMMON`/`RARE` のみ。
  - `CombatPlayer.replaceSkill`（218〜230行目）→ `StoredSkill.withItem`（20〜22行目）は `locked` フラグを確実に保持。
  - `CombatGuiListener`（18〜33行目）が `InventoryDragEvent` をキャンセル、`SkillForgeGui.handleClick`（485〜608行目）はクリック即キャンセル＋サービス側で毎回存在/ロック/証残高を再検証し、確認画面完了時は即 `openList` でインベントリ置換するため二重クリック増殖・証不足すり抜けは成立しない。
- **コンボマクロ安全性**:
  - クライアント側 `FuguCompanionClient.java:593-597` は `consumeClick()` のみ（長押し連射不可）。
  - サーバー側 `ComboMacroService.java:135-235` は最大 5 枠・8 tick 間隔のワンショット実行、再押しキャンセル、ステップ毎のオンライン/生存/戦闘モード/発動成否チェック＋`run.cancel()`、`SoulListener.onQuit`（130〜132行目）と `FuguCombatPlugin.onDisable`（237〜239行目）での停止を完備。
  - コマンド（`CombatCommand.java:215-238`）・GUI（`CombatGui.java:663-696`）・モデル（`CombatPlayer.java:313-326`）・永続化読込（`PlayerCombatStore.java:86`）の全層で 0〜5・最大 5 枠へサニタイズ。
- **プロトコル互換・権限・レート制限**:
  - Paper `CombatProtocolCodec` と Client `CombatProtocolCodec` / `CombatStateSnapshot` の `FCS1`/`FCI1` v1 バイナリヘッダ・全 JSON キーが完全一致。
  - `CombatCompanionBridge.onPluginMessageReceived`（153〜176行目）で `fugu.combat.use` → `C2sRateLimiter`（`onQuit` で解放）→ `decodeInputC2S` → `isValidAction`（`OPEN:MACRO` 含む 21 アクション）を検証。`MACRO` 実行は `COMBAT` モードを強制。
  - `CombatMenuScreen.java:130-135` が `openServerGui("OPEN:MACRO")` を安全送信。
- **コマンド権限**:
  - `/combat xp add`（`CombatCommand.java:243-278`）は `fugu.combat.admin` 必須、タブ補完（587〜589, 601〜606行目）も同権限で隠蔽。

---

## 5. 修正優先順（実装担当向け）

1. **P1-1**: `SkillForgeService.promoteRarityByUid` の追加サブステ抽選を単枠正規値（`key.value(nextRarity)`）へ修正＋回帰テスト追加。
2. **P1-2**: `SkillService.executeHeavyAttackWithHits` / `triggerElementalReaction` で訓練かかし（およびキャンセル打撃）へのソウル付与を遮断＋回帰テスト追加。
3. **P1-3**: `ElementalReactionService.applySplash` で非かかし `ArmorStand` を除外し、`BURN_SPREAD` 着火を実ヒット成立後へ移動（かかし起源スプラッシュの誤爆防止含む）。
4. **P1-4**: `SkillService.mark()` に `DARK` オーラ適用を追加して「破魔」を実戦開通させ、`HunterSkills.BLAST` を `"火"` 化＆GUI/Lore/S2C 属性表示を `ElementType.forSkill` 連動へ統一。
5. 修正後、クリーンテスト＆再パトロールを経てライブテスト（`combat-reborn-p2`）へ進行。

---

## Round 2 Re-Verification

- 実施日: 2026-12-04
- 担当: 独立パトロール Round 2（Gemini 4 Neon）
- テスト再実行（`--rerun-tasks`）:
  - `fugu-combat`: 22クラス / **82テスト**（Round 1比 +5件）、失敗0・エラー0・スキップ0
  - `fugu-companion-client`: 16クラス / **46テスト**、失敗0・エラー0・スキップ0
  - `fugu-companion-fabric`: 8クラス / **48テスト**、失敗0・エラー0・スキップ0
  - 合計: **46クラス / 176テスト全PASS**、`FuguCompanion-0.1.6-S9.jar`（98エントリ）の `bot|clientBot|scenario` 一致 **0件**

### Round 1 P1 修正確認（4/4 解消）

| ID | 判定 | 根拠（file:line） |
|---|---|---|
| **P1-1** | **解消** | `SkillForgeService.java:375-394` で既存 `item.stats()` を保持したまま未所持 `StatKey` 候補リスト（`!nextStats.containsKey(key) && key.value(nextRarity) > 0`）から `candidates.remove(...)` で重複なく抽選し、単枠正規値 `picked.value(nextRarity)` を設定（`StatRoll.roll` の2〜4倍合算混入を解消）。回帰テスト `SkillForgeExpansionTest.java:193-217` 追加済。 |
| **P1-2** | **解消** | `SkillService.java:952-973` で `hitLanded = !isDummy && (...)` を返却し、`executeHeavyAttackWithHits`（`SkillService.java:282, 294-296`）が実ヒットのみカウントするため、`CombatModeService.heavyAttack`（`CombatModeService.java:303-306`）のかかし重撃ソウル稼ぎを遮断。`SkillService.triggerElementalReaction`（`SkillService.java:993-1044`）も `isDummy` を受け取り `if (!isDummy && outcome.soulRefund() > 0)`（1038-1040行目）でかかし還元を遮断。 |
| **P1-3** | **解消** | `ElementalReactionService.applySplash`（`ElementalReactionService.java:162-186`）で非かかし `ArmorStand` を除外（173-175行目）、かかし起源の非かかしスプラッシュを遮断（176-178行目）、`BiPredicate splashHandler.test(...)` が `true` を返した実ダメージ成立＆非かかし対象のみ `BURN_SPREAD` 着火（182-185行目、`SkillService.java:1012-1029` と連携）。`recordHit` 主対象の `BURN_SPREAD` 着火にも `!isDummy(target)` を追加（95-97行目）。 |
| **P1-4** | **解消** | `SkillService.mark()`（`SkillService.java:418-428`）が `ElementType.DARK` で `triggerElementalReaction(..., isDummy)` を呼び出し「破魔（`SHATTER`）」が実戦・かかし双方で到達可能に（`ElementSystemTest.java:88-136`）。`HunterSkills.BLAST` を `"火"` へ修正（`HunterSkills.java:85`、`HunterSkillsTest.java:28-29`）。`SkillForgeGui.java:60-65`、`CombatGui.java:856-857, 878-879`、`SkillItemFactory.java:67-71`、`CombatCompanionBridge.java:314-315` の全てを `ElementType.forSkill(..., evolved).display()` 基準へ統一。 |

### Round 1 P2 修正＆追加確認（5/7 解消、2件は既知軽微として継続）

| ID / 観点 | 判定 | 根拠（file:line） |
|---|---|---|
| **P2-1** | **解消** | `SkillForgeService.craftEpicUlt`（`SkillForgeService.java:442`）に `applyPassives(player)` を追加。 |
| **P2-2** | **継続（P2）** | `StatRoll.java:11-24` / `SkillForgeService.java:275-321`：重複合算仕様（`CombatPlayerTest.statRollAllowsDuplicates`）維持に伴う既知の軽微エッジケース。 |
| **P2-3** | **継続（P2）** | `SkillForgeGui.java:51-55`：一覧45件上限（ページング未実装）。一括分解により実害は軽減済。 |
| **P2-4** | **解消** | `ElementSystem.classifyBiome`（`ElementSystem.java:114-123`）で `"swamp"` を `"grove"` より前に判定（`ElementSystemTest.java:80-85`）、`ElementalReactionService.java:132-134` を `biome.getKey().getKey()` へ移行。 |
| **P2-5** | **解消** | `CombatModeService.setMode`（`CombatModeService.java:70-72, 135-137`）の `LIFE` 切替時、`SoulListener.onDeath`（`SoulListener.java:105-108`）および `onQuit`（`137-139`）で即時 `macroService.stop(...)` を実行（`FuguCombatPlugin.java:149, 171` で配線済）。 |
| **P2-6** | **解消** | `SkillService.blast` / `blastArea`（`SkillService.java:611-613, 686-688`）で `!isDummy` 着火ガード追加、`rain` ティック（`1162-1167`）で `owner.getWorld().equals(rain.center().getWorld())` チェック追加、`dealCombatDamage`（`947`）で `victim.getWorld()` へ修正。 |
| **P2-7** | **解消** | `CombatPlayer.addCombatXp`（`CombatPlayer.java:287-294`）で `Long.MAX_VALUE` 飽和加算を実装（`CombatPlayerTest.java:48-55`）。 |
| **S2C 幻影50%表示** | **合格** | `CombatCompanionBridge.java:284, 309-313, 326` が `skillService.hasPhantomCharge(player)` 時に `(int) Math.ceil(effectiveCost * 0.5)` を計算し `ready` 判定も含め `SkillService.cast`（`SkillService.java:200-205`）と完全一致。 |
| **CombatMenuScreen & 互換性** | **合格** | `CombatMenuScreen.java:96-248` は右ペイン9行が `y=34..216` に収まり `OPEN:MACRO`（130-135行目）含め重なりなし。`CompanionNetworking.java:95-98` の `HelloC2S` `"0.1.0"` は無変更、Paper/Client `CombatProtocolCodec` `FCS1`/`FCI1` v1 完全一致。 |

### 新規リグレッション確認

- 新規 P0 / P1 / P2 の混入は **0件**。

### Round 2 残件サマリー＆最終判定

- **残件**: P0: **0件** / P1: **0件** / P2: **2件**（既知・軽微の P2-2, P2-3 のみ。リリース／ライブテスト阻害なし）
- **最終判定: PASS（ライブテスト進行可）**
