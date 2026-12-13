# B-220: 主要ドキュメント整合性修復（モジュール数・未反映 9 バッチ・B-219 統合パック・実クライアントシナリオ一括同期）

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-220-DOCS-RECONCILIATION.md`

- **作成日**: 2026-12-10
- **状態**: **設計完了・実装準備完了**
- **ブランチ / 隔離 worktree**: `feat/b220-docs-reconciliation` / `..\fugu-wt\wt-b220-docs-reconciliation`
- **レーン ID**: `ses-b220-docs-reconciliation`
- **担当領域**: `docs`（ルート入口文書 `README.md` / `AGENTS.md` および `docs/**` の対象 9 ファイルのみ）
- **詳細設計メモ**: [2026-12-10-B-220-design.md](../audits/2026-12-10-B-220-design.md)

---

## 1. ゴール / 非ゴール

### ゴール（スコープ: 重要度「高＋中」の主要ドキュメント一括修復）
実コード・`git log`・現行設定ファイルを正本とし、主要ドキュメント 9 本に蓄積していた不整合を一括解消する。

1. **モジュール総数・一覧の 44 モジュール完全同期**:
   - `settings.gradle.kts` の実在 **44 モジュール**（`#41 fugu-jukebox-core` / `#42 fugu-jukebox` / `#43 fugu-lounge` / `#44 fugu-fishing` を含む）へ、`README.md`・`AGENTS.md`・`docs/README.md`・`docs/STATUS.md` の記載と一覧表を完全統一する。
2. **`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の未反映 9 バッチ補完**:
   - `main` に統合済みだが現行 `STATUS.md` から抜け落ちていた 9 バッチ（**`B-188`**, **`B-209`**, **`B-210`**, **`B-211`**, **`B-212`**, **`B-214`**, **`B-216`**, **`B-217`**, **`B-218`**）を正確なコミットハッシュ・要約・資料リンク付きで反映する。
   - `docs/NEXT-CONTEXT.md` の見出し日付（旧 `2026-12-06` → `2026-12-10`）・到達点・最小参照リンクを整合させる。
   - `docs/STATUS.md` のモジュール表に残存している古い備考（`/trade` 旧 2% 表記、`fugu-potions` 旧 13 種表記、`fugu-raid` 旧 T1〜T3 表記、`fugu-core-plugin` B-219 未記載等）を現行仕様へ更新する。
3. **B-219 統合リソースパック＆`/fugu pack` 仕様の運用・配備文書反映**:
   - `fugu-core-plugin` の `unified-resource-pack` 設定と `/fugu pack <status|reload|resend>` コマンド仕様、および検証 3 スロットの単一ポート（`8165` / `8265` / `8365`）主体構成（動的 2 パック `8166/8266/8366`・`8167/8267/8367` は分離維持）を `AGENTS.md`・`docs/ops/LIVE-TEST.md`・`docs/ops/PARALLEL-SESSIONS.md`・`docs/batches/B-092-PROD-DEPLOY.md`・`docs/NEXT-CONTEXT.md` へ反映する。
4. **`real-client-test.ps1` 現行シナリオ一覧の完全同期**:
   - `docs/ops/LIVE-TEST.md` の実クライアントシナリオ欄を、現行 `FuguClientBotMod.java` / `real-client-test.ps1` の **全 31 シナリオ**（タイムアウト延長規則・`jukebox-host` 2 台目自動起動・Node 要件含む）へ更新する。
5. **元ルート地図（`docs/progress/ROUTE-VS-NOW.md`）の明白な旧表記修復**:
   - 廃止済み `fugu-server-shop` の現行扱い表記や、B-180 税制・B-187/B-199 錬金炉・B-160/B-196 クラフト・B-190/B-209 ハント・B-169/B-183/B-201/B-206/B-208 ペット等の旧時点メモに最新到達への注記を整合させる。

### 非ゴール / 厳格除外（絶対非接触）
- **本番環境**: 本番サーバーフォルダおよび本番 DB / 秘密ファイルには一切触れない。
- **`distribution/**` 全般およびクライアントインストーラのピン設定ファイル**: 稼働中レーン `ses-b215-tab-overhaul-pay` が `distribution` を担当しているため、一切変更しない（参照のみ）。
- **`docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md`**: ユーザー実機確認用チェックリストは別管理とし本バッチでは変更しない。
- **旧アーカイブ注記・過去クローズ記録**: `docs/progress/STATUS-ARCHIVE-2026-08-11.md` および過去の `CLOSED` 済み個別バッチ計画書（`B-092-PROD-DEPLOY.md` を除く）は書き換えない。
- **Java / Kotlin / PowerShell 等の実装コード**: 一切変更しない（ドキュメント専用バッチ）。
- **UAC（管理者昇格）**: 絶対禁止。

---

## 2. ロックした判断・ルール

1. **文字コード**: すべての新規・更新 Markdown ファイルは **UTF-8（BOM なし）** で保存する。
2. **作業ブランチでの `STATUS.md` / `NEXT-CONTEXT.md` 編集特例**: 通常バッチではマージ時にのみ更新するが、B-220 はドキュメント整合性修復そのものが主目的であるため、本隔離 worktree（`feat/b220-docs-reconciliation`）内で編集し、検証・独立パトロール合格後に `fugu-coord.ps1 acquire -Resources merge` 経由で `main` へ統合する。
3. **一次根拠主義**: モジュール名・コミットハッシュ・シナリオ名・設定キー・権限はすべて実コード・`git log` から直接確認した値のみを記載し、推測を混ぜない。
4. **実装係 A / B の完全ファイル分離**: 並列実装時の競合をゼロにするため、対象 9 ファイルを重複なしで 2 レーンへ分割する。

---

## 3. 担当分割（実装係 A / B）

| 担当 | 対象ファイル（厳密境界・非重複） | 主な修復内容 |
|---|---|---|
| **準備＆設計（本担当）** | `docs/batches/B-220-DOCS-RECONCILIATION.md`<br>`docs/audits/2026-12-10-B-220-design.md` | worktree 隔離・レーン登録・一次事実確認・計画書＆設計メモ作成 |
| **実装係 A（入口＆進捗正本）** | `README.md`<br>`AGENTS.md`<br>`docs/README.md`<br>`docs/STATUS.md`<br>`docs/NEXT-CONTEXT.md` | 44 モジュール化、抜け 9 バッチ反映、モジュール表の最新化、B-219 `/fugu pack` 入口反映、日付整合 |
| **実装係 B（運用＆配備＆地図）** | `docs/ops/LIVE-TEST.md`<br>`docs/ops/PARALLEL-SESSIONS.md`<br>`docs/batches/B-092-PROD-DEPLOY.md`<br>`docs/progress/ROUTE-VS-NOW.md` | `real-client-test.ps1` 全 31 シナリオ同期、検証ポート表の B-219 反映、B-092 統合パック本番手順追記、`ROUTE-VS-NOW.md` 旧表記修復 |
| **独立パトロール（検証担当）** | 変更全ファイル（Read-Only 監査）＋ `docs/audits/2026-12-10-B-220-patrol.md` | 数値・綴り・コミットハッシュ・相対リンク・UTF-8 非 BOM・除外対象非接触の全件監査 |

---

## 4. 受け入れ条件（完了ゲート）

1. **実コード照合 100% 一致**:
   - `README.md` / `AGENTS.md` / `docs/README.md` / `docs/STATUS.md` に残存する「40 モジュール」「42 モジュール」の現行誤記が **0 件**（過去履歴の文脈記述を除く）となり、全 44 モジュール名が `settings.gradle.kts` と完全一致すること。
   - 抜け 9 バッチ（`B-188`, `B-209`, `B-210`, `B-211`, `B-212`, `B-214`, `B-216`, `B-217`, `B-218`）が `docs/STATUS.md`（および必要要点が `docs/NEXT-CONTEXT.md`）に正確なコミットハッシュ付きで反映されていること。
   - `docs/ops/LIVE-TEST.md` に `FuguClientBotMod.java` / `real-client-test.ps1` の現行全 31 シナリオが漏れなく記載されていること。
   - B-219 の `unified-resource-pack` 設定キー、`8165/8265/8365` 単一ポート運用、`/fugu pack <status|reload|resend>` 仕様、および本番 MediaGateway `/packs/FuguUnifiedPack.zip` 手順が関係文書へ矛盾なく反映されていること。
2. **リンク＆文字コード健全性**:
   - 変更・新規 Markdown 全ファイルが **UTF-8（BOM なし）** であること。
   - 変更した全ファイル内の Markdown 相対リンクにリンク切れが **0 件** であること。
3. **非接触境界の厳守**:
   - `git diff --name-only main` に `distribution/**`・インストーラのピン設定ファイル・`docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md`・`docs/progress/STATUS-ARCHIVE-2026-08-11.md`・ソースコードファイルが **1 件も含まれない** こと。
4. **独立パトロール合格**:
   - 実装担当とは別の独立パトロールによる監査で **`P0=0 / P1=0`** を達成すること。
5. **安全な `main` 統合＆片付け**:
   - `fugu-coord.ps1 acquire -Resources merge` → `check-main-clean` → `main` マージ → `release` → `lane-done` を完了し、本計画書の「状態」を **`CLOSED`** 化すること。