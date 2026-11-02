# 全モジュール棚卸し（2026-10-24）

対象: `settings.gradle.kts` の全モジュール、`docs/batches/B-100-PRE-PROD-CLEANUP.md` のグループA〜F。  
読み取り専用のサブエージェント3本で調査。秘密の中身は見ていない。

## すでに直したもの

| 重要度 | 内容 | 修正 |
|--------|------|------|
| P0 | ガチャ共通チケット店の連打で二重付与 | `PurchaseGuard` を追加し、購入完了まで同じプレイヤーの再購入を拒否。`PurchaseGuardTest` 追加 |
| P0 | ステージが `FuguMobBridge.jar` / `FuguCompanion.jar` をビルドしない | `stage-prod-26.2.ps1` の `$buildTasks` に `:fugu-mob-bridge:jar` と `:fugu-companion-fabric:remapJar` を追加。jar欠落時は `throw` |
| P0 | `companion-required=true` で全員キック | クライアントの hello は PLAY 後、サーバーは CONFIGURE 中に待つため未接続。`true` は SEVERE を出して **fail-open** にし、B-092 も当面 `false` に変更 |
| P1 | claim の部分追加で二重取得 | インベントリをsnapshotし、`leftover` 時にrollbackしてから quarantine |
| P1 | playerdata保存バリアの偽陽性 | `after > before` のみ成功。`-1`は失敗。`PlayerdataSaveBarrierTest` 追加 |
| P1 | 環境依存テスト2件 | `Assumptions` で skip。`:fugu-core-plugin:test` 成功 |
| P1 | `/media forget` のUUID/所有者/パス | UUID正規化、所有者/OPチェック、Gateway側canonical UUID検証。`AssetStoreTest` / `ForgetPolicyTest` 追加 |
| P1 | `bags.yml` / `lot.yml` の非アトミック保存 | tmp + `ATOMIC_MOVE`。`lot.yml` 保存失敗時は出品を中止して手に返す |
| P1 | 角笛がブロック向きで鳴らない | `RIGHT_CLICK_BLOCK` も対象。干渉ブロックは除外 |
| P1 | `HuntModelPack` が BetterModel 無しでも動く | `HuntBetterModel.available()` gate を追加 |
| P1 | 会話まとめ future の永久未完了 | `try/catch/finally` で complete + inFlight remove |
| P1 | Gateway の無制限 body | token/validate/discord/post を8KB上限、sub 80文字上限 |
| P1 | 極上当選の保存失敗で claim ID を通知 | `GokujoWinStore.recordWin/fulfill` を `Optional` 化。保存失敗時は claim を返さず、SEVERE。`GokujoWinStoreTest` 追加 |
| P1 | 宝箱ガチャの claim 保存失敗で再抽選 | `GachaChestClaimStore.tryClaim` は保存失敗時に YAML をrollbackして抽選しない。`save()` を boolean 化 |
| P1 | `fugu-preflight` が camelCase を読まない | `bomParticipation` / `migrationClassification` を読む。`MigrationClassification` を schema の kebab-case と旧名の両対応に。テスト追加 |
| P1 | `hunt.boss-scale` が読まれない / GUI が固定説明 | `hunt.boss-scale` と `hunt.chogath-scale` を読む。`HuntKitKind.hint()` を GUI が使う。`HuntKitKindTest` 追加 |
| P1 | RTP/鏡の不足文言が固定額 | `CoinText` で `rtp-cost-minor` / `mirror-cost-minor` から表示。`CoinTextTest` 追加 |
| P2 | `FuguCore` plugin.yml が S0 | build version と UTF-8 filtering を修正 |
| P2 | Companion の `mod_version` が古い | 未使用の `mod_version=0.1.0-S9` を削除 |
| P2 | `fugu-media-bridge` の未使用依存 | `:fugu-contracts` / `:fugu-core-api` の compileOnly を削除 |

## P0 / P1（棚卸し時点の未修正。上の表で一部解消済み）

