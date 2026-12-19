# B-243a V6 全行くまなく総点検（Ember 1.1-max 並列 3 体）指摘集約

- 実施日: 2026-12-14
- 対象: `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md`（SHA-256: `2276260550E536EB13F56AE6D102C2EEA372D919A01FFD91861A2FC683B55BF6`）＋補助台帳＋最新 `main` 差分（`c024fc8c..8f756b6d`）
- 実施体制: `meta/muse-ember-1.1#max` 並列 3 体（完全読取専用）

---

## 担当 3（§5–§7・横断整合・補助台帳・保留要因・最新 main 差分）

- 判定: **HOLD**（`P0 = 0 / P1 = 4 / P2 = 7`）
- Wave 4 時間積算（L512–L521）: 最悪 `7,905s <= 8,100s`（余裕 195s）／通常 `6,525s` 算術完全一致
- OS 仕様・所有証跡・モジュール数（13+2+35=50+新設1=51）・SPI マトリクス（22/21/0）・JAR 数（14/15/17/16）算術一致

### P1（4 件）
1. **D3-P1-1（L494–L496, L503）**: WFP フィルタの hard/soft arbitration 未固定（`FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT` 要否・Permit hard/soft 方針・読戻し列挙 `flags`/action-right 検証・実行中 BFE 再起動検知の定期列挙を追記）。
2. **D3-P1-2（L491, L535, L559）**: Step 4-4 ①-B の非 OP ボットが `companion-required=true` のままでは参加不能。例外②を Step 4-4 ①-A/①-B 両方へ拡張し、①-B 各試行（最大 3 回）の Via 配備/除去・companion 退避/復元手順と 690s 内訳を明記。
3. **D3-P1-3（L236, L289, L508–L509）**: `server_dir_hash` の規範定義（凍結ファイル集合・パス正規化・並び順・計算時点・変異ファイル除外、または pid+`process_start_ms`+boot 主証明化による任意降格）および親側の `boot_id`/`boot_gen` 取得源（構造化起動ログ行フォーマット固定、または DB `runtime_meta` 直接読取手順）を明記。
4. **D3-P1-4（L4, L15 / 手続）**: V6 RECHECK 保留①（R4 対象版 `6EA4FF23...` 原本不存在）の解消として、本全行再パトロール全件解消後の最終確定版を **1 バイトも編集しない完全同一 SHA-256** で再提出。

### P2（7 件）
1. **D3-P2-1（L3, L17, L486, L491）**: 最新 `main`（`8f756b6d`）前進によるドリフト反映（`live-test.ps1` 退避行 `1155-1158` -> `1372-1375`、`stage-prod-26.2.ps1` 3 サイト現行行番号、シード在庫から FuguMap 明示除外、基線表記更新）。
2. **D3-P2-2（L580–L603）**: §6 トレース表の行数（18 行・P1 15 行）と表題「全 16 件・P1×13」の表記整合（R7 の 3 分割表示を明記または親 ID 列追加）。
3. **D3-P2-3（L513–L519）**: Wave 4 予算の単価ラベル統一（「2-Bot 操作 120s」「RCON/jcmd 束 30s」追加、Step 4-1 `8s×3=24s` vs `30s`・Step 4-3 裸の `30`・Q-22 継続検証 120s の導出根拠を明記）。
4. **D3-P2-4（L518, L530, L565, L571）**: Q-22 再起動後 claim の実行手段（`b243a-qol.mjs` の claim-only 再実行または専用シナリオ追加）固定と `03-live-q22-restart-claim.json.cases.json` サイドカー＋台帳ケース ID 追加。
5. **D3-P2-5（L534–L535）**: Step 4-4 ①-A の決定的トリガ（例: `Q-10 HOLDING_UNPERSISTED` 診断観測 kill）＆再試行方針、および ①-B の watcher スレッド実装（PowerShell `Sleep` 15.6ms 粒度回避・素回し/1ms 尾行・オフセット基準）と `detect_to_kill_ms` 受入条件を明記。
6. **D3-P2-6（L493–L499, L495）**: OS 境界の実装固定（WFP GUID/ActiveStore 規則名/停止 IPC/`FWP_E_ALREADY_EXISTS` 冪等性、Job Object `CREATE_SUSPENDED -> Assign -> Resume`＋`QueryInformationJobObject` 読戻し証明、Node `dns.Resolver.prototype` 対象化または WFP 遮断明記）。
7. **D3-P2-7（L523, L24 vs L609, L463/L610）**: 細部不整合 3 点（`JukeboxConfig.java:283-317` -> `229-317`、L609 の 21:01 `fugu-coord status` 例外時系列整理、「Wave 0 全 14 モジュール = 変更 13 + 新設予定 1」の初出定義）。

