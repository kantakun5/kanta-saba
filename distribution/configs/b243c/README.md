# B-243c 安全設定テンプレート

検証スロット専用の安全側テンプレートだけを置く場所。本番の設定はここには含めない。

## 配置ルール

- `distribution/configs/b243c/<PluginName>/...` を、検証スロットの `plugins/<PluginName>/...` へ配置する形で使う（`<PluginName>` は各JARの `plugin.yml` / `paper-plugin.yml` の実 `name`）。
- ここにあるのは「危険・公開・Fugu誤動作を起こす既定値を安全側に固定する」ためのテンプレートのみ。並んでいないプラグインは、検証スロット内で初回生成される既定設定のままでよい（生成物はステージ側のバックアップ／復元対象）。
- 既存プラグインの設定（TAB / LuckPerms / VaultUnlocked / AxMinions / PacketEvents / GSit 等）は上書きしない方針のため、それらのテンプレートは置かない。
- テンプレートから `.jar` は置かない。秘密情報も置かない（下記参照）。

## 同梱テンプレート一覧

いずれも対象JAR同梱の既定 `config.yml` をそのまま取り出し、記載したキー1つだけを変更した完全なconfigである（Plan と ImageFrame はJAR内のCRLF→LFの改行正規化のみ行っている）。

| プラグイン（データフォルダ名） | テンプレート | 変更したキー（既定 → テンプレート） | 理由 |
|---|---|---|---|
| Plan | `Plan/config.yml` | `Webserver.Disable_Webserver: false → true` | Plan内蔵Webサーバー（既定ポート8804、`Internal_IP: 0.0.0.0`）を検証中に公開しないため。必須項目。 |
| ImageFrame | `ImageFrame/config.yml` | `UploadService.Enabled: true → false` | 既定でアップロード用Webサーバーが `0.0.0.0:8517` にバインドされる（公開リスク）。検証では画像アップロード機能自体を使わないため無効化する。Host/Port等の他値は変更しない。 |
| FreedomChat | `FreedomChat/config.yml` | `rewrite-chat: true → false` | 既定でプレイヤーチャットを書き換えて横取りするため、Fugu側チャット経路（FuguChatAi / Discord連携等）の検証を歪める可能性がある。検証中は横取りを止める。本番での扱いは別途ユーザー確認事項。 |
| ViewDistanceTweaks | `ViewDistanceTweaks/config.yml` | トップレベル `enabled: true → false` | 既定で視認距離・シミュレーション距離を自動管理し、検証スロットの負荷と挙動を自動的に変えてしまう。ベースラインのPaper設定を変えずにロード自体を確認するため無効化する。`auto-update.enabled` は既定で `false` だったため変更していない。 |
| Maintenance | `Maintenance/config.yml` | 変更なし（既定 `maintenance-enabled: false` を確認してそのまま同梱） | 既定でメンテナンスは開始されないことを確認済み。検証中に誤って有効化されないよう、既定値のまま明示的にピン留めする。 |

## 確認したうえでテンプレートを置かなかったもの

31 JARすべてについて、同梱 `config.yml` の既定値を走査し（Webサーバー公開 `0.0.0.0` / `Webserver`、自動実行系 `enabled`、チャット横取り等）、プラグイン挙動の観点も合わせて確認した結果は次のとおり。

- **Webサーバー公開の既定値があったのは Plan と ImageFrame の2件だけ**だった（上記2テンプレートで対応済み）。
- **ChunkyBorder**: 同梱configにワールド境界の設定が無く、自動でチャンク生成や境界適用を始める既定値はないためテンプレートなし。
- **AxInventoryRestore**: `automatic-backup.enabled: true`（180秒周期）が既定だが、これはプラグイン本来のバックアップ機能であり、公開・Fugu誤動作には当たらない。検証中に生成されるデータもステージ側のバックアップ／復元で扱うためテンプレートなし（確認したうえでの判断）。
- **更新通知系**（ImageFrame / InteractionVisualizer / Bookshelf / InteractiveChat 等の `Updater: true` 等）: 通知のみで自動更新・自動置換を行う設定は見当たらなかったため既定のまま。ViewDistanceTweaks の `auto-update.enabled` も既定 `false`。
- **アップグレード対象**（GSit / LuckPerms / TAB / VaultUnlocked / AxMinions / PacketEvents）: 既存設定を上書きしない方針のためテンプレートなし。GSit の同梱configも走査し、上記観点で問題になる既定値は無かった。
- **同梱config.ymlが無いJAR**（CoreProtect / Hopplet / magnetic / MinecartTrains / MiniMOTD / PuddingAPI / SilkSpawners_v2 / TreeRecovery / Veinminer / Veinminer_Enchantment 等）: 固定すべき同梱既定値が無いためテンプレートなし。検証スロット内で生成される設定はステージ側で退避・復元する。

## 検証時の既知確認事項

- ViewDistanceTweaks はトップレベル `enabled: false` をマスター無効として採用している。入れ子の `chunk-generation-safeguard.enabled: true` 等が残るため、`B-243c-1` のライブ実測で自動ガードが起動しないことを確認する。
- Plan / ImageFrame の既定DB用パスワード行はJAR同梱のプレースホルダであり、既定DB（Plan=SQLite、ImageFrame=file）では使用されない。実秘密は含まない。

## 秘密情報について

- テンプレート自体に実秘密は含まれていない。
- Plan の `Database.MySQL.Password: minecraft` はJAR同梱既定のプレースホルダであり、Planの既定DBは `Type: SQLite` のため検証では使われない。
- Plan config内の `Seconds: %seconds%s` のような行はJAR原文のままである（変更キーは `Disable_Webserver` のみという指示に従い、原文に手を入れていない）。
- Maintenance の `webhook.url` は空文字、ImageFrame のJDBC用 `Password: imageframe` はJAR同梱既定のプレースホルダで、既定の `Storage.Type: file` では使われない。
