# B-190: レイド 4 ボス 3D モデル＆モーション刷新（案 A）＋ 協力ハント（`/hunt`）ガッツリ大刷新

## 1. 状態

- **状態**: **CLOSED（PASS）**（2026-12-06）
- **作業ブランチ**: `feat/b190-boss-models-hunt-overhaul`（専用 worktree 隔離・`fugu-coord.ps1` レーン `ses-b190-boss-models-hunt` 登録済み）
- **ユーザー確定事項**: 案 A（レイド 4 ボスの専用 3D `.bbmodel` ＆技連動モーション刷新）＋ 協力ハント（`/hunt`）ガッツリ大刷新（新 3D ボス 2 体＋固有 4 技・専用円形コロシアム自動生成・54 枠ボス選択 GUI・人数連動 HP スケール・専用イカれ装備＆60fps コマバトル完全連携）
- **編成**: 指揮官 Gemini 4 Neon / 実装係 Gemini 4 Hydrogen（4 レーン並列）/ 独立パトロール＆Visual QA Gemini 4 Neon

---

## 2. ゴール / 非ゴール

### ゴール
1. **単一ソース 3D ボス `.bbmodel` ＆キーフレームアニメーション生成パイプライン（`distribution/boss-models/` → `distribution/configs/bettermodel/models/`）**
   - BetterModel 3.4.1 完全互換（`format_version: 4.10`、256×256 ゼロ重複 Box-UV ピクセルアート、発光部位 `light_emission`、多関節ボーン階層、複数アニメーションクリップ）の **全 6 体オリジナル 3D ボス** を生成＆多角度プレビュー検証シート出力。
   - 協力ハント新ボス 2 体: `ignis_rex.bbmodel`（紅蓮竜帝・イグニスレックス）、`glacies_mech.bbmodel`（氷結機神・グラキエス）
   - レイド 4 固有ボス: `raid_iron_warden.bbmodel`（アイアン・ウォーデン）、`raid_arch_lich.bbmodel`（アーク・リッチ）、`raid_forge_titan.bbmodel`（フォージ・タイタン）、`raid_void_sovereign.bbmodel`（ヴォイド・ソヴリン）
2. **協力ハント（`/hunt`・`fugu-rpg`）ガッツリ大刷新**
   - **全 4 ボス体制**: 既存 `ニッキルム`・`チョガス` に加え、`紅蓮竜帝・イグニスレックス`（`flame_sweep` / `tail_whip` / `meteor_stomp` / `inferno_nova`）・`氷結機神・グラキエス`（`frost_lance` / `cryo_prison` / `blizzard_ring` / `absolute_zero`）を追加し、3 フェーズ技ローテ・予兆・専用モーション・12 職カウンター連携・撃破モーション（`death`, `holdLast=true`）を実装。
   - **常設「協力ハント専用コロシアム（`fugu_hunt_arena`）」自動生成**: OP の `/hunt arena here` 未設定でも `/hunt join` で即入場可能（破壊保護・落下防止・終了/離脱 `/hunt leave` で入場前座標へ安全帰還・既存 `/hunt arena here` 完全互換＋`/hunt arena colosseum` 切替）。
   - **54 枠 `/menu` 準拠ボス選択＆攻略ガイド GUI**: 4 ボス選択カード（固有 4 技＆フェーズ攻略・推奨人数・報酬予告・60fps コマバトル連動）、人数連動ダイナミック HP スケール。
3. **案 A：レイド 4 ボス BetterModel 3D モデル＆モーション連動（`fugu-raid`）**
   - `RaidBetterModel`（BetterModel 3.4.1 リフレクション連携・未導入時は従来バニラ姿へ安全フォールバック）を新設。
   - `RaidBossService` 全技・ブレイク・Phase 2・撃破タイミングで専用クリップ再生（`slam` / `attack` / `cast` / `summon` / `overheat` / `blink_slash`〔`snap`/`resync` 込み〕/ `void_pull` / `phase2` / `stun` / `death`）。
