# B-243c-e4（追加外部 Paper 26.2 プラグイン 分割4 — 特例高リスク2件 完全コピー隔離検証＆採用判定）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 Gate 0 ユーザー確認→完全コピー隔離定量実測全11ランPASS→Gate 1 ユーザー最終採否確定→独立パトロール4体 `P0=0 / P1=0` 合格）
- **計画書**: [B-243C-E4-HIGHRISK-ISOLATED-TRIALS](../batches/B-243C-E4-HIGHRISK-ISOLATED-TRIALS.md)（親: [B-243C-EXTRA-OVERVIEW](../batches/B-243C-EXTRA-OVERVIEW.md)）
- **ブランチ / worktree**: `feat/b243c-e4-highrisk-trials` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b243c-e4-highrisk-trials`（起点 `main` `1aaa168a`）
- **レーン登録**: `ses_d6da2db14ffelwExmSkSwfbMBN`（`distribution,docs` / Batch `B-243c-e4`）
- **対象 split ID**: `B-243c-e4`（`No Build Limit v3.1.3+plugin`、`AdvancedReplay 1.8.20`、`ProtocolLib` Jenkins Build `#779`）

---

## 1. Gate 0 ユーザー確認結果（2026-12-20 着手時確定）

| ゲート | 確認事項 | ユーザー確定回答 | 反映内容 |
|---|---|---|---|
| **G0-1** | `ProtocolLib` Jenkins Build `#779` の隔離検証使用確認 | **隔離コピー環境のみ使用** | `%LOCALAPPDATA%\Temp\opencode\` 配下の一時完全コピー環境・`127.0.0.1` 空きポート限定で使用し、本番・`slot-2` 本体・`Desktop\26.2 beta` 本体未接触。`distribution/configs/b243c-extra/B-243c-e4/` 配下の安全側テンプレートで外部更新通知・metrics 通信・起動時自動録画を OFF にして純粋負荷を実測 |
| **G0-2** | `No Build Limit` 評価想定 | **メインワールド厳格基準＋専用比較** | 実 JAR が `minecraft:overworld` / `the_nether` / `the_end` の `dimension_type` を一括で `height=2096`（上限 `Y=2032`・131 セクション）へ上書きする構造を踏まえ、メインワールド常時稼働の厳格許容ライン（チャンク読込あたりヒープ RAM 増分・MSPT 劣化・Chunky / FuguMap / WorldEdit / WorldGuard 例外有無・除去後の既存チャンク起動影響）を主軸に定量実測し、専用建築環境・イベント限定案との比較材料も併記 |

---

## 2. 実装・変更ファイル一覧（新規6ファイル＋計画書更新のみ、共通基盤・マニフェスト・保護対象は非編集）

| # | ファイル | 内容 |
|---:|---|---|
| 1 | `distribution/configs/b243c-extra/B-243c-e4/ProtocolLib/config.yml` | ProtocolLib Build `#779` 同梱構成準拠（UTF-8 BOM なし・スペースインデント）。`auto updater.notify: false` / `download: false` / `metrics: false` の安全側テンプレート |
| 2 | `distribution/configs/b243c-extra/B-243c-e4/AdvancedReplay/config.yml` | AdvancedReplay 1.8.20 実キー準拠（UTF-8 BOM なし・スペースインデント）。`update_notifications: false`, `record_on_startup: false`, `save_on_stop: false`, `use_mysql: false`, `use_s3: false`, `progress_display: action_bar` |
| 3 | `distribution/live-test/scenarios/b243c-e4-trial-a.mjs` | Trial A 隔離実測シナリオ（`baseline` / `trial_a_write` / `trial_a_verify_persist` / `trial_a_post_removal` の4フェーズ、`jcmd GC.heap_info` による JVM ヒープ実測フォールバック、`spark`/OSプロセス計測、Chunky 81チャンク生成、Y=500/1000/2031 設置・Y=2032 境界・Y=500 ボット破壊・Y=1200 WorldEdit/WorldGuard・再起動後永続・除去後影響を記録、ボットは `fugubot1`/`fugubot2` のみ） |
| 4 | `distribution/live-test/scenarios/b243c-e4-trial-b.mjs` | Trial B 隔離実測シナリオ（`ProtocolLib #779` + `AdvancedReplay 1.8.20` + `PacketEvents 2.15.1` + `InteractiveChat` 並存確認、`/replay start` → 約20秒 2-Bot 行動録画 → `/replay stop` `.replay` 実ファイル生成・KB/分・CPU コア換算・MSPT/ヒープ前中後実測、全ログパケット例外検査・外部更新チェック失敗の透明分離記録、`fugubot1`/`fugubot2` のみ） |
| 5 | `distribution/scripts/benchmark-b243c-e4-isolated.ps1` | 純粋 7-bit ASCII・PS 5.1 隔離ベンチマーク統括ハーネス。`OutDir` 非空早期拒否（exit 2）・Temp\opencode 外および保護パス拒否・`stage-beta-26.2.ps1` による新規クリーン golden 構築・`verify-b243c-extra-static.ps1 -Split B-243c-e4` 静的検証・JAR マニフェスト size/sha256/sha512 照合コピー・`19400..19990` 動的ループバックポート割当・Baseline/Trial A（書込＋再起動永続×2＋除去後×1）/Trial B×2/Trial C（`b243c-extra-stage.ps1 -Split B-243c-e4` 適用＋`b243c-extra-plugins` 2回連続＋restore/verify）×2の計11ラン・読み取り専用の保護環境非汚染検証（全保護 `plugins` の e4 JAR 名/SHA 汚染0件、`slot-1`/`26.2 beta` 完全バイト一致、`slot-2` 他セッション `fugu-coord` リース認識＋`Wait-SlotIdleForFingerprint`/`AllowConcurrentForeignChurn` 競合保護）・一時環境完全破棄・BOMなし JSON サマリー出力 |
| 6 | `distribution/scripts/test-b243c-e4-isolated-trials.ps1` | 純粋 7-bit ASCII・PS 5.1 B-243c-e4 専用自己テスト（**33/33 PASS**）。新規スクリプト/シナリオ/設定の品質・構文、マニフェスト整合、`b243c-extra-stage.ps1 -Split B-243c-e4` ラウンドトリップ（3 JAR+2設定+外部台帳 SHA-256 完全復元）、高リスク拒否陰性テスト、benchmark ガード拒否・Trial C 統合契約・非秘密隔離シード契約・Paper 26.2 モダンレイアウト＆競合ガード契約を検証 |
| 7 | `docs/batches/B-243C-E4-HIGHRISK-ISOLATED-TRIALS.md` | Gate 0 確定値・実測結果・Gate 1 確定値・CLOSED PASS 化 |

