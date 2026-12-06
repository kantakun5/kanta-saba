# B-134 独立パトロール / デザイン・UX 監査（Round 1）

- 実施日: 2026-12-01
- 監査者: Kimi K3.1 Pro（1 セッション単独）
- 対象計画書: `docs/batches/B-134-PHASE1B-DIST-UX-DISCORD-HUD.md`
- 方法: 一次コード・設定・実配布物を直接確認。Java / PS1 / HTML は未編集、`gradlew`・実サーバー・秘密・本番環境には未接触。
- **判定: NO-GO**
- **件数: P0 = 0 / P1 = 6 / P2 = 7**

P0（サービス全体の即時停止・権限奪取級）は確認しなかった。ただし、外部向け URL ガードの抜け道、非 MOD ブラウザリンクの不通、非 OP への内部 attempt UUID 露出などがあり、完了条件の `P0=0 / P1=0 / P2=0` を満たさない。

## 1. 指摘一覧

| ID | 優先度 | 領域 | 要約 |
|---|---|---|---|
| B134-R1-001 | P1 | fugu-media-bridge | 非 MOD へ出すブラウザ URL に認証情報がなく、実 Gateway では 401 になり画像を開けない |
| B134-R1-002 | P1 | fugu-media-bridge | `PublicGatewayUrlValidator` が IPv4-mapped IPv6 / CGNAT 等を公開 URL として通す |
| B134-R1-003 | P1 | fugu-core-api / fugu-soundboard | パック URL ガードが展形 IPv6・16 進 mapped IPv6・link-local 全域を取りこぼす |
| B134-R1-004 | P1 | fugu-core-plugin | 非 OP の `/fugu claim nosave` が内部 claim attempt UUID を表示できる |
| B134-R1-005 | P1 | fugu-jukebox | `fugujukebox.use` 拒否だけは無言のままで、権限拒否トースト要件を満たしていない |
| B134-R1-006 | P1 | distribution | 複数の新しい Companion JAR があると全部保護され、Fabric の二重 MOD 読み込みが解消されない |
| B134-R1-007 | P2 | サイト | B-133 と矛盾する旧防護・旧バインディング説明が残っている |
| B134-R1-008 | P2 | fugu-companion-client | 低 GUI サイズでは Jukebox 本体と権限拒否トーストが重なる経路が残る |
| B134-R1-009 | P2 | fugu-companion-client | 更新比較が suffix を無視し、手動導入の `0.1.7-S9 → 0.1.7-S10` を検出できない |
| B134-R1-010 | P2 | fugu-companion-fabric | Jukebox `P` がバニラの Social Interactions 既定キーと衝突する |
| B134-R1-011 | P2 | fugu-core-plugin | 同 SHA の URL 変更を再送せず、かつ required パックにも「任意・拒否可」を案内する |
| B134-R1-012 | P2 | fugu-discord-hub / identity-registry | OP 向け identity 入力が `mc:` / `discord:` の形だけで、UUID・Snowflake・personId を検証していない |
| B134-R1-013 | P2 | fugu-companion-fabric | `autoDiscord=false` の既定と既存設定読込は正しいが、要求された UI トグルが存在しない |

## 2. P1 詳細

### B134-R1-001 — 非 MOD ブラウザリンクが実 Gateway で認証拒否される

**該当コード**

- `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/ImageShowCommands.java:155-178`
- `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/MediaGatewayMain.java:879-904`
- `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/GatewayActions.java:138-155`

`nonModFallbackComponent` は `https://<host>/v1/assets/<uuid>/bytes` をそのままクリック URL にしている。一方、実 Gateway はこの GET で `Authorization: Bearer <readToken>` を必須とし、ブラウザ URL からトークンを読む経路もない。`previewBytes` がヘッダー不在を `NO_TOKEN`、トークンを使い捨て JTI で検査する実装と直接矛盾する。

`ImageShowCommandsFallbackTest` は URL 文字列の生成だけを検査しており、実 Gateway の認証境界を通るかを見ていない。現状は「誤案内を直してブラウザで見られるようにする」という主目的が成立しない。公開用の安全なブラウザ権限（期限・対象 asset 限定）を別に設けるか、ブラウザが実際に利用できる認可経路へ変更する必要がある。無認証で bytes を公開する修正は不可。

### B134-R1-002 — media 用 public URL 判定に private アドレスの抜け道

**該当コード**

- `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/PublicGatewayUrlValidator.java:34-88`
- 呼び出し側: `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/ImageShowCommands.java:155-178`

少なくとも次が `isSafePublicGatewayUrl(...) == true` になる構造である。

- `http://[::ffff:127.0.0.1]:8787` — IPv4-mapped IPv6 の処理がない
- `http://100.64.0.1:8787` — CGNAT `100.64.0.0/10` の判定がない
- `http://LOCALHOST.:8787` — 末尾ドット正規化がない

