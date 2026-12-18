# B-260 実装前 独立パトロール D（監査反映・検証シナリオ・完了条件・境界）

- 実施日: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（異種モデル枠 / Read-Only・静的レビュー）
- セッションID: `ses_d75f8d0f7ffeoOFHdU3yUcdl6d`
- 対象: `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` / `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` / `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md` / `docs/audits/2026-12-19-B-260-dot-audit-verdict.md` / `docs/audits/2026-12-19-B-260-renumber-note.md`、`JukeboxV2BotScenario.java`（CUT04 周辺）/ `FrameCaptureRecorder.java` / `FuguClientBotMod.java` / `b165-jukebox-sync.mjs`（Step 7 周辺）/ `real-client-test.ps1`（jukebox-v2 関連）
- 観点: 監査反映・検証シナリオ・完了条件・境界

## 結果: VERDICT: FAIL（P0 なし・P1=4・P2=7・P3=8）

### P1（着工前に修正すべき欠陥）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P1 | 正本 §2「曲反応」(L49)・§3.2 (L72)・§4.3 (L143)、設計メモ 2.2 (L87) | hype の判定式が未定義。`overallEnergy01` と `bassEnergy01` のどちらを閾値 0.62 と比べるのか、「直近2秒の平均」を現在値比較に使うのか平均そのものを閾値に使うのか、最低何サンプルで判定可能とするか、境界が `>=` か `>` か、巻き戻し以外の欠損時の扱いが不明。実装者と単体テストの解釈が分かれ、パトロール①（hype 解析）が照合できない。 | 例として `hype = (実経過の過去2秒内フレームを最大40サンプル均等抽出した overallEnergy01 の平均 >= hypeThreshold) かつ 有効被覆 >= 1秒` のように、入力・式・最小被覆・境界・欠損時（hype=false 維持）を1行で確定。`MobHeadbangBeatAnalysisTest` に「ちょうど0.62」「サンプル不足」「旧曲フレーム混入」「巻き戻し」を対応づける。 |
| P1 | 正本 §3.1 (L63, L66)・§4.2 (L122-135)、設計メモ 2.1 (L65, L71) | `energy = max(0.55, bassEnergy01)` を定義した直後に「ホップは低域閾値」とあるが、グループ別ホップ閾値（0.30〜0.50）を `energy` と比較すると全グループで常に成立（下限0.55のため）し、確定済みの「ホップ傾向の種別個性」が無効化する。生の `bassEnergy01` 比較なら成立する。どちらか未確定。 | ホップ判定は生 `bassEnergy01 >= groupHopThreshold` と明記し、pitch 用の floor 済み値は別変数名（例 `pitchEnergy`）にする。各グループの閾値直下/直上、「onBeat でも bass が閾値未満ならホップしない」単体テストを追加。 |
| P1 | 正本 §3.8 CUT04 (L105)・§5 (L181)、`JukeboxV2BotScenario.java` CUT04 (L621-673) | hype/calm と群れの波を「分ける」ための条件生成・観測・合否基準が未定義。TRACK1 の `.viz` に 0.62 超・0.35 未満の区間がある保証はなく、波は同一グループ2体以上が必要だが現行 CUT04 はブタ1頭・静止画1枚。さらに 45 tick 観測できなくても次フェーズへ進み PASS 記録する（L641-644, L663）。ON/OFF も同一再生区間での比較が保証されない。 | (1) `.viz` を事前解析し hype/calm 各区間の開始 ms を決め、同一再生区間で ON→OFF→ON を繰り返す。(2) 同一グループ最低2体（`hash01` が十分離れた UUID）を召喚し、全個体の per-tick `xRot`/`yHeadRot`/`yBodyRot` を同時記録して JSON/CSV で保存。(3) ON/OFF の pitch 振幅中央値・yaw 分散の比較表、波の位相差、体 yaw の正味ドリフト、Pos 不変を合否条件に明記。(4) 45 tick フォールスルーを廃止。 |
| P1 | 正本 §3.8 Step 7 (L107)・§5 (L180)、`b165-jukebox-sync.mjs` Step 7 (L1902-2007) | 拡張要求のうち「重複セッション」「冷キャッシュ/欠損」「通常取引とペット行動」のセットアップと合否観測量が未定義。現行 Step 7 はブタ＋`NoAI` 無敵村人の召喚、`Rotation`/`fall_distance`/Health の 8 サンプル、トグル文言の確認のみ（L1982-1999 は OFF 状態の挙動を対照していない）。取引はオファー付き村人と merchant 操作、ペットは所有者付き立ち個体が現状の harness に存在しない。 | 各項目に具体手順と観測量を書く（例: 2 セッション同時再生でのホップ回数/CD 下限、`.viz` を一時退避/破損させた際のフォールバックと主スレッド遅延なし、`Offers` 付き村人召喚＋mineflayer 取引、Owner 付き狼の追従）。難しければ今回の Step 7 から外し、「村人/ペットの AI・位置・Rotation が通常継続し頭部以外が変化しない」観測へ縮小して非ゴールに明記。 |

