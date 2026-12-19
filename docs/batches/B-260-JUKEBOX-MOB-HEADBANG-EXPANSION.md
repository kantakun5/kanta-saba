# B-260: ジュークボックス×モブのヘドバン拡張 — 種別個性・曲反応・群れの波・設定/コマンド詳細化・検証強化

- **状態**: `CLOSED PASS`（2026-12-19 実装・検証完了。改訂6〜11 は非本番検証承認下での検証段階の調整・修正を含む。最終独立パトロール A/B/C 全員 PASS（P0=0/P1=0）。本番配備・yaw 揺らぎ適用・責任者による CLOSED 判断は別途。詳細 `docs/audits/2026-12-19-B-260-final-verification-summary.md`）。当初の着工記録: 2026-12-19 ユーザー着工承認済み。承認対象: 改訂3 計画書 SHA-256 `F988A808E0012F642794649DACDFF6678E7544BD010621E3D27EA5E4A1CC073D`・設計メモ SHA-256 `054A9B96CDC9B387D08B16D78C0951F20E2C6F5E2ED49929C438B5B88986F7F3`、実装基準 main `8c95c460`。再パトロール4体全員 PASS（P0=0/P1=0）。12/19本人が演出数値一式を確定。数値確定は着工・実行・本番適用の承認ではない。非本番検証実行は 2026-12-19 ユーザー承認済み。CLOSED は責任者の独立レビュー後。改訂4（名前付き村人・行商人の凍結対策）は 2026-12-19 ユーザー承認済み）。
- **作成日**: 2026-12-19
- **設計参照 main**: `a10a0302`（2026-12-18）。**直近の監査提出HEAD**: `4481bb5a`。実装時の基準更新は別承認。
- **改番履歴（改訂1相当）**: 2026-12-19、別レーン `feat/b259-cooking-gathering`（`docs/batches/B-259-COOKING-GATHERING-FLOW.md`）が B-259 を使用中のため、旧 B-259 から **B-260** へ改番（内容は旧 B-259 修正版と同一、番号表記のみ変更）。旧 B-259 の Dot 監査受付ID `3106fa39fb40e28faeef8eed4d1cafd770b10ed4ff77dee4ef4e2a6058cef05a`（判定: 文書修正・独立再読済み / 着工保留、修正版 SHA-256 `02EB168D9D3F3CBA29BC05356E15A2BA3C8E9C5A298BA7F43523CC4C3EA42CA8`）。
- **改訂履歴（改訂2）**: 2026-12-19、実装前独立パトロール4体（A: 振り付け/曲反応、B: フィルタ/config/コマンド、C: サービス/I/O/性能/回帰、D: 監査反映/検証/境界）の P1 全件と P2/P3 主要項目を反映。主な確定: 頭部拍の源泉（`.viz` 実ビート配列）／hype 抽出式・最小被覆1秒／連続位相・yaw 式／hash01 式／ホップは生 `bassEnergy01` 比較・CD式・単調時計／config 不正値の安全側固定表／グループ ON/OFF API 形状／`EligibilityOptions` null 正規化／`.viz` 非同期方式（サービス内単一スレッド Executor＋ミラー＋失敗リトライ30秒）／`BeatView` 無状態再計算・世代キー／体 yaw 基準／20Hz 再確認セマンティクス／分類の網羅方針／CUT04・Step 7 の詳細手順と合否基準。パトロール記録は `docs/audits/2026-12-19-B-260-patrol-{A,B,C,D}-*.md`。
- **改訂履歴（改訂3）**: 2026-12-19、再パトロール4体（A2/B2/C2/D2）が全員 `VERDICT: PASS`（P0=0/P1=0、前回 P1 全件解消）となった後、残存 P2/P3 の明確化のみを反映（P0/P1 に影響しない）。主な確定: bpm/spread 無効入力の一本化、`beatTimesMs` はミラー投入時にソート済み配列を1回生成し同一参照共有（clone しない・変更禁止）、時計ドメイン統一と初回ホップ「経過∞」、yaw ゲート文言統一（事前ゲートなし・ドリフト基準超過で振幅0差し戻し）、config の `isInt` 判定・groups 親節非セクション時、status の `equalsIgnoreCase` と null 省略、ミラー上限32・ホップ上限4096の確定、計測手段、CUT04 の検証基盤・指標定義・回帰範囲・案表記。記録は `docs/audits/2026-12-19-B-260-patrol-*-recheck.md` と `docs/audits/2026-12-19-B-260-patrol-recheck-summary.md`。
- **改訂履歴（改訂4）**: 2026-12-19、ライブ検証 run1 で名前付き村人のヘドバン不動作（村人 Brain の LookControl 上書き）が判明し、ユーザー承認「村人向け追加対策を調査・実装」に基づく追加対策を反映。名前付き村人・行商人（`Villager`/`WanderingTrader` かつ `customName != null`）に限り、ヘドバン適用中は一時的に `setAI(false)` で凍結（`frozenVillagers` 管理）して LookControl 上書きを止め、`lookAt` で pitch/yaw を制御する。凍結中は `toCandidate` オーバーロードで `hasAi=true` 扱いとし、非適用 tick・`close()`・`reloadConfig`（allow-named-villagers=false）で `setAI(true)` 復帰。無名村人・他モブの AI は変更しない。調査は `docs/audits/2026-12-19-B-260-villager-headbang-investigation.md`。
- **改訂履歴（改訂5）**: 2026-12-19、実装後パトロール F2 が「`setAI(false)`（NoAI）中は `LivingEntity.aiStep()` が `serverAiStep()` を呼ばず `LookControl.tick()` が動かないため `lookAt` は適用されない」と指摘（P1）。凍結個体への頭部適用を `lookAt` から **`setRotation(bodyYaw, clampedPitch)` の直接適用**へ変更する（NoAI 中は LookControl が動かないため上書きされず値が保持される。体 yaw は現在値のまま変更せず、左右 `yawOffset` は凍結個体では適用しない＝pitch のみ）。通常個体は従来どおり `lookAt`。併せて例外安全性（解放ループ try/catch・適用ループ/close の try/finally）、管理下個体の `hasAI()` 再確認と再凍結、Step 7 の NoAI 確認（凍結中 `1b`・解放後 `0b`・無名村人/他モブ不変）、チャンクアンロード/クラッシュ時の NoAI 残留リスクの明記を追加。記録: `docs/audits/2026-12-19-B-260-impl-patrol-F2-freeze-boundary.md`。
- **改訂履歴（改訂6）**: 2026-12-19、実クライアント CUT04 attempt4 実測（`docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt4-analysis.md`）で (1) 通常個体 `lookAt` の yaw ±18° 適用は `pig_b` ON_CALM 体 yaw ドリフト 10.78°>5° で §3.5 の基準超過トリガーに該当し、OFF 区間でもバニラ `RandomLookAroundGoal`／徘徊が頭・体 yaw を 30〜224° 変動させるため yaw 振幅/分散 `ON>OFF` と体 yaw ドリフト絶対ゲートは環境ノイズで成立しないことから、**§3.5 フォールバックを発動し通常個体の適用 yaw 振幅を 0（pitch のみ）へ差し戻す**（choreography の yaw ±18° 計算・単体テストは保持、本番の yaw 揺らぎ適用は別承認）。CUT04 の yaw 振幅・分散・体 yaw ドリフトは生値記録のみとし合否は pitch 系・Pos・Health・除外・settle pitch で判定する。(2) CUT04 の立ちテイム済み狼は非接続 Owner だとバニラ `SitWhenOrderedToGoal.canUse()` が `getOwner()==null` で true になり強制座り→フィルタ除外・AI 停止となるため、Owner をオンラインのホスト BOT `fugubot2` の offline UUID に変更し、ホスト観測位置を狼から 9.49 blocks（>狼 LookAtPlayer 8.0・<FollowOwner 開始 10.0・猫 10.30・他モブ最小 11.4）の `(10010.5,150,10007.5)` へ変更する。(3) セグメント開始前に 10 tick の遷移破棄、観測中プレイヤー隔離（クライアント `(9990.5,150,9990.5)`）を維持。
- **改訂履歴（改訂7）**: 2026-12-19、実クライアント attempt5（`docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt5-analysis.md`）で改訂6 の全ゲート（狼・pitch・除外・Pos・Health・settle pitch・hype wave）が PASS し、残る失敗は `pig wave calm` 1 件のみとなった。原因はバニラ `RandomLookAroundGoal`（2%/tick・20〜40 tick 保持）が `LookControl` ターゲットを水平に上書きし、AI モブのヘドバン pitch を 20〜35 tick 連続でゼロ抑止するため（attempt5: pig_a ON_CALM 最長 21 tick 等、attempt4 でも 15〜16 tick）。プラグインが凍結し `setRotation` を直接適用する名前付き村人は AI 干渉がなく ON 区間 60 サンプル中ゼロ 0 件の連続波形であるため、**位相の波（相互相関・期待ラグ）検証を固定 UUID の凍結名前付き村人ペア（既存 `villager` UUID `(0,0,0,257)` hash01≈0.0138、新規 `villager_b` UUID `(0,0,0,213)` hash01≈0.9934・セル (10001,10001)（パトロール F5AA P0: 当初案 (10001,9996) は壁が設置済みジュークボックス (10000,150,9997) を破壊するため移設）・CustomName 付き）で実施**する。検証式・閾値（calm: bestLag≠0・符号一致・corr>0.2、hype: 符号一致・lag 0 許容、期待値 `(seedA-seedB)×spread`、hype は ×0.35）は不変。pig_a/pig_b の相関は診断値として report に記録のみ。
- **改訂履歴（改訂8）**: 2026-12-19、実クライアント attempt6 で CUT04〜CUT11 が全て PASS（狼 Owner=ホスト BOT・波ゲート villager ペア・`waveBestLagCalmTicks=-1 corr=0.5839`/hype `lag0 corr=0.5213`）したが CUT12 で TAB roster にホストが不在となった。調査の結果、検証スロットで有効な `FuguMobBridge` の **crazy pack spawn**（2 人以上・60 秒周期・4〜7 体、装備名 `イカれ剣`）と CUT04 の `time set midnight` による自然敵（8% で crazy 化）が、ホスト BOT や CUT04 のテイム済み狼を殺害し（死亡 respawn によるセッション/hello 状態喪失で TAB roster 欠落・`/jb play` 再送ループ、狼は「魂の控え」保護で消失）、CUT04 サンプル欠損を起こすことが判明（`docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt6-to-9-analysis.md`）。対策として **(1) 検証スロット実行時のみ `plugins/FuguMobBridge/config.yml` の `enabled` を一時 `false` に変更（バックアップ＋終了後 SHA-256 一致復元、本番・コード非変更）**、**(2) ハーネスで CUT04 中のみ `gamerule doMobSpawning false` を適用し元値を復元**、**(3) CUT04 構築・召喚直前に残存 crazy/敵対モブを kill** を追加する。一時診断ログ（HostBot / JukeboxClientState / プラグイン）は全て revert 済み。
- **改訂履歴（改訂9）**: 2026-12-19、attempt10 で CUT01〜CUT11 と CUT04 全ゲートが PASS したが CUT12 が再び `host=false` で失敗。真因は `clearCut04Cells` 冒頭の y149 床 air fill 2 命令（`fill 10003 149 9992 10008 149 10003 air` / `fill 9996 149 9992 10002 149 9993 air`）が、`real-client-test.ps1` 準備と `tickCut04BuildCells` が敷いた床を消し、`CUT04_RESTORE` でホスト BOT を `(10007.1,150,10002.5)` へ戻した際に床が無く落下死→respawn でクライアントセッション消失・範囲外化（`TAB_ROSTER` 欠落・`/jb play` 再送ループ）を起こしていたこと（`docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt10-analysis.md`）。修正として `clearCut04Cells` から y149 床の air fill を削除し施工済み stone 床を維持する（セル壁・屋根の air fill は維持）。attempt9 の狼殺害は自然湧き crazy mob が原因であり改訂8 の隔離は維持する。
- **改訂履歴（改訂10）**: 2026-12-19、attempt11 で実クライアント `jukebox-v2` が **全 15 ステップ（CUT01〜CUT14＋cleanup）PASS**（`tabRosterCountObserved=2`、CUT04 全ゲート PASS）。しかし 2 回目の attempt12 は CUT04 の 1 ゲート `spider horizontal disp ON_CALM exceeds OFF_CALM by >0.5 (relative)` のみ失敗した。spider は 3×3 セル内をランダム徘徊するため、OFF 区間で偶然静止し ON 区間で徘徊すると相対 Pos ゲートが確率的に破れる（機能不具合ではなくハーネスゲート設計の問題）。非 confined 個体（spider/wolf/villager）の Pos 相対ゲートを廃止し、**セル中心からの絶対距離ゲート** `maxCellOffsetOnCalm/Hype <= halfSize + 1.0`（spider 2.0 / 1x1 1.0）へ変更する（セル外逸脱を検出しつつランダム徘徊で破れない）。confined 個体の絶対 0.5 ゲートは維持し、`maxDispOnCalm/OffCalm` は診断記録として残す。
- **改訂履歴（改訂11）**: 2026-12-19、b165 ライブ検証（現行 JAR SHA `8F370356…`）で runA は全 11 Step PASS したが、runB は Step7 phase C の `pig Y displacement=1.000 exceeds draft gate 0.25` で失敗。原因は AI 有効のブタが 13×13 プラットフォーム内をランダム徘徊し、中央の高さ 1 のジュークボックスブロックへ自動ジャンプして乗ったこと（Y がちょうど 1.0 変化。以前の run5 と同症状、プラグインの hop velY=0.18 はゲート内で正常）。対策として b165 シナリオ Step7 でブタを **1×1・高さ 2 のガラスペン**（`(jukeboxPos.x+2, iy, jukeboxPos.z+2)`、`iy` と `iy+1` の外周 glass）に隔離し、AI・lookAt・マイクロホップ判定は維持、Step7 finally でペンを撤去する。ゲート値・他ステップ・プラグインは不変。
- **対象モジュール**: `fugu-jukebox`（本体＋テスト）、`fugu-companion-fabric`（`src/clientBot` 検証シナリオのみ・製品コード非変更）、`distribution/live-test/scenarios/b165-jukebox-sync.mjs`（検証シナリオのみ）、`distribution/scripts/jukebox-v2-seed.mjs`（必要な場合のみ・検証シード）、`docs/audits/`（記録・証跡）
- **設計メモ**: [2026-12-18-B-260-jukebox-mob-headbang-design.md](../audits/2026-12-18-B-260-jukebox-mob-headbang-design.md)
- **現行調査メモ**: [2026-12-18-jukebox-mob-headbang-current-analysis.md](../audits/2026-12-18-jukebox-mob-headbang-current-analysis.md)
- **ユーザー確定要望（2026-12-18 ヒアリング）**: 設定・UI の詳細化 / 振り付け・曲反応の深化 / 検証・証拠の充実。既存安全仕様は一部緩和（テイム済みペット参加・名前付き村人/行商人参加）。新バッチで計画→監査→実装。振り付け・曲反応の規模は**中規模**（種別個性＋曲反応＋群れの波）。
- **ユーザー条件（2026-12-19・当時の記録）**: 実装前に独立パトロールを1回通し、問題がなければ着工（当時は再確認待ちだった。その後 A2〜D2 を含む再パトロールで P0=0/P1=0 を確認し実装・検証を完了。現在は冒頭の状態を参照）。
- **非本番検証の実行承認（記録）**: 2026-12-19 ユーザーが「非本番予約枠の検証実行（ライブ `b165-jukebox-sync`・実クライアント `jukebox-v2` を各2回連続、予約キュー経由・`slot-2`/`slot-3` 優先・本番非接触、証跡保存）」を承認済み。実装着工の承認とは別。
- **保護（厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない）、他モジュール（`fugu-jukebox-core` を含む）、他バッチ計画（B-230/B-257/B-258/B-259 等）は一切触らない。

