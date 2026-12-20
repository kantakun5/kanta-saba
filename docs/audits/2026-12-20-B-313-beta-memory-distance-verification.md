# Batch B-313 検証記録：βサーバー専念機向けメモリ増強（Paper 16GB＋Gateway上限）＆Voxy連携ディスタンス最適化

- **検証日**: 2026-12-20
- **対象バッチ**: [B-313-BETA-MEMORY-AND-DISTANCE-TUNING.md](../batches/B-313-BETA-MEMORY-AND-DISTANCE-TUNING.md)
- **設計メモ**: [2026-12-20-B-313-beta-memory-distance-design.md](./2026-12-20-B-313-beta-memory-distance-design.md)
- **証跡ディレクトリ**: `docs/audits/2026-12-20-B-313-evidence/`
- **対象コミット基盤（`main`）**: `8c4fc449c4eebb2942bf24c74e3c6565581292eb`（`B-297` UI被り改修 Wave 2 統合後）
- **Dot監査提出**: 受付ID `5c49b91d1500b19d578aeddb371ef709e85f2753aa280a5a47c9ca6c0e846954`（実装着手前に提出済み・静的文書判定返却済み）

---

## 1. 保護境界・静的検査

- **純粋 7-bit ASCII ＆ PowerShell 5.1 Parser 検査**:
  - `distribution/scripts/configure-beta-runtime.ps1`: `>0x7F` バイト **0 件** / Parser エラー **0 件**
  - `distribution/scripts/test-configure-beta-runtime.ps1`: `>0x7F` バイト **0 件** / Parser エラー **0 件** / 人間 OP 名出現 **0 件**
  - `distribution/scripts/export-beta-client-mods.ps1`: `>0x7F` バイト **0 件** / Parser エラー **0 件**
- **検証スロット既定の不変確認**:
  - `distribution/scripts/fugu-paper-jvm.ps1` は未編集（`git diff` 空、既定 `-Xms2G -Xmx4G` 維持）。
