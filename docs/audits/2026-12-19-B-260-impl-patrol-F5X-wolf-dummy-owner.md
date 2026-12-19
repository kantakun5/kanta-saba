# B-260 独立パトロール F5X（ClientBot CUT04 狼ダミー Owner・cleanup 復帰・撮影待ち）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d73465df7ffeWbvtcmGqmzJE8k`）
- 対象: コミット `df863a6e`（`JukeboxV2BotScenario.java` のみ）
- 判定: **PASS（P0=0 / P1=0 / P2=1 / P3=1）**

## 重大度別指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P0 | — | なし | — |
| P1 | — | なし。F5W P1（狼 `FollowOwnerGoal`）は解消 | — |
| P2 | `JukeboxV2BotScenario.java:105,110,1036-1048,1735-1779` | F5W P2 残存。settle 実効窓は約 52 tick で計画書 §3.8「40 tick 以内」と定義ずれ。隔離後も RandomLookAroundGoal 等の AI ノイズと ON_CALM 体 yaw ドリフトの帰属は静的判定不能。 | attempt4 の `cut04-pertick.csv` 実測で判定。ドリフト残存時は計画書 §3.5 フォールバック（yaw 振幅 0）へ。 |
| P3 | `JukeboxV2BotScenario.java:2811` | cleanup のホスト復帰 tp が座標ハードコード（`CUT04_HOST_ORIGINAL_TP` と同座標だが facing なし）。機能欠陥ではない。 | 余裕があれば定数再利用。 |

## javap で確認できた整合点（slot-2 paper-26.2.jar）

- `TamableAnimal.readAdditionalSaveData`: `Owner` 参照が非 null なら `DATA_OWNERUUID_ID` 設定＋`setTame(true,false)`。`[I;0,0,0,260260]` は旧形式 int 配列 UUID として解決でき、非接続 UUID でも Owner 参照・テイム済みフラグは保持される。
- `CraftTameableAnimal.isTamed()` → `handle.isTame()`、`getOwnerUniqueId()` → `getOwnerUUID()` は UUID をそのまま返す（未接続でも非 null）。プラグイン `MobHeadbangService.java:825` の `isTamed() || getOwnerUniqueId()!=null` を満たす。
- `Sitting:0b` → `isSitting()=false` で `MobHeadbangFilter.java:130` の座りハード除外を回避、テイム緩和側は従来どおり。
- `FollowOwnerGoal.canUse`: 最初に `tamable.getOwner()` を取り null なら即 false。未接続ダミーは `EntityReference.getLivingEntity` が null → 追従・テレポート不発（オフライン所有者の通常のテイム済み狼と等価）。
- `cat_excluded` は従来どおり接続中クライアント offline UUID＋`Sitting:1b` で `FollowOwnerGoal.canUse=false`・座り除外継続。
- cleanup tp は独立 try/catch 内で後続 cleanup の実行・順序を阻害せず、正常系でも同一座標の再送で無害。
- `tickCut04Shot` の `tickWait=8` はディスパッチャが `runTick` を呼ばないため再入なし。撮影後遠隔復帰→OFF_HYPE＋settle 10 tick 不変。
- `git show df863a6e` の Java 差分は 3 ハンクのみ。観測位置・settle 10 tick・ゲート値・EXPECTED_SHOTS=14・HARD_TIMEOUT_MS=360000・CSV/JSON 書式・ホスト制御ファイル・CUT01〜14 は不変。新規 import・checked 例外なし。

## 未確認点

- attempt4 実測: 狼がセル内に留まること、settle 実効窓と AI ノイズ、ON_CALM 体 yaw ドリフトの帰属。

## 状態

- attempt4 を slot-3 予約 `res-edec841db4d7`（14:23:38〜）で 14:23:45 開始予定としてスケジュール済み。
