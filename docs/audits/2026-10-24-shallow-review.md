# 「実装が浅い」箇所の総ざらい（2026-10-24）

B-105。6本のサブエージェント（A〜F）の findings を統合する。  
B-100 で直した既知の修正（claim rollback、playerdata barrier、bags/lot atomic、media forget、price oracle、HUD cache、gacha二重付与、spike削除）は除外。  
本番、playit、秘密、プレイヤーDBは触っていない。

> **2026-10-25:** P0-1（Trade SETTLING cancel）/ P0-2（link-required fail-open）/ P0-3（LevelledMobs 本番）は [B-106](batches/B-106-P0-FIXES.md) で修正済み。B-108 で MediaGateway の token 認証・quota・所有権、`/fuguai` 権限・auto-apply、proposal TTL/replay、Discord snowflake を修正済み。以下のP1/P2は未着手のものを含む。
>
> **2026-11-01:** B-110 で Hunt の global gate / 全オンラインseed / 30秒在席報酬を修正。砥ぎ・魔力の膜は**本体実装済み**（Hunt回答側だけ浅い）、`enrage` は**使用中**、`/hunt encounter` は `HuntCommand` の alias で `HuntEncounterCommand` は**未登録**、`hunt.enabled` は**配線済み**、`hunt.min-players` は**アリーナ参加者数（検証1/本番4）**。B-111 で Phase A evidence を実結果化、TTL smoke を TTL 8秒待ちにして2回連続PASS、`resetToTable("--all")` を全カタログに修正、Core系テストPASS。詳細は `2026-11-01-b110-hunt-audit.md` / [B-110](batches/B-110-HUNT-GATE.md) / [B-111](batches/B-111-EVIDENCE-DOCS.md)。
>
> **2026-11-02:** B-110b で村人・看板店の `capture` 前アイテム移動、capture失敗時の未返却、`shops.yml` の非アトミック保存を修正。`SettlementGuard` で reserve→capture→deliver を強制。`tax` と `villager-integrity` が各2回連続PASS。詳細は [B-110b](batches/B-110b-TRADE-INTEGRITY.md)。村人買取・検索・公開一覧は [B-110c](batches/B-110c-SHOP-DEPTH.md)。
>
> **2026-11-02:** B-122 で固有トレーダーに評価・納品・購入上限・デイリー進捗を追加。Core V13、`TraderStateService`、`DailyChallengeProgressService`。`trader-progression` 2回連続PASS。詳細は [B-122](batches/B-122-TRADER-PROGRESSION.md)。
>
> **2026-11-02:** B-123 で固有トレーダーに売却タブを追加。売却は Oracle × 80%、普通アイテムのみ。売却1回でなじみ度 +1、1日5回まで。`trader-progression` 2回連続PASS、DBで `sell` 行と評価カウンタを確認。詳細は [B-123](batches/B-123-TRADER-SELL-TAB.md)。

## 最重要（先に見る）

| # | 重要度 | 内容 | 場所 | 状態 |
|---|--------|------|------|------|
| 1 | **P0** | Trade の精算中（SETTLING）にキャンセルでき、アイテム返却と capture が二重に走る | `fugu-trade/.../TradeService.java:163-180`、`TradeGui.java:195-197` | コード確認済み |
| 2 | **P0** | `link-required: true` + DiscordSRV未接続で全員キック（B-092の計画と衝突） | `fugu-discord-hub/.../FuguDiscordHubPlugin.java:98,127-129,198`、`LinkGraceKickListener.java:40-72` | コード確認済み |
| 3 | **P0** | LevelledMobs の本番手順がスクリプト自身に拒否される（B-092手順6が失敗） | `merge-levelledmobs-rules.ps1:23-34,95`、`stage-prod-26.2.ps1:191-193` | コード確認済み |
| 4 | P1 | `/fuguai approve` が default true、`/fuguai pull` が誰でも連打可能（有料Jev・価格適用） | `fugu-proposal-bridge/src/main/resources/plugin.yml:12-17`、`FuguAiCommand.java:181-189,542-545` | コード確認済み |
| 5 | P1 | MediaGateway `/v1/token` が無認証で公開トンネルから叩ける／`/media complete` で所有者を奪える | `MediaGatewayMain.java:108-137`、`MediaCommand.java:156-180` | コード確認済み |
| 6 | P1 | SignShop `shops.yml` が load失敗で空上書き、capture失敗で商品だけ渡る | `ShopStore.java:37-95`、`ShopPurchaseService.java:259-331,429-471` | コード確認済み |
| 7 | P1 | Villager がアイテム先渡し→capture。失敗でタダ取り＋在庫減らず | `VillagerPurchaseService.java:351-381` | コード確認済み |
| 8 | P1 | スロット以外の hold（BJ/コインフリップ/ガチャ/村人）が孤児化し、再起動で戻らない | `SlotService.java:438-477`、`FuguGachaPlugin.java:109-141` | コード確認済み |
| 9 | P1 | PriceOracle `applyLocked` が途中まで upsert して失敗を返す（部分COMMIT） | `PriceOracleCore.java:290-369`、`SingleWriterSqliteEngine.java:96-113` | コード確認済み |
| 10 | P1 | RTP / 鏡 / デスキープが「課金後に届かない」経路を持つ | `RtpService.java:31-62`、`MirrorService.java:58-60`、`DeathKeepService.java:54-92` | コード確認済み |
| 11 | P1 | 生涯XP/SP が onDisable でしか保存されず、非アトミック | `LifetimeXpStore.java:38-49`、`FuguRpgPlugin.java:179-184` | コード確認済み |
| 12 | P1 | Hunt の encounter gate が全員 ON。場外から技を中断でき、支援MVPも場外で取れる | `HuntService.java:285,423-433`、`EncounterGate.java:30-32` | コード確認済み |
| 13 | P1 | Riptide の速度に上限が無く、soft 2048 で 1230 b/t | `EnchantBridgeConfig.java`（`riptideStrength`）、`TridentEnchantBridgeListener.java:226-227` | コード確認済み |

