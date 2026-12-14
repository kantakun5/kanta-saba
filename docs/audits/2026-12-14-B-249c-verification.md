# Batch B-249c Verification Report: 暗殺者（アサシン）主力戦闘 16 技 Mixamo プロモーキャプ全面移行

- **Date**: 2026-12-14
- **Branch / Worktree**: `feat/b249c-mocap-assassin-full` (`C:\fugu-wt\wt-b249c-mocap-assassin-full`)
- **Plan**: [B-249c-MOCAP-ASSASSIN-FULL.md](../batches/B-249c-MOCAP-ASSASSIN-FULL.md)
- **Machine Metrics**: [2026-12-14-B-249c-retarget-metrics.json](2026-12-14-B-249c-retarget-metrics.json)
- **Backup (Immutable)**: `C:\Users\12100f\AppData\Local\Temp\opencode\b249c-mocap-assassin-backup\20261214-pre-mocap\`（32/32 JSON SHA-256 完全保全確認済）
- **Verdict**: **PASS**（異種混成・独立 4 体並列パトロール Round 2 全 4 体 PASS・全 `P0: 0 / P1: 0` ＋ 実機 OpenGL `combat-b241` PASS ＋ 独立目視 Visual QA PASS `0/0/0`）

## 1. 変更範囲・非破壊保証
- 変更ファイル: `distribution/combat-studio/mocap-retarget/retarget_player_mocap.py`（片手短剣 `DAGGER` 向け 9 プロファイル追加）、`distribution/combat-studio/mocap-retarget/assassin_full_manifest.json`（新規）、対象 16 技 × 2 ツリー（Client / Studio 計 32 JSON）、計画書・メトリクス・検証書・証拠 PNG 4 枚のみ。
- `.java` 変更 **0 件**、`B-249a`（5 技）・`B-249b`（10 技）計 15 技 × 2 ツリー 30 JSON 差分 **0 件**、`assassin_dodge` / `assassin_just_dodge` 差分 **0 件**、`__pycache__` / `*.pyc` **0 件**、本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。

## 2. 決定性・単体テスト・数値ゲート（全 16 技ディスク再計算）
- **Blender 4.5.17 LTS CLI 2 回連続実行**: 両回 `PASS`、全 16 技 × 2 ツリー（32 JSON）の SHA-256 バイト完全一致、Client/Studio 一致、UTF-8 BOM なし、非キーフレーム 100% バックアップ一致。
- **Gradle 単体テスト**: `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --no-daemon` → **BUILD SUCCESSFUL**。
- **0.5F 線形オイラー独立再計算（全 16 技）**:
  - 13 ボーン全整数キー（`ease="linear"`）、`±180°` 不連続 `0 件`、SLERP 乖離最大 `4.03°`（上限 `10.0°`）、終端 SO(3) レスト角 `0.0000°`、純ヒンジ 4 部位 `|ry|=|rz|=0.0000°`、肘 `rx <= 0°`・膝 `rx >= 0°`（メトリクス全 16 技 `forearmRxMax=0`・`shinRxMin=0`）、F0 SO(3) 上限 `115°` 内、`blade·forearm` 非干渉全技適合。
  - 多段技 5 技（2 段: `basic_3` / `heavy_combo` / `ult`、3 段: `flurry` / `ult_evolved`）は全判定窓内に切っ先ピーク＋窓間に速度谷を保持。特に `assassin_flurry` は Wave 2 で `recStart=34`（窓 3 が 100% ライブモーション）、3 窓ピーク `[1.0970, 0.6339, 0.4862]`、窓間谷比 `0.5965@18.5F` / `0.0616@28.5F`、SLERP `2.186°`、接地誤差 `0.0089m`、`blade·forearm` `0.2309`、edge dot `0.7460` を独立再計算で小数 4 桁一致確認。
  - 跳躍技 `assassin_plunge`（`one_hand_jump_slam`）: 接地離陸→実跳躍→着地接地→床非貫通（`minFootY >= -0.015m`）の 4 条件をすべて達成。
  - 非跳躍 15 技: 全 0.5F で接地誤差 `[-0.015, +0.015]m`、root 半径上限（`one_hand_dash` `<= 0.85m` / 他 `<= 0.55m`）を全技達成。
  - ユーティリティ 2 技（`assassin_smoke` / `assassin_detonate`）: アクションピークが判定窓内（`smoke` `19.5F ∈ [15,20]`、`detonate` `20.5F ∈ [17,24]`）、`windup < hitbox`、`recovery <= 1.5×hitbox` を達成。

## 3. 異種混成・独立 4 体並列パトロール（`meta/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）
- **Round 1**: Patrol-1 FAIL（P1: 1、計画書の早期 `CLOSED` 表記）、Patrol-2 PASS（`0/0/4`）、Patrol-3 PASS（`0/0/0`）、Patrol-4（SubQ Savant 1.4）FAIL（P1: 1 共通＋異種視点で `assassin_flurry` の recovery 重複＆範囲外アンカー `dst49`・manifest 記述矛盾を検出）→ Wave 2 で全 P1＋主要 P2 を一括是正。
- **Round 2（最終）**:
  - **Patrol-B249c-R2-1（Muse Ember 1.1・計画書/ヒンジ/manifest/非破壊）**: **PASS**（`P0: 0 / P1: 0 / P2: 1`）
  - **Patrol-B249c-R2-2（Muse Ember 1.1・`assassin_flurry` 0.5F 動態＆全 16 技非回帰）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）
  - **Patrol-B249c-R2-3（Muse Ember 1.1・git 衛生/バックアップ 32 JSON/Client-Studio 一致）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）
  - **Patrol-B249c-R2-4（SubQ Savant 1.4・異種クロス監査・`flurry` ライブ窓＆全 16 技独立再検算）**: **PASS**（`P0: 0 / P1: 0 / P2: 2`）

