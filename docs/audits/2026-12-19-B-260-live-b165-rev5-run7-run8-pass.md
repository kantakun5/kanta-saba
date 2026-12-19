# B-260 改訂5 ライブ検証 run7/run8 2回連続 PASS（2026-12-19）

## 実行条件
- 配備 JAR: `FuguJukebox.jar` SHA-256 `F9DD3A8F1E29B300434DF534E2B5A39340A1C9AD7903118EEEBDCBB90FB7D595`（rev5）。各実行ともスロット停止確認後に配備し `expectedMatch=True` を確認。
- `docs/ops/MEDIA-GATEWAY-PLAYIT.md` の記載どおり b165 は STANDALONE モードで検証。検証スロットの `plugins/FuguJukebox/config.yml` を停止中に退避し `mode: "standalone"` へ一時変更、実行後に元ファイルを SHA-256 一致で復元した（リポジトリ・本番・他モジュール設定は未変更）。
- run7: `slot-2` 予約 `res-082f08427384`、12:45:05〜12:52:12、ログ `docs/audits/2026-12-19-B-260-live-b165-rev5-valid-run7.log`、証跡 `distribution/spikes/evidence/live-test/20261219-124508-slot-2-p36236-b165-jukebox-sync.json`
  - config 退避元 SHA-256 `989BD8F42C4FF07D9A1B2146B7252EDAF99D64154EB7C0472D3E2C69356D5F80` → 実行後復元一致。
- run8: `slot-3` 予約 `res-a3a9df09b454`、12:56:07〜13:03:18、ログ `docs/audits/2026-12-19-B-260-live-b165-rev5-valid-run8.log`、証跡 `distribution/spikes/evidence/live-test/20261219-125610-slot-3-p36236-b165-jukebox-sync.json`
  - config 退避元 SHA-256 `98BE1186577F3F17A3F445582D39E5188DB886DA1A14FAE0D5613B2C176DEEB7` → 実行後復元一致。
- 両実行とも環境復元（properties / ops.json / FuguCore config.yml SHA-256 一致、Via JAR 除去、lease 解放、`FUGU_CLEANUP` なし）正常。

## 結果: 2 回連続 全 Step PASS
- run7: `pass=true / steps=11/11 PASS / durationMs=399574 / fuguOrViaErrorCount=0 / nodeExit=0`
- run8: `pass=true / steps=11/11 PASS / durationMs=397499 / fuguOrViaErrorCount=0 / nodeExit=0`
- Step 7（B-260 モブヘドバン）詳細:
  - run7: `default=mobHeadbangEnabled=true; pigA=[-21.1..38.4] fallMax=0 yDisp=0.000 health=10->10; offDown=0 (rawRange=15.8); resume+unknown-arg ok; status ok; NoAI lifecycle ok ...; NoAI ON: namedVillager=true unnamedVillager=true pig=false; NoAI OFF: namedVillager=false pig=false; NoAI re-ON: namedVillager=true pig=false; NoAI final (phase D): namedVillager=true unnamedVillager=true pig=false`
  - run8: `default=mobHeadbangEnabled=true; pigA=[-16.8..38.4] fallMax=0 yDisp=0.000 health=10->10; offDown=0 (rawRange=16.8); resume+unknown-arg ok; status ok; NoAI lifecycle ok ...; NoAI ON: namedVillager=true unnamedVillager=true pig=false; NoAI OFF: namedVillager=false pig=false; NoAI re-ON: namedVillager=true pig=false; NoAI final (phase D): namedVillager=true unnamedVillager=true pig=false`
  - 上記に加え、無敵村人不変、立ちテイム済みオオカミ pitch、名前付き村人 pitch、座りテイム済み猫（下向きノッドなし）の各ゲートを通過（ゲートは失敗時のみ throw、後続の NoAI/OFF/再 ON 検証まで到達したことが全通過の証跡）。
- Step 11（STANDALONE）: `http://127.0.0.1:28765: standalone-mode, queryToken=401(QUERY_TOKEN_FORBIDDEN), noAuth=401(NO_TOKEN), fuguViaErrors=0`。
- `rawRange=15.8/16.8` は OFF 待ち中のブタ自然散歩による LookAtPlayerGoal 見上げ（負 pitch）で、下向きノッド（正 pitch）は 0 件。改訂5 の判定どおりヘドバン停止を確認。
- 補足: run6（GATEWAY モード）でも Step 7 は完全 PASS しており、GATEWAY でのみ Step 11 が共有 MediaGateway 未起動で失敗した。STANDALONE 運用でシナリオ全体 2 連続 PASS を達成。

## 判定
- 計画書 §5 の「2-Bot ライブ `b165-jukebox-sync` 2 回連続 PASS（`fuguOrViaErrorCount=0`、残留エンティティ 0、SHA-256 復元一致）」を満たす。
- 残り: 実クライアント `jukebox-v2` 2 回連続 PASS（CUT04・証跡・Animated WebP）、共有シード影響 4 シナリオ回帰、多数セッション tick 計測、最終パトロール・CLOSED/merge。
