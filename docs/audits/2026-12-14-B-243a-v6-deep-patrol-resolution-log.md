
**独立監査の別作業稿。V6凍結原本、提出者のPASS、既存承認欄を変更しない。この稿は合格・着工・運用承認を示さない。**
提出側総点検の記載と50B2119C…は最終2件を解消する前の中間履歴。最終凍結計画の受付はEC1DCB72…であり、本監査の別稿SHAと同一視しない。
# B-243a V6 全行くまなく総点検（46 件）解消ログ

- 実施日: 2026-12-14
- 対象計画書（不変凍結版）: `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md`
- 解消後確定 SHA-256: `50B2119CD60AB2E1DB6408C86AC3ADCC05A7F41DBB93575E76DF0A682D397724`（`302,930` B / `619` 行）
- 入力元: `docs/audits/2026-12-14-B-243a-v6-deep-patrol-findings.md`（`P0=1 / P1=22 / P2=23`＝計 46 件）
- 不変提出規律: 本 SHA-256 に対する `meta/muse-ember-1.1#max` 並列 3 体最終確認パトロールが全 3 領域 `PASS (P0=0 / P1=0 / P2=0)` を達成した後は、計画書本体を **1 バイトも編集せず** 完全同一 SHA-256 で最終監査官へ提出する。

## 解消サマリ

### 担当 1（22 件：`P0=1 / P1=13 / P2=8`）— 全件解消
- **D1-P0-01 (`Q-05`)**: Paper 26.2 `paper-api-26.2.build.87-stable.jar` を `javap` 実測し `LivingEntity#attack(Entity)`（`Player` 継承）の実在を確認。T1 第一衝突 rayTrace 規則（固体ブロック・非適格/保護エンティティ遮蔽で即中止）＋`event.setCancelled(true)`＋再入ガード＋`player.attack(t1)` 最大 1 回委譲（バニラクールダウン/無敵フレーム/攻撃イベント継承）を §3.1 `Q-05` に固定。
- **D1-P1-01 (`config-version: null`)**: 生 SnakeYAML（`LoaderOptions.setAllowDuplicateKeys(false)`）→`YamlConfiguration#loadFromString` の二段厳密パースへ改定（§0, §2.3）。
- **D1-P1-02 (`enchant-bridge` `depend`)**: 実コード `plugin.yml` 準拠で `depend: [FuguCore]` 維持を明記しスタンドアロン退避記述を削除（§1.4）。
- **D1-P1-03 (`LinkageError` 捕捉位置)**: 全呼出点（リスナー本体・`/enchantbridge diag identity`・プラグイン本体）で **呼出側 `try/catch (LinkageError)`** を明記（§1.4, §2.3）。
- **D1-P1-04 (`EnchantLoreListener` 抑止)**: Step ①〜Step ④ 完了/中止の次 tick 末までの `ApplyingWindow` 保持期間、スロット特定（`0..35`/`36..39`/`40`・`onSwap` 実インベントリ・`onItemDamage` twin 非抑止安全側）、`BetterMendingListener#notifyExternalItemMutation(UUID)` 注入シグネチャを固定（§2.1）。
- **D1-P1-05 (`Q-15` 全 74 メソッド＆未変更 2 社直接保護)**: 実測 47(`EntityDamageByEntityEvent`)＋27(`EntityDamageEvent`) へ是正し、`fugu-player-ux`/`fugu-villager-bridge` 直接 PDC 判定・`TraderProtectionListener:26`・`SlotMachineListener:113`・`onDummyDamage:429`・`Lounge:416/423`・LRU `2,048` を明記（§3.1）。
- **D1-P1-06 (`Q-01` Bridge PDC 除外)**: Bridge 管理 4 キーすべてを個体不変指紋から除外し、CD キー `(playerUuid, invSlot, itemImmutableFingerprint)` を固定（§3.1）。
- **D1-P1-07 (`Q-10` `softdepend`＆旗出所)**: `fugu-qol` `softdepend` 17 社（`FuguBags` 含む）完全列挙、`previous_clean_shutdown` は `qol.db runtime_meta` 由来、`count >= after_count` の保守的十分条件根拠を明記（§1.4, §1.6, §3.1）。
- **D1-P1-08 (4 YAML ストア)**: 重複 YAML キー拒否、`PlayerCombatStore` 全分岐（`rarity`/`job`/`mode`/loadout `<=6`/不正 stat 拒否）、失敗時 mutation 入口拒否縮退＆運用者回復手順を明記（§0, §1.4）。
- **D1-P1-09 (`--add-plugin` スペースパス)**: `CommandLineToArgvW` 準拠トークン化・`--add-plugin=` 空値/`--` 終端・抽出パス非存在時は即 `addPluginArgsKnown = false -> UNKNOWN` を明記（§0, §1.6）。
- **D1-P1-10 (`Q-17` ベッド向き＆`deathWorld`)**: `Bed#getFacing()`（`FOOT->HEAD`）＋移動先 `Bed.Part.HEAD`＆同一 `facing` 実行時実確認（不一致スキップ・実機裏付け）、`deathWorld` はいずれかが除外世界なら不適格へ一意化（§3.1）。
- **D1-P1-11 (`Q-13` 猫回避ゴール)**: Paper 26.2 `javap` 実測済み `Bukkit.getMobGoals().removeGoal(cat, VanillaGoal.CAT_AVOID_ENTITY)`（`!cat.isTamed()`、スポーン/チャンクロード時限定）を明記（§3.1）。
- **D1-P1-12 (`Q-09` センサー対)**: 着地先にも同軸 `DAYLIGHT_DETECTOR`＋直上 2 マス安全空間必須、上昇昇順/下降降順スキャンを固定（§3.1）。
- **D1-P1-13 (`queryEntity` 既定返却)**: 全提供者共通契約「ストア正常・ロード済みチャンク時は非対象/非対応型を `PROVEN_UNOWNED`、ストア未ロード/破損または対象チャンク未ロード時のみ `UNKNOWN`」を明記（§1.4）。
- **D1-P2-01〜08**: `fugu-core-api` 既存依存 `fugu-contracts` 明記、`provides` 任意項目化、最新 `main 8f756b6d` 基線更新、`inspectReadOnly` 完全写像表、軽微機能 11 件細部確定、`ExperienceMath` 式＆`additionalFeaturesAllowed` 既定 `true`＆Step ② 中止文言整合、§0 Stage A ワールド解決参照、Jukebox `enable_abort` 時 `port=unavailable` を全件反映。