## 4. 実機 OpenGL 検証＆独立目視 Visual QA
- **実行**: `real-client-test.ps1 -Scenario combat-b241 -Target auto -Owner ses-b249c-mocap-assassin-full`（`slot-2`、リース解放済）→ **PASS**（`EXIT 0`、`reportPass=True`、`screenshots=11`、`libraryErrorCount=0`、`fuguErrors=0`、`serverErrorCount=0`、properties/ops SHA-256 復元一致）。全 108 モーション（新 16 技含む）のランタイム正常読込・解析および暗殺者スタンス/歩行・戦士 `B-249a/b` 無回帰を確認。
- **保存証拠**:
  - [03-stance-assassin-aura-walk.png](2026-12-14-B-249c-evidence-shots/03-stance-assassin-aura-walk.png)
  - [07-warrior-signature-telegraph-hit-clean.png](2026-12-14-B-249c-evidence-shots/07-warrior-signature-telegraph-hit-clean.png)
  - [08-warrior-vfx-full.png](2026-12-14-B-249c-evidence-shots/08-warrior-vfx-full.png)
  - [11-phase-c-reticle-combo-hit.png](2026-12-14-B-249c-evidence-shots/11-phase-c-reticle-combo-hit.png)
- **独立目視 Visual QA（`gemini-4-neon-high`・Read-Only）**: **PASS**（`P0: 0 / P1: 0 / P2: 0` — 暗殺者の前傾スタンス・オフハンド短剣把持・オーラ・HUD、および戦士/コンボショットすべて関節破綻・床貫通・武器貫通・HUD 崩れなし）。
- **未撮影範囲の明示**: Java ClientBot 無改変方針のため、新 16 技それぞれの実機 OpenGL 個別再生スクリーンショットは未撮影（実機 OpenGL 全 108 クリップ読込 `libraryErrorCount=0` ＋ 0.5F 線形オイラー独立 FK 再計算 ＋ 異種 4 体パトロール全 PASS により検証済。最終手触り確認はローカル実機試遊で実施）。
