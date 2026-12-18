# B-260 実装前 独立パトロール B2（再確認: フィルタ緩和・安全・config・コマンド）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75dffeefffeui1cod4BiOmQ50`
- 対象: 改訂2 計画書（SHA `E0A3DB75…`）・設計メモ（SHA `6BEBC722…`）・前回 B 記録・現行調査メモ、`fugu-jukebox` 関係コード 8 件
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=2 / P3=4）

## 重大度別指摘表

P0: なし ／ P1: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | 計画書 §3.4 L166、§4.3 L294 | `phase-spread-ms` の「小数・文字列・非有限なら90」は固定されたが、判定手段（`cfg.isInt` か Number の整数性検査か）が未固定。整数値 Double（例 `120.0`）で90になる方式と120になる方式で発散しうる。素の `getInt` は `120.9→120` となり「小数→90」に反する | 判定を一意に固定する（例: `contains` かつ `isInt` の場合のみ採用、それ以外90）。`120.0` ケースを config テスト行列に追加。既定値90・上限250自体は変更しない |
| P2 | 計画書 §3.4 L167-168 | constructor 側正規化で「欠損キー→true」はあるが、Map 引数 null・値 null Boolean・未知キーの扱いが未記載。また `mob-headbang-groups` 親節自体が非セクション（boolean 等）の場合、葉 `contains` が全て false となり既定 true＝全グループ有効になり、「存在するが型不正→false」と逆になる | null Map・null 値は欠損扱い true（型不正 false は `fromBukkit` の葉判定で先に確定させる層分離を明記）、未知キーは捨てる、親節が存在するが非セクションなら全グループ false、を追記し config テストに追加 |
| P3 | 計画書 §3.3 L143、設計メモ §2.3 L69 | 「compact constructor で `options==null` を DEFAULT に正規化」は機構として成立しない（null の呼出では record は生成されず、正規化は呼出側の責務）。観測仕様（null→DEFAULT）は同文で固定済みのため実害は小さい | 文言を「静的メソッド冒頭で null→DEFAULT に置換」に直す |
| P3 | 計画書 §3.3 L153 | 公開ヘルパー `isGroupEnabled(c, enabledGroups)` の null 候補時の値が未定義（`enabledGroups==null→true` を先に判定する実装では null 候補が true になりうる） | `c==null`（または entityId null）→false を先に固定し、テスト行列に追加 |
| P3 | 計画書 §3.6 L203、§3.5 L183-184・§3.7 L214 | (i) 新規 `status` への `equalsIgnoreCase` 適用が明文でない（`STATUS` が status 表示か使い方表示か発散。どちらでも設定は変更しないため安全側） (ii) `latestBeatForSession==null`（再生開始直後でキャッシュ未投入）時の第6項目の扱い（省略かフォールバック合成か）が未固定 | (i) `"status".equalsIgnoreCase(args[1])` と固定 (ii) null 時は第6項目を省略、VANILLA_DISC 表示はキャッシュされたフォールバック BeatView 前提と明記 |
| P3 | 計画書 §1 L22・§4.3、§3.5 L193、設計メモ §3 L137-139 | yaw は「問題判明時は振幅0へ差し戻し」が正本に明記されたが、allow 緩和側（テイム済みペット/名前付き村人・行商人）で実機干渉が確認された場合の差し戻し手段が設計メモの一般論「動作を有効化しない」のみで、正本に一文がない | 「CUT04 で干渉確認時は対象 allow の実効値を false として検証・記録し、コード既定値は変更せず（変更する場合は要再承認）、ブランチ未マージのまま差し戻す」等を一文で正本に追記。確定済み既定値 true 自体は変えない |

## 前回指摘の解消状況

