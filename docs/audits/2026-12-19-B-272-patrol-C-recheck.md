# B-272 独立再パトロール C（Raid 互換境界テスト修正確認）

- 実施: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）
- 対象: `RaidActionBarCompatTest.java` の修正差分（`27ff6881..ff40d9b7`）
- 基準: HEAD `f311240e`

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=0 / P3=0`（本再パトロール範囲）

### 前回指摘の解消状況

- **[P2 C-1] 解消**: `RaidActionBarCompatTest.java:166-216` に Core 配置時の実経路テストを追加。両テストとも冒頭で `clearBackendForTest()`（172・191 行）により Backend 未設定を明示し、`installCorePresentServer()`（320-409 行）が `getPlugin("FuguCore")` 非 null の Plugin プロキシと可変登録スナップショットを返す ServicesManager プロキシを備えたモックサーバーを install する。本番分岐（`RaidActionBarCompat.java:48-53` → `RaidActionBarArbiterLink.java:20-22` → `ActionBarOutbox.java:26-28`）が実際に実行される。
  - 正規サービス未登録時（167-187 行）: `assertDoesNotThrow`、直接送信 0 件に加え、実 `BukkitLookup` が `getRegistrations` をちょうど 1 回、`getPlugin` を計 2 回以上呼ぶことを表明（Short-circuit による偽通過を塞ぐ）。
  - フェイク正規登録あり（189-216 行）: 検証器の同一性・有効性・classloader・resolver 判定を通してサービスへちょうど 1 回委譲（owner=`FuguRaid`・SessionRef 一致・Component 同一参照・既定 TTL・直接送信 0）を表明。既存の注入 Backend テストの表明は無変更で弱体化なし。
- **[P3] `previousServer` null センチネル: 解消**: `serverCaptured` フラグを分離（52-53 行）。初回のみ捕捉し null 捕捉でも捕捉済みとして扱う（271-278 行）。`restoreServer()` は未捕捉時 no-op、捕捉時は捕捉値（null 含む）を復元してリセット（292-301 行）。回帰テスト `serverRestore_afterReinstall_restoresCapturedPreInstallState`（218-229 行）を追加。
- 前回別 P3（`ComboMacroTest` の反射 seam）は本修正範囲外のため再評価せず。

### 指摘

該当なし（P0〜P3 とも新規・残存なし）。

### 確認済み主要項目

- 実経路の到達証跡: Backend なし → `isCoreAbsent()` → Link 遅延ロード → `ActionBarOutbox.show` 既定 TTL → `resolve()`（enableGeneration・playerId 一致）→ 実 `BukkitLookup` の全経路がモックサーバー経由で実行され、呼出回数とフェイクサービス記録の両面で裏付け。
- テスト間独立性・リークなし: `tearDown` で毎テスト `clearBackendForTest()` と `restoreServer()` を実行。検証器の seam を使用せず実 `BukkitLookup` を通すため他テストへ漏れない。`Bukkit.server` は install 前状態へ復元。
- 対象差分はテストファイルのみで本番コード変更なし。
- パトロールが `:fugu-raid:test --tests "dev.fugu.raid.actionbar.RaidActionBarCompatTest"` を独立実行し BUILD SUCCESSFUL を確認（作業ツリー変更なし）。
