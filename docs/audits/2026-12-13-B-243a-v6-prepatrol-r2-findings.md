# B-243a V6 事前パトロール Round 2 指摘保全ログ（Ember 1.1-max 並列 3 体）

- 作成日時: 2026-12-13
- 対象文書: `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md`（SHA-256: `4CE5BA94EFDD62E1D95A43440C44A531E13C7B8A3A79124FAC900D12DE16705A`）
- パトロール体制: `meta/muse-ember-1.1#max` 並列 3 体（完全読取専用）

---

## Ember R2 Patrol 2（担当: `R06` / `R07a` / `R07b` / `R7c` / `R08`）

- **総合判定**: `HOLD`（`P0 = 0 / P1 = 7 / P2 = 10`）
- R1 の P0×3（STARTUP デッドロック、稼働中 `.mca` 直読、Q-12 の 6 面自己衝突）は構造的に解消済み。

### P1（7 件）

1. **R2-2-P1-1 [R08/(b)] 保存点 2 の解禁述語が OR で、ブロック残存を取りこぼす（L312, L390）**
   - 「`minecraft:lodestone` でない、または `loader_id` PDC 不在」では、lodestone 残存＋PDC 欠落でも `REMOVED`＋`PENDING_CLAIM` 解禁となり二重化。
   - 修正案: **AND 化**（対象座標が lodestone でない **かつ** チャンク PDC に `loader_id` 不在）。lodestone 残存は無条件 `REVIEW_REQUIRED`。
2. **R2-2-P1-2 [R08/(b)] `loader_id` PDC の担体が未固定で、Stage A 検証が実装依存（L297, L310, L382, L389–390）**
   - L382「チャンク/ブロック PDC」と曖昧。`RegionBlockVerifier` は `ChunkBukkitValues` とエンティティ `BukkitValues` のみで TileState 復号なし。
   - 修正案: `loader_id` は**チャンク PDC キー `fuguqol:loader_id`（STRING、複数基あり得るなら座標キー付き `fuguqol:loader_<x>_<y>_<z>` または単一マップ/複合設計を厳密固定）**へ一本化し、設置・撤去・活性化再確認・Stage A の全箇所で同一担体を明記（※1 チャンク複数基有無も確認して矛盾なきキー体系へ固定）。
3. **R2-2-P1-3 [R07a/(a)] Stage A `.mca` 復号仕様の残穴と検証フィクスチャ欠落（L297, §5.3）**
   - (i) バニラ/Moonrise が全 AIR セクションを省略した場合（セクション不在＝全 AIR か破損か）が未定義。
   - (ii) 圧縮 `4=LZ4` のフレーム仕様（非圧縮長プレフィックス有無を含む raw/LZ4Java 形式）が未記載。
   - (iii) NBT `xPos/zPos` とファイル名座標の一致検証なし。
   - (iv) §5.3 に LZ4 / 外部 `.mcc` / 単一パレットチャンクの Stage A フィクスチャ単体ケースがない。
   - 修正案: 欠損セクション扱い・LZ4 フレーム（Minecraft 26.2/Anvil 実仕様確認）・座標一致検証を明記し、§5.3 に 3 フィクスチャ追加。
4. **R2-2-P1-4 [R06/(c)] Q-12 シールの土台 `ChunkPopulateEvent` の発火・スレッドが Paper 26.2 で未検証（L358）**
   - repo 内使用実績 0 件。一次トリガを `ChunkLoadEvent(isNewChunk)` に昇格し Populate は補助化、両ハンドラに `Bukkit.isPrimaryThread()` アサーション＋発火観測カウンタ（diag metrics）を追加、§5.3 Q-12 に発火回数 > 0 を前提ケースとして明記。
5. **R2-2-P1-5 [R08/(b)] `actual == active + activating` 等式が過渡区間で自己矛盾し、「復帰 4 チャンク/tick」が設計に未写像（L66, L104–106, L379–385）**
   - `ACTIVATING` 1 TX 書込後〜チケット発行前（非同期先ロード中）は `actual=0 < activating=1` で常時違反。
   - 修正案: `pending_async` を分離し等式は「チケット保持中の `ACTIVATING` のみ数える」形へ再定義（合否は `<= 24` と `peak_active > 0` に限定）。さらに `ACTIVATING` 投入を 4 チャンク/tick 制限キューとして §4.3 へ明記。
