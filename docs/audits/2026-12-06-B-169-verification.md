# B-169 Verification Report — ペット総合刷新（RPG育成・魂保管＆蘇生・アレイ/ウーパー・Combat誤爆防止・Companion UI＆ミニHUD）

- **バッチ**: `B-169-PET-REBORN-RPG-AND-COMPANION-UI`
- **最終判定**: **CLOSED (PASS)**（2026-12-06 13:04 JST）
- **ブランチ**: `feat/b169-pet-reborn`（`main` B-158/B-159/B-160/B-170 同期済み）
- **対象モジュール（4）**: `fugu-player-ux`, `fugu-combat`, `fugu-companion-client`, `fugu-companion-fabric`

---

## 1. 4モジュール単体テスト・ビルド＆汚染検査

- **実行コマンド**: `.\gradlew.bat :fugu-player-ux:test :fugu-player-ux:jar :fugu-combat:test :fugu-combat:jar :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`
- **ログ**: `docs/audits/2026-12-06-B-169-gradle-test.log`（`BUILD SUCCESSFUL`, `GRADLE_EXIT=0`, 35 tasks executed）

| モジュール | テスト数 | Failure | Error | Skip | 結果 |
|---|---:|---:|---:|---:|---|
| `fugu-player-ux` | 71 | 0 | 0 | 0 | PASS |
| `fugu-combat` | 150 | 0 | 0 | 0 | PASS |
| `fugu-companion-client` | 180 | 0 | 0 | 0 | PASS |
| `fugu-companion-fabric` | 70 | 0 | 0 | 0 | PASS |
| **合計** | **471** | **0** | **0** | **0** | **PASS** |

### ビルド成果物（最終 R2 JAR / SHA-256）

| JAR | サイズ (B) | SHA-256 |
|---|---:|---|
| `FuguPlayerUx-0.1.0-UX.jar` | 378,265 | `b988af1371a31552d560f55cfea856e5631778cb2924d96fba2834ae9c134cfd` |
| `FuguCombat-0.1.0-COMBAT.jar` | 669,736 | `345e4564703a7281b06cb28c3f5c91cafa99903680ee51a5e6f5f7d908b15704` |
| `FuguCompanion-0.1.6-S9.jar` | 1,297,176 | `9ad06c4d8b22b170f690b0b8d4e81a1992341bf452e224e3a266ceae4d03c71f` |

- **Companion JAR `clientBot` 汚染検査**: `BOT_HITS=0`, `JIJ_BOT_HITS=0`（`FuguCompanion-0.1.6-S9.jar` に `clientBot` クラス・テスト依存の混入ゼロ）。

---

## 2. 独立パトロール監査（自己検証なし）

| 監査レーン | 担当モデル | Round 1 | Round 2（最終） | 監査ログ |
|---|---|---|---|---|
| Server (`fugu-player-ux` + `fugu-combat`) | `agy-neon-xhigh` | P0:3 / P1:9 / P2:5 | **PASS (P0:0 / P1:0 / P2:2 → 後続P2も全解消)** | `docs/audits/2026-12-06-B-169-patrol-server.md` |
| Wire Parity & Companion UI | `agy-neon-xhigh` | P0:0 / P1:5 / P2:7 | **PASS (P0:0 / P1:0 / P2:3 → 後続P2も全解消)** | `docs/audits/2026-12-06-B-169-patrol-client.md` |

---

## 3. 2-Bot ライブテスト（`b169-pet-reborn` / `slot-3`）

- **最終 R2 JAR での 2 連続 PASS**（計 4/4 PASS、すべて `fuguVia=0`・`properties/ops` バイト一致・Via JAR 完全削除）:
  - R2 Run #1: `20261206-125948-custom-p40436-b169-pet-reborn.json` — `pass=true`, `steps=7/7`, `fuguVia=0`, `shots=4`
  - R2 Run #2: `20261206-130216-custom-p40708-b169-pet-reborn.json` — `pass=true`, `steps=7/7`, `fuguVia=0`, `shots=4`