| 重要度 | 内容 | 場所 | 次の扱い |
|--------|------|------|----------|
| P1 | インベントリ満杯時の claim で、追加済みアイテムを消さず quarantine → 再 claim で二重取得 | `fugu-core-plugin/.../FuguCorePlugin.java:1578-1590` | 次に修正。`leftover` 時に追加分を `removeItem` |
| P1 | playerdata 保存バリアが `after >= before` で偽陽性。`-1` も成功扱い | `fugu-core-plugin/.../claim/PlayerdataSaveBarrier.java:27-60` | 次に修正。`after > before` 必須、`-1` は失敗 |
| P1 | `/media forget` が UUID 未検証・所有者未確認。Gateway の削除も `../` を通し得る | `fugu-media-bridge/.../MediaCommand.java:294-305`、`GatewayClient.java:109-114`、`MediaGatewayMain.java:322-327`、`AssetStore.java:164-202` | 次に修正。UUID正規化 + 所有者/管理者チェック + パス検証 |
| P1 | Gateway の `/v1/token` などが body 無制限 `readAllBytes` | `MediaGatewayMain.java:110,132,401` | `readSmallJson` + `sub` 80文字上限へ |
| P1 | `bags.yml` / `lot.yml` が非アトミック保存。書込み中クラッシュで全バッグ/出品が壊れる | `fugu-bags/.../BagStore.java:60-87`、`fugu-auction/.../AuctionStore.java:88-132` | `tmp + ATOMIC_MOVE`。`lot.yml` は保存失敗で出品中止 |
| P1 | ガチャ極上当選記録の保存失敗が警告だけで、claim ID を通知してしまう | `fugu-gacha/.../GokujoWinStore.java:41-55,111-117`、`GachaPullService.java:427-435` | `save` を boolean 化し、失敗時は通知/OP警告 |
| P1 | 宝箱ガチャの claim 保存失敗で再起動後に再抽選できる | `fugu-gacha/.../GachaChestClaimStore.java:28-53` | `save` 失敗時は抽選しない |
| P1 | 角笛がブロックに向けた右クリックで鳴らない | `fugu-soundboard/.../SoundboardListener.java:36-39` | `RIGHT_CLICK_BLOCK` も対象、`useItemInHand(DENY)` |
| P1 | `HuntModelPack` が BetterModel の有無を見ずに 8166 を開く | `fugu-rpg/.../HuntModelPack.java:41-74`、`FuguRpgPlugin.java:105-106` | `HuntBetterModel.available()` gate |
| P1 | 会話まとめ future が RuntimeException で永久未完了 | `fugu-discord-hub/.../ChatSummaryService.java:186-197` | `try/catch/finally` で complete + inFlight remove |
| P1 | HUD が5tickごとに同期DB (`getBalance`/`ensurePlayerAccount`) | `CompanionHudPublisher.java:166-210`、`CurrencyCore.java:69-77,662-690` | **B-103 で5秒キャッシュ＋非同期取得＋commit時無効化**。実クライアント確認済み |
| P1 | オラクル未収録の看板/村人取引が 1 コイン fallback | `ShopPricing.java:41-56`、`VillagerPricing.java:100-124` | **B-102 で1,434アイテムに拡張、1,435行。看板ORACLE店は実クライアント確認済み。村人は任意** |
| P1 | 提案ブリッジの `shared-secret` が既定値のまま | `fugu-proposal-bridge/src/main/resources/config.yml:2` | B-092 設定差分で必ず変更。起動時ガードも検討 |

## P2 / docs・小修正

- [x] 砥石・鍛冶台は **B-086 で PASS x2 済み**。`ROUTE-VS-NOW` / `HANDOFF` / `VISUAL-CHECKS` の「未実施」記述を修正済み。
- [x] Companion `0.1.6-S9` と取得フォールバック実装済み。`VISUAL-CHECKS` / `MEDIA-GATEWAY-PLAYIT` / `HANDOFF` / `NEXT-CONTEXT` を更新済み。
- [x] `/menu` に `/craftlevel` と `/soundboard` を追加。`FuguJobsBridge` / `FuguMarket` も `softdepend` に追加済み。
- `/hunt encounter <x>` は `start/stop/status` の**エイリアスとして動作**する（`shift(args)` で再帰）。修正不要と判断。
- [x] `hunt.boss-scale` を読み、`hunt.chogath-scale` を追加。`HuntGui` は `HuntKitKind.hint()` を使う。
- [x] RTP/鏡の不足文言を `CoinText` で実額表示。`mirror-shop-price-minor` は未使用のままコメントを付けた（鏡の料金は `mirror-cost-minor`）。
- [x] `fugu-core-plugin` の `plugin.yml` を `0.1.0-S3` + UTF-8 に修正済み。
- [x] `fugu-preflight` が `bomParticipation` / `migrationClassification` を読む。`MigrationClassification` は schema の kebab-case と旧名の両対応。
- [x] `fugu-spike-*` 4本は B-104 で削除済み。証拠と docs は履歴として残す。`FuguSpikeAuction.jar` も検証 plugins には無い。
- [x] `fugu-companion-fabric/gradle.properties` の未使用 `mod_version=0.1.0-S9` を削除。
- [x] `fugu-media-bridge` の未使用 `compileOnly` 2依存を削除。

## ライブ確認（2026-10-24）

- [x] 角笛をブロックに向けた右クリック — ユーザー確認OK
- [x] ガチャBUY1連打 — ユーザー確認OK（二重付与なし）
- [x] `/media forget` の他人ID拒否 — 2人環境が無いため `ForgetPolicyTest`（本人/他人/不明/管理者）で担保
- [x] ミニオン実入金の残高 assertion — `price-table.mjs` に追加。`live-test.ps1 -Scenario price-table -NoShots` が **2回連続 PASS**（`balance +160`）。証拠は `20261024-215646-price-table.json` / `20261024-215806-price-table.json`

## 次の順番（提案）

1. B-092 本番配備 — ユーザーの明示 OK 待ち

B-100 は 2026-10-24 に CLOSED。本番 `26.2 - コピー`、playit、秘密、DB は触らない。
