# B-279 独立パトロール Patrol-A（サーバー本体 S1）レポート

- 対象: `feat/b279-gacha-overhaul` 未コミット差分（基準 main `1d8c1192`）のうち S1 担当範囲
- 契約正本: `docs/audits/2026-12-19-B-279-gacha-design.md`（§3.1 パッケージ A、§3.2 B-10/B-11 サーバー側、§3.3 D-2/D-3/D-4/D-5(S1側)/D-7/D-8、§3.5 設定検証）
- 実施方法: Read-Only 静的巡回（差分と現行ファイルの読解のみ）。ビルド・テスト実行はパトロール規約により未実施

## 判定

**PASS**（P0=0 / P1=0）

| 深刻度 | 件数 |
|---|---|
| P0（データ損失・経済破綻・クラッシュ等） | 0 |
| P1（契約違反・明確なバグ・セキュリティ穴） | 0 |
| P2（軽微な不整合・多層防御不足・テスト不足） | 6 |
| P3（改善提案） | 6 |

P2/P3 は次回改修で吸収すべき項目であり、データ損失・二重課金・明確な契約破壊に直結する問題は確認されなかった。

---

## 指摘一覧

### A-01（P2）再履行プロモート後に失敗すると状態が凍結へ戻らない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:4802-4829`（プロモート）、`:4830-4897`（各分岐の失敗戻り）
- 内容: `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` を `CHARGE_CONFIRMED_PENDING_FULFILL` へ昇格した後、未対応 `action_kind`・破損セッション・履行 TX 失敗などで `false` を返すと、行は `PENDING_FULFILL` のまま残る。メソッドコメント（`:4748-4749`「attempt keeps its frozen state」）および設計 §3.3 D-5「失敗時は従来の凍結状態を維持」と食い違う。
- 根拠・影響範囲: 次回起動時の stage3a で再凍結されるため自己回復し、完了行チェック＋履行 TX 内 CAS（`GachaLedgerDb.java:4396-4412`）で二重履行は防がれる。したがって P1 ではなく状態機の不整合（P2）とした。同一実行中に再呼出されるとプロモート済み状態で再試行される点も、凍結維持の契約と異なる。
- 修正案: 昇格後に失敗した場合は `PENDING_FULFILL → UNFULFILLED_FROZEN` へ CAS で戻す（成功時のみ昇格を確定）。または台帳側で両状態を履行 TX が受け付けるようにし、昇格自体を不要にする。

### A-02（P2）ログイン復旧の履行経路にセッション/破損ガードがない

- 場所: `GachaPullService.java:5106-5148`（単発）、`:5150-5193`（一括）、`:5195-5229`（極上）
- 内容: `fulfillRecovered*` は `sessions.get(playerId) != null` / `sessions.isCorruptSession(playerId)` を確認せず `fulfillConsumption` を実行する。単発経路はセッション行を upsert するため、既存セッションや破損行（A-5 で管理コマンドまで凍結すべき行）を上書きし得る。`refulfillCoinSessionFromRecovery`（`:4902`）には同ガードがあり非対称。
- 根拠・影響範囲: 未解決消費（RESERVED/FROZEN）は新規抽選をブロックするため、通常は既存セッションと同時存在しない。到達確率は低いが、A-5「破損セッションは証跡付き管理コマンドのみ削除」の多層防御として不足する。
- 修正案: 3 経路とも冒頭で既存セッション/破損を確認し、存在すれば `false`（凍結維持）で返す。`CONSUMPTION_UNKNOWN_FROZEN` から `RESERVED` へ昇格した後の失敗時は再凍結（`refreezeConsumptionAfterRecoveryFailure` は既存）を通すこと。