- **本番・インストーラ未接触確認**:
  - `distribution/client-installer/pins.json` SHA-256 は Stage 2 開始前・終了後・Stage 3 開始前・終了後の全時点で `2445b0634f8e56064d6752fa5918a14dc73a0ff7cc395d79d8453dd05ea11e63` 不変。
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー` および検証 `slot-1`〜`slot-3` への接触ゼロ。
  - 内部共有シークレット 7 本および外部 API キー 3 本の値・ハッシュ値は全ログ・JSON・退避台帳に一切未記録（退避台帳上も秘密系 10 エントリは `REDACTED_SECRET` 記録）。

---

## 2. Stage 1 単体テスト一式（4 スイート全件 PASS）

| テストスイート | 結果 | 証跡ログ | 主な検証内容 |
|---|---|---|---|
| `test-configure-beta-runtime.ps1` | **8/8 PASS** | `unit-test-configure-beta.log` | T01 ASCII/AST、T02 保護パス・不正メモリ/距離 Fail-Closed 19 ケース（exit `2`）、T03 未構成 `-CheckOnly`、T04 既定 `16G`（`>=12GB` G1GC `40/50/16M/15/20`）＋GW `1G/512M/512M`＋`ViewDistanceTweaks` `View 8-12/Sim 6-8`＆`fugu_lounge` 除外＋`4GB-6GB` 案内＋`B-315` `FUGU-SERVER-CONSOLE-AUTOSTART` ブロック出力、T05 `-CheckOnly` 4 新規項目、T06 冪等性＆`start-gateways.bat` 末尾追加 CLI 引数（`--jev-model "jev-1.16.0"`）および `start.bat`/`start.ps1` Web コンソール自動起動マーカー保持・非重複、T07 秘密片側復元＆不一致拒否、T08 `4G` `<12GB` G1GC 切替・不一致検知・JDK 25 実フラグ受理 |
| `test-fugu-paper-jvm.ps1` | **9/9 PASS** | `unit-test-fugu-paper-jvm.log` | 検証スロット用 `fugu-paper-jvm.ps1` の `-Xms2G -Xmx4G` 既定・20 引数・JDK 25 起動受理非回帰 |
| `test-b243c6-beta-unification.ps1` | **23/23 PASS** | `unit-test-b243c6.log` | β統合束シード・スクリプト整合非回帰 |
| `test-b243d2-voxy-and-beta.ps1` | **92/92 PASS** | `unit-test-b243d2.log` | Voxy LOD・100 JAR 構成・LP 71 権限・βクライアント 12 Mod 束契約非回帰 |

- 補足: 参考として追加実行した `test-b243d2-beta-stage2.ps1`（`unit-test-b243d2-stage2.log`）は `16/17 PASS`（残り 1 件は Windows worktree の `core.autocrlf=true` チェックアウトにより未編集の `fugu-default-group-seed.commands` 作業コピーに CR が入ったことによる検査検知であり、git ブロブおよび `stage-beta-26.2.ps1` 出力物は LF のまま未変更）。

---

## 3. Stage 2 一時コピー統合パック構築＆2回連続起動スモーク（PASS）

証跡: `stage2-pack-build.log` / `stage2-client-pack-build.log` / `stage2-smoke-boot1.log` / `stage2-smoke-boot2.log` / `stage2-smoke-result.json`

1. **一時統合パック構築（`%LOCALAPPDATA%\Temp\opencode\b313-stage2-*`）**:
   - サーバー束: `stage-beta-26.2.ps1` exit `0`、`sourceCommit=8c4fc449c4eebb2942bf24c74e3c6565581292eb`、マニフェスト `542` 件 SHA-256 不一致 `0`、プラグイン JAR `100` 本、実秘密 `0` 件、`ViewDistanceTweaks` シード `world` `View 12 / Sim 8`・`fugu_lounge` `exclude: true`。
   - クライアント束: `export-beta-client-mods.ps1` exit `0`、Mod JAR `12` 本（`B-297` 最新 `FuguCompanion.jar` 込み）マニフェスト SHA-256 不一致 `0`、`README-BETA-CLIENT.txt` に `4GB to 6GB (-Xmx4G to -Xmx6G)` 推奨案内を確認。
2. **既定 `16G` 構成検査＆JDK 25 フラグ受理確認**:
   - 一時スモークコピーに対し既定（`-PaperHeap 16G`、`-AllowBeta` なし）で `configure-beta-runtime.ps1` exit `0`（`CONFIGURED`）→ `-CheckOnly` exit `0`（`READY`、`paperHeap="16G"`・`paperJvmAligned=true`・`gatewayHeapAligned=true`・`viewDistanceTuned=true`・`opsCount=0`）。
   - `C:\fugu-work\tools\jdk-25\bin\java.exe`（OpenJDK 25.0.4 LTS）に対し生成 20 引数から物理即時確保 `-XX:+AlwaysPreTouch` のみ除いた 19 引数（`-Xms16G -Xmx16G`・`-XX:G1HeapRegionSize=16M` 含む）＋`-version` で exit `0` 受理を確認。
3. **Paper 2 回連続ヘッドレス起動＋Gateway 疎通スモーク（並列稼働セッションとの物理メモリ競合回避のため `-PaperHeap 4G` 切替で実起動、Gateway 上限 `1G/512M/512M` ＆ `ViewDistanceTweaks` 設定は本番β同一）**:
   - `FuguMediaGateway`（`38787`）`/health` HTTP `200`、`FuguEconomyProposalWorker`（`38788`）`/health` HTTP `200`、`FuguUnifiedPack.zip` HTTP `200`（`15,549,167` bytes、SHA-256 完全一致）。
   - **Boot 1**: `Done (439.073s)`、exit `0`、Enabling distinct **`100/100`**、`[FuguCore] state=ACTIVE`、`[ViewDistanceTweaks]` 7 行（エラー `0`）、`purchase-orders.db` 初回承認初期化（`28,672` bytes）、スモーク内外部台帳 `1,306` bytes、`FuguBlocks` `0`、`SEVERE` `0`。
   - **Boot 2**: `Done (50.802s)`、exit `0`、Enabling distinct **`100/100`**（Boot 1 と集合完全一致）、`[FuguCore] state=ACTIVE`、`[ViewDistanceTweaks]` 7 行（エラー `0`）、`purchase-orders.db` 再読込継続（`28,672` bytes）、スモーク内外部台帳 `2,042` bytes、`FuguBlocks` `0`、`SEVERE` `0`。
   - 両 Boot の `[/ERROR]` は各 5 行（DiscordSRV トークン未設定 1・FuguDiscordHub FAIL-OPEN 1・終了時 InteractiveChat 系解除/Nag 3 のみ、`ViewDistanceTweaks` 起因 0）。
   - 停止後ポート待受 `0`・スモーク一時ディレクトリ完全削除・`Desktop\fugu-core-ledger-beta` 不在を確認。

---

## 4. Stage 3 実ベータ `Desktop\26.2 beta` 事前退避付き反映（未起動クリーン維持・PASS）

証跡: `stage3-apply-result.json`

1. **実行前クリーン判定ゲート**:
   - 稼働 Java プロセス `0`、`world*` `0`、`level.dat` `0`、DB 系 `0`、`logs` 不在、`session.lock` `0`、`Desktop\fugu-core-ledger-beta` 不在を確認（既存総ファイル数 `596` 件：`B-311` 時点の `591` 件＋後続投入された `setup-beta-keys.bat`/`.ps1` および外部 API キー 3 種）。
2. **全件事前退避＆メモリ上バイト完全照合**:
   - `%LOCALAPPDATA%\fugu-beta-backups\pre-b313-20261220-233054\` へ全 `596` ファイルを退避し、メモリ上で全件バイト一致（`copied=596, missing=0, mismatch=0, extra=0`）を確認（台帳 `.ledger.json` では秘密・API キー 10 件を `REDACTED_SECRET` 記録）。
3. **Stage 2 成果物の非破壊差分同期＆`configure-beta-runtime.ps1 -AllowBeta` 適用**:
   - Stage 2 サーバー束で更新されたビルド成果物 14 件（`B-297` 最新 `client-mods/FuguCompanion.jar`・`ViewDistanceTweaks/config.yml`・統合 RP 等）＋`fugu-beta-stage.json` のみを差分反映（保護対象の既存設定・秘密類は 0 件）し、`client-mods-beta\` 16 ファイル（12 Mod JAR＋`4GB to 6GB` 案内 README）を SHA-256 完全一致で同期。
   - `configure-beta-runtime.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -AllowBeta -Json` exit `0`（`CONFIGURED`）→ `-CheckOnly -AllowBeta -Json` exit `0`（`ok=true`, `status="READY"`, `paperHeap="16G"`, `paperJvmAligned=true`, `gatewayHeapAligned=true`, `viewDistanceTuned=true`, `opsCount=5`, `initApprovalState="present"`, 全秘密同期 `true`, `axMinionsMigrated=true`）。
4. **既存資産 15 ファイルの完全保持＆未起動クリーン維持確認**:
   - 内部共有秘密 7 本（3 ペア一致）・外部 API キー 3 本（`sarashina` / `typesafe` / `kimi`）・`setup-beta-keys.bat`/`.ps1`・`purchase-orders.init-approval`・`ops.json`（5 名）・`whitelist.json`（5 名）の計 **15 ファイルすべて適用前後で 1 バイトも変化なし（`unchanged=true`）**。
   - `plugins\FuguDiscordHub\config.yml` の `kimi-model: kimi-k2.6` と `link-required: true` 保持、および `start-gateways.bat` の `FuguEconomyProposalWorker` 行における `-Xms128M -Xmx512M` と `--jev-model "jev-1.16.0"`（出現 1 回・重複なし）の両立を確認。
   - 適用後も `world*` `0`・`level.dat` `0`・DB `0`・`logs` 不在・`session.lock` `0`・`Desktop\fugu-core-ledger-beta` 不在の未起動クリーン状態を維持。Stage 2 一時パック 2 件も削除完了。

---

## 5. 独立パトロール結果（4 体並列・Read-Only・自己検証なし）

| パトロール | モデル | 分担範囲 | 判定 | 指摘件数 |
|---|---|---|---|---|
| パトロール A | `opencode-go/muse-ember-1.1#max` | 7-bit ASCII・PS 5.1 AST・Fail-Closed 引数検証・Aikar 2階層/GW 上限/ネスト YAML ロジック・`fugu-paper-jvm.ps1` 不変・単体テスト 4 スイート監査 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=0` |
| パトロール B | `opencode-go/muse-ember-1.1#max` | 実ベータ `Desktop\26.2 beta` 配備実体（596 件）・`16G`/GW 上限/`ViewDistanceTweaks`/`client-mods-beta` 整合・退避 596 件＆既存資産 15 件バイト不変・未起動クリーン監査 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=1` |
| パトロール C | `opencode-go/muse-ember-1.1#max` | Stage 2 スモーク生ログ/JSON 突合・Stage 3 証跡整合・BOM/秘密/人間 OP 名非露出・検証済み/未検証境界監査 | **PASS** | `P0=0 / P1=0 / P2=1 / P3=3` |
| パトロール D | `opencode-go/subq-savant-1.4-free#max` | 異種モデル横断：実ベータセキュリティ不変条件（`online-mode` / `companion-required` / 外部台帳 / 秘密 3 ペア一致 / `-CheckOnly` `READY` 再現）・保護対象未接触・回帰監査 | **PASS** | `P0=0 / P1=0 / P2=2 / P3=6` |

