# B-271: じならし P0 原本保全 Wave 1（bags / cooking / raid / player-ux）

- **状態**: `CLOSED PASS`（2026-12-20 ユーザー最終承認により `main` 統合 `fb912ecd`・クローズ。Dot受付27 `c81407d3…` 返却 `drafts-final2` 版はコミット `8c215d78` / `fb912ecd` にバイト一致保全。統合後全8モジュール `c814-merged-1` 2,972 tests PASS / skip 16 未検証扱い、永続 S0 preflight PASS、隔離 `slot-3` 代表ライブ `b149-raid-reborn` 2回連続 PASS＋SHA-256 復元、独立パトロール4体 PASS `P0=0/P1=0`。本番配備・既設正本のジャーナル移行運用・新規購入再開等は別承認）
- **監査履歴**: 初版受付 `4dc6f97cf1e9935878b8b74304bcd3cbd21e48c9ccd6b9fa7609682199315cb8` と呼出元拡張版 `2de0cc6284c48cb562e76f2a3344cf035e7a4869f72ee07599e400d7b8097b45` は文書修正・独立再読済み。11:04 JSTの「5件すべての呼出元まで対象にする」は隔離worktreeの設計範囲のみ。追補2は今回提出された設計候補であり、提出文書中の実装方針の申告は新規ファイル、データ形式、着工、統合、検証枠、本番の承認に使わない。
- **作成日**: 2026-12-19
- **関連監査**: `docs/audits/2026-12-19-jinarashi-recheck/`（じならし P0 8件再検証、基準 main `c3898bb5`）
- **設計メモ**: [2026-12-19-B-271-p0-data-preservation-design.md](../audits/2026-12-19-B-271-p0-data-preservation-design.md)
- **今回の固定worktree HEAD**: `eafb3052` / 作業ブランチ `feat/b271-p0-data-preservation`。じならし監査基準mainとは別。
- **先行時点の判断（履歴）**: 「P0からたのむ」／レーン重複確認で「重複しないモジュールのみ先行」を選択（別 worktree・レーン登録済み）

## ゴール

提出 HEAD は `eafb305271e16c8ff0ea0a12810980d02bb1fbde`。前回受付時に製品コード5本・テスト1本の作業中差分が記録された。今回の文書監査では現時点の差分の完全性を保証しない。これは着工許可や差分の合格を意味しない。現存変更を保全して、改訂仕様・対象差分・競合を別途照合する。
じならし監査 P0 のうち、先行候補の5件に対象を限定し（着手前にファイル単位で重複を再照合）、既存の正本・救済台帳が読込不完全なまま通常保存・停止時保存・起動時圧縮で置換されない fail-closed 原本保全を実装する。

1. **LB01（fugu-bags）**: `BagStore` の `bags.yml` 不完全読込時に `loadBlocked` を立て、保存（同期・非同期・停止時）を抑止。元ファイルを `.corrupt-<epochMillis>` へ保全コピーし、原本は変更しない。
2. **LCO01（fugu-cooking）**: `DurabilityJournal` が破損行・未知行・読取失敗を検知したら `compact()` を禁止し原本を保持する。§3.2の既存の限定例外は後収束の記録のみ。新規副作用や不明な操作には使わない。
3. **CB210（fugu-raid）**: `RaidStatsStore.load()` で `raid-stats.yml` に `players` 節が無い既存非空ファイルを `EMPTY_NORMAL` ではなく劣化（`UNREADABLE_DEGRADED`・`readOnlyDegraded=true`）扱いとし、保存を拒否する。
4. **UX04（fugu-player-ux）**: `DeathEscrowStore` の `death-escrow.yml` で構造不一致・行不採用・非空 `items-bytes` の復号失敗を検知したら `writeBlocked` で保存（同期・非同期）を抑止し、原本を保全する。
5. **PET04（fugu-player-ux）**: `PetRegistryStore` の `pets.yml` で `pets`/`owners` の型不一致・未知キー・行不採用・構文破損を検知したら `writeBlocked` で保存を抑止し、原本を保全する（構文破損時は既存の `.corrupt-*` コピーも維持）。

## 非ゴール
- 残り P0 3件（**LP10**: fugu-potions、**CB05**: fugu-combat、**CB101**: fugu-rpg）の修正。Wave 2 へ分離する。現行レーンとの重複は着手・統合の直前にファイル単位で再照合し、バッチ番号だけで断定しない。
- 破損ファイルの自動修復・自動移行、管理コマンド・UI・configキーの追加、既存正本のファイルパス・正常形式変更は対象外。§8の追加ジャーナル／互換拡張の名称・版・保全・復旧範囲は未承認候補として別照合する。
- 既存の正常系 API シグネチャ・正常データ形式・正常時挙動の破壊。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の編集（作業ブランチ・統合候補とも対象外。必要なら別案件・別承認）。
- `distribution/` の変更、本番 `26.2 - コピー`・`pins.json`・秘密情報・本番プレイヤーデータへの接触。

## ロックした判断
| 項目 | 確定内容 |
|---|---|
| 読込分類 | 検証前・確実な初回・正規の空・完全・不完全を区別。既存ファイルの空白や読めない状態を初回としない。ストア別の厳密な判定・狭い既存仕様の例外は設計メモ §2–3。 |
| 原本と操作の保全 | 不完全時は、保全対象の原本を置き換えない。同期・非同期・停止時・周期保存を同じ世代ガードで囲う。正本に依存する新規処理や成功表示も止める。Journal の限定追記および Raid の既存部分拒否契約は設計メモで別記。 |
| 保全コピー・復帰 | 検知時は既存原本を非上書きで保全し、失敗を成功扱いしない。元ファイルの削除・退避だけでは復帰不可。明示承認された正本の完全読込と照合を伴う再起動でのみ復帰。 |
| ログ/診断 | 理由・件数・保全成否を記録。個人識別子・アイテム内容等は記録しない。読み取りゲッターは追加可。 |
| テスト互換 | 正常系を維持。不完全時の安全性と衝突する既存テストは根拠と対象を明記して改訂し、互換を装わない。 |
| 対象ファイル | 設計メモ§4・§7.5・§8.6の合同候補から、責任者が個別パスと差分を別承認したものだけ。Storeガードに加え、全5件の対象呼出元で外部副作用前から確定通知まで§8の契約を適用 |
| 呼出元拡張（方針確認済み） | 5件の呼出元まで及ぶ設計候補。名前・パッケージ一括では許可しない。重複候補は相手レーンの所有者とファイル・契約・起点HEADを明示し、別worktreeでの編集と統合を分けて承認する。調整・両レーンの契約確認が終わるまで統合しない。 |
| 並列性 | 4レーンの個別パスを重複しないように割り当て、着工・統合候補の両方で台帳を再照合。重複が未解決ならそのパスを変更・統合しない。実装担当は `ember-max`（Muse Ember 1.1 max）サブエージェント。実装担当は自己検証しない。 |
| パトロール | 独立・読取専用 4 体（Muse Ember 1.1 max ×3 ＋ `opencode-go/subq-savant-1.4-free` max ×1）。レーン A/B/C/D に分割。全員 `P0=0/P1=0` が合格。 |
| ライブ検証 | 新規画面レイアウトは対象外。ただし受付／確定の応答と画面を閉じる指示を合成試験で確認。別承認の隔離枠はRaid代表正常系を2回連続で確認する。実描画と破損状態の実機再現は未確認と記録 |

## 手順 / レーン分割

静的監査の返却は、コード編集・Git 操作・枠予約・本番使用・復旧作業の承認ではない。

### 実装レーン（個別パスの非重複を着工・統合前に照合。個別差分・統合は別承認）
- **Lane A / B / C / D**: §4の基本対象と§7.5・§8.6の合同候補を個別台帳で承認。B-257等との重複は着工前・統合候補の両方で確認し、DはUX04/PET04の責任を分ける。担当外、新規名の追加・改称、競合未調整は変更不可。
- 詳細仕様・テストは設計メモ§3・§7・§8を併読し、確定・照合・保留は§8に従う。個別承認や安全な境界を証明できない経路は無理に有効にしない。

### 検証手順
1. 正式な版・SHA・変更候補パス、競合、WIPを照合し隔離worktreeの着工承認を得る。その範囲内の合成単体テスト（bags/cooking/raid/player-ux）と静的パトロールはライブ枠と別。試験出力は承認済みの証跡先にだけ保存する。
2. 独立パトロール 4 体（Ember×3＋Savant×1、読取専用・新規セッション）をレーン A/B/C/D に分割投入。計画書・設計メモ・現行差分・テスト内容を確認し、`P0/P1/P2/P3` 判定。P0/P1 は修正→再パトロール。
3. 隔離環境での検証を別途承認後、`fugu-coord.ps1 reserve` で `slot-2`/`slot-3` を予約し、既存 live シナリオ 1 本を 2 回連続実行（回帰確認）。結果と未検証範囲を記録。
4. 実際に検証した候補のHEAD・差分・成果物・証跡・未確認範囲を検証記録に固定。CLOSEDは必要な証跡が揃った候補に対する別承認。承認対象を変更したら再照合・影響範囲の再検証を行う。
5. 統合は同じ候補への別承認後に限る。`fugu-coord.ps1`のmergeロックやclean確認は順序制御であり承認の代用ではない。本番・公開は別承認。統合承認の対象外にSTATUS/NEXT-CONTEXT更新を広げない。

## 完了条件
- 上記4モジュールの単体テスト全実行PASS（設計メモ§3・§5・§7・§8.7の必須ケースを担保、既存テスト回帰なし）。
- 独立パトロール 4 体全員 `P0=0/P1=0`（P2/P3 は検証記録に明記）。
- 承認された隔離環境で代表 Raid シナリオを2回連続 PASS。未実施・失敗は未達とし、代替証拠を記録しても PASS/CLOSED にしない。4モジュールの合成試験・静的パトロールの代替にもならない。
- 承認済みの保存先に検証記録・証跡を保存。同一候補の証跡確認と別決裁後にのみ、承認済みの計画書にCLOSEDを記録する。
- 製品コード・テスト変更は設計メモ§4・§7.5・§8.6の合同候補から別承認された個別差分に限り、未調整の重複・保護対象に触れていない。
- 着工前に、計画・設計の両正文書の版とSHAに紐づくDot返却判定を確認する。文書更新時は両方を再提出し、現行版の判定を確認する。判定自体は着工承認ではない。
- §8（追補2）の確定の境界・結果不明の扱い・横断ゲートを満たし、§8.7 の必須合成試験を含む単体テスト全実行 PASS、独立パトロール全員 P0=0/P1=0、更新計画・設計の Dot 監査結果を確認していること（個別差分・競合・統合は責任者の別承認）。

## 追補2（確定の境界・結果不明の扱い・横断ゲート / §7.1 未達分）

11:04 JSTの確認は全5件の呼出元までの設計範囲。追補2は別途提出された実装候補を再監査したもの。今回の着工・統合その他の承認ではない。設計メモ§8をこの追補の正本とする。

- **対象**: 台帳依存の不可逆操作（請求・返金・アイテム移動/生成/消費/ドロップ・PDC/エンティティ変更・テレポート・新規登録・閉鎖・成功通知）。通常世界・読取表示・無関係な既存機能は制限しない。一般的な消失ゼロは保証しない。
- **確定と不明**: 永続の親opIdと段階別キーで確定・未実行・補償済み・結果不明を区別。意図と処理中の永続化、世代と実引渡しの直列化、実効結果と台帳の照合後のみ確定通知。不明なら最後の耐久記録を保全。起動時は同一世代の正本と操作ジャーナルを公開前に照合し、保留を適用する。既設ジャーナルの欠落・不一致では空の再作成、依存操作や自動再実行を禁止。補償は未提供と確定済み副作用を両方確認した別処理。
- **レーン追加**: Aはバッグ操作と型付きの死亡保管連携（旧公開API維持）。Bは既存記録と互換の段階別課金・生成・配送記録。Cは入場意図と実入場を分け、統計と決済の双方を照合。Dは両台帳・死亡時の暫定行／魂保留・決済と分配／閉鎖・ペットの各副作用を段階別に確認する。
- **個別パス台帳**: §8.6を含め、固定HEAD上の実在／WIP／新規を区別。ファイル・形式・変更理由・対応テスト・競合を承認台帳に固定。列挙外や別名への変更は承認前に追加しない。
- **必須合成試験**: 設計メモ §8.7（4 境界の世代失効、op ジャーナル障害、死亡保管・バッグ横断、ペット台帳、既存回帰）。
- **完了条件**: §8.7 の試験を含む 4 モジュール単体テスト全実行 PASS、独立パトロール 4 体全員 P0=0/P1=0、検証記録更新、更新計画・設計の Dot 監査結果確認。個別差分・競合・SHA の承認、着工・統合解除、ライブ・実機・本番は別承認。

## 実装チャットへの依頼文（着工承認後のみ使用）
```
あなたは B-271 の実装担当（Muse Ember 1.1 max）です。作業ツリー: C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b271-p0-data-preservation（ブランチ feat/b271-p0-data-preservation）。
必ず docs/batches/B-271-P0-DATA-PRESERVATION.md と docs/audits/2026-12-19-B-271-p0-data-preservation-design.md の担当レーン節を読むこと。
担当レーンの承認済み個別パスしか変更しない。候補の出典は設計メモ§4・§7.5・§8.6。承認されていないパス／WIP・他レーン・docsは編集しない。
実装後は自己検証せず、変更内容とテスト追加内容を簡潔に報告すること（テスト実行・ビルドは指揮官が実施）。
Fail-closed 原本保全（不完全読込→書込抑止・原本不変・非上書きの .corrupt コピー・正常系互換）を設計メモのテストケースまで含めて実装すること。
```

