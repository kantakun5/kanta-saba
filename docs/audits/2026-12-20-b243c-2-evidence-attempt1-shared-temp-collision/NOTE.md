# attempt1 記録（2026-12-20 10:00〜10:01 JST）

- リース `lease-31676a293bd2` 下で `pinOk=true`（6/6）、`staticOk=true`（`failures=0`）、`stageOk=true`（6 JAR + 設定シード8ファイル、バックアップ419ファイル）、**Live Run 1/2・2/2 ともに 9/9 ステップ連続 PASS（`allRunsPass=true`、`fuguOrViaCount=0`、`loadFail=0`、`externalMentions=0`）**、および受動ポート監視で `ImageFrame` 既定ポート `8517` の非開放を確認した。
- 終了時の `restore` のみ、共有 `%LOCALAPPDATA%\Temp\opencode\` 配下に置いていたバックアップディレクトリ内のベースライン9 JAR（他並列セッション `B-243c-5` のアップグレード対象9本）が 10:01:22 に外部から移動されたため、`backup-ledger.json` との厳格照合（`missing=9`）が Fail-Closed で発火して `slot-2` 未変更のまま停止した。
- 直後に `lease-604ab30c7c27` 下で `%LOCALAPPDATA%\Temp\opencode\` 外の専用隔離ディレクトリ `%LOCALAPPDATA%\fugu-b243c2-priv-cb6b662e\clean-baseline`（SHA-256 419/419 完全一致検証済み）から `slot-2` を復元・検証（`state=restored`, `419/419`, `extraFiles=0`）して解放後、専用 `-BackupRoot` 指定で本証跡 `docs/audits/2026-12-20-b243c-2-evidence/` を再取得する。
