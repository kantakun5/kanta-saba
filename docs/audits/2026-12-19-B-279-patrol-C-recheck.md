# B-279 再パトロール Patrol-C レポート（C1 Companion 画面の修正確認）

- 日付: 2026-12-19
- 対象: ブランチ `feat/b279-gacha-overhaul`（未コミット差分）。前回レポート `docs/audits/2026-12-19-B-279-patrol-C-companion.md` の C-01〜C-09 への Fix-2/Fix-3 修正分
- 範囲: `FuguGachaScreen.java`、`AuctionGachaUiBotScenario.java`、`GachaSnapshot.java`、`GachaLayoutMath.java`、`FuguGachaLayoutTest.java`、`GachaSnapshotFormatTest.java`、新規テスト `GachaSendResultTest.java` / `FuguGachaScreenPureLogicTest.java` / `B279WireCodecTailTest.java`。あわせて Fix-2 側 `GachaCompanionBridge.java`（C-05）と `GachaLedgerDb.java`（B-07）の関連箇所、および設計メモ §3.2/§3.3 D-1/§3.4/§5/§6・計画書 Q1 の該当記述
- 方法: Read-Only 静的監査。ビルド・テスト実行なし（新規テストの実行結果は本パトロールでは再検証していない）

## 判定

**PASS**（P0=0 / **P1=0** / P2=0 / P3=6）

前回 P1 の C-01 は解消した。P2 の C-02/C-04 は解消、C-03 は B-1/B-6 の純粋判定テストまで解消し B-5 のみ残存（CR-01、P3 に格下げ）。C-06/C-07（ヒント側）/C-08 は解消。残件は表示の端ケースと文書の古い記述のみで、ワイヤ互換・旧サーバー互換・レイアウトの退行は検出されなかった。

## 前回指摘への対応

| 前回 | 対応 | 判定 |
|---|---|---|
| C-01 [P1] 収集数の二重定義 | サーバー定義に統一（下記確認済み） | 解消 |
| C-02 [P2] サーバー側往復テストなし | `B279WireCodecTailTest` 新規 | 解消 |
| C-03 [P2] B-1/B-5/B-6 テスト・証拠なし | B-1判定・SendResult文言の単体テスト追加。B-5 は未追加 | 部分解消（CR-01） |
| C-04 [P2] bot 180 秒未調整 | `HARD_TIMEOUT_MS = 300_000L` | 解消 |
| C-05 [P3] 履歴失敗時 `historyPresent=true` | Fix-2 で `resolveHistoryPresent` 化 | 解消 |
| C-06 [P3] 10 連枚数の pending 非対応 | `PureRules.ticketCountFor(activeSelectedRarity())` に統一 | 解消 |
| C-07 [P3] 帯ヒント片側潰れで「主帯 Lv.0」 | ヒント側は `||` フォールバック化。図鑑行側に同型の残存 | 部分解消（CR-02） |
| C-08 [P3] レイアウトテストの歩幅式複製 | 定数・式を `GachaLayoutMath` に共有 | 解消 |
| C-09 [P3] 毎フレーム再構築（任意） | 未修正 | 残存（CR-06） |

---

## 指摘一覧

### CR-01 [P3] C-03 残存: B-5（画面遷移保留）の単体テストがなく、手順書マトリクスと不一致のまま

- 箇所:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/gacha/GachaNetworking.java:107-145`（`pendingGachaOpen` の保存と tick ドレイン）
  - `docs/audits/2026-12-19-B-279-verification-plan.md:163`（B-5 は「主（単体）」のまま）
- 内容: Fix-3 で B-1 の解除条件（エコー一致・2 秒境界・送信失敗解除・active 判定）は `PureRules` に切り出され `FuguGachaScreenPureLogicTest` で固定され、B-6 の `SendResult` 文言は `GachaSendResultTest` で固定された。しかし B-5 の保留・ドレイン判定は Minecraft 型に密結合したまま単体テストがなく（`fugu-companion-fabric/src/test` 内に `pendingGachaOpen` 参照 0 件を確認）、検証手順書 §6 マトリクスも B-5 を「単体が主」のままであるため、B-5 だけ「検証済み」と誤認され得る状態が残る。また `SendResult` テストは列挙値と文言のみで、実際の送信経路（`sendAction`/`sendDurable` の成否→結果種別の写像、ロールバック）は対象外である（コード監査で従来どおり確認済み）。
- 根拠: 初回パトロールで B-5 ロジック自体は設計どおりと確認済みであり、失敗態様は画面オープン時期の遅延・取りこぼしに留まる。B-1/B-6 の中核判定がテスト化されたため、前回 P2 からは格下げする。
- 修正案: (a) B-5 の判定（保留中画面の種別→開く/保留/閉じる）を純粋関数に切り出して単体テスト化する、または (b) 検証手順書の B-5 行を「コード監査のみ（単体なし）」と明記する。いずれかでマトリクスと実態を一致させる。

### CR-02 [P3] C-07 残存: 図鑑ページの帯表示に `&&` 条件が残り「主帯 Lv.0」と表示し得る

- 箇所:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/gacha/FuguGachaScreen.java:1642-1648`（図鑑行の帯文字列）
  - 同 `:1720-1728`（レアリティ行ツールチップ）
  - 対照: 修正済みのヒント側 `fugu-companion-client/src/main/java/dev/fugu/companion/client/gacha/GachaSnapshot.java:692-696`
