# 認証の形: セッションを薄く締める

状態: **CLOSED**（2026-09-07）

根拠: `castle_project/docs/MAP.md` §4.5 / §5.4

## ゴール

- ログイン Cookie は署名付きセッション 1 本、`httponly`
- 表示情報は `/api/users/me`。クエリの `discord_id` を信じない
- 本番（localhost 以外）で `API_TOKEN` 未設定の `/send` を開けない
- `/auth/mock_login` はサーバー側で localhost だけ

## 非ゴール

- JWT / OAuth の作り直し、Bot 分割、Alembic
- 見た目の作り直し
- 全 API に CSRF トークンを足す

## ロックした判断

- Cookie に載せるのは `discord_id` だけ。名前・アバター・tier は DB から読む
- 古い `discord_id` など平文 Cookie はログイン／ログアウトで消す
- WebSocket の部屋入室もセッションから本人を取る。クエリの `discord_id` は使わない
- 署名鍵は `SESSION_SECRET` または `SECRET_KEY`、無ければ `DISCORD_CLIENT_SECRET`。localhost だけ開発用フォールバックを許す

## 手順

1. `api/deps.py` に署名セッションと `get_current_user` / WS 本人確認を置く
2. login / callback / mock_login / logout を新しい Cookie に切り替える
3. `editor.js` は `/api/users/me` を読む
4. 本番 Host で mock_login が 403、クエリ `discord_id` だけでは 401 になることを確認する
5. MAP §2.6 を更新する

## 完了条件

- [x] セッション Cookie が httponly
- [x] `/api/sessions?discord_id=...` だけでは入れない
- [x] localhost 以外の mock_login が拒否される
- [x] ボードが `/api/users/me` で名前を出す
- [x] MAP / STATUS を更新

2026-09-07: Cookie は `knt5_session`（httponly、中身は discord_id）。`editor.js` は `/api/users/me`。本番 Host の mock_login は 403、クエリだけの `/api/sessions` は 401、`API_TOKEN` 無しの `/send` は 503。

## 実装チャットへの依頼文

MAP の認証の形をやれ。Cookie を薄くして httponly にしろ。表示は `/api/users/me`。クエリの discord_id を信じるな。mock_login は localhost だけ。
