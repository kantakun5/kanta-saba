# B-130 MODULAR RAID — P0/P1

状態: **P0/P1/P2/P3/P4/P5 すべて CLOSED（2026-11-30。P5 設計: [B-130-P5-DESIGN.md](B-130-P5-DESIGN.md) / カタログ: [B-130-P5-CATALOG.md](B-130-P5-CATALOG.md) / 検証台帳: [B-130-P5-VERIFICATION.md](../audits/B-130-P5-VERIFICATION.md)）。人間の実クライアント目視は未実施・本番未導入。**  
親: `MMO-JOBS-COMBAT.md` の「ルート層」  
目的: Tarkov型PvEレイドの専用マップを、Lethal Company式のモジュール生成で作れるか確かめる。

---

## 0. 決定事項

| 項目 | 決定 |
|---|---|
| プロジェクト名 | **B-130 MODULAR RAID** |
| slug | `raidmap` |
| 実装順 | B-121b → B-130 P0 → B-121c → B-130 P1 → P2 |
| 階層移動 | 日照センサー（Daylight Detector）の上でジャンプ＝上、しゃがみ＝下 |
| 移動の実装 | 外部プラグインを本採用せず、`fugu-raid` 内で自作 |
| 外部プラグイン | 本採用しない。比較したくなったら別ワールドで行う |
| 同時レイド | MVPは1つ |
| 本番 | 触らない。`raid.enabled: false` の機能フラグ付き |

### 非ゴール（P0/P1）

- 2〜4階層の本生成
- マルチコア生成
- 抽出・死亡ルール
- Bags / Auction / DeathKeep 接続
- 本番配備

---

## 1. P0で作ったもの

- 新モジュール `fugu-raid`
- ボイドワールド `fugu_raid`
- 16×16×4の仮モジュール2つ（下Y=63、上Y=79）
- 日照センサー1組
- ジャンプで上、しゃがみで下
- `/raid test` / `/raid leave` / `/raid status`
- ライブテスト `raidmap-p0-spike` とスクリーンショット

P0の詳細結果は §7。

---

## 2. P1で作ったもの

- 3×4グリッド、12モジュールの1フロア
- 入口（0,0）から出口（2,3）まで接続
- モジュール種別: 入口／出口／通路／分岐／戦利品部屋
- 16×16×4の部屋。接続方向に3×3のドア
- 出口にロードストーン＋シーランタン
- 戦利品部屋にチェスト2個。`SIMPLE_DUNGEON` のルートテーブルをシード付きで設定
- `/raid test [seed]`、`/raid map`、`/raid status`、`/raid rebuild [seed]`
- シード固定で再現可能

P1の詳細結果は §8。

---

## 3. アーキテクチャ（現在）

```text
RaidCommand
  → RaidWorldService（ボイドワールド・クリア・モジュール配置）
  → RaidLayoutGenerator（3×4のDFS＋ループ、純データ）
  → RaidModuleBuilder（壁・ドア・照明・チェスト）
  → RaidElevatorService（P0の日照センサー。P1では未使用）
  → RaidSession（参加者・元の位置）
```

P2で

```text
Layout（純データ）
  → Module Synthesizer（ワーカー）
  → Main-thread Batcher（2〜4ms/tick）
```

に分ける。P1は全部メインスレッド。

---

## 4. 受け入れ条件（P0/P1）

- [x] `fugu-raid` がビルドできる。
- [x] `/raid test` で `fugu_raid` に入り、仮モジュールが見える。
- [x] 日照センサーでジャンプ上／しゃがみ下が動く。
- [x] `/raid leave` で元のワールドへ戻る。
- [x] P1で12モジュール、入口→出口が連結している。
- [x] 戦利品チェストが配置され、ルートテーブルが設定される。
- [x] `raidmap-p0-spike` と `raidmap-p1-layout` が各2回連続PASS。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。

---

## 5. ロードマップ

| Phase | 内容 | 状態 |
|---|---|---|
| **P0** | ボイドワールド、1モジュール、日照センサー上下、スクショ | CLOSED |
| **P1** | 1フロア12モジュール、入口→出口、戦利品チェスト | CLOSED |
| **P2** | マルチコア生成、バッチ配置（既定3ms/tick）、指標ログ | CLOSED |
| **P3** | 2〜4階層（既定3）、水平分離（X+256）、部屋ごとサイズ可変（8〜25） | CLOSED |
| **P4** | レイドループ、抽出2箇所(20分/5秒)、死亡全ロスト/時間切れ50%、Bags/Auction/DeathKeep接続 | CLOSED |
| **P5** | 36種テーマ部屋・BlockData内装・換金特化戦利品表・階層スケールモブ配置 | CLOSED |

