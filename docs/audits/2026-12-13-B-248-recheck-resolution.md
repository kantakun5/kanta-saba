> V5.4提出原本とは別の独立監査作業稿。元SHA・過去PASSは歴史記録、実行や承認ではない。

# B-248 最終監査 V4.1-RECHECK＋Dot R6 取り込み＋事前パトロール 1対1 反映マトリクス（V4.1 → V5.4）

- **状態**: V5.4 反映表（Dot 独立監査 R6 全文修正版取り込み＋SubQ Savant 1.4 独立パトロール P2×4 全件反映＋4 体異種パトロール編成明記・Dot 監査再提出版・独立判定への転用禁止）
- **作成日 / 改訂日**: 2026-12-13（V5.4 改訂: 2026-12-14 16:44 JST）
- **監査・事前検査元**:
  - 最終監査官 V4.1-RECHECK（Astra 6.3 xhigh）:
    - `C:\Users\12100f\Desktop\監査\B-248-GACHA-TICKET-PITY-AND-HARDENING-V4.1-RECHECK.md`
    - `C:\Users\12100f\Desktop\監査\2026-12-13-B-248-design-V4.1-RECHECK.md`
  - Dot 独立監査 R6（受付 ID: `a700ca039936f85492a0645dee6a11046da7802b87999063bc754169a845b79a` / 判定票＆R6 全文修正版 3 文書）: 8 項目全文取り込み済み
  - V5 独立事前パトロール 3 班並列（`meta/muse-ember-1.1#max` × 3 体・Read-Only・実コード照合）: P0=0 / P1=18 / P2=16 を全件反映（§D に班別個別対応記録）
  - V5.1 単独ゼロ件探索パトロール Round 1（`meta/muse-ember-1.1#max` × 1 体・Read-Only・実コード照合）: P0=0 / P1=6 / P2=11 を全件反映（§E に 1 対 1 対応記録）
  - V5.2 単独ゼロ件探索パトロール Round 2（`meta/muse-ember-1.1#max` × 1 体・Read-Only・実コード照合）: P0=0 / P1=2 / P2=3 を全件反映（§F に 1 対 1 対応記録）
  - V5.3 単独ゼロ件探索パトロール Round 3（`meta/muse-ember-1.1#max` × 1 体・Read-Only・実コード照合）: **PASS（P0=0 / P1=0 / P2=0）** 到達
  - R6 修正版 独立パトロール（`opencode-go/subq-savant-1.4-free#max` × 1 体・Read-Only・実コード照合）: P0=0 / P1=0 / P2=4 を全件反映（§G に 1 対 1 対応記録）
- **提出時基線**: `HEAD == main == 1189582bf0ce51ac61e553fb93e7179ac866f7d5`（最新 `AGENTS.md` 同期済み＋本バッチ 4 体異種パトロール編成 `meta/muse-ember-1.1#max` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1 明記）
- **原本（V5.4 提出時・R4 改稿前）および Dot R4 改稿版の固定 SHA-256**:
  - V5.4 原本計画書: `618AA55A62D8A96324B88E7DCC3CC4A3148E665BB4A6054249AEF4C90FA9CB31` ／ **Dot R4 版**: `5C3D1410B1CE45D139D79EA139C5B7F02A2CD2750C06BFC46C91521E59484E57`
  - V5.4 原本設計書: `76824E7835A34437EED27BEC8E9AEA86A3818D847DF760585D182C461EBEC615` ／ **Dot R4 版**: `2AB43C83D20F1C4CBBD0FB52C74F642A73386BCBF76B39B7F3F9BF8ADD9AB424`
  - V5.4 原本反映表: `59C7D3F31C09280C47339C5830F72A6ED4792C97CC1E758EC9BE46B9FBFE6731` ／ **Dot R4 版**: `559C3612CCEE0B7AE5B22F7DDDB8FF1EC6EAD78D5C22AB0A845FE06FC43A38C1`（その後 P2×9 反映の着工確定版へ更新）

---

## A. 既知 P0 二段階管理（設計受入と実装・隔離実測・稼働証跡による閉鎖を別欄管理）

| 欠陥 ID | V4.1-RECHECK 判定 | 欄 A: V5.3 設計受入改訂（Gate 1 対象） | 欄 B: 閉鎖実測状態（Gate 3〜5 対象） |
|---|---|---|---|
| **既知 P0 `B222-D014`** (Looting) | 設計部分対応・閉鎖保留 | 元ドロップ/通常 XP 保全・6 条件の追加品/追加 XP 同一化・`LootingNativeLootPolicy` 名称統一＆閉じた完全固有素材表/生成式/焼死調理品/羊毛せん断個別除外/Fugu 実タグ＆PDC 厳密 prefix 照合を確定。① 拾得非複製対照と ② 先行ゲート通過後の自然/繁殖幼体独立負対照を分離規定。設計 §1 契約 7.1, §2 / 計画 §1, §2.2, §3 Phase 2/4 | **未閉鎖（保留）** — 実装・隔離実測・稼働証跡まで閉鎖件数非算入 |
| **既知 P0 `B222-D011`** (SlotFx) | 設計対策維持・閉鎖保留 | 非アイテム化・PDC キー `fugu_slot_fx_display` (`BYTE=1`)・`SlotFx` 静的 UUID 追跡・45 tick 満了時除去＋追跡解除・`FuguGachaPlugin` 保持の `SlotFxListener` `ChunkUnloadEvent` `cleanupChunk` / `onDisable` `cleanupAll`（`slotMachineManager.shutdown()` 前）・筐体リール維持を確定。設計 §1 契約 7.2, §2 / 計画 §1, §2.2, §3 Phase 2/4 | **未閉鎖（保留）** — ホッパー対照・独立実測・稼働証跡まで閉鎖件数非算入 |