- **保存証拠**: `docs/audits/2026-12-06-B-169-evidence-shots/live-test/`（JSON + 4 PNG: `01-27slot-gear-gui.png`, `02-pet-hub-54slot.png`, `03-pet-backpack.png`, `04-pet-revived.png`）
- **実測確認済みステップ（全 7 ステップ）**:
  1. `plugin up`: `FuguPlayerUx enabled | FuguCombat`
  2. `setup platform & owned wolf`: 非オーナー `fugubot2` の Shift+右クリック拒否確認
  3. `27-slot gear GUI + mace + B-160 affix`: 被ダメ `10 -> 7.92`（理論値 `7.92` 完全一致・鉄防具+B-160防御+10%）、メイス与ダメ `4 -> 10`（`+6`）
  4. `Allay & Axolotl contract + /pet classic 54-slot hub`: アレイ・ウーパー契約 PDC 永続化＋54枠ハブ3体表示
  5. `Carry / Backpack / Shift+F`: 抱っこ ON/OFF・背中リュック装着・Shift+F 解除
  6. `Bond XP growth & Friendly-Fire protection`: 戦闘成長 `Lv.1 -> Lv.2`（27枠GUI反映）・飼い主近接誤爆 0 ダメ（`12.08 -> 12.08`）
  7. `Death -> Soul Sanctuary -> Shard Revive & Free Reclaim`: 死亡時地上ドロップ0・魂の控え保護→「魂の結晶」消費完全蘇生（装備3点＆Lv.2維持）→無料装備回収（3点返却）

---

## 4. 実クライアント OpenGL テスト（`pet-ui` / `slot-3`）＆独立マルチモーダル Visual QA

- **最終 R2 JAR での 2 連続 PASS**:
  - R2 Run #1: `20261206-125731-custom-p22116-pet-ui` — `reportPass=True`, `screenshots=7`, `fuguErrors=0`, `elapsed=10667ms`
  - R2 Run #2: `20261206-125830-custom-p19804-pet-ui` — `reportPass=True`, `screenshots=7`, `fuguErrors=0`, `elapsed=10892ms`
- **保存証拠**: `docs/audits/2026-12-06-B-169-evidence-shots/real-client/`（全 7 OpenGL PNG + `report.json` + `summary.json`）
  - `01-pet-hud-world.png`（左上ミニHUD `ポチ Lv.12` / `ルナ Lv.8`）
  - `02-pet-terminal-overview.png`（石造り端末 442×256 概要タブ・4タブ・行動4+操作7ボタン）
  - `03-pet-terminal-gear.png`（装備タブ・日本語アイテム名・付加効果合計・チェスト画面ボタン）
  - `04-pet-terminal-skill.png`（スキルタブ・絆Lv12 XPゲージ・パッシブRank2/4・Lv5/10/15/20 4段マイルストーン一覧）
  - `05-pet-terminal-soul.png`（魂タブ・ミケ Lv.6・保管装備・結晶×3石インセット・蘇生/回収/手放す）
  - `06-pet-gear-chest.png`（27スロット Paper チェスト装備 GUI・`#3F3F3F` タイトル）
  - `07-pet-hub-classic.png`（54スロット Paper `/pet classic` 管理ハブ・`#3F3F3F` タイトル）
- **独立マルチモーダル Visual QA（`claude-opus-5-5-high` 全 7 枚直接視認）**:
  - Round 1: `FAIL (P0:0 / P1:7 / P2:18)` → 全 7 件の P1（1.0x日本語フォント・日本語装備名・4段マイルストーン一覧・WCAG AA >=4.5:1 濃色インク・魂タブ専用ツールチップ・両チェストタイトル `#3F3F3F`）＋主要 P2 を修正＆再撮影
  - Round 2: **PASS (`P0: 0 / P1: 0 / P2: 13`)** — 全 7 件の P1 解消・退行 0 を確認（`docs/audits/2026-12-06-B-169-visual-qa.md`）

---

## 5. 安全性・原状復旧チェック

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番プレイヤーデータ: **未接触（変更ゼロ）**
- 検証スロット（`slot-1`, `slot-3`）: 検証前バックアップから原状復旧済み・全リース解放＆余剰予約キャンセル済み
- `companion-required: false` 維持（非 Mod / `/pet classic` 54/27 枠 GUI 完備）
- UAC / 管理者昇格: **0 回**
