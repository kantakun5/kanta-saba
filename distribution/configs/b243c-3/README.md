# B-243c-3 外部プラグイン実運用設定（物流・村人・乗物6本）

対象6本は `distribution/manifests/b243c-external-plugins.json` で `split = B-243c-3` とされた JAR です。本書は `distribution/configs/b243c/<PluginName>/` に置いた設定シードの意味をまとめたものです。設定シード自体は beta ステージ（`stage-beta-26.2.ps1`）で `plugins/<PluginName>/` へコピーされます。

## 1. 対象6本と設定ファイル

| # | プラグイン | バージョン | 設定シード | 主用途 |
|---|---|---|---|---|
| 1 | VillagerInABukkit | 1.6.4 | `VillagerInABukkit/config.yml` | 村人・ゾンビ村人・行商人のバケツ移設 |
| 2 | SilkSpawners_v2 | 3.1.0 | `SilkSpawners_v2/config.yml` | シルクタッチによるスポナー回収・再設置 |
| 3 | Hopplet | 0.1.22 | `Hopplet/config.json` | テキスト式によるホッパー／ホッパー付きトロッコ仕分け |
| 4 | Bookshelf | 2026.1.4 | `Bookshelf/config.yml` | 本棚への本系アイテム収納・ホッパー／エンチャ台連動 |
| 5 | MinecartTrains | 1.4.3（beta） | `MinecartTrains/config.yml` / `physics.yml` | トロッコ連結・炭水車燃料補給・高速線路 |
| 6 | PuddingAPI | 2611162255（beta） | なし | MinecartTrains 前提ライブラリ |

**PuddingAPI は設定ファイルを持ちません。** そのため `distribution/configs/b243c/PuddingAPI/` は作成せず、ステージ側でも設定シード対象から除外しています。JAR 本体だけが `plugins/` に配置されます。

## 2. 実運用設定値と既定値からの変更理由

| プラグイン | 主な設定値 | 変更理由／注意 |
|---|---|---|
| VillagerInABukkit | `dispenser.villager.pickup: false`、`wandering-trader.pickup: false`、`zombie-villager.pickup: false`（放出 `place: true` は3種とも維持） | ディスペンサーによる自動捕獲を封止し、自動設備での誤捕獲・量産を防ぐ。手持ち捕獲はプラグインの権限が担います。 |
| VillagerInABukkit | `resource-pack: false`、`console-logging: false`、`file-logging: false` | 外部 CDN のリソースパック自動送信を止めて `FuguUnifiedPack.zip` と競合させず、捕獲・設置のログ出力も抑えます。コメントアウト行は同梱既定どおり保持します。 |
| SilkSpawners_v2 | `messages.locale: ja`、`spawner.dropChance: 100`、`destroyable: true`、`pickaxeRequired: true`、`silktouchRequired: true`、`silktouchLevel: 1` | シルクタッチLv1以上のツルハシ必須・ドロップ率100%で確定。日本語表示にそろえます。 |
| SilkSpawners_v2 | `spawner.explosion.all/normal/silktouch: []`、`update.configVersion: 4`、`update.check.enabled: false`、`hooks.shopguiplus: false` | 爆発時の罠ドロップを無効化し、更新通知と未導入連携を止めます。 |
| Hopplet | `enable: true`、`filter.disable_hopper_on_compilation_error: true`、`filter.transfer_next_applicable_item: false` | フィルタ式のコンパイルエラー時はホッパーを停止させます。`transfer_next_applicable_item: false` は2枠目以降への直接転送で保護コンテナの保護を迂回させないための要です。 |
| Hopplet | `filter.edit.dialog.max_input_length: 256`、`show_discord: false` | 編集ダイアログの入力上限を256文字に制限し、Discord案内表示を止めます。 |
| Bookshelf | `Options.BookShelfRows: 2`（18スロット）、`UseWhitelist: true`、ホワイトリスト `BOOK` / `WRITABLE_BOOK` / `WRITTEN_BOOK` / `ENCHANTED_BOOK` / `KNOWLEDGE_BOOK` | 本系5種だけを入れる18スロット本棚に固定します。 |
| Bookshelf | `EnableHopperSupport: true`、`EnableDropperSupport: true`、`EnableEnchantmentTableBoosting: true`、`EnchantmentTableBoostingMaxPercentage: 80` | ホッパー・ドロッパー搬入出とエンチャ台ブースト（最大80%）を有効化します。 |
| Bookshelf | `DisabledWorlds: [fugu_raid, fugu_hunt_arena]`、`Updater: false` | レイド／ハント闘技場では本棚連動を止め、更新通知を止めます。その他のパーティクル・メッセージ設定は JAR 同梱既定どおりです。 |
| MinecartTrains | `config_version: 4`、`trains.run_over.entities: false`（`min_velocity: 1.8`、`damage: 10000` は保持）、`trains.coupling.tool: IRON_CHAIN` | 接触時の即死ダメージを無効化し、連結道具を鉄の鎖に固定します。`damage` 等の値はガード側で無効化される前提の保持項目です。 |
| MinecartTrains | `trains.can_get_hit_by_arrows: false`、燃料 `consumption_per_tick: 1` / `refill_only_from_fuel_cart: true` / `cart_name: Coal Cart` / `do_hopper_logic: true` | 矢で止まらない編成と、炭水車からの燃料補給に限定した運用にします。 |
| MinecartTrains | `physics.yml`（`config_version: 4`）: `track.high_speed.max_speed: 1.0`、`acceleration: 0.008`、連結・リンク距離はプラグイン既定準拠 | 高速線路の最高速度をバニラ `0.4` の2.5倍（秒速20m相当）に抑制します。 |
| MinecartTrains | `tracks.high_speed_tracks.enable: true`、`bed_block: REDSTONE_BLOCK` | 高速線路（レッドストーンブロック敷設）を有効化します。 |