### 担当 2（13 件：`P0=0 / P1=5 / P2=8`）— 全件解消
- **D2-P1-1 (`Q-12` 記憶 `cell_gen` 状態機械)**: L356 対象を「終端遷移までの捕獲済みセルを含む」へ改定、シール `0`→点 4 自己除去 `1`（`tainted` 不変）→点 5 `tainted==0 && cell_gen==1` 整合→点 6 自己復元 `2`→`RESTORED` 永続化時シール再照合一致で `0, tainted=0` 再初期化を明記（§4.2）。
- **D2-P1-2 (`LOADER_BREAK` 予約先行統一)**: 入口で `APPLYING`＋`LOCKED_PENDING_WORLD_SAVE` 予約 1 TX→応答後再照合→現物除去→`REMOVING_PENDING_WORLD`＋`LIVE_APPLIED` 1 TX へ統一、Stage A `APPLYING` 分岐および `onDisable` 未着手巻戻しへ組込み（§4.1, §4.3, §4.5）。
- **D2-P1-3 (`dragon_payouts.qol_op_id`)**: `qol_op_id TEXT NOT NULL UNIQUE REFERENCES qol_ops(op_id)` 追加、L437 CAS をテーブル毎へ分離、`target_key` 規約固定（§4.4）。
- **D2-P1-4 (`Q-16` 単一精算状態機械)**: `EntityRegainHealthEvent` 先行精算→`total_healing` 加算＆`settledAccountingHp` 前進＋tick 末残差のみ計上で二重計上 0、`Phase.DYING` は一般精算非経由で直行＋`dyingPendingConfirm` で繰延中 tick 末精算抑止＆`settledAccountingHp(0.0)`/`clampedLiveHp(1.0)` 分離（§4.4）。
- **D2-P1-5 (`SUPERSEDED_BY_NEWER_OP` 二相先端優先解決)**: Stage A 第 1 相でチェーン先端を `ORDER BY created_ms ASC, op_id ASC` 先行確定、第 2 相同一 1 TX で旧行全件を `COMMITTED`/`REVIEW_REQUIRED` 終端書込みして占有解放（§4.1）。
- **D2-P2-1〜8**: コマンド失効 `MONITOR, ignoreCancelled=false`＆トークン化＆データパック残余リスク明記、結晶 3 入口イベント表＆`effective_hp_drop` 帰属（10 HP 期待値アサーション）、`Q-22` TTL `20t` 周期＋`qol_ops -> FAILED_ROLLED_BACK`＋`ACTIVATING` 期限起点 `getChunkAtAsync` 直前、`UNPAID_CORE_INACTIVE` vs `PRE_DISPATCH_REJECTED` 一意化、`equipment.offhand`/`Slot=-106` 要実証＆単一計上、`Q-12` シール保留 `200t`/`20t` 周期＆移動させず待機統一、`qol_ops` `world_min_y`/`world_max_y` 刻印、§4.5 clean ゲート復記・`PAUSED_EMPTY ∪ PAUSED_SHUTDOWN` 統一・`player_beds` `ORDER BY bed_gen DESC`・`core_evidence_hash` PID 追加を全件反映。

