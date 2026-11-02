# B-104 — 旧spike 4本の整理

状態: **CLOSED**（2026-10-24。4モジュール + handshake spike スクリプトを削除、stage の旧参照も整理）  
親: B-100（本番前の総点検）。ユーザー判断: 旧spike 4本の整理を選び、削除にOK。

## 結論（先に）

4本とも **検証・本番の `plugins/` には入っていない**。実機能は後継モジュールに置き換わっている。
コードとしては履歴価値だけなので、**4モジュール + handshake spike スクリプトを削除**するのが妥当。
証拠ログと docs は履歴として残す。

## 候補

| モジュール | 現状 | 後継 | 判断 |
|------------|------|------|------|
| `fugu-spike-handshake` | `FuguCore` の `CompanionHandshakeListener` が本実装。stage は production から jar を削除する | `FuguCore` の handshake | **削除** |
| `fugu-spike-jobs` | `FuguJobsBridge` に置き換え。stage は jar を削除する | `FuguJobsBridge` | **削除** |
| `fugu-spike-quickshop` | QuickShop のイベント観測用。検証 plugins に無い。`-StageS6` のときだけビルド/コピー | `FuguSignShop` / `FuguServerShop` | **削除** |
| `fugu-spike-auction` | AuctionHouse/Lost-Auction の観測用。stage 対象外。検証 plugins に無い | `FuguAuction` | **削除** |

## 変更するもの

1. `settings.gradle.kts` から4行を削除
2. `fugu-spike-handshake/`、`fugu-spike-jobs/`、`fugu-spike-quickshop/`、`fugu-spike-auction/` を削除
3. `distribution/spikes/run-handshake-spike.ps1` を削除（モジュールをビルドする専用スクリプト）
4. `distribution/scripts/stage-prod-26.2.ps1`
   - `$buildTasks` の `:fugu-spike-quickshop:jar` を削除
   - `FuguSpikeQuickShop.jar` のコピー/警告ブロックを削除
   - `$StageS6` 自体は QuickShop-Hikari / packetevents の履歴用に残す（本番では使わない）
5. `docs/audits/2026-10-24-module-review.md` / `B-100` に「旧spike削除済み」を追記

## 残すもの（履歴）

- `docs/ops/S-*SPIKE*.md`、`docs/ops/S-AUCTION-SPIKE.md`、`docs/batches/B-055-AUCTION-SPIKE.md`
- `distribution/spikes/evidence/handshake/`、`s-auction/` などの証拠
- `docs/progress/S6-MARKET.md` などの「PASS」記録（コードが消えたことを追記）

## 確認

- `rg` で `fugu-spike-*` / `FuguSpike*` の残り参照を確認（docs/履歴は除く）
- `./gradlew build` または主要モジュールの `test` が成功
- `stage-prod-26.2.ps1` の構文確認
- 検証 `26.2/plugins/` に spike jar が無いことを再確認
- 本番、playit、秘密、DB は触らない

## 承認

- [x] 4モジュール + `run-handshake-spike.ps1` の削除にOK
- [x] stage script の `$StageS6` は残す（QuickShop-Hikari / packetevents の履歴用）

## 結果（2026-10-24）

- `settings.gradle.kts` から4モジュールを削除
- `fugu-spike-handshake` / `fugu-spike-jobs` / `fugu-spike-quickshop` / `fugu-spike-auction` を削除
- `distribution/spikes/run-handshake-spike.ps1` を削除
- `stage-prod-26.2.ps1` の `:fugu-spike-quickshop:jar`、`FuguSpikeQuickShop.jar` コピー、`FuguSpikeHandshake.jar` / `FuguSpikeJobs.jar` の掃除ブロックを削除
- `:fugu-sign-shop:test` / `:fugu-auction:test` / `:fugu-jobs-bridge:test` / `:fugu-core-plugin:test` 成功
- `stage-prod-26.2.ps1` の構文OK。コード/スクリプトに `fugu-spike-` / `FuguSpike` の参照なし
- 証拠ログと docs は履歴として残す
