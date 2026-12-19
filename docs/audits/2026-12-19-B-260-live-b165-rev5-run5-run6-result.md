# B-260 改訂5 ライブ検証 run5/run6 結果（2026-12-19）

## 実行条件
- 配備 JAR: `FuguJukebox.jar` SHA-256 `F9DD3A8F1E29B300434DF534E2B5A39340A1C9AD7903118EEEBDCBB90FB7D595`（rev5）。各スロット配備時に `expectedMatch=True` を確認。
- run5: `slot-3` 予約 `res-beb6e6ea7cd6`、12:23:53〜12:29:17、ログ `docs/audits/2026-12-19-B-260-live-b165-rev5-valid-run5.log`、証跡 `distribution/spikes/evidence/live-test/20261219-122357-slot-3-p37832-b165-jukebox-sync.json`
- run6: `slot-2` 予約 `res-d94bad94c4b0`、12:36:15〜12:43:16、ログ `docs/audits/2026-12-19-B-260-live-b165-rev5-valid-run6.log`、証跡 `distribution/spikes/evidence/live-test/20261219-123618-slot-2-p37832-b165-jukebox-sync.json`
- 両実行とも環境復元（properties/ops/config 一致・Via 除去・lease 解放）は正常。

## run5（FAIL: 環境干渉の疑い）
- Step 7 Phase A で `pig Y displacement=1.000 exceeds draft gate 0.25`。
- 同サーバーログに 12:25:16 `[FuguMobBridge] crazy pack spawned n=5 near=fugubot1 clusterSize=2`（Step 7 召喚 12:28:58 の約3分前）。他プラグインの自動 mob パックがプラットフォーム近傍へ介入しており、1.000 ちょうどの落下/押し上げは外部 mob・破壊/段差の影響が疑われる。B-260 のヘドバン処理（Pig は非凍結・通常 `lookAt`、ホップは `velocityY=0.18` で最大上昇約 0.02 ブロック）では 1.000 は説明できない。run6 では同条件で yDisp=0.000。再現性のある B-260 不具合とは判定しない（環境干渉記録として残す）。

## run6（**Step 7 完全 PASS**・全体は Step 11 の gateway 未起動で FAIL）
- Step 1〜10 すべて PASS。**Step 7（B-260 モブヘドバン）は 52,431ms で PASS**:
  - `default=mobHeadbangEnabled=true`
  - `pigA=[-21.0..33.7] fallMax=0 yDisp=0.000 health=10->10`（デフォルト ON ヘドバン、安全ホップ、Health 不変）
  - `offDown=0 (rawRange=0.0)`（`/jb headbang off` 後、下向きノッドなし）
  - `resume+unknown-arg ok; status ok`
  - `NoAI lifecycle ok (ON frozen/OFF released/re-ON frozen, unnamed unchanged, pig unchanged)`:
    - ON: `namedVillager=true unnamedVillager=true pig=false`
    - OFF: `namedVillager=false pig=false`
    - 再 ON: `namedVillager=true pig=false`
    - Phase D: `namedVillager=true unnamedVillager=true pig=false`
  - 無敵村人不変、立ちテイム済みオオカミ pitch、名前付き村人 pitch、座りテイム済み猫（下向きノッドなし）の各ゲート通過（失敗時のみ throw する構成のため、後続の NoAI 観測・OFF 後ゲートまで到達したことが全ゲート通過の証跡）。
- **Step 11 のみ FAIL**: `http media delivery (/health & 401 query-token guard) + log scan` が `TypeError: fetch failed`（3ms）。`127.0.0.1:8787` に MediaGateway が起動していないことが原因（`Get-NetTCPConnection` でも listener なしを確認。run6 の fuguOrVia エラーは 0）。
- 背景: 当ブランチは B-221 W2 の Jukebox 物理分離を含み、`docs/ops/MEDIA-GATEWAY-PLAYIT.md` に「旧シナリオ `b165-jukebox-sync.mjs` は新仕様と互換性がないため `STANDALONE` モードを使う（GATEWAY 向け対応は別バッチ）」と明記がある。検証スロットの `plugins/FuguJukebox/config.yml` が既定の `mode: "gateway"` のままだったため、Step 11 が共有 gateway の旧 `/v1/jukebox` 401 応答を要求して失敗した。
- 対応: 次実行（run7/run8）は、検証スロット停止中に `plugins/FuguJukebox/config.yml` を一時バックアップし `mode: "standalone"` へ切り替えて `live-test.ps1` を実行し、終了後に元ファイルを SHA-256 一致で復元する（検証スロット内の一時設定、リポジトリ・本番・他モジュール設定は未変更）。これにより Step 11 は組み込み standalone HTTP サーバーの 401 応答を検証する。
- 予約: run7 `slot-2` `res-082f08427384`（12:44:58〜13:29:58）、run8 `slot-3` `res-a3a9df09b454`（12:56:00〜13:31:00）。

## 判定
- B-260 改訂5 の機能（凍結・`setRotation` 直接適用・解放・NoAI ライフサイクル・名前付き村人／ペット／猫除外／OFF 停止）は **run6 Step 7 で実機完全 PASS**。
- シナリオ全体の 2 回連続 PASS 判定は、STANDALONE モードでの run7/run8 結果で確定する。
