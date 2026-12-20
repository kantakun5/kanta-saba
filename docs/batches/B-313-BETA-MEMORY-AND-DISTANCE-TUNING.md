# Batch B-313: βサーバー専念機向けメモリ増強（Paper 16GB＋Gateway上限）＆Voxy連携ディスタンス最適化

- **状態**: `CLOSED PASS`（2026-12-20 完了：単体テスト 4 スイート全件 PASS・Stage 2 一時コピー JDK 25 `16G` フラグ受理＆Paper 2 回連続起動＋Gateway `/health` スモーク PASS・Stage 3 実ベータ 596 件全件退避付き反映 `READY` 未起動クリーン維持・独立パトロール 4 体全員 PASS `P0=0 / P1=0`）
- **作成日**: 2026-12-20
- **作業ブランチ / worktree**: `feat/b313-beta-memory-distance`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b313-beta-memory-distance`）
- **担当モジュール**: `distribution`（`configure-beta-runtime.ps1` / `test-configure-beta-runtime.ps1` / `export-beta-client-mods.ps1` / `distribution/configs/b243c/ViewDistanceTweaks/config.yml` / `distribution/configs/b243c-1/README.md`・他稼働レーン `B-304`/`B-237` とファイル重複ゼロ）／`docs`（本計画書・設計メモ・検証/パトロール記録。作業ブランチ上では `STATUS.md` / `NEXT-CONTEXT.md` 非編集）
- **関連正本**: [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md) / [B-311](./B-311-BETA-PRELAUNCH-SETUP.md) / [B-243d-2](./B-243D-2-VOXY-LOD-AND-BETA-PACK.md) / [B-256](./B-256-PAPER-JVM-FLAGS-AND-TEST-UNIFICATION.md)
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/` 全体（`pins.json` 含む）・`distribution/artifacts.lock.json`・`stage-prod-26.2.ps1`・`fugu-paper-jvm.ps1`（検証スロット `2G/4G` 既定）・検証 `slot-1`〜`slot-3`・本番実秘密に一切未接触。β内部共有シークレットの値は画面・ログ・JSON・git に一切出力しない。自動テスト・一時スモークには人間 OP 名 5 名を使用しない。

---

## 1. ゴール / 非ゴール