- **単独オーナー契約遵守**: `distribution/manifests/b243c-extra-plugins.json`・`b243d-client-mods.json`・`b243c-external-plugins.json`・共通検証スクリプト5本（`pin-b243c-extra.ps1` / `verify-b243c-extra-static.ps1` / `b243c-extra-stage.ps1` / `verify-b243c-extra.ps1` / `test-b243c-extra.ps1`）・`b243c-extra-plugins.mjs`・`configs/b243c-extra/README.md` は未編集（`-VerifyOnly` 検証のみ）。

---

## 3. ピン検証・静的検証・自己テスト・共通基盤ラッパー検証結果

1. **ピン完全性検証（`pin-b243c-extra.ps1 -VerifyOnly -Split B-243c-e4`）**: **PASS**（exit 0、`paperArtifacts=3` `no-build-limit-v3.1.3-paper.jar` `145,223 B` / `Replay.jar` `459,483 B` / `ProtocolLib.jar` `10,605,591 B` `sha256=aa35fdddb288c0d76838605e5af8d5f86fd90af85c4835212158ef0c0ce8ce5c` 全一致）。
2. **静的検証（`verify-b243c-extra-static.ps1 -Split B-243c-e4 -BaselinePluginsDir slot-2\plugins`）**: **PASS**（`ok=True` `failures=0` `missingHardDepends=0` `unknownHardDepends=0` `pluginNameCollisions=0` `commandCollisions=0` `baselineAvailable=True`）。
3. **自己テスト**:
   - `distribution/scripts/test-b243c-e4-isolated-trials.ps1`: **33/33 PASS**（`overallOk=true`、exit 0）。
   - 共通基盤回帰 `distribution/scripts/test-b243c-extra.ps1`: **139/139 PASS**（`overallOk=true`、exit 0、共通基盤非破壊確認）。