これだけでなく、media 用 validator の IPv6 判定も `fe80:` だけで、link-local `fe80::/10` 全体をカバーしていない。非 MOD フォールバック URL の安全性をこの validator に依存する現在の実装では、外部へ内部・未到達 URL を提示できる。IPv6 を文字列 prefix でなくアドレスとして正規化し、IPv4-mapped、loopback、RFC1918、link-local、CGNAT、ULA を共通判定にすべきである。

### B134-R1-003 — resource pack 用 URL 判定にも IPv6 の抜け道

**該当コード**

- `fugu-core-api/src/main/java/dev/fugu/api/pack/PackUrls.java:36-65, 193-199`
- standalone 互換実装: `fugu-soundboard/src/main/java/dev/fugu/soundboard/PackUrlGuard.java:45-80`

ユーザー情報、大文字、空ホスト、`::ffff:127.0.0.1` 形式までは一部処理されているが、次は遮断できない。

- `http://[0:0:0:0:0:0:0:1]:8165/pack.zip` — 展形 loopback
- `http://[::ffff:7f00:1]:8165/pack.zip` — 16 進 IPv4-mapped IPv6
- `http://[fe90::1]:8165/pack.zip` — `fe80::/10` に属するが `fe80` 以外

Soundboard の standalone fallback にも別実装として同系統の問題があり、`LOCALHOST.` のような FQDN 末尾ドットも残る。「外部プレイヤーへ絶対に送らない」という安全性を文字列の部分一致だけに依存できない。`PackUrlsTest` / `SoundboardPackCoordinatorTest` には基本形しかなく、上記の敵対入力テストが必要である。

### B134-R1-004 — `nosave` が raw OP ゲートを迂回して内部 UUID を出す

**該当コード**

- raw の OP ゲート: `fugu-core-plugin/src/main/java/dev/fugu/paper/FuguCorePlugin.java:1640-1645`
- 未保護の入口: 同 `1674-1683`
- 露出: 同 `1768-1795`（特に `1789-1794`）

`/fugu mailbox raw` には管理者チェックがある一方、`/fugu claim nosave` には権限チェックがない。一般プレイヤーが実行すると、`claimStatus` / `entitlementStatus` / `saveObserved` / `physicalDelivered` と `attempt=<内部 claimAttemptId UUID>` がそのままチャットへ出る。今回の「生 JSON / UUID 非露出、raw は OP 限定」に反する。壊れた mailbox の自己検査用途にも使えるため、少なくとも `nosave` は OP 専用にし、Phase A の既定検証経路には影響させないこと。

### B134-R1-005 — 基本権限の拒否が依然として無言

**該当コード**

- `fugu-jukebox/src/main/java/dev/fugu/jukebox/net/JukeboxChannelHandler.java:267-278`
- HELLO 済み限定の送信: 同 `824-827`
- router 側の新規通知: 同 `308-347`

新しい `rejectionToastFor` は router の拒否へ対応しているが、その前段にある `!player.hasPermission("fugujukebox.use")` はただ `return` している。しかもこのプレイヤーは HELLO 自体を完了できないので、単に `sendToast` を呼ぶだけでは `sendToast` の HELLO ゲートでも落ちる。権限を外されたプレイヤーには、クライアント標準チャット等で明確な日本語の拒否理由を直接返す必要がある。

### B134-R1-006 — downgrade 防止の複数 JAR ケースで二重 Companion が残る

**該当コード**

- `distribution/client-installer/Install-FuguClient.ps1:618-630`
- 同上 `820-830`
- 同上 `872-885`

`Get-NewerCompanionJars` は bundled version より新しい JAR をすべて返し、skip 時はそのすべてを `$protectModNames` に入れる。例えば `0.1.7-S9` と `0.1.8-S9` が同じ mods にあり、古い `0.1.6-S9` のインストーラを使うと、両方が保護されて `Clear-FuguModsFolder` も二重状態を解消しない。Fabric は同じ `fugu-companion` を 2 本読み込み、起動失敗につながり得る。

`Clean-Mods.bat` がまさにこの状態を直す用途なので、比較して最も新しい 1 本だけを保持し、他の Companion は `_removed` へ退避する必要がある。現行 `test-b134-installer.ps1` は「新しい 1 本 + 古い 1 本」までしか検査していない。

## 3. P2 詳細

### B134-R1-007 — サイトの実装との矛盾

- `distribution/patchnotes-site/fugu/index.html:341-347`
- `distribution/patchnotes-site/fugu/index.html:354-355`

サイトは防護を「パーセントではなく実 HP を削る」「1 部位 Lv2048 で 1024 HP、4 部位なら 4096 HP カット」、バインディング解除を「Lv2048 で 1024 回」としている。しかし、現在の一次コードは、