---

## 1. ゴール / 非ゴール

### ゴール
1. **振り付け・曲反応の深化（中規模）**: モブ種別グループ（8 分類）ごとに振幅・左右振り・ホップ傾向を変え、`.viz` の盛り上がり判定（hype）・省エネ時減衰（calm）・群れの位相ずれ（波）を追加する。動きは頭の向き（pitch / yaw）と既存安全小ホップ（`velY=0.18`）の範囲内に限定する。
2. **対象の緩和**: 立ちテイム済みペット、名前付き通常村人・行商人を候補とし、2つの設定は既定 true。false は対応する旧除外に戻す。保護NPC、座り/リード/騎乗/睡眠、ボスなど既存の除外が常に優先。**名前付き村人・行商人は Brain の LookControl 上書きを避けるため、改訂4 でヘドバン適用中は一時凍結（setAI(false)）する**。
3. **サーバー config の詳細化**: ペット参加許可・名前付き村人参加許可・盛り上がり閾値・位相ずれ幅・種別グループ別 ON/OFF を `config.yml` で調整可能にする（既存 4 キーは不変）。
4. **`/jb headbang` 拡充**: `on|off`・引数なしトグルは自分が所有する再生の設定を変更。`status` は読み取りのみ。`on` はサーバーの禁止条件を解除せず、聴取者側の非表示ではない。
5. **検証・証拠の充実**: 単体テスト追加、実クライアント CUT04 の複数種観測・ON/OFF 対照・連続フレーム Animated WebP 証拠、2-Bot ライブ Step 7 拡張、独立パトロール 4 体合格。

