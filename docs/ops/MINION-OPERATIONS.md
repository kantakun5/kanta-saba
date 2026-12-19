# ミニオン運用 — 保留・隔離と手動解決（B-302）

対象: `plugins/FuguMinionBridge/` のアップグレード意図・適用証跡、マイルストーン受取記録、生活職XP予約・観測記録、設置世代記録、復元世代マニフェスト・世代ピン・監査ログ、および復元対象外アンカー（既定 `<serverRoot>/fugu-restore-anchor/restore-anchor.jsonl`、サーバー直下で plugins 外。下表参照）。
関連: [S5-4-AXMINIONS.md](S5-4-AXMINIONS.md) / 実装契約追補（`docs/audits/2026-12-20-B-302-implementation-contract-addendum.md` R4〜R10）

## 原則

- 不確定・不一致の記録は**保留・隔離のまま保持**する。自動返金・自動再課金・自動再付与・自動再適用・記録削除はしない。
- ファイルを消す・書き換えることで「解決」しない。終端への遷移は、関係する全正本（Core / AxMinions DB / Fugu台帳 / Life / 外部アンカー）の照合が一致した場合にだけ行う。XP予約の解放はファイル編集ではなく、権威証明を再確認するサービス内部経路（下記）でのみ行い、運用者は根拠確認と再開判断を行う。
- 解決のために**新しい管理コマンドや権限を増やさない**。既存の管理者権限のまま、台帳ファイルとCore・Life・AxMinionsへの照会結果を根拠に手動で判断する。
- 復元は世代単位のみ。ファイル単位の部分巻戻しはしない（新しい既確定の課金・受領・XPを失わせるため）。
- A（アップグレード徴収）/ B（マイルストーン受取）/ F（生活職XP）と新規UI操作は、隔離検証で開放条件の証拠が揃うまで**既定 OFF**。本書の手順は、有効化後の保留・隔離を扱うためのものである。

## 対象台帳

| 台帳 | 内容 | 保持条件 |
|---|---|---|
| `upgrades/<intentId>.json` | アップグレード意図（PREPARED / CHARGING / COMMITTED / APPLIED_PENDING_VERIFY / APPLIED_UNVERIFIED_RECEIPT / CHARGED_HELD_AUTH / STOP_UNRESOLVED / QUARANTINED_MISMATCH / QUARANTINED_CORRUPT / FAILED_PRECHECK / FAILED_DEFINITE 等） | 終端確定（APPLIED_VERIFIED の記録完了、または確定失敗の証明）まで保持。削除は端末確定後のみ |
| `upgrades/apply-evidence.jsonl` | アップグレード適用証跡（ストア名 `upgrade-evidence`。DB読戻し一致後の適用タスク証跡） | intent と対で保持。証跡欠落時は `APPLIED_UNVERIFIED_RECEIPT` のまま（現在レベルから再生成しない） |
| `milestones/<claimId>.json` | マイルストーン請求のキャッシュ・保留記録（正本はCoreの `(owner, stage)` 恒久キーと受領証明） | `DELIVERED_CONFIRMED` 相当の確定まで保持。隔離時は再発行・消費・削除なし |
| `life-xp-journal.jsonl` | 生活職XPの単一ハッシュ連鎖ジャーナル（観測カーソル BASELINE_NO_GRANT / NO_GRANT と、予約 PENDING / CONFIRMED / HELD（DAY_MISMATCH）/ QUARANTINED / RELEASED（権威証明済み未受理。日次使用量から除外し枠を解放）を同一連鎖に記録） | 未解決予約（RELEASED 以外）は予約から除かず保持。観測カーソルは未解決予約と重なる間は進めない。破損時はXP連携全体を停止 |
| `placement-generations.jsonl` | ミニオン個体・設置世代の耐久記録（ハッシュ連鎖台帳） | 世代は単調増加・再利用しない。欠落・破損時は新規処理を止める |
| `restore-generation.json` | 復元世代マニフェスト（`generationId` と `axBackupGenerationId` の両方が必須。全台帳ヘッダの世代と一致必須） | 世代単位復元でのみ差し替える。`axBackupGenerationId` の欠落・空欄・世代ピンとの不一致なら外部世代ゲートで A/B/F 新規処理を fail-closed（停止し旧権利を保持） |
| `generation-pins.json` | 外部世代ピン（Core世代・最小件数・チェックポイント、Life世代タプル、AxバックアップID の観測値を単調に固定する連鎖記録） | 破損時は外部世代ゲートで新規処理を停止。ピンと現行プローブの不一致・巻戻りは停止理由として保持し、手動でピンを緩めない |
| `fail-closed-economy-audit.jsonl` | fail-closed Economy の耐久監査ログ（呼出しごとに player・要求額・返却値・時刻・通し番号を fsync 追記） | ネイティブ強化停止の実決定点証跡（V-02）。欠落・書込み失敗を成功根拠にしない |
| 復元対象外アンカー `<serverRoot>/fugu-restore-anchor/restore-anchor.jsonl` | 不可逆操作前の `PENDING` と全正本一致後の `CONFIRMED`、最新確定高水位。既定はサーバー直下 `fugu-restore-anchor/`（plugins 外＝復元対象外）。設定キー `minion-overhaul.restore-anchor-file`（相対はサーバー直下基準／絶対も可）で変更可だが、plugins 内パスは拒否され overhaul 全体が OFF になる | 欠落・読取不能・古い接頭辞（高水位未満）なら新規発行/付与/課金/適用を止め、旧権利を保持。stage の退避・復元対象には含めない（台帳と一緒に巻き戻すとアンカーの意味が失われるため） |

