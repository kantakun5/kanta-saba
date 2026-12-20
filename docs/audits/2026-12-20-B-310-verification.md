# B-310 検証・独立パトロール記録（Fugu TV 一般販売＋公開履歴の既定ON化）

- **状態**: `CLOSED PASS`（2026-12-20・独立パトロール 4 体全員 `P0=0 / P1=0`。`main` 統合ハッシュは統合後に追記）
- **検証日**: 2026-12-20
- **バッチ計画書**: [B-310-TV-GENERAL-SALE-ENABLE.md](../batches/B-310-TV-GENERAL-SALE-ENABLE.md)
- **設計メモ**: [2026-12-20-B-310-tv-general-sale-enable-design.md](2026-12-20-B-310-tv-general-sale-enable-design.md)
- **起点 `main` HEAD**: `bf0b559c` / 作業ブランチ: `feat/b310-tv-general-sale-enable`
- **対象リリース段階（B-307 4段階フロー）**: **Stage 1（検証環境＋隔離検証スロット `slot-3` での確認・問題解消＋SHA-256 完全原状回復）**。Stage 2 以降は別段階（実ベータ・本番未接触）。

---

## 1. 保護境界・非接触確認

- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/`（`pins.json` 含む）一切未接触。
- **実ベータ環境**: `C:\Users\12100f\Desktop\26.2 beta` 一切未接触。
- **人間用検証環境**: `C:\Users\12100f\Desktop\26.2`（`slot-1`）一切未接触。
- **秘密・OP 名保護**: `secrets/`・`*.secret`・`ai-worker/` 非接触、ボットは `fugubot1` のみ使用（人 OP 名 5 名一切不使用）。秘密値の出力なし。
- **並列セッション規律**: 作業ブランチ上の変更は `fugu-tv` のテンプレート設定・テスト 1 本と `docs/batches`・`docs/audits` の新規文書・証跡のみ。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集（`main` 統合時に更新）。`distribution/` 既存ファイル・他モジュール・`distribution/manifests` は未編集。

---

## 2. 変更ファイル一覧

1. `fugu-tv/src/main/resources/config.yml` — `purchase.enabled: true`・`public-history.enabled: true`、コメント更新のみ。他キー・数値（`verify-harness-enabled: false`, `auto-refund-on-delivery-failure: false`, `external-catalog.enabled: false`, `admin.*: false`, `public-history.max-entries: 50`, `retention-days: 30`, `quote-ttl-ms: 60000`, `player-max-tvs: 3` 等）は不変。`SHA-256: AA5BB353364A1ABB0445A503318BE3724D92362329FB6266ED768990EFEEE1D3`（2,005 bytes）
2. `fugu-tv/src/test/java/dev/fugu/tv/config/TvConfigAndLaunchTest.java` — 既存 15 テスト非破壊（追加後 16 テスト全 PASS）、新規 1 テスト `packagedConfigDefaultsEnablePurchaseAndPublicHistoryOnly` 追加（同梱 `/config.yml` 実読込で一般 JAR の PURCHASE/PUBLIC_HISTORY 既定ON・他5機能OFF、検証 JAR 全7機能OFF、数値不変を検証）。`SHA-256: 05CE4BFAF5CE2036660513B9D8E985B12D6AF91B2AC4AF7CC04397A9A27DE480`（27,756 bytes）
3. `docs/batches/B-310-TV-GENERAL-SALE-ENABLE.md`（新規計画書）
4. `docs/audits/2026-12-20-B-310-tv-general-sale-enable-design.md`（新規設計メモ）
5. `docs/audits/2026-12-20-B-310-verification.md`（本記録）＋ `docs/audits/2026-12-20-B-310-evidence/`（証跡）

- Java 本体コード（`TvPluginConfig` 等）は無変更。`git diff --check` 異常なし。

---

## 3. 単体テスト・静的検査・JAR 検証

- **実行コマンド**: `.\gradlew.bat :fugu-tv:test :fugu-tv:check :fugu-tv:jar --rerun-tasks --no-daemon --console=plain`
- **結果**: **`BUILD SUCCESSFUL`**（44 tasks executed）。
  - JUnit XML 集計: **`22 suites / 320 tests / failures 0 / errors 0 / skipped 0`**（[unit-tests-b310-summary.json](2026-12-20-B-310-evidence/unit-tests-b310-summary.json)）
  - `:fugu-tv:check` 内 `gate1CandidateManifest` 実行・`inspectionA passed=true inspectionB passed=true`
  - 生成 JAR:
    - `FuguTv-0.1.0-TV.jar` 607,183 bytes / `SHA-256: 009ADED8C6027167F28F9876803E030700AA6CCBAEC06B96D2C3583E63FF99D8`
    - `FuguTv-0.1.0-TV-verify.jar` 657,392 bytes / `SHA-256: 0B1F4716943B24B12CF6B4FF5DEED86F890B043466EBEFE98734A29920EEBD63`
  - 一般 JAR 内 `config.yml` 実測（[jar-config-check.txt](2026-12-20-B-310-evidence/jar-config-check.txt)）: `purchase.enabled: true`, `purchase.verify-harness-enabled: false`, `purchase.auto-refund-on-delivery-failure: false`, `public-history.enabled: true`, `public-history.max-entries: 50`, `public-history.retention-days: 30`, `external-catalog.enabled: false`, `admin.issue-commands-enabled: false`, `admin.no-return-remove-enabled: false`, `limits.player-max-tvs: 3`。
- 証跡ログ: [unit-tests-b310-final.log](2026-12-20-B-310-evidence/unit-tests-b310-final.log)
- main 取り込み後再実行: `git merge main`（当時 main `058f2e94`、B-308・B-243c-e4 取り込み済み）後に `:fugu-tv:test --rerun-tasks --no-daemon` を再実行し **`BUILD SUCCESSFUL`**（44 tasks executed）。証跡: [unit-tests-b310-postmerge.log](2026-12-20-B-310-evidence/unit-tests-b310-postmerge.log)（`SHA-256: C8EDA4977A33D84D956B49BAAF4250A4CE27E3852FDD0D71EFFFFF3CACB4FA9C`）
- 主要証跡 SHA-256: `unit-tests-b310-summary.json` = `51C63B60ADBBAC510421DB1A5DE082B90CF339B028A3F1BFD10041BD0B635D2A`、`jar-config-check.txt` = `24AB29513824D1B60D3274058517A25CD382E00CB6DB7652468B58E142B8ECAF`、`slot3-restore-verification.json` = `0C3B26F170DF803217242CF61112CE5A28A82A4560F59D748041E70EC8474369`。

---

## 4. Stage 1 隔離ライブ検証（`slot-3` 排他リース `lease-73aab77f2e53`）＆原状回復

### 4.1 検証前の環境整備（既知の検証スロット側残置への一時対処・すべて原状回復済み）

`slot-3` の事前状態は B-309 等の過去検証の残置により以下が崩れていたため、フル SHA-256 バックアップ（対象 2,236 ファイル＋外部 claim-proof 台帳）を取得したうえで検証中のみ一時対処した。

1. **`.fugu-infra/maintenance.lock.json` が `IN_PROGRESS_STAGE`（runId `stage-20261220093618-322995fd`）のまま残置**していたため、`Set-FuguMaintenanceLockState -State CLEAR` でクリーン化してから新規ステージを実行（検証後もクリーン状態を維持。復元検証はクリーン化前のスナップショットと全一致を確認）。
2. **`distribution/configs/axminions/messages.yml` の CRLF 既知問題**: ステージ中のみ LF 正規化し、対象 `plugins/AxMinions/messages.yml` がカスタム状態で B-302 migration に拒否されたため検証中のみ新シードへ一時差し替え（いずれも検証後に `git checkout --`・スナップショット復元で原状回復）。
3. **`FuguCore` claim-proof 台帳の deployment id 不整合**（既存スロット残置）: 既存 `claim-proofs-anchor.json`・`claim-proofs.db`・外部台帳 `b215r-slot3-restore-ledger.jsonl` を一時退避して新 deployment で再初期化（B-234b-2 と同手順）。
4. **B-271 系ジャーナル欠落残置**（`FuguBags`/`FuguCooking`/`FuguPlayerUx` の既存データに対し operation journal 不在のため起動エラー）および **`FuguVillagerBridge` purchase-orders 初回承認なし**: 検証中のみ該当データを退避し、`distribution/scripts/issue-villager-purchase-init-approval.ps1`（純 7-bit ASCII・本番/ベータ拒否スクリプト）で `purchase-orders.init-approval` を正規発行して fresh 初期化。
- 上記対処はすべて検証環境内の一時操作で、終了時にスナップショットから完全復元した（§4.3）。

### 4.2 ステージ＆ライブテスト 2 回連続 PASS

- ステージ: `stage-prod-26.2.ps1 -Target <slot-3> -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord -SkipBuild` → **EXIT=0**（`runId=stage-20261220112621-a0b26f23`, `controlEpoch=40`）。`FuguTv.jar` は上記 JAR SHA と一致。`plugins/FuguTv/config.yml` に新テンプレートを配置（`SHA-256: AA5BB353364A1ABB0445A503318BE3724D92362329FB6266ED768990EFEEE1D3`、ソースと一致）。
- シナリオ: `b234b2-fugu-tv-general`（B-234b-2 既存・無変更、`fugubot1` のみ、`live-test.ps1 -NoCoord -NoShots`・実行中のみ `companion-required:false` と overlay `b234b2-tv-general-sale.yml` はハーネスが SHA-256 復元）。

| ラン | 結果 | ステップ | `newErrorCount` | `fuguOrViaErrorCount` | 証跡 |
|---|---|---:|---:|---:|---|
| Run 1 | **PASS** | `8/8` | 2 | **0** | [live-b234b2-tv-general-run1.json](2026-12-20-B-310-evidence/live-b234b2-tv-general-run1.json)（`SHA-256: 054C2BE9DF1798095D411EF54503A2343376D3480350627A040AF186DEDB2B18`） |
| Run 2 | **PASS** | `8/8` | 2 | **0** | [live-b234b2-tv-general-run2.json](2026-12-20-B-310-evidence/live-b234b2-tv-general-run2.json)（`SHA-256: 05029EAC4FBFDDC46EDEA0EDE9A5912AE9DFC6E9C2EC3A91FAD128F20772B1D9`） |

- 両ランで確認した内容（8/8 ステップ）: 株価ボード `blocks` 解放→`/shop` トビ棚に TV 3 SKU 表示→FTC1 拒否系（buyer mismatch / price tamper / expired quote）→FTC1 実購入（`5,000C`）＋`/fugu claim`＋設置（`GENERAL_ORDER`）＋`/tv pickup` zero-loss 回収→再設置＋fixture 再生＋`tv_public_history` 記録＋`FTH1` QueryHomePage 露出→3 台上限（4 台目拒否・未消費）→`/shop sell` 売却保護拒否。
- `newErrorCount=2`（両ラン共通・いずれも `fuguOrVia=false`）: (1) `FuguProposalBridge` 開発用シークレット警告（既知・verify のみ）、(2) PlaceholderAPI 外部 API HTTP 524（ローカル検証環境のネットワーク・本バッチ非関連）。`fuguOrViaErrorCount=0`。
- 初回試行（2 回・FAIL）は §4.1 の既知残置（claim-proof 台帳不整合／B-271 ジャーナル欠落）による環境起因で、シナリオ実装・本バッチ差分は原因ではない。失敗ログ証跡は [live-b234b2-tv-general-run1-FAIL.json](2026-12-20-B-310-evidence/live-b234b2-tv-general-run1-FAIL.json) / [live-b234b2-tv-general-run1-FAIL2.json](2026-12-20-B-310-evidence/live-b234b2-tv-general-run1-FAIL2.json) として保持。
- ステージログ: [stage-slot3-b310.log](2026-12-20-B-310-evidence/stage-slot3-b310.log)（`SHA-256: 77866706AEC0045676495983ED05408A893D351C36D9AC6935D10ED789E3B0B0`）

### 4.3 `slot-3` 完全原状回復・リース解放

- 実行前に取得したバックアップ（2,236 ファイル＋外部 claim-proof 台帳、`plugin-backups` 662 エントリ一覧）から robocopy `/MIR` 復元＋`plugin-backups` 新規 35 ファイル削除＋外部台帳復元。
- 復元検証結果（[slot3-restore-verification.json](2026-12-20-B-310-evidence/slot3-restore-verification.json)）: **`ok=true` / `entryCount=2236` / `verifyMismatch=0` / `strayAfter=0` / `externalLedgerMatch=true`**（外部台帳 SHA-256 `1983AE1457C312BA9EB2EE8E45A1AAAED88F01D40C17D2EAA56D70AF06BC4BFF`）。復元一致確認後に、事前から残置していた `maintenance.lock.json` の `IN_PROGRESS_STAGE` のみ `CLEAR` へクリーン化（`staleMaintenanceLockCleared=true`）。
- `fugu-coord.ps1 release -LeaseId lease-73aab77f2e53` 正常解放。一時バックアップ・退避物は削除済み。

---

## 5. 独立 Read-Only パトロール 4 体結果

| パトロール | モデル | 担当範囲 | 判定 | 指摘 |
|---|---|---|---|---|
| **Patrol A** (`ses_d6cbc7610ffez1t6MiL49VOFLs`) | `opencode-go/muse-ember-1.1#max` | 計画・設計・config テンプレート差分・数値不変・コメント正確性 | **PASS (`P0=0 / P1=0 / P2=0 / P3=2`)** | 変更は2キー＋コメントのみ・数値不変・matrix整合を実測確認。P3 2件（計画書の状態表記・Stage 2 既存 config 保持の注記）は反映済み |
| **Patrol B** (`ses_d6cbc75dfffecEv4Mjo2rFV4XQ`) | `opencode-go/muse-ember-1.1#max` | テスト妥当性（実リソース読込・封印5機能・verify matrix・既存テスト非破壊）・JAR 検証 | **PASS (`P0=0 / P1=0 / P2=1 / P3=2`)** | JUnit 22/320/0/0/0・JAR 実値・リソース誤読なしを実測確認。P2 1件（既存テスト件数表記を「4」→「15」へ訂正）は反映済み。P3は証跡抜粋配置・既定値アサーションの注記のみ |
| **Patrol C** (`ses_d6cbc75dfffdjyfIXJVz9FSa5m`) | `opencode-go/muse-ember-1.1#max` | 保護境界・変更ファイル範囲・秘密/人OP名・検証証跡整合 | **PASS (`P0=0 / P1=0 / P2=0 / P3=2`)** | 変更範囲・秘密/人OP名0件・復元検証・§4記載整合・SHA一致を実測確認。P3 2件（追加証跡の SHA 記載・クリーン化根拠の間接裏付け）は主要証跡 SHA を追記済み |
| **Patrol D** (`ses_d6cbc75d0ffe6jiB3XdW7qnQa8`) | `opencode-go/subq-savant-1.4-free`（low） | 異種モデル横断監査（全差分・単体独立集計・JAR config・ライブ証跡・原状回復証跡） | **PASS (`P0=0 / P1=0 / P2=0 / P3=1`)** | 差分範囲・2キー変更・JUnit 22/320/0/0/0・run1/2 `pass=true, 8/8, fuguOrVia=0`・restore `ok=true, mismatch=0, stray=0`・jar-config 整合を独立実測。P3 1件（状態表記の更新）は反映済み。`#max` は MCP ブリッジ 240s 上限超過のため同一モデル `#low` で完走 |