## 実装・検証追記（2026-12-19・受付e292afeb改訂版準拠）

以下は実装・検証の記録であり、着工・統合・CLOSED・ライブ枠・本番の承認を求めるものではない。詳細証跡は `docs/audits/2026-12-19-B-271-verification.md`。

- **実装**: 受付 `e292afeb…` 改訂版 §8.1・§8.2〜§8.5・§8.7 に合わせ、公開void保存API維持＋結果付き別名内部境界、全レーン起動・公開前ゲート（正本と操作ジャーナル/マーカー/INIT/世代の公開前照合、保留先適用、欠落・断片・tmp残存・世代不一致の opsDegraded、真正初回のみ耐久初期化、空再作成・部分公開禁止）、実引渡しと停止/世代失効の直列化（Bag `dispatchLock`、Raid `teleportHandoverLock`＋WAL dispatch PROCESSING field18、Pet `petOpReadyForHandoff`）、料理の合法反復/不正重複区別と `CookingOperationJournal` 圧縮禁止、UX04 の PREPARED journal-only・CLOSED全行検証・独立処理（死亡座標・ボス残滓）維持、PET04 の契約調教段階別子op（容器返却含む）と全効果未発生時のみ DENIED 等を実装。
- **Dot追指摘対応（受付7フィードバック）**: ①`BagOperationJournal` は確立済みジャーナルの耐久サイズ＋SHA-256とマーカーを追跡し、通常appendではCREATE/APPENDを使わずロック下で再検証。稼働中のジャーナル削除・マーカー削除/破損・truncate・同サイズ置換・未確立appendは固定理由でdegradeし、一切書かず再作成・履歴喪失を許さない（`unit-tests-e292-rerun-2.log`）。②死亡保管は破壊的作用の前に `DEATH_CREATE` の耐久RECOV行へ選択アイテムの回復データ（スロット順・空き・数量・シリアライズbytes）を owner-only 制限で保存し、読取専用アクセサで復元可能。ドロップ除去後〜OPEN確定前の中断でも再起動後にUNKNOWN/held・自動公開/付与なしで復旧証拠を保持し、RECOV保存失敗時はドロップ・バッグ副作用なし。
- **受付4482520f追指摘対応（3点）**: ①料理は `CookingOperationJournal` に存在マーカー＋`OP_INIT`トークン＋耐久初期化を導入し、`CookingDatabase` が既存DB/旧ジャーナル/痕跡/corrupt兄弟/マーカーを照合。ジャーナル欠落・断片・truncate・同サイズ置換・稼働中削除・再起動欠落は固定理由でdegradeし、空ヘッダ/新規行の再作成を一切しない（通常appendはCREATEなし・READ+WRITEで確立検証）。②死亡保管は `publishPreparedAsOpen` 直前に op の kind=`DEATH_CREATE`・escrowId一致・世代一致・`PROCESSING`・所有writer・アイテムhash（添付時検証＋`detailHash`一致）・復号内容一致・メタ(player/world/座標)一致を照合し、不一致は holdStore＋PREPARED隔離・OPEN非公開・通知なし。③ペットは `EconomyClient.stop()`＋`PetRpgService` の stopped ゲートを追加し、停止後の課金/返金呼出・in-flight charge完了時のshutdown refund・停止後コールバックからの返金/付与/通知を0件化（経済停止ソース別・停止後コールバック真偽・補償返金直前もテスト）。`FuguPlayerUxPlugin.onDisable` 先頭で `economy.stop()`。追加承認: `EconomyClient.java`・`EconomyClientTest.java`（一次記録: 2026-12-19 16:52:59 JST `msg_28d4987da001612JXdmyJcfif4` 回答「承認して変更する（推奨）」）。
- **受付6856449a 保留記録への追加対応**: ①料理は信頼できるファイル実体識別子のみを追記前に照合（`fileKey` 非nullはそれ、Windows fileKey=nullは `fsutil.exe file queryfileid` のNTFS FILE ID、取得不能/非対応OS/失敗は fail-closed で追記せずdegrade）。load/初期化/adoptで捕捉し、事前検証・チャネル取得後の書込み前検証・書込み後追加防御で毎回再取得して照合、不一致は `identity-changed` で一切書かずdegrade。creationTime/内容/パスのみでは追記しない。`generation()`・冪等リプレイも再検証。②ペットは `EconomyClient.DISPATCH_BOUNDARY`（static共通）を導入し、`stop()`・`dispatchGate`評価・取消不能な実送出（`postSinkCharge`/`postSourceReward` 開始、in-flight shutdown refund）と、`PetRegistryStore.load()` の世代加算・`holdWrites()`・`PetRpgService.shutdown()` のstopped設定を同じ境界で直列化。ロック順（境界最外→store/journal）を明記。ラッチ付きfake post中の別スレッドload待機・イベント順序、逆順load後の投稿0、別インスタンスstop待機、Pet実フロー（購入/切替/補償）で順序保証を証明。
- **受付6856449a 保留記録への追加対応**: ①料理は作成時刻/内容/パスをidentityから排除し、`fileKey` 非nullならそれ、WindowsのfileKey=null環境では `fsutil.exe file queryfileid` のNTFSファイルID（引数配列・タイムアウト・`0x`抽出、失敗/非0/抽出不能/非対応OSは fail-closed）のみを信頼できる識別子として使用。load/初期化/adoptで捕捉し、事前検証＋チャネルopen後書込み前検証（＋書込み後追加防御）で毎回再取得・照合し、不一致/取得不能は書込み0でdegrade。信頼できる識別子がない環境では追記しない。②ペットは `EconomyClient.DISPATCH_BOUNDARY`（static共通）で `stop()`・`dispatchGate`評価・実送出開始（`postSinkCharge`/`postSourceReward`/shutdown refund）を裁定し、`PetRegistryStore.load()`（loadGeneration加算・blocked状態変更）・`holdWrites()`・`PetRpgService.shutdown()` の stopped 設定も同じ境界内に配置。ロック順（境界最外→store/journal）を明記し、ラッチ付きfake post中の別スレッドload待機＋イベント順序、逆順load後の投稿0、別インスタンスstopの境界待機、Pet実フロー（購入/切替/補償）で順序保証を証明。
- **受付28c98678 P1対応**: ①料理はパス由来のfileKey/fsutil/creationTime照合を撤去し、Windows OSハンドル（JDK25 FFM kernel32 `CreateFileW`: GENERIC_READ, FILE_SHARE_READ|WRITEでDELETE非共有・OPEN_EXISTING）をguardとして確立時から寿命中保持（Arena.ofShared）。guardハンドルから`GetFileInformationByHandle`でvolume+fileIndexのハンドル拘束IDを取得し、書込み前・チャネルopen後書込み前・書込み後にguard再読＋別probeハンドルID一致を確認。DELETE非共有がOSレベルでrename/delete/replaceを拒否する排他的管理根拠。非Windows/FFM不可/guard・ID失敗は fail-closed（exclusive-guard-failed/identity-unbound）で事前拒否（書込未呼出）は追記0、書込開始後の失敗は媒体状態未確定として保全・degrade、依存副作用は既存ゲートで保留。CloseHandle/guard解放を修正しリークなし。②ペットはアダプター能力`serializedHandoffProven`（本番EconomyClientはfalse、テスト用証明済みseamのみtrue）を導入し、falseのアダプターでは覚醒/有料系統切替/アクセ購入を入口（ジャーナル開始・課金・消費・付与・通知前）で拒否、旧互換`chargeAsync`・補償返金も投稿0（補償は子/親UNKNOWN保留、自動再実行・推測補償なし）。既存DISPATCH_BOUNDARY順序保証・停止・世代境界テストは証明済みfakeで維持。
- **受付e0986325 P1対応**: ①料理は別probeを廃止し、単一の実書込ハンドル（`CreateFileW`: GENERIC_READ|GENERIC_WRITE, FILE_SHARE_READ|WRITE=DELETE非共有, OPEN_EXISTING=既存/CREATE_NEW=真正初回）を寿命中保持。同一ハンドルで`GetFileInformationByHandle`（volume@28・fileIndex@44/48）・`GetFileSizeEx`・`SetFilePointerEx`（LARGE_INTEGER値渡し）・`ReadFile`・`WriteFile`・`FlushFileBuffers`・読戻しを実施し、書込み前/後に同一ハンドルidentityを再読照合。journal本体の`FileChannel`/`Files.readAllBytes`を全廃し、`.lock`生成・`.exists`markerは別処理として区別。非Windows/FFM不可/ハンドル・identity失敗は事前拒否で追記0、書込開始後のwrite/flush/readback失敗は媒体状態未確定としてpending保全・degrade（追記0としない）。別スレッドappend成功・生成ハンドル1本の直接テストを追加。②`FuguCookingPlugin.onEnable`はblockedでも早期returnせず通常料理機能を公開し、起動時返金リトライのみ抑止（固定ログのみ）。`DailyCookingRequestService`はclaim入口・再開行・予約挿入前・refund requery/reward post前・DEFINITIVE巻戻し前・seed直接交付・refundThenFinish/refundAfterDisable前にライフサイクルゲートを確認し、blocked中は課金/消費/返金/報酬/配送/行変更を0に固定拒否（返金はREFUND_PENDING保持）。③ペットは実`FuguCore`＋実`SingleWriterSqliteEngine`のテストで`CurrencyCore.postSinkChargeAsync/postSourceRewardAsync`がwriter遮断中でも戻り（同期enqueue）、future cancel後もCOMMITされ、queue fullは即時QUEUE_FULL fail-closedになることを立証。本番`EconomyClient(JavaPlugin)`は`PRODUCTION_SERIALIZED_HANDOFF_PROVEN=true`かつ`requireProvenCoreAdapter=true`で、入口・`DISPATCH_BOUNDARY`内の両方で実登録`CurrencyService`が完全一致`dev.fugu.core.currency.CurrencyCore`であることを確認し、不一致は投稿0で拒否（2引数/6引数/7引数seamはfalse維持）。`chargeAsync`は境界内裁定共有のゲート経路へ委譲（拒否時コールバックなし維持）、`FuguPlayerUxPlugin`の有料OFF起動警告を削除。
- **受付c2181385 P1/指摘対応（履歴・pending `.tmp` 方式は受付244d64efで永久`.exists` marker書換方式へ変更）**: ①料理 `CookingOperationJournal` は journal へ1バイト書く前に耐久 pending境界 `cooking-durability-ops.tsv.tmp`（固定形式 `FUGUCOOKOPS-PENDING1\t<offset>\t<length>\t<line sha256>\n`、`CREATE_NEW`/`write`/`force(true)`/読戻し検証、パス・UUIDなし）を作成し、同一実ハンドルwriteAt→flush→読戻し(size/SHA/tail)→marker→同一ハンドルidentity→pending削除→メモリ反映の順に変更。pending作成失敗は書込み0・degrade。書込開始後のwrite/flush/読戻し/mismatch/marker/identity失敗はpendingを残し、現ジャーナル（完全末尾行を含み得る）の保全コピーを作成してdegrade、自動再追記/切捨て/空再作成/retryなし。pending削除失敗はfalse・メモリ未反映・pending残存。起動時load/initializeDurably/adopt/pristine backfill/runtimeIntegrityはpending存在を検知したら内容を一切採用せず `unconfirmed-tail` でdegradeし、既存journalは同一ハンドル経由で保全コピー、原本・末尾・pending不変、依存操作停止。closeはpendingを消さない。同一ハンドル保証は新OPジャーナル限定で旧DurabilityJournal（FileChannel/パス読戻し）に一般化しない（初回判定の履歴痕跡として旧`.compact.tmp`を検出するよう修正）。②宴会: `FeastDisplayManager`はライフサイクル遮断中、start()の孤立エンティティ除去/DB行削除/ワールド可視化同期/周期タスク開始、tickAmbientEffects（冒頭＋行ごと）、onEntitiesLoad、place/eat/reclaim/clear操作、stop()のワールド掃除を停止し固定ログのみ。`CookingDatabase.deleteFeast`も遮断中はDELETEせずfalse。`deleteFeast` false戻り値時はeatServing/reclaimFeast/clearAllFeasts/clearVisualIdOnPlacedFeastsで副作用前に中断（ガード後の遮断遷移を含む）。通常の非宴会料理機能は継続。③ペット: 本番`activeEconomy()`は登録`CurrencyService`が実クラス`dev.fugu.core.currency.CurrencyCore`（final）、登録プラグイン名`FuguCore`、登録プラグインclass`dev.fugu.paper.FuguCorePlugin`、currency/plugin同一classloaderのすべてを実行時確認し`ActiveEco.provenCoreRegistration`に保持。`requireProvenCoreAdapter=true`時は`supportsSerializedHandoff()`・charge/refund入口fast path・`DISPATCH_BOUNDARY`内権威再検査（解決済みActiveEco）のすべてで登録検証true＋実クラス一致を両方要求し、不一致/例外は投稿0・固定ログ・false返却。旧4/5引数経路は不変。候補版証拠として`CurrencyCore.java`/`SingleWriterSqliteEngine.java`/`CurrencyServiceRegistrar.java`/`plugin.yml`/`FuguCorePlugin.java`のSHA-256をbundle/manifestに記録し、クラス名一致だけで版同一とみなさない。④証跡束: `run-bound-tests.ps1`で実行IDごとにHEAD、コード/テスト候補の実行前後manifest SHA、実行ログSHA、8モジュールXML集計、提出文書SHA、Core証拠ソースSHAを1つのbundleに束縛し、実行前後で候補が不変であることを確認する。
- **受付244d64ef 指摘対応**: ①料理はappendごとの`.tmp`作成/削除・親ディレクトリ同期依存を全廃し、既存の永久`.exists` markerの内容を`WRITE+TRUNCATE_EXISTING`（CREATE/DELETEなし）でpending形式（`PREFIX\tPENDING1\t<token|->\t<expectedSize>\t<len>\t<lineSha>`）へ上書き→`force(true)`→読戻し検証→同一実ハンドルwrite/flush/readback/pending完全一致/identity→通常marker復元→force/読戻し→メモリ反映の順に変更。journal書込み前のpending書換失敗は書込み0・degrade、書込開始後失敗はmarker pendingのまま保全コピー＋degradeし自動再追記/切捨て/復元なし、通常復元失敗はfalse・未反映・pending残存、closeはmarker不変。`FileStateLookup`による厳格tri-state（NOFOLLOW/`NoSuchFileException`のみABSENT、権限/I/O不明はUNKNOWN=`file-state-unknown`で書込み0・backfill/初期化なし）をload/init/adopt/runtimeIntegrityへ適用。pending marker/旧`.tmp`存在は`unconfirmed-tail`で不採用・同一ハンドル保全・原本不変。旧DurabilityJournal不触。予備拒否（書込未呼出）のみ追記0であり、書込開始後は媒体状態未確定として保全・degradeする（追記0と書かない）。②宴会: `CookingOperationJournal`でfeast変更操作（eatの残りあり/最後、reclaim、place、clear、clearVisual）を親op＋段階別子op（DB/HANDOFF）化し、破壊的DB段前にowner-onlyの復旧スナップショット（row全フィールド＋復元品bytes＋理由、CREATE_NEW/force/読戻し/同一再利用・異内容拒否、journal同階層`cooking-feast-recovery-<opId>.snapshot`）を耐久保存、DBはtry*成否境界、`synchronized(ops)`内でlifecycle＋generation再確認してからDB呼出しなしの実引渡し（dishMeta/アイテム/AIは事前解決、もてなしDB更新/通知は親CONFIRMED後ロック外・失敗は固定ログのみ）、片側確定は親UNKNOWN保留で自動再付与/自動修復なし。再起動時はFEAST_*未解決opのfeastを保留集合とし、起動時削除/孤児掃除/可視化同期/onEntitiesLoad除去/tick/stop除去/操作を拒否（保留収集失敗時はfail-closed）。通常の非宴会料理・正常宴会は継続。③ペット: `CurrencyService.serializedHandoffProofVersion()` default null（未証明）を追加し、`CurrencyCore`は承認版固定トークン`fugu-core-single-writer-enqueue-v1`を返す。`EconomyClient`は本番`requireProvenCoreAdapter=true`で登録元（FuguCore/FuguCorePlugin）・実クラスCurrencyCore・同一classloader・固定版トークン完全一致を要求し、`chargeSinkGated`/`refundSinkGated`は入口前のActiveEcoを再利用せず`DISPATCH_BOUNDARY`内で**現在の**`activeEconomy()`を再解決して同一インスタンスへ引渡す（差し替え・未証明は投稿0・固定ログ・false返却）。`supportsSerializedHandoff()`も現登録＋class＋version、旧4/5引数経路は不変。候補ソースSHAは参照であり有効化承認に用いない。④証跡: `run-bound-tests.ps1`が実行IDごとにHEAD、コード/テスト候補＋ビルド設定の前後manifest SHA（不変）、バイト列パッチSHA、ログSHA、全8モジュール元XMLを`test-results-<RunId>`へコピーしてXMLハッシュ束縛（各モジュールXML存在・合計>0必須）、提出文書SHA、Core証拠ソースSHAをbundleへ記録し、独立再集計可能にする。
- **受付2e7a8185 P1対応**: ①料理は通常marker復元のin-place上書きを廃止し、`.next`（`cooking-durability-ops.tsv.exists.next`）へ`CREATE_NEW`＋write＋`force(true)`＋読戻し一致→`Files.move(next, marker, ATOMIC_MOVE, REPLACE_EXISTING)`のみで置換（非原子フォールバックなし）。`.next`作成/衝突/短書き/force/読戻し/move失敗時はmarker pending残存・`.next`非削除・degrade・false・メモリ未反映、再起動`unconfirmed-tail`不採用。move成功をcommit点とし追加検証でfalseに戻さない。`.next`の厳格tri-state確認をload/init/adopt/backfill/runtime/append前に適用（存在/symlink=`unconfirmed-tail`、UNKNOWN=`file-state-unknown`、原本/journal/marker/.next不変）。現行世代marker欠落（厳格ABSENT＋`OP_INIT`あり）は`marker-missing-current`で隔離し再作成/採用なし・同一ハンドル保全コピー、`OP_INIT`なし旧pre-markerのみ`legacy-marker-backfill`として分離。②宴会はDB段の`SQLException`を未適用証明なしにDENIEDとせず子/親UNKNOWN保持（明示false/入口遮断/副作用前検証のみDENIED）。eat残りあり減算前にも回復スナップショット（前像row全フィールド＋期待後row servings/eaters等＋復元品bytes/理由）を耐久保存し、削除系は期待後`DELETED`。スナップショット一致検証にrow.id/player/itemKey/期待後像を追加、`decField`をUTF-8 REPORT化。保存失敗はDENIEDでDB減算/削除/handoffなし。③ペット本番`activeEconomy()`はCurrency/Controlの登録元が同一Pluginインスタンス・`FuguCore`/`FuguCorePlugin`/同一classloader・Core由来control provider（`dev.fugu.core.`、実体`ControlPlane`）・非空versionで、`control.status()`後に両登録を再取得してprovider/plugin完全一致（同一登録世代）を確認し`provenCoreRegistration`に反映。`DISPATCH_BOUNDARY`内で現登録再解決・同一世代検証済みの同一インスタンスへ直接投稿（差替え/未証明は投稿0・固定ログ・false）。契約トークン/ソースSHAとロード済みJAR同一版は別条件と明記し、ソースSHAを有効化承認に用いず、JAR SHA証跡はbundle側で扱う。
- **ユーザー承認の一次記録（個別パス）**（OpenCodeセッション `ses_d7440dce5ffezgR7753Igm09mv` の質問ツール応答を確認。以下は個別パス変更の承認であり、着工・統合・CLOSED・ライブ・本番は別承認）:
  - 2026-12-19 14:32:50 JST（回答 14:33:54）`msg_28cc92fc3001MA7a0yGLQvVvZT`「承認して変更する（推奨）」: `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerPurchaseService.java`、`fugu-villager-bridge/src/main/java/dev/fugu/villager/BagSoftDep.java`、`fugu-enchant-bridge/src/main/java/dev/fugu/enchant/VanishingCurseListener.java`、必要なら `fugu-core-api/src/main/java/dev/fugu/core/api/BagCurseSpi.java`、および関連テスト（新規 `fugu-villager-bridge/src/test/java/dev/fugu/villager/B271BagPurchasePreflightTest.java`、新規 `fugu-enchant-bridge/src/test/java/dev/fugu/enchant/B271VanishingBagPreservationTest.java` を含む）。
  - 2026-12-19 14:40:33 JST（回答 15:27:25）`msg_28cd0be7c001TtI0FU2XgCxaAp`「承認して変更する（推奨）」: `fugu-raid/src/main/java/dev/fugu/raid/FuguRaidPlugin.java`（質問文の列挙はこの1本。`RaidPublicationGateTest.java` は下記19:44で個別承認）。
  - 2026-12-19 16:52:59 JST（回答 16:53:05）`msg_28d4987da001612JXdmyJcfif4`「承認して変更する（推奨）」: `fugu-player-ux/src/main/java/dev/fugu/playerux/EconomyClient.java`、`fugu-player-ux/src/test/java/dev/fugu/playerux/EconomyClientTest.java`（必要なら既に台帳内の `PetRpgService.java` / `FuguPlayerUxPlugin.java`）。
  - 2026-12-19 19:44:42 JST `msg_28de74ee20018YaE2w8qF0dYA9`「5ファイルすべて承認（推奨）」: 新規 `fugu-cooking/src/main/java/dev/fugu/cooking/db/CookingOperationJournal.java`、新規 `fugu-cooking/src/test/java/dev/fugu/cooking/db/CookingOperationJournalTest.java`、新規 `fugu-raid/src/test/java/dev/fugu/raid/RaidPublicationGateTest.java`、既存 `fugu-raid/src/test/java/dev/fugu/raid/RaidHubPanelProviderTest.java`、既存 `fugu-player-ux/src/test/java/dev/fugu/playerux/PetBackAccessoryTest.java`。
  - 2026-12-19 20:01:09 JST `msg_28df662aa001FyNurW6fTB04f5`: `fugu-core-paper/src/test/java/dev/fugu/core/CurrencyCoreAsyncPostingTest.java` へのテスト追記（本体コード変更なし）を承認、`fugu-cooking/src/main/java/dev/fugu/cooking/daily/DailyCookingRequestService.java` と `fugu-cooking/src/test/java/dev/fugu/cooking/daily/B262DailyRequestServiceTest.java` へのライフサイクルゲート追加を承認。
  - **受付e0986325保留記録へのユーザー判断**: 2026-12-19 19:55:37 JST `msg_28df129f0001oFiLzA5vqg9824`: 料理P1「実書込ハンドル拘束で実装（推奨）」、料理プラグイン「依存操作のみ停止へ変更」、ペット本番制限「OFFを承認しない」（実アダプターの取消不能な引渡しを立証して有料操作を有効化）。
  - 2026-12-19 20:54:13 JST `msg_28e26cfae00175wPLPnoBgMwfS`「変更を承認（推奨）」: `fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java` への遮断ゲート追加（隔離エンティティ除去・期限/空行削除・ワールド可視化同期・周期タスク開始・周期/イベント/変更操作のワールド変更停止）を承認。`CookingDatabase.java` は既存台帳内。
  - 2026-12-19 21:37:29 JST `msg_28e4e0fdb001KzNmW2PSq3rwdi`: 宴会の耐久結果/付与を操作ジャーナルで分離・失効直列化・片側UNKNOWN保留する実装方針を承認、`fugu-core-api/src/main/java/dev/fugu/api/currency/CurrencyService.java` と `fugu-core-paper/src/main/java/dev/fugu/core/currency/CurrencyCore.java` への能力版トークン追加を承認。
  - **呼出元拡張の範囲判断（個別パス承認として流用しない）**: 2026-12-19 10:55:58 JST（回答 10:57:19）`msg_28c032bba001y5ayey7q8hWNK6`「全5件の呼出元まで今すぐ拡張」は5件の呼出元までの実装範囲の判断であり、個別パス・差分の着工承認ではない。個別パス承認は上記4件の記録に分離する。
  - §8.6候補列挙分（新規 `BagOperationJournal`/`DeathEscrowOperationJournal`/`PetOperationJournal` と各Lifecycleテスト、`BagWriteGuard`、`BagHoldingsReporter`、`RaidHubPanelProvider`、`PetCompanionBridge` 等）は設計§8.6・§7.5の候補であり、上記の個別パス承認記録とは区別して記載する。
