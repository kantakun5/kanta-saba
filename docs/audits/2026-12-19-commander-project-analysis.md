# 指揮官プロジェクト分析メモ（2026-12-19 セッション開始時）

- 作成: 2026-12-19（指揮官: ds v4.1 flash 1214）
- 対象: `C:\Users\12100f\Desktop\じさく`（branch `main`, HEAD `22185609`）
- 読了正本: `AGENTS.md` / `docs/NEXT-CONTEXT.md` / `docs/STATUS.md` 冒頭 / `docs/batches/README.md` / `settings.gradle.kts` / `fugu-coord.ps1 status` / 未追跡ドキュメント 14 件 / 未追跡監査判定 5 件 / 稼働中レーン計画書
- 注意: 本ファイルは指揮官の分析・設計メモであり、実装計画書（`docs/batches/`）ではない。実装着手時は対象バッチ計画書を正とする。

---

## 1. プロジェクト概要

- **Fugu Platform**: Minecraft 26.2 Paper サーバー向けプラグイン群 ＋ Fabric 26.2 Companion MOD。`settings.gradle.kts` のモジュール数は **53**。
- **Companion MOD 必須運用**: `companion-required: true` が既定。非 MOD クライアントは configuration フェーズで切断。
- **参加は Fugu Companion 必須**。新機能・UI は Companion 前提で設計（非 Mod 向け代替チェスト GUI は新規必須としない）。
- **UI 規約**: ゲーム内 UI・Companion 画面は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠（`/menu` 準拠・非ネオン・`McUiPalette`/`McGuiChrome`）。
- 実行環境:
  - JDK `C:\fugu-work\tools\jdk-25` / Gradle home `C:\gradle-home-fugu` / `.\gradlew.bat <task> --no-daemon`
  - 検証: `slot-1`（優先度 9・人間確認用）/ `slot-2`（1）/ `slot-3`（2）。`fugu-coord.ps1` 予約キュー経由。
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit/DB・`secrets/` は**明示 OK があるまで不可触**。

---

## 2. 現行 main の状態

- HEAD `22185609`（`docs(B-245b): Fugu Life Wave 2 Slice 2A の完了・検証結果を STATUS/NEXT-CONTEXT へ記録`）。
- 直近統合済みの完了ライン:
  - **B-245b Slice 2A**（`f60201e4`）: 国庫 2 脚目・`LifePayoutDispatcher` 堅牢化・反ファーム完全化・炉/醸造ロット追跡・実クライアント `b245b-slice1-ui` PASS。
  - **B-215R**（`975b67f5`）: TAB 再統合 Phase 1・Core V16 `player_directory`・`/pay` は Phase 2 分離。
  - **B-255**（`0774d71b`）: 魚 67 種化・報酬 100,000C・RP 126 ファイル。
  - **B-245b Slice 1**（`b6a4782b`）: 採掘実 XP・依頼進捗・報酬受取・ルーン XP 還元・BulkMiningGuard。
  - **B-256**（`0e512613`）: Paper JVM 4GB/G1GC 単一ソース化・Cloudflare メディア経路整備。
  - **B-253**（`b9fe93ad`）: ごはん食材 48 種化。
  - **B-254**（`f3785ee5`）: ネットワーク安定化ツールキット・NIC 省電力監査/復元（PC 適用済み）。
  - **B-245c**（`e1bd0538`）/ 補遺（`4b45b5f1`）: Life Wave 3 専用 UI・HUD・FLV1 描画。
- `main` は**未追跡ドキュメント 14 件のみ dirty**（tracked 変更なし）。内訳:
  - `docs/batches/`: `B-230-RAID-HARDENING-AND-CORE-BUGFIXES.md`, `B-257-RAID-BOUNDARY-PROTECTION-CROSS-MODULE.md`, `B-258-RAID-PVPVE-PVE-MATCHMAKING-NAMETAG.md`, `B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`
  - `docs/audits/`: レイド深掘り分析・PVPVE 再設計メモ・設計メモ類・Dot 監査判定 5 件
- 並列ルール上、`main` が dirty のため実装作業は**専用 worktree 隔離**が必須。

---

## 3. 進行中・待機中のバッチ／レーン