### 非ゴール（今回やらない）
- 再生者個人の「強さ」三段階設定（見送り）。
- Companion 設定画面の新規 UI 拡張（既存ヘドバン ON/OFF トグルはそのまま維持）。聴取者ごとの表示 ON/OFF（Companion 描画 Mixin が必要なため見送り）。
- パーティクル・音・照明演出、プレイヤーのダンス参加、報酬・実績。
- 体全体の動き・大ジャンプ・伸縮（中規模のため見送り。既存 `SAFE_HOP_VELOCITY_Y=0.18` 不変）。
- 既存安全上限（半径 24m・per-session 32・global 64・scan 256・ホップ 0.18・pitch clamp ±40°）の変更。
- ボス・無敵・AI なし・リード・乗車・睡眠・テイム済みの座り/騎乗・PDC トークン/スコアボードタグ除外の廃止。
- プロトコル（`PlayerJukeboxSettings` JSON・`HEADBANG_TOGGLE`）・既存 UI レイアウト・`fugu-jukebox-core` の変更。
- `PlaybackManager.pushVizBundle`/`rebuildRoster` 等、既存 10Hz 経路の同期 `loadVizFile` の非同期化（**headbang 経路限定で非同期化**し、既存経路の残存は既存問題として残課題に明記）。
- `FrameCaptureRecorder.java` の変更（環境変数 `FUGU_BOT_FRAMES_DIR` で有効化時は常時録画、ON/OFF 区間は後処理で `timing.tsv` と突合して切り出す。`HARD_TIMEOUT_MS` を 300 秒超へ上げる場合も `real-client-test.ps1` は変更対象外のため、検証実行時に `-TimeoutSec` を明示する）。
- 本番・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md`・本番 DB・秘密ファイルへの接触。

---

## 2. ロックした判断（このバッチで変えないこと・契約）

| 項目 | 固定内容 |
|---|---|
| 対象モジュール | `fugu-jukebox` / `fugu-companion-fabric`（`src/clientBot` のみ） / `distribution/live-test/scenarios/b165-jukebox-sync.mjs` / `distribution/scripts/jukebox-v2-seed.mjs`（必要な場合のみ） / `docs/audits/`。`fugu-jukebox-core`・他モジュール非接触 |
| 実行モデル | メインスレッド 20Hz（`PlaybackManager.tickHeadbang20Hz` → `MobHeadbangService.tickMainThread`）、候補スキャン 4 tick（5Hz）はヒント扱い、対象チャンクロード済みのみ、paused セッション除外。既存コンストラクタ `MobHeadbangService(JukeboxConfig, LibraryStore)` / 3 引数版互換維持 |
| 既存の安全上限 | 半径 24m、per-session 32、global 64/tick、scan 256 を緩めない。**scan 256 は重複排除後の候補数でカウントし、グループ除外候補も含む**（現行どおり scanned++ の後に除外判定）。未ロードチャンクは作業しない。小ホップ 0.18・最終 pitch ±40° を維持。多数セッション時の tick 全体作業量は計測して証跡化 |
| 既存の除外 | ボス（`Boss`）・無敵・AI なし・silent・リード・乗車・乗客あり・睡眠・座り（`Sittable`）・EntityType 除外（PLAYER/ENDER_DRAGON/WITHER/WARDEN/ELDER_GUARDIAN/ARMOR_STAND）・PDC トークン（`fugu-raid`/`fugu-rpg`/`fugu-villager-bridge`/`fugu-mob-bridge`/`citizens`/`npc` 等）・スコアボードタグ（`raid`/`boss`/`npc`/`trader`/`fugu_*` 等）は**すべて維持**。緩和設定 true でも常に除外が優先。**改訂4 例外**: サービスが凍結管理する名前付き村人・行商人（`frozenVillagers` 登録済み）は `toCandidate` オーバーロードで `hasAi=true` 扱いとし、凍結により `hasAi=false` となっても対象を維持する（その他の除外は引き続き優先） |
| 緩和仕様 | 立ちテイム済みペットと名前付き通常村人・行商人だけを候補に追加。2 設定は既定 true、false は対応する旧除外。座り・騎乗・乗客・リード・睡眠、PDC/タグ付き商人 NPC、ボス等は継続除外。**名前付き村人・行商人（Villager/WanderingTrader かつ customName あり）は適用中のみ一時凍結（setAI(false)）し、対象外・close・reload（allow-named-villagers=false）で setAI(true) 復帰。無名村人・他モブは凍結しない** |
| 既存単一引数 API | `MobHeadbangFilter.isEligible(MobCandidate)` と既存 `selectForTick` 3/4 引数は厳格既定（緩和なし）を維持し、既存テストを壊さない。`MobHeadbangService` が config から `EligibilityOptions` を構築して新オーバーロードへ渡す。レガシー `selectForTick` は `DEFAULT` かつ**全 8 グループ有効**へ委譲 |
| 数値（12/19本人確定） | §4.2–4.3 の係数・初期値一式。既定の盛り上がり閾値 0.62・位相ずれ 90ms、最終 yaw ±18°。ホップ CD は `max(350ms, 350ms × groupCdMul × (hype ? 0.70 : 1.0))` で最終間隔 350ms 以上。既存の安全上限は維持 |
| グループ分類 | 新規 `MobHeadbangChoreography.MobGroup`（QUAD / HUMANOID / ARTHROPOD / SMALL / SLIME / FLOATING / HEAVY / DEFAULT）。**§3.1 の分類表に列挙した既知種別のみ分類し、列挙外・未知・null・空白は DEFAULT**。重複は優先順位（SMALL > ARTHROPOD > FLOATING > SLIME > HEAVY > HUMANOID > QUAD）で一意化。`classify` は `toUpperCase(Locale.ROOT)` 正規化してから照合。WARDEN 等の除外種は classify 上は分類されても Filter で除外される旨を注記 |
| 頭部拍の源泉 | ビート時刻は `BeatView.beatTimesMs`（セッションの `.viz` 実ビート配列のコピー、ソート済み、最大 72,000 要素）を用いる。モブのシフト後時刻 `effectivePosMs` に対し `|beat - effectivePosMs| <= 110ms` の要素があれば `shiftedOnBeat`。`BeatView` にビート配列を含める。フォールバック時は beat 配列空で `Math.floorMod(effectivePosMs, 500) < 110`（非対称 110ms 幅、既存 fallback と同型） |
| 曲反応（hype） | 現在フレーム（`posMs / frameStepMs` を末尾にクランプ）の `overallEnergy01`（16 帯域平均/255）と、**実経過の過去 2 秒窓 `[posMs-2000, posMs]` 内のフレームを最大 40 サンプル均等抽出した overallEnergy01 の単純平均**を区別する。`hype = (窓内フレームの被覆時間 N×frameStepMs >= 1000ms) かつ (平均 >= hypeThreshold)`（境界は `>=`）。決定不能（viz なし・フレーム 0・窓内 N=0 等）は hype=false（viz が有効なら他値はそのまま）。未来・旧曲のデータや未サンプル区間を埋めない。`posMs` の過去方向のみを見るため巻き戻し時の持越しなし |
| `.viz` 非同期方式 | **`MobHeadbangService` 内の遅延初期化・単一スレッド daemon Executor** で `LibraryStore.loadVizFile` を実行。メインスレッドはサービス内ミラーキャッシュ（`ConcurrentHashMap<String, VizEntry>`、上限 **32 件**・挿入順キュー等で古い順に削除）のみ参照し、未取得は即フォールバック。同一ハッシュの投入は inFlight で抑止。失敗（empty）は 30,000ms の再試行間隔（retryAfter。期限切れは遅延掃除または上限 **512 件** で打ち切り）。`audioHash` 空（VANILLA_DISC）は非同期投入しない。ミラー投入時に非同期スレッド上で `prepareBeatTimes(viz)` によるソート済みビート配列を1回生成して `VizEntry(VizFile, int[] sortedBeatTimes)` として保持し、毎 tick 同一参照を `fromViz` に渡す（毎 tick の `beatMs()` クローン・ソートは行わない）。`close()`（closed フラグで以後の投入を抑止）を追加し `FuguJukeboxPlugin.onDisable()` から呼ぶ。設定リロードは `reloadConfig(JukeboxConfig)` を `FuguJukeboxPlugin.reloadJukeboxConfig()` から呼ぶ。retry 期限・ホップ経過は注入 `LongSupplier`（単調 ms）で統一し、`tickMainThread` の `nowMs` 引数はセッション位置計算専用とする |
| 世代・キャッシュ | `VizFile` ミラーは `audioHash` キーで再利用（遅延結果は陳腐化しない）。`BeatView` は毎 tick 現在 `posMs` から**無状態に再計算**（seek・曲切替・一時停止再開の旧解析持越しなし）。status 用 `lastBeatBySession` は `(sessionId, audioHash, startedAtServerMs, BeatView)` を持ち、対象外セッション（停止・paused・設定OFF・チャンク未ロード等）を毎 tick 削除。読み書きはメインスレッド限定。status は自分の所有する非 paused の有効再生のみ（所有者→セッション解決は `PlaybackManager.findByOwner` の先頭一致前例に従う）。`latestBeatForSession` が null（再生開始直後でキャッシュ未投入）の場合は第6項目を省略。読取時の陳腐化は最大1tick（次tickで上書き・対象外削除される）として許容する |
| yaw 基準 | 各 tick のモブの**体 yaw** `mob.getLocation().getYaw()` を基準とし、`targetYawDeg = normalizeYaw(bodyYaw + yawOffsetDeg)`（**改訂6によりサービス適用時は `computeTargetYaw(bodyYaw, 0.0f)`。`pose` の yaw ±18° 計算自体は保持**）。前回命令値・前 tick の頭 yaw を基準に加算しない。体 yaw が非有限なら yaw 適用を抑止し、`eye.getYaw()` 方向へ pitch のみ適用する。**事前の有効化ゲートは置かず**、CUT04 で体 yaw の正味ドリフトを測定し、基準超過時は yaw 振幅 0 へ差し戻して再検証する（本番配備は別承認） |
| 20Hz 再確認 | セッション優先順は `activeSessions` スナップショット順（サービス内は `LinkedHashMap` で保持）。5Hz スキャンはヒント。20Hz 適用直前に (i) モブ有効 (ii) セッションが現在 eligible（activeSessions に含まれ paused でない・所有者設定 ON・ワールド取得可・セッション中心チャンクがロード済み）(iii) 同一ワールドかつセッション中心から半径以内 (iv) 既存除外・`EligibilityOptions`・グループ有効を公開ヘルパーで再評価。落ちた候補はその tick 適用しない（**フィルタのみ・繰り上げ再選定なし**）。同一モブは候補選定の重複排除で 1tick 最大 1 セッション、落ちても同一 tick 内で他セッションへ付け替えない。距離同点の順序は現行どおり入力順（stable sort）でよい |
| コマンド互換 | `/jb headbang`（引数なし）はトグル、`on|off`（`true|false` 含む、`equalsIgnoreCase`）は既存どおり設定保存＋`sendSettingsSync`。第 2 引数のみ判定（`on extra` は on 扱い、現行踏襲）。`status` 追加（読み取り専用・`updateSettings`/`sendSettingsSync` を呼ばない）。未知の第 2 引数は設定を変更せず使い方案内（誤って OFF にしない）。タブ補完は `on`/`off`/`status`。`PLAYER_SUBS` は変更しない（`hb` は既存分岐で受理済み） |
| protocol / UI | `PlayerJukeboxSettings` JSON・`HEADBANG_TOGGLE`・Companion 設定画面（既存トグル）・fallback GUI は変更なし。`JukeboxConfig` の既存コンストラクタ 2 本は §4.3 既定値で新マスタへ委譲し、新引数は末尾 `hologramEnabled` の後に `boolean allowTamedPets, boolean allowNamedVillagers, double hypeThreshold, int phaseSpreadMs, Map<String, Boolean> groups` の順で追加 |
| 検証 | 操作は予約キュー経由（`slot-2`/`slot-3` 優先）。ゲーム内主張はスクリーンショット・連続フレーム・実測ログの証拠必須（証拠なしは未検証と明記）。静止画単独では合格にしない。実装担当は自己検証を完了扱いにしない |
| 証跡保存先 | `docs/audits/2026-12-19-B-260-evidence-shots/`（スクショ・Animated WebP・実行 JSON・フレームサマリ・per-tick 計測 CSV・`/jb headbang status` 出力・実効 config 値・`timing.tsv` との区間対応）。検証記録で日時・手順・対象コミット・実効設定・曲/個体条件と対応づけ |

---

## 3. 実装設計（必須要件）

### 3.1 新規 Pure Java: `MobHeadbangChoreography`（`fugu-jukebox/.../service/`）

- `enum MobGroup { QUAD, HUMANOID, ARTHROPOD, SMALL, SLIME, FLOATING, HEAVY, DEFAULT }`
- `static MobGroup classify(String entityTypeName)`: `toUpperCase(Locale.ROOT)` 正規化後、下記の分類表に一致すればそのグループ、それ以外・null・空白は DEFAULT。重複は優先順位（SMALL > ARTHROPOD > FLOATING > SLIME > HEAVY > HUMANOID > QUAD）で一意化。

  | グループ | 既知種別（実装時に `EntityType` 実在名と突合して整理。列挙外は DEFAULT） |
  |---|---|
  | SMALL | SILVERFISH, ENDERMITE, RABBIT, CHICKEN, CAT, OCELOT, FOX, BEE, FROG, TADPOLE, BAT, PARROT, ARMADILLO, ALLAY |
  | ARTHROPOD | SPIDER, CAVE_SPIDER |
  | FLOATING | GHAST, BLAZE, PHANTOM, VEX, BREEZE, HAPPY_GHAST, SHULKER, ENDERMAN |
  | SLIME | SLIME, MAGMA_CUBE |
  | HEAVY | IRON_GOLEM, RAVAGER, HOGLIN, ZOGLIN, POLAR_BEAR, SNIFFER, WARDEN（※WARDEN は Filter 除外種。classify 上は HEAVY） |
  | HUMANOID | ZOMBIE, ZOMBIE_VILLAGER, HUSK, DROWNED, SKELETON, STRAY, BOGGED, PILLAGER, VINDICATOR, EVOKER, WITCH, VILLAGER, WANDERING_TRADER, ZOMBIFIED_PIGLIN, PIGLIN, PIGLIN_BRUTE, ILLUSIONER, GIANT |
  | QUAD | PIG, COW, SHEEP, HORSE, DONKEY, MULE, LLAMA, TRADER_LLAMA, GOAT, WOLF, CAMEL, MOOSHROOM, PANDA, AXOLOTL, STRIDER, TURTLE |
  | DEFAULT | 上記以外すべて |

  - `MOOSHROOM`/`MUSHROOM_COW` のような旧名併記は実名突合で整理し、死文字列を残さない。CREEPER 等の未列挙種は DEFAULT。
- `static double hash01(UUID mobUuid)`（正確式を固定。SplitMix64 ベース・53bit 精度）:
  ```java
  long z = mobUuid.getMostSignificantBits() * 0x9E3779B97F4A7C15L + mobUuid.getLeastSignificantBits();
  z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
  z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
  z = z ^ (z >>> 31);
  double seed = (z >>> 11) * 0x1.0p-53; // 0.0 <= seed < 1.0
  ```
  - `seed = hash01(mobUuid)` を 1 本化し、`phaseOffsetMs = seed × spreadMs`（0..spread の遅れ方向。群れ全体が平均 `spread/2` 遅れるのは意図）、yaw 位相にも同じ `seed` を使用（呼出側で二重計算しない）。ハッシュ衝突は原理上あり得るため「異 UUID は必ず異値」はテスト命題にしない（固定 UUID の期待値と、衝突しないことを確認した UUID ペアで検証）。`mobUuid == null` は `0.0` を返す。
- `record Pose(float pitchDeg, float yawOffsetDeg)`。
- `static Pose pose(MobGroup group, BeatView beat, long posMs, UUID mobUuid, double spreadMs)`:
  - 無効入力（一本化）: 引数（group/beat/mobUuid）null・bassEnergy/overall 非有限・posMs<0 → 0 姿勢（pitch=0, yaw=0）。bpm 非有限/<=0 は 120 として計算（0 姿勢にしない）、spreadMs は非有限→0、有限なら 0..250 に clamp、seed は 0..1 に clamp。NaN を出力へ伝播させない。`hash01(null)=0.0`、`hopIntervalMs` の group/beat が null なら 350.0、`shouldHop` は group/beat が null なら false。
  - `spread = clamp(spreadMs, 0, 250) × (beat.hype() ? 0.35 : 1.0)`（spreadMs 非有限は 0）
  - `long effectivePosMs = posMs + (long) (seed × spread)`（>= 0、切り捨て。式の `posMs` 引数を権威とし、`beat.posMs` は生成時刻の記録で呼出側は一致させる）
  - `shiftedOnBeat = beat.vizPresent() ? MobHeadbangBeatAnalysis.isBeatNear(beat.beatTimesMs(), effectivePosMs, 110) : (Math.floorMod(effectivePosMs, 500L) < 110L)`
  - `beatPeriodMs = 60000.0 / Math.max(60.0, beat.bpm())`（double）
  - `continuousPhase = 2.0 * Math.PI * effectivePosMs / beatPeriodMs`（**mod なし・unwrapped**。freqMul を掛けても 2 周期目以降がずれない）
  - `pitchEnergy = Math.max(0.55, beat.bassEnergy01())`
  - `basePitch = shiftedOnBeat ? (26.0 + pitchEnergy * 14.0) : (-24.0 * Math.sin(continuousPhase * group.freqMul()) * pitchEnergy)`
  - `hypeMulPitch = hype ? 1.20 : 1.0`、`calmMulPitch = (vizPresent && overallEnergy01 < 0.35) ? 0.80 : 1.0`
  - `pitchDeg = clamp(basePitch × ampMul × hypeMulPitch × calmMulPitch, -40.0, +40.0)`
  - `hypeMulYaw = hype ? 1.25 : 1.0`、`calmMulYaw = (vizPresent && overallEnergy01 < 0.35) ? 0.70 : 1.0`
  - `yawRaw = Math.sin(continuousPhase * group.freqMul() + seed * 2.0 * Math.PI) × group.yawMaxDeg() × hypeMulYaw × calmMulYaw`
  - `yawOffsetDeg = clamp(yawRaw, -18.0, +18.0)`（hype/calm 補正後も最終上限 ±18°。基準への相対値であり前回命令へ加算しない）
  - 注: hype 切替 tick の位相・乗数変化による跳躍、および onBeat 遷移時の跳躍は仕様として許容し、連続性テストの対象外。
- `static double hopIntervalMs(MobGroup group, BeatView beat)`:
  - `return Math.max(350.0, 350.0 * group.hopCdMul() * (beat.hype() ? 0.70 : 1.0));`
- `static boolean shouldHop(MobGroup group, BeatView beat, long elapsedSinceLastHopMs)`:
  - `beat.onBeat()`（**未シフト共有拍**）かつ `beat.bassEnergy01() >= group.hopEnergyThreshold()`（**生の bassEnergy01**。floor 済み `pitchEnergy` は使わない）かつ `elapsedSinceLastHopMs >= hopIntervalMs(group, beat)`。
  - 境界テスト: HEAVY hype 時 interval=367.5ms → 367 不可・368 可。各グループの閾値直下/直上と「onBeat でも bass が閾値未満ならホップしない」を固定。
  - `canSafeMicroHop`（接地・頭上が passable・|velY|<0.05）はサービス側で AND。速度 0.18 固定。

### 3.2 新規 Pure Java: `MobHeadbangBeatAnalysis`

- 定数: `BEAT_WINDOW_MS = 110`、`HYPE_WINDOW_MS = 2000`、`MAX_HYPE_SAMPLES = 40`、`MIN_HYPE_COVERAGE_MS = 1000`、`DEFAULT_HYPE_THRESHOLD = 0.62`。
- `record BeatView(boolean vizPresent, boolean onBeat, float bassEnergy01, float overallEnergy01, boolean hype, long posMs, float bpm, int[] beatTimesMs)`。`beatTimesMs` はソート済み配列への**参照を保持**し clone しない（null は空配列に正規化。accessor は内部参照を返し「変更禁止」）。配列成分を持つため `equals`/`hashCode` は override しない（テストは成分別＋`Arrays.equals` で比較）。
- `static int[] prepareBeatTimes(VizFile viz)`: `viz.beatMs()` を 1 回だけ取得し、ソート済み配列を返す（既にソート済みならソート省略可、空/null は空配列）。**本番サービスは非同期ミラー投入時に 1 回だけ呼び、ソート済み配列をミラーに保持して毎 tick の `fromViz` に同一参照を渡す**。
- `static BeatView fromViz(VizFile viz, int[] sortedBeatTimes, long posMs, int windowMs, double hypeThreshold)`（主 API）: ソート済み配列をそのまま `BeatView.beatTimesMs` に保持。未シフト `onBeat` も `isBeatNear(sortedBeatTimes, posMs, window)` で判定（`viz.isBeatNear` の線形走査と結果は同一）。簡易版 `fromViz(VizFile viz, long posMs, int windowMs, double hypeThreshold)` は `prepareBeatTimes(viz)` を呼ぶだけのテスト用オーバーロードとして残す。
  - 無効: `viz == null || viz.frameCount() == 0 || posMs < 0 || viz.frameStepMs() <= 0` → `fallback(posMs)`。
  - `bpm = (viz.bpm() > 40.0f && viz.bpm() < 240.0f) ? viz.bpm() : 120.0f`（**厳密不等号**。40.0/240.0 は 120）。
  - `onBeat = isBeatNear(sortedBeatTimes, posMs, Math.max(0, windowMs))`（`<= window`。簡易版は `viz.isBeatNear` と同値）。
  - 現在フレーム `idx = (int) Math.min(viz.frameCount() - 1, Math.max(0, posMs / viz.frameStepMs()))`。
  - `bassEnergy01 = 帯域 0..3 平均 / 255.0f`、`overallEnergy01 = 帯域 0..15 平均 / 255.0f`（現在フレーム）。
  - hype 抽出式（フレーム時刻 `t_i = i * frameStepMs` のサンプル集合）:
    - `first = max(0, ceil((posMs - 2000) / frameStepMs))`、`last = min(frameCount - 1, floor(posMs / frameStepMs))`。
    - `N = last - first + 1`。`N <= 0` または `N * frameStepMs < 1000` → `hype = false`。
    - `sampleCount = min(N, 40)`。`sampleIdx(k) = (sampleCount == 1) ? first : first + floor(k * (N - 1) / (sampleCount - 1))`（k = 0..sampleCount-1）。
    - `avg = mean(overallEnergy01(sampleIdx(k)))`。
    - `hype = (avg >= clampedThreshold)`。`clampedThreshold`: 非有限/Nan → `DEFAULT_HYPE_THRESHOLD (0.62)`、有限なら 0.0..1.0 に clamp。
  - `beatTimesMs`: 引数 `sortedBeatTimes` の参照を保持（null は空配列。`prepareBeatTimes` がソート済みを保証。空可）。
  - 注: 窓は `posMs` の過去方向のみ。`posMs` が viz 末尾を超えても現在フレームは末尾にクランプし、窓内にフレームがあれば計算する（N=0 なら hype=false）。
- `static BeatView fallback(long posMs)`:
  - `safePos = Math.max(0L, posMs)`。`onBeat = (safePos % 500L) < 110L`。`bassEnergy01 = onBeat ? 0.65f : 0.35f`。`overallEnergy01 = 0.5f`。`hype = false`。`bpm = 120.0f`。`beatTimesMs = new int[0]`。`vizPresent = false`。`BeatView.posMs` には `safePos` を格納する。
- `static boolean isBeatNear(int[] sortedBeats, long posMs, int windowMs)`:
  - ソート済み int 配列に対する **long 比較の手動二分探索**（`Arrays.binarySearch(int[])` へ long を cast しない）で `|beat - posMs| <= windowMs` を判定。`sortedBeats` は null/空なら false。
- 期待値テスト例: step=50/10/100、pos=0、pos=2000、末尾超え、ちょうど閾値 0.62、サンプル不足（被覆<1秒）、未来フレーム非混入、巻き戻し相当（pos 減少時の再計算が同じ結果になること）。

### 3.3 `MobHeadbangFilter` 拡張

- `record EligibilityOptions(boolean allowTamedPets, boolean allowNamedVillagers)`、`DEFAULT = (false, false)`。`isEligible(c, null)` / `selectForTick(..., null, ...)` は各静的メソッド冒頭で `null` を `DEFAULT` に置換して厳格既定として動作（null 呼出では record は生成されないため呼出側で正規化する）。
- `isEligible(MobCandidate c, EligibilityOptions options)` を新設。`c == null` → false。`options == null` → DEFAULT。既存 `isEligible(c)` は DEFAULT 委譲。
  - `tamed && !allowTamedPets` のみ除外条件を外せる。`sittingTameable` / `insideVehicle` / `hasPassengers` / `leashed` / `sleeping` / 無敵 / `Boss` / `hasAi=false` / silent / 種別除外 / PDC / タグは引き続き除外。
  - `villagerOrTraderWithCustomName && !allowNamedVillagers` のみ除外条件を外せる。PDC トークン・スコアボードタグ・種別除外は引き続き適用。`toCandidate` 不変。
- グループ別 ON/OFF（**API 形状を固定**）:
  - `EligibilityOptions` に groups は**含めない**。`isEligible(c, options)` はグループを見ない。
  - 新オーバーロード `selectForTick(List<SessionCandidates> sessions, int perSessionCap, int globalTickCap, int maxScannedEntitiesPerTick, EligibilityOptions options, Set<MobGroup> enabledGroups)`。
  - `options == null` → `DEFAULT`。`enabledGroups == null` → 全 8 グループ有効（レガシー互換）。**空集合 → 全候補除外（fail-closed）**。未知種別は DEFAULT として判定。
  - 既存 3/4 引数 `selectForTick` は `DEFAULT`＋全 8 グループ有効で新オーバーロードへ委譲。
  - 走査順: 候補を dedup 後に scanned++ し（**グループ除外候補も scan 256 にカウント**）、`isEligible(c, options)` 通過後に `enabledGroups.contains(classify(c.entityTypeName()))` を判定して eligible リストへ入れる。
  - 20Hz 再確認用に公開ヘルパー `static boolean isGroupEnabled(MobCandidate c, Set<MobGroup> enabledGroups)` を追加（`c == null` → false を先に判定、`enabledGroups == null` → 全 8 グループ有効、空集合 → false）。サービスは毎 tick 再確認で `isEligible(c, options)` と本ヘルパーを使う。候補選定の距離同点順は入力順（stable sort・現行踏襲）でよい。
- 旧 18 引数 `MobCandidate` が canonical。短縮コンストラクタは `tamed = sittingTameable` のため「立ちテイム済み」の緩和テストには使わない（既存 JB-29 テストは canonical 18 引数を使用済み）。

### 3.4 `JukeboxConfig` / `config.yml`

- 既存 4 キー不変:
  - `playback.mob-headbang-default: true` / `playback.mob-headbang-radius: 24.0` / `playback.mob-headbang-max-per-session: 32` / `playback.mob-headbang-global-tick-cap: 64`
- 新規 12 キー（§4.3 の既定値・clamp）。`config.yml` にコメント付きで追記。
- **読み込み規則（欠損・型不正・範囲外を区別）**:
  - 欠損（`cfg.contains(path)` が false）→ §4.3 既定値。
  - 存在するが型不正: `allow-tamed-pets` → `false`、`allow-named-villagers` → `false`、`groups.<g>` → そのグループ `false`、`hype-threshold` → `0.62`、`phase-spread-ms` → `90`。
  - `allow-*` / `groups.*` は `cfg.isBoolean(path)` で型確認（boolean 以外は上記安全側）。
  - `hype-threshold` は `Number` として解釈できる場合のみ採用し、非有限（NaN/Infinity）または数値型でない場合は `0.62`。有限値は 0.0〜1.0 に clamp。**`clampDouble` の非有限→min 落下を流用しない**（NaN が 0.0＝常時 hype になる事故を防ぐ）。
  - `phase-spread-ms` は **`contains(path) && isInt(path)` の場合のみ採用**（整数値 Double の `120.0`・小数・文字列・非有限はすべて型不正＝`90`）。有限 int は 0〜250 に clamp。`120.0` ケースを config テスト行列に含める。
  - `mob-headbang-groups` 親節が存在して非セクション（boolean や文字列等）の場合は全 8 グループ `false`、親節が欠損なら全 8 グループ `true`。
  - コンストラクタ側でも同じ正規化を行う（threshold 非有限→0.62、spread 非有限/範囲外→0..250、groups の Map null・値 null Boolean→欠損扱い true、未知キーは捨てる）。新キーのみこの規則を適用し、既存 4 キーは現行挙動を維持。
- 保持形: `JukeboxConfig` は **`Map<String, Boolean> mobHeadbangGroups()`**（キー `quad, humanoid, arthropod, small, slime, floating, heavy, default` の全 8 キーを常に返す unmodifiable。欠損は true）を返す。`Set<MobGroup>` は持たず、`MobGroup` への変換は `MobHeadbangService` 側で行う（`JukeboxConfig` が L1 クラスへコンパイル依存しないため L1/L3 並列可）。
- 新 getter: `mobHeadbangAllowTamedPets()`, `mobHeadbangAllowNamedVillagers()`, `mobHeadbangHypeThreshold()`, `mobHeadbangPhaseSpreadMs()`, `mobHeadbangGroups()`。
- 既存 2 コンストラクタは新マスタへ §4.3 既定値を渡して委譲（旧経路生成時は「既定＝緩和 ON」になることをテストで意識）。新引数は末尾 `hologramEnabled` の後に `boolean allowTamedPets, boolean allowNamedVillagers, double hypeThreshold, int phaseSpreadMs, Map<String, Boolean> groups` の順で追加。
- リロード: `MobHeadbangService.reloadConfig(JukeboxConfig)` を追加し、`FuguJukeboxPlugin.reloadJukeboxConfig()` の `this.jukeboxConfig = ...` 後に呼ぶ（`/jb reload` 経路）。旧 config 参照が残らない。

### 3.5 `MobHeadbangService` 統合

- コンストラクタ: 既存 `(JukeboxConfig, LibraryStore)` / `(JukeboxConfig, LibraryStore, int)` 互換維持。内部の単一スレッド daemon Executor は遅延初期化（テスト生成でスレッドを漏らさない）。テスト用に `ExecutorService` と単調時計（`LongSupplier`）を注入できる追加コンストラクタを追加（注入 Executor は Service が所有し `close()` で shutdown する）。`close()` を追加し、`FuguJukeboxPlugin.onDisable()` から呼ぶ。`close()` 後は closed フラグで Executor への投入を行わずフォールバックを維持する。`reloadConfig` で差し替えた config の派生値（`EligibilityOptions`・`enabledGroups`）は毎 tick 現行 config から導出し、明示的な再構築を不要にする。
- `.viz` 非同期取得:
  - サービス内 `ConcurrentHashMap<String, VizEntry> vizMirror`（`VizEntry(VizFile viz, int[] sortedBeatTimes)`）、`ConcurrentHashMap<String, Boolean> vizInFlight`、`ConcurrentHashMap<String, Long> vizRetryAfterMs`。
  - メインスレッドは `vizMirror` のみ参照（ヒットしなければ即フォールバック＝viz なし同等）。ミスかつ inFlight でなく retry 時刻を過ぎていれば、単一スレッド Executor に `libraryStore.loadVizFile(audioHash)` を投入する。完了時、成功なら `prepareBeatTimes(viz)` を非同期スレッド上で 1 回実行して `vizMirror.put(hash, new VizEntry(viz, sortedBeatTimes))`＋retry 記録削除、失敗なら `vizRetryAfterMs.put(hash, now + 30_000)`。inFlight は完了時に必ず解除。`audioHash` が空（VANILLA_DISC）は非同期投入しない。
  - **時計ドメイン**: retry 期限・ホップ経過はいずれも注入 `LongSupplier`（単調 ms、既定 `System.nanoTime()/1_000_000L`）で統一する。`tickMainThread` の `nowMs` 引数（壁時計）はセッション位置計算専用に使い、retry/ホップ判定に混ぜない。
  - ミラー上限は **32 件**（確定。挿入順キュー等で古い順に削除。単一スレッド Executor が唯一の書き手）。`vizRetryAfterMs` は期限切れの遅延掃除または上限 **512 件** で打ち切り。曲切替でミラーは破棄しない（`audioHash` キーなので現在曲にだけ一致）。
  - 既存 10Hz 経路（`PlaybackManager` の viz 関連）の同期 `loadVizFile` は残置（非ゴール）。headbang 経路のメインスレッドはファイル I/O・CRC/パースを行わない。
- `BeatView` 算出と status キャッシュ:
  - 毎 tick（メインスレッド）、eligible セッションごとに、`vizMirror` の VizEntry があれば `MobHeadbangBeatAnalysis.fromViz(viz, sortedBeatTimes, posMs, 110, config.mobHeadbangHypeThreshold())`、無ければ `fallback(posMs)`。無状態計算（seek・曲切替・巻き戻しの持越しなし）。毎 tick の配列クローン・ソートは行わない。
  - `lastBeatBySession: Map<String, SessionBeat>`（`sessionId, audioHash, startedAtServerMs, BeatView`）をメイン tick で更新し、対象外セッション（activeSessions に無い・paused・所有者設定 OFF・ワールド無し・チャンク未ロード等）のキーは毎 tick 削除。読み書きはメインスレッド限定。`latestBeatForSession(String sessionId)` を公開（キャッシュ未投入時は null）。
  - status はコマンド側で自分の所有する非 paused の有効再生セッションを解決し（同一所有者の複数セッションは `PlaybackManager.findByOwner` の先頭一致前例に従う）、`latestBeatForSession` を参照する。null の場合は第 6 項目省略。paused・停止・設定 OFF も第 6 項目省略。VANILLA_DISC はキャッシュ済みフォールバック BeatView で表示。別人の曲情報は表示しない。読取時の陳腐化は最大 1tick（次 tick で上書き・対象外削除）として許容する。
- 20Hz 適用:
  - `activeSessions` スナップショット順を正本とし、eligible セッション集合は `LinkedHashMap` で順序保持（現行 `HashMap` を廃止）。
  - 5Hz スキャンで候補選定（既存上限・dedup・近い順・per-session 32 / global 64 / scan 256）をヒントとしてキャッシュ。`selectForTick` へは `EligibilityOptions` と `enabledGroups`（config の `mobHeadbangGroups()` から `EnumSet` 構築）を渡す。
  - 20Hz 適用直前に候補ごとに再確認: (i) `mob.isValid() && !mob.isDead()`、(ii) 対象セッションが現在 eligible（activeSessions に含まれ paused でない・所有者設定 ON・ワールド取得可・セッション中心チャンクがロード済み）、(iii) `mob.getWorld() == sessionWorld` かつセッション中心からの距離が半径以内、(iv) `isEligible(MobCandidate, options)` と `isGroupEnabled(MobCandidate, enabledGroups)` を再評価。再確認で落ちた候補はその tick 適用しない（**フィルタのみ・繰り上げ再選定なし**、次回 5Hz スキャンで補充）。同一モブは候補選定の重複排除で 1tick 最大 1 セッション、落ちても同一 tick 内で他セッションへ付け替えない。
  - 再確認のモブ候補評価は公開ヘルパー（`MobHeadbangFilter`）と小さな純関数へ切り出し、単体テスト可能にする。
- 向きの適用:
  - 基準: 各 tick の `mob.getLocation().getYaw()`（体 yaw）。`targetYawDeg = normalizeYaw(bodyYaw + pose.yawOffsetDeg())`（**改訂6によりサービス適用時は `computeTargetYaw(bodyYaw, 0.0f)`。`pose` の yaw ±18° 計算自体は保持**）。体 yaw が非有限なら yaw 適用を抑止し、現行どおり `eye.getYaw()` 方向へ pitch のみ適用する。
  - `lookAt` のターゲット: 既存計算と同型に、`eye` から `targetYawDeg` 方向へ水平距離 3.0、pitch `clampedPitch` 方向へ 3.0 の点。速度引数は `60f, 45f` 維持。前回命令値・前 tick の頭 yaw を基準に加算しない。
  - **名前付き村人・行商人の凍結（改訂4）**: 名前付き村人・行商人（`Villager`/`WanderingTrader` かつ `customName != null`）は Brain（`LookAtTargetSink`/`SetEntityLookTarget` 等）が `LookControl` を毎 tick 上書きし、`lookAt` が効かない（`LookControl.tick()` は常に `setXRot(0)` を先頭実行、`setAware(false)` は `LookAtPlayerGoal.canUse` に効かないことを Paper 26.2 サーバー jar で確認）。そのため適用時に未凍結なら `mob.setAI(false)` で凍結し、`frozenVillagers: Map<UUID, Long>`（最終適用単調 ms）に記録する。凍結中は `hasAi=false` となるため、`toCandidate(Mob, double, Set<UUID> frozenIds)` オーバーロードで凍結個体は `hasAi=true` 扱いとする（既存 static `toCandidate(mob, distSq)` は互換維持）。その tick に一度も適用されなかった凍結個体は `setAI(true)` で解放して記録削除（停止・paused・範囲外・チャンク未ロード・所有者 OFF・グループ OFF も同経路）。`close()` と `reloadConfig`（`allowNamedVillagers=false` へ変更時）で全凍結を解放する。エンティティが無効/未ロードなら記録のみ削除。凍結は名前付き村人・行商人限定で、無名村人・他モブの AI は変更しない。**凍結個体への頭部適用（改訂5）**: NoAI 中は `LivingEntity.aiStep()` が `serverAiStep()` を呼ばず `LookControl.tick()` が動かないため `lookAt` は適用されない（パトロール F2 指摘）。凍結個体には `lookAt` ではなく **`mob.setRotation(bodyYaw, clampedPitch)` を直接適用**する（LookControl が走らないため上書きされず値が保持される）。`yaw` には現在の体 yaw `mob.getLocation().getYaw()` をそのまま渡して体の向きを変えず、左右 `yawOffsetDeg` は凍結個体では適用しない（pitch のみ）。凍結個体以外は従来どおり `lookAt`。**例外安全性（改訂5）**: 解放は個体ごとに try/catch（失敗時は記録を残して次個体へ）、`freeze` の `setAI(false)` 失敗時は登録しない、適用ループは try/finally で末尾解放を保証、`close()` は closed 処理・全解放を try/finally で行い Executor 停止へ必ず到達する。管理下個体は `hasAI()` が true に戻っていれば `setAI(false)` を再適用する。**残留リスク**: 凍結中のチャンクアンロード/クラッシュ時は記録のみ削除となり NoAI が NBT に残るリスクがある（検証スロット・本番で発生し得る暫定許容。PDC マーカー＋ロード時復帰は次スライス候補として記録する）。**既知の仕様影響（改訂5）**: 凍結中は移動停止だけでなく Brain 全体（パニック・戦闘・繁殖・作業等）が止まり無防備になる。行商人は NoAI 中もデスポーンタイマー（`maybeDespawn`）が進み得る。凍結中にプレイヤーが明示的に NoAI を付けた場合は解放処理が `setAI(true)` で上書きする（凍結前からの管理外 NoAI は保護済み）。いずれも名前付き村人・行商人限定の一時凍結の許容範囲として記録し、取引 UI が開けること・解放後 AI が復帰することは実機で確認する。
  - 頭以外の制御・AI・パス探索を変更しない（上記の名前付き村人・行商人の一時凍結を除く）。事前の有効化ゲートは置かず、実機 CUT04 で体 yaw の正味ドリフトを観測する。基準超過時は yaw 振幅 0 へ差し戻して再検証し、本番配備は別承認とする。**【改訂6: フォールバック発動済み】** attempt4 で `pig_b` ON_CALM 体 yaw ドリフト 10.78°>5° を観測したため、通常個体の適用 yaw 振幅を **0** へ差し戻した（`lookAt` ターゲット yaw = 現在の体 yaw、`computeTargetYaw(bodyYaw, 0.0f)`。pitch と非有限時フォールバックは不変。凍結個体は従来どおり pitch のみ）。`MobHeadbangChoreography.pose` の yaw ±18° 計算・単体テストは保持し、本番での yaw 揺らぎ適用は別承認とする。
- 小ホップ:
  - `shouldHop(group, beat, elapsedSinceLastHopMs) && canSafeMicroHop(onGround, headroomPassable, vel.y)`。速度 0.18・`fallDistance` 非変更・AI フラグ非変更。
  - 単調時計: `System.nanoTime() / 1_000_000L`（ms、long。テストは注入 `LongSupplier`）。`lastHopMsByMob: Map<UUID, Long>` は単調 ms に統一し、周期クリア・10 秒超過除去も同単位。上限は **4096 エントリ**（確定。超過時は古い順に除去）と空セッション時の周期クリアを設ける。**エントリが無いモブは「初回＝経過∞＝判定可能」**とし、ホップ時に単調 ms を記録する（既定 0 との差分で初回を抑止しない）。
  - 制御元セッションが変わっても同一モブの直前時刻を引継ぎ、現在 tick が共有 onBeat でなければホップしない（**catch-up なし**）。壁時計後退時も差分負→抑制側に倒れる単調時計で安全。
- 設定リロード: `reloadConfig(JukeboxConfig)` で参照を差し替え（volatile）。`FuguJukeboxPlugin.reloadJukeboxConfig()` から呼ぶ。
- 既存 9 テストファイル 16 箇所の `new MobHeadbangService(cfg, store)` 直接生成はコンストラクタ互換維持で回帰しない。生成照合・基準保持・再確認フィルタは純関数／小クラスへ切り出してテスト可能にする。

### 3.6 `JukeboxCommand` 拡充

- `handleHeadbang`: 第 2 引数が `"status".equalsIgnoreCase(args[1])` のとき §3.7 の表示（読み取り専用・`updateSettings`/`sendSettingsSync` を呼ばない）。`on|off|true|false` は `equalsIgnoreCase` で既存どおり。引数なしはトグル。第 2 引数のみ判定（余分な第 3 引数は無視、現行踏襲）。未知の第 2 引数は設定を変更せず使い方（`on|off|status`）を表示（現行は OFF 扱いになるため安全側修正）。`latestBeatForSession` が null の場合は第 6 項目を省略し、VANILLA_DISC の表示はキャッシュ済みフォールバック BeatView を前提とする。
- `formatHeadbangStatus(...)` 相当の文字列組み立てを純関数へ切り出し単体テスト可能にする（推奨）。引数は `BeatView` オブジェクトでなくプリミティブ（例: `String ownerName, boolean enabled, config値, boolean playing, String trackTitle, float bpm, boolean hype`）で受ける。
- タブ補完 `headbang|hb` を `on`, `off`, `status` に更新。`PLAYER_SUBS` は変更しない（`hb` は既存タブ補完分岐 `case "headbang", "hb"` で処理済み。`headbang` は既存一覧にあり）。`sendHelp` の該当行を `/jb headbang [on|off|status]` に更新。

### 3.7 `/jb headbang status` 表示内容（日本語・既存 `msg` スタイル）

1. `モブヘドバン: ON|OFF`（自分の `PlayerJukeboxSettings.mobHeadbangEnabled()`）
2. 対象半径・per-session 上限・global 上限
3. テイム済みペット参加: 許可/不可、名前付き村人・行商人参加: 許可/不可（座り・保護 PDC/タグ付き商人 NPC などは許可設定でも除外する旨を明記）
4. グループ別 ON/OFF 一覧（四足/人型/節足/小型/スライム/浮遊/重量級/その他）
5. 盛り上がり判定閾値・位相ずれ幅（ms）
6. 自分が所有する非 paused の有効再生セッションがあれば `再生中: <曲名> / BPM <n> / 盛り上がり: ON|OFF`。**paused・停止・設定 OFF 時は省略**。VANILLA_DISC はフォールバック BeatView で表示（再生中セッションとしては表示可）。

### 3.8 検証シナリオ・証跡

#### 単体テスト（`fugu-jukebox`、`--rerun-tasks --no-daemon`）
- 新規 `MobHeadbangChoreographyTest`: 分類（8 グループ・未知・null・空白・重複 BEE/RABBIT・大文字小文字）、`hash01` の固定 UUID 期待値と衝突しない UUID ペアでの差、グループ別 pitch/yaw/ホップ閾値/CD、hype 増幅、calm 減衰（viz あり overall<0.35）、位相ずれの決定論性と 0..spread 方向、pitch ±40 clamp、yaw 最終 ±18° clamp、unwrapped 位相（freqMul≠1 の 2 周期目サンプル）、無効入力（null・非有限 bass/overall・pos<0 は 0 姿勢、非有限/<=0 bpm は 120 扱い、非有限 spread は 0、spread 負/>250 は clamp、`hash01(null)=0.0`・`hopIntervalMs`/`shouldHop` の null 契約）で NaN 非伝播、フォールバック時の挙動、`shouldHop` の各グループ閾値直下/直上・HEAVY hype 367/368ms 境界、hype 遷移 tick の跳躍は連続性テスト対象外。
- 新規 `MobHeadbangBeatAnalysisTest`: `VizFile` からの onBeat/bass/overall/hype 算出（ちょうど 0.62 の `>=`、サンプル不足＝被覆<1秒、未来フレーム非混入、旧曲フレーム非混入、巻き戻し相当の再計算、step=50/10/100 の均等抽出、pos=0、末尾超え、`frameCount=0`/viz null/pos<0 で fallback）、fallback の厳密値、`isBeatNear(二分探索)`、bpm 40.0/240.0 境界。
- `MobHeadbangFilterTest` 追加: `EligibilityOptions` でテイム済み許可/拒否・名前付き村人許可/拒否・座り/乗車/リード除外維持・`allow=true` 時も boss/無敵/AIなし/silent/睡眠/乗客/種別除外/PDC/タグの各軸が除外される parameterized 網羅・PDC/タグ付き村人は許可でも除外・`WanderingTrader` 名前付きクリーン条件での許可（`toCandidate` 経由）・グループ別除外・`options=null`→DEFAULT・`enabledGroups=null`→全有効・空集合→全除外・緩和候補も scan 256/cap にカウント・既存単一引数 API の厳格既定で既存アサーション不変（canonical 18 引数コンストラクタ使用の注意）。
- 新規 config テスト: 新キー読み込み・clamp・欠損時既定値・型不正ケース（allow 系→false、groups→false、threshold 文字列/NaN→0.62、spread 小数/文字列/`120.0` の Double→90、groups 親節非セクション→全 8 グループ false）・旧コンストラクタ委譲値が §4.3 既定値であること。
- コマンドテスト: `formatHeadbangStatus` の status 6 項目（文言は「名前付き村人・行商人」に統一）・タブ補完 on/off/status・未知引数で `updateSettings`/`sendSettingsSync` を呼ばない明示アサーション・`status` で両者を呼ばない明示アサーション・on/off/引数なしトグル回帰・paused 時第 6 項目省略。
- サービス統合テスト（純関数／小クラス化した部分を中心）: `BeatView` キャッシュの対象外削除・`reloadConfig` 反映・非同期取得の inFlight/retry・既存コンストラクタ互換。改訂4・5: `toCandidate` frozen オーバーロード（凍結含有で `hasAi=true`・非含有は元の値・他除外フィールド保持）、`isFreezeEligible`、`computeFrozenRelease`、`freezeVillager`（allow=false・プレイヤー NoAI 保護・setAI 失敗時未登録）、管理下個体の `hasAI()` 再適用、未適用 tick 解放（空・null・paused early return 含む）、`close()` 全解放、`reloadConfig` の true 維持/false 解放、20Hz 適用部を Bukkit 静的呼び出しから切り離した package-private ヘルパー経由の凍結→`setRotation` 適用→非適用解放（Proxy フェイク）、凍結個体の `setRotation`・通常個体の `lookAt` 分岐、解放時の個体別 try/catch（setAI 例外で記録保持・次個体へ継続）、lookup 例外・無効個体の記録削除、凍結後の無敵化/除外フィールド保持。
- 既存 `fugu-jukebox` テスト全 PASS。

#### 実クライアント（`real-client-test.ps1 -Scenario jukebox-v2`、CUT04 強化）
- **事前解析**: TRACK1 の `.viz` を Node（seed 側）で事前解析し、hype 区間（直近2秒平均 >= 0.62）と calm 区間（overall < 0.35）の開始 ms を決め、区間 ms を定数または環境変数でシナリオへ渡す。hype/calm の判定は連続 2 秒以上成立した安定区間の中央を採用する。TRACK1 に該当区間が無ければ `distribution/scripts/jukebox-v2-seed.mjs` に CUT04 専用トラック（別 trackId）を追加して検証区間を入れる（既存 5 シナリオ `jukebox-v2`/`jukebox-menu`/`jukebox-hud-customizer`/`jukebox-sub-import`/`jukebox-discover` の `.viz` を変えないことを優先。やむを得ず共有シードを変える場合は 5 シナリオすべての回帰を確認する）。
- **`hash01` の複製**: clientBot から `fugu-jukebox` のクラスを参照できない（`BOT_HITS=0`）ため、`JukeboxV2BotScenario` に `hash01` の厳密式を複製し、固定 UUID の期待値で単体照合する。ブタ 2 体は `|Δseed| >= 0.5`（案）の UUID を選定して召喚する（必要なら再召喚）。
- **アリーナ**: 屋根付きの隔離セル（種別ごと、攻撃が届かない配置）、`time set midnight`＋`doDaylightCycle false`（終了時に元の時刻・設定へ復元）、`PersistenceRequired:1b`。`Invulnerable`/`NoAI` は除外条件になってしまうため使わない。ブタ 2 体は押し合いを避けるため **1 体 1 セル（同一半径内）または 2 ブロック以上離した配置**にする。
- **召喚個体**: ブタ 2 体（QUAD・`|Δseed| >= 0.5` の群れの波検証）、ゾンビ（HUMANOID）、クモ（ARTHROPOD）、立ちテイム済みオオカミ（Owner 付き・Sitting:0b、緩和対象。改訂6: Owner はオンラインのホスト BOT `fugubot2` の offline UUID とし、ホスト観測位置を狼から 9.49 blocks の `(10010.5,150,10007.5)` に置いてバニラの自動座り・追従・見上げを回避）、名前付き通常村人 2 体（カスタム名あり、緩和対象。改訂7: 位相の波検証用に固定 UUID `(0,0,0,257)`/`(0,0,0,213)` の `villager`/`villager_b` を配置）、座ったテイム済み猫（Sitting:1b、除外維持）、保護タグ付き個体（`Tags:["trader"]`、無敵・座り・NoAI を付けず「タグだけが除外理由」にする。PDC 除外は単体テストで担保し、実機追加可能なら `data merge` で行う（任意））。
- **ON/OFF 対照**: 同一再生区間で ON→OFF→ON を繰り返し、各区間を **60 tick（3 秒）に確定**して観測。区間開始/終了の epoch ms を report JSON に記録。per-tick で各個体の `xRot`、`yHeadRot`、`yBodyRot`、`Pos` を同時記録し CSV/JSON として証跡へ保存。Health は区間開始前の値を基準にし、終了後の許容差 ±0.1（案）以内を不変とする。
- **合否基準（案・数値。12/19 確定の演出数値とは別枠の再確認対象。改訂6 で一部改訂）**: 振幅は「区間内の局所ピーク−直前の谷の差の中央値」、ピーク検出は補間なしの 20Hz サンプルとする。ON 時の pitch 振幅中央値 >= 4°（固定個体）／歩行個体は OFF 相対で ON > OFF、OFF 時の振幅中央値 <= 1°（固定個体）、**改訂7**: 位相の波は固定 UUID の凍結名前付き村人 2 体（`villager`/`villager_b`）の pitch 系列で、解析期待値（`|Δseed| × spread`、hype 時は上限 31.5ms）を併記し相互相関でずれの存在を判定する（単純なピーク時刻差のみで判定しない。ブタ 2 体はバニラ RandomLookAroundGoal の pitch 抑止区間があるため相関は診断値として記録のみ）、`Pos` の水平移動なし（村人・狼の AI 歩行は隔離セル内の移動を許容し相対比較）、停止後 40 tick 以内に **pitch** が安静時ベースライン ±10° 以内へ復帰、対象外個体（座り猫・タグ付き個体）は ON 区間でも振幅 < 4°。**改訂6**: yaw 振幅/分散 `ON>OFF` と体 yaw 正味ドリフト <= 5° は、yaw 振幅 0 フォールバック適用中は不成立のため合否から外し CSV/JSON へ生値記録のみ（OFF 区間でもバニラ `RandomLookAroundGoal`／徘徊が yaw・体 yaw を回すため。attempt4 実測: OFF_CALM pig_a 頭 63.3°/spider OFF_HYPE head 165.9°・body drift 224.5°）。settle は pitch のみで判定。`cut04-pertick.json` に `yawOffsetApplied: false` を記録。yaw 振幅 0 の恒久検証はプラグイン単体テスト（通常個体 `lookAt` yaw = 体 yaw・凍結個体 pitch のみ）で担保する。45 tick フォールスルーで PASS にする現行ロジックを廃止する。
- **撮影**: 既存 `04-mob-headbang-world.png` 相当のスクリーンショットを保存。`EXPECTED_SHOTS`（現行 14）と `HARD_TIMEOUT_MS`（現行 210,000ms）の更新を `JukeboxV2BotScenario.java` 内で行う。`HARD_TIMEOUT_MS` を 300 秒超へ上げる場合は `real-client-test.ps1` は変更対象外のため検証実行時に `-TimeoutSec` を明示する。`FrameCaptureRecorder.java` は変更しない。
- **連続フレーム**: `FUGU_BOT_FRAMES_DIR` / `FUGU_BOT_FRAMES_FPS=20` で `FrameCaptureRecorder` 録画（PNG 連番＋`timing.tsv`）→ report の区間 epoch ms と `timing.tsv` を突合して ON/OFF 区間のフレームを切り出す → `ffmpeg -c:v libwebp_anim -loop 0 -q:v 78`（960 幅、B-245c 手順）で Animated WebP 生成。証跡は `docs/audits/2026-12-19-B-260-evidence-shots/`。
- **実効設定・証跡**: `/jb headbang status` 出力と関連 config キー実値（秘密は除外）を証跡ディレクトリへ保存。2 回連続 PASS、`fuguErrors=0`、`companionGateVerified=true`。
- **検証環境隔離（改訂8）**: 実行前に検証スロットの `plugins/FuguMobBridge/config.yml` をバックアップし `enabled: false` へ一時変更、終了後に SHA-256 一致で復元する（crazy 化・pack-spawn の停止。本番・コードは非変更）。ハーネスは CUT04 中のみ `gamerule doMobSpawning false` とし元値を `restoreCut04World` で復元、`tickCut04BuildCells` 先頭で `kill @e[tag=fugu_crazy_mob]` と敵対モブ種別（zombie/husk/drowned/zombie_villager/skeleton/stray/bogged/creeper/spider/cave_spider/witch/pillager/vindicator/evoker/ravager/phantom/slime/magma_cube/enderman/zombified_piglin/blaze/ghast）を掃除する。レポートに `originalMobSpawning` / `mobSpawningDisabledDuringCut04` を記録。

#### 2-Bot ライブ（`b165-jukebox-sync.mjs` Step 7 拡張、予約キュー経由）
- 現行 Step 7 の合否 `maxPigFall > 0.01` を「最大 fall_distance <= 0.25（ホップ頂点相当）」「Y 変位上限（<= 0.25）」「Health 不変」に変更（**数値は案・再確認対象。12/19 確定の演出数値とは別枠**）。通常ゲーム全般の落下値を 0 と断言しない。プラグインが fallDistance を書き換えない根拠はコード/単体＋実測上限の組み合わせで記録。
- 観測項目: 既定 ON のブタの pitch 振れ、fall_distance 上限、Health 不変、無敵村人の除外継続、`/jb headbang status` 出力、`/jb headbang off` で pitch 振れ停止＋`/jb headbang on` で再開、未知引数で設定不変、ON/OFF の対照。
- テイム済みペット・名前付き村人の対象化と座りペット除外: 現行 harness で召喚・Rotation 観測が可能な範囲で実施（`Owner` 付き狼・カスタム名村人等）。難しい場合は Step 7 ではコマンド/status 検証までとし、ペット・名前付き村人の実機動作は CUT04 で担保する旨を検証記録に明記。
- **改訂4・5**: 名前付き村人・行商人は凍結（`setAI(false)`）された状態で `setRotation(bodyYaw, clampedPitch)` により pitch が振れることを確認する。RCON `data get entity @e[tag=...,limit=1] NoAI` で ON 中は `1b`（凍結）、OFF 後は `0b`（解放）、再 ON で `1b` を確認し、無名村人（召喚時 NoAI:1b のまま）・ブタ（`0b`）の NoAI が不変であることも記録する。範囲外移動での解放→復帰は可能なら Step 7 で確認し、停止・`reloadConfig(allowNamedVillagers=false)`・`close()` 解放は単体テストで担保する。
- 重複セッション・冷キャッシュ/欠損・通常取引とペット行動の完全な対照は、harness でのセットアップ難度を考慮し「可能な範囲で実施し、実施できない項目は単体テスト・CUT04 で担保した旨を検証記録に明記」とする（取引 GUI 実操作は必須にしない）。
- 2 回連続 PASS、`fuguOrViaErrorCount=0`、残留エンティティ 0、SHA-256 復元一致。

#### パトロール・証跡・完了
- 独立パトロール 4 体（`ember-patrol`×3＋`opencode-go/subq-savant-1.4-free#max`×1、並列・Read-Only）を「①純ロジック ②フィルタ/config/コマンド ③サービス統合/性能/既存回帰 ④検証/証跡/境界」で分割。全員 `P0=0/P1=0`。記録様式は §6。
- `fugu-companion-fabric`: `compileClientBotJava`＋`test` PASS。`BOT_HITS=0` は FuguCompanion JAR のエントリ一覧を `jar tf <FuguCompanion JAR> | Select-String 'clientBot'` 等で検査して 0 件を確認し、実行コマンドと結果を `docs/audits/` に保存する。
- 作業量計測: 検証スロットで Paper 標準の `/mspt`（または `/tps`）を定期取得し、セッション数・近傍モブ数と合わせて証跡に記録する（数値閾値の確定は必要なら別途）。プラグイン内部計測が必須の場合のみゲート付き一時計測を検証ブランチで行い、コミット前に除去する。