6. **R2-2-P1-6 [R08/(b)] ローダーの設置・給油・撤去の入口イベントが未定義（L268, L376–391）**
   - 保護キャンセルのみ定義され、設置（`BlockPlaceEvent` か `PlayerInteractEvent` か、優先度・取消可否）、給油入口イベント、撤去入口（`BlockBreakEvent` 優先度と保護順序）、`RESERVED` 生成/消費時点が未定義。
   - 修正案: §4.3 に「入口イベント表」を新設し全入口のイベント・優先度・取消有無・`RESERVED` 生成/消費時点を固定。
7. **R2-2-P1-7 [R06/(c)] 捕獲予約の期限切れ再予約競合と、点 3 不合格時の終端未定義（L354, L363, L365）**
   - `CaptureReservation(expireTick = +100)` が DB 滞留 >100t で期限切れ→二重捕獲可能（`creeper_restore_cells` に部分 UNIQUE なし）。パス 1 の ①②不一致時の中止結果が未定義。
   - 修正案: `APPLYING` に裏付けられた予約は期限切れ対象から除外、部分 UNIQUE `UNIQUE(world_uuid,x,y,z) WHERE status IN ('RESERVED','SELF_REMOVED','RESTORING')` 追加、パス 1 不合格は全セル `SKIPPED_CONFLICT`＋予約解放＋op `FAILED_ROLLED_BACK` を明記。

### P2（10 件）

1. **R2-2-P2-1 [R07b/(e)] `onDisable` の残時間負値ガード＆Step 5 期限超過（L323, L328）**
   - 全残時間取得を `Math.max(0L, ...)` 統一し、Step 5 予算も単一 5 秒期限内から配分。
2. **R2-2-P2-2 [R07b/(e)] `.dat` 解決記述矛盾（§0 L61 vs §4.1 L338）＆`BukkitValues` 必須化の op 区分未定義**
   - §0 L61 を実コード `PlayerdataPaths.java:32-36`（`players/` 存在時は legacy 無視）へ統一。stamp 対象 op／非対象 op ごとの `BukkitValues` 必須・任意を §4.5 表で固定。
3. **R2-2-P2-3 [R7c/(d)] アレイ直接回収の決定述語が曖昧（`getEntity==null` のアンロード混同）（L256）**
   - `ALLAY` 確定は `EntityRemoveEvent(cause=PLUGIN かつ track PDC 一致)` **かつ** オーナー `.dat` のコンクリート増加量 == delta の両立時のみ。`getEntity==null` 単独は保留/REVIEW。
4. **R2-2-P2-4 [R7c/(d)] `HOLDING` の再起動後フラグ再適用手順と投げ込み着地検出トリガ未定義（L256, L318–319）**
   - `EntitiesLoadEvent` 時の hold/track PDC アイテム走査＆ランタイムフラグ再適用を明記。投げ込み着地判定（毎 tick 走査の範囲・対象・周期）を固定。
5. **R2-2-P2-5 [R06/(c)] 「自然 24 素材」未列挙（L358, L368）**
   - 24 素材の完全リストと重力・流体・TileEntity 除外根拠を §4.2 へ列挙固定。
6. **R2-2-P2-6 [R06/(c)] コマンド失効の検出範囲未固定（L359）**
   - `/trigger`・コマンドブロック実行イベント・`minecraft:` 名前空間正規化を明記。
7. **R2-2-P2-7 [R06/(c)] シール撮影の 4ms 予算に増分打切りがない（L358）**
   - 一定セル数（例: 64 セル）ごとの `System.nanoTime()` チェックによる途中打切りを明記。
8. **R2-2-P2-8 [R07a/(a)] Stage A マトリクスの未分岐ステータス既定規則と op 単位例外継続・処理順（L295–313）**
   - 未分岐はデフォルト `REVIEW_REQUIRED`、処理順は古い op（`created_at_ms ASC, op_id ASC`）優先、op 単位 `try/catch` で隔離継続（`onEnable` 全体停止させない）を明記。
9. **R2-2-P2-9 [R7c/(d)(e)] `BAG` チャネルの確定証拠が QoL `previous_clean_shutdown` 代理のみ（L256, L304）**
   - `BagStore.java:148-154` は書込例外を握り潰す。Stage B で `BagQueryService` 等から袋内実在を照合、または `bags.yml` 実在・内容/更新時刻照合を確定条件に追加。