### 担当 3（11 件：`P0=0 / P1=4 / P2=7`）— 全件解消
- **D3-P1-1 (WFP hard/soft arbitration)**: Default-Deny Block へ `FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT` 必須化、Permit soft 方針、読戻し `flags`/action-right 検証、稼働中 `250ms` 定期再列挙による BFE 再起動検知を追加（§5.2）。
- **D3-P1-2 (①-B ボット参加)**: 例外②を Step 4-4 ①-A/①-B 両試験へ拡張し、①-B 各試行 `690s` 内の Via/退避・復元配分を明記（§5.2）。
- **D3-P1-3 (`server_dir_hash`＆boot 取得源)**: `server_dir_hash` 凍結集合規範定義と起動時構造化ログ `[FUGU-BOOT-IDENTITY]` を §2.3/§4.1/§5.2 へ固定。
- **D3-P1-4 (不変 SHA 提出)**: 冒頭・§7 へ「最終パトロール PASS 後は本体 0 バイト無変更で提出」を明記。
- **D3-P2-1〜7**: 最新 `main 8f756b6d` 行番号（`live-test.ps1:1372-1375`, `stage-prod-26.2.ps1` 3 サイト）＆FuguMap 除外、§6 18 行 vs 16 親 ID 注記、Wave 4 単価表統一（`RCON/jcmd 束 30s`, `2-Bot 短尺 120s`・最悪 `7,905s <= 8,100s` 維持）、`b243a-q22-claim.mjs`＋`.cases.json` サイドカー追加、①-A 決定的ログトリガ＆①-B C# `timeBeginPeriod(1)` 1ms 尾行＋`detect_to_kill_ms <= 50ms`、WFP 固定 GUID/規則名/IPC/Job `CREATE_SUSPENDED` 順/Node `Resolver.prototype`、細部 3 点（`JukeboxConfig.java:229-317`・21:01 例外時系列・14 モジュール内訳）を全件反映。

### 独立再読向け R1 追加対照（試験未実施）
- 親のAPPLYINGが0でも子支給表にDISPATCHINGが残る場合はクリーン停止を立てない。
- Q-22は非LODESTONEと完全に解釈された両所有痕跡の消失のANDを維持。片残り、異型、不明を隔離し回収権を解禁しない。
- 移行はバックアップ衝突、原本同時編集、原子置換後のreload失敗／不明を分離。実効値が確認できない限り追加機能OFF。
- 統合の完了状態、実装基線、独立監査出力のSHAを別票化し、提出V6の凍結SHAや当時の判定を書き換えない。
同梱の中心資料: [B-243A計画書の監査作業稿](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md)