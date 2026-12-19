# B-279 独立パトロール Patrol-C レポート（Companion 画面・プロトコル互換・検証手順）

- 日付: 2026-12-19
- 対象: ブランチ `feat/b279-gacha-overhaul`（基準 main `1d8c1192`、未コミット差分＋新規ファイル）
- 範囲: `fugu-companion-client`（Snapshot/ProtocolCodec/LayoutMath/Action・関連テスト）、`fugu-companion-fabric`（FuguGachaScreen/GachaNetworking/clientBot・レイアウトテスト）、`fugu-gacha`（GachaWireCodec・GachaCompanionBridge の snapshot 生成部）、`distribution`（real-client-test.ps1・b175/b248 シナリオ）
- 方法: Read-Only 静的監査。ビルド・テスト実行なし（単体結果は既存記録 `docs/audits/2026-12-19-B-279-unit-tests-summary.txt`＝2425 tests / failures=0 を参照）。契約正本は設計メモ §2.3/§3.2/§3.3 D-1/§3.4/§5/§6、計画書 §4 B-1〜B-11・D-1、UI 正本、`2026-12-19-B-279-verification-plan.md`。

## 判定

**FAIL**（P0=0 / **P1=1** / P2=3 / P3=5）

P1 は図鑑「収集ユニーク数」の定義が画面内で二重になっており、条件により同一画面で矛盾する（C-01）。他は契約適合を確認済みで、P2/P3 はテスト穴・タイムアウト整合・軽微な表示端ケース。

---

## 指摘一覧

### C-01 [P1] 図鑑の収集数が画面内で二重定義になり矛盾する（30 件ウィンドウ集計 vs 保持 300 件 distinct 集計）

- 箇所:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/gacha/FuguGachaScreen.java:1366`（タイトル「景品図鑑（収集 N種）」）、`:1557-1581`（収集サマリ行＋一覧）、`:1616-1636`（`collectUniquePrizes`）
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:5488-5508`（`countDistinctOwnedByRarity`＝保持最大 300 件を `material_name × enchant_key` で distinct 集計）
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaCompanionBridge.java:930-942`（codex の `ownedCount` は上記 300 件集計を投入）
- 内容: クライアントは S2C `history`（直近 30 件）から `itemNameJa × enchantNameJa` で再集計し、タイトルと「収集済みユニーク景品 N種」行・ユニーク一覧に使う。一方レアリティ行の「当選数 `ownedCount`」はサーバーが保持 300 件で distinct 集計した別定義。31 回目以降の抽選で古いユニーク景品が履歴ウィンドウから落ちると、レアリティ行の合計と収集数が食い違い（例: 合計 100 種／収集表示 12 種）、一覧からも消える（ツールチップ `:1563` に「直近30件から集計」と注記はあるが、タイトルとサマリ行自体は無限定表示）。
- 根拠: 計画書 §1 Q1「図鑑は … 自分の当選済みユニーク景品（景品名×エンチャント名で集計）」＋設計メモ §3.3 D-1「codex … ＋収集ユニーク数」。確定仕様の母集団は「当選したことのある景品」であって直近 30 件ではない。設計メモ内部でも wire codex は「数」のみ・Q1 は「一覧」と齟齬があり、実装は一覧を 30 件ウィンドウで代替したため、サーバー側の数（300 件集計）と衝突する二重定義になった。
- 修正案（いずれかで統一）:
  1. 収集数はサーバー側の定義を正とし、クライアントは `sum(ownedCount) + won な極上行数` を表示し、一覧は「直近 30 件の収集景品」と明記してラベルを分ける。
  2. サーバーが保持 300 件を母集団にユニーク一覧（景品名×エンチャント名）を codex に同梱する（上限内か件数設計が必要）。
  3. Q1 の解釈を「直近 30 件の範囲」と正式に改訂し、タイトル・サマリ行にも範囲を明記、レアリティ `ownedCount` の意味も合わせて揃える。

### C-02 [P2] サーバー側 `GachaWireCodec` の B-279 末尾 6 キーに往復テストがない

- 箇所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaWireCodec.java:676-729`（S2C 末尾エンコード）、`:818-823`（デコード取り込み）、`:838-940` 付近（parse 群）。`fugu-gacha/src/test` 内に `withB279Tail` / `balanceOk` / `bandHints` を使うテストは 0 件（grep 確認）。既存 `B248Wave0ContractTest.java:275-302` 等は B-248  snapshot の往復のみ。
- 内容: クライアント側 `GachaProtocolCompat4WayTest` がサーバー形状の手書き JSON でバイト順を固定しており、コード人工比較では両エンコーダのキー順・サブキー順・型は一致した。ただしサーバー側エンコーダ自体の出力順序・上限超過・負値破棄を固定するテストがないため、今後のサーバー側編集でミラーが静かに壊れても検知できない。
- 根拠: 設計メモ §3.4・§5「新旧 4 組互換テスト PASS」。4 組のうち新サーバー×新クライアントの実エンコーダ間一致はクライアント側手書き JSON 経由の間接確認のみ。
- 修正案: `fugu-gacha` 側に B-279 末尾入り snapshot の encode→decode 往復＋JSON キー順アサーション（`rerollFullCostMinor` の後ろに `historyPresent,history,codex,balanceOk,enchantMaxLevel,bandHints` の順）を 1 テスト追加。可能なら上限超過（history 31 件）と `enchantMaxLevel<0` 破棄もサーバー側で固定。

