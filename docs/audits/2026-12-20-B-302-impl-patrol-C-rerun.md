# B-302 再パトロール C（A/基盤/設定）— 結果

- 実施: 2026-12-20 / Muse Ember 1.1 (max) 独立パトロール（Read-Only）
- 対象: 修正コミット `2ac6399c` / `8540251a` / `886ebe6f` / `14bd7b84`
- 判定: **NO-GO（A 有効化・stage マイグレーション先行適用は不可）** — P0=0 / P1=4 / P2=5 / P3=3

## 解消確認
- P0-2 解消（`executeRewardGuarded`＋`restoreLedgerBaseline`、TX 内照合）。
- P1-1 課金前 DB プローブ、P1-2 apply 二重投入防止、P1-3 アンカー digest/自己ブロック、P1-4 破損 intent、P1-5 CHARGED_HELD_AUTH、P1-6 証跡多項目、P1-8 アンカー外部パス、P1-9 stage patterns、money 20tick、耐久監査、DurableFiles fsync 修正は確認。

## P1（残存・新規）
1. **P0-1 条件付き残存**: FailClosedEconomy 登録/watchdog が `initOverhaul` 内でアンカー/マニフェスト検証の後。プラグイン内アンカー設定・マニフェスト不正・登録前例外で早期 return すると、economy=custom 適用済みでも未登録のまま→null 経路の無料化が残る。修正: `axPlatform` 生成直後（アンカー/マニフェスト判定前）に登録＋watchdog 開始。
2. **STOP_UNRESOLVED 復旧で未課金適用が成立し得る**: `markAllHeldForStop` は PREPARED/CHARGING も STOP_UNRESOLVED へ移すが、復旧が課金証明なしに `submitApply`。修正: STOP 復旧は Core lookup で COMMITTED 証明時のみ適用、証明不能は PREPARED/CHARGING 復旧経路へ戻す。テスト追加。
3. **Ax 単独 disable/reload の停止バリア**: `AxDisableListener` は Ax の onDisable（キュー外停止保存）後に発火するため競合を防げない。コメントの「race しない」は過大。`/axminions reload` でも gate が閉じない。修正: 表明を弱める/コメント是正、reload コマンド検知時に gate を閉じて in-flight 完了を待ち、reload 後に開く。Ax 単独 disable は V-05 実証まで A OFF 明記。
4. **証跡書込み後・intent 確定前クラッシュで復旧不能**: disk が COMMITTED のまま再投入→level 不一致で QUARANTINED。また PENDING_VERIFY 証跡照合が actions を含む dbSha の完全一致を要求し actions 変動で不一致化。修正: COMMITTED 復旧で証跡（actions を除く不変項目）＋DB toLevel 一致なら再適用なしで APPLIED_VERIFIED。証跡 digest の不変項目化。

## P2
- アンカー CONFIRMED の detail 自由文字列、placement-generations/generation-pins の head 未記録（検出範囲の明記または head 記録）。
- `noteProbeSuccess` が全 SELECT 失敗でも成功扱いになり得る → 1 件以上成功条件へ。
- economy 監査の毎回 fsync・無上限成長、失敗警告のみ。回転/失敗時ゲート検討。
- watchdog drift 検知〜再登録に最大 20tick 窓（表明は是正済み、V-02 未確認は A OFF 維持）。
- `transition()` が save 失敗時にメモリだけ進む（APPLIED_VERIFIED 特例以外）→ save 成功後にメモリ確定。

## P3
- CAS/select 毎接続、reload リスナー prefix 過剰一致、symlink 未解決、起動時メインスレッド IO。
