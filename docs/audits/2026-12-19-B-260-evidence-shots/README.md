# B-260 実クライアント `jukebox-v2` 証跡

- 対象: コミット `62a90809`（ClientBot `JukeboxV2BotScenario.java`）＋ Jukebox プラグイン JAR SHA-256 `8F37035694FABE66571BFE54BE8F293D513D8D92C080B0C86948689037C29917`
- 実行: `real-client-test.ps1 -Scenario jukebox-v2 -TimeoutSec 420 -Owner ses_d76648e23ffeNobX5enamhEjoy -Target auto`（slot-2、検証時のみ FuguJukebox `mode: standalone`・FuguMobBridge `enabled: false` へ一時変更、終了後 SHA-256 一致復元）
- 2 回連続 PASS: **attempt13**（`20261219-151559-slot-2-p30124-jukebox-v2`）・**attempt14**（`20261219-151753-slot-2-p37556-jukebox-v2`）、いずれも `reportPass=True` / steps 15/15 PASS / `screenshots=14` / `fuguErrors=0` / `tabRosterCountObserved=2`。
- 詳細記録: `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt13-14-pass.md`

## 内容
- `attempt13/`・`attempt14/`: 14 スクリーンショット（`01-world-placed-and-hud.png`〜`14-fallback-chest-gui.png`）、`cut04-pertick.csv`、`cut04-pertick.json`（`yawOffsetApplied:false`）、`report.json`、`summary.json`、実行ログ、`headbang-status.txt`（`/jb headbang status` 出力）、`effective-config-mob-headbang.txt`（実行前の原本 `config.yml` から mob-headbang 関連キーを抽出したもの。`mode: "gateway"` 表記だが実行時は検証のため一時的に `standalone` へ変更し終了後に SHA 復元。mob-headbang 関連値は実行時有効値）。
- `animated/`: CUT04 ON/OFF 区間の Animated WebP（attempt13 の `frames-run3/fugubot1` から timing.tsv と segment epoch ms で切り出し、960 幅、`libwebp_anim -loop 0 -q:v 78`）:
  - `cut04-ON_CALM.webp`（45 frames）・`cut04-OFF_CALM.webp`（45 frames）
  - `cut04-ON_HYPE.webp`（46 frames）・`cut04-OFF_HYPE.webp`（46 frames）
- `attempt13/frames-timing-fugubot1.tsv`・`attempt14/frames-timing-fugubot1.tsv`: 各区間のフレーム切り出しに使用した `timing.tsv`。attempt13 には代表フレーム `cut04-ON_CALM-frame190.png` / `cut04-OFF_CALM-frame245.png` も保存。
- 生フレーム: `frames-run1/`（attempt11 PASS 時）、`frames-run3/`（attempt13）、`frames-run4/`（attempt14）の PNG 連番＋`timing.tsv`（`FUGU_BOT_FRAMES_FPS=20` 指定、実測 ~13〜15fps）は容量（各 200MB 超）のため作業ツリー `docs/audits/2026-12-19-B-260-evidence-shots/` にローカル保管し git には追加していない。証跡としては切り出し済み Animated WebP と timing.tsv をコミットしている。
- CUT04 主要結果（attempt13 / attempt14）: `waveBestLagCalmTicks=-2`（corr 0.5214 / 0.5453）、`waveBestLagHypeTicks=0`（corr 0.5586 / 0.5982）、`waveExpectedDelayCalmMs=-88.1678`、`waveSeedA=0.0138`/`waveSeedB=0.9934`、`waveUuidNbtApplied=true`、`pigUuidNbtApplied=true`、`settleCalm/Hype=true`、`originalMobSpawning=true`、`mobSpawningDisabledDuringCut04=true`、`yawOffsetApplied=false`、`hash01SelfTest=PASS`。全対象個体 OFF pitch=0.0、health 変化 0、除外 2 体 pitch=0.0。
