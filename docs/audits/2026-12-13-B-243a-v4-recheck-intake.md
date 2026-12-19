# B-243a V4 再監査 受領＆実コード全数照合メモ（V5 改訂根拠）

- **作成日**: 2026-12-13
- **受領レポート**: `C:\Users\12100f\Desktop\監査\B-243A-ENCHANT-AND-QOL-REBUILD-V4-RECHECK.md`（Astra 6.3 xhigh 指揮官 1＋傭兵 5・判定: **設計差戻し・着工保留 `P0=0 / P1=14 / P2=2`**）
- **前回 V3 15 件の判定受領**: 解消 2（R1, 旧 P2-2）、部分 13（R2〜R13, 旧 P2-1）、未対応 0 → 新規 P1×2（新N1 無変更境界、新N2 利用者向け仕様差分）＋残 P1×12＝P1 合計 14、P2×2（P2-1 対扉上下、P2-2 Gate 境界）
- **基準版同期**: V4 提出時 `33f3a5ea` → 最新 `main` **`ffb5b8eee164415096b64268eb65612ddf36e140`**（`B-246` 料理 AI 3D 統合済み・`settings.gradle.kts` 既存 50 モジュール・`clean=true`）へ fast-forward 同期済み（実装未着手）。
- **実装係モデル確認**: 最新 `AGENTS.md`（`4aac0060`）およびユーザー再指示により **`opencode/muse-ember-1.1-free#max`**（Muse Ember 1.1 / max）へ統一済み。
- **ユーザー明示確認回答（2026-12-13 19:52 JST `question` ツール）**:
  1. `Q-08 KnockOnDoor`: **旧案＋CD 500ms**（非スニーク・非斧でドア/トラップドア左クリック→素材別 SE＋少量粒子、CD 500ms）
  2. `Q-10 ConcreteMixer`: **右クリック＋投げ込み両対応（単一排他・最大 64 個/水位 1）＋右クリ満杯時は足元ドロップ**
  3. `Q-11 InvisibleFrames`: **旧案（スニーク＋通常ハサミ右クリ［成立時耐久 1 消費＋SE］＋QoL 隠蔽額縁の中身取出し時自動可視復帰 既定 ON）**
  4. R13 性能受入基準: **V5 細分化 5 指標案で確定**（TPS `>=19.5`, QoL 単体 tick 増平均 `<=1.5ms`/p95 `<=4.0ms`, DB 待機 `<=64`, 単一 TX 書込 p95 `<=25ms`/max `<=100ms`, 実チケット `<=24`［漏れ 0］, ヒープ増 `<=64 MiB`）
  5. R12 外部送信遮断方式: **隔離専用 JDK コピー＋Windows Firewall Outbound 全遮断（事前 UAC 承認・ループバック許可例外・終了時削除・起動前負例実証）で確定**

---

## 1. 全 16 所見の実コード照合結果と V5 解消方針