---

## 6. 未検証境界（明記）

1. **実クライアント Companion UI での TV パネル表示・購入操作の目視／手触り**: 本バッチは設定既定値の変更のみで UI・配線は B-234b-2 検証済み経路の再利用。実クライアントでの最終目視はユーザー確認領域。
2. **Stage 2〜4（B-307 4段階フロー）**:
   - Stage 2（ベータ統合パック作成＆`%LOCALAPPDATA%\Temp\opencode\` 一時コピー起動スモーク）: 未実施。`stage-beta-26.2.ps1` は本テンプレートを `plugins/FuguTv/config.yml` としてコピーするため、次回 Stage 2 パック構築時に既定ONで反映される（新規ステージ時のみ。既存 `config.yml` は保持される）。
   - Stage 3（実 `C:\Users\12100f\Desktop\26.2 beta` 反映）: ユーザー指定タイミング待ち（未接触）。
   - Stage 4（本番 `C:\Users\12100f\Desktop\26.2 - コピー`／`pins.json` 配備）: その会話での明示 OK まで完全待機（未接触）。既存本番 `FuguTv/config.yml` は自動上書きされない。
3. 実ベータ既存 `plugins/FuguTv/config.yml` の現在値は未確認（未接触）。既存値が `false` の場合は Stage 3 手順 B の設定差分反映で別途承認が必要。