## 手動解決の共通手順

1. 対象を固定する（プレイヤー、ミニオン個体ID・設置世代・座標、intentId / claimId / eventId、from/toレベル、`operationId`・冪等キー）。
2. サーバーが停止中であることを確認する（稼働中のファイル編集・削除は禁止）。
3. バックアップ世代と外部アンカーを照合する。世代不一致・アンカー欠落・正本だけ確定して外部が未確定・同じ件数で内容が別、のいずれかなら**再開しない**（新規処理 OFF、旧権利保持）。
4. 権威側を照会する（書き込みはしない）:
   - アップグレード: Core台帳 `lookupSinkChargeAsync`（同一冪等キーのみ。再送・新規キー発行はしない）、AxMinions DB行の読戻し（同一 `id`・level・owner・type・location）。
   - マイルストーン: Core `lookupRewardByKey`（`(owner, stage)` 恒久キー）と `lookupDelivery`（`FULFILLED_PROVEN` かつ受領証明の一致）。`UNCLAIMED_AVAILABLE` / `CLAIM_IN_PROGRESS` は保留、`FULFILLED_UNPROVEN_ANOMALY` / `CLAIM_QUARANTINED` / `CANCELLED_OR_EXPIRED` は隔離のまま。
   - XP: `LifeActivityAcceptanceQuery`（同一 `operationId` の受理内容・`acceptedDayKey`・digest）。照会は上限付きexecutor上で30秒で打ち切り、タイムアウト・例外・未登録は UNAVAILABLE として扱う。照会不能は保留（予約を解かず、解放も拒否する）。
5. 全正本が同一操作・同一内容・同一世代で一致した場合に限り、運用者が根拠（照会結果とSHA）を運用記録に残し、意図の状態を次へ進める判断を行う。1つでも未確定・読取不能・不一致なら保留・隔離を維持する。
6. 解決したら、対象の台帳ファイル・関連正本・外部アンカーの状態を一式で記録する（どの正本をどの順で確認したか）。推測での確定・現在レベルだけからの成功証跡の再生成はしない。

### upgrade intent の個別注意

- `CHARGING` のまま不明（例外・タイムアウト・UNKNOWN）: 同一キーのlookupのみ。新しい課金・自動返金・記録削除はしない。
- `COMMITTED` だが対象不一致（個体・世代・所有者・レベル・要件）: `QUARANTINED_MISMATCH` として保持。別個体・別世代へ適用しない。
- `APPLIED_UNVERIFIED_RECEIPT`（適用証跡の追記失敗・欠落）: DBの現在レベルが `toLevel` でも成功証跡を再生成しない。元の適用タスク記録が完全に一致した場合のみ確定を検討する。
- 停止処理中に確定できなかった意図（`APPLIED_PENDING_VERIFY` / `STOP_UNRESOLVED`）: 再起動後も当該個体への新規課金・適用を遮断したまま、証跡とDBを照合する。

復旧時の自動分岐（起動・周期復旧。運用者がファイル編集で代用しない）:

