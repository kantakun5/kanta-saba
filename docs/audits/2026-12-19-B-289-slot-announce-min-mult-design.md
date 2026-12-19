# B-289 設計メモ: スロット告知の最低倍率フィルタ（slot-announce-min-mult）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 対象バッチ: `B-289-SLOT-ANNOUNCE-MIN-MULT`
- 基準: `main` `a6d7721d`（worktree `wt-b289-slot-announce-min-mult` / branch `feat/b289-slot-announce-min-mult`）
- 種別: 実装前の設計メモ（**計画書 `docs/batches/B-289-SLOT-ANNOUNCE-MIN-MULT.md` が正本**。本書は現行コード調査と詳細設計）
- 注記: 当初 B-288 を想定したが、別レーン `feat/b288-chat-input-enhancements` が B-288 を使用しているため、本バッチは **B-289** に採番した（重複回避）。

---

## 1. ユーザー要望と確定仕様

### 1.1 要望（2026-12-19）
> 「スロットのチャットだけ頻度落としたい」

### 1.2 提出元回答記録上の仕様（対象版の一次回答・着工承認は別照合）
| 項目 | 確定内容 |
|---|---|
| 絞り方 | **指定倍率以上の当選のみ告知**（指定倍率未満の当選は全体告知しない） |
| 対象 | **Minecraft 全体チャット放送＋Discord 投稿の両方**（現行 `SlotAnnounce.broadcast` の 1 経路をまとめて抑制） |
| チケットボーナス告知 | **現行どおり残す**（`SlotMath.ultimateOrAbove`、Ultimate 以上） |
| 最低倍率 | **×12 以上** |
| 事後変更 | 設定キーで変更可能にする（既定 12） |

### 1.3 現行値と変更後（参考）
- `SlotMath.Symbol` のコイン倍率: APPLE ×2 / EMERALD ×4 / BELL ×8 / FIREWORK ×10 / DIAMOND ×12 / GOLD ×20 / TOTEM ×50。
- 既定 12 では、コイン告知は **ダイヤ ×12・金 ×20・トーテム ×50** のみ。リンゴ・エメラルド・ベル・花火は全体告知されない。
- 個人向けの当選メッセージ・タイトル・FX・Companion の `SlotView`・ジュース演出・オッズ表示は変更しない（「チャット（全体告知）」だけを絞る）。

---

## 2. 現行コード調査（2026-12-19 時点・`main` `a6d7721d`）

- `fugu-gacha/src/main/java/dev/fugu/gacha/SlotAnnounce.java`
  - `afterSettle(plugin, playerName, result, stakeMinor, profitMinor, scale)`（6 引数、30–40 行）は 7 引数へ委譲。
  - `afterSettle(..., DiscordSrvRelay.AnnounceConfig)`（7 引数、42–90 行）:
    - 53 行: `if (result.coinWin())` で無条件にコイン全体告知を `broadcast(...)`。
    - 69–89 行: `ticketBonuses` を回し、`SlotMath.ultimateOrAbove(rarity)` のものだけチケット告知。コイン告知とは独立。
  - `broadcast(...)`（99–107行）はMCの全体放送、Discordリレー呼出し、既存ローカルログの順。倍率未満のコインは共通 `broadcast` を呼ばず、Minecraft全体チャット・Discord経路への呼出しはいずれも0。通過時は既存入口を1回呼ぶだけで、Discordの承認済み宛先・権限・世代等の既存ゲートが拒否すればMinecraftのみに留まる。両者の到達・同時成功・外部送信は保証しない。
- `fugu-gacha/src/main/java/dev/fugu/gacha/SlotService.java`
  - 1337–1339 行: `static AnnounceConfig announceConfigOf(ConfigurationSection config)`（B-285）。
  - 1342–1360 行 `presentLedgerSettled`:
    - 1353–1360 行で `SlotAnnounce.afterSettle(plugin, online.getName(), result, pending.stakeMinor, payout, scale, announceConfigOf(plugin.getConfig()))` を呼ぶ（**唯一の本番呼び出し元**）。
     - 新値は正式な設定再読込の完了後、次回精算から。同一世代の組で取得する。
  - 1375 行以降の個人メッセージ・`SlotFx`・`CasinoJuice`・`eventSink` は告知とは別経路（変更しない）。
