# B-233: AI カスタムブロック生成スタジオ（Fugu Block Studio）— 3D 回転・部位選択 AI 編集 × 動的スクリプト × 無限カタログ基盤

> **独立監査反映・全文参照版（非正本）**：Wave 2は G0差戻し・仕様凍結／着工保留（前回の履歴 P0=0 / P1=5 / P2=1、今回は非合算）。本コピーの注記は新たなAPR合意ではない。従来の確定仕様を維持し、実装・試験・開放は別承認。

> **監査反映正本（親計画）**: `C:\Users\12100f\Desktop\監査\B-233-AI-CUSTOM-BLOCK-STUDIO.md`
> **監査反映正本（Wave 1）**: `C:\Users\12100f\Desktop\監査\B-233a-BLOCKGEN-WORKER-AND-SPI.md`
> **技術設計メモ（承認記録・予算台帳）**: [B-233-BLOCK-STUDIO-ARCHITECTURE.md](../design/B-233-BLOCK-STUDIO-ARCHITECTURE.md)
> **Wave 1 実行計画書**: [B-233a-BLOCKGEN-WORKER-AND-SPI.md](B-233a-BLOCKGEN-WORKER-AND-SPI.md)

- **作成日**: 2026-12-12（最終更新: 2026-12-13 14:40 JST `B-233a` Wave 1 完了・CLOSED）
- **状態**: `Wave 1 (B-233a) CLOSED`（Wave 1 単体 270/270 PASS・PoC 分離証跡・独立パトロール R1〜R3 PASS 完了。Wave 2〜4 および実推論・実機・本番は未着手）
- **基準コミット**: `main d6310f12`（初版基準 `e6e25c13` からリベース統合）
- **実装レーン（Wave 1）**: `ses-b233a-blockgen-worker-and-spi`（ブランチ `feat/b233a-blockgen-worker-and-spi`）
- **全体対象モジュール**:
  - 新設: `fugu-blockgen-worker`（Wave 1 完了）, `fugu-blocks`（Wave 2）
  - 既存連携: `fugu-contracts`, `fugu-core-api`, `fugu-media-gateway`（Wave 1 完了）, `fugu-companion-client`, `fugu-companion-fabric`（Wave 3）, `fugu-enchant-bridge`, `fugu-minion-bridge`, `fugu-sign-shop`, `fugu-villager-bridge`, `fugu-auction`, `fugu-trade`, `fugu-command-hub`, `distribution`（Wave 4 / 後続統合）

---

## 1. 状態・位置づけ

Fugu Platform（Paper 26.2 + Fabric 26.2 `FuguCompanion` 必須環境）において、プレイヤーが欲しい `1×1×1` 立方体ブロックを自然言語プロンプトから生成し、専用 Companion 石造り v2 UI 上で 3D 回転・拡大とモード分離された矩形範囲選択で部位編集でき、さらに宣言的ギミック（`BlockScript v1`）とサバイバル互換を備えつつ**サーバー無停止・`F3+T` リソパ再読込なし・固定レジストリ枠非依存**で運用する動的基盤「**Fugu Block Studio**」のマスター作業計画書である（全リソースに有限予算を課す）。

### 既存バッチとの前後・並列関係
- **採掘・ミニオン連携（`B-233d`）**: `B-222` 欠陥マスター台帳（791–800 行）正本に基づき、効率強化一括破壊・ミニオンの是正先は **`B-224`**（`B-225` は戦闘）。`B-233d` は `B-224`・看板店/商人 **`B-226`**・Auction/Trade **`B-227`** と直列調整する。
- **Companion / Gateway 連携（`B-233a`・`B-233c`）**: `fugu-media-gateway`（`B-232`）の既存欠陥（`G4-M23-01..05`）を `B-233a` で完了扱いせず、新規クラス分離で非干渉実装する。
- **導線契約（`B-236`〜`B-239` 監査反映版準拠）**: `B-236` `gear/block_studio` の単一有効化、`B-237` `← メニュー` の `OPEN_MENU` 確定後クローズを遵守し、`B-238`/`B-239` へ無断追加しない。

---

## 2. ロックした仕様（2026-12-13 ユーザー承認記録反映）

詳細は [技術設計メモ §2](../design/B-233-BLOCK-STUDIO-ARCHITECTURE.md) を正本とする。