| 状態と照合結果 | 復旧挙動 |
|---|---|
| `STOP_UNRESOLVED` かつDB同一個体が `toLevel` かつ証跡全項目一致 | `APPLIED_VERIFIED`（再適用・再課金なし。アンカーへ確定記録） |
| `STOP_UNRESOLVED` かつ Core照会 FOUND+COMMITTED（同一キー） | `COMMITTED` へ戻し適用だけを再開（課金は再送しない） |
| `STOP_UNRESOLVED` かつ FOUND非COMMITTED、または UNSUPPORTED/ERROR/照会失敗 | `STOP_UNRESOLVED` のまま保持し次周期で再照会 |
| `STOP_UNRESOLVED` かつ Core照会 NOT_FOUND（未課金を証明） | `PREPARED` へ戻し、課金前プローブ＋再認可を通ってから同一意図で送信し直す（新規キー・別意図を作らない） |
| `STOP_UNRESOLVED` かつ PAYLOAD_MISMATCH | `QUARANTINED_CORRUPT`（アンカーへ隔離として記録） |
| `COMMITTED` / `APPLIED_PENDING_VERIFY` かつDB同一個体・`toLevel`・証跡全一致 | `APPLIED_VERIFIED` |
| 同上だが `toLevel` で証跡不一致・欠落 | `APPLIED_UNVERIFIED_RECEIPT` で保持（現在レベルから証跡を再生成しない） |
| 同上だが同一 `id` で `fromLevel` のまま | 適用を再試行する（課金は再送しない） |
| 同上だが行不在・別個体・別レベル | `QUARANTINED_MISMATCH` |
| `CHARGED_HELD_AUTH`（課金済み・認可保持中） | 現在セッション世代への再バインド可否を再検証（オンライン・売却権限・現行セッション・DB個体/世代/level/actions一致）し、成功時のみ `COMMITTED` 化して適用。再課金・返金なし。不成立なら保持して次周期 |

証跡全項目一致の内訳: `apply-evidence.jsonl` の連鎖検証成功を前提に、エントリの `intentId`・`individualId`・`levelFrom`・`levelTo`・`taskSeq>0`・`reflected=true` が意図と一致し、`dbSha` がプローブ行のスナップショットSHAと一致すること（現在レベルだけの一致では確定しない）。

### milestone reward の個別注意

- 発行（CoreにAVAILABLE entitlementが存在）だけでは受領ではない。消費確定は `FULFILLED_PROVEN` とguard通過の受領記録を照合できたときのみ。
- payloadのミニオン種別・実物PDC（type / level / statistics / charge）が権威記録と不一致なら、許可7種の別種であっても権利を保持して停止する（別種を配らない）。
- 古いバックアップのローカル件数を初回扱いにして、別 `claimId` で既発行の段階を再発行しない。

### XP event の個別注意

- `PENDING`（結果不明）・`HELD`（受理日不一致＝DAY_MISMATCH）・`QUARANTINED`・照会不能は `life-xp-journal.jsonl` の予約に残し、水位（観測カーソル）も進めない。別日への再送・別サイズでの再送は禁止。
- 確定は、同一内容（`operationId` / parent / count / digest / 予約日＝受理日）の照合が一致した場合のみ。
- `BASELINE_NO_GRANT` / `NO_GRANT` はLifeへ送らず、XP・予約・日次枠を変更しない。既にLifeへ送ったか不明な操作を無付与観測へ付け替えない。
- 日次上限は base XP 500/人（`count` は残枠と増分の小さい方だけ。例: 残枠10・増分15なら10だけ予約・付与し、残り5は棄却して翌日へ繰り越さない）。

XP予約の解放（`RELEASED`）と復旧:

| 項目 | 実装の条件・挙動 |
|---|---|
| 対象状態 | `HELD`（DAY_MISMATCH等）/ `QUARANTINED`（受理内容不一致等）の予約のみ。`PENDING` / `CONFIRMED` / `RELEASED` は対象外（何もしない） |
| 権威証明（必須） | 解放実行時に Life の受理照会（`LifeActivityAcceptanceQuery.find`）を再実行し、結果が **NOT_FOUND**（受理されていないことの証明）のときだけ解放する。FOUND / UNAVAILABLE（未登録・例外・上限付きexecutorの満杯・30秒タイムアウト・nullを含む）はすべて拒否し、予約は `HELD`/`QUARANTINED` のまま保持する（解放前の照会結果の使い回しはしない） |
| 自動解除 | しない。定期処理・起動復旧（`recover()`）は `HELD`/`QUARANTINED` 予約を解放せず、該当プレイヤーを停止状態として再構築するだけである |
| 解放時の処理 | ジャーナルへ `RELEASED` 状態を追記成功後にのみ遷移する（追記失敗なら据置き）。日次使用量から除外して枠を解放し、**その所有者の全個体カーソル**を次回観測時の BASELINE_NO_GRANT 対象にマークする（解放原因で汚染された観測区間を遡及付与しない）。他に `HELD`/`QUARANTINED` 予約が残る場合は所有者の停止を維持し、無くなった場合だけ停止を解く。アンカーへは `xp-grant` 経路で `released=<理由>` として確定記録する |
| 呼出し口 | 新規コマンド・新規権限なし。プラグイン内部の ops invocation point（`tryReleaseLifeXpReservation` → `releaseReservationAsync`）が既存の単一スレッド overhaul executor（`b302-overhaul-io`。executor不在時のみ同一スレッド直行）経由で実行し、証明確認はサービス実行時に内部で再確認される。現時点でプレイヤー／コンソールコマンドへの配線は無く、内部配線からのみ到達する。ファイル直接編集で `RELEASED` に書き換えない（連鎖が壊れ、証明にもならない） |
| `PENDING` の復旧 | 起動・周期処理で同一内容のまま照会する。FOUNDかつ受理内容一致で確定、NOT_FOUNDで同一固定操作（同一operationId・内容・量）のみを再送する（別内容・別サイズ再送は禁止）、照会不能なら予約保持＋所有者停止。FOUNDでも内容不一致なら `QUARANTINED`（解放対象には上記条件でなり得る） |
| アンカー孤児（`xp-nogrant`）の解決 | アンカーに未確定PENDINGが残る場合、(a) 対象の NO_GRANT/BASELINE エントリがジャーナルに正確に存在し、(b) ジャーナル現在headがアンカー高水位以上（同seqならhash一致）のときだけ確定する。エントリ不在（ジャーナル追記前のクラッシュ・巻戻し接頭辞）、headが高水位未満・同seqで別hash のいずれかならPENDINGのまま=ゲートはブロックを継続する（アンカー高水位は下げない）。`xp-grant` 孤児は予約状態が CONFIRMED/HELD/QUARANTINED/RELEASED のいずれかでジャーナル証明できるときだけ確定し、結果状態を記録する |