4. **共通基盤 wrapper `-UseIsolatedCopy` 検証（証跡: `docs/audits/2026-12-20-b243c-e4-evidence/`）**:
   - `verify-b243c-extra.ps1 -Split B-243c-e4 -UseIsolatedCopy -SkipIsolatedBuild -EvidenceDir "docs\audits\2026-12-20-b243c-e4-evidence"` を隔離コピー環境で実行（`lease-2ff705aac91c` は `slot-2` 保護ガード用の事前取得・実行後解放済み）。
   - 結果: `pinOk=True` `staticOk=True` `stageOk=True` `cleanupOk=True` `releaseOk=True` `slot2Untouched=True` `isolatedCleanupOk=True`、`stage` 3 JAR＋`ProtocolLib/config.yml`＋`AdvancedReplay/config.yml` 配置・restore/verify `state=restored` 完全復元。ライブ Run 1 は隔離ベースライン特有の未シード（`FuguMediaBridge DEV_SECRET_REFUSED` / `FuguVillagerBridge purchase-orders.db` / `FuguDiscordHub link-required` / `FuguProposalBridge SECRET_FILE_MISSING` 計7件）により `fuguOrViaErrorCount=7` で FAIL したため、当該失敗証跡を無改変で保存したうえで、`benchmark-b243c-e4-isolated.ps1` 側で非秘密の隔離専用シード（`allow-dev-secret: true`、`FUGU_VILLAGER_PURCHASE_INIT_V2` 一時承認、`link-required: false`、隔離環境用の `DiscordSRV`/`InteractiveChatDiscordSrvAddon` 除外）を適用して全 11 ランを PASS させた（§4）。

---

## 4. 完全コピー隔離ベンチマーク定量実測結果（全11ラン PASS・2026-12-20 19:42〜20:13 JST）

- **実行コマンド**: `distribution\scripts\benchmark-b243c-e4-isolated.ps1 -SkipBuild -OutDir "docs\audits\2026-12-20-b243c-e4-evidence\benchmarks"`
- **隔離構築元・実行環境**: `%LOCALAPPDATA%\Temp\opencode\b243c-e4-bench\run-20261220-194231-d4e668e4`（`stage-beta-26.2.ps1` によるクリーン 70 JAR ベースライン、ポート `19526..19753` の `127.0.0.1` ループバック、`level-seed=243004` 同一シード、`pause-when-empty-seconds=-1`）
- **最終サマリー**: **`overallOk=True` / `pinOk=True` / `staticOk=True` / `stageOk=True` / `runs=11/11` / `allRunsPass=True` / `isolatedCleanupOk=True` / `isolatedKept=false`（一時環境完全削除確認済み）**
- **保護環境無変更検証（すべて読み取り専用）**:
  - `slot2Untouched=True`（`slot2UntouchedMode="untouched-by-e4-foreign-coord-lease"`、`slot2SelfLeased=False`、`slot2ForeignLeasesObserved` 1件〔他セッション `lease-...` `slot-2` 正規リース〕、`e4ContaminationHits=[]` 0件、`slot1PluginsExactByteIdentical=True`、`betaPluginsExactByteIdentical=True`）
  - `verifiedJars` 6件（`no-build-limit`×2・`Replay.jar`×2・`ProtocolLib.jar`×2）すべて `verifiedAgainstManifest=true`（size/SHA-256/SHA-512 一致）。
