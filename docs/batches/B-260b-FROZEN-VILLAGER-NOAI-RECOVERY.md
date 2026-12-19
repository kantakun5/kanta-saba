# B-260b: ジュークボックス×モブのヘッドバン — 凍結村人・行商人の NoAI 残留復帰（次スライス）

- **状態**: `実装中`（2026-12-19 計画作成・ユーザー仕様確認済み）
- **作成日**: 2026-12-19
- **親バッチ**: [B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md](B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md)（§3.5 改訂4/5 の「PDC マーカー＋ロード時復帰は次スライス候補」）
- **作業ブランチ**: `feat/b260b-frozen-villager-noai-recovery`
- **レーン**: `ses_d76648e23ffeNobX5enamhEjoy`
- **対象モジュール**: `fugu-jukebox`（本体・テスト）、`distribution/live-test/scenarios`（新規ライブシナリオ）、`docs`
- **保護ルール**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、本番プレイヤー DB/`playerdata`/`bags.yml`、`distribution/client-installer/pins.json`、本番 Gateway/playit 設定、`secrets/`・API キー・webhook URL、`ai-worker/`、人 OP 名 5 名、他レーン計画書・成果物、作業ブランチ上の `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は非接触。
- **数値・挙動変更なし**: B-260 の確定数値（hype 0.62・spread 90ms・yaw ±18° 計算／適用 0・hop 0.18・8 グループ・config 12 キー）は変更しない。新規 config キーも追加しない。

## 1. 背景 / 目的

- B-260 改訂4/5 では、名前付き村人・行商人（`Villager` / `WanderingTrader` かつ `customName != null`）を頭部適用のために一時凍結（`setAI(false)`）し、未適用 tick・`reloadConfig`（許可 OFF）・`close()` で `setAI(true)` により解放する。
- ただし凍結中にチャンクアンロードやサーバークラッシュが発生すると解放処理が届かず、`NoAI` がエンティティ NBT に残留し得る（B-260 計画書 §3.5 に暫定許容・次スライス候補として記録済み）。
- 本スライスは PDC マーカーを凍結管理の目印として付与し、通常解放に加えてチャンクアンロード時・再ロード時・プラグイン有効化時に AI を復帰させマーカーを除去する。数値・演出・config・クライアント契約は変更しない。

## 2. 確定仕様（2026-12-19 ユーザー確認済み）

1. **対象**: ジュークボックスが凍結した名前付き村人・行商人のみ。プレイヤーが手動で付けた NoAI（マーカーなし）には触れない。
2. **マーカー**: PDC キー `fugujukebox:headbang_frozen_noai`（`PersistentDataType.BYTE`、値 `1`）。
   - 凍結時（未管理モブへの `setAI(false)` 直前）に書き込む。マーカー書込み失敗時は凍結しない（AI は触らない）。
   - `setAI(false)` 失敗時はマーカーを除去し、記録しない（従来の例外安全を維持）。既管理個体の再凍結（外部で AI が戻された場合）でもマーカーを確認・再付与する。
   - PDC namespace `fugujukebox` は `MobHeadbangFilter` の拒否トークンに該当せず、マーカー付き凍結個体も従来どおり eligible に維持される（回帰テストで担保）。
3. **通常解放**: `setAI(true)` 成功後にマーカーを削除する。`setAI(true)` 失敗時は従来どおり記録を残して再試行（マーカー維持）。マーカー削除失敗時も記録を残して次 tick 再試行する（AI 復帰済みでも安全側）。
   - 参照解決できない／無効なエンティティは記録のみ削除し、マーカーは残す（後述のロード時復帰に委ねる）。
4. **チャンクアンロード時**（`EntitiesUnloadEvent`）: マーカー付きモブの AI を復帰しマーカーを削除してから保存させる（通常アンロードで NoAI を残さない）。失敗時はマーカー維持。
5. **チャンクロード時**（`EntitiesLoadEvent`）および**プラグイン有効化時**（全ワールドの読込済みエンティティ走査）: マーカー付きモブを検出して `setAI(true)`＋マーカー削除。`frozenVillagers` に stale な記録があれば除去する。失敗時はマーカーを維持し、次回ロード／有効化で再試行する。
6. **config・数値・UI・コマンド**: config キー追加なし、既存 12 キー・確定数値・演出・コマンド・Companion 契約は不変。

## 3. 実装設計

- `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/MobHeadbangService.java`
  - マーカー定数（namespace `fugujukebox`、key `headbang_frozen_noai`、BYTE `1`）と PDC 読み書きヘルパー。
  - `freezeVillager(...)`: マーカー付与→`setAI(false)` の順で適用し、失敗時のロールバックを実施。
  - `releaseFrozenVillagers(...)`: `setAI(true)` 成功後にマーカー削除。削除失敗時は記録を残して再試行。
  - `recoverLoadedEntities(Collection<? extends Entity>)`（および有効化時走査用ヘルパー）: マーカー付きモブを `setAI(true)`＋マーカー削除し、対応する `frozenVillagers` 記録を除去。マーカーなし（プレイヤー設定 NoAI を含む）には一切触れない。
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/FrozenVillagerRecoveryListener.java`（新規）
  - `@EventHandler onEntitiesLoad(EntitiesLoadEvent)` → `recoverLoadedEntities(event.getEntities())`
  - `@EventHandler onEntitiesUnload(EntitiesUnloadEvent)` → マーカー付きモブの復帰＋マーカー削除＋記録除去
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/FuguJukeboxPlugin.java`
  - リスナー登録（`EntitiesLoadEvent` / `EntitiesUnloadEvent`）と、有効化時の読込済みエンティティ走査（クラッシュ後の既ロード個体向け）。
- **変更しないファイル**: `JukeboxConfig.java`、`resources/config.yml`、`fugu-companion-fabric/**`、他モジュール、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`。

## 4. テスト・検証計画

1. **単体テスト**（`fugu-jukebox` 全実行）:
   - `FakeMobState` の PDC を実マップ対応に拡張し、`MobHeadbangServiceTest` に次を追加:
     - 凍結でマーカー付与＋AI OFF、マーカー書込み失敗で未凍結、`setAI(false)` 失敗でマーカーロールバック
     - 通常解放・empty tick・`reloadConfig`（OFF）・`close()` で AI 復帰＋マーカー削除
     - 参照不能／無効個体の解放は記録のみ削除しマーカー残置
     - `recoverLoadedEntities`: マーカー付き個体の AI 復帰＋マーカー削除＋stale 記録除去、マーカーなし個体（プレイヤー NoAI）不変、`setAI(true)` 失敗時はマーカー維持
     - アンロード復帰処理（マーカー付き個体の復帰・マーカーなし不変）
     - マーカー付き凍結個体が `MobHeadbangFilter` で従来どおり eligible であること
   - `FrozenVillagerRecoveryListenerTest`（新規）: Load/Unload イベント委譲（Proxy イベント）を確認。
   - コマンド: `:fugu-jukebox:test --no-daemon`（必要に応じ `--rerun-tasks`）、`node --check` 対象シナリオ。
2. **2-Bot ライブ検証**（新規 `distribution/live-test/scenarios/b260b-frozen-villager-recovery.mjs`、検証スロットで **2 回連続 PASS**）:
   - 遠方チャンクに PDC マーカー＋`NoAI:1b` の名前付き村人を配置し、プレイヤー/BOT の移動でチャンクアンロード→`EntitiesUnloadEvent` により AI 復帰＋マーカー消去を確認。
   - サーバー再起動を挟める場合は、マーカー＋NoAI を残したまま再起動し、有効化時走査／`EntitiesLoadEvent` で AI 復帰＋マーカー消去を確認。
   - 実行前後のスロット config / ファイル SHA-256 復元、lease 解放。
3. **回帰検証**:
   - 実クライアント `jukebox-v2` **2 回連続 PASS**（凍結ライフサイクル・CUT04 を含む既存シナリオの回帰）。
   - 既存 `b165-jukebox-sync` は必要に応じ 1 回 PASS を確認。
4. **独立パトロール**（Read-Only・新規セッション 4 体: Ember×3＋SubQ×1）:
   - A: コード・テスト・例外安全・計画整合、B: ライブ証跡・SHA 復元、C: 保護ルール・差分範囲、D: 仕様漏れ・エッジケース。全員 P0=0/P1=0 で合格。
5. **完了条件**:
   - 単体テスト全 PASS、ライブ 2 回連続 PASS、`jukebox-v2` 回帰 2 回連続 PASS、独立パトロール合格。
   - 証跡・検証記録を `docs/audits/2026-12-19-B-260b-*.md` に保存し、本計画書を `CLOSED PASS` 化。
   - main 統合は `fugu-coord.ps1 acquire -Resources merge -Wait` と `check-main-clean` を通し、他レーン成果物・保護対象に触れない。

## 5. 完了チェックリスト

- [ ] 計画書先行コミット（本ファイル）
- [ ] 実装（`MobHeadbangService` / `FrozenVillagerRecoveryListener` / `FuguJukeboxPlugin`）
- [ ] 単体テスト追加＋`fugu-jukebox` 全テスト PASS
- [ ] 新規ライブシナリオ 2 回連続 PASS＋証跡保存
- [ ] 実クライアント `jukebox-v2` 回帰 2 回連続 PASS
- [ ] 独立パトロール 4 観点 P0=0/P1=0
- [ ] 検証記録・最終サマリ保存、計画書 CLOSED PASS 化
- [ ] main 統合（merge リース・check-main-clean・統合記録）
