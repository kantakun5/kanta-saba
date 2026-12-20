# B-310: Fugu TV 一般販売＋公開履歴の既定ON化（購入停止箇所の再開）

- **状態**: `CLOSED PASS`（2026-12-20・Stage 1 検証・独立パトロール 4 体合格・`main` 統合 `752477e2`・作業ブランチ `feat/b310-tv-general-sale-enable`）
- **作成日**: 2026-12-20
- **ユーザー確認（2026-12-20）**: 未着手の購入停止箇所を全域点検した結果から **「TV一般販売＋公開履歴ON（推奨）」** を選択。TV 3 品の価格・上限等の数値は [B-234b-2](B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md) で確定済みの値を変更しない。
- **起点 main**: `bf0b559c`（2026-12-20、B-243d-1 統合後・クリーン）
- **関連バッチ**: [B-234b-2](B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md) / [B-234-FUGU-TV-FIRETV-SYNC-WATCH.md](B-234-FUGU-TV-FIRETV-SYNC-WATCH.md) / [B-238](B-238-NAVIGATION-WAVE-C-TRADER-3D-CATALOG-AND-UNLOCK.md) / [B-307](B-307-ENVIRONMENTS-AND-BETA-RELEASE-FLOW.md) / [B-309](B-309-VILLAGER-PURCHASE-REOPEN.md)
- **作業ブランチ / worktree**: `feat/b310-tv-general-sale-enable` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b310-tv-general-sale-enable`
- **担当モジュール**: `fugu-tv`, `docs`（新規計画・設計・検証記録・証跡のみ。`distribution` 既存ファイル・他モジュール・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` は作業ブランチでは未編集）
- **保護対象**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、実ベータ `C:\Users\12100f\Desktop\26.2 beta`、`distribution/client-installer/`（`pins.json` 含む）、`slot-1`、`secrets/`、`ai-worker/`、人 OP 名 5 名。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 統合時のみ更新。

---

## 0. 背景（購入停止箇所点検の結果）

2026-12-20 の全域点検で確認した未着手の購入停止箇所:

| 対象 | 実測状態 | 判断 |
|---|---|---|
| 村人／共通設備（B-309） | `FuguVillagerBridge/config.yml` `purchases-enabled: true` 既定ON・停止なし | 対象外（再開済み） |
| **TV 一般販売・公開履歴** | プロバイダ・FTC1 購入配線・`/menu` 公開は B-234b-2 で実装・検証済みだが、`fugu-tv/src/main/resources/config.yml` が `purchase.enabled: false` / `public-history.enabled: false` のまま。`stage-beta-26.2.ps1` はこのテンプレートを `plugins/FuguTv/config.yml` としてコピーするため、β では TV 3 品が購入不可・公開履歴も無効 | **本バッチで再開（ユーザー承認済み）** |
| ボス生活加工（`boss-dishes` / `boss-potions` / `boss-tools`） | B-268 実装済み・既定OFF（Lv10/30 解禁） | 今回は触れない（別判断） |
| ミニオン B-302 4 機能 | 実装済み・既定OFF（B-302 で既定OFF承認） | 今回は触れない（別判断） |
| TV 管理者発行・無返却削除・自動返金・外部カタログ | B-234b-2 で意図的に物理封止OFF（別バッチ） | 封印維持 |
| ガチャ drop-pity 宝箱 | 自然宝箱来歴未証明のため意図的にOFF | 対象外 |

---

## 1. ゴール / 非ゴール