## グループB（RPG・コンテンツ）の全 findings

1. P1 Hunt global gate / onSkill の距離・参加チェック無し
2. P1 Hunt 報酬の保留が未保存
3. P1 生涯XPの onDisable 保存のみ＋非アトミック
4. P1 RTP の同期256回探索＋課金後の退出で返金なし
5. P1 デスキープの callback 消失で escrow OPEN のまま二重課金
6. P1 Riptide の速度上限なし
7. P2 `/menu` を開くたびに同期SQL（MailboxIcons）
8. P2 Soundboard 51枠で打ち止め、ページング無し
9. P2 Hunt の「砥ぎ」「魔力の膜」が名前だけ
10. P2 Hunt の hardened / incoming / enrage が死んだコード
11. P2 Mythic フォールバックが近くの名前付きモブをボス扱い
12. P2 テストが純関数だけ。金と報酬の経路が未検証

## グループD（ガチャ・取引）の全 findings

1. **P0 Trade SETTLING キャンセル**
2. P1 スロット以外の hold が孤児化
3. P1 BJ 勝利金が投げっぱなし
4. P1 ガチャ再抽選の二重課金
5. P1 村人のアイテム先渡し
6. P2 Trade の段階ジャーナル無し＋`sessions.yml` 非アトミック
7. P2 Market が1注文で全員 BUSY、解除手段無し
8. P2 Bags の generation 検査が死んでいる
9. P2 Bags 保存が生きた可変オブジェクトを非同期で全書き
10. P2 Auction の税 release→再請求、詰まると解除不可、give 後にフラグ
11. P2 釣りチケットの表示15%と実装11.27%の不一致
12. P2 クリティカル経路のテストが死んだコード／純関数だけ

## グループA（基盤・経済）の全 findings

1. P1 PriceOracle `applyLocked` が途中まで upsert して失敗を返す（engine は正常returnでCOMMIT）
2. P1 PriceOracle `getQuote` が同期DB。JEV全件applyと `/shop` 描画でメインスレッドを塞ぐ
3. P1 SignShop `shops.yml` が読み込み失敗時に空で上書きされ、全店舗が消える（非アトミック）
4. P1 SignShop capture 失敗で商品だけ渡り、net が escrow に残る
5. P1 Jobs の支払い/税が失敗時に再試行されず、賃金が消える／税が未徴収のまま台帳だけ進む
6. P2 SignShop の税 burn 分が取引失敗時に返らない
7. P2 ServerShop の返金・返却失敗が無視される
8. P2 PriceOracle `resetToTable` が BASE_TABLE 72件しか戻さない（CSV 1,435件と不整合）
9. P2 Preflight `deployment_id` が camelCase では検証されない
10. P2 Phase A claim 証跡が単体テストの固定文字列
11. P2 Minion の未払い journal が1件でも残ると、そのオーナーの新規売却が永久に止まる
12. P2 デイリーチャレンジの報酬額が固定値・scale=2固定

次点: Vault残高の失敗時0返し、チケット価格の固定表示、AuditSinkが本番未接続、Identityのunlink/部分bind、currency-scaleとDB CHECKの矛盾、daily-challenge-secret既定値、claimのbarrier後クラッシュ窓、デイリーのメインスレッドDB。

