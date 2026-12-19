# B-272 main 統合 再パトロール B（potions・crafting 統合差分）

- 実施: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）
- 対象: `git diff 17073a3f HEAD -- fugu-potions/.../AlchemyCauldronManager.java`・`AlchemyCauldronListener.java`・`fugu-crafting/.../BossToolCraftListener.java`、`merge-integration-report.md`
- 基準: HEAD `a58da75e`（main `17073a3f` 取り込み後。監査は `17073a3f..HEAD` および `a58da75e` 本体の差分で実施）

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=1 / P3=1`

### 指摘一覧

1. **[P2] `BossToolCraftListener.java:270-274`** — `try { ActionBarOutbox.show(...) } catch (RuntimeException ignored)` は維持されていたが、`fugu-crafting` は `softdepend: [FuguCore]` で Core 非配置でも動作する設計（`BossProcessingAccess.service()` は `RuntimeException | LinkageError` を捕捉）。Core API クラス不在時は `ActionBarOutbox` 参照で `NoClassDefFoundError` が発生し catch をすり抜けて呼出側へ伝播し得た（全呼出箇所でクラフト抑止は通知前に適用済みのためロックの fail-closed は壊れず、実害は通知喪失＋リスナー例外ログ）。修正案: `catch (RuntimeException | LinkageError ignored)` へ拡張。→ **実装エージェントが修正済み（`:fugu-crafting:test` 169 件 PASS 再確認）**。
2. **[P3] 設計メモ §4.3 / 台帳 §4.5** — owner 一覧に `FuguCrafting`（main 追加の 14 番目）が未追記。識別子は `plugin.yml` の `name: FuguCrafting` と一致。→ **固定正本の設計メモは編集せず、台帳 §4.5・統合レポート・検証記録へ追記済み**。

### 確認済み主要項目

- **Potions main 追加 3 件**: `AlchemyCauldronManager.java:520`（設置不可・RED）・`:1328`（`unlockLock + "（素材返却）"`・RED）・`:1449-1451`（精錬残滓 `unlockMessage(...)`・RED）がすべて `PotionsActionBarCompat.show("FuguPotions", player, ...)` へ置換。Component の文言・色・順序は main 原文と完全一致。`AlchemyCauldronManager`/`Listener` に直接 `ActionBarOutbox` 参照は 0（遅延ロード Link のみ）。`AlchemyCauldronListener` は main 新規送信 0 件で差分は import 1 行＋置換 4 件のみ。
- **Crafting**: `BossToolCraftListener.java:3` に import 追加、`:271` が `ActionBarOutbox.show("FuguCrafting", player, Component.text(BossToolCatalog.LOCKED_MESSAGE, NamedTextColor.YELLOW))` へ置換。クールダウン（2,000ms）・lock 更新順序・文言・色不変。`compileOnly(project(":fugu-core-api"))` あり、コンパイル・テスト通過。
- **main 新機能の保持**: 移行以外の変更 0。最終 numstat は Manager `+36/-35`（import＋35 件＝既存 32＋追加 3）、Listener `+5/-4`、Crafting `+2/-2`（import＋1 件）。§2 の Manager `+33/-32` はマージコミット時点の値として整合。
- **直接送信**: potions は `PotionsActionBarCompat.java:43` の 1 箇所のみ、crafting は 0 件。
- **テスト独立実行**: `:fugu-potions:cleanTest :fugu-potions:test :fugu-crafting:cleanTest :fugu-crafting:test` → BUILD SUCCESSFUL（potions **103 件 / 13 suites**、crafting **169 件 / 31 suites**、failures/errors/skipped すべて 0）。`AlchemyRegionGuardTest.java:399` の記録プロキシは assert 参照なしで挙動不変、`BossToolLevelGateTest.java:59` は定数検証のみ。