- **単体テスト**: 8モジュール（対象4: bags/cooking/raid/player-ux＋関連外部: core-api/villager-bridge/enchant-bridge/core-paper）を `--rerun-tasks` で全実行し（全8 `:test` が実行され UP-TO-DATE なし） **2,387 tests・failures 0・errors 0・skipped 12**（実行ID `2e7a-final-1`、`docs/audits/2026-12-19-B-271-evidence/unit-tests-2e7a-final-1.log`、元XML `test-results-2e7a-final-1/`、前後候補一致・HEAD・ログSHA・XML259ファイルハッシュ・提出文書SHA・Core証拠ソースSHAを束縛した `bundle-2e7a-final-1.txt`）。内訳: bags 123 / cooking 413 / raid 639 / player-ux 436 / core-api 199 / villager-bridge 194 / enchant-bridge 206 / core-paper 177。skip は headless ItemStack / ItemStack codec unavailable の Assumption 12件（bags 7・player-ux 5）で、合格に含めない。内訳は `docs/audits/2026-12-19-B-271-evidence/skip-breakdown.txt`、差分一覧・SHA-256は `docs/audits/2026-12-19-B-271-evidence/diff-manifest.txt`、必須ケース対応は `docs/audits/2026-12-19-B-271-evidence/mandatory-cases.md` 参照。
- **独立パトロール（Ember×3＋Savant×1・読取専用）**: 4レーンとも **P0=0 / P1=0**。C は初回 P1 を修正後に再パトロール PASS。追加修正後の再パトロール A（実行中ジャーナル改変検知）・D1（死亡保管RECOV復旧証拠）も PASS。受付4482520f追指摘修正後の料理ジャーナル・死亡保管公開照合・ペット停止ゲートについても独立パトロールで **PASS（P0=0 / P1=0）**（ペットは証拠テスト強化後に再確認）。受付28c98678 P1対応後の料理OSハンドルguard（Muse Ember 1.1 max）・ペットアダプター能力ゲート（SubQ Savant 1.4 max）も独立パトロールで **PASS（P0=0 / P1=0）**（料理P2 1件・P3 2件、ペットP3 3件は検証記録§7に残置）。受付e0986325 P1対応後の料理実書込ハンドル・料理依存操作ゲート・ペット実Core立証・横断統合（Ember×3＋Savant×1）も **PASS（P0=0 / P1=0）**。パトロールP2（本番Coreアダプターidentity確認）・P3（blocked時clawback停止）の追加修正後も独立再確認で **PASS（P0=0 / P1=0 / P2=0）**。受付c2181385対応後の料理耐久pending境界・宴会ゲート・ペット登録元検証・横断統合（Ember×3＋Savant×1）も **PASS（P0=0 / P1=0）**、宴会P2追加修正後の再確認も **PASS（P0=0 / P1=0 / P2=0）**。受付244d64ef対応後の料理耐久marker境界・宴会操作ジャーナル・ペット版トークン/境界再解決・横断統合（Ember×3＋Savant×1）も **PASS（P0=0 / P1=0）**（宴会P2ロック順逆転修正・P2回復スナップショット追加・横断P2証跡/manifest/docs修正を反映）。受付2e7a8185対応後の料理原子的marker clear/marker欠落隔離・宴会SQL例外UNKNOWN/前後像スナップショット・ペット同一世代登録検証・横断統合も **PASS（P0=0 / P1=0）**。記録: `docs/audits/2026-12-19-B-271-patrol-e292-{A,B,C,D}.md`、`docs/audits/2026-12-19-B-271-patrol-28c98678-{cooking,pet}.md`、`docs/audits/2026-12-19-B-271-patrol-e098-{cooking-journal,cooking-plugin,pet,integration,recheck}.md`、`docs/audits/2026-12-19-B-271-patrol-c218-{cooking-pending,feast,pet,integration,recheck}.md`、`docs/audits/2026-12-19-B-271-patrol-244-{cooking-marker,feast,pet,integration,recheck}.md`、`docs/audits/2026-12-19-B-271-patrol-2e7a-{cooking-marker,feast,pet,integration,recheck}.md` および検証記録 §3。
- **未実施・未確認**: 隔離ライブ検証（代表 Raid 正常系2回連続）は未実施（別承認の検証枠が必要）。実クライアントの実描画・実機破損状態の再現は未確認（新規画面レイアウトは対象外、受付/確定応答と閉画面指示は合成試験で確認）。実データ・本番/検証スロット・`pins.json`・秘密には未接触。B-257/B-268等との統合・競合解消と統合後回帰は未実施。headless ItemStack/codec unavailable の skip 12件（`skip-breakdown.txt`）は実スタック・実コード経路が未検証。
- **配備時注意**: 既存の正本（bags.yml / death-escrow.yml / pets.yml 等）のみで新操作ジャーナル/マーカーが無い環境は §8.1 の fail-closed により opsDegraded となる。ジャーナル初期化・権威照合・復帰の運用手順は別承認が必要。
- **残置・権威確認待ち（軽微確定しない）**: 各パトロール記録および検証記録 §7 に明記。Raid の field19 耐久化タイミング（field18の一部経路は単体テスト確認、field19は対応する個別証拠が照合できるまで未確認とし当該依存経路を確認済み扱いしない）、Bag の pickup 実体読戻し（headless/抽象経路のテストと実ItemStack読戻し未確認を区別）、死亡保管RECOVの本番codec・イベント結合・journal読込負例（RECOV保存・復元accessor・publish直前のkind/escrowId/世代/hash/メタの読取確認は単体テストで確認済みだが、本番非空codec往復・実機結合・実機破損注入は未確認）は、権威確認まで軽微確定扱いしない。旧DurabilityJournalはFileChannel/パス読戻し実装のままで、新OPジャーナルの同一実ハンドル保証・pending境界を一般化せず旧経路依存は未検証扱い。その他P3（期待後像差分検証範囲、Error系捕捉、snapshot部分ファイル、`.next`痕跡、O(n)/append性能等）は検証記録§7参照。**ロード済みCore JAR同一版は未証明**であり、ソースSHA・契約トークンをロード済みJAR同一版の承認として扱わず、JAR同一版・運用・統合・配備の承認は別途保留。隔離ライブ2回連続と統合後回帰も未実施。なおペット本番制限についてのユーザー方針記録は恒久OFF承認ではなく、運用・統合は別途保留。

