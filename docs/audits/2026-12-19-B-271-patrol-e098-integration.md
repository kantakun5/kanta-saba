# B-271 独立パトロール（受付e0986325 P1対応・横断統合）

- 日時: 2026-12-19
- 対象: e0986325対応全体（料理ジャーナル実ハンドル、料理プラグイン/デイリー、ペット/Core立証、証跡・承認）の横断確認
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-e098-rerun-1.log`（全8モジュール実行・2,345 tests PASS、参照のみ。最終はP2修正後 `unit-tests-e098-rerun-2.log` 2,351 tests）

## 判定: PASS（P0=0 / P1=0）

## 確認済み

- 料理「依存操作のみ停止」でjournal依存の不可逆操作（有料AI生成、オンライン購入/種購入、デイリー依頼の課金/消費/返金/報酬/種配送、pending delivery、返金リトライ等）に未ゲートの迂回なし。起動blockedで公開されるコンポーネント（command/companion/GUI/listeners/managers/visual等）からblocked中の課金/返金/交付/購入なし。非依存の通常料理機能は不必要に止まっていない。
- 料理ジャーナル実ハンドル化でランタイム中の別経路（CookingDatabase、DurabilityJournal、preservation copy、marker、lock）との整合・fail-closed・close/cleanup・複数インスタンス・再起動に破綻なし。
- ペット/Core: 実Coreアダプターの同期enqueue・取消不能・queue full fail-closedを実テストで立証。停止・世代失効・補償・再起動時のUNKNOWN保持を維持。P2（本番定数trueが実アダプターidentityを実行時確認しない）は後続修正済み。
- 最新ログの8モジュール実行と2,345/0/0/skip12はテストXML集計と一致。skipは合格外。前回Dot残件（field19、Bag pickup実ItemStack、死亡保管RECOV実codec/結合/負例、隔離ライブ2連続・統合後回帰）は「確認済み/合格」扱いになっていない。

## 指摘一覧

### P2（3件・後続対応済み）
- `EconomyClient.java:105,152`: 本番能力が実Coreアダプターidentityを実行時確認しない → 完全一致 `dev.fugu.core.currency.CurrencyCore` 判定を追加、再パトロールPASS。
- `docs/.../diff-manifest.txt` と `verification.md:33`: manifestが旧版（e292-rerun-15時点）で現物SHAと不一致、新規変更3ファイル未収録、検証記録の記載不一致 → 最終docs更新時にmanifest再生成・記載更新する。
- `design.md:462`: ペット/e098のパトロール記録が未作成のままPASS記載 → 本記録・pet記録・recheck記録を作成して整合させる。

### P3（非阻塞）
- `CookingOperationJournal.java:328`: `expectedExists` は代入のみで未読の死フィールド。
- `CookingOperationJournal.java:466-479`（テスト1649-1669）: CREATE_NEW後のidentity読取失敗で0バイトのジャーナルが残り、次回起動はempty-journalで劣化し真正初回初期化を再試行できない（手動削除が必要）。
- `CurrencyCoreAsyncPostingTest.java`: 同期enqueue完了自体は実装読解依存（キャンセル不能・queue full即時fail-closedは実テスト立証）。
- `CookingOperationJournal.java`: 追記ごとに全ファイルを2〜3回読み直すO(n)/append（圧縮不可）。件数増加時の性能P3。
- 非Windows/FFM不可環境では依存操作が恒久的に停止（設計どおりfail-closed、運用採否は別承認）。
- `verification.md`の「DailyCookingRequestService未変更」「別スレッド直接append成功テスト欠落=P2」旧記載 → docs更新で解消。

## 判定根拠
P0/P1なし。コード上の迂回・未ゲートの有料/交付・実ハンドル破綻は確認されず。P2は後続修正・docs更新で解消、P3は検証記録§7に残置。
