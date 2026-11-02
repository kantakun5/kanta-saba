# B-100 — 本番前の総点検と片付け

状態: **CLOSED**（2026-10-24。本番配備は [B-092](B-092-PROD-DEPLOY.md) に分離）  
親: B-092 の前。B-098 / B-099 / B-101 / B-102 / B-103 / B-104 は CLOSED。本番配備はユーザーの明示 OK まで触らない。  
棚卸し結果: [2026-10-24-module-review.md](../audits/2026-10-24-module-review.md)

## 目的

本番へまとめて載せる前に、**プロジェクトを1つずつ見直し、小さな修正・設定ズレ・古い docs・テストの穴を片付ける**。新機能の追加はしない。大きな変更が必要なものは別バッチに分ける。

## 非ゴール

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit の本番設定、秘密、プレイヤー DB、`playerdata`、`bags.yml`
- 新機能、デザイン、ゲームバランスの大幅変更
- D-022（dual approval / 完全 FSM / cold backup）
- B-092 の本番配備そのもの（OK 待ち）
- 1.5MB/2秒の厳密計測、東京HTTPS（B-098 の任意残り）

## 進め方

1. **棚卸し（読み取り）**: `settings.gradle.kts` の全モジュールをグループに分け、サブエージェントで並列に確認する
2. ** findings を1枚に集約**: 重要度（P0/P1/P2）、工数（小/中/大）、リスク、修正する/別バッチ/不要を付ける
3. **小さく安全なものから修正**: 1件ずつ、テストと docs をセットで直す
4. **大きなものは別計画**: ユーザーに判断を仰いでから
5. **最後にまとめて検証**: 触ったモジュールのテスト + 必要なライブ/目視。本番はまだ触らない

## 既に分かっている修正（棚卸しと並行してよい）

| # | 内容 | 対象 | 重要度 |
|---|------|------|--------|
| 1 | ステージスクリプトが `FuguMobBridge.jar` をビルドしない | `distribution/scripts/stage-prod-26.2.ps1` | P0（本番差分） |
| 2 | ミニオン実入金の残高 assertion が無い | `distribution/live-test/scenarios/price-table.mjs` | P1（経済） |
| 3 | 環境依存テスト2件が落ちる | `PlayerdataPathsTest` / `PhaseAClaimOrchestrationEvidenceTest` | P1（テスト衛生） |
| 4 | 砥石・鍛冶台の「未実施」記述が古い（B-086 で PASS 済み） | `ROUTE-VS-NOW` / `OPENCODE-HANDOFF` | P2（docs） |
| 5 | 絵文字の手動確認が残る | Discord 実クライアント | P2（任意） |
| 6 | B-092 の設定キー差分一覧が未作成 | 検証と本番の `plugins/*/config.yml`（読み取りのみ） | P1（本番準備） |

## 進捗（2026-10-24）

