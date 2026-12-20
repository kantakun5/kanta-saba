# attempt1 記録（2026-12-20 09:11〜09:18 JST）

- B-243c-1 対象8プラグインのロード・2ボット参加・ボット間チャット（FreedomChat rewrite-chat=true）・/fugu balance・/beds list・外部プローブ（papi version / chunky 日本語応答）は 8/9 ステップすべて PASS・外部プラグイン起因エラー 0 件。
- ステップ9（ログ検査）のみ、slot-2 に 08:35 頃の先行別検証ランから孤児残存していた外部台帳 %LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl（4633 bytes, sha256=823bf23922c1d03b635252bfefc9e750d4c424c98206d0ef7e84aeaf548e60db、plugins\FuguCore 側の anchor/db 不在）により [FuguCore] claim-proof lineage is partial が1件記録されて FAIL。
- スロット復元（419/419）・リース解放成功後、slot-2 リース下で当該孤児台帳を %LOCALAPPDATA%\Temp\opencode\b243c-1-slot2-orphan-external-ledger-backup-20261220\ へ SHA-256 マニフェスト付き退避したうえで、本証跡 docs/audits/2026-12-20-b243c-1-evidence/ で再実行した。
