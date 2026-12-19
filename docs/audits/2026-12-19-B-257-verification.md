# 2026-12-19 B-257 レイド横断 保護・隔離 欠陥修復 検証レポート

- 対象ブランチ: `feat/b257-raid-boundary-protection`
- 対象コミット（レビュー済み）: `d426a722`（実装 `0e0b78de`＋R1 P1 修正）
- 基準 `main`: `c627cacf`（着手時）
- 計画書: [B-257-RAID-BOUNDARY-PROTECTION-CROSS-MODULE.md](../batches/B-257-RAID-BOUNDARY-PROTECTION-CROSS-MODULE.md)（監査修正版 SHA-256 `18aa8a3c8f2e9c94b8ce5a7e8b8a44ad33ca249133127de5df984706c95895fc`、ユーザー指示「進めよう」を受けて着工）
- 状態: **PASS（単体・パトロール・ライブ全ゲート合格。CLOSED 判定は計画書側に記録）**

---

## 1. 変更スコープ

- `git diff --name-only c627cacf..d426a722`: **74 ファイル**（下表の 11 モジュール＋新規シナリオ＋単体ログのみ）。
- 本番・`pins.json`・本番 Gateway/playit/DB・`secrets/`・`docs/STATUS.md`/`NEXT-CONTEXT.md`・`fugu-raid` 本体・`fugu-companion-*`・`distribution/manifests` は**非接触**。
- 既存公開 API・PDC キー・コマンド仕様・数値/報酬/価格/確率は非破壊（追加メソッド/定数のみ）。保護境界の判定不能は fail-closed。

---

## 2. 対象 16 件の実装・受入テスト対応