- `fugu-gacha/src/main/java/dev/fugu/gacha/SlotMath.java`
  - `SpinResult.coinWin()` は `profitMultiplier > 0L`（91–93 行）。
  - `HYPE_MULT = 8L`（22 行）。タイトル/FX 用の閾値であり、告知フィルタとは無関係（変更しない）。
  - `ultimateOrAbove` は既存のチケット告知判定（変更しない）。
- `fugu-gacha/src/main/java/dev/fugu/gacha/DiscordSrvRelay.java`
  - B-285 の宛先ルーティング＋送出ゲート。`readAnnounceConfig(ConfigurationSection)` は型付きで、非文字列を INVALID にする。**本バッチでは変更しない**。
  - 抑止時のコインはDiscordリレーを呼ばず、従来のローカルログのみ。INVALIDログがないことは宛先の有効性・送達証拠にならない。
- `fugu-gacha/src/main/resources/config.yml`
  - 10–18 行に `slot-*` 設定と B-285 の `discord-announce-channel-id: ""`。
  - `slot-announce-min-mult` は未存在。新規追加する。
- `fugu-gacha/src/test/java/dev/fugu/gacha/SlotAnnounceTest.java`
  - 既存の純関数テスト（`coinPlain` / `ticketPlain` / `stripSection` / `ticketDisplayLine`）と、`afterSettle` 6 引数・7 引数シグネチャの存在確認リフレクションテスト（48–79 行）。
- その他の `SlotAnnounce.afterSettle` 呼び出しはテストのリフレクションのみ。他モジュールからの呼び出しはない。

---

## 3. 実装設計

### 3.1 設定キーと型付き正規化（fail-safe）

`fugu-gacha/src/main/resources/config.yml` に追加:
```yaml
# B-289: only slot coin wins with profit multiplier >= this value are broadcast (MC + Discord).
# Integral >= 1. Missing / invalid type / < 1 falls back to 12. Ticket-bonus shouts are unaffected.
slot-announce-min-mult: 12
```

`SlotAnnounce` に設定定数・正規化 API を置く（案）:
- `static final String MIN_MULT_CONFIG_KEY = "slot-announce-min-mult";`
- `static final long DEFAULT_MIN_MULT = 12L;`
- `static long normalizeMinMult(Object raw)`:
  - 受け付けるのは **整数型の `Byte` / `Short` / `Integer` / `Long` のみ**。
   - 受理範囲は1〜`Long.MAX_VALUE`（追加の業務上限なし）。51以上で全コイン告知を抑えるのは現行最大倍率50に限る。独立したOFF指定ではない。構文エラー等で設定自体を読めない場合を、読込済み設定の欠落・型不正の既定12と混同しない。
  - `null`（欠落）、文字列（`"1"` / `"12"` を含む）、`Double` / `Float`（`12.0` 等）、`Boolean`、その他（リスト・マップ等）、および 1 未満（`0`・負数）はすべて **既定 12** に正規化する。
  - 理由: 型不正を「全告知（1 扱い）」に落とすと告知過多になるため、必ず既定 12 に倒す。型付き判定は B-285 の設定読込方針と整合。
- `static long normalizeMinMult(long raw)`:
  - `raw >= 1L` なら `raw`、それ以外は `DEFAULT_MIN_MULT`。8 引数 `afterSettle` に直接不正値（0/負数）が渡されても告知過多にしないための防御。
- `static long readMinMult(ConfigurationSection config)`:
  - `config == null` → `DEFAULT_MIN_MULT`。
  - `normalizeMinMult(config.get(MIN_MULT_CONFIG_KEY))`。既存サーバーの `config.yml` にキーが無い場合も欠落として 12 になる（マイグレーション不要）。
