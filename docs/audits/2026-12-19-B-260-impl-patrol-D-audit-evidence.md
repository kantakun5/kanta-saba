# B-260 実装後 独立パトロール④（検証シナリオ・証跡・完了条件・境界）

- 実施日: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（異種モデル枠 / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75b704d4ffe7c3ODCmqaunLRQ`
- 対象: 実装コミット `3630cff8` のうち `JukeboxV2BotScenario.java`, `b165-jukebox-sync.mjs`, `jukebox-v2-seed.mjs`、計画書 §3.8・§4.4・§5、設計メモ §2.7、再パトロール総括、L1〜L4 報告、gradle ログ、着工承認記録、参照 `FrameCaptureRecorder.java` / `real-client-test.ps1`
- 判定: **VERDICT: FAIL**（P0=0 / **P1=1** / P2=7 / P3=5）

## 重大度別指摘表

### P1（修正必須）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| **P1** | `JukeboxV2BotScenario.java:845-846`（成功条件）, `:863-873`（再召喚）, `:1131-1136`（attempt 別 UUID） | **ブタ再召喚が `|Δseed| >= 0.5` を満たせない。** attempt=1/2/3 の固定 UUID ペアの seed 差を SplitMix64 式で実算すると **0.2075 / 0.2346 / 0.3079**（すべて 0.5 未満）。再召喚は「個体欠落 or UUID 不一致」時のみ発火し、成功条件は diff>=0.5 のため、**再召喚が一度でも走ると 240 tick 後に必ず FAIL** する（再召喚後に再試行条件が false になり回復不能）。さらに成功条件が `pigUuidOk`（UUID NBT の適用成功）に依存するため、UUID NBT が効かない環境では初回から回復不能。自己照合（`:1150-1166`）は attempt=0 のペアしか検査しておらず、この欠陥を検出できない。 | ① attempt ごとの UUID を `|Δseed|>=0.5` になるよう再選定し、自己照合に全 attempt を含める。② `Math.abs(seedA-seedB) < 0.5` も再召喚条件に含める。③ より堅牢には固定 UUID をやめ、召喚後の実測 seed で選定（<0.5 なら kill→再召喚）し、`pigUuidOk` を成功条件から外す。 |

### P2（改善推奨）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | `JukeboxV2BotScenario.java:1181-1202` | `findCut04Mob` は近接のみで同定し、type を見ない。対象個体が欠落すると隣接セルの個体を誤同定し、欠落を検出できずに別個体のデータを採取し得る。 | `spec.summonType` と `e.getType()` の一致でフィルタする（タグが取れない制約は維持）。 |
| P2 | `JukeboxV2BotScenario.java:215-223`, `:1084-1095` | 全セルが**内寸 1×1**。クモ（幅 1.4）は収まらず、押し出し・位置ずれ・サンプル欠落の恐れ。 | 大型種（クモ等）は 3×3 以上、または種別ごとの寸法にする。 |
| P2 | `JukeboxV2BotScenario.java:1641-1651`, `:1512-1551`, `:1570`, `:1711-1728` | OFF 振幅<=1°・ON>OFF の yaw 振幅/分散・40 tick 復帰は、歩行個体（オオカミ・村人）の AI 頭部運動と競合し、実機で落ちやすい。`ON_CALM2` は記録のみでゲートされない（ON→OFF→ON の再開が保証されない）。 | 歩行個体は OFF 基準との相対判定へ分離、`ON_CALM2` にも振幅ゲートを追加。値は「案」なので実機で再調整。 |
| P2 | `b165-jukebox-sync.mjs:2174-2178`, `:2129-2156` | OFF 停止（pitch range<=2）とオオカミ/名前付き村人の `pitchMoving` は AI 頭部運動に依存（false PASS / flake の両方向）。設定不変は pitch の代理指標のみ。 | OFF 後の設定値を settings.json / status で直接確認。ペット・村人は可能なら相対比較。 |
| P2 | `b165-jukebox-sync.mjs:1945-1948` | 計画書が求める「重複セッション・冷キャッシュ/欠損・通常取引とペット行動の対照は単体/CUT04 で担保」の明記がない（ペット・村人・猫の注記のみ）。 | 検証記録に 3 項目の未実施理由と担保先を明記する。 |
| P2 | `jukebox-v2-seed.mjs:677-684` | CUT04 トラックを**全5シナリオ共通**の `tracks.ndjson` に無条件追加。既存 4 シナリオのライブラリ件数が 2→3 に変わる（.viz 自体は不変）。 | jukebox-v2 実行時のみシードするフラグ化を検討。現状維持なら 4 シナリオ回帰を計画どおり実施。 |
| P2 | 完了証跡 | **BOT_HITS=0** の記録がまだ無い（L4 報告は「指揮官側で確認」）。 | JAR エントリ検査結果を `docs/audits/` へ保存。 |

### P3（軽微）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `JukeboxV2BotScenario.java:105` | `CUT04_CAMERA_X` が未使用。 | 削除するか実際に使う。 |
| P3 | `docs/audits/2026-12-19-B-260-gradle-test.log` | BUILD SUCCESSFUL のみでテスト件数（573）が記録されていない。 | 件数入りのコンソール/XML 要約を併記。 |
| P3 | L2/L3 実装報告 | 「コンパイル停止・未実行」の古い状態のまま（最終ログで解消済み）。 | 最終状態への追記。 |
| P3 | `JukeboxV2BotScenario.java:1071-1082` | 時刻クエリ失敗時の復元は `time set day`/`true` フォールバック（報告書に -1/true が残る）。 | 検証記録に明記。 |
| P3 | `JukeboxV2BotScenario.java:87`, `real-client-test.ps1:38` | `HARD_TIMEOUT_MS=360s` に対し `real-client-test.ps1` 既定は jukebox-v2 で 300s。`-TimeoutSec` 未指定だとスクリプト側が先に切る。 | 検証実行記録に `-TimeoutSec 420` を明記（コード注記済み）。 |

## 確認した整合点
- **hash01 複製**: `cut04Hash01` は L1 `MobHeadbangChoreography.hash01` と式完全一致。固定ベクタ独立照合一致（UUID(0,1187)=0.0002778366755777917、UUID(0,18)=0.9991968036544369、RFC4122=0.6349204129498641、zero/null=0.0）。初期ブタ 2 体の差 0.99892 >= 0.5。許容差 1e-12・失敗時即 FAIL。
- **CUT04 区間**: BASELINE_OFF(20)→ON_CALM→OFF_CALM→ON_CALM2→ON_HYPE→OFF_HYPE 各 60 tick、per-tick `xRot/yHeadRot/yBodyRot/Pos/Health` CSV/JSON 保存、区間 epoch ms を report/JSON 記録。calm 5500 開始は calm 区内、hype 32250 開始は安定 [21350,45250] 内。
- **アリーナ**: 屋根付き隔離セル、ブタ 1体1セル（中心間2m）、`PersistenceRequired:1b`、Invulnerable/NoAI 不使用、`time set midnight`＋`doDaylightCycle false` の元値取得・終了時/失敗時復元。召喚個体（ブタ2/ゾンビ/クモ/立ちテイム済みオオカミ/名前付き村人/座り猫/`trader` タグ）と除外理由分離。
- **45 tick フォールスルー廃止**、既存14カット・14枚検証・finally/cleanup 維持、`EXPECTED_SHOTS=14` 不変、`HARD_TIMEOUT_MS=360000`・`-TimeoutSec` 注記あり。
- **Step 7**: `maxPigFall>0.01` を最大 fall_distance<=0.25・Y 変位<=0.25・Health±0.1 へ変更、通常落下を0と断言しない注記、既定 ON 対照、OFF 停止→ON 再開、status 出力、未知引数で設定不変、無敵村人除外、finally の ON 復旧＋タグ kill、outer cleanup タグ追加、Step タイムアウト240s。Step 1〜6/8〜10 非変更。
- **シード**: TRACK1/TRACK2 `.viz`・アルバム・print-json 2トラック不変（`JukeboxSyncListenClientTest` 2件アサート維持）。新キー名は `JukeboxConfig` パスと一致。audio3/viz3 は cleanup 削除、設定・ndjson はバックアップ復元。他4シナリオに厳密件数アサートなし（sub-import は >=4、hud は track1 固定）。
- **境界**: `git diff --name-status 8df60379..3630cff8` は §4.4 対象のみ。STATUS/NEXT-CONTEXT・本番・pins.json・FrameCaptureRecorder・FuguClientBotMod・PlaybackManager・LibraryStore・real-client-test.ps1・他モジュール非変更。FuguJukeboxPlugin は許可2行のみ。コミット境界妥当。
- **未検証の扱い**: 実機・ライブ・実クライアント・Animated WebP・他4シナリオ回帰は L4 報告で未実施明記、計画書 §5 未チェックのまま。検証済み主張なし。

## 実装担当判断メモへの評価
1. 体 yaw ドリフト相対化: 計画書明文の例外はないが Pos の AI 歩行相対比較前例と「案・再確認対象」枠内。生値も report に残る。**受容可（指揮官の明示確認を推奨）**。
2. hype 時波ゲート符号のみ緩和: 期待遅延サブ tick（31.5ms）と整合、lag/相関を証跡に残す。**受容可**。
3. 時刻復元フォールバック: 検証スロット限定、report に -1/true が残り追跡可能。**受容可**。
4. 近接同定（`getTags()` 不在）: `yBodyRot` public 参照はコンパイル成功で裏付け。1個体1セル前提なら許容だが type フィルタ追加を推奨（P2）。
5. `EXPECTED_SHOTS` 14 不変: 新規ショットなしで正しい。

## 確認範囲・未確認点
- 確認: 指定3ファイルの差分全体、参照ファイル（FrameCaptureRecorder 非変更、real-client-test.ps1 の timeout、hash01 式）、`git diff --stat 8c95c460..3630cff8` と名前リスト、計画書 §3.8/§4.4/§5、設計メモ §2.7、再パトロール総括、L1〜L4 報告、gradle ログ、着工承認記録。
- 未確認（実行禁止のため）: 実際のゲーム挙動・実機/ライブ/実クライアント実行、UUID NBT 適用可否、1×1 セル内のクモ挙動、テスト件数573・BOT_HITS=0・他4シナリオ回帰・Animated WebP 生成（未検証のまま。PASS扱いしない）。