---

## 担当 2（L271–L465：§3.2・§4.1〜§4.5）

- 判定: **HOLD**（`P0 = 0 / P1 = 5 / P2 = 8`）

### P1（5 件）
1. **D2-P1-1（L354, L356, L361, L365, L367–370, L452）**: `Q-12` 記憶 `cell_gen` の状態機械が充足不能（未変更=0・外部変更で `cell_gen++ & tainted=1` のため `tainted==0 && cell_gen==1` が原理的に満たせない＋L356「未爆破セル」限定との矛盾）。シール `0` -> 自己除去 `1`（`tainted` 不変）-> 自己復元 `2` -> RESTORED 永続化で再初期化（または未爆破プール復帰＋シール再照合）、L356 対象を「終端遷移までの捕獲済みセルを含む」へ改定。
2. **D2-P1-2（L382, L396, L454）**: `LOADER_BREAK` が予約先行でなく現物除去先行になっており、ライター滞留中の強制停止で `qol_ops`/`pending_loader_returns` 未記録のまま現物喪失し得る。入口で `qol_ops('LOADER_BREAK','APPLYING')`＋`pending_loader_returns(LOCKED_PENDING_WORLD_SAVE)`＋排他ロックを 1 TX 予約 -> 応答後メイン再照合 -> 現物除去 -> 1 TX `REMOVING_PENDING_WORLD`＋`LIVE_APPLIED` へ統一（クリーン停止時未着手巻戻し対象へ組込み）。
3. **D2-P1-3（L406, L427, L434, L437, L440, L309）**: `dragon_payouts` と `qol_ops` の結合キーが DDL に欠落。`dragon_payouts` へ `qol_op_id TEXT NOT NULL UNIQUE REFERENCES qol_ops(op_id)` を追加（DISPATCHING 1 TX 親->子挿入）、L437 の CAS をテーブル毎に分離、`DRAGON_FINALIZE` の `target_key=<encounter_id>` 規約を規範化。
4. **D2-P1-4（L411–L414）**: `total_healing` の二重計上（回復イベント `amount` と tick 末 HP 増加の重複）および `EnderDragonChangePhaseEvent` での一般精算先行による `pendingHit` 消費・繰延中 `lastSettledTotal` 未定義。単一精算状態機械を定義（回復時は保留ダメ精算後に `amount` 加算＆`lastSettledTotal` 前進、tick 末は残差増加のみ回復計上；`PhaseChange` は一般精算経由せず `DYING` 直行、`dyingPhaseEntered` で繰延中 tick 末精算抑止＆帰属会計 0.0 / 実 HP 1.0 を分離管理）。
5. **D2-P1-5（L294, L298, L303–L313, L333, L449, L451）**: `SUPERSEDED_BY_NEWER_OP` チェーンの Stage A 解決順序（`created_ms ASC` だと旧行が先端より先に評価）と終端書込み欠落。Stage A に二相処理（第 1 相：チェーン先端優先で確定、第 2 相：同一 1 TX で旧行全件を `COMMITTED` へ倒すまたは `SUPERSEDED_BY_NEWER_OP` を TERMINAL 集合へ明記して占有索引解放）を追加。

