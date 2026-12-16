# B-245 v4 再提出マニフェスト｜SHA-256 証明・V3-RECHECK 全指摘対照台帳・独立承認履歴

- **作成日**: 2026-12-13
- **申請対象**: **`B-245a-sandbox`（単体・隔離基盤）のみ**（旧正本 v2.1 の `Lane 1A〜1C` は廃止。実資金・国庫・未承認の有料切替・ワンド実描画/実施工・実修理・既存提供者/ワールド/イベント/実通信への接続・`ServicesManager` 実登録・検証/本番サーバー投入はすべて本申請の対象外・OFF 固定）
- **承認状態**: **`設計審査待ち・未承認・未着手`**（最終監査官の設計承認およびユーザーの着工許可がそれぞれ記録されるまで一切の実装・ビルド・環境操作を行わない）
- **証跡分離注記**: 本マニフェストの SHA-256 表は **提出ファイルの同一性のみ** を確認するものであり、設計合格・実装許可・単体試験 PASS・安全性の合格を示さない。単体試験・既存 Gradle は未実行。旧 v3 原マニフェスト（`2026-12-13-B-245-v3-resubmit-manifest.md`、SHA-256 `04BBFC54E3B3FD277264611E4B65CD788B00C33D6E44F11F656331200E34B753`）の本文・ハッシュ・承認欄は未改変のまま保持し、本 v4 へ転用しない。
- **識別組（タイトル・機能名・レーン・作業木・基線で識別し、番号単体で混同しない）**:
  - **タイトル / 機能名**: `Fugu Life Reborn (FuguLife)`（※別作業木の `wt-b243-legacy-plugins/docs/audits/2026-12-13-B-243-master-ingredient-decisions.md:3,47–48,68` に記載の別企画［旧仮番 `B-245` → `TBD-AuctionPet` へ改番済］とは無関係）
  - **レーン ID**: `ses-b245-life-jobs-revival`
  - **ブランチ / Worktree**: `feat/b245-life-jobs-revival` / `wt-b245-life-jobs-revival`
  - **基線コミット**: `b3bcc609bc5600c4c7fc639994f57c2161667573`（`main` / 作業枝 **`HEAD` 一致**、`B-242d` 統合後、`settings.gradle.kts:21–72` 現行 50 モジュール → 新設 2 モジュール追加想定で 52。提出資料ファイルは未追跡［SHA-256 固定］）

---

## 1. 提出ファイル＆実測 SHA-256 ハッシュ（`Get-FileHash -Algorithm SHA256`）