## 復元アンカー不一致の扱い

- Core / AxMinions / Life / Fugu台帳 / playerdata の世代が1つでも不一致・欠落・不明なら、**新規の発行・付与・課金・適用・受領確定をすべて止め、旧権利を保持**する。自動修復はしない。
- 同一世代内の古い正当な接頭辞（例: 1操作前のSHAが正しい台帳）も、最新確定高水位未満なら古いものとして扱い、再開しない。追跡台帳（`placement-generations` / `upgrade-evidence` / `life-xp-journal`）では、台帳headのseqがアンカー高水位より小さい場合は「古い接頭辞（巻戻し検出）」、同seqでhashが異なる場合は内容不一致として全経路をブロックする。回復は高水位側の正本を含む全体復元でのみ行い、アンカー側の高水位を下げて合わせない。
- `upgrades/`・`milestones/` の記録ファイル群は連鎖検証の対象であり、1ファイルでも破損・世代不一致があれば全経路をブロックする。
- `generation-pins.json` は連鎖検証と外部世代ゲートの両方で扱う: 破損（読取・検証・書込み失敗で `pinsBroken`）の時点で全経路をブロックする。外部プローブの観測は15分以内の新規鮮度が必須で、未配線・期限切れ・Core/Life/Ax のいずれか未確認、ピンとの不一致、Core最小件数・Lifeタプル・Ax世代の巻戻りもブロックする。なお `placement-generations.jsonl` と `generation-pins.json` 自体はアンカーCONFIRMEDの対象ではなく（高頻度更新のため）、その巻戻り検出はマニフェスト/世代ID不一致、intent/claim連鎖記録、アンカーのPENDING・高水位検査に依る。ピンを手編集して緩めない。
- 解消は、全正本を同一世代で揃えた全体復元（別承認の復旧手順）によるのみ。部分復元で新しい確定を巻き戻さない。
- `restore-generation.json` の `axBackupGenerationId` が欠落・空欄、または `generation-pins.json` の Axピンと不一致の場合も上記と同様に A/B/F を停止する（マニフェスト単体を編集して解消しない。Axバックアップ世代を含む全体復元で揃える）。

## AxMinions設定マイグレーションの運用

- 適用: `distribution\scripts\apply-axminions-minion-config.ps1 -Target <plugins\AxMinions>`（サーバー停止中のみ。稼働中検出時は `-Force` 無しで中止する）。
- バックアップとマニフェスト: `<serverRoot>\fugu-backups\axminions-migration\generation-<n>\`（原本コピーとSHA一覧）。
- 復元: `... -Restore -Generation <n>`。現状SHAがその世代の適用後SHAと一致する場合にだけ原本へ戻す（後からの手変更は上書きしない）。
- 想定外の値（カスタム設定等）がある場合は適用が無変更で中止される。無理に上書きせず、差分を確認して個別に判断する。
- seller の扱い（現行方針）: `stage-prod-26.2.ps1` は StageS5 のたびに生存する `plugins/AxMinions/minions/seller.yml` を**無条件に削除**する（seller 禁止維持）。AxMinions は起動時に jar から `seller.yml` を再抽出するため、この削除自体は耐久ゲートにならない。実ゲートは `AxSellerDenyListener`（give/place の cancel）と入手導線からの seller 除外であり、削除は stage ログに記録される運用上の除去として扱う。
