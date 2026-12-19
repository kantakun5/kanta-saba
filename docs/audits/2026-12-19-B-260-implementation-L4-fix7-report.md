# B-260 ClientBot CUT04 追加修正報告（ホスト設定隔離・per-tick JSON 括弧修正）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d7383934bffeUnDSSd1OtSwRvd`）
- 状態: 修正完了・`:fugu-companion-fabric:compileClientBotJava` BUILD SUCCESSFUL（実機・独立検証は指揮官側）

## 変更ファイル（1件のみ）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/JukeboxV2BotScenario.java`（+16 / −1）

## 変更点
1. **CUT04 中のホスト BOT 設定を OFF 固定**（`tickCut04BuildCells`）: クライアント自身の `jb headbang off` に加え `execute as fugubot2 run jukebox headbang off` を送信。ホストセッション（fugubot2）が 24m 以内で常時再生しているため、CUT04 中はホストのヘドバンを OFF に固定し、クライアントのプローブセッション（trk_v2cut04）のみで ON/OFF を対照する。ホストセッション自体は CUT05 の同期聴取用に停止しない。
2. **ON 区間はクライアントのみ ON**（`beginCut04Segment`）: コメントでホストが CUT04 中 OFF 維持であることを明記（コードの切替は従来どおりクライアントのみ）。
3. **復元で両方 ON**（`tickCut04Restore`）: `jb headbang on` と `execute as fugubot2 run jukebox headbang on` を送信し既定状態へ復元（チャット送信のみ、失敗は非致命）。
4. **`cut04-pertick.json` 括弧修正**（`writeCut04Evidence`）: セグメント終端を `json.append("}")` → `json.append("}}")` に変更し、`"mobs":{...}` とセグメントオブジェクトの両方を閉じるよう修正（最終 `]}` と整合、`buildCut04ReportJson` と同じ方式）。

## 確認
- `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-companion-fabric:compileClientBotJava --no-daemon` → BUILD SUCCESSFUL（10s）。
- `git diff` は上記1ファイルのみ。
- 未実施: 実機・JSON パース確認（指揮官側で再実行）、独立パトロール（指揮官側で実施）。
