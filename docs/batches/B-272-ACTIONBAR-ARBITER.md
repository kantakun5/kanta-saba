# B-272: アクションバー仲裁基盤（共有所有確認・全 13 モジュール移行）

- **状態**: **`CLOSED PASS`**（2026-12-19・`main` 統合 `c5158397`。Dot 静的監査改訂版に基づき実装・検証・統合完了。実装・検証・統合の詳細は [検証記録](../audits/2026-12-19-B-272-verification.md) / [統合レポート](../audits/2026-12-19-B-272-merge-integration-report.md) / [Visual QA](../audits/2026-12-19-B-272-visual-qa.md) を参照）
  - 結果要約: 仲裁基盤（`fugu-core-api` 10 型＋`fugu-core-plugin` 配線＋`/fugu actionbar status [player]`）、移行 13 モジュール 55 ファイル＋統合追加の `fugu-crafting` 1 ファイル（main 追加分 6 呼び出し追加移行・`FuguCrafting` は 14 番目 owner）、空送信 2 削除、直接送信は `PaperActionBarService`＋Compat 4 の 5 箇所のみ。統合後 16 モジュール **4,279 tests PASS**（skip 1 既知）、独立パトロール 初回→再 4 体 PASS＋統合再 4 体 PASS（P2 は修正済み）、`slot-3` 2-Bot ライブ `b272-actionbar-arbiter` 2 回連続 PASS＋既存回帰 `b173-raid-abyss-events` 2 回連続 PASS、実クライアント `b272-actionbar` 2 回連続 PASS（連続フレーム WebP）＋既存代表 `raid-reborn` 2 回連続 PASS、Visual QA PASS。Core 非配置スモークは `FuguRaid` のみ実証（1/4・他 3 は B-272 以前からの Core API 依存で不可を記録、4 モジュール動作とは記録しない）。B-270 は本バッチ対象外（再監査・別承認までチャットのみ）。
- **作成日**: 2026-12-19
- **設計メモ**: [2026-12-19-B-272-actionbar-arbiter-design.md](../audits/2026-12-19-B-272-actionbar-arbiter-design.md)
- **関連**: [B-270-CHAT-AI-ASSISTANT.md](B-270-CHAT-AI-ASSISTANT.md)（現行はチャットのみ。B-272の実環境相当の証跡だけで着工せず、B-270固有の再監査と承認まで保留）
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
## 承認境界

この返却は文書のみ。最新HEAD・改訂2本のSHA・個別変更パス・重複レーン調整が記録され、所有者が隔離worktreeでの着工を承認するまでは実装しない。隔離ライブ枠／実クライアントの検証、成果物の統合、CLOSED、本番反映はそれぞれ別承認。B-270は§4の条件を満たすまで現行のチャットのみ・着工保留。本番等の保護範囲は全段階で維持する。
## 2. ゴール / 非ゴール

### ゴール
1. 移行版の対象環境ではプレイヤーごとの仲裁リースを単一のFuguCoreサービスで管理する。管理コマンドが返すのは現在接続のサーバー受理情報であり、クライアント画面の保証ではない。
2. 固定HEADの13モジュール・323箇所を台帳化し、321箇所を仲裁入口（任意依存4モジュールは互換アダプター経由）へ移行、明示の空文字2箇所を削除する。承認済み正常構成で非空の文言・順序・タイミング・回数は維持する。
3. 空文字・空白のみの送信を無視する（既存 2 件を削除）。後勝ち・期限付きリース・単調時計・退出時クリアを実装する。
4. `/fugu actionbar status [player]` を追加し、所有者・残り時間を確認可能にする。
5. 既存 13 モジュールの単体テスト全 PASS・独立パトロール 4 体・ライブ 2 連続・実クライアント回帰 2 連続＋スクショ＋Visual QA で検証する。