---

## B. V4.1-RECHECK 解消済み設計の維持

- **P1-02（本体 50 連＆設定移行）**: 49 連続非上振れの次＝50 回目確定、`GachaLevelBands.oddsLines` 正確文言式 `連続(threshold-1)回の次（threshold回目）`＋無引数版委譲、旧既定 90＆未設定キー→50 移行（同梱 `config.yml` に `config-schema-version` 非同梱＋`onEnable` 台帳決定木通過後に移行実行で真正初回成立）、カスタム閾値 75 数値保護（発火回 -1 シフト注記）、既存進捗 65 無損失保持、未解決旧セッション非遡及、未知バージョン Fail-Closed 停止を確定。
- **旧 P2（スロット 35 回天井理論試算）**: 100C 帯・一定条件（自然 $p=0.0668405265$, 35 回保証）における期待報酬機会率 **`7.33551%`（相対 `+9.74644%`）** の独立再計算一致と、混合賭け額・対象外・実測集計との分離を維持。

---

## C. V4.1-RECHECK 残 P1×10・新 P2×1 1対1 反映表

| 監査指摘 ID | V4.1-RECHECK の指摘要点 | V5.3 での設計・計画改訂内容 | 反映位置 |
|---|---|---|---|
| **P1-03** | `GachaPlayerdataPaths` 独立実装＆空ワールドガード、差分基準一意化、`SlotFingerprintSpec` 正準仕様、共通 `LoginEpochRegistry`、変更前失敗非凍結、真正初回証拠と DB 欠失停止 | `GachaPlayerdataPaths` 独立実装（`PlayerdataPaths` フォールバック非流用・空ワールドガード・矛盾 2 候補/不明帰属 Fail-Closed）。権威差分を `beforeMemFingerprint → afterDatFingerprint` へ一意化し閉じた `SlotFingerprintSpec` 文法（Compound/List/String/IEEE-754 hex/Array）固定。全経路共通 `LoginEpochRegistry`、変更前再照合失敗＝非凍結中止、`onEnable` 初期化順序（同梱 `config.yml` 非同梱 `config-schema-version`）で真正初回成立。 | 設計 §1 契約 1.1, 1.2, §2 / 計画 §1, §3 Phase 1/2/4 |
| **P1-04** | メモリ基準差分、`addedMemQty==0` 復帰 CAS、`targetQty := dispatched_qty`、起動残留 `VERIFYING` 全量 `unknown_qty` 化、3 区分保存則、人手再開 CAS、`reconcile-unknown` 証跡専用、Core 郵便全 4 入口廃止＆`true` 時起動停止 | `delivery_entitlements` へ `dispatched_qty`/`prev_state` 追加、`InventoryFit.java:35` 負数減算バグを本バッチ Lane A1 修正対象として明記、変更前失敗＆`addedMemQty==0` 時の `prev_state` CAS 復帰、起動残留 `VERIFYING` 全量 `unknown_qty` 移管、3 区分不変式、人手再開耐久 CAS、`reconcile-unknown` 証跡追記専用（数量/状態不変）、Core 郵便全 4 呼出撤去＋`core-mail-transfer-enabled: true` 起動 Fail-Closed。 | 設計 §1 契約 2, §2 / 計画 §1, §3 Phase 1/2/4 |
| **P1-05** | `PENDING_CHARGE` Write-Ahead、`CurrencyCore` 実式一致（`sink|` 課金 vs 接頭辞なし返金・設計固定 `reason` 4 種［現行 3 種＋新設 `gacha_refund`］）、`business_fingerprint`、初見 `replay=true` 凍結、返金確定拒否復帰、`action_kind` 別完了行矛盾隔離、0L 無料経路、手動復旧コマンド | `PENDING_CHARGE` 失敗時 Core 非呼出、課金/返金ハッシュ実式と `business_fingerprint` 8 要素タプル固定。`amount_minor == 0L` 無料設定時は Core 非呼出で単一 SQLite TX `FULFILLED_ZERO_COST` 完了。返金確定拒否 (`!replay`) は `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` 復帰。`action_kind` 別完了行存在判定表で矛盾隔離 `LEDGER_CONTRADICTION_FROZEN`。`/gacha admin payments`（`list`/`resolve-fulfilled`/`reissue-refund`/`mark-rejected`）を CAS＋`admin_reconcile_audit` 付きで固定。 | 設計 §1 契約 3, 7.5, §2 / 計画 §1, §3 Phase 1/2/4 |
| **P1-06** | 受理時凍結＆発火反転、`SpinShow.onSettled` 全演出移管＆400 tick 確認専用化、`serverBootGeneration`/`shuttingDown`、各脚 `STARTED` マーカー、確定未成立 3 コード、脚 4a/4b (`round_records`＋`stats_recorded` 起動再駆動)、脚 5 (`jackpot_claims`＋小プール `SKIPPED_BELOW_MIN`＋送金 3 分類 `REFUNDED` vs `JACKPOT_UNKNOWN_FROZEN`＋起動時 `NOT_STARTED` 凍結遷移)、手動復旧コマンド | `slot_spins(PRE_HOLD)`＋`casino_wager_pending_holds(RESERVED)` 同一 TX、確定未成立 3 コード明記、`SPINNING_HELD` 直後の脚 2〜4 発火反転、`SpinShow.onSettled` 全演出移管、`serverBootGeneration`＋各脚 `STARTED` マーカー、`casino.db.round_records(spin_id PK)`＋`stats_recorded` 起動冪等再駆動、`jackpot_claims(spin_id PK)` 跨 DB 再構成＋小プール `claim < 10000L` の `SKIPPED_BELOW_MIN` 終端＋送金 3 分類（確定未送金 3 コード＆`!replay`＆世代有効のみ `REFUNDED`・不明は返還禁止で `JACKPOT_UNKNOWN_FROZEN`）＋起動時旧世代 `NOT_STARTED→JACKPOT_UNKNOWN_FROZEN`、`/gacha admin casino`（`list`/`release-hold`/`mark-spin-resolved`・`jackpot_state` 凍結含む）を固定。 | 設計 §1 契約 1.1, 5.4, 7.5, §2 / 計画 §1, §3 Phase 1/2/4 |
| **P1-11** | 旧 `pending` 移行写像＆`isoDay`/`yamlDay` 変換＆`(player,day)` 合計/件数検証式、5 ゲーム共通ゲート TX、7 日パージ保護、起動判定決定木（`high_water_mark_ms` 5 分許容）、オフライン `GachaLedgerExportTool` ＆7 形式逆写像表 | 旧 `pending.<opId>` の `isoDay()` 変換写像と同一 TX 合計/件数検証、5 ゲーム共通ゲート TX 表、未解決 `pending_holds == 0` パージ条件、優先順位付き起動判定決定木（Case 1A 未稼働 SHA 一致 / Case 1B 稼働後厳格再昇格・`high_water_mark_ms` 5 分許容）、オフライン CLI ツール手順、閉じた非終端 0 件リスト（`stats_recorded != 1` / `jackpot_required=1` で `COMMITTED`/`SKIPPED_BELOW_MIN`/`REFUNDED` 以外・`jackpot_required=0` で `NOT_STARTED` 以外・`STARTED`/`JACKPOT_UNKNOWN_FROZEN`/`ADMIN_RESOLVED`/`ADMIN_RESOLVED_RELEASED`/NULL 含む［通常の `jackpot_required=0 & NOT_STARTED` および取消行は許可］/ `companion_request_ledger` 含む）、`yamlDay()` 逆変換付き 7 形式逆写像表を完備。 | 設計 §1 契約 1.1, 1.3, §2 / 計画 §1, §3 Phase 1/2/4 |
| **P1-01** | `CHEST` 生成時強証拠限定＋1 ブロック 1 行 `chest_claims`＆最小座標 `canonicalCoords`＋旧箱分離集計、`SILK` `onSilkChestProc` 確率通過直後固定、`FISHING` 投網 `HeightMap.WORLD_SURFACE` 水面基準 `isOpenWaterAt(center)`（`anchorSurfaceY`/`dx²+dz²`/`center.getBlock()` 明記）＋`GachaFishingOdds.ticketChance(luck)`、`CRAZY_MOB` 全適格キル呼出 | `CHEST` の 1 ブロック 1 行 `chest_claims`（ダブル 2 行同時挿入・逆エクスポート 1 対 1）＋`canonicalCoords` 1 試行計上・`drop_pity_metrics` 分離集計・既存 `rollTickets` 維持。`SILK` `onSilkChestProc` 確率通過直後固定。`JobSkillCastNet.isOpenWaterAt(center)` を `base = center.getBlock()`・`dx²+dz²` 最小アンカー `(ax,az)` の `anchorSurfaceY` 先行計算・5×5×水深 2 以上へ閉じた数式で定義し実 `aim()` 舟/岸開水域 (`12`) vs 屋内/浅水 (`50`) を成立。`CRAZY_MOB` 全適格キル呼出＋`SLOT` 対象外/未当選/自然おまけ区分明記。 | 設計 §1 契約 5.1〜5.3, §2 / 計画 §1, §2.1, §3 Phase 1/2/4 |
| **P1-07** | サーバー起点＆再オープンブートストラップ、`clientCaps` 全 C2S 常時同梱、`companion_request_ledger` 同一 TX 更新＆起動時 `PENDING` 導出再照合＆`requestId` 採番規約＆業務キー導出、照会/実行分離、正規化 JSON 指紋、セッション `origin` 3 種ゲート行列、`CONFIRM_SESSION` 主行置換ボタン、全 15 種 (12 行) C2S 表 | `UNESTABLISHED→ESTABLISHING→ESTABLISHED`/`LEGACY_SERVER`（再オープン時 `ESTABLISHING` 再入含む）、全 C2S (15 種/12 行) `clientCaps` 同梱、`companion_request_ledger` 同一 TX 更新＆起動時業務行導出再照合表、1 押下 1 UUID 採番規約、業務キー決定論導出、照会/実行分離、正規化 JSON 指紋、空 ID バイパス、セッション `origin` 3 種（`COMPANION`/`CLASSIC`/`LEGACY_CLASSIC`）ゲート行列を確定。 | 設計 §1 契約 4.2〜4.4, 6.1〜6.2, §2 / 計画 §1, §3 Phase 1/2 |
| **P1-08** | S2C 受理状態機械（確立後レガシー降格禁止、`LEGACY_SERVER` 固定後受理条件、必須コア欠落/範囲外 sentinel/`activeSession*` 矛盾破棄、`seq` 単調性、`lastAckRequestId` 相関）、既存 `pityThreshold`/`canReroll` 保全、旧サーバー時 `CONFIRM_SESSION` 非送信＆Full のみ非表示、`dropPityEnabled=false` 表示 | 必須コア項目・末尾互換項目・`LEGACY_SERVER` 固定後厳格受理条件を固定。`lastAckRequestId` は保留中一致時のみ解除。旧サーバー時は `pityThreshold` 維持、`confirmSessionBtn` 非表示、Full ボタンのみ非表示＆旧 3 ボタン配置維持。`dropPitiesPresent=true && dropPityEnabled=false` 時の無効案内 1 行表示を固定。 | 設計 §1 契約 6.1〜6.4, §2 / 計画 §1, §3 Phase 2/3 |
| **P1-09** | 単一外側リース保持＋`-SkipCoord`/`-NoCoord` 排他継続、`b248-verify-session.ps1` 成果物化、異常隔離の最後尾＋専用 UUID 分離、解決済み実パス＆ハッシュ対象/除外揮発ファイル、各回ロード前 JAR SHA＆統合後基線同等性 | Lane D へ **`distribution/scripts/b248-verify-session.ps1`** を新設し、単一外側リース＋定期 `heartbeat`＋内側 `-SkipCoord`/`-NoCoord` で完全復元検証まで排他継続。異常隔離を専用使い捨て UUID で最後尾へ配置。`<levelRoot>` 解決済み実パス・除外揮発ファイル・各回ロード前 JAR SHA・統合後基線同等性を明記。 | 設計 §3 / 計画 §2.1, §3 Phase 1/4/5, §4 |
| **P1-10** | RCON 厳密文法＆構造化 `^OK`/`^ERR` 1 行応答（`ALL` 1 行・`0..10000`・UUID 解決・凍結拒否）、参加ログ UUID 抽出＆ボット値一致待機、`09` 実 S2C/台帳相関、`10` `setWindowed(720,452)`＋`resize(360,226)`、券保護の物理スタック検出源＆`PlayerPurchaseEvent` 親子正確な記述 | 契約 7.5 で RCON 全コマンド文法・1 行応答・UUID 解決・`0..10000`・凍結拒否を固定。`09` 実 S2C/台帳 JSON 相関および `10` 狭幅寸法検証手順を固定。契約 7.3 で物理スタック検出源（クラフター/商人入力 0・1＋`PlayerPurchaseEvent`［子クラス `PlayerTradeEvent` を包含する親クラスを購読］/かまど燃料/9⇔1 副作用順序）を確定。 | 設計 §1 契約 7.3, 7.5, §2 / 計画 §1, §3 Phase 1/2/4, §4 |
| **P2 (狭幅幾何)** | 既存外枠式維持＋B-248 変更式明示、既存 `Scissor(+1,+1,-1,-1)` vs 安全内側 `S_safe(+4,+3,-4,-3)` 分離、`IDLE` 箱高 `59..65`/`84..90` 修正、全ボタン矩形目録（タブ×2・主×3/`confirmSessionBtn`・リロール×4/旧×3・通知帯）、レイヤー A/B＆3 規則 | 既存外枠式と B-248 狭幅対応変更式を明示分離、`Scissor` と `S_safe` を分離、`IDLE` 箱高を厳密値 `59..65`/`84..90` へ訂正、タブ×2・主×3/`confirmSessionBtn`・リロール×4（旧×3）・通知帯の座標/幅を完全目録化、全 5 モード相関表・3 規則・独立合格を完備。 | 設計 §1 契約 6.4, §2 / 計画 §1, §3 Phase 2/4, §4 |