---

## 4. 確定した数値とレーン分割（着工承認とは別）

### 4.1 編成・規律
- 指揮官（本セッション）は実装せず、計画・割当・受入・最終統合判断を担当。
- 実装: `ember-max`（`meta/muse-ember-1.1#max`）へファイル非重複のレーン単位で並列委譲。自己検証禁止。
- 独立パトロール: `ember-patrol` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1 の異種混成 4 体を観点分割で並列実行（Read-Only・新規セッション）。
- 作業は `fugu-coord.ps1` でレーン登録した専用 worktree で行い、検証は予約キュー経由（`slot-2`/`slot-3` 優先）。本番・`STATUS.md`/`NEXT-CONTEXT.md` 非接触。

### 4.2 グループ別パラメータ（12/19本人確定）

| グループ | pitch 振幅倍率 | 周波数倍率 | yaw 最大角(度) | ホップ CD 倍率 | ホップ energy 閾値 |
|---|---|---|---|---|---|
| QUAD（四足） | 1.00 | 1.00 | 10 | 1.00 | 0.35 |
| HUMANOID（人型） | 1.15 | 1.00 | 14 | 1.00 | 0.35 |
| ARTHROPOD（節足） | 0.90 | 1.00 | 18 | 1.10 | 0.35 |
| SMALL（小型） | 1.10 | 1.15 | 12 | 0.80 | 0.30 |
| SLIME（スライム） | 0.85 | 1.00 | 6 | 0.70 | 0.30 |
| FLOATING（浮遊） | 0.80 | 1.00 | 8 | 1.20 | 0.40 |
| HEAVY（重量級） | 0.75 | 0.85 | 5 | 1.50 | 0.50 |
| DEFAULT | 1.00 | 1.00 | 10 | 1.00 | 0.35 |