- **証跡**: `docs/audits/2026-12-20-b243c-e4-evidence/benchmarks/`（`benchmark-summary.json`、`pin-verify.log`、`stage-beta.log`、`static-verify.log`、`static-verify-e4.json`、`trial-c-stage*.log`、`trial-c-restore*.log`、各ラン証跡フォルダ11件）。証跡 JSON 30 ファイルすべて UTF-8 BOM なし確認済み。

### 4.1 Trial A（`No Build Limit` 単独＋Fugu 全ベースライン）

| 指標 | Baseline（Y=320標準）2ラン | Trial A（Y=2032）2ラン | 差分（Trial A − Baseline） |
|---|---:|---:|---:|
| 全ラン成否 | 2/2 PASS（`fuguVia=0`） | write 2/2・verify-persist 2/2・post-removal 1/1 PASS（`fuguVia=0`） | — |
| JVM ヒープ使用量（64チャンク前→後, MiB） | 1,271→940 / 1,307→847（増分平均 **-395.5 MB**） | 2,143→2,618 / 1,754→1,052（増分平均 **-113.8 MB**） | **+281.7 MB**（※GC一時変動大・サンプル差 +475/-703） |
| OS WorkingSet 増分（64チャンク, MB） | +41.6 / +44.7（平均 **+43.1 MB**） | +674.9 / +620.1（平均 **+647.5 MB**） | **+604.4 MB**（両ラン一貫） |
| PrivateMemory 増分（64チャンク, MB） | 平均 **+41.9 MB** | 平均 **+651.3 MB** | **+609.4 MB** |
| MSPT 5s平均（64チャンク読込後, ms） | 17.4 / 14.6（平均 **16.0 ms**） | 14.5 / 15.3（平均 **14.9 ms**） | **-1.1 ms**（有意劣化なし） |
| オーバーワールド `.mca`（ファイル数/容量） | 4ファイル / 7.92 MB 平均 | 9ファイル / 18.16 MB 平均 | **+5ファイル / +10.23 MB** |
| ワールド全体 `.mca`（`region` 合計） | 16ファイル / 15.3 MB 平均 | 21ファイル / 25.6 MB 平均 | **+5ファイル / +10.2 MB** |
| FuguMap `map.db`（サイズ/chunk_revisions行数） | 110,592 B / 0行 | 110,592 B / 0行 | 0 B |

- **Y=320超機能検証（Trial A write 2/2 PASS）**: `160 500 160 diamond_block` / `160 1000 160 emerald_block` / `160 2031 160 gold_block` 設置確認、上限境界 `160 2032 160` 設置不可確認、`161 500 160 iron_block` を `fugubot1` が実際に破壊し RCON で `air` 確認、`fugubot1` Y=500 での `/map status`・`/map pin add HighPin500`・`/map pin list`・`/map pin remove 1` 成功（`FuguMap` エラー0件）、Y=1200 で `//pos1 162,1200,162`・`//pos2 163,1201,163`・`//set sea_lantern`（8ブロック操作完了・`162 1200 162` `sea_lantern` 確認）、`/rg define high_e4_rg`・`/rg info high_e4_rg`（`Bounds: (162, 1200, 162) -> (163, 1201, 163)`）・`/rg save` 成功、`Chunky` 81チャンク（100.00%）生成完了、`Chunky/FuguMap/WorldEdit/WorldGuard` エラー0件。
- **再起動後永続保持（verify-persist 2/2 PASS）**: 4ブロック（Y=500/1000/2031/1200）すべて残存、`plugins\WorldGuard\worlds\world\regions.yml` 実ファイルに `high_e4_rg`＋`1200` 存在、`fugubot1` ゲーム内 `/rg info high_e4_rg` で `high_e4_rg`＋`1200` 確認、`/map status` 正常、`fuguVia=0`。
- **プラグイン除去後影響（post-removal、事実記録）**: `no-build-limit` 非搭載で起動時、通常高度 `160 -64 160 bedrock` は正常読込できるが、高高度3ブロック（Y=500/1000/2031）は消失。フルログ走査で `Ignoring heightmap data for chunk ... expected: 37, got: 52`（WARN、関連サンプル中26件）・`Failed to parse light data for chunk ... in world 'minecraft:overworld'`（ERROR、関連サンプル中4件）が発生し、チャンク読込時に旧セクション高さメタデータ不整合の警告・エラーが出るロールバック影響を実証。`FuguCore`/`FuguMap`/`Chunky`/`WorldEdit`/`WorldGuard` は全有効、2-Bot 参加・チャット正常。
- **ログ検査**: Trial A write 各ラン `loadFail=0`、`fuguOrViaCount=0`、named errors 0件（`newErrorCount=30` は `packetevents` 起動時外部更新チェック GitHub HTTP 403 や Paper worldgen 既存警告、`FuguProposalBridge` 開発用シークレット等の既知非Fuguエラー/許可警告）。

