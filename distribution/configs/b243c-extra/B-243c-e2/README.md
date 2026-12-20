# B-243c-e2 外部プラグイン実運用設定（ギミック・運搬・管理倉庫7本）

対象7本は `distribution/manifests/b243c-extra-plugins.json` で `split = B-243c-e2` とされた JAR です。本書は `distribution/configs/b243c-extra/B-243c-e2/` に置いた設定シードの意味をまとめたものです。設定シードは `b243c-extra-stage.ps1` で `plugins/<PluginName>/` へコピーされます（本書と `luckperms-default-permissions.txt` はステージ対象外として `B-243c-e2/` 直下に置きます）。

## 1. 対象7本と設定ファイル

| # | プラグイン | バージョン | 設定シード | 主用途 |
|---|---|---|---|---|
| 1 | BigDoors | 0.1.8.72 | `BigDoors/config.yml` | 巨大可動門・跳ね橋・スライド扉 |
| 2 | WorldEditDisplay | 2.8.1 | `WorldEditDisplay/config.yml` | WorldEdit 選択範囲表示（依存: 既存 `packetevents`） |
| 3 | SignManager | 1.0.1 | なし | コマンド看板・行編集・PAPI 更新（OP 限定） |
| 4 | SimpleCarryOn | 1.0.2 | `SimpleCarryOn/config.yml` | コンテナ／動物／プレイヤー抱っこ運搬 |
| 5 | ChestSorter | 2.1.0-MC26.2 | `ChestSorter/config.yml` | ワンアクション自動整頓 |
| 6 | Simple Enderchest（`Enderchest`） | 1.0.0 | `Enderchest/config.yml` | エンチェス段階拡張倉庫 |
| 7 | OpenInv | 1.5.1 | `OpenInv/config.yml` | OP によるオフラインインベントリ管理閲覧 |

**SignManager は `config.yml` を持ちません。** JAR 同梱は `plugin.yml` と実行時に生成される `signs.yml` のみで、設定を保持するファイルが存在しないため `SignManager/` サブディレクトリは作成しません。制御は権限（下記）と FuguQoL ガードが担い、JAR 本体だけが `plugins/` に配置されます。

## 2. 実運用設定値と Gate 0 確定理由

| プラグイン | 主な設定値 | 変更理由 |
|---|---|---|
| SimpleCarryOn | `update-checker: false`、`pickup-players: true`（肩車 ON）、`allow-spawners: false` / `allow-trial-spawners: false`、`pickup-hostile-mobs: false` | G0-1 確定: コンテナ・動物・肩車 ON、村人3種OFF（`VillagerInABukkit` 一本化）、スポナーOFF（`SilkSpawners_v2` 一本化）。村人3種（`villager` / `wandering_trader` / `zombie_villager`）と Fugu 3D 表示／装飾系8種（`interaction` / `item_display` / `block_display` / `text_display` / `item_frame` / `glow_item_frame` / `painting` / `leash_knot`）を `entities.blacklist` へ追加（JAR 既定10件＋追加11件＝計21件）。ブロック側もスポナー／櫃石／バリア／ベッドロック等8種を `blocks.blacklist` へ追加（JAR 既定17件＋追加8件＝計25件）。 |
| ChestSorter | `sneak-sort.enabled: false`、`middle-click.enabled: true`、`container-types: ["minecraft:hopper"]`、日本語メッセージ | G0-2 確定: 中クリック＋コマンド（`/sc`／`/sp`／`/sortprefs`）ON、Shift+左クリック OFF（建築中の誤爆防止）。ホッパーは既定どおり対象外。 |
| Enderchest | 最大4箱×各3行（27枠）、初期1箱、`limits.enabled: false`、日本語UI | G0-3 確定: 生活職「探検家（`EXPLORER`）」Lv30／Lv60／Lv100 で2／3／4箱へ段階解放（初期27枠→最大108枠）。ダイヤ個数制限は無効化し、解放は `enderchest.boxes.2/3/4` 権限が担います。 |
| BigDoors | `maxDoorSize: 128`、`maxDoorCount: 4`、`maxBlocksToMove: 16`、`maxPowerBlockDistance: 24`、`coolDown: 3`、`powerBlockTypes: [GOLD_BLOCK]` | G0-4 確定: 一般開放・1門128ブロック・1人4門・最大移動16・パワー距離24・CD3秒。保護連携（WorldGuard 等）は全て ON、危険素材15種をブラックリスト、価格0・返金なし。 |
| BigDoors | `resourcePackEnabled: false`、`auto-update: false` / `announceUpdateCheck: false`、`allowStats: false` | 外部リソースパック送信を止めて `FuguUnifiedPack.zip` と競合させず、自動更新・統計送信も止めます。 |
| WorldEditDisplay | `bstats.enabled: false`、`client_cui.handoff: true` / `notify_on_handoff: false`、各 `renderer.*.fill_enabled: false`、`particle_fallback`（`enabled: true`／`update_interval: 20`／`max_render_distance: 64`／`edge_density: 1.0`） | JAR 既定をベースに統計送信を止め、CUI クライアントへの表示譲渡は維持しつつ譲渡通知を抑えます。面フィルは全形状 OFF で過剰エンティティを抑止し、パーティクルフォールバックは既定値を維持します。 |
| OpenInv | `update-checks: false`、`history-limit: 0`、`auto-cleanup: false`、`save-on-quit: false`、全スナップショット系 OFF（上限0） | OP 限定とし、インベントリ履歴スナップショットは `AxInventoryRestore`（`B-243c-1`）へ一本化して二重 DB 書込を全て止めます。`vaults.enabled: false` も維持します。 |
| OpenInv | `gui-settings` タイトル（`§eEditing: §b%player%`／`§5Ender Chest: §b%player%`）・スロット配置は JAR 既定の UTF-8 表記を維持 | UTF-8 BOM なしで `§` セクション記号を保持し、監査ログ（コンソール＋ファイル、30日保持）も既定どおり有効としています。 |

