# B-260 名前付き村人ヘドバン不動作の調査と対策設計（2026-12-19）

## 1. 事象（ライブ run1）
- 実行: `live-test.ps1 -Scenario b165-jukebox-sync`（slot-2、予約 `res-3c3ce9bdb763`、04:42〜04:47 JST）→ **FAIL**（steps=7 / errors=1 / fuguVia=0）。環境復元（properties/ops/config byte一致・Via除去）とリース解放は成功。
- 失敗: Step 7 の名前付き村人ゲート `named villager did not headbang (pitches=0.0×10)`（`b165-jukebox-sync.mjs:2184`）。
- 同じ Step 内でブタのヘドバン（pitch 振れ）とテイム済み立ちオオカミの pitch 振れは通過。名前付き村人だけ 10 サンプル全て pitch 0.0。
- 証跡: `docs/audits/2026-12-19-B-260-live-b165-run1.log`、`distribution/spikes/evidence/live-test/20261219-044239-slot-2-p28088-b165-jukebox-sync.json`。

## 2. 確認したこと（除外・設定・配置ではない）
- 召喚コマンド: `summon minecraft:villager ... {CustomName:'{"text":"B260NamedVillager"}',CustomNameVisible:1b,PersistenceRequired:1b,Tags:["jb_b165_namedvil"]}`（NoAI/Invulnerable なし）。
- タグ `jb_b165_namedvil` はフィルタ拒否サブストリング（raid/boss/npc/trader/fugu_*）に非該当。
- シード config: `playback.mob-headbang-allow-named-villagers: true`（他新キーも設定済み）。
- フィルタ実装: `villagerOrTraderWithCustomName && !allowNamedVillagers` のときのみ除外（`MobHeadbangFilter.java:139-141`）。allow=true なら通る。`isGroupEnabled` も HUMANOID=true。
- 配置: プラットフォームは x±6/z±6（13×13、`preparePlatformAt`）。名前付き村人は (x−2.5, z−1.5) で内側、落下・範囲外なし。
- 結論: 選定・設定・配置ではなく、**適用（見た目/pitch 制御）が村人に効いていない**。

## 3. 原因分析（Paper 26.2 API + サーバー jar バイトコード調査）
- `LookControl.tick()`（`net.minecraft.world.entity.ai.control.LookControl`）は先頭で `resetXRotOnTick()` を呼び、実装は常に `true`（`iconst_1; ireturn`）→ 毎 tick `mob.setXRot(0)`。その後 `lookAtCooldown > 0` のとき target 方向へ回転する。既存コメント「LookControl が pitch を 0 に戻す」の実体。
- `LookAtPlayerGoal.canUse()` は `probability` と近傍プレイヤー探索のみで **awareness を参照しない** → `Mob#setAware(false)` では止まらない（`PetVisualService` の前例も look 制御目的ではない）。
- 村人は **Brain ベース**。`VillagerGoalPackages` に `LookAtTargetSink` / `SetEntityLookTarget` / `LookAndFollowTradingPlayerSink` 等の look 系 behavior が含まれ、`LookControl.setLookAt` を上書きする。
- プラグインの 20Hz タスク（`runTaskTimer`）はワールド/エンティティ tick の前に実行される。既存 `MobHeadbangService.applyHeadbang` は `mob.lookAt(target, 60f, 45f)` で `LookControl` の target を設定するが、直後のエンティティ tick で村人の Brain が target を上書きし、`LookControl.tick()` はその上書き後の target に従う。ブタ・オオカミ（goal が look を毎 tick 上書きしない）では有効なまま。
- Paper API の制御手段: `Mob#getPathfinder()` は `stopPathfinding`/`moveTo` 等のみで個別 goal/behavior 除去なし（`clearGoals` は現行 26.2 API に無い）。`ServerTickEndEvent` はあるが `Entity#setRotation` は次 tick の `LookControl.tick()`（先頭 `setXRot(0)`）と Brain 上書きの影響を受け、パケット送信順序への依存もあり不確実。
- 有効な手段: **`Mob#setAI(false)`（NoAI 相当）で村人の Brain/AI を止める**と LookControl の上書きが止まり、`mob.lookAt` による pitch 制御が既存ブタと同様に機能する見込み。既存の商人村人も `TraderSpawnService` 等で `setAI(false)` を使用しており前例あり（取引 UI は開ける）。