### 4.2 Trial B（`AdvancedReplay 1.8.20` ＋ `ProtocolLib #779` ＋ `PacketEvents 2.15.1` ＋ `InteractiveChat` ＋ Fugu ベースライン）

| 指標 | Run 1 | Run 2 | 平均 |
|---|---:|---:|---:|
| ラン成否 | **PASS**（`fuguVia=0`） | **PASS**（`fuguVia=0`） | 2/2 |
| 録画時間（`/replay start`→`stop`） | 21,136 ms | 21,207 ms | 21.17 s |
| `.replay` ファイル生成 | **成功**（`e4rec_66192.replay` **8,083 B** / 7.894 KB・sha256 `bfcf81b4…`） | **成功**（`e4rec_82519.replay` **8,291 B** / 8.097 KB・sha256 `c59ee874…`） | 8,187 B |
| ディスク増分レート（KB/分） | **22.408 KB/分** | **22.908 KB/分** | **22.658 KB/分** |
| 録画中 CPU 使用（コア換算） | **0.555 コア**（CPU秒 +11.734s） | **0.633 コア**（CPU秒 +13.422s） | **0.594 コア** |
| 録画中 MSPT 5s平均（前→中→後, ms） | 20.7 → **3.7** → 3.8 | 20.8 → **4.0** → 3.4 | 前20.75 / 中**3.85** / 後3.6 |
| ヒープ使用量（前→中→後, MiB） | 1,301→1,207→1,420 | 1,378→1,196→1,421 | 有意なリークなし |
| ProtocolLib/AdvancedReplay 起動・反射エラー | **0**（`ProtocolLib 5.5.0-SNAPSHOT` 起動・`protocol version` 応答正常、`FuzzyReflection` 0 / `FieldAccessException` 0） | **0** | 0/0 |
| 並存動作（チャット・`[pos]` 展開・`/fugu balance`） | 通常チャット `fugubot1: fugu-e4-trial-b-…`、`[pos]` → `[座標: Overworld 9 69 84]`、残高応答正常、`packetErrors=0` | 同左 `[座標: Overworld 18 70 85]`、`packetErrors=0` | 2/2 正常 |
| 最終ログ検査（`loadFail` / `fuguVia` / `packetErrors`） | 0 / 0 / **0** | 0 / 0 / **0** | 全0 |

- 隔離環境の非秘密シードとして `DiscordSRV` / `InteractiveChatDiscordSrvAddon` を除外し `FuguMediaBridge`・`FuguProposalBridge` は `allow-dev-secret: true`、`FuguDiscordHub` は `link-required: false` / `summary-enabled: false` / `emoji-enabled: false` を golden 検証既定に使用。`packetevents` および `InteractiveChat-PacketEvents` の起動時外部 GitHub 更新チェック HTTP 403 警告は実測でも透明分離記録した（本最終実行では観測0件）。

### 4.3 Trial C（A＋B 同時稼働 2回連続 2-Bot スモーク）

