# B-189 — Discord サーバー絵文字の取得元ギルド固定（`emoji-guild-id`・Fail-Closed）＆かんたラボ実機スクショ刷新

## 1. 状態

- **状態**: `着手中（ユーザー承認済み：案 A + 2-b）`
- **起票日**: 2026-12-06
- **ブランチ / Worktree**: `feat/b189-discord-emoji-guild-pin`（`b168-discord-chat-emoji`）
- **担当モジュール**: `fugu-discord-hub`（＋検証環境設定＆かんたラボ用実機スクショ刷新）
- **前提バッチ**: `B-168`（[B-168-DISCORD-CHAT-HARDENING-AND-SERVER-EMOJI.md](B-168-DISCORD-CHAT-HARDENING-AND-SERVER-EMOJI.md)）
- **ユーザー承認**: 2026-12-06 会話にて案 A（`emoji-guild-id` 指定＋Fail-Closed 化＋`/fugudiscord emoji reload`）および 2-b（検証環境の絵文字取得元をゲーム鯖のみへ切替＆かんたラボのスクショ 6 枚をゲーム鯖版へ差し替え）を承認済み

---

## 2. ゴール / 非ゴール

### ゴール
1. **`FuguDiscordHub/config.yml` へ `emoji-guild-id` を追加（既定 `""`）**
   - リポジトリの既定値は空文字 `""`（既存互換：DiscordSRV の `getMainGuild()` のみ参照）。実 Guild ID はリポジトリ・クライアント同期（`FDE1`）・MediaGateway・ログへ一切露出させない。
2. **`JdaEmojiCatalogLoader` の取得元ギルド固定＆Fail-Closed 化**
   - `emoji-guild-id` が非空のときは Snowflake 形式（`^\d{17,20}$`）を厳格検証し、JDA から **その 1 ギルドのみ** を取得する。
   - 指定ギルドが JDA 上で見つからない・形式不正の場合は他ギルド（`getMainGuild()` や `jda.getGuilds()`）へ絶対にフォールバックせず空リスト（Fail-Closed）を返す。
   - `emoji-guild-id` が空のときは `DiscordSRV.getMainGuild()` の 1 ギルドのみを使用し、従来の `jda.getGuilds()` 全ギルド列挙フォールバックを撤去する（Bot 複数鯖所属時の誤混入防止）。
3. **ロール制限照合ギルドの一致化（`DiscordSrvPresenceLookup`）**
   - `lookupMemberRoleIds(discordUserId, targetGuildId)` を追加し、`emoji-guild-id` 指定時はロール制限判定もそのギルドに対してのみ実行する（未発見時は空 `Set.of()` で Fail-Closed）。
4. **即時反映コマンド `/fugudiscord emoji reload` と状態可視化**
   - OP 専用コマンド `/fugudiscord emoji reload` で `reloadConfig()` → `emoji-guild-id` 再読込 → カタログ非同期更新 → 全オンライン Companion クライアント配信＋MediaGateway 同期（カタログ空化時の旧許可リスト消去含む）を即時実行できるようにする。
   - `/fugudiscord status` に `emojiCount=<N> emojiGuildPinned=<true|false>` を追加（生 Guild ID は絶対に出力しない）。
5. **検証環境へのゲーム鯖固定適用＆かんたラボ実機スクショ刷新（2-b）**
   - 検証スロットの `plugins/FuguDiscordHub/config.yml` にゲーム鯖の `emoji-guild-id` を設定（ローカル設定のみ・git 非コミット）し、ゲーム鯖絵文字（71 件・さくらんぼ組 0 件）のみで実機 OpenGL 6 枚を再撮影。
   - `docs/audits/2026-12-06-B-168-kanta-lab-shots/` の 6 枚をゲーム鯖版へ差し替え、公開『かんたラボ』（`https://knt5.com/progress/`）の反映・Playwright 実ブラウザ＆独立 Visual QA PASS まで確認する。

### 非ゴール
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番 DB・秘密ファイルへの変更。
- DiscordSRV のチャット連携先チャンネル自体の変更。
- `fugu-companion-*` 本番コードへの変更（他レーンと競合ゼロ維持）。
- 生の Discord Guild ID / Bot Token をログ・コミット・チャット・クライアントパケット（`FDE1`）へ出力すること。

---

## 3. ロックした契約・セキュリティ境界

| 項目 | 契約 |
|---|---|
| 既定設定 | `emoji-guild-id: ""`（未指定時は `DiscordSRV.getMainGuild()` のみ、`jda.getGuilds()` 全列挙フォールバック禁止） |
| ギルド固定時 | `^\d{17,20}$` 検証＋JDA の該当 1 ギルドのみ参照。不正値・未発見時は Fail-Closed（空カタログ・他鯖へ逃がさない） |
| 情報保護 | Guild ID はローカル `config.yml` のみに保持。ログ・`/fugudiscord status`・`FDE1`・MediaGateway・かんたラボ・git へ生 Guild ID を一切出力しない |
| 空カタログ同期 | ギルド切替や Fail-Closed でカタログ件数が `N -> 0` に変わった場合も全クライアント＋MediaGateway へ空カタログを同期し旧絵文字を即時失効させる |

---

## 4. 完了条件

- [ ] `:fugu-discord-hub:test` および `:fugu-discord-hub:jar` 全 PASS（`COMPANION_HITS=0`、テストログを `docs/audits/2026-12-06-B-189-gradle-test.log` へ保存）
- [ ] 独立パトロール（`agy-neon`）で `P0=0 / P1=0` 合格（`docs/audits/2026-12-06-B-189-patrol.md`）
- [ ] 検証スロットでゲーム鯖 `emoji-guild-id` を実適用し、ゲーム鯖絵文字（71 件・さくらんぼ組 0 件）のみで実クライアント OpenGL 6 枚再撮影＋独立 Visual QA PASS
- [ ] `docs/audits/2026-12-06-B-168-kanta-lab-shots/` の 6 枚をゲーム鯖版へ差し替えて `main` 統合し、公開 `https://knt5.com/progress/` の Playwright＆独立 Visual QA PASS
- [ ] 本番サーバー・`pins.json`・本番 DB・秘密ファイル未変更
