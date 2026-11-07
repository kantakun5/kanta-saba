# B-130 MODULAR RAID — P0/P1

状態: **P0/P1 CLOSED（2026-11-07）。P2未着手。**  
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
| P2 | マルチコア生成、バッチ配置、指標ログ | 未着手 |
| P3 | 2〜4階層、階層分離、サイズ可変 | 未着手 |
| P4 | レイドループ、抽出、死亡、Bags/Auction接続 | 未着手 |
| P5 | 30+モジュール、戦利品表、見た目、ユーザー目視 | 未着手 |

---

## 6. 未決事項

| 論点 | 仮 | 確認 |
|---|---|---|
| 高さ4 | 内法4（床・天井は別） | 要確認 |
| MVPの装備 | 支給装備 | 要確認 |
| 死亡 | 装備ロストなし、戦利品のみ | 要確認 |
| 抽出 | 1〜2ポイント、20分 | 要確認 |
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