- 内容: C-07 修正は `rarityBandHintJaFromConfig` の片側潰れフォールバック（`mainMax<=0 || upsideMax<=0`）にのみ適用された。図鑑行とそのツールチップは従来の `mainMax<=0 && upsideMax<=0` のままで、主帯だけが (0,0) に潰れた設定（サーバーの `clampBandEdge` で範囲反転時に発生）では「主帯 Lv.0 / 上振れ Lv.N」と表示される。サーバー側 `toBandHint` は上振れ潰れを (max,max) に置換するため上振れ単独潰れは図鑑行にも現れないが、主帯単独潰れは現れ得る。
- 根拠: 初回指摘 C-07 と同一の症状・同一の発生条件（設定ミス時）。既定同梱設定では発生しないため P3。前回確認範囲外にあった表示経路である。
- 修正案: 図鑑行・ツールチップも `||` 判定に揃え、片側潰れ時は帯文字列を省略するか（GOKUJO 行の「（実物景品抽選）」とは別扱いで）旧文言側に倒す。

### CR-03 [P3] 収集景品一覧（直近30件）に極上ハズレ行が混入し、種数が +1 される

- 箇所:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/gacha/FuguGachaScreen.java:1747-1755`（`collectUniquePrizes` の名称・キー決定、特に `:1753-1754`）
  - 同 `:1685-1694`（「直近30件から抽出した収集景品 N種」行）
  - 記録側: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:812-831`（ミス時は `itemNameJa="ハズレ"`、`gokujoPrizeLabel=""`）
- 内容: 極上ミス行は `gokujoPrizeName` が空のため集計名が `itemNameJa` の「ハズレ」になり、ユニーク一覧に「・ハズレ N回」が景品として出て、サブトータル「直近30件から抽出した収集景品 N種」にも 1 種として数えられる。極上当選率は現行仕様で 0.0001%（設計メモ §1.1）のため、極上を試したプレイヤーの直近30件にはほぼ確実にハズレ行が含まれる。見出し総数（サーバー集計）・当選数・極上当選マークには影響しない（Fix-3 起因ではなく初回実装からの残存）ため P3。
- 根拠: 履歴ページにハズレ行を表示すること自体は正しいが、「収集景品」の集計に非景品の番人を混ぜると種数の意味が崩れる。
- 修正案: `collectUniquePrizes` で極上ミス行（例: rarity が GOKUJO かつ景品名が空で名称が「ハズレ」）を集計から除外し、履歴ページ表示は現行どおり維持する。除外条件の単体テストを `FuguGachaScreenPureLogicTest` に追加する（`collectUniquePrizes` 自体は静的メソッドのため切り出し・テスト可能）。

### CR-04 [P3] GOKUJO レアリティ行の「当選数 1」が実景品種数と無関係で、列表示の見た目の合計と総数が一致しない

