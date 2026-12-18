# B-233b N-* gate fixture（併存拒否用テストプラグイン）

`FuguEnchantBridge` 名の正常有効化専用 fixture。`run-gate-rejections.ps1` が隔離 WorkDir のコピー済み Paper ランタイム（`libraries` 内の paper-api / Kyori / JetBrains annotations / Guava）に対して実行時コンパイルし、WorkDir の `runtime\FuguEnchantBridge-0.1.0-gate-fixture.jar` としてパッケージする（層1外・WorkDir内のみ）。

- `plugin.yml`: プラグイン名 `FuguEnchantBridge`（`FuguBlocks` の softdepend 対象）、main は `dev.fugu.blocks.harness.gatefixture.FuguEnchantBridgeGateFixture`。
- `onEnable` は `GATE_COEXIST_FIXTURE_ENABLED` をログ出力するのみ（サービス登録・コマンド・書込なし）。
- 使用ケース: `C-DENY-OUTER-01`（外側 O4 併存拒否）／`C-DENY-INNER-01`（内側 rank3 併存拒否、ロード順実測）。
- `N-INNER-03` 用の壊れた JAR（`FuguEnchantBridge-broken.jar`）は本ディレクトリのソースからは生成せず、ランナーが WorkDir 内で最小 `plugin.yml`（main クラス欠落）から生成する。