| # | モジュール / ID | 実装 | 回帰テスト | 判定 |
|---|---|---|---|---|
| 1 | `fugu-command-hub` `G7-M30-01` | `HubChannelHandler`/`HubSecurity`: HELLO は互換 ACK のみ（境界判定前）で画面開閉・操作許可・データ開示なし。接続/世代トークンで世界遷移時の旧画面・遅延応答を無効化 | `HubBoundaryProtectionTest`（7 件）: `helloInRaidAcksAsClientButGrantsNoOperation`、`guiHoldersCaptureTheOpeningWorld` 他 | PASS |
| 2 | `fugu-command-hub` `G7-M30-02` | `EarningGuideCommand`/`Gui`/`GuiListener`/`HubGuiListener`/`HubChannelHandler`/`GuiUtil`: `/kasegi` の実行・画面開閉・クリック・遅延実行の各時点でレイド境界＋`fugu.guide.use` を再判定。PlayerUX パネルから RTP/鏡実行時もサービス層で再判定 | `HubBoundaryProtectionTest` 7 件、`B257BoundaryProtectionTest` 6 件（panel 経路含む） | PASS |
| 3 | `fugu-command-hub` `G7-M30-03` | 新規 `DashboardFetchRegistry`: 購読者単位の完了/失敗を一度だけ整理、10 秒期限、重複 fetch 合流、無効化・離脱・期限で解放。`HubDashboardService`: 応答反映前にオンライン・同一世界・非レイドを照合 | `HubBoundaryProtectionTest` 7 件、既存 `HubDashboardServiceTest` | PASS |
| 4 | `fugu-player-ux` `G5-M18-03` (**P0**) | 新規 `BoundaryWorldGuard`、`PetRpgService`/`PetVisualService`: `callPet`/`revivePet`・抱っこ・リュック開始/再乗せをレイド/コロシアムで消費前に拒否。テレポート監視・ワールド変更・tick で保護世界へ追従せず解除（元位置残置・所有権/スケール/PDC 保全）。保護世界では支援/種族パッシブを停止。自動回収はレイド・保護・他者所有・未刻印 fail-closed、通常世界は維持 | `B257BoundaryProtectionTest`（6 件）、`PetBoundaryFollowTest`（8 件） | PASS |
| 5 | `fugu-player-ux` `G5-M18-05` | `RtpService`/`MirrorService`/両リスナー/`PlayerUxHubPanelProvider`: 課金前（開始・詠唱/決済完了時）と課金後に境界再判定。違反時は同一 idemKey で一度だけ返金、成功通知は移動確定後のみ | `B257BoundaryProtectionTest`（6 件） | PASS |
| 6 | `fugu-fishing` `G5-M44-02` (**P0**) | 新規 `FishingBoundaryGuard`＋コマンド/GUI/Companion/Hub/売却・購入・水槽・大会: 受理時と確定時に現在地（水槽撤去等は行為者＋記録ワールド）を判定。拒否時は残高・在庫・日次枠・水槽不変、判定不能 fail-closed | `B257FishingBoundaryTest`（8 件） | PASS |
| 7 | `fugu-trade` `G4-M31-01` | `TradeService`/`TradeItemRules`/`BagSoftDep`/`TradeSession`: 禁制判定を `offerRejectReason` に一本化し、預入時と確認・精算直前に再判定。拒否時は預り物をセッションに保持（返却・消失なし）。`Material.isAir()` 依存を enum 判定へ | `TradeLogicTest`（+2 件） | PASS |
| 8 | `fugu-auction` `G4-M32-02` | `AuctionHouseItemInspector`/`AuctionService`/`AuctionHouseService`/`AuctionTexts`: 出品前・入札開始前・ハウス DB 挿入直前・精算前に再判定。精算は段階フラグで冪等再開（`captureDone`/`sinkDone`/`taxReleased`/`itemDelivered` 済みは中止せず完了、未捕捉のみ中止・全額返却・商品保全）。decode 例外を fail-closed | `AuctionHouseTest`（+4 件）、`AuctionRecoveryAndBidTest`（+3 件） | PASS |
| 9 | `fugu-bags` `G6-M29-03` | 新規 `BagBoundaryRules`、`BagService`/`BagGui`/`BagGuiListener`/`BagInteractListener`/`BagPickupListener`/`BagCommand`/`PlayerFit`: 開閉・収納/取出・自動預入/回収・`/bag give` の入口と反映直前で拒否。足元ドロップ廃止、満杯時は取出自体を拒否し内容不変。遅延 GUI クリック・ワールド変更で画面クローズ。ESCROW の退避・返却は維持 | `BagBoundaryProtectionTest`（12 件） | PASS |
| 10 | `fugu-combat` `G6-M39-04` | `NecroMinionManager`: 跨ワールドの無制限追従テレポートを撤去し、別ワールド/不明時は撤退。ワールド変更で即時撤退、チャンク再ロード時の未追跡タグ孤児を掃除 | `B257CombatBoundaryTest`（6 件） | PASS |
| 11 | `fugu-combat` `G6-M39-06` | `TrainingDummyService`: 保護世界・跨ぎ・不明を入口と反映直前で拒否（消費前）。消費確定後の中断のみ一度だけ補償、未消費返却なし。B-238 の `PLACING` 保持意味論は維持 | `B257CombatBoundaryTest`（6 件） | PASS |
| 12 | `fugu-combat` `G6-M39-02` (**P0**) | `PlayerCombatStore`/`FuguCombatPlugin`: 欠落/空/空セクションとパース不能/非通常ファイル/全行拒否を区別。置換前に `players.yml.bak` コピー＋サイズ/SHA-256 検証、失敗時は置換中止し未保存状態保持。世代管理で遅延旧結果を拒否、`onDisable` で `close()` 封印。同期・単一書き手・完全保存像を維持 | `B257PlayerCombatStoreTest`（11 件） | PASS |
| 13 | `fugu-rpg` `G5-M22-06` | `JobSkillCastNet`: 液体判定を `Material.WATER` のみに限定（溶岩除外）、キャスター地点と着地点の双方で `fugu_raid*` 拒否、保護コロシアムは通常投網拒否（hunt 専用投網は従来どおり） | `JobSkillCastNetBoundaryTest`（9 件） | PASS |
| 14 | `fugu-mob-bridge` `G5-M21-03` | `CrazyPackSpawner`: 召喚候補・直接召喚・`/loot spawnpack` でレイド/コロシアム/ラウンジ/カジノ/明るい場所/液体面/ネザー天井を除外。純粋述語化 | `CrazyPackSpawnerBoundaryTest`（9 件） | PASS |
| 15 | `fugu-potions` `G5-M34-05` | `PotionListener`: 与ダメ増のボス判定を既存契約 `BossSignals.isAnyBoss`（ハント/汎用/レイド/ミニボス/柱/バニラ4大）へ統一（王殺し霊薬の別契約は非接触）。`FuguPotionsPlugin`: tick タスクを保持し `onDisable` でキャンセル、再有効化時も先行取消 | `BossDamageCapContractTest`（2 件） | PASS |
| 16 | `fugu-crafting` `G6-M35-05` | `plugin.yml`: `/craftlevel` に `fugucrafting.use`（default true）を明記。`CraftLevelCommand`: fail-closed 権限チェック追加。`CraftGuiListener`: クリック/ドラッグをレイド境界で拒否し `closeInventory()` | `B257CraftBoundaryTest`（7 件） | PASS |