### A-03（P2）`GachaSessionStore.put` が破損マーカーを自動消去する

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaSessionStore.java:229-236`（`put`）、`:339`（`take`）
- 内容: `put` が台帳へ upsert した直後、`session.prize() != null` を理由に `corruptSessionPlayers.remove(...)` する。設計 §3.1 A-5 および計画書 §3 は「破損セッションの削除は証跡必須の管理コマンドのみ」と定めており、通常の保存経路での自動消去は契約に反する。`take`（現在は呼出しなし）も同様に無条件で消去する。
- 根拠・影響範囲: 現在の `put` 呼出しは `beginSession`（無料スピン付与時）のみで、破損プレイヤーが到達する現実経路は乏しい。そのため P2 とした。ただし公開 API 自体が契約を破るため、将来の呼出し追加で静かに破損行が上書きされる余地が残る。
- 修正案: `put` ではマーカーを消さず、`refreshCorruptSessions()` による行再読でのみ解除する。`take` は削除確定操作であることを明記するか、マーカー解除を呼び出し側（管理コマンド）に寄せる。

### A-04（P2）enchantLabel フォールバックで他 namespace のエンチャント解決が残存する

- 場所: `GachaPullService.java:4451-4467`（`resolveSessionEnchant`）、`:5321-5324`（`enchantComponent`）、`GachaSessionStore.java:532-535`（`defaultRebuildPrize`）
- 内容: 正規キー（`enchantKey`）が解決できない場合、bare な `enchantLabel` を `minecraft:<label>` として解決し直す。たとえばカスタム `custom:sharpness` のセッションで当該エンチャントが未登録の場合、保持リール再抽選（ITEM/LEVEL）や再構築で `minecraft:sharpness` に置き換わり、EC90/D-4 の「完全一致のみ・解決不能は失敗」契約に反する。
- 根拠・影響範囲: 現行プールはレジストリ全件（`GachaPrizePool.java:65-68`）であり、カスタム namespace エンチャントが理論上入り得る。旧 bare キー行（`enchantKey` 自体が bare）の互換は第 1 段の正規キー解決で既に賄えるため、この第 2 段は互換上必須ではない。
- 修正案: label フォールバックは `enchantKey` が blank の場合のみ許可し、非 blank の正規キーが未解決なら `null`（再抽選は失敗・返金、再構築は破損凍結、表示はフォールバック文言）を返す。

### A-05（P2）A-1/A-2/A-4 の設計指定リスナーテストが未実装

- 場所: `fugu-gacha/src/test/java/dev/fugu/gacha/B279S1ContractTest.java`（現行テストは正規キー・釣り一致・素材解決・券面文言のみ）
- 内容: 設計 §3.1 は A-1「着席中の券右クリック→券不変・メッセージ」「ガチャ進行中のスロット右クリック→課金なし」、A-4「`RegionProbeContext.enter()` 中の模擬配置で PDC 印なし」を単体テストで検証するよう明記しているが、対応テストは存在しない。A-2 の ClickType 限定・`ignoreCancelled` もテストがない。
- 根拠: 実装自体は設計どおり（`GachaTicketListener.java:69-72`、`SlotMachineListener.java:70-76,54-67`、`GachaMenusListener.java:24,40-43`、`GachaReelGuiListener.java:23,36-39`、`GachaChestListener.java:111-118`）であることを静的に確認したが、回帰検知手段がない。
- 修正案: MockBukkit 等の導入が重ければ、probe 注入とイベント処理の分離部を純関数化して検証する。少なくとも未検証であることを検証記録に明記し、ライブテストで代替確認する。

### A-06（P2）本体ロジック（D-3/B-11/D-8検証/D-5 S1入口）の直接テストが不足

- 場所: `GachaPullService.java:4391-4449`（`rerollSession` の例外化）、`:4108-4109`（EC92 ゼロ円表示）、`:3315-3351`（B-11 天井ラベル）、`:204-220`（無料確率検証）、`:4753-5229`（D-5 S1 入口）
- 内容: `rerollSession` からの `IllegalStateException`、ゼロ円再抽選の進行表示、B-11「1枚＋無料分の最高品に天井ラベルを付けない」（設計 §3.2 がテストを明記）、`free-spin-chance-percent` の境界検証、再履行/ログイン復旧の各分岐について、直接の単体テストがない。`B279S2LedgerBridgeRecoveryTest` は S2 側をスタブ呼出しで検証しており、S1 実装自体は対象外。
- 根拠: `GachaPullService` は `JavaPlugin` 依存で通常の単体テストから生成しにくい事情は理解できるが、`resolveSessionMaterial` のような純関数への切り出しは既に部分的に行われており、同様の努力が可能だった範囲が残る。
- 修正案: `validatedFreeSpinChancePercent` を設定値（Object）を受ける純関数へ切り出して境界テストする。`rerollSession` は素材/エンチャント解決の失敗条件をテスト可能な部品に分離する。B-11 は `buildBatchResult` のラベル条件を純関数化する。D-5 S1 入口は統合テスト（実台帳＋スタブ Core）での検証を計画書に残す。

### A-07（P3）B-11 天井ラベルの適用範囲が表示経路で不一致

- 場所: `GachaPullService.java:3349-3351`（notice は非無料の最高品のみ）、`:3415,3448`（まとめ表示は無料子の `pity` にも `[天井]`）
- 内容: 無料スピンの子結果が天井強制で当たった場合、notice には `[天井]` が付かず（「天井ラベルは開封分のみ」というコメントどおり）、一方で旧 GUI のまとめ表示では当該行に `[天井]` が付く。同一結果で経路ごとに表示が割れる。
- 修正案: どちらが正か（無料子も実発動なら付ける／開封分のみ付ける）を設計メモに統一して明記し、両経路を揃える。

### A-08（P3）レベル帯重みの合計オーバーフローが実行時まで検知されない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLevelBands.java:22-34`（コンストラクタ）、`:166-170`（`rollUpsideBucket`）
- 内容: 両重みが正であれば極大値でも受理され、`mainWeight + upsideWeight` が int 溢れして負になると `ThreadLocalRandom.nextInt(負数)` が抽選のたびに例外を投げる。起動時 fail-closed（設計 §3.5）の対象にすべき値域が実行時障害として残る。同種として `GokujoPrizePool.java:46` の合計溢れは `Math.addExact` で `ArithmeticException` になる（`RuntimeException` として onEnable の fail-closed には乗るため実害は小さい）。
- 修正案: コンストラクタで合計が `Integer.MAX_VALUE` を超えないことも検証する。