- ホップ閾値は**生の `bassEnergy01`** と比較（pitch 用の `pitchEnergy = max(0.55, bass)` とは別）。
- hype 補正：pitch 振幅×1.20、yaw×1.25 の後に最終上限 ±18°、CD 式に ×0.70（最終間隔 350ms 以上）、位相 spread×0.35。
- calm 補正（viz あり・`overallEnergy01 < 0.35`）: pitch 振幅 ×0.80、yaw ×0.70。
- 最終 pitch は ±40° clamp。ホップ速度は既存 `0.18` 固定。

### 4.3 config 新規キー（12/19本人確定）と読み込み規則

| キー | 既定値 | clamp | 型不正（存在して非 boolean/非数値）時 |
|---|---|---|---|
| `playback.mob-headbang-allow-tamed-pets` | `true` | boolean | `false`（緩和しない） |
| `playback.mob-headbang-allow-named-villagers` | `true` | boolean | `false`（緩和しない） |
| `playback.mob-headbang-hype-threshold` | `0.62` | 0.0〜1.0 | `0.62`（NaN/Inf 含む） |
| `playback.mob-headbang-phase-spread-ms` | `90` | 0〜250 | `90`（int 不正時） |
| `playback.mob-headbang-groups.quad` | `true` | boolean | `false` |
| `playback.mob-headbang-groups.humanoid` | `true` | boolean | `false` |
| `playback.mob-headbang-groups.arthropod` | `true` | boolean | `false` |
| `playback.mob-headbang-groups.small` | `true` | boolean | `false` |
| `playback.mob-headbang-groups.slime` | `true` | boolean | `false` |
| `playback.mob-headbang-groups.floating` | `true` | boolean | `false` |
| `playback.mob-headbang-groups.heavy` | `true` | boolean | `false` |
| `playback.mob-headbang-groups.default` | `true` | boolean | `false` |