- 箇所:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/gacha/FuguGachaScreen.java:1649-1656`（レアリティ行の「当選数 `ownedCount`」表示）
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:820`（ヒット行の `material_name` は常時 `NETHER_STAR`）
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:5490-5499`（B-07: `gokujo_hit=1` の distinct 集計）
- 内容: 本番の極上ヒット行は material が `NETHER_STAR` 固定・enchant 空のため、サーバー側 distinct は当選景品が何種あっても 1 になる。クライアント総数は GOKUJO レアリティ行を除外し won 景品行数で数えるため総数自体は正しいが、画面上は「当選数 1」（GOKUJO 行）と ★景品行（例: 3 種当選）が並び、表示列を単純合計すると総数と食い違う（種数 2 以上で総数 > 列合計、種数 0 では一致）。SQL 層の distinct 定義（`B279S2LedgerBridgeRecoveryTest.gokujoCodexCountsOnlyHitRows` が DIAMOND/EMERALD_BLOCK の合成行で「2」を期待）と本番記録形式の差から生じる意味論のズレである。
- 根拠: B-07 の要求（ミス行を数えない）は満たされており、二重計上・過大計上は総数にはない。表示の読み違いの余地のみのため P3。
- 修正案: GOKUJO レアリティ行の右列表示を種数ベースに寄せる（例: 「当選済み種数は下記 ★ 行参照」とするか空欄にする）、またはサーバー側で GOKUJO 行の `ownedCount` を won 景品の distinct 数で出す形に B-07 定義を拡張する（要指揮官判断。後者はワイヤ上の意味変更になるため互換テストの追随が必要）。

### CR-05 [P3] 設計メモ・計画書に収集数の旧定義が残存（Fix-3 の統一内容が未反映）

- 箇所:
  - `docs/audits/2026-12-19-B-279-gacha-design.md:25`（§1.1 D-1「(c) 自分が当選したことのあるユニーク景品一覧（…景品名×エンチャント名で集計）」）
  - 同 `:130-131`（§3.3 D-1 の codex 記述「…＋収集ユニーク数」、図鑑ページ「…＋収集数」）
  - `docs/batches/B-279-GACHA-OVERHAUL.md:29`（Q1「自分の当選済みユニーク景品（景品名×エンチャント名で集計）」）
  - 関連: `FuguGachaScreen.java:1679` のサマリ・ツールチップ「サーバーの図鑑集計（保持最大300件）による収集数です」
- 内容: 実装の現定義は、総数 = サーバーの保持最大300件 distinct（`material_name × enchant_key`）の `ownedCount` 合計（GOKUJO レアリティ行を除外）＋ won 極上景品行数（クライアント側で合算、専用フィールドなし）、一覧 = 直近30件ウィンドウの景品名×エンチャント名集計、である。§1.1/計画書 Q1 の「当選したことのあるユニーク景品一覧」は母集団と集計キーの両方が実態と異なり、§3.3 の「codex …＋収集ユニーク数」は wire フィールドが存在するような読みを与える。あわせてツールチップの「保持最大300件」は非極上分には正しいが、極上 won 分は `gokujo_wins` 永続行に基づき（`GachaCompanionBridge.java:937,1229-1231`）300 件上限の外にある点が不正確である。
- 根拠: 前回レポートでも設計メモ内部の齟齬（wire は「数」のみ・Q1 は「一覧」）を指摘しており、Fix-3 は実装側で定義を統一したが文書側は未更新のまま残った。
- 修正案: 設計メモ §1.1・§3.3 D-1 と計画書 Q1 に現定義（総数と一覧の分離、集計キーはサーバー側 material×enchant_key、極上 won は永続 wins 由来）を追記する。ツールチップは「保持最大300件の集計＋極上当選済み種数」のように分けて書く。

### CR-06 [P3] C-09 残存: 履歴・図鑑ステージが行構築を毎フレーム再計算する（任意修正のまま）

- 箇所:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/gacha/FuguGachaScreen.java:1411`（毎フレーム `collectUniquePrizes`）
  - 同 `:1415-1416`（図鑑選択時毎フレーム `buildCodexRows`）、`:1890`（ページ送り時も再構築）
- 内容: 前回 C-09 の任意修正案（snapshot の `eventId/seq` 変化時のキャッシュ）は未実施。件数は履歴 30・codex 行 〜16+収集分と小さく実害は限定的で、既存画面の毎フレーム描画作法とも一貫している。Fix-3 でサマリ行が 1 行増えたため再構築量は僅かに増えたのみで、退行ではない。
- 修正案（任意）: snapshot の `seq`/履歴・codex の同一性が変わった時だけキャッシュする。

---

## 確認済み（問題なし）

### C-01 解消: 収集数の統一（P1 対応）

