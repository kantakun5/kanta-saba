# B-288 独立パトロール A 再パトロールレポート（複数行入力・EditBox Mixin・描画/座標）

- 日付: 2026-12-19
- 担当: B-288 独立パトロール A・再パトロール（Read-Only、自己検証なし）
- 対象:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatMultilineText.java`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/EditBoxMixin.java`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/MultilineChatAccessor.java`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatInputEnhancements.java`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ChatScreenMixin.java`（read-only）
  - `fugu-companion-fabric/src/client/resources/fugu-companion.client.mixins.json`
  - `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/ChatMultilineTextTest.java`
  - 前回レポート `docs/audits/2026-12-19-B-288-patrol-A.md`、`docs/audits/2026-12-19-B-288-L1-impl-report.md` §6、計画書 `docs/batches/B-288-CHAT-INPUT-MULTILINE-AND-IMAGE-PASTE.md`
- 基準 HEAD: main `acc21ffb` 起点、ブランチ `feat/b288-chat-input-enhancements`（対象ファイルは未コミット差分のまま＝前回と同条件。`git log` で `acc21ffb` を確認）
- 検証方法: 静的コード読取り＋grep のみ（Gradle・テスト実行・実クライアントなし）。指揮官確認済みの統合結果（86 suites / 610 tests PASS、`ChatMultilineTextTest` 24 件）は前提として引用し、本監査では再実行していない。

## 結論

**VERDICT: PASS**

`P0=0 / P1=0 / P2=3 / P3=5`

- [P1 A-1] は解消を確認した。`horizontalStart` の終端が `ceilToBoundary` へ変わり、契約（境界・`start <= cursor`・`width(substring(start,cursor)) <= innerWidth` または `start == cursor`）がループ不変条件と ceil の性質から導かれる。描画側・クリック側・IME 位置はいずれも同じ開始列を使うため、カーソルが内幅内に収まる整合が回復している。
- 修正に起因する新規 P0/P1 はない。既存の正確値テストは残り、緩められた期待値は確認されなかった（変更は旧誤期待値 `2→4` のみで、不変条件テストは追加）。
- 残存 P2 は前回の A-2／A-3／A-4 の 3 件で、いずれもコード上据置きかつ L1 レポート §6 に既知制限として正直に記録されており、昇格理由はない。P3 は A-5／A-6／A-8／A-9 と、A-10 の残存分（inner<=0 の契約例外の未明記を含む）の 5 件。A-7 は文書化として解消。

## [P1 A-1] 解消確認の根拠

### 修正本体と契約

- `ChatMultilineText.java:326-342` の `horizontalStart` は、終端で `ceilToBoundary(s, start)`（341行）を返す。旧 `return floorToBoundary(s, start)` は残存していない（grep で `horizontalStart` 内の return は ceil のみを確認。ファイル内の他の `floorToBoundary` は選択範囲の外側拡張151行・上下移動198,207行・単語選択217行・カーソル列の floor331行・`columnAtPixel` の防御358行であり、いずれも意図的で A-1 の経路ではない）。
- Javadoc（319-324行）に契約が明記された: 戻り値はサロゲート境界で `start <= cursor`、かつ `width(substring(start, cursor)) <= innerWidthPx` を満たすか、単一グリフ超過時 `start == cursor`。幅の単調性前提は317行に明記。
- 証明スケッチ: ループ（335-338行）は不変条件「`width(substring(start, cursor)) <= inner`（初期 `start == cursor` は幅0）」を保ちながら 1 char ずつ左へ寄せる。ceil は、開始位置がペア内部（高位の次）にあるときだけそれをペア終端へ寄せるため、カーソル（331行で floor 済みの境界で、開始位置より左にはなり得ない）を超えることはなく、`start <= cursor` が保たれる。ceil 後の窓は ceil 前の窓の接尾辞であり、単調性前提の下で幅は内幅以下に収まる。単一グリフ自体が内幅超過の場合はループが動かず `start == cursor` のまま（境界済みなので ceil は不変）。

### 境界ケース

- ペア内部のカーソル列: 331行の floor でペア頭へ寄ってから計算するため、戻り値は floor 後のカーソル基準で契約を満たす。テスト `ChatMultilineTextTest.java:331`（カーソル列7→floor 6）が固定。
- `start` がペア終端を超えるケース: なし。上記証明のとおり ceil 結果は floor 済みカーソル以下。不変条件テストの `start <= flooredCursor` 検証（349-351行）が固定する。
- 単一グリフ超過: `ChatMultilineText.java:335-341` の無移動経路で `start == cursor`。テスト324-325行（`W` 幅3・内幅2、`😀a` 内幅1）が正確値で固定し、不変条件側でも337-338行が検証。
- 負値・行長超過のカーソル列: `floorToBoundary`→`clampOffset`（101-104,116-119行）で `[0, length]` へクランプされ、0 なら早期 return（332-334行）。
- `innerWidthPx <= 0`: 330行で `max(0, ...)` のうえ早期 return 0（テスト316行が固定）。ただしこの場合、契約文（319-324行）の「幅が内幅以下、または `start == cursor`」はカーソル>0 で破れる（例外として明記されていない）。修正前から同一の挙動であり、チャットメイン入力（画面幅基準で幅が確保される）で内幅0へ到達する現実味は低く、カーソル描画自体が幅0では成立しない退化ケースのため P1 へは昇格させず、P3（A-10 残存）へ集約する。新規混入ではなく既存境界の文書化漏れ。

### 描画・IME・クリックとの整合

- 描画: `EditBoxMixin.java:248` が `horizontalStart` の開始列を使い、`176` 行の `plainSubstrByWidth(lineText.substring(startCol), innerWidth)` は、契約によりカーソルまでの接頭辞が内幅内に収まる（または開始列＝カーソル）ため、`196` 行の `cursor <= visEnd` を満たすようになった。単一グリフ超過時も `visStart == cursor` で等号成立し、`198` 行のカーソル X＝行頭となり、挿入バー（223-224行、内幅でクランプ）・IME 位置（229-231行の `cursorX`）が左端に正しく出る。
- クリック: `EditBoxMixin.java:274-280` が描画と同一ヘルパー（`fugu$lineScrollStart`）の開始列で `columnAtPixel` を呼ぶ。開始列がペアを割らないため、右端クリックが末尾コードポイント手前に着地する旧症状は解消される。`columnAtPixel` は358行で開始列を floor（境界済み開始列では不変）、365行でコードポイント単位に進み、282行で最終 floor しており、ペア内部へ着地しない。
- 補足（前提の明記）: 描画側の `cursor` は生の `cursorPos`（148行、未 floor）。`horizontalStart` 内の floor（331行）は窓計算の基準であり、`Editable` のカーソルが通常コードポイント境界上にある前提（バニラの左右移動・本機能の挿入/クリック/上下移動はいずれも境界化済み）で整合する。カーソルがペア内部になる経路は静的読取りでは見当たらなかった。

### テストの実質

- 旧誤期待値は `ChatMultilineTextTest.java:322` で `4` へ修正され、理由コメント（319-321行）が契約違反の経緯を残す。同一テスト内の他の正確値（311-318,324-325行）は据置きで、期待値の緩みはない。
- 不変条件テスト `horizontalStartAlwaysSatisfiesWindowInvariant`（328-340行）＋ヘルパー `assertHorizontalWindow`（342-357行）は、境界性（346-348行）・範囲（349-351行）・幅条件または `start == cursor`（352-356行）を 10 ケースで検証し、追加テストとして実質を伴う（正確値テストの置換ではない）。
- `@Test` 件数は grep で 24 件を確認（前回20件＋A-1不変条件1件＋A-10追加3件）。実行結果自体は指揮官確認済みの統合結果を前提とし、本監査では再実行していない。

## 修正に伴う新規指摘

- 新規 P0/P1: なし。変更範囲は `ChatMultilineText.horizontalStart` の終端1行＋Javadoc、`ChatMultilineTextTest` の期待値修正とテスト追加、`normalizeForSend` の Javadoc／テスト名の明確化（L1 レポート §6、140-156行）に限られ、`EditBoxMixin` 側の呼出し（248,251-252行）は契約の回復により無変更で整合する。
- [P3 A-10 残存に集約] `innerWidthPx <= 0` の契約例外が Javadoc に明記されず、不変条件テストのケースにも含まれない（326-342行の契約文と316行のテスト期待値の間の不整合）。動作は修正前と同一で実害経路は確認できないため P3 とする。
- [P3 A-10 残存] `horizontalStart` の null 行／null 幅関数、負値・行長超過カーソル列の直接テストは追加されていない（クランプ経路は116-119行と他テストで間接的に固定）。IME 変換中キー到達性と縦ドラッグの窓外選択はヘッドレス範囲外のまま、計画書 §4 の実機手順（107-109行）にも明示項目としては残っていない。

## 前回 P2 の再評価（据置き・昇格なし）

- [P2 A-2] 縦ドラッグで可視窓外の行を選択できない: `EditBoxMixin.java:269-271` のスロットクランプ据置き。L1 レポート156行が対象外・既知制限と明記。A-1 修正は横スクロールのみで影響せず、データ消失・誤送信にはつながらないため P2 のまま。
- [P2 A-3] Up/Down がコマンド候補・絵文字候補の候補めくりを横取りする: `ChatInputEnhancements.java:121-122,138-157` 据置き（端・単一行では148-151行で従来経路へフォールバック）。L1 レポート155行が未修正の制限として明記済み。製品判断事項として残存し、P2 のまま。
- [P2 A-4] ポップアップ重なりとコマンド候補 X: `EmojiPickerLayout.java:162,215`（画面下端固定）、`VoiceUiLayout.java:93`（単一行基準）据置きを確認。L1 レポート156行に既知制限として明記済み。機能自体は死なないため P2 のまま。

## 前回 P3 の対応状況

- [P3 A-7] 解消（文書化）: `normalizeForSend` の Javadoc（377-385行）が「バニラ同等」から近似である旨（NBSP 写像・末尾高位サロゲート切捨ての差異）へ明確化され、テスト名も `normalizeForSendApproximatesVanillaWhitespaceCollapse`（373行）へ改名。grep で製品コードからの呼出しはなく（定義386行とテストのみ）、送信はバニラ委譲のまま。
- [P3 A-10] 部分対応: 未カバー境界の純ロジック分3件が追加された（単語選択の端・ペア内部218-226行、挿入の範囲外クランプと `maxLength<=0` の256フォールバック228-248行、`lineHeight<=0` フォールバックと極端 delta の安全性250-256行）。残存分は上記「新規指摘」参照。
- [P3 A-5] 据置き: bordered／centered 入力欄での描画差（156行の `baseX`、スプライト未再現）は現行登録対象（チャットメイン入力）では不発のまま。
- [P3 A-6] 据置き: カーソル列は UTF-16 char 単位（139-143行）。BMP 中心の利用では影響なし。
- [P3 A-8] 据置き: カーソル描画の1px差・末尾アペンドグリフ省略（220-225行、`extractInsertCursor` 常時使用）。
- [P3 A-9] 据置き: ダブルクリック単語選択と Ctrl+矢印／削除での単語境界定義差（210-237行とバニラ `getWordPosition` の使い分けなし）。

## 前回 PASS 範囲の退行確認

- [x] `@Shadow` フィールド群と `applyFormat`: `EditBoxMixin.java:41-85`（`font` final 43行、`value`/`cursorPos`/`highlightPos`/`focusedTime`/`textColor`/`textColorUneditable`/`textShadow`/`invertHighlightedTextColor`/`bordered`/`isEditable`/`hint`/`suggestion`/`preeditOverlay`、`applyFormat` protected abstract 85行）は前回チェックリストと同一。
- [x] アクセサ: `MultilineChatAccessor.java:17-30`（`value` getter/setter、`highlightPos`、`maxLength`、`onValueChange` Invoker）同一。
- [x] 注入記述子: `extractWidgetRenderState`（92行）、`onClick(Lnet/minecraft/client/input/MouseButtonEvent;Z)V`（106行）、`onDrag(Lnet/minecraft/client/input/MouseButtonEvent;DD)V`（126行）同一。
- [x] Mixin 登録: `fugu-companion.client.mixins.json:21`（`EditBoxMixin`）、`:31`（`MultilineChatAccessor`）登録済み。
- [x] 他 EditBox への分離: 有効化ガード（98,111,132行）＋ `ChatInputEnhancements.java:32-38` の `WeakHashMap` レジストリ、本登録は `onChatInit`（46行）のみ。
- [x] 初期化順序: `ChatScreenMixin.java:37-55`（絵文字40行→複数行46行→音声51行）同一。幅不変のレイアウト同期は `ChatInputEnhancements.java:57-72`（Y/高さのみ更新）。
- [x] 背景・レイアウト追従: `ChatInputEnhancements.java:84-101`（単一行は早期 return、複数行は `fill` 100行）、`onEdited`（75-77行）と描画 HEAD の両方で `syncLayout`。
- [x] `removed` 解除: `ChatScreenMixin.java:66-83`（79行で `onChatRemoved`）。解除漏れでも `WeakHashMap` のため残留しない点も同一。

## 未確認・限界

- Gradle・単体テストの再実行なし（担当制約）。`ChatMultilineTextTest` 24 件を含む統合結果は指揮官確認済みの引用であり、本監査での独立再実行結果ではない。
- 実クライアント未実行: IME 変換中の Shift+Enter／Ctrl+V の到達性、実フォント幅（`Font.width`）での窓計算（特にループ測定時に現れる単独 low surrogate 部分文字列の幅は、317行の単調性前提の下でのみ契約が閉じる）、縦ドラッグの手触りは静的検証では断定できない。L2 シナリオと独立 Visual QA での確認が残る。
- Mixin の実適用（`applyFormat` シャドウの可視性差異、アクセサ生成、注入の厳密一致）は前回同様、javap 照合の範囲を据置きとし、コンパイル・起動での最終確認は統合側に委ねる。
- 本再パトロールでは実フォントの `plainSubstrByWidth` のコードポイント境界処理を前提としており、実機での絵文字長行末尾編集の目視確認は未実施である。