## 受付65da006d 保留＋フレッシュ再監査 P0/P1 修正（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

以下は、受付65da006d保留記録の4点と、その直前実装に対するフレッシュ再監査で確認したP0/P1/P2を一括修正する追加作業。既存の提出PASS・パトロールPASSは根拠にしない。ユーザー指示「流石にこっちで直しきって提出しよう」に基づき、ファイル非重複の並列実装後、全8モジュール再実行・独立パトロール・Dot再提出を行う。統合・CLOSED・ライブ・本番は別承認。

### 料理
- 旧形式marker移行: 既存ジャーナルでmarkerが確実に欠落する場合は`OP_INIT`有無にかかわらず内容を採用せず、markerを作成・backfillせずdegradeする（`marker-missing-current`/`marker-missing-legacy`）。真正初回のみ既存の`initializeDurably`がjournal+markerを作成。
- 宴会回復スナップショット: 書き込み前からowner-only実効権限を設定・検証し、同一内容再利用も含めて権限確認できない場合は保存失敗（DB変更・handoffなし）。POSIX/ACLのどちらも検証不能なら成功にしない。
- AI有料生成: 生成不明・確定保存失敗を投機的に自動返金しない。`.exceptionally`は返金義務を書かずUNKNOWN/保留を永続化。pendingAiChargeの返金はGENERATEが明示的にDENIED（AI_FAILED等）と証明済みの場合のみ。同期例外時のオンライン購入はopをUNKNOWN化しPROCESSING放置を防ぐ。

### バッグ・村人・消滅
- GUI取出し・`/bag give`: 効果前にインベントリ空きを検証/必要量を調整し、溢れドロップによるUNKNOWN・全台帳ロック・複製を防止。
- pickup自動収納: 候補バッグなし/受入可能量0ならjournal/saveを実行しない。UNKNOWN時はバニラ拾得と併発しないようイベントを止め、結果を呼出元へ返す。
- `BagOperationJournal`: 既存ジャーナルでmarker欠落時は自動backfill・採用せずdegrade。marker/ジャーナル存在は確実な`NoSuchFileException`のみABSENTとする厳格tri-stateを追加。`BagSnapshot.writeAtomically`にforce(true)を追加。
- 村人の課金結果: 例外・null・未確定を「未課金」とみなして予約解放/材料返却しない。明示的な事前拒否のみ従来の復旧、不明は購入を保留して再課金・返金推測をしない。

### Raid
- `RaidEntryBillingService`: ジャーナルの既知サイズ/SHAを保持し、稼働中削除/truncate/置換を追記前に検知してdegrade（CREATEで再作成しない）。初回作成と既存追記を分離。`#probe`による同一インスタンス自動解除を廃止し、malformed混在は検証済み同一世代バックアップ必須・自動再開しない。破損バックアップはサイズ/SHA/前後一致を検証。起動時欠落判定はマーカー/`.corrupt-*`/`.tmp`/stats状態を加味し、未成立課金履歴の空再作成を防ぐ。本番CoreBridge同期例外はOUTCOME_UNKNOWN。
- 起動公開ゲートが閉じている間も、台帳に依存しない保留プレイヤーの帰還/アイテム除去救済を必要に応じ維持する。
- 読み戻し不一致時はディスク状態を優先してhold/unknownとし、メモリ行の黙った巻き戻しで通知と戦績を食い違わせない。

### ペット・Economy・死亡保管
- `EconomyClient`: 課金結果を`CHARGED`/`EXPLICIT_REJECTED`/`UNKNOWN`の三値で返すゲート付きAPIを追加（既存boolean APIと非Pet旧互換経路は維持）。例外・null・COMMIT不明・未知コードはUNKNOWN。Pet向け厳格登録検証は専用経路に分離し、旧`activeEconomy`（balance/legacy charge/refund/activeControlContext）は従来の登録条件へ戻す。ゲート付き経路では停止直前の自動shutdown refundを送らずUNKNOWN保留に一本化。
- `PetRpgService`: 三値結果で明示拒否のみDENIED、UNKNOWNは親子UNKNOWN・再課金/自動補償なし。`chargeAsync`旧6引数互換を維持。停止後返金成功証拠の記録を追加。
- `PetOperationJournal`: 既知サイズ/SHAとmarker有無の検証を追記前に行い、稼働中削除/切詰めでCREATE再作成しない。初回初期化はCREATE_NEW相当で既存ファイルを切り詰めない。`PetRegistryStore`通常保存はforce＋読戻し検証を追加。
- `DeathEscrowOperationJournal`: 同様の追記前完全性検証・marker再作成禁止・既存marker欠落の自動backfill禁止。RECOV payloadと保全コピーはowner-only実効権限を書込み前/再利用前に厳格検証し、不能ならdegrade/コピー不成立。strict tri-state存在判定。
- `DeathEscrowStore`/`DeathKeepService`: 三値課金結果でUNKNOWNをDENIEDにしない（二重課金防止）。期限切れsweep/dropAllは決済中エスクローを処理しない。world不明時はCLOSEDにせず保留。消滅呪い処理はエスクロー登録拒否時に副作用が残らない順序にし、`CurseOpResult`未確定を無視しない。

### 検証
- 各修正に実ファイル/故障注入/実経路の回帰テストを追加し、既存の誤前提テスト（`chargeFailureDenies...`、marker自動backfill、missing-journal即deprecation等）を更新する。
- 全8モジュール`--rerun-tasks`実行（新RunID）、候補前後不変・元XML再集計、独立パトロール（Ember×3＋Savant×1の範囲分割、必要なら追加）、計画・設計・検証記録更新、Dotへ`-Resubmit`。

### 実装・検証結果（2026-12-20）
- 上記の料理・バッグ/村人/消滅・Raid・Economy/Pet/死亡保管の修正を実装し、実ファイル/故障注入/実経路の回帰テストを追加・更新した（既存の誤前提テストも新仕様へ更新）。
- 追加P2/P3修正: FeastのPOSIX/ACL併存時両方検証・NOFOLLOW/保持チャネル書込み・再利用時先締め直し、AIの`CONFIRM_FAILED`時GENERATE UNKNOWN化、Villager返金の`refundWithConfirmation`固定鍵統一、Raid compaction読戻し完全一致・厳格tri-state・初回`CREATE_NEW`・`.tmp`非上書き、Death world不明時の`closeAfterPaidForOperation`保留・OPEN隔離、死亡保管ドロップの一部/全失敗を黙って除外せずCLOSED拒否（`DROP_FAILED`/`DROP_PARTIAL_FAILED`）、Pet課金コールバック例外のUNKNOWN化/hold/二重通知防止、EconomyClientのOK＋非COMMITTED/status不正のUNKNOWN化。
- 独立パトロール（Ember×3＋Savant×1・読取専用）と追加修正後の同レーン再確認は全レーン **P0=0 / P1=0**（残置P2/P3は検証記録§7）。ただし統合・CLOSED・ライブ・本番の承認ではない。
- 単体テスト: 実行ID `65da-final-2` で全8モジュールを `--rerun-tasks` 実行（全8 `:test` 実行・UP-TO-DATEなし）。**2,468 tests / failures 0 / errors 0 / skipped 12**（candidate前後不変、元XML259本）。skip 12はheadless ItemStack/codec/Registry制約によるAssumptionで合格に含めない（`skip-breakdown.txt`）。詳細は `unit-tests-65da-final-2.log`、`test-results-65da-final-2/`、`bundle-65da-final-2.txt`、検証記録。Dot再提出後の判定は別途記録する。

## 受付f9492460 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付f9492460（実行ID `65da-final-2`）の独立静的再監査で返却保留。以下の未解決点を修正し、全8モジュール再実行・独立パトロール・Dot再提出を行う。統合・CLOSED・ライブ・本番は別承認。

### 村人／決済結果の確定
- `VillagerPurchaseService`: 固定商人ほか全課金送出路で送信前と送信後を分離。送信前の明示失敗のみ予約・材料・inFlightを解放。`postSinkChargeAsync` 呼出し以降の同期例外・null future・future取得不能・コールバックスケジュール失敗等はUNKNOWNとして一意の取引を保留し、元の冪等キーの権威照合まで再課金・推測返金・付与・予約解放をしない。成功は`PostingResult`のOK＋COMMITTEDで判断しOKコードのみで代用しない。`refundOutcome`もOK＋COMMITTEDのみCONFIRMED。回帰テスト追加。
### 料理／既設の採用と作成の分離
- `CookingOperationJournal`: 既存header/INIT-only採用経路からmarker作成・backfillを完全排除。既設確認は検証専用（作成不能）とし、確認後の欠落・unknown・競合でも採用・補完せず保全する。真正初回の`initializeDurably`新規作成経路のみjournal+INIT+markerを作成。回帰テスト追加。
### 宴会／作成時から非公開
- `FeastDisplayManager`: 新規スナップショットは作成時から排他的にowner-onlyとなる保存先・実効権限・対象同一性を内容書込み前に証明できない場合は保存失敗とし、DB変更・handoffを許可しない。作成直後の権限変更依存を廃し、実際に書き込む対象と検証対象の同一性を一貫して確認。POSIX/ACL/両併存・再利用・競合・故障注入テストを更新。
### 料理AI／生成の結果不明
- `CookingAiClient`/`AiRecipeService`: 呼出失敗・明示的生成拒否・生成確認不能を区別。送信後例外・future例外・null/欠落結果を空の失敗へ畳まず、GENERATEをDENIED/AI_FAILEDにせずUNKNOWN＋pendingAiCharge保持、自動返金なし。権威的にDENIED/AI_FAILEDが証明された場合のみ返金。回帰テスト追加。
### ペット／拒否理由表示（P2）
- `EconomyClient`/`PetRpgService`: 明示拒否理由を保持し、残高不足が確認できた場合のみ不足表示。キュー満杯・世代失効・登録未成立・冪等競合・引数不正等は理由不明または一時的受付失敗として表示。UNKNOWNは従来どおり保留。回帰テスト追加。
### 検証・証跡
- `mandatory-cases.md`の旧バックフィルテスト名を現行テストへ修正し、最終実行IDの元XMLに存在するテストのみ合格扱い。全8モジュール`--rerun-tasks`新RunID束縛、独立パトロール、計画・設計・検証記録更新、Dot再提出。