---

## 3. 単体テスト

- 11 モジュール一括 `--rerun-tasks --no-daemon`: **BUILD SUCCESSFUL / 243 suites / 1,453 tests / failures=0 / errors=0 / skipped=0**
- ログ: [2026-12-19-B-257-unit-test.log](2026-12-19-B-257-unit-test.log) / [サマリー](2026-12-19-B-257-unit-test-summary.md)
- 最新 `main`（`5e77acad`、B-234b2/B-267 等）統合後再実行: **243 suites / 1,454 tests / failures=0 / errors=0 / skipped=0**（`fugu-command-hub` が main 側 `HubCatalog` 変更で +1）。ログ: [2026-12-19-B-257-unit-test-postmain-merge.log](2026-12-19-B-257-unit-test-postmain-merge.log)。main 側変更は `fugu-command-hub` の `HubCatalog`/`plugin.yml`/テストと manifest 等で、自動マージ（競合なし）後に再テストを実施。
- モジュール内訳: command-hub 83、player-ux 193、fishing 71、trade 42、auction 58、bags 37、combat 307、rpg 344、mob-bridge 90、potions 80、crafting 148。新規回帰テスト 94 件（統合後 command-hub 84）。

---

## 4. 独立パトロール

| Round | A | B | C | D（Savant） | 記録 |
|---|---|---|---|---|---|
| R1 (`0e0b78de`) | FAIL P1=1（ペット同行） | FAIL P1=1（auction 捕捉済み精算） | PASS 0/0/6 | PASS 0/0/8 | [R1](2026-12-19-B-257-patrol-r1.md) |
| R2 (`d426a722`) | **PASS 0/0/4** | **PASS 0/0/1** | **PASS 0/0/2** | **PASS 0/0/8** | [R2](2026-12-19-B-257-patrol-r2.md) |

- R1 P1 修正: ①`PetRpgService`/`PetVisualService` の保護世界宛テレポート/ワールド変更/tick 追従解除・新規開始拒否・周期パッシブ停止、②`AuctionService` 精算ゲートの段階判定化と capture 済み経路の冪等再開。
- R2 全 4 班が P0=0 / P1=0 を確認。残 P2（非阻害）は R2 記録参照。

---

## 5. ライブ検証（2-Bot・`slot-3`）

- 実行: `live-test.ps1 -Scenario <name> -Target <slot-3> -NoCoord -NoShots`（coord で `slot-3` の `verify-server` リースを取得し外部保持。実効設定は検証スロットの offline-mode・2-Bot）。
- 証跡: [2026-12-19-B-257-evidence/](2026-12-19-B-257-evidence/)（原本は `distribution/spikes/evidence/live-test/`、gitignore 対象）。

| シナリオ / Run | 元証跡 | 判定 | ステップ | fuguOrViaErrorCount | newErrorCount | properties/ops/config 復元 | Via JAR 削除 |
|---|---|---|---|---|---|---|---|
| `raid-boundary-guards` Run 1 | `20261219-104514-custom-p21412-raid-boundary-guards.json` | **PASS** | 7/7 | 0 | 1（既知 FuguProposalBridge dev secret のみ） | match=True | True |
| `raid-boundary-guards` Run 2 | `20261219-104634-custom-p23680-raid-boundary-guards.json` | **PASS** | 7/7 | 0 | 1（同上） | match=True | True |
| `b149-raid-reborn` Run 1 | `20261219-104747-custom-p33076-b149-raid-reborn.json` | **PASS** | 5/5 | 0 | 1（同上） | match=True | True |
| `b149-raid-reborn` Run 2 | `20261219-104918-custom-p32608-b149-raid-reborn.json` | **PASS** | 5/5 | 0 | 1（同上） | match=True | True |
| `b173-raid-abyss-events` Run 1 | `20261219-105054-custom-p41396-b173-raid-abyss-events.json` | **PASS** | 5/5 | 0 | 1（同上） | match=True | True |
| `b173-raid-abyss-events` Run 2 | `20261219-105249-custom-p37800-b173-raid-abyss-events.json` | **PASS** | 5/5 | 0 | 1（同上） | match=True | True |

