# ミニオン運用 — 保留・隔離と手動解決（B-302）

対象: `plugins/FuguMinionBridge/` のアップグレード意図、マイルストーン受取記録、生活職XP予約・観測記録、および復元世代アンカー。
関連: [S5-4-AXMINIONS.md](S5-4-AXMINIONS.md) / 実装契約追補（`docs/audits/2026-12-20-B-302-implementation-contract-addendum.md` R4〜R10）

## 原則

- 不確定・不一致の記録は**保留・隔離のまま保持**する。自動返金・自動再課金・自動再付与・自動再適用・記録削除はしない。
- ファイルを消す・書き換えることで「解決」しない。状態遷移は、関係する全正本（Core / AxMinions DB / Fugu台帳 / Life / 外部アンカー）の照合が一致した場合にだけ、運用者が記録を残して行う。
- 解決のために**新しい管理コマンドや権限を増やさない**。既存の管理者権限のまま、台帳ファイルとCore・Life・AxMinionsへの照会結果を根拠に手動で判断する。
- 復元は世代単位のみ。ファイル単位の部分巻戻しはしない（新しい既確定の課金・受領・XPを失わせるため）。
- A（アップグレード徴収）/ B（マイルストーン受取）/ F（生活職XP）と新規UI操作は、隔離検証で開放条件の証拠が揃うまで**既定 OFF**。本書の手順は、有効化後の保留・隔離を扱うためのものである。

## 対象台帳

| 台帳 | 内容 | 保持条件 |
|---|---|---|
| `upgrades/<intentId>.json` | アップグレード意図（PREPARED / CHARGING / COMMITTED / APPLIED_PENDING_VERIFY / APPLIED_UNVERIFIED_RECEIPT / QUARANTINED_* / FAILED_DEFINITE 等） | 終端確定（APPLIED_VERIFIED の記録完了、または確定失敗の証明）まで保持。削除は端末確定後のみ |
| `milestones/<claimId>.json` | マイルストーン請求のキャッシュ・保留記録（正本はCoreの `(owner, stage)` 恒久キーと受領証明） | `DELIVERED_CONFIRMED` 相当の確定まで保持。隔離時は再発行・消費・削除なし |
| `life-xp/<eventId>.json`、`life-xp-state.txt` | XP予約（PENDING / CONFIRMED / DAY_MISMATCH_HOLD / 隔離）と観測カーソル（BASELINE_NO_GRANT / NO_GRANT はLifeへ送らない） | 未解決予約は予約から除かず保持。観測カーソルは未解決予約と重なる間は進めない |
| `placement-generations.txt` | ミニオン個体・設置世代の耐久記録 | 世代は単調増加・再利用しない。欠落時は新規処理を止める |
| 外部アンカー（復元対象外） | 不可逆操作前の `PENDING` と全正本一致後の `CONFIRMED`、最新確定高水位 | 欠落・読取不能・古い接頭辞（高水位未満）なら新規発行/付与/課金/適用を止め、旧権利を保持 |

## 手動解決の共通手順

1. 対象を固定する（プレイヤー、ミニオン個体ID・設置世代・座標、intentId / claimId / eventId、from/toレベル、`operationId`・冪等キー）。
2. サーバーが停止中であることを確認する（稼働中のファイル編集・削除は禁止）。
3. バックアップ世代と外部アンカーを照合する。世代不一致・アンカー欠落・正本だけ確定して外部が未確定・同じ件数で内容が別、のいずれかなら**再開しない**（新規処理 OFF、旧権利保持）。
4. 権威側を照会する（書き込みはしない）:
   - アップグレード: Core台帳 `lookupSinkChargeAsync`（同一冪等キーのみ。再送・新規キー発行はしない）、AxMinions DB行の読戻し（同一 `id`・level・owner・type・location）。
   - マイルストーン: Core `lookupRewardByKey`（`(owner, stage)` 恒久キー）と `lookupDelivery`（`FULFILLED_PROVEN` かつ受領証明の一致）。`UNCLAIMED_AVAILABLE` / `CLAIM_IN_PROGRESS` は保留、`FULFILLED_UNPROVEN_ANOMALY` / `CLAIM_QUARANTINED` / `CANCELLED_OR_EXPIRED` は隔離のまま。
   - XP: `LifeActivityAcceptanceQuery`（同一 `operationId` の受理内容・`acceptedDayKey`・digest）。照会不能は保留（予約を解かない）。