- 欠損キー（`contains` false）は既定値。範囲外の有限数値は clamp。検出は `contains`＋`isBoolean`／`Number` 判定。

### 4.4 レーン分割（ファイル非重複・並列実装）

| レーン | 主担当ファイル（非重複） | 内容 | 依存 |
|---|---|---|---|
| **L1 純ロジック** | 新規 `fugu-jukebox/.../service/MobHeadbangChoreography.java`、新規 `MobHeadbangBeatAnalysis.java`、`MobHeadbangFilter.java`、新規/更新テスト（`MobHeadbangChoreographyTest.java`, `MobHeadbangBeatAnalysisTest.java`, `MobHeadbangFilterTest.java`） | 分類・パラメータ表・pose 計算・位相・hype 解析・`EligibilityOptions`・グループ除外・公開ヘルパー | なし |
| **L2 サービス統合** | `fugu-jukebox/.../service/MobHeadbangService.java`、`FuguJukeboxPlugin.java`（`onDisable` の `close()` 呼出・`reloadJukeboxConfig` の `reloadConfig` 呼出のみ）、関連テスト | 非同期 viz 取得・ミラー/retry・BeatView 無状態計算・status キャッシュ・20Hz 再確認・体 yaw 基準・ホップ単調時計/引継ぎ・`reloadConfig`・`close` | L1・L3 の §4.5 API 確定後 |
| **L3 設定・コマンド** | `config/JukeboxConfig.java`、`resources/config.yml`、`cmd/JukeboxCommand.java`、関連テスト（新規 config テスト・コマンド status/補完テスト） | 新 config 読み込み規則/clamp/保持形/getter、`/jb headbang status`、タブ補完、ヘルプ、未知引数安全化、純関数 status 組み立て | なし（§4.5 の API 固定に従う） |
| **L4 検証シナリオ** | `fugu-companion-fabric/src/clientBot/.../JukeboxV2BotScenario.java`、`distribution/live-test/scenarios/b165-jukebox-sync.mjs`、必要時のみ `distribution/scripts/jukebox-v2-seed.mjs` | CUT04 複数種・ON/OFF 対照・区間マーカー・連続フレーム対応、Step 7 拡張 | 仕様確定後（実機実行は L1〜L3 完了後） |