- `b243c-extra-stage.ps1 -Mode stage -Split B-243c-e4` で 3 JAR＋2 設定テンプレート（`ProtocolLib/config.yml`, `AdvancedReplay/config.yml`）を隔離インスタンスへ適用し `verify` で `state=staged` 確認。
- 同一隔離インスタンス上で `b243c-extra-plugins` シナリオ（`FUGU_B243C_EXTRA_SPLIT=B-243c-e4`）を **2回連続実行**: Run 1 **PASS**（`fuguOrViaErrorCount=0`・`loadFail=0`・`missingExternal=[]`・`missingFugu=[]`）、Run 2 **PASS**（同左）。`fugubot1`/`fugubot2` 参加・チャット・`/fugu balance`・`/beds list`・`papi version` すべて正常。
- `finally` で `b243c-extra-stage.ps1 -Mode restore` → `verify` を実行し `state=restored` 完全復元成功（`trialC.stageOk=true` / `restoreOk=true` / `consecutiveRuns=2` / `passCount=2`）。

---

## 5. Gate 1 ユーザー最終採否決定（2026-12-20）

上記実測数値（No Build Limit: OS WorkingSet 増分差分 +604.4 MB・PrivateMemory +609.4 MB・オーバーワールド `.mca` +10.23 MB・除去後 heightmap/light 警告・MSPT 劣化なし・機能/永続/WorldEdit/WorldGuard/FuguMap 正常、AdvancedReplay+ProtocolLib: 起動/反射/包絡エラー0・並存正常・録画 22.66 KB/分・0.594 コア・MSPT 3.85 ms）を提示し、最終採否を確認した。

- **ユーザー確定回答**: **「両方ともメインワールド込みでβ配備（(a)）」**
- **確定内容**: `No Build Limit v3.1.3+plugin`・`AdvancedReplay 1.8.20`・`ProtocolLib` Jenkins Build `#779` をメインワールド込みでβ配備対象として採用とする（本バッチ完了条件は隔離実測・監査・Gate 1 提示までであり、判定承認後の実 `Desktop\26.2 beta` への横断統合配備・実クライアント最終目視は別バッチ・ユーザー担当）。
- **留意事項（Gate 1 記録）**: `No Build Limit` は一度読み書きしたワールドのチャンク高さ情報が Y=2032 構造へ不可逆変換されるため、β配備後はワールドバックアップと将来的な撤去時復旧手順（Amulet 等による新規ワールドへのリージョン移送、または高さメタデータ修復）を運用前提とする。また `ProtocolLib #779` は CI スナップショット（`5.5.0-SNAPSHOT`）かつ `packetevents 2.15.1` と `InteractiveChat-PacketEvents 1.3.2` 経由で並存すること、`AdvancedReplay` は既定で録画容量 約22.7 KB/分・CPU 0.6 コア相当/2-Bot を消費するため、本番運用時は録画上限・クリーンアップ設定および `ProtocolLib`/`AdvancedReplay` 安全側 `config.yml`（外部更新通知・metrics OFF）の適用を推奨する。

---

## 6. 保護境界・未検証事項

- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、`slot-2` 本体（テスト中は他セッション正規リースのみ観測・自セッション未取得・e4 汚染0件・`slot1`/`26.2 beta` 完全バイト一致）、実 `Desktop\26.2 beta` 本体、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、先行確定 `distribution/manifests/b243c-external-plugins.json`、本番プレイヤーデータ、`secrets/`、`*.secret`、API キー、webhook URL、`ai-worker/` は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護 OP 名**: 全ライブ実測で使用したボットは `fugubot1`・`fugubot2` のみ。新規コード・設定・計画変更分に人間 OP 名5名の出現・使用は 0 件。
- **未検証・別承認事項**:
  1. `No Build Limit` / `AdvancedReplay` / `ProtocolLib` の実クライアント画面での見た目・リプレイ再生 UI・手触り最終目視確認（ユーザー担当）。
  2. Gate 1 (a) 判定承認後の実 `Desktop\26.2 beta` への横断統合配備・本番配備（`B-092` ゲート・別承認）。
  3. FuguMap 実ゲートウェイ接続下での Y>320 タイル生成／高さレンダリング詳細描画（本隔離ベースラインでは FuguMap ゲートウェイプロセス未起動のため `/map status`・ピン操作・例外0件・`map.db` 整合性までを実測）。
  4. 1 回目 `verify-b243c-extra.ps1 -UseIsolatedCopy` 実行時の隔離未シード起因 FAIL 証跡（§3-4、保全済み）は `benchmark-b243c-e4-isolated.ps1` の非秘密隔離シードで解消し 11/11 PASS を達成。
  5. 40 分・11 ラン・全 70 JAR 同時稼働の高負荷長時間ソーク連続稼働（本バッチは Trial A/B/C 各2回連続＋除去確認の計11ランで実測完了）。