- クライアント総数は `PureRules.codexCollectedTotal`（`FuguGachaScreen.java:191-220`）で、非 GOKUJO レアリティ行の `ownedCount` 合計 ＋ won 極上景品行数（各 1）とし、GOKUJO レアリティ行（景品 ID なし）は除外する。タイトル（`:1476-1479`「景品図鑑（収集 N種）」）とサマリ行（`:1672-1684`「収集済みユニーク景品 N種」）は同一のサーバー定義値を使い、一覧には別行として「直近30件から抽出した収集景品 N種」（`:1685-1694`）と明記してラベルを分けた。前回修正案 1 のとおりであり、同一画面内の二重定義は解消した。
- Fix-2 B-07 との整合: サーバー側 `countDistinctOwnedByRarity`（`GachaLedgerDb.java:5483-5499`）は GOKUJO 行を `gokujo_hit=1` のみに限定し、`buildCodexEntries`（`GachaCompanionBridge.java:1210-1244`）は景品行の `ownedCount=0`・`won` は `gokujo_wins` の id/label または直近履歴ラベルで証明する。クライアントは景品行を `ownedCount` ではなく `won` だけで数えるため、GOKUJO レアリティ行の `ownedCount=1`（本番記録ではヒット時 distinct=1）を除外することで二重計上を防ぎ、ミス行（PAPER/ハズレ placeholder）は総数に入らない。過小計上: 通常構成（レアリティ 11＋景品 4）では wire 上限に触れず、won 景品は保持 300 件から落ちても `gokujo_wins` 永続行で数え続けるため欠落しない（上限 64 での打ち切りは景品設定が 53 種超の異常構成時の既知の制約として `GachaCompanionBridge.java:1226` に明示）。
- 旧サーバー互換: B-279 末尾のない旧サーバーでは codex が空で総数は 0 になるが、`historyPresent=false` で履歴・図鑑タブ自体が隠れるため図鑑ページに到達しない。B-07 適用前の新サーバーに対しても GOKUJO レアリティ行を除外するクライアント側定義のため、ミス混入の `ownedCount` を総数に取り込むことはない。
- テスト: `FuguGachaScreenPureLogicTest.codexCollectedTotal*`（`:98-163`）が合算・景品行は won のみ・GOKUJO 行除外（大文字小文字含む）・null/空安全を固定し、`B279S2LedgerBridgeRecoveryTest.gokujoCodexCountsOnlyHitRows`（`:310-330`）がサーバー側の hit のみ集計を固定する。画面側の行ラベル自体（`buildCodexRows`）は Minecraft 型を含むため単体対象外で、ラベル分離はコード監査で確認した。

### C-02 解消: サーバー側 `GachaWireCodec` 末尾テスト

- `B279WireCodecTailTest`（`fugu-gacha/src/test/java/dev/fugu/gacha/B279WireCodecTailTest.java`）が実エンコーダ/デコーダで往復一致（`:108-122`）、`rerollFullCostMinor` の後に `historyPresent,history,codex,balanceOk,enchantMaxLevel,bandHints` が契約順で並ぶこと（`:93-106`）、旧サーバー形状での既定値（`:126-137`）、history 30/codex 64 の上限と負の `enchantMaxLevel` の 0 クランプ（`:140-160`）、およびデコード側の history 31/codex 65/負値 `enchantMaxLevel` の拒否（`:163-190`）を固定しており、前回修正案の範囲を満たす。ワイヤ自体の変更は Fix-3 には含まれず、互換破壊はない。

### C-03 部分解消: B-1 判定と SendResult 文言のテスト化

- B-1: `PureRules.echoMatches/pendingExpired/activeRarity/shouldClearPendingAfterSend`（`FuguGachaScreen.java:140-173`）が画面の実経路から呼ばれていることを確認（エコー解除 `:286-288`、保留判定 `:3095-3103`、送信失敗解除 `:3126-3129`、active 判定 `:3083-3087`）。`FuguGachaScreenPureLogicTest:24-62` が大文字小文字・空/null・2 秒ちょうど境界・時計逆行を固定しており、仕様を検証している。
- B-6: `GachaSendResultTest:17-41` が成功は OK のみ・失敗 4 種の日本語文言・5 値固定を検証し、画面側 `dispatchPaidAction:3139-3147` が `isOk()` でのみ音を鳴らし失敗時は `noticeJa()` を表示する経路をコード監査で確認した（実送信写像と B-5 は CR-01 のとおり残存）。

### C-04 解消: bot タイムアウト

- `AuctionGachaUiBotScenario.java:49-52` で `HARD_TIMEOUT_MS` が `180_000L` → `300_000L` に引き上げられ、理由（カット 11-13 挿入で順序 01-09,11,12,13,10 になったこと、ps1 既定 420 秒未満に収めること）がコメントに記録された。ps1 側に明示 `-TimeoutSec` が渡された場合はそちらが優先され、bot 側上限超過前に ps1 が落とす方向に fail-closed のままである。