### A-09（P3）`defaultRebuildPrize` が null/小文字の素材名で例外を漏らす

- 場所: `GachaSessionStore.java:525-531`
- 内容: `Material.valueOf(session.materialName())` は `materialName == null` で `NullPointerException`、小文字表記で `IllegalArgumentException` を投げるが、catch は後者のみ。`fromRow` 経由で例外が漏れると `reloadFromLedger` の読み込み全体が止まり得る（A-11 参照）。`GachaPullService.resolveSessionMaterial`（`:4373-4383`）は null/trim/air を処理済み。
- 修正案: 素材解決を `resolveSessionMaterial` 相当の共通部品へ寄せ、null・大小文字・空白を安全に扱う。

### A-10（P3）A-1 probe のデフォルトが fail-open で、配線漏れ時に無効化が警告のみ

- 場所: `GachaTicketListener.java:36,43-45`、`SlotMachineListener.java:38,45-47`（いずれも未配線時は常時 false）
- 内容: S1 リスナー単体では配線前の既定動作が「競合なし」となり、相互排他は S2 の `FuguGachaPlugin.wireMutualBusyExclusion`（リフレクション配線）が入って初めて有効になる。現行コードでは配線は成立している（反射スキャンが `setSlotBusyProbe`/`setGachaBusyProbe` を拾い、`Proxy` 経由で述語が注入される）ため実害はないが、配線が外れると警告ログのみで静かに無効化される。また `SlotMachineListener.isSlotBusy`（`:54-67`）自体は着席判定のみでスピン中判定を含まない（配線側の述語が `isSpinning` を補完している）。
- 修正案: `isSlotBusy` にスピン中判定も含めるか、未配線を起動時エラーとして検知する位置づけをコメントに明記する。

### A-11（P3）`reloadFromLedger` がクリア後に例外で止まると空の状態が残る

- 場所: `GachaSessionStore.java:150-168`
- 内容: `byPlayer.clear()` と破損集合クリアの後に `listSessions()` を読むため、読み込み途中で例外が出ると全セッションがメモリから消えた状態が残る（起動時は onEnable 失敗に寄るが、管理コマンド経路の `refreshCorruptSessions` では影響が残る）。
- 修正案: 一時マップへ構築してから差し替えるか、例外時は従来状態を維持する。

### A-12（P3）PDC の per-enchant キーが namespace を捨てるため同名で衝突する（既存仕様）

- 場所: `GachaPrizePool.java:257-279`（`perEnchantKeyName`）
- 内容: `fugu:enchant_true_<path>` はパス名のみで namespace を含まないため、`custom:sharpness` と `minecraft:sharpness` が同一 PDC キーに書き込まれる。D-4 の正規キー化後もこの形式は未変更。`GachaFishingOdds.trueLevel` のフォールバックは `matchesKey` で守られるため実害は限定されるが、正規キー化の恩恵がここでは得られていない。
- 修正案: 将来の改修で namespace を含むキー名へ移行する場合は、旧キーの読み取り互換を併せて設計する。本バッチでの対応は不要（範囲外の既存仕様）。