## 4. 対策設計（計画書 改訂4）
- **名前付き村人・行商人（`Villager`/`WanderingTrader` かつ `customName != null`）に限り、ヘドバン適用中は一時的に `setAI(false)` で凍結（freeze）**し、LookControl 上書きを止めて `lookAt` で pitch/yaw を制御する。無名村人・他モブの AI は変更しない。
- サービスが `frozenVillagers: Map<UUID, Long>`（最終適用単調時刻）を管理。
  - 適用（20Hz 再確認通過後）時、対象が名前付き村人/行商人で未凍結なら `setAI(false)` し記録。
  - 凍結中は `hasAi=false` になるため、`MobHeadbangService.toCandidate` のオーバーロードで「`frozenVillagers` に含まれる個体は `hasAi=true` として候補化」する（既存 static `toCandidate(mob, distSq)` は互換維持）。`invulnerable`/PDC/タグ/種別除外/座り/リード等は従来どおり優先。
  - その tick に一度も適用されなかった凍結個体は解放（`setAI(true)`、記録削除）。対象外（停止・paused・範囲外・チャンク未ロード・所有者 OFF・グループ OFF）でも同じ経路で解放される。
  - `close()`・`reloadConfig` で allow-named-villagers が false になった場合は全凍結を解放する。エンティティが既に無効/未ロードなら記録のみ削除。
  - 凍結は「名前付き村人・行商人」限定。既存の `allow-named-villagers=false` なら凍結も行われない。プレイヤーが NoAI を付けた名前付き村人は凍結管理外のため従来どおり `hasAi=false` で除外。
- 影響: 凍結中の村人・行商人は移動しない（ジュークボックス近くに留まって踊る）。取引 UI は開ける。ヘドバン対象から外れる/停止/プラグイン無効化で AI が復帰する。
- リスク: 解放漏れ（毎 tick 非適用チェック＋`close()` 全解放＋`onDisable` 配線済み）、取引/AI への影響（実機 Step 7・CUT04 で確認）、名前付き村人の相対ゲートは凍結により安定化。

## 4.1 改訂5 補正（パトロール F2 指摘後）
- パトロール F2 の javap 解析で、`setAI(false)`（NoAI）中は `LivingEntity.aiStep()` が `isEffectiveAi()` false のため `serverAiStep()` を呼ばず、`LookControl.tick()` が動かないことが判明（`CraftMob.lookAt` は target 設定のみ）。したがって NoAI 中の `lookAt` は pitch を動かさない。
- 改訂5 では凍結方式（NoAI・`frozenVillagers` 管理・`hasAi` オーバーライド・解放経路）は維持し、凍結個体への頭部適用のみ `mob.setRotation(currentBodyYaw, clampedPitch)` の直接適用へ変更する。NoAI 中は LookControl が動かないため上書きされず、pitch が保持される。体 yaw は現在値のまま、左右 `yawOffsetDeg` は凍結個体では適用しない（pitch のみ）。通常個体は従来どおり `lookAt`。
- 例外安全性（解放個体別 try/catch・適用ループ/close の try/finally）、管理下個体の `hasAI()` 再確認、チャンクアンロード/クラッシュ時の NoAI 残留リスク・Brain 全体停止・行商人デスポーン進行・凍結中のプレイヤー NoAI 上書きを既知リスクとして計画書に明記。
- Step 7 に RCON `NoAI` 確認（ON 中 `1b`・OFF 後 `0b`・再 ON `1b`・無名村人/ブタ不変）を追加。

## 5. 検証計画
- L1: `MobHeadbangFilter`/フィルタテストへの影響なし（`toCandidate` をサービス側でオーバーロード）。必要なら候補生成テスト追加。
- L2: `MobHeadbangService` に凍結管理・`toCandidate` オーバーロード・解放経路・`close/reload` 解放・単体テスト（凍結→hasAi=true 扱い、非適用 tick で解放、close で全解放、allow=false で解放、無名村人は対象外）。
- 実機: ライブ `b165-jukebox-sync` Step 7 で名前付き村人 pitch 振れを確認（2回連続）。実クライアント `jukebox-v2` CUT04 で名前付き村人・クモ等の挙動確認（2回連続）。
- 再パトロール: L2 変更範囲（サービス凍結管理）を独立 1〜2 体で確認、`P0=0/P1=0`。