| カテゴリ | 項目 | 確定仕様 |
|---|---|---|
| **通貨** | 表現・単位 | `CurrencyId("fugu_coin")`、`scale = 2`（`1 C = 100 minor`） |
| **生成・登録** | ドラフト生成 | 無料、レート `6 秒/回`、保持上限 `3 件`（同時推論枠とは別）、絶対保持期限 `24 時間` |
| | カタログ本登録（初回 16 個込み・100% SINK） | `16²` = `1,500 C` (`150_000 minor`) / `32²` = `2,500 C` (`250_000 minor`) / `64²` またはギミック付き = `3,500 C` (`350_000 minor`、重複時も上限 `350_000 minor`)。初期はふぐコイン専用 |
| **量産・流通** | 登録後の量産（64 個） | `100 C` (`10_000 minor`, 100% SINK) または対応バニラ基材 `64 個` |
| | 公開カタログ販売と既存税率 | 初期は作成者専用（非公開）。公開 ON 時は作成者設定価格（既定 `200 C` = `20_000 minor`、無料 `0` 可、上限 `10_000_000_000 minor`）、**公開カタログ販売税率 `0%`（非課税）**。**既存経路（看板店 `2%`・競り `2%`・Auction House 既定 `5%`・対面 `/trade` `0%`）は一切変更しない** |
| **物理・保護** | 物理優先・非公開・削除・AxMinions | ①必須物理優先＋候補内 CIELAB $\Delta E_{76}$ 最小 `MapColor` 近似（候補なしは `UNSUPPORTED`、緩和禁止）。②非公開化は既存出品取消＋新規/二次流通停止、既所持・既設置維持。③論理削除は正本とホスト一致の既設置のみ `STONE` 置換。④AxMinions 採掘/設置は PoC-3 で副作用前制御の証拠がなければ併用無効化、誤売却防止のみ別合否で先行可 |
| **AI 橋運用** | 接続先・下流中継・Wave 1 範囲 | Worker は `http://127.0.0.1:28895/v1/chat/completions`（既定 `gemini-4-hydrogen-high`）限定・リダイレクト/URL 変更禁止。下流のローカル `agy` 互換橋へは造形プロンプトのみ中継（秘密・Bearer・個人識別子は絶対非送信）で合意。**Wave 1 はモック契約試験のみ実施（実推論は別承認待ち）** |
| **有限予算** | ワールド / VM / PNG / Worker / Gateway / GPU | 512 個/チャンク、周期 16/チャンク（最短 10 tick）、**全ワールド 64 トリガー/tick**、VM 256 ステップ・連鎖 3・32 ノード、PNG 64 KiB（超過時は自動縮小せず明示失敗＋旧版保持）、Worker 推論 2/ラスタ 8/待機 32/1 人同時 1/入力 512 KiB/60s・75s/冪等 128 件・5 分、Gateway LRU 16 MiB・`world` 1 GiB・`draft` 256 MiB・32 版・一時 64・掃除 60s/512 件・同時読取 64/1 人 8（ループバック限定）、Companion GPU 64 MiB LRU |

---

## 3. サブバッチ分割（`B-233a` 〜 `B-233d`）

