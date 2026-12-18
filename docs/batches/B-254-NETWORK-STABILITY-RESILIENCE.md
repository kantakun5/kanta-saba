# Batch B-254: ネットワーク安定化 計測ツールキット＆PC側NIC省電力最適化

- **状態**: `CLOSED`（スクリプト・テスト・独立パトロール・ベースライン計測・PC 側 NIC 省電力適用・変更後計測まで完了）
- **作業日**: 2026-12-18
- **対象**: `distribution/scripts/`（新規 PowerShell スクリプト・テスト）, `docs/ops/`, `docs/audits/`, `docs/batches/`
- **ブランチ / worktree**: `feat/b254-network-resilience` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b254-network-resilience`
- **設計メモ**: [2026-12-18-B-254-design.md](../audits/2026-12-18-B-254-design.md)
- **関連**: [B-221 インフラ計画](../ops/INFRASTRUCTURE-MASTER-PLAN.md), [B-098](../batches/B-098-MEDIA-EXTERNAL-SPEED.md)

---

## 1. 背景・ゴール / 非ゴール

### 背景
- プレイヤー（友達）を困らせる要因を先回りで潰したい。更新頻度（tick・マップ 10Hz・HUD・パケットレート）は下げない。
- 実測ではアイドル時の回線は良好（GW 0.3ms / 1.1.1.1 4.75ms / playit Tokyo 10.85ms、NIC エラー 0）だが、以下が潜在リスク:
  - Realtek NIC の省電力 4 機能（EEE / Green Ethernet / Gigabit Lite / Power Saving Mode）が有効、ドライバ 2021 年版。
  - 連続計測・証跡基盤がなく、不安定時の原因（省電力・回線・サーバー tick・トンネル帯域）を切り分けられない。
  - メディア/パック用トンネルが Singapore（84ms・~206KB/s）で、14MB パック転送が上りを長時間占有。
  - 検証スロットの Paper は `-Xmx2G`・GC 無調整。

### ゴール
1. 管理者不要の読み取り専用ネットワーク計測スクリプト `distribution/scripts/network-soak.ps1` と自己テスト `test-network-soak.ps1` を追加する。
2. PC 側 NIC 省電力の監査・無効化・復元スクリプト `distribution/scripts/fugu-nic-tune.ps1` と自己テスト `test-fugu-nic-tune.ps1` を追加する。
3. 運用ガイド `docs/ops/NETWORK-STABILITY.md` を作成する。
4. PC 側 NIC 省電力 4 項目を無効化（事前承認済み・UAC 昇格で実施）し、変更前後の soak 証跡を `docs/audits/2026-12-18-B-254-evidence/` に保存する。
5. 独立パトロール 4 体（`meta/muse-ember-1.1#max` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1）合格、検証レポート `docs/audits/2026-12-18-B-254-verification.md` を作成し、`CLOSED` 化する。
6. 本番設定・ゲートウェイ・トンネル・プレイヤーデータは触らない。音楽/マップ/サーバー設定の改善案は設計メモに記録し、別途ユーザー確認とする。

### 非ゴール
- 更新頻度・tick・マップ 10Hz・HUD 更新頻度・パケットレートの変更。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 Gateway/playit/Cloudflare 設定の変更。
- サーバー JVM / Paper 設定の変更（検証スロット含め本バッチでは行わない。設計メモに案のみ）。
- NIC ドライバの自動更新（手順と推奨をガイド／設計メモに記載、実行は別途）。
- Java モジュール・ゲーム内挙動の変更。

---

## 2. ロックした判断（不変条件）
- 対象スクリプトは **PowerShell 5.1 互換**、外部モジュール依存なし。スクリプト本体は日本語文字列を PS5.1 が正しく読めるよう UTF-8 BOM 付き（既存 `fugu-coord.ps1` 等と同方式）、出力ファイル（JSON/CSV/MD）は UTF-8 BOM なし。
- 秘密情報・生ログ行は出力しない（件数・カテゴリ・時刻のみ）。`secrets/`・本番設定は読まない。
- `network-soak.ps1` は **管理者不要・読み取り専用**（ICMP/DNS のみ）。既定ターゲットは `IPv4ゲートウェイ`, `1.1.1.1`, `8.8.8.8`, `atoms-buy.tun.ply.gg`, `practically-terrier.tun.ply.gg`。
- 終了コード規約: `0` 全ターゲット loss 0 で完了 / `2` 完了したが loss>0 または未解決あり / `1` 引数・実行エラー。
- `fugu-nic-tune.ps1` は既定 `-Audit` 読み取り専用。`-Apply` / `-Restore` は管理者必須（自動昇格しない）。変更前スナップショット JSON を必ず保存し、`-Restore -SnapshotPath` で戻せること。対象キーワードは `*EEE`, `EnableGreenEthernet`, `GigaLite`, `PowerSavingMode`。`-Restore` はスナップショットとアダプタ同一性（Name/MacAddress/InterfaceDescription）を検証し不一致・未知キーワードは変更前に exit 1。`-WhatIf` は変更・書込なし。`-SelfTest` は実 NIC 変更・実適用経路呼び出し・実 NIC 依存を行わない。
- 両スクリプトは `-SelfTest` を持ち、ネットワーク/NIC を変更せずに純関数・出力検証を実行できること。
- 出力先既定は `distribution/artifacts/...`（git 管理外）。証跡として残すものだけ `docs/audits/2026-12-18-B-254-evidence/` にコピーする。
- 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（merge 統合時に main 側で更新）。