- 新規 `raid-boundary-guards.mjs` 7 ステップ: 準備・残高/デモペット配置 → 地上対照（`/kasegi text`・`/fish toggle`・`/craftlevel text`・`/bag`）→ レイドテストワールド境界（`/kasegi`・`/fish toggle`・`/pet call`・`/bag` 拒否＋窓なし）→ 同境界 2（`/rtp`・`/mirror` 拒否、`/craftlevel` GUI クリック拒否＋自動クローズ）→ 地上帰還後の新規操作成功（`/pet call` 成功でクールダウン未消費確認）→ 実ラン突入（tier1、`/kasegi`・`/pet call` 遮断、`/raid leave`）→ 後片付け・残留確認（Dimension・ログエラー）。
- `b173` は残留 0 ステップ PASS、全 run で properties/ops の before/after SHA-256 一致。
- 初回 10:43:58 の 1 本は、スロットに他レーンが残置したブランチ版 `FuguLife.jar`（main に無い `dev.fugu.api.skill.BossProcessingRewards` 参照）による起動失敗のため受入証跡から除外し、最新 main ビルドの `FuguLife.jar`（SHA-256 `cd256c8e4ecb…`）へ差し替えて上記 2 連続 PASS を取得した。

---

## 6. 検証環境・配備・復元

- **ステージ preflight 不整合（B-257 範囲外）**: `stage-prod-26.2.ps1` は `fugu-core-plugin` の manifest 期待値 `95dcb761…c773a5`（2026-12-18 18:42 の B-239 時点ビルド）に対し、最新 main が B-251 等で追加した Core クラスを含む実ビルド `e460850c…bd5cc6b` と不一致で停止。`distribution/manifests` は B-257 対象外のため無変更とし、既存前例（B-255 等）に倣い **ビルド済みプラグイン JAR を検証スロットへ直接配備**した。
- 配備: `D:\fugu-build\b257-raid-boundary-protection` で最新 main＋ブランチをビルド（`FUGU_BUILD_ROOT` を D ドライブへ退避。C ドライブ一時逼迫のため）し、既存プラグイン名に一致する 29 JAR を `slot-3\plugins` へ配置。`FuguCore.jar` は `e460850c…bd5cc6b`、`FuguLife.jar` は main ビルド `cd256c8e…`。
- 変更 11 モジュールのビルド JAR SHA-256（実配備）: command-hub `4ad4bb39…ff713`、player-ux `9e84fccc…9a0e1`、fishing `336048c7…dc930`、trade `39d3e11c…26bdc`、auction `d1cb8f59…226f2`、bags `da544541…200e6`、combat `08e01885…1fe3`、rpg `76f8e773…b728`、mob-bridge `4e5ef854…e5a962`、potions `89450bbe…9ed44c`、crafting `b965b035…0fc19`。
- 復元: 検証前の `slot-3\plugins` は `D:\fugu-build\b257-slot3-plugins-backup` へバックアップし、検証後に全置換復元（`FuguCore.jar` `33ab4c30…` に復帰）。検証完了時点で `slot-3` 参照の Java プロセス 0、`slot-3` リース `lease-1fdf74f8bd2b` は解放済み。ライブテストが復元した `server.properties`/`ops.json`/`FuguCore/config.yml` は全 run SHA-256 一致。検証スロット内のテストワールド/DB データのみ検証で更新。
- 本番・`pins.json`・本番データ・`STATUS.md`/`NEXT-CONTEXT.md`・`secrets/` は非接触。検証枠の一時ビルド出力は D ドライブ（後で整理可）。

---

## 7. 残課題（非阻害 P2）

- R1 P2 として記録した既知の軽微項目（レイドワールド名判定のモジュール表現差、イベント駆動ペットパッシブのレガシー残留前提、ガード例外時 fail-open の単体環境限定、`PlayerCombatStore` 部分破損の細部、Dummy 補償の狭い理論窓、auction ハウス決済時再判定・文言・判定不能ロットの復旧導線、bags 残余再格納分岐、旧 fail-open シグネチャ等）。
- R2 P2: 中止リトライ成功時の通知文言（表示のみ）、ログ警告行の一部文字化け、`raid-boundary-guards.mjs` の 400ms 窓クローズ確認等の実行時保険、L8 の前提（デモペット・クールダウン・tier1 コスト）。
- いずれも P0/P1 ではなく、B-257 受入阻害なし。計画書 §5 のとおり CLOSED 判定は本証跡を照合して別途記録する。
