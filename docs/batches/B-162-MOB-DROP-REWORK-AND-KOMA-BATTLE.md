# B-162: モブ・ボス報酬刷新＆バスターズ式「コマバトル」ドロップシステム導入

## 1. 状態

- **状態**: Wave 1 **CLOSED**（2026-12-06 `main` 統合完了 / Wave 2 `fugu-combat` は他レーン解放後に追従予定）
- **作業ブランチ**: `feat/b162-mob-drop-koma-battle`（専用 worktree 隔離、`fugu-coord.ps1` レーン登録済み）
- **編成**: 指揮官 Gemini 4 Neon / 爆速実装係 Gemini 4 Hydrogen（並列）/ 独立パトロール Gemini 4 Neon
- **検証証跡**: [検証報告書](../audits/2026-12-06-B-162-verification.md) / [コードパトロール R2 PASS](../audits/2026-12-06-B-162-patrol-r2.md) / [実機 Visual QA R2 PASS](../audits/2026-12-06-B-162-visual-qa.md) / [実機 OpenGL スクショ 7 枚](../audits/2026-12-06-B-162-shots/)

---

## 2. ゴール / 非ゴール

### ゴール
1. **ハズレ感の解消と現物ドロップ重視の報酬刷新**（インフレを抑えつつ遊ぶ動機を最大化）
   - **協力ハントボス（ニッキルム / チョガス）**: 確定コイン `300〜500`、旧「ガチャチケなし 35%」を撤廃し **バスターズ式お宝コマバトル** へ全面移行、MVP にはコマ勝率重み `1.25x` ＋ 確定狩人の証 `+2`。
   - **イカれモブ単体**: ガチャチケ `15%`（ダート〜レア帯）、**専用調整イカれ装備 `2.0%`**（Lv 30〜180・5% 暴走で Lv 200〜450、実用 80%＋珍品 20%、Looting 非増殖）。
   - **イカれパック（4〜7 体密集湧き）**: パック単位の討伐追跡を導入し、**群れ全滅時にミニコマバトル 1 回**を開催（頭目イカれ装備 Lv 150〜500 / 上振れ 600〜900 等）。
   - **RGB モブ（`0.0001%` 維持）**: 出現時 100m 圏内への気配通知を追加。ソロは現行維持（`かんたもりもり` 1＋Looting 最大 +15）＋ 25% で RGB 神域装備（Lv 1200〜2048）、**複数人参加時は全員へ `かんたもりもり` 1 枚確定＋追加束＆RGB 神域装備のコマバトル争奪**。
   - **Wave 2（`fugu-combat`、`B-158` 完了後合流）**: イカれ単体のコイン `30〜60`・狩人の証 `+1` 確定・スキル `18%` / 天井 `12`、協力ハントボスの BOSS スキル `100%` 確定化。
2. **バスターズ式「コマバトル」共通エンジン（案 A：Paper チェスト GUI 先行）**
   - 54 スロット純正風チェスト GUI（非ネオン）でお宝公開 → 20 秒リアルタイム希望選択（希望者ヘッド表示）→ 単独は即確定、重複枠のみ 3×7 盤面で回転・衝突・脱落アニメーション（約 3.5 秒/枠）→ 敗者は残り枠から 10 秒再選択＋敗者慰労（狩人の証 `+1` ＋ コイン `+50`）。
   - ソロ時は 3 候補ドラフト選択。マルチ人数ボーナス（2 人 `+10%` / 3 人 `+20%` / 4 人+ `+35%`、大当たり上限最大 2 枠）。
   - 野外安全配慮（`/loot` チャットクリック起動、ハントのみ安全地帯のため 3 秒後自動オープン）、切断・満杯・再起動時でも絶対ロストしない冪等＆保留配送（`koma-pending.yml` / `/loot claim` / 郵便連携）。

### 非ゴール
- バニラボス（ウィザー / エンドラ / ウォーデン）の新規報酬追加（ユーザー確認により対象外）。
- Companion Mod 側 2D 物理回転コマ UI（Phase 2 として分離、本バッチは Paper チェスト GUI 案 A）。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json` の変更（明示 OK なしでは厳禁）。
- モブ着用の生装備そのままのドロップ（`drop-equipment: false` は維持し、専用安全テーブルで生成）。

---

## 3. ロックした判断（契約・安全制約）

1. **2048LV 準拠＆経済保護契約（絶対厳守）**
   - 専用イカれ装備のエンチャントは `Math.min(255, lv)` をバニラ格納し、255 超は `fugu:enchant_true_<bareKey>`（および互換 `fugu:enchant_true_level` / `fugu:enchant_true_key`）へ書き込む。
   - 全ドロップ専用装備に **`fugu:gacha_prize = (byte) 1`** と **`fugu:crazy_drop_gear = <tier>`** を必ず付与し、`TraderEnchantments` / Minion 自動売却でのエンチャント価格ボーナス悪用を 100% 封鎖する。
   - 事故防止のため **`BINDING_CURSE` / `VANISHING_CURSE` は専用装備プールから完全除外**する。
   - 専用装備および通常イカれ単体チケは **Looting 増殖対象外** とする（RGB ソロ時の Looting 最大 +15 枚のみ現行維持）。
2. **モジュール依存方向（循環依存禁止）**
   - `fugu-core-api` / `fugu-gacha` / `fugu-enchant-bridge` / `fugu-potions` ← `fugu-mob-bridge` ← `fugu-rpg` ← `fugu-combat`。
   - `fugu-mob-bridge` が `KomaBattleService` を Bukkit `ServicesManager` へ登録し、`fugu-rpg` は `softdepend: [FuguMobBridge]`＋隔離ブリッジクラスで呼び出す（未導入時もフォールバック動作）。
   - `FuguPotions`（`PotionItemService`）および `FuguCombat`（`RaidCombatRewardService#grantRaidExtractionBonus`）は反射／隔離ソフト依存ブリッジ経由で安全に利用する。
