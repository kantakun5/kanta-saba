# B-221: インフラ基盤マスター計画書策定

> **最新単一正本への規範移管（2026-12-14 Rev5）**: 本ファイルおよび 12-10 先行監査版（旧 `e6e25c13` 基準）は策定記録アーカイブであり、実装着工・復元・配布ピン更新・外部公開・本番操作のいずれの許可にも継承しない。現行の単一正本は **`main` `8f756b6d` 基準・Dot 独立再監査全件反映版の [B-221-IMPL-INFRA-FOUNDATION.md](B-221-IMPL-INFRA-FOUNDATION.md)（Rev5）および [INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md)（Rev5）** とする。

- **作成日**: 2026-12-10（策定記録アーカイブ）
- **状態**: `CLOSED`（計画策定完了 ／ 段階実装は [B-221-IMPL-INFRA-FOUNDATION.md](B-221-IMPL-INFRA-FOUNDATION.md) へ引き継ぎ）
- **ブランチ / worktree**: `feat/b221-infra-master-plan` / `..\fugu-wt\wt-b221-infra-master-plan`
- **レーン ID**: `ses-b221-infra-plan`
- **対象モジュール**: `docs`（ドキュメント新規作成のみ）
- **詳細設計本体**: [INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md)

## 1. 目的と位置づけ

Paper 26.2 + Fabric 26.2 Companion 基盤の本番稼働（[B-092-PROD-DEPLOY.md](B-092-PROD-DEPLOY.md)）を安全に迎え、継続的なコンテンツ追加と両立しながら無停止・無損失で長期運用するための**本番インフラ基盤マスター設計および段階的実装ロードマップ**を確定する。

現行の `distribution/scripts/`（42 スクリプト、`apply-discordsrv-secrets.ps1` を含む）および設定資産を実ファイルベースで棚卸しし、P0（本番配備前必須）／P1（稼働直後安定化）／P2（恒久運用）の優先度でサブバッチ `B-221a`〜`B-221f` へ分割する。

## 2. 非ゴール（本バッチの厳守範囲）

- **本バッチは計画策定のみとし、インフラコード・PowerShell/Node スクリプト・プラグインコード・設定ファイル・`distribution/**`・`pins.json`・`.gitignore` は一切改変しない。**
- 本番環境（`Desktop\26.2 - コピー`）・プレイヤー DB・シークレットファイル・playit / Cloudflare 実設定には一切触れない。
- `docs/STATUS.md` および `docs/NEXT-CONTEXT.md` は作業ブランチでは編集しない（`main` 統合時に更新）。
- 管理者権限（UAC 昇格ダイアログ）を前提とする設計・サービス登録は一切採用しない。

## 3. ロック済みユーザー方針（必須反映）

| 項目 | 決定方針 |
|---|---|
| バックアップ保存先 | 自宅 PC 内の別フォルダ／別ドライブへの日次＋デプロイ前退避に加え、**クラウド同期フォルダ（Google Drive / OneDrive 等）へ自動コピー**してディスク故障にも備える。すべて Windows ユーザー権限のみで完結し、同期フォルダ肥大化を防ぐ世代上限・大容量除外設計を組み込む。 |
| ネットワーク／HTTPS | 現行の **playit TCP 2 本（ゲーム `25565`＋MediaGateway `8787`／B-219 統合パック・Soundboard パック等）を維持**しつつ、HTTPS 必須の **Jukebox（`/v1/jukebox/*`）だけ別途 Cloudflare Tunnel（HTTPS）で逃がす**構成を主案とする（`allow-insecure-remote-http: false` を維持し、既存 playit 構成への影響を最小化）。 |
| コンテンツ開発との両立 | コンテンツ追加が継続しても破綻しないよう、設定駆動・自動検出（[B-219-UNIFIED-RESOURCEPACK-HOST.md](B-219-UNIFIED-RESOURCEPACK-HOST.md) 方式）とフェーズ分割（Phase 0 → Phase 1 → Phase 2）で安全に着手できる設計とする。 |
| 権限・安全制約 | **UAC 絶対禁止**（ユーザー権限完結）。本番ディレクトリへの操作は明示ガード（`-AllowProduction`）とサーバー停止検証（`session.lock` / DB ロック / ポート待受チェック）を必須とする。 |