5. 全正本が同一操作・同一内容・同一世代で一致した場合に限り、運用者が根拠（照会結果とSHA）を運用記録に残し、意図の状態を次へ進める判断を行う。1つでも未確定・読取不能・不一致なら保留・隔離を維持する。
6. 解決したら、対象の台帳ファイル・関連正本・外部アンカーの状態を一式で記録する（どの正本をどの順で確認したか）。推測での確定・現在レベルだけからの成功証跡の再生成はしない。

### upgrade intent の個別注意

- `CHARGING` のまま不明（例外・タイムアウト・UNKNOWN）: 同一キーのlookupのみ。新しい課金・自動返金・記録削除はしない。
- `COMMITTED` だが対象不一致（個体・世代・所有者・レベル・要件）: `QUARANTINED_MISMATCH` として保持。別個体・別世代へ適用しない。
- `APPLIED_UNVERIFIED_RECEIPT`（適用証跡の追記失敗・欠落）: DBの現在レベルが `toLevel` でも成功証跡を再生成しない。元の適用タスク記録が完全に一致した場合のみ確定を検討する。
- 停止処理中に確定できなかった意図（`APPLIED_PENDING_VERIFY` / `STOP_UNRESOLVED`）: 再起動後も当該個体への新規課金・適用を遮断したまま、証跡とDBを照合する。

### milestone reward の個別注意

- 発行（CoreにAVAILABLE entitlementが存在）だけでは受領ではない。消費確定は `FULFILLED_PROVEN` とguard通過の受領記録を照合できたときのみ。
- payloadのミニオン種別・実物PDC（type / level / statistics / charge）が権威記録と不一致なら、許可7種の別種であっても権利を保持して停止する（別種を配らない）。
- 古いバックアップのローカル件数を初回扱いにして、別 `claimId` で既発行の段階を再発行しない。

### XP event の個別注意

- `PENDING`（結果不明）・`DAY_MISMATCH_HOLD`・照会不能は予約に残し、水位（観測カーソル）も進めない。別日への再送・別サイズでの再送は禁止。
- 確定は、同一内容（`operationId` / parent / count / digest / 予約日＝受理日）の照合が一致した場合のみ。
- `BASELINE_NO_GRANT` / `NO_GRANT` はLifeへ送らず、XP・予約・日次枠を変更しない。既にLifeへ送ったか不明な操作を無付与観測へ付け替えない。
- 日次上限は base XP 500/人（`count` は残枠と増分の小さい方だけ。例: 残枠10・増分15なら10だけ予約・付与し、残り5は棄却して翌日へ繰り越さない）。

## 復元アンカー不一致の扱い

- Core / AxMinions / Life / Fugu台帳 / playerdata の世代が1つでも不一致・欠落・不明なら、**新規の発行・付与・課金・適用・受領確定をすべて止め、旧権利を保持**する。自動修復はしない。
- 同一世代内の古い正当な接頭辞（例: 1操作前のSHAが正しい台帳）も、最新確定高水位未満なら古いものとして扱い、再開しない。
- 解消は、全正本を同一世代で揃えた全体復元（別承認の復旧手順）によるのみ。部分復元で新しい確定を巻き戻さない。

## AxMinions設定マイグレーションの運用

- 適用: `distribution\scripts\apply-axminions-minion-config.ps1 -Target <plugins\AxMinions>`（サーバー停止中のみ。稼働中検出時は `-Force` 無しで中止する）。
- バックアップとマニフェスト: `<serverRoot>\fugu-backups\axminions-migration\generation-<n>\`（原本コピーとSHA一覧）。
- 復元: `... -Restore -Generation <n>`。現状SHAがその世代の適用後SHAと一致する場合にだけ原本へ戻す（後からの手変更は上書きしない）。
- 想定外の値（カスタム設定等）がある場合は適用が無変更で中止される。無理に上書きせず、差分を確認して個別に判断する。