## グループE（運用・テスト・docs）の全 findings

1. **P0 LevelledMobs の本番手順がスクリプト自身に拒否される**（`merge-levelledmobs-rules.ps1` が「コピー」パスを拒否。B-092 手順6が実行不能）
2. P1 preflight が実 manifest を検証していない（`run-preflight-local.ps1` は FuguCore のSHA長だけ。`PreflightVerifier` を実走しない）
3. P1 manifest schema と verifier が別物。`deploymentId` は実質未検証、placeholder は pass
4. P1 Phase A の claim 証拠は unit test がハードコードで書き、skip 時も書く
5. P1 stage は third-party jar を `artifacts.lock.json` と照合せず、欠落は WARN で続行
6. P1 stage が `FuguCore/config.yml` を無条件で上書きし、本番設定を既定へ戻す
7. P1 stage はサーバー停止を確認せず、preflight より先にファイルを書き換える
8. P1 `live-test -Stage` は S5/S6F/S9/S10 の jar を削除する
9. P2 新規 stage の `server.properties` は live-test の前提を満たさない
10. P2 `fugu-test-harness` の restore/fault テストはヘルパー自身の自己テスト
11. P2 `s9-3-ttl-smoke.ps1` は TTL を待たず、DELETE だけを見ている
12. P2 docs の「残り」「PASS」が実装と食い違う箇所が残っている

## グループC（Discord・メディア）の全 findings

1. P1 `/fuguai approve` が全プレイヤーに開いている（`fugu.ai.approve` default true。2人で価格提案を適用できる）
2. P1 `/fuguai pull` が全プレイヤーに開き、連打で有料 Jev を呼べる（autoLock / gap を通らない）
3. P1 `/media complete` が他人の asset の所有者を上書きでき、`forget` で削除できる
4. P1 Discord→MC の通知音が鳴らず、`emoji-enabled=false` で Discord の記録・まとめも止まる
5. P1 D-068 で Discord の snowflake が Minecraft チャットに出る
6. P1 MediaGateway の `/v1/token` が無認証で、公開 playit トンネルから叩ける（ディスク枯渇）
7. P2 握手の「証拠」が unit test の生成物で、live の configure-phase は未検証
8. P2 期限切れの提案が後から approve で適用できる
9. P2 Jev 失敗時に固定 +1.5% の heuristic が黙って適用され、health は `mode=jev` のまま
10. P2 `/media forget` が Gateway の結果を見る前に Paper 側を消す
11. P2 D-068 の Discord 側表示が未確認で、B-076 のロックとも矛盾
12. P2 DiscordSRV 不在時に link source の warning が2秒ごと、`link-required` で全員キック

次点: `--max-bytes` が preview/thumb に読まれない、`discord-listen` が enable+100tickの一度きり、proposal/media/gateway の HTTP route テスト不足、ChatLog/LifeLog が1行ごとに全ファイルrewrite、`/v1/assets/{id}/meta` が `sub` を公開、握手の `serverNonce` が飾り。

## セキュリティ・プライバシー（B-092前に見る）

- [x] `link-required: true` + DiscordSRV未接続で全員キック（F/C）— B-106
- [x] `/fuguai approve` が default true、`/fuguai pull` が誰でも連打可能 — B-108（op のみ + cooldown/single-flight）
- [x] `/media complete` で他人の asset 所有者を奪える — B-108（Gateway meta + first-owner-wins）
- [x] `/v1/token` が無認証で公開トンネルから token を発行できる — B-108（secret/grant + rate limit）
- [x] Discord snowflake が MC チャットに出る — B-108（mask + formatter + placeholder）
- [x] `/media forget` が Gateway 失敗でもローカルを消す — B-108（成功時だけ削除）
- `ChatSoundCue` が Companion 側で捨てられる（名前だけ）— 未着手

## グループF（横断スキャン）の全 findings

