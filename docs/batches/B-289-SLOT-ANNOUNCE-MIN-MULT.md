# B-289: スロット告知の最低倍率フィルタ（slot-announce-min-mult）

- **状態**: `CLOSED PASS`（2026-12-19 `main` 統合 `d6960aa3`・作業ブランチ `5b754bfb`・単体テスト 377 tests PASS（失敗・エラー・スキップ 0）・独立パトロール4体 PASS（P0/P1/P2=0）。実クライアント確認・2-Bot ライブテスト・実 Discord 送信・本番配備は未実施・別承認）
- **作成日**: 2026-12-19
- **ユーザー要望（2026-12-19）**: 「スロットのチャットだけ頻度落としたい」
- **関連**: [設計メモ](../audits/2026-12-19-B-289-slot-announce-min-mult-design.md) / [B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY](./B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY.md) / [B-279-GACHA-OVERHAUL](./B-279-GACHA-OVERHAUL.md)
- **作業ブランチ / worktree**: `feat/b289-slot-announce-min-mult` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b289-slot-announce-min-mult`（起点 `main` `a6d7721d`）
- **担当モジュール**: `fugu-gacha`, `docs`
- **注記**: 当初 B-288 を想定したが、別レーン `feat/b288-chat-input-enhancements` が B-288 を使用しているため **B-289** に採番（重複回避）。
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名は未接触／非出力。実 Discord 送信・外部サービス操作・本番配備は行わない。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。
- **並列注意**: 起点時点の調査は無競合の保証ではない。着工前と統合前に B-285/B-279/B-287 の最新対象版、未コミット差分、共有ファイルと通知・送出契約を照合し、統合候補で配線を確認する。不明・競合・既存Discordゲート欠落は当該着工／統合を止め、旧経路へ逃がさない。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| 絞り方 | **指定倍率以上の当選のみ告知**（指定倍率未満は全体告知しない） |
| 対象 | **Minecraft 全体チャット放送＋Discord 投稿の両方** |
| チケットボーナス告知 | **現行どおり残す**（Ultimate 以上） |
| 最低倍率 | **×12 以上** |
| 変更手段 | 設定キーで後から変更可能（既定 12） |

- ×12・両経路・Ultimate維持は提出元の回答記録に基づく仕様記載。本監査では値を変更しない。着工前に一次回答と対象版・SHAへの着工承認を別々に照合する。着工・試験・統合・CLOSED・配備・外部送信は文書返却で承認されない。

---

## 2. ゴール / 非ゴール

### ゴール
1. スロットのコイン当選について、全体チャット放送・Discord 投稿を **倍率が `slot-announce-min-mult` 以上の場合のみ** 行う。
2. `fugu-gacha/src/main/resources/config.yml` に `slot-announce-min-mult: 12` を追加し、設定で変更可能にする。
3. 欠落・型不正・1 未満は既定 **12** に正規化する（告知過多・全告知に戻さない）。
4. チケットボーナス告知（Ultimate 以上）はコイン告知の有無・倍率フィルタと独立して現行どおり残す。
5. 既存の `SlotAnnounce.afterSettle` 6 引数・7 引数シグネチャを維持し、最低倍率付き 8 引数オーバーロードを追加する。旧オーバーロードも既定 12 のフィルタを通す。
6. 判定・告知組み立てを純関数へ分離し、単体テストで境界・型不正・チケット維持・互換を固定する。

### 非ゴール
- 個人向け当選メッセージ、タイトル、`SlotFx`、`CasinoJuice`、`SlotReelGui`、`SlotOddsHubPanelProvider`、Companion `SlotView`、ジュース演出、オッズ表示の変更。
- チケットボーナス告知の条件・文言・`SlotMath.ultimateOrAbove` の変更。
- `SlotMath.HYPE_MULT`（8）、確率テーブル、賭け金、配当、経済数値、台帳、DB スキーマの変更。
- `DiscordSrvRelay` の宛先ルーティング・B-285 送出ゲート・`discord-announce-channel-id` の変更。
- 実 Discord 操作、本番サーバー・`pins.json`・本番 DB への変更、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の作業ブランチ編集。
- コイン告知専用の恒久OFFフラグは追加しない。51以上で全部抑止するのは現行最大50の場合のみ。

---

## 3. ロックした判断

1. **コイン告知条件**は `result.coinWin()` かつ `result.profitMultiplier() >= minMult`。`minMult` は 1 以上の整数、既定 12。×12 は含む（`>=`）。×10 以下は含まない。
2. **設定キー**は `slot-announce-min-mult`。受理型は `Byte`/`Short`/`Integer`/`Long` の1以上。欠落・型不正・1未満は12。受理範囲は1〜`Long.MAX_VALUE`（追加の業務上限なし）。51以上で全コイン告知を抑えるのは現行最大倍率50に限る。独立したOFF指定ではない。構文エラー等で設定自体を読めない場合を、読込済み設定の欠落・型不正の既定12と混同しない。
3. **既存設定／再読込**: 既存ファイルにキーが無ければ12。マイグレーション不要。宛先と最低倍率は、正式な再読込で検証・公開された同一設定世代から、精算ごとに1回、不変の組として取得する。設定参照自体が可変なら同一所有スレッド／原子的スナップショットで取り、更新途中の組を混ぜない。新値は再読込完了後の次回精算から。既存Discord送出時ゲートは別に維持する。
4. **適用範囲**: 倍率未満のコインは共通 `broadcast` を呼ばず、Minecraft全体チャット・Discord経路への呼出しはいずれも0。通過時は既存入口を1回呼ぶだけで、Discordの承認済み宛先・権限・世代等の既存ゲートが拒否すればMinecraftのみに留まる。両者の到達・同時成功・外部送信は保証しない。
5. **チケットボーナス**は `SlotMath.ultimateOrAbove` の現行条件のまま、コイン判定と独立に処理する。コインが ×12 未満でも Ultimate 以上チケットならチケット告知は出す。Epic 以下は従来どおり出さない。
6. **オーバーロード互換**: 6 引数・7 引数 `afterSettle` は維持し、内部で既定 12 を適用して 8 引数へ委譲する。本番唯一の呼び出し元 `SlotService.presentLedgerSettled` は `plugin.getConfig()` から読んだ設定値を 8 引数へ渡す。8 引数に 0/負数が直接渡されても 12 に正規化する。
7. **判定の純関数化**: `normalizeMinMult(Object)` / `normalizeMinMult(long)` / `readMinMult(ConfigurationSection)` / `shouldAnnounceCoin(long, long)` / `announcementsFor(...)` を `SlotAnnounce` に置き、`afterSettle` はリストを `broadcast` するだけにする。テストは Bukkit サーバー無しで判定・文言・順序・チケット維持を検証できる。
8. **変更ファイルを最小化**: `SlotAnnounce.java`、`SlotService.java`（ヘルパー追加＋呼び出し 1 箇所）、`config.yml`、テスト、計画書・設計メモ・検証記録・証跡のみ。`DiscordSrvRelay` その他は触らない。

---

## 4. 実装設計（詳細は設計メモ）

### 4.1 `fugu-gacha/src/main/resources/config.yml`
```yaml
# B-289: only slot coin wins with profit multiplier >= this value are broadcast (MC + Discord).
# Integral >= 1. Missing / invalid type / < 1 falls back to 12. Ticket-bonus shouts are unaffected.
slot-announce-min-mult: 12
```
- `slot-default-stake-minor` 付近または `discord-announce-channel-id` の直前に追加。

### 4.2 `fugu-gacha/src/main/java/dev/fugu/gacha/SlotAnnounce.java`
- 定数: `MIN_MULT_CONFIG_KEY = "slot-announce-min-mult"`、`DEFAULT_MIN_MULT = 12L`。
- `static long normalizeMinMult(Object raw)`: 整数型（`Byte`/`Short`/`Integer`/`Long`）かつ 1 以上のみ採用、それ以外は 12。
- `static long normalizeMinMult(long raw)`: 1 未満は 12。
- `static long readMinMult(ConfigurationSection config)`: null config → 12、`config.get(MIN_MULT_CONFIG_KEY)` を正規化。
- `static boolean shouldAnnounceCoin(long profitMultiplier, long minMult)`: `effective = normalizeMinMult(minMult)`、`profitMultiplier > 0 && profitMultiplier >= effective`。
- `record OutboundAnnouncement(Component rich, String plain)`（package-private）。
- `static List<OutboundAnnouncement> announcementsFor(String playerName, SlotMath.SpinResult result, long stakeMinor, long profitMinor, int scale, long minMult)`:
  - null/空白ガード → 空リスト。
  - コイン告知は `result.coinWin() && shouldAnnounceCoin(result.profitMultiplier(), minMult)` が真のときのみ1件。
  - チケット告知は現行ループ（`ultimateOrAbove` のみ）を独立に追加。
  - 不変リストを返す。
- `afterSettle` オーバーロード:
  - 6 引数（既存）→ 7 引数へ委譲。
  - 7 引数（既存、`AnnounceConfig`）→ 8 引数へ `DEFAULT_MIN_MULT` で委譲。
  - 8 引数（新規、`AnnounceConfig` の後ろに `long minMult`）→ null/空白ガード、`normalizeMinMult(long)`、`announcementsFor(...)` をループして既存 `broadcast` へ渡す。
- 公開送出の `broadcast` を変更しない。全体チャット／Discordだけを絞るため、抑止コインの既存サーバーログは同文・同レベルで1回を維持する。通知文の生成は共通化し、抑止時はローカルログだけ、通過時は既存 `broadcast` 内のログだけを使い重複させない。Discord未試行時に送信や設定の健全性を主張しない。

### 4.3 `fugu-gacha/src/main/java/dev/fugu/gacha/SlotService.java`
- `announceConfigOf` の隣に `static long announceMinMultOf(ConfigurationSection config)` を追加し `SlotAnnounce.readMinMult(config)` へ委譲。
- `presentLedgerSettled`（1353行付近）では同一不変設定組から `AnnounceConfig` と最低倍率を8引数へ渡す。宛先と最低倍率は、正式な再読込で検証・公開された同一設定世代から、精算ごとに1回、不変の組として取得する。設定参照自体が可変なら同一所有スレッド／原子的スナップショットで取り、更新途中の組を混ぜない。新値は再読込完了後の次回精算から。既存Discord送出時ゲートは別に維持する。

### 4.4 テスト（`fugu-gacha/src/test/java/dev/fugu/gacha/SlotAnnounceTest.java` 拡張、または同パッケージ追加テスト）
1. `normalizeMinMult(Object)` / `normalizeMinMult(long)`: 欠落・1・12・50・51・`Long.MAX_VALUE`・0・負数・`Long.MIN_VALUE`・文字列 `"1"`/`"12"`・Double `12.0`/`12.5`・Boolean・List・`Short`/`Byte`。
2. `readMinMult(ConfigurationSection)` と `SlotService.announceMinMultOf(...)`: `YamlConfiguration` で欠落→12、12→12、1→1、50→50、`"1"`→12、0→12、負数→12、null→12。同梱 `config.yml` にキーがあり 12 であること。
3. `shouldAnnounceCoin`: 既定 12 で ×2/×4/×8/×10 false、×12/×20/×50 true、0・負値 false。`minMult=1` で ×2 true、`minMult=8` で ×8 true/×4 false、`minMult=51` で ×50 false。`minMult=0`/負数は 12 に正規化され ×10 false/×12 true。
4. `announcementsFor`: ベル ×8 のみ→0 件、ダイヤ ×12→コイン 1 件（文面必須要素含む）、金 ×20・トーテム ×50→コイン 1 件、花火 ×10→0 件。ベル ×8＋Ultimate→チケットのみ 1 件、ハズレ＋Ultimate→チケット 1 件、金 ×20＋Ultimate→コイン＋チケット 2 件（順序固定）、ハズレ＋Epic→0 件。`minMult=1` で ×2→コイン、`minMult=51` で ×50＋Ultimate→チケットのみ。null/空白入力→空。
5. 6/7/8引数の署名を確認し、6/7引数から既定12への実委譲も検証する。隔離した偽の出力先で精算から既存通知入口まで通し、×10は両送出0・既存ログ1、×12は共通入口1、Discord拒否時はMinecraftのみ、Ultimate単独と順序、6/7引数の既定12への実委譲、再読込前後の同一設定組、個人通知・演出・台帳の不変を確認する。実Discord送信は行わない。
6. 全既存 `fugu-gacha` テストの回帰 + `:fugu-gacha:jar`。

---

## 5. レーン分割・実施手順

1. **指揮官**: 文書監査結果の確認後、一次回答、対象版・SHA、個別着工承認と競合なしを確認。未確認で着工しない。
2. **実装（`ember-max` 1 体、ファイル非重複）**: `SlotAnnounce.java` / `SlotService.java` / `config.yml` / テストを実装。自己検証禁止（実装後はビルド・テストを実行せず指揮官へ申告）。
3. **指揮官**: `:fugu-gacha:test :fugu-gacha:jar` を実行し、全テスト件数・失敗 0・BUILD SUCCESSFUL を記録。失敗時は `ember-max` へ修正委譲。
4. **独立パトロール（並列 4 体・Read-Only・新規セッション）**: `ember-patrol` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1（タイムアウト時は `general` 等で代替し事実記録）。観点: ①設定・型正規化・fail-safe ②告知判定・チケット維持・シグネチャ互換 ③テスト網羅・非ゴール遵守 ④`SlotService` 配線・文書整合。P0/P1=0、P2 は原則解消。
5. **証跡保存**: `docs/audits/2026-12-19-B-289-verification.md` と単体テストログを `docs/audits/2026-12-19-B-289-evidence/` に保存。
6. **承認**: 証跡を提示し、対象SHAのmain統合とCLOSEDの承認を別々に確認。実配信・配備はこの計画に含めない。
7. **統合・片付け**: 統合前に共有差分・実配線と既存ゲートを再照合。別承認取得後のみ統合し、統合後確認とCLOSED承認後に状態更新・片付け。

---

## 6. 受入条件・完了条件

### 受入条件
- [x] 既定12では×12・×20・×50だけコインの共通入口に進む。×2/×4/×8/×10は両経路を呼ばない。Discordの拒否は既存ゲート優先。
- [x] コイン告知を抑止した場合、MC・Discord の両方が送られない（`broadcast` 自体を呼ばない）。
- [x] チケットボーナス告知（Ultimate 以上）は、コイン倍率・当選有無に関係なく現行どおり出る。Epic 以下は出ない。
- [x] 正式な設定再読込完了後の次回精算から、同一世代の宛先・倍率を適用。欠落・型不正・1未満は12。
- [x] 既存 6 引数・7 引数 `afterSettle` シグネチャが残り、8 引数オーバーロードが追加されている。
- [x] `SlotService.presentLedgerSettled` の個人向け表示、FX、タイトル、`SlotView`、ジュース、オッズ、確率、配当、台帳に差分がない。
- [x] §4.4の偽出力先を含む全テスト実行（必須ケースをスキップしない）とjar成功を候補SHA付きで記録。
- [x] 独立パトロール（4 体）で P0=0 / P1=0。
- [x] 検証記録・証跡が `docs/audits/` に保存されている。

### 完了条件
- 受入条件と独立パトロールを満たし、別承認の統合と統合後確認、CLOSED承認を経て完了。実機・実Discord送信・配備とは区別。
- 未実施事項（実クライアント確認・実 Discord 送信・ライブテスト・本番配備）は証跡に「未実施」と明記する。推測を検証済み扱いしない。

---

## 7. 検証・証拠・未実施範囲

- 単体テスト: `JAVA_HOME=C:\fugu-work\tools\jdk-25`、`GRADLE_USER_HOME=C:\gradle-home-fugu` で `.\gradlew.bat :fugu-gacha:test :fugu-gacha:jar --no-daemon`。
- ライブテスト: 既存 `live-test.ps1` にスロット告知を発火・検証するシナリオがないため、本バッチでは実施しない（**未実施**と明記）。ゲーム内／実クライアントでの最終確認は必要に応じユーザーが検証スロットで行う。
- 実 Discord 送信・Webhook・外部サービス・本番配備: 未承認・未実施。
- 証跡: `docs/audits/2026-12-19-B-289-verification.md`、`docs/audits/2026-12-19-B-289-evidence/`（テストログ）。パトロール結果は検証記録に集約要約し、生ログは貼らない。

---

## 8. 文書監査・変更履歴

- 2026-12-19: 初版作成と文書修正。共通通知入口、ログ保存、設定世代、実配線の検証・承認条件を明文化。
- 2026-12-19: Dot 文書監査（受付 `e1325626…8bae90`）の修正版を反映し、ユーザー着工承認を取得。実装へ着手。
- 2026-12-19: `ember-max` 実装＋パトロール指摘修正、`:fugu-gacha:cleanTest :fugu-gacha:test :fugu-gacha:jar` 370 tests PASS（失敗・エラー・スキップ 0）、独立パトロール4体 PASS（P0/P1/P2=0）。候補 `8c88d23f`。検証記録は [2026-12-19-B-289-verification.md](../audits/2026-12-19-B-289-verification.md)。main 統合・CLOSED は別承認待ち。
- 2026-12-19: 最新 main `df2cdc48` をブランチへ取り込み（`d0b4dae6`、競合なし）後に再検証 52 suites / 377 tests PASS（失敗・エラー・スキップ 0）・jar 成功。ユーザー main 統合承認後に `main` へ統合（merge `d6960aa3`）、統合後確認・ユーザー CLOSED 承認を経て `CLOSED PASS`。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新・レーン片付け済み。
> 静的な文書修正版。以降の実施結果は検証記録に記載（未実施: 実クライアント確認・2-Bot ライブ・実 Discord 送信・本番配備）。