4. **専用イカれ装備拡張（`fugu-mob-bridge`）**
   - `CrazyGearCatalog` に新ハントボス 2 体専用装備 4 種（`HUNT_BOSS` ティア・2048LV PDC・`fugu:gacha_prize=1`・呪いゼロ）を追加。

### 非ゴール
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番 DB の変更
- 既存 `nikillum.bbmodel` / `chogath.bbmodel` の破壊的変更

---

## 3. 並列レーン分割

- **Lane 1 (`distribution/boss-models`)**: 6 体 3D ボス `.bbmodel` ＆多角度プレビュー生成パイプライン＋自動整合検証
- **Lane 2 (`fugu-rpg`)**: 新ハントボス 2 体（4 技＆モーション）・自動生成コロシアム・54 枠ボス選択 GUI・人数連動 HP スケール＋単体テスト
- **Lane 3 (`fugu-raid`)**: `RaidBetterModel` ＋ `RaidBossService` 4 ボス技連動モーション＋単体テスト
- **Lane 4 (`fugu-mob-bridge`)**: `CrazyGearCatalog` 新ハントボス専用装備 4 種＋単体テスト

---

## 4. 追加確定事項（Visual QA R1 後のユーザー確定）

- **案 1A**: B-190 新ボス（`ignis_rex` / `glacies_mech`）は開幕初期雑魚 `0` 体（ボス単体演出）とし、途中召喚の眷属ゾンビにはテーマ防具（紅蓮／氷結・ドロップ率 `0.0f`）を装備。
- **案 2A**: テスト用 `v未導入` 更新通知は `clientBot` 側でクリアし、`MoneyHudOverlay.java` は非接触を維持。
- **HUD 編集エディタ対応**: レイド HUD（`RAID_HUD`「レイドHUD」）およびレイドボスバナー（`RAID_BANNER`「レイドボス」）を `CombatHudLayout` / `CombatClientSettings` / `CombatHudLayoutScreen` / 外部 `/menu` HUD エディタ共通契約（`measure*Base`, `render*At`, `render*PreviewAt`, `setExternalEditorSuppressed`）へ完全対応。

---

## 5. 受け入れ基準・最終検証結果（すべて PASS）

- **6 体 3D `.bbmodel` ＆多角度プレビュー**: `ignis_rex` (59c/7a), `glacies_mech` (64c/7a), `raid_iron_warden` (48c/6a), `raid_arch_lich` (48c/6a), `raid_forge_titan` (50c/6a), `raid_void_sovereign` (57c/7a) — UV 重複 0・BetterModel 3.4.1 実サーバーロードエラー 0 件。
- **単体テスト（`--rerun-tasks`）**: **863/863 PASS**（`fugu-rpg` 124 / `fugu-raid` 413 / `fugu-mob-bridge` 62 / `fugu-companion-client` 264、`FuguCompanion` `BOT_HITS=0 / JIJ_BOT_HITS=0`、ログ: [2026-12-06-B-190-gradle-test.log](../audits/2026-12-06-B-190-gradle-test.log)）。
- **独立コードパトロール**: R1 → R2 **PASS（`P0=0 / P1=0`）** → R3 **PASS（`P0=0 / P1=0`）**（[patrol-r3.md](../audits/2026-12-06-B-190-patrol-r3.md)）。
- **実機 OpenGL 2 回連続検証（`boss-models`）**: RUN 1（7/7 枚 `fuguErrors=0`）＆ RUN 2（7/7 枚 `fuguErrors=0`）連続 PASS。
- **独立 Visual QA**: R1 (`4/11/10`) → R2 (`2/3/7`) → **R3 PASS（`P0=0 / P1=0 / P2=5`）**、全 9 枚（実機 OpenGL 7 枚＋プレビューシート 2 枚・6 モデルすべて `0/0/0`）合格（[visual-qa-r3.md](../audits/2026-12-06-B-190-visual-qa-r3.md) / [shots](../audits/2026-12-06-B-190-shots/)）。