- パトロール C/D で指摘された検証記録上の `unit-test-b243d2-stage2.log` 併記（P2）および `stage2-smoke-result.json` `evidenceFiles` 説明文の文字化け（P3）は本記録および証跡 JSON で解消済み。
- 今後の非ブロッキング改善候補（P2/P3）: `-CheckOnly` でのセキュリティ不変条件（`online-mode=true` / `companion-required: true` / `production: true` 等）の直接読戻し検査追加、`start-gateways.bat` 末尾保持引数のメタ文字制限強化。

---

## 6. 未検証範囲（明記）

- `-Xms16G -Xmx16G`（`+AlwaysPreTouch` 込み）での Paper 実プロセス起動および長時間稼働時の実ヒープ・オフヒープ・OS ファイルキャッシュ推移（Stage 2 では JDK 25 `-version` による `16G`＋`>=12GB` G1GC フラグ受理と、`-PaperHeap 4G` での Paper 2 回連続ヘッドレス起動までを検証済み。実ベータは初回起動前の未起動クリーン維持方針のため未起動）。
- 実クライアント（`4GB〜6GB` 割当＋`client-mods-beta` 12 Mod）からの接続・ゲーム内 Voxy 256 チャンク遠景 LOD 表示の手触り目視。
- Playit トンネル越し・複数プレイヤー同時探索時の実回線帯域および `ViewDistanceTweaks` 動的距離推移の実測。
