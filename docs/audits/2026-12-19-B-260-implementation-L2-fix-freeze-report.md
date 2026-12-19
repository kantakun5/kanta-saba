# B-260 L2 追加修正報告（改訂4: 名前付き村人・行商人の一時凍結）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d7442b821ffeQNR71g6TOWk1f3`）
- 状態: 実装完了・単体テスト全 PASS（独立パトロール・実機検証は指揮官側）

## 変更ファイル（2件のみ・`FuguJukeboxPlugin.java` は変更不要）
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/MobHeadbangService.java`（+133/−6）
- `fugu-jukebox/src/test/java/dev/fugu/jukebox/service/MobHeadbangServiceTest.java`（+299、新規テスト8件追加・合計25件）

## 実装の要点
- **凍結管理**: `frozenVillagers: Map<UUID, Long>`（最終適用の単調 ms、メインスレッド限定）。20Hz 再確認を通過し適用する直前に、凍結対象かつ `mobHeadbangAllowNamedVillagers()=true` の個体だけを凍結（未凍結なら `setAI(false)`＋記録、凍結済みなら時刻更新のみ）。その tick に適用した UUID を `appliedThisTick` に記録し、凍結は `applyHeadbang`（`lookAt`）の前に行う。
- **hasAi 扱い**: `static toCandidate(Mob, double, Set<UUID> frozenIds)` オーバーロードを追加し、凍結管理下の個体は `hasAi=true` として候補化（他フィールドは従来と同一）。既存 `toCandidate(Mob, double)` は `Set.of()` 委譲で互換維持。5Hz スキャンと 20Hz 再確認の両方で `frozenVillagers.keySet()` を渡すため凍結中も落ちない。
- **プレイヤー設定 NoAI 保護**: 管理外で既に NoAI の個体は凍結管理下に入れず、解放時にプレイヤー設定を上書きしない。
- **解放**: tick 末尾で「その tick 未適用の凍結個体」を `computeFrozenRelease(frozen, applied)`（差集合の純関数）で解放（有効な Mob なら `setAI(true)`、null/無効/未ロードなら記録のみ削除）。**early return 経路（空セッション・eligible なし）でも解放**。エンティティ解決は既定 `Bukkit.getEntity`（テスト注入用シーム `frozenEntityLookup`、本番差替えなし）。
- **close/reload**: `close()` は全凍結を解放してから Executor 停止（冪等）。`reloadConfig` で `allowNamedVillagers=false` になったら全解放し、tick ごとも false の間は凍結せず既存凍結は未適用解放で戻る。
- **純関数化**: `isFreezeEligible`（`Villager`/`WanderingTrader` かつ `customName != null`、null は false）、`shouldFreezeVillager`、`freezeVillager(mob, map, monoMs, allow)`、`computeFrozenRelease`。無名村人・他モブの AI は未変更、既存除外・上限・ホップ・yaw・viz ミラー・status キャッシュ等の挙動は不変。
- **追加テスト**: `toCandidate` オーバーロード（凍結含有で `hasAi=true`/非含有は元の値/レガシー委譲）、`isFreezeEligible`、`computeFrozenRelease` 差集合、`freezeVillager`（時刻更新・allow=false で凍結しない・プレイヤー NoAI 保護）、未適用 tick 解放、`close()` 全解放、reload（true 維持で凍結継続・false で解放）、空/null/paused（eligible なし）tick での解放。

## テスト結果
- 実装者実行: `:fugu-jukebox:test --rerun-tasks --no-daemon` → BUILD SUCCESSFUL、**173件 / failures 0 / errors 0 / skipped 0**（`MobHeadbangServiceTest` 25件全PASS）。
- 指揮官再実行: 同コマンド → **BUILD SUCCESSFUL in 47s**、JUnit XML 集計 **fugu-jukebox 173 tests / 0 failures / 0 errors / 0 skipped**（ログ: `docs/audits/2026-12-19-B-260-gradle-test-freeze.log`）。

## 残課題
- 実機での名前付き村人 pitch 振れ確認（ライブ Step 7・CUT04）、凍結中の取引 UI・解放後の AI 復帰確認は未実施。
- 独立パトロール（変更範囲）・受入判断は指揮官側。