---

## 3. 手順 / レーン分割（ファイル非重複）

| レーン | 担当 | 対象ファイル | 内容 |
|---|---|---|---|
| L1 | 実装係 ember-max A | `distribution/scripts/network-soak.ps1`, `distribution/scripts/test-network-soak.ps1` | 計測スクリプト＋自己テスト（設計メモ §3-1） |
| L2 | 実装係 ember-max B | `distribution/scripts/fugu-nic-tune.ps1`, `distribution/scripts/test-fugu-nic-tune.ps1` | NIC 監査/適用/復元＋自己テスト（設計メモ §3-2） |
| L3 | 指揮官 | `docs/batches/B-254-*.md`, `docs/audits/2026-12-18-B-254-*.md`, `docs/audits/2026-12-18-B-254-evidence/**`, `docs/ops/NETWORK-STABILITY.md` | 計画・設計・運用ガイド・PC実機適用・証跡・検証レポート |

実装フロー:
1. 設計メモ・計画書作成（本ファイル）→ パス提出。
2. L1/L2 を並列実装委譲。
3. 実装完了後、指揮官がスクリプト構文/自己テスト/既存テスト実行 → 問題を実装係へ差し戻し。
4. 独立パトロール 4 体並列（観点分割）→ 指摘是正 → 再パトロール。
5. PC 側適用（UAC 昇格）＋変更前後 soak 証跡取得。
6. 最終検証・`docs/audits/2026-12-18-B-254-verification.md`・計画書 `CLOSED` 化 → main へ順次マージ（merge リース・check-main-clean）。

---

## 4. 完了条件
- [x] `network-soak.ps1` / `test-network-soak.ps1` 追加、`-SelfTest` とテスト実行 PASS（PowerShell 5.1、PASS=8/FAIL=0/SKIP=0）。
- [x] `fugu-nic-tune.ps1` / `test-fugu-nic-tune.ps1` 追加、`-SelfTest`（46 checks）とテスト実行 PASS（PS5.1、PASS=9/SKIP=0/FAIL=0）、`-Audit` 2 回不変で読み取り専用を確認。
- [x] 関連既存テスト（`test-parallel-coord.ps1` PASS=18/FAIL=0、`progress-report` Node テスト 34/34 PASS）を実行し結果を [検証レポート](../audits/2026-12-18-B-254-verification.md) と [evidence/test-results](../audits/2026-12-18-B-254-evidence/test-results/) に記録。Java モジュール未変更のため Gradle ビルド/テストは対象外である旨を明記。
- [x] `docs/ops/NETWORK-STABILITY.md` 作成。
- [x] PC 側: 変更前 audit / soak 済み。UAC 承認のうえ 2026-12-18 22:04 に `-Apply`（省電力 4 項目無効化・success=4/failure=0・`RegistryValue=1→0`）、変更後 audit（4 項目すべて `RegistryValue=0` / 無効、リンク Up/1Gbps）、変更後 soak 2 回（`soak-after`: 8.8.8.8 のみ 2/54 ロスで WARN、`soak-after-2`: 1.1.1.1 のみ 2/54 ロスで WARN、gateway・playit 2 経路は両回 0%）を取得。証跡: [evidence/](../audits/2026-12-18-B-254-evidence/)。ドライバ更新は未実施（手順記載・別途）。
- [x] 独立パトロール Round 1（FAIL・P0/P1 是正）→ Round 2 4 体（ember×3 + savant×1）全 `P0=0/P1=0` PASS、結果を [パトロール記録](../audits/2026-12-18-B-254-patrol.md) に記録（残存 P2 は受容・記録）。
- [x] `docs/audits/2026-12-18-B-254-verification.md` 作成（日時・コマンド・結果・ゲーム内検証は「対象外・未実施（未検証）」と明記）。
- [x] 本番保護パス・プレイヤーデータ・秘密情報への変更ゼロを確認（新規ファイル追加のみ）。
- [x] 計画書を `CLOSED` 化。

