# 作業計画書（batches）

実装・改修の前に必ず作成する作業計画書の置き場（毎回必須）。

## ファイル名

`{種別}-{番号}-{短い題}.md`  
例: `B-145-SHOP-UI-AI-HAGGLE-TRADER-V2.md`、`T-DOCS-REFRESH.md`

## 必須セクション

1. **状態** — `計画` / `実装中` / `CLOSED`
2. **ゴール / 非ゴール**
3. **ロックした判断**（このバッチで変えないこと・契約・互換性制約）
4. **手順 / レーン分割**（**検証で確認・問題解消 → ベータ統合パック作成 → ユーザー指定タイミングでベータ反映＆βテスト → 本番は明記まで待機** の順。実ベータの無断上書き禁止・本番プレイヤー DB 未接触。並列時はモジュール/ファイル非重複。詳細: [docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md)）
5. **完了条件**（単体テスト・独立パトロール・2-Bot/実クライアント検証・`docs/audits/` 報告）
6. **実装チャットへの依頼文**（必要に応じて添付）

作業ブランチ上では本計画書と `docs/audits/` のみを更新し、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `merge` 統合時に更新する。完了後の計画書は追記のみ。

## 並列開発ルール（T-PARALLEL-COORD 準拠）

- ビルド出力先（`%LOCALAPPDATA%\Temp\fugu-build\<slug>-<hash8>\<module>`）は worktree ごとに自動分離され、検証サーバーも `fugu-coord.ps1` による **3 スロット予約キュー**（`slot-2` → `slot-3` → `slot-1`）＋ `gui-client` / `media-gw` / `merge` 排他で管理されるため、モジュールが重ならない複数バッチを安全に並列進行できる。
- 詳細は [AGENTS.md](../../AGENTS.md) および [docs/ops/PARALLEL-SESSIONS.md](../ops/PARALLEL-SESSIONS.md) を参照。

現在・直近のバッチ状況は [NEXT-CONTEXT.md](../NEXT-CONTEXT.md) と [STATUS.md](../STATUS.md)、基盤仕様は [T-PARALLEL-COORD.md](T-PARALLEL-COORD.md) を参照。
