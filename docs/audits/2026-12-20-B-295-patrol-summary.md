# B-295 独立パトロール総括（初回＋差分再確認）

- 実施日: 2026-12-20
- 対象: 実装コミット `96d41401`（初回）→ パトロール指摘修正コミット `70d5e66c`（差分）
- 編成: Ember 1.1 Max パトロール ×3（A/B/C）＋ SubQ Savant 1.4 max パトロール ×1（D）＝ 並列 4 体・各 New セッション・Read-Only

## 1. 初回パトロール結果

| パトロール | 対象 | 判定 | P0 | P1 | P2 | P3 | 記録 |
|---|---|---|---:|---:|---:|---:|---|
| A | `fugu-proposal-contract` / `fugu-proposal-bridge`（`ProposalSecretPolicy` 移設） | PASS | 0 | 0 | 0 | 1 | [patrol-A](2026-12-20-B-295-patrol-A.md) |
| B | worker `JsonMini` / `EconomyProposalWorkerMain` / `SaturatingMath` | PASS | 0 | 0 | 0 | 5 | [patrol-B](2026-12-20-B-295-patrol-B.md) |
| C | worker `JevClient` / `JevAssembly` 飽和加算・テスト回帰 | PASS | 0 | 0 | 0 | 2 | [patrol-C](2026-12-20-B-295-patrol-C.md) |
| D | Savant — `distribution` 運用スクリプト・タスク登録・ops docs | CONDITIONAL | 0 | 0 | 3 | 8 | [patrol-D](2026-12-20-B-295-patrol-D.md) |

- 主な指摘: A-01（`Decision.toString` の secret 露出）、C-01（Jev トークン合算飽和）、D-01（`FUGU_VERIFY_SHARED_ROOT` のテストモード限定・既定ルート固定）、D-02（`schtasks` 日本語 CP932 デコード）、D-03（ルート reparse 事前検査）、ほか P3。
- D の P2 3 件は必須修正として対応。A/B/C の P3 も可能な範囲で対応。B-04 は非ブロッキング P3 として受容。

## 2. 修正コミット `70d5e66c`

- Java 側: A-01（`ProposalSecretPolicy.Decision.toString` で `secret=[redacted]`）、B-01（設計・計画へ不正 JSON 500 を明記＋テスト）、B-02（CLI 境界テスト追加）、B-03（子 JVM で環境変数 production 経路テスト）、B-05（`Running.close` 二重呼出・混合ネスト 32/33 テスト）、C-01（`JevClient.merge` トークン飽和）、C-02（assert 厳密化）。
- スクリプト側: D-01〜D-03 必須修正、D-04〜D-09・D-11 対応、D-05 のロールバックガード、D-06 改行保持/schemaVersion、D-07 deployment-id 文字種検証、D-08 TEMP 二重ガード、D-09 起動成功経路・XML well-formedness・ログローテーションテスト。D-10 は固定ルート＋共通解決で実質対応（P3 受容）。
- 統合テスト: Gradle 126 件（contract 47 / bridge 22 / worker 57、失敗0・skip5 既知）、`test-b295` 163 件、`test-b221d-watchdog` 116 件 PASS。

## 3. 差分再確認結果（全員 PASS）

| パトロール | 判定 | 集計 | 残指摘 |
|---|---|---|---|
| A | **PASS** | P0=0/P1=0/P2=0/P3=0 | なし（A-01 OK） |
| B | **PASS** | P0=0/P1=0/P2=0/P3=1 | B-04 のみ受容（防御的伏字は将来検討） |
| C | **PASS** | P0=0/P1=0/P2=0/P3=0 | なし（C-01/C-02 OK） |
| D（Savant） | **PASS** | P0=0/P1=0/P2=0/P3=2 | R-01（テストモード TEMP 判定の realpath 解決推奨）、R-02（非 `-Once` finally 停止・infra 系ロールバックの Fixture テスト未実施）— いずれも非ブロッキングで実機検証/将来対応 |

- 裏取り: A=contract 47/bridge 22 PASS、B=worker 57 PASS、C=worker 57 PASS、D=`test-b295` 163 PASS・`test-b221d-watchdog` 116 PASS。保護 4 ファイル（`register-user-tasks.ps1`/`watchdog-prod.ps1`/`watchdog-services.example.json`/`test-b221d-watchdog.mjs`）は無変更。テストは一時 Fixture のみで実スロット・実タスク・8798・実共有ルート未接触。

## 4. 判定

- **独立パトロール合格（P0=0 / P1=0 / P2=0）**。Phase 3 のライブ検証（`ai-price` 2 回連続、共有ワーカー実機常駐・自動再起動・非干渉）へ進行可。