- `SlotService` に B-285 の `announceConfigOf` と対になるヘルパーを追加:
  ```java
  static long announceMinMultOf(ConfigurationSection config) {
      return SlotAnnounce.readMinMult(config);
  }
  ```
   呼び出し側は `presentLedgerSettled` で同一世代の不変設定組から8引数へ渡す。宛先と最低倍率は、正式な再読込で検証・公開された同一設定世代から、精算ごとに1回、不変の組として取得する。設定参照自体が可変なら同一所有スレッド／原子的スナップショットで取り、更新途中の組を混ぜない。新値は再読込完了後の次回精算から。既存Discord送出時ゲートは別に維持する。

### 3.2 告知判定の純関数化とオーバーロード

シグネチャ互換を維持しつつ、判定と組み立てを純関数に分離して単体テスト可能にする。

- 既存シグネチャ維持:
  1. 6 引数 `afterSettle(JavaPlugin, String, SpinResult, long, long, int)` — 互換維持。内部で 7 引数へ委譲（既定 12 が適用される）。
  2. 7 引数 `afterSettle(JavaPlugin, String, SpinResult, long, long, int, AnnounceConfig)` — 互換維持。内部で **`DEFAULT_MIN_MULT`（12）** を渡して 8 引数へ委譲。旧経路から呼んでも旧仕様の「全当選告知」には戻らず、既定 12 のフィルタが効く。
- 新規 8 引数:
  `afterSettle(JavaPlugin, String, SpinResult, long stakeMinor, long profitMinor, int scale, AnnounceConfig, long minMult)`
  - 既存の null/空白ガード（`plugin == null || result == null || playerName == null || playerName.isBlank()`）は維持。
  - `minMult` は `normalizeMinMult(long)` で正規化してから使う。
   - 公開対象だけ既存の `broadcast` へ。全体チャット／Discordだけを絞るため、抑止コインの既存サーバーログは同文・同レベルで1回を維持する。通知文の生成は共通化し、抑止時はローカルログだけ、通過時は既存 `broadcast` 内のログだけを使い重複させない。Discord未試行時に送信や設定の健全性を主張しない。
- 純関数 `static boolean shouldAnnounceCoin(long profitMultiplier, long minMult)`:
  - `long effective = normalizeMinMult(minMult);`
  - `return profitMultiplier > 0L && profitMultiplier >= effective;`
  - 既定 12 では ×12 以上のみ true。×0 や負値は false。`minMult` に 0/負数を渡しても 12 に正規化される。
- 告知リスト生成 `static List<OutboundAnnouncement> announcementsFor(String playerName, SlotMath.SpinResult result, long stakeMinor, long profitMinor, int scale, long minMult)`:
  - `record OutboundAnnouncement(Component rich, String plain)`（`SlotAnnounce` 内の package-private レコード）。
  - 入力不正（`result == null` / `playerName == null` / blank）なら空リスト。
   - コイン告知: `result.coinWin() && shouldAnnounceCoin(result.profitMultiplier(), minMult)` の場合のみ1件。文言・色・フォーマットは現行53–68行と同一。
  - チケット告知: 現行 69–89 行のループをそのまま分離し、`SlotMath.ultimateOrAbove(rarity)` のみ 1 件ずつ追加。**`minMult` やコイン当選有無に依存しない**（×8 当選＋Ultimate チケットはチケット告知のみ、×20＋Ultimate はコイン＋チケットの 2 件、ハズレ＋Ultimate はチケットのみ、Epic 以下は従来どおり非告知）。
  - リストは不変（`List.copyOf` 等）で返す。順序は現行どおりコイン→チケットの順。