### P2（改善推奨）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | 正本 §3.1 (L66) | 「単調時計」の供給源が未定義。現行調査メモ §2.1 (L29) では `tickMainThread(activeSessions, System.currentTimeMillis())` で壁時計を受けており、時計調整で CD が壊れうる。モブ単位の直前ホップ時刻マップの有界化・掃除も未定義。 | `System.nanoTime()` または tick カウンタ由来の単調時刻を API に明記。UUID キーのマップはチャンクアンロード/切断時に掃除する上限付き構造とし、テストで確認。 |
| P2 | 正本 §3.1 (L65)、設計メモ 2.1 (L70, L75) | yaw の波形が未定義（最大角・clamp のみ）。`uuidSeed` を「同一の連続位相」に使うのか別位相に使うのかも揺れている。 | `sin(2π·(posMs+seed·period)/period)` 等の式を確定し、±18° clamp・前回命令へ加算しない・左右反転の決定論をテストで固定。 |
| P2 | 正本 §3.8 (L106)・§5 (L181)、`FrameCaptureRecorder.java` (L111, L134-147)、`JukeboxV2BotScenario.java` (L69, L71) | フレーム録画は開始〜終了を常時 PNG 保存し `timing.tsv` を残すだけで、CUT04 の ON/OFF 区間マーカーがない。`EXPECTED_SHOTS=14` と `HARD_TIMEOUT_MS=210s` も CUT04 拡張で要更新。 | シナリオが区間開始/終了の epoch ms を report/サマリへ書き、`timing.tsv` と対応してフレーム範囲を切り出す手順を計画に明記。`EXPECTED_SHOTS`・`HARD_TIMEOUT_MS`（実クライアント既定 300s との関係）も更新対象と書く。 |
| P2 | 正本 §3.8 Step 7 (L107)、`b165-jukebox-sync.mjs` (L1936-1966) | `maxPigFall > 0.01` で失敗させる現行判定は、小ホップ 0.18 の物理（頂点 ~0.2）と矛盾し、空中サンプルで誤 FAIL／取りこぼししうる。 | 合否を「最大 fall_distance がホップ頂点上限以下（例: 0.25）」「Y 変位上限」「Health 不変」「通常ゲーム全般の落下値を 0 と断言しない」に置き換える。プラグインが fallDistance を書き換えない根拠はコード/単体＋実測上限の組み合わせとして記録。 |
| P2 | 正本 §3.8 CUT04 (L105)、`JukeboxV2BotScenario.java` (L601-609) | アリーナは屋根なし・時刻固定なし・1セル。ゾンビは日中燃焼、クモは壁登りで脱走、村人/狼はセル外へ移動、ゾンビが他個体を攻撃しうる（`Invulnerable`/`NoAI` は除外条件になるため使用不可）。 | `time set midnight`＋`doDaylightCycle false`（終了時復元）、屋根付きセル、種別ごとの隔離、`PersistenceRequired`、攻撃が届かない配置を計画に明記。 |
| P2 | 正本 §3.5 (L89) | 停止/切替後に「旧向きを再適用しない」とあるが、頭部の残留角・自然向き復帰時間の合否基準がない。また `yBodyRot` は `yHeadRot` へ自然追従するため、単純な頭/体比較は誤判定しうる。 | 停止後 N tick の残留角上限、自然向き復帰、`Pos` 不変、パス探索ターゲット不変、体 yaw の正味ドリフト上限を数値で定義し、CUT04/Step 7 の合否項目へ追加。 |
| P2 | 正本 §4.4 L4 (L161) | L4 は `JukeboxV2BotScenario.java` と `b165-jukebox-sync.mjs` のみ。区間マーカーや録画制御で `FrameCaptureRecorder.java` を触る場合はどのレーンにも割り当たっていない。 | 変更するなら L4 の担当ファイルへ追加。変更しないなら「録画は常時・区間は後処理で切出」と明記。 |
| P2 | 正本 L3・§6 (L190-191) | ユーザーは非本番検証実行を承認済みだが、文書は「別承認後のみ」のまま。 | 指揮官が承認日時・範囲（シナリオ・スロット）を追記し、証跡と紐付ける。 |

