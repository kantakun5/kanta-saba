# 2026-12-18 B-256 検証レポート（Paper JVM チューニング＆Cloudflare 配信経路分離）

- **対象バッチ**: [B-256-PAPER-JVM-AND-MEDIA-ROUTE.md](../batches/B-256-PAPER-JVM-AND-MEDIA-ROUTE.md)
- **設計メモ**: [2026-12-18-B-256-design.md](2026-12-18-B-256-design.md)
- **パトロール**: [2026-12-18-B-256-patrol.md](2026-12-18-B-256-patrol.md)
- **設定キー監査**: [2026-12-18-B-256-media-config-audit.md](2026-12-18-B-256-media-config-audit.md)
- **ブランチ / worktree**: `feat/b256-paper-jvm-and-media-route` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b256-perf-media-route`
- **判定**: **PASS（実装・テスト・独立パトロール Round 3 全 4 体 PASS・実機検証完了）**
  - JVM: 新引数で Paper 実起動・4GB ヒープ・G1GC フラグ確認・正常停止。
  - メディア: Cloudflare `media.knt5.com` 経由の health/パック取得/Range/404 境界・`-Ensure/-Status/-Stop` を実測。
  - ゲーム内クライアント接続・体感検証は未実施（**未検証**）。UI/描画/ゲーム挙動の変更なし。
  - 本番 `26.2 - コピー`・`pins.json`・playit 設定・プレイヤーデータ・`secrets/` は未変更。NIC ドライバ更新はユーザー判断で対象外。

---

## 1. 成果物
| 種別 | パス |
|---|---|
| JVM 単一ソース（新規） | `distribution/scripts/fugu-paper-jvm.ps1` |
| JVM テスト（新規） | `distribution/scripts/test-fugu-paper-jvm.ps1` |
| 起動スクリプト置換（編集） | `start-all.ps1` / `live-test.ps1` / `real-client-test.ps1` / `b248-verify-session.ps1` / `stage-prod-26.2.ps1` |
| 注記更新 | `distribution/scripts/lib/watchdog-services.example.json` |
| メディアトンネル運用（新規） | `distribution/scripts/start-media-tunnel.ps1` / `test-media-tunnel.ps1` |
| 設定例・手順（新規） | `docs/ops/cloudflared-media.yml.example` / `docs/ops/MEDIA-ROUTE-CLOUDFLARE.md` |
| 設定キー監査（新規） | `docs/audits/2026-12-18-B-256-media-config-audit.md` |
| 計画・設計・パトロール・検証 | `docs/batches/B-256-PAPER-JVM-AND-MEDIA-ROUTE.md` / `docs/audits/2026-12-18-B-256-design.md` / `-patrol.md` / 本ファイル |
| 証跡 | `docs/audits/2026-12-18-B-256-evidence/paper-jvm/**`, `.../media-route/**`, `.../test-results/**` |

---

## 2. テスト結果（適用可能な単体テスト一式）
- **Gradle ビルド/テスト**: 対象外。JVM モジュール・`settings.gradle.kts` は未変更（`distribution` スクリプトと `docs` のみ）。実行しても無関係な全モジュール走査になるため実施せず、この旨を明記する。
- 実行環境: Windows PowerShell 5.1.26100.8875 / JDK Temurin 25.0.4 / Node.js v24.19.0。
- ログ: [evidence/test-results/](2026-12-18-B-256-evidence/test-results/)（`SUMMARY.txt` 含む）。

| テスト | 内容 | 結果 |
|---|---|---|
| 新規 `test-fugu-paper-jvm.ps1` | 既定 2G/4G＋GC18フラグ、env 上書き、`^[0-9]+[MG]$`・0・Unicode数字・小文字・Xms>Xmx 拒否、JDK25 受理（不在は FAIL）、5 ランチャー旧直書きなし、BOM、PS5.1 構文 | **PASS=9 / SKIP=0 / FAIL=0** |
| 新規 `test-media-tunnel.ps1` | 構文/BOM、設定例 tunnel ID・allowlist 完全一致（7 パス・Jukebox なし）・404 順序、秘密非混入、Status/Ensure/Stop/Restart の WhatIf、tunnel ID 不一致/重複/大文字拒否、不在 Config の Ensure exit 1、共有ロック中ログ件数読取 | **PASS=16 / FAIL=0** |
| 既存 `test-parallel-coord.ps1` | 並列調整基盤 18 ケース回帰 | **PASS=18 / SKIP=0 / FAIL=0** |

---

## 3. JVM 実機検証（検証スロット `slot-3`・予約して実施）
- 実施: 2026-12-18 22:35〜22:40 JST 頃。`slot-3` を `fugu-coord.ps1 acquire` で予約し、`Get-FuguPaperJvmArgs` の返す引数で `java.exe -jar paper.jar --nogui` を起動。プラグインロード完了（`Done (12.8s)!`）を確認後、`jcmd` を取得し標準入力へ `stop` を送って正常終了。リース解放・ポート 1125 解放済み。
- 証跡: [evidence/paper-jvm/](2026-12-18-B-256-evidence/paper-jvm/)（`jvm-args.txt`, `jcmd-vm-flags.txt`, `jcmd-gc-heap-info.txt`, `jcmd-vm-version.txt`, `paper-jvm-run.json`, `paper-stdout.log`, `paper-latest.log`）

| 項目 | 実測値 |
|---|---|
| 起動 | **Done (12.8s)**、全プラグインロード、停止 `stop` → exit 0 |
| MaxHeapSize | **4,294,967,296 bytes（4GB）** |
| InitialHeapSize | **2,147,483,648 bytes（2GB）** |
| GC | `-XX:+UseG1GC`、`-XX:MaxGCPauseMillis=200`、`-XX:+AlwaysPreTouch`、`-XX:+ParallelRefProcEnabled`、`-XX:+DisableExplicitGC`、`-XX:G1NewSizePercent=30`、`-XX:G1MaxNewSizePercent=40`、`-XX:G1HeapRegionSize=8388608`、`-XX:G1ReservePercent=20`、`-XX:G1HeapWastePercent=5`、`-XX:G1MixedGCCountTarget=4`、`-XX:InitiatingHeapOccupancyPercent=15`、`-XX:G1MixedGCLiveThresholdPercent=90`、`-XX:G1RSetUpdatingPauseTimePercent=5`、`-XX:SurvivorRatio=32`、`-XX:+PerfDisableSharedMem`、`-XX:MaxTenuringThreshold=1` を確認 |
| GC.heap_info | garbage-first heap: total reserved 4,194,304K / committed 2,097,152K / used 1,114,456K（起動直後） |
| 注意 | クライアント接続・ゲーム内体感（tick 改善）は未検証。起動とフラグ/ヒープ確認のみの証拠。 |

- 更新頻度・tick・パケットレート・`view-distance` 等の Paper 設定は不変。`stage-prod-26.2.ps1` は生成 start.bat/start.ps1 に同引数をリテラル埋込（将来の本番ヒープ拡大は `FUGU_PAPER_XMS`/`FUGU_PAPER_XMX` で stage 生成時に上書き可能、本番目標値は別途相談）。

---

## 4. Cloudflare メディア経路 実機検証
詳細・生データ: [evidence/media-route/README.md](2026-12-18-B-256-evidence/media-route/README.md)、`measure-summary.json`、`*-r4.txt`、`ensure-r3/r4.*`

- 構成: 検証用 MediaGateway（slot-1 `start-gateway.bat`・`127.0.0.1:8787`）＋ 既存 `fugu-media` トンネル（設定: `%USERPROFILE%\.cloudflared\fugu-media.yml`、`docs/ops/cloudflared-media.yml.example` から .NET UTF-8 no-BOM で配置）。一時起動し、終了後に `-Stop` とゲートウェイ停止で原状回復（`media-gw` リース解放済み）。
- 実測結果（2026-12-18 22:32〜22:53 JST）:

| 項目 | 結果 |
|---|---|
| GET `https://media.knt5.com/health` | **200**（total 0.132s / 0.138s / 0.686s の各回） |
| GET `https://media.knt5.com/packs/FuguUnifiedPack.zip` | **200**、size **15,321,212 bytes**、total **0.859s / 1.027s / 1.849s**、speed **17.8 / 14.9 / 8.28 MB/s**、TTFB 0.16〜0.53s |
| パック整合性 | SHA-256 `779705aa803ed2d5ac577ba95dbc8cf608c0f959362306c29fc4b95fe169f77c` が `26.2/resourcepacks/FuguUnifiedPack.zip` と一致 |
| Range `-r 0-1023` | **206 Partial Content** / 1024 bytes / `content-range: bytes 0-1023/15321212` |
| ヘッダ | `Content-Type: application/zip`, `Cache-Control: no-store`, `cf-cache-status: BYPASS`（health は DYNAMIC）, `nosniff`, Server: cloudflare |
| 404 境界（エッジ／コントロール） | `/`、`/v1/inspect`、`/v1/assets/.../meta`、`/packs/.../extra`、`/v1/emoji/catalog`、`/packs/..%2Fsecret.zip` → **404** |
| Jukebox | ルール削除後は `GET /v1/jukebox/audio/<64hex>` → **404（Cloudflare エッジ）**。ルール削除前は旧 Gateway jar で 401 を確認 |
| `POST /v1/token` 未認証 | **401**（匿名発行不可） |
| `-Ensure` / `-Status` / `-Stop` | 修正版で **Ensure exit 0（接続登録確認）**、稼働中 Status に PID と登録 2〜3 件、Stop exit 0。ログ共有ロック中の読取も実証 |
| 旧 playit メディア経路 | `http://practically-terrier.tun.ply.gg:58136/health`・パック取得とも **接続タイムアウト（約21秒・code=000）**。同時比較は実施できず（B-098 の過去値 ~206KB/s は参考値） |

- 検証中に発見・修正: 手順書の配置コマンド（PS5.1 で日本語 example 破損）、`cloudflared ingress validate` の引数順（偽成功）、稼働中ログの共有ロックによる登録未検出（正常起動を停止していた）、Jukebox 境界の 401/404 不一致（ルール削除でエッジ 404 固定）。
- 未検証: emoji/view の実 ID 応答、Cloudflare キャッシュヒット時の挙動（`no-store` のため BYPASS）、同時複数クライアントでの実入室。ゲーム内クライアント検証は未実施。

---

## 5. 独立パトロール
- Round 1: FAIL（P1 1）／Round 2: FAIL（P1 2）→ 実装係 2 体が是正 → **Round 3: 新規 4 体すべて PASS（全 P0=0/P1=0、残り P2 のみ）**。
- 詳細と残存 P2: [2026-12-18-B-256-patrol.md](2026-12-18-B-256-patrol.md)。

---

## 6. 保護ルール遵守・未実施項目
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/Cloudflare 設定、プレイヤーデータ、`secrets/` は未変更。資格情報ファイルの中身は未読取・未出力。
- 既存稼働中の `knt5-patchnotes` cloudflared には触れていない。`media.knt5.com` の永続自動起動（Startup 等）は**未登録**（検証時のみ一時起動）。
- 本番への URL 切替（`FuguCore` unified pack / `FuguMediaBridge` public-gateway-url / `FuguRpg` hunt pack ミラー / `FuguSoundboard`）は、本番が旧配備状態（B-092 未配備・旧設定）のため本バッチでは行っていない。正確なキー・推奨値・前提は [media-config-audit.md](2026-12-18-B-256-media-config-audit.md) を参照（Jukebox は `media.knt5.com` へ切替えず専用リスナー/別承認）。
- NIC ドライバ更新はユーザー判断で除外（B-254 の NIC 省電力 4 項目は無効化済み）。
- 更新頻度・tick・パケットレートは不変。

---

## 7. 参考タイムライン（2026-12-18 JST）
| 時刻 | 内容 |
|---|---|
| 22:19〜22:25 | worktree/レーン登録、設計メモ・計画書作成、実装係 2 体起動 |
| 22:27〜22:28 | レーン A/B 完了、指揮官テスト PASS（JVM 8/8・メディア 8/8）、Round 1 パトロール 4 体 |
| 22:30〜22:34 | メディア実機検証（health 200・パック 0.86/1.03 秒・SHA256 一致・Range 206・404 境界・playit 接続不可）、20:32 頃 Round 2 修正差し戻し |
| 22:35〜22:40 | slot-3 で Paper 実起動（Done 12.8s・4GB/G1GC 確認・正常停止） |
| 22:43〜22:47 | 実測で発覚したログ共有ロック P1 の修正・Round 3 差し戻し、Round 2 パトロール（P1 2 件） |
| 22:48〜22:55 | Round 3 修正（Jukebox ルール削除・ログ共有ロック対応・tunnel ID 厳格化）、Round 3 パトロール 4 体全 PASS、R4 最終実測・テストログ保存 |
