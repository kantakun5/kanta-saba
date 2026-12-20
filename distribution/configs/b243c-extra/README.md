# B-243c-extra 設定テンプレート置き場

このディレクトリは、`B-243c-e1`〜`B-243c-e4` および `B-243d-1`〜`B-243d-2` の各分割が、対象プラグイン向けの安全側設定テンプレートを置く専用場所です。

## 配置ルール

- 分割別配置: `distribution/configs/b243c-extra/<Split>/<PluginName>/...`
  - 例: `distribution/configs/b243c-extra/B-243c-e1/Sleep/config.yml`
- 直接配置: `distribution/configs/b243c-extra/<PluginName>/...` も受け付けます。
- ステージング時は、選択した分割で実際に投入されるプラグイン（ランタイム支援 JAR を含む）に対応するテンプレートだけが対象プラグインの設定フォルダへコピーされます。
- 既存の設定ファイルがある場合は上書きしません。テンプレートの保存先が重複する場合も拒否されます。

## マニフェストとの関係

- `distribution/manifests/b243c-extra-plugins.json`（Paper）と `distribution/manifests/b243d-client-mods.json`（Fabric）は **`B-243c-e0` が単独オーナー** です。
- `B-243c-e1`〜`B-243c-e4`・`B-243d-1`〜`B-243d-2` の各分割では、これらのマニフェストを編集しません（ピン検証 `-VerifyOnly` のみ）。
- 各分割が必要な設定は、このディレクトリ配下への追加のみで行います。これにより、別セッションで並行作業しても `distribution` ファイルの競合を避けられます。
