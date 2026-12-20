# B-243d-2 Voxy Server Side 設定シード

Voxy Server Side 0.24.0（Paper 26.2）向けの Gate 0 合意済み設定シードです。

## 配備先

- `VoxyServerSide/vss-server-config.yaml` -> `plugins/VoxyServerSide/vss-server-config.yaml`
- `b243c-extra-stage.ps1` は `VoxyServerSide/` 配下の全ファイルを `plugins/VoxyServerSide/` へコピーします。そのため、このフォルダには `vss-server-config.yaml` 以外を置かないでください。

## Gate 0 確定値

- G0-1: LOD 距離は既定 256 チャンク、The Nether のみ 48 チャンク。専用ワールド `fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` / `fugu_hub` は 0 で除外。生成並列は global 8 / per_player 4 の低並列。圧縮前帯域は per_player 8 MiB/s / global 24 MiB/s。LOD ストア上限は 4096 MiB。
- G0-2: `far_players.mode` は `"opt_in"`。遠方プレイヤー向け配信はオプトイン時のみです。
- G0-3: 非本番 beta クライアントパックに標準同梱します。クライアント側の初期距離は 12.0（`section_render_distance: 12.0`）です。

## マニフェストの扱い

- マニフェスト（`b243c-extra-plugins.json`、`b243d-client-mods.json`、`b243c-external-plugins.json`）は編集しません。単独オーナーは `B-243c-e0` で、本バッチは `-VerifyOnly`（検証のみ）として扱います。
- 本番の `distribution/client-installer/pins.json` とは分離した非本番 beta 専用の設定です。