10. **R2-2-P2-10 [R08/(b)] `claim` 時の残燃料扱い・通知文言と 30 秒チェックポイント CAS 競合時の直列化（L377, L386, L389–391）**
    - `claim` 付与物（裸のチャンクローダー 1 個、残燃料は撤去時消滅する旨の事前/撤去時通知文言）と、30 秒チェックポイント応答前の当該ローダー CAS 直列化を明記。

---

## Ember R2 Patrol 1（担当: `N1` / `新N3` / `R3` / `R4` / `R5` / `P2-3`）

- **総合判定**: `HOLD`（`P0 = 0 / P1 = 2 / P2 = 7`）
- Round 1 該当 14 件中 12 件解消・2 件未解消。

### P1（2 件）

1. **R2-1-P1-1 [R3] `DeployedPluginInventory` が仕様どおりに実働しない（L50, L117, L148）**
   - `fugu-core-api` は `fugu-contracts` のみ依存で SnakeYAML 非依存、かつ Bukkit `YamlConfiguration` は純 Java 違反。§1.4#1 に `build.gradle.kts` / `libs.versions.toml` 変更なし。
   - さらに JVM 起動引数 `RuntimeMXBean.getInputArguments()` は `-jar` 後のアプリ引数（`--add-plugin` / `-P`）を返さない。
   - 修正案: SnakeYAML 依存追加（または厳密サブセット YAML 文法仕様化＋範囲外は `unreadableJars` 扱い）と、`--add-plugin`/`-P` の取得経路（`sun.java.command` トークン化＋`ProcessHandle.current().info().arguments()` 併用、取得不能時は `NOT_INSTALLED` 禁止→`UNKNOWN` へ倒す）を固定。
2. **R2-1-P1-2 [R4] `Q-05` 走査半径 8.0m/16.0m 固定が実コード設定可変と乖離（L117, L251②(b)）**
   - `EnchantBridgeConfig.java:105-106,121-122` は `sweeping-edge-radius-at-max` / `piercing-meters-at-max` に上限なし。
   - 修正案: `MeleeDerivedReach` へ bridge 計算済の実作用半径（`sweepingRadiusMeters` / `piercingMeters`）を追加して `Q-05` で動的参照させる（さらに §5.3 へ設定拡張ケース追加）。

### P2（7 件）

1. **R2-1-P2-1 [N1] `refreshDisplayOnly` の推移的副作用＆`hasManagedBridgeDisplay` 基準未定義（L44, L118, L179-186）**
   - `EnchantStatLore.java:530-531` の `buildAlwaysOn` が `BindingDeaths.ensureInitialized/remaining` を呼ぶ。§1.4#2 に `EnchantStatLore.java` 許可なし。
   - 修正案: `EnchantStatLore.java` を許可ファイルへ追加し純読取 variant を明記、推移的呼出禁止を明記、`hasManagedBridgeDisplay = (stat_lore_sig 非空 || Bridge Lore 有)` を固定。
2. **R2-1-P2-2 [N1] `EnchantLoreListener` 抑止の時点・slot 特定（L188）**
   - `onItemDamage` はミラー取得で slot 情報なし、`refreshPlayer` は全スロット走査。スケジュール時判定では `APPLYING` 開始前を素通りし得る。
   - 修正案: 実行時再判定、指紋一致 slot のみ抑止、index→`invSlot` 写像を明記。
3. **R2-1-P2-3 [N1] L178「`EnchantBridgeContract` 専用 PDC 品」のキー集合未定義**
   - 広く読むと `unbreaking_base_max` 保持済み品まで除外され §0 軸②が死ぬ。
   - 修正案: 除外対象を具体的メソッド/キー集合で特定し、`unbreaking_base_max` / `stat_lore_sig` は除外対象外と明記。
4. **R2-1-P2-4 [R5] `Q-17` の着地足セル・`setRespawnLocation` 引数・「既定スポーン世界」判定式未定義（L263(3)(6)）**
   - 修正案: 保存座標を HEAD セル、足セル基準・`setRespawnLocation` 引数・既定スポーン世界判定式を厳密固定。