### 背景
`B-311` で未起動クリーン構成（`READY`）が完了した `C:\Users\12100f\Desktop\26.2 beta` について、実機（Ryzen 7 9800X3D 8C/16T・実効物理 RAM 31.1GB）をマイクラサーバー専念機として運用する方針および超遠景 Mod `Voxy`（最大 256 チャンク＝4,096m LOD 配信）との役割分担に合わせ、ユーザー確認済みのメモリ配分と動的ディスタンス上限を反映する。あわせて `B-311` 後に `main` 統合されたクライアント UI 被り改修 Wave 2（`B-297` `af484270`）を含む最新 `FuguCompanion` と推奨メモリ案内を `client-mods-beta\` へ同期する。

### ゴール
1. **検証スロット既定（`fugu-paper-jvm.ps1` `-Xms2G -Xmx4G`）を不変に保ったまま**、`configure-beta-runtime.ps1` に Paper ヒープ（既定 `16G` 固定＋12GB 以上向け Aikar G1GC 比率自動切替）・補助 Gateway 3 本のヒープ上限（Media `1G` / Map `512M` / Worker `512M`）・`ViewDistanceTweaks` Overworld 上限（`View 8-12 / Sim 6-8`＋`fugu_lounge` 自動調整除外）の構成適用と `-CheckOnly` 検査を実装する。
2. リポジトリ正本シード `distribution/configs/b243c/ViewDistanceTweaks/config.yml`（および `b243c-1/README.md`）を同ディスタンス値＋`fugu_lounge` 除外へ更新し、`export-beta-client-mods.ps1` の友達配布用 `README-BETA-CLIENT.txt` にクライアント推奨メモリ割当（`4GB〜6GB`）を追記する。
3. 単体テスト（`test-configure-beta-runtime.ps1`・`test-fugu-paper-jvm.ps1`・`test-b243d2-voxy-and-beta.ps1`・`test-b243c6-beta-unification.ps1`）全件 PASS、および Stage 2 `%LOCALAPPDATA%\Temp\opencode\` 一時コピーでの JDK 25 `16G` フラグ受理検証＋Paper 2 回連続ヘッドレス起動スモーク PASS（100 JAR 全有効化・`ViewDistanceTweaks` 正常読込・`FuguCore state=ACTIVE`・`SEVERE` 0）を通す。
4. Stage 3 として `Desktop\26.2 beta` の未起動クリーン判定ゲート通過を確認のうえ、`%LOCALAPPDATA%\fugu-beta-backups\pre-b313-<timestamp>\` への全件 SHA-256 退避後に `configure-beta-runtime.ps1 -AllowBeta`（既存内部秘密 7 本・`init-approval`・OP 5 名保持）および `export-beta-client-mods.ps1 -CleanTarget`（最新 `B-297` `FuguCompanion` 同期込み）を適用し、未起動クリーン状態のまま `-CheckOnly` `READY` を確認する。

### 非ゴール
- `fugu-paper-jvm.ps1` の全体既定値変更（AI 並列検証 `slot-1`〜`slot-3` のメモリ枯渇を防ぐため `2G/4G` を厳守）。
- `server.properties` の初期距離（`view-distance=10` / `simulation-distance=8`）や `VoxyServerSide`（Gate 0 合意値 `256` チャンク等）の変更。
- 本番サーバー（`Desktop\26.2 - コピー`）・`distribution/client-installer/`（`pins.json`）・本番秘密への接触（Stage 4 は明記まで完全待機）。
- 実ベータ `Desktop\26.2 beta` の仮起動（初回 `start.bat` 実行時までワールド・DB・外部台帳未生成を維持）。

---

## 2. ロックした判断（ユーザー確認済み数値・互換性制約）

| 項目 | 旧値（B-311 時点） | 確定値（2026-12-20 ユーザー承認） | 理由 |
|---|---|---|---|
| Paper ヒープ (`start.bat` / `start.ps1`) | `-Xms2G -Xmx4G`（`<12GB` G1GC） | **`-Xms16G -Xmx16G`** ＋ **`>=12GB` Aikar G1GC**（`G1NewSizePercent=40` / `G1MaxNewSizePercent=50` / `G1HeapRegionSize=16M` / `G1ReservePercent=15` / `IHOP=20`） | 実効 31.1GB の鯖専念機で 100 JAR＋No Build Limit＋Voxy 生成に余裕を持たせつつ、JVM オフヒープ約 3GB・GW 最大 2GB・OS 分を除き Voxy/MCA 用 OS ファイルキャッシュ約 5〜6GB を確保 |
| `FuguMediaGateway` ヒープ | 指定なし | **`-Xms256M -Xmx1G`** | 統合 3D RP（15.5MB）の複数人同時 DL と 256MB メディアキャッシュを余裕で処理しつつ上限固定 |
| `FuguMapGateway` / `ProposalWorker` | 指定なし | 各 **`-Xms128M -Xmx512M`** | Java 既定（物理 RAM 1/4）の不要なヒープ膨張を防ぎ本体と OS キャッシュへメモリを回す |
| `server.properties` 初期距離 | `view=10` / `sim=8` | **維持（`10` / `8`）** | 外側最大 256 チャンク（4,096m）は Voxy Server Side が軽量 LOD 配信するため |
| `ViewDistanceTweaks` `world` 上限 | `view 8〜16` / `sim 6〜10` | **`view 8〜12` / `sim 6〜8`** ＋ **`fugu_lounge` 除外追加** | Playit トンネル帯域詰まりを防ぎ 12 チャンク以遠を Voxy に委譲（proactive 20 人予算 `5780`/`6720` とも完全一致）。専用ワールド 3 種（`fugu_raid`/`fugu_hunt_arena`/`fugu_lounge`）を Voxy と揃え除外 |
| 友達向けクライアント案内 | メモリ記載なし | **ランチャー割当 `4GB〜6GB`（`-Xmx4G`〜`-Xmx6G`）推奨を追記** | 既定 2GB での Voxy LOD＋統合 3D RP 併用によるクライアント OOM/GC カクつき防止 |

- **スクリプト契約**: PowerShell スクリプト 3 本（`configure-beta-runtime.ps1` / `test-configure-beta-runtime.ps1` / `export-beta-client-mods.ps1`）は純粋 7-bit ASCII・PowerShell 5.1 準拠を維持する。
- **低メモリ環境での Stage 2 スモーク互換**: `configure-beta-runtime.ps1 -PaperHeap 4G` のように `<12G` が明示指定された場合は `<12GB` Aikar G1GC 比率（`30/40/8M/20/15`）へ自動切替し、`>=12G`（既定 `16G`）時は `>=12GB` 比率（`40/50/16M/15/20`）を出力する。

---

## 3. 手順 / レーン分割（ファイル非重複）

1. **計画・設計凍結＆Dot監査提出**（指揮官）:
   - 本計画書および設計メモ `docs/audits/2026-12-20-B-313-beta-memory-distance-design.md` を作成し、`jisaku-dot-audit` へ提出する。
2. **並列実装（`opencode-go/muse-ember-1.1#max` × 4 レーン・ファイル完全非重複）**:
   - **Lane A**: `distribution/configs/b243c/ViewDistanceTweaks/config.yml` ＋ `distribution/configs/b243c-1/README.md`
   - **Lane B**: `distribution/scripts/export-beta-client-mods.ps1`（`README-BETA-CLIENT.txt` 推奨メモリ `4GB-6GB` 案内追記）
   - **Lane C**: `distribution/scripts/configure-beta-runtime.ps1`（Paper/GW ヒープ引数・Aikar G1GC 2 階層切替・`start.bat`/`start.ps1`/`start-gateways.bat`/個別 GW `.bat` 書換・`ViewDistanceTweaks` 調整＆`fugu_lounge` 除外・`-CheckOnly` 拡張）
   - **Lane D**: `distribution/scripts/test-configure-beta-runtime.ps1`（`16G`/`4G` G1GC 階層・JDK 25 `-version` 受理・不正メモリ/距離 Fail-Closed `exit 2`・GW `.bat` 上限・`ViewDistanceTweaks` 値＆冪等性のブラックボックス単体テスト追加）