### C-03 [P2] B-1 券種切替ロック／B-5 画面遷移保留／B-6 SendResult に単体テストも撮影証拠もない

- 箇所:
  - B-1: `FuguGachaScreen.java:121-124,189-192,2967-3001`（`pendingRaritySelection`＋2 秒タイムアウト＋送信失敗時解除）
  - B-5: `GachaNetworking.java:56,107-145`（`pendingGachaOpen`＋tick ドレイン）
  - B-6: `GachaNetworking.java:169-190` 以降（`SendResult`）、`FuguGachaScreen.java:3008-3022`（`dispatchPaidAction`）
  - `fugu-companion-fabric/src/test` 内に上記シンボルへの参照は 0 件（grep 確認）。clientBot の新規カット 11/12/13 は履歴・図鑑・2 頁目のみで、B-1/B-5/B-6 のカットはない。
- 内容: ロジック自体はコード監査で設計どおりと確認（下記「確認済み」参照）したが、検証手順書 §6 マトリクスが B-1/B-5/B-6 を「主（単体）」としているのに、単体テストも実クライアント証拠も存在せず、未検証のまま完了条件に進むと「検証済み」と誤認され得る。特に B-1 は「保留中は有料系が無効」という経済操作に近いロックであり、回帰検知の仕組みがない。
- 修正案: (a) `SendResult` の分岐（not-actionable/locked/invalid/error→notice 文言）と B-1 の解除条件（エコー一致・2 秒タイムアウト・送信失敗）を、Screen/Networking から純粋ロジックを切り出して単体テスト化する。(b) 少なくとも検証記録では B-1/B-5/B-6 を「単体なし・コード監査のみ」と明記し、撮影カット追加は指揮官判断で。
- 備考: `GachaClientState` のロック自体は既存テストで担保されているが、B-279 追加分（pending 選択・pendingOpen・SendResult）は対象外。

### C-04 [P2] bot 側 `HARD_TIMEOUT_MS=180_000` が未調整のまま（ps1 既定 420 秒・フェーズ 3 追加・10 カットの順序変更）

