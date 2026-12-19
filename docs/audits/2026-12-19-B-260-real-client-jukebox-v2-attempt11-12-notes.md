# B-260 実クライアント `jukebox-v2` attempt11 PASS / attempt12 1ゲート再発の記録（2026-12-19）

## attempt11: 全項目 PASS（初の完全 PASS）
- 実行: slot-2（`res-c70784653a66`, 15:10:19〜15:12:03）、JAR SHA `8F370356…`、FuguMobBridge `enabled:false` 一時設定＋復元 SHA `A0B251FA…` 一致、Jukebox config 復元 SHA `989BD8F4…` 一致、properties/ops SHA 一致、frames `frames-run1`。
- 証跡: `distribution/spikes/evidence/real-client/20261219-151021-slot-2-p48004-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt11.log`
- 結果: `reportPass=True`, status PASS, elapsed 46.6s、**steps 15 件（CUT01〜CUT14 + cleanup_and_verify）全 PASS**、`screenshots=14`、`fuguErrors=0`、EXIT 0。
- 主要メトリクス: `tabRosterCountObserved=2`、`hostDetected/sync3d/sync2d/vanillaDisc/fallbackGui=true`。
- CUT04: `hash01SelfTest=PASS`、`pigUuidNbtApplied=true`、`waveUuidNbtApplied=true`、`waveSeedA=0.0138`/`waveSeedB=0.9934`、`waveExpectedDelayCalmMs=-88.1678`、`waveBestLagCalmTicks=-2`（corr 0.5408）、`waveBestLagHypeTicks=0`（corr 0.5775）、`pigBestLagCalmTicks=-2`（corr 0.399）、`settleCalm/Hype=true`、`yawOffsetApplied=false`、`originalMobSpawning=true`、`mobSpawningDisabledDuringCut04=true`、`waveGateSkipped=false`。全対象個体 OFF pitch 0.0 / ON pitch 22〜45°（hype 30〜49°）、除外 2 体 0.0、health 変化 0。yaw/bodyDrift は生値記録のみ（例 pig_a onCalmYawAmp=135°、wolf 59° 等の AI ノイズを確認）。
- headbangStatusLines: 盛り上がり閾値 0.62 / 位相ずれ幅 90ms / 全 8 グループ ON / テイム済み許可・名前付き村人許可 / 半径 24・上限 32/64。

## attempt12: CUT04 で 1 ゲートのみ失敗（spider Pos 相対ゲートの確率ゆらぎ）
- 実行: slot-2（`res-813c85a23c3c`, 15:12:13〜15:13:44）、同 JAR・同隔離（復元 SHA 一致）、frames `frames-run2`。
- 証跡: `distribution/spikes/evidence/real-client/20261219-151215-slot-2-p42200-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt12.log`
- 結果: `reportPass=False`、CUT04 gates failed **1 件**: `spider horizontal disp ON_CALM exceeds OFF_CALM by >0.5 (relative)`。その他（wave `lag -2 corr 0.34`・hype `lag0 corr 0.7181`・settle・pitch・除外・health・`waveUuidNbtApplied`）は全て PASS。
- 原因: spider は 3x3 セル内をランダム徘徊するため、OFF_CALM 区間で偶然ほぼ静止（`maxDispOffCalm≈0`）、ON_CALM 区間で徘徊すると ON>OFF+0.5 の相対ゲートが確率的に破れる。ハーネスのゲート設計上の不具合（プラグイン・CUT04 機能は正常）。
- 対策（改訂10）: 非 confined（spider/wolf/villager）の Pos 相対ゲートを廃止し、**セル中心からの絶対距離ゲート**（`maxCellOffsetOnCalm/Hype <= halfSize + 1.0`、spider 2.0 / 1x1 1.0）へ変更。セル外への逸脱を検出しつつランダム徘徊で破れない。confined 個体の絶対 0.5 ゲートは維持。`maxDispOnCalm/OffCalm` は診断記録として残す。