---

## 6. 未決事項

| 論点 | 仮 | 確認 |
|---|---|---|
| 高さ4 | 内法4（床・天井は別） | **確定（2026-11-29）** |
| MVPの装備 | 自前装備のまま持ち込み（戦利品のみPDCタグ分離） | **確定（2026-11-29）** |
| 死亡 | 死亡は戦利品全ロスト（自前装備保護・DeathKeep非発動）、時間切れは戦利品50%持ち帰り | **確定（2026-11-29）** |
| 抽出 | 2箇所（最上階＋予備階）、制限20分、5秒カウント抽出 | **確定（2026-11-29）** |
| マップサイズ | 3×4、12モジュール | P1で実測済み |
| 可変モジュール | 16固定から8〜25へ | P2/P3 |
| 外部プラグイン | 本採用しない | 感触比較だけ後で |

---

## 7. P0実装結果（2026-11-07）

### 実装

- 新モジュール `fugu-raid`（`FuguRaid-0.1.0-RAID.jar`）。
- ボイドワールド `fugu_raid` を `WorldCreator` + `VoidChunkGenerator` で作成。
- 16×16×4の仮モジュール2つ:
  - 下: 床Y=63、内法Y=64〜67、天井Y=68、センサー `(8,64,8)`
  - 上: 床Y=79、内法Y=80〜83、天井Y=84、センサー `(8,80,8)`
- 日照センサー（`DAYLIGHT_DETECTOR`）の上で:
  - ジャンプ → 上へ
  - しゃがむ → 下へ
- 1秒CD、落下ダメージ0、音と粒子。
- `/raid test` / `/raid leave` / `/raid status` / `/raid rebuild`。
- `stage-prod-26.2.ps1 -StageNext` に `FuguRaid.jar` を追加。

### 検証

- `:fugu-raid:test` / `:fugu-raid:jar` **PASS**。
- `raidmap-p0-spike` **2回連続PASS**:
  - `distribution/spikes/evidence/live-test/20261107-130250-raidmap-p0-spike.json`
  - `distribution/spikes/evidence/live-test/20261107-130344-raidmap-p0-spike.json`
  - 下Y=64.4 → ジャンプY=80.4 → しゃがみY=64.4 → `/raid leave` で元位置との距離0.0。
- スクリーンショット:
  - `20261107-130250-raidmap-p0-spike-shots/01-bottom-room.png`
  - `20261107-130250-raidmap-p0-spike-shots/02-upper-room.png`
  - `20261107-130344-raidmap-p0-spike-shots/01-bottom-room.png`
  - `20261107-130344-raidmap-p0-spike-shots/02-upper-room.png`
- 本番、playit、秘密、プレイヤーDBは未変更。

### 注意

- 日照センサーの当たり判定は高さ0.375のため、プレイヤーのYは64.375 / 80.375になる。ジャンプ/しゃがみ判定は足元のブロックで行う。
- P0では外部プラグイン（TowerElevator / The Smooth Elevator）を入れていない。自作の感触を先に確認し、比較したくなったら別ワールドで行う。
- ワールドは `autoSave=false`。P0では毎回 `/raid test` 時にクリア→再生成する。

---

## 8. P1実装結果（2026-11-07）

### 実装

- `RaidLayoutGenerator`: 3×4グリッドのランダムDFS＋ループ。12モジュール。
- モジュール種別: 入口／出口／通路／分岐／戦利品部屋。
- 16×16×4の部屋を接続方向に合わせてドアを開けて配置。
- 出口にロードストーン＋シーランタンの目印。
- 戦利品部屋にチェスト2個。`SIMPLE_DUNGEON` のルートテーブルをシード付きで設定。
- `/raid test [seed]`、`/raid map`、`/raid status`、`/raid rebuild [seed]`。
- シード固定で再現可能。

### 検証

