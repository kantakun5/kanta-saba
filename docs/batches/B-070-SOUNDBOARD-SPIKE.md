# B — 角笛 Soundboard の下調べ（I-006）

状態: **CLOSED**（2026-10-11。ユーザー判断「簡単版」→ [B-071](B-071-HORN-SOUNDBOARD.md)。試運転はしない）  
設計: [plans/01-DISCORD-HUB.md](../../plans/01-DISCORD-HUB.md) §10（Q-015 / D-049 / D-050）  
ユーザー判断（2026-10-11）: **先に下調べ**。作るかは結果を見て決める。

## 設計の要点（再掲）

角笛（ヤギの角笛）で、Discord サーバーのサウンドボードの音を鳴らす。GUI で音を選んで角笛に割り当てる。音量はプレイヤーが調整、クールダウンなし、聞こえる範囲 約 32 ブロック。再生は CustomDiscs、変換は外部の `MediaConversionSandbox`（Paper の JVM で音を読まない）。Simple Voice Chat が運び役。

## ゴール

1. CustomDiscs と Simple Voice Chat（サーバー・Fabric クライアント）の **Minecraft 26.2 / Paper 26.2 / Fabric 26.2 対応版** があるか、版・配布元・ライセンス・依存を調べる
2. CustomDiscs が **ヤギの角笛** で鳴らせるか（ディスクだけか）、任意の音声を API やコマンドで渡せるか
3. Discord のサウンドボードの音を Bot で取得できるか（API、権限、形式）
4. 上の結果から、作るなら何をどこに作るか（`fugu-discord-hub` の `SoundboardBridge`、変換の置き場、配布物に Simple Voice Chat を足す必要）と、代わりの案（外部プラグインなし）を比べた表

## 非ゴール

- 実装、本番、プラグインの常設
- 検証サーバーでの試運転（親が別の作業の合間に 1 回だけ行う。下の手順 3）

## ロックした判断

- 調べ物はネットと配布ページと公式ドキュメント。jar を落とす場合は `C:\fugu-work\spikes\soundboard\` に置き、リポジトリと検証サーバーには入れない
- 結果は `docs/ops/S-SOUNDBOARD-SPIKE.md` に書く（版、URL、ハッシュ、対応可否、角笛可否、案の比較、推し）

## 手順

1. 調べる（Composer 2.5）
2. 親が結果を読んで、試運転の価値があるか判断
3. （価値があれば）親が検証で 1 回だけ試運転。結果を追記
4. ユーザーに「作る / 簡単版 / やめる」を聞く。計画書 CLOSED

## 完了条件

- [x] `docs/ops/S-SOUNDBOARD-SPIKE.md` に対応版・角笛可否・Discord 側の取得可否・案の比較がある
- [x] ユーザーの判断が記録されている

## 結果（2026-10-11）

設計どおりの部品（CustomDiscs 6.0.4、Simple Voice Chat 2.6.24、PacketEvents 2.13.0）は 26.2 対応版があり、角笛も Discord のサウンドボード取得もできる。ただし全員に Simple Voice Chat の mod が要り、playit にボイス用の UDP トンネルを別に作る必要がある。ユーザーは **簡単版**（外部プラグインなし、Discord とつながない、用意した音を角笛で鳴らす）を選んだ。jar は `C:\fugu-work\spikes\soundboard\` にあり、リポジトリと検証には入れていない。
