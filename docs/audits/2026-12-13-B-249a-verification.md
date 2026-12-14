# B-247 Verification & Independent Visual QA Report (2026-12-14)

## 1. Scope & Isolation
- **Batch**: B-247 — Mixamo プロモーキャプ → Blender 4.5.17 LTS CLI プレイヤー 13 ボーンモーション刷新パイロット（戦士 5 技）
- **Worktree / Branch**: `C:\fugu-wt\wt-b247-mocap-player-pilot` (`feat/b247-mocap-player-pilot`, HEAD `ffb5b8ee` 不変・未コミット)
- **Changed Surface**:
  - `distribution/combat-studio/mocap-retarget/retarget_player_mocap.py` & `warrior_pilot_manifest.json`
  - 戦士 5 技 JSON × 2 ツリー（`fugu-companion-client/src/main/resources/fugu-companion/motions/warrior_{basic_1,basic_2,basic_3,heavy_combo,cleave}.json` & `distribution/combat-studio/motions/warrior_*.json`、全 5 本バイト同一・BOM なし・非キーフレーム領域はバックアップと 100% 一致）
  - Java ソース変更 **0 件** / `__pycache__`・`*.pyc` **0 件**
- **Untouched Protected Surfaces**: `main`・`slot-1`・ローカル MOD（`%APPDATA%\.minecraft\mods`）・KantaLab・本番サーバー（`26.2 - コピー` / `pins.json`）はいずれも非接触。

## 2. Rollback Backup Integrity
- **Backup Dir**: `C:\Users\12100f\AppData\Local\Temp\opencode\b247-mocap-pilot-backup\20261213-pre-mocap\`
- **Restore Script**: `restore-b247-backup.ps1`（SHA-256 照合付きワンコマンド復元）
- **Independent Check (Patrol-R4-3)**: `backup-manifest.json` 記録の 10/10 JSON ＋ 現行 `FuguCompanion-0.1.6-S9.jar` (`4,587,984` B) すべて SHA-256 完全一致・改竄ゼロ。

## 3. Deterministic Retarget Pipeline & Unit Tests
- **Blender 4.5.17 LTS CLI**: 2 回連続実行で両回 `B247_RESULT PASS`・全 5 技 JSON＋メトリクス SHA-256 完全一致（決定性確認済み）。`verify_clip()` は書込後のディスク上 JSON を再読込して全ゲートを検証。
- **Metrics Report**: [2026-12-13-B-249a-retarget-metrics.json](2026-12-13-B-249a-retarget-metrics.json)

| Clip ID | FBX / Window (30fps) | Mirror | Linear vs SLERP Max | Weapon Step (Euler / SO3) | Peak Frame (Hitbox) | Blade·Forearm (HB / All) | Edge Dot Min (Int / 0.5f) | Root Radial Max | Grounding All-0.5f | SHA-256 (Client = Studio) |
|---|---|---|---|---|---|---|---|---|---|---|
| `warrior_basic_1` | `Great_Sword_Slash_5.fbx` [6,25] | No | `1.20°` | `30.8°` / `48.6°` | `12.5` ∈ `[12,17]` | `0.166` / `0.228` | `0.849` / `0.658` | `0.3248m` | `[-0.0012, +0.0041]m` | `59d92c84…` |
| `warrior_basic_2` | `Two_Hand_Sword_Combo.fbx` [6,34] | No | `1.00°` | `46.7°` / `46.7°` | `14.5` ∈ `[13,19]` | `-0.124` / `0.267` | `0.938` / `0.950` | `0.5482m` | `[-0.0006, +0.0014]m` | `9bb47fb4…` |
| `warrior_basic_3` | `Two_Hand_Sword_Combo.fbx` [34,52] | No | `0.52°` | `24.1°` / `28.1°` | `19.5` ∈ `[19,25]` | `-0.142` / `-0.110` | `0.965` / `0.952` | `0.3717m` | `[-0.0015, +0.0012]m` | `b293b579…` |
| `warrior_heavy_combo` | `Two_Hand_Sword_Combo.fbx` [6,44] | No | `1.60°` | `49.0°` / `47.5°` | `15.5` (hb1), `26.5` (hb2) | `0.071` / `0.152` | `0.842` / `0.885` | `0.5484m` | `[-0.0009, +0.0073]m` | `76b035c5…` |
| `warrior_cleave` | `Two_Hand_Sword_Combo.fbx` [63,77] | Yes (True Mirror) | `1.51°` | `58.8°` / `59.0°` | `16.5` ∈ `[16,22]` | `0.243` / `0.248` | `0.870` / `0.858` (`-Y`) | `0.5482m` | `[-0.0015, +0.0020]m` | `24f7ca56…` |

- **Gradle Tests**: `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --no-daemon` → **`BUILD SUCCESSFUL`**（全 108 クリップ検証・Client/Studio SHA-256 完全一致テスト含む全 PASS）。

## 4. Independent Code / Math / Dynamics Patrol (`meta/muse-ember-1.1#max` × 並列 3 体)
- Rounds 1–3 で検出された全 P0/P1（真ミラー・左乗算・頭部デルタ・線形オイラー補間乖離・回収ウィップ・`cleave` 判定中ライブ化・半径 `0.55m` クランプ・ディスク検証・`__pycache__` 排除）を順次修正。
- **Round 4 最終判定（3 体並列・完全新規セッション・Read-Only）**:
  - `Patrol-R4-1`（数理・`cleave` ライブ判定・半径クランプ・ゲート監査）: **`PASS` (`P0: 0 / P1: 0 / P2: 0`)**
  - `Patrol-R4-2`（0.5F 線形オイラー FK 動態・スイング品質・回帰監査）: **`PASS` (`P0: 0 / P1: 0 / P2: 6`)**
  - `Patrol-R4-3`（git 衛生・バックアップ保全・ディスク検証真実性・契約整合）: **`PASS` (`P0: 0 / P1: 0 / P2: 3`)**

