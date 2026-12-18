# Batch B-256: Paper JVM チューニング（検証 4GB/G1GC）＆ Cloudflare 配信経路分離（`media.knt5.com`）

- **状態**: `CLOSED`（実装・テスト・独立パトロール Round 3 全 4 体 PASS・実機検証・証跡保存まで完了）
- **作業日**: 2026-12-18
- **対象**: `distribution/scripts/`（新規・編集）, `docs/ops/`, `docs/audits/`, `docs/batches/`
- **ブランチ / worktree**: `feat/b256-paper-jvm-and-media-route` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b256-perf-media-route`
- **設計メモ**: [2026-12-18-B-256-design.md](../audits/2026-12-18-B-256-design.md)
- **関連**: [B-254 設計メモ §4](../audits/2026-12-18-B-254-design.md), [B-221 インフラ計画](../ops/INFRASTRUCTURE-MASTER-PLAN.md)
- **ユーザー承認**: 2026-12-18 会話内で候補②（JVM/Paper）・候補③（配信経路分離）を承認。候補①（NIC ドライバ更新）は除外。検証でメモリ増可、将来本番は大きく増やす前提。

---

## 1. ゴール / 非ゴール

### ゴール
1. Paper 起動 JVM 引数を単一ソース `distribution/scripts/fugu-paper-jvm.ps1` に集約し、既定 `-Xms2G -Xmx4G` ＋ G1GC チューニングを 5 つの起動箇所（`start-all.ps1` / `live-test.ps1` / `real-client-test.ps1` / `b248-verify-session.ps1` / `stage-prod-26.2.ps1` の生成 start スクリプト）で使用する。将来の本番ヒープ拡大用に環境変数 `FUGU_PAPER_XMS` / `FUGU_PAPER_XMX` 上書き（`^[0-9]+[MG]$`・0/Unicode数字/Xms>Xmx 拒否）に対応。
2. 新規テスト `distribution/scripts/test-fugu-paper-jvm.ps1` でヘルパー・JDK25 受理・ランチャー置換・BOM を検証。
3. Cloudflare メディアトンネル（既存 `fugu-media` トンネル / `media.knt5.com`）の起動・状態確認スクリプト `distribution/scripts/start-media-tunnel.ps1`、設定例 `docs/ops/cloudflared-media.yml.example`、運用手順 `docs/ops/MEDIA-ROUTE-CLOUDFLARE.md`、設定キー監査 `docs/audits/2026-12-18-B-256-media-config-audit.md` を追加。テスト `distribution/scripts/test-media-tunnel.ps1`。
4. 検証環境で実測: 新 JVM 引数での Paper 起動・ヒープ/GC フラグ確認、Cloudflare 経由の `/health`・`/packs/FuguUnifiedPack.zip` 速度・Range・404 境界を playit Singapore と比較し証跡保存。
5. 独立パトロール 4 体（ember×3 + savant×1）合格、検証レポート作成、`CLOSED` 化、`main` 統合。

### 非ゴール
- 更新頻度・tick・パケットレート・`view-distance` / `simulation-distance` / `sync-chunk-writes` / paper-global の変更（数値仕様は不変）。
- **NIC ドライバ更新**（ユーザー判断で除外）。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 playit/Cloudflare 設定、プレイヤーデータ、`secrets/` の変更。
- 検証スロット・本番プラグイン設定の URL 切替（設定キー監査と適用手順の文書化まで。切替は本番配備時に別途）。
- Java モジュール本体・ゲーム内挙動の変更。

---

## 2. ロックした判断
- PS5.1 互換、新規スクリプト本体は UTF-8 BOM、出力 JSON/MD は BOM なし、既存スクリプトの BOM 有無は維持、秘密値は読み取り・出力・コミットしない。
- JVM 既定: `-Xms2G -Xmx4G` ＋ 設計メモ記載の G1GC フラグ（JDK 25.0.4 で受理確認済み）。環境変数上書きは `^[0-9]+[MG]$` のみ許可（0・Unicode数字・小文字・Xms>Xmx は例外）。
- `stage-prod-26.2.ps1` は生成する `start.bat` / `start.ps1` に**生成時点のヘルパー値**をリテラル埋込（ターゲット実行時にリポジトリへ依存しない）。
- メディアトンネルは**ユーザー権限・管理者不要**。稼働中の `knt5-patchnotes` トンネル（`%USERPROFILE%\.cloudflared\config.yml`）には触れない。別プロセスで `fugu-media` トンネル用設定を起動。
- メディアトンネル設定は allowlist（`/health`, `/packs/*.zip`, 必要 API パス）＋ catch-all 404。**Jukebox 音声/カバーは本トンネルに含めない**（エッジ 404。専用リスナー/別承認）。tunnel ID は設定ファイルから `tunnel:` 行のみ読み取り期待 ID と厳密一致を検証（重複・大小文字変種・不一致は exit 1、資格情報ファイルは読まない）。資格情報ファイルの内容・secret は非出力。
- 本番は旧配備状態のため、本バッチでは**本番設定を変更しない**。検証環境実測と適用キー監査を成果物とする。
- ゲーム内検証はスクリーンショット等の証拠がある範囲のみ「検証済み」と記載。ログ・コマンド実測のみのものはその旨明記。

---

## 3. レーン分割（ファイル非重複）

| レーン | 担当 | 対象ファイル | 内容 |
|---|---|---|---|
| A | 実装係 ember-max | `distribution/scripts/fugu-paper-jvm.ps1`（新）, `test-fugu-paper-jvm.ps1`（新）, `start-all.ps1`, `live-test.ps1`, `real-client-test.ps1`, `b248-verify-session.ps1`, `stage-prod-26.2.ps1`（編集） | JVM 単一ソース化＋5 起動箇所置換＋テスト |
| B | 実装係 ember-max | `distribution/scripts/start-media-tunnel.ps1`（新）, `test-media-tunnel.ps1`（新）, `docs/ops/cloudflared-media.yml.example`（新）, `docs/ops/MEDIA-ROUTE-CLOUDFLARE.md`（新）, `docs/audits/2026-12-18-B-256-media-config-audit.md`（新） | トンネル運用スクリプト＋設定例＋手順＋設定キー監査 |
| C | 指揮官 | `docs/batches/B-256-*.md`, `docs/audits/2026-12-18-B-256-*.md`, `docs/audits/2026-12-18-B-256-evidence/**` | 計画・設計・実測検証・証跡・パトロール記録・統合 |

---

## 4. 完了条件
- [x] レーン A: `fugu-paper-jvm.ps1` 追加、5 起動箇所置換、`test-fugu-paper-jvm.ps1` **PASS=9/FAIL=0**（既定/上書き/不正値/JDK25受理/旧直書きなし/BOM/PS5.1構文）、`start-all.ps1` cloudflared 判定の media 除外・watchdog 注記更新。
- [x] レーン B: `start-media-tunnel.ps1` / `test-media-tunnel.ps1` **PASS=16/FAIL=0**、`cloudflared-media.yml.example`（Jukebox ルールなし最小 allowlist）・`MEDIA-ROUTE-CLOUDFLARE.md`・設定キー監査作成、秘密非出力・tunnel ID 検証・稼働中ログ共有ロック対応。
- [x] 実機検証: `slot-3` で新 JVM 引数（`-Xms2G -Xmx4G`＋G1GC 18 フラグ）で Paper 起動 **Done 12.8 秒**・`jcmd` で MaxHeapSize 4,294,967,296 / InitialHeapSize 2,147,483,648 / G1GC・AlwaysPreTouch・MaxGCPauseMillis=200 等を確認・`stop` exit 0。Cloudflare `media.knt5.com` 経由で health 200・パック 15,321,212 bytes を 0.859 秒/1.027 秒/1.849 秒（17.8/14.9/8.28 MB/s）・SHA-256 一致・Range 206・404 境界・Jukebox エッジ 404・`-Ensure` exit 0（登録確認）/`-Status`/`-Stop` 確認。証跡保存（[verification](2026-12-18-B-256-verification.md) / [evidence](2026-12-18-B-256-evidence/)）。
- [x] ゲーム内クライアント接続・体感検証は未実施のため「未検証」と明記（ゲーム挙動の変更なし）。旧 playit メディア経路は接続タイムアウトのため同時比較未実施と明記。
- [x] 独立パトロール Round 1〜2 の P1 是正後、Round 3 4 体（ember×3 + savant×1）全 `P0=0/P1=0` PASS、[パトロール記録](../audits/2026-12-18-B-256-patrol.md) に記録（残存 P2 受容）。
- [x] [検証レポート](../audits/2026-12-18-B-256-verification.md) 作成、既存 `test-parallel-coord.ps1` PASS=18/FAIL=0 と新規テストログを [evidence/test-results](../audits/2026-12-18-B-256-evidence/test-results/) に保存（Java モジュール未変更のため Gradle 対象外と明記）。
- [x] 本番 `26.2 - コピー`・`pins.json`・playit/Cloudflare 本番設定・プレイヤーデータ・`secrets/` 無変更確認。NIC ドライバ更新は除外。更新頻度不変。
- [x] 計画書を `CLOSED` 化。

## 6. 結果サマリ（2026-12-18）
- 追加: `distribution/scripts/fugu-paper-jvm.ps1` / `test-fugu-paper-jvm.ps1` / `start-media-tunnel.ps1` / `test-media-tunnel.ps1`、`docs/ops/cloudflared-media.yml.example` / `MEDIA-ROUTE-CLOUDFLARE.md`、`docs/audits/2026-12-18-B-256-media-config-audit.md` / `-design.md` / `-patrol.md` / `-verification.md` / `evidence/**`。
- 編集: `start-all.ps1` / `live-test.ps1` / `real-client-test.ps1` / `b248-verify-session.ps1` / `stage-prod-26.2.ps1`（JVM 引数をヘルパー参照へ）、`distribution/scripts/lib/watchdog-services.example.json`（注記）。
- 検証: 新規テスト PASS（JVM 9/9、メディア 16/16）、既存 `test-parallel-coord.ps1` 18/18 PASS、Round 3 独立パトロール 4/4 PASS（全 P0=0/P1=0）。
- 実測: Paper 4GB/G1GC 起動 Done 12.8 秒、Cloudflare パック取得 0.86〜1.85 秒・SHA-256 一致・Jukebox/制御系 404・Ensure/Status/Stop 正常。
- 残り（別途）: 本番 URL 切替と `media.knt5.com` 常駐永続化（Startup 等未登録）、将来の本番ヒープ拡大値、NIC ドライバ更新（除外）、ゲーム内クライアント体感検証。

---

## 5. 実装チャットへの依頼文

### レーン A 実装係向け
- 読む: 本計画書、設計メモ §2-1、既存 5 起動スクリプト、`distribution/scripts/test-fugu-nic-tune.ps1`（テスト書式参考）。
- 作る/編集する: 上表レーン A のファイルのみ。他ファイル編集禁止。
- 要件: PS5.1 互換・BOM 付き、ヘルパー API（`Get-FuguPaperJvmArgs` / `Get-FuguPaperJvmArgsLine`）、既定 2G/4G＋設計メモの GC フラグ、環境変数上書き検証、5 箇所置換（`stage-prod` は生成 start にリテラル埋込）、テスト作成。自己検証は構文と自テスト実行まで。実サーバー起動・本番・秘密は触らない。完了報告に変更ファイル・テスト結果・未解決点。

### レーン B 実装係向け
- 読む: 本計画書、設計メモ §2-2、`docs/ops/MEDIA-GATEWAY-PLAYIT.md`、既存 slot の `cloudflared-media.yml`（読み取りのみ・秘密なし）、`fugu-media-gateway` のルート定義（`MediaGatewayMain` 等）、各プラグイン設定キー読み取りコード。
- 作る: 上表レーン B のファイルのみ。他ファイル編集禁止。トンネル起動・cloudflared 設定変更・本番/slot 設定変更・秘密ファイル読み取りは禁止。
- 要件: `start-media-tunnel.ps1`（-Status/-Ensure/-Restart/-Stop/-ConfigPath/-LogDir、二重起動防止、ユーザー権限、秘密非出力）、設定例・手順・設定キー監査、テスト。自己検証は構文と自テスト実行まで。完了報告に変更ファイル・テスト結果・未解決点。

### パトロール向け（実装後）
- 対象は B-256 変更ファイルと設計メモ §2 のみ。Read-Only・自己検証禁止。
- 観点分割: ①JVM ヘルパー＋5 ランチャー置換（引数配列/クォート/環境変数/PS5.1/stage-prod 生成）②メディアトンネルスクリプト（プロセス判定/権限/二重起動/秘密非出力/エラー処理）③設定例・手順・設定キー監査の正確性とセキュリティ（allowlist/404、秘密非混入）④savant 敵対レビュー（引数異常・例外・エッジケース・本番非接触）。