- [x] ガチャ共通チケット店の連打による二重付与を `PurchaseGuard` で防止。`PurchaseGuardTest` 追加。`:fugu-gacha:test` 成功
- [x] `stage-prod-26.2.ps1` に `:fugu-mob-bridge:jar` / `:fugu-companion-fabric:remapJar` を追加。jar欠落時は `throw`。構文確認済み
- [x] `companion-required=true` の危険を検出。configuration-phase hello 未実装のため、true は SEVERE + fail-open。B-092 / STATUS / HANDOFF を当面 false に修正
- [x] core claim: インベントリ満杯時に追加済みstackをrollbackしてから quarantine。二重取得を防止
- [x] playerdata 保存バリア: mtimeが進んだときだけ成功。`-1`は失敗。`PlayerdataSaveBarrierTest` 追加
- [x] 環境依存テスト2件を `Assumptions` で skip。`:fugu-core-plugin:test` 成功
- [x] `/media forget`: UUID正規化、所有者/OPチェック、Gateway側のcanonical UUID検証。`AssetStoreTest` 追加。所有者判定は `ForgetPolicy` に抽出し `ForgetPolicyTest` 追加
- [x] `bags.yml` / `lot.yml` を tmp + `ATOMIC_MOVE` に変更。`lot.yml` 保存失敗時は出品を中止して手に返す
- [x] 角笛がブロックに向けた右クリックでも鳴るようにし、チェスト等の干渉ブロックは除外
- [x] `HuntModelPack` は BetterModel が有効なときだけHTTP/パック送信を開始
- [x] 会話まとめの future が RuntimeException で永久未完了にならないよう `try/catch/finally` を追加
- [x] Gateway の `/v1/token` / `/v1/token/validate` / `/v1/discord/post` に8KB body上限、token sub 80文字上限
- [x] `FuguCore` の plugin.yml を `0.1.0-S3` + UTF-8 に修正
- [x] docsの主要な鮮度合わせ: Companion 0.1.6、取得フォールバック実装済み、砥石・鍛冶台PASS済み
- [x] 検証環境へ FuguCore / FuguGacha / FuguMediaBridge / FuguBags / FuguAuction / FuguSoundboard / FuguRpg / FuguDiscordHub の新jarと、Gatewayの `.jar.new` をステージ
- [x] Paper / Gateway を再起動（Paper PID 7892 → 15112 → 11832、Gateway PID 9392）。`Done`、`companionRequired=false`、FuguMediaBridge enabled、エラー/Ambiguousなし
- [x] `/menu` に `/craftlevel`（作業台レベル）と `/soundboard`（サウンドボード）を追加。`HubCatalogTest` 成功、`FuguCommandHub.jar` をステージして Paper 再起動済み。Brigadier コマンド用に `HubGui.visible` も修正
- [x] [B-101](B-101-DISCORD-SOUNDBOARD.md) の MVP（Discord音→Ogg→リソースパック→角笛）を実装。検証サーバーにテスト音「アヒル」を配置し、パック配信を確認。実クライアントで「アヒル」、実ギルド24音の取り込み、割り当て・再生まで確認。**B-101 は CLOSED**
- [x] 第2ラウンド: 極上当選の保存失敗を fail-closed（`Optional` + SEVERE）、宝箱 claim 保存失敗時は抽選しない
- [x] 第2ラウンド: `fugu-preflight` が `bomParticipation` / `migrationClassification` を読む。`MigrationClassification` を schema の kebab-case と旧名の両対応に
- [x] 第2ラウンド: `hunt.boss-scale` / `hunt.chogath-scale` を読み、`HuntGui` は `HuntKitKind.hint()` を表示
- [x] 第2ラウンド: RTP/鏡の不足文言を `CoinText` で実額表示。`mirror-shop-price-minor` は未使用コメント
- [x] 第2ラウンド: Companion の未使用 `mod_version` と media-bridge の未使用 `compileOnly` を削除
- [x] FuguGacha / FuguRpg / FuguPlayerUx を検証環境へ反映。Paper PID 20720、DiscordSRV もトークン修正後に再接続（`Login Successful`）。サウンドボードは 48 sounds（バニラ24 + ギルド24）
- [x] [B-102](B-102-PRICE-ORACLE-FILL.md): 価格オラクルを1,434アイテムに拡張。CSV生成ツール、`PriceOracleCore` のCSVシード、検証DB 1,435行まで確認。既存72件の価格は維持。看板ORACLE店の価格表示を実クライアントで確認し、**B-102 は CLOSED**
- [x] [B-103](B-103-HUD-DB-CACHE.md): HUDの残高を5秒キャッシュ＋非同期取得に変更。5tickごとの同期DBアクセスを最大0.2回/秒/プレイヤーに削減。`:fugu-companion-bridge:test` / `:fugu-core-plugin:test` 成功。Paper PID 6008。実クライアントで確認し、**B-103 は CLOSED**
- [x] [B-104](B-104-SPIKE-CLEANUP.md): 旧spike 4本（handshake / jobs / quickshop / auction）と handshake spike スクリプトを削除。stage の旧参照も整理。主要テスト成功。**B-104 は CLOSED**
- [x] ライブ確認（2026-10-24）: 角笛のブロック向き、ガチャBUY1連打ともにOK
- [x] `/media forget` の他人ID拒否: 2人環境が無いため `ForgetPolicyTest` で本人/他人/不明/管理者を担保
- [x] ミニオン実入金の残高 assertion を `distribution/live-test/scenarios/price-table.mjs` に追加。**ライブ2回 PASS**（`balance +160` を確認）
- [ ] 残り: B-092 本番配備（OK待ち）

## モジュール棚卸しのグループ

### A. 基盤・運用
`fugu-contracts` / `fugu-core-api` / `fugu-core-paper` / `fugu-core-plugin` / `fugu-controller` / `fugu-identity-registry` / `fugu-audit-sink` / `fugu-preflight` / `fugu-test-harness`