---

## D. V5 独立事前パトロール 3 班並列（P1×18 / P2×16）班別個別追跡表

| 班 | 検出 ID 範囲 | 主な個別解消項目（V5.1 反映・V5.3 継承済み） | 反映先 |
|---|---|---|---|
| **V5 Patrol-1**（耐久・課金・スロット・共有枠） | P1×7（P1-1〜P1-7）<br>P2×5（P2-1〜P2-5） | P1-1 差分基準 `beforeMem→afterDat` 一意化＆`SlotFingerprintSpec` / P1-2 変更前失敗非凍結・`LoginEpochRegistry`・`addedMemQty==0` 復帰 CAS・起動残留 `VERIFYING` 全量 `unknown_qty` 移管 / P1-3 `action_kind` 別完了行存在判定表 / P1-4 ジャックポット `jackpot_claims(spin_id PK)` 跨 DB 再構成・`round_records`・脚 5 一意開始 / P1-5 脚 2〜4 発火反転・`SpinShow.onSettled` 全演出移管・`serverBootGeneration`/`shuttingDown`・各脚 `STARTED` マーカー / P1-6 旧 `pending` 移行写像＆`(player,day)` 合計検証式・5 ゲーム共通ゲート TX 表 / P1-7 起動判定決定木・旧版稼働前後マニフェスト分離・`GachaLedgerExportTool` 7 形式逆写像表。P2-1 `GachaPlayerdataPaths` 独立実装＆空ワールドガード / P2-2 `PENDING_CHARGE` Write-Ahead・返金確定拒否復帰・`business_fingerprint` 8 要素 / P2-3 確定未成立 3 コード・脚 4 天井レア確定 / P2-4 `reconcile-unknown` 証跡専用・Core 郵便 `true` 時 Fail-Closed / P2-5 冗長 `origin` 列整理・7 日パージ未解決 `pending_holds==0` 条件 | 設計 §1 契約 1〜3, 5.4 |
| **V5 Patrol-2**（既知 P0・券保護・5 経路来歴） | P1×2（P1-1〜P1-2）<br>P2×5（P2-1〜P2-5） | P1-1 投網開水域判定新設＆屋内閉水域負対照（V5.2 で水面基準述語へさらに改修） / P1-2 `SILK` 計上点を `onSilkChestProc` 確率通過直後固定・`CRAZY_MOB` 全適格キル呼出＆`ticketChance` 所有者固定。P2-1 `LootingNativeLootPolicy` 完全固有素材表/生成式/焼死・羊毛せん断/Fugu 実タグ prefix 照合＆名称統一 / P2-2 `SlotFx` PDC キー・静的追跡・`SlotFxListener` `ChunkUnloadEvent`・`cleanupAll` 順序 / P2-3 `SILK` ガード寿命＆`MiningReentryGuard` 整理 / P2-4 券保護の入口別物理スタック検出源＆9⇔1 副作用順序 / P2-5 `CHEST` 最小座標 `canonicalCoords`・遅着再確認・`drop_pity_metrics` 分離集計 | 設計 §1 契約 5.2〜5.3, 7.1〜7.3 |
| **V5 Patrol-3**（50 連・UI 互換・幾何・運用ゲート） | P1×9（P1-1〜P1-9）<br>P2×6（P2-1〜P2-6） | P1-1 サーバー起点開画面ブートストラップ＆全 C2S `clientCaps` 常時同梱 / P1-2 `companion_request_ledger` ライフサイクル＆業務キー決定論導出 / P1-3 照会と実行の評価順分離・正規化 JSON 指紋・空 ID バイパス / P1-4 `expectedCostMinor` 総額固定・`expectedSession*` sentinel・`CONFIRM_SESSION` ボタン・`RESUME` 再バインド / P1-5 S2C 受理状態機械・必須コア分類・`seq` 単調性・`lastAck` 相関 / P1-6 `b248-verify-session.ps1` 単一外側リース＋`-SkipCoord`/`-NoCoord` / P1-7 3 DB WAL チェックポイント＆全体復元スクリプト成果物化・異常隔離最後尾＋専用 UUID 分離 / P1-8 RCON 文法＆`^OK` 応答・参加ログ UUID 抽出・ボット値一致待機 / P1-9 `09` 実 S2C/台帳 JSON 相関＆`10` `setWindowed(720,452)`＋`resize(360,226)` 寸法検証。P2-1〜4 広幅外枠整合・`MULTI_REVEAL` 到達域・ギャップ分離・レイヤー A/B・`cx` クランプ・`1.25x` トリム / P2-5 `oddsLines` 正確文言式＆未設定キー移行 / P2-6 解決済み実パス＆ハッシュ対象/除外揮発ファイル＆基線同等性 | 設計 §1 契約 4, 6, 7.5, §3 / 計画 §3 Phase 1, 4 |