1. P1 hold+capture 失敗時の release/rollback がモジュールごとにバラバラ（EconomyClient / GachaPullService / BlackjackService / Villager / SignShop）
2. **P0 `link-required: true` で DiscordSRV 未接続時に全員キック**（B-092 の計画と衝突）
3. P1 BJ/コイントスの hold が再起動で孤立（slot だけ recovery がある）
4. P1 有価値YAMLストアの保存失敗が警告だけ（GachaSessionStore / TicketShop / DeathEscrow）
5. P1 `companion-required` の configuration-phase hello が未配線（既知・false運用）
6. P1 proposal bridge の既定 shared-secret に本番ガードがない
7. P2 設定値を読むが表示・文言は固定値（Trade税2%、DeathKeep 80%、LoginReward 10%、極上0.0001%、再抽選価格）
8. P2 `/media forget` が Gateway 削除失敗でもローカル登録を消す
9. P2 Discord ユーザー名が snowflake ID にフォールバック
10. P2 media-bridge の `deployment-id` が未使用
11. P2 `ChatSoundCue` が名前だけ（Companion側で捨てる）
12. P2 テストが弱い / 名前負け（Looting `assertTrue(true)`、GachaPullServiceTestが本体を呼ばない）
13. P2 docs の「未実装/残り」がコードと矛盾
14. P2 `currency-scale` が表示側で2固定
15. P2 `hunt.min-players` が1のまま（本仕様3、UIも暫定）

次点: バッグ店の仮価格、スロット演出の固定シード、HuntModelPackのLAN URL前提。

## B-092 の前に絶対に直すもの（release blockers）

- [x] **LevelledMobs 本番拒否**: B-106 で `-AllowProduction` を追加。B-092 手順6が通る
- [x] **`link-required: true` の fail-open**: B-106 で DiscordSRV未attach＋allowlist空なら enforcement を登録しない。attach 後に開始
- [x] **stage の停止ガード**: B-107 で `session.lock` / `server-port` を見て、起動中は何も書かずに止まる
- [x] **stage の Core config 上書き**: B-107 で既存 config を保持し、`-ResetCoreConfig` のときだけ上書き
- [x] **preflight の実走**: B-107 で `PreflightMain` を作り、実 manifest + staged jar を `PreflightVerifier` / `ArtifactHashVerifier` に渡す
- [x] **stage の jar 整合性**: B-107 で `artifacts.lock.json` の必須 jar / SHA を検証し、欠落は throw。`fugu-stage.json` に全 jar の SHA を記録
- [x] **live-test -Stage の prune**: B-107 で `-StageS5 -StageS6F -StageS9 -StageS10` も渡す

## お金とアイテムの原子性（B-106候補）

- Trade SETTLING 中のキャンセル（P0）
- SignShop `shops.yml` の load失敗上書き・非アトミック保存
- SignShop capture 失敗時の `undoItem` / `release` / 税返金
- Villager のアイテム先渡し→capture（失敗でタダ取り）
- スロット以外の orphan hold（BJ/コイントス/ガチャ/村人）
- PriceOracle `applyLocked` の部分適用（事前検証 or SAVEPOINT）
- Jobs の未払い再試行・税の徴収後記帳
- BJ 勝利金の永続化・再試行
- Gacha 再抽選の in-flight / セッション同一性
- RTP / 鏡 / デスキープの課金後退出・callback消失
- 生涯XPの定期保存＋アトミック化
- Riptide の速度クランプ（1行）

## 表示と実装がズレているもの（B-108候補）

- 釣りチケットの「Lv2048で15%」→実際11.27%
- Soundboard 51枠で打ち止め、ページング無し
- デイリーチャレンジ報酬の固定額・scale=2固定
- Trade税2%、DeathKeep 80%、LoginReward 10%、極上0.0001%、再抽選価格の固定表示
- `currency-scale` の表示2固定
- バッグ店の仮価格
- `hunt.min-players` 1（本仕様3）

## 推奨する分け方

| バッチ候補 | 内容 | 優先 |
|------------|------|------|
| B-106 お金とアイテムの原子性 | Trade SETTLING cancel / SignShop load+capture / Villager capture後付与 / orphan hold sweep / PriceOracle apply / Jobs未払い / BJ勝利金 / ガチャ再抽選 / RTP・鏡・デスキープ / 生涯XP / Riptide | **最優先** |
| B-107 B-092 release gate | LevelledMobs本番 / link-required fail-open / stage停止・config・lock / preflight実走 / live-test -Stage | **CLOSED（2026-10-25）** |
| B-108 セキュリティとプライバシー | `/fuguai approve`/`pull` の権限、MediaGateway `/v1/token`、`/media complete` の所有者、snowflake表示、proposal expiry | **CLOSED（2026-10-25、実クライアント確認済み）** |
| B-109 同期DBと表示 | CommandHub mailbox / PriceOracle getQuote / DailyChallenge / 税・料率・確率の固定表示 / Soundboard paging / 釣り表示 | **実装済み（GUI目視待ち）** |
| B-110 コンテンツの深さ | Hunt global gate・支援スコア・死んだ技 / Mythic fallback / 村人・ショップの深さ | 中 |
| B-111 証拠とテスト/docs | Phase A evidence / test-harness / TTL smoke / docs鮮度 | 後 |