見る: 起動/停止、設定、DB/playerdata の扱い、エラーログ、テストの環境依存、stage スクリプトとの整合。

### B. メディア・Companion
`fugu-companion-bridge` / `fugu-companion-client` / `fugu-companion-fabric` / `fugu-media-gateway` / `fugu-media-bridge`

見る: B-095〜B-099 の残り、取得フォールバック、サイズ上限、トークン、公開URL、ログの安全性、古い docs。

### C. Discord・ソーシャル
`fugu-discord-hub` / `fugu-villager-bridge` / `fugu-proposal-bridge` / `fugu-proposal-contract` / `fugu-economy-proposal-worker`

見る: 絵文字、会話まとめ、Kimi/Jev のタイムアウト、リンク必須、秘密の扱い、失敗時の表示。

### D. 経済・ショップ
`fugu-vault-bridge` / `fugu-rewards-bridge` / `fugu-jobs-bridge` / `fugu-sign-shop` / `fugu-server-shop` / `fugu-bags` / `fugu-trade` / `fugu-auction` / `fugu-holdings` / `fugu-market` / `fugu-gacha` / `fugu-minion-bridge`

見る: 二重取り/二重付与、残高 assertion、価格の仮値、税、売買ログ、ミニオン入金、設定キー。

### E. RPG・コンテンツ
`fugu-rpg` / `fugu-enchant-bridge` / `fugu-mob-bridge` / `fugu-potions` / `fugu-crafting` / `fugu-soundboard` / `fugu-player-ux` / `fugu-command-hub`

見る: ハント人数/見た目、砥石・鍛冶台、ポーション、付加、角笛、HUD、コマンドの抜け。

### F. 旧spike・使っていないもの
`fugu-spike-handshake` / `fugu-spike-jobs` / `fugu-spike-quickshop` / `fugu-spike-auction`

見る: 本番/検証で使っていないか、残す理由、docs の参照、削除候補。**勝手に削除しない**。

## 棚卸しの観点

- `TODO` / `FIXME` / `XXX` / `deprecated` / 古いコメント
- 設定キーとコードの不一致、既定値と docs の不一致
- テストが無い重要経路、環境依存で落ちるテスト
- 例外を握りつぶしている箇所、ユーザーに見えるエラーが不明瞭な箇所
- 秘密・トークン・webhook がログ/docs に出ないか
- 本番と検証で違う設定・jar・バージョン
- docs の「未実施」「残り」が実際の結果と食い違っていないか
- 使われていない依存、重複コード、古い spike

## 完了条件

- [x] 全モジュールの棚卸し結果が1枚にまとまっている
- [x] P0/P1 の小修正が完了し、対象テストが成功している（ミニオンのライブ2回だけ別）
- [x] 古い docs の誤記（砥石・鍛冶台など）を直した
- [x] ミニオン残高 assertion のライブ2回 PASS
- [x] 環境依存テストが skip され、通常のテストが緑
- [x] ステージスクリプトが MobBridge をビルドし、欠落時に止まる
- [x] 本番、playit、秘密、プレイヤーDBを触っていない（検証の価格オラクルは B-102 で更新）
- [x] 大きな変更は別バッチ計画として分離した

## 結果

- P0/P1/P2 の棚卸しと修正は [2026-10-24-module-review.md](../audits/2026-10-24-module-review.md) に集約
- 追加バッチ: [B-101](B-101-DISCORD-SOUNDBOARD.md) / [B-102](B-102-PRICE-ORACLE-FILL.md) / [B-103](B-103-HUD-DB-CACHE.md) / [B-104](B-104-SPIKE-CLEANUP.md) は CLOSED
- ミニオン実入金: `price-table.mjs` に残高 +160 の assertion を追加し、`live-test.ps1 -Scenario price-table -NoShots` が **2回連続 PASS**
  - `distribution/spikes/evidence/live-test/20261024-215646-price-table.json`
  - `distribution/spikes/evidence/live-test/20261024-215806-price-table.json`
- シナリオ側の追随: B-102 で `stick` に価格が付いたため、未価格アイテムの確認を `barrier` に変更。`axminions reset` で再実行時のリンク状態を掃除
- 検証サーバーは Paper PID **15152** で通常起動（RCON off、online-mode=true）。Oracle 1,435行、barrier は未価格、netherite_scrap 2500 / trident 1875 / coal 2 を確認
- 本番配備は [B-092](B-092-PROD-DEPLOY.md)。ユーザーの明示 OK 待ち