---

## E. V5.1 単独ゼロ件探索パトロール Round 1（P0=0 / P1=6 / P2=11）1対1 解消表（V5.1 → V5.2）

| Round 1 ID | 重要度 | 指摘要点 | V5.2 解消内容 | 反映位置 |
|---|---|---|---|---|
| **R1-P1-1** | P1 | 投網 `isOpenWaterAt(center)` が `aim()` 海底/空中着地で実質充足不能 | `throwNet` 既定走査範囲から最近傍 `WATER` 列 `(ax,az)` を求め、5×5 全 25 列で `world.getHighestBlockAt(x, z, HeightMap.WORLD_SURFACE)` が `WATER` かつ直下 `WATER` かつ高低差 `<=1` を満たす水面基準述語へ再定義。舟/岸からの実 `aim()` 正対照＋屋内/1 マス浅水負対照を必須化 | 設計 §1 契約 5.2, §2 / 計画 §1, §3 Phase 4 |
| **R1-P1-2** | P1 | スロット脚 5 小プール `claim==0` 終端未定義（永久凍結リスク） | 現行閾値（`mult>=50→10000bps`, `>=20→2500bps`, `minClaim=10000L`）を `SPINNING_HELD` で凍結。`claim < minClaim` はプール無改変＋`jackpot_claims(amount=0, status='SKIPPED_BELOW_MIN')` 記録＋`transferAsync` 非呼出＋`slot_spins.jackpot_state='SKIPPED_BELOW_MIN'` 終端へ確定（エクスポート条件＆起動時 `STARTED` 照合にも反映） | 設計 §1 契約 1.3, 5.4, §2 / 計画 §1, §3 Phase 2, 4 |
| **R1-P1-3** | P1 | `companion_request_ledger` `PENDING` 行の起動時再照合未定義（永久ロックリスク） | 業務行終端/凍結遷移と同一 SQLite TX での `ack_status` 更新を必須化し、`onEnable` 起動時（業務テーブル復旧直後）に全 4 業務テーブルの復旧後状態から `OK`/`REJECTED_DEFINITIVE`/`FROZEN` を一意導出する起動時再照合表を定義 | 設計 §1 契約 1.1, 4.4, §2 / 計画 §1, §3 Phase 2 |
| **R1-P1-4** | P1 | 凍結資産の手動復旧コマンド（`admin payments`・スロット/賭け枠解放）未定義 | 契約 7.5 に `/gacha admin payments`（`list`/`resolve-fulfilled`/`reissue-refund`/`mark-rejected`）および `/gacha admin casino`（`list`/`release-hold`/`mark-spin-resolved`）の文法・CAS 遷移・`CONTRADICTION_REQUIRES_AUDIT` 拒否・`admin_reconcile_audit` 同一 TX 記録・1 行 `^OK`/`^ERR` 応答を定義 | 設計 §1 コアスキーマ, 契約 7.5, §2 / 計画 §1, §3 Phase 2 |
| **R1-P1-5** | P1 | 脚 4a 確定後・4b (`round_records`) 未記録時の跨 DB クラッシュ窓未定義 | `slot_spins.stats_recorded`（初期 `0`）・`profit_minor` 列および `casino.db.round_records(spin_id PK, ...)` 全列を固定。4b で `INSERT OR IGNORE` 新規時のみ統計・プール拠出を更新後 `stats_recorded=1` 確定。`onEnable` で `SETTLED_TICKET_EVALUATED AND stats_recorded==0` を全件冪等再駆動。脚 5 開始条件＆エクスポート条件に `stats_recorded==1` を追加 | 設計 §1 コアスキーマ, 契約 1.1, 1.3, 5.4, §2 / 計画 §1, §3 Phase 2, 4 |
| **R1-P1-6** | P1 | セッション `origin` × アクション（`CONFIRM`/`RESUME`/`REROLL`）ゲート行列不完全 | `COMPANION(0)` / `CLASSIC(0)` / `LEGACY_CLASSIC(1)` 全 3 種の S2C `activeSession*`/`canReroll` 公開・C2S `CONFIRM_SESSION`/`RESUME`/`REROLL_*`・クラシック `/gacha resume` の完全許可/拒否行列（`SESSION_ORIGIN_CLASSIC_ONLY`/`LEGACY_SESSION_LOCKED`）を定義 | 設計 §1 契約 4.3, §2 / 計画 §1, §3 Phase 2 |
| **R1-P2-1** | P2 | 幾何「実コード完全一致」主張と実式の不一致・ボタン矩形未定義 | 既存外枠式維持＋既存 `Scissor(+1,+1,-1,-1)` 維持と、B-248 安全内側 `S_safe(+4,+3,-4,-3)`・各モード B-248 狭幅対応変更式を明示分離。`IDLE` 箱高を `59..65`/`84..90` へ訂正。タブ×2・主×3/`confirmSessionBtn`・リロール×4（旧×3）・通知帯の座標/幅を完全目録化 | 設計 §1 契約 6.4, §2 / 計画 §1, §3 Phase 2 |
| **R1-P2-2** | P2 | `SlotFingerprintSpec` 正準表現（Compound/List/浮動小数/String）一部未定義 | `TAG_Compound`/`TAG_List`/`TAG_String`/整数/IEEE-754 ビット正規化小文字固定幅 hex (`Float` 8 桁・`Double` 16 桁)/配列の閉じた正準文法と Wave 0 往復一致フィクスチャを固定 | 設計 §1 契約 1.2 |
| **R1-P2-3** | P2 | 移行・逆エクスポートの `day_key` 変換（YAML `_` ↔ ISO `-`）未定義 | 移行時 `CasinoWagerBook.isoDay()`（`YYYY-MM-DD`＋`LocalDate.parse` 検証）、逆エクスポート時 `yamlDay()`（`wagered`/`pending.day` 双方 `-`→`_`）を明記 | 設計 §1 契約 1.3, コアスキーマ, §2 |
| **R1-P2-4** | P2 | 同梱 `config.yml` 既定値と台帳初期化順序（真正初回成立の罠） | 同梱 `config.yml` は `pity-threshold: 50`・`drop-pity.*` 記述かつ `config-schema-version` 非同梱とし、`onEnable` で ①`saveDefaultConfig()` → ②台帳決定木 Step 1..3 → ③復旧 → ④`GachaConfigMigration`（`v2` 付与）の実行順序を固定 | 設計 §1 契約 1.1, §2 / 計画 §1 |
| **R1-P2-5** | P2 | 再オープン遷移・`requestId` 採番規約・`LEGACY_SERVER` 受理・`dropPityEnabled=false` 表示 | 同一接続再オープン時の `ESTABLISHING` 再入＋`pendingScreenGen`、1 押下 1 UUID 採番規約、`LEGACY_SERVER` 固定後受理条件、`dropPitiesPresent=true && dropPityEnabled=false` の 1 行無効案内を追記 | 設計 §1 契約 4.4, 6.1, 6.4, §2 / 計画 §1, §3 Phase 2 |
| **R1-P2-6** | P2 | `gate(luck)` 未定義記号・`SLOT` 対象外/自然おまけ/天井の範囲曖昧 | `gate(luck)` を実メソッド `GachaFishingOdds.ticketChance(luck)` へ統一。`SLOT` 対象外（`SlotLuck` 天井非進行 vs 最小未満全券 0）と通常未当選・未清算・自然当選の境界を §5.1/§5.2/§5.4 で明記 | 設計 §1 契約 5.1, 5.2, 5.4, §2 / 計画 §1, §3 Phase 2, 4 |
| **R1-P2-7** | P2 | RCON 文法細部（`ALL` 応答・上限・未参加 UUID・凍結時 `set`） | `reset ... ALL` の 1 行固定応答、`count ∈ [0..10000]`（`NEGATIVE_COUNT`/`INVALID_COUNT`）、36 文字 UUID 無条件受理 vs プレイヤー名キャッシュ解決（`UNKNOWN_PLAYER`）、凍結中プレイヤー拒否（`LEDGER_FROZEN`）を固定 | 設計 §1 契約 7.5, §2 |
| **R1-P2-8** | P2 | `PlayerPurchaseEvent` 親子関係の曖昧表記 | `PlayerPurchaseEvent`（子クラス `PlayerTradeEvent` を包含する親クラスを購読）へ明確化 | 設計 §1 契約 7.3 |
| **R1-P2-9** | P2 | `InventoryFit` 修正済み誤記 | 「`InventoryFit.java:35` の負数減算バグを本バッチ Lane A1 で `Math.max(0, max - slot.getAmount())` へ修正」へ訂正 | 設計 §1 契約 2.2 |
| **R1-P2-10** | P2 | `chest_claims` 行数基数と `high_water_mark_ms` 許容値未定義 | `chest_claims` は 1 ブロック 1 行（ダブルは 2 行同時挿入、`canonical_coords` 併記で `drop_attempts` は 1 試行・逆エクスポート 1 対 1）、`high_water_mark_ms` 許容偏差を 5 分 (`300_000L` ms) に固定 | 設計 §1 契約 1.1, 1.3, コアスキーマ, 5.2, §2 |
| **R1-P2-11** | P2 | C2S 種数誤記（「12 種＋展開」）と反映表の個別追跡性不足 | 実数「全 15 種（12 行、`REROLL_*` 4 種を集約記載；既存 14 種＋新設 `CONFIRM_SESSION`）」へ訂正し、本書 §D（V5 3 班）・§E（R1 17 件）の個別追跡表を整備 | 設計 §1 契約 4.4 / 計画 §1 / 反映表 §D, §E |