### P2（8 件）
1. **D2-P2-1（L361）**: 全ワールド・コマンド失効を `MONITOR, ignoreCancelled=false`＋トークン化規則（先頭 `/`・名前空間除去・第 1 トークン完全一致・`//` 含む）固定、データパック関数等の観測不能系は残余リスク明記＆点 1/3/5 `BlockData` 完全照合を一次防御と位置付け。
2. **D2-P2-2（L408–L410）**: 結晶破壊の入口イベント表（致死ダメ `MONITOR`＋死亡突合＋`EntityRemoveEvent` 捕捉）を固定し、帰属額は結晶遡及の精算済み `effective_hp_drop`、10 HP は Step 4-3 期待値アサーション（Gate 3 確定・差替え可）と位置付け。
3. **D2-P2-3（L384, L387–L389, L310）**: `Q-22` TTL 解放の 1 TX へ `qol_ops -> FAILED_ROLLED_BACK (両 state=NOT_APPLICABLE)` と判定周期を追加、ACTIVATING 期限起点を `getChunkAtAsync` 呼出し直前へ修正。
4. **D2-P2-4（L426, L435, L453）**: `UNPAID_CORE_INACTIVE`（送信前チェック不通過・当該起動内再送なし明記）と `PRE_DISPATCH_REJECTED`（送信後明確な事前拒否のみ）を一意化。
5. **D2-P2-5（L340, L256, L449）**: `equipment.offhand` と `Slot=-106` 両立扱いを実 26.2 フィクスチャ確定まで「要実証」と明記し、二重計上しない単一計上規則へ寄せる。
6. **D2-P2-6（L360, L258, L369）**: `Q-12` シール保留スキャンに期限（N tick）・再確認タスク周期・`isNewChunk=false` 隣接時即時破棄を明記、「退避」を「移動させず衝突解消を待つ」へ統一。
7. **D2-P2-7（L297②）**: Stage A 検証器へ渡すワールド高さ範囲（`minY..maxY-1`）の正本（操作記録時に `qol_ops` へ `world_min_y`/`world_max_y` 刻印、または `level.dat` 導出手順）を固定。
8. **D2-P2-8（L276, L307/L452, L315/L319/L386, L439）**: 軽微不整合 4 点（①L452 Q-12 へ `previous_clean_shutdown==1` ゲート復記、②再開キュー投入対象を `PAUSED_EMPTY ∪ PAUSED_SHUTDOWN`＋初回ログイン遷移へ統一、③`player_beds` 並び順を単調 `bed_gen` 基準＆行別意味定義、④`core_evidence_hash` へ `current_jvm_pid`/`dispatch_jvm_pid` を追加）。

---

## 担当 1（L1–L270：冒頭・§0〜§3.1・4 ストア・SPI 3 契約・main 差分）

- 判定: **HOLD**（`P0 = 1 / P1 = 13 / P2 = 8`）

### P0（1 件）
1. **D1-P0-01（L251 / Q-05）**: 一次攻撃「委譲」機構が未定義（`Player#attack` の有無・攻撃量算出・クールダウン/無敵フレーム・複数候補時 T1 選択規則と遮蔽扱い）。`HumanEntity#attack` 等 Paper 26.2 実 API を `javap` 実測のうえ完全固定。

