# B-272: アクションバー仲裁基盤（共有所有確認・全 13 モジュール移行）

- **状態**: `計画`（Dot 監査提出前・実装未着手）
- **作成日**: 2026-12-19
- **設計メモ**: [2026-12-19-B-272-actionbar-arbiter-design.md](../audits/2026-12-19-B-272-actionbar-arbiter-design.md)
- **関連**: [B-270-CHAT-AI-ASSISTANT.md](B-270-CHAT-AI-ASSISTANT.md)（Dot 再監査で「共有アクションバーの所有確認ができない現行はチャットのみ」とされ、ユーザー指示により仲裁を先に別バッチで実施。B-270 は本バッチ完了まで着工保留）
- **対象モジュール**: `fugu-core-api`, `fugu-core-plugin`, `fugu-combat`, `fugu-cooking`, `fugu-raid`, `fugu-potions`, `fugu-lounge`, `fugu-fishing`, `fugu-gacha`, `fugu-rpg`, `fugu-player-ux`, `fugu-market`, `fugu-auction`, `fugu-mob-bridge`, `distribution`（live-test シナリオ/overlays のみ）, `docs`
- **対象外**: `fugu-chat-ai`（B-270 本体）、新設モジュール、本番配備、`pins.json`、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない）
- **保護（厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、他レーン計画書、既存の表示文言・ゲーム挙動（明示された空文字 2 件を除く）。検証ボットは `fugubot1`〜`fugubot3` のみ。
- **他レーン重複（2026-12-19 時点・着手時に `fugu-coord.ps1 status` で再確認）**: `feat/b257-raid-boundary-protection` が `fugu-combat` / `fugu-potions` / `fugu-fishing` / `fugu-rpg` / `fugu-player-ux` / `fugu-auction` / `fugu-mob-bridge` と重複、`feat/b251-refining-unlock` が `fugu-core-api` / `fugu-core-plugin` / `fugu-cooking` / `fugu-potions` / `fugu-rpg` と重複、`feat/b245b-life-slice4-fishing` が `fugu-fishing` と重複。着手時は重複レーンの完了を待つか順次マージで調整し、衝突を無理に押し切らない。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| リース時間 | **既定 2 秒・最大 15 秒**（clamp 100ms..15,000ms）。期限切れは自然フェード（空文字送信なし） |
| 割り込み | **後勝ち**（新しい表示が現在の所有者を置き換える）。所有を失った側の `renew` は false |
| 空文字送信 | **送らない**（仲裁が空文字・空白のみを無視。`DartManager`・`HuntHud` の `sendActionBar(Component.empty())` は削除し自然フェード） |
| 管理コマンド | `/fugu actionbar status [player]` を追加（権限 `fugu.actionbar.status` 既定 OP）。所有者・リース ID・残り時間・有効/なしを表示 |

---

## 2. ゴール / 非ゴール

### ゴール
1. 全プラグインのアクションバー送信を単一仲裁サービス（`fugu-core-api` の `dev.fugu.api.actionbar`）経由にし、プレイヤーごとの現在の所有者・リース・期限をサーバーが確認できるようにする。
2. 現行 13 モジュール・323 箇所の直接 `Player#sendActionBar` を `ActionBarOutbox.show(owner, player, component)` へ移行する（表示文言・タイミング・回数は不変）。
3. 空文字・空白のみの送信を無視する（既存 2 件を削除）。後勝ち・期限付きリース・単調時計・退出時クリアを実装する。
4. `/fugu actionbar status [player]` を追加し、所有者・残り時間を確認可能にする。
5. 既存 13 モジュールの単体テスト全 PASS・独立パトロール 4 体・ライブ 2 連続・実クライアント回帰 2 連続＋スクショ＋Visual QA で検証する。

