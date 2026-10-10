# S10 AI workers — ホストスモーク（S10-0〜S10-3）

更新: 2026-08-10  
ランタイム: Paper `Desktop\26.2` + 別プロセス EconomyProposalWorker

## 起動

```powershell
# Worker（別窓）— 任意で Kimi キー
# Desktop\26.2\ai-worker\kimi-api-key.txt に Moonshot キー1行（git禁止）
ai-worker\start-worker.bat
```

Paper に `FuguCore` + `FuguProposalBridge.jar`（stage `-StageS10`）。**再配置後は Paper 再起動 + worker 再起動。**

## ゲーム内（D-047 auto-apply）

```text
/fuguai status
/fuguai export
/fuguai pull          # verify → AUTO-APPLY（±3%内・approve不要）
/fuguai list
/fuguai show <proposalId>
/fuguai prices        # seed 後は diamond/iron/coal 等が最初からある
/fuguai forge-test
/fuguai approve …     # auto 失敗時フォールバック（bootstrap中は1人で可）
```

config（`plugins/FuguProposalBridge/config.yml`）:
- `auto-apply-within-guardrail: true`
- `bootstrap-until: "2026-08-12T02:00:00+09:00"` — この時刻まで **15分ごと** schedule + Core **15分** cooldown + **dual OP 承認オフ** + **±3% 制限オフ**
- 以降は 24h schedule / 24h cooldown / dual approve / ±3% に自動復帰
- 価格反映時はログに `相場価格更新 … minecraft:diamond 100円 → 115円` 形式で出る

### S10-0〜S10-2

- status / pull / forge-test / dual approve 経路（S10-2 は kimi=true）

### S10-3 / D-047 期待

- Core 起動で Oracle **seed**（diamond=100, iron=10, …）
- `/fuguai pull` で **AUTO-APPLY**（OP 2人不要）→ `/fuguai prices` 更新
- 同一 target cooldown: bootstrap 中 **15分** / 以降 **24h**
- bootstrap 中は **±3% なし**（5:00 JST 以降に復帰）
- **残高は不変**
- 定期スケジュールは worker UP 時のみ
- フル D-019 step-up は deferred（当面 dual stub）

**S10-0 LIVE PASS 2026-08-09** — dual → `ACCEPTED_STUB` / forge-test PASS。

**S10-1 LIVE PASS 2026-08-09** — export/pull live obs。

**S10-2 LIVE PASS 2026-08-09** — kimi pull + dual → `ACCEPTED_STUB`。

**S10-3 LIVE PASS 2026-08-09** — dual → `APPLIED Oracle v1` `minecraft:diamond:100.0->102.0;minecraft:iron_ingot:10.0->10.2`（残高不変）。

### Aggregate v2（2026-08-13）

- `sourceVolumeMinor` / `sinkVolumeMinor` は **直近24h** の `system:source` 発行 / `system:sink` 焼却（正の値）
- JSON に `catalog[]`（live Oracle）と `basketIndex` を同梱。heuristic / Kimi はこれを `current` にする
- サーバーショップ購入が sink に入る → [SERVER-SHOP-SMOKE.md](SERVER-SHOP-SMOKE.md)
