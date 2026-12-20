# Batch B-243c-e4: 追加外部 Paper 26.2 プラグイン 分割4 — 特例高リスク2件（No Build Limit / AdvancedReplay＋ProtocolLib）完全コピー隔離検証＆採用判定

- **状態**: `計画`（ユーザー明示選択により2件とも隔離検証対象・**本番/slot-2本体/実β本体への直接投入は判定承認まで厳禁**）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
- **対象 split ID**: **`B-243c-e4`**（分割4の特例高リスク2件＋必須依存1件）
- **担当モジュール**: `distribution`（ピン検証（`-VerifyOnly`・マニフェスト編集禁止）・一時コピー隔離検証・証跡保存）／`docs`（監査記録・採用判定レポート・計画 CLOSED 化）
- **保護境界**: 本番（`26.2 - コピー`）・`slot-1`・`slot-2` 本体・実β本体・`pins.json`・`artifacts.lock.json`・`stage-prod-26.2.ps1`・既存 `b243c-external-plugins.json`・秘密情報（`secrets/`・`*.secret`・API キー・webhook URL・`ai-worker/`）・人 OP 名5名は未接触・非出力。ボットは `fugubot1`〜`fugubot3` のみ（人間OP名5名不使用）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない（作業枝非編集）。

## 1. 対象アーティファクト（Modrinth 2件 ＋ Jenkins CI 必須依存1件）

| # | pluginName | proj / 来源 | verId / Build | バージョン | ファイル | サイズ | sha512 先頭 | 概要 |
|---:|---|---|---|---|---|---:|---|---|
| 1 | No Build Limit | proj `MGG6LgeB` | verId `coTLAYgE` | `v3.1.3+plugin` | `no-build-limit-v3.1.3-paper.jar` | `145,223 B` | `bacc18a9a4a5db41` | 建築上限 Y=320→Y=2032 開放（※ワールドチャンクデータ不可逆変更） |
| 2 | AdvancedReplay | proj `QgPMZJP2` | verId `gzdb23Dz` | `1.8.20` | `Replay.jar` | `459,483 B` | `af4ad551ba33aea4` | サーバー側行動録画・視点切替リプレイ再生 |
| 3 | ProtocolLib *(runtimeSupportArtifact)* | Jenkins `https://ci.dmulloy2.net/job/ProtocolLib/779/` | Build `#779` | — | `ProtocolLib.jar` | `B-243c-e0` でピン固定済み | `B-243c-e0` でピン固定済み | `AdvancedReplay` 必須依存 |

- **ProtocolLib ピン規則**: `ProtocolLib.jar`（Jenkins Build `#779`）の初回取得と `b243c-extra-plugins.json` への `size` / `sha256` / `sha512` ピン固定は共通基盤 `B-243c-e0` で完了済みとする。`B-243c-e4` ではマニフェストを編集せず `-VerifyOnly` によるハッシュ検証（不一致時 fail-closed）のみを行う（`AdvancedReplay` 必須依存）。

## 2. ゴール / 非ゴール

- **ゴール**:
  1. 完全コピー隔離環境（下記 §3）でのみ Trial A / B / C を各2回連続実測し、証跡を保存する。
  2. 実測数値付き採用判定レポート（`docs/audits/...`）を作成し、ユーザーへ (a) メインワールド込みでβ配備、(b) 専用建築ワールド/イベント時のみ有効化、(c) 見送り の最終決定を仰ぐ。
- **非ゴール**: 判定承認前の本番・`slot-2` 本体・実β本体への直接投入、ユーザー承認前の実 `Desktop\26.2 beta` への自動マージ配備、本番配備、`stage-prod-26.2.ps1` や既存 `b243c-external-plugins.json` の編集、ユーザー実機目視の代替主張。

## 3. 絶対隔離ルール（最重要）

- `No Build Limit` はチャンクセクション構造を Y=2032 へ拡張するため、一度でもワールドを読み書きすると後からプラグインを外した際に Y>320 建築消失やチャンク読込異常を起こし得る。
- したがって **`slot-2` 本体（`%LOCALAPPDATA%\fugu-verify\slot-2`）および実 `Desktop\26.2 beta` 本体では絶対に起動しない**。一時隔離サーバーの構築元は「`stage-beta-26.2.ps1 -Target <tempDir>` で `%LOCALAPPDATA%\Temp\opencode\b243c-e4-trial-<guid>\` に新規ステージしたクリーン環境（または `slot-2` の `verify-server` リースを正式取得した状態での `slot-2` スナップショット）」に厳格に限定する。本番 `C:\Users\12100f\Desktop\26.2 - コピー`（本番 `playerdata`/`bags.yml`/DB 複製禁止）・`slot-1`（`Desktop\26.2`）・リース未取得の稼働中 `slot-2` からのコピーは絶対禁止とし、空きローカルポート（`127.0.0.1` 限定）で隔離実行・検証終了後に一時ワールドを破棄すること。

## 4. 隔離実測ベンチマーク項目（Trial A / Trial B / Trial A+B 同時）

### 4.1 Trial A（`No Build Limit` 単独＋Fugu 全ベースライン）

1. Y=320 超（例: Y=500 / Y=1000 / Y=2031）へのブロック設置・破壊・チャンクアンロード・再起動後の永続保持確認。
2. 通常 Y=320 環境 vs Y=2032 環境でのチャンク読込あたり JVM ヒープ RAM 増分（MB）・MSPT 比較。
3. `Chunky` チャンク生成、`FuguMap` タイル生成/高さレンダリング、`WorldEdit` / `WorldGuard` 保護高度判定との異常・例外有無。
4. プラグイン除去後の既存チャンク起動挙動（ロールバック影響の事実確認）。

### 4.2 Trial B（`AdvancedReplay` ＋ `ProtocolLib #779` ＋ `PacketEvents 2.15.1` ＋ `InteractiveChat` ＋ Fugu 全ベースライン）

