# B-260 実装前 独立パトロール B（フィルタ緩和・安全・config・コマンド）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー）
- セッションID: `ses_d75f8d0ffffevKgxEBYNgPNkaD`
- 対象: `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` / `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` / `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md`、`fugu-jukebox` 関係コード（`MobHeadbangFilter`, `MobHeadbangService`, `JukeboxConfig`, `config.yml`, `JukeboxCommand`, `LibraryStore`, `JukeboxFallbackGui`, `JukeboxChannelHandler`, `MobHeadbangFilterTest`, `PlayerJukeboxSettings`）
- 観点: フィルタ緩和・安全・config・コマンド

## 結果: VERDICT: FAIL

### 指摘表

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P1 | B-260 §3.4（L81-82）、§4.3（L137-152）／ `JukeboxConfig.java:332-337,514-521` | 「明示した不正値は安全側拒否」と「解析値が無効ならフォールバック」が矛盾しうる。不正時のフォールバック先が既定値（allow系 `true`）なら緩和を許してしまう。加えて現行 `fromBukkit` は `cfg.getBoolean(path, def)` 直読みで、欠損と「存在するが boolean でない値（文字列・数値等）」を区別できないため、仕様どおりの検出メカニズム（`contains`/`isBoolean` 等の存在・型チェック）が書かれていない。数値系も、`clampDouble`（非有限→min）を threshold に流用すると NaN/Infinity が `0.0`（常時 hype）になり安全側でない。phase-spread の読込型（int/double）も未定義 | キー種別ごとの扱い表を正本へ固定：欠損→既定値／存在するが型不正→allow系は `false`・groups.* はそのグループ無効・threshold は `0.62`・spread は `90`／範囲外数値→clamp。threshold はコンストラクタ側でも「非有限→0.62」と明記し、`clampDouble` の min 落下を流用しないこと、spread の読込型を明記 |
| P1 | B-260 §3.3（L74-78）／設計メモ §2.3（L93-102） | グループ ON/OFF の API 形状が未固定。`EligibilityOptions` は 2 boolean のみとあるが、`enabledGroups` が options 内か `selectForTick` の独立引数か、`isEligible(c,options)` でもグループを見るのか（＝単体テストの期待値が変わる）、`enabledGroups` の null/空集合/DEFAULT 欠如時の意味、既存 3/4 引数 `selectForTick` 委譲時のグループ既定（全有効でないと全候補除外され既存テストが壊れる）が未定義。L1/L2 並列実装が発散する | 正本で一意化：groups は `EligibilityOptions` に含めず `selectForTick` オーバーロードで受け、`isEligible` 後に適用／null→全有効か全無効かを固定／空集合→全除外（fail-closed）／レガシー `selectForTick` は `DEFAULT` かつ全 8 グループ有効へ委譲、と明記し §4.4 の依頼文固定へ転記 |
| P2 | 設計メモ §2.4（L128）／B-260 §4.4（L156-164） | `mobHeadbangEnabledGroups()` の戻り値が「`Set<MobGroup>` か boolean 8 種」と未決定。`Set<MobGroup>` だと `JukeboxConfig`（現行 service 依存なし）が `MobHeadbangChoreography.MobGroup` を import し、L3 が L1 完了までコンパイル不可となり「L3 依存なし・並列」と矛盾 | 依存方向を正本で固定（推奨：config は boolean 保持し `Set` 構築は Service 側） |
| P2 | B-260 §3.3 ／ `MobHeadbangFilter.java:96-99` | `isEligible(c, null)`・`selectForTick(..., null)` の扱い未定義。現行 `isEligible(c)` は null を防御的に `false` としており、安全側は null→`DEFAULT`（厳格）が一貫する | record の compact constructor で null→`DEFAULT` 正規化を仕様化 |
| P2 | B-260 §3.3・§3.5（L86）／ `MobHeadbangService.java:116-194`・`MobHeadbangFilter.java:191-213` | グループ除外候補を scan 256 カウントに含めるか未定義（現コードは dedup 後にカウント→`isEligible` の順。除外を前段に置くと実質走査が上限超過し「scan 256 不変」に抵触）。また §3.5 の「毎回 20Hz 再確認」は現行のキャッシュ適用（再フィルタなし）とは別実装が必要で、グループ再判定をどこで呼ぶか（単体で呼べる判定ヘルパーの要否）が §3.3 にない | 除外判定は scanned カウント後に評価と固定。20Hz 再確認で使うグループ判定の所在（公開ヘルパー等）を §3.3 に明記 |
| P2 | B-260 §3.4 ／ `JukeboxConfig.java:82-223` | 既存 2 コンストラクタが新フィールドへ委譲する値（§4.3 既定値のはず）が未定義。新マスタコンストラクタの引数位置も未固定で、旧経路生成時に「旧経路でも緩和 ON」になる点が受入テストで意識されていない | 旧コンストラクタ委譲値＝§4.3 既定値、新引数は `hologramEnabled` 後に追加、と明記 |
| P2 | B-260 §3.7-6（L102）・§3.6（L93） | status の「再生中」判定に paused セッションを含むかが未定義（§3.5 L89 は paused で BeatView 破棄→省略が整合するはず）。純関数化の引数設計も未記載 | paused 時は第 6 項目を省略と明記。`formatHeadbangStatus` は BeatView オブジェクトでなくプリミティブ（曲名/BPM/hype）で受ける設計を推奨 |
| P2 | 設計メモ §2.7（L160-166）／B-260 §5 | テスト行列が不完全：(a) `allow=true` 時も boss/無敵/AIなし/silent/睡眠/乗客/種別除外/PDC/タグの各軸が除外される parameterized 網羅（現行計画は座り・乗車・リードのみ明記）、(b) status・未知引数で `updateSettings`/`sendSettingsSync` を呼ばない明示アサーション（現行 `handleHeadbang` は常時保存のため分岐漏れ検知に必要）、(c) config の型不正ケース、(d) null entityType→DEFAULT 分類、(e) 緩和候補が cap/scan に数えられること、(f) WanderingTrader 名前付きクリーン条件での許可（`toCandidate` 経由） | 上記を §2.7/§5 の受入テスト一覧へ追記 |
| P3 | B-260 §3.7-3（L99） | 「名前付き通常村人等」と略記され、行商人が対象であることが status 文言から読み取れない（設計 §2.5 L140 は「名前付き村人・行商人」と明記） | 「名前付き村人・行商人」へ表記統一 |
| P3 | B-260 §3.6 ／ `JukeboxCommand.java:47-51,380-392` | 大文字小文字（現行 `equalsIgnoreCase` 維持か）と余分な引数（`on extra` は第 2 引数のみ判定し残りを無視する現行踏襲か）、`PLAYER_SUBS` への `hb` 追加不要かが未記載で実装者が迷う | 一言ずつ固定を明記 |
| P3 | `MobHeadbangFilter.java:62-87` | 旧コンストラクタは `tamed = sittingTameable` のため、「立ちテイム済み」を旧コンストラクタでは表現できず緩和テストの罠になる（既存 JB-29 テスト L117-120 は canonical 18 引数使用済み） | テスト計画へ注意書き（canonical 必須）を追記 |
| P3 | B-260 §4.3（L141-142）・§3.5（L87） | allow 既定 `true` と「実機で頭だけの動きを確認できなければ有効化しない」の関係（検証失敗時の扱い・手順）が未記載 | 失敗時の差し戻し手順を一文で明記 |

