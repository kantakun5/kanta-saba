# 設計メモ: T-COMPANION-REQUIRED-DOCS（参加に Fugu Companion 必須の方針追記・書き換え）

- **作成日**: 2026-12-06
- **作成者**: 指揮官（Gemini 4 Neon）
- **計画書**: [T-COMPANION-REQUIRED-DOCS.md](../batches/T-COMPANION-REQUIRED-DOCS.md)

---

## 1. 背景と合意仕様

これまで本プロジェクトでは、サーバー側 configuration-phase hello ゲートが未実装であったため、`AGENTS.md`・`docs/NEXT-CONTEXT.md`・`docs/STATUS.md`・`B-092-PROD-DEPLOY.md` に「`companion-required: false` 維持」、プレイヤー向け案内（`distribution/patchnotes-site/fugu/index.html` 等）に「接続自体はできることがある」と記載されていた。

2026-12-06 にユーザーから以下の方針確定と実施承認を得た：
1. **サーバー参加には Fugu Companion（Fabric 26.2 Mod）の導入が必須**（バニラ未導入では参加不可）。
2. 今後の新機能・UI 開発も **Companion 導入前提** としてよく、非 Mod プレイヤー向け代替チェスト GUI の新規作成を必須制約としない（既存互換や 2-Bot 検証導線が必要な場合のみ任意維持）。
3. 対象範囲は **開発ルール・AI 引き継ぎ文書・設計文書（Lane A）＋プレイヤー向け案内（Lane B）すべて**。
4. 現在別セッション `ses-b200-companion-required`（`feat/b200-companion-required-gate`）が `B-200`（configuration-phase hello ＆ `companion-required: true` ゲート実装）を進行中であるため、**`B-200` が `main` 統合されるまでの過渡期に限り、設定ファイルだけ先行して `companion-required: true` に変更しない技術注記**を併記する。
5. 本番環境（`26.2 - コピー`）・`distribution/client-installer/pins.json`・配布 ZIP・Java ソース・`config.yml` は本タスクで変更しない。

---

## 2. レーン別ファイル変更仕様

### Lane A: 開発ルール・プロジェクト文書（7 ファイル）

| # | ファイル | 変更対象箇所 | 書き換え・追記内容 |
|---:|---|---|---|
| A-1 | `AGENTS.md` | `## 基本ルール`、`## 安全・保護ルール`（L26-29） | ①基本ルールに「**参加は Fugu Companion 必須**（2026-12-06 方針確定・バニラ参加不可・新機能も Companion 前提でよく非 Mod 代替チェスト GUI の新規作成は必須としない）」を追記。<br>②技術的に危険な制約 1 を「参加は Fugu Companion 必須（方針確定）。ただし `B-200`（configuration-phase hello）が `main` 統合されるまでの過渡期のみ、設定だけ先行して `companion-required: true` へ変更しない（未統合のまま `true` にすると Companion 利用者も切断/fail-open される。統合後は `true` へ切替）」へ書き換え。<br>③制約 3（`B-092`）の `(2)` を「`B-200` 統合済みなら `companion-required: true`（未統合の過渡期のみ誤切断回避のため `false`）」へ更新。 |
| A-2 | `README.md` | 冒頭（L3-4）、`fugu-companion-fabric`（L82）、`## Safety defaults`（L137-141） | ①冒頭に「参加には **Fugu Companion（Fabric 26.2 Mod）の導入が必須**」を追記。<br>②モジュール表の `fugu-companion-fabric` に「参加必須クライアント Mod」を明記。<br>③Safety defaults に「参加は Companion 必須方針確定（`B-200` ゲート統合前の過渡期のみ設定先行 `companion-required: true` 不可、統合後に `true` 切替）」を追記。 |
| A-3 | `docs/NEXT-CONTEXT.md` | §2（L91-98）、§4（L122）、§5（L126-130） | ①§2 本番行（L92）を「参加は Fugu Companion 必須方針へ確定。`B-200` ゲート統合後に `companion-required: true` へ切替（未統合の過渡期のみ誤切断回避のため `false`）」へ更新。<br>②§2 Companion 行（L97）に「**サーバー参加に必須（バニラ参加不可方針）**」を追記。<br>③§4 危険技術制約（L122）を `AGENTS.md` と完全一致させる（参加は Companion 必須・新機能の非 Mod 代替 GUI 必須化解除・`B-200` 統合前の設定先行 `true` 禁止・`B-092` 手順整合）。<br>④§5 次に進める候補に `B-200`（Companion 必須ゲート実装・別セッション進行中）を追記。 |
| A-4 | `docs/STATUS.md` | スコープ表（L19）、最新完了ライン（L50 付近）、残件 §2（L132）、ピン（L157）、モジュール表 #9（L182） | ①L19 `D-022` 行を「**参加は Fugu Companion 必須へ方針確定**・`B-200` で configuration-phase hello ＆ `companion-required=true` ゲート実装中（`B-200` 統合前の過渡期のみ設定先行 `true` 禁止）。人 2 名承認・完全 maintenance FSM・verified cold backup は未実装」へ更新。<br>②L132 技術制約見出し・本文を「**参加要件（Fugu Companion 必須・方針確定）＆過渡期注記**」へ書き換え（新機能での非 Mod 代替 UI 必須化解除・`B-200` 統合後の `true` 切替を明記）。<br>③L157 ピン欄および L182 モジュール表 #9 `fugu-companion-bridge` を同方針＋過渡期注記へ統一。<br>④最新完了ライン先頭に `T-COMPANION-REQUIRED-DOCS` 行の雛形を追加（最終テスト後に検証結果を確定させる）。※過去の完了バッチ行（`B-169`〜`B-196`）は当時の検証事実メモのため書き換えない。 |
| A-5 | `docs/batches/B-092-PROD-DEPLOY.md` | P0 注意（L9）、決定事項（L17）、ロック判断 #2（L74）、本番確認（L122） | 4 箇所すべて「方針は **参加に Fugu Companion 必須（`companion-required: true`）**。`B-200`（configuration-phase hello）が `main` 統合・検証済みであることを確認して `true` へ切り替える（未統合の過渡期のみ、Companion 利用者の誤切断回避のため一時的に `false`）」へ統一し、同ファイル内のゴール（L34）・完了条件（L141）「同じ日に Companion 必須とリンク必須」と整合させる。 |
| A-6 | `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` | §5（L226-228） | サーバー参加は Fugu Companion 必須（2026-12-06 方針確定）のため新規画面は原則 Companion 専用画面（`Screen` / HUD）として設計する旨を追記し、§5 は「既存のサーバー側 `Inventory` GUI（`/menu chest`・`classic` コマンド・2-Bot 検証向け互換 GUI 等）を保守・追加する場合のルール」として位置づけを明確化する。 |
| A-7 | `docs/progress/ROUTE-VS-NOW.md` | 工程 9（L37）、二つのホーム表（L112）、残件 1（L120） | 2026-12-06 方針確定（参加に Fugu Companion 必須、`B-200` で configuration-phase hello ＆ `companion-required=true` 実装中、統合前の過渡期のみ `false`）を反映し、矛盾をなくす。 |