| 役割 | パス（worktree 相対 / 参照元） | SHA-256（実測） |
|---|---|---|
| **正本計画書 v4（審査主対象）** | `docs/batches/B-245-FUGU-LIFE-REBORN.md` | `E6D5CF9B3D8A1E5A696953A410C6F187FC976876DCC546C962B650E04F641613` |
| **背景設計書（v4 同期・非正本）** | `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md` | `936AEE8435656B1DBA08FF80D2783EC871FFADC37C3F669AA5605AF2A5A30707` |
| **経緯参考（旧 v2.1 事前ログ・失効済・非承認根拠）** | `docs/audits/2026-12-13-B-245-plan-preaudit.md` | `A5DDEF121CB7401F8F60BFDC11659EA64EB4E51E93436E27BEACC7B78080AF06` |
| **経緯参考（旧 v3 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v3-resubmit-manifest.md` | `04BBFC54E3B3FD277264611E4B65CD788B00C33D6E44F11F656331200E34B753` |
| **参照元・最終監査官 V3-RECHECK（正本）** | `C:/Users/12100f/Desktop/監査/B-245-FUGU-LIFE-REBORN-V3-RECHECK.md` | `44CDAAE5EAACF5EF5753C7A705EBF77F8A4D696F742A6FFF6028649B750E2C7B` |
| **参照元・最終監査官 V3-RECHECK（マニフェスト）** | `C:/Users/12100f/Desktop/監査/2026-12-13-B-245-v3-resubmit-manifest-V3-RECHECK.md` | `172228C69415E7B2C2BE35A4AF886EF587985C7816812A1D2D89F00BEE7D8A96` |

> ※本 v4 マニフェスト自身の SHA-256 は自己参照欄を設けず、提出メッセージにて独立記録する。

---

## 2. 監査指摘対照台帳（非合算規約：下記 3 表の件数を足し合わせない）

> **件数集計の非合算規約**: ① V3-RECHECK 新規指摘 8 群（sandbox P1 6 件［S1〜S6］＋P2 2 件）、② A3 追加 6 行、③ 旧台帳 17 件（うち 16 件は後続解禁条件あり、P2-01 は S6 解消により sandbox 完結予定）は相互に別軸の管理表であり、これらを合算しない。

### 2.1 V3-RECHECK 指摘 8 群（sandbox P1 6 件［S1〜S6］＋P2 2 件）の v4 反映対照

| ID | 種別 | 課題 | 正本 v4 反映箇所 | 反映・解消要約 |
|---|---|---|---|---|
| **S1** | sandbox P1 | 回帰試験と出力の隔離 | §4.2「S1 隔離テスト実行集合＆出力隔離契約」, §5.1, §6.3 | 作業木＋実行 ID 別 `FUGU_BUILD_ROOT` 明示固定（共有フォールバック禁止）・SQLite `@TempDir` 限定・前後 `git status` 照合。`:fugu-core-plugin:test` 無条件一括実行を禁止し、外部参照/証跡書込/実通信の **除外 3 クラス固定**（`PhaseAClaimOrchestrationEvidenceTest` / `PlayerdataPathsTest` / `UnifiedResourcePackHostTest`）と差分なし CLI `--tests` 許可 **27/30 クラス全 FQCN 明示列挙**（「Core 全件 PASS」呼称禁止・異常時はコンパイル＋JAR のみで回帰後続票送り）。`:fugu-enchant-bridge` は互換コンパイルのみ。 |
| **S2** | sandbox P1 | 模擬送信と不明状態の区別 | §3.1, §3.2.4, §6.1(3), §6.2, §6.3 | 送信前の永続 CAS（`PENDING_SEND → IN_FLIGHT` で試行 ID・キー・額一式・世代一式・指紋先書き）。中断時は `queryByBusinessId` 読取照会のみ。**確定（`CONFIRMED`）／未確定（`UNKNOWN_PENDING`）／証明不可能（`UNPROVABLE_QUARANTINED`）** を 3 分離し、未確定の解除・再受理は遅延確定不在証明（`PROVEN_ABSENT_NO_DELAYED_COMMIT`）付き同一 `business_id` のみ。`CoreLocalState.MAINTENANCE` を `FuguErrorCode`（20 種）と独立分離試験。手取 0 確定にも必須の非空 **`businessConfirmId`** を付与。 |
| **S3** | sandbox P1 | 日付帰属・旧日予約・締切前後 | §3.1, §3.2.1, §3.2.3, §6.1(4) | 作業・依頼枠・完走ボーナス・無料/有料切替・マイルストーンの全 5 種別で日付・税版固定時点（単一ライタ永続コミット時刻 `accepted_at`）を明記。「締切前確定受理（`accepted_at < 02:00` かつ WAL コミット済）」と「単なる届きかけ（未受理）」を分離。02:00 跨ぎ **4 経路（締切後新規受理／新規課金 0／読取専用照会／旧日確定受理済み分の旧日予約・旧税版での履行）** を表で厳格区別。 |
| **S4** | sandbox P1 | 横断の親 ID と重複排除 | §3.4(1), §3.9(3), §6.4 | `LifeSkillService` に `enum RewardBranch`・`LifeActivityEvent(..., parentOperationId, requestedBranches, ..., evidenceDigest)`・`ActivityRecordStatus` を明示型定義。ローカル `(source_id, operation_id)` に加え横断 **`(parent_operation_id, reward_branch)`** 主キーで異発行元二重反映を封鎖（`DUPLICATE_CROSS_SOURCE`）、内容矛盾は `QUARANTINED_CONFLICT`、親 ID/完了不明は別送信元振替せず `UNKNOWN_QUARANTINED` へ隔離。 |
| **S5** | sandbox P1 | 4 チャネル凍結条件・同意・合成拒否 | §3.1, §3.6.1–3.6.4, §6.4 | `FLF1/FLK1/FLH1/FLV1` の Big-Endian 基本型・順序・符号・値域・実バイト・フレーム上限（`65,536/8,192/4,096/16,384 B`）・終端余剰 0B・**54B Golden 正常バイト列＆拒否 11 種** を凍結。`FREE_SWITCH` は `hasQuote=0x00` 必須（有料見積不要求）。現行 `PartyService` に版があるとは仮定せず `membershipSnapshotHash`＋`consentId`＋`consentGen`＋期限・撤回・再提示（`consentGen+1`）を規定。必須戦闘提供者欠落/実戦闘＋保護提供者欠落の合成フェイルクローズ拒否表を固定（実配線は後続票）。 |
| **S6** | sandbox P1 | 模擬算定の再現性 | §3.1, §3.2.1–3.2.3, §3.3, §6.1(1)(2)(5) | ①数量×単価・XP はイベント開始時スナップショット `(lv_start, mainBps)` 一括算定→複数レベル跨ぎ余剰繰越（Lv100 打ち止め）、②範囲単価は `ActionPricingTable` 完全一致引き（未合意値は仮決めせずテスト側固定 fixture のみ評価）、③依頼抽選候補の `(tier, job, templateId)` 安定昇順＋純 SHA-256 カウンタ剰余選択＋固定 fixture 評価、④鍛造中間レベル補間 `floor(maxBps * (lv - 1) / 99)`（Lv1/50/100 検算値固定）。確定値（`340,915 XP`, `787/788 minor`, `10,000 C` 税引前, `500 XP` 宛先固定）は全維持。 |
| **P2-1** | sandbox P2 | 版・出所・承認の証跡 | 冒頭, §4.1, §6.0, 本マニフェスト冒頭・§1・§3・§4 | 別企画参照を `wt-b243-legacy-plugins/docs/audits/2026-12-13-B-243-master-ingredient-decisions.md:3,47–48,68`（`TBD-AuctionPet`）へ訂正、ゴースト表記を「`sandbox はゴースト枠の純計算のみ。実描画・実施工は OFF`」へ統一、`HEAD` 一致＋未追跡提出資料の区別を明記、原 v3 マニフェスト未改変保持＆本 v4 マニフェストで新ハッシュ・独立承認履歴欄を新設。 |
| **P2-2** | sandbox P2 | 成果物の静的検証 | §3.8(3), §5.1, §6.3 | 論理略称と実 `archiveFile` パスを区別し、`tasks.jar doLast` 単独依存を廃止。独立タスク `:fugu-life:verifyLifeArtifacts`（`outputs.upToDateWhen { false }`）が双方の実 `archiveFile` を通常実行＋キャッシュ復元（UP-TO-DATE 再実行）の 2 回検査し、実パス・SHA-256・総エントリ数・一致エントリ一覧/個数・禁止プレフィックス `0` 件をレポート出力＆証跡化。 |

### 2.2 A3 追加 6 行の v4 完遂確認

| # | A3 論点 | 正本 v4 反映箇所 | 扱い（sandbox / 後続） |
|---|---|---|---|
| A3-1 | `B-245a-sandbox` 分離・段階審査順・S1 隔離回帰セット・`B-243A` 調整 | 冒頭, §0.1, §4.1–4.2, §5.1, §6.0 | sandbox 範囲・許可/禁止ファイル・S1 27/30 隔離セット完全固定 |
| A3-2 | 02:00 跨ぎ期限判定・旧日完走条件付予約・S2 送信 CAS・S3 4 経路 | §3.1, §3.2.1, §3.2.3, §3.2.4, §6.1(4), §6.2 | S2/S3 を sandbox 単体完全固定、有料切替は別審査まで OFF |
| A3-3 | `CoreLocalState.ACTIVE`/`MAINTENANCE` 独立・手取 0 `businessConfirmId`・世代非依存ブースト・税日固定 | §3.2.4, §3.4(3), §6.1(3), §6.2, §6.3 | S2 照合・3 状態分離を sandbox 完全固定、実支給/ブーストは別審査まで OFF |
| A3-4 | ワンド/鍛造/修理/釣りの実作用 OFF＋S4 親 ID/枝型・S5 4 チャネル＆同意・S6 算定再現性 | §3.3, §3.4(1), §3.5, §3.6, §3.7, §6.4 | S4〜S6 を sandbox 完全固定、実作用・実描画・実施工・実修理は全件 OFF |
| A3-5 | 委託エスクローの明細受領・分割履行・`holdOperationId` 終端・**未定義加工の開始禁止** | §3.11, §4.6, §5.3 | Wave 4 独立審査まで完全 OFF（未定義加工の開始停止＆第三者照合条件を復元済） |
| A3-6 | 検証専用構成固定・親利用権一本化・未復旧永続印・復元予行・症例/証跡突合 | §4.5, §4.6, §5.2–5.3, §6.5 | sandbox 対象外（サーバー投入なし）、初回投入前に別票審査 |

### 2.3 旧台帳 17 件（P0 3 件・P1 11 件・P2 3 件）の対応・保留状況

| ID | 概要 | 正本 v4 該当箇所 | sandbox 内の検証 | 残課題・解禁条件 | 担当 |
|---|---|---|---|---|---|
| **P0-01** | 日次所得・通貨・国庫予定の単一取引原子確定 | §0.2, §3.2.4, §6.2 | 模擬台帳・`IN_FLIGHT` CAS・3 状態分離単体テスト | 別承認の Core 拡張で単一取引＋業務 ID 読取照会を実証（未達時: 実支給 OFF） | Core 拡張別審査 |
| **P0-02** | 建築ワンドの純粋保護照会・副作用抑止・保存則 | §0.2, §3.5, §6.4 | 座標・ゴースト枠純計算・安全建材・拒否差分 0 単体テスト | 純粋保護照会 SPI・既存リスナー抑止・保存則証明（未達時: **sandbox はゴースト枠の純計算のみ。実描画・実施工・実修理は OFF**） | 保護 SPI 別審査 |
| **P0-03** | Wave 4 安全委託工房の物品永続受領・決済分離 | §0.2, §3.11, §4.6 | 対象外（C2S `0x80..0xFF` 未知操作拒否） | 未定義加工開始禁止・永続受領/分割残数・各資金脚・症例 ID/復元ハッシュ第三者照合（未達時: 委託 OFF） | Wave 4 独立審査 |
| **P1-01** | メイン切替（無料原子更新＋条件付 SINK 有料切替） | §3.1, §3.6, §6.2 | 無料切替（見積不要求）・保留テーブル・`FuguErrorCode`/`CoreLocalState` 単体テスト | 条件付 SINK 別承認まで有料切替 OFF | Core 拡張別審査 |
| **P1-02** | `FuguJobsBridge` `Jobs` softdepend 化・旧支給分離 | §3.7 | 既存ファイル未変更証明 | Wave 2 で共存/不在/切戻し実測 | Wave 2 |
| **P1-03** | `BulkMiningGuard` 全入口共通親上限・一致解放 | §3.4(2), §4.3, §6.4 | `create(Clock)` 親上限・トークン一致解放単体テスト | Wave 2 で全入口同一実 JVM 統一まで一括実作用 OFF | Wave 2 |
| **P1-04** | `CombatModeQuerySpi` 全登録 OR・提供者欠落合成拒否 | §3.4(4), §3.6.4, §6.4 | 複数プロバイダ OR・欠落/実戦闘/保護欠落合成拒否単体テスト | Wave 2 で Combat/RPG/Raid 実提供者＋許可世界 UUID 実証 | Wave 2 |
| **P1-05** | 鍛造表示純粋読取＋整数補間＋永続試行 ID 相関 | §3.3, §6.1(5), §6.4 | 整数補間テーブル・上限クランプ・無登録証明単体テスト | Wave 2 で永続試行契約合意＆OK 再生差異解消まで既存 `NOOP` 維持 | Wave 2 |
| **P1-06** | 活動 ID＋横断 `(parentOperationId, rewardBranch)` 重複排除 | §3.4(1), §6.4 | 異 `sourceId` 横断重複排除・相違/不明隔離単体テスト | Wave 2 で Fishing/Cooking/作物実経路と親 ID 相関実証 | Wave 2 |
| **P1-07** | `TreasuryBoostSpi` `(basePayoutId, playerId)` 世代非依存 | §3.4(3) | SPI 型・世代跨ぎ非再予約モデル単体テスト | Wave 2 で `TreasuryService`/`TreasuryStateStore` 改修＆最終枠検証 | Wave 2 |
| **P1-08** | `LifePlacedBlockTracker` 満杯時由来不明・かまど/醸造ロット | §3.10 | 高価値/一般バケット満杯 `ORIGIN_UNKNOWN`・ロットモデル単体テスト | Wave 2 で Chunk PDC・炉/醸造イベント実接続 | Wave 2 |
| **P1-09** | `LifeDatabase` PRAGMA・初踏破一括確定・非同期終了 | §3.9, §6.2 | 使い捨て `@TempDir` SQLite で PRAGMA・再入検知・初踏破一括確定・終了順テスト | Wave 2 で実サーバー共存・起動時照合実証 | sandbox → Wave 2 |
| **P1-10** | Companion 4 チャネル凍結コーデック・同意世代規約 | §3.6, §6.4 | 54B Golden 正常＆拒否 11 種・同意撤回/再提示・`PartyService` 非版依存単体テスト | Wave 3 で Fabric 画面/HUD/実通信/実描画を別票実証 | sandbox → Wave 3 |
| **P1-11** | 検証環境排他・専用構成・親利用権・未復旧印 | §4.5, §5.2, §6.5 | 本票対象外（サーバー投入なし・共有スロット代替禁止） | 初回サーバー投入前に専用票で別承認 | Wave 2 投入前別票 |
| **P2-01** | XP・減衰・数量×単価・レベル跨ぎ・抽選順序・鍛造補間 | §3.1–3.3, §6.1 | `fugu-life-core` 単体テストで全確定式＋固定 fixture 網羅検証（S6 解消により sandbox 完結予定） | 製品未合意の範囲単価/依頼実値は Wave 2 前合意 | sandbox |
| **P2-02** | Wave 3 HUD 設定移行・キー/戻る所有者固定・同時発火禁止 | §3.7, §4.4, §5.3 | Wave 3 着手前条件として固定 | B-235/236/237/240/241 所有契約統合後に別票確認 | Wave 3 |
| **P2-03** | 基線・別企画参照訂正・地図共有分離・調理器具除外 | 冒頭, §3.7, §4.1 | 本 v4・背景設計書同期・本マニフェストで反映済み | 着工直前/統合前の基線・稼働レーン再計数、Wave 2 実接続検証 | sandbox → Wave 2 |

---

## 3. 作業木・稼働レーン提出前スナップショット（2026-12-13 18:34 JST 確認）

> ※本節の稼働レーン・所有者記録は **提出前スナップショット** であり、着工直前および `main` 統合直前に必ず `git rev-parse main HEAD`・`git status --short`・`fugu-coord.ps1 status` を再確認する。

- `main` / `feat/b245-life-jobs-revival` `HEAD`: **`b3bcc609bc5600c4c7fc639994f57c2161667573` 一致**（`B-242d` 統合後、現行 50 モジュール）。
- 作業木状態: 既存追跡ファイル変更 **`0` 件**。提出資料 5 ファイル（`B-245-FUGU-LIFE-REBORN.md`, `B-245-LIFE-JOBS-REVIVAL-DESIGN.md`, `2026-12-13-B-245-plan-preaudit.md`, `2026-12-13-B-245-v3-resubmit-manifest.md`, 本ファイル）は **未追跡ファイル（SHA-256 固定）**。
- `settings.gradle.kts` 実稼働競合レーン: **0 件**（`ses-b243-legacy-plugins` は現在 `[docs]` のみ。Wave 2 統合前に `B-243A` と修理・保護・`fugu-core-api` 所有範囲を固定する）。
- `fugu-core-api`・`fugu-life-core`・`fugu-life` 実稼働競合レーン: **0 件**（STALE の `ses-b215` 除く）。
- 社内事前整合パトロール（非承認根拠・提出前セルフチェック）: 実施後に追記せず、独立ログファイルまたは提出報告へ別記する（本ファイルの SHA-256 確定後は無改変保持）。

---

## 4. 独立記録・承認履歴欄（4 段階を分離記録・過去版からの転用禁止）

### 4.1 段階 1：設計判定（最終監査官）
- [ ] 正本 v4（SHA-256 上記一致）・背景設計書 v4 同期版・本 v4 マニフェストに矛盾がないこと
- [ ] V3-RECHECK の S1〜S6・P2 2 件・後続 Wave 受入条件が漏れなく閉じており、`B-245a-sandbox` の許可ファイル・禁止操作・S1 27/30 隔離セットが妥当であること
- **設計判定**: `未記入（承認 / 差戻し）` / **監査者**: `最終監査官（未記入）` / **日時**: `未記入`

### 4.2 段階 2：ユーザーによる着工許可（設計判定とは別記録）
- **着工許可**: `未記入（許可 / 保留）` / **許可者**: `ユーザー（未記入）` / **日時**: `未記入`

### 4.3 段階 3：単体実装後の独立パトロール結果（別ファイルへ記録）
- **Patrol A / Patrol B 結果**: `未実施（実装未着手）` / **証跡パス**: `未作成`

### 4.4 段階 4：実サーバー試験および後続 Wave 承認（本票対象外・別票）
- **Wave 2〜4 / Core 拡張 / 保護 SPI / 検証環境排他 / 委託独立審査**: `すべて本票対象外（別票で個別承認）`
