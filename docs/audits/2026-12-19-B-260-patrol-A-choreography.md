# B-260 実装前 独立パトロール A（振り付け・曲反応・純 Java ロジック）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー）
- セッションID: `ses_d75f8d100ffdbmJSDBQPoXNLgN`
- 対象: `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`（§2, §3.1, §3.2, §4.2, §5）/ `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md`（§2.1, §2.2, §3）/ `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md`、`MobHeadbangService`, `MobHeadbangFilter`, `PlaybackSession`, `VizFile`, `LibraryStore`（loadVizFile）, `MobHeadbangFilterTest`（参考）
- 観点: 振り付け・曲反応・純 Java ロジック

## 結果: VERDICT: FAIL（P0 なし・P1=3・P2=4・P3=3）

### P1（着工前に修正すべき欠陥）

| ID | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P1-1 | 計画§3.1（62–63行）・§3.2（70–71行）、設計§2.1（62–68行）、参照 `VizFile:135-143`・`MobHeadbangService:207,229-230` | shiftedOnBeat の「拍」が未定義。`BeatView` は onBeat/bpm/posMs のみで beatMs/VizFile を持たず、設計の入力一覧にも VizFile がないため、(a) effectivePos で `viz.isBeatNear(±110)` を再計算する案、(b) BPM 格子（0基点）への近さで判定する案、(c) 未シフト onBeat を流用し位相だけずらす案がすべて読み取れる。(b) でも格子距離≤110（対称・220ms幅）か `pos%period<110`（110ms幅、既存fallback型）かで結果が変わる。反例: 実ビートが 1200,1700…／bpm120 の場合、(a) のピークは 1200 周辺、(b) は 1000 周辺と 200ms ずれ、イントロにもピークが出る。L1/L2 の配線（セッション単位 BeatView かモブ単位再計算か）が決まらずテスト期待値も固定できない。 | §4.4 の API 固定時に beat 源泉を1つにロックし式を追記する。例: 格子案なら `min(eff%period, period-eff%period)<=110` と基点・period 式を明記して viz 実ビートとのずれ許容を宣言する／viz 案なら Choreography 入力へ VizFile 等を追加し `isBeatNear(eff,110)` とする。fallback 時は境界（<110 非対称か ≤110 対称か）も併せて固定する。数値110自体の変更提案ではない。 |
| P1-2 | 計画§2（49行）・§3.2（70–72行）、設計§2.2（83–90行）、`VizFile:39,93-95,125-133` | hype のサンプリング集合が式として未定義。(i)「直近2秒の平均」が overall（16帯域平均/frame）の時間平均で閾値>=かは推測に依存、(ii) step50ms で端点包含なら41件／最大40件なら40件と1件差があり、step≠50（許容1–1000ms）で「2秒」を frame 数40固定で実装すると 400ms–4秒の窓になり、「均等」抽出の stride・開始位置も未定義、(iii) pos<2000・frameCount 不足・pos が viz 末尾超えのときの最小サンプル数と、決定不能時に BeatView 全体を fallback（vizPresent=false で calm/bass/onBeat も差替）するのか hype=false のみかが未定義。反例: step10ms・pos2000 で「末尾40frame」は平均1.0、「2秒窓から均等40」は平均0.2 と判定が割れる。 | 対象 frame 集合を式でロックする: 窓の時間定義（frameStepMs 換算必須）、端点包含、40超の stride 規則、最小件数、0件／範囲外時の戻り値（vizPresent/onBeat/bass/overall を含む）。step=50/10/100、pos=0、末尾超えの期待値例をテスト受入に追記する。閾値0.62・窓2秒・上限40の数値は不変。 |
| P1-3 | 計画§3.1（62–65行）・§4.2（133–134行）、設計§2.1（61–75行）、`MobHeadbangService:229-236` | (i) continuousPhase の式がなく、既存の `phase=2π*(pos%(long)period)/period`（mod後）を土台に `sin(phase*freqMul)` と実装すると、SMALL 1.15／HEAVY 0.85 で2周期目以降の offbeat pitch が unwrapped 位相 `2π*eff/period` と符号レベルでずれる。period の long 切捨てと既存 `60000/max(60,bpm)` 継承可否も未定義。(ii) yaw は最大角・補正・±18°clamp のみで波形式がない（sin/cos、continuousPhase との関係、freqMul 適用有無、uuidSeed の位相スケール、onBeat 時の値、hype×calm 同時時の積／優先が不明）。期待値をテストに固定できず上下限しか検証できない。 | `continuousPhase=2π*effectivePosMs/beatPeriodMs`（modなし・periodはdouble）を明記し period 算出式も固定する。yaw 式を1行でロックする（例: `clamp(sin(continuousPhase*freqMul+uuidSeed*2π)*groupYawMax*hypeYaw*calmYaw,-18,18)` の採否と同一 phase 共有の有無）。連続性テストは onBeat 遷移ジャンプ（既存仕様）を除外し、freq≠1 の2周期目サンプルで期待値を固定する。 |

### P2（改善推奨）