### P3（軽微）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | 設計メモ (L26) | `FrameCaptureRecorder` を「20fps JPG 連番」と記載しているが、実際は PNG 連番（`frame_%05d.png`、`FrameCaptureRecorder.java` L111）。 | PNG と修正。 |
| P3 | 現行調査メモ (L5) | 状態が「方向性ヒアリング待ち（実装・計画書は未着手）」のまま古い。 | ヒアリング完了・計画書作成済み・数値確定済み・着工保留へ更新（または「改番前時点の記録」と明記）。 |
| P3 | 判定票写し (L1, L15-17) | タイトルが「B-259 静的設計監査」で、`revised/...` へのリンクは現リポジトリに存在せずリンク切れ。意図的保全は理解できるが他レーン B-259（cooking-gathering）と混同しやすい。 | 原本を残す場合でも先頭に「旧 B-259（ジュークボックス）時点の写し・現行は B-260・B-259 cooking とは無関係」の1行を追加するか、renumber note の該当行へ明記。 |
| P3 | 正本 §3.1 (L62) | `phaseOffsetMs = hash01(uuid) × spread` は常に正方向で、群れ全体が平均 `spread/2` 遅れる。 | `(hash01-0.5) × spread` に中心化するか、遅れが意図であることを明記。 |
| P3 | 正本 §6 (L188-191) | 実装依頼雛形に記入欄（承認版 SHA、レーン、証跡先、停止条件、検証予約）がなく、パトロール記録の様式（モデル・範囲・判定・P0-P3・未確認点）も計画にない。 | 雛形とパトロール記録の必須フィールドを定義。 |
| P3 | 正本 §3.8 (L108)・§5 (L179) | `BOT_HITS=0` の再現コマンドが計画になく、実効設定（`/jb headbang status` 出力・config キー値）の保存方法も未指定。 | JAR 検査コマンドを明記し、status 出力と実効 config を証跡ディレクトリへ保存する。 |
| P3 | 正本 §3.8 CUT04 (L105) | 「保護タグ付き個体」の作り方が未定義。PDC はコマンドから設定しづらく、無敵・座り等を併せると除外理由を切り分けられない。 | `Tags:["trader"]` 等で検証し、その個体は無敵・座り・NoAI を付けず「タグだけが除外理由」にする。PDC を使うなら `data merge` の具体手順を書く。 |

### 確認した整合点

- 改番後3文書の SHA-256 を実測し、改番メモ記載値と一致（計画書 `54C656D1…`、設計メモ `991DFF75…`、調査メモ `556318D5…`）。
- 3文書内の旧 B-259 表記は「改番履歴」行のみで、本文・ファイル名・相互リンクは B-260 に統一されている。
- 正本 L4/L6 の旧 B-259 修正版 SHA は判定票写し・改番メモと一致し、監査提出 HEAD `4481bb5a`・設計参照 `a10a0302` は実在するコミット。
- Dot 監査の主要修正要求は正本・設計メモ・調査メモに反映済み: ホップ CD ×0.70 の統一（§3.1 L66、§4.2 L133）、頭の位相と共有ホップの分離（§3.1 L62-66）、`.viz` I/O のメイン処理外しと旧世代破棄（§3.5 L85, L89）、同一モブの重複適用防止（§3.5 L86）、保護対象の限定解除（§2 L44、§3.3 L77）、実機測定なしの合格禁止（§3.5 L87、§3.8 L105、§5 L181）、対照と証跡、着工・実行・CLOSED の境界（L3、§5 L183-184、§6）。
- 数値確定と着工承認の区別は正本 L3、設計メモ L3/L197、調査メモ §5 で一貫。
- 証跡保存先 `docs/audits/2026-12-19-B-260-evidence-shots/` は正本 §2 L53・§3.8 L106・§5 L181 と設計メモ L174 で一致。
- 本番・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md`・秘密・他モジュール非接触が正本 L11/L184 と各メモに明記。
- コード側の実現可能性: `FrameCaptureRecorder` は `FUGU_BOT_FRAMES_DIR` opt-in・FPS 5〜30 clamp・PNG＋`timing.tsv` 出力で、`FuguClientBotMod` L19 が起動時に登録する。`JukeboxV2BotScenario` は `pig.getXRot()` を直接参照しており、`yHeadRot`/`yBodyRot` も clientBot 内で利用実績あり（`PetBackpacksBotScenario` L477-482）。`ffmpeg` は `C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe` に存在し `libwebp_anim` 対応を確認。B-245c の変換手順（絶対パス・`scale=960:-2:flags=lanczos`・`-loop 0 -q:v 78`）も docs に存在する。
- 実クライアントの完了条件で使う `companionGateVerified`・`fuguErrors`、ライブの `fuguOrViaErrorCount` は実在する出力フィールド名と整合（`real-client-test.ps1` L1554/L2142、`live-test/run.mjs` L168）。

### 確認範囲・未確認点

- 確認した文書: B-260 正本計画書、設計メモ、現行調査メモ、Dot 監査判定票写し、改番メモ。
- 参照したコード: `JukeboxV2BotScenario.java`（CUT04 と report 周辺）、`FrameCaptureRecorder.java`、`FuguClientBotMod.java`（起動条件のみ）、`b165-jukebox-sync.mjs`（Step 7 周辺）、`real-client-test.ps1`（jukebox-v2・timeout・出力フィールド参照のみ）。
- 実行したのは読み取りと read-only の `git`・SHA-256・`ffmpeg -encoders` のみ。ビルド・テスト・ゲーム起動・RCON 操作は未実行（指示どおり）。
- 未確認: TRACK1 の `.viz` 実データのエネルギー区間、実サーバー/実クライアントでの挙動、`MobHeadbangService`/`MobHeadbangFilter` 本体（指定範囲外）、Dot 監査の原文（写しのみ）、旧 B-259 修正版原本（リポジトリに存在しない）、他レーン `feat/b259-cooking-gathering` の計画内容（改番メモの記載のみ）。