- 実行順: **L1 と L3 を並列** → **L2** → **L4** → 単体テスト → 独立パトロール → 実機検証。
- `FrameCaptureRecorder.java`・`PlaybackManager.java`・`LibraryStore.java` は変更しない（コンストラクタ互換・既存経路残置のため）。追加変更が必要になったら指揮官へ差し戻す。
- 実装完了ごとに指揮官が集約し、独立パトロール 4 体を並列実行（①純ロジック ②フィルタ/config/コマンド ③サービス統合/性能/既存回帰 ④検証/証跡/境界）。指摘修正後は全単体再実行＋再パトロールで `P0=0/P1=0` を確認。

### 4.5 レーン間 API 固定（着工前に指揮官が固定する契約）

- `MobHeadbangChoreography`: `enum MobGroup`、`static MobGroup classify(String)`、`static double hash01(UUID)`、`record Pose(float pitchDeg, float yawOffsetDeg)`、`static Pose pose(MobGroup, BeatView, long posMs, UUID mobUuid, double spreadMs)`、`static double hopIntervalMs(MobGroup, BeatView)`、`static boolean shouldHop(MobGroup, BeatView, long elapsedSinceLastHopMs)`。
- `MobHeadbangBeatAnalysis`: 定数（`BEAT_WINDOW_MS=110`, `HYPE_WINDOW_MS=2000`, `MAX_HYPE_SAMPLES=40`, `MIN_HYPE_COVERAGE_MS=1000`, `DEFAULT_HYPE_THRESHOLD=0.62`）、`record BeatView(boolean vizPresent, boolean onBeat, float bassEnergy01, float overallEnergy01, boolean hype, long posMs, float bpm, int[] beatTimesMs)`、`static int[] prepareBeatTimes(VizFile)`、`static BeatView fromViz(VizFile, int[] sortedBeatTimes, long posMs, int windowMs, double hypeThreshold)`（主 API。簡易版 `fromViz(VizFile, long, int, double)` は `prepareBeatTimes` を呼ぶテスト用）、`static BeatView fallback(long posMs)`、`static boolean isBeatNear(int[] sortedBeats, long posMs, int windowMs)`。
- `MobHeadbangFilter`: `record EligibilityOptions(boolean allowTamedPets, boolean allowNamedVillagers)`＋`DEFAULT`、`static boolean isEligible(MobCandidate, EligibilityOptions)`、`static boolean isGroupEnabled(MobCandidate, Set<MobGroup>)`、`static Map<String, List<UUID>> selectForTick(List<SessionCandidates>, int, int, int, EligibilityOptions, Set<MobGroup>)`（既存シグネチャは委譲で維持）。
- `JukeboxConfig`: getter `mobHeadbangAllowTamedPets()`, `mobHeadbangAllowNamedVillagers()`, `mobHeadbangHypeThreshold()`, `mobHeadbangPhaseSpreadMs()`, `mobHeadbangGroups()`（`Map<String, Boolean>`、8 キー固定）。
- `MobHeadbangService`: 既存 2/3 引数コンストラクタ、`reloadConfig(JukeboxConfig)`、`close()`、status 用 `latestBeatForSession(String sessionId)`（返却は `BeatView` または null、メインスレッド読み取り限定）。テスト用に `ExecutorService` / `LongSupplier` 注入コンストラクタを追加（注入 Executor は Service が所有）。改訂4: `toCandidate(Mob, double, Set<UUID> frozenIds)` オーバーロード（凍結個体は `hasAi=true` 扱い、既存 static `toCandidate(mob, distSq)` 互換維持）、`frozenVillagers` 凍結管理（`close()`・`reloadConfig`・非適用 tick で `setAI(true)` 解放）。改訂5: 凍結個体は `setRotation(bodyYaw, clampedPitch)`（pitch のみ・yawOffset なし）、通常個体は `lookAt`。