| ID | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2-1 | 計画§3.1（66行）・§4.2（122–133行）、`MobHeadbangService:45,51,74-83,249-259`、`MobHeadbangFilter:23,151-156` | (a) §4.2 表題「ホップ energy 閾値」の energy が raw bassEnergy01 か、§3.1 定義の floored energy=max(0.55,bass) か曖昧。後者だと全閾値（最大 HEAVY 0.50）が 0.55 以下で常時通過しグループ閾値が無効化される。(b) CD 境界の ms 丸め（HEAVY hype 時 367.5ms を long 切捨てか比較式のままか）と単調時計の源泉・単位（nanoTime 由来 ms か、既存 Map の壁時計 nowMs と混在しないか）が未定義。(c) 制御元切替時の引継ぎ自体は現行 mobUUID 鍵 Map で実現可能だが、周期クリアの時刻単位を新時計に揃える必要がある（現周期5秒/10秒は CD 最大525ms 超のため実害なし）。 | 閾値比較は `bassEnergy01 >= groupThreshold` と明記し、CD は long を double 式と比較する形に統一して境界367/368msの期待値をテストに固定する。時計源と単位を L1 API／L2 依頼に明記し lastHop 保存単位を切替えないこと、引継ぎ後も現 tick の共有拍でなければ hop しない（catch-up なし）ことを単体で固定する。速度0.18は不変で提案なし。 |
| P2-2 | 計画§3.1（62行）、設計§2.1（62,74–75行） | hash01 の正確式が設計例（`floorMod(uuid.hashCode()*0x9E3779B9,1000)/1000.0`「等」）のみで未ロック。かつ設計の入力一覧は phaseOffsetMs と uuidSeed(0..1) の両方を引数としており、呼出側が二重計算すると源泉ずれの余地がある。1000桶の離散化では異なる UUID 同士の衝突（同一 offset）もあり得るため設計§2.7の「異UUID差」は普遍命題として書けない。 | 正確式を1つロックし、API を「UUID から (phaseOffsetMs, uuidSeed) を同一 hash01 で Choreography 内導出」か「seed 一本化で offset=seed*spread」かに統一する。テストは固定 UUID の期待値と、衝突しないことを確認した UUID ペアで検証する。 |
| P2-3 | 計画§3.1（63行）・§3.2（71–72行）、`VizFile:53-61`、`PlaybackSession:192-197` | 「無効な時間・BPM はフォールバック」「欠損・不正値はフォールバック」とあるが個別の戻り値が未定義（BeatAnalysis: viz=null／frameCount=0／pos<0・viz 範囲外／hypeThreshold NaN・範囲外、Choreography: bpm NaN・0以下／bass・overall NaN・範囲外／spread 負値・>250）。NaN は Math.max/min を伝播し pitch NaN 化し得る。通常経路では VizFile コンストラクタ制約・pos≥0・config clamp で到達不能なため実害は小さいが、純関数のテスト契約としては固定が必要。 | 無効種別ごとに「fallback BeatView を返す／値を clamp する／0姿勢を返す」等を一文ずつ定義する（P1-2 の0件時定義と一本化）。少なくとも NaN が姿勢・hop 判定に出ないことをテストで固定する。 |
| P2-4 | 計画§3.1（60行）・§3.3（78行）、設計§2.1（39–47行） | 分類は「例」リストのみで網羅方針が未宣言。未例示種（例: CREEPER、GUARDIAN、水生生物、26.2 時点の新規種等）を各グループへ入れるか DEFAULT に残すかで、§3.3 のグループ別 ON/OFF の対象が変わる。重複解決の優先順位自体は計画47行=設計47行で一致し、例示の重複2件（BEE/RABBIT）は解消済み。 | 着工前に「EntityType 実値ベースの網羅表」か「例示リストのみ対象・他は一律 DEFAULT」かを宣言し、選んだ方針で全例示＋重複例の期待値をテストに固定する（実名突合は計画60行の通り）。パラメータ表の数値は変更提案なし。 |

### P3（軽微）

| ID | 場所 | 内容 |
|---|---|---|
| P3-1 | 計画§3.2（71行）、設計§2.2（83–88行）、`MobHeadbangService:217` | 表記の細部2件。(i) bpm 境界: 計画「40..240外は120」は包含とも読めるが既存・設計は厳密 `>40 && <240`（40.0/240.0は120）。(ii) fromViz の window は計画では110固定表記、設計では引数であり、本番呼出で110固定かが未明記。 |
| P3-2 | 設計§2.1（40,46行）、`MobHeadbangFilter:38-40`、`MobHeadbangService:278` | 分類例の到達不能エントリが混在する。(i) HEAVY 例の WARDEN は Filter 除外種で eligible にならない（classify 純関数としては HEAVY でも「有効化」と誤読されやすい）。(ii) QUAD 例は MOOSHROOM と MUSHROOM_COW が併記され、実名突合時に死文字列が残る可能性。加えて classify の大小文字正規化（Filter は toUpperCase、Service は name() 前提）が未明記。 |
| P3-3 | 計画§3.1（62–65行）・§4.2（133行） | hype 切替時の不連続の許容が未明記。hype ON で spread×0.35 により effectivePos が最大約58ms 後退（90ms設定時）し、pitch/yaw 乗数も跳ぶため純姿勢出力はその tick で不連続になる（実頭部は lookAt 速度60/45が吸収し得るが純関数レベルでは連続でない）。 |

