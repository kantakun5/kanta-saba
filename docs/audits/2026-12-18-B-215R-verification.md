# B-215R TAB 再統合 Phase 1 検証記録（2026-12-19）

- 計画書: [B-215R-TAB-REINTEGRATION.md](../batches/B-215R-TAB-REINTEGRATION.md) / 設計: [2026-12-18-B-215R-tab-design.md](2026-12-18-B-215R-tab-design.md)
- パトロール: [2026-12-18-B-215R-patrol.md](2026-12-18-B-215R-patrol.md) / Visual QA: [2026-12-18-B-215R-visual-qa.md](2026-12-18-B-215R-visual-qa.md)
- ブランチ: `feat/b215r-tab-reintegration`（基準 main `47fdde5a`、コミット `be108e06` → `81dd6f53` → `9d979bc2` → main `629e37f2` マージ `3a9ba25d`）
- 検証日時: 2026-12-18 23:00〜2026-12-19 00:30 JST

## 1. 実装スコープと Phase 1 境界

- B-215（`ae0e7243`）の TAB 機能（通常 TAB 6 列、左 Alt 統合 TAB UI、検索/詳細、専用チャネル、サーバー集計・privacy・vanish・座標/現金制御、Combat/RPG/Discord データ源、Trade ブリッジ、TAB シード）を最新 main へ再統合した。
- Core DB は **`V16__player_directory`** を追加。B-238 の V15 定義・履歴厳密検証・3 表構造検証を維持し、`MAX_SCHEMA_VERSION=16`、V16 のテーブル/PK/index 対象検証を追加。
- **`/pay` は Phase 1 対象外**。`api.pay`・`core.pay`・`paper.pay`・`V17`・`/pay` コマンド・`fugu.pay.use` 権限は存在しない。TAB 詳細の送金ボタン/入力は非表示、クライアントは `FGT1|pay` を送信せず、サーバーは PAY を金銭操作なしで拒否する。
- 旧 B-215 のリソースパック ZIP 差分は取り込んでいない。`document/STATUS.md` / `NEXT-CONTEXT.md` は作業ブランチで未編集（統合時に更新）。

## 2. ビルド・単体テスト（最終実行）

コマンド: `gradlew.bat :fugu-core-api:test :fugu-core-paper:test :fugu-trade:test :fugu-core-plugin:test :fugu-combat:test :fugu-rpg:test :fugu-discord-hub:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-core-plugin:jar --rerun-tasks --no-daemon`

| モジュール | tests | failures | errors | skipped | suites |
|---|---:|---:|---:|---:|---:|
| fugu-core-api | 181 | 0 | 0 | 0 | 28 |
| fugu-core-paper | 173 | 0 | 0 | 0 | 28 |
| fugu-trade | 37 | 0 | 0 | 0 | 4 |
| fugu-core-plugin | 340 | 0 | 0 | 1 | 54 |
| fugu-combat | 231 | 0 | 0 | 0 | 43 |
| fugu-rpg | 292 | 0 | 0 | 0 | 54 |
| fugu-discord-hub | 252 | 0 | 0 | 0 | 34 |
| fugu-companion-client | 816 | 0 | 0 | 0 | 124 |
| fugu-companion-fabric | 408 | 0 | 0 | 0 | 64 |
| **合計** | **2,730** | **0** | **0** | **1** | |

- 上記は最新 main（`629e37f2`、B-242k/B-255/B-256/B-245b 等を含む）をブランチへマージ後の最終実行値。マージ前は 2,706 tests 全 PASS。マージ後も全件 PASS（失敗0・エラー0・skip 1）。