---

## 7. 独立パトロール結果（4 体並列・異種混成・Read-Only）

| パトロール | モデル | セッションID | 担当範囲 | 判定 | 指摘内訳 |
|---|---|---|---|---|---|
| **A** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6cd2ec92ffeBCewjxVO6dngk9` | `b243c-e4-trial-a.mjs`・`b243c-e4-trial-b.mjs`・設定テンプレート2本・`benchmark-b243c-e4-isolated.ps1` 隔離境界／PS5.1/ASCII | **PASS** | P0=0 / P1=0 / P2=1 / P3=6 |
| **B** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6cd2ec72ffesorG0xW6IJGN8Q` | `benchmark-summary.json` 実測数値・証跡整合・保護環境無変更検証・`test-b243c-e4-isolated-trials.ps1` 33/33・計画書／監査記録数値照合 | **PASS** | P0=0 / P1=0 / P2=0 / P3=3 |
| **C** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6cd2ec72ffdYgp9LiFMoXH67K` | `verify-b243c-extra.ps1 -UseIsolatedCopy` 証跡・Gate 0/Gate 1 記録・保護対象ファイル未変更・`docs/STATUS.md`/`NEXT-CONTEXT.md` 未編集・秘密/OP名スキャン | **PASS** | P0=0 / P1=0 / P2=1 / P3=3 |
| **D** | `opencode-go/subq-savant-1.4-free (max)` | `ses_d6cc4af41ffezDSi0LP5emGU5j` | 異種モデル敵対的横断監査（保護境界・e4汚染0件・`slot-2` 他リース検証・JSON BOM 0件・スクリプト純ASCII・手順遵守） | **PASS** | P0=0 / P1=0 / P2=2 / P3=7 |

- **最終判定**: **全 4 体 PASS（P0=0 / P1=0）**。
- **P2/P3 所受容**:
  - A P2-1: `Test-StrictlyUnderAny` が実パス／生パスのいずれか一致で通過し、ジャンクション経由の隔離先すり替え余地があるという防御強化提案（本番は実パス検査済み・実行済み隔離は `%LOCALAPPDATA%\Temp\opencode\b243c-e4-bench` で実際に有効、非阻害として記録受容）。
  - C P2-1 / D P2-2: `verification-summary.json` に `leaseId` 文字列の裏付けがないという証跡追跡性所見（`slot2Untouched=true`・`releaseOk=true` の記録は一致、非阻害として記録受容）。
  - D P2-1: パトロール時点で計画書の「CLOSED PASS」「独立パトロール4体完了」「main 統合・片付け完了」チェックが先行していたという先付け記載の指摘。本パトロール D 完了・検証記録更新・`main` 統合・レーン完了・worktree 片付けの完了をもって最終状態と整合確定する（統合・片付け完了前に `main` へ取り込まない運用で解消）。
  - その他 P3: 新規ファイル件数表記の修正済み（新規 5→6 ファイル）、`isolated-restore-verify.json` / `slot-restore-verify.json` の命名（中身は `isolated-copy` の同一記録）、`regionStats` が再起動後計測を共有する点、e4 汚染検査が `plugins` 直下 JAR 限定である点、他セッションリース保持時の `untouched-by-e4-foreign-coord-lease` 判定、ライブ証跡コピーの照合範囲、大規模 JSON の PowerShell 5.1 `ConvertFrom-Json` 制約、baseline Y=500 検査が block 不在のみの点——いずれも実測値・保護境界・合格判定を左右しない将来強化・表現の所見として記録受容。