5. **R2-1-P2-5 [R5] `Q-17` 条件 (5)(6) の省略（非除外・`isBedWorks=false`・world null 扱い、`planStrip` 引数省略）**
   - 修正案: 確定条件はすべてスキップ、未ロード/`UNKNOWN` のみ打切りと列挙統一し、`captureSlots(player, "__none__", false)`＋`mailbox = null` を完全明記。
6. **R2-1-P2-6 [R3] 4 ストアのレガシー省略可能キー境界・volatile 不変マップの実行時 mutation 手段・Placed `amount>1` 正規化未固定**
   - 修正案: 4 ストアごとの省略可能キー表、読込後スナップショットと同期 mutate 可能マップへの切替、`amount>1` 正規化扱いを明記。
7. **R2-1-P2-7 [R3] `fugu-enchant-bridge` `LinkageError` 隔離で listener 本体・静的初期化子への `dev.fugu.api.qol.*` 非露出文言が欠落（L118, L192-195）**
   - 修正案: §1.4#2 へ FuguQoL 側と同文の非露出分離文言と遅延アダプター内クローズを転記。

---

## Ember R2 Patrol 3（担当: `R09`〜`R13` / `P2-1` / `P2-2`）

- **総合判定**: `HOLD`（`P0 = 0 / P1 = 1 / P2 = 4`）
- Wave 4 積算（`7,905s <= 8,100s`）・`ControlPlaneService` 実在・`F-OFF` 診断・非動的 WFP・基線照合はすべて整合確認済み。

### P1（1 件）

1. **R2-3-P1-1 [R09] 幻プレイヤー UUID 最小が Java `UUID.compareTo` 自然順序では成立しない（L411）**
   - `UUID.compareTo` は MSB 符号付き比較のため先頭 hex `8`-`f` の UUID が `00000000-...` より小になる。
   - 修正案: タイブレークを**「UUID 正規文字列（小文字ハイフン付き 36 文字）の辞書順昇順（`a.toString().compareTo(b.toString())`）」**へ全箇所統一固定し、幻プレイヤー UUID `00000000-0000-0000-0000-000000000000` が数学的最小であることを保証。負 MSB UUID 参加者を含む境界単体テストを追加。

### P2（4 件）

1. **R2-3-P2-1 [R11] `F-ON` 双方一致照合における `boot_id` 期待値スキーマ未定義（L501-502, L200, L236, L289-293, L520）**
   - QoL と Enchant は別 `boot_id`/`boot_gen` を持つ。
   - 修正案: `expected-ownership.json` スキーマを `{common:{pid,process_start_ms,server_dir_hash}, enchant:{boot_id,boot_gen}, qol:{boot_id,boot_gen}}` へ固定し、各コマンドは自コマンドの `boot_id`/`boot_gen`、共通項目は双方一致へ改字（相互 `boot_gen` 一致は要求しない）。
2. **R2-3-P2-2 [R10] 非同期応答の例外完了分岐未定義（`thenAcceptAsync` のみ）（L422, L428）**
   - `CurrencyCore.java:121-128,264-279` は `RuntimeException`/`CompletionException` で例外完了させ得る。
   - 修正案: `whenCompleteAsync(..., qolAsyncVerifierExecutor)` へ改訂し、例外時は厳密 CAS で `DISPATCHING -> UNKNOWN_NEEDS_REVIEW`＋`qol_ops = REVIEW_REQUIRED` 隔離＋例外記録（再送 0）。統合テストへ例外完了ケース追加。
3. **R2-3-P2-3 [基線/§7] Gate 1 注記の「21:01 純読取観測」表現が受領事実と矛盾（L602）**
   - 修正案: 「21:01 に `fugu-coord status` を実行済み（清掃書換の有無は不明。以後 V6 策定中は状態書換系コマンド未実行）」へ訂正。
4. **R2-3-P2-4 [R12/R13] Java 側プローブ発火手段とログ監視検知手段・遅延予算未固定（L497, L503, L528, L132, L479）**
   - 修正案: runDir へ一時生成する単一ソース Java プローブ（`isolated-java.exe` 同一 AppId/Job 条件で起動、本番プラグイン非混入）を §5.2 へ固定。①-B ログ監視は `FileSystemWatcher` または `<= 10ms` 尾行＋検知→強制停止遅延実測の証拠化を明記。