- `:fugu-raid:test` **PASS**（`RaidLayoutGeneratorTest` 4件: 12セル、連結、対称性、シード再現、種別）。
- `raidmap-p1-layout` **2回連続PASS**:
  - `distribution/spikes/evidence/live-test/20261107-132758-raidmap-p1-layout.json`
  - `distribution/spikes/evidence/live-test/20261107-132920-raidmap-p1-layout.json`
  - seed=12345、modules=12、chests=2、entrance=0,0、exit=2,3。
  - 退出で元位置との距離0.0。
- スクリーンショット:
  - `20261107-132920-raidmap-p1-layout-shots/01-entrance.png`
  - `20261107-132920-raidmap-p1-layout-shots/02-junction.png`
  - `20261107-132920-raidmap-p1-layout-shots/03-exit.png`
  - `20261107-132920-raidmap-p1-layout-shots/04-loot.png`
- 検証サーバーはP1入りで再起動済み（PID 14136、`127.0.0.1:1123`）。
- 本番、playit、秘密、プレイヤーDBは未変更。

### 注意

- P1は16×16固定モジュール。8〜25の可変サイズはP2/P3で扱う。
- 入口・分岐のスクショは、その方向にドアが無いと壁になる。出口と戦利品のスクショでレイアウトを確認する。
- チェストはプリズマリンビューアで中身が浮いて見えることがある。実クライアントではチェストとして確認する。
- 複数レイド・複数フロア・抽出・死亡ルールはP3/P4。

---

## 9. P2実装結果（2026-11-29）

### 実装

- 設計メモ: [B-130-P2-DESIGN.md](B-130-P2-DESIGN.md)
- `RaidModuleSynthesizer` / `RaidSynthesisTask`: 専用 daemon ワーカープール（既定自動 1〜4 スレッド）上で各セルをノンブロッキング並列合成（`CompletableFuture.allOf` + `thenApplyAsync`）。初回・再生成を問わず常に P1 等価の外周・上下クリア範囲（58,254 ブロック）を包含し、座標重複なし・スレッド数非依存で決定論的出力。
- `RaidBlockBatcher` / `PaperRaidBlockApplier`: 非同期チャンク事前ロード後にメインスレッドで 1 tick あたり既定 `3.0ms/tick`（`raid.generation.batch-budget-ms`）・上限 `4096` 操作で分割配置。同一 Material スキップ最適化、毎操作予算確認＋1操作前進保証、`overBudgetTicks` 記録、チェスト初期化（`clear` + `SIMPLE_DUNGEON` + `lootSeed`、失敗時例外化）。
- `RaidBuildLifecycle` / `RaidBuildGuardListener` / `RaidWorldService`: 世代 Handle による子合成・事前ロード・バッチの一括キャンセル、共通 `failGeneration`、PLACING 前の在場者退避（失敗時 0 操作でフェイルクローズ）、PLACING 中の操作・外部移動・ログイン・リスポーン隔離、待機キュー完了後自動転送、`/raid leave` 待機キャンセル、不正 seed 即拒否、`/raid metrics` と `Raid P2 built` 指標ログ 1 行出力を追加。

### 検証（独立パトロール＋ビルド＋実機2回連続PASS）

- パトロール: [B-130-P2-PATROL.md](../audits/B-130-P2-PATROL.md)（Round 1〜4 完了、最終 **P0: 0 / P1: 0 / P2: 0**）。
- 検証証拠台帳: [B-130-P2-VERIFICATION.md](../audits/B-130-P2-VERIFICATION.md)。
- `:fugu-raid:test` / `:fugu-raid:jar`: **77 / 77 PASS**（[b130-p2-gradle-test.log](../audits/b130-p2-gradle-test.log)、JAR SHA-256 `7C693F06BFBF29F041CFC7DA1B050F985FDD52E338723ECADF3ED2A8A5715515`）。
- `raidmap-p2-batch` **2回連続 PASS（10/10 ステップ、`fuguOrViaErrorCount=0`）**:
  - 1回目: `distribution/spikes/evidence/live-test/20261129-174346-raidmap-p2-batch.json`
  - 2回目: `distribution/spikes/evidence/live-test/20261129-174448-raidmap-p2-batch.json`
  - 実測（2回目）: 4ワーカー、`synthMs=1〜7ms`、`avgTickMs=0.42〜1.69ms`（15〜16 ticks、予算 3.00ms）、`totalMs=724〜921ms`。外周・上下＋内部の 5 実マーカー除去、既存チェストの `dirt` 消去＋`LootTable` 復元、在場中再生成の退避帰還、不正 seed 拒否、`/raid leave` 距離 0.0 を確認。
