# B-165 総合検証レポート（FuguJukebox `main` 移植＋Minecraft ネイティブ石パネル UI v2＋Sync Listen）

- **バッチ**: `B-165`（[B-165-JUKEBOX-MAIN-PORT-MC-UI-SYNC-LISTEN.md](../batches/B-165-JUKEBOX-MAIN-PORT-MC-UI-SYNC-LISTEN.md)）
- **実施日**: 2026-12-06
- **総合判定**: **PASS（全自動ゲート・2-Bot 2連続・実機2プレイヤー14枚 2連続・Visual QA R3 無条件 GO・Final Patrol R3 GO）**
  - ※ 実クライアントでの最終目視・操作感承認はユーザー確認をもって確定します。

## 1. 変更サマリ

1. **FuguJukebox `main` 移植（40 → 42 モジュール）**: `fugu-jukebox-core`・`fugu-jukebox` を `settings.gradle.kts` および `distribution/scripts/stage-prod-26.2.ps1` へ統合し、`fugu-media-gateway`（HTTP Range / HMAC ReadToken）・`fugu-media-bridge`・`fugu-companion-client`（独立パッケージ `dev.fugu.companion.client.jukebox`）・`fugu-companion-fabric` へクリーン移植。
2. **Minecraft ネイティブ石パネル UI v2 刷新**: `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` v2（Plan C `442×256` 2 コンテナ浮遊ウィンドウ・クリエイティブ上部 4 タブ・トウヒ見出し・羊皮紙カード・非ネオン）へ全面刷新。`WorldHologramService` の MOD プレイヤー向けフォールバックホログラム非表示化（背負い `BackpackService` は全プレイヤーへ表示維持）および `JukeboxAudioEngine` の `BACKPACK → PLACED` 座標リセット修正を含む。
3. **Sync Listen（他プレイヤー同期聴取 / Listen Along）**: サーバー全体・異ディメンション対応、同一ワールド `<=48m` で 3D 立体音響／`>48m` または異ワールドで 2D 直聴自動切替、`allowSyncListen` デフォルト ON、ホスト終了/破壊/ログアウト/許可 OFF 時の即時自動解除トースト、`>300ms` ドリフト補正（`1500ms` クールダウン＋明示シーク `syncSeq` バイパス）、自己再生との相互排他、最大 4 ホップ連鎖解決（循環ガード）を実装。

## 2. 単体テスト＆配布 JAR 検証（全 6 モジュール）

| モジュール | Suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `fugu-jukebox-core` | 10 | 43 | 0 | 0 | 0 |
| `fugu-jukebox` | 20 | 60 | 0 | 0 | 0 |
| `fugu-media-gateway` | 14 | 67 | 0 | 0 | 0 |
| `fugu-media-bridge` | 18 | 41 | 0 | 0 | 0 |
| `fugu-companion-client` | 39 | 174 | 0 | 0 | 0 |
| `fugu-companion-fabric` | 21 | 99 | 0 | 0 | 0 |
| **合計** | **122** | **484** | **0** | **0** | **0** |

- `FuguCompanion-0.1.6-S9.jar` ボット非混入検査: **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**（内包 `META-INF/jars/*.jar` 5 件すべて 0 件）。

## 3. 2-Bot ライブ統合回帰（`b165-jukebox-sync`）

- 実行先: `slot-3`（スタンドアロン検証ポート一時設定・終了時 SHA-256 バイト完全復元確認済み）
- **Run #1**（[r2-run1-report.json](2026-12-06-B-165-evidence-shots/live-2bot/r2-run1-report.json)）: **11/11 PASS**、`fuguOrViaErrorCount=0`
- **Run #2**（[r2-run2-report.json](2026-12-06-B-165-evidence-shots/live-2bot/r2-run2-report.json)）: **11/11 PASS**、`fuguOrViaErrorCount=0`
- 検証範囲: 同期聴取マトリクス（3D/2D/許可切替/ホスト停止自動解除/自己再生排他）、EQ CoW、モブヘドバン、バニラレコード割り込み、背負いホットバー満杯保護、非 MOD ホログラム＆54 スロット代替チェスト GUI、HTTP Range 配信。

## 4. 実クライアント 2 プレイヤー OpenGL 14 カット検証（`jukebox-v2`）

- 実行先: `slot-2` + `gui-client`（`fugubot1` + `fugubot2` 同時起動、`clientbot-launch-spec` 直接起動）
- **Run #1**（[run1-summary.json](2026-12-06-B-165-evidence-shots/real-client-jukebox-v2/run1-summary.json)）: **15/15 PASS**、`serverErrorCount=0`、`serverFuguErrorCount=0`、14 PNG
- **Run #2**（[summary.json](2026-12-06-B-165-evidence-shots/real-client-jukebox-v2/summary.json)）: **15/15 PASS**、`serverErrorCount=0`、`serverFuguErrorCount=0`、14 PNG（全件 `1280×720`・`134KB〜549KB`・マゼンタ `0`）
- 環境保全: `FuguJukebox/config.yml`・`server.properties`・`ops.json` すべて SHA-256 完全一致復元済み。
- ギャラリー: [gallery.html](2026-12-06-B-165-evidence-shots/real-client-jukebox-v2/gallery.html)

## 5. 独立監査ゲート

- **独立パトロール R1 → R2 → R3**: [patrol-r1.md](2026-12-06-B-165-patrol-r1.md)（P0×2/P1×2/P2×6 全解消）→ [patrol-r2.md](2026-12-06-B-165-patrol-r2.md)（GO）→ [patrol-r3.md](2026-12-06-B-165-patrol-r3.md)（**GO / P0=0, P1=0, P2=1**）
- **独立 Visual QA R1 → R2 → R3**: [visual-qa.md](2026-12-06-B-165-visual-qa.md)（**UNCONDITIONAL GO / P0=0, P1=0, P2=0**）
