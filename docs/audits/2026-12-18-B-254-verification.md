# 2026-12-18 B-254 検証レポート（ネットワーク安定化 計測ツールキット＆PC側NIC省電力最適化）

- **対象バッチ**: [B-254-NETWORK-STABILITY-RESILIENCE.md](../batches/B-254-NETWORK-STABILITY-RESILIENCE.md)
- **設計メモ**: [2026-12-18-B-254-design.md](2026-12-18-B-254-design.md)
- **パトロール**: [2026-12-18-B-254-patrol.md](2026-12-18-B-254-patrol.md)
- **ブランチ / worktree**: `feat/b254-network-resilience` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b254-network-resilience`
- **判定**:
  - **スクリプト・テスト・独立パトロール・ベースライン計測: PASS**
  - **PC 側 NIC 省電力の適用: 実施済み（2026-12-18 22:04 UAC 承認・4 項目すべて RegistryValue=0 / 無効・変更後 soak 取得済み）**
  - **ゲーム内検証: 対象外・未実施（ゲーム内動作の変更なし。ゲーム内で検証済みとは主張しない）**

---

## 1. 成果物
| 種別 | パス |
|---|---|
| 計測スクリプト（新規） | `distribution/scripts/network-soak.ps1` |
| 計測テスト（新規） | `distribution/scripts/test-network-soak.ps1` |
| NIC 監査/適用/復元スクリプト（新規） | `distribution/scripts/fugu-nic-tune.ps1` |
| NIC テスト（新規） | `distribution/scripts/test-fugu-nic-tune.ps1` |
| 運用ガイド（新規） | `docs/ops/NETWORK-STABILITY.md` |
| 計画書（新規） | `docs/batches/B-254-NETWORK-STABILITY-RESILIENCE.md` |
| 設計メモ（新規） | `docs/audits/2026-12-18-B-254-design.md` |
| パトロール記録（新規） | `docs/audits/2026-12-18-B-254-patrol.md` |
| 証跡フォルダ（新規） | `docs/audits/2026-12-18-B-254-evidence/` |

- 既存ファイルの変更なし（`git status` は新規追加のみ）。Java/JVM モジュール・`settings.gradle.kts` は不変。

---

## 2. ビルド・テスト結果（適用可能な単体テスト一式）
- **Gradle ビルド/テスト**: 対象外。B-254 は JVM モジュール・Gradle 設定を一切変更していない（`distribution` スクリプトと `docs` のみ）。実行しても無関係な全 53 モジュール走査になるため実施せず、この旨を明記する。
- **実行環境**: Windows PowerShell 5.1.26100.8875 / Node.js v24.19.0。ログは [evidence/test-results/](2026-12-18-B-254-evidence/test-results/) に保存。

| テスト | コマンド | 結果 | ログ |
|---|---|---|---|
| 新規: network-soak | `powershell -File distribution\scripts\test-network-soak.ps1` | **PASS=8 / FAIL=0 / SKIP=0** (exit 0) | `test-network-soak.log` |
| 新規: fugu-nic-tune | `powershell -File distribution\scripts\test-fugu-nic-tune.ps1` | **PASS=9 / SKIP=0 / FAIL=0** (exit 0) | `test-fugu-nic-tune.log` |
| 既存: 並列調整基盤 | `powershell -File distribution\scripts\test-parallel-coord.ps1` | **PASS=18 / SKIP=0 / FAIL=0** (exit 0) | `test-parallel-coord.log` |
| 既存: progress-report | `node --test distribution\progress-report\test\*.test.mjs` | **tests 34 / pass 34 / fail 0** (exit 0) | `progress-report-node-test.log` |

- 新規テスト内容（要約）:
  - soak: SelfTest、BOM 回帰、127.0.0.1 PASS 出力必須 12 キー、CSV ヘッダ完全一致、report 必須要素、WARN/exit 2（timeout `192.0.2.1`・未解決 `nonexistent.invalid`）、ログ集計統合と生行非混入、不正引数 exit 1、既存出力先拒否。
  - nic-tune: SelfTest 46 checks（純関数のみ・実 Apply 非呼出）、Audit JSON 必須項目・BOM なし・禁止語 6 語・exists/action、Audit 2 回不変（読み取り専用）、画面のみ Audit、負例（モード競合・SnapshotPath 単独/欠落/不存在・不正 AdapterName）、非管理者 `-Apply` ゲート（exit 1・スナップショット未作成）、`-WhatIf` 無変更・無書込、BOM 回帰。

---

## 3. 独立パトロール
- Round 1: 4 体（ember ×3 + savant ×1）→ P0 1 / P1 2（実質 3 件群）検出（soak の型名誤りで解決全滅、nic-tune SelfTest の実 Apply 呼出、Restore 誤適用リスク、テスト不足）。
- 実装係 2 体が全 P0/P1・採用 P2 を修正。
- Round 2: 新規 4 体（ember ×3 + savant ×1）→ **全 4 体 PASS（全 P0=0 / P1=0）**。残存は P2 のみ（[パトロール記録](2026-12-18-B-254-patrol.md) §Round 2 残存 P2 に記録・受容）。
- 詳細: [2026-12-18-B-254-patrol.md](2026-12-18-B-254-patrol.md)。

---

## 4. 変更前 計測・監査（最終スクリプトで取得）

### 4-1. ベースライン soak（2026-12-18T19:11:00.038+09:00・60 秒・1 秒間隔）
証跡: [evidence/soak-baseline/](2026-12-18-B-254-evidence/soak-baseline/)（`summary.json` / `samples.csv` / `report.md`）
- 判定 **PASS / exit 0**、5 ターゲット全解決、警告なし。各 55 送信 / 55 受信 / **ロス 0%**。

| ターゲット | 解決 IP | 平均 ms | 最大 ms | ジッタ ms | スパイク |
|---|---|---:|---:|---:|---:|
| gateway | 10.69.161.65 | 0.018 | 1 | 0.037 | 1 |
| 1.1.1.1 | 1.1.1.1 | 4.145 | 6 | 0.241 | 1 |
| 8.8.8.8 | 8.8.8.8 | 4.127 | 6 | 0.259 | 2 |
| atoms-buy.tun.ply.gg | 69.9.190.16 | 10.236 | 11 | 0.370 | 0 |
| practically-terrier.tun.ply.gg | 209.25.142.16 | 84.564 | 92 | 1.037 | 2 |

### 4-2. NIC 監査（変更前）
証跡: [evidence/nic-audit-before/nic-audit-20261218-191102156.json](2026-12-18-B-254-evidence/nic-audit-before/nic-audit-20261218-191102156.json)
- 対象: `イーサネット 3` / Realtek PCIe GbE Family Controller / MAC `D8-43-AE-C1-F7-A1` / 1 Gbps / Driver `10.53.1001.2021` (2021-10-01)
- `*EEE` = 1（有効） / `EnableGreenEthernet` = 1（有効） / `GigaLite` = 1（有効） / `PowerSavingMode` = 1（有効）→ 4 件すべて `action=apply`。
- 変更予定（`-WhatIf`、非管理者・読み取り専用）: [evidence/nic-apply-whatif.txt](2026-12-18-B-254-evidence/nic-apply-whatif.txt) — 4 件とも `RegistryValue=1 -> 0`、`needsChange=4 / already=0 / skipped=0 / exists=4`。

---

## 5. PC 側 NIC 適用（実施済み・2026-12-18 22:04 UAC 承認）
- 22:04（JST）に UAC プロンプトで承認を得て `fugu-nic-tune.ps1 -Apply -OutputDirectory docs\audits\2026-12-18-B-254-evidence\nic-apply` を昇格実行し、**exit 0 / success=4 / already=0 / failure=0 / skipped=0**。
- 変更結果: `*EEE` / `EnableGreenEthernet` / `GigaLite` / `PowerSavingMode` すべて `RegistryValue=1 -> 0`。
- 証跡:
  - スナップショット: [evidence/nic-apply/nic-apply-20261218-220449519.json](2026-12-18-B-254-evidence/nic-apply/nic-apply-20261218-220449519.json)
  - 昇格実行ログ: [evidence/nic-apply/apply-transcript.txt](2026-12-18-B-254-evidence/nic-apply/apply-transcript.txt) / `apply-exit.txt`（EXIT=0）
  - 変更後監査: [evidence/nic-audit-after/nic-audit-20261218-220502309.json](2026-12-18-B-254-evidence/nic-audit-after/nic-audit-20261218-220502309.json) — **4 項目すべて `RegistryValue=0` / `DisplayValue=無効`**。アダプタは Status=Up / LinkSpeed=1 Gbps / FullDuplex=True を確認。
- 変更後 soak 1 回目（22:05:00 開始・60 秒・[evidence/soak-after/report.md](2026-12-18-B-254-evidence/soak-after/report.md)）: **WARN / exit 2** — `8.8.8.8` のみ 2/54 タイムアウト（loss 3.704%）。gateway / 1.1.1.1 / atoms-buy / practically-terrier は **0%**。
- 変更後 soak 2 回目（22:06:21 開始・60 秒・[evidence/soak-after-2/report.md](2026-12-18-B-254-evidence/soak-after-2/report.md)）: **WARN / exit 2** — `1.1.1.1` のみ 2/54 タイムアウト（loss 3.704%）。gateway / 8.8.8.8 / atoms-buy / practically-terrier は **0%**。
- 解釈（正直な記録）: 2 回とも「その回の外部パブリック DNS 1 宛のみ」単発 2 パケットが欠落し、**gateway・playit ゲーム/メディア経路は両回ともロス 0%**。ローカル有線区間・NIC・playit 経路の恒常障害は観測されていない（外部 ICMP の一時欠落・レート制限等の可能性）。60 秒×2 回の比較だけでは統計的な改善主張はしない。継続監視は `network-soak.ps1` で可能。
- 復元コマンド（要管理者）: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-nic-tune.ps1 -Restore -SnapshotPath docs\audits\2026-12-18-B-254-evidence\nic-apply\nic-apply-20261218-220449519.json`
- NIC ドライバ更新（現行 `10.53.1001.2021`）は未実施。手順は [NETWORK-STABILITY.md](../ops/NETWORK-STABILITY.md) §3。