---

## F. V5.2 単独ゼロ件探索パトロール Round 2（P0=0 / P1=2 / P2=3）1対1 解消表（V5.2 → V5.3）

| Round 2 ID | 重要度 | 指摘要点 | V5.3 解消内容 | 反映位置 |
|---|---|---|---|---|
| **R2-P1-1** | P1 | 脚 5 ジャックポット送金の失敗分類未定義（曖昧失敗時プール返還＝二重払いリスク）＆`REFUNDED` 終端の不整合 | `CurrencyCore.java:519-555` (`transferTx`) に基づき 3 分類を厳格固定：① 確定成功 (`OK&&COMMITTED&&opId&&!replay`)→`TRANSFERRED`/`COMMITTED`、② 確定未送金 (`!replay && errorCode ∈ {INVALID_ARGUMENT, VALIDATION_FAILED, STALE_CONTROL_EPOCH}` かつ世代有効) のみ `refundJackpotClaimIdempotent`→`jackpot_claims='REFUNDED'`＆`slot_spins.jackpot_state='REFUNDED'`（終端）、③ 不明/例外/`COMMIT_UNKNOWN`/`QUEUE_FULL`/`replay=true`/世代失効は **返還絶対禁止**で `JACKPOT_UNKNOWN_FROZEN`。起動時 `STARTED` 照合・エクスポート許可リスト・`/gacha admin casino`（`list`/`mark-spin-resolved` での `jackpot_state` 凍結対象化）まで完全整合 | 設計 §1 契約 1.1, 1.3, 5.4, 7.5, §2 / 計画 §1, §3 Phase 2 |
| **R2-P1-2** | P1 | 脚 5 の起動時残留（`SETTLED`＆`stats_recorded=1`＆`jackpot_required=1`＆`jackpot_state=NOT_STARTED`）の遷移先未定義（永久滞留＆エクスポートブロック＆復旧不能） | `onEnable` 起動時復旧を 4 段階 (3a→3b→3c→3d) へ厳密化し、(3d) で旧世代の `SETTLED_TICKET_EVALUATED AND stats_recorded==1 AND jackpot_required==1 AND jackpot_state=='NOT_STARTED'` を自動送金せず **`jackpot_state = 'JACKPOT_UNKNOWN_FROZEN'`** へ明示遷移させ、`/gacha admin casino list` / `mark-spin-resolved` で確実に照合・復旧可能とした | 設計 §1 契約 1.1, 5.4, 7.5, §2 / 計画 §1, §3 Phase 2 |
| **R2-P2-1** | P2 | 投網述語 `isOpenWaterAt(center)` の未定義記号（`anchorSurfaceY`、水平距離尺度、`dy` 基準ブロック） | 基準ブロック `Block base = center.getBlock()`（`RADIUS = 5`, `JobSkillCastNet.java:37-45`）、二乗水平距離 `distSq = dx * dx + dz * dz`（厳密 `<` で `(dx, dz)` 昇順初出保持）、`anchorTop = world.getHighestBlockAt(ax, az, HeightMap.WORLD_SURFACE)` の `WATER` 検証＆先行計算 **`int anchorSurfaceY = anchorTop.getY()`** を閉じた式で完全定義 | 設計 §1 契約 5.2 / 計画 §1 |
| **R2-P2-2** | P2 | 金額 `0L`（無料設定リロール等）の実行経路欠落（`CurrencyCore.postSinkChargeTx` が `INVALID_ARGUMENT` 拒否） | 契約 3.1 に `amount_minor == 0L` 専用経路を追加：Core を一切呼ばず単一 SQLite TX で `payment_attempts (state='FULFILLED_ZERO_COST', amount_minor=0, charge_op_id=NULL)`＋契約 3.3 業務完了行＋Companion `ack_status='OK'` を同時確定（正常終端・起動時導出表 `OK`・エクスポート対象外） | 設計 §1 契約 3.1, 4.4, §2 / 計画 §3 Phase 2 |
| **R2-P2-3** | P2 | RCON 単一 `reset <player|uuid> <SOURCE>` の凍結ガード欠落（`set`/`reset ALL` と非対称） | 契約 7.5 で `set`・単一 `reset`・`reset ALL` の全変更コマンドに共通凍結ガード（未解決 `slot_spins`［`state` 非終端または `jackpot_state ∈ {'STARTED','JACKPOT_UNKNOWN_FROZEN'}`］または凍結レコード保有プレイヤーを一律 `ERR LEDGER_FROZEN` 拒否、`get` のみ参照可）を対称適用 | 設計 §1 契約 7.5, §2 / 計画 §3 Phase 2 |

