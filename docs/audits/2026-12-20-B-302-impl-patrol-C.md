# B-302 実装パトロール C（L1-A・基盤・設定移行）— 結果

- 実施: 2026-12-20 / Muse Ember 1.1 (max) 独立パトロール（Read-Only）
- 対象: `AxMinionPlatform`/`UpgradeService`/`FailClosedEconomy`/台帳/アンカー/`PlacementGenerations`/設定マイグレーション・stage・messages・`MINION-OPERATIONS.md`
- 判定: **NO-GO（A/B 有効化もマイグレーション先行適用も不可）** — P0×2 / P1×9 / P2×9 / P3×3

## P0
- **P0-1 hooks.economy=custom の先行適用でネイティブ無料化**: stage はフラグに関係なく常時マイグレーション適用（economy を custom へ変更）だが、FailClosedEconomy 登録・監視は `upgradesEnabled()` のときだけ。フラグ OFF＋適用済みでは Ax 側が null 経路に入り残高検査スキップ＝無料化し得る。修正: AxMinions 在席時はフラグに関係なく起動時登録＋常駐監視するか、適用を `upgrades-enabled: true` と同一変更に限定。
- **P0-2【GRAND】`executeRewardGuarded` 未使用**: `MilestoneService` はプレーン `executeReward`＋TX 外の前検査で代替。Core 台帳復元で ABSENT に戻ると同一 `(owner,stage)` 二重発行が成立し得る。アンカーに Core head を残さず、`RestoreCoordinator` 追跡台帳に Core/ milestone ファイルが無い。TOCTOU あり。修正: `executeRewardGuarded` へ切替え（期待世代/minOps の read API を L0 に追加またはアンカー由来基準を TX 内照合）、全正本をアンカー/追跡台帳へ登録。配線完了まで B は既定 OFF 維持。

## P1
1. 課金前 DB 個体照合なし（陳腐化パネルスナップショット起点で COMMITTED 後に隔離→課金だけ残る）。課金前に非同期 DB プローブで同一個体・世代・fromLevel・actions 再確認、不一致 FAILED_PRECHECK。
2. apply 二重投入（`recoverActive` が COMMITTED を無条件再投入、5分毎と競合し QUARANTINED 上書き・`knownById` 再読込競合）。apply-in-flight セット＋遷移 CAS＋直列化。
3. アンカー digest が PREPARED 時 payloadHash と確定時変更後で不一致、`snapshot` は digest 未検証、自 PENDING で自己ブロックし得る。不変項目から digest 算出、両端検証、自 PENDING 除外。
4. 破損 intent ファイルが新規課金を止めない（recoverAll 警告のみ）。破損存在時は start 全体拒否（fail-closed）。
5. `CHARGED_HELD_AUTH` に復旧経路なし（再接続で世代が変わると永久ブロック）。課金済みの再検証・再開ポリシー追加（自動返金なし）。
6. 証跡照合が intentId のみ（dbSha/reflected/taskSeq を見ない）。APPLIED_PENDING_VERIFY 昇格条件に証跡全項目一致を要求。
7. 停止バリア残存穴: onDisable がバリア例外を catch して続行、Ax 単独 disable/reload でゲート閉じない、applyTask が DataQueue から Bukkit/Core 呼出し、reload 検知をゲート扱いしている箇所。安全側の修正とコメント整備（V-05 未確認は A OFF 前提）。
8. 外部アンカー既定がプラグインフォルダ内（復元対象に入る）。既定を復元対象外へ変更、プラグイン内設定は拒否または強警告。
9. 追跡台帳・stage パターンの実ファイル名不一致（placement-generations/upgrade intent/milestone/restore-generation、stage の managed patterns に実ファイル名が無い）。

## P2（主なもの）
20tick の money 実効検証が未実装（economy のみ）、FailClosedEconomy 監査ログが FINE/メモリのみで耐久証跡なし、CAS が毎回別接続、jarOk/dataSource キャッシュ無効化なし、撤去検出の誤検知・メインスレッドでの fsync、FAILED_DEFINITE 分類が狭い、運用文書のファイル名不一致、マイグレーション自己テスト結果の docs 記録なし、stage の seller.yml 無条件削除の記録。

## P3
DurableFiles の fsync が FileOutputStream 前提、reload リスナーの過剰一致・コンソール未検知、genesisHash 空文字基準。

## 確認済み良好点
getBalance=-1.0、CAS rows==1→読戻し→反射→証跡 fsync 順序、APPLIED_UNVERIFIED_RECEIPT 保持（現在レベルから再生成しない）、フラグ既定 OFF、63 キー階段値、messages 検証、BOM なし原子置換・想定外中止。
