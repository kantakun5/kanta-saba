# B-260 実クライアント `jukebox-v2` 2 回連続 PASS 記録（attempt13 / attempt14, 2026-12-19）

- 対象 HEAD: `62a90809`（ClientBot `JukeboxV2BotScenario.java`：波ゲート村人ペア・床穴修正・doMobSpawning 隔離・spider Pos 絶対セルゲート含む）＋ Jukebox プラグイン JAR SHA-256 `8F37035694FABE66571BFE54BE8F293D513D8D92C080B0C86948689037C29917`（yaw 振幅 0 フォールバック・改訂6 反映、一時診断ログ revert 済み）。
- 検証スロット隔離（改訂8）: 実行直前のみ slot-2 の `plugins/FuguMobBridge/config.yml` `enabled: true`→`false`（実行後 SHA `A0B251FABB767EA70F23019FCC3F787056D20FEBAE883E62A1D73EADB66EBCF8` 一致復元）、`plugins/FuguJukebox/config.yml` `mode: "gateway"`→`"standalone"`（実行後 SHA `989BD8F42C4FF07D9A1B2146B7252EDAF99D64154EB7C0472D3E2C69356D5F80` 一致復元）。CUT04 中は `gamerule doMobSpawning false`（元値 true 復元）、開始直前残存 crazy/敵対モブ掃除、ceiling/floor は保持。
- 実行: `real-client-test.ps1 -Scenario jukebox-v2 -TimeoutSec 420 -Owner ses_d76648e23ffeNobX5enamhEjoy -Target auto`（予約キュー経由）。

## attempt13（PASS #1）
- slot-2 予約 `res-ce8612687819`、15:15:57〜15:17:40、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt13.log`
- 証跡: `distribution/spikes/evidence/real-client/20261219-151559-slot-2-p30124-jukebox-v2/`、保存先 `docs/audits/2026-12-19-B-260-evidence-shots/attempt13/`、フレーム `.../frames-run3/`
- 結果: `reportPass=True`, status PASS, elapsed 46632ms, **steps 15/15 PASS**（CUT01〜CUT14＋cleanup）、`screenshots=14`, `fuguErrors=0`, EXIT 0、properties/ops SHA 一致、cleanup restored=9 removed=8。
- メトリクス: `tabRosterCountObserved=2`、`hostDetected/sync3d/sync2d/vanillaDisc/fallbackGui=true`。CUT04: `waveUuidNbtApplied=true`、`waveBestLagCalmTicks=-2`（corr 0.5214）、`waveBestLagHypeTicks=0`（corr 0.5586）、`pigBestLagCalmTicks=-3`、`settleCalm/Hype=true`、`yawOffsetApplied=false`、`originalMobSpawning=true`、`mobSpawningDisabledDuringCut04=true`、`hash01SelfTest=PASS`（waveA/waveB 含む）。全対象個体 OFF pitch 0.0、ON_CALM 21〜38°、ON_HYPE 37〜46°、除外 2 体 0.0、health 変化 0、spider cellOffset HYPE 0.8001 / CALM 0.0。

## attempt14（PASS #2 / 2 回連続達成）
- slot-2 予約 `res-7102675056ea`、15:17:51〜15:19:32、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt14.log`
- 証跡: `distribution/spikes/evidence/real-client/20261219-151753-slot-2-p37556-jukebox-v2/`、保存先 `docs/audits/2026-12-19-B-260-evidence-shots/attempt14/`、フレーム `.../frames-run4/`
- 結果: `reportPass=True`, status PASS, elapsed 46752ms, **steps 15/15 PASS**、`screenshots=14`, `fuguErrors=0`, EXIT 0、properties/ops SHA 一致、cleanup restored=9 removed=8。
- メトリクス: `tabRosterCountObserved=2`、`hostDetected/sync3d/sync2d/vanillaDisc/fallbackGui=true`。CUT04: `waveUuidNbtApplied=true`、`waveBestLagCalmTicks=-2`（corr 0.5453）、`waveBestLagHypeTicks=0`（corr 0.5982）、`pigBestLagCalmTicks=-2`（corr 0.3122）、`settleCalm/Hype=true`、`yawOffsetApplied=false`、`originalMobSpawning=true`、`mobSpawningDisabledDuringCut04=true`。全対象個体 OFF pitch 0.0、ON_CALM 15.9〜37.3°、ON_HYPE 37.3〜63.3°、除外 2 体 0.0、health 変化 0、cellOffset 全対象 0.0。

## 証跡（`docs/audits/2026-12-19-B-260-evidence-shots/`）
- `attempt13/`・`attempt14/`: 14 スクリーンショット、`cut04-pertick.csv/json`、`report.json`、`summary.json`、実行ログ、`headbang-status.txt`、`effective-config-mob-headbang.txt`。
- `animated/`: attempt13 の `frames-run3/fugubot1` から切り出した CUT04 ON/OFF フレームの Animated WebP（`cut04-ON_CALM.webp` 45f / `cut04-OFF_CALM.webp` 45f / `cut04-ON_HYPE.webp` 46f / `cut04-OFF_HYPE.webp` 46f、960×638、`libwebp_anim -loop 0 -q:v 78`、ffprobe 確認済み）。
- `frames-run1/`（attempt11 PASS 時）, `frames-run3/`（attempt13), `frames-run4/`（attempt14）を保管。
- 実効 config 値（`/jb headbang status` 出力）: 盛り上がり閾値 0.62 / 位相ずれ幅 90ms / 全 8 グループ ON / テイム済みペット参加 許可 / 名前付き村人・行商人参加 許可（座り・保護 PDC/タグ付き商人 NPC は許可でも除外）/ 半径 24.0m / per-session 上限 32 / global 上限 64/tick。

## 備考
- パトロール F5AC（隔離）、F5AD（床穴）、F5AE（spider Pos ゲート）はすべて PASS。F5AE の P2 2 件（`cellGateNote` の旧文言残存、`maxCellOffset` ゲートが個体特定半径と同値でサンプル不足ゲートによる fail-closed に依存）は非ブロッキングの残存課題として記録。
- 改訂6 の yaw 振幅 0 フォールバックにより、CUT04 の yaw 振幅・分散・体 yaw ドリフトは生値記録のみ（attempt13/14 でも AI ノイズで大きく変動することを確認）。本番の yaw 揺らぎ適用は別承認。
