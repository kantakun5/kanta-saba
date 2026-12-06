# B-162B: コマバトル 60fps Companion 2D 物理回転 UI ＆ B-162 Wave 2（`fugu-combat` 報酬刷新）

## 1. 状態

- **状態**: CLOSED（2026-12-06 PASS — 単体 659/659 PASS・Code Patrol R2 PASS〔P0=0/P1=0/P2=0〕・Visual QA R2 PASS〔P0=0/P1=0〕・実クライアント OpenGL 2 回連続 PASS・2-Bot Live 2 回連続 PASS）
- **作業ブランチ**: `feat/b176-koma-companion-ui-and-wave2`（専用 worktree 隔離、`fugu-coord.ps1` レーン `ses-b176-koma-ui-wave2` 登録済み）
- **ユーザー確定事項**: 案 A（Companion 60fps 2D 物理回転コマバトル UI・`/menu` 準拠の石造り＆木目スタジアム・非ネオン・`/loot classic` フォールバック）＋ `B-162 Wave 2`（`fugu-combat` 報酬刷新）同時実施
- **編成**: 指揮官 Gemini 4 Neon / 実装係 Gemini 4 Hydrogen（4 レーン並列）/ 独立パトロール＆Visual QA Gemini 4 Neon

---

## 2. ゴール / 非ゴール

### ゴール
1. **Companion 60fps 2D 物理回転コマバトル UI（`FuguKomaBattleScreen`）**
   - **プロトコル（双方向・最大 256KB・厳格境界チェック）**:
     - S2C `fugu:koma_s2c`（マジック `FKM1` v1）: セッション状態・参加者一覧・お宝一覧（素材キー・グロウ・Lore・コイン/証/チケ/スキル）・進行中決戦の決定論シード＆脱落順・結果サマリー
     - C2S `fugu:koma_c2s`（マジック `FKA1` v1）: `SELECT` / `CANCEL` / `CLASSIC` / `CLOSE`
   - **60fps 2D 物理回転＆衝突エンジン（`KomaPhysicsEngine`・純 Java・ヘッドレス単体テスト完備）**:
     - サーバー確定の `(battleSeed, contenderIds, eliminationOrder, durationMs)` から決定論再現（チート不可・全員同期）
     - 4 フェーズ演出（投入＆高速軌道周回 → 中央衝突×3〜4 回〔45ms ヒットストップ・減衰画面揺れ・火花バースト・衝撃波リング・衝突 SE〕→ 敗者コマふらつき＆場外吹っ飛び脱落 → 勝者中央フィニッシュ＆紙吹雪バースト）
     - `FovClientSettings.reduceMotion()`（動きを減らす）完全準拠
   - **デザイン（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠・非ネオン）**:
     - `McGuiChrome` 石パネル＋トウヒ/ダークオーク木目ヘッダー＆円形すり鉢スタジアム盤面
     - お宝選択画面（ティア別カード・実 `ItemStack` アイコン・ホバー詳細ツールチップ・希望者アバター/MVP バッジ・10 名超ページング・残り時間バー・`旧GUI` 切替）
     - 決戦画面（左・中央 60fps 円形スタジアム＋回転八角ブレードコマ＆プレイヤー顔/識別エンブレム、右・争奪お宝ショーケース＆参加者ステータス）
     - 結果サマリー画面（獲得一覧＋敗者慰労表示）
   - **非 Mod（バニラ）完全互換**:
     - `companion-required: false` 維持。Companion 未導入者および `/loot classic` 指定者は既存 54 枠チェスト GUI で同一セッションへ同時参加可能。
2. **`B-162 Wave 2`（`fugu-combat` モブ・ハントボス報酬刷新）**:
   - イカれモブ単体: 基礎コイン `20〜40` → **`30〜60`**、狩人の証 **`+1` 確定**（`crazy.bonus-proofs: 1`）、スキルドロップ確率 `12%` → **`18%`**、天井 `20` → **`12`**
   - 協力ハントボス: BOSS 枠スキルドロップ **`100%` 確定**（`hunt.guaranteed-boss-skill: true`、通常のイカれ天井カウンタは消費しない）

### 非ゴール
- ワールド内 3D Display Entity コマバトル（案 B は非選択）
- 既存チェスト GUI の 2tick 改造（案 A 選択のためチェスト GUI は現行互換維持）
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番 DB の変更

---

## 3. レーン分割（並列実装）

- **Lane A（`fugu-companion-client`）**: `dev.fugu.companion.client.koma.*`（`KomaSnapshot` / `KomaAction` / `KomaProtocolCodec` / `KomaClientState` / `KomaPhysicsEngine` / `KomaLayoutMath` ＋ 単体テスト）
- **Lane B（`fugu-mob-bridge`）**: `KomaWireCodec`（`FKM1`/`FKA1` v1 バイト互換）・`KomaCompanionBridge`・`KomaBattleSession`/`KomaBattleManager`/`LootCommand`（`/loot classic` 追加・Companion 自動検出＆同期・4.2 秒決戦尺調整）＋ 単体テスト
- **Lane C（`fugu-combat`・Wave 2）**: `CombatConfig` / `config.yml` / `CombatParticipationService` ＋ 単体テスト
- **Lane D（`fugu-companion-fabric`、Lane A 完了後）**: `KomaNetworking` / `FuguKomaBattleScreen` / `FuguCompanionClient` 最小フック / `src/clientBot` 隔離 `KomaBattleUiBotScenario`（本番 JAR 混入 0 件保証）

---

## 4. 完了条件（品質ゲート）

1. 全 4 モジュール単体テスト全 PASS（`:fugu-mob-bridge:test :fugu-combat:test :fugu-companion-client:test :fugu-companion-fabric:test --rerun-tasks`）＋ `FuguCompanion-0.1.6-S9.jar` ビルド＆`BOT_HITS=0` / `JIJ_BOT_HITS=0` 確認＆`%APPDATA%\.minecraft\mods\` 配置。
2. 独立コードパトロール（Gemini 4 Neon）合格（`P0=0 / P1=0`）。
3. 検証スロット 2-Bot ライブテスト `b162-mob-koma-battle` 2 回連続 PASS（非 Mod 互換＋Wave 2 コイン/証確認）＋ 回帰 PASS。
4. 実クライアント OpenGL 検証 `real-client-test.ps1 -Scenario koma-battle-ui` 2 回連続 PASS ＋ 6 枚以上スクショ取得（ソロ選択・マルチ競合・**60fps 回転衝突コマ**・**脱落/勝者フィニッシュ**・結果画面・`/loot classic` 互換）＋ 独立 Visual QA 合格（`P0=0 / P1=0`）。
5. `main` 安全統合（`ses-b168` 完了後にリベース＋`merge` リース経由統合）・`STATUS.md` / `NEXT-CONTEXT.md` 更新・リース解放＆片付け。