### Lane B: プレイヤー向け案内（6 ファイル：`fugu/slot.html` はパトロール P2-2 追補で追加）

| # | ファイル | 変更対象箇所 | 書き換え・追記内容 |
|---:|---|---|---|
| B-1 | `distribution/patchnotes-site/fugu/index.html` | `#join`（L32-58）、`#install`（L60-66）、`#faq`（L401-408） | ①`lead-plain` に「**参加には専用 Mod（Fugu Companion）の導入が必須です**（バニラのままでは参加できません）」を明記。<br>②`connect-box`「入る前に」を「Java 版（有料）と**下の Fugu Companion インストーラーの導入が必須**です（バニラでは参加できません）」へ明確化。<br>③バッジ L53 を `Fugu Companion 必須` に明確化。<br>④`#install` のピルを `MUST READ · 参加に必須`、見出しを `クライアント導入（Fugu Companion 必須）` にし、導入リード文冒頭に「このサーバーへ参加するには Fugu Companion の導入が必須です（バニラのままでは参加できません）。」を明記。<br>⑤FAQ「入れません / 接続を拒否されます」に Companion 未導入・旧版では参加不可である旨を追記。<br>⑥FAQ「バニラのままではダメですか？」（L406-408）の旧回答「接続自体はできることがありますが〜」を全面書き換えし、「ダメです。参加には Fugu Companion の導入が必須で、バニラのままでは参加できません。専用画面・残高 HUD・職スキルキー・画像投稿などもすべて Companion 前提のため、このページのインストーラーを導入して起動してください。」とする。 |
| B-2 | `distribution/patchnotes-site/index.html` | Minecraft 案内カード（L47） | 「アドレス、**参加に必須の Companion インストーラー**、コマンド、コインとガチャ。友達が最初に読むページです。」へ更新。 |
| B-3 | `distribution/client-installer/はじめにお読みください.txt` | 冒頭（L4-5） | 「この鯖への参加には **Fugu Companion の導入が必須**です（バニラのままでは参加できません）。専用画面・HUD・職スキルキー・画像アップロードなども Companion が必要です。」へ書き換え。 |
| B-4 | `distribution/client-installer/README-ja.txt` | 冒頭（L4-5） | `はじめにお読みください.txt` と完全一致させる。 |
| B-5 | `distribution/client-installer/README.txt` | 冒頭（L4） | `Fugu Companion (Minecraft 26.2 + Fabric) is REQUIRED to join this server (vanilla clients cannot join).` へ明確化。 |
| B-6 | `distribution/patchnotes-site/fugu/slot.html` | `#hud`（L187-189） | パトロール P2-2 追補。「Companion を入れていると」「クライアントが古い・未導入なら」の未導入前提表現を「座っているあいだ、Companion により〜」「コマンドから確認する場合は `/slot odds`」へ整合。 |

---

## 3. 検証・受け入れ基準

1. **非対象保護チェック**: `git status` / `git diff --name-only` で、禁止対象（`pins.json`・`out/`・`payload/`・Java・`config.yml`・`FuguGachaTickets.zip`・過去アーカイブ）への変更が 0 件であること。
2. **独立パトロール（`gemini-4-neon`）**: 全 12 変更ファイルの差分レビュー・表記揺れ・矛盾・「接続自体はできることがある」「`companion-required: false` 維持（無条件）」の取り残し・HTML 構造/リンク健全性を検査し、**PASS（P0: 0 / P1: 0）** であること。
3. **自動テスト＆構文チェック**:
   - UTF-8（文字化けなし）および `fugu/index.html` / `index.html` の HTML 構造チェック（タグ閉じ漏れ・不正属性なし）。
   - 既存関連単体テスト `:fugu-companion-bridge:test :fugu-core-plugin:test` の実行＆ログ保存（`docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log`）。
4. **統合＆片付け**: `fugu-coord.ps1 acquire -Resources merge -Wait` ＋ `check-main-clean` を通過して `main` へ統合し、`release` → `lane-done` → worktree 削除まで完了すること。