## 独立監査 R2 の照合欄（未返却）
- 提出側の履歴・ハッシュ欄は元版にのみ対応。反映表自身の提出者確認がないため Gate 1 の版固定は未完。
- 旧版移行出口は契約 1.3：必要な場合だけジャックポット終端要求、通常の対象外は正常な NOT_STARTED を許容、不整合や管理解決からの旧版切戻しは安全側に禁止。
- 明示90・由来不明は値保持。自然箱は通常抽選の既存所有者を維持し、新天井は由来の独立証拠まで OFF。
- 課金/返金の状態・台帳と業務行を区別し、手動操作の成功時に限り既存の応答文法と監査記録を出す。
- 実装、実機、本番、着工の承認はこの作業稿の確認に含めない。
R3: 独立再読を受け、旧版切戻し・90移行・手動返金入口と対応する拒否条件を追記。
### R4：管理解除と切戻しの分離
許可を立証できない全行（NULL、曖昧、管理解決を含む）を不許可として数える。通常非対象の未開始と取消を正対照、既に清算したスピンでの管理解除、管理解除済みスピンの逆エクスポートを負対照とする。試験は未実施。
R5（独立監査側の追記）：自然箱の刻印は候補で旧版来歴の記録。独立した生成証拠と承認がある場合のみ新天井ON。統合完了の名称と既知欠陥の本番未閉鎖は分離。元版の対応表とSHA欄は歴史記録で、監査作業稿の判定とは別。
同梱の全文修正版: [計画書](../batches/B-248-GACHA-TICKET-PITY-AND-HARDENING.md) / [技術設計書](2026-12-13-B-248-design.md)