- 8引数は公開対象のリストを既存 `broadcast` に渡す。倍率未満のコインは共通 `broadcast` を呼ばず、Minecraft全体チャット・Discord経路への呼出しはいずれも0。通過時は既存入口を1回呼ぶだけで、Discordの承認済み宛先・権限・世代等の既存ゲートが拒否すればMinecraftのみに留まる。両者の到達・同時成功・外部送信は保証しない。 全体チャット／Discordだけを絞るため、抑止コインの既存サーバーログは同文・同レベルで1回を維持する。通知文の生成は共通化し、抑止時はローカルログだけ、通過時は既存 `broadcast` 内のログだけを使い重複させない。Discord未試行時に送信や設定の健全性を主張しない。

### 3.3 実装シームとテスト（着工時詳細）

- `SlotAnnounce` に package-private の出力シームを置く:
  ```java
  interface AnnounceOutput {
      void broadcast(Component rich, String plain);
      void logLocal(String plain);
  }
  ```
  - 本番用 `productionOutput(plugin, announceConfig)` は `broadcast` で既存 `broadcast(plugin, rich, plain, announceConfig)` を呼び、`logLocal` で `plugin.getLogger().info(plain)` を呼ぶ。
  - 8 引数 `afterSettle` はガード後に `normalizeMinMult(minMult)` を確定し、内部コア `deliver(playerName, result, stakeMinor, profitMinor, scale, minMult, output)` を呼ぶ（宛先設定は `productionOutput` 側で捕捉する）。
  - 内部コアの挙動:
    1. コイン当選で `shouldAnnounceCoin` が true: 公開リストへ（`broadcast` が MC→Discord→ログを 1 回）。
    2. コイン当選で false: 公開リストへ入れず、`coinAnnouncement(...)` で作った同文面を `output.logLocal(plain)` で **1 回だけ** 記録する（MC 全体放送・Discord 呼び出しは 0、ログ重複なし）。
    3. チケット告知（Ultimate 以上）: `minMult`・コイン判定と独立に公開リストへ（`broadcast` 経由でログも 1 回）。
    4. 公開リストは `announcementsFor(...)` を唯一の組み立て元とし、コイン→チケットの順を維持、`List.copyOf` で不変。
  - テスト用 `deliver(..., AnnounceOutput fake)` で、×10 の両送出 0・ログ 1、×12 で `broadcast` 1・ログは `broadcast` 側のみ（重複なし）、Ultimate 単独・順序、偽出力で Discord 拒否相当（`broadcast` 内で MC のみ記録）でも再送・重複がないことを確認する。実 Discord 送信は一切行わない。
- 6 引数・7 引数の既定 12 への実委譲テスト: 記録用 `Server` プロキシを `Bukkit.server` 私有 static フィールドへ反射で直接設置し（`Bukkit.setServer` の Paper バージョンログ処理による失敗を回避）、`getLogger()` を上書きしたテスト用 `JavaPlugin` を用いて 6/7 引数を直接呼ぶ（`isEnabled()` は false で Discord 経路を試行しない）。×8 で全体放送 0・ローカルログ 1、×12 で全体放送 1・ログ 1 を確認する。設置できない場合はテスト失敗とし、フォールバックで通さない（必須ケースをスキップしない）。
- 設定スナップショット: `SlotService` に package-private `record AnnounceSettings(DiscordSrvRelay.AnnounceConfig discord, long minMult)` と `static AnnounceSettings announceSettingsOf(ConfigurationSection config)` を追加（`announceConfigOf(config)` と `announceMinMultOf(config)` を同じ `config` 参照から読む）。`presentLedgerSettled` は `AnnounceSettings settings = announceSettingsOf(plugin.getConfig());` の 1 回取得結果を 8 引数へ渡す。テストで同一 `YamlConfiguration` の変更前後・再読込相当（別 `YamlConfiguration` へ差し替え）で組が混ざらないこと、欠落/型不正/1 未満が 12 になることを確認する。
- 個人通知・演出・台帳の不変は、変更差分の確認と既存 `fugu-gacha` テスト全実行で担保する（`presentLedgerSettled` の 1375 行以降は差分なし）。