### C-05 解消: 履歴読み取り失敗時の表示（Fix-2）

- `GachaCompanionBridge.java:921-945,957-963` で履歴読み取り失敗時に `historyLoadFailed=true` とし、`resolveHistoryPresent`（`:1118-1124`）により `historyPresent=false`（旧 UI）へ倒すようになった。`B279S2LedgerBridgeRecoveryTest:304-307` が真理値表を固定する。なお codex 読み取り失敗時のフォールバックは従来どおり「当選数 0 の帯行」表示のままで（`:940-944`、ログ出力あり）、履歴側のような非表示化はされていない点は観察として残る（DB 障害時のみの表示であり、データ損失にはつながらない）。

### C-06 解消: pending-aware な枚数取得

- 10 連クリック（`FuguGachaScreen.java:561-575`）は `activeSelectedRarity()` に対応する `PureRules.ticketCountFor` で枚数を決め、無効化・ラベル用の保持枚数（`:675-676,733-742`）とツールチップ（`:2498-2500`）も同一の pending-aware 計算に統一された。画面内に `selectedTicketCount()` への参照は残っていないことを grep で確認した。`FuguGachaScreenPureLogicTest:66-86` が大文字小文字一致と「別券種の枚数へのフォールバックなし」を固定する。

### C-07 解消（ヒント側）: 帯ヒントの片側潰れフォールバック

- `GachaSnapshot.java:692-696` で主帯・上振れのどちらか一方でも `max<=0` なら旧文言へ倒すようになり「主帯 Lv.0」表示を防ぐ。`GachaSnapshotFormatTest.bandHintFallsBackToLegacyWhenOneSideCollapsedToZero`（`:81-97`）が両側ケースを固定し、GOKUJO の全ゼロ帯が従来文言に倒れることも含めて検証している。図鑑行側の残存は CR-02。

### C-08 解消: stride・rows-top・footer-Y の定数共有

- `GachaLayoutMath.java:356-383` に `HISTORY_CODEX_PAGE_SIZE / ROWS_TOP_OFFSET / FOOTER_BOTTOM_OFFSET / FOOTER_H / STRIDE_MIN / STRIDE_MAX` と `historyCodexStride/RowsY/FooterY` を集約し、画面（`FuguGachaScreen.java:1388,1425-1428,1497`）と `FuguGachaLayoutTest.historyCodexPagerGeometryFitsStage`（`:412-455`）が同一ヘルパーを呼ぶことを確認した。テストは相対条件（rowsBottom ≦ footerY）に加え、360×226 では stride=9・rowsBottom=footerY の絶対値も固定しており、ヘルパー内部の式変更による静かな崩れも検知できる。ヘッダのトグル箱・フッタの幅は画面とテストで同一リテラル（36×12 / 42）のまま複製されているが、前回指摘の対象（歩幅式）を超える軽微な残存であり、今回の範囲では問題としない。

### テストの仕様適合（総括）

- 新規テストは純粋判定・文言・ワイヤ契約・幾何の各層で仕様を固定しており、画面の実経路がそれらの判定を呼ぶこともコード上で裏付けた（`PureRules` の各呼び出し箇所、共有ヘルパーの両側参照）。一方で画面統合そのもの（pending のフィールド遷移、ラベル文字列、ページ送り時の再構築）は、従来どおりコード監査の範囲であり、CR-01/CR-03 のとおり未テストの経路が残る。

---

## まとめ

- 判定: **PASS** / P0=0 / **P1=0** / P2=0 / P3=6
- P1 C-01 は解消した。総数はサーバーの保持最大300件集計（GOKUJO レアリティ行を除く `ownedCount` 合計＋won 極上景品行数）で統一され、B-07 の hit のみ集計と二重計上なく整合し、一覧は「直近30件から抽出した収集景品」と明記して分離された。C-02（サーバー側往復・順序・上限テスト）・C-04（300 秒）・C-06（pending-aware 枚数）・C-07 ヒント側・C-08（定数共有）も解消し、ワイヤ・旧サーバー互換・レイアウトへの退行は検出されなかった。
- 残件はすべて P3: B-5 テストと手順書マトリクスの不一致（CR-01）、図鑑行側の帯表示の `&&` 残存（CR-02）、収集一覧へのハズレ混入（CR-03）、GOKUJO 行「当選数 1」の見た目の不一致（CR-04）、設計メモ・計画書の旧定義とツールチップ文言（CR-05）、毎フレーム再構築の任意改善（CR-06）。