### 確認した整合点

- `VizFile` API で BeatAnalysis の算出が可能: bpm／frameStepMs／frameCount／bandCount16／`bandEnergyUnsigned`（帯域0–3でbass、0–15でoverall）／`isBeatNear`±window（`VizFile:89-143`）。immutable＋防御コピーありで決定論的。frameCount=0 ガードは既存 `MobHeadbangService:209-216` と同型で実装可能。
- bass＝帯域0–3平均/255（既存212–215行の `sum/(4*255)` と等価）、overall＝16帯域平均/255（設計86行）の区別は明確。onBeat±110（既存207行、`isBeatNear`は≤110）とfallback `pos%500<110`・bass 0.65/0.35・bpm120（既存222–223行、設計90行）の互換定義は、共有拍（P1-1のshifted側を除く）として一貫。
- pitch 数式列に矛盾なし: energy=max(0.55,bass)（既存231行=計画63行=設計65行）、onBeat時26+energy×14（既存234行）、offbeat時 −24·sin·energy（既存236行）、最終±40°clamp（既存238行=計画64行）。amp/hype/calmの積順も交換可能で、hype×calm同時成立時の積適用は計画64行で確定済み。
- calm条件 `vizPresent && overall<0.35`（計画64行=設計66行=§4.2:134行）と、fallbackのvizPresent=false／overall=0.5（設計90行）の二重防御により「fallback時calmなし」（計画48行）と整合。overall（現在frame）とhype（過去2秒平均）の区別自体は計画49行・設計86行で読み取れる（サンプリング詳細はP1-2）。
- 補正値の一致: pitch hype×1.20／calm×0.80、yaw hype×1.25／calm×0.70（§4.2:133–134行=設計66–67行）、最終yaw±18°（計画65行=設計70行）。ARTHROPODのグループ最大18°は18×1.25→clamp18で飽和するが仕様通りであり矛盾なし。
- §4.2表と設計§2.1表の数値は一致する（設計48行で正本優先を宣言）。設計表のfreq列欠落は正本§4.2で補完される。
- hop: 頭部shiftと共有拍（未シフトonBeat）の分離（計画66行=設計68,71行）、速度0.18不変（`MobHeadbangFilter:23`・既存258行）、CD式 `max(350ms, 350ms×groupCdMul×(hype?0.70:1.0))` は計画46行・§4.2:133行の「最終350ms以上」と一致する。SMALL 0.80／SLIME 0.70等が床350msに潰れる帰結も式通りで矛盾はない（テストで床を固定すべき点のみP2-1）。
- 位相ずれ: effectivePos = pos + hash01×spread、hype時はspread×0.35（計画62行=設計73–74行）。方向は+のみ（0..spread）で群れの波として一貫し、設計例の決定論式はJavaで移植性がある（UUID.hashCode仕様＋int overflow定義済み）。
- `PlaybackSession`: currentPositionMs≥0で単調（192–197行）、seek/switchTrack時はposが再計算され（212–227行）、ステートレスなfromVizなら旧hype解析を持ち越さない。audioHash切替でvizが追随する（321–323行）。
- 分類優先順位 SMALL > ARTHROPOD > FLOATING > SLIME > HEAVY > HUMANOID > QUAD が計画47行=設計47行で一致し、重複例BEE（SMALL優先）／RABBIT（SMALL優先）は優先順位通り。未知/null→DEFAULTも一貫。
- `LibraryStore.loadVizFile`（636–655行）はキャッシュミス時同期I/Oだが、fromVizはVizFileオブジェクトを受け取る純関数であり分離可能（非同期取得は計画85行／L2領域）。既存の安全上限・0.18・±40°に触れず、拡張は乗算／閾値／CDの範囲内である。

### 確認範囲・未確認点

- 確認範囲: 計画書§2・§3.1・§3.2・§4.2・§5、設計メモ§2.1・§2.2・§3、現行調査メモ§2.3・§2.4、および指定6コードファイル（`MobHeadbangService`・`MobHeadbangFilter`・`PlaybackSession`・`VizFile`・`LibraryStore.loadVizFile`周辺・`MobHeadbangFilterTest`参考）。
- 未確認点: EntityType実値一覧（Paper 26.2）は依存ライブラリ側で対象範囲外のため、例示名の実在・網羅は未検証（計画60行の突合手順が前提）。自然向きの取得・lookAt反映・Viz非同期取得・BeatViewキャッシュ無効化は他班領域として未判定（本班は純数式・上限のみ）。`PlaybackManager`のnowMs供給源は対象外ファイルのため未確認（P2-1の時計源定義に含める）。実機での頭部のみ動作・波形の見た目・hype遷移時挙動は未実装のため未確認。