- 箇所: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/AuctionGachaUiBotScenario.java:49`（180_000 未変更）、`:199-202`（11/12/13 を 10 の前に挿入）、`:620-690`（新規 3 フェーズ）。`distribution/scripts/real-client-test.ps1:51-55`（既定 300→420 秒）。
- 内容: 検証手順書 §1 が「180 秒を超える見込みなら C1 が引き上げること。D1 では編集不可のため未調整」と明記した依存が、C1 側で未解決（値も記録も変更なし）。追加 3 カット（各 2 tick 待ち＋スクリーンショット捕捉）と 10 カットの後方移動で所要は増える一方で、実効上限は bot の 180 秒のまま。遅い環境では ps1 の 420 秒に届く前に bot が hard-timeout で FAIL し、原因切り分けが ps1 側タイムアウトと混同され得る（FAIL 方向なので誤 PASS にはならない）。
- 修正案: `HARD_TIMEOUT_MS` を実測所要＋余裕で引き上げる（例 300_000）か、実測で 180 秒以内に収まる根拠を検証記録に残す。あわせてカット実行順が 01–09,11,12,13,10 になったこと（番号・意味は不変）は手順書の想定カット表と差分として記録する。

### C-05 [P3] 台帳読み取り失敗時、`履歴なし` なのに `historyPresent=true`＋空履歴になり「まだ履歴がありません」と誤表示する

- 箇所: `GachaCompanionBridge.java:923-928`（history 読み取り失敗時はログのみで空のまま）、`:955-956`（`withB279Tail(present, …)` で `present` をそのまま `historyPresent` に設定）。
- 内容: 台帳障害時にクライアントは空履歴タブを表示し、履歴が本当に無い場合と区別できない（codex はフォールバック行を作る `:940-942` が、history 側フォールバックはない）。問い合わせ時の切り分け材料が減る。
- 修正案: 読み取り失敗時は `historyPresent=false` に倒す（タブ自体を非表示にし、障害時も旧 UI で動作継続）か、失敗を表す行を codex/history に 1 件含める。

### C-06 [P3] まとめて 10 連の枚数取得だけ例外的に pending を見ない（`snapshot.selectedTicketCount()` 直読み）

- 箇所: `FuguGachaScreen.java:466-469`（クリック時に `snapshot.selectedTicketCount()` で枚数を決定し、対象券種は `activeSelectedRarity()`）。対照: 無効化判定は `:623` で同じ直読みの `held` を使用。
- 内容: 現在は pending 中ボタンが無効（`:628`）で、クリック時点では `snapshot.selectedRarity` と `activeSelectedRarity()` が一致するため実害はない。ただし「pending 中は active 側を見る」方針（B-1）からこの 2 か所だけ外れており、将来ショートカット等が追加された場合に旧券種の枚数で新券種を大量開封し得る潜伏不整合。
- 修正案: 枚数も pending-aware な券種で数える（`activeSelectedRarity()` に対応する `TicketStock.count`）よう統一。

### C-07 [P3] `rarityBandHintJaFromConfig` の端ケースで「主帯 Lv.0」と表示し得る

- 箇所: `fugu-companion-client/src/main/java/dev/fugu/companion/client/gacha/GachaSnapshot.java:692-700,706-709`。`mainMax<=0 && upsideMax<=0` のときだけ旧文言へ落とすため、主帯だけが (0,0)（サーバーの `clampBandEdge` で範囲外→潰れた新規設定）に潰れ上振れだけ残る設定では「主帯 Lv.0 / 上振れ Lv.N」と表示される。
- 内容: サーバー側 `toBandHint`（Bridge）が通常設定では潰れないため実害は設定ミス時のみ。既定同梱設定では発生しない。
- 修正案: 主帯・上振れを個別に判定し、片方だけ潰れている場合は旧文言フォールバック、または潰れた側は非表示にする。

### C-08 [P3] レイアウトテストが画面の歩幅式を複製しており、画面側変更を検知できない

- 箇所: `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/gacha/FuguGachaLayoutTest.java`（`historyCodexPagerGeometryFitsStage` が `stride` 式をテスト内再計算） vs `FuguGachaScreen.java:1314`。
- 内容: 360×226 で「rowsBottom == footerY」までタイトな設計（10 行×stride 9 がフッタに接する）のため、画面側で rowsY/stride/footer の式を変えると、テストは旧式のまま PASS し実レイアウトの重なりを見逃す。
- 修正案: 歩幅・フッタ位置の定数を `GachaLayoutMath` に寄せて画面とテストで共有する。

### C-09 [P3] 履歴・図鑑ステージが行ごとに codex 行を再構築する（毎フレーム再計算）

- 箇所: `FuguGachaScreen.java:1303-1306`（毎フレーム `collectUniquePrizes`＋条件付き `buildCodexRows`）、`:1760`（ページ送り時も再構築）。
- 内容: 件数は履歴 30・codex 行 〜46 件と小さく実害は限定的だが、60fps でラムダ/リストを毎フレーム確保する。既存画面も毎フレーム描画リストを持つため作法としては一貫している。
- 修正案（任意）: snapshot の `eventId/seq` 変化時にキャッシュする。

---

## 確認済み（問題なし）

### 観点 1: B-1〜B-11・D-1 UI

- **B-1（GUX03）**: `pendingRaritySelection` 投入→`selectRarity` 送信→`onSnapshotUpdated` でエコー一致時に解除、2 秒タイムアウトで解除（旧サーバー互換）、送信失敗時は即解除＋notice（`FuguGachaScreen.java:2984-3001`）。pending 中は購入×1/×5・未受取・再開・コイン/チケ/10連・確定・再抽選系がすべて無効化され（`:589-648,660`）、`activeSelectedRarity()` は pending を返す（`:2952-2960`）。スクロールなし画面での想定どおり。F8 クラシック経路（`:2635-2636`）のみ pending 中も送信可能だが、クラシック GUI は独自の券選択で有料系ではないため設計範囲内。
- **B-2（GUX04）**: サーバー notice をそのまま表示し、「開封完了」への差替は撤去済み（`:1115-1120`）。サーバー側も失敗時は outcomes を保持したまま notice のみ設定・成功時のみ outcomes/eventId 更新（`GachaCompanionBridge.java:729-745,760-784`）。ローカル通知（B-6）は期限付きで優先表示され、スナップショット更新でクリア（`:199,1111-1114`）。
- **B-3（GUX05）**: `pendingCountFor` が台帳オープン時は `countPendingDeliveries` 優先、失敗時は旧ストアへフォールバック＋ログ（Bridge `:1020` 付近・`pendingCountFor`）。snapshot 生成（`:827`）と CLAIM 残件数（`:584`）の両方で使用。クライアントは `snap.pendingCount()` を表示（Screen `:598-601`）。
- **B-4（GUX06）**: サーバーは `BalanceResult(ok, minor)` で成否を区別し失敗時は `balanceOk=false`（Bridge `playerBalance`。null provider/status/error/例外をすべて unavailable 化）。クライアントは「残高取得失敗」を表示し 0 表示にしない（Screen `:790-794`）。旧サーバー既定 `balanceOk=true`（§観点2）。
- **B-5（GUX07）**: 他カスタム画面表示中は `pendingGachaOpen` を立て、その画面が閉じた次 tick で開く（`GachaNetworking.java:107-145`）。コンテナ画面は従来どおり閉じて開く。`open=false` 受信時は pending をクリアしガチャ画面を閉じる（`:114-121`）。切断時クリア（`:147-153`）。ドレイン時も最新スナップショットは `GachaClientState` に保持済みのため画面生成時に読まれる。
- **B-6（GUX09）/SendResult**: 全送信口が `SendResult(OK/NOT_ACTIONABLE/LOCKED/INVALID/ERROR)` を返し（`GachaNetworking.java:169` 以降）、成功時のみ操作音、失敗時は日本語理由を notice 表示（Screen `dispatchPaidAction:3008-3016`、券種選択 `:2993-2999`）。`sendDurable` は送信前失敗時に inFlight をロールバックし、送信後失敗でも二重実行を防ぐ設計を維持（ロック解放漏れなし）。`GachaAction` 自体は未変更（diff 空を確認）。
- **B-7（EC87）**: 羊皮紙欄のコイン行は「コイン1回: ¥…（コモン）」固定で天井併記なし（Screen `:1868-1872`）。天井カウンターは券棚側に残置。
- **B-8（EC93/EC94）**: `formatCoins` の scale クランプを 0..4→0..6 に拡張（`GachaSnapshot.java:551-552`、テスト `GachaSnapshotFormatTest` あり）。排出目安は `rarityBandHintJaFromConfig` で実設定生成＋旧サーバー固定文言フォールバック（Screen `:1864,2565`、Snapshot `:686-704`）。
- **B-9（GUX10）**: 最小 360×226 維持・360 未満非対応をコードコメントに明記（Screen `:534-538`）。320 対応なし（非ゴールどおり）。
- **B-10/B-11（クライアント側）**: 履歴ツールチップは `HistoryEntry.upside/pity` 実値で「✦ 上振れ」「✦ 天井発動」を表示（Screen `:1689-1694`）。開封演出内ラベルはサーバー生成が正本という設計注記のとおりクライアント側に誤判定はない。
- **D-1 UI**: 3 タブ目「履歴・図鑑」は `historyPresent=true` のときのみ表示し、旧サーバーでは 2 タブ矩形が従来とバイト一致（`tabRect(i,2)` ＝従来式。テスト `twoTabRowIsUnchangedFromLegacy` あり）。`historyPresent` が落ちたらタブを GACHA へ戻す（`:196-198`）。履歴は 10 件/ページ・前/次ボタン（スクロールなし方針どおり）、図鑑はレアリティ 11 行＋極上 4 行＋収集行。ページ状態は履歴/図鑑で別保持し、範囲外はクランプ（`:1308-1313,1743-1768`）。ただし収集数の定義は C-01。
- **panel サイズ**: 360×226（stage 212×124）で 10 行がフッタに接する寸法ながら重なっていないことをテストが固定（C-08 のとおり式の共有が望ましい）。442×256 相当（896×512 論理）でもタブ 3 等分・残余を最終タブへ配分する規則が従来 2 タブと同一。

### 観点 2: プロトコル互換

- `FGC1`/`FGK1` とも version 1・magic 不変。S2C 末尾 6 キーの順序はサーバー側 `GachaWireCodec.java:676-729` とクライアント側 `GachaProtocolCodec.java:155-208` で一致（`historyPresent,history,codex,balanceOk,enchantMaxLevel,bandHints`）。サブオブジェクトのキー順・型（`enchantLevel:int`、`createdMs:long`、bool 群）も両側同一で、人工比較でバイト一致を確認。
- 旧サーバー（末尾なし）→新クライアント: `historyPresent=false`/`history=[]`/`codex=[]`/`balanceOk=true`/`enchantMaxLevel=0`/`bandHints=[]` の既定値をテストで固定（`b279OldServerWireDecodesToTailDefaults`）。
- 新サーバー→旧クライアント: 旧クライアントは未知キーを無視する前提で、末尾追加のみ・必須キー不変（両側の `requireCore`/`requireCoreFields` は B-279 差分なし）。上限は history 30 / codex 64 / bandHints 16 で両側一致し、超過・負値 `enchantMaxLevel` は両側とも破棄（例外→スナップショット破棄）で対称。最大フレーム 262,144B に対して末尾の最悪サイズ（30 件×名前類＋codex 64 件）でも余裕がある。
- FGK1（C2S）は両側とも差分なし。`GachaAction.java`（client）未変更を確認（git diff 空）。サーバー側 `GachaWireCodec` の nested `GachaAction` も無変更。
- 参考（既存・不変）: クライアント側 `requireCoreFields`（9 キー）とサーバー側 `requireCore`（10 キー、`open` を含む）は従来から非対称だが、両エンコーダが常に `open` を出すため実害はなく、B-279 でも不変。
- Bridge 生成部の契約整合: `historyPresent` は台帳オープン時のみ true、履歴は `listRecentPullHistory`（LIMIT 30、LedgerDb `:52,5463`）、codex は 11 レアリティ行＋極上 prize 行（上限 64 で打ち切り）、`bandHints` は全レアリティを実設定から生成し `enchantMaxLevel` でクランプ。履歴は本人の UUID でのみ検索され他プレイヤー分は混ざらない（プライバシー要件 §6-5 を満たす）。

### 観点 3: レイアウト・UI デザインシステム

- タブ 2/3 等分は同一式（`GachaLayoutMath.java:84-125` 付近）で旧 2 タブ矩形を完全維持。3 タブ時も重なりなし・右端一致・stage と非重複をテストが固定。
- 履歴/図鑑ページ・ページ送りボタン・トグルは stage 内に収まり、S_safe（stage 内側）を逸脱しない。クリック箱は毎フレーム生成し直し（クリア後に描画）、逆順優先でステージ側が先に当たる。
- 配色: 新規コードに生の ARGB リテラル追加なし（diff 確認）。ページ送り無効時は薄石 `DISABLED_BTN_BG`、選択タブは暖金ライン等、既存 `McUiPalette` トークンと石造り様式に準拠。ネオン表現の新規導入なし。テキストは暗ステージ上で影あり・明パネルで影なしの規則に従う。

### 観点 4: clientBot 撮影と実クライアントゲート

- 01–10 の番号・意味は不変。11=`11-gacha-history.png`／12=`12-gacha-codex.png`／13=`13-gacha-history-page2.png` が追加され（`AuctionGachaUiBotScenario.java:621-690`）、デモ注入＋2 tick 落ち着き＋カーソル退避の既存作法に従う。11/12 は `real-client-test.ps1` の `Test-B279AuctionGachaEvidence`（`11-`/`12-` プレフィックス必須ゲート、`summary.json` の `b279AuctionGachaEvidence` に記録し全体合否に接続）で fail-closed に担保される。13 は任意として記録のみ（手順書どおり）。他シナリオへの影響なし、明示 `-TimeoutSec` 優先も維持。
- 10（狭幅）は 11–13 の後段に移動したが、生成時に `triggerDemoMultiRevealForTest` がタブを GACHA へ戻すため撮影内容は不変。ただしデモ注入後の snapshot が残るため狭幅ショットのタブ列は 3 タブ表示になる（実新サーバーの状態とも一致）。
- タイムアウト整合の問題は C-04。

### 観点 5: ライブシナリオ追記

- b175: 既存 6 ステップの後に A-3 lore ステップを 1 件追加（`b175-gacha-reborn-core.mjs` 末尾）。実装（`GachaMenuGui.java:174-192`）の lore は「対象: <券種>（所持 N 枚）」＋「最大 M 枚を開封」で、シナリオの包含チェック（「まとめて開封」「対象」「5」）と一致。`clear` 後に common 5 枚を与えるため最適量産対象は common 5 枚で安定する（byte の取りこぼしなし）。既存ステップには手を入れていない。
- b248: B248-0 の必須テーブルに `gacha_pull_history`／`gokujo_prepare_attempts` を追加（移行失敗を早期 FAIL 化）、末尾に B279-1（履歴行が増えることのみを delta≥1 で確認）と B279-2（evidence なし `discard-corrupt-session` が `^ERR`）を追加。既存 B248-0〜12 の期待値は不変。実装照合: サマリー文言「まとめ開封 … ×10連」（`GachaPullService.java:3430-3435`、既存 B248-11 と同一パターン）、管理コマンドの evidence 空→`ERR EMPTY_EVIDENCE`（`GachaCommand.java:1051-1054`、応答形式 `ERR <CODE> …` でシナリオの `/^ERR\b/` に一致）。履歴記録呼び出しは各抽選経路に追加済み（PullService 内 `recordPullHistory` 複数経路を確認）で、B279-1 の前提と整合する。

### 観点 6: バグ・null・ロック

- 送信ロック: `sendDurable` の inFlight 取得後に送信失敗した場合は確実に `clearInFlight`（`GachaNetworking.java:290-301` 付近）。無効アクションはロック取得前に弾く順序に改善済み。pending 選択も送信失敗時に確実に解除。スナップショット末尾リストは null 安全（`copyCapped` が null→空、compact コンストラクタで各要素の文字列も null 安全化）。Bridge 側も null 行・null prize を skip。
- UI 状態: `historyPresent` 喪失時のタブ戻し、`dropPitiesPresent` 喪失時の戻し、ページ範囲クランプ、履歴空表示など、状態遷移の取りこぼしは確認できなかった（図鑑収集数の意味論を除く。C-01）。
- 例外の握りつぶし: 残高取得・履歴/codex 読み取りはすべてログ付きで握り、画面クラッシュにはつながらない（握り方の表示上の問題は C-05）。

---

## まとめ

- 判定: **FAIL** / P0=0 / **P1=1**（C-01 図鑑収集数の二重定義）/ P2=3 / P3=5
- P0: なし（データ損失・経済破綻・クラッシュに至る問題は検出されなかった）
- P1 の要約: 図鑑の収集数が「直近30件の再集計」と「保持300件の distinct 集計（ownedCount 合計）」で二重定義になっており、31 回以上の抽選で同一画面の数字が矛盾する。表示定義をどちらかに統一すること（C-01）。
- プロトコル互換（末尾6キー・バイト一致・既定値・上限・FGK1 不変）、B-1〜B-11 の主たる実装、D-1 のタブ/ページング、レイアウト寸法、UI パレット準拠、11/12 ゲート、b175/b248 追記の実装整合はいずれも設計どおりと確認した。残課題は C-02〜C-04 のテスト・手順整合と軽微な表示端ケース。