3. **Stage 1 単体テスト一式実行**:
   - `test-configure-beta-runtime.ps1` / `test-fugu-paper-jvm.ps1` / `test-b243d2-voxy-and-beta.ps1` / `test-b243c6-beta-unification.ps1` 全件 PASS を確認しログ保存。
4. **Stage 2 ベータ統合パック一時構築＆2回連続起動スモーク**:
   - `%LOCALAPPDATA%\Temp\opencode\b313-stage2-*` にサーバー束（100 JAR）＋クライアント束（12 Mod JAR、`B-297` 最新 `FuguCompanion` 込み）を一時構築し、既定 `16G` 適用時の `-CheckOnly` `READY`＆JDK 25 `16G` フラグ起動受理を確認のうえ、一時スモークコピーで **Paper 2 回連続ヘッドレス起動＋MediaGateway/Worker `/health` 200 スモーク PASS** を確認・証跡保存する（実ベータ未接触）。
5. **Stage 3 `Desktop\26.2 beta` 事前退避付き反映（未起動クリーン維持）**:
   - 機械的クリーン判定ゲート（ワールド・DB・`logs`・`session.lock`・外部台帳すべて 0 件）確認 → `%LOCALAPPDATA%\fugu-beta-backups\pre-b313-<timestamp>\` へ現行 596 ファイル（`B-311` 591 件＋外部 API キー 3 本＆`setup-beta-keys.*` 2 本）退避＆バイト照合（秘密・キー 10 件は台帳でも `REDACTED_SECRET` 秘匿） → `client-mods\FuguCompanion.jar` および `client-mods-beta\` を最新 `main`（`B-297` 込み）ビルドで更新 → `configure-beta-runtime.ps1 -AllowBeta` 適用（既存内部秘密 7 本・外部 API キー 3 本・`setup-beta-keys.*`・`kimi-k2.6`・`--jev-model`・`init-approval`・OP 5 名完全保持） → `-CheckOnly` `READY`＆未起動クリーン確認。
6. **独立パトロール 4 体（`muse-ember-1.1#max` × 3 ＋ `subq-savant-1.4-free#max` × 1、Read-Only）** → `CLOSED PASS` 化 → `merge` リース経由で `main` 統合＆片付け。