---

## G. Dot 独立監査 R6 取り込み＋SubQ Savant 1.4 独立パトロール（P0=0 / P1=0 / P2=4）1対1 解消表（V5.3 → V5.4）

- Dot 独立監査 R6 全文修正版（受付 ID `a700ca039936f85492a0645dee6a11046da7802b87999063bc754169a845b79a`・8 項目）を作業木へ取り込んだうえで、SubQ Savant 1.4（`opencode-go/subq-savant-1.4-free#max`・Read-Only）の指摘 P2×4 および 4 体異種パトロール編成を反映した。

| Savant ID | 重要度 | 指摘要点 | V5.4 解消内容 | 反映位置 |
|---|---|---|---|---|
| **SAV-P2-1** | P2 | ジャックポット `SKIPPED_BELOW_MIN` 条件の表記揺れ（計画書「`claim==0`」vs 設計書「`claim < jackpot_min_claim_minor (10000L)`」） | 計画書（§1 ゴール・§3 Phase 2 `SlotSettlementPityTest`）および設計書（§2 観測表）を **`claim < minClaim`（`10000L`、0 含む）** へ統一 | 計画 §1, §3 Phase 2 / 設計 §2 |
| **SAV-P2-2** | P2 | Looting 全 6 条件の計画書列挙が 5 群のみ（種別・所有・スライムサイズ／バニラ `LootTable` 整合の記載漏れ） | 計画書 §1 ゴール 4 に「種別/所有/スライムサイズ」「バニラ `LootTable` 整合」を明記し設計書 §1 契約 7.1 と完全一致化 | 計画 §1 |
| **SAV-P2-3** | P2 | 「実 `reason` 4 種」表記（現行コード実在は 3 種、`gacha_refund` は本設計で新設） | 計画書（§1, §3 Phase 2）および設計書（§2）を **「設計固定 `reason` 4 種（現行 3 種＋新設 `gacha_refund`）」** へ区別表記 | 計画 §1, §3 Phase 2 / 設計 §2 |
| **SAV-P2-4** | P2 | R6 改稿で設計書 `release-hold` から `slot_spins` の `ADMIN_RESOLVED_RELEASED` CAS 遷移明記が欠落（同書 R4 節と不整合リスク） | 設計書 §1 契約 7.5 `release-hold` へ **「紐付く `slot_spins` があれば同一 TX で `ADMIN_RESOLVED_RELEASED` へ CAS 遷移する（旧版の適格証拠にはしない）」** を復活 | 設計 §1 契約 7.5 |
### V5.4 独立監査の追加受入（この別稿の差分、試験未実施）
- 返金の初回・再発行を個別に残し、先行試行の不明・欠損・確定返金ありでは再発行・業務履行を停止する。
- 既存統計行は業務フィールドが一つでも違えば凍結。二重加算・演出・後続送金の開始を禁止する。
- 切戻し時に中間YAMLが一部存在しても、旧版・新版の始動先にはしない。承認済み一括切替と始動閉鎖の能力未証明なら切戻しOFF。
- Gate3前の設計証拠と承認後の実機例を分離。復元後は既存凍結を保存し、テスト由来の新規残存0かつ開始前の全集合一致。
同梱の全文稿: [計画](../batches/B-248-GACHA-TICKET-PITY-AND-HARDENING.md) / [設計](2026-12-13-B-248-design.md)
R4独立監査修正の対象：4aで統計全項目を凍結し、切替前の待機証跡と切替確認後の現用確定を分離。Gate3表の列を同期。元のV5.4記録は履歴のまま。