### 3.4 変更しないもの（非ゴール）

- チケットボーナス告知の条件・文言（Ultimate 以上、`TICKET_PAYOUT=3`）と `SlotMath.ultimateOrAbove`。
- `SlotService.presentLedgerSettled` の個人メッセージ、`SlotFx`、`CasinoJuice`、タイトル、`CasinoWireCodec.SlotView`、`eventSink`、ジャックポット処理。
- `SlotMath.HYPE_MULT = 8`、`SlotFx` の発火条件、`SlotReelGui`、`SlotOddsHubPanelProvider`、確率テーブル、賭け金、配当、台帳、DB スキーマ、経済数値。
- `DiscordSrvRelay` の宛先・既存送出ゲートは対象外。起点時点の調査は無競合の保証ではない。着工前と統合前に B-285/B-279/B-287 の最新対象版、未コミット差分、共有ファイルと通知・送出契約を照合し、統合候補で配線を確認する。不明・競合・既存Discordゲート欠落は当該着工／統合を止め、旧経路へ逃がさない。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない。統合後 main 側で更新）。
- 本番サーバー・`pins.json`・本番 DB/playerdata・`secrets/`・実 Discord 送信・外部サービス。

---

## 4. テスト計画（`fugu-gacha`）

既存 `SlotAnnounceTest` を拡張（または同パッケージに新しいテストクラスを追加）し、少なくとも以下を検証する。

1. **正規化 `normalizeMinMult(Object)`**:
   - `null` → 12、`Integer 1` → 1、`Integer 12` → 12、`Integer 50` → 50、`Long 51` → 51、`Long.MAX_VALUE` → `Long.MAX_VALUE`（上限なし）。
   - `0` / `-1` / `Long.MIN_VALUE` → 12。
   - 型不正: `"1"`（文字列）→ 12、`"12"` → 12、`12.0`（Double）→ 12、`12.5` → 12、`Boolean.TRUE` → 12、`List.of(12)` → 12。
   - 整数型 `Short` / `Byte` の 1 以上も受理。
2. **設定読込 `readMinMult(ConfigurationSection)`**:
   - `YamlConfiguration` でキー欠落 → 12、`12` → 12、`1` → 1、`50` → 50、キーに `"1"`（文字列）→ 12、`0` → 12、負数 → 12。
   - `null` config → 12。
   - 同梱リソース `config.yml` を読み込み、`slot-announce-min-mult` が存在し 12 であること。
   - `SlotService.announceMinMultOf(...)` が同じ結果を返すこと。
3. **境界判定 `shouldAnnounceCoin`**:
   - 既定 12: ×2 / ×4 / ×8 / ×10 は false、×12 / ×20 / ×50 は true、0・負値は false。
   - 設定変更: `minMult=1` で ×2 true、`minMult=8` で ×8 true・×4 false、`minMult=51` で ×50 false。
   - `minMult` に 0 / 負数 / `Long.MIN_VALUE` を渡しても 12 に正規化され、×10 false・×12 true（告知過多にならない）。
4. **告知リスト `announcementsFor`**（MC＋Discord 共通の送出単位）:
   - ベル ×8 のみ → 0 件（コイン告知抑止）。
   - ダイヤ ×12 → 1 件（コイン）。plain に `[スロット]`・プレイヤー名・`×12`・賭け金→配当が含まれる。
   - 金 ×20 / トーテム ×50 → 各 1 件（コイン）。×10 花火 → 0 件。
   - ベル ×8 当選＋Ultimate チケット → 1 件（チケットのみ、コインなし）。
   - ハズレ＋Ultimate チケット → 1 件（チケット、現行維持）。
   - 金 ×20＋Ultimate チケット → 2 件（コイン→チケットの順）。
   - ハズレ＋Epic チケット（Ultimate 未満）→ 0 件（現行維持）。
   - `minMult=1` でリンゴ ×2 → 1 件（コイン）。`minMult=51` でトーテム ×50＋Ultimate → チケット 1 件のみ。
   - `result == null`、プレイヤー名 null/空白 → 空リスト。