### 非ゴール
- B-270 チャット AI 本体（`fugu-chat-ai`）の実装。
- アクションバーの優先度制御・複数表示のキュー・表示デザイン変更。
- Companion HUD・TAB・ボスバー等アクションバー以外の表示。
- `sendActionBar` を呼ぶ将来モジュール（B-270 等）の実装。
- 本番配備・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md` 更新（merge 時）。

---

## 3. ロックした判断（このバッチで変えないこと・契約）

| 項目 | 固定内容 |
|---|---|
| 配置 | `fugu-core-api` に `dev.fugu.api.actionbar`（`ActionBarService`, `ActionBarArbiter`, `ActionBarOutbox`, `ActionBarStatus`, `ActionBarPublisher`）。`fugu-core-api/build.gradle.kts` に `compileOnly(libs.paper.api)`・`testImplementation(libs.paper.api)` 追加。新設モジュールなし |
| 仲裁ルール | プレイヤーごと 1 リース。新規 `show`/`acquire` が既存を置換（後勝ち）。`renew` は自分の有効リースのときのみ送信して true、失っていたら false。`release`/`clear` は送信しない。空文字・空白のみの `show` は何もしない（既存リース不変・leaseId=0）。期限は注入単調時計（既定 `System.nanoTime()/1_000_000L`）。既定 2,000ms・最大 15,000ms（clamp 100..15000）。`status` は期限切れを除去して empty |
| サービス公開 | `fugu-core-plugin` の `PaperActionBarService`＋`ActionBarServiceRegistrar`（`ServicePriority.Highest`）で Bukkit Services 登録。`PlayerQuitEvent` で `clear`。`onDisable` で解除。`ActionBarOutbox` は Services 未登録時のみ非空テキストを直接 `player.sendActionBar` へフォールバック（JUnit・起動順互換）。例外は呼び出し元に波及させない |
| 管理コマンド | `/fugu actionbar status [player]`（`fugu.actionbar.status` 既定 OP）。出力は `[ActionBar] 所有者: <owner> / リース: <id> / 残り <ms>ms（有効）` または `[ActionBar] 現在のアクションバー表示はありません（所有なし）`。`plugin.yml` の usage・permissions 更新 |
| 移行 | 13 モジュール・323 箇所を `ActionBarOutbox.show("<PluginOwner>", <playerVar>, <expr>)` へ置換（owner はプラグイン名）。空文字 2 件（`fugu-lounge/DartManager.java:914`, `fugu-rpg/HuntHud.java:46`）は削除。表示文言・タイミング・回数は変更しない。移行後、`fugu-core-api` の `ActionBarOutbox` 以外から `sendActionBar(` を直接呼ばない |
| テスト互換 | Services 未登録の JUnit では `ActionBarOutbox` フォールバックにより既存 `sendActionBar` 検証 8 ファイルの挙動を維持。空文字 2 件に関する既存テストは「送られない」へ更新 |
| 保護・検証 | 変化なし: 本番・`pins.json`・秘密・人 OP 名 非接触。検証は予約キュー＋検証スロット＋終了後 SHA-256 完全復元。検証ログ・証跡は `docs/audits/` に保存 |

---

## 4. 実装設計（詳細は設計メモ §4〜§5）

- `ActionBarService` の API 形状・`ActionBarArbiter` の状態遷移・`ActionBarOutbox` のフォールバック・`PaperActionBarService`・`ActionBarQuitListener`・`/fugu actionbar status` の出力は設計メモ §4 を正本とする。
- 変更ファイル一覧は設計メモ §5、レーン分割は §6、検証計画は §7。
- B-270 への接続: 本バッチ完了後に B-270 計画書を「仲裁基盤利用可（`acquire`/`renew`/`release`、所有喪失時はチャットのみ）」へ更新して再監査・着工する（本バッチでは行わない）。

---

## 5. 手順 / レーン分割（ファイル非重複）

1. **準備**: `fugu-coord.ps1 status` → `check-main-clean`。新規 worktree `wt-b272-actionbar-arbiter`＋ブランチ `feat/b272-actionbar-arbiter`＋`lane-register -Modules fugu-core-api,fugu-core-plugin,fugu-combat,fugu-cooking,fugu-raid,fugu-potions,fugu-lounge,fugu-fishing,fugu-gacha,fugu-rpg,fugu-player-ux,fugu-market,fugu-auction,fugu-mob-bridge,distribution,docs -Batch B-272`。
2. **L0 コア（実装係 1 体・`ember-max`）**: `fugu-core-api` の actionbar パッケージ＋`fugu-core-plugin` の配線・コマンド・`plugin.yml`・退出 listener・自身 2 箇所移行。単体テスト（`ActionBarArbiterTest`, `ActionBarOutboxTest`, Core テスト）作成。ビルド通過を確認。
3. **L1〜L5 移行（並列 `ember-max`・所有モジュールのみ編集）**:
   - L1: `fugu-combat`（56 ファイル・91 箇所）
   - L2: `fugu-cooking`（17 ファイル・89 箇所）
   - L3: `fugu-raid`（14 ファイル・42 箇所）＋`fugu-rpg`（3 ファイル・5 箇所・HuntHud 空送信削除）
   - L4: `fugu-potions`（7 ファイル・41 箇所）＋`fugu-lounge`（4 ファイル・24 箇所・DartManager 空送信削除）
   - L5: `fugu-fishing`（6 ファイル・14 箇所）＋`fugu-gacha`（5 ファイル・7 箇所）＋`fugu-player-ux`（2 ファイル・4 箇所）＋`fugu-market`（2 ファイル・2 箇所）＋`fugu-auction`（1 ファイル・1 箇所）＋`fugu-mob-bridge`（1 ファイル・1 箇所）
   - L6: `distribution/live-test/scenarios/b272-actionbar-arbiter.mjs`＋overlays（既存アクションバー発火操作の選定を含む）
   - 実装担当の自己検証は参考。合否は独立パトロール・ライブ・実クライアントで判定。
4. **統合テスト**: `:fugu-core-api:test :fugu-core-plugin:test` と移行 13 モジュールの `test` を `--rerun-tasks --no-daemon` で実行。結果を `docs/audits/2026-12-19-B-272-unit-test.log` に保存。JAR 内容確認（`ActionBarOutbox` の同梱・重複なし、`sendActionBar(` の直接呼び残り 0）。
5. **独立パトロール 4 体**（設計メモ §7.2）→ P0/P1 修正 → 再パトロール全員 `P0=0/P1=0`。
6. **2-Bot ライブ検証** `b272-actionbar-arbiter`（`slot-2` 優先・予約キュー・2 回連続 PASS・既存回帰 1 本も 2 回連続・スロット完全復元）。
7. **実クライアント回帰**（既存代表シナリオ 2 回連続 PASS・`/fugu actionbar status` のスクショ保存・独立 Visual QA PASS）。
8. **記録**: `docs/audits/2026-12-19-B-272-verification.md`・証跡保存。計画書の CLOSED 化・`main` 統合は別承認。

---

## 6. 完了条件

- [ ] L0〜L6 実装完了（所有外ファイル変更なし、新設モジュールなし、`fugu-chat-ai` 未作成）
- [ ] `:fugu-core-api:test :fugu-core-plugin:test` と移行 13 モジュールの単体テスト全 PASS、結果ファイル保存
- [ ] `fugu-core-api`/`fugu-core-plugin` に `dev/fugu/api/actionbar/*` 同梱、移行プラグイン JAR に `ActionBarOutbox` 重複なし、`sendActionBar(` の直接呼び残り 0（`fugu-core-api` 内を除く）
- [ ] 独立パトロール 4 体（ember×3＋Savant×1）＋再パトロール全員 `P0=0/P1=0`
- [ ] 2-Bot ライブ `b272-actionbar-arbiter` 2 回連続 PASS（所有者・残り時間・後勝ち切替・期限切れ所有なし・権限拒否・`fuguOrViaErrorCount=0`）＋既存回帰 2 回連続 PASS＋`slot-2` SHA-256 完全復元
- [ ] 実クライアント OpenGL 既存代表シナリオ回帰 2 回連続 PASS（`fuguErrors=0`・スクショ証跡保存）＋独立 Visual QA PASS（P0=0/P1=0）
- [ ] 検証記録・証跡保存。CLOSED／`main` 統合は別承認
- [ ] 本番・`pins.json`・秘密・人 OP 名・他レーン計画書 未接触

---

## 7. 実装チャットへの依頼文

（Dot 監査の着工承認後にのみ使用）

> `docs/batches/B-272-ACTIONBAR-ARBITER.md` と `docs/audits/2026-12-19-B-272-actionbar-arbiter-design.md` を熟読し、まず L0 コア（`fugu-core-api` の `dev.fugu.api.actionbar` と `fugu-core-plugin` 配線）を実装してビルドを通してください。その後 L1〜L6 をファイル非重複で並列実装してください。所有モジュール以外は編集禁止、新設モジュール・`fugu-chat-ai` は作成禁止、表示文言・タイミングは変えず空文字送信 2 件のみ削除、本番・`pins.json`・秘密・人 OP 名は非接触です。実装担当は自己検証を完了扱いにせず、単体テスト結果・未確認点をファイルに書き出して報告してください。