---

## 5. 完了条件

- [x] §3 の全要件（分類・曲反応・位相・緩和・config・コマンド・service 統合・非同期 viz・yaw 基準・20Hz 再確認）を実装し、受入テストを追加。（改訂6 で適用 yaw 振幅 0 フォールバック発動、choreography の ±18° 計算・テストは保持）
- [x] 既存の安全除外（ボス・無敵・AI なし・リード・乗車・睡眠・座り・PDC/タグ除外）と上限（24m・32/64・256・0.18・±40°）が不変であることをテストで確認。既存単一引数 API の厳格既定が不変。
- [x] パトロール指摘（P1 全件・P2 の計画反映分）が改訂版計画書に反映され、再パトロール 4 体全員 `P0=0/P1=0`（初期シリーズ＋修正シリーズ F2〜F5AF で P0/P1=0 を逐次確認。記録は `docs/audits/2026-12-19-B-260-*patrol*.md`、最終 3 観点は `2026-12-19-B-260-final-patrol-*.md`）。
- [x] `:fugu-jukebox:test --rerun-tasks --no-daemon` 全 PASS（ログ `docs/audits/2026-12-19-B-260-gradle-test-final.log`、184 テスト failures=0/errors=0）。
- [x] `:fugu-companion-fabric:compileClientBotJava` と `:fugu-companion-fabric:test` PASS（408 テスト failures=0）、FuguCompanion JAR の `BOT_HITS=0`（`FuguCompanion-0.1.6-S9.jar` 639 エントリ、clientBot 0 件）。計 592 テスト。
- [x] 2-Bot ライブ `b165-jukebox-sync`（Step 7 拡張）予約キュー経由 **2 回連続 PASS**（runC/runD: `pass=true` 11/11、`fuguOrViaErrorCount=0`、Step7 `pigA=[-1.2..33.7]/[0.0..33.7] fallMax=0 yDisp=0.000 health=10->10 offDown=0`、NoAI ライフサイクル・狼/村人/猫ゲート PASS、残留 0、SHA-256 復元一致）。詳細 `docs/audits/2026-12-19-B-260-live-b165-rev6-runC-runD-pass.md`。
- [x] 実クライアント `jukebox-v2`（CUT04 強化）**2 回連続 PASS**（attempt13/attempt14: `reportPass=True` 15/15 steps、`fuguErrors=0`、`tabRosterCountObserved=2`、`hostDetected/sync3d/sync2d/vanillaDisc/fallbackGui=true`、CUT04 全ゲート PASS）。14 スクリーンショット・per-tick CSV/JSON・Animated WebP 4 本・`/jb headbang status`・実効 config 値・日時/手順/対象コミット/曲・個体条件を `docs/audits/2026-12-19-B-260-evidence-shots/` と `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt13-14-pass.md` に対応づけ済み。
- [x] 独立パトロール 4 体（`ember-patrol`×3＋`subq-savant-1.4-free#max`×1）全員 `P0=0/P1=0`（初期シリーズ）。修正・改訂ごとの追加パトロールも全件 PASS。`docs/audits/2026-12-19-B-260-final-verification-summary.md` 参照。
- [x] 多数セッション時の tick 処理時間の計測条件と結果を証跡に記録（b165 runA〜runD: 2 BOT・1 セッション・モブ 5 体で 5s avg 中央値 2.5〜3.5ms/TPS 20.0、jukebox-v2 attempt15: 2 セッション・CUT04 9 モブ・2 BOT で 5s avg 中央値 5.0ms/p95 8.6ms/TPS 20.0。`docs/audits/2026-12-19-B-260-live-mspt-summary.md`、TSV 一式。同時再生 >2 セッションの高負荷試験は別途未実施と明記）。
- [x] 同じ承認済みコミット・実効設定・曲/個体条件の証跡を紐付け、責任者が独立レビュー後に別途 CLOSED を判断。監査は実行・着工の証拠ではない。（最終検証サマリ `docs/audits/2026-12-19-B-260-final-verification-summary.md` に集約）
- [x] 本番・禁止パス・他モジュールは非接触。作業ブランチでは計画書と `docs/audits/` のみ更新（`git diff 8c95c460..HEAD` の非ドキュメント変更は承認済み対象モジュールのみ）。

---

## 6. 実装依頼の雛形（着工承認までは使用不可）と記録様式

数値は 12/19 本人確定済み。対象版/SHA への明示着工承認までは実装しない。検証・証拠採取の実行は 2026-12-19 ユーザー承認済みであり、非本番の予約枠を獲得後に実行する。

### 6.1 実装依頼の記入欄（指揮官が着工時に埋める）
- 承認版計画書 SHA-256: `<記入>`
- 承認日時・承認者: `<記入>`
- 基準 main / 監査提出 HEAD: `<記入>`
- worktree / branch / レーン登録: `<記入>`
- 担当レーン（L1〜L4）と担当ファイル: `<記入>`
- 証跡保存先: `docs/audits/2026-12-19-B-260-evidence-shots/`
- 検証予約（予約キュー・スロット）: `<記入>`
- 停止条件（禁止パス接触・コンフリクト・仕様変更が必要になった場合は停止して指揮官へ差し戻し）: 共通
- 対象 config 実効値の記録方法: `/jb headbang status` 出力＋関連キー値を証跡へ保存

### 6.2 依頼文（雛形）
> 承認済み計画版（SHA 上記）を使い、§4.4 の担当ファイルと承認済み証跡だけを対象にする。§4.2–4.3 の数値および安全上限は変更せず、必要な変更は別承認。実装と検証を別に管理し、自己検証で受入済みとしない。本番・禁止パスに触れない。実装後は変更ファイル・テスト結果・残課題を日本語で報告し、独立パトロールへ引き継ぐ。

### 6.3 パトロール記録の必須フィールド
- 実施日 / 担当モデル・エージェント / セッションID / 観点・対象範囲（文書・コードのパスと節）/ 判定（`VERDICT: PASS|FAIL`）/ 重大度別指摘表（P0/P1/P2/P3: 場所・内容・修正案）/ 確認した整合点 / 確認範囲・未確認点。
- 記録ファイル: `docs/audits/2026-12-19-B-260-patrol-<観点>.md`（実装後パトロールは別名）。