- skip 1 は既知環境依存 `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`。`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence` は PASS。
- `:fugu-companion-fabric:compileClientBotJava` PASS。
- `test-tab-seed.ps1`: **RESULT PASS**（旧 stage ログ文言の FAIL を解消）。
- PowerShell Parser（stage-prod / apply-tab-groups / tab-groups-diff / test-tab-seed）: errors=0。`git diff --check` PASS。
- 最終 JAR: `FuguCompanion-0.1.6-S9.jar` size 16,958,725、**BOT_HITS=0**、PAY_ENTRIES=0、TAB_ENTRIES=18。
- `FuguCore-0.1.0-S3.jar` SHA-256: `62b896b58af9df66e0667b34fc39e1a380e84c98cc34c3fc8cd459c486ff6013`。

## 3. マニフェスト・ステージ

- `distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` SHA-256 を新 JAR に更新し、`compute-deployment-id.ps1` で deploymentId を再計算:
  - `deploymentId = bf9477fd873bf1004a7eee9be1fa6d315c74a9b8f3588c65dc490681f76aba88`
- ステージ先: **slot-3**（`%LOCALAPPDATA%\fugu-verify\slot-3`）。最終ステージ runId `stage-20261218151946-df405520`、INFRA Step1 閉鎖〜Step4 開門、`PREFLIGHT passed=true`、`Staged production runtime -> slot-3`。
- 使用 `-BackupRoot %LOCALAPPDATA%\Temp\fugu-b239-infra-root`（slot-3 の既存 bootstrap と一致）。
- 既存 `plugins/TAB/groups.yml` は stage で上書きされないため、新シードを明示適用:
  - `apply-tab-groups.ps1 -Target <slot-3> -ReplaceExisting -ConfirmApply`
  - バックアップ: `plugins/TAB/groups.yml.bak-20261218-151002`
- ステージ後 preflight: paper-server / vault-unlocked / fugu-core-plugin の SHA 一致。

## 4. 独立パトロール（最終）

- 異種混成 4 体＋差分再パトロールの詳細は [2026-12-18-B-215R-patrol.md](2026-12-18-B-215R-patrol.md)。
- 最終結果: 全領域 **P0=0 / P1=0**。主要 P1/P2（取引 concealed/presence oracle、TabPreferences fail-open、concealed 詳細形状、coop 座標漏洩、現金 concealed、PAPI 不在時、TabRpg 破損上書き、プライバシーストアの null/コメント境界）は修正・再確認済み。
- 非ブロッキング残存（P2/P3）: `lastSeen` 時系列相関（Phase 2/別バッチ候補）、複数行フロー YAML の手書き null、V16 index UNIQUE、Javadoc 等。

## 5. 実機検証（実クライアント OpenGL・2 回連続）

- コマンド: `real-client-test.ps1 -Scenario tab-overhaul-ui -RequireCompanion -Target %LOCALAPPDATA%\fugu-verify\slot-3 -TimeoutSec 420`
- 最終 Run 1: `20261219-002055-slot-3-p33396-tab-overhaul-ui` — **PASS**
- 最終 Run 2: `20261219-002158-slot-3-p29524-tab-overhaul-ui` — **PASS**
- 両 Run 共通: `clientExitCode=0` / `timedOut=false` / `reportPass=true` / `screenshots=4` / `fuguErrors=0` / `companionGateVerified=true` / `configureAccepted=true` / `legacyFailOpen=false`、`config.yml`・`server.properties`・`ops.json` の before=after SHA-256 一致。
- ステップ（各 Run 6/6 PASS）:
  1. `join_world` — fugubot1 参加
  2. `01_vanilla_tab` — 通常 TAB 6 列＋Jukebox フック（ミニマップ非交差）
  3. `02_tab_overlay_open` — 統合 TAB 画面（wide=true, rows=1）
  4. `03_tab_overlay_detail` — `fugu:tab_s2c` 詳細（lines=8）
  5. `04_tab_overlay_pay_hidden` — 送金 UI 非表示/無効（pay input mode なし）
  6. `cleanup_and_verify` — 4 スクリーンショット検証
