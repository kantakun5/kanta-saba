# B-243a V2 再監査受領＆実コード照合メモ（V3 改訂根拠）

- **作成日**: 2026-12-13
- **対象監査書**: `C:\Users\12100f\Desktop\監査\B-243A-ENCHANT-AND-QOL-REBUILD-V2-RECHECK.md`（Astra 6.3 xhigh 指揮官 1 名＋傭兵 5 名・判定: 着工保留 `P0=0 / P1=13 / P2=3`）
- **同期済み基準版**: `main` / `feat/b243-legacy-plugins` HEAD `b3bcc609bc5600c4c7fc639994f57c2161667573`（`B-242d` 統合済み・`settings.gradle.kts` 50 モジュール・`fugu-coord check-main-clean` = `clean=true`）
- **状態**: V3 計画書 [B-243A-ENCHANT-AND-QOL-REBUILD.md](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md) へ全 16 件（R1〜R13・P2×3）を反映完了（実装未着手）

---

## 1. V2 再監査を受けた実コード照合結果（抜粋）

| 所見 | 実コード確認箇所 | 判明した具体事実と V3 での修正 |
|---|---|---|
| **R1** | `EnchantConfigMigration.java` L10, `B153Lane2AEffectsAndLungeTest.java` L32-34/72/103/137/145-160, `EnchantTrueLevels.java` L22-83, `UnbreakingDurability.java` L18, `BindingDeaths.java` L15, `InfinityUses.java` L11, `EnchantBridgeContract.java` L52-170 | 版数ハードコード全 3 ファイル特定。5 系統物理 PDC の厳密型（`INTEGER`/`STRING`/`BYTE`）と外部所有 Lore 契約を確認。将来版非降格・保存前 `.bak` 退避＋原子的置換・失敗時原状保持を追加 |
| **R2** | `TridentEnchantBridgeListener.java` L217-260, `ForgeAnvilListener.java` L59-97, `ToolEnchantListener.java` L471-560, `LifetimeXpListener.java` L17-33 | 激流・金床鍛造とも `HIGH` のため `BetterMendingListener` を `HIGHEST` (`ignoreCancelled=false`) へ分離。`giveExp()` 禁止により `PlayerExpChangeEvent` 発火 0 → 生涯 XP/SP/職業/自動修繕へ差分 0 を保証 |
| **R3** | 全 50 モジュール `BlockBreakEvent` / `EntityExplodeEvent` / `PlayerRespawnEvent` 走査、`CombatModeService.java` L99-101, `PlayerCombatStore.java` L206-216, `ForgeSessionService.java` L70-92/603-675, `SlotMachineListener.java` L145-165, `FishDisplayManager.java` L502-545, `BackpackProtectionListener.java` L184-234 | ① `CombatModeService.mode()` は `store.getOrCreate()` を呼ぶため禁止し `PlayerCombatStore.get(uuid)` 読取専用へ変更 ② 決済中 `chargingInFlight` の `st.anvilKey` を SPI 保護へ包含 ③ 空き 3 モジュール（`fugu-gacha`, `fugu-fishing`, `fugu-jukebox`）を追加し全 12 提供者＋既存 `CustomBlockService` へ網羅拡張 ④ `BetterMending` は `fugu-core-api` 直接照会で循環依存ゼロ |
| **R4** | `CombatTreeListener.java` L31-49, `CombatTreeService.java` L395-473, `CombatDamageListener.java` L132-199/493-515/730-827, 全 `EntityDamageByEntityEvent` 優先度走査 | `CombatTreeListener`/`CombatDamageListener` が `MONITOR` で `LEFT_CLICK_BLOCK` 方向リーチ・メイジボルトを走らせるため、`AttackThrough` は競合所有時に即見送り。`SnowballFight` は `LOW` (`ignoreCancelled=true`)＋ペット/ダミー除外で `NORMAL`/`HIGH`/`MONITOR` の全戦闘/RPG/魔法発火 0 |
| **R5** | `RaidBuildGuardListener.java` L146-158, `RaidDeathListener.java` L66-76, 全 `setRespawnLocation` 走査 | 両者が `HIGHEST` で `event.getRespawnLocation()` を入力判定するため `LOW` 先取りを撤回。`HIGH` 実行＋`RaidQolQueryBridge.hasRespawnReservation`＋`RespawnReason.DEATH`＋世界既定スポーン一致確認へ変更 |
| **R6** | 全 16 件の `EntityExplodeEvent` 優先度走査、`PlacedEnchantSnapshotListener.java` L547-575, `PlacedBlockTracker.java` L51-314 | `PlacedBlockTracker` は `MAX_PLACED_PER_CHUNK=4096` の Chunk PDC 追跡のため、自然地形素材ホワイトリスト＋非溢れ（`<4096`）＋`!isPlayerPlaced` で自然由来を積極証明（未導入/溢れは除外）。全 12 SPI＋支持部＋子台帳容量＆自前除去記録＋永続 `creeper_cell_generations` を導入 |
| **R7 / R8** | `B-243A` V2 L151 vs L154 の DDL 不一致、`Q-03`/`Q-10`/`Q-11` 台帳漏れ | DDL 7 状態を完全一致化、`ANVIL_REPAIR`/`CONCRETE_MIX`/`INVISIBLE_FRAME_TOGGLE` を含め全資産操作を共通台帳化＋`E-01` ジャーナル。ローダー 5 概念分離・枠保持・OP 代理撤去時所有者固定・無人停止永続完了前再開禁止・未記録区間隔離を明記 |
| **R9 / R10** | `OperationService.java` L12-45, `OperationCoordinator.java` L53-178, `CurrencyCore.java` L281-314/625-647 | `OperationService.getStatus(OperationId)` は既知 `OperationId` 必須であり `IdempotencyKey` 読取 API 不在を確認。戦闘 `encounter_id` 連続性検査（不連続 `INCOMPLETE` 無支払）・送信前 `DISPATCHING` 同期書込・応答不明 `UNKNOWN_NEEDS_REVIEW` 再送禁止・同一 Core 台帳既知 ID のみ読取照会へ厳格化 |
| **R11 / R12** | `B-234b-FUGU-TV-PAPER-PLUGIN-V6-RECHECK.md` L90, `stage-prod-26.2.ps1` L1227, `fugu-core-plugin/build.gradle.kts`, `fugu-core-paper/build.gradle.kts`, `distribution/artifacts/paper-26.2-87.json`, `libraries/.../sqlite-jdbc-3.49.1.0.jar` | `1126/25578` が `B-234b` と重複するため完全未使用 **`1127/25579`** へ変更。共用 `stage-prod-26.2.ps1` を検証非呼出とし純粋専用目録 ON/OFF/ON＋承認済み読取専用不変シード＋OS 排他ロック＋1 組チェックポイント復元＋配信停止（HTTP 0）＋SQLite 実効版 `CodeSource` 固定を確立 |
| **R13 / P2** | `live-test.ps1` L1-80, V2 L27/40/113/119/129/187/220-251 | `Q-23` 実物なし発行 0／モック分離、`Q-16` 2-Bot と合成 3〜5 人分離、全資産操作の異常停止網羅、`MONITOR` 純観測化、個人設定＆ベッド仕様表、14 Java モジュール重複計上解消、Wave 0/5 基準照合修正 |

---

## 2. ユーザー追加承認記録（2026-12-13・質問ツール回答済み）

1. **空き 3 モジュール追加（`fugu-gacha`, `fugu-fishing`, `fugu-jukebox`）**: 承認済み（全 12 既存提供者＋他レーン非重複）。
2. **独立ポート `1127 / 25579`（補助 HTTP なし・統合パック配信 OFF）・読取専用不変シード `%LOCALAPPDATA%\fugu-verify-seeds\paper-26.2-87-ro`・対象 EULA 利用許諾・専用使い捨て環境限定 `live-test.ps1 -NoCoord` 例外**: 承認済み。
3. **安全契約 4 点（`Q-12` 自然由来積極証明の自然地形限定、`Q-16` 記録不連続無支払＆応答不明隔離再送禁止、`Q-22` OP 代理撤去でも所有者受取権固定＆異常停止隔離、`Q-23` CoreProtect 未導入時発行なし案内のみ）**: 承認済み。
4. **V3 作成して最終監査官へ再提出**: 承認済み（着工・実機操作・統合・本番配備は別承認のまま保留）。
