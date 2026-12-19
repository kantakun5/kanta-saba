# B-260 改訂4 追加修正 独立パトロール F1（コード詳細・サービス統合）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d743ba3b6fferODvJoOdAX5oQK`
- 対象: 修正コミット `e2e80934`（親 `dc713717`）の `MobHeadbangService.java` / `MobHeadbangServiceTest.java`、計画書改訂4、調査メモ、L2 修正報告、テストログ
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=1 / P3=2）

## 重大度別指摘表

P0: なし ／ P1: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | `MobHeadbangService.java:162-181`（`setAI(true)` は 176-179）、`:146-155`（close）、`:521-527`（freeze→apply→末尾解放）、`:720`（freeze の `setAI(false)`） | 解放時の `setAI(true)`（および凍結時の `setAI(false)`、`applyHeadbang`）が `RuntimeException` を投げると捕捉されず、(1) 解放ループが中断し残個体がその tick 解放されない、(2) `close()` では解放後の Executor 停止に到達せず `FuguJukeboxPlugin.onDisable` の後段処理（hologram cleanup〜`libraryStore.flushAll()`）までスキップされ得る、(3) tick では例外時に末尾解放に到達しない。対象個体の記録は `remove` 前に残るためマップ自体は壊れず次回再試行可能であり、通常経路では発生しない想定のため P2 | `releaseFrozenVillagers` で `setAI(true)` を個体ごとに try/catch し、失敗時は記録を残して次個体へ進む。`close()` は Executor 停止を finally 側に置く。`freezeVillager` の `setAI(false)` 失敗時は未登録のまま false を返す。tick の適用ループは try-finally で末尾解放を保証する |
| P3 | `MobHeadbangService.java:716-722` | 管理下（マップ登録済み）の個体は `hasAI()` を再確認しないため、凍結中に外部から AI が有効化されても再凍結されず Brain 上書きが再開し得る（影響は見た目のみ、解放時の `setAI(true)` は冪等） | 管理下でも `mob.hasAI()` が true なら `setAI(false)` を再適用する分岐を追加 |
| P3 | `MobHeadbangServiceTest.java:598-653, 655-686, 779-783` | テスト不足: `FakeMobState.valid` が false にされることがなく無効エンティティ解放が未検証。lookup が null/例外を返す個体をマップに入れた解放ケースなし。`toCandidate` 凍結オーバーロードで他除外フィールド（無敵・PDC・タグ・リード等）の保持は直接検証しておらず `MobHeadbangFilterTest` 側の既存網羅による間接担保のみ | 無効個体・lookup 例外・`setAI` 例外（P2 修正と併せて）・凍結後に無敵化した候補が除外されるケースを Proxy フェイクへ追加 |

## 確認した整合点（要点）
- **凍結・適用順序**: 20Hz 再確認 `passesRevalidation`（518）通過直後、`applyHeadbang`（672）の前に `freezeVillager`（521）。ゲートは `shouldFreezeVillager`（697-698）＝`allowNamedVillagers && isFreezeEligible`（Villager/WanderingTrader かつ customName != null、689-694）。未凍結のみ `setAI(false)`＋記録、凍結済みは単調時刻更新のみ（716-723）。
- **解放経路**: `appliedThisTick`（369）に凍結成功 UUID を記録し、空セッション early return（373）、eligible なし early return（409、paused・所有者 OFF・ワールド無し・チャンク未ロードを包含）、通常末尾（527）の3経路すべてで未適用個体を解放。`computeFrozenRelease`（727-739）は差集合のコピーを返し同時変更例外なし。
- **close/reload**: `close()` は全解放（147）→Executor 停止（151-154）の順、2回目は CAS で冪等。`reloadConfig` は `allowNamedVillagers=false` で全解放（130-135）。false の間は tick 側でも `EligibilityOptions` で名前付き村人が再確認に落ちて末尾解放（二重担保）。`FuguJukeboxPlugin` の onDisable（304）・reload（317）配線は既存接続。
- **hasAi オーバーロード**: 749-772 行、新規計算は `hasAi` のみ（751）で他フィールドは従来同一。旧 `toCandidate(Mob, double)` は `Set.of()` 委譲（741-743）。5Hz スキャン（452）と 20Hz 再確認（517）の両方で `frozenVillagers.keySet()` を渡す。
- **プレイヤー設定 NoAI 保護**: 管理外で `hasAI=false` の個体は凍結管理に入らず（717-719）、候補側も `hasAi=false` で Filter（124）除外。解放はマップ登録個体のみ。無名村人・他モブは `isFreezeEligible=false`。
- **既存除外の優先**: 無敵・PDC・タグ・座り・リード・乗車・睡眠・種別除外・ボス等は凍結中も毎 tick 新規候補（517）で再評価され、落ちれば未適用→末尾解放。グループ OFF も同経路。
- **既存挙動の不変**: 定数（24m/32/64/256）、スキャン間隔、ホップ（0.18・単調時計）、yaw、viz ミラー、status キャッシュ、コンストラクタ3種（106-127）、`tickMainThread` シグネチャ（363）に変更なし。`frozenVillagers` は LinkedHashMap のメインスレッド限定。
- **テスト**: 追加8件で `@Test` 総数25件（655-875）。凍結時 `hasAi=true`／非凍結・null・他 UUID 非漏洩、レガシー委譲、管理外 NoAI 除外、`isFreezeEligible` 網羅、`computeFrozenRelease` 差集合・入力不変、`freezeVillager` の時刻更新・allow=false・プレイヤー NoAI 保護、未適用 tick 解放、close 全解放、reload の true 維持/false 解放、空・null・paused tick 解放を固定。指揮官ログ BUILD SUCCESSFUL と整合。

## 確認範囲・未確認点
- 確認範囲: `e2e80934` のコード2ファイル全行（Service 786 行・Test 876 行）、計画書改訂4 節（§2・§3.5・§3.8 Step 7・§4.5）、調査メモ、L2 修正報告、テストログ、`MobHeadbangFilter`・`MobHeadbangChoreography.classify`・`FuguJukeboxPlugin` 配線・`JukeboxConfig.mobHeadbangAllowNamedVillagers()`。HEAD=`e2e80934` 確認。Read-Only・実行なし。
- 未確認点: 実機の凍結中 pitch 振れ・`hasAI` 遷移・取引 UI・解放後 AI 復帰は未実施。Hub 経由 reload コールバックのスレッドは本範囲外。凍結中にチャンクアンロードされると記録のみ削除され Mob の NoAI が永続化し得る点は計画書 §3.5 が明記した許容仕様のため指摘外。