- スクリーンショット証拠: `docs/audits/b130-p2-shots/`（`01-entrance.png` / `02-exit.png` / `03-loot.png` / `04-rebuilt-loot.png`）。
- 本番、playit、秘密、プレイヤーDBは未変更。UAC 昇格操作なし。

---

## 10. P3実装結果（2026-11-29）

### 実装

- 設計メモ: [B-130-P3-DESIGN.md](B-130-P3-DESIGN.md)
- **2〜4階層・水平分離（`RaidCell`, `RaidLayout`, `RaidLayoutGenerator`, `RaidCoordinates`）**: 既定 3 階層（config で 2〜4）、1F 入口 `(0,0,0)` → 最上階出口 `(top, w-1, d-1)`、各階 X+256 水平分離（広幅/高 view-distance 時は `RaidCoordinates.effectiveFloorSeparationX` で自動引き上げ）。全座標計算と inclusive 動的 `WorldBorder` を `RaidCoordinates` に一元化。
- **部屋ごとサイズ可変 8〜25（`RaidRoomSize`, `RaidModuleSynthesizer`）**: 種別ごとの部屋サイズ（通路 8〜12、昇降室 10〜14、戦利品 10〜15、入口/出口 14〜18、分岐 16〜25）をスロット `cellStride=25` 内へ中央配置し、幅 5・内法 3×3 の接続廊下スタブで全サイズ同士を隙間なく連結。内法高さ 4 を確定。階層別スパースクリア `floorClearRegions` を成功時も保持し、階層縮小時の旧階外周/上下マージンまで完全クリア。
- **方向付きエレベーター（`RaidElevatorGraph`, `RaidElevatorService`）**: 1F しゃがみ拒否・2F 上下両方・最上階ジャンプ拒否を厳密分離。着地先 detector＋頭上 2 マス通行確認と共通内部テレポート経由で移動。
- **スキャン/書込分離バッチと `/raid map [floor]`（`RaidBlockBatcher`, `RaidCommand`, `RaidWorldService`）**: `maxBlocksPerTick` を実書込上限・`maxScansPerTick = maxBlocksPerTick * 8` をスキャン上限に分離しつつ毎操作 3.0ms 予算を維持。`/raid map [floor]` は 1-based 階フィルタ＋範囲外/非数値拒否に対応。

### 検証（独立パトロール＋ビルド＋実機2回連続PASS）

- パトロール: [B-130-P3-PATROL.md](../audits/B-130-P3-PATROL.md)（Round 1〜2 完了、**P0: 0 / P1: 0 / P2: 1**）。
- 検証証拠台帳: [B-130-P3-VERIFICATION.md](../audits/B-130-P3-VERIFICATION.md)。
- `:fugu-raid:test` / `:fugu-raid:jar`: **128 / 128 PASS**（[b130-p3-gradle-test.log](../audits/b130-p3-gradle-test.log)、JAR SHA-256 `20B399C6F377AFBAF73A5CBD39ABE8A7F0182E0809EE95922049018470BF2375`）。
- `raidmap-p3-multifloor` **2回連続 PASS（13/13 ステップ、`fuguOrViaErrorCount=0`）**:
  - 1回目: `distribution/spikes/evidence/live-test/20261129-184108-raidmap-p3-multifloor.json`
  - 2回目: `distribution/spikes/evidence/live-test/20261129-184238-raidmap-p3-multifloor.json`
  - 実測（3階層36モジュール・384,552 edits）: 4ワーカー、`synthMs=11〜49ms`、`avgTickMs=1.75〜2.76ms/tick`、初回 `1.75〜2.45秒`・再生成 `0.63〜0.84秒`。27種の可変部屋サイズ（`8x8`〜`22x25`）、1F↔2F(`X=268.5`)↔3F(`X=524.5`) の水平移動＆両端方向拒否、3F出口、10〜14チェスト、3階層マージン実マーカー除去＆既存チェスト再初期化、`/raid map 1`・範囲外拒否、`/raid leave` 距離 0.0 を確認。
- スクリーンショット証拠: `docs/audits/b130-p3-shots/`（5枚: `01-01-floor1-entrance.png` / `02-02-floor1-elevator.png` / `03-03-floor2-room.png` / `04-04-floor3-exit.png` / `05-05-loot-chest.png`）。
- 本番、playit、秘密、プレイヤーDBは未変更。UAC 昇格操作なし。