| サブバッチ | 担当モジュール | 主な内容・状態 |
|---|---|---|
| **B-233a（Wave 1）** | `fugu-contracts`, `fugu-core-api`, `fugu-blockgen-worker`（新設）, `fugu-media-gateway`, `settings.gradle.kts` | Pure Java 共有契約＆ワイヤ＆物理カタログ、ゲーム側 SPI、外部 Worker、Gateway 認可分離配信（ループバック限定）、PoC-1(モック)/2/3。[詳細](B-233a-BLOCKGEN-WORKER-AND-SPI.md)（**CLOSED・`main` 統合済み `65451f66`**、`docs/STATUS.md:54,158` 正本一致） |
| **B-233b（Wave 2）** | `fugu-blocks`（新設）, `fugu-contracts`, `settings.gradle.kts`, `docs`（`distribution` 配備変更は他レーン競合回避のため後続バッチへ明示延期、`APR-12`） | SQLite WAL 正本（24 表＋32 索引＋2 遷移トリガ・SQLite 実ストレージ型正準エンコード＆静的ベクトル VEC1〜VEC5・`RuntimeExecutionGate` `OPEN`/`DRAINING`/`HALTED` 同一 `boundary_id` 終端権/失効条件表＆`HALTED` 最優先＆短ロック後別命令の物理実開始非同一視・SQLite WAL §5 書込み元継続排除/承認済み同一断面コピー組［稼働 `fugu-core.db` 直接 WAL 接続廃止］＆3 枠停止レポート＆Step 1a/1b 自己整合と Step 2a/2b/2c 格納全 24 列相互照合［鎖入力 23 列と区別］＆確定応答喪失時の実状態優先判定＆異常/候補/処置許可 3 分離＆参照不変スナップショット先耐久化・読戻し完了条件＆単調複数回 `RESTORE_SEAL` 鎖［過去封印不変証拠 vs 現行 22 表再計算の世代分離］・`operation_fences` 外部未確定包含一意＆全 `UNKNOWN` `ACTIVE` 保持一本化・破壊後 8 状態 `BREAK_SCRIPT`＆3 入口分離＆旧 PRE/保全 PRE 再中断（B1a/B1b/B1c/B2/C）同一 ID 所有突合＆静止保全境界/step 契約固定）＋PDC 分割ミラー、物理ホスト・前回確定世界目録の非減算＆成功後像/初回未刻印無効果前像 2 契約分離＆設置 `COMMITTED`/`ABORTED` 2 分岐＆`PULSE_START` 閉鎖非解除＆既存 `POWERED` パルス延長の独立 2 相境界 `PULSE_EXTEND`（復元排他・アンカー確定前後権限/閉鎖分離）＆4 区分失敗切分け＆無作用専用閉鎖証明（`R02a/R02b`）・削除時 `block_defs` 削除主体/境界 ID 耐久保存＆既設一括 `TOMBSTONE_PENDING` 化＆`STONE` 置換・無人許可 `MOVABLE` ピストン移動限定＆`BREAK_ON_PUSH`/爆発/自然物理保護（`APR-23`/`APR-25`）、先行保存停止・未完予約残留時の明示停止＋読取専用事実採取・別承認静止手動保全のみ（起動時自動確定/暗黙書込なし、`APR-26`）、`PlayerDatProbeState` 5 値分離＆確定世代 0 刻印の 3 文脈分離（起動・操作前隔離 vs 稼働中初回 `SUBMITTED` 唯一試行照合 vs 停止後読取観測）＆1 対 1 系譜対応 G0/G1/G2＆初回 `PLACE`/`DEBIT`/`GRANT` 1 TX 原子作成＆`GRANT PREPARED` 同一 TX `NO_EFFECT` 復帰（`R01`）、`BlockScriptVm` 3 主体個別認可＆保存/見積前 7×6×9 事前拒否（`APR-19`/`APR-24`）、見積役割別分岐＆正準契約/基材提示（`APR-24`）、100% SINK（分類 0 先頭読取不能停止→排他 3 分類・Core 実スキーマ照合＆送信前期待 `payload_hash`・正当課金拒否時 `RELEASED_POST_PUT_SHARED`/`RETAINED_ORPHAN` 終端）・基材量産・無料公開購入の冪等配送（有料公開購入 `CATALOG_BUY_PAID` 閉鎖、`APR-17`）、4 領域独立正本同一候補世代束縛＆複数 `(draft_id, sha256)` 対象集合事前固定・全件消失一括差分確定＆各世代再構成ダイジェスト独立照合・共有 SHA 非巻戻し（`APR-22`）、開始前閉鎖と稼働中先行遮断の分離（使い捨て隔離検証のみ・`BASELINE-INIT-EMPTY`＋3 封印基準像［B1 空アンカー / B2 確定ドラフト：O6b・O6c 共通 / B3 整合未完境界］＆Step 1a 単独破損 vs 外部自己整合先行断面 Step 2b 到達別採点＆`runExecutionId`/`sealedRestoreSetId` 分離＆不変層 1 維持の `N-INNER-07`＆単一/複合別採点＆`P2`/`P2-MAINT` 別承認別 run・初回 Core 31 表 7 シード・O1〜O6a/b/c＆順位 1〜7 先行証明＆Worker/Gateway/模擬 AI マニフェスト・`unified-resource-pack.enabled=false`・Core 回帰 10 除外非全件 PASS 表記・既存資産構成不開放・併存許可 `C-ALLOW` Wave 4 移管、`APR-18`/`APR-21`/`APR-27`）、旧 wire 省略維持＆能力依存マトリクス・完全像確定点 1（差分前）専用 `FBA1 chunk_sync_ack` ＆確定点 2 差分追従分離＆旧購読 ACK 非要求＆旧世代 `chunkGen` 遅れの現世代完全像回復分岐＆旧試行破棄＆先頭欠落有限回復＆2 種 `hello` 分離（`N01`）・公開 3 操作分離（`APR-20`）、Paper 権威トークン同一投影版全根拠再判定発行。[詳細](B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md)（G0 仕様凍結 V14 再提出案・未着手） |
| **B-233c（Wave 3）** | `fugu-companion-client`, `fugu-companion-fabric` | 5 チャネル配線、石造り v2 3D 回転＆矩形選択分離 UI（`B-237` 準拠）、64 MiB LRU 動的描画・資源解放（未着手） |
| **B-233d（Wave 4）** | `fugu-enchant-bridge`, `fugu-minion-bridge`, `fugu-sign-shop`, `fugu-villager-bridge`, `fugu-auction`, `fugu-trade`, `fugu-command-hub` | 採掘統一（`B-224`）、ミニオン誤売却保護＆PoC 確定方針（`B-224`）、全 9 商人＆看板店（`B-226`）、AH/Trade 全時点再照合＆非公開化取消（`B-227`・既存税率不変）、`/menu` `block_studio` 単一有効化（`B-236`）（未着手） |

Wave 2の着工前に、子設計書の停止／耐久公開・保全・同期・非流通事前証明の未閉鎖条件を解消する。親計画の分割、APR-21/26/27の境界および他Waveの判定を変更しない。

### Wave 2参照の範囲（今回の非正本注記）
Wave 2の停止・配信は[B-233b計画](B-233b-FUGU-BLOCKS-PAPER-PLUGIN.md)の独立停止前提と試行束縛を参照する。親の従来確定値、後続の許可、公開の範囲を上書きしない。