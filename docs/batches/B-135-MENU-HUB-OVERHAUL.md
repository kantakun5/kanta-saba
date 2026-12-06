# B-135: `/menu` 全面刷新（Companion 進捗画面スタイル UI・9 カテゴリ＋ホーム・差分メールテクスチャ・バニラ 54 枠フォールバック）

- 作成日: 2026-12-03
- **状態**: `CLOSED`（2026-12-03 自動検証・Gemini 4 Neon agy 独立パトロール Round 2 GO・検証 `26.2` 反映＆`b135-menu-hub` 2 回連続 PASS・スクショ 5 枚保存完了／実 Fabric 26.2 クライアント目視確認・本番配備未実施）
- パトロール: [B-135-PATROL.md](../audits/B-135-PATROL.md)（Gemini 4 Neon agy 単独サブエージェント Round 1〜2 → 最終 **GO / P0=0 / P1=0 / P2=0**）
- 検証台帳: [B-135-VERIFICATION.md](../audits/B-135-VERIFICATION.md)（スクショ: `docs/audits/b135-shots/`）
- 編成（ユーザー指定の新体制）:
  - 指揮官: Gemini 4 Neon（設計判断・タスク分解・担当割当・ビルド/ライブ検証統括・最終受入判断）
  - 爆速実装係: Gemini 4 Hydrogen（agy）サブエージェント（並列実装・単体テスト・ライブシナリオ実装）
  - 独立パトロール: Gemini 4 Neon（agy）サブエージェント（全差分独立監査・バグ/整合性/セキュリティ/テクスチャ検証・`docs/audits/B-135-PATROL.md` 記録）
- 対象（2 レーン非重複）:
  - Lane 1（Gemini 4 Hydrogen）: `fugu-command-hub`, `distribution/live-test/scenarios/b135-menu-hub.mjs`
  - Lane 2（Gemini 4 Hydrogen）: `fugu-companion-fabric`（純 Java ハブ基盤・Fabric 26.2 UI・現行差分メールテクスチャ統合・キーバインド・単体テスト）

---

## 1. ゴール / 非ゴール

### ゴール
1. **サーバー側 `/menu` 全面再編＋厳格プロトコル（Lane 1: `fugu-command-hub`）**:
   - 全 52 プレイヤーコマンドを固定順の 9 カテゴリ（`rewards` 報酬・郵便 / `shop` お店・取引 / `economy` 経済・相場 / `combat` 職業・戦闘 / `adventure` 冒険・移動 / `gear` 持ち物・ペット・保険 / `casino` ガチャ・カジノ / `social` 音楽・ソーシャル / `settings` 表示・設定）＋ホームタブへ整理。
   - Companion 専用プラグインチャンネル `fugu:hub_c2s`（上限 4096B）/ `fugu:hub_s2c`（上限 32000B）を実装（`HELLO`/`HELLO_ACK`, `OPEN_REQUEST`/`OPEN_MENU`, `REFRESH_REQUEST`/`STATE_UPDATE`, `EXECUTE(id のみ)`）。
   - Fail-closed 防御: `fugu_raid` ワールド完全拒否、生コマンド送付拒否（`[a-z0-9_]{1,32}` のエントリ ID のみ）、サーバー側での権限・プラグイン有効状態再検証、リクエスト種別ごとのクールダウン。
   - 非同期 `HubDashboardService`（残高・未受取郵便件数を 5 秒キャッシュ＋世代管理で stale 破棄、メインスレッド非ブロッキング）。
   - バニラ 54 枠フォールバック GUI（`/menu` 非導入者向け、`/menu chest`・`/menu vanilla`・`/menu <カテゴリID>` 対応）：Row 0 に 9 カテゴリタブ、Row 1 に選択インジケータ、Rows 2–4 にコンテンツ、Row 5 に固定ステータスバー（ホーム/残高/郵便/稼働日/閉じる）。
   - **メールのテクスチャ（ユーザー指定）**: バニラ側は既存の差分テクスチャ（`MailboxIcons`: `CMD_EMPTY=11001` / `fugu:mailbox`、`CMD_PENDING=11002` / `fugu:mailbox_pending`）をそのまま使用。
2. **Companion 進捗画面スタイル `/menu` UI＋差分メールテクスチャ統合（Lane 2: `fugu-companion-fabric`）**:
   - **メールのテクスチャ（ユーザー明示要件）**: `distribution/resourcepack/fugu-gacha/assets/fugu/textures/item/hub/mailbox.png`（SHA-256 `7596BFEF...`）および `mailbox_pending.png`（SHA-256 `CA8D2A89...`）をバイト同一で `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/gui/hub/` へ同梱し、`iconKind == "MAILBOX_STATE"`（`fugu_claim`・`fugu_mailbox`）および上部ダッシュボードの郵便ボタン描画に必ず使用する（未受取 > 0 で `mailbox_pending.png`、0 件で `mailbox.png`。JUnit テストで SHA-256 完全一致を検証）。
   - 進捗画面スタイル `HubMenuScreen`: カテゴリ別進捗タイル背景（`stone` / `husbandry` / `adventure` / `nether` / `end`）、ホーム＋9 カテゴリタブ、リアルタイム検索（ひらがな/カタカナ正規化・英語キーワード・コマンドヒント・複数語 AND）、ローカル原子ピン留め永続化（`config/fugu-companion-hub.properties`、既定 4 件）、上部ライブダッシュボード（所持コイン・差分郵便ボタン・稼働日/モブ強化・オンライン人数・ワールド名・更新/閉じる）、下部詳細パネル（詳細説明・コマンドヒント・`keepOpen` 表示・ピン切替・実行・バニラ表示切替）。
   - 非競合キーバインド `key.fugu-companion.hub_menu`（既定 `H`、`Fugu Companion` カテゴリ、日本語/英語翻訳および全キー非競合テスト登録）。
   - 低解像度〜高解像度（320×200〜1920×1080）で重なりゼロの `HubLayoutMath`、および純 Java 単体テスト一式。