- `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/ArmorEnchantListener.java:19-23, 46-51` で **割合軽減・Lv2048 相当で無敵**、
- `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/BindingDeaths.java:19-24` で **`soft / 4`、Lv2048 は 512 回**

である。旧 22 時ハントと旧 500 RTP は消えているが、B-133 の説明がサイトで逆に戻っているため「矛盾表記が完全に消えた」状態ではない。

### B134-R1-008 — 画面外退避時に矩形が Jukebox へ戻る

- `fugu-companion-client/src/main/java/dev/fugu/companion/client/HudLayoutCalculator.java:86-105`
- 描画側: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxNowPlayingHud.java:76-87, 123-133`

slot 非表示・Jukebox 本体ありで、上下に toast を置けない場合、`tx = Math.min(sw - 48, CARD_X + jbW + GAP)` により toast が左へ戻る。例えば GUI scaled resolution `240×120` では本体は `x=8..202, y=16..104`、toast は `x=192..232, y=16..36` となり、左上で重なる。`HudLayoutCalculatorTest` は slot ありを広く検査しているが、slot なしは `1920×1080` の 1 ケースだけである。低解像度での `jukebox=true / toast=true / slotOdds=false` を網羅する必要がある。

### B134-R1-009 — Companion suffix 更新を検知しない

- `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/ClientChannel.java:111-127, 130-155`

`compareSemver` は `-` 以降を捨てる。手動導入ユーザーが `0.1.7-S9` で、最新が `0.1.7-S10` の場合に更新なしと判定する。`CompanionNetworking.resolveModVersion()` と `ClientUpdateProbe` の manual fallback 自体は導入されているが、S 番号の運用と一致していない。

### B134-R1-010 — `P` のバニラ既定キー衝突

- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxClientMod.java:92-97`

再生・一時停止の `P` は、バニラの Social Interactions の既定 `P` と同じである。専用カテゴリ `Fugu Companion` への集約と言語ファイル整合はできているが、「非競合既定割当」にはなっていない。バニラ側を犠牲にする仕様なのか、Companion の既定を変えるのかを明示する必要がある。

### B134-R1-011 — pack coordinator の再送基準と案内が不整合

- `fugu-core-plugin/src/main/java/dev/fugu/paper/pack/CoreResourcePackCoordinator.java:59-86, 153-177`
- 同上 `31-33`

再登録で previous が存在する場合、SHA が同じなら URL だけが変わっても `refreshOnline()` しない。`sent` も SHA だけを保持するため、既オンラインプレイヤーに古い・壊れた URL のまま再送できない。さらに、共通 PROMPT は `entry.required()` に関係なく「任意・拒否しても遊べます」と固定で、required=true の設定時に実挙動と矛盾する。`required=true` パックの表示分岐と、`sha1 + effective URL` を送付状態として扱う設計が必要である。

### B134-R1-012 — identity の入力検証不足

- `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/identity/IdentityCommand.java:114-147, 178-193`
- `fugu-identity-registry/src/main/java/dev/fugu/identity/IdentityRegistry.java:280-343`

`toPrincipal` は `mc:` / `discord:` 接頭辞があれば、その後の文字列を検証せず受領する。`rebind` も `personId` の空白以外の形状・長さを制限していない。`rebind mc:not-a-uuid arbitrary-person` のように、OP の誤入力をそのまま authoritative registry へ書き込める。SQL インジェクションは prepared statement と `BEGIN IMMEDIATE` により問題ないが、Minecraft UUID・Discord Snowflake・personId の形式と最大長を検証すべきである。unbind / rebind / tombstone 個々の DB トランザクション構成は妥当。

### B134-R1-013 — autoDiscord と UI の間に同期経路がない

- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java:212-253, 513-520`

既存 `media.properties` を読み、キー不在時と新規作成時の既定が `false` になった点は確認できた。一方、リポジトリ内で `autoDiscord` を参照する UI・setter・永続化トグルは存在せず、UI トグルとの整合を検証できる実装がない。ファイル直編集のみの設定である。

## 4. 合格と確認できた点

### Lane 1

- `distribution/patchnotes-site/downloads/FuguClientInstaller-1.0.6.zip` が実在し、実測 **4,060,790 bytes / SHA-256 `582017803c2e6023cac9f34c2811be161c13ec461f5d485b7c719c71da4107c0`** が `latest.json` と一致した。
- zip 内の Companion と Fabric API は 2 本だけで、各 SHA-256 が pins / manifest と一致した。
- `pins.json` / `installer-manifest.json` / `latest.json` / packwiz は `0.1.7-S9` / `1.0.6` に揃っている。
- 旧 22 時ハント、旧 500 RTP、「インストーラー必須」の文言は HTML から除去済み。参加前チェック、バニラ対 Companion、主要コマンドは追加済み。

**実 SHA 突合表**

| 項目 | 実測 / 実ファイル | 値の一致先 |
|---|---|---|
| installer zip | `582017803c2e6023cac9f34c2811be161c13ec461f5d485b7c719c71da4107c0` | `latest.json` |
| Companion JAR | `0681ab7553839a053664a449e3d93ad353cd4e7c14d808bfe75d5d0022360407` | manifest / packwiz / zip 内 JAR |
| Fabric API JAR | `8de18d9f6a8a2a5b2120ef9e8bffb79cc9b75989c0c022c39c9dfc1bc3a29a99` | pins / zip 内 JAR |
| packwiz `index.toml` | `e2b5358176f5d9c2bd09a9931c680062e24a059673848c347ed0dd4426125803` | `pack.toml` |
| `fugu-companion.pw.toml` | `d3d1e66ee41887dce2a133c49f115ab37a72d0fb36963c495638494b443798cf` | `index.toml` |

### Lane 2

- **重点の `/fugudiscord` 権限抜け穴は塞がれている。** `FuguDiscordHubPlugin.java:444-457` で identity 以外の通常サブコマンドも含め、`status / adopt / presence / catchup / inject / inject-event / summary` へ進む前に `fugu.discord.admin` を共通検査している。`IdentityCommand.execute(..., true)` はこの共通ゲート通過後だけである。
- `plugin.yml` から `fugudiscord` のコマンド単位 permission を外しても、Java 側の共通管理者ゲートがあるため、非権限プレイヤーが各サブコマンドを実行できる状態にはなっていない。
- `LinkEnforcementPolicy` は既定 fail-closed を維持し、emergency fail-open は明示 opt-in。grace listener は quit 時解除と再 enforce 時の旧 task cancel を行う。日本語の offline 専用文言も存在する。
- `ChatSoundService` は MC 既定 OFF / Discord 既定 ON。YAML への temp + atomic move 保存と再読込を確認した。

### Lane 3

- 通常の `/fugu mailbox` / `/fugu claim` はformatter を通り、生 payload JSON・entitlement UUID を出さない。`raw` は OP 限定。成功時の Phase A ログ文字列と `last-claim.json` 経路は残っている。
- ログイン時未受取件数通知、MAINTENANCE 日本語化、`companion-required` コメント修正済み。
- `CoreResourcePackCoordinator` は基本的な SHA 重複抑止を実装。Soundboard の反射接続は `PackEntry` を **coordinator 側 classloader** で作り、register method を coordinator 実装クラスから引くため、modern Paper loader でも interface 名一致だけで失敗しない構造になっている。compile-time API へ依存しない discovery も妥当。

### Lane 4

- `reduceMotion` により world cover の spin / bob は停止する。既定キーカテゴリと `ja_jp.json` / `en_us.json` は `Fugu Companion` に一致、mime / 実 mod version の primary 解決も入っている。
- Fallback GUI では他人の JB の曲・アルバム・停止操作を非 owner が拒否され、明示 instanceId に対しても自分の carried JB への黙った fallback は起きない。既存の read-only テストもこの重要ケースをカバーしている。
- TAB roster の audience は HELLO 済みに限定され、非 MOD の近傍通知は session ごとに 1 回、再帰ガードも存在する。

## 5. テスト・配布証拠の取り扱い

- `docs/audits/b134-gradle-test.log:226-228` は `BUILD SUCCESSFUL` / `75 actionable tasks` を確認。提示された 11 モジュール / 188 スイート / 647 テスト / 失敗 0 / エラー 0、PS1 109 PASS / 0 FAIL は今回の指示に従い再実行せず証拠として読んだ。上記は単体テスト・生成確認を通っていても残る、実行契約・敵対入力・複数 JAR・実 Gateway 境界の問題である。
- `git diff --check` は exit 0。CRLF 変換予告はあるが whitespace error はなし。
- Round 2 では、まず B134-R1-001〜006 の解消を一次コードで再確認し、その後 P2 をレビューする。特に 001 は「URL の文字列テスト」ではなく実 Gateway と同じ認証契約を対象にすること。

---

# B-134 独立パトロール / デザイン・UX 監査（Round 2）

- 実施日: 2026-12-01
- 監査者: Kimi K3.1 Pro（単独セッション、Round 1 と同一運用）
- 方法: R1 全 13 件の一次コード・対象テスト・配布物を再確認。Java / PS1 / HTML は未編集、`gradlew` は未実行。
- **判定: NO-GO**
- **件数: P0 = 0 / P1 = 1 / P2 = 2**
- R1 全 13 件のうち **10 件 CLOSED / 3 件 OPEN**。未解決 3 件の優先度内訳は P1=1 / P2=2。required 状態変更の未再送は R1-011 の追加欠陥として記録する。

公式ログは `docs/audits/b134-gradle-test.log:223-236` で media gateway を含む compile / test / jar と `BUILD SUCCESSFUL / 80 actionable tasks` を確認済み。提示値の 12 モジュール / 204 スイート / 731 テスト / 失敗 0 / エラー 0、PS1 143 PASS / 0 FAIL、および `git diff --check` EXIT=0 を採用する。ただし、単体テストの対象外となっている次の 3 件が残った。

## R2. 残存・新規指摘

| ID | 優先度 | 状態 / 関連 | 要約 |
|---|---|---|---|
| B134-R2-001 | P1 | R1-003 の残存 | `::127.0.0.1` / `::7f00:1` の IPv4-compatible 形式を PackUrls / PackUrlGuard が公開 URL として通す |
| B134-R2-002 | P2 | R1-010 の残存 | `P → O` 変更後も `O` はバニラのフレンド一覧キーと衝突し、非競合要件が解消していない |
| B134-R2-003 | P2 | R1-011 から発見した新規問題 | required の動的変更は refresh されるが sent token に required がなく、既オンラインプレイヤーへ新しいプロンプトを再送しない |

### B134-R2-001 — IPv4-compatible IPv6 の抜け道が残る

**一次コード**

- `fugu-core-api/src/main/java/dev/fugu/api/pack/PackUrls.java:327-368`
- `fugu-soundboard/src/main/java/dev/fugu/soundboard/PackUrlGuard.java:258-294`

`::` / `::1` を first 15 bytes で判定し、その後は IPv4-mapped (`::ffff:0:0/96`) だけを検査している。このため、次の URL は `isLanOrLoopbackUrl(...) == false` となる構造である。

- `http://[::127.0.0.1]/pack.zip`
- `http://[::7f00:1]/pack.zip`
- `http://[::192.168.1.1]/pack.zip`