### 稼働中レーン（`fugu-coord.ps1 status`, 01:38 JST 時点の 11 件）
- `ses_d76b85cb5ffeK1yb0Qj1burzCp` | `feat/b230-raid-hardening` | modules=[fugu-raid, distribution, docs] | 作業ツリー `.../wt-b230-raid-hardening`。実装コミット 3 件あり（`3ee15c8b` → `a35e56b7` → `3e3b378c`）。
- `ses_d97ed0d35ffe3hL45DPZXl8VE9` | `feat/b260-cooking-gathering` | modules=[fugu-cooking, fugu-companion-client, fugu-companion-fabric, distribution, docs] | 作業ツリー `.../b259-cooking-gathering`。コミット `31cde255`（計画書名は `B-260-COOKING-GATHERING-FLOW.md`）。
- その他 STALE レーン 9 件（b210, b215, b243, b234b, b233b, b251, b249h, b221, b239）。`ses_d76bd375...`（b239）が slot-3 / gui-client を保持中。
- スロット: `slot-2` 使用中（live-test-29144, 期限 02:07）、`slot-3` 使用中（b239, 期限 02:04）、`slot-1` 空き。`merge` / `media-gw` は空き。

### 計画・着工保留（Dot 静的監査済み）
| ID | 内容 | 状態 | 監査判定（`docs/audits/2026-12-18-*` / `2026-12-19-*`） |
|---|---|---|---|
| B-230 | レイド土台修復（既知欠陥 12 件＋重大バグ＋経済保全＋テスト穴） | 実装レーン稼働中 | `bebde84b…` / 文書修正・独立再読済み / 着工保留 |
| B-257 | レイド境界保護・隔離 17 件（横断モジュール） | 計画・着工保留 | `8ca57487…` / 文書修正・独立再読済み / 着工保留 |
| B-258 | ソロ PVPVE マッチング／パーティ PVE 個室／ネームタグ非表示 | 計画・着工保留（B-230/257 後） | `19c3ffd0…` / 文書修正・独立再読済み / 着工保留 |
| B-260 | ジュークボックス×モブのヘドバン拡張（12/19 数値確定） | 計画・着工保留 | `3106fa39…`(旧B-259受付) / 文書修正・独立再読済み / 着工保留 |

- いずれの監査判定も「着工承認・実装・検証・CLOSED は別判定」。**指揮官判断で勝手に着工しない**。

### 検出すべき整合性メモ（要確認）
- **B-260 番号の衝突**: `main` 上の未追跡計画書 `B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`（旧 B-259 から改番）と、稼働レーン `feat/b260-cooking-gathering` 側の `B-260-COOKING-GATHERING-FLOW.md` が**同じ B-260 を名乗っている**。旧 B-259 の着工保留・改番の経緯と、料理レーン側の採番確定状況をユーザーに確認する必要がある。
- `fugu-raid` を担当する他レーン（b230 以外）はなし。ただし B-257/B-258 対象の `fugu-combat` / `fugu-command-hub` / `fugu-companion-*` / `distribution` は他 STALE レーンとモジュール重なり得るため、着手時に `status` 再確認必須。

---

## 4. 編成・運用方針（指揮官として）

- **指揮官（本セッション）**: 設計判断・タスク分解・担当割当・進捗管理・最終受入のみ。実装コードは書かない。
- **実装担当**: `ember-max`（`meta/muse-ember-1.1#max`）。ファイル非重複のレーン単位で並列委譲。**自己検証禁止**。
- **独立パトロール**: `ember-patrol` × 3 ＋ `subq-savant`（`opencode-go/subq-savant-1.4-free#max`）× 1 の異種混成 4 体。対象バッチ／モジュール単位に範囲を分割し、Read-Only・自己検証なしで並列実行。
- **最終監査官（Dot）**: 実装前に計画書パスを `jisaku-dot-audit` スキルで提出し、監査結果を受ける。
- **検証規律**:
  - 完了前に全変更モジュールの単体テスト一式＋ビルドを実行し、ログをファイル保存。落ちたまま「完了」と報告しない。
  - ゲーム内動作の主張はスクリーンショット／連続フレーム／実測ログを `docs/audits/` 配下に保存したものだけ「検証済み」。証拠がなければ「未検証」と明記。
  - ライブテスト 2 回連続 PASS、独立パトロール合格を完了基準とする。
  - 数値・仕様変更は毎回ユーザー確認（質問ツール）。勝手に決めない。
- **記録**: 設計メモ・実装・検証結果・パトロール指摘は必ずファイルへ。チャット報告は要約のみ。日本語・結論先・簡潔。

---

## 5. 次の一手（ユーザー指示待ち）

1. ユーザーから対象バッチ／実装指示を受領する。
2. 対象計画書を最新 `main` 基準で確認し、必要なら指揮官が設計メモを作成・更新。
3. 実装前に計画書パスを Dot 監査へ提出し、着工可否を確認。
4. 専用 worktree を作成・レーン登録し、`ember-max` へファイル非重複レーンで実装委譲。
5. 実装完了後に独立パトロール 4 体 → 単体テスト・ビルド → 予約キュー経由のライブ／実クライアント検証（証跡保存）→ 最終受入。
