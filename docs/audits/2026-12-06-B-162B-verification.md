# B-162B 検証レポート（コマバトル 60fps Companion 2D 物理回転 UI ＆ B-162 Wave 2 `fugu-combat` 報酬刷新）

- **日付**: 2026-12-06
- **最終判定**: **CLOSED / PASS**
- **ブランチ**: `feat/b176-koma-companion-ui-and-wave2`（worktree 隔離・レーン `ses-b176-koma-ui-wave2`）
- **計画書**: [B-162B-KOMA-BATTLE-COMPANION-UI-AND-WAVE2.md](../batches/B-162B-KOMA-BATTLE-COMPANION-UI-AND-WAVE2.md)

---

## 1. 実装サマリー

1. **Companion 60fps 2D 物理回転コマバトル UI**
   - **プロトコル (`fugu:koma_s2c` `FKM1` v1 / `fugu:koma_c2s` `FKA1` v1, 上限 256 KiB)**: `fugu-mob-bridge` (`KomaWireCodec`, `KomaCompanionBridge`) と `fugu-companion-client` (`KomaProtocolCodec`, `KomaSnapshot`, `KomaAction`, `KomaClientState`) 間でバイト完全互換。
   - **60fps 2D 物理回転＆衝突エンジン (`KomaPhysicsEngine`)**: サーバー確定の `(battleSeed, contenderIds, eliminationOrder, durationMs)` から決定論的に再現。最小外縁離間距離 (`MIN_ACTIVE_SEPARATION = 0.44f`)、12 点先細りリボントレイル、38〜46 衝突火花、2 重衝撃波リング＋スターバースト、敗者コマ段階的場外脱落、勝者外周 72 紙吹雪、`reduceMotion` 対応。
   - **Fabric 26.2 UI (`FuguKomaBattleScreen`, `KomaNetworking`)**: `/menu` 準拠の石造り＆ダークオーク／トウヒ木目すり鉢スタジアム（非ネオン）、全テキスト 1.0x 整数フォント、WCAG AA ティアバッジ、15.5px 八角ブレード回転コマ、最前面非重畳 96px ネームプレート、勝者決定時の動的ヘッダー＆フッター。
   - **バニラ完全互換**: `companion-required: false` 維持。`/loot classic` コマンドおよび画面内「旧GUI」ボタンで既存 54 枠チェスト GUI と同一セッションへ同時参加可能。
2. **`B-162 Wave 2`（`fugu-combat` 報酬刷新）**
   - イカれモブ基礎コイン `30〜60`（旧 `20〜40`）、狩人の証 `+1` 確定 (`crazy.bonus-proofs: 1`)、スキルドロップ確率 `18%`（旧 `12%`）、天井 `12`（旧 `20`）。
   - 協力ハントボスの BOSS 枠スキルドロップ `100%` 確定 (`hunt.guaranteed-boss-skill: true`)、かつ確定ドロップ時に蓄積済みのイカれモブ天井カウンタ（例: `pity=12`）を消費・リセットしない仕様を維持。

---

## 2. 単体テスト（`--rerun-tasks --no-daemon`）

- **ログ**: [2026-12-06-B-162B-gradle-test.log](2026-12-06-B-162B-gradle-test.log)
- **結果**: **659 / 659 PASS**（失敗 0 / エラー 0 / スキップ 0）

| モジュール | テスト数 | 失敗 | エラー | スキップ |
|---|---:|---:|---:|---:|
| `:fugu-mob-bridge:test` | 59 | 0 | 0 | 0 |
| `:fugu-rpg:test` | 106 | 0 | 0 | 0 |
| `:fugu-combat:test` | 159 | 0 | 0 | 0 |
| `:fugu-companion-client:test` | 214 | 0 | 0 | 0 |
| `:fugu-companion-fabric:test` | 121 | 0 | 0 | 0 |
| **合計** | **659** | **0** | **0** | **0** |

---

## 3. 配布 JAR 汚染検査（`clientBot` 隔離）

- 対象: `FuguCompanion-0.1.6-S9.jar` (`2,239,073` bytes)
- `BOT_HITS = 0`（`clientBot` / `FuguClientBotMod` / `BotScenario` 混入なし）
- `JIJ_BOT_HITS = 0`（`META-INF/jars/*.jar` 内にも混入なし）
- `KOMA_ENTRIES = 9`（`dev/fugu/companion/fabric/client/koma/*` 正常同梱）

---