---

## H. Dot R4 全文修正版 4 体異種パトロール（P0=0 / P1=0 / P2=9）解消＆着工確定記録（2026-12-14 17:17 JST）

- **4 体パトロール結果**: Patrol-1（Muse Ember 1.1）`P0=0/P1=0/P2=6`、Patrol-2（Muse Ember 1.1）`PASS (0)`、Patrol-3（Muse Ember 1.1）`PASS (0)`、Patrol-4（SubQ Savant 1.4）`P0=0/P1=0/P2=4`（1 件重複・計ユニーク P2×9）。
- **全 9 件解消済み**: 切戻し手順 5 の `gacha-ledger.db.epoch<N>.archived` 移動・空 `-wal`/`-shm` 削除・現行パス空化＆中断時 step5 再実行結線、手動返金 `reissue-refund` の契約 3.2 同一 CAS 実行結線・始状態・UUID キー・現行 epoch 明記、返金履歴負対照テスト追記、`round_stats_snapshot` 版定数 `1`・JSON 形式・`pool_contrib_minor` 定義固定、脚 4 ガード起動時修復例外＆`(3c)` 全項目一致注記、反映表 SHA 区別・§C 要約 2 箇所・R4 版表記訂正。
- **着工承認**: ユーザー明示 OK（2026-12-14 17:15 JST）により **Gate 1・Gate 2（`fugu-rpg` 投網変更許可）通過**、着工基線 `a241d972f969632f58383b407791665952fa5243` へ同期して Wave 0 から実装開始。