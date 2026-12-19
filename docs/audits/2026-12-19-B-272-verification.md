# B-272 検証記録（アクションバー仲裁基盤）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **実装・単体テスト・JAR 検査・独立パトロール（初回／再）完了。ライブ検証・実クライアント検証・Core 非配置構成スモーク・統合・CLOSED・B-270 再監査／着工は別承認待ち（すべて未実施）**
- ブランチ / worktree: `feat/b272-actionbar-arbiter` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b272-actionbar-arbiter`
- レーン: `ses_d743adcafffej0wUBxywdtZ6Ff`（B-272 登録、B-270 レーンは `lane-done` 済み）
- 着工時正本（Dot 改訂版・独立再読済み）:
  - 計画書 `docs/batches/B-272-ACTIONBAR-ARBITER.md` — SHA-256 `1A7DB32CCE42367DE34E4F0EC63E2806492FC2A2AFD458869E1213ADBB6B376E`
  - 設計メモ `docs/audits/2026-12-19-B-272-actionbar-arbiter-design.md` — SHA-256 `BCE71C780F70305F5B04627186B948AAA134A01EC9391731891A0AF2B0B41C18`
  - 着工台帳 `docs/audits/2026-12-19-B-272-pre-implementation-ledger.md`
- Dot 監査: 受付ID `c281f71d1ed960015144f87da817975d0a69c2f92448ef18e816ea71e18ef05f`・判定「文書修正・独立再読済み／着工・統合保留」→ 修正版文書についてユーザー着工承認（2026-12-19・案 B「最小差分で先行」）
- 取り込み main: `b58228c0`（マージ `a000a4ab`）

---

## 1. 実装サマリ

| レーン | コミット | 内容 |
|---|---|---|
| L0 | `ba951049` | `fugu-core-api` に `dev.fugu.api.actionbar` 10 型（`ActionBarSessionResolver` 追加 SPI を含む）、`fugu-core-plugin` に `PaperActionBarService` 他 4 クラス・`FuguCorePlugin`/`plugin.yml` 配線・`/fugu actionbar status [player]`、自身 2 箇所移行 |
| L1 | `6e18a65e` | `fugu-combat` 11 ファイル・91 置換（＋テスト 3 ファイル調整） |
| L2 | `ea5a3847` | `fugu-cooking` 7 ファイル・89 置換 |
| L3 | `f073d81b` | `fugu-raid` 9 ファイル・42 置換＋互換境界（`RaidActionBarCompat`/`RaidActionBarArbiterLink`）、`fugu-rpg` 3 ファイル・4 置換＋`HuntHud` 空送信削除 |
| L4 | `9cc8e121` | `fugu-potions` 41 置換＋互換境界、`fugu-lounge` 23 置換＋`DartManager` 空送信削除＋互換境界（helper 2 削除で Compat 経由 19 呼び出し） |
| L5 | `df98d30e` | `fugu-fishing` 14 / `fugu-gacha` 7 / `fugu-player-ux` 4 / `fugu-market` 2 / `fugu-auction` 1 置換、`fugu-mob-bridge` 1 置換＋互換境界 |
| L6 | `edbc1a14` | `distribution/live-test/scenarios/b272-actionbar-arbiter.mjs` 新規（未実行・別承認） |
| パトロール修正 | `ff40d9b7` | P2/P3 修正（仲裁コア・Core 配線・Raid テスト・L6 シナリオ） |
| 記録 | `28850c67`, `27ff6881`, `858ec8ca`, `f311240e`＋本記録コミット | 単体テストログ、パトロール記録、再テストログ、台帳 3b 追記、パトロール指摘の台帳補足 |

- 323 呼び出し = **321 置換 + 2 削除**（`HuntHud.java`・`DartManager.java` の空文字送信）。直接 `sendActionBar(` の残存は任意依存 4 モジュールの互換境界内 1 箇所ずつのみ（Raid / Potions / Lounge / MobBridge）。
- 正規構成の単一 publisher は `FuguCore` の `PaperActionBarService` のみ。移行 12 プラグインに `dev/fugu/api/actionbar` クラスの複製なし。

---

## 2. 単体・ビルド

- **初回（L0〜L6）**: `:fugu-core-api:test :fugu-core-plugin:test` ＋移行 13 モジュール `test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL、3,480 tests / failures=0 / errors=0 / skipped=1**（ログ `docs/audits/2026-12-19-B-272-unit-test.log`、コミット `28850c67`）
- **P2/P3 修正後（再実行）**: 14 モジュール `test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL（2m57s）、3,492 tests / failures=0 / errors=0 / skipped=1**（ログ `docs/audits/2026-12-19-B-272-unit-test-rerun.log`、コミット `858ec8ca`）
  - 内訳: core-api 236 / core-plugin 375（skip 1: 既知環境依存 `PlayerdataPathsTest`）/ combat 291 / cooking 305 / raid 602 / potions 87 / lounge 457 / fishing 85 / gacha 264 / rpg 335 / player-ux 179 / market 134 / auction 51 / mob-bridge 91
- **JAR 同一性検査**:
  - 初回: `fugu-core-api`・`FuguCore.jar` に `dev/fugu/api/actionbar/*` 17 エントリ、移行 12 プラグイン JAR に API クラス複製 0、任意依存 4 モジュールに Compat＋Link 同梱、各 Compat の ConstantPool に `dev/fugu/api/actionbar` 参照 0、`plugin.yml` に `fugu.actionbar.status` あり（`...unit-test.log` 末尾）
  - 修正後: `:fugu-core-api:jar :fugu-core-plugin:jar` を再ビルドし、`FuguCore.jar` の actionbar 17 エントリ・`ActionBarArbiter.class`・`ActionBarSessionResolver.class`・`fugu.actionbar.status` を再確認。移行プラグインの JAR は修正対象外で構成不変。

---

## 3. 独立パトロール

### 初回（4 体・全員 PASS、`P0=0 / P1=0 / P2=6 / P3=22`）

| パトロール | 担当 | 対象 | 判定 | P2 | P3 | 記録 |
|---|---|---|---|---:|---:|---|
| A | ember-patrol | 仲裁コア `fugu-core-api` | PASS | 2 | 5 | [patrol-A](2026-12-19-B-272-patrol-A.md) |
| B | ember-patrol | `fugu-core-plugin` 配線・管理コマンド | PASS | 1 | 5 | [patrol-B](2026-12-19-B-272-patrol-B.md) |
| C | ember-patrol | 移行 A（combat/cooking/raid/rpg） | PASS | 1 | 2 | [patrol-C](2026-12-19-B-272-patrol-C.md) |
| D | Savant 1.4 Free Max | 移行 B（8 モジュール）＋L6 シナリオ | PASS | 2 | 10 | [patrol-D](2026-12-19-B-272-patrol-D.md) |

サマリ: `docs/audits/2026-12-19-B-272-patrol-summary.md`（コミット `27ff6881`）

### P2 修正（`ff40d9b7`）

- A-1: `ActionBarArbiter.invalidateAll()` のオフメイン変異 → 揮発フラグのみ無条件・`states.clear()` はメイン判定後のみ（無変異テスト追加）
- A-2: `ActionBarOutboxTest` に `isEnabled=false`（同一提供者）・classloader 不一致のケース追加
- B-1: `FuguCorePlugin` 起動部分失敗時の listener 解除・service `invalidate()`・null 化（各 cleanup 独立保護）＋`RuntimeException | LinkageError` 捕捉・Registrar の登録成否反映・onDisable teardown 例外保護・MAINTENANCE 文言更新
- C-1: `RaidActionBarCompatTest` に Core 配置時の実経路テスト 2 件（実 `BukkitLookup` 経由）＋`serverCaptured` フラグ分離
- D-1: L6 シナリオに両 Bot のアクションバーパケット収集（`set_action_bar_text` / `action_bar` / `bot.on("actionBar")`）を追加し、A/B 区間の非空 ≥1・空 0・Bot2 0 を evidence に保存
- D-2: Core 非配置構成の実行時証跡 → 台帳 §5 3b に「別承認・未実施」の隔離検証メニューとして追記（`f311240e`）。実行時証跡が取れるまで実証済みと記録しない
- P3 同時修正: renew の送信後時計再取得・旧期限内再確認、NBSP 等の空白判定（`isWhitespace || isSpaceChar`）、テスト 3 ケース、シナリオの期限計算（`startedAt + remainingMs`）・到達不能分岐整理・`budgetMs` 20 分・B 発火中の Bot2 対照・委譲明記

### 再パトロール（4 体・全員 PASS、`P0=0 / P1=0 / P2=0 / P3=5`）

| 再パトロール | 担当 | 対象 | 判定 | P2 | P3 | 記録 |
|---|---|---|---|---:|---:|---|
| A | ember-patrol | 仲裁コア修正 | PASS | 0 | 1 | [A-recheck](2026-12-19-B-272-patrol-A-recheck.md) |
| B | ember-patrol | Core 配線修正 | PASS | 0 | 1 | [B-recheck](2026-12-19-B-272-patrol-B-recheck.md) |
| C | ember-patrol | Raid テスト修正 | PASS | 0 | 0 | [C-recheck](2026-12-19-B-272-patrol-C-recheck.md) |
| D | Savant 1.4 Free Max | L6 シナリオ修正 | PASS | 0 | 3 | [D-recheck](2026-12-19-B-272-patrol-D-recheck.md) |

サマリ: `docs/audits/2026-12-19-B-272-patrol-recheck-summary.md`。初回 P2 6 件はすべて解消（D-2 は未実施を台帳に明記）。

### 残置 P3（5 件・修正任意）

- A: `ActionBarArbiterTest` のメイン経路で `states.clear()` を `stateCount()==0` で直接検証する assert が未追加（検証の穴のみ）
- B: Registrar の実登録・解除と `defaultPublisher` の実送信成功／`NOT_SENT`／`UNKNOWN` はサーバー必須で単体未検証（ライブ検証で確認）
- D-1: シナリオの非空パケット確認が A/B 文言に未紐付け＋`markB1` 位置（A 遅着が B 区間判定に入り得る）
- D-2: `statusBot2DuringB` の RCON 遅延で対照が真空になり得る（パケット側 0 件と併用のため実害小）
- D-3: L6 実装レポートの旧記述（8 分・100ms・`polledAt` 基準）→ 冒頭に注記を追記済み

初回パトロールから継続の残置 P3: LinkageError ログ水準の不統一（Mob のみ WARNING）、Mob の `getPluginManager()` null チェックなし、Billiard/Roulette の helper 削除に伴う Core 非配置時の `isOnline()` ガード消失（呼び出し元はオンライン確認済み）、承認済み 2 件以外の動的空送信抑制、空白判定の 4 箇所複写、`ComboMacroTest` の反射依存、L6 旧 A renew/release 等は L0 単体テストへ委譲。

---

## 4. 未実施・別承認事項（「検証済み」に含めない）

1. **2-Bot ライブ検証** `b272-actionbar-arbiter`（2 回連続）＋既存回帰 1 本（2 回連続）: 未実行。実行には検証枠・実行・復元の別承認が必要（予約キュー経由、`slot-2` 優先、終了後 SHA-256 完全復元）。L6 シナリオは `node --check` PASS・静的整合確認済みだが未実行。パケット名の実物確認は初回実行時の確認事項。
2. **実クライアント OpenGL 検証**: 未実行（既存代表シナリオ回帰＋専用受け手画面、スクショ証跡、独立 Visual QA）。別承認。
3. **Core 非配置構成スモーク**（パトロール D-2）: 未実施。`FuguCore.jar` を配置しない隔離検証枠で `fugu-raid` / `fugu-potions` / `fugu-lounge` / `fugu-mob-bridge` の起動と 1 回表示を確認する（台帳 §5 3b）。実行時証跡が取れるまで「Core 非配置構成を実証済み」と記録しない。静的証跡（Compat の Core API 参照ゼロ）と単体テスト（seam）まで。
4. **統合・`main` マージ・CLOSED 化**: 未実施（別承認）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで未編集。
5. **B-270 の再監査・着工**: 本バッチは B-270 を解除しない。実対象と同じ承認済み構成での全経路排他性・実画面・正規サービス世代の確認と、B-270 正本の改訂・別監査・別承認が別途必要。

---

## 5. 保護・未接触

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、人 OP 名 5 名、他レーン計画書は未接触。
- 検証ボットは不使用（ライブ未実行）。レーン登録は B-272 へ切替済み（`ses_d743adcafffej0wUBxywdtZ6Ff`）。
- 重複レーン（b257 / b251 / b271）は稼働中で、本バッチはユーザー承認の案 B として各モジュールの置換・import・空送信削除・L0 配線の最小差分で先行した。統合時に順次調整する。