## 5. Real-Client OpenGL Capture (`combat-b241` + `FUGU_BOT_B241_ANIM=1`)
- **Slot**: `slot-2` (`127.0.0.1:1124`, `lease-636b709dd46f` 自動取得・自動解放済)
- **Result**: **`PASS`** — `EXIT=0`, `timedOut=False`, `reportPass=True`, `screenshots=175`（静止画 11 枚＋アニメ連番 164 枚うち `anim-warrior-combo` 60 枚）, `fuguErrors=0`, `serverErrorCount=0`, `libraryErrorCount=0`, `totalSkeletalApplies=760`, `properties` / `ops` SHA-256 復元一致。
- **Saved Evidence (`docs/audits/2026-12-13-B-249a-evidence-shots/`)**:
  - [01-b247-warrior-combo-mocap.webp](2026-12-13-B-249a-evidence-shots/01-b247-warrior-combo-mocap.webp) — After 単体 60F@20fps (`2,314,100` B, `960x540`, RFC 9649 `VP8X ANIM=true`)
  - [02-b247-before-vs-after-warrior-combo.webp](2026-12-13-B-249a-evidence-shots/02-b247-before-vs-after-warrior-combo.webp) — **Before (B-241 手打ち) vs After (B-247 モーキャプ) 並列同期比較** 60F@20fps (`2,783,240` B, `1284x388`, `VP8X ANIM=true`)
  - [zoom-combo-basic1-2-3.png](2026-12-13-B-249a-evidence-shots/keyframes/zoom-combo-basic1-2-3.png) — 3 連コンボ拡大比較シート（`basic_1` f08/f10, `basic_2` f17/f19, `basic_3` f27/f30）
  - [zoom-cleave-4stages.png](2026-12-13-B-249a-evidence-shots/keyframes/zoom-cleave-4stages.png) — `warrior_cleave` 4 段階拡大比較シート（f37/f40/f43/f48）
  - 静止画: [07-warrior-signature-telegraph-hit-clean.png](2026-12-13-B-249a-evidence-shots/07-warrior-signature-telegraph-hit-clean.png) / [08-warrior-vfx-full.png](2026-12-13-B-249a-evidence-shots/08-warrior-vfx-full.png) / [11-phase-c-reticle-combo-hit.png](2026-12-13-B-249a-evidence-shots/11-phase-c-reticle-combo-hit.png)
  - レポート: [report.json](2026-12-13-B-249a-evidence-shots/report.json) / [summary.json](2026-12-13-B-249a-evidence-shots/summary.json)

## 6. Independent Multimodal Visual QA (2 Parallel Gemini 4 Neon High Read-Only Sessions)
- **Visual-QA-A**（`basic_1/2/3` キーフレーム 6 枚＋`11-phase-c-reticle-combo-hit.png`＋`zoom-combo-basic1-2-3.png`）: **`PASS` (`P0: 0 / P1: 0 / P2: 4`)**
  - `warrior_basic_1`: 横薙ぎの腕の伸び・斧シルエット・軌跡の広がりが Before より明確に向上。
  - `warrior_basic_2`: 低い溜めから爆発的な逆袈裟切り上げへ移行（P2: 左方向への体幹傾き/横移動がやや強め）。
  - `warrior_basic_3`: **大幅向上** — Before の不自然な約 1 ブロック宙浮き＆斧めり込みが解消され、しっかり接地した重厚な頭上振りかぶり→大きな金赤スラム叩きつけを実現（P2: 頂点で斧柄が頭頂右端に極軽微に接触）。
- **Visual-QA-B**（`cleave` キーフレーム 4 枚＋`07-clean`＋`08-full`＋`zoom-cleave-4stages.png`）: **`PASS` (`P0: 0 / P1: 0 / P2: 3`, 0 B-247 regressions)**
  - `warrior_cleave`: **最大級の見た目向上** — Before の直立棒立ち＆硬い左腕から、全身の軸回転・ワイドな接地スタンス・水平に振り抜く斧フォロースルー（f43）・自然な構え復帰（f48）へ改善。`07-clean` で斧刃と水平斬撃面の一致・逆折れゼロを確認。P2 はいずれも既存 VFX/HUD 要因（FULL ヘックス遮蔽・スキルバー位置・ダメージ数値とワールド名札の軽微重なり）。

## 7. Honest Coverage & Unverified Live Items
- **実機 OpenGL 目視検証済み（4 / 5 技）**: `warrior_basic_1`, `warrior_basic_2`, `warrior_basic_3`, `warrior_cleave`。
- **実機 OpenGL 未撮影（1 / 5 技）**: `warrior_heavy_combo`（現行 `CombatB241BotScenario` が通常 3 連＋`warrior_cleave` を撮影する設計であり、他レーン競合回避のため Java ソース無改変方針を維持したため。数値 FK 検証・0.5F 線形オイラー検証・2 打分離確認・3 体並列パトロール・Gradle 単体テストはすべて PASS 済み）。
- **手触り（実操作感・1 人称操作時の視界）**: ユーザー比較レビュー承認後に、必要であればローカル検証環境（`slot-1`＋ローカル MOD）で実操作確認を実施予定。