---

## 6. ゲーム内検証・保護ルール遵守
- ゲーム内検証: **未実施（対象外）**。本バッチはサーバー・Companion・ゲーム内挙動を変更しないため、Minecraft 実機での動作検証・スクリーンショットは取得していない。ゲーム内で動作検証済みとは主張しない。
- 本番保護: `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway / playit / Cloudflare 設定、プレイヤーデータ、`secrets/` は未接触・未変更。
- 更新頻度（tick・マップ 10Hz・HUD・パケットレート）は不変。数値仕様の新規決定なし（要相談項目のみ設計メモ §4 に記載）。
- 秘密情報・生ログ行はスクリプト出力・証跡に含まれない（テストの禁止語検査で確認）。

---

## 7. 未実施・要相談（本バッチ外・設計メモ §4）
1. サーバー JVM / Paper チューニング（例: `-Xmx4G` + G1GC、autosave 分散）— 本番 `start.bat` 等は保護対象・数値確認後に別バッチで。
2. 配信経路分離（`/packs/*`・メディアを Cloudflare Tunnel HTTPS または playit Global へ）— B-221b 設計、本番設定は要明示 OK。
3. NIC ドライバ更新（Realtek 2021 年版 → 最新）— バックアップ・復元ポイント作成後、要 UAC。
4. Companion / Map の送信最適化 — 更新頻度は不変。計測で輻輳が証明された場合のみ圧縮・バッチ化を検討。

---

## 8. 検証来歴（サマリ）
| 日時 (JST) | 内容 | 結果 |
|---|---|---|
| 2026-12-18 18:35 | lane-register / 設計メモ・計画書作成 | 完了 |
| 2026-12-18 18:40〜18:55 | 実装係 2 体並列実装 → 指揮官テスト → Round 1 パトロール 4 体 FAIL（P0/P1 検出） | 是正へ |
| 2026-12-18 18:55〜19:05 | 実装係 2 体が Round 2 修正 → 指揮官テスト PASS | 完了 |
| 2026-12-18 19:05〜19:10 | Round 2 パトロール 4 体 → 全 PASS（P0=0/P1=0、P2 のみ） | PASS |
| 2026-12-18 19:11 | 最終スクリプトで `nic-audit-before`・`soak-baseline` 取得 | PASS |
| 2026-12-18 19:12 | UAC 昇格 `-Apply` 試行 → ユーザーにより取り消し（未適用） | 未実施 |
| 2026-12-18 19:14 | `-WhatIf` 計画証跡保存・テスト一式再実行 | 全 PASS |
| 2026-12-18 22:04 | UAC 承認 → `-Apply` 成功（4 項目 RegistryValue=1→0、exit 0） | PASS |
| 2026-12-18 22:05 | `nic-audit-after`（4 項目 0/無効）・`soak-after` 60 秒（8.8.8.8 のみ 2/54 ロスで WARN） | 監査 PASS / soak WARN |
| 2026-12-18 22:06 | `soak-after-2` 60 秒（1.1.1.1 のみ 2/54 ロスで WARN、gateway・playit は 0%） | WARN（外部 DNS 単発欠落） |