### 実装・検証結果（2026-12-20）
- **村人**: 全6課金経路で送信前処理と送出開始後を分離し、送出後同期例外・null future・登録/スケジュール失敗はUNKNOWN保留（予約・在庫・消費材料・inFlightを解放せず返金/再課金/付与なし）。送信前証明時のみ解放。`chargeOutcome`/`refundOutcome`はOK＋status COMMITTEDのみ確定。コンパニオン通知をOnceNotifier化して二重通知・例外伝播を遮断、返金callbackはメインスレッド限定、共通`dispatchChargeAsync`抽出とfake検証を追加。
- **料理ジャーナル**: marker作成を真正初回の`initializeDurably`新規作成経路（`createMarkerLocked`）のみに限定。既設header/INIT-only採用は`verifyMarkerLocked`検証専用としCREATE_NEWを持たず、欠落・UNKNOWN・検証失敗で世代別degrade＋同一ハンドル保全コピー＋不採用（補完なし）。
- **宴会**: 新規スナップショットは親/保存先のowner-only実効権限を事前証明→`CREATE_NEW`（POSIX作成時属性またはowner-only親からのACL継承）→NOFOLLOW読取り専用で親・作成ファイル実効権限と同一性を検証→保持チャネルへ書込み。作成後の権限締め直し依存を廃止。書込/force失敗は同一identity確認後サイズ無関係に削除（ACL拡散時はcleanup限定でstrict復旧）、再利用は本番strict検証を常にAND、ACL非owner制御権限を拒否。保存先はjournal配下`feast-recovery-snapshots/`（旧パス明示読戻し互換維持）。
- **料理AI**: `GenerationResult`（GENERATED/NOT_GENERATED/UNKNOWN）を追加し、送信後例外・中断・timeout・transport例外/null・2xx解析不能・future例外/null/欠落をUNKNOWN化。GENERATE/charge UNKNOWN＋pendingAiCharge保持・pendingRefund/返金投稿なし・reconcile自動返金なし。明示的未生成（送信前条件・非2xx明示応答）のみAI_FAILEDとして返金。
- **ペット**: `ChargeRejectionReason`/`ChargeResult`と`chargeSinkHandoffResultAsync`を追加。CHARGEDはOK+COMMITTEDのみ、明示拒否のうち残高不足が確認できたVALIDATION_FAILEDのみ不足表示、QUEUE_FULL/STALE_CONTROL_EPOCH/IDEMPOTENCY_CONFLICT/INVALID_ARGUMENT/送信前ゲート拒否（停止・未証明・登録未成立・ゲート・引数不正等）は一時的受付失敗の固定文言、UNKNOWNは従来どおり保留。既存outcome/boolean APIとlegacy/strict分離を維持。
- **パトロール追加修正**: 宴会の部分書込み残存削除・常時trueカスタムストア穴（作成/再利用）・ACL制御権限、料理既設採用失敗時の保全コピー、村人のコンパニオン二重通知と返金完了スレッドcallback。
- **単体テスト**: 実行ID `f949-final-1` で全8モジュールを`--rerun-tasks`実行（全8`:test`実行・UP-TO-DATEなし）。**2,496 tests / failures 0 / errors 0 / skipped 13**（candidate前後不変、元XML259本、提出2文書SHA・ログSHA・XMLハッシュを`bundle-f949-final-1.txt`へ束縛）。skip 13はheadless ItemStack/codec/Registry制約のAssumptionで合格に含めない（`skip-breakdown.txt`）。詳細は検証記録。
- **独立パトロール（Ember×3＋Savant×1・読取専用・新規セッション）**: 村人、料理ジャーナル/料理AI、宴会、ペット/Economyの4レーンすべて **P0=0 / P1=0**。指摘P2追加修正後の再確認も全レーンP0=0/P1=0（最終のFeast再利用P2修正は統合再確認で確認）。残置P2/P3は検証記録§7。
- **残置・未確認**: 既存正本のみで新操作ジャーナル/マーカー未初期化の環境移行、Pet UNKNOWN時の解決手段/死亡時保護、Raid運用者向け回復、Villager Error型例外捕捉と実Bukkit配線、Feastプラットフォーム別ACL差、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

## 受付e1916442 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付e1916442（実行ID `f949-final-1`）の独立静的再監査で返却保留。以下3点を修正し、全8モジュール再実行・独立パトロール・Dot再提出を行う。統合・CLOSED・ライブ・本番は別承認。

### 村人決済／永続注文・起動復元
- `VillagerPurchaseService`: 購入中状態をメモリのみに置かず、送出前に一意な注文ID・対象・価格・元の課金キー・派生返金キー・状態を耐久ジャーナルへ保存する。ジャーナル書込み不能なら送出しない。
- 新規 `VillagerPurchaseJournal`（プラグインのデータフォルダ配下、SQLite WAL＋synchronous=FULL等の耐久ストア）: 注文状態を `PREPARED`/`CHARGE_CONFIRMED`/`REFUND_PENDING`/`COMPLETED`/`REFUNDED`/`REJECTED` 等で管理。起動時に非終端注文を復元し、該当プレイヤーの再受付を元取引の権威照合まで保留する。自動再課金・推測返金・自動付与はしない。
- 全6課金経路（固定/ポーション/料理/バニラ/屋台交換/コンパニオン数量）で、送信前PREPARED保存→課金確定後CHARGE_CONFIRMED→配送完了後COMPLETEDの順に耐久記録。未配送からの返金はREFUND_PENDING（元注文・固定返金キー紐付け）を先に永続化し、返金CONFIRMED＋terminal記録成功時のみ完了・inFlight解除。UNKNOWN通知やコールバックだけを完了扱いにしない。
- `FuguVillagerBridgePlugin`: 起動時にジャーナルを構築して購入サービスへ渡し、起動時復元を実行。失敗時は購入をfail-closedで停止。停止時にcloseする。
- 回帰テスト: 送出前記録の耐久性、新インスタンス再生成後の非終端注文復元と再受付拒否、返金義務の永続化とUNKNOWN/コールバック非完了、確定時のみterminal/解除を検証。

### 料理AI／非2xxの扱い
- `CookingAiClient`: 中継が返した非2xx応答を一律の未生成証明にしない。ローカル送信前条件（要求不正・AI無効・材料なし・並行上限・キー未構成等）のみNOT_GENERATEDとし、HTTP 4xx/5xx応答は送信後の外部生成結果を確定できないためUNKNOWNとして保留する。Javadoc・テスト更新。
- `AiRecipeService`: UNKNOWNはGENERATE/charge UNKNOWN＋pendingAiCharge保持、pendingRefund/返金投稿なし、reconcile自動返金なしを維持。返金は生成元で未生成と確定できたNOT_GENERATEDのみ。

### 宴会／同一実体確認の厳格化
- `FeastDisplayManager`: 失敗時の削除・権限復旧は信頼できる非nullのfileKeyが作成時と一致する場合のみ許可する。fileKeyがない環境ではcreationTime等で代用せず、削除・strict権限変更をせず未確認ファイルとして保留する。再利用時の既存ファイル権限変更も同様にfileKeyなしでの代用をしない（既にread-onlyでowner-only実測できる場合の無変更検証は可）。
- 回帰テスト: fileKeyありでは同一実体のみ削除・復旧、fileKeyなし/不明では削除も権限変更も行われないこと（テスト後始末はテスト側で実施）、保存はfalse・DB変更/引渡しなしを検証。

### 検証・証跡
- 最終docs更新、全8モジュール`--rerun-tasks`新RunID束縛、独立パトロール（Ember×3＋Savant×1）、最終統合パトロール、Dotへ`-Resubmit`。

### 実装・検証結果（2026-12-20）
- **村人**: 新規`VillagerPurchaseJournal`（`purchase-orders.db`、SQLite WAL＋synchronous=FULL、作成/遷移の耐久commit・読戻し）を追加。全6課金経路で送出前にPREPARED（orderId・元chargeKey・固定refundKey・対象・価格）を保存し、保存失敗時は未送出として安全解放。起動時に非終端（PREPARED/CHARGE_CONFIRMED/REFUND_PENDING）を復元し該当プレイヤーの再受付をブロック（自動再課金・推測返金・自動付与なし）。課金確定→CHARGE_CONFIRMED→配送→COMPLETED、未配送返金はREFUND_PENDINGを先に記録→解放/材料返却→返金投稿→CONFIRMED＋REFUNDED terminal成功時のみ完了・解除。REFUND_PENDINGは初回固定refundKey/金額以外への上書きを拒否し、コンパニオン部分返金も固定キー`-refund-0`＋残額で統一。Pluginはenableでジャーナルをサービスへ注入し起動復元、初期化失敗は購入fail-closed、disableでclose。
- **料理AI**: `CookingAiClient`の非2xx応答（4xx/5xx）を一律NOT_GENERATEDにせずUNKNOWN（`HTTP_REJECTED_UNKNOWN`/`HTTP_ERROR_UNKNOWN`）へ変更。NOT_GENERATEDは送信前ローカル確定条件（要求不正・AI無効・材料なし・並行上限・キー未構成）のみ。`AiRecipeService`はUNKNOWNでGENERATE/charge UNKNOWN＋pendingAiCharge保持、pendingRefund/返金投稿なし、reconcile自動返金なし。返金はNOT_GENERATED証明時のみ。
- **宴会**: `FeastDisplayManager`の失敗時cleanup・権限復旧を非nullのtrusted `fileKey`が作成時/現在一致する場合のみに限定。fileKeyがnull/不一致ではcreationTimeで代用せず、削除・strict権限復旧を一切せず保留（保存false・DB変更/handoffなし）。再利用の権限変更もtrusted fileKeyがある場合のみとし、fileKeyなしでは非DEFAULTカスタムストアを呼ばず（権限変更を許さず）拒否、本番DEFAULTは読み取り専用owner-only実測が既に成功する場合のみ再利用可。新規作成時owner-only証明・保持チャネル書込みは維持。
- **パトロール追加修正**: 村人REFUND_PENDING固定キー/金額ロックと記録→解放→返金投稿の順序統一、宴会fileKeyなし時カスタムストア非呼出し、CRLF環境のソースピン修正。
- **単体テスト**: 実行ID `e191-final-1` で全8モジュールを`--rerun-tasks`実行（全8`:test`実行・UP-TO-DATEなし）。**2,511 tests / failures 0 / errors 0 / skipped 13**（candidate前後不変、元XML260本、提出2文書SHA・ログSHA・XMLハッシュを`bundle-e191-final-1.txt`へ束縛）。skip13は合格に含めない（`skip-breakdown.txt`）。詳細は検証記録。
- **独立パトロール（Ember×3・読取専用・新規セッション）**: 村人永続ジャーナル、料理AI、宴会の3レーンすべて **P0=0 / P1=0**。指摘P2修正後の再確認も全レーンP0=0/P1=0/P2=0。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 既存正本のみで新操作ジャーナル未初期化の環境移行（Villager購入注文DBは初回作成）、Villagerサービス実Bukkit結合テスト・TOCTOU残余、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

## 受付8ecaa77c 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付8ecaa77c（実行ID `e191-final-1`）の独立静的再監査で返却保留。料理AI・宴会は解消確認済み。村人の条件付きP1 2点（独立パトロール2体でも再現確認）を修正し、全8モジュール再実行・独立パトロール・Dot再提出を行う。統合・CLOSED・ライブ・本番は別承認。

### 村人／DB欠落と真正初回の区別・通常起動と初期化の分離
- `VillagerPurchaseJournal`: 通常起動の`openExisting`はDBを一切作成しない（SQLite `mode=rw`等で既存ファイルのみ接続）。marker・DB内generation/schema version・`table_info`・`integrity_check`全行・WAL/SHM孤立等を検証し、欠落・不明・別世代・別schema・破損・権限不明は空作成・上書きせずfail-closedで原本保全。
- 初期化は`initializeNew`へ分離し、DB・marker・`-wal`/`-shm`がすべて確実に不在で真正初回を独立証明できる場合のみ、同一generation tokenをDB metaとmarkerへ耐久記録して作成。通常起動から自動作成しない。`FuguVillagerBridgePlugin`/`VillagerPurchaseService`は起動時にopenExisting→（証明済み真正初回のみ）initializeNewの順に明示分離し、既存DB欠落・不明時は購入サービスをfail-closed（ジャーナルなし）として原本/関連取引を保全。
- テスト: 注文作成後のDB消失（marker残存）で再起動しても空DBを作らず既存bytes不変・課金/再受付なし、別世代/schema不一致・破損・孤立WAL/SHM・権限不明でfail-closed、真正初回のみ作成＋marker/meta一致、正常再起動で既存非終端注文が復元されることを検証。