### 確認した整合点

- 単一引数 `isEligible(c)` と既存 `selectForTick`（3/4 引数）を厳格既定へ委譲する方針は現行コード（`MobHeadbangFilter.java:96-145,162-230`、`MobHeadbangService.java:161-166` の呼出）と両立し、既存 `MobHeadbangFilterTest` の全アサーションが不変に保たれる。
- 緩和対象 2 条件のみ解除する設計は現行フラグ構造と 1 対 1 対応：`tamed`（Filter L111／Service `toCandidate` L267）と `sittingTameable`（L112／L268）は独立フラグのため、座りペットは自動で継続除外される。名前付き村人も `villagerOrTraderWithCustomName`（L113／Service L269-270）のみ解除され、PDC トークン（L26-32 に `fugu-villager-bridge` 等を含む、L122-132）・スコアボードタグ（L34-36、L133-143）・種別除外（L38-40、L116-121）は後段の独立チェックとして継続する。現行調査メモ §2.2 の除外一覧とも一致。
- `toCandidate` は変更不要の前提が妥当：tamed/座り/名前付き/PDC/タグ/種別名は既に供給済み（Service L265-299）。HUD/UI・protocol 非変更の前提も妥当で、`PlayerJukeboxSettings`（6 成分）、`HEADBANG_TOGGLE`（`JukeboxChannelHandler.java:864-872`）、fallback GUI の slot 50 トグル（`JukeboxFallbackGui.java:222-239`）、`LibraryStore.defaultSettings()`（L217-222、新 config とは独立）は無変更で成立する。
- `/jb headbang` の現行実挙動（`on`/`true`→ON、それ以外→OFF 保存、`JukeboxCommand.java:380-392`）に対する安全化（`status` 読み取り専用・未知引数で設定不変・`false` 維持・引数なしトグル維持）は正しく対応付けられており、タブ補完 `headbang|hb`（L701）と `sendHelp`（L751）の更新対象指摘も正確。
- §3.7 の status 6 項目は設計 §2.5 と整合し、第 3 項目の「座り・保護 PDC/タグ付き商人 NPC は許可設定でも除外」明記は計画書側で適切に強化されている。§4.3 の新規 12 キーは設計 §2.4 と一致し、既存 4 キー不変（`config.yml:65-68`、`JukeboxConfig.java:333-336`）も一致する。グループ分類の未知→DEFAULT・優先順位も両文書で一致し、分類入力となる `entityTypeName` は Service L278 で既に供給済み。

### 確認範囲・未確認点

- 確認範囲：指定文書 3 件（指定節を中心に全文通読）、指定コード 10 件。Bukkit API の実行時挙動（`getBoolean` の型強制、バニラ WanderingTrader の実際のスコアボードタグ、`lookAt` の頭部限定性）は静的読解のみで実行確認なし。
- 未確認点：Companion Fabric 設定画面・`JukeboxProtocol` の JSON 実装はスコープ外のため直接未確認（上記整合点は `PlayerJukeboxSettings` と各ハンドラの参照実態からの推定）。`MobHeadbangChoreography`/`MobHeadbangBeatAnalysis` は未実装のため、設計記述と正本・現行コードの整合のみを確認した。
