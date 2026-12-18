# ワークスペース・アーカイブ整理記録（2026-12-19）

## 方針
- ユーザー指示「アーカイブ掃除を進める」に基づき、**main へ統合済みでクリーンな worktree** と**統合済みローカルブランチ**だけを削除した。
- 未統合・未コミット変更・別セッション実行中の worktree／ブランチは触らず保持した。
- B-243a は別セッションが Gate 3 実機検証を実行中だったため一切接触していない。

## 1. 削除した worktree（6 件）
| ブランチ | パス | 状態 |
|---|---|---|
| `feat/b209-ashvald-boss` | `C:\fugu-wt\wt-b209-ashvald-boss` | main 統合済み・clean |
| `feat/b249h-kantalab-mocap-reel` | `...\779a04\b249h-kantalab-mocap-reel` | main 統合済み・clean |
| `feat/b238-navigation-wave-c` | `...\779a04\wt-b238-navigation-wave-c` | main 統合済み・clean |
| `feat/b245-life-jobs-revival` | `...\779a04\wt-b245-life-jobs-revival` | main 統合済み・clean |
| `feat/b215-tab-overhaul-pay` | `C:\fugu-wt\wt-b215-tab-overhaul-pay` | 旧参照用 worktree のみ削除。**ブランチは Phase 2 `/pay` 用に保持** |
| `wip/jolly-wolf-tab-pay` | `...\779a04\jolly-wolf` | 旧 WIP アーカイブ。**ブランチは保持** |

- `C:\fugu-wt` は空になったため削除した。
- `git worktree prune` 済み。

## 2. 削除した main 統合済みローカルブランチ（28 件）
`feat/b168-discord-chat-emoji`, `feat/b179-market-finale`, `feat/b180-tax-treasury-signshop`, `feat/b183-pet-back-accessory`, `feat/b183-vanilla-mc-textures`, `feat/b185-gourmet-cooking`, `feat/b188-signshop-treasury-ui`, `feat/b189-discord-emoji-guild-pin`, `feat/b194-discord-event-log-channel`, `feat/b195-partb-live-verify`, `feat/b209-ashvald-boss`, `feat/b210-lounge-world-roulette`, `feat/b215r-tab-reintegration`, `feat/b216-lounge-world-blackjack`, `feat/b217-lounge-cointoss-duel`, `feat/b218-lounge-chinchiro-duel`, `feat/b234a-fugu-tv-core-and-models`, `feat/b235-lounge-lifegame`, `feat/b238-navigation-wave-c`, `feat/b240-cooking-ui-and-visual`, `feat/b242-fugu-map`, `feat/b242a-map-core-and-spi`, `feat/b242b-map-paper`, `feat/b242g-map-web-ibm-font`, `feat/b245-life-jobs-revival`, `feat/b249h-kantalab-mocap-reel`, `feat/b254-network-resilience`, `feat/b256-paper-jvm-and-media-route`

## 3. 並列調整台帳から削除した stale レーン（3 件）
- `ses-b210-lounge-world-roulette`
- `ses-b215-tab-overhaul-pay`
- `ses-b249h-kantalab-mocap-reel`

## 4. 保持した worktree（理由）
| ブランチ | 状態・理由 |
|---|---|
| `feat/b243-legacy-plugins` | 別セッションが Gate 3 実機検証を実行中（実行中は未接触） |
| `feat/b251-boss-life-circulation` | 実装済み・検証待ち（停止中・clean） |
| `feat/b221-g2b-pins` | 別セッション進行中（ahead 1・clean） |
| `feat/b239-navigation-wave-d` | 別セッション進行中 |
| `feat/b230-raid-hardening` | 別セッション進行中 |
| `feat/b260-cooking-gathering` | 別セッション進行中（dirty） |
| `feat/b245b-life-slice2b` | 別セッション進行中 |
| `feat/b233b-fugu-blocks-paper` | 作業中・dirty あり |
| `feat/b234b-fugu-tv-paper` | 作業中・未統合 |
| `chore/b166-real-client-shots`（`b165-market-boards`） | 旧 WIP・未コミット変更 3 件あり保持 |
| `feat/b169-pet-reborn` | 旧 WIP・未コミット変更 2 件あり保持 |
| `feat/design-boss-combat-life` | 未追跡設計メモ 2 件あり保持 |
| `wip/quiet-wolf-b135-b138-menu-hub-ui` | 旧 WIP・未コミット変更あり保持 |
| detached（`quiet-pixel`） | 旧アーカイブ・未コミット変更あり保持 |
| detached（`sunny-river`） | 旧アーカイブ・未コミット変更あり保持 |

## 5. 結果
- worktree は整理後 16 件（main 含む）。未統合・未コミットの旧アーカイブはデータ保全を優先して残した。
- main の機能コード・設定・本番環境には未接触。
