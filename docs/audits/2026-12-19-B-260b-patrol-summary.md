# B-260b 独立パトロール総括（2026-12-19）

対象: `feat/b260b-frozen-villager-noai-recovery`（計画 `2cbb4600`、実装 `f5859083`、シナリオ `973af11b`、ログ `0bda81ba`、追加テスト `8146a6ff`）
パトロールは全 4 体とも **新規 Read-Only セッション**（Ember×3＋SubQ Savant×1）で実施し、ファイル編集は行っていない。

| 観点 | 担当 | 判定 | P0 | P1 | P2 | P3 |
|---|---|---|---|---|---|---|
| A: コード・単体テスト・例外安全・仕様整合 | Ember | **PASS** | 0 | 0 | 4（全てテスト網羅） | 5 |
| B: ライブシナリオ・計画・ハーネス整合 | Ember | **PASS** | 0 | 0 | 3 | 6 |
| C: 保護ルール・差分範囲・計画先行 | Ember | **PASS** | 0 | 0 | 0 | 4 |
| D: 敵対的エッジケース・回帰リスク | SubQ Savant | **PASS** | 0 | 0 | 2 | 7 |

## A（コード・単体テスト）
- 確定仕様①〜⑥（マーカー順序・ロールバック、通常解放/reload/close、アンロード/ロード/有効化復帰、プレイヤーNoAI不触、config/数値不変）すべて準拠を確認。
- PDC ヘルパー 3 種の例外安全、PDC namespace `fugujukebox` が `MobHeadbangFilter` 拒否トークンに非該当であることを確認。
- P2（テストの穴: PDC get/remove 例外、管理中マーカー欠落補完、キー注入経路）は追加テスト 9 件（`8146a6ff`）で反映済み。追加後 **30 suites / 210 tests PASS**、本番コード変更なし。
- P3: 残留 BYTE 1 以外は実害なし、`isValid()` ガードなし、有効化時走査の単体テスト対象外、等（残存課題へ記録）。

## B（ライブシナリオ・計画）
- ハーネス契約（`export budgetMs` / `run(ctx)` / ctx API / evidence JSON）適合、常時 PASS になるゲートなし、Unload/Load 分離不能を冒頭と notes に正直に明記していることを確認。
- P2-1（計画書の実証範囲表現）・P2-2（JAR ステージング手順・`EstimateMinutes`）は計画書 §4 と検証記録へ反映済み。
- P2-3（cleanup の kill/forceload 応答確認と失敗時 note 止まり）は検証済みシナリオを変更しないため残存課題へ記録。`doMobSpawning` 照会は Paper 26.2 で構文不一致（`Incorrect argument`）だが gamerule は未変更のまま。
- P3: スクリーンショット非ゲート、MAIN セルがチャンク境界を跨ぐ、cleanup の準備前失敗時挙動、行商人ライブ未検証、b165 回帰の扱い等。

## C（保護ルール・差分範囲）
- 変更 8 ファイルは許可範囲（`fugu-jukebox` 本体・テスト、新規シナリオ 1 本、B-260b 計画・監査ログ）のみ。他モジュール・他バッチ・B-260 本体計画は非変更。
- `config.yml`・`JukeboxConfig.java`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`pins.json` は差分 0。秘密情報・API キー・webhook の混入なし。人 OP 名はテスト・コードで未使用（Paper 起動時の既存 Duplicate-in-database 警告に 1 件記載があったが、コミットした証跡コピーではマスク済み）。
- 計画書先行コミット、専用 worktree/ブランチ、レーン登録、予約キュー遵守を確認。
- P3: チェックリスト更新タイミング（本総括時点で反映済み）、ログの件数明記（JUnit サマリ追加済み）、レーン登録モジュールに `fugu-companion-fabric` を含むが差分 0、等。

## D（敵対的エッジケース・回帰）
- Paper 26.2 実 JAR を `javap` で確認し、`EntitiesUnloadEvent` 発火→エンティティ保存の順序（通常 `saveAll` はイベント非発火）を確認。
- `MobHeadbangFilter`・他モジュールの PDC 全走査（PetReviveShard / LootingNativeLootPolicy）への影響なし、プレイヤー手動 NoAI 不変を確認。
- P2-1（アンロード復帰後〜非同期保存間の再凍結レース、次回ロード復帰で自己修復）、P2-2（復帰一度失敗時の再試行ギャップ、次回ロード/再起動で再試行）は残存課題へ記録。
- P3: Fake PDC の `get` 欠落時挙動、有効化時走査のテストなし、namespace 定数とプラグイン名由来キーの二重管理、Paper 更新時のイベント順序再確認、マーカー残留個体への後付けプレイヤー NoAI 上書き、有効化走査性能・リスナー常駐。

## 追加パトロール: main 取り込み差分・最終証跡整合（2026-12-19 / Ember・新規 Read-Only）

対象: HEAD `4eeceee7`（main `a6d7721d` を `873084da` で取り込み済み）。判定: **PASS（P0=0 / P1=0、P2=2、P3=4）**。

- **コンフリクト解消の検証**: `873084da` の `FuguJukeboxPlugin.java` で B-260b 側（`FrozenVillagerRecoveryListener` 登録、`recoverFrozenVillagersOnEnable()`、`new MobHeadbangService(..., NamespacedKey)`）と main/B-243a 側（`implements Listener`、`registerEvents(this, this)`、QoL SPI 登録/解除、`onPluginEnable`、egress logging、`enableCompleted`）の両側保持を全文・双方向 diff で確認。main 側の取りこぼし・B-260b 本体の破損なし。
- **証跡照合**: 33 suites / 222 tests、runC/runD の `pass=true`・6/6 steps・`fuguOrViaErrorCount=0`、`jukebox-v2` attempt1/2 の `reportPass=true`・15 steps・14 枚・`serverFuguErrorCount=0`・`restoreOk=true`・CUT04 全値、JAR SHA `4F703E4F…`、slot-3 復元 SHA 3 件が記録と実ファイルで一致。attempt1/2 の `paper.stdout.log` に main 側 `egressProxy bound` / `FuguJukebox enabled mode=STANDALONE` があり、main 取り込み後ビルドの実働を確認。
- **P2 対応**: (1) `errors=1` の帰属を `FuguProposalBridge` の DEVELOPMENT shared secret 行へ訂正、(2) 証跡ログ内の人 OP 名・UUID 2 件を `<redacted-player>` / `<redacted-uuid>` にマスクし関連記述を訂正。
- **P3 注記**: 計画書チェックリストの runC/runD 表記を修正、パトロール A〜D は取り込み前 210 tests 時点で最終 222 tests は追加パトロールで補完、slot-2 の JAR SHA は他レーン使用後の参考履歴、未追跡 `frames-run{1,3,4}` は対象外として未収録。