### 村人／COMPLETED保存失敗時の表示・副作用
- `VillagerPurchaseJournal`: 配布済み・記録照合待ちを区別できるよう`delivered_at_ms`（または同等の非終端状態）を追加。起動時復元は引き続き非終端として該当プレイヤーをブロックし、自動再配送・自動返金・自動COMPLETEDなし。terminal遷移不変性を維持。
- `VillagerPurchaseService`: 全6課金経路（固定/ポーション/料理/バニラ/屋台交換/コンパニオン数量）で、配送後に配布済み保留を耐久記録→COMPLETED耐久記録に成功した場合のみ、取引ログ・評判・日次進捗・`afterSuccessfulTrade`・成功通知・サウンド・refresh・Companion成功応答を実行。COMPLETED保存失敗時は成功扱いを一切継続せず、「配布済み・記録照合待ち」固定文言で保留し、inFlight維持・自動再送/返金なし。取引ログ/バニラ取引調整が配送前に記録される経路も完了成功後へ移動。
- 回帰テスト: COMPLETED保存失敗を注入し、全6経路で成功メッセージ/Companion成功応答/評判/日次進捗/取引ログ/サウンドが不実行、配布済み保留文言、inFlight維持、再起動後もブロック・自動再配送/返金なし、journal原本/状態保全を検証。

### 実装・検証結果（2026-12-20）
- **DB欠落と真正初回の区別**: `VillagerPurchaseJournal`のコンストラクタ/`openExisting`は一切DBを作成せず、NOFOLLOW三態でDB・marker正規ファイル／-wal・-shm不在を確認後、`mode=ro`+`query_only`でuser_version=2・journal_mode=wal・table_info/表/索引完全一致・integrity_check全行ok・meta単一行＝marker generationを検証。欠落・破損・marker欠落/不一致・別世代・旧schema・孤立wal/shmは例外で原本不変・fail-closed。`initializeNew`は4ファイル全不在の真正初回のみ、DDL/meta/世代tokenを耐久commit→marker CREATE_NEW/force/読戻し→再検証。Plugin/ServiceはopenExisting→真正初回のみinitializeNew、それ以外はnullで購入fail-closed、起動時pending復元はopenExisting成功時のみ。
- **COMPLETED保存失敗時の表示・副作用**: スキーマv2に`delivered_at_ms`を追加し、CHARGE_CONFIRMEDのまま非終端「配布済み・記録照合待ち」を区別（`markDeliveredPending`、初回stamp冪等保持、再起動復元でブロック）。全6課金経路で配送後`runDeliveredCompletionSequence`（配布済み保留→COMPLETEDの両耐久記録成功時のみ取引ログ・評判・日次進捗・afterSuccessfulTrade/uses・成功通知・サウンド・refresh・Companion成功応答を一度だけ実行）へ統一。失敗/例外時は固定保留文言のみ（Companionは成功応答にしない）でinFlight維持、自動再配送・自動返金なし。バニラ/交換の配送前取引ログ・uses調整も完了成功後へ移動。
- **単体テスト**: 実行ID `8eca-final-1` で全8モジュールを`--rerun-tasks`実行（全8`:test`実行・UP-TO-DATEなし）。**2,523 tests / failures 0 / errors 0 / skipped 13**（candidate前後不変、元XML260本、提出2文書SHA・ログSHA・XMLハッシュを`bundle-8eca-final-1.txt`へ束縛）。skip13は合格に含めない（`skip-breakdown.txt`）。
- **独立パトロール（Ember×3＋Savant×1・読取専用・新規セッション）**: DB初期化分離、COMPLETED失敗時配布済み保留、回帰経路、クロスチェックの全4体で **P0=0 / P1=0**（SavantクロスチェックはP2=0、他3体は残置P2のみ）。残置は検証記録§7（運用復旧手順、手動照合手段、成功副作用の再呼出し非冪等、余分view/trigger/index未検出、実Bukkit結合なし等）。
- **残置・未確認**: 破損/孤立wal/shm・世代不一致時の運用復旧手順、delivered-pending/REFUND_PENDINGの手動照合手段・無期限ブロック、COMPLETED済み再コールバックの副作用再実行可能性、delivered-pending記録自体の失敗時はDB上未配布と区別不能、余分view/trigger/index未検証・検証後TOCTOU、実Bukkitサービス結合テストなし、既存環境の初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

## 受付bf019c00 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付bf019c00（実行ID `8eca-final-1`）の独立静的再監査で返却保留。料理AI・宴会・COMPLETED失敗時の副作用停止は解消確認済み。村人の条件付きP1 2点を修正し、全8モジュール再実行・独立パトロール・Dot再提出を行う。統合・CLOSED・ライブ・本番は別承認。

### 村人／全不在時の初回判定と運営承認の分離
- `VillagerPurchaseJournal`/`FuguVillagerBridgePlugin`/`VillagerPurchaseService`: 通常起動の`openExisting`はDBへ一切書かず、DB・marker・-wal・-shmがすべて不在でも購入fail-closed（空台帳を作成しない）。初期化は独立した初回証明または運営の明示承認に分離する。運営承認は一度限りの承認トークンファイル（例 `purchase-orders.init-approval`、内容検証・DB等全不在確認・initializeNew成功後に消費/削除、既存DBありでは未消費）等で明示し、通常起動や自動作成から呼ばない。全不在が稼働済みフォルダの全欠落/空保存先切替と区別できない場合は購入停止・原本保全・承認済み復旧/元取引照合へ。
- テスト: 全4ファイル不在・承認なしで空DBを作らずfail-closed・課金なし、承認トークンありの全不在のみinitializeNew成功＋token消費＋marker/meta一致、全不在への再起動（承認なし）で再度fail-closed、通常の既存DB再起動・起動時pending復元維持。

### 村人／起動後世代境界とschema厳格検証
- `VillagerPurchaseJournal`: 起動時`openExisting`の完全schema検証を強化し、必須table/indexの定義SQL完全一致・余分なindex/view/trigger/tableの不存在・user_version/journal_mode/integrity全行/meta generationを検証する。
- 通常処理の各操作（読取・書込）は、操作と同じ接続・トランザクション内で起動時に確定したgeneration tokenとDB metaを照合し、稼働中の別世代置換/欠落/不一致を検出したら書込み・返金・遷移・課金をせずfail-closedで原本保全。書込みは`BEGIN IMMEDIATE`等の同一トランザクション内で世代確認→更新→commitを行う。marker側の世代も操作前後で確認する。
- テスト: 起動後に別世代DBへ置換/DB meta世代改変/欠落させた場合、次の操作がfail-closedし原本・残高・注文状態を変更しないこと、余分view/trigger/index・index定義改変・table_info不一致を起動時に拒否すること、正常操作が引き続き成功することを検証。

### 実装・検証結果（2026-12-20）
- **全不在時の初回判定と運営承認**: 通常起動`openExisting`はDB・marker・WAL・SHM全不在でも作成せずfail-closed。`VillagerPurchaseService`既定ctor/Pluginから自動`initializeNew`呼出しを廃止。運営承認ファイル`purchase-orders.init-approval`（NOFOLLOW通常ファイル・固定トークン完全一致、symlink/ディレクトリ/不明拒否）を必須とし、PluginはopenExisting失敗＋4ファイル全不在＋承認有効時のみ`initializeNew`を実行。成功・再検証後に承認を消費/削除、既存DB時は未消費、失敗時は原本・承認不変。承認なし全不在は購入fail-closed。
- **起動後世代境界とschema厳格検証**: `openExisting`で`sqlite_master`全体（両table定義SQL完全一致、view/trigger/余分table/index拒否、必須indexのSQL・index_info・index_list(unique/origin/partial)・PK/UNIQUE autoindex完全集合）、`table_info`完全一致、user_version/journal_mode/integrity全行/meta=markerを検証。全操作を同一接続・同一トランザクションに統一（read=`BEGIN`、write=`BEGIN IMMEDIATE`）し、marker前照合→作業前meta世代照合→操作→COMMIT前meta再照合→COMMIT→marker後照合、例外時rollback/close。起動後の別世代DB/世代meta改変/DB欠落/marker改変でfail-closedし原本・状態不変。
- **単体テスト**: 実行ID `bf01-final-1` で全8モジュールを`--rerun-tasks`実行（全8`:test`実行・UP-TO-DATEなし）。**2,535 tests / failures 0 / errors 0 / skipped 14**（candidate前後不変、元XML260本、提出2文書SHA・ログSHA・XMLハッシュを`bundle-bf01-final-1.txt`へ束縛）。skip14はheadless ItemStack/codec/Registry制約・symlink作成不可環境によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- **独立パトロール（Ember×3＋Savant×1・読取専用・新規セッション）**: 承認初期化、schema/世代境界、回帰、クロスチェックの全4体で **P0=0 / P1=0**（新規P2なし、残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 承認初期化の部分失敗（孤児DB/marker・未消費承認）は手動復旧、稼働中の同一generation tokenを持つ別DB差替え/schema・wal/shm差込みはファイル同一性未保持で限界、COMMIT後marker検査失敗は書込み成功後に失敗返却、marker/承認親ディレクトリfsyncなし、`-journal`は全不在判定に未包含、承認トークンは固定公開値、delivered-pending/REFUND_PENDING手動照合手段なし・無期限ブロック、COMPLETED済み再コールバックの副作用再実行可能性、delivered-pending記録自体の失敗時はDB上未配布と区別不能、実Bukkitサービス結合テストなし、既存環境の初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

## 受付25e9f50a 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付25e9f50a（実行ID `bf01-final-1`）の独立静的再監査で返却保留。承認なし全不在のfail-closedと操作内世代照合は改善確認済み。以下の条件付きP1 2点を修正し、全8モジュール再実行・独立パトロール・Dot再提出を行う。統合・CLOSED・ライブ・本番は別承認。

### 村人／初期化承認の耐久消費と旧承認再利用防止
- `VillagerPurchaseJournal`/`FuguVillagerBridgePlugin`: 承認ファイルを環境（正規化DBパス/データフォルダ）・用途・一度限りのnonceへ結び付け、初期化の途中状態をDB metaで管理する。DB/marker作成→独立した耐久消費台帳（環境・用途・generation・nonceハッシュをCREATE_NEW/force/読戻しで記録）→DB metaの消費済み確定→承認削除の順にし、`openExisting`はDB meta消費済み・消費台帳・marker generation・環境/用途/nonceの完全一致を必須とする。
- 消費未確定・途中失敗のDB/markerは通常起動で開かず購入停止（fail-closed）、旧承認を通常起動や復旧で初回承認として再利用しない。承認なし/不正/環境不一致/消費台帳欠落・不一致は原本保全。テストで消費失敗注入→次回openExisting拒否・購入停止、途中状態からの旧承認再利用拒否、環境/用途/nonce不一致拒否、正常初回のみ成功・承認/消費台帳耐久確認を検証。

### 村人／屋台交換の材料返却義務の耐久化とCOMMIT後失敗の区別
- `VillagerPurchaseJournal`: 屋台交換の預かり材料内容（シリアライズ）と未返却の権利を注文へ耐久保存し、返却状態（未返却/返却確認済み等）を管理するスキーマへ更新。未課金拒否時は終端REJECTED確定前に「返却保留（非終端）」を耐久記録→材料返却→返却確認記録→REJECTED terminalの順とする。返却失敗・例外・照合不能は非終端保留のまま該当プレイヤーをブロックし、再起動後も自動再付与せず同じ注文で照合する。返金を伴う経路でも材料返却義務・確認状態を注文に結び付け、terminal/解除条件と連動させる。
- `VillagerPurchaseJournal.inTransaction`: COMMIT成立後のmarker検査失敗等を「書込み前拒否＝原本・状態不変」と区別し、COMMIT成立済みかもしれない専用例外/結果で呼出し側へ伝える。サービスはこれを未変更扱いせず保留・照合待ちにし、推測再送/返金/再付与をしない。書込み前拒否は従来どおりrollback/原本不変。
- テスト: 材料内容・返却義務の耐久保存/再起動復元、未課金拒否で返却保留→返却→terminal、返却失敗/例外/返却確認後marker検査失敗（COMMIT済み）で返却処理が失われないこと・再起動後ブロック・自動再付与なし・二重返却なし、COMMIT前拒否とCOMMIT後失敗の区別を検証。