3. **検証・スクリーンショット記録**:
   - 対象モジュールの公式 Gradle `--rerun-tasks` テスト＆JAR ビルド全通過（`docs/audits/b135-gradle-test.log`）。
   - Gemini 4 Neon（agy）独立パトロールによる全差分レビュー（`docs/audits/B-135-PATROL.md` で **GO / P0=0 / P1=0 / P2=0**）。
   - 検証サーバー `C:\Users\12100f\Desktop\26.2` へ新 `FuguCommandHub.jar` / `FuguCompanion.jar` ステージング（preflight PASS、本番未接触）＋専用ライブシナリオ `b135-menu-hub` **2 回連続 PASS**＋既存回帰 PASS＋要所スクショ保存（`docs/audits/b135-shots/`、`docs/audits/B-135-VERIFICATION.md`）。

### 非ゴール
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` への配備（B-092、ユーザー明示 OK 待ち）。
- サイト HTML・`docs/design/` 文言表・既存素材の新規描き直し・`FuguGachaTickets.zip` のコミット対象化。
- 人間の実 Fabric 26.2 クライアント目視確認（検証台帳に「未検証」と明記する）。

---

## 2. 手順

1. 本計画書を作成し、2 レーン並列で爆速実装係（Gemini 4 Hydrogen agy）へ実装・単体テスト・ライブシナリオ整備を割り当てる。
2. 両レーン完了後、指揮官が公式 Gradle（`:fugu-command-hub:test`, `:fugu-command-hub:jar`, `:fugu-companion-client:test`, `:fugu-companion-fabric:test`, `:fugu-companion-fabric:jar`）を一括実行し、`docs/audits/b135-gradle-test.log` へ保存する。
3. 独立パトロール（Gemini 4 Neon agy サブエージェント）へ全差分・テスト結果・テクスチャ一致の監査を依頼し、`docs/audits/B-135-PATROL.md` に記録する。指摘があれば爆速実装係が修正し、再パトロールで **GO（P0=0 / P1=0 / P2=0）** を取得する。
4. 配布インストーラ `1.0.6`（`FuguCompanion-0.1.7-S9.jar`）を `build-client-installer.ps1 -NoBump -InstallerVersion 1.0.6` で再同期し、`test-b134-installer.ps1` の全通過を確認する。
5. 検証サーバー `C:\Users\12100f\Desktop\26.2` へステージング（preflight PASS 確認）し、`b135-menu-hub` を **2 回連続 PASS**＋既存回帰 PASS させ、スクリーンショットを `docs/audits/b135-shots/` へ保存し `docs/audits/B-135-VERIFICATION.md` に記録する。
6. 本計画書・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新する。

---

## 3. 完了条件

- [x] Lane 1（`fugu-command-hub` + `b135-menu-hub.mjs`）と Lane 2（`fugu-companion-fabric` + 現行差分メールテクスチャ同期）実装完了。
- [x] 公式 Gradle 全対象モジュール `:test` / `:jar` が失敗 0・エラー 0（46 スイート / 179 テスト、`docs/audits/b135-gradle-test.log`）。
- [x] Gemini 4 Neon（agy）独立パトロール **GO（P0=0 / P1=0 / P2=0）**（Round 1 全 7 件修正→Round 2 全 CLOSED、`docs/audits/B-135-PATROL.md`）。
- [x] 配布整合同期（`build-client-installer.ps1 -NoBump -InstallerVersion 1.0.6` EXIT=0、`FuguCompanion-0.1.7-S9.jar` `933af240...`、`FuguClientInstaller-1.0.6.zip` `45332573...`、`test-b134-installer.ps1` 148/148 PASS）。
- [x] 検証サーバー `26.2` ステージング（preflight PASS、`FuguCommandHub.jar` `3d3fa714...`）＋`b135-menu-hub` **2 回連続 PASS（6/6×2）**＋`smoke` 回帰 PASS（7/7）＋スクリーンショット 5 枚保存（`docs/audits/b135-shots/`、`docs/audits/B-135-VERIFICATION.md`）。未検証の実クライアント目視項目を明記。
- [x] 本番 `26.2 - コピー`・プレイヤー DB・秘密ファイル未接触、`FuguGachaTickets.zip` 除外、`git diff --check` EXIT=0。