## 3. 一般プレイヤーと OP の権限分担

権限シードは本フォルダ直下の `luckperms-default-permissions.txt`（将来の β／本番 `default-group-seed.commands` 横断統合でそのまま使う冪等 LP コマンド一覧）で担保します。要点のみ記します。

| プラグイン | 一般プレイヤー（default） | OP／管理者 |
|---|---|---|
| BigDoors | `bigdoors.user.*: true` のみ付与（一般開放）。 | `bigdoors.admin.*` は default に付与しません（OP 限定のまま）。 |
| SimpleCarryOn | 運搬・肩車・トグル／ドロップを許可。 | `simplecarryon.pickup.spawners: false`（スポナー運搬は権限でも不可）、敵対運搬・バイパス・リロードは OP 限定。 |
| ChestSorter | コンテナ整頓・自己インベントリ整頓・中クリック整頓を許可。 | `chestsorter.sneak.sort: false`、他プレイヤー整頓は OP 限定。 |
| Enderchest | `enderchest.use: true`（初期1箱27枠）。 | 2〜4箱目は「探検家」Lv30／Lv60／Lv100 段階で `enderchest.boxes.2/3/4` を付与します（default には含めません）。管理権限は OP 限定。 |
| WorldEditDisplay | `worldeditdisplay.use: false` 等（表示・共有・設定変更・自動有効化を全て default で遮断）。 | G0-5 確定: WorldEdit 利用可能な建築／OP 権限保持者のみに制限します。viewall・リロード・描画切替も OP 限定のままです。 |
| SignManager | `signmanager.command.sign: false`。 | コマンド看板の作成・編集・管理は OP 限定（プラグイン既定 `default: true` を default グループで無効化）。 |
| OpenInv | `openinv.self: false`（自己インベントリ GUI も不可）。 | 全コマンド OP 限定。履歴スナップショット保存は行わず、復元は `AxInventoryRestore` が担います。 |

## 4. FuguQoL 側ガードとの役割分担

各外部プラグインの `config` は「既定動作の確定」までを担い、プラグイン設定だけでは表現できない保護・上限・段階解放は `fugu-qol`（`dev.fugu.qol.feature.b243ce2.*`）が担います。どちらか一方では完結しないため、両方を同じステージに同梱します。

| 領域 | 設定シード（本フォルダ） | FuguQoL 側ガード |
|---|---|---|
| 運搬の絶対保護 | 村人3種・Fugu 3D 表示／装飾系をブラックリスト、スポナー運搬 OFF、保護チェック ON | Fugu 施設・商人・ペット・ミニオン・看板店・チャンクローダー・料理／錬金／家具／TV 等とレイド／闘技場内の持ち上げを OP 含め100%拒否。 |
| 整頓の GUI 非干渉 | Shift+左クリック OFF、ホッパー対象外 | 全カスタム GUI（`/menu`・バッグ・マーケット等）と保護コンテナでのクリック整頓を100%遮断。 |
| エンチェス段階解放 | 最大4箱・各27枠、`enderchest.boxes.2/3/4` の権限定義 | 「探検家」Lv30／Lv60／Lv100 のレベル到達で権限を付与し、段階解放を強制します。 |
| 巨大門の保護回避防止 | 上限128ブロック／4門、WorldGuard 保護 ON、外部RP OFF | Fugu 保護ブロックを含む門は OP 含め開閉拒否。負荷上限の強制もガード側が担います。 |
| 選択範囲表示の権限漏洩防止 | 面フィル OFF、bStats OFF | G0-5 は LP 権限シード（default で `worldeditdisplay.use: false` 等）に加え、FuguQoL の WE／OP 限定制御で二重に担保します。 |
| 看板店の非阻害 | SignManager は設定ファイルなし、権限で OP 限定 | `FuguSignShop` の出店・売買クリックを阻害しないよう、コマンド看板の作成・編集をガードします。 |
| 管理倉庫の二重書込防止 | OpenInv の履歴・自動保存・死亡スナップショットを全て OFF（上限0） | スナップショット保存は `AxInventoryRestore` へ一本化し、OpenInv は閲覧・編集のみに限定します。 |

## 5. 注意点

- 本設定シードは検証ステージ（`b243c-extra-stage.ps1`）専用の配備物です。本番サーバー（`26.2 - コピー`）への反映は別ゲート（明示OK前提の配備手順）で扱います。本フォルダの設定を本番へ直接上書き配置しないでください。
- `BigDoors` の `resourcePackEnabled: false`（`FuguUnifiedPack.zip` 保護）と `ChestSorter` の `sneak-sort: false`、`OpenInv` のスナップショット全 OFF は保護・性能に直結するため、設定値を安易に戻さないでください。
- 実クライアントでの最終目視（肩車や巨大門の手触り、中クリック整頓、選択範囲表示、段階解放UI等）はユーザー担当の確認項目です。自動検証の PASS だけをもって「実機で問題なし」とみなさないでください。