5. **シグネチャ互換**:
   - 6/7/8引数の署名に加え6/7引数の既定12への実委譲を確認。隔離した偽の出力先で精算から既存通知入口まで通し、×10は両送出0・既存ログ1、×12は共通入口1、Discord拒否時はMinecraftのみ、Ultimate単独と順序、6/7引数の既定12への実委譲、再読込前後の同一設定組、個人通知・演出・台帳の不変を確認する。実Discord送信は行わない。
   - `DEFAULT_MIN_MULT == 12`。
6. **回帰**: 候補SHAと紐付け、全回帰・必須ケースの実行、jarの成功を記録。過去のテスト件数は今回の実行証跡ではない。

---

## 5. 検証・完了条件・証拠

- 候補SHAと設定を固定した無外部送信のローカル検証を別承認後に実施。件数、失敗、スキップ、偽出力先の実配線結果、jar結果を記録。
- 独立パトロール: `ember-patrol` × 3 ＋ 異種 1 体（`opencode-go/subq-savant-1.4-free#max`、タイムアウト時は `general` 等で代替し事実記録）を並列・Read-Only で実施。観点は ①設定・正規化・fail-safe ②告知判定・チケット維持・互換 ③テスト網羅・非ゴール遵守 ④統合配線（`SlotService`→`SlotAnnounce`）と文書整合。P0/P1=0 を合格条件とし、P2 は原則解消。
- 証跡: 検証記録 `docs/audits/2026-12-19-B-289-verification.md` と単体テストログを保存（`docs/audits/2026-12-19-B-289-evidence/`）。チャット報告は要約のみ。
- ライブテスト・実機確認: 本変更は告知判定の純ロジックと設定読込のみで、既存 `live-test.ps1` にスロット告知を発火・検証するシナリオはない。Mineflayer 2-Bot での代替検証は行わず、**未実施**と明記する。実クライアントでの見た目・告知確認は必要ならユーザーが検証スロットで行う（別途）。実 Discord への送信は行わない。
- 保護対象非接触: 本番 `26.2 - コピー`、`pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名、実 Discord には触れない。

---

## 6. リスクと緩和

| リスク | 緩和 |
|---|---|
| 既存サーバーの `config.yml` に新キーが無い | 欠落は既定 12 に正規化。既存設定のままでも次回精算から ×12 以上のみになる |
| 型不正・0・負数で過剰告知になる | 読込済み設定の無効値は既定12。正しい設定では1〜Long.MAX_VALUEを保持 |
| 旧 6/7 引数呼び出しでフィルタが抜ける | 旧オーバーロードも既定 12 の 8 引数へ委譲。本番唯一の呼び出し元は設定値を渡す |
| 片方だけ抑止される・通過を送達と誤認する | 閾値で両方の公開経路を抑止。通過時のDiscordは既存ゲート次第。実配信は検証外 |
| チケット告知まで消える | チケットループは `minMult`・コイン結果から独立。Ultimate 以上維持をテストで固定 |
| 文書・実装・承認の混同 | ×12・両経路・Ultimate維持は提出元の回答記録に基づく仕様記載。本監査では値を変更しない。着工前に一次回答と対象版・SHAへの着工承認を別々に照合する。着工・試験・統合・CLOSED・配備・外部送信は文書返却で承認されない。 起点時点の調査は無競合の保証ではない。着工前と統合前に B-285/B-279/B-287 の最新対象版、未コミット差分、共有ファイルと通知・送出契約を照合し、統合候補で配線を確認する。不明・競合・既存Discordゲート欠落は当該着工／統合を止め、旧経路へ逃がさない。
> 静的な文書修正版。実装・試験・配備・外部操作はしていない。
