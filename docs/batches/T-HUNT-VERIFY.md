# T — ハント未確認分をボットで潰す

状態: **CLOSED**（2026-10-10）。自動項目はライブテスト PASS。目視は [VISUAL-CHECKS](../ops/VISUAL-CHECKS.md)。  
実装は **このファイルを渡したサブエージェント** で行う。  
進捗正本: [STATUS.md](../STATUS.md) / 使い方: `docs/ops/LIVE-TEST.md`（T-LIVE-HARNESS で作る）

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**触らない**） |

検証ハントのバッチが「コードはあるが実機未確認」のまま 5 本開いている。人が入っていた確認を、ライブテスト基盤のシナリオで回して PASS / FAIL を付ける。見た目だけは自動判定しない。

## 対象（開いている完了条件）

| バッチ | 自動で見る | 目視に回す |
|--------|-----------|-----------|
| [HUNT-SKILL-REBUILD](HUNT-SKILL-REBUILD.md) | 囮中に地割れ／棘が狩人を向く。醸造で雄叫びの鈍足・弱体が消える。応急の次の着弾が減る | — |
| [HUNT-CHOGATH](HUNT-CHOGATH.md) | 撃破で `death` が出てから精算（ログ順） | 静止時に T ポーズにならない |
| [HUNT-COMBAT-ALIGN](HUNT-COMBAT-ALIGN.md)（nikillum） | 通常殴りで削られない。技中に AI 停止。回転中に円へ戻ると痛い。眷属が LM 日付スケールを受けない | のこ 2 振りがモーション 2 回に見える |
| [HUNT-AIM-BLINK](HUNT-AIM-BLINK.md)（nikillum） | のこ／ビームがプレイヤー方向。12 ブロック超で着地予告 → 接近。足元崩しで着地キャンセル | — |
| [HUNT-NIKILLUM-FX](HUNT-NIKILLUM-FX.md) | 判定・回避の読みが変わらない（上の判定シナリオが通ること） | 予告と着弾が派手 |

## ゴール

1. `scenarios/hunt-skills.mjs`（chogath）と `scenarios/hunt-nikillum.mjs`（nikillum）が `live-test.ps1` で PASS する。
2. 各バッチの自動判定できる完了条件に結果を書く。目視項目は `docs/ops/VISUAL-CHECKS.md` に 1 本にまとめる（何を・どこで・何秒見るか）。
3. FAIL が出たら、その場で直さず **FAIL の内容と再現手順を報告して止まる**（修正は別バッチとして親が計画する）。

## 非ゴール

- ボス技・ダメージ・半径・CD のチューニング
- 本番、min-players を 3 に戻す、プレイヤー DB
- 見た目の自動判定（スクリーンショット等）
- 失敗したハント挙動の修正

## ロックした判断

| 項目 | 判断 |
|------|------|
| 観測 | ボスの技選択と被ダメはいまログに出ない。`fugu-rpg` に **`hunt.debug-log`（既定 `false`）** を足し、true のときだけ 1 行ログを出す: 技開始（kit / move / 狙った player / 中心座標 / blink 有無）、着弾（move / player / raw / dealt / 応急・支え等の補正）、技中 AI 状態、キャンセル（急所・足元崩し）、眷属スポーン（LM 除外タグ）。**挙動は一切変えない** |
| debug-log の有効化 | ハーネスが実行中だけ検証の `plugins\FuguRpg\config.yml` を退避・書き換え・バイト一致で復元（server.properties と同じ扱い）。repo の既定 config は false のまま |
| 技の強制 | 強制コマンドは足さない。自然に出るのを待つ。形態は RCON の vanilla `damage @e[tag=fugu_hunt_boss,limit=1] <n>` で HP を削って進める |
| ボットの生存 | RCON で `effect give` の再生・即時回復を使ってよい。耐性（resistance）は被ダメ判定を歪めるので **付けない**。判定は debug-log の raw / dealt で行う |
| 職 | ボット自身が `/jobs join Hunter` 等 → `/jobskill bind 1 <職>` → `/js1`。足りなければ RCON で op を一時付与し finally で外す |
| 囮の判定 | 狩人ボットを遠く、別ボットを近くに置き、囮中の地割れ／棘の狙いが狩人であることをログで確認。囮なしの対照も 1 回取る |
| 応急の判定 | 同じ技の着弾で、応急あり dealt ≒ raw × 0.35、なし dealt ≒ raw |
| 撃破順 | `hunt death clip chogath` のログ行が、報酬ブロードキャストより前 |
| 結果の書き方 | 自動 PASS の完了条件は `[x]` に「（ライブテスト 日付 evidence ファイル名）」を付ける。全自動項目が PASS かつ残りが目視だけのバッチは **CLOSED（目視残: VISUAL-CHECKS）** にする |
| ビルド | `:fugu-rpg:test :fugu-rpg:jar`、`live-test.ps1 -Stage` で検証へ（`-StageNext` 固定） |

## 手順

1. `hunt.debug-log` を `fugu-rpg` に追加（ログ追加のみ）。単体テストで「false なら出ない」を確認
2. `live-test.ps1` に「実行中だけ書き換える config」を宣言できる仕組み（シナリオ側から指定）を足す。復元はバイト一致
3. `hunt-skills.mjs`: 囮（対照あり）→ 応急（対照あり）→ 形態 2 まで削って雄叫び → 醸造の解毒 → 撃破 → death と精算の順
4. `hunt-nikillum.mjs`: 通常殴り無効 → 技中 AI 停止 → のこ／ビームの向き → 12 ブロック超で blink → 足元崩しで blink キャンセル → 回転中の再侵入ダメージ → 眷属の LM 除外
5. 2 シナリオを各 2 回回す（ボスの技は乱数なので、出なかった技はタイムアウトではなく「未観測」として報告し、回数を増やして再試行は 3 回まで）
6. 各バッチの完了条件更新、`docs/ops/VISUAL-CHECKS.md`、STATUS

## 完了条件

- [x] `hunt.debug-log` が既定 false、false で 1 行も出ない（単体テスト `HuntDebugTest`）
- [x] 2 シナリオが PASS（evidence JSON あり）（ライブテスト 2026-10-10 `20261010-160445-hunt-skills.json`, `20261010-160823-hunt-skills.json`, `20261010-155129-hunt-nikillum.json`, `20261010-155404-hunt-nikillum.json`）
- [x] 上表の自動項目がすべて PASS / FAIL / 未観測のどれかで記録（すべて PASS。目視 3 件は VISUAL-CHECKS）
- [x] 実行後 `server.properties` と `FuguRpg/config.yml` が実行前とバイト一致（各実行の harness `propertiesByteMatch` / `configByteMatch` が true。検証 config は `30fdfd0f42d9ad4ead9afd7a116a917bd98b9cf4333b72d55062bb467d82c623`）
- [x] `docs/ops/VISUAL-CHECKS.md` がある
- [x] 本番未変更。プレイヤー DB 未コピー（本番 jar / config / hunt-state の SHA-256 は 2026-08-21 のまま）

## 実装チャットへの依頼文

```text
docs/batches/T-HUNT-VERIFY.md に従って、検証ハントの未確認項目をライブテストで潰して。
プラグインに足してよいのは hunt.debug-log（既定 false、ログのみ）だけ。挙動は変えない。
FAIL が出たら直さずに再現手順つきで報告して止まる。本番は触らない。
終わったら各 HUNT-* バッチの完了条件と VISUAL-CHECKS.md と STATUS を更新して。
```