### 実装・検証結果（2026-12-20）
- **初期化承認の耐久消費**: 承認V2（`FUGU_VILLAGER_PURCHASE_INIT_V2`＋`environment=<正規化DBパス>`＋`purpose=purchase-journal-init-v1`＋正規UUID`nonce`）へ変更し、旧V1/環境・用途・nonce不一致/symlinkを拒否。DB metaを`PENDING`→独立消費台帳`purchase-orders.init-consumed`（CREATE_NEW/force/読戻し、environment/purpose/generation/nonceハッシュ）→meta `CONSUMED`耐久commit→再検証→承認削除の順にし、`openExisting`はCONSUMED・台帳・marker generation・environment/purpose/nonceハッシュ完全一致を必須化。台帳/meta消費/承認削除の故障注入で次回openExisting拒否・購入停止、既存DBでは承認未消費を確認。WAL/SHMは自プロセス読取残渣のみcheckpoint/清掃し、既存非空/ゴミsidecarは拒否・保全。
- **屋台材料返却義務とCOMMIT後失敗**: schema v3で`consumed_materials_snapshot`（ItemStack.serializeAsBytes→Base64 JSON）＋`material_return_state`（NONE/PENDING_RETURN/RETURN_CONFIRMED/CONSUMED_DELIVERED）を追加。barter PREPAREDに材料snapshot＋PENDING_RETURNを耐久保存し、未課金拒否は返却保留→物理返却→確認→REJECTEDの順、返金系も返却確認とterminalを連動。`inTransaction`はCOMMIT成立後/曖昧失敗を`JournalCommitUnknownException(committed=true)`で区別し、サービス全6経路でhold。`ensurePrepared`はCOMMIT不明時に同一recordをorderId/chargeKeyで読戻し/最大3回冪等再投入し、耐久確認できる場合のみ成功。`returnToPlayer`は返却不能/部分返却/ドロップnullを例外化し、`materialReturnAttempted`で二重返却を防止。故障注入テストで未コミット時の同一record再投入・再起動復元、COMMIT後marker失敗時の読戻し、確認不能時holdを検証。
- **単体テスト**: 実行ID `25e9-final-1` で全8モジュールを`--rerun-tasks`実行（全8`:test`実行・UP-TO-DATEなし）。**2,553 tests / failures 0 / errors 0 / skipped 16**（candidate前後不変、元XML261本、提出2文書SHA・ログSHA・XMLハッシュを`bundle-25e9-final-1.txt`へ束縛）。skip16はheadless ItemStack/codec/Registry制約・symlink作成不可環境のAssumptionで合格に含めない（`skip-breakdown.txt`）。
- **独立パトロール（Ember×3＋Savant×1・読取専用・新規セッション）**: 承認初期化、材料返却、回帰、クロスチェックの全4体で **P0=0 / P1=0**（新規P1なし、残置P2/P3のみ）。途中指摘P1（PREPARED COMMIT不明時のsnapshot消失）とP2（returnToPlayer無言成功）を修正し、同レーン再確認 **P0=0 / P1=0 / P2=0**、Savant再確認もP0=0/P1=0（残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 全消去後に旧承認と台帳ごと戻す原理的限界、台帳/marker親dir fsyncなし、meta/台帳個別改ざんテスト一部未実施、物理返却中の部分進捗永続化・offline drop despawn・返却確認済み再試行の二重化防止ガード、`samePreparedIdentity`のstate非比較（新規UUIDで現状実害なし）、`transitionToRefundPending`同一key再試行の返却再実行余地（現状経路なし）、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、既存v2 DB移行なし（未配備前提）、コイン0品物のみ交換は対象外、実Bukkit結合なし、既存環境初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

## 受付9c895062 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付9c895062（実行ID `25e9-final-1`）の独立静的再監査で返却保留。承認消費の耐久化・旧順序修正は改善確認済み。以下の条件付きP1 2点を修正し、全8モジュール再実行・独立パトロール・Dot再提出を行う。統合・CLOSED・ライブ・本番は別承認。

### 屋台交換／物理変更前の耐久記録と取得状態
- `VillagerPurchaseService`/`VillagerPurchaseJournal`: 屋台交換材料の現物変更（インベントリ除去）より前に、注文ID・所有者・材料明細（計画/対象ItemStack内容）を耐久記録し、材料取得状態（未取得/取得保留/取得済み/不明）を保存する。記録失敗・COMMIT不明未解決時は現物を動かさない。
- 物理除去成功後に実際の消費内容と取得済み状態を耐久更新してから課金へ進む。更新失敗・例外・途中中断は取得不明として保留し、再起動後も同じ注文でブロック・自動返却/再課金/推測補償なし。明示的に未取得と確定した場合のみ安全に終了/解放。schema更新・既存完全検証/世代照合/テスト整合。
- テスト: 除去前PREPARED(未取得)が耐久保存され記録不能なら現物不動、除去後取得済み更新失敗/COMMIT不明で保留・再起動後block・自動返却なし、取得不明状態が通常起動で復元されないこと、既存返却義務/終端ガード回帰。

### 屋台交換／返却確認を本人受領または耐久クレーム権に限定
- `VillagerPurchaseService.returnToPlayer`: インベントリへ全量収納できた場合（本人オンライン＋完全収納確認）のみ本人受領として返却確認へ進む。収納不可・溢れ・オフライン・world不明・ドロップnull等で地面へ置いただけの場合をRETURN_CONFIRMEDにしない。返却できない材料は注文の耐久スナップショット/未確認義務として保留し、同じ注文の照合まで再受付ブロック・自動再付与なし。部分返却が生じ得る場合は受領済み/未確認の残数を混同しない（部分返却を避ける事前検証または残数の耐久管理）。
- テスト: 全量収納成功時のみ返却確認、溢れ/オフライン/world不明/ドロップ不能時は確認記録へ進まず保留・自動再付与なし、既存正常系・二重返却防止・終端ガード維持。

### 実装・検証結果（2026-12-20）
- **物理変更前の耐久記録と取得状態**: schema v4（CHECK拡張、table_info/index不変、旧schema fail-closed・無移行）に`NOT_ACQUIRED`/`ACQUISITION_PENDING`/`ACQUISITION_UNKNOWN`/`ACQUIRED_PENDING_RETURN`等を追加。課金barterは除去前に計画材料snapshot＋`ACQUISITION_PENDING`のPREPAREDを耐久作成し、記録失敗/COMMIT不明未解決なら現物不動。除去例外は`ACQUISITION_UNKNOWN`保留、明示的空除去のみ`NOT_ACQUIRED`→REJECTED、除去成功後は実consumed snapshot＋`ACQUIRED_PENDING_RETURN`を耐久更新してから課金。更新失敗/COMMIT不明は課金せず保留し再起動後もblock・自動返却/再課金なし。コイン0品物のみ交換`settleItemOnly`も同一の除去前PREPARED/取得状態耐久化→no-charge確認→配送→CONSUMED_DELIVERED→delivered-pending→COMPLETEDの順に統一し、失敗時は材料義務保持・自動返却/返金/再配送なし。`markAcquisitionUnknown`はNOT_ACQUIRED/終端行を書き換えず未取得証明を保持。
- **本人完全受領時のみ返却確認**: `attemptReturnToPlayer`/`canFitAllMaterials`を分離し、オンライン＋world/location既知＋全量fit事前検証＋全addItem leftover空の場合のみ返却確認。地面ドロップは一切使わず確認にしない。オフライン/溢れ/world不明/部分失敗時は未確認残数を`recordUnconfirmedMaterialRemainder`で耐久snapshotへ狭窄し、ACQUIRED_PENDING_RETURNのままblock・終端拒否・自動再付与なし（部分受領済み分は残数から除外し二重付与しない）。
- **単体テスト**: 実行ID `9c89-final-1` で全8モジュールを`--rerun-tasks`実行（全8`:test`実行・UP-TO-DATEなし）。**2,564 tests / failures 0 / errors 0 / skipped 16**（candidate前後不変、元XML261本、提出2文書SHA・ログSHA・XMLハッシュを`bundle-9c89-final-1.txt`へ束縛）。skip16はheadless ItemStack/codec/Registry制約・symlink作成不可環境のAssumptionで合格に含めない（`skip-breakdown.txt`）。
- **独立パトロール（Ember×3＋Savant×1・読取専用・新規セッション）**: 取得前耐久化、返却確認、回帰、クロスチェックの全4体で **P0=0 / P1=0**（新規P1なし、残置P2/P3のみ）。途中指摘P1（コイン0交換の耐久化漏れ）とP2（NOT_ACQUIRED上書き）を修正し、Ember再確認 **P0=0 / P1=0 / P2=0**、Savant再確認 **P0=0 / P1=0**（残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 物理付与後〜RETURN_CONFIRMED/残数書込失敗時は旧snapshot維持で照合時に在庫突合が必要（自動再付与なし）、addItem例外/null leftover/実配線の直接テストなし、返却確認済み再試行の二重化防止ガードは現状自動経路なし、返却不能時のコイン返金も保留され自動再開なし、`PENDING_RETURN`はv4で実質到達不能（v3互換読取のみ）、v3 DB移行なし、全消去後に旧承認を台帳ごと戻す原理的限界、親dir fsyncなし、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、実Bukkit結合・既存環境初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

## 受付318939f2 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付318939f2（実行ID `9c89-final-1`）の独立静的再監査で保留。前回指摘（除去前PREPARED・地面ドロップ不使用）は改善確認済み。残る条件付きP1（本人在庫`addItem`全量成功からプレイヤー側耐久保存・読戻しを確認せずSQLite RETURN_CONFIRMEDへ進み、在庫が旧状態へ戻ると返却債務を追えない。部分成功残数縮小も未保存成功分を除外し、例外時の不明範囲も保持できていない）へ対応する。統合・CLOSED・ライブ・本番は別承認。

### 返却確認境界の安全化（自動返却を実受領扱いしない）
- `VillagerPurchaseService`/`VillagerPurchaseJournal`: Bukkitのメモリ在庫`addItem`成功だけを本人の耐久受領とみなさず、RETURN_CONFIRMEDへ自動遷移しない。返却が必要な注文は、同一注文・所有者・材料明細（全量、未確認範囲を確定除外しない）を耐久スナップショットとして保持した非終端の本人専用未受領クレーム状態（例 `ACQUIRED_PENDING_RETURN`＋固定理由 `material_return_unconfirmed`）で保留する。自動で地面ドロップ/在庫付与/残数縮小/自動再付与/自動返金再開をせず、再受付をブロックする。
- 本人への返却を確定できるのは、同一注文に紐付いたプレイヤー側の耐久保存・読戻し確認が得られた場合のみとし、現行実装ではその権威確認手段がないため自動確定しない。保留メッセージは「返却完了」ではなく「返却照合待ち」と明示。ログ・固定理由・例外型のみで識別子を出さない。
- コイン返金を伴うbarter経路では、コイン返金の成否記録と材料未返却義務を混同せず、材料未確認の間は終端/解除しない（返金再送・推測補償なし）。既存の有料/コイン0取得前PREPARED、取得不明hold、終端ガード、承認V2、世代照合を維持。
- テスト: 返却経路で在庫addItemを呼んでもRETURN_CONFIRMED/終端/部分残数縮小へ進まず、全量スナップショット保持の非終端・再起動後block・自動再付与/二重返却なし、保留文言が返却完了を主張しないこと、コイン返金成否と材料保留の分離、既存取得前耐久/回帰を検証。テスト用ヘルパー/実SQLiteで固定し実Bukkit不可は明記。

### 実装・検証結果（2026-12-20）
- **返却保留方式**: 本番barter返却経路から在庫addItem・地面ドロップ・部分残数縮小・RETURN_CONFIRMED自動更新を除去。未課金拒否・オフライン/村人消失/枠変更の返金系すべてで、材料は全量スナップショットを変更せず`ACQUIRED_PENDING_RETURN`＋固定理由`material_return_unconfirmed`の非終端・本人専用未受領クレームとして保留し、再受付block・終端拒否・再起動後復元（登録のみ）・自動再付与/二重返却なし。文言は「材料の返却は照合待ちです」で返却完了を主張しない。`confirmMaterialReturn`/`recordUnconfirmedMaterialRemainder`を削除し旧行は読取互換のみ（schema v4維持）。コイン返金はREFUND_PENDING→投稿→CONFIRMEDの順を維持しつつ材料未確認のため終端/解除せず、再起動時に自動再送・推測補償なし。
- **単体テスト**: 実行ID `3189-final-1` で全8モジュールを`--rerun-tasks`実行（全8`:test`実行・UP-TO-DATEなし）。**2,566 tests / failures 0 / errors 0 / skipped 16**（candidate前後不変、元XML261本、提出2文書SHA・ログSHA・XMLハッシュを`bundle-3189-final-1.txt`へ束縛）。skip16はheadless ItemStack/codec/Registry制約・symlink作成不可環境のAssumptionで合格に含めない（`skip-breakdown.txt`）。
- **独立パトロール（Ember×3＋Savant×1・読取専用・新規セッション）**: 返却保留、返金/終端分離、回帰、クロスチェックの全4体で **P0=0 / P1=0**（新規P0/P1なし、残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 実Bukkit結合テストなし（返却経路にaddItemがないことは静的確認のみ）、手動照合・解除コマンドなしで保留注文は無期限ブロック、保留中再受付時は「交換処理中です…」のみで照合待ちを伝えない（`MATERIAL_RETURN_UNCONFIRMED_MESSAGE`/`canFitAllMaterials`/`markAcquisitionPending`は本番未使用）、barter返金は終端拒否で常時UNKNOWN化しコイン返金済み表示分岐が本番到達不能・理由列だけではコイン確定を判別不可（通貨側冪等キー照合依存）、`beginMaterialReturn`等のstateガード未保証・冪等再試行で材料終端ガード再評価なし・legacy `PENDING_RETURN`/`RETURN_CONFIRMED`読取テストなし、ログにorderId/DBパスを含む、全消去後の旧承認復元限界、親dir fsyncなし、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、既存環境初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

## 受付d62765a7 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了、Dot再提出）

受付d62765a7（実行ID `3189-final-1`）の独立静的再監査で保留。材料の返却を在庫への反映だけで確定しなくなった点は改善確認済み。残る条件付きP1は商品側の受領と材料債務消込、返金確定と注文終端の混同、旧材料状態の流用禁止、案内・証跡。提出候補は村人の通常窓口とCompanion窓口の新規購入を受付前停止する。本人決定（08:03 JST）で候補の停止対象に共通装備の新規見積・購入も含める。既存注文の復旧は対象外。本番反映は未承認。統合・CLOSED・ライブ・本番は別承認。