## 4. `B-092`（本番配備）との前後関係

1. **Phase 0（`B-221a` / `B-221b` / `B-221c`）は `B-092` 本番配備の前提ゲート**とする。バックアップ基盤・BetterModel 外部配信ミラー＋Jukebox HTTPS 分離・配布マニフェスト `0.1.6-S9` 同期および `stage-prod-26.2.ps1` の安全ガードが整う前に本番 stage を実行しない。
2. **`B-092` 実行**（ユーザーの本番 OK 取得後、`B-221a` による配備前フルバックアップ取得 → `B-221c` で強化された `stage-prod-26.2.ps1 -AllowProduction` 実行 → 目視確認）。
3. **Phase 1（`B-221d` / `B-221e`）** を本番稼働直後に適用し、ユーザー権限 Watchdog による死活監視・自動復旧と、起動前シークレット／設定チェッカーを定着させる。
4. **Phase 2（`B-221f`）** を恒久運用として定着させ、ログ・世代バックアップ・SQLite WAL 肥大化対策および月次復元訓練を回す。

## 5. サブバッチ分割表（`B-221a`〜`B-221f`）

| サブバッチ | Phase | 優先度 | 概要 | 主な変更対象 | 受け入れ条件（完了ゲート） |
|---|---|---|---|---|---|
| **B-221a** | Phase 0 (`B-092` 前) | **P0** | バックアップ＆リストア基盤（全 7 SQLite の `VACUUM INTO`＋`PRAGMA integrity_check`、H2/YAML/NDJSON/ワールドのコールド退避、ローカル別ドライブ＋クラウド同期フォルダ原子的コピー、世代上限・秘密ファイル／インライン秘密除外制御） | `distribution/scripts/backup-prod-26.2.ps1`（新規）, `distribution/scripts/restore-prod-26.2.ps1`（新規） | 検証スロットでコールド＆ホット両方の退避→別フォルダ復元→全 SQLite `integrity_check=ok`＋起動確認が 2 回連続 PASS。クラウド同期先コピー後に世代上限が守られ、UAC 昇格が発生しないこと。 |
| **B-221b** | Phase 0 (`B-092` 前) | **P0** | ネットワーク・配信トポロジー整備（`fugu-rpg` BetterModel `8166` の `gateway-pack-path` ミラー新設、Jukebox 専用 Cloudflare Tunnel HTTPS 分離設定テンプレート・疎通確認手順） | `fugu-rpg`（`HuntModelPack.java` / `config.yml`）, `docs/ops/` 手順追記 | `HuntModelPack` が `plugins/BetterModel/build.zip` を `media-gateway/packs/` へ原子コピーし playit 経由 `/packs/` で配信可能（単体テスト＋検証スロット PASS）。`FuguJukebox` が `allow-insecure-remote-http: false`＋HTTPS オリジン（`/v1/jukebox/*` のみ公開）で実クライアント再生 PASS。 |
| **B-221c** | Phase 0 (`B-092` 前) | **P0** | クライアント配布＆`B-092` 本番配備ゲート整合（`pins.json` / `installer-manifest.json` / `latest.json` の `0.1.6-S9` 同期、`build-client-installer.ps1` の B-219 追従、`stage-prod-26.2.ps1` の `-AllowProduction`・`online-mode=true`・`--deployment-id` 動的化） | `distribution/client-installer/*`, `distribution/patchnotes-site/client/latest.json`, `distribution/scripts/build-client-installer.ps1`, `distribution/scripts/stage-prod-26.2.ps1` | `-AllowProduction` なしの本番パス指定が確実に拒否されること。`server.properties` 新規生成が本番で `online-mode=true`、生成 `start-gateway.bat` / `start-worker.bat` の `--deployment-id` が動的同期されること。`build-client-installer.ps1` が `0.1.6-S9` と B-219 統合パックで完走すること。 |
| **B-221d** | Phase 1 (稼働直後) | **P1** | 死活監視・自動再起動・クラッシュ検知（UAC なしユーザー権限常駐 Watchdog、監視対象 5 プロセス、指数バックオフ・フラッピング停止、Discord Webhook アラート） | `distribution/scripts/watchdog-prod.ps1`（新規）, `distribution/scripts/register-user-tasks.ps1`（新規） | Paper / MediaGateway / ProposalWorker / playit / cloudflared の 5 プロセスについて、擬似停止→自動再起動→Discord 通知が検証環境で PASS。連続クラッシュ時にサーキットブレーカーが発動し無限ループしないこと。UAC なしでユーザー別スタートアップ登録（主案、任意代替で `/RU "$env:USERNAME"` タスク登録）・稼働できること。 |
| **B-221e** | Phase 1 (稼働直後) | **P1** | セキュリティ・シークレット・本番起動前チェッカー（6 種シークレット一括検証、`FuguProposalBridge` の `shared-secret-file` 外部ファイル化、`online-mode=true`/`production: true`/dev 値排除、`.gitignore` 穴塞ぎ、ユーザー権限 `icacls`） | `.gitignore`, `fugu-proposal-bridge`（`FuguProposalBridgePlugin.java` / `WorkerClient.java` / `config.yml`）, `distribution/scripts/prod-preflight-check.ps1`（新規） | `.gitignore` に `**/proposal-secret.txt` と `**/discord-bot-token.txt` が追加され `git check-ignore` で確認済み。`FuguProposalBridge` が `shared-secret-file` 経由で外部秘密を読み込み可能（単体テスト PASS）。チェッカーが欠損・dev 値・不一致を Fail-Closed で検知し、シークレット値を一切 stdout/ログへ出力しないこと。`security-smoke.ps1` 全 PASS。 |
| **B-221f** | Phase 2 (恒久運用) | **P2** | ディスク・ログ・SQLite WAL 肥大化対策＆月次復元訓練の定常化（`plugin-backups/stage-*`・ログ・`playit-agent.log` ローテーション、`PRAGMA wal_checkpoint(TRUNCATE)`、空き容量閾値アラート） | `distribution/scripts/maintenance-prod.ps1`（新規）, ランブック更新 | ローテーション・WAL チェックポイント・空き容量アラートのドライランおよび検証スロット実走 PASS。月次復元訓練がランブックどおり 15 分以内で再現できること。 |

