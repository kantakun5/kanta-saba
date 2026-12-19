# B-260 実装レーン L4 修正報告（パトロール④ FAIL 対応）

- 実施日: 2026-12-19
- 担当: `ember-max`（前回 L4 担当セッション `ses_d75c50408ffdMvMFtRLiu4Xi0X` の続き）
- 対象: `JukeboxV2BotScenario.java` / `b165-jukebox-sync.mjs` / `jukebox-v2-seed.mjs` の3ファイルのみ

## P1 修正（ブタ再召喚・UUID 選定）
- パトロール数値を実算で再現（旧 attempt1–3 の差 0.2075/0.2346/0.3079）。推奨③方式へ全面改修。
- **成功条件**: 召喚後にクライアントが実測した UUID 2 体の `|Δseed| >= 0.5` ＋ 全個体存在 ＋ CUT04 トラック再生中。`pigUuidOk`（UUID NBT 適用可否）は成功条件から外し、証跡情報 `pigUuidNbtApplied` として report に記録。
- **再召喚条件**: 15 tick 周期で (a) pig_a 欠落→pig_a のみ再召喚 (b) pig_b 欠落→pig_b のみ再召喚 (c) 両方存在するが `|Δseed| < 0.5`→実測 seedA が中間域 [0.25,0.75] なら pig_a、それ以外（アンカーが極端）は pig_b を kill→再召喚。上限回数なし（候補リスト末尾でクランプ）だが、待機タイムアウト **360 tick**（従来240）で必ず終了（FAIL 時は missing/実測 seed/試行回数/NBT適用有無/再生状態を明示）。回復不能状態を解消。
- **候補 UUID**: pig_a は seed <=0.05 の7候補（先頭 1187=0.00028、他 10/15/30/80/135/152）、pig_b は seed >=0.95 の6候補（先頭 18=0.99920、他 22/36/44/54/93）。任意組み合わせで差 >=0.94 を保証。UUID NBT が効かない環境でも実測判定＋再召喚で収束。
- **自己照合の拡張**: 固定ベクタ照合に加え、全候補の seed 境界（A<=0.05 / B>=0.95）と全 cross ペア最小差（実測 0.94092、閾値 0.5）を検証し report の `hash01SelfTest` に記録。欠陥があれば開始時 FAIL。

## P2/P3 対応
1. `findCut04Mob` 種別フィルタ: `BuiltInRegistries.ENTITY_TYPE` のキーと `spec.summonType` の一致を必須化。検索半径もセル寸法連動 `(halfSize+1)²` に変更し、隣接セル個体の誤同定を防止。
2. クモのセル寸法: `Cut04MobSpec` に `halfSize` を追加。クモのみ 3×3 内寸セル（中心 (10006,9994)）へ移設し、レイアウト・床範囲（x<=10008）・壁/屋根/クリア fills を一般化。ジュークボックス位置（10000,9997）との重なりなしを維持。
3. 歩行個体の相対ゲート分離＋ON_CALM2 ゲート: 静止個体（ブタ/ゾンビ/クモ）は絶対値ゲート（ON>=4°/OFF<=1°）＋ **ON_CALM2 にも >=4° ゲート追加**。歩行個体（オオカミ/村人）は ON vs 対応 OFF の相対比較へ分離し、復帰判定は pitch のみ（yaw は生値記録）。生の振幅・ドリフトは report に残す。
4. 未使用 `CUT04_CAMERA_X` 削除。
5. b165 Step 7: OFF/ON 後に `settings.json` の `mobHeadbangEnabled` を直接読み取り永続化をゲート（ファイルが読めない場合は note のみで素通りさせず記録）。オオカミ/名前付き村人は pitch 軸ゲートである理由（歩行は主に yaw を変動）を note と結果文字列に明記。ハーネス未カバー項目（重複セッション・冷キャッシュ/欠損・通常取引/ペット行動の対照は単体/CUT04 担保）をコメントと `ctx.note` に明記。
6. seed のフラグ化（部分実施）: `real-client-test.ps1` は5シナリオ同一引数で seed を呼ぶため CLI フラグは ps1 側変更なしでは不可能（ps1 編集禁止）。代替として環境変数 `FUGU_SEED_EXCLUDE_CUT04=1` で CUT04 トラック自体（音声/.viz/メディア行/tracks 行）を除外できるスイッチを実装（既定は従来どおり含むため jukebox-v2 は不変）。完全なシナリオ別分離は未対応（呼び出し側が対象外ファイルのため）。

## 未対応（指揮官側の証跡整備）
- `BOT_HITS=0` JAR 検査記録、gradle ログへのテスト件数併記、L2/L3 報告の最終状態追記、時刻フォールバック/`-TimeoutSec` の検証記録明記は `docs/audits/` 側のため未対応（指揮官が `2026-12-19-B-260-test-and-jar-summary.md` 等で整備）。
- 4シナリオ回帰: 既定では CUT04 トラックが共通ライブラリに入るため指揮官の回帰実施（または env 除外の運用判断）が必要。

## 検証結果（実行済み・指揮官が再確認）
- `node --check b165-jukebox-sync.mjs` / `jukebox-v2-seed.mjs`: 両方 exit 0。
- `:fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`: **BUILD SUCCESSFUL**（35s、指揮官ログ `2026-12-19-B-260-gradle-test-l4fix.log`）。
- 候補 UUID の数値検証（Python 独立実算）: A 側最大 seed 0.03316、B 側最小 seed 0.97408、全 cross ペア最小差 **0.94092**（>=0.5 を全組み合わせで満たす）。`print-json` は除外スイッチ時も 2 トラック維持。
- 変更は担当3ファイルのみ（`git diff --stat`: 3ファイル、+248/−80）。docs・他モジュール・禁止ファイル未接触。

## 残課題
- 実機での CUT04/Step 7 実行（予約キュー経由）と Animated WebP 生成、他4シナリオ回帰は指揮官側。
- 再パトロールで歩行個体の相対ゲート境界値・env スイッチの是非が確認対象。
- UUID NBT の実機適用可否は `pigUuidNbtApplied` として残り、効かなくても再召喚ループで回復する設計。