### 非ゴール
- B-270 チャット AI 本体（`fugu-chat-ai`）の実装。
- アクションバーの優先度制御・複数表示のキュー・表示デザイン変更。
- Companion HUD・TAB・ボスバー等アクションバー以外の表示。
- `sendActionBar` を呼ぶ将来モジュール（B-270 等）の実装。
- 本番配備・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md` 更新はこのバッチに含めない。

---

## 3. ロックした判断（このバッチで変えないこと・契約）

| 項目 | 固定内容 |
|---|---|
| 配置 | `fugu-core-api` に `dev.fugu.api.actionbar`（`ActionBarService`, `ActionBarArbiter`, `ActionBarOutbox`, `ActionBarStatus`, `ActionBarPublisher`）。`fugu-core-api/build.gradle.kts` に `compileOnly(libs.paper.api)`・`testImplementation(libs.paper.api)` 追加。新設モジュールなし |
| 仲裁ルール | 接続ごと1リース。`show`/`acquire` の非空の初回送信をFuguCoreが受理して初めて後勝ち。`acquire` は初回表示を必須とする。条件一致する非空 `renew` の正常受理だけが期限を更新し、期限切れ・所有喪失・空白・送信不成立は false。`release`/`clear` は消去パケットを送らない。既定2秒、単調時計、100〜15,000ms。詳細は設計メモ§4 |
| サービス公開 | 正規の現行FuguCore提供元と現在接続を照合し、メインスレッドで送信・リースを直列確定。未登録・異常・世代不一致時の仲裁APIは送らず失敗。任意依存4モジュールの「Coreを配置しない既存構成」だけ、一方向・非追跡の既存 `show` を隔離維持し、仲裁可能とは判定しない。テストは注入した偽実装を使用 |
| 管理コマンド | `/fugu actionbar status [player]`（`fugu.actionbar.status` 既定OP）。受理済みリースの所有者・ID・残り時間、仲裁上の所有なし、または仲裁の確認不可を区別。画面表示の有無は断定しない |
| 移行 | 321箇所を元のComponent・送信時点で置換し、`DartManager.java:914` と `HuntHud.java:46` の空文字送信のみ削除。実送信はCoreの単一publisherと、Core非配置構成限定の任意依存モジュール各1境界のみ（設計メモ§4.3）。その他の直接／間接経路は統合候補で棚卸しする |
| テスト互換 | 既存8テストの観測は仲裁の注入境界で維持。空送信2件の期待値のみ送信なしへ変更。Core非配置、配置済み未登録、混在、失効、曖昧な送信結果を別ケースで判定 |
| 保護・検証 | 変化なし: 本番・`pins.json`・秘密・人 OP 名 非接触。検証は予約キュー＋検証スロット＋終了後 SHA-256 完全復元。検証ログ・証跡は `docs/audits/` に保存 |

---

## 4. 実装設計（詳細は設計メモ §4〜§5）

- `ActionBarService` の API 形状・`ActionBarArbiter` の状態遷移・`ActionBarOutbox` のフォールバック・`PaperActionBarService`・`ActionBarQuitListener`・`/fugu actionbar status` の出力は設計メモ §4 を正本とする。
- 対象候補は設計メモ§5、レーンは§6、検証は§7。別レーンの取得済み承認を本バッチへ流用せず、統合候補を一世代で再照合する。
- B-270への接続はこのバッチでは行わない。実対象と同じ承認済み構成で全送信経路の排他性、実画面、正規サービス世代を確認し、B-270の正本を改訂・別監査・別承認するまでアクションバーを利用しない。所有喪失時はチャットのみ、自動再取得なし。

---

## 5. 手順 / レーン分割（ファイル非重複）

1. **準備（着工承認後）**: 起票前の手順でなく、既存の提出worktreeをまず照合し、必要な隔離先、親HEAD、差分、ファイル別所有者、レーン登録を記録する。`fugu-coord.ps1 status` と `check-main-clean` の結果および競合調整に基づき担当範囲を確定。新規作成・別レーン統合は承認範囲内に限る。
2. **L0 コア（実装係 1 体・`ember-max`）**: `fugu-core-api` の actionbar パッケージ＋`fugu-core-plugin` の配線・コマンド・`plugin.yml`・退出 listener・自身 2 箇所移行。単体テスト（`ActionBarArbiterTest`, `ActionBarOutboxTest`, Core テスト）作成。ビルド通過を確認。
3. **L1〜L5 移行（並列 `ember-max`・所有モジュールのみ編集）**:
   - L1: `fugu-combat`（56 ファイル・91 箇所）
   - L2: `fugu-cooking`（17 ファイル・89 箇所）
   - L3: `fugu-raid`（14 ファイル・42 箇所）＋`fugu-rpg`（3 ファイル・5 箇所・HuntHud 空送信削除）
   - L4: `fugu-potions`（7ファイル・41件）＋`fugu-lounge`（4ファイル・24件・DartManager空送信削除）
   - L5: `fugu-fishing`（6 ファイル・14 箇所）＋`fugu-gacha`（5 ファイル・7 箇所）＋`fugu-player-ux`（2 ファイル・4 箇所）＋`fugu-market`（2 ファイル・2 箇所）＋`fugu-auction`（1 ファイル・1 箇所）＋`fugu-mob-bridge`（1 ファイル・1 箇所）
   - L6: `distribution/live-test/scenarios/b272-actionbar-arbiter.mjs`＋overlays（既存アクションバー発火操作の選定を含む）
   - 実装担当の自己検証は参考。合否は独立パトロール・ライブ・実クライアントで判定。
4. **統合テスト**: core-apiと送信元13モジュール（core-pluginを含む）のテストを承認済み隔離先で実行し証跡を保存。固定HEADの323件を321置換＋2削除として対応付け、差分の新規送信経路を再棚卸し。FuguCore.jarをAPIクラス提供元の1箇所に限定する。
5. **独立パトロール 4 体**（設計メモ §7.2）→ P0/P1 修正 → 再パトロール全員 `P0=0/P1=0`。
6. **2-Bot ライブ検証**: 隔離枠の別承認後、`b272-actionbar-arbiter`（`slot-2`優先、予約キュー、2連続PASS、既存回帰も2連続、スロット完全復元）。
7. **実クライアント回帰**: 実クライアント検証の別承認後、専用遷移・既存回帰を区別し、管理出力と実画面の両証跡を保存。独立Visual QA。
8. **記録**: 検証記録・証跡を保存する。隔離環境でのPASSと復元は統合・公開・CLOSED・B-270着工を承認しない。

---

## 6. 完了条件

- [ ] L0〜L6 実装完了（所有外ファイル変更なし、新設モジュールなし、`fugu-chat-ai` 未作成）
- [ ] core-apiと送信元13モジュール全ての単体テストPASS、証跡保存
- [ ] 移行台帳321置換＋2削除、指定した実送信境界以外の直接・間接送信なしを検証。出荷Core JAR以外にAPIクラスを同梱しない。実際の構成で世代・送信元棚卸しを照合
- [ ] 独立パトロール 4 体（ember×3＋Savant×1）＋再パトロール全員 `P0=0/P1=0`
- [ ] 専用2-Botライブ＋既存回帰を各2連続PASS。受理順・送信記録と画面／期限を別検証し、拒否・復元・`fuguOrViaErrorCount=0`を保存
- [ ] 実クライアント OpenGL 既存代表シナリオ回帰 2 回連続 PASS（`fuguErrors=0`・スクショ証跡保存）＋独立 Visual QA PASS（P0=0/P1=0）
- [ ] 検証記録・証跡保存。CLOSED／`main` 統合は別承認
- [ ] 本番・`pins.json`・秘密・人 OP 名・他レーン計画書 未接触

---

## 7. 実装チャットへの依頼文

（この返却だけでは使わない。改訂2本とファイル範囲に対する所有者の別途着工承認を得た後にのみ使用）

> 承認済みB-272計画・設計を正本に、隔離worktreeでL0を先行し、以後は承認済み担当ファイルのみ編集してください。対象外、承認境界、非空の既存表示の維持、追加した所有・異常時契約を守り、未確認点を分けて記録してください。検証枠・統合・B-270は別承認です。