## 4. 独立コードパトロール（`agy-neon`）

- **R1** ([2026-12-06-B-162B-patrol-r1.md](2026-12-06-B-162B-patrol-r1.md)): FAIL（`P0=0 / P1=3 / P2=3`）
  - 全 6 件修正（決戦番号 `(2/1)→(1/1)`、遅延 close の `encounterId` 照合、Hunt Boss 確定スキル時のイカれ天井温存、確定後クリック無効化、`settledHuntBosses` 対称登録、`Items.AIR→CHEST` フォールバック）＋回帰テスト追加。
- **R2** ([2026-12-06-B-162B-patrol-r2.md](2026-12-06-B-162B-patrol-r2.md)): **PASS（`P0=0 / P1=0 / P2=0`）**

---

## 5. 実クライアント OpenGL 自動テスト ＆ 独立 Visual QA

### 5.1 実クライアント OpenGL 連続実行（`real-client-test.ps1 -Scenario koma-battle-ui` / `slot-3`）

- **Run 1** (`20261206-151231-custom-p31388-koma-battle-ui`): **PASS** (`clientExit=0`, `reportPass=True`, `shots=6`, `fuguErrors=0`, `restoreOk=True`)
- **Run 2** (`20261206-151333-custom-p31984-koma-battle-ui`): **PASS** (`clientExit=0`, `reportPass=True`, `shots=6`, `fuguErrors=0`, `restoreOk=True`)

### 5.2 証拠スクリーンショット（6 枚）

1. [01-koma-companion-solo-draft.png](2026-12-06-B-162B-shots/01-koma-companion-solo-draft.png) — 選択フェーズ（ソロ・ホバーツールチップ）
2. [02-koma-companion-multi-contend.png](2026-12-06-B-162B-shots/02-koma-companion-multi-contend.png) — 複数プレイヤー競合（`⚔ 2人競合`・希望者チップ・残り時間バー）
3. [03-koma-companion-spin-clash.png](2026-12-06-B-162B-shots/03-koma-companion-spin-clash.png) — 60fps 2D 物理回転＆中央激突（八角ブレードコマ・リボントレイル・衝撃波・火花・非重畳ネームプレート）
4. [04-koma-companion-victory-confetti.png](2026-12-06-B-162B-shots/04-koma-companion-victory-confetti.png) — 勝者決定＆外周紙吹雪（`★ 勝者決定！`・`★ ライバルコマ が獲得！`）
5. [05-koma-companion-result-board.png](2026-12-06-B-162B-shots/05-koma-companion-result-board.png) — 結果サマリーボード（WCAG AA ティアピル・獲得アイテム＆慰労表示）
6. [06-koma-classic-fallback-chest.png](2026-12-06-B-162B-shots/06-koma-classic-fallback-chest.png) — `/loot classic` フォールバック 54 枠チェスト GUI

### 5.3 独立 Visual QA（`agy-neon` 直接画像査察）

- **R1** ([2026-12-06-B-162B-visual-qa.md](2026-12-06-B-162B-visual-qa.md)): FAIL（`P0=1 / P1=5 / P2=5`）→ 全 P0/P1 および P2 主要項目を修正・再撮影。
- **R2** ([2026-12-06-B-162B-visual-qa.md](2026-12-06-B-162B-visual-qa.md)): **PASS（`P0=0 / P1=0 / P2=4`、新規退行 0）**

---

## 6. 2-Bot 実サーバー統合テスト（`live-test.ps1 -Scenario b162-mob-koma-battle` / `slot-3`）

- **Run 1** (`20261206-151443-custom-p32496-b162-mob-koma-battle.json`): **PASS** (`steps=7/7`, `fuguVia=0`, `restoreOk=True`) — 実サーバーチャットにて `[Combat] 参加報酬: コイン 32 / 戦闘XP +80 / 狩人の証 +1` 確認。
- **Run 2** (`20261206-151605-custom-p28928-b162-mob-koma-battle.json`): **PASS** (`steps=7/7`, `fuguVia=0`, `restoreOk=True`) — 実サーバーチャットにて `[Combat] 参加報酬: コイン 37 / 戦闘XP +80 / 狩人の証 +1` 確認。

---

## 7. 安全境界チェック

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）: **未変更**
- `distribution/client-installer/pins.json`: **未変更**
- 本番 DB / `playerdata` / `bags.yml` / `secrets/`: **未変更**
- `companion-required: false`: **維持**
