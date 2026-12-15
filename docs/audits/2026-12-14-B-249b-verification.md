# Batch B-249b Verification Report: 戦士残り主力戦闘 10 技 Mixamo プロモーキャプ全面移行

- **Date**: 2026-12-14
- **Branch / Worktree**: `feat/b249b-mocap-warrior-full` (`C:\fugu-wt\wt-b249b-mocap-warrior-full`)
- **Plan**: [B-249b-MOCAP-WARRIOR-FULL.md](../batches/B-249b-MOCAP-WARRIOR-FULL.md)
- **Machine Metrics**: [2026-12-14-B-249b-retarget-metrics.json](2026-12-14-B-249b-retarget-metrics.json)
- **Backup (Immutable)**: `C:\Users\12100f\AppData\Local\Temp\opencode\b249b-mocap-warrior-backup\20261214-pre-mocap\`（20/20 JSON SHA-256 完全保全確認済）
- **Verdict**: **PASS**（独立 3 体並列パトロール Round 2 全 3 体 `0/0/0` PASS ＋ 実機 OpenGL `combat-b241` PASS ＋ 独立目視 Visual QA PASS）

## 1. 変更範囲・非破壊保証
- 変更ファイル: `distribution/combat-studio/mocap-retarget/retarget_player_mocap.py`（マルチマニフェスト CLI＋プロファイルゲート拡張）、`distribution/combat-studio/mocap-retarget/warrior_full_manifest.json`（新規）、対象 10 技 × 2 ツリー（Client / Studio 計 20 JSON）、計画書・メトリクス・検証書・証拠 PNG 3 枚のみ。
- `.java` 変更 **0 件**、`B-249a` パイロット 5 技 JSON 差分 **0 件**、`__pycache__` / `*.pyc` **0 件**、本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。

## 2. 決定性・単体テスト・数値ゲート（全 10 技ディスク再計算）
- **Blender 4.5.17 LTS CLI 2 回連続実行**: 両回 `PASS`、全 10 技 × 2 ツリー（20 JSON）の SHA-256 バイト完全一致、Client/Studio 一致、UTF-8 BOM なし、非キーフレーム 100% バックアップ一致。
- **Gradle 単体テスト**: `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --no-daemon` → **BUILD SUCCESSFUL**。
- **0.5F 線形オイラー独立再計算（全 10 技）**:
  - SLERP 乖離最大 `3.277°`（`dash_attack`・上限 `10.0°`）、`±180°` 不連続 `0 件`、終端 SO(3) レスト角 `0.00°`、純ヒンジ 4 部位 `|ry|=|rz|=0.000°`、肘 `rx <= 0°`・膝 `rx >= 0°`、F0 SO(3) 最大 `103.32°`（`plunge`・上限 `115°`）、blade·forearm 判定窓最大 `0.2483`。
  - 跳躍 2 技の接地離陸・実跳躍・着地接地・床非貫通:
    - `warrior_slam`: F0 `0.0000m`、離陸前 `0–9.0F` 接地（maxAbs `0.0057m`）、頂点 `0.3274m @18.0F`、着地 `25.0F–` 接地（maxAbs `0.0055m`）、全域 min `-0.0055m`、切っ先ピーク `25.5F ∈ [25,33]`、edgeMin `0.796`。
    - `warrior_plunge`: F0 `+0.0001m`、離陸前 `0–7.0F` 接地（maxAbs `0.0116m`）、頂点 `0.3223m @13.0F`、着地 `19.0F–` 接地（maxAbs `0.0035m`）、全域 min `-0.0035m`、切っ先ピーク `20.5F ∈ [19,26]`、edgeMin `0.854`。
  - 非跳躍 8 技: 全 0.5F 接地誤差 `[-0.015, +0.015]m`（最大 `0.0071m` = `charge`）、半径上限 `charge=0.8430m <= 0.85m` / `dash_attack=0.7513m <= 0.85m` / 他 6 技 `<= 0.55m`。

## 3. 独立 3 体並列パトロール（`meta/muse-ember-1.1#max` × 3）
- **Round 1**: Patrol-1 FAIL（P1: 2、`whirlwind.identity` 不一致・`warcry` 免除未宣言）、Patrol-2 FAIL（P1: 1、`slam`/`plunge` の F0 空中出現）、Patrol-3 PASS（`0/0/2`）→ Wave 2 で全 P1＋主要 P2 を修正。
- **Round 2（最終）**:
  - **Patrol-B249b-R2-1（数理・ゲート・文書整合・厳密 CLI）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）
  - **Patrol-B249b-R2-2（0.5F 動態・`slam`/`plunge` 接地離陸・全 10 技無回帰）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）
  - **Patrol-B249b-R2-3（git 衛生・バックアップ・Client/Studio・ディスク検証）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）

## 4. 実機 OpenGL 検証＆独立目視 Visual QA
- **実行**: `real-client-test.ps1 -Scenario combat-b241 -Target auto -Owner ses-b249b-mocap-warrior-full`（`slot-2`、リース解放済）→ **PASS**（`EXIT 0`、`reportPass=True`、`screenshots=11`、`libraryErrorCount=0`、`fuguErrors=0`、`serverErrorCount=0`、properties/ops SHA-256 復元一致）。全 108 モーション（新 10 技含む）のランタイム正常読込・解析および戦士実機描画無回帰を確認。
- **保存証拠**:
  - [07-warrior-signature-telegraph-hit-clean.png](2026-12-14-B-249b-evidence-shots/07-warrior-signature-telegraph-hit-clean.png)
  - [08-warrior-vfx-full.png](2026-12-14-B-249b-evidence-shots/08-warrior-vfx-full.png)
  - [11-phase-c-reticle-combo-hit.png](2026-12-14-B-249b-evidence-shots/11-phase-c-reticle-combo-hit.png)
- **独立目視 Visual QA（`gemini-4-neon-high`・Read-Only）**: **PASS**（`P0: 0 / P1: 0 / P2: 1` — キャラ描画破綻・四肢ねじれ・床貫通・武器/トレイル異常・2D HUD 崩れなし。P2 は 1 人称 2.4m 至近距離でのかかし 3D ホログラム投影見切れのみ）。
- **未撮影範囲の明示**: Java ClientBot 無改変方針のため、新 10 技それぞれの実機 OpenGL 個別再生スクリーンショットは未撮影（実機 OpenGL 全 108 クリップ読込 `libraryErrorCount=0` ＋ 0.5F 線形オイラー独立 FK 再計算 ＋ 3 体パトロール全 `0/0/0` PASS により検証済。最終手触り確認はローカル実機試遊で実施）。