### ゴール
1. `fugu-tv/src/main/resources/config.yml` のテンプレート既定値を **`purchase.enabled: true`** と **`public-history.enabled: true`** へ変更する（コメントも実態に合わせて更新）。
2. テンプレート読込テストを追加し、一般 JAR で `PURCHASE` / `PUBLIC_HISTORY` が既定で有効、その他 5 機能（`VERIFY_HARNESS` / `EXTERNAL_CATALOG` / `ADMIN_ISSUE` / `ADMIN_NO_RETURN` / `AUTO_REFUND`）は引き続き無効・封印維持、検証 JAR では従来どおり `PURCHASE` / `PUBLIC_HISTORY` が常時無効であることを固定する。
3. 数値・仕様（TV 3 品の価格 `5,000C` / `15,000C` / `30,000C`、個人上限 3 台、公開履歴 `max-entries: 50` / `retention-days: 30`、その他全キー）が B-234b-2 確定値から1文字も変わっていないことをテストと差分で確認する。
4. Stage 1 検証として `:fugu-tv:test :fugu-tv:check :fugu-tv:jar --rerun-tasks --no-daemon` 全 PASS、隔離検証スロット（`slot-2`/`slot-3` 優先）で既存 `b234b2-fugu-tv-general` を **2 回連続 PASS**、`slot` SHA-256 完全復元・リース解放を確認する。
5. 独立 Read-Only パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）全員 **`P0=0 / P1=0`**、検証記録作成、`CLOSED PASS` 化、`main` 統合・`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新まで完了する。

### 非ゴール
- TV 3 品の価格・上限・見た目・UI・プロトコル・DB スキーマ・FTC1 購入配線・`/menu` 表示の変更。
- 他の 5 機能（検証ハーネス・外部カタログ・管理者発行・管理者無返却削除・自動返金/再送）の開放またはコード変更。
- `TvPluginConfig` の評価ロジック・ビルダー既定値・`effectiveEnabled` マトリクスの変更（テンプレート YAML とテストのみ）。
- `distribution/` 既存ファイル（`stage-beta-26.2.ps1`・既存 overlay・シナリオ）の変更（Stage 2 ベータ統合パックは既存スクリプトが本テンプレートをコピーするため、本バッチのテンプレート変更をそのまま継承する。ただしコピーは新規ステージ時の `plugins/FuguTv/config.yml` 不在時のみで、既存 `config.yml` がある環境では保持される。実ベータの既存値確認・既存 `false` の差分反映は Stage 2/3 の別承認）。
- Stage 2 ベータ統合パック作成実行・Stage 3 実 `Desktop\26.2 beta` 反映・Stage 4 本番配備（4段階フローの次段階として別途実施。本バッチは Stage 1＋`main` 統合まで）。
- 本番・実ベータ・`pins.json`・`distribution/client-installer/`・`slot-1`・秘密・人 OP 名への接触。

---

## 2. ロックした判断

| 項目 | 決定 | 理由 |
|---|---|---|
| 有効化方法 | テンプレート `fugu-tv/src/main/resources/config.yml` の `purchase.enabled` / `public-history.enabled` を `true` にする | B-234b-2 は「有効化は検証 overlay または配備時の config.yml 差分（明示承認）」と規定。今回ユーザーが明示承認。既存 `stage-beta-26.2.ps1` がテンプレートを β シードとしてコピーするため `distribution` 変更なしで Stage 2 パックへ反映される |
| Java ロジック | `TvPluginConfig` 無変更（`Feature.PURCHASE` / `PUBLIC_HISTORY` は一般 JAR で設定追随、検証 JAR では常時無効のまま） | B-234b-2 の物理封止・matrix 契約を維持し影響を最小化 |
| 数値 | 既存確定値不変: TV 1×1 `5,000C` / 3×2 `15,000C` / 4×3 `30,000C`、上限 3 台、公開履歴 50 件/30 日、その他全設定不変 | 「数値・仕様は勝手に変えない」原則。ユーザー選択は ON/OFF 切替のみ |
| 他不変 | `verify-harness-enabled: false`・`external-catalog.enabled: false`・`admin.issue-commands-enabled: false`・`admin.no-return-remove-enabled: false`・`auto-refund-on-delivery-failure: false` を維持 | B-234b-2 の物理封止契約 |
| テスト | `TvConfigAndLaunchTest` にパッケージ同梱 `config.yml` 実読込テストを追加（既定ON・封印5機能OFF・数値不変・検証JAR matrix不変） | テンプレート YAML の変更を実リソース読込で固定する |
| 検証フロー | B-307 の Stage 1 のみ実施（単体→予約スロットでライブ2回連続→SHA復元→独立パトロール→`main`統合）。Stage 2 以降は別段階 | 4段階リリースフロー遵守。実ベータ・本番は触らない |

---

## 3. 手順 / レーン分割

### 実装（`ember-max` 1 レーン）
- 対象:
  - `fugu-tv/src/main/resources/config.yml`（`purchase.enabled: true`, `public-history.enabled: true`、コメント更新のみ。他キー値不変）
  - `fugu-tv/src/test/java/dev/fugu/tv/config/TvConfigAndLaunchTest.java`（新規テスト追加。既存テスト非破壊）
- 完了後、指揮官が差分確認・ビルド・単体・`jar` 検証。

### 検証（Stage 1）
1. `:fugu-tv:test :fugu-tv:check :fugu-tv:jar --rerun-tasks --no-daemon`（JUnit XML 集計・JAR 内 `config.yml` 値確認を証跡保存）
2. `fugu-coord.ps1 reserve` 経由で `slot-2`/`slot-3` を確保し、`live-test.ps1 -Scenario b234b2-fugu-tv-general` を 2 回連続実行（事前 SHA-256 バックアップ→終了時完全復元・リース解放）。証跡を `docs/audits/2026-12-20-B-310-evidence/` に保存
3. 独立 Read-Only パトロール 4 体:
   - Patrol A（Ember）: 計画書・設計メモ・config テンプレート差分・コメント整合・数値不変
   - Patrol B（Ember）: テスト妥当性（実リソース読込・封印5機能・verify matrix・既存テスト非破壊）
   - Patrol C（Ember）: 保護境界（変更ファイル範囲・`distribution`/`STATUS`/`NEXT-CONTEXT`/本番/実ベータ/pins 非接触・秘密/人OP名なし）
   - Patrol D（SubQ Savant 1.4）: 異種モデル横断監査（ビルド済み JAR 内 config・単体結果・ライブ証跡・`main` 統合可否）
4. 検証記録 `docs/audits/2026-12-20-B-310-verification.md` 作成、計画書 `CLOSED PASS` 化、コミット、`merge` リース＋`check-main-clean` → `main` 統合（`--no-ff`）→ `STATUS.md` / `NEXT-CONTEXT.md` 更新コミット → リース解放 → `lane-done` → worktree 片付け。

---

## 4. 完了条件

- [x] `fugu-tv/src/main/resources/config.yml` が `purchase.enabled: true` / `public-history.enabled: true` で、他キー値・他5封印機能の `false` が不変
- [x] テンプレート実読込テスト追加・既存 15 テスト非破壊（追加後 16 テスト全 PASS）で `:fugu-tv:test :fugu-tv:check :fugu-tv:jar --rerun-tasks --no-daemon` 全 PASS（22 suites / 320 tests / 失敗0・エラー0）
- [x] 隔離検証スロット（`slot-3`、`lease-73aab77f2e53`）で `b234b2-fugu-tv-general` 2 回連続 PASS（各 8/8・`fuguOrViaErrorCount=0`）・SHA-256 完全復元・リース解放
- [x] 独立パトロール 4 体（Ember×3＋SubQ Savant×1）全員 `P0=0 / P1=0`
- [x] 検証記録・証跡保存、`main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 更新、片付け完了
- [x] 本番・実ベータ・`pins.json`・`slot-1`・`secrets/`・人 OP 名・他レーンファイル未接触

---

## 5. 関連文書
- 設計メモ: [2026-12-20-B-310-tv-general-sale-enable-design.md](../audits/2026-12-20-B-310-tv-general-sale-enable-design.md)
- 検証記録: `docs/audits/2026-12-20-B-310-verification.md`（検証後作成）
- 環境3層・4段階フロー: [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md)