- 証跡コピー: `docs/audits/2026-12-18-B-215R-evidence-shots/run1/`・`run2/`（各 PNG 4 枚＋summary/report）。
- 元証跡: `distribution/spikes/evidence/real-client/20261219-002055-slot-3-p33396-tab-overhaul-ui/`、`20261219-002158-slot-3-p29524-tab-overhaul-ui/`。
- 途中の初回・v2 実行（23:48〜23:57）は、目視で見つけたミニマップ重なり・バッジ低コントラストの修正前だったため最終証跡から除外し、修正後に取り直した。

## 6. Visual QA（独立・画像入力モデル）

- 初回（`agy-neon-xhigh` → `harness_bus_call_agy gemini-4-neon-high`）: **FAIL P0=0/P1=2/P2=3/P3=2**
  - P1-1 統合 TAB 左ペインのステータスバッジ「不明」低コントラスト＋下枠はみ出し
  - P1-2 通常 TAB の戦闘職/Jobs/現在地が `—`（検証 slot の既存 groups.yml 旧シード未適用）
- 修正:
  - バッジ `badgeH=11`/`badgeY=card.y()+1`/テキスト `badgeY+2`、HIDDEN/UNKNOWN 色を `McUiPalette.DARK_TEXT_MUTED` へ。`TabStatusStyleTest` に WCAG コントラスト ≥4.5 ガード追加。
  - 検証 slot-3 へ新 TAB シードをバックアップ付き適用。
- 最終（`harness_bus_call_agy gemini-4-neon-high`・8 枚目視）: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**
  - P3: `VC: VC未定` の表記重複、`所持金: 未定`（現金キャッシュ初回未取得）。Jukebox チップは音楽未再生のため未表示（仕様どおり）。

## 7. 2-Bot ライブ回帰（既存安定シナリオ）

- シナリオ: `b200-companion-required`（slot-3）
- Run 1: `20261219-002437-custom-p4156-b200-companion-required.json` — **pass=true / steps=5 / fuguVia=0**
- Run 2: `20261219-002518-custom-p23700-b200-companion-required.json` — **pass=true / steps=5 / fuguVia=0**
- 備考: ステージで deploymentId が変わったため、slot-3 の既存 claim-proofs テストフィクスチャ（旧 deploymentId の anchor/claim-proofs.db と preflight 用 external-ledger）が起動時に deployment mismatch を出した。検証スロットのテストフィクスチャのみをバックアップ退避し、external-ledger-path を `%LOCALAPPDATA%\Temp\opencode\b215r-slot3-restore-ledger.jsonl` に隔離して新 deploymentId で再初期化し、上記 2 回連続 PASS を取得した。**slot-1 の共有台帳・本番 DB・本番環境には触れていない**。
- 最終的に `live-test.ps1` の設定復元（companion-required/config.yml/server.properties/ops.json）SHA-256 一致を確認。

## 8. 未検証・既知の非ブロッキング

- 物理 Left Alt 長押し 300ms ラッチ・Alt 解放・フォーカス喪失クローズ（clientBot の自動起動のため未実施）
- 狭幅（wide=false）1 ペイン切替の実機表示
- 複数プレイヤー同時接続での他者行選択・スクロール・実取引開始の E2E
- 実 `/pay` 送金確定（Phase 2・本バッチ対象外）
- `coords-visible-worlds` に通常ワールドを設定した座標表示
- Jukebox 再生中の聴取チップ表示（音楽未再生のため未確認）
- 既知 P3: `VC: VC未定`、`所持金: 未定`（初回キャッシュ）、およびパトロール記録 §3 の項目
- 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit は未接触

## 9. 計画書の最終監査官提出
- 計画書・設計メモ・衝突分析を Dot 監査キューへ提出済み（受付ID `ada0156404b2649df2c03fbde3a949cd431ecd6c13dbb324139b63700dd2c2ca`）。
- 本記録時点で判定票は `status=not_returned`。実装前パス提出は実施済み。
