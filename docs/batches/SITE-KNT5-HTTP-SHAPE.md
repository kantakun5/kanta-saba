# HTTP の形: ルーターをパッケージへ切る

状態: **CLOSED**（2026-09-07）

根拠: `castle_project/docs/MAP.md` §4.3 / §5.2

## ゴール

- `api/routers.py` をパッケージに切る（auth / sessions / cloud / discord / users / pages、WebSocket は `api/websocket.py`）
- `get_current_user` など認証の入口は `api/deps.py`
- URL は今と同じ（`/app/board` `/session/` `/api/sessions` `/ws/...`）
- `main.py` はこれまでどおり `from api.routers import router`

## 非ゴール

- 認証の締め（httponly、署名 Cookie、mock_login 制限）
- Bot 分割、サービス層の抽出、挙動の変更
- フロントの変更

## ロックした判断

- 切るだけ。関数の中身は移す。パスもレスポンスも変えない
- セッション横断の処理（DM 確保、チャット保存、ボード AI）は `api/session_ops.py`。サービス層への引っ越しは次々回
- `test_risk_fixes.py` は新しい置き場を見る

## 手順

1. `api/deps.py` / `api/session_ops.py` / `api/websocket.py` / `api/routers/*.py` を置く
2. `api/routers.py` を消す
3. `from api.routers import router` で起動できることを確認する
4. 主要 URL が 200/302 で生きていることを確認する
5. MAP §2.3 を更新する

## 完了条件

- [x] `api/routers.py` が無い
- [x] `GET /app/board` と `GET /app/cloud` が返す
- [x] `/api/sessions` と `/auth/login` のパスが残っている
- [x] MAP / STATUS を更新

2026-09-07: `api/deps.py`、`api/session_ops.py`、`api/websocket.py`、`api/routers/{pages,auth,users,sessions,cloud,discord}.py`。`main.py` は `from api.routers import router` のまま。TestClient で `/app/board` `/app/cloud` 200、`/auth/login` 307、`/api/sessions` 401。`test_risk_fixes.py` は `deps.py` と `routers/discord.py` を見る。

## 実装チャットへの依頼文

MAP の HTTP の形をやれ。routers.py をパッケージへ切れ。URL は変えるな。認証の締めはするな。
