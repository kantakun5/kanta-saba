# B-310 設計メモ: Fugu TV 一般販売＋公開履歴の既定ON化

- 作成日: 2026-12-20
- 計画書: [B-310-TV-GENERAL-SALE-ENABLE.md](../batches/B-310-TV-GENERAL-SALE-ENABLE.md)
- 対象: `fugu-tv`（テンプレート `src/main/resources/config.yml` とテストのみ）、`docs`

## 1. 現状と変更点

### 現状（起点 main `bf0b559c`）

`fugu-tv/src/main/resources/config.yml`:

```yaml
purchase:
  enabled: false
  verify-harness-enabled: false
  quote-ttl-ms: 60000
  catalog-generation: "b234b-v1"
  town-spawn-hint: ""
  auto-refund-on-delivery-failure: false

external-catalog:
  enabled: false

public-history:
  enabled: false
  max-entries: 50
  retention-days: 30

admin:
  issue-commands-enabled: false
  no-return-remove-enabled: false
```

B-234b-2 の matrix（`TvPluginConfig.effectiveEnabled`）:

| Feature | 一般 JAR (`verifyCompiled=false`) | 検証 JAR (`verifyCompiled=true`) |
|---|---|---|
| `PURCHASE` | 設定追随（`purchase.enabled`） | 常時 `false` |
| `PUBLIC_HISTORY` | 設定追随（`public-history.enabled`） | 常時 `false` |
| `VERIFY_HARNESS` | 常時 `false` | 設定追随 |
| `EXTERNAL_CATALOG` / `ADMIN_ISSUE` / `ADMIN_NO_RETURN` / `AUTO_REFUND` | 常時 `false` | 常時 `false` |

`stage-beta-26.2.ps1` は `fugu-tv/src/main/resources/config.yml` を `plugins/FuguTv/config.yml` としてコピーする（L1170）。そのためテンプレートが `false` の間、β サーバーでは:

- `TvEquipmentProvider` の `catalogOffers()` が空・`checkEligibility()` が `PURCHASES_DISABLED` を返し、`/menu` の TV パネルも一般販売無効表示となる（TV 3 品を購入不可）。
- `TvPublicHistoryPolicy` が常時不適格となり再生履歴が記録されない。

### 変更後

- `purchase.enabled: true`
- `public-history.enabled: true`
- 上記2行のコメントを「B-310（2026-12-20 ユーザー承認）で一般販売・公開履歴を既定ON。数値・他5機能の封印は B-234b-2 から不変」へ更新。
- 他の全キー値は1文字も変更しない（`verify-harness-enabled: false`, `auto-refund-on-delivery-failure: false`, `external-catalog.enabled: false`, `admin.*: false`, `max-entries: 50`, `retention-days: 30` 等）。

`TvPluginConfig.java` は変更しない。`fromFileConfiguration` がそのまま `true` を読み、`effectiveEnabled` の既存 matrix に従う。

## 2. テスト設計

`fugu-tv/src/test/java/dev/fugu/tv/config/TvConfigAndLaunchTest.java` に新規テストを1件追加する（既存4テストは非破壊）。

- テスト名（例）: `packagedConfigDefaultsEnableGeneralPurchaseAndPublicHistoryOnly`
- 手順:
  1. クラスパス上の同梱 `/config.yml` を UTF-8 で読み、`YamlConfiguration` へロードする（実テンプレートの読込確認）。
  2. `TvPluginConfig.fromFileConfiguration(yaml)` を作る。
  3. `effectiveEnabled(PURCHASE, false)` と `effectiveEnabled(PUBLIC_HISTORY, false)` が `true`。
  4. 他の5機能（`VERIFY_HARNESS`, `EXTERNAL_CATALOG`, `ADMIN_ISSUE`, `ADMIN_NO_RETURN`, `AUTO_REFUND`）は一般 JAR で `false`。
  5. 検証 JAR (`verifyCompiled=true`) では全7機能が `false`（`PURCHASE`/`PUBLIC_HISTORY` も常時 `false`）。
  6. 数値不変の確認: `playerMaxTvs() == 3`, `publicHistoryMaxEntries() == 50`, `publicHistoryRetentionDays() == 30`, `rawEnabled` の封印5機能が `false`。可能なら既存ゲッターで `quoteTtlMs` 等も確認可能な範囲で確認。
- リソース読込の注意: テストクラスパスに他依存 JAR の `config.yml` が混在しないよう、`TvConfigAndLaunchTest.class.getResourceAsStream("/config.yml")` で自モジュールの main resources が先頭解決されることを確認する。不安定なら `Path` 相対や `FuguTvPlugin.class.getClassLoader().getResourceAsStream("config.yml")` を使わず、`java.nio.file.Path.of("src","main","resources","config.yml")` ではなく**ビルド出力のクラスパスリソース**を検証する（Gradle test working dir はモジュールディレクトリ）。実測で解決確認し、JAR 内 `config.yml` は別途 `jar tf`/`unzip` で証跡確認する。

## 3. 影響・互換性

- 一般 JAR の新規デプロイ（`FuguTv/config.yml` 不在のサーバー・Stage 2 ベータパック）では TV 一般販売と公開履歴が既定で有効になる。
- 既存配置済み `plugins/FuguTv/config.yml` は自動上書きされない（`stage-beta` は新規ステージ時のみ、`stage-prod` は `config.yml` を保持する既存仕様）。本番は Stage 4 待機のまま。
- 金額・上限・UI・ワイヤ・DB は無変更。B-238 共通購入基盤（B-309 で再開済み）を経由する既存検証済み経路のみが開放される。
- `stage-beta-26.2.ps1`・overlay `b234b2-tv-general-sale.yml`・シナリオ `b234b2-fugu-tv-general.mjs` は無変更で再利用可能（overlay は同じ値を再設定するだけで冪等）。

## 4. 検証計画

1. 単体・静的: `gradlew :fugu-tv:test :fugu-tv:check :fugu-tv:jar --rerun-tasks --no-daemon`。JUnit XML を集計し、失敗0・エラー0を確認。生成 JAR 内 `config.yml` の `purchase.enabled` / `public-history.enabled` が `true`、封印5機能が `false`、ファイル SHA-256 を証跡化。
2. Stage 1 ライブ: `slot-2`/`slot-3` を `fugu-coord.ps1` で予約し、事前 SHA-256 バックアップのうえ `b234b2-fugu-tv-general` を 2 回連続 PASS。終了後ロールバック＋SHA-256 完全一致復元・リース解放。
3. 独立パトロール 4 体（Read-Only）: 差分・テスト・JAR・ライブ証跡・保護境界を監査し `P0=0 / P1=0`。
4. `docs/audits/2026-12-20-B-310-verification.md` と `docs/audits/2026-12-20-B-310-evidence/` に結果保存後、`main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新。