## 6. 結果サマリ（2026-12-18）
- 追加ファイル: `distribution/scripts/network-soak.ps1` / `test-network-soak.ps1` / `fugu-nic-tune.ps1` / `test-fugu-nic-tune.ps1`、`docs/ops/NETWORK-STABILITY.md`、`docs/audits/2026-12-18-B-254-design.md` / `-patrol.md` / `-verification.md`、`docs/audits/2026-12-18-B-254-evidence/**`。
- 検証: 新規テスト PASS（soak 8/8、nic-tune 9/9）、既存 distribution テスト PASS（並列調整 18/18、progress-report 34/34）、Round 2 独立パトロール 4/4 PASS（全 P0=0/P1=0）。
- ベースライン soak（60 秒）: PASS、5 ターゲット全解決・ロス 0%（gateway 0.018ms / 1.1.1.1 4.145ms / 8.8.8.8 4.127ms / atoms-buy 10.236ms / practically-terrier 84.564ms 平均）。
- PC 側 NIC 省電力 4 項目（`*EEE`, `EnableGreenEthernet`, `GigaLite`, `PowerSavingMode`）は変更前すべて有効（1）→ 2026-12-18 22:04 に UAC 承認のうえ `-Apply` 成功（全 4 項目 `RegistryValue=0` / 無効、変更後監査 JSON・スナップショット保存済み、リンク Up / 1 Gbps）。変更後 soak 2 回は各回とも外部パブリック DNS 1 宛のみ 2/54 欠落の WARN（gateway・playit 2 経路は両回 0%）。復元は `-Restore -SnapshotPath ...nic-apply-20261218-220449519.json`。
- 本番・プレイヤーデータ・secrets・playit/Cloudflare 設定は未接触。更新頻度は不変。サーバー JVM/Paper チューニング・配信経路分離・ドライバ更新は設計メモ §4 の要相談項目として分離。

---

## 5. 実装チャットへの依頼文

### L1 実装係向け
- 読むもの: 本計画書、`docs/audits/2026-12-18-B-254-design.md` の §3-1、既存 `distribution/scripts/test-parallel-coord.ps1`（書式参考）。
- 作るもの: `distribution/scripts/network-soak.ps1` と `distribution/scripts/test-network-soak.ps1` のみ。他のファイルは編集しない。
- 要件: 設計メモ §3-1 のパラメータ・出力・終了コード・PowerShell 5.1 互換・秘密/生ログ非出力・`-SelfTest`。自己検証は構文確認と自分のテスト実行まで（独立パトロールは別担当）。完了時は変更ファイル・テスト結果・未解決点を簡潔に報告。

### L2 実装係向け
- 読むもの: 本計画書、`docs/audits/2026-12-18-B-254-design.md` の §3-2、既存 `distribution/scripts/fugu-coord.ps1`（引数・エラー処理の参考）。
- 作るもの: `distribution/scripts/fugu-nic-tune.ps1` と `distribution/scripts/test-fugu-nic-tune.ps1` のみ。他のファイルは編集しない。実際の NIC 設定は変更しない（`-Audit`/`-SelfTest` のみ実行）。
- 要件: 設計メモ §3-2 のパラメータ・`-Audit` 既定・`-Apply`/`-Restore` 管理者必須・スナップショット JSON 保存/復元・PowerShell 5.1 互換・`-SelfTest`。完了時は変更ファイル・テスト結果・未解決点を簡潔に報告。

### パトロール向け（実装後）
- 対象は B-254 の変更ファイルと設計メモ §3 のみ（リポジトリ全体は見ない）。Read-Only・自己検証禁止。
- 観点分割:
  1. `network-soak.ps1` の機能・既定値・統計計算・終了コード・PS5.1 互換・秘密非出力。
  2. `fugu-nic-tune.ps1` の安全性（既定読み取り専用・管理者チェック・スナップショット/復元・対象キーワード）と PS5.1 互換。
  3. テストスクリプト 2 本の網羅性・出力ファイル検証・ドキュメント（計画書/設計メモ/運用手順）との整合。
  4. 異種モデル（savant）による敵対的レビュー: 例外・エッジケース（DNS 失敗・タイムアウト・0 サンプル・アダプタ未検出・多重実行・部分失敗）と本番/秘密への非接触。