| ID | 実コード照合根拠（ファイル・行番号・実測値） | V5 解消内容 |
|---|---|---|
| **新N1** | `UnbreakingDurability.java:41-79`（`apply` が ItemMeta/PDC を変異）, `EnchantTrueLevels.java:59-83`（`markGachaPrize` 非 BYTE 上書き）, `AnvilEnchantListener.java:50-81,221-237`, `GachaPrizeAnvilListener.java:16-36`, `EnchantConfigMigration.java:10-21`, `fugu-enchant-bridge/plugin.yml` | `E-01` 計算前全正値ガード（`r<=0` 除算前停止含む）・未来版 `>4` 安全無効化・権限 `fugu.enchant.bettermending` 定義・`UnbreakingDurability.inspectReadOnly` 純照会新設。`E-02` 無適用時は既存 `evaluateVanillaCap` 復帰とし、既存正規化経路と追加機能無変更保証を厳格区別 |
| **新N2** | V1/V3 計画書 vs V4 計画書 L170,172,173 の勝手変更箇所を確認、ユーザー `question` ツール回答（19:52 JST） | §1.3 (a) へ旧案/V4 案/理由/明示採否対比表を記載し、§3.1・§4.5・§5.3・補助台帳をすべて確定仕様へ完全同期 |
| **R2** | `PotionSpecialEffects.java:386-444`（`DASH_WIND` が発動・壁中止・CD 通知いずれもイベント非取消）, `StationListener.java:86-140`, `AlchemyCauldronListener.java`, `TridentEnchantBridgeListener.java:217-252`, `BlockArmorEquipListener.java:153-190`, `ForgeAnvilListener.java:59-97` | `fugu-core-api` へ `InteractInputClaimService` 新設し `HIGH` リスナーが同一 `(player,tick,hand,action,target)` の消費履歴を記録、`HIGHEST` の `E-01` は消費履歴＋同 tick 変更＋切断＋補助 SPI で排除 |
| **R3** | `AlchemyCauldronManager.java:122,761-796`（`pots` private、`describeNearby` は 7m 最寄り 1 件のみ）, `AlchemyCauldronStore.java:129-132`（`catch(Exception)` で空継続）, `CauldronCookingManager.java:91,178-198`（`pots` private、`computeIfAbsent` あり）, 既存許可ファイル全 51 パス実在検証（`Missing: 0`） | `AlchemyCauldronManager`/`CauldronCookingManager` 等を §1.4 へ全数追記し副作用なし純読取入口を明記。SPI 6 層分離検証（同一 ClassLoader＋CodeSource＋RegisteredServiceProvider・登録世代追従・`loadGeneration > 0`・読取不能外部 API は必ず `UNKNOWN`） |
| **R4** | `CombatEnchantListener.java:133-208`（`splashSweep` 保護除外なし）, `PiercingReachListener.java:132-189`（`onMeleePierce` 保護除外なし）, 全 50 モジュール `EntityDamage*` の `LOWEST`/`LOW`/`ignoreCancelled=false` 全 14 件走査結果（`ForgeAnvil:216`, `PetRpg:1828/1933`, `Potion:98/193`, `Raid*:490/498/1020/1272/1279/1591`, `TrainingDummy:400`, `Lounge:243/250`, `MarketBoard:1154/1169`, `AlchemyCauldron:207/214`） | `Q-05` へ派生先全候補エンティティの保護判定事前継承ゲートを追加（1 体でも保護/`UNKNOWN` なら一次操作見送り）。`Q-15` は全 14 件の既存挙動を明記し、観測ログと 6 副作用差分 0 を独立記録 |
| **R5** | 全 50 モジュール `setRespawnLocation` 走査：実在 2 箇所のみ（`RaidBuildGuardListener.java:147-158` `HIGHEST`, `RaidDeathListener.java:67-76`→`RaidRunService.java:1425-1445` `HIGHEST`） | `PlayerActionGuardSpi.evaluateRespawnRight(RespawnContext)` で既存 `HIGHEST` が同復帰イベント内に新規予約/上書きを作る全条件を純読取で事前判定、未準備・不明時は既存経路へ委譲 |
| **R6** | V4 L204（起動中 `clean_shutdown=0`）と L228（10 秒後復元に `clean_shutdown==1` 要求）の自己矛盾を確認 | 平常稼働復元の `clean_shutdown==1` 要求を完全撤去し現在起動連続性 5 条件へ改訂（旧起動持越は隔離・非上書き）。`ChunkPopulateEvent` 後次 tick 確認で他プラグイン構造除外。`RESTORING` 耐久応答後の書戻し直前再認可を追加 |
| **R7** | V4 L209（writer 停止後に `clean_shutdown=1` 書込の矛盾）、V4 L217 vs L264/270（`APPLIED` 意味不一致）、`mending-ops.db` の単体ロード復旧欠落を確認 | 正常停止 6 段階（専用単一ライター最終タスクで `clean_shutdown=1` 確定→停止→クローズ）、`mending-ops.db` 独立起動復旧、`LIVE_APPLIED`/`DURABLY_VERIFIED` 状態統一、同一 `.dat` 実内容＋MCA/再ロード実体照合（イベント/正常停止印の代用禁止）、`Q-02`/`Q-04` 総数保証別記 |
| **R8** | V4 L232-246 の無燃料新設・`ACTIVATING` 欠落・TTL 時刻のみ解放・汎用 UPSERT 併用を確認 | 8 状態化（無燃料新設 `OUT_OF_FUEL`・`ACTIVATING` 先行耐久→実チケット確認→`ACTIVE`）、TTL 4 条件確認、汎用 UPSERT 禁止・厳密 CAS 専用、回収権一体照合・一度限り `PENDING_CLAIM->CLAIMING->CLAIMED`、10 個別停止点分離 |
| **R9** | V4 L251-253 のフル HP 初観測単独・実減少未照合・帰属不明扱い・締切前連番耐久の不足を確認 | 生成イベント起点証明、実 HP 減少量確定照合、帰属不明 `UNKNOWN_NON_PLAYER` 別枠記録（過半・未追跡減少は `INCOMPLETE`）、死亡締切後 `FINALIZING` で全連番耐久確認後に 1 TX `FROZEN` |
| **R10** | `OperationCoordinator.java:53-178`（事前拒否 `OperationResult.error(code)`・初回成功 `replay=false`・重複 `replay=true`・`getStatus` は `(status, entitlementId)` のみ）, `fugu-core-paper/src/main/resources/db/migration/V1__init.sql:31-69`（`operations`/`postings`/`entitlements` 実 DDL） | `PAID` へ初回 `replay == false` 必須（`replay==true` 隔離）、`PRE_DISPATCH_REJECTED` と `UNKNOWN_NEEDS_REVIEW` 分離、同一 Core SQLite 読取専用照合（実 DDL カラム一致）＋一度限り CAS 手動解決 |
| **R11** | `distribution/live-test/run.mjs:32-47,97-117`（起動直後シナリオ読込前に環境変数で RCON 接続）, `distribution/scripts/live-test.ps1:40-42,778-796`（`AGENTS.md` 既定の Via ピン＆`companion-required: false` 退避復元） | `run.mjs` 無改変の親ハーネス 6 点事前所有証明・環境変数ホワイトリスト・子 `$nodePid` 実ソケット結合、`AGENTS.md` 隔離例外 3 点の Gate 3 明示、全工程タイムアウト表固定 |
| **R12** | `FuguJukeboxPlugin.java:188,276-278,307`（`egressProxyPort()` ログおよび停止ログ不在を確認）, `SafeEgressProxy.java:127-180` | `FuguJukeboxPlugin` へ 2 行の機械可読ログ追加、5 軸プロファイルマニフェスト比較、隔離専用 JDK コピー＋Windows Firewall Outbound 全遮断（事前 UAC 承認＋起動前負例実証＋終了時削除）、`F-OFF` 主張限定、プロセス内 `registrationGeneration` vs 永続 `boot_gen`/`deploy_epoch` 区分 |
| **R13** | V4 L260-272, 322-352 の停止点・性能基準・確率試験・OP 試験・Q-10/Q-23 検証粒度の不足を確認 | 4 フェーズ障害境界、性能 5 指標（V4 対比確定）、確率母数窓 vs 時間短縮分離、OP 試験承認/隔離 ID/権限復元分離、`Q-10` 3 経路＆`Q-23` 発行/使用二時点認可、4 種独立証拠非混同 |
| **P2-1** | V4 L169, 334 の最終キャンセル・上下適用後再検証不足を確認 | `HIGHEST` 仮登録＋`MONITOR` 最終キャンセル確定＋次 tick 上下 4 セル前後像＆SPI 再照合＋適用・physics 後上下再読取（片側反映を成功扱いにしない） |
| **P2-2** | 2026-12-13 19:52 `fugu-coord.ps1 status` 実測（`B-246` 統合済みで `fugu-cooking` 競合解消、新規 `ses-b242e-map-chat-dist` で `fugu-core-api`/`distribution` が競合中） | 競合 4 領域（`fugu-core-api`/`fugu-lounge`/`fugu-rpg`/`distribution`）の先行実装禁止＆6 段階承認境界（Gate 1 → Wave 0 → Gate 2A → Gate 2B → Gate 3 → Gate 4）完全分離 |