### 07:08版 静的監査による訂正（返却・統合保留）
- 材料返却については本節と今回の新版対応が旧版の仕様（§16を含む在庫反映だけでの返却確定・部分残数縮小）に優先する。新版候補は返却が必要な注文の全量スナップショットを保持し、自動配送・地面ドロップ・残数縮小をしない。これは本人用の保留記録であり、受取済み・自力で受取可能・復旧済みを意味しない。旧バージョンのRETURN_CONFIRMED・既に縮めた残数は、同じ本人への耐久引渡しの証明として流用しない。
- **商品引渡し／P1**: 有料・0コインの両方で、商品を在庫へ追加、または足元に落としただけでは受領を確定しない（`VillagerPurchaseService.java:1895–1931, 2116–2136, 2175–2184`）。同じ注文・所有者・商品内容について本人側の耐久な受領、または同等の権威ある既得権を照合できるまで、商品を終端済みとせず、元の材料明細・決済状態・既得権を非終端で保つ。床落ち・保存前の終了・読戻し不明を成功扱いしない。二重補償を招く自動再配布・再返却・再課金は禁止。根拠がない現候補の新規受付は材料除去・徴収の前で閉じる。
- **返金・復旧**: コイン決済側の確定と材料保留は同一注文の別の耐久状態とする。既存キー・金額・同じ所有者に結び付く権威照合を保存可能にし、材料未確認による終端拒否をコイン未返金と混同しない。固定キーの照合不能なら未確認のまま。自動再送・自動解除なし。未対応で詰まる通常経路は受付前停止、既存保留は保全。復旧を開く場合は本人・注文・材料商品明細・決済の照合ができる個別承認済み手順が先。管理者権限や保護範囲を推測で広げない。
- **案内・検証**: 再受付時にも「材料の返却は照合待ち」と、確定／不明の区別を表示し、識別子・内部パスを公開しない。候補は検証束のファイルSHA付き作業ツリー、Git HEAD単独ではない。既存単体結果を実Bukkit・実際の受領・復旧・配備・統合・CLOSEDの証明にしない。文書保存だけで実装の不備が解消したとは扱わない。

### 実装方針（村人／Companion入口と共通装備の新規見積・購入を受付前停止）
- `VillagerPurchaseService.tryBuy` と `tryCompanionBuy` の入口で、すべての新規購入（固定商人・ポーション・料理道具・装備・バニラ・有料/0コインバーター、Companion購入を含む）を、inFlight・在庫予約・材料除去・注文PREPARED・課金送信の前に固定文言で拒否する。受理不能のため商品の在庫追加・地面ドロップ・COMPLETEDへの新規遷移は発生しない。`ShopCompanionBridge`のstrict装備・quote発行も同ゲートで停止する。
- 共通装備サービス `TraderEquipmentService`（`EquipmentOrderCoordinator`）の公開（本番）コンストラクタは受付ゲート常時有効とし、`createEquipmentQuoteAsync`/`commitEquipmentPurchaseAsync` を worker・store・quote消費・order作成・Core課金/配送の前に `PURCHASES_DISABLED` で拒否する。呼出元（Combat/Cooking/Fishing/Lounge/Market/TV等）に依存せず共通境界で停止する。既存装備注文の `recoverPendingOnStartupAsync` は新規ゲートで遮断せず、個別の権威照合結果に従う。既存Phase A–Eテスト専用のpackage-privateコンストラクタのみゲート無効（本番呼出なし）。
- `VillagerPurchaseJournal`の既存非終端注文・保留は起動時に従来どおり登録のみで保全し、自動配送/ドロップ/終端/返却/返金再送をしない。装備コーディネータの起動時回復は別耐久台帳・mailbox権利を持つ既存経路であり本ゲートの対象外（新規装備購入・quote発行はゲートで停止）。旧RETURN_CONFIRMED・縮小残数は同じ本人への耐久引渡し証明に流用せず、確定扱いしない。
- スキーマv5でコイン返金確定を材料保留と別の耐久列（`coin_refund_confirmed_at_ms`・`coin_refund_confirmation_key`）へ保存し、REFUND_PENDINGの固定キー・金額・注文/所有者に結び付けて冪等記録する。コイン返金CONFIRMED後に材料未確認でREFUNDED終端が拒否されてもコールバック/通知をコイン未返金と混同せず確定として扱う。固定キー照合不能・記録失敗・COMMIT不明はUNKNOWNのまま保留。v4以前はfail-closed・原本保全・移行なし。
- 再受付案内は固定文言で「材料の返却は照合待ち」とコイン返金の確定/不明等を区別し、注文ID・プレイヤーID・内部パスを表示しない。新規受付停止中も固定文言。
- テスト: 全入口（`tryBuy`全種別・`tryCompanionBuy`）が副作用前に拒否され課金/除去/配送/ジャーナル作成0、既存保留の復元block・自動処理なし、v5コイン確定の別保存と固定キー/金額/所有者照合・冪等・再起動保持・材料保留中の終端拒否でもコイン確定表示、v4 fail-closed原本保全、文言の照合待ち/確定・不明/非識別子、旧RETURN_CONFIRMED非流用を実SQLite/ヘルパーで検証。実Bukkit/実受領/復旧は未検証として明記。

### 実装・検証結果（2026-12-20）
- **村人／Companion入口と共通装備の受付前停止**: `VillagerPurchaseService.tryBuy`/`tryCompanionBuy`の先頭に常時閉ゲートを置き、全種別（固定商人・ポーション・料理道具・装備・バニラ・有料/0コインバーター、Companion数量購入）をinFlight・在庫予約・材料除去・PREPARED・課金・配送・COMPLETED前に固定文言で拒否。`ShopCompanionBridge`の`handleBuy`/`handleEquipmentBuy`/`ensureEquipmentState`（strict装備コミット・quote発行）もゲートし、ブリッジから`EquipmentOrderCoordinator`への直接呼びを削除。`VillagerPurchaseService`のprivate装備経路にも防御ゲート。共通装備サービスでは`EquipmentOrderCoordinator`の公開（本番）コンストラクタを常時ゲート有効とし、`createEquipmentQuoteAsync`/`commitEquipmentPurchaseAsync`をworker・store・quote消費・order作成・Core課金/配送前に`PURCHASES_DISABLED`で拒否（provider build・token発行・ops実行0をテスト）。既存装備注文の`recoverPendingOnStartupAsync`は非ゲートでゲートで遮断せず、保存済み単体記録では対象既存注文の回復とMANUAL_REVIEWの非変更を確認。実機の回復成功は未確認。`VillagerPurchaseJournal`の既存保留は起動時登録のみで保全。
- **コイン返金確定の別耐久状態**: schema v5（末尾2列`coin_refund_confirmed_at_ms`/`coin_refund_confirmation_key`、DDL/table_info/sqlite_master/INSERT/mapOrder更新、index cid不変、v4以前fail-closed・原本保全・移行なし）。`markCoinRefundConfirmed(orderId, playerUuid, refundKey, refundPriceMinor, confirmedAtMs)`は注文・所有者・REFUND_PENDING・固定refund_key・金額をSQL条件で束縛し、同一内容のみ冪等（初回時刻保持）。state/reason/material_return_stateは変更しない。`isCoinRefundConfirmed()`は所有者非空・キー一致・金額/時刻存在を必須化。旧`RETURN_CONFIRMED`は読取互換のみで`blocksTerminalTransition()`により終端拒否。返金投稿CONFIRMED時はコイン確定を先に耐久記録→REFUNDED終端を試行し、材料義務/取得不明による終端拒否時のみコイン側CONFIRMED（材料は非終端保留）、記録失敗・COMMIT不明・非材料終端失敗の目標扱いはUNKNOWN。現行の判定範囲は335行直後の「返金の現行実装差」を優先する。自動再送/自動解除なし。新規ログは固定理由・例外型のみ。
- **再受付案内**: 保留なし/材料取得不明/材料返却（コイン返金確定・不明・コイン0）/旧RETURN_CONFIRMED（確定扱いせず）/その他保留を固定文言で区別。複数保留混在時は確定・不明・取得不明・旧記録を同時表示し、材料関連保留がある限り「材料の返却は照合待ち」を含める。注文ID・player UUID・DBパス等の識別子は含めない。
- **単体テスト**: 対象テスト `unit-tests-ba5b-targeted-2.log` は villager **306 tests / failures 0 / errors 0 / skipped 3**（skipはsymlink不可・headless ItemStack 2件で合格に含めない）。最終束縛は実行ID `ba5b-final-1` で全8モジュールを`--rerun-tasks`実行し、**2,592 tests / failures 0 / errors 0 / skipped 16 / 元XML262本**（candidate前後不変、`bundle-ba5b-final-1.txt`に実行前後manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip16は合格に含めない（`skip-breakdown.txt`）。
- **独立パトロール（Ember×3＋Savant×1＋追加ゲート確認・読取専用・新規セッション）**: ゲート担当は初回にP1 1件（Companion V2装備strict購入・quote発行の迂回）とP2 2件を指摘し、返金/回帰/クロスチェック担当は初回P0=0/P1=0（残置P2/P3のみ）。指摘修正（ShopCompanionBridgeゲート・混在文言集約）後のゲート再確認は **P0=0 / P1=0**（残置P2はコイン0次元の一部混在表示のみ）。共通装備ゲート追加パトロールは **P0=0 / P1=0 / P2=2**（公開ctor経由テスト未到達→公開ctor経由テストへ修正、テスト用seamは同package呼出可能だが本番呼出なし）。記載は提出側パトロールの結果。今回の独立静的判定は別紙、実機・統合検証とは区別する。
- **残置・未確認**: 実Bukkitでの本人受領・復旧・配備は未検証、隔離ライブ2回連続・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。手動照合/解除コマンドなし、`TraderDeliveryService.returnItems`はaddItem＋地面ドロップのまま対象外、既存ログにorderId/DBパスを含む、v4 DB移行なし、コイン確定済み行への再記録はfalse（耐久列残存）・`isCoinRefundConfirmed`はstate/時刻符号非検証、callback結合/markCoin COMMIT不明の直接テストなし、テスト用ゲート無効コンストラクタは同packageから呼出可能（本番呼出なし）、コイン0次元が一部混在表示で隠れる余地、旧PENDING_RETURNは既存snapshotのまま義務化。単体結果を実機・実受領の証明にしない。Dot再提出後の判定は別途記録する。
- 返金の現行実装差：`VillagerPurchaseService.java:3796–3825` は終端失敗理由を特定せず、再読不能時はキャッシュ上の材料義務を参照して既に別途記録済みのコインを確定と表示し得る。これは材料受領・終端・解除・再送許可ではない。コイン0は送金なし。本補記を実装差の説明として優先する。
### 前回受付 ba5b2cabc への対応／今回 c81407d3 の独立再監査（文書のみ・運用未承認）
- 停止確認は村人／Companion入口に加え、公開`TraderEquipmentService`の新規見積・購入も呼出元に依存せず副作用前に拒否する（`EquipmentOrderCoordinator`公開ctor常時ゲート有効・`PURCHASES_DISABLED`）。既存装備注文の回復・権利は新規受付と分け、停止・上書きしない。
- 現行の返金台帳と目標契約を分離する。同じ注文・本人・固定キー・金額で確定の耐久記録が読み戻せるなら返金済み。注文終端や材料義務が未確定でも、それを理由に確定済み返金を未確定に戻さない。照合不明は未確認、再送や自動解除はしない。
- 受入要件：v4以前の原本を開けない場合は状況不明として案内し、保留ゼロや個別返金済みとは表示しない。旧行・保存した材料の照合と復旧は別。静的監査・既存単体ログは実受領、復旧、配備、統合、CLOSEDを証明しない。
### 検証・証跡
- 実行ID `ba5b-final-1` の束縛bundle・最終統合パトロール・Dot再提出結果を検証記録へ記録する。候補は検証束のファイルSHA付き作業ツリーで束縛しGit HEAD単独に依存しない。

08:03 JSTの本人決定は新規受付の停止範囲だけ。候補の公開入口で拒否することを静的に確認し、別経路の既存注文回復は止めない。既存権利の実際の受領・運用復旧・着工・統合・CLOSED・本番反映は本判定の外。

## main 統合・クローズ記録（2026-12-20・追記）

- Dot受付27（`c81407d3…`）返却 `drafts-final2`（本計画書 SHA-256 `E29C3F1867DB74B2B78127AA26714DF596ADFC0029904B8ECC5A6B6FF462B7D6`・設計メモ `6485370A1056D5589C3BC7DA6D77630F6F74D9836349461483DED348FC18FF64`）をコミット `0eac1e49`〜`8c215d78` およびマージコミット `fb912ecd` に無変更保全したうえで、ユーザー最終承認（2026-12-20 15:30 JST「１」）に基づき `merge` リース `lease-c69f13caf261` 取得・`check-main-clean` 確認後に `feat/b271-p0-data-preservation` を `main` へ `--no-ff` 統合（`fb912ecd1d92156cb0a32379ad8c21ad0c125def`）し、本計画書を `CLOSED PASS` とした。
- 統合後検証・残置・未検証範囲の正本は [2026-12-19-B-271-verification.md](../audits/2026-12-19-B-271-verification.md) および [2026-12-19-B-271-patrol-c814-merged.md](../audits/2026-12-19-B-271-patrol-c814-merged.md) を参照。本番サーバー（`26.2 - コピー`）への配備、既存正本のみ環境のジャーナル移行・権威照合手順、および村人/Companion/共通装備の新規購入再開は別承認対象。