---

## 設計契約との整合（確認済み事項）

以下は設計メモ §3.1/§3.2/§3.3 の該当節と実装が一致することを静的に確認した。数値・確率・価格・上限・天井の不変（D-6 維持）も差分範囲で確認した。

- **A-1（EC105）**: `GachaPullService.isBusyFor`（`:1432-1439`）が進行中処理・未確定セッション・破損セッションを包含。券側は着席/スピン中で使用を拒否し券を消費しない（`GachaTicketListener.java:69-72`）、スロット側は全操作口（インタラクト/攻撃/スワップ/実体インタラクト/実体ヒット）でガチャ進行中を拒否（`SlotMachineListener.java:70-76` ほか）。S2 配線の成立も確認（A-10 参照）。
- **A-2（GUX01）**: 両リスナーとも `ignoreCancelled=true`、トップインベントリ限定、`LEFT`/`RIGHT` のみ処理し、それ以外はキャンセル維持のまま無処理。ドラッグもキャンセルのみ（`GachaMenusListener.java:24,35-43,53-61`、`GachaReelGuiListener.java:23,31-39,77-82`）。
- **A-3（GUX02）**: open10 ボタン lore が `pickBestAutoOpenRarity` と同一ロジックで対象券種・所持数・開封上限を動的表示。0 枚時は「対象チケットなし」（`GachaMenuGui.java:169-188`）。コマンド側の挙動は不変。
- **A-4（CB131）**: `GachaChestListener.onPlace` 冒頭で `RegionProbeContext.isProbing()` なら印を付けずに戻る（`:111-118`）。
- **A-5（EC72）**: `bindLedger` が再構成不能行を破損集合へ記録（`GachaSessionStore.java:150-168,180-187`）。全抽選入口（`pullCommon`/`pullWithTicket`/`pullGokujoInternal`/`openTicketBatch`/`pullCommonForCompanion`）が `sessionBlockNotice`（要復旧表示付き）で拒否（呼出し箇所 `:2186,2336,2456,2676,2968`）。決済後の settle 経路でも破損時は返金側へ回る（`:4592,4634`）。D-4 の版不一致は再構成不能として同集合へ入る（`:309-315`）。管理コマンド側の配線（破棄＋再読）は S2 の担当範囲で疎通を確認。
- **A-6（EC86）**: 内蔵 4 品フォールバックと重み `max(1)` を撤去。空・id/label 空・重み 0 以下/非数値・確率範囲外は例外で fail-closed（`GokujoPrizePool.java:23-48,50-85`）。既存テスト `defaultsFromEmptyConfig` は新仕様（例外期待）へ更新され、削除・弱体化ではない。
- **A-7（EC78）**: 極上の準備結果を履行 TX 前に `gokujo_prepare_attempts` へ永続化（`persistGokujoPrepare` `:2532-2558`、呼出し `:2473,2701,5207`）。Companion 一括経路は TX 失敗時に成功結果を返さず失敗のみ（`:2713-2724`）、当選演出は TX 成功時のみ（`:2725-2728`）。クラシック経路も同様（`:2485-2493`）。永続化失敗時はログのみで TX を継続する点は設計メモの実装注記どおり。
- **A-8（EC83）/D-2（EC85）**: gacha/core 両 `GachaTicketItems` の非極上 lore が「1枚→1ランク下×9枚」へ、極上は固定確率なしで「サーバー設定に準拠」へ（`fugu-gacha/.../GachaTicketItems.java:105-121` ほか）。実処理（9枚→上位、1枚→下位9枚）と一致。両側に文言テストあり。
- **B-10（EC89）サーバー側**: リール GUI の「上振れ」通知・ファンファーレは `upside()` 実値のみで判定し、天井強制と分離（`GachaReelGui.java:225-230`、帯表示は既存どおり併記）。
- **B-11（HNVS21）サーバー側**: notice の `[天井]` は表示中の最高品自身が非無料の天井ヒットの場合のみ（`GachaPullService.java:3349-3351`）、無料子の天井は結果全体の `pityTriggered` に混ぜない（`:3313-3321`）。表示経路間の不一致は A-07 として指摘。
- **D-2（EC84）**: `GachaLevelBands.oddsLines` から GOKUJO を除外し、極上説明は `GokujoPrizePool.oddsLines` に一本化（`GachaLevelBands.java:150-154`、対応テストあり）。
- **D-3（EC90/EC92/EC398）**: `rerollSession` は保持リール解決不能時に引き直さず例外化し、呼出し側は返金/失敗通知へ（`:4391-4449,4275-4282,4680-4690`）。ゼロ円再抽選は「再抽選中…（無料）」表示（`:4108-4109`）。`GachaRerollCosts` は負値・int 溢れを拒否し `cost()` も範囲外で例外（`GachaRerollCosts.java:26-84`）。既定値（1500/1000/1000 minor ×倍率）は不変。
- **D-4（EC393/EC395）**: `enchantKey` は正規形 `namespace:path` で保存（`GachaPrizePool.java:122,156,213-240`）。解決は完全一致のみで旧 bare は `minecraft:` のみ互換（`GachaPullService.java:4504-4511`、`GachaSessionStore.java:548-555`、`GachaFishingOdds.java:203-207`）。`POOL_VERSION=2` を全セッション行へ記録し（`GachaSessionStore.java:270-281`）、版不一致かつ `prize_bytes` なしの行のみ再構成不能として凍結（`:305-319`）。label フォールバックの残存は A-04。
- **D-5 S1 側**: 再履行は完了行チェック＋履行 TX の状態 CAS で二重履行を防止し、失敗時に返金しない（`:4753-4898`、台帳側 CAS は `GachaLedgerDb.java:4396-4412`）。対象 `action_kind` は実語彙とエイリアスを網羅。ログイン復旧は `.dat` のマーカー＋スロット差分で消費/未消費を判定し、曖昧な場合は凍結維持（`:4928-5084`）。`verifiedConsumed > requestedCount` は凍結（`:5046-5049`）。プロモート後の状態不整合は A-01、セッションガード不足は A-02。
- **D-1 記録フック（S1 側）**: 単発・一括・コイン（classic/companion/legacy/オフライン決済）・無料子・再抽選・極上・復旧履行の各経路で履歴行を記録する配線を確認。無料子は finalize/confirm の同一 TX 内（Locked 形式）へ、それ以外は確定 TX 成功後の独立 INSERT（設計注記どおり）。行ビルダーは単一の構築点に集約（`:778-853`）。
- **D-7（PL235/EC390）**: `rareTicket(rarity, upside)` が `classifyOutcomeTier` と同じ規則で UNCOMMON 上振れのみをレア扱い（`LifeNotes.java:27-33`）。全抽選経路の判定が実値 `upside` を渡す形へ更新済み。店購入の成功 TX 後に `LifeNotes.ticket` を 1 回だけ発行し、配送経路との二重発行はない（`GachaPullService.java:2096-2106`）。
- **D-8（EC396/EC397）**: レベル帯は両重み正を必須とし非整数設定も拒否（`GachaLevelBands.java:22-60`）。無料確率は起動時に検証済みフィールドを全呼出し箇所が参照し、設定の直接読みは残っていない（`:184,204-220,4000-4003`）。既定 90/10・3.0%・天井 50・上限 Lv2048 は不変。
- **EC70（shutdown）**: 未開始タスクを回収して件数を警告ログに出力し、台帳行が起動時再履行の対象になる前提を明記（`:1500-1519`）。close 順序は従来どおり。
- **テストの扱い**: 既存テストの削除はなく、仕様変更に伴う期待値更新（極上フォールバック撤去、片側 0 重み拒否、券面文言、テーブル数 19→21）が新仕様のアサーションに置き換わっていることを確認。不足分は A-05/A-06。

## 対象外・留意

- `GachaLedgerDb` / `GachaCompanionBridge` / `GachaCommand` / `FuguGachaPlugin`（S2）、Core 照会 API（CORE）、Companion 画面（C1）は本パトロールの範囲外。ただし S1 公開 API（`isBusyFor`、probe setter、`refulfillPaymentAttemptFromRecovery`、`recoverTicketConsumptionOnJoin`、破損集合 API）への S2 配線の存在とシグネチャ一致のみ確認した。
- 本レポートは静的巡回の結果であり、ビルド・単体テスト・ライブテストの実行結果を根拠としていない（規約により実行禁止）。テスト実行証跡は別途検証記録で確認すること。