3. **マルチ安全＆ロスト防止**
   - 参加資格はサバイバル／アドベンチャーかつ実質ダメージ/支援貢献者のみ（クリエイティブ・スペクテイター・AFK 除外）。
   - サーバー停止（`onDisable`）時に進行中コマバトルを即時自動確定・保留保存し、アイテム消失ゼロ・二重付与ゼロを保証する。
   - 作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（`merge` 統合時のみ更新）。

---

## 4. 手順 / レーン分割

他セッション（`B-158` が `fugu-combat` 稼働中）との重複を避ける 2 段階構成で進める。

### Wave 1（非重複レーン：`fugu-mob-bridge` ＋ `fugu-rpg`）
- **Lane 1A（`fugu-mob-bridge`）— 爆速実装係 #1**
  - `dev.fugu.mob.koma.*`: 共通コマバトルエンジン（`KomaTier`, `KomaEntry`, `KomaParticipant`, `KomaBattleRequest`, `KomaBattleService`, `KomaBattleRules`, `KomaBattleGui`, `KomaBattleSession`, `KomaBattleManager`, `KomaRewardDeliverer`, `KomaPendingStore`, `KomaSoftDeps`, `LootCommand`）
  - `dev.fugu.mob.CrazyGearCatalog`: 4 ティア専用イカれ装備（`SINGLE` / `PACK_BOSS` / `HUNT_BOSS` / `RGB_MYTHIC`、珍品 20%、2048LV PDC＋`fugu:gacha_prize`＋呪い除外）
  - `dev.fugu.mob.CrazyPackTracker` / `CrazyMobDropListener` / `CrazyPackSpawner` 拡張: 単体チケ 15%＋専用装備 2%、パック追跡＆全滅ミニコマバトル、OP テスト用 `/loot demo`・`/loot spawnpack`
  - `dev.fugu.mob.RainbowMob*` 拡張: `0.0001%` 維持、100m 気配通知、ソロ 25% RGB 装備、複数人全員もりもり 1 枚確定＋コマバトル
  - `MobBridgeConfig` / `config.yml` / `plugin.yml` 更新＋単体テスト一式
- **Lane 1B（`fugu-rpg`）— 爆速実装係 #2（Lane 1A の SPI 確定後に並列／直列接続）**
  - `fugu-rpg/build.gradle.kts` / `plugin.yml` / `config.yml` 更新（`coin-min: 300`, `coin-max: 500`, `hunt.koma-battle.*`）
  - `HuntTicketTable`: `NONE 35%` 撤廃（フォールバックも最低 `UNCOMMON` 確定）
  - `HuntKomaBridge` / `HuntService`: ハント撃破時に確定コイン（300〜500）＋ MVP 確定証 `+2` ＋ `KomaBattleService`（3 秒後自動オープン・MVP 重み `1.25x`・ニッキルム/チョガス専用装備＆高ランクチケ＆極端ポーション＆狩人の証束）を起動
  - 既存＋新規単体テスト全更新

### Wave 2（`fugu-combat`：`B-158` マージ完了後に合流）
- `CombatConfig` / `config.yml` / `CombatParticipationService`:
  - イカれ単体：コイン `30〜60`、狩人の証 `+1` 確定、スキルドロップ `18%` / 天井 `12`
  - 協力ハントボス：BOSS 枠スキルドロップ `100%` 確定（1 枠）
  - 単体テスト更新＆回帰確認

---

## 5. 完了条件（品質ゲート）

1. **単体テスト全 PASS**: `:fugu-mob-bridge:test`, `:fugu-rpg:test`（Wave 2 時は `:fugu-combat:test` も）全実行し、ログを `docs/audits/2026-12-06-B-162-gradle-test.log` へ保存。
2. **独立パトロール合格**: 実装者とは別の Gemini 4 Neon サブエージェントによる全変更監査（経済悪用・2048LV PDC・二重付与・スレッド安全・再起動ロスト・UI 視認性）を `docs/audits/2026-12-06-B-162-patrol.md` へ記録し、P0/P1 指摘 0 件。
3. **検証スロット（`slot-2`/`slot-3`）ライブテスト 2 回連続 PASS**: 新規 2-Bot シナリオ `b162-mob-koma-battle`（ソロドラフト・2 人コマバトル衝突・イカれ単体/パック・RGB 複数人・ハント報酬）を 2 回連続 PASS ＋ 既存 `hunt-nikillum` / `day-mobs` 回帰 PASS。
4. **実機スクリーンショット証拠（必須）**: 実クライアントで撮影した **① コマバトルお宝選択 GUI、② コマ衝突アリーナ演出、③ 勝敗確定＆受取ログ、④ 専用イカれ装備（2048LV Lore）** のスクリーンショットを `docs/audits/2026-12-06-B-162-shots/` へ保存し、Visual QA 合格後に `docs/audits/2026-12-06-B-162-verification.md` へ総括。
5. **安全な `main` 統合**: `fugu-coord.ps1 acquire -Resources merge -Wait` ＋ `check-main-clean` を通してマージし、本計画書を `CLOSED` 化、`STATUS.md` / `NEXT-CONTEXT.md` 更新、リース解放＆worktree 片付け。