1. Paper `26.2-87` 上での `ProtocolLib #779` 起動エラー・NMS リフレクション警告有無。
2. `PacketEvents 2.15.1`・`InteractiveChat`・`FuguDiscordHub`・`FuguCompanion` カスタムペイロード並存下での 2-Bot 参加・チャット・移動・インベントリ操作のパケット競合ゼロ確認。
3. `/replay start` → 2-Bot 行動録画 → `/replay stop` 保存 → リプレイデータ生成確認、および録画中の MSPT / CPU / ディスク容量増分（KB/分）実測。

### 4.3 Trial C（A＋B 同時稼働 2回連続 2-Bot スモーク）

- 両方同時投入での 2回連続起動・エラーゼロ確認。

## Gate 0: 着手時ユーザー確認項目

- 2段ゲートとする: 着手時に下記 G0-1 / G0-2 を確認したうえで隔離実測を行い、実測後に `Gate 1` で最終採否を決定する（Gate 0 では採否を確定しない）。
- **(G0-1) `ProtocolLib` Jenkins Build `#779` の隔離検証使用確認**: 隔離検証でのみ使用することの確認を着手時に取る（本番・β本体への直接投入はしない）。
- **(G0-2) `No Build Limit` 評価想定**: メインワールド候補 vs 専用建築ワールド候補のどちらを想定して RAM/地図許容ラインを見るかを着手時に確認し、その想定で実測する。

## 5. Gate 1（実測後のユーザー最終採用判定ゲート）

- 本バッチのゴールは「隔離実測データの取得・監査記録化」と、その結果（RAM増分・地図影響・ProtocolLib警告有無・録画負荷）をユーザーへ提示して **(a) メインワールド込みでβ配備、(b) 専用建築ワールド/イベント時のみ有効化、(c) 見送り** を最終決定してもらうことまでとする（ユーザー承認前に実 `Desktop\26.2 beta` へ自動マージ配備しない）。

## 6. 手順

1. 専用 worktree 隔離＋レーン登録を行い、本計画書を `IN PROGRESS` へ更新する。
2. マニフェストを編集せず、`b243c-extra-plugins.json` のピン検証（`-VerifyOnly`、不一致時 fail-closed）のみを行う。`ProtocolLib.jar`（Jenkins Build `#779`）の初回取得と `size` / `sha256` / `sha512` ピン固定は共通基盤 `B-243c-e0` で完了済みであり、Modrinth 2件も同マニフェストのピンで検証する。
3. 一時隔離サーバーの構築元を「`stage-beta-26.2.ps1 -Target <tempDir>` で `%LOCALAPPDATA%\Temp\opencode\b243c-e4-trial-<guid>\` に新規ステージしたクリーン環境（または `slot-2` の `verify-server` リースを正式取得した状態での `slot-2` スナップショット）」に限定し、本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`slot-1`・リース未取得の稼働中 `slot-2` からはコピーせず、空きローカルポート（`127.0.0.1` 限定）で Trial A / B / C を各2回連続実測する（実装係は検証を自己実施しない。実測は予約キュー/隔離手順に従う）。
4. 既存スロット（`slot-2` 本体等）無変更確認（SHA-256 等）および一時ワールド破棄を行う。
5. 独立パトロール4体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1、Read-Only・自己検証禁止）で `P0=0/P1=0` 合格。
6. 実測数値付き採用判定レポート（`docs/audits/...`）を作成し、Gate 1 のユーザー最終決定を仰ぐ。`CLOSED PASS` 化 → `main` 統合 → リース解放・レーン完了・worktree 片付け。

## 7. 完了条件

- [ ] Gate 0（G0-1 / G0-2）の着手時確認を記録済みである
- [ ] 共通基盤 `B-243c-e0` 完了済みピン（`ProtocolLib.jar` Jenkins Build `#779` の `size` / `sha256` / `sha512` を含む）に対する `-VerifyOnly` ハッシュ検証 PASS（マニフェスト未編集・不一致時 fail-closed）
- [ ] 一時コピー隔離環境（構築元を新規ステージしたクリーン環境またはリース取得済み `slot-2` スナップショットに限定）での Trial A / B / C 各2回連続実測証跡が保存されている
- [ ] 既存スロット無変更確認が済み、一時ワールドが破棄されている
- [ ] 独立パトロール4体 `P0=0/P1=0` 合格である
- [ ] 実測数値付き採用判定レポート（`docs/audits/...`）が作成され、Gate 1 のユーザー提示まで完了している
- [ ] 計画 `CLOSED PASS`・`main` 統合・片付けが完了している
- **未検証明記**: 各プラグインの実クライアント画面上の見た目・手触り最終確認（ユーザー担当）、判定承認後の本番/β配備
