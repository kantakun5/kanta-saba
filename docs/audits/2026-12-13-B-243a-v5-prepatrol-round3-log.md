# B-243a V5 提出前 4 分割レッドチーム事前監査（Round 3）結果＆残 7 件解消記録

- **実施日**: 2026-12-13 20:37–20:45 JST
- **対象ドラフト**: `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md`（SHA-256 `EC6A0837670D76112FF001F62B114264826DD7E4897101D806D3DD79A177ECA9`）
- **Round 3 集計**: **全 4 体 `P0 = 0` 到達！**（`R3-2` PASS、`R3-4` PASS、残存 `P1 = 5 / P2 = 2` のみ）→ 全 7 件を局所修正し Round 4 確認へ回付

| 担当 | 範囲 | 判定 | P0 | P1 | P2 | 解消内容 |
|---|---|---|---:|---:|---:|---|
| R3-1 | `新N1` / `R1`〜`R3` | HOLD | 0 | 1 | 0 | `fugu-combat/core/CombatPlayer.java` を §1.4 #7＆Wave 1a 許可ファイルへ追加（`ensureLoadout()`/`ensureRuneCores()` 不使用の純読取 getter 4 本）、`CombatStatsService.statsReadOnly` から `resolveSlot`/`findBestSkill` 排除、`counterExplosionRadius` を既存 2 引数静的版 `RuneEffectAggregator.aggregate(data.equippedGlobalRunesReadOnly(), data.equippedJobRunesReadOnly(data.job()))` へ修正 |
| R3-2 | `新N2` / `R4` / `R5` / `P2-1` | **PASS** | **0** | **0** | **0** | 完全合格（`Q-05` の 2 引数 `RuneEffectAggregator.aggregate` 厳格化のみ同期） |
| R3-3 | `R6`〜`R10` | HOLD | 0 | 4 | 2 | ①`onDisable()` Step 2 を厳密 3 サブ段（チケット解放＋`.dat` 検証ドレイン → 先行キューバリア完了 → ライター内実コミット値 `PAUSED_SHUTDOWN` ＆ `applyStarted==false` 未着手 `APPLYING` 安全中止）、②`OUT_OF_FUEL ⇔ remaining_ms==0` 不変条件＆`LOADER_REFUEL` 遷移先明記、③`EntityChangeBlockEvent` 追加＆`player_dat_verified==0` 窓の `external_mutation_observed=true` 1 TX 遷移、④起動時 Step 4 `Q-11` 額縁の未ロード静止 `entities/r.*.mca` 直接読取優先＋ロード済み `!isEntitiesLoaded()` 時一時チケット（`finally` 解放）＆`EntitiesLoadEvent` 待機（`5,000ms`）、⑤旧起動 `CREEPER_CAPTURE` 分岐＆単座標照合除外、⑥`Q-12` `surfaceY` の `HeightMap.MOTION_BLOCKING_NO_LEAVES` 明記 |
| R3-4 | `R11`〜`R13` / `P2-2` | **PASS** | **0** | **0** | **0** | 完全合格（無改変維持） |
