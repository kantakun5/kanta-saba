# B-260 改訂4 追加修正 独立パトロール F2（計画整合・検証・境界・異種モデル枠）

- 実施日: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d743ba3adffeB7QUv5C1EHG4g5`
- 対象: 修正コミット `e2e80934`（親 `dc713717`）、計画書改訂4、調査メモ、ライブ run1 記録、L2 修正報告、テストログ、Step 7 / CUT04、Paper 26.2 サーバー jar の javap 解析
- 判定: **VERDICT: FAIL**（P0=0 / **P1=1** / P2=3 / P3=6）

## 重大度別指摘表

### P1（修正必須）

| 場所 | 内容 | 修正案 |
|---|---|---|
| `MobHeadbangService.java:521-524, 708-724`（計画書 `:198`、調査メモ `:23`） | **凍結方式が成立しない。** `setAI(false)` は `Mob.setNoAi(true)`（`CraftLivingEntity` 実装）。Paper 26.2 の `Mob.isEffectiveAi()` は `isNoAi()` が true なら false を返し、`LivingEntity.aiStep()` は `isEffectiveAi()` が true のときだけ `serverAiStep()` を呼ぶ。`LookControl.tick()` は `Mob.serverAiStep()` 内の1箇所のみで、`CraftMob.lookAt()` は `LookControl.setLookAt()`（目標値の保持のみ）を呼ぶ。したがって**凍結中は lookAt が一切適用されず**、名前付き村人の pitch は静的のまま（run1 の `pitches=0.0×10` は再発する）。Step 7 の名前付き村人ゲートも CUT04 の歩行個体 ON>OFF pitch 相対ゲートも通らない。調査メモが引く `TraderSpawnService.setAI(false)` の前例は取引 UI 用で look 制御の前例ではない。 | NoAI を使わず `LookControl` を動かしたまま Brain の look 上書きを抑えるか、エンティティ tick 後に回転を適用する（例: 凍結個体は NoAI 中に `setRotation` を直接適用＝LookControl が走らないため上書きされない、または `ServerTickEndEvent`）。いずれも **1 回の実機で pitch 振れを確認してから**全体を再実行する。 |

### P2（改善推奨）

| 場所 | 内容 | 修正案 |
|---|---|---|
| `b165-jukebox-sync.mjs:2181-2188`（計画書 `:248`） | 改訂4 Step 7 が要求する「凍結中 `hasAI=false`・解放後 true（OFF/停止/範囲外/リロード）」「無名村人・他モブの AI 不変」の確認がシナリオに未実装。現状のライブ再実行は解放漏れを検出できず、PASS しても凍結ライフサイクルを証明できない。 | RCON `data get entity @e[tag=...,limit=1] NoAI` を ON 中・OFF 後・停止後・範囲外・`/jb reload` 後に追加し、無名村人とブタの NoAI 不変も記録する。 |
| `MobHeadbangService.java:162-181` | エンティティ未ロード時は記録のみ削除。`NoAI` は NBT に永続化される（Paper 26.2 `Mob.saveAdditionalSaveData` で確認）ため、凍結中にチャンクアンロードやサーバークラッシュが起きると村人が恒久的に NoAI のまま残る。計画は「記録のみ削除」を許容しているがリスク記録がない。 | PDC マーカー＋エンティティロード時の AI 復帰、または保持リストでの後追い復帰。最低限、計画書/調査メモへ残留リスクとして明記する。 |
| `MobHeadbangService.java:521-524`（20Hz 適用経路） | 凍結の呼び出し・`appliedThisTick` 登録・再確認連動を end-to-end で検証するテストがない（新規テストはヘルパー直接呼び出し中心）。 | モック可能な範囲で `tickMainThread` 経由の凍結→非適用解放を 1 本追加する。 |

### P3（軽微・任意）
- `docs/audits/2026-12-19-B-260-gradle-test-freeze.log:48`: `BUILD SUCCESSFUL` のみで 173 件の記載がない（件数は JUnit XML 集計と報告書由来）。
- `MobHeadbangService.java:176-178`: 凍結中にプレイヤーが NoAI を付けた場合、解放で `setAI(true)` に上書きする（凍結前からの管理外 NoAI は保護済み）。
- `WanderingTrader.aiStep()` → `maybeDespawn()` は NoAI 中もデスポーンタイマーが進む。凍結中にデスポーンし得ることを記録。
- `isFreezeEligible` と `toCandidate` の named-villager 判定が二重定義。
- 適用ループに try/finally がなく、途中例外時は同 tick の解放が走らない。
- 凍結中は移動停止だけでなく Brain 全体（パニック・戦闘・繁殖等）が止まり無防備になる。仕様影響として記録済みか確認。

## 確認した整合点（要点）
- **境界**: `git diff --name-status dc713717..e2e80934` は docs＋`MobHeadbangService.java`＋`MobHeadbangServiceTest.java` のみ。`8c95c460..e2e80934` も計画 §4.4 の対象のみで、`docs/STATUS.md`/`NEXT-CONTEXT.md`・`pins.json`・本番・他モジュール・禁止ファイル非変更。作業ツリー clean。
- **計画書改訂4 の整合**: 計画書 SHA-256 `629947D4…` はライブ結果の記録と一致。凍結仕様はコード上忠実に実装されており逸脱なし（ただし P1 の方式不成立）。
- **除外優先**: 凍結は `passesRevalidation` 通過後。保護 PDC/タグ付き商人 NPC・無敵・座り・リード・睡眠・乗客・ボス・無名村人は凍結対象外。プレイヤー設定 NoAI（管理外）は `freezeVillager` の `!mob.hasAI()` で対象化されない（テストあり）。
- **緩和維持**: `allowTamedPets` は不変更。ユーザー承認「村人向け追加対策・ペット緩和維持」と整合。
- **解放経路**: 非適用 tick（早期 return 含む）・`close()`・`reloadConfig(allow=false)` で解放。エンティティ null/無効/未ロードは記録のみ削除（計画どおり）。`onDisable` は tick タスクを停止してから `close()`。
- **ライブ run1 記録**: `pass=false / steps=7 / errors=1 / fuguOrViaErrorCount=0`、名前付き村人 `pitches=0.0×10`、証跡 JSON・ログ・環境復元一致、「未検証」扱い正しい。
- **シナリオ整合**: Step 7 の `waitForHeadbangSetting`（200ms×35）・240s 上限に凍結追加分は収まる。`-TimeoutSec 420` と共有シード 4 シナリオ回帰の実施計画は残存。CUT04 の村人は `CustomName` 付き・AI ON で OFF 区間は凍結の影響を受けず、ON 中の Pos/体 yaw ゲートは凍結で安定する方向。ただし pitch の ON>OFF 相対ゲートは P1 により失敗方向。

## 確認範囲・未確認点
- 確認: 変更2ファイル全差分、計画書改訂4 全節、調査メモ、run1 結果・ログ・証跡 JSON、L2 修正報告、gradle テストログ、前回パトロール総括/D3、`MobHeadbangFilter`/`JukeboxConfig`/`FuguJukeboxPlugin` 関連箇所、b165 Step 7 全体、CUT04 個体定義と相対ゲート、ブランチ境界。NoAI 挙動は `slot-1` の `paper-26.2.jar` を read-only で javap 解析して確認（`Mob.isEffectiveAi` / `LivingEntity.aiStep` / `Mob.serverAiStep` / `LookControl` / `CraftLivingEntity.setAI` / `CraftMob.lookAt` / NBT 永続化）。
- 未確認（実行禁止）: 実際のゲーム内 pitch 挙動、凍結中の取引 UI、解放後 AI 復帰、チャンクアンロード/クラッシュ時の残留、173 件の再集計、ライブ・実クライアント・4シナリオ回帰。