### P1（13 件）
1. **D1-P1-01（L46, L227–231）**: `config-version: null` は Bukkit `YamlConfiguration.loadFromString` が除去するため検出不能。生 SnakeYAML (`Yaml().load()`) でキー存在・null・重複キーを判定する二段パースへ変更。
2. **D1-P1-02（L118 vs plugin.yml）**: `fugu-enchant-bridge` は実コード `depend: [FuguCore]`（softdepend でない）。`depend: [FuguCore]` 維持を明記してスタンドアロン退避記述を削除。
3. **D1-P1-03（L118–128, L236）**: `LinkageError` 隔離の捕捉位置（アダプター内部ではなく**呼出側**の既存リスナー本体および `/enchantbridge diag identity` で捕捉）を契約として明記。
4. **D1-P1-04（L188）**: `EnchantLoreListener` 抑止の保持期間（Step 4 確定〜翌 tick 遅延タスク完了まで）・スロット特定アルゴリズム（twin/切断/`onSwap` クローン/`refreshPlayer` 3 重ループ）・`playerMutationSeq++` 通知シグネチャを明記。
5. **D1-P1-05（L261 / Q-15）**: 「全 18 件」棚卸しを実測 47(`EntityDamageByEntityEvent`)＋27(`EntityDamageEvent`) 全件へ是正し、未変更 2 社（ペット/商人/信頼キツネ）の直接 PDC 判定を Q-05 と同列に明記。
6. **D1-P1-06（L247 / Q-01）**: 個体不変指紋から Bridge 管理 PDC（`unbreaking_base_max`/`binding_deaths_left`/`infinity_uses_used`）も除外し、CD「同一装備」キーを明記。
7. **D1-P1-07（L256, L164 / Q-10）**: `fugu-qol` の `softdepend` 完全列挙（`FuguCore`/`FuguBags` 等）と、`previous_clean_shutdown==1` の所属 DB（QoL SQLite `runtime_meta`）および `count >= after_count` の根拠を明記。
8. **D1-P1-08（L113, L123, L129）**: 4 YAML ストアの実ロード全分岐（`rarity`/`job`/`mode`/`job-loadouts` 6 件/不正 stat キー/重複 YAML キー）対応表、およびロード失敗時の mutation 入口統制（`put`/`tryUnlock`/`getOrCreate` 拒否または書込抑止）＋運用者回復手順を明記。
9. **D1-P1-09（L50, L148）**: スペース入り `--add-plugin` パス（例: `26.2 - コピー`）での `sun.java.command` 分断対策（抽出値非存在時は `addPluginArgsKnown=false -> UNKNOWN`、`CommandLineToArgvW` 準拠トークン化、`--add-plugin=` 空値/`--` 終端規則）。
10. **D1-P1-10（L263 / Q-17）**: ベッド HEAD 正規化の向き（`PlayerSetSpawnEvent#getLocation` のパート・`Bed.Facing` 方向）を Paper 26.2 実装根拠で確定、`deathWorld` 除外判定を「いずれかが除外なら不適格」と一意化。
11. **D1-P1-11（L259 / Q-13）**: 猫の回避ゴール抑制の Paper 26.2 実 API（`Bukkit.getMobGoals()` 等）を `javap` 実測のうえ明記（実現不能なら代替/削除）。
12. **D1-P1-12（L255 / Q-09）**: エレベーター着地先にも日照センサー対と安全空間を必須化し、同軸スキャン順を明記。
13. **D1-P1-13（L117, L251, L257）**: `queryEntity` の既定返却契約（「ストア正常時は非対象を `PROVEN_UNOWNED`、ストア未ロード/チャンク未ロード時のみ `UNKNOWN`」）を全提供者へ統一適用明記。

### P2（8 件）
1. **D1-P2-01（L48, L111）**: `fugu-core-api` は `api(project(":fugu-contracts"))` を持つため「ゼロ外部依存」を「新設 SPI クラス自体の純 Java・Bukkit 非依存制約（`build.gradle.kts` 変更なし）」へ訂正。
2. **D1-P2-02（L50, L117, L148）**: `provides:` は全モジュール 0 件のため、存在しない前提の突合規則を削除または任意項目（存在時のみ参照）へ整理。
3. **D1-P2-03（L3, L17）**: 基線表記を最新 `main 8f756b6d` へ更新（50 モジュール・Q-15/Q-17 件数無影響を確認済み）。
4. **D1-P2-04（L179）**: `inspectReadOnly` の境界式（`projectedDamage`/`damageAfterResize`・非 Damageable・`base<=0`・`!hasMaxDamage` 時 `rawMaxDamage`）を `UnbreakingDurability.apply` L41–79 写像表として明記。
5. **D1-P2-05（L247–269）**: 軽微機能 11 件（Q-02/04/06/07/08/14/15/18/19/20/23）の細部ルールを各行へ一行ずつ確定。
6. **D1-P2-06（L180, L194, L207）**: E-01 Step 2 中止時の「取消済み」整合、`ExperienceMath` 式、`additionalFeaturesAllowed` 既定値と `EnchantBridgeConfig` 伝播経路を明記。
7. **D1-P2-07（L56–57）**: §0 に Stage A ワールドフォルダ列挙アルゴリズム（§4.1 参照）を明記。
8. **D1-P2-08（L126）**: Jukebox `enable_abort` 時の `port` 欠落表記（`port=unavailable`）を明記。

---

## 全 3 体合算サマリ

- **合計: 46 件（`P0 = 1 / P1 = 22 / P2 = 23`）**
  - 担当 1: `P0=1 / P1=13 / P2=8`
  - 担当 2: `P0=0 / P1=5 / P2=8`
  - 担当 3: `P0=0 / P1=4 / P2=7`

