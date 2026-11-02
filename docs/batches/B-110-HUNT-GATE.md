# B-110 Huntの参加ゲートと支援スコア

状態: **実装・検証済み（2026-11-01）。未コミット。**  
親: `docs/audits/2026-11-01-b110-hunt-audit.md` / `docs/audits/2026-10-24-shallow-review.md`  
目的: Huntの参加者・収容・支援スコア・報酬を「アリーナの参加者」に閉じ、Mythicフォールバックと22:00自動開始を削除する。

---

## 1. 決定

- 参加者は **開始時にアリーナ内にいた人＋途中入場した人**。
- 退出後も `stats` を保持し、報酬資格は維持。`contain` はアリーナワールド内の参加者だけ。
- 基礎報酬は **ダメージ or 支援のどちらかを必須**。30秒在席だけでは不可。
- 支援は `supportUse`（使用点）と `supportEffective`（実効ボーナス）を分離し、MVPは `use + effective*2`。
- `min-players` は **アリーナ参加者数**。検証1 / 本番4。
- Mythic経路は削除。BetterModel→vanillaの2経路。
- 22:00の自動開始は削除。
- ボス周りの死んだコード（`incomingMultiplier` / `hardened` / `HARDEN_TAG` / `stanceSeconds` / `SCAR` / `RIPPLE` / `live()` / `cancelled()` / `HuntBetterModel` 2引数 / `hunt.model-id` / `enrage`）は**残す**（ボス深掘り用）。

## 2. 実装

### 参加者ゲート

- `EncounterGate`：`startMembers` / `clear` / `add` / `remove` / `isInEncounter` / `members`。`globalActive` は削除。
- `HuntService.start`：
  - `arenaParticipants()`（SURVIVAL/ADVENTURE かつアリーナ内）を数える。
  - `HuntRules.enoughPlayers(participants.size(), minPlayers())`。
  - `stats` は参加者だけをseed。
  - `encounterGate.startMembers(participantIds)`。
- `HuntService.guardTick`：`encounterGate.members()` だけを `contain` / `stopFlight`。
- `contain` / `containIfOutside` / `stopFlight`：参加者かつ**アリーナと同じワールド**だけ。別ワールドへ追いかけない。
- `onMove(Player)`：アリーナ内の参加者を途中追加。
- `onDamage` / `onSkill`：参加者かつアリーナ内だけ加算。
- `join(Player)`：テレポート後、encounter中なら参加者に追加。
- `vote`：アリーナ参加者だけで投票。過半数もアリーナ参加者数。
- HUD・ボスバー・報酬資格なしメッセージは参加者だけ。
- `HuntGuardListener`：glide / fly / teleport / portal / mount / terrain を参加者だけに適用。

### 支援スコア

- `HuntService.Stats`：`supportUse` / `supportEffective`。
- `onSkill`：`supportUse += HuntSupportScore.forSkill(skill)`。`HuntBossKit.answer` が true のときだけ `supportEffective += interruptBonus()`。
- `HuntSettlement.Participant`：`supportUse` / `supportEffective` を持ち、`supportScore() = supportUse + supportEffective * 2`。
- `HuntBossKit.smithWindow`：ボスが技中（`busy`）のときだけ true。`!busy` の逆判定を修正。
- `HuntRules.contributed`：`damage > 0 || supportScore > 0`。30秒在席だけの資格を削除。

### 削除・整理

- `HuntEncounterCommand`（未登録）と `fugu.hunt.encounter` 権限を削除。
- `HuntSpawner.spawnMythic` / `findNearbyBoss` / `Spawned.mythic` / `hunt.mythic-mob` を削除。
- `plugin.yml` の `MythicMobs` softdepend を削除。
- `stage-prod-26.2.ps1` のMythic yml/jarコピーを削除（`distribution/configs/mythicmobs` のYAMLは参考として残す）。
- `HuntStateStore` の `lastScheduledDate` と `hunt.scheduled-*` / `hunt.timezone` を削除。
- `hunt.enabled` をkill switchとして配線（`start` / `vote` が拒否、statusは「無効」）。
- `JobSkillHitListener.HITS` / `arm(Player)`、`JobSkillService.resolveSkill`、`JobsMembership.resolveSkill` を削除。
- `distribution/configs/mythicmobs` のYAMLと `HuntBetterModel` の2引数/`hunt.model-id` はボス深掘り用に残す。

### 設定

- `hunt.min-players` はアリーナ参加者数。ソース既定は1（検証）。本番は4にする（B-092時に設定）。
- `hunt.enabled` はkill switch。
- `hunt.kit` は検証 `chogath`。`chogath-scale` 未設定時は2.2。

## 3. 検証

### 単体

- `:fugu-rpg:test` PASS。
- `EncounterGateTest`：members / add / clear。
- `HuntRulesTest`：`min-players` 4、30秒在席だけでは不適格、`supportScore = use + effective*2`。

### ライブ（検証サーバー）

- シナリオ：`distribution/live-test/scenarios/hunt-participation.mjs`
- 証拠：`distribution/spikes/evidence/live-test/20261101-223656-hunt-participation.json`
- 3ボット：
  - `fugubot1` / `fugubot2`：アリーナ内
  - `fugubot3`：アリーナ外（z+60）
- 結果：
  - `hunt start chogath` → `participants=2`
  - `hunt status` → `アリーナ=2人`
  - `fugubot3` はアリーナへテレポートされない（dist=60.0）
  - `fugubot3` が外で `/js1` しても支援・報酬なし
  - `fugubot2` が中で `/js1` → 支援MVP
  - `fugubot1` にコイン97＋レアチケット、`fugubot2` にコイン82＋レアチケット
  - `fugubot1` にダメージMVP、`fugubot2` に支援MVP（エピックチケット）
  - `fugubot3` に `報酬: ` 行なし
- `fuguOrViaErrorCount=0`（既知のFuguProposalBridge開発秘密警告のみ）。

### 既知の制限

- `-Stage` はGradleの `Note: Some input files use or override a deprecated API.` を外側のPowerShellがエラー扱いして止まる。今回はビルド済み `FuguRpg.jar` を検証サーバーへ直接コピーして検証した。stageのGradle stderrマージを修正（次回の `-Stage` で確認）。
- 本番の `hunt.min-players` は4へ変更する（B-092時）。
- ボス周りの死んだコードは意図的に残している。ボス深掘り時に実装/削除を決める。

## 4. 次の候補

- **B-111**：Phase A evidence / TTL smoke / docs鮮度。
- **B-092**：本番配備（ユーザーの明示OK待ち）。
- **B-110b**：村人・ショップの深さ。
