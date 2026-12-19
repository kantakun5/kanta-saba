# B-272 main 統合 再パトロール D（包括監査・不変条件・記録整合性）

- 実施: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（独立 Read-Only）
- 対象: マージ後全体（設計 §4.3/§7.1、台帳 §4.5、`merge-integration-report.md`、全製品コード、`verification.md`、統合テストログ）
- 基準: 開始時 HEAD `a58da75e`、最終確認 `8a18ae39`（作業ツリー clean）

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=0 / P3=5`

### 指摘一覧（すべて P3）

1. **[P3] `verification.md:4,132`** — 状態・§4.4 が「統合・main マージ未実施」のままで、main 追加 6 箇所の移行と実機未検証である事実が統合レポート側にしかない。→ **検証記録の状態・統合追補節を更新済み（6 経路は統合前のライブ/実クライアント検証の対象外である旨を明記）**。
2. **[P3] `merge-integration-report.md:5,7,93,99`** — HEAD `a58da75e`・「§8 追記分は未コミット」が古い。→ **`8a18ae39` 基準・コミット済みへ更新済み**。
3. **[P3] 設計 §4.3:141・レポート:24** — `FuguCrafting` は 14 番目の owner で、設計 §4.3 の承認済み 13 識別子には含まれない（`plugin.yml` の name と一致・表示用途のみ・機能影響なし）。→ **固定正本の設計は変更せず、台帳 §4.5 追補・統合レポート・検証記録に 14 番目 owner として記録済み**。
4. **[P3] `BossToolCraftListener.java:256-275`・`StationListener.java:592-631`** — 統合した 6 経路には送信を直接検証する単体テストがない（`notifyLocked` は seam なし、cooking 警告メソッドは未呼出し、potions は既存テストが送信を assert しない）。ロック自体は通知前に抑止済みで安全。→ **残置（実機確認は統合後の別承認事項。記録に明記）**。
5. **[P3] 台帳 `:152`・`verification.md:24`** — 台帳の「互換境界 107 置換」と実数 103（lounge の helper 集約で 23→19）の差の説明不足。→ **検証記録の統合追補に実測内訳（Compat 直接呼び出し 103、show 総数 327）と差の理由を注記済み**。

### 確認済み主要項目

1. **直接送信の不変条件**: 非テストソース全体で `.sendActionBar(` はちょうど 5 箇所＝`PaperActionBarService.java:81`（正規 publisher）＋ `LoungeActionBarCompat:43` / `MobActionBarCompat:54` / `PotionsActionBarCompat:43` / `RaidActionBarCompat:49`。全 Java でも同 5 ファイルのみ（テスト側は文字列 case ラベルのみ）。`::sendActionBar`・NMS `ClientboundSetActionBarTextPacket`・`ACTION_BAR`/`GAME_INFO`・SystemChat overlay・リフレクション文字列は main に 0。client/clientBot にも直接送信なし。
2. **移行カバレッジ**: HEAD の `show` は **327 件**＝`ActionBarOutbox.show` 221（呼出し元 217＋ArbiterLink 内部 4）＋ `*ActionBarCompat.show` 106。60 ファイル（台帳 55＋crafting 1＋Link 4）。マージ直後 `17052594` は 321 件（Outbox 218＋Compat 103）＋直接送信 11、統合修正後 327＋5。台帳 323（321 置換＋2 削除）は実装後 317 呼出し（lounge helper 集約 −4）＋Link 内部 4＝321、main 追加 6 で 327 と一致。owner は全件 `Fugu*` リテラル（13 既存＋`FuguCrafting`）で `plugin.yml` 名と一致。cooking 直接送信 0（Outbox 91 件すべて `FuguCooking`）、potions 新規 3 件は Compat 経由、crafting は Outbox 直結。
3. **統合修正の意味論**: `a58da75e` の 6 置換は送信境界のみ（7 insertions / 7 deletions、crafting import 1 行含む）。`Component.text(...)` の文言・色・装飾・継続行・呼び出し順序は main 原文と一致。`ActionBarOutbox` は元 Component を改変せず、空は無視、例外は非拡散、owner/リース管理のみ追加。置換 6 箇所は実行到達時に空白のみの Component になり得ない（`BossPotionUnlock.unlockMessage` は該当分岐で必ず非空）。
4. **記録の整合**: レポートの 6 置換・直接送信 5・両側変更 7 ファイル・テスト 317/103/169 は実コード／実ログと一致。統合後 16 モジュールテスト `post-merge-unit-test.log`: **BUILD SUCCESSFUL（2m42s）、4,158 tests / failures=0 / errors=0 / skipped=1**（既知の `PlayerdataPathsTest` のみ）。両側 7 ファイルは main→HEAD の削除行がすべて `sendActionBar` 行で main 新機能の損失なし（main のみ変更 234 ファイル中 HEAD で異なるのは意図的な `BossToolCraftListener` のみ、削除 0、ブランチ専用 193 ファイルも製品コード不変）。main 追加テスト 19 件・`sendActionBar` 参照 1 件（`AlchemyRegionGuardTest:399`）も一致。
5. **リスク**: main 追加 6 経路の実機未検証（レポート §7.1）、`fugu-crafting` の softdepend＋Outbox 直結による Core 非配置時の通知喪失（fail-closed・ロックは通知前に抑止済み、`LinkageError` は `8a18ae39` で捕捉済み、§7.2）、owner 追記の指揮官判断（§7.3）はいずれも報告書に明記。マージによる B-272 移行の後退（main 旧コード復活）はなし。