## 6. 本バッチ（B-221）の完了条件

- [x] 隔離 worktree（`..\fugu-wt\wt-b221-infra-master-plan` / `feat/b221-infra-master-plan`）を作成し、レーン `ses-b221-infra-plan` を登録した。
- [x] `docs/batches/B-221-INFRA-MASTER-PLAN.md` と `docs/ops/INFRASTRUCTURE-MASTER-PLAN.md` を UTF-8（BOM なし）で作成した。
- [x] すべてのファイル名・設定キー・ポート番号・DB ファイル名を実コード／実設定と照合した。
- [x] UTF-8 非 BOM・文字化け 0 件・相対リンク切れ 0 件・他ファイル無変更（`git status --short`）を検証した。

## 関連ドキュメント

- [INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md) — 本番インフラマスター設計・運用計画書（Rev5・基準 `main` `8f756b6d`・全 11 セクション本体）
- [B-092-PROD-DEPLOY.md](B-092-PROD-DEPLOY.md) — 本番配備計画書
- [B-219-UNIFIED-RESOURCEPACK-HOST.md](B-219-UNIFIED-RESOURCEPACK-HOST.md) — 静的リソースパック自動統合＆単一配信ホスト化
- [MEDIA-GATEWAY-PLAYIT.md](../ops/MEDIA-GATEWAY-PLAYIT.md) — MediaGateway playit TCP 公開手順
- [S5-5-PROD-GATE.md](../ops/S5-5-PROD-GATE.md) — S5 本番ゲート・Backup epoch 分類