## 3. 一般プレイヤーと OP の権限分担

| プラグイン | 一般プレイヤー | OP／管理者 |
|---|---|---|
| VillagerInABukkit | 村人・ゾンビ村人・行商人の捕獲・設置を許可（プラグイン既定 `default: true`）。手持ち捕獲は「スニーク＋空バケツ右クリック」が条件で、非スニーク時は通常の村人取引画面を優先します（FuguQoL が静かにキャンセル）。評判低下はなし。 | 管理コマンド `villagerinabucket.commands` だけを OP 限定にします。保護対象個体や保護領域・ディスペンサー捕獲は OP でも FuguQoL 側で遮断します（下記）。 |
| SilkSpawners_v2 | シルクタッチLv1以上のツルハシ（保護ガードはダイヤモンド／ネザライト）で回収・再設置が可能（コスト0C）。回収 `disableDestroy: true`・再設置 `disablePlace: true` は「権限ガードとしては無効＝許可」を意味します。 | スポーンエッグでの種類変更だけは `disableChange: false`（権限ガード有効＝OP限定）で、FuguQoL 側でも二重に防ぎます。 |
| Hopplet | 通常ホッパー・ホッパー付きトロッコ両方のフィルタ編集を許可（プラグイン既定 `default: true`）。転送速度・個数はバニラ標準（8tick／1個）を維持します。 | 保護コンテナ隣接への設置拒否などの強制は FuguQoL ガードが担います。 |
| Bookshelf | 本棚を開いて本系アイテムを収納・搬出できます。ホッパー／ドロッパー連携とエンチャ台ブーストも有効です。 | ハント／レイド領域での開放遮断は FuguQoL と `DisabledWorlds` の両方で担います。 |
| MinecartTrains | サバイバルで鉄の鎖による連結、炭水車、高速線路を利用できます（保護領域内のみ連結不可）。 | 最大連結数・ループ連結禁止などの上限強制は FuguQoL ガードが担います。 |

## 4. FuguQoL 側ガードとの役割分担

各外部プラグインの `config` は「既定動作の確定」までを担い、プラグイン設定だけでは表現できない保護・上限は `fugu-qol`（`dev.fugu.qol.feature.b243c3.*`）が担います。どちらか一方では完結しないため、両方を同じステージに同梱します。

| 領域 | 設定シード（本フォルダ） | FuguQoL 側ガード |
|---|---|---|
| 村人の誤捕獲防止 | ディスペンサー自動捕獲 `pickup: false`（3種）、外部RP無効 | 3D商人・ペット・無敵個体・AIなし個体・カスタムPDC保持個体、ハント／レイド／保護領域内の捕獲・放出、ディスペンサー捕獲（OP含む）を強制キャンセル。非スニーク手持ち捕獲も静かにキャンセル。 |
| スポナー保護と集積上限 | シルクタッチ・ツルハシ必須、ドロップ率100%、爆発ドロップなし、エッグ変更はOP限定 | ツルハシ種別ガード（ダイヤモンド／ネザライトのみシルク回収許可）、ハント／レイド／保護領域内での回収・設置・変更の遮断、一般プレイヤーの再設置を1チャンク最大4個に制限。 |
| ホッパー仕分けと保護コンテナ | `transfer_next_applicable_item: false`、入力256文字上限、エラー時ホッパー停止 | `FuguSignShop` 看板店チェスト等の保護コンテナ隣接へのホッパー・ドロッパー・レール設置、および直下レールへのホッパー付きトロッコ設置を非オーナーについて拒否。保護領域チェックも二重強制。 |
| 本棚の領域保護 | `DisabledWorlds` に `fugu_raid` / `fugu_hunt_arena` を指定 | ハント／レイド／Fugu保護領域内での本棚の不正開放を遮断。 |
| トロッコ編成の上限と beta 対策 | 轢殺無効、連結道具 `IRON_CHAIN`、最高速度 `1.0` | 最大連結8両、ループ連結・分岐重複連結・保護領域内連結の禁止、チャンクロードOFF維持、消失車両への孤立PDCの自動解除（上流 beta の null 参照対策）。 |

## 5. beta 版の注意点

- **MinecartTrains 1.4.3 と PuddingAPI 2611162255 は beta 版です。** `OnVehicleMoveEvent` の親車両 null 参照など上流側の不具合が残る可能性があるため、FuguQoL 側で孤立連結情報の自動解除を行い、設定側でも最高速度を抑制しています。想定外の挙動（連結の外れ、速度異常、敵対Mobのエラー等）を見た場合は、まず編成・速度・チャンクロード状態を確認し、再現手順とログを添えて報告してください。
- VillagerInABukkit / SilkSpawners_v2 / Hopplet / Bookshelf は旧実績（`group=legacy`）の引き継ぎプラグインです。Hopplet の直接転送封鎖（`transfer_next_applicable_item: false`）と Bookshelf のホッパー連携は保護・性能に直結するため、設定値を安易に戻さないでください。
- 本設定シードは beta ステージ専用の配備物です。本番サーバー（`26.2 - コピー`）への反映は別ゲート（明示OK前提の配備手順）で扱います。本フォルダの設定を本番へ直接上書き配置しないでください。
- 実クライアントでの最終目視（バケツ捕獲拒否の手触り、トロッコ8両走行、フィルタ編集ダイアログ等）はユーザー担当の確認項目です。自動検証の PASS だけをもって「実機で問題なし」とみなさないでください。
