# B-272 独立再パトロール B（fugu-core-plugin 配線修正確認）

- 実施: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）
- 対象: `FuguCorePlugin.java`・`ActionBarServiceRegistrar.java` の修正差分（`27ff6881..ff40d9b7`）
- 基準: HEAD `f311240e`

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=0 / P3=1`

### 前回指摘の解消状況

- **[解消] P2 B-1（起動部分失敗時の zombie listener）**: `FuguCorePlugin.java:483-509` の catch が、登録済み listener の `HandlerList.unregisterAll`（489-496）と生成済み service の `invalidate()`（497-504）を各々独立した try-catch（警告ログ付き）で実施してから全フィールドを null 化（505-508）。cleanup の一方の失敗で他方や null 化が飛ばず、例外は外へ逃げずプラグイン継続（fail-closed・サービス未公開）になる。
- **[解消] P3（LinkageError 捕捉）**: catch は `RuntimeException | LinkageError`（483 行）に拡大され、TAB 側の既存 catch 方針（951・977・986 行）と一致。対象は B-272 ブロックと cleanup 手順のみで、元の例外は SEVERE ログに残るため広すぎる握りつぶしではない。
- **[解消] P3（register の boolean 化）**: `ActionBarServiceRegistrar.java:21-35` は null 引数・他提供者ありでは `false`、実際に Bukkit 登録できた場合のみ `true` を返す。呼び出し側は成功時のみ `registeredActionBarService` を代入（480-482 行）し、解除側の identity ガード（38-45 行）と整合する。リポジトリ内の呼び出しは当該 1 箇所のみ。
- **[解消] P3（onDisable teardown の例外保護）**: 1938-1955 行で B-272 ブロック全体を try-catch し、例外時は警告ログを出して後段の既存 teardown（1956 行以降、Core close 含む）へ続行。正常経路の順序は従来どおり（invalidate→tracker→登録解除→listener 解除→null 化）で、フィールドは 1 回だけ null 化され二重解除は起きない。
- **[解消] P3（MAINTENANCE 文言）**: 2150 行の新文言は免除条件（2142-2148 行）と一致し、6 サブコマンドは switch 側にも実在する（status 2162・selftest 2179・core 2270・reload 2256・tab 2155・actionbar 2331）。旧文言への参照は本コードと監査記録のみで既存テストの影響なし。
- **[未解消・残置] P3（サーバー必須経路の検証限界）**: 下記のとおり。コード欠陥ではなく検証限界。

### 指摘

- **[P3] `ActionBarServiceRegistrarTest.java:8-12`、`PaperActionBarServiceTest.java:96-104`** — Registrar の実登録・解除（boolean の真偽経路含む）と `defaultPublisher` の実送信成功／`NOT_SENT`／`UNKNOWN` は単体テストでは未検証のまま。ライブ検証（別承認）で確認すること。

### 確認済み主要項目

1. 起動 catch の cleanup は手順ごとに保護され、listener 解除に失敗しても `invalidate()` は実行され、フィールドは必ず null 化される。他処理の `RuntimeException | LinkageError` 方針と整合。
2. boolean 化後も `should*` ヘルパーは不変で既存 RegistrarTest はそのまま有効。Outbox／ProviderVerifier は ServicesManager を直接読むため代入条件の変更による影響なし。
3. onDisable は B-272 先行・既存 teardown 温存の順序不変。差分は `FuguCorePlugin` の 3 ハンクと Registrar の戻り値のみで、成功経路の起動／停止順序に退行なし。
4. テストは Read-Only のため再実行せず。修正レポート記録では `fugu-core-plugin` 375 件 PASS（既知 skip 1）、`858ec8ca` に修正後の全モジュール再テスト記録あり。