| 前回 | 判定 | 根拠（改訂2） |
|---|---|---|
| P1-1 config不正値の扱い矛盾 | 解消 | §3.4 L161-167 + §4.3 L279-294：欠損→既定値／型不正→allow系`false`・groups該当`false`・threshold`0.62`・spread`90`／有限範囲外→clamp をキー種別表で固定。検出は `contains`＋`isBoolean`／`Number` 判定、threshold の非有限→`0.62`（`clampDouble` の min 落下を流用しない旨を明記）、spread は int 解釈、constructor 側も同正規化。検出手段の細部は上記 P2-1・P2-2 に残存するが、主要経路は一意に実装可能 |
| P1-2 グループON/OFFのAPI形状 | 解消 | §3.3 L147-153 + §4.5 L313：groups は `EligibilityOptions` に含めず `selectForTick(..., options, enabledGroups)` 独立引数、`isEligible` 後（`enabledGroups.contains(classify(...))`）に判定、null→全8有効・空集合→全除外（fail-closed）・未知種別は DEFAULT、レガシー3/4引数は DEFAULT＋全8有効へ委譲、20Hz再確認用 `isGroupEnabled` 公開。§2 L50 にも同旨 |
| P2 戻り値 `Set<MobGroup>` か boolean か | 解消 | §3.4 L168：`Map<String,Boolean> mobHeadbangGroups()`（小文字8キー固定・unmodifiable・欠損 true）、変換は Service 側。Config は `MobGroup` に依存せず L1/L3 並列可（§4.4 L305） |
| P2 `isEligible(c,null)` 等の未定義 | 解消 | §3.3 L143-144,150：null→DEFAULT（厳格既定）。機構表記の齟齬のみ P3-1 |
| P2 scan256カウント＋再確認ヘルパー | 解消 | §3.3 L152-153：dedup後 scanned++→`isEligible`→グループ判定（グループ除外候補も256にカウント）、`isGroupEnabled` 公開。現行 `MobHeadbangFilter.java:206-212` の走査順と一致。§3.5 L188 の再確認も両ヘルパー使用を固定 |
| P2 旧コンストラクタ委譲値・新引数順 | 解消 | §3.4 L170、§2 L60、設計§2.4 L87：委譲値は §4.3 既定値、新引数は末尾 `hologramEnabled` 後に `allowTamedPets, allowNamedVillagers, hypeThreshold, phaseSpreadMs, groups` の順。「旧経路でも緩和ONになる」点もテストで意識する旨を明記 |
| P2 status の paused・純関数引数 | 解消 | §3.7 L214 paused 時は第6項目省略、§3.5 L183-184 キャッシュ削除と整合。§3.6 L204 プリミティブ引数（BeatView オブジェクトでない）を固定 |
| P2 テスト行列 (a)〜(f) | 解消 | §3.8 L219-223：(a) allow=true でも boss/無敵/AIなし/silent/睡眠/乗客/種別/PDC/タグの parameterized 網羅＋座り/乗車/リード維持 (b) status・未知引数で `updateSettings`/`sendSettingsSync` を呼ばない明示アサーション (c) config 型不正一式 (d) null→DEFAULT 分類 (e) 緩和候補も scan256/cap にカウント (f) `WanderingTrader` 名前付きクリーン条件の `toCandidate` 経由許可。すべて反映済み |
| P3 文言「名前付き村人・行商人」 | 解消 | §3.7 L211、§3.8 L223 に統一。除外継続の但し書きも維持 |
| P3 equalsIgnoreCase・余分引数・PLAYER_SUBS | 解消 | §2 L59、§3.6 L203-205：第2引数のみ判定・余分な第3引数は無視・`PLAYER_SUBS` 不変（`hb` は既存の振り分け／補完分岐で受理済み、現行コード `JukeboxCommand.java:132,701` と一致）。`status` の大文字扱いのみ P3-2 に残存 |
| P3 短縮 MobCandidate の罠 | 解消 | §3.3 L154、§3.8 L221、設計§3 L140：canonical 18引数必須を明記（現行コード `MobHeadbangFilter.java:84` の `tamed=sittingTameable` と一致） |
| P3 実機検証失敗時の差し戻し | 部分解消 | yaw は §3.5 L193 で振幅0への差し戻しを明記。allow 側の差し戻し層は未固定のため P3-4 として残存 |

## 確認した整合点

- 緩和の安全条件は維持されている。§3.3 L145-146 は `tamed`／`villagerOrTraderWithCustomName` の2条件だけを外せる形で、座り（独立フラグ、現行 `MobHeadbangService.java:267-268`／`MobHeadbangFilter.java:111-113`）・乗車・乗客・リード・睡眠・無敵・ボス・AIなし・silent・種別除外・PDC・タグは後段で継続除外される。`toCandidate`（Service L265-299）が両フラグを既に供給しており不変でよい。
- 既存単一引数APIの厳格既定は現行テストと両立する（§3.3 L144,151 委譲）。JB-29 の canonical 使用（`MobHeadbangFilterTest.java:117-121`）も確認済み。
- `JukeboxConfig` が L1 の `MobGroup` にコンパイル依存しない設計は成立する（§3.4 L168 の Map 保持形、§3.5 L187 の Service 側 EnumSet 構築、§4.4 L300-302 のレーン分担が互いに整合）。
- 既存4キーは不変（`config.yml:65-68`、`JukeboxConfig.java:332-337,557-560` と §3.4 L158-159 が一致）。新規則は新キーだけに適用し既存キーは現行挙動維持で矛盾なし。`clampDouble`（`JukeboxConfig.java:518-521`、非有限→min）の非流用も明記済み。
- コマンドの現行実挙動（`JukeboxCommand.java:380-392` の equalsIgnoreCase・第2引数のみ判定・保存＋同期）への対応付けは正確で、未知引数の安全化だけが意図的な変更。タブ補完更新先（同701行）・ヘルプ（同751行）の指摘も実コードと一致。
- スキャン順序（dedup→scanned++→除外→グループ）は現行 `selectForTick`（Filter L206-212）と同型で、「scan256不変」と両立する。
- `LibraryStore.defaultSettings()`（L217-222）は新キーと独立であり、`LibraryStore` 非変更（§4.4 L306）と整合。新キーは Service が `JukeboxConfig` 経由で消費する形で閉じている。
- リロード挿入点（`FuguJukeboxPlugin.reloadJukeboxConfig()` L312-316 の代入直後、§3.4 L171）と `headbangService` の生成実在（同108行）は実コードと一致。

## 確認範囲・未確認点

- 確認範囲：計画書（重点節 §1, §2, §3.3, §3.4, §3.6, §3.7, §4.3, §4.5, §5 を中心に通読）、設計メモ §2.3-2.5、前回パトロール B 記録、現行調査メモ §2.2・§2.5、指定コード8件（Filter／Service の toCandidate・選定呼出／JukeboxConfig／config.yml／JukeboxCommand／LibraryStore 設定周辺／FuguJukeboxPlugin の reload 周辺／MobHeadbangFilterTest）。読み取り専用のため編集・ビルド・テストは実行していない。
- 未確認点：提示された計画書・設計メモの SHA-256 実値は計算せず、改訂2 本文同士の整合のみで判定した。Bukkit の `contains`/`isBoolean`/`isInt` や YAML パース（`.nan`・`yes/no` 表記・親節非セクション時）の実行時挙動は静的読解のみ。Companion 設定画面・protocol JSON の実装ファイルは今回の対象コードに含まれないため未再確認（計画書の非変更表明の範囲で扱った）。純ロジック側の数式・yaw ゲート文言（§2 L57 と §3.5 L193 の関係）は別担当パトロールの範囲とし、Filter/Config/Command との API 接点（classify・BeatView）以外は判定していない。
