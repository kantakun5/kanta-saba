# B-243c 共通基盤 検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 共通基盤完了・5分割は別セッション実行待ち）
- **main 統合**: `5009bb88`（2026-12-20、`merge(B-243c): 外部Paperプラグイン選定31 JAR共通基盤と5分割計画を統合`）
- **計画書**: [B-243c 共通基盤＋5分割](../batches/B-243C-EXTERNAL-PAPER-PLUGINS.md)（子計画: [B-243c-1](../batches/B-243C-1-EXTERNAL-INFRA-PLUGINS.md) / [B-243c-2](../batches/B-243C-2-EXTERNAL-VISUAL-MINING-PLUGINS.md) / [B-243c-3](../batches/B-243C-3-EXTERNAL-LOGISTICS-VEHICLE-PLUGINS.md) / [B-243c-4](../batches/B-243C-4-EXTERNAL-ADMIN-CHAT-PLUGINS.md) / [B-243c-5](../batches/B-243C-5-EXTERNAL-UPGRADE-PLUGINS.md)）
- **ブランチ / worktree**: `feat/b243c-external-plugins` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-external-plugins`（起点 `main` `042951e7`）
- **ユーザー方針**: 2026-12-20「5分割して各分割をセッションでわけたい」→ 本バッチは **共通基盤＋5分割計画**。実外部プラグインの投入・検証は `B-243c-1`〜`5` の各セッションで実施する。

---

## 1. 実装した共通基盤

| ファイル | 内容 |
|---|---|
| `distribution/manifests/b243c-external-plugins.json` | 選定31 JAR 正本。`split`（B-243c-1〜5）・`group`・実測 `pluginName`・Modrinth `versionId`/`projectId`・公式 `sha512`・実ファイル `sha256`・`size`・`url`・`replacesFiles`。`splits` メタ（8/6/6/5/6件） |
| `distribution/scripts/pin-b243c-external-plugins.ps1` | 欠落時のみ curl 取得。size/SHA-512/SHA-256 全一致検証。`-Split` 対応、`B-243c-base` は0件成功、未知 Split 拒否 |
| `distribution/scripts/verify-b243c-external-plugins-static.ps1` | 記述子抽出（Bukkit/Paper 両形式）・hard 依存閉包・プラグイン名/ファイル名/コマンド衝突・旧JAR置換考慮。`-Split` 対応、JSON 出力 |
| `distribution/scripts/b243c-stage-external-plugins.ps1` | `plugins` 全量バックアップ＋SHA-256 台帳、`replacesFiles` 削除、選択 JAR/テンプレート配置、**FuguCore claim-proof 外部台帳（`claim-proofs.external-ledger-path`、許可ルート厳密検証）も退避・復元**、復元＋完全一致/余分0検証。`stage|restore|verify`、`-Split`、`-ExternalLedgerRoot`（テスト用）、本番/slot-1 拒否 |
| `distribution/scripts/verify-b243c-external-plugins.ps1` | 開始時に `EvidenceDir` 非空を書込み前に拒否（拒否フラグ初期値 true・安全確認後のみ解除、summary非書込み）、`fugu-coord` で `verify-server,gui-client` リース取得→pin→static（`baselineAvailable=true`必須）→stage→`live-test.ps1` を2回→選択Splitに応じ Plan（配置configの `Disable_Webserver: true` 必須＋実行中8804監視）/Maintenance（`maintenance-enabled: false` 必須・前後確認）→finally restore/検証→リース解放→summary JSON。`-Split` 対応 |
| `distribution/live-test/scenarios/b243c-external-plugins.mjs` | `FUGU_B243C_SPLIT` で対象を絞り、RCON `plugins` で選択プラグイン＋Fugu 代表7件を確認、2ボット参加/チャット/`/fugu balance`/`/beds list`、安全な読み取りプローブ（`papi version`＋選択時の `plan`/`chunky`）、ログ検査。外部プラグイン名を含む非ロード系 ERROR は note 記録（子分割で確認事項） |
| `distribution/scripts/test-b243c-external-plugins.ps1` | 本番/slot-1 拒否、改ざん拒否、全31＋各 Split＋base の stage/verify/restore 往復、テンプレート配置/衝突、**外部台帳あり/なし/許可外拒否**、wrapper 契約チェック（EvidenceDir初期値true・順序・summaryゲート等）、削除範囲ガード（`b243c-tests` 配下限定）、未知 Split 拒否、構文チェック。**68/68 PASS** |
| `distribution/configs/b243c/` | 安全側テンプレート5件＋README: Plan（Web無効）、ImageFrame（Upload 8517 無効）、FreedomChat（rewrite-chat false）、ViewDistanceTweaks（enabled false）、Maintenance（既定 false 確認）。既存設定テンプレートなし・秘密情報なし |
| 子計画書5本 | §ヘッダ参照。各分割の対象・安全確認・別セッション手順・完了条件 |

- 共有 `stage-prod-26.2.ps1`・`artifacts.lock.json`・`pins.json`・`platform-s0-s3.json`・Java モジュール・本番は未変更。
- ピン済み JAR 実体 31件（合計約100.5MB）は `distribution/artifacts/b243c/`（`.gitignore` 対象・非コミット）。`node_modules/` も非コミット。
- 証跡 JSON は UTF-8 BOM なし。Windows PowerShell 5.1 では `Get-Content -Raw -Encoding UTF8` で読む。

### 31 JAR と5分割
| Split | 件数 | pluginName |
|---|---:|---|
| `B-243c-1` | 8 | CoreProtect, Chunky, ChunkyBorder, AxInventoryRestore, WorldEdit, WorldGuard, ViewDistanceTweaks, FreedomChat |
| `B-243c-2` | 6 | ImageFrame, InteractionVisualizer, Veinminer, Veinminer_Enchantment, TreeRecovery, magnetic |
| `B-243c-3` | 6 | VillagerInABukkit, SilkSpawners_v2, Hopplet, Bookshelf, MinecartTrains, PuddingAPI |
| `B-243c-4` | 5 | InteractiveChat, InteractiveChatDiscordSrvAddon, Maintenance, MiniMOTD, Plan |
| `B-243c-5` | 6 | GSit, LuckPerms, TAB, Vault（VaultUnlocked）, AxMinions, packetevents |
| 合計 | **31** | |

- アップグレード `replacesFiles`: `GSit-3.5.1.jar`→`GSit-3.9.0.jar`（slot-2 に旧JAR無し）、`LuckPerms-Bukkit-5.5.65.jar`→`5.5.95`、`TAB.v6.1.0.jar`→`TAB v6.2.1.jar`、`VaultUnlocked-2.20.2.jar`→`2.21.0.jar`、`AxMinions-1.0.20-all.jar`→`1.0.21`、`packetevents-spigot-2.13.0.jar`→`2.15.1`。
- 全31件で Modrinth API 公式 `sha512`・実ファイル `sha256`・サイズ・ファイル名・記述子 `pluginName` が一致。

---

## 2. 静的検証結果（指揮官実行・証跡保存済み）

証跡: `docs/audits/2026-12-20-B-243c-foundation-evidence/static-matrix/`（7 JSON＋ログ）、`pin-verify-matrix.txt`、`selftest-68.txt`。

- `pin-b243c-external-plugins.ps1 -VerifyOnly`: 全31・各 Split（8/6/6/5/6）・`B-243c-base`（0件）すべて **PASS**（exit 0）。
- `verify-b243c-external-plugins-static.ps1 -BaselinePluginsDir <slot-2\plugins>`:
  - 全31: `ok=true`, 31件, failures 0, **hard 依存不足 0**, **pluginName/ファイル名/コマンド衝突 0**、warnings 132（softdepend 欠落 129・commands節なし注記等）。
  - `B-243c-1` 8件 / `B-243c-2` 6件 / `B-243c-3` 6件 / `B-243c-4` 5件 / `B-243c-5` 6件: 全て **`ok=true`・failures 0・hard 依存不足 0・衝突 0**。
  - `B-243c-base`: 対象0件で `ok=true`（failures 0）。
- 自己テスト `test-b243c-external-plugins.ps1`: **68/68 PASS**（`overallOk=True`、証跡 `selftest-68.txt`）。全31・5分割・base の一時ダミーでの stage→verify→restore SHA-256 完全復元、外部台帳あり/なし/許可外拒否、テンプレート配置/衝突拒否、wrapper契約チェック、EvidenceDir早期拒否、削除範囲ガード、未知 Split 拒否、本番/slot-1 拒否、PowerShell 構文、`node --check` を含む。
- スクリプト5本の PowerShell パーサ構文 PASS、`node --check` PASS、`git diff --check` PASS。

---

## 3. 基盤スモーク（`B-243c-base`、`slot-2`、予約キュー）

### 3.1 試行履歴（失敗も隠さず保存）
| 試行 | 結果 | 内容・証跡 |
|---|---|---|
| attempt1 | FAIL（exit 1） | `lp info` プローブがLuckPermsのRCON空応答。実行8ステップ中7成功＋probe失敗、シナリオのログ検査ステップは未実行、wrapper集計で `fuguOrViaErrorCount=0`（既知 ProposalBridge dev secret 1件のみ）。復元421/421・リース解放は成功。証跡: `docs/audits/2026-12-20-B-243c-foundation-evidence-attempt1-fail/` |
| attempt2 | PASS（2/2、pre-patrol） | `lp info` を外し `papi version` のみ常時プローブ化。P1修正前ラッパーで2回連続PASS。証跡: `docs/audits/2026-12-20-B-243c-foundation-evidence-attempt2-pass-prepatrolfix/` |
| attempt3 | FAIL（exit 1） | パトロール修正後の初回。FuguCoreがプラグインDBと外部 claim-proof 台帳の不整合を検出（`core operations regressed below ledger minimum`）。`plugins` 外の `%LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl` をステージ復元が対象にしていなかったため。復元・リース解放は成功。証跡: `docs/audits/2026-12-20-B-243c-foundation-evidence-attempt3-fail-claim-proof/` |
| attempt4 | PASS（2/2、pre-finalfix） | 外部台帳の退避復元を追加後、ラッパー最終P1修正前コードで2回連続PASS（`lease-f0ebd49cdb85`）。証跡: `docs/audits/2026-12-20-B-243c-foundation-evidence-attempt4-pass-prepatrolfix2/` |
| **attempt5（最終）** | **PASS（2/2）** | ラッパー最終修正（EvidenceDir初期値true・順序・Plan厳格true・fallback）後の最終コードで2回連続PASS（`lease-a30a2dd11371`）。証跡: `docs/audits/2026-12-20-B-243c-foundation-evidence/` |

- 既存の不整合な claim-proof 台帳3点（`plugins\FuguCore\claim-proofs-anchor.json` / `claim-proofs.db` / 外部 `restore-ledger.jsonl`）を `%LOCALAPPDATA%\Temp\opencode\b243c-slot2-claim-proof-inconsistent-backup-20261220-0738\` へ SHA-256 台帳付きで退避（`a7255e98…` / `0b877dc5…` / `3e262e93…`）。同台帳マニフェストを証跡 `claim-proof-retired-backup-manifest.txt` に同梱。
- attempt3→attempt5 の台帳退避は検証スロットのテストデータ操作（B-290 等の既知検証環境問題と同型）。本番データ・本番サーバーは未接触。
- attempt1〜4 の `verification-summary.json` 内のパス表記は元の `foundation-evidence` を指すが、各退避先の `NOTE.md` に経緯を明記（attempt1 は実行8ステップ中7成功＋probe失敗・ログ未実行）。

### 3.2 最終実行（attempt5、2回連続 PASS）
- 実行: 2026-12-20 **07:42:03〜07:43:32 JST**（summary `timestamp`/`finishedAt`、リース `lease-a30a2dd11371`、対象 `slot-2`）。
- **overallOk=true / pinOk=true / staticOk=true / stageOk=true / cleanupOk=true / releaseOk=true / errors=[] / staticBaselineAvailable=true**。
- **ライブ run 1/2・run 2/2 とも `pass=true`、9/9 ステップ PASS**（manifest 読込、plugins一覧: 選択0+Fugu代表7、fugubot1/2参加、ボット間チャット、OP+fugu balance（残高応答）、`/beds list`（ベッド応答）、`papi version`（PlaceholderAPI 2.12.3 応答）、ログ検査）。
- `fuguOrViaErrorCount=0`（両run）。`newErrorCount=1` は既知の検証環境専用 `[FuguProposalBridge] ... DEVELOPMENT shared secret`（run.mjs が Fugu/Via エラーから除外する既知行）のみ。
- Plan/Maintenance は `B-243c-base` に含まれないためチェックは skip 明記（`Plan`/`Maintenance` を含む子分割では fail-closed 必須・8804実行中監視が有効）。
- stage/restore: 外部JAR 0件、バックアップ **419ファイル**、外部台帳 `existed=false` を記録。復元 `filesVerified=419`・`extraFiles=0`・`restoreVerify.matchesBackup=true`、外部台帳は実行中に作成されたものを削除し `matchesExistedState=true`/`verified=true`。
- 実行後: `slot-2` は plugins **419ファイル**（JAR 41本、claim-proof 3点は退避済みで不在）、`server.properties` SHA `4f9beb96…`・`ops.json` SHA `7ea86ea9…` が実行前と一致、`slot-2` は FREE、`lease-a30a2dd11371` 解放済み。
- 証跡: `docs/audits/2026-12-20-B-243c-foundation-evidence/`（summary・restore/static-verify・run-1/2 の report/paper/node ログ・sidecar・`static-matrix/`・`pin-verify-matrix.txt`・`selftest-68.txt`・`claim-proof-retired-backup-manifest.txt`）。

---

## 4. 保護境界・未実施事項

- 本番 `26.2 - コピー`、`pins.json`、`artifacts.lock.json`、`platform-s0-s3.json`、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の値は未接触・非出力。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで未編集。
- 保護OP名: シナリオのテスト参加・OP付与は `fugubot1`/`fugubot2` のみで、テスト対象としての使用は0。ただし `slot-2` 既存DB由来の起動時 `Duplicate in database` 通知として保護対象OP名1名が `paper.log` **8ファイル**（attempt1、attempt2 run1/2、attempt3、attempt4 run1/2、attempt5 run1/2）に各1件・計8件出現している（本バッチ起因ではなく、テスト操作に使用していない。全証跡の機械スキャン実測）。証跡ログは証跡保全のため改変していない。他4名は0件。
- **未実施（各分割セッションの担当）**: `B-243c-1`〜`5` の実外部プラグイン投入・ロード・機能/コマンド検証・安全設定実測（Plan 8804実行中監視、Maintenance 等）・各分割監査/パトロール/統合。外部プラグイン名を含む ERROR の note 記録は各子分割で精査する。
- **slot-3 フォールバックの既知制約**: 現行 `slot-3` の FuguCore `external-ledger-path` は許可ルート（`%LOCALAPPDATA%\fugu-core-ledger\slot-3\...`）外の既存パスを指すため、ラッパーは fail-closed で拒否する。子分割はまず `slot-2` を使用し、`slot-3` を使う場合は設定パスを正規化するかキュー待ちする。
- **未検証・対象外**: 各プラグインの網羅的ゲーム内機能・見た目最終確認、本番配備、追加34件、B-243d クライアント Mod、ユーザー実機目視。

---

## 5. 独立パトロール

### 5.1 初回（共通基盤）
- **A（マニフェスト/ピン/静的）**: **PASS**（P0=0 / P1=0 / P2=3）。
- **B（ステージ復元/保護境界）**: **FAIL**（P0=0 / P1=2 / P2=4）— ①Plan/Maintenance 事後確認の fail-open、②EvidenceDir 非空上書きリスク。
- **C（ライブシナリオ/証跡）**: **PASS**（P0=0 / P1=0 / P2=3）。
- **D（敵対的横断）**: **PASS**（P0=0 / P1=0 / P2=6）。
- 指摘対応:
  - B P1-1: Plan 選択時は配置 `Plan/config.yml` の `Disable_Webserver: true` を事前必須化し、実行中 8804 を別プロセスで250ms監視（一度でも待受でFAIL）、実行後も非待受。Maintenance 選択時は `plugins\Maintenance\config.yml` 存在＋`maintenance-enabled: false` を前後で必須化（欠落はFAIL）。
  - B P1-2: `EvidenceDir` が既存非空ならリース取得・書込み前に exit 2 で拒否。最終再確認で `$evidenceDirRefused` 初期値 true・非空チェック早期化・summary書込みゲートを徹底。
  - A P2-1: wrapper が `staticBaselineAvailable=true` を必須化。A P2-3: 計画書に InteractiveChat の Vault（ベースライン）依存を追記。A P2-2（記述子versionとマニフェストversionの比較なし）は、SHA-512/SHA-256/size固定とpluginName厳密一致で同一性が担保されるため対応不要（記録のみ）として受容。
  - B P2-1: 自己テスト自動削除を `%LOCALAPPDATA%\Temp\opencode\b243c-tests\` 配下に限定＋陰性テスト。B P2-2: wrapper 契約チェック追加（68件へ）。B P2-3/P2-4: READMEへプレースホルダ・ViewDistanceTweaks 入れ子の確認事項を明記。
  - C P2-1: attempt1 の実行8ステップ中7成功＋probe失敗/ログ未実行を正確に修正。C P2-2: 静的マトリクス・pin・selftestログを証跡へ保存、実行時刻・試行履歴を更新。C P2-3: 外部プラグイン名ERRORはnote記録とし、子分割での確認事項として明記。
  - D P2-1: 失敗証跡へ NOTE.md。D P2-2: 追加34件を分割IDと別バッチ（仮称 B-243c-extra）と明記。D P2-3: JSONの読み方注記。D P2-4: 子セッションの基盤スクリプト非編集・同時編集回避を追記。D P2-5: 静的ログ証跡保存。D P2-6: 保護OP名の実測（既存DB由来のDuplicate通知1名・最終全証跡のpaper.log 8ファイル各1件、テスト使用なし、ログ未改変）を監査へ明記。
  - 追加修正: 外部 claim-proof 台帳の退避復元をステージ／復元へ実装（attempt3 の実測原因対応、自己テスト68件、最終 2回連続PASS）。

### 5.2 最終再確認
- **A（最終）**: **PASS**（P0=0 / P1=0 / P2=1: pinの`size`欠落時例外メッセージ改善提案のみ・非阻害）。
- **B**: 初回再確認 **FAIL**（P1=1: EvidenceDir拒否フラグ初期値 false の順序不備）→初期値true・非空チェック早期化・summaryゲート修正＋自己テスト68件 → **B2 最終再確認 PASS（P0=0 / P1=0 / P2=0）**。
- **C**: 初回再確認 **FAIL**（P1=1: 監査の保護OP名「0件」主張が事実と相違）→本記録§4/§5.1を事実（既存DB由来通知 全証跡8ファイル・計8件、テスト使用なし・ログ未改変）へ訂正、NOTE件数修正、台帳退避マニフェスト同梱 → **C2 最終再確認 PASS（P0=0 / P1=0 / P2=0）**。
- **D（最終）**: **PASS**（P0=0 / P1=0 / P2=4: 子計画の証跡パス既定名不一致・slot-3制約注記・A P2-2処置記録・attempt2/4 NOTE範囲）。全4点を本記録・子計画・umbrellaへ反映済み。
- **最終判定: A/B/C/D 全4体 PASS（P0=0 / P1=0）**。最終コード（selftest 68件・attempt5 2回連続PASS）と文書・証跡は一致。