これらは先頭 12 bytes が 0 の IPv4-compatible 形式で、`::ffff:` がないため mapped 判定にも入らない。PublicGatewayUrlValidator は同系統を `isBlockedIpv6` の first 12 bytes 判定で既に遮断しているが（`PublicGatewayUrlValidator.java:275-307`）、リソースパック用の 2 実装には同じ保護がない。R1-003 の列挙例は全てテスト済みで改善したが、「外部へ loopback / RFC1918 を絶対に渡さない」という本来の条件までは完全でない。低 4 bytes を IPv4 として分類する必要がある。

### B134-R2-002 — `O` もバニラ既定キーと重複する

- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxClientMod.java:92-98`
- `docs/OPENCODE-HANDOFF.md:239`

再生・一時停止は `GLFW_KEY_O` に変更され、サイト / messages / README も `O` に同期された。しかし、プロジェクトの既知のキー制約には **「O はバニラのフレンド一覧」** と明記されている。P から O への置換で表示と実装は一致したが、初期目標の「非競合既定割当」は達成できていない。ためらわず別の未使用既定キーを選ぶか、バニラ操作を上書きする方針をユーザー判断として明示する必要がある。

### B134-R2-003 — required の変更が送信状態へ反映されない

- `fugu-core-plugin/src/main/java/dev/fugu/paper/pack/CoreResourcePackCoordinator.java:81-107, 174-200, 238-276`
- 実際の動的変更経路: `fugu-soundboard/src/main/java/dev/fugu/soundboard/FuguSoundboardPlugin.java:79-102, 155-158`

`register` は `requiredChanged` を検出して `refreshOnline()` しているが、`sentToken` は `sha1Hex + effectiveUrl` だけで、同じ SHA / URL なら `shouldSend` が新しい required を無視する。Soundboard reload で required=false → true に変更しても、新 host は coordinator managed のため自身では再送せず、Core は送信済みとして抑止する。初期 required=true のプロンプトとテストは正しいが、コメントで約束された「required status changes でも再送」は成立していない。送付状態へ required を含める必要がある。

## R2. R1 全 13 件の個別判定

| R1 ID | 判定 | 一次コード・テストによる確認 |
|---|---|---|
| 001 | **CLOSED** | `ImageShowCommands.java:77-180, 191-242` は公開 URL 安全時だけ非同期 mint し、失敗時はリンクを出さず `honestNoCompanionComponent` へ戻す。`GatewayActions.java:130-226` は HMAC / deployment / expiry / asset match / consumeJti を `viewBytes` / `previewBytes` の共通経路で処理。`/v1/assets/<id>/bytes` は Bearer のみを維持。 |
| 002 | **CLOSED** | `PublicGatewayUrlValidator.java:48-327` が DNS 非解決の byte parser、末尾ドット、userinfo、mapped/compatible、CGNAT、fe80::/10 全域を処理。`PublicGatewayUrlValidatorTest:34-90` が指定敵対入力を実アサート。 |
| 003 | **OPEN → R2-001** | R1 で指定した expanded / mapped / fe90 / febf / CGNAT / LOCALHOST. は Core + Soundboard の追加テストで遮断。ただし compatible 形式の残存経路を確認。 |
| 004 | **CLOSED** | `ClaimNosaveGate.java:14-35` と `FuguCorePlugin.java:1677-1689` が nosave のみ OP / fugu.admin 限定、`ClaimNosaveGateTest:48-86` が非 OP 拒否と通常 claim / OP 許可を確認。Phase A は従来どおり console / OP 経路、成功ログ `claimStatus=CLAIMED saveObserved=true`・nosave evidence を維持。 |
| 005 | **CLOSED** | `JukeboxChannelHandler.java:286-289, 348-377` が HELLO 前でも直接日本語の `NO_PERMISSION_MESSAGE` を返し、UUID ごと 2 秒 throttle、quit / unregister で状態を掃除。`JukeboxChannelHandlerToastTest:189-275` が即時二重発火抑制と境界を検証。 |
| 006 | **CLOSED** | `Install-FuguClient.ps1:618-655, 842-850` が版順ソート後の最高 1 本だけを保護、残りを cleanup / `_removed` 行きにし、default mods も同じ方針。`test-b134-installer.ps1:267-298` が 0.1.8 + 0.1.7 + 0.1.0 の混在を検証。 |
| 007 | **CLOSED** | サイト `index.html:341-356` は割合防護・Lv2048 で 100%、binding Lv/4・512 回、Thorns sub-cap 非致死、牛乳解除に整合。旧 HP 固定値と旧 1024 回は削除。 |
| 008 | **CLOSED** | `HudLayoutCalculator.java:93-113` の低解像度 fallback は本体を compact 化し toast を縦積み。`HudLayoutCalculatorTest:71-109` が 240×120 ほか 9 解像度で overlap / 画面外を検査し、描画側も同じ Rect を使用。 |
| 009 | **CLOSED** | `ClientChannel.java:115-207` は natural suffix 比較を追加し、S9 < S10 と build metadata 無視を両立。`ClientUpdateCheckTest:60-91` が手動導入の S9→S10 を確認。 |
| 010 | **OPEN → R2-002** | 実装と配布文言は O に一致したが、O のバニラ重複は残る。 |
| 011 | **OPEN → R2-003** | 同 SHA の URL 変更は `publicUrl / lanUrl` 差分 + sent token の effective URL で再送され、`requiredPackUsesMandatoryPromptInsteadOfOptionalMessage` もある。ただし required の動的切替は状態へ含まれていない。 |
| 012 | **CLOSED** | `IdentityRegistry.java:56-99` が canonical UUID 36 文字 / lowercase 正規化、Snowflake 17〜20 桁、personId 1〜64 文字を検証。`IdentityCommand.java:114-130, 183-214` でも OP 向け日本語エラーにし、Recovery / Command 両テストが DB 非変更を確認。 |
| 013 | **CLOSED** | `MediaClientConfig.java:41-87` は既存設定読込、autoDiscord 追記・差し替え、atomic 保存を実装。`ImagePickScreen.java:109-130, 578-589` の UI トグルは `FuguCompanionClient` の実行中フィールドとファイルの両方を更新する。 |

## R2. 重点確認の詳細証跡

### R1-001 browser view / token 境界

- `MediaGatewayMain.createViewHandler`（1509-1528）は `/v1/view/` を stream executor に乗せ、method・path・一意 `t` を検査。`extractSingleQueryParam` は duplicate / decode 失敗を fail-closed にする。
- 4 安全ヘッダーは `applyViewSecurityHeaders`（1531-1536）で全 view 応答へ設定: `Referrer-Policy=no-referrer`、`Cache-Control=private, no-store`、`X-Content-Type-Options=nosniff`、`Content-Security-Policy=default-src 'none'; sandbox`。
- `MediaGatewayViewEndpointTest:29-192` は **実 HTTP server + upload token + 実 PNG** を使い、bytes への query token 401、view 200 + headers、JTI replay 401、改ざん、asset mismatch、欠落・二重 token、期限・deployment 誤り、Bearer 200 を検証している（文字列だけの擬似テストではない）。

### R1-002 / 003 URL parser

両方とも DNS lookup は行わず byte[] / int[] による独自構文解析である。R2-001 の compatible 以外は、指定された `[0:0:0:0:0:0:0:1]`, `[::ffff:7f00:1]`, `[::ffff:127.0.0.1]`, `[fe90::1]`, `[febf::1]`, `100.64.0.1`, `LOCALHOST.`、CGNAT、userinfo、non-http が `PackUrlsTest:42-80` / `SoundboardPackCoordinatorTest:28-51` / media validator test で guarded になった。

## R2. 実配布物 SHA 突合

手作業で ZIP と packwiz を読み、実 SHA-256 を再計算した。配布済みスクリプトと作業ツリーの修正版も一致する。

| 項目 | 実測値 / サイズ | 突合結果 |
|---|---|---|
| `FuguClientInstaller-1.0.6.zip` | SHA-256 **`fc2b9d622ab5a4854637b5fbff61bb909e91ca74507cc84d621dfeb665792c1d`** / 4,066,359 bytes | `latest.json` と一致 |
| ZIP 内 `FuguCompanion-0.1.7-S9.jar` | **`0db0d713e34816ec90cd3766b2ece2ddc55b913eafb4e7acab75af399851397e`** / 1,005,824 bytes | packwiz JAR・installer manifest と一致 |
| ZIP 内 Fabric API | `8de18d9f6a8a2a5b2120ef9e8bffb79cc9b75989c0c022c39c9dfc1bc3a29a99` / 2,531,175 bytes | pins と一致 |
| `packwiz/index.toml` | `2d1026eec17dbe222075a30c958a77cd9a89ba16a1e27aa25797f73520a5b817` | `pack.toml` と一致 |
| `fugu-companion.pw.toml` | `fb52f54866c43d354b87b87ffcb30a5864f9ae28a479502da57d98be38b48b70` | `index.toml` と一致 |
| ZIP 内 `Install-FuguClient.ps1` | ZIP / source とも `93910bcd78d834fc6cee6034d3c66bb5f9497601962ffd971b75dcbb17d38f91` | 最高版 1 本保持の新版を同梱 |
| ZIP 内 `installer-manifest.json` | ZIP / source とも `36c3d48eca895516d4fe4189adf739107704f78518e122d9ce676a1f152f56c2` | manifest 齟齬なし |
| ZIP 内 `messages.ja.json` | ZIP / source とも `21064d16a5008c15f90aa47c61c4b67a479802f2212c854e93ef2f3f3e057936` | O キー文言を同梱 |

配布物・公式テスト自体の整合性は取れているが、完了条件の `P0=0 / P1=0 / P2=0` は満たさないため、Round 2 は **NO-GO** とする。

---

# B-134 独立パトロール / デザイン・UX 監査（Round 3）

- 実施日: 2026-12-01
- 監査者: Kimi K3.1 Pro（単独セッション運用）
- 対象: Round 2 の残存 `B134-R2-001`〜`003`
- 方法: 修正後の一次コード・対象テスト・最新ログ・再生成配布物を直接確認。Java / PS1 / HTML は未編集、Gradle は未実行。
- **判定: GO**
- **件数: P0 = 0 / P1 = 0 / P2 = 0**
- Round 2 の残存 3 件はすべて **CLOSED**。新たな P0 / P1 / P2 は確認しなかった。

## R3. 個別解消判定

| R2 ID | 判定 | 独立監査結果 |
|---|---|---|
| B134-R2-001 | **CLOSED** | Core / Soundboard 双方が first-12-bytes-zero を検査し、`::`・`::1`・IPv4-compatible `::/96` の下位 4 bytes を IPv4 として拒否範囲に通す。指定された compatible 全入力の回帰テストを確認。公開 IPv6 と公開 mapped IPv6 は引き続き許可。 |
| B134-R2-002 | **CLOSED** | `DEFAULT_PLAY_PAUSE_KEY = GLFW.GLFW_KEY_M` となり、P/O でも他 Companion 既定キーでもない。実登録も同じ定数を使用し、サイト・README・messages・installer の全表示が M に同期。旧 P / O は対象配布物から除去。 |
| B134-R2-003 | **CLOSED** | `sentToken` が SHA-1・effective URL・required を保持し、required flag だけが変化しても token mismatch として再送される。動的テストは任意 → 必須の再送と、同じ必須状態の再登録では非再送を確認。 |

### R2-001: IPv4-compatible の遮断

- `fugu-core-api/src/main/java/dev/fugu/api/pack/PackUrls.java:327-346`
- `fugu-soundboard/src/main/java/dev/fugu/soundboard/PackUrlGuard.java:258-277`

両実装とも `b[0..11] == 0` を明示し、`::` と `::1` をまず拒否、そのほかの `::/96` は `isPrivateIpv4Octets(b[12], b[13], b[14], b[15])` で分類する。したがって、Round 2 で指摘した `::127.0.0.1` / `::7f00:1` / `::192.168.1.1` のほか、`::10.0.0.1` / `::100.64.0.1` / `::169.254.1.1` も到達不能・非公開アドレスとして落ちる。

- `PackUrlsTest.java:51-57`: 上記 6 入力に加え、unspecified / mapped / ULA / link-local 等を検査。
- `SoundboardPackCoordinatorTest.java:35-40, 55-57`: 同じ compatible 入力の URL 遮断と delivery 非送信、`2606:4700:4700::1111` / `::ffff:8.8.8.8` の許可を確認。

### R2-002: M キーへの統一

- `JukeboxClientMod.java:34-39, 90-134` で全 6 キーを定数化し、play/pause は M。実 KeyMapping 登録は `DEFAULT_PLAY_PAUSE_KEY` を使用。
- `JukeboxKeybindDefaultsTest.java:15-44` は M と P/O の不一致、U/J/R/G/F8/F9/K/前後/音量との重複なし、および全キー一意性を検査。
- `distribution/patchnotes-site/fugu/index.html:97-126`、`messages.ja.json:29`、`README-ja.txt:51-59`、`はじめにお読みください.txt:51-59`、`Install-FuguClient.ps1:65` も M。
- `test-b134-installer.ps1:321-330, 337-346, 387-393` が M 必須・旧 P / O 禁止を表示面と script fallback の双方で検証。script は pure ASCII のまま。

### R2-003: required 動的変更の再送

- `CoreResourcePackCoordinator.java:89-114` で required 差分も refresh 対象。
- 同 `246-252` の token は `sha1Hex + "|" + effectiveUrl + "|req=" + ("1" / "0")`。
- 同 `254-288` の比較は suffix 全体を含め、SHA と URL は同じでも required が異なる旧 token を一致扱いしない。旧形式 token も新形式と一致せず、アップグレード後 1 回は正しいプロンプトへ更新される。
- `CoreResourcePackCoordinatorTest.java:234-273` は refresh hook ごしに、optional 初回送信、必須化時の 2 回目送信・`REQUIRED_PROMPT`、同一状態再登録では 3 回目を送らないことを確認している。

## R3. 公式検証・配布物の独立突合

- 最新 `docs/audits/b134-gradle-test.log:223-235` に `fugu-media-gateway:test` と **`BUILD SUCCESSFUL` / `80 actionable tasks: 80 executed`** を確認。提示値 12 モジュール / 205 suites / 733 tests / fail=0 / err=0 / skip=1、PS1 148 PASS / 0 FAIL、`git diff --check` EXIT=0 を採用。この監査で Gradle / PS1 の再実行は行っていない。
- 下表は手動で再計算した実 SHA-256。提示値、一次 JSON / TOML、ZIP 内ファイル、packwiz の全てが一致した。

| 項目 | 独立再計算値 | 結果 |
|---|---|---|
| `FuguClientInstaller-1.0.6.zip` | `3b20e09655663b9aa7dcd5052711169e194267f1e6a06ac4bc8720a81769153a` / 4,066,467 bytes | `latest.json` と一致 |
| `FuguCompanion-0.1.7-S9.jar` | `f8de2dc821ed37cd81c637f788a2207a6597dfb199096d43ea7a1a6cbb03abdc` / 1,005,933 bytes | packwiz JAR・installer manifest・ZIP 内 JAR が一致 |
| ZIP 内 Fabric API | `8de18d9f6a8a2a5b2120ef9e8bffb79cc9b75989c0c022c39c9dfc1bc3a29a99` / 2,531,175 bytes | pins と一致 |
| `packwiz/index.toml` | `2644968f4b532d2ad951617c7f8b6c016fcd104e4613199fee79f2a39e9cbc01` | `pack.toml` と一致 |
| `fugu-companion.pw.toml` | `24eb1179b5d902d2313b02e064f277aeed156ac07d62161ac237613f664a0cb7` | `index.toml` と一致 |
| ZIP 内 `Install-FuguClient.ps1` | ZIP / source とも `cfc93958a14723e6c214b9c708cf04112bbf43d973af1a7f387ab7cb9b0a7e68` | M キー版を同梱 |
| ZIP 内 `installer-manifest.json` | ZIP / source とも `602586b7087c9cf3b9148305b142c353227ea5a5f4e617948129090ebbf8f52a` | 一次 manifest と一致 |
| ZIP 内 `messages.ja.json` | ZIP / source とも `998867c32b89fc25355cafd0f6cf1a240f5cb3343649d8d1c922ef0c30536230` | M キー文言を同梱 |
| ZIP 内 `pins.json` | ZIP / source とも `11aea7c52c20431323c4002d8ddaca993cfb07edd5aeee6ca1ef692f20bca93b` | pin 齟齬なし |

**最終判定: GO（P0=0 / P1=0 / P2=0）**。Round 1 / Round 2 / Round 3 本文は履歴として保持し、この Round 3 を最新監査結果とする。