---

## 4. 完了条件

- [x] 本計画書・設計メモを作成し、実装前に Dot 監査へパス提出済み（受付ID `5c49b91d1500b19d578aeddb371ef709e85f2753aa280a5a47c9ca6c0e846954`）
- [x] 変更 PowerShell スクリプト 3 本すべて純粋 7-bit ASCII（`>0x7F` バイト 0）・PS 5.1 Parser 構文エラー 0 件
- [x] 単体テスト 4 スイート（`test-configure-beta-runtime` 8/8 / `test-fugu-paper-jvm` 9/9 / `test-b243d2-voxy-and-beta` 92/92 / `test-b243c6-beta-unification` 23/23）全件 PASS
- [x] Stage 2 一時コピーで JDK 25 `16G` JVM フラグ受理確認および Paper 2 回連続ヘッドレス起動＆Gateway `/health` スモーク PASS（Enabling 100/100・`ViewDistanceTweaks` 有効・`FuguCore state=ACTIVE`・`SEVERE` 0）
- [x] Stage 3 `Desktop\26.2 beta` 事前退避（`pre-b313-20261220-233054` 全 596 件バイト照合済み）・`16G`＋GW 上限＋`View 8-12/Sim 6-8`＆`fugu_lounge` 除外＋`client-mods-beta`（最新 `B-297` Companion＆4〜6GB 案内）反映済み・既存秘密/外部キー/OP 等 15 件完全保持・`-CheckOnly` `READY`・未起動クリーン維持
- [x] 独立パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）全員 `P0=0 / P1=0` 合格
- [x] 本番・`distribution/client-installer/`（`pins.json`）・検証スロット・`fugu-paper-jvm.ps1`・秘密値露出ゼロ
- **未検証明記**: `-Xms16G -Xmx16G`（`+AlwaysPreTouch` 込み）での Paper 実プロセス起動・長時間メモリ推移、実クライアント接続・ゲーム内 Voxy 遠景 LOD 実測目視、Playit 外向き回線越しの多人数同時探索負荷

---

## 6. 完了記録（2026-12-20）

- **`main` 統合コミット**: `b17036c4`（作業ブランチ `14d027d3`）
- **検証記録・独立パトロール 4 体結果**: [2026-12-20-B-313-beta-memory-distance-verification.md](../audits/2026-12-20-B-313-beta-memory-distance-verification.md)
- **証跡**: `docs/audits/2026-12-20-B-313-evidence/`

---

## 5. 実装サブエージェントへの依頼契約

詳細は [2026-12-20-B-313-beta-memory-distance-design.md](../audits/2026-12-20-B-313-beta-memory-distance-design.md) §3〜§6 の凍結契約を参照。各実装係は担当ファイル以外を編集せず、自己テスト実行・実ベータ接触を行わない。
