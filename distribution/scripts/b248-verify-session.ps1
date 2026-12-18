#Requires -Version 5.1
# B-248 Gate 3 verification orchestrator (single outer lease + snapshot/restore).
# Acquires ONE outer fugu-coord lease (verify-server,gui-client), keeps it alive
# with an independent supervisor heartbeat process, runs the inner scripts with
# -SkipCoord/-NoCoord, and guarantees a same-consistency-point snapshot/restore
# with SHA-256 read-back and frozen-set equality. On lease loss it forbids new
# writes/starts/restores and quarantines the slot instead of handing it back.
# ASCII-only on purpose: Windows PowerShell 5.1 may read BOM-less UTF-8 as ANSI.

param(
  [string]$Slot = "slot-2",
  [string]$Target = "",
  [string]$Owner = "ses-b248-gacha-ticket-pity",
  [int]$TtlMinutes = 30,
  [int]$HeartbeatIntervalSec = 60,
  [int]$DurationMinutes = 240,
  [string]$CoordDir = "",
  [string]$ProvenancePath = "",
  [switch]$SkipDeploy,
  [switch]$Mock
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

$script:BatchId = "B-248"
$script:IsolationUuid = "00000000-0000-4000-8000-00000000b248"
$script:IsolationBot = "fugubot3"
$script:RealBotUser = "fugubot1"
$script:StopMarginSec = 150

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  $Root = Get-FuguRepoRoot $PSScriptRoot
  if (Get-Command Ensure-FuguWorktreeArtifacts -ErrorAction SilentlyContinue) {
    Ensure-FuguWorktreeArtifacts $Root | Out-Null
  }
  $JavaHome = Get-FuguJavaHome $Root
} else {
  $Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
  $JavaHome = "C:\fugu-work\tools\jdk-25"
}
$JavaExe = Join-Path $JavaHome "bin\java.exe"
$PaperJvmScript = Join-Path $PSScriptRoot "fugu-paper-jvm.ps1"
if (-not (Test-Path -LiteralPath $PaperJvmScript)) { throw "fugu-paper-jvm.ps1 not found: $PaperJvmScript" }
. $PaperJvmScript
$CoordScript = Join-Path $PSScriptRoot "fugu-coord.ps1"
$StageScript = Join-Path $PSScriptRoot "stage-prod-26.2.ps1"
$LiveTestScript = Join-Path $PSScriptRoot "live-test.ps1"
$RealClientScript = Join-Path $PSScriptRoot "real-client-test.ps1"
if (-not $ProvenancePath) {
  $ProvenancePath = Join-Path $Root "docs\audits\2026-12-13-B-248-verification-provenance.json"
}
$LedgerExportPath = Join-Path $Root "docs\audits\2026-12-13-B-248-evidence-shots\09-gacha-drop-pity-ledger.json"

$script:RunId = (Get-Date -Format "yyyyMMddTHHmmss") + "-" + $Slot + "-" + [guid]::NewGuid().ToString("N").Substring(0, 8)
$script:SessionDir = Join-Path $env:LOCALAPPDATA ("fugu-verify\b248-sessions\" + $script:RunId)
$script:SnapshotDir = Join-Path $script:SessionDir "snapshot"
$script:LogDir = Join-Path $script:SessionDir "logs"
$script:SupervisorStatePath = Join-Path $script:SessionDir "supervisor-state.json"
$script:SupervisorStopPath = Join-Path $script:SessionDir "supervisor.stop"
$script:SupervisorProc = $null
$script:LeaseId = ""
$script:LeaseSlot = ""
$script:LeaseTargetPath = ""
$script:LeaseServerPort = 0
$script:LeaseRconPort = 0
$script:LevelName = "world"
$script:TargetFull = ""
$script:Runs = @()
$script:PythonHelper = Join-Path $script:SessionDir "b248-sql-helper.py"
$script:ExitCode = 1
$script:Quarantined = $false
$script:QuarantineRecord = $null
$script:QuarantinePath = Join-Path $script:SessionDir "quarantine.json"
$script:TestFailure = ""
$script:FatalError = ""
$script:RestoreOk = $false
$script:RestoreDetail = $null
$script:FreezePre = @()
$script:FreezePostTests = @()
$script:FreezePostIsolation = @()
$script:FreezePostRestore = @()
$script:Checkpoints = @()
$script:IsolationResult = $null
$script:RestartCheck = $null
$script:LedgerExportRecord = $null
$script:DeployedJars = @()
$script:SnapshotManifestHash = ""
$script:SnapshotFileCount = 0

function Write-Utf8File([string]$Path, [string]$Text) {
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllBytes($Path, $enc.GetBytes($Text))
}

function Get-Sha256File([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Sha256Text([string]$Text) {
  $enc = New-Object System.Text.UTF8Encoding $false
  $bytes = $enc.GetBytes($Text)
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $hash = $sha.ComputeHash($bytes)
  } finally {
    $sha.Dispose()
  }
  return -join ($hash | ForEach-Object { $_.ToString("x2") })
}

# Windows PowerShell 5.1: a Process returned by Start-Process -PassThru loses
# its ExitCode (becomes $null, which [int] casts to 0) unless Handle is cached
# immediately after start. Cache it for every PassThru process in this script.
function Cache-ProcessHandle($Proc) {
  if ($null -eq $Proc) { return }
  try { $null = $Proc.Handle } catch { }
}

# Fail-closed exit code: a missing/null ExitCode is a failure (fallback), never 0.
function Get-ProcessExitCodeSafe($Proc, [int]$FallbackCode) {
  if ($null -eq $Proc) { return $FallbackCode }
  try {
    $Proc.Refresh()
    if (-not $Proc.HasExited) { return $FallbackCode }
    if ($null -eq $Proc.ExitCode) { return $FallbackCode }
    return [int]$Proc.ExitCode
  } catch {
    return $FallbackCode
  }
}

function ConvertTo-FullPathSafe([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  if (Get-Command ConvertTo-FuguFullPath -ErrorAction SilentlyContinue) {
    return ConvertTo-FuguFullPath $PathText
  }
  $trimmed = $PathText.Trim()
  if (-not [System.IO.Path]::IsPathRooted($trimmed)) {
    $trimmed = Join-Path (Get-Location).ProviderPath $trimmed
  }
  return [System.IO.Path]::GetFullPath($trimmed)
}

function Normalize-PathKey([string]$PathText) {
  $full = ConvertTo-FullPathSafe $PathText
  return $full.TrimEnd('\', '/').ToLowerInvariant()
}

function Test-HasProdCopyMarker([string]$Text) {
  if ([string]::IsNullOrEmpty($Text)) { return $false }
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  if ($bytes.Length -lt $needle.Length) { return $false }
  for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function Assert-NotProduction([string]$PathText) {
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) {
      throw "REFUSAL: production path refused: $PathText"
    }
    return
  }
  $full = ConvertTo-FullPathSafe $PathText
  $pieces = @($PathText, $full) + @($full -split "[\\/]")
  foreach ($piece in $pieces) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if (Test-HasProdCopyMarker $piece) {
      throw "REFUSAL: production path refused: $PathText"
    }
    if ($piece.StartsWith("26.2 - ") -or $piece.Contains("26.2 - ")) {
      throw "REFUSAL: production path refused: $PathText"
    }
  }
}

function Invoke-CoordJson([string[]]$CoordArgs) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $CoordScript @CoordArgs 2>&1
    $code = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEap
  }
  $lines = @($raw | ForEach-Object { if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" } })
  $text = ($lines -join "`n").Trim()
  $obj = $null
  if ($text) {
    try {
      $obj = $text | ConvertFrom-Json
    } catch {
      for ($i = 0; $i -lt $lines.Length; $i++) {
        $cand = $lines[$i].Trim()
        if ($cand.StartsWith("{") -and $cand.EndsWith("}")) {
          try { $obj = $cand | ConvertFrom-Json; break } catch { }
        }
      }
    }
  }
  return [pscustomobject]@{ ExitCode = $code; Text = $text; Data = $obj }
}

function New-PythonHelper {
  $py = @'
import hashlib
import json
import os
import sqlite3
import sys
import time
import uuid as uuidlib
from datetime import datetime, timezone

def emit(obj):
    print(json.dumps(obj, ensure_ascii=True))

def connect_rw(db):
    con = sqlite3.connect(db, timeout=10)
    con.execute("PRAGMA busy_timeout=5000")
    return con

def connect_ro(db):
    uri = "file:" + db.replace("\\", "/") + "?mode=ro"
    con = sqlite3.connect(uri, uri=True, timeout=10)
    con.execute("PRAGMA busy_timeout=5000")
    return con

def tables(con):
    return set(r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'"))

def cols(con, t):
    return [r[1] for r in con.execute("PRAGMA table_info(" + t + ")")]

def pick(colnames, candidates):
    low = {}
    for c in colnames:
        low[c.lower()] = c
    for cand in candidates:
        if cand.lower() in low:
            return low[cand.lower()]
    return None

def cmd_checkpoint(db):
    if not os.path.exists(db):
        emit({"exists": False, "ok": True, "busy": 0, "log": 0, "checkpointed": 0, "note": "absent"})
        return
    con = connect_rw(db)
    try:
        row = con.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone()
        busy, logn, chk = int(row[0]), int(row[1]), int(row[2])
        emit({"exists": True, "ok": (busy == 0 and chk == logn), "busy": busy, "log": logn, "checkpointed": chk})
    finally:
        con.close()

def cmd_freeze(db):
    if not os.path.exists(db):
        emit({"keys": []})
        return
    con = connect_ro(db)
    try:
        ts = tables(con)
        out = []
        specs = [
            ("payment_attempts", ["attempt_id"], "state",
             "state IN ('PENDING_CHARGE','CHARGE_CONFIRMED_PENDING_FULFILL','CHARGE_UNKNOWN_FROZEN','CHARGE_CONFIRMED_UNFULFILLED_FROZEN','REFUND_PENDING','REFUND_UNKNOWN_FROZEN','FROZEN_AWAITING_CORE_RECONCILE','LEDGER_CONTRADICTION_FROZEN')"),
            ("ticket_consumptions", ["attempt_id"], "state",
             "state IN ('RESERVED','CONSUMPTION_UNKNOWN_FROZEN')"),
            ("delivery_entitlements", ["delivery_id"], "state",
             "state IN ('DELIVERY_DISPATCHED_VERIFYING','PARTIAL_DELIVERED_PAUSED','DELIVERY_UNKNOWN_FROZEN')"),
            ("casino_wager_pending_holds", ["reservation_id"], "state",
             "state IN ('RESERVED','WAGER_RESERVATION_FROZEN')"),
            ("companion_request_ledger", ["player_uuid", "request_id"], "ack_status",
             "ack_status IN ('PENDING','FROZEN')"),
        ]
        for table, pkcands, statecol, where in specs:
            if table not in ts:
                continue
            cs = cols(con, table)
            pk = []
            ok = True
            for cand in pkcands:
                got = pick(cs, [cand])
                if got is None:
                    ok = False
                    break
                pk.append(got)
            st = pick(cs, [statecol])
            if not ok or st is None:
                continue
            w = where
            if table == "delivery_entitlements":
                uq = pick(cs, ["unknown_qty"])
                if uq is not None:
                    w = w + " OR CAST(" + uq + " AS INTEGER) > 0"
            sel = ", ".join(pk + [st])
            for r in con.execute("SELECT " + sel + " FROM " + table + " WHERE " + w):
                key = table + ":" + "|".join(str(x) for x in r[:-1]) + ":" + str(r[-1])
                out.append(key)
        if "slot_spins" in ts:
            # Frozen set must exactly match GachaLedgerExportTool.countDisallowedSlotSpins:
            # allowed iff (SETTLED_TICKET_EVALUATED + stats_recorded=1 + jackpot terminal per
            # jackpot_required) OR (PRE_HOLD_CONFIRMED_CANCELLED / NOT_STARTED_CANCELLED +
            # stats_recorded=0 + jackpot NOT_STARTED + hold/settle/win_transfer NOT_STARTED).
            # Everything else (incl. jackpot_state STARTED/JACKPOT_UNKNOWN_FROZEN and rows whose
            # allowed predicate is NULL/unknown) is frozen. IS NOT 1 keeps SQL UNKNOWN rows frozen.
            cs = cols(con, "slot_spins")
            pk = pick(cs, ["spin_id"])
            stc = pick(cs, ["state"])
            sr = pick(cs, ["stats_recorded"])
            jr = pick(cs, ["jackpot_required"])
            js = pick(cs, ["jackpot_state"])
            hs = pick(cs, ["hold_state"])
            hss = pick(cs, ["hold_settle_state"])
            wts = pick(cs, ["win_transfer_state"])
            if pk is not None and None not in (stc, sr, jr, js, hs, hss, wts):
                settled_ok = ("(" + stc + "='SETTLED_TICKET_EVALUATED' AND CAST(" + sr + " AS INTEGER)=1 AND ("
                              + "(CAST(" + jr + " AS INTEGER)=0 AND " + js + "='NOT_STARTED') OR "
                              + "(CAST(" + jr + " AS INTEGER)=1 AND " + js + " IN ('COMMITTED','SKIPPED_BELOW_MIN','REFUNDED'))))")
                cancelled_ok = ("(" + stc + " IN ('PRE_HOLD_CONFIRMED_CANCELLED','NOT_STARTED_CANCELLED') "
                                + "AND CAST(" + sr + " AS INTEGER)=0 AND " + js + "='NOT_STARTED' "
                                + "AND " + hs + " IN ('NOT_STARTED','STARTED') "
                                + "AND " + hss + "='NOT_STARTED' AND " + wts + "='NOT_STARTED')")
                allowed = "(" + settled_ok + " OR " + cancelled_ok + ")"
                sel = pk + ", " + stc
                for r in con.execute("SELECT " + sel + " FROM slot_spins WHERE (" + allowed + ") IS NOT 1"):
                    out.append("slot_spins:" + str(r[0]) + ":" + str(r[1]))
            elif pk is not None:
                # Columns needed to prove an allowed terminal state are missing: no row can be
                # proven allowed, so every slot_spins row is frozen (fail-closed).
                sel = pk + (", " + stc if stc is not None else "")
                for r in con.execute("SELECT " + sel + " FROM slot_spins"):
                    sval = str(r[1]) if len(r) > 1 else ""
                    out.append("slot_spins:" + str(r[0]) + ":" + sval)
        out.sort()
        emit({"keys": out})
    finally:
        con.close()

def cmd_meta(db):
    if not os.path.exists(db):
        emit({"exists": False, "transitionEpoch": None, "pendingDelivery": None, "pendingDeliveryRows": {}})
        return
    con = connect_ro(db)
    try:
        ts = tables(con)
        epoch = None
        if "schema_meta" in ts:
            cs = cols(con, "schema_meta")
            kc = pick(cs, ["key", "name"])
            vc = pick(cs, ["value", "val"])
            if kc and vc:
                for r in con.execute("SELECT " + kc + ", " + vc + " FROM schema_meta"):
                    if str(r[0]) == "transition_epoch":
                        try:
                            epoch = int(r[1])
                        except Exception:
                            epoch = str(r[1])
        pending = None
        pending_rows = {}
        if "delivery_entitlements" in ts:
            cs = cols(con, "delivery_entitlements")
            stc = pick(cs, ["state"])
            if stc is not None:
                pending = int(con.execute("SELECT COUNT(*) FROM delivery_entitlements WHERE " + stc + " = 'PENDING_DELIVERY'").fetchone()[0])
                idc = pick(cs, ["delivery_id"])
                if idc is not None:
                    cur = con.execute("SELECT * FROM delivery_entitlements WHERE " + stc + " = 'PENDING_DELIVERY'")
                    names = [d[0] for d in cur.description]
                    if idc in names:
                        id_idx = names.index(idc)
                        for r in cur.fetchall():
                            norm = {}
                            for idx in range(len(names)):
                                val = r[idx]
                                norm[names[idx]] = val.hex() if isinstance(val, (bytes, bytearray)) else str(val)
                            payload = json.dumps(norm, sort_keys=True)
                            pending_rows[str(r[id_idx])] = hashlib.sha256(payload.encode("utf-8")).hexdigest()
        emit({"exists": True, "transitionEpoch": epoch, "pendingDelivery": pending, "pendingDeliveryRows": pending_rows})
    finally:
        con.close()

def counter_cols(con):
    cs = cols(con, "drop_pity_counters")
    return (pick(cs, ["player_uuid", "player"]), pick(cs, ["source_id", "source"]),
            pick(cs, ["miss_streak", "streak", "consecutive_misses", "count", "pity_streak", "value"]))

def cmd_counter_get(db, player, source):
    con = connect_ro(db)
    try:
        pc, sc, vc = counter_cols(con)
        if not pc or not sc or not vc:
            emit({"streak": None, "note": "columns missing: " + ",".join(cols(con, "drop_pity_counters"))})
            return
        r = con.execute("SELECT " + vc + " FROM drop_pity_counters WHERE " + pc + " = ? AND " + sc + " = ?", (player, source)).fetchone()
        emit({"streak": int(r[0]) if r else None})
    finally:
        con.close()

def fill_defaults(con, table, overrides):
    info = list(con.execute("PRAGMA table_info(" + table + ")"))
    row = {}
    for cid, name, typ, notnull, dflt, pk in info:
        if name in overrides:
            row[name] = overrides[name]
        elif dflt is not None:
            continue
        elif notnull:
            t = (typ or "").upper()
            row[name] = 0 if "INT" in t else (0.0 if ("REAL" in t or "DOUB" in t or "FLOA" in t) else "")
    return row

def do_insert(con, table, overrides):
    row = fill_defaults(con, table, overrides)
    names = list(row.keys())
    sql = "INSERT INTO " + table + " (" + ", ".join(names) + ") VALUES (" + ", ".join("?" for _ in names) + ")"
    con.execute(sql, [row[n] for n in names])

def cmd_counter_set(db, player, source, value):
    con = connect_rw(db)
    try:
        pc, sc, vc = counter_cols(con)
        if not pc or not sc or not vc:
            emit({"ok": False, "note": "columns missing"})
            return
        now = int(time.time() * 1000)
        r = con.execute("SELECT rowid FROM drop_pity_counters WHERE " + pc + " = ? AND " + sc + " = ?", (player, source)).fetchone()
        if r:
            con.execute("UPDATE drop_pity_counters SET " + vc + " = ? WHERE " + pc + " = ? AND " + sc + " = ?", (value, player, source))
        else:
            ov = {pc: player, sc: source, vc: value}
            cs = cols(con, "drop_pity_counters")
            lc = pick(cs, ["last_updated_ms", "updated_at_ms", "last_update_ms", "updated_ms"])
            if lc:
                ov[lc] = now
            do_insert(con, "drop_pity_counters", ov)
        con.commit()
        emit({"ok": True, "streak": value})
    finally:
        con.close()

def cmd_export(db, player, run_id, outpath):
    con = connect_ro(db)
    try:
        ts = tables(con)
        counters = []
        if "drop_pity_counters" in ts:
            pc = pick(cols(con, "drop_pity_counters"), ["player_uuid", "player"])
            if pc:
                cur = con.execute("SELECT * FROM drop_pity_counters WHERE " + pc + " = ?", (player,))
                names = [d[0] for d in cur.description]
                counters = [dict(zip(names, r)) for r in cur.fetchall()]
        attempts = []
        if "drop_attempts" in ts:
            pc = pick(cols(con, "drop_attempts"), ["player_uuid", "player"])
            if pc:
                cur = con.execute("SELECT * FROM drop_attempts WHERE " + pc + " = ? ORDER BY rowid DESC LIMIT 30", (player,))
                names = [d[0] for d in cur.description]
                attempts = [dict(zip(names, r)) for r in cur.fetchall()]
        doc = {
            "batch": "B-248",
            "kind": "09-gacha-drop-pity-ledger",
            "exportedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "runId": run_id,
            "playerUuid": player,
            "counters": counters,
            "recentAttempts": attempts,
        }
        os.makedirs(os.path.dirname(outpath), exist_ok=True)
        tmp = outpath + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            f.write(json.dumps(doc, ensure_ascii=True, indent=2) + "\n")
        os.replace(tmp, outpath)
        emit({"ok": True, "path": outpath, "counters": len(counters), "attempts": len(attempts)})
    finally:
        con.close()

def cmd_inject(db, player, run_id):
    con = connect_rw(db)
    try:
        ts = tables(con)
        inserted = []
        delivery_id = "b248-isolation-" + run_id
        if "delivery_entitlements" in ts:
            cs = cols(con, "delivery_entitlements")
            ov = {}
            for k, v in [("delivery_id", delivery_id), ("idempotency_key", "b248-iso-" + run_id),
                         ("player_uuid", player), ("state", "DELIVERY_UNKNOWN_FROZEN"),
                         ("expected_qty", 1), ("confirmed_delivered_qty", 0),
                         ("confirmed_undelivered_qty", 0), ("unknown_qty", 1),
                         ("dispatched_qty", 0), ("delivery_gen", 0), ("is_free_child", 0)]:
                if k in cs:
                    ov[k] = v
            do_insert(con, "delivery_entitlements", ov)
            inserted.append("delivery_entitlements:" + delivery_id)
        if "payment_attempts" in ts:
            cs = cols(con, "payment_attempts")
            ov = {}
            for k, v in [("attempt_id", "b248-iso-pay-" + run_id), ("player_uuid", player),
                         ("state", "CHARGE_UNKNOWN_FROZEN"), ("amount_minor", 0)]:
                if k in cs:
                    ov[k] = v
            do_insert(con, "payment_attempts", ov)
            inserted.append("payment_attempts:b248-iso-pay-" + run_id)
        con.commit()
        emit({"ok": True, "deliveryId": delivery_id, "inserted": inserted})
    finally:
        con.close()

def cmd_offline_uuid(name):
    digest = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest())
    digest[6] = (digest[6] & 0x0F) | 0x30
    digest[8] = (digest[8] & 0x3F) | 0x80
    emit({"uuid": str(uuidlib.UUID(bytes=bytes(digest)))})

def cmd_integrity(db):
    if not os.path.exists(db):
        emit({"exists": False, "ok": False})
        return
    con = connect_ro(db)
    try:
        row = con.execute("PRAGMA integrity_check").fetchone()
        emit({"exists": True, "ok": str(row[0]).lower() == "ok", "result": str(row[0])})
    finally:
        con.close()

cmd = sys.argv[1]
if cmd == "checkpoint":
    cmd_checkpoint(sys.argv[2])
elif cmd == "freeze":
    cmd_freeze(sys.argv[2])
elif cmd == "meta":
    cmd_meta(sys.argv[2])
elif cmd == "counter-get":
    cmd_counter_get(sys.argv[2], sys.argv[3], sys.argv[4])
elif cmd == "counter-set":
    cmd_counter_set(sys.argv[2], sys.argv[3], sys.argv[4], int(sys.argv[5]))
elif cmd == "export-ledger":
    cmd_export(sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5])
elif cmd == "inject-isolation":
    cmd_inject(sys.argv[2], sys.argv[3], sys.argv[4])
elif cmd == "offline-uuid":
    cmd_offline_uuid(sys.argv[2])
elif cmd == "integrity":
    cmd_integrity(sys.argv[2])
else:
    emit({"ok": False, "note": "unknown command " + cmd})
    sys.exit(2)
'@
  Write-Utf8File $script:PythonHelper $py
}

function Invoke-PyHelper([string[]]$PyArgs) {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  $raw = & python $script:PythonHelper @PyArgs 2>&1
  $code = $LASTEXITCODE
  $ErrorActionPreference = $prevEap
  $text = (@($raw) | ForEach-Object { "$_" }) -join "`n"
  if ($code -ne 0) {
    throw "python helper failed ($($PyArgs -join ' ')): $text"
  }
  $lines = @($text -split "`n" | Where-Object { $_.Trim().StartsWith("{") })
  if ($lines.Count -eq 0) { throw "python helper returned no JSON: $text" }
  return ($lines[$lines.Count - 1] | ConvertFrom-Json)
}

function Get-DbPaths([string]$TargetPath) {
  return @{
    Ledger = (Join-Path $TargetPath "plugins\FuguGacha\gacha-ledger.db")
    Casino = (Join-Path $TargetPath "plugins\FuguGacha\casino.db")
    Core = (Join-Path $TargetPath "plugins\FuguCore\fugu-core.db")
  }
}

function Invoke-CheckpointAll([string]$Label) {
  $dbs = Get-DbPaths $script:TargetFull
  $results = @()
  foreach ($key in @("Ledger", "Casino", "Core")) {
    $dbPath = [string]$dbs[$key]
    $res = $null
    for ($try = 0; $try -lt 5; $try++) {
      $res = Invoke-PyHelper @("checkpoint", $dbPath)
      if ($res.ok -eq $true) { break }
      Write-Host "CHECKPOINT retry $Label $key busy=$($res.busy) checkpointed=$($res.checkpointed)/$($res.log)"
      Start-Sleep -Seconds 2
    }
    $entry = [ordered]@{
      phase = $Label
      db = $key
      path = $dbPath
      exists = [bool]$res.exists
      ok = [bool]$res.ok
      busy = $res.busy
      log = $res.log
      checkpointed = $res.checkpointed
    }
    $results += $entry
    if (-not $res.ok) {
      throw "wal_checkpoint(TRUNCATE) failed at $Label for $key ($dbPath): busy=$($res.busy) checkpointed=$($res.checkpointed) log=$($res.log)"
    }
  }
  $script:Checkpoints += $results
  Write-Host "CHECKPOINT $Label ok (3 DBs busy=0 checkpointed==log or absent-before-init)"
  return $results
}

function Get-FreezeSet([string]$Label) {
  $dbs = Get-DbPaths $script:TargetFull
  if (-not (Test-Path -LiteralPath $dbs.Ledger)) {
    Write-Host "FREEZE $Label ledger absent -> empty set"
    return @()
  }
  $res = Invoke-PyHelper @("freeze", $dbs.Ledger)
  $keys = @($res.keys | ForEach-Object { [string]$_ } | Sort-Object)
  Write-Host "FREEZE $Label count=$($keys.Count)"
  return $keys
}

function Test-LockHeld([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $false }
  $stream = $null
  try {
    $stream = [System.IO.File]::Open($Path, "Open", "ReadWrite", "None")
    return $false
  } catch {
    return $true
  } finally {
    if ($stream) { $stream.Dispose() }
  }
}

function Test-PortListen([int]$Port) {
  if ($Port -le 0) { return $false }
  $pattern = "^\s*TCP\s+\S+:$Port\s+\S+\s+LISTENING\s+\d+"
  foreach ($line in @(& netstat.exe -ano -p tcp)) {
    if ($line -match $pattern) { return $true }
  }
  $probe = $null
  try {
    $probe = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback, $Port)
    $probe.Start()
    return $false
  } catch {
    return $true
  } finally {
    if ($null -ne $probe) {
      try { $probe.Stop() } catch { }
    }
  }
}

function Read-ServerProp([string]$Path, [string]$Key, [string]$DefaultValue) {
  if (-not (Test-Path -LiteralPath $Path)) { return $DefaultValue }
  foreach ($line in Get-Content -LiteralPath $Path) {
    if ($line -match ("^\s*" + [regex]::Escape($Key) + "\s*=\s*(.*)$")) {
      return $matches[1].Trim()
    }
  }
  return $DefaultValue
}

function Assert-ServerStopped([string]$Label) {
  $lockPath = Join-Path $script:TargetFull (Join-Path $script:LevelName "session.lock")
  if (Test-LockHeld $lockPath) {
    throw "REFUSAL ($Label): Paper session.lock held at $lockPath; writers not stopped"
  }
  if (Test-PortListen $script:LeaseServerPort) {
    throw "REFUSAL ($Label): server port $($script:LeaseServerPort) is listening; writers not stopped"
  }
  if ($script:LeaseRconPort -gt 0 -and (Test-PortListen $script:LeaseRconPort)) {
    throw "REFUSAL ($Label): rcon port $($script:LeaseRconPort) is listening; writers not stopped"
  }
}

function Get-WriteSetRoots {
  return @("plugins", "world", "world_nether", "world_the_end")
}

function Get-WriteSetFiles([string]$TargetPath) {
  $files = @()
  foreach ($rootName in @(Get-WriteSetRoots)) {
    $rootPath = Join-Path $TargetPath $rootName
    if (-not (Test-Path -LiteralPath $rootPath)) { continue }
    foreach ($f in @(Get-ChildItem -LiteralPath $rootPath -Recurse -File -Force -ErrorAction SilentlyContinue)) {
      $rel = $f.FullName.Substring($TargetPath.Length).TrimStart('\', '/')
      $relNorm = $rel.Replace('\', '/')
      $name = $f.Name
      if ($relNorm -match "(^|/)(logs|crash-reports)(/|$)") { continue }
      if ($relNorm -match "(^|/)\.fugu-live-test-backup(/|$)") { continue }
      if ($name -eq "session.lock") { continue }
      if ($name -eq ".fugu-live-test-active") { continue }
      if ($name.EndsWith(".db-wal") -or $name.EndsWith(".db-shm") -or $name.EndsWith("-wal") -or $name.EndsWith("-shm")) { continue }
      $files += [pscustomobject]@{ Rel = $rel; Full = $f.FullName }
    }
  }
  foreach ($rootFile in @("server.properties", "ops.json", "whitelist.json")) {
    $p = Join-Path $TargetPath $rootFile
    if (Test-Path -LiteralPath $p) {
      $files += [pscustomobject]@{ Rel = $rootFile; Full = $p }
    }
  }
  return $files
}

function Get-Manifest([string]$TargetPath) {
  $map = [ordered]@{}
  foreach ($entry in @(Get-WriteSetFiles $TargetPath)) {
    $map[$entry.Rel] = Get-Sha256File $entry.Full
  }
  return $map
}

function Get-ManifestHash([System.Collections.IDictionary]$Manifest) {
  $lines = @()
  foreach ($k in @($Manifest.Keys | Sort-Object)) {
    $lines += ($k + "=" + $Manifest[$k])
  }
  return Get-Sha256Text (($lines -join "`n") + "`n")
}

function New-Snapshot([string]$TargetPath) {
  if (Test-Path -LiteralPath $script:SnapshotDir) {
    Remove-Item -LiteralPath $script:SnapshotDir -Recurse -Force
  }
  New-Item -ItemType Directory -Force -Path $script:SnapshotDir | Out-Null
  $files = @(Get-WriteSetFiles $TargetPath)
  # Manifest is built consistently from the copy source at the confirmed consistency
  # point: hash each source file, copy it, then hash the snapshot copy and require byte
  # equality (one verified retry, then fail). The manifest therefore describes exactly
  # the snapshot bytes that Restore-Snapshot will write back, never a later re-read of
  # a source tree that may have moved on after copying.
  $manifest = [ordered]@{}
  foreach ($entry in $files) {
    $dest = Join-Path $script:SnapshotDir $entry.Rel
    $parent = Split-Path -Parent $dest
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
      New-Item -ItemType Directory -Force -Path $parent | Out-Null
    }
    $srcHash = Get-Sha256File $entry.Full
    Copy-Item -LiteralPath $entry.Full -Destination $dest -Force
    $destHash = Get-Sha256File $dest
    if ($destHash -ne $srcHash) {
      Write-Host "SNAPSHOT copy mismatch retry rel=$($entry.Rel) src=$srcHash dest=$destHash"
      $srcHash = Get-Sha256File $entry.Full
      Copy-Item -LiteralPath $entry.Full -Destination $dest -Force
      $destHash = Get-Sha256File $dest
      if ($destHash -ne $srcHash) {
        throw "snapshot copy hash mismatch after retry: $($entry.Rel) src=$srcHash dest=$destHash"
      }
    }
    # Refresh mtime so age-based TEMP cleanup cannot reap the snapshot copies
    # even if the session dir ever lands in a cleaned location again.
    (Get-Item -LiteralPath $dest).LastWriteTime = (Get-Date)
    $manifest[$entry.Rel] = $destHash
  }
  if ($manifest.Keys.Count -ne $files.Count) {
    throw "snapshot manifest file count mismatch: manifest=$($manifest.Keys.Count) enumerated=$($files.Count)"
  }
  $script:SnapshotFileCount = $files.Count
  Write-Host "SNAPSHOT copied files=$($files.Count) dir=$script:SnapshotDir"
  $script:SnapshotManifestHash = Get-ManifestHash $manifest
  Write-Host "SNAPSHOT manifestHash=$script:SnapshotManifestHash files=$($manifest.Keys.Count)"
  Write-Utf8File (Join-Path $script:SessionDir "snapshot-manifest.json") ($manifest | ConvertTo-Json -Depth 4)
  return $manifest
}

function Restore-Snapshot([string]$TargetPath, [System.Collections.IDictionary]$ExpectedManifest) {
  # Phase A: preflight. Verify every expected snapshot file exists and hashes
  # to the manifest value BEFORE touching the target, so an incomplete or
  # corrupt snapshot (e.g. reaped by TEMP cleanup) leaves the target untouched.
  $missingSnapshot = @()
  foreach ($rel in @($ExpectedManifest.Keys)) {
    $src = Join-Path $script:SnapshotDir $rel
    if (-not (Test-Path -LiteralPath $src)) { $missingSnapshot += $rel }
  }
  if ($missingSnapshot.Count -gt 0) {
    throw "restore preflight failed (target untouched): missing $($missingSnapshot.Count) snapshot file(s), first=$($missingSnapshot[0])"
  }
  foreach ($rel in @($ExpectedManifest.Keys)) {
    $src = Join-Path $script:SnapshotDir $rel
    if ((Get-Sha256File $src) -ne $ExpectedManifest[$rel]) {
      throw "restore preflight failed (target untouched): hash mismatch for $rel"
    }
  }

  # Phase B/C: move the current target aside (rename only, never delete),
  # copy the snapshot in, then verify. Any failure rolls back to the
  # moved-aside tree in Phase D below. Same-volume rename is fast.
  $backupRoot = Join-Path $script:SessionDir ("pre-restore-backup-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
  $moved = @()
  $backupComplete = $false
  $restoreError = $null
  $result = $null
  try {
    New-Item -ItemType Directory -Force -Path $backupRoot | Out-Null
    foreach ($rootName in @(Get-WriteSetRoots)) {
      $rootPath = Join-Path $TargetPath $rootName
      if (Test-Path -LiteralPath $rootPath) {
        Move-Item -LiteralPath $rootPath -Destination (Join-Path $backupRoot $rootName) -Force
        $moved += $rootName
      }
    }
    foreach ($rootFile in @("server.properties", "ops.json", "whitelist.json")) {
      $rootFilePath = Join-Path $TargetPath $rootFile
      if (Test-Path -LiteralPath $rootFilePath) {
        Move-Item -LiteralPath $rootFilePath -Destination (Join-Path $backupRoot $rootFile) -Force
        $moved += $rootFile
      }
    }
    $backupComplete = $true
    foreach ($rel in @($ExpectedManifest.Keys)) {
      $src = Join-Path $script:SnapshotDir $rel
      if (-not (Test-Path -LiteralPath $src)) {
        throw "snapshot file missing during restore: $rel"
      }
      $dest = Join-Path $TargetPath $rel
      $parent = Split-Path -Parent $dest
      if ($parent -and -not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Force -Path $parent | Out-Null
      }
      Copy-Item -LiteralPath $src -Destination $dest -Force
    }
    $actual = Get-Manifest $TargetPath
    $missing = @()
    $mismatch = @()
    foreach ($k in @($ExpectedManifest.Keys)) {
      if (-not $actual.Contains($k)) { $missing += $k }
      elseif ($actual[$k] -ne $ExpectedManifest[$k]) { $mismatch += $k }
    }
    $extra = @()
    foreach ($k in @($actual.Keys)) {
      if (-not $ExpectedManifest.Contains($k)) { $extra += $k }
    }
    $ok = ($missing.Count -eq 0 -and $mismatch.Count -eq 0 -and $extra.Count -eq 0)
    $result = [ordered]@{
      ok = $ok
      manifestHashExpected = Get-ManifestHash $ExpectedManifest
      manifestHashActual = Get-ManifestHash $actual
      missing = @($missing | Select-Object -First 20)
      missingCount = $missing.Count
      mismatch = @($mismatch | Select-Object -First 20)
      mismatchCount = $mismatch.Count
      extra = @($extra | Select-Object -First 20)
      extraCount = $extra.Count
    }
  } catch {
    $restoreError = $_
  }

  if ($null -eq $restoreError -and $null -ne $result -and $result.ok) {
    Remove-Item -LiteralPath $backupRoot -Recurse -Force
    return $result
  }

  # Phase D (failure): discard the partial copy, then move the backup back.
  # When backup completed, every target root/file present now is a partial
  # copy remnant. When backup did not complete, only $moved targets can be
  # partial; unmoved entries are still the untouched originals.
  $cleanNames = @()
  if ($backupComplete) {
    $cleanNames = @((Get-WriteSetRoots) + @("server.properties", "ops.json", "whitelist.json"))
  } else {
    $cleanNames = @($moved)
  }
  foreach ($name in @($cleanNames)) {
    $targetItemPath = Join-Path $TargetPath $name
    if (Test-Path -LiteralPath $targetItemPath) {
      Remove-Item -LiteralPath $targetItemPath -Recurse -Force
    }
  }
  foreach ($name in @($moved)) {
    $backupPath = Join-Path $backupRoot $name
    if (Test-Path -LiteralPath $backupPath) {
      Move-Item -LiteralPath $backupPath -Destination (Join-Path $TargetPath $name) -Force
    }
  }
  if (Test-Path -LiteralPath $backupRoot) {
    Remove-Item -LiteralPath $backupRoot -Recurse -Force
  }
  if ($null -ne $restoreError) {
    throw $restoreError.Exception.Message
  }
  $result["error"] = "restore manifest mismatch; target rolled back from pre-restore backup"
  return $result
}

function Write-SupervisorScript([string]$Path) {
  $sup = @'
param(
  [string]$LeaseId = "",
  [string]$CoordScript = "",
  [string]$CoordDir = "",
  [string]$Owner = "",
  [string]$Slot = "",
  [string]$TargetPathNorm = "",
  [int]$OwnerPid = -1,
  [string]$StatePath = "",
  [string]$StopFile = "",
  [int]$IntervalSec = 60
)
$ErrorActionPreference = "Continue"
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }

function Invoke-CoordRaw([string[]]$CoordArgs) {
  $raw = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $CoordScript @CoordArgs 2>&1
  $code = $LASTEXITCODE
  $lines = @($raw | ForEach-Object { if ($_ -is [System.Management.Automation.ErrorRecord]) { $_.ToString() } else { "$_" } })
  $text = ($lines -join "`n").Trim()
  $obj = $null
  if ($text) {
    foreach ($ln in @($lines)) {
      $cand = ([string]$ln).Trim()
      if ($cand.StartsWith("{") -and $cand.EndsWith("}")) {
        try { $obj = $cand | ConvertFrom-Json; break } catch { }
      }
    }
    if ($null -eq $obj) {
      try { $obj = $text | ConvertFrom-Json } catch { }
    }
  }
  return [pscustomobject]@{ ExitCode = $code; Text = $text; Data = $obj }
}

function Write-State([hashtable]$State) {
  $tmp = $StatePath + ".tmp"
  $json = ($State | ConvertTo-Json -Compress)
  [System.IO.File]::WriteAllText($tmp, $json, (New-Object System.Text.UTF8Encoding $false))
  Move-Item -LiteralPath $tmp -Destination $StatePath -Force
}

function Normalize-Key([string]$P) {
  try { $full = [System.IO.Path]::GetFullPath($P) } catch { $full = $P }
  return $full.TrimEnd('\', '/').ToLowerInvariant()
}

$beat = 0
$failures = 0
$prevExpires = $null
$lastOkState = $null
while (-not (Test-Path -LiteralPath $StopFile)) {
  $beat++
  $ok = $true
  $reason = ""
  $expiresAt = ""
  $clamped = $false
  $respOwnerPid = -1
  $statusVerified = $false
  try {
    $hbArgs = @("heartbeat", "-LeaseId", $LeaseId, "-ExtendMinutes", "15", "-OwnerPid", [string]$OwnerPid, "-Json")
    if ($CoordDir) { $hbArgs += @("-CoordDir", $CoordDir) }
    $hb = Invoke-CoordRaw $hbArgs
    if ($hb.ExitCode -ne 0 -or $null -eq $hb.Data -or $hb.Data.ok -ne $true) {
      $ok = $false
      $reason = "heartbeat_failed exit=$($hb.ExitCode) $($hb.Text)"
    } else {
      if ([string]$hb.Data.leaseId -ne $LeaseId) { $ok = $false; $reason = "leaseId mismatch" }
      $expiresAt = [string]$hb.Data.expiresAt
      $clamped = [bool]$hb.Data.clamped
      if ($null -ne $hb.Data.ownerPid) { $respOwnerPid = [int]$hb.Data.ownerPid }
      if ($respOwnerPid -ge 0 -and $respOwnerPid -ne $OwnerPid) { $ok = $false; $reason = "ownerPid mismatch resp=$respOwnerPid expected=$OwnerPid" }
      if ($ok -and $expiresAt) {
        $expDt = [DateTimeOffset]::Parse($expiresAt)
        if ($null -ne $prevExpires -and $expDt -lt $prevExpires) {
          $ok = $false
          $reason = "expiresAt moved backwards (generation regression)"
        }
        $prevExpires = $expDt
      }
    }
    if ($ok -and (($beat % 5) -eq 0)) {
      $stArgs = @("status", "-Json")
      if ($CoordDir) { $stArgs += @("-CoordDir", $CoordDir) }
      $st = Invoke-CoordRaw $stArgs
      $found = $null
      if ($null -ne $st.Data -and $null -ne $st.Data.leases) {
        if ($st.Data.leases -is [System.Array]) {
          foreach ($l in @($st.Data.leases)) {
            if ([string]$l.leaseId -eq $LeaseId) { $found = $l; break }
          }
        } else {
          foreach ($prop in $st.Data.leases.PSObject.Properties) {
            $l = $prop.Value
            if ($l -and [string]$l.leaseId -eq $LeaseId) { $found = $l; break }
          }
        }
      }
      if ($null -eq $found) {
        $ok = $false
        $reason = "lease_not_found_in_status"
      } elseif ([string]$found.owner -ne $Owner -or [string]$found.slot -ne $Slot) {
        $ok = $false
        $reason = "status owner/slot mismatch owner=$($found.owner) slot=$($found.slot)"
      } elseif ((Normalize-Key ([string]$found.targetPath)) -ne $TargetPathNorm) {
        $ok = $false
        $reason = "status targetPath mismatch"
      } else {
        $statusVerified = $true
      }
    }
  } catch {
    $ok = $false
    $reason = "exception: $($_.Exception.Message)"
  }
  if ($ok) {
    $failures = 0
  } else {
    $failures++
  }
  $state = @{
    ok = $ok
    leaseId = $LeaseId
    owner = $Owner
    slot = $Slot
    generation = $beat
    expiresAt = $expiresAt
    clamped = $clamped
    ownerPid = $respOwnerPid
    expectedOwnerPid = $OwnerPid
    lastBeatUtc = (Get-Date).ToUniversalTime().ToString("o")
    consecutiveFailures = $failures
    statusVerified = $statusVerified
    reason = $reason
  }
  if ($ok) { $lastOkState = $state }
  try { Write-State $state } catch { }
  $slept = 0
  while ($slept -lt $IntervalSec -and -not (Test-Path -LiteralPath $StopFile)) {
    Start-Sleep -Seconds 5
    $slept += 5
  }
}
'@
  Write-Utf8File $Path $sup
}

function Start-Supervisor {
  $supPath = Join-Path $script:SessionDir "b248-supervisor.ps1"
  Write-SupervisorScript $supPath
  $outLog = Join-Path $script:LogDir "supervisor.stdout.log"
  $errLog = Join-Path $script:LogDir "supervisor.stderr.log"
  if (Test-Path -LiteralPath $script:SupervisorStatePath) {
    Remove-Item -LiteralPath $script:SupervisorStatePath -Force
  }
  if (Test-Path -LiteralPath $script:SupervisorStopPath) {
    Remove-Item -LiteralPath $script:SupervisorStopPath -Force
  }
  $argList = @(
    "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", ('"' + $supPath + '"'),
    "-LeaseId", $script:LeaseId,
    "-CoordScript", ('"' + $CoordScript + '"'),
    "-Owner", $Owner,
    "-Slot", $script:LeaseSlot,
    "-TargetPathNorm", (Normalize-PathKey $script:LeaseTargetPath),
    "-OwnerPid", [string]$PID,
    "-StatePath", ('"' + $script:SupervisorStatePath + '"'),
    "-StopFile", ('"' + $script:SupervisorStopPath + '"'),
    "-IntervalSec", [string]$HeartbeatIntervalSec
  )
  if ($CoordDir) { $argList += @("-CoordDir", ('"' + $CoordDir + '"')) }
  $script:SupervisorProc = Start-Process -FilePath "powershell.exe" -ArgumentList $argList -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
  Cache-ProcessHandle $script:SupervisorProc
  Write-Host "SUPERVISOR pid=$($script:SupervisorProc.Id) interval=$HeartbeatIntervalSec state=$script:SupervisorStatePath"
}

function Stop-Supervisor {
  if ($null -eq $script:SupervisorProc) { return }
  try {
    [System.IO.File]::WriteAllText($script:SupervisorStopPath, "stop", (New-Object System.Text.UTF8Encoding $false))
  } catch { }
  try {
    $script:SupervisorProc.Refresh()
    if (-not $script:SupervisorProc.HasExited) {
      $null = $script:SupervisorProc.WaitForExit(20000)
      $script:SupervisorProc.Refresh()
      if (-not $script:SupervisorProc.HasExited) {
        $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($script:SupervisorProc.Id)" -ErrorAction SilentlyContinue
        $cmd = if ($cim) { [string]$cim.CommandLine } else { "" }
        if ($cmd -match "b248-supervisor\.ps1") {
          Write-Host "SUPERVISOR stop timeout; killing verified pid=$($script:SupervisorProc.Id)"
          Stop-Process -Id $script:SupervisorProc.Id -Force -ErrorAction SilentlyContinue
        } else {
          Write-Host "SUPERVISOR pid cmdline mismatch; not killing"
        }
      }
    }
  } catch {
    Write-Host "SUPERVISOR stop warn: $($_.Exception.Message)"
  }
  $script:SupervisorProc = $null
}

function Assert-LeaseHealthy([string]$Label) {
  if (-not $script:LeaseId) {
    throw "LEASE_LOST ($Label): no outer lease acquired"
  }
  if ($null -ne $script:SupervisorProc) {
    try { $script:SupervisorProc.Refresh() } catch { }
    if ($script:SupervisorProc.HasExited) {
      throw "LEASE_LOST ($Label): supervisor process exited"
    }
  }
  if (-not (Test-Path -LiteralPath $script:SupervisorStatePath)) {
    throw "LEASE_LOST ($Label): supervisor state file missing"
  }
  $state = Get-Content -LiteralPath $script:SupervisorStatePath -Raw -Encoding UTF8 | ConvertFrom-Json
  if (-not $state.ok) {
    throw "LEASE_LOST ($Label): supervisor reports unhealthy: $($state.reason)"
  }
  if ([string]$state.leaseId -ne $script:LeaseId) {
    throw "LEASE_LOST ($Label): supervisor leaseId mismatch"
  }
  if ([string]$state.owner -ne $Owner -or [string]$state.slot -ne $script:LeaseSlot) {
    throw "LEASE_LOST ($Label): supervisor owner/slot mismatch"
  }
  if ([int]$state.expectedOwnerPid -ne $PID) {
    throw "LEASE_LOST ($Label): supervisor expectedOwnerPid mismatch"
  }
  if ([int]$state.consecutiveFailures -ne 0) {
    throw "LEASE_LOST ($Label): supervisor consecutiveFailures=$($state.consecutiveFailures)"
  }
  $lastBeat = [DateTimeOffset]::Parse([string]$state.lastBeatUtc)
  $ageSec = ((Get-Date).ToUniversalTime() - $lastBeat.UtcDateTime).TotalSeconds
  $maxAge = ($HeartbeatIntervalSec * 2) + 90
  if ($ageSec -gt $maxAge) {
    throw "LEASE_LOST ($Label): supervisor beat stale ageSec=$([int]$ageSec) max=$maxAge"
  }
  if ($state.expiresAt) {
    $exp = [DateTimeOffset]::Parse([string]$state.expiresAt)
    $remainSec = ($exp - [DateTimeOffset]::UtcNow).TotalSeconds
    if ($remainSec -lt $script:StopMarginSec) {
      throw "LEASE_LOST ($Label): lease expires within stop margin remainSec=$([int]$remainSec)"
    }
  }
  return $state
}

function Save-Provenance {
  $parent = Split-Path -Parent $ProvenancePath
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $doc = $null
  if (Test-Path -LiteralPath $ProvenancePath) {
    $raw = Get-Content -LiteralPath $ProvenancePath -Raw -Encoding UTF8
    if (-not [string]::IsNullOrWhiteSpace($raw)) {
      try {
        $doc = $raw | ConvertFrom-Json
      } catch {
        throw "provenance file exists but is not valid JSON; refusing to overwrite: $ProvenancePath"
      }
      if ([string]$doc.batch -ne $script:BatchId) {
        throw "provenance batch mismatch; refusing to overwrite: $ProvenancePath"
      }
      if ($null -eq $doc.runs) { $doc.runs = @() }
    }
  }
  if ($null -eq $doc) {
    $doc = [pscustomobject]@{ batch = $script:BatchId; runs = @() }
  }
  $runRecord = $script:CurrentRunRecord
  $existing = @($doc.runs | Where-Object { [string]$_.runId -eq [string]$runRecord.runId })
  if ($existing.Count -eq 0) {
    $doc.runs = @(@($doc.runs) + $runRecord)
  } else {
    $kept = @($doc.runs | Where-Object { [string]$_.runId -ne [string]$runRecord.runId })
    $doc.runs = @($kept + $runRecord)
  }
  $json = ($doc | ConvertTo-Json -Depth 10)
  $tmp = $ProvenancePath + ".tmp"
  Write-Utf8File $tmp $json
  Move-Item -LiteralPath $tmp -Destination $ProvenancePath -Force
}

function Set-Quarantine([string]$Reason, [string]$Label) {
  $script:Quarantined = $true
  $rec = [ordered]@{
    reason = $Reason
    label = $Label
    runId = $script:RunId
    leaseId = $script:LeaseId
    slot = $script:LeaseSlot
    targetPath = $script:TargetFull
    detectedAt = (Get-Date).ToUniversalTime().ToString("o")
    action = "inner process tree stopped if running; restore forbidden; coord lease intentionally NOT released; manual intervention required"
  }
  $script:QuarantineRecord = $rec
  if ($script:CurrentRunRecord) {
    $script:CurrentRunRecord.quarantine = $rec
  }
  try {
    $parent = Split-Path -Parent $script:QuarantinePath
    if ($parent -and -not (Test-Path -LiteralPath $parent)) {
      New-Item -ItemType Directory -Force -Path $parent | Out-Null
    }
    $tmp = $script:QuarantinePath + ".tmp"
    Write-Utf8File $tmp (($rec | ConvertTo-Json -Depth 6) + "`n")
    Move-Item -LiteralPath $tmp -Destination $script:QuarantinePath -Force
  } catch {
    Write-Host "WARN quarantine record write: $($_.Exception.Message)"
  }
  Write-Host "QUARANTINE label=$Label leaseId=$script:LeaseId slot=$script:LeaseSlot reason=$Reason record=$script:QuarantinePath"
  return $rec
}

function Stop-InnerProcessTree([System.Diagnostics.Process]$Proc, [string]$Label, [string]$ScriptPath) {
  if ($null -eq $Proc) { return $false }
  try { $Proc.Refresh() } catch { return $false }
  if ($Proc.HasExited) { return $false }
  $pidToKill = [int]$Proc.Id
  if ($pidToKill -le 0) { return $false }
  $verified = $false
  try {
    $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$pidToKill" -ErrorAction SilentlyContinue
    $cmd = if ($cim) { [string]$cim.CommandLine } else { "" }
    $leaf = Split-Path -Leaf $ScriptPath
    if ($cmd -match [regex]::Escape($leaf) -and -not (Test-HasProdCopyMarker $cmd) -and ($cmd -notmatch "26\.2 - ")) {
      $verified = $true
    } else {
      Write-Host "INNER KILL REFUSED label=$Label pid=$pidToKill cmdline unverified leaf=$leaf cmd=$cmd"
    }
  } catch {
    Write-Host "INNER KILL verify warn label=$Label pid=$pidToKill : $($_.Exception.Message)"
  }
  if (-not $verified) { return $false }
  Write-Host "INNER LEASE_LOST stopping process tree label=$Label pid=$pidToKill"
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    & taskkill.exe /PID $pidToKill /T /F | Out-Null
  } finally {
    $ErrorActionPreference = $prevEap
  }
  try { $Proc.WaitForExit(20000) | Out-Null } catch { }
  try { $Proc.Refresh() } catch { }
  return [bool]$Proc.HasExited
}

function Invoke-InnerScript([string]$Label, [string]$ScriptPath, [string[]]$ArgList) {
  [void](Assert-LeaseHealthy ("before " + $Label))
  $logPath = Join-Path $script:LogDir ($Label + ".log")
  $errLogPath = $logPath + ".err.log"
  $startedAt = (Get-Date).ToUniversalTime().ToString("o")
  Write-Host "INNER START $Label script=$ScriptPath args=$($ArgList -join ' ')"
  $argTokens = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", ('"' + $ScriptPath + '"'))
  foreach ($a in @($ArgList)) {
    $token = [string]$a
    if ($token -match '[\s"]') {
      $argTokens += ('"' + ($token -replace '"', '\"') + '"')
    } else {
      $argTokens += $token
    }
  }
  $proc = Start-Process -FilePath "powershell.exe" -ArgumentList $argTokens -RedirectStandardOutput $logPath -RedirectStandardError $errLogPath -WindowStyle Hidden -PassThru
  Cache-ProcessHandle $proc
  Write-Host "INNER STARTED $Label pid=$($proc.Id) lease-monitor=2s"
  $leaseLostReason = ""
  $treeStopped = $false
  $leaseFailures = 0
  # Poll the supervisor heartbeat state while the inner script runs. A synchronously
  # blocking wait would only notice lease loss after the inner step finished writing;
  # here loss (confirmed on a second poll, to ride out state-file replace races) stops
  # the inner process tree immediately and quarantines the slot.
  while ($true) {
    try { $proc.Refresh() } catch { break }
    if ($proc.HasExited) { break }
    Start-Sleep -Seconds 2
    try { $proc.Refresh() } catch { break }
    if ($proc.HasExited) { break }
    try {
      [void](Assert-LeaseHealthy ("during " + $Label))
      $leaseFailures = 0
    } catch {
      $leaseFailures++
      $leaseLostReason = $_.Exception.Message
      Write-Host "INNER LEASE UNHEALTHY $Label failures=$leaseFailures reason=$leaseLostReason"
      if ($leaseFailures -ge 2) {
        [void](Set-Quarantine ("lease lost during inner step $Label : $leaseLostReason") $Label)
        $treeStopped = Stop-InnerProcessTree $proc $Label $ScriptPath
        break
      }
    }
  }
  try { $proc.WaitForExit(30000) | Out-Null } catch { }
  # Fail-closed: $code stays 1 unless a real, non-null ExitCode was obtained.
  # ([int]$null is 0 in PS 5.1, which previously masked failures as success.)
  $code = 1
  try {
    $proc.Refresh()
    if ($proc.HasExited) {
      if ($null -eq $proc.ExitCode) {
        Write-Host "INNER EXITCODE NULL $Label pid=$($proc.Id); treating as failure exit=1"
      } else {
        $code = [int]$proc.ExitCode
      }
    } else {
      Write-Host "INNER NOT EXITED $Label pid=$($proc.Id); treating as failure exit=1"
    }
  } catch {
    Write-Host "INNER EXITCODE UNAVAILABLE $Label pid=$($proc.Id): $($_.Exception.Message); treating as failure exit=1"
  }
  try {
    if (Test-Path -LiteralPath $errLogPath) {
      $errText = [System.IO.File]::ReadAllText($errLogPath)
      if ($errText) {
        [System.IO.File]::AppendAllText($logPath, $errText)
      }
      Remove-Item -LiteralPath $errLogPath -Force -ErrorAction SilentlyContinue
    }
  } catch {
    Write-Host "WARN inner stderr merge $Label : $($_.Exception.Message)"
  }
  $finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  $entry = [ordered]@{
    label = $Label
    script = $ScriptPath
    args = @($ArgList)
    exitCode = $code
    startedAt = $startedAt
    finishedAt = $finishedAt
    log = $logPath
    pid = [int]$proc.Id
    leaseLost = [bool]$leaseLostReason
    leaseLostReason = $leaseLostReason
    processTreeStopped = $treeStopped
  }
  $script:Runs += $entry
  $script:CurrentRunRecord.runs = @($script:Runs)
  Save-Provenance
  Write-Host "INNER END $Label exit=$code log=$logPath leaseLost=$([bool]$leaseLostReason) treeStopped=$treeStopped"
  if ($leaseLostReason -and $script:Quarantined) {
    throw "LEASE_LOST during inner step $Label (processTreeStopped=$treeStopped): $leaseLostReason"
  }
  if ($code -ne 0) {
    throw "inner step failed: $Label exit=$code (see $logPath)"
  }
}

function Get-ConfigInt([string]$Text, [string]$Key) {
  $m = [regex]::Match($Text, ("(?m)^\s*" + [regex]::Escape($Key) + ":\s*(\d+)\s*(?:#.*)?$"))
  if ($m.Success) { return [int]$m.Groups[1].Value }
  return $null
}

function Get-PropCI($Obj, [string[]]$Names) {
  if ($null -eq $Obj) { return $null }
  if ($Obj -is [System.Collections.IDictionary]) {
    foreach ($n in $Names) {
      if ($Obj.Contains($n)) { return $Obj[$n] }
    }
    foreach ($k in @($Obj.Keys)) {
      foreach ($n in $Names) {
        if ([string]$k -eq $n) { return $Obj[$k] }
      }
    }
    return $null
  }
  $props = @($Obj.PSObject.Properties)
  foreach ($p in $props) {
    foreach ($n in $Names) {
      if ($p.Name -eq $n) { return $p.Value }
    }
  }
  return $null
}

function Test-PropCI($Obj, [string[]]$Names) {
  if ($null -eq $Obj) { return $false }
  if ($Obj -is [System.Collections.IDictionary]) {
    foreach ($k in @($Obj.Keys)) {
      foreach ($n in $Names) {
        if ([string]$k -eq $n) { return $true }
      }
    }
    return $false
  }
  foreach ($p in @($Obj.PSObject.Properties)) {
    foreach ($n in $Names) {
      if ($p.Name -eq $n) { return $true }
    }
  }
  return $false
}

function ConvertTo-RouteValue($Value) {
  if ($null -eq $Value) { return $null }
  if ($Value -is [string] -or $Value -is [ValueType]) {
    try { return [int]$Value } catch { return $null }
  }
  $inner = Get-PropCI $Value @("missStreak", "miss_streak", "streak", "value", "count")
  if ($null -ne $inner) {
    try { return [int]$inner } catch { return $null }
  }
  return $null
}

function Get-RouteValuesFromDoc($Doc) {
  $map = @{}
  if ($null -eq $Doc) { return $map }
  $sources = @("CHEST", "SILK", "FISHING", "CRAZY_MOB", "SLOT")
  # Array form: dropPities[] / counters[] rows carrying source + missStreak.
  $arr = Get-PropCI $Doc @("dropPities", "drop_pities", "pities", "counters", "dropPityCounters")
  if ($null -ne $arr) {
    if ($arr -is [System.Collections.IEnumerable] -and $arr -isnot [string] -and $arr -isnot [System.Collections.IDictionary]) {
      foreach ($item in @($arr)) {
        $src = Get-PropCI $item @("source", "sourceId", "source_id", "name")
        $val = ConvertTo-RouteValue $item
        if ($src -and $null -ne $val) {
          $map[([string]$src).ToUpperInvariant()] = $val
        }
      }
    } else {
      foreach ($srcName in $sources) {
        $v = Get-PropCI $arr @($srcName)
        if ($null -ne $v) {
          $rv = ConvertTo-RouteValue $v
          if ($null -ne $rv) { $map[$srcName] = $rv }
        }
      }
    }
  }
  # Map-container forms: dropPity{CHEST=..,..} / pityBySource{..} / countersBySource{..}
  foreach ($containerName in @("dropPity", "dropPitiesBySource", "pityBySource", "countersBySource", "pity")) {
    $container = Get-PropCI $Doc @($containerName)
    if ($null -eq $container) { continue }
    foreach ($srcName in $sources) {
      if ($map.ContainsKey($srcName)) { continue }
      $v = Get-PropCI $container @($srcName)
      if ($null -ne $v) {
        $rv = ConvertTo-RouteValue $v
        if ($null -ne $rv) { $map[$srcName] = $rv }
      }
    }
  }
  # Top-level per-source fields: CHEST=7 etc. (only when not already found).
  foreach ($srcName in $sources) {
    if ($map.ContainsKey($srcName)) { continue }
    $v = Get-PropCI $Doc @($srcName)
    if ($null -ne $v) {
      $rv = ConvertTo-RouteValue $v
      if ($null -ne $rv) { $map[$srcName] = $rv }
    }
  }
  return $map
}

function Capture-Persistence([string]$Label) {
  $dbs = Get-DbPaths $script:TargetFull
  $meta = Invoke-PyHelper @("meta", $dbs.Ledger)
  $sentinel = Invoke-PyHelper @("counter-get", $dbs.Ledger, $script:IsolationUuid, "CHEST")
  $cfgText = ""
  $cfgPath = Join-Path $script:TargetFull "plugins\FuguGacha\config.yml"
  if (Test-Path -LiteralPath $cfgPath) {
    $cfgText = Get-Content -LiteralPath $cfgPath -Raw -Encoding UTF8
  }
  return [ordered]@{
    label = $Label
    transitionEpoch = $meta.transitionEpoch
    pendingDelivery = $meta.pendingDelivery
    pendingDeliveryRows = $meta.pendingDeliveryRows
    sentinelChestStreak = $sentinel.streak
    configSchemaVersion = Get-ConfigInt $cfgText "config-schema-version"
    pityThreshold = Get-ConfigInt $cfgText "pity-threshold"
  }
}

function Read-ExactBytes($Stream, [int]$Count) {
  $buf = New-Object byte[] $Count
  $got = 0
  while ($got -lt $Count) {
    $n = $Stream.Read($buf, $got, $Count - $got)
    if ($n -le 0) { throw "rcon closed" }
    $got += $n
  }
  return $buf
}

function Write-RconPacket($Stream, [int]$Id, [int]$Type, [string]$Body) {
  $payload = [System.Text.Encoding]::UTF8.GetBytes($Body)
  $size = 4 + 4 + $payload.Length + 2
  $ms = New-Object System.IO.MemoryStream
  $bw = New-Object System.IO.BinaryWriter($ms)
  try {
    $bw.Write([int]$size)
    $bw.Write([int]$Id)
    $bw.Write([int]$Type)
    $bw.Write($payload)
    $bw.Write([byte]0)
    $bw.Write([byte]0)
    $bw.Flush()
    $bytes = $ms.ToArray()
  } finally {
    $bw.Dispose()
    $ms.Dispose()
  }
  $Stream.Write($bytes, 0, $bytes.Length)
}

function Read-RconPacket($Stream) {
  $header = Read-ExactBytes $Stream 4
  $size = [System.BitConverter]::ToInt32($header, 0)
  if ($size -lt 10 -or $size -gt 1000000) { throw "bad rcon size $size" }
  $body = Read-ExactBytes $Stream $size
  $id = [System.BitConverter]::ToInt32($body, 0)
  $type = [System.BitConverter]::ToInt32($body, 4)
  $payloadLen = $size - 8 - 2
  if ($payloadLen -lt 0) { $payloadLen = 0 }
  $text = [System.Text.Encoding]::UTF8.GetString($body, 8, $payloadLen)
  return @{ Id = $id; Type = $type; Body = $text }
}

function Invoke-B248Rcon([string]$Password, [int]$Port, [string]$Command) {
  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $client.ReceiveTimeout = 8000
    $client.SendTimeout = 8000
    $client.Connect("127.0.0.1", $Port)
    $stream = $client.GetStream()
    $stream.ReadTimeout = 8000
    $stream.WriteTimeout = 8000
    Write-RconPacket $stream 1 3 $Password
    $auth = Read-RconPacket $stream
    if ($auth.Id -eq -1) { throw "rcon auth failed" }
    Write-RconPacket $stream 2 2 $Command
    $reply = Read-RconPacket $stream
    if ($stream.DataAvailable) {
      $more = Read-RconPacket $stream
      return $reply.Body + $more.Body
    }
    return $reply.Body
  } finally {
    $client.Close()
  }
}

function Set-ServerPropsSimple([string]$Text, [hashtable]$Updates) {
  $nl = "`n"
  if ($Text.Contains("`r`n")) { $nl = "`r`n" }
  $lines = @(($Text -replace "`r`n", "`n" -split "`n", -1))
  $found = @{}
  for ($i = 0; $i -lt $lines.Length; $i++) {
    foreach ($key in @($Updates.Keys)) {
      if ($lines[$i].StartsWith($key + "=")) {
        $lines[$i] = $key + "=" + $Updates[$key]
        $found[$key] = $true
      }
    }
  }
  $extra = @()
  foreach ($key in @($Updates.Keys)) {
    if (-not $found.ContainsKey($key)) { $extra += ($key + "=" + $Updates[$key]) }
  }
  $result = [string]::Join($nl, $lines)
  if ($extra.Count -gt 0) {
    if ($result -and -not $result.EndsWith($nl)) { $result += $nl }
    $result += ([string]::Join($nl, $extra) + $nl)
  }
  return $result
}

function Invoke-IsolationSequence {
  Assert-LeaseHealthy "isolation-start" | Out-Null
  Assert-ServerStopped "isolation"
  Invoke-CheckpointAll "pre-isolation" | Out-Null
  $dbs = Get-DbPaths $script:TargetFull
  $inject = Invoke-PyHelper @("inject-isolation", $dbs.Ledger, $script:IsolationUuid, $script:RunId)
  Write-Host "ISOLATION injected deliveryId=$($inject.deliveryId) rows=$(@($inject.inserted) -join ',')"

  $propsPath = Join-Path $script:TargetFull "server.properties"
  $propsOriginal = [System.IO.File]::ReadAllBytes($propsPath)
  $propsOriginalHash = Get-Sha256File $propsPath
  $paperOut = Join-Path $script:LogDir "isolation-paper.stdout.log"
  $paperErr = Join-Path $script:LogDir "isolation-paper.stderr.log"
  $paperProc = $null
  $rconPassword = ""
  $responses = [ordered]@{}
  try {
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
      $buf = New-Object byte[] 18
      $rng.GetBytes($buf)
    } finally {
      $rng.Dispose()
    }
    $rconPassword = -join ($buf | ForEach-Object { $_.ToString("x2") })
    $propsText = [System.Text.Encoding]::UTF8.GetString($propsOriginal)
    $updated = Set-ServerPropsSimple $propsText @{
      "online-mode" = "false"
      "server-ip" = "127.0.0.1"
      "enforce-secure-profile" = "false"
      "enable-rcon" = "true"
      "rcon.password" = $rconPassword
      "rcon.port" = [string]$script:LeaseRconPort
    }
    Write-Utf8File $propsPath $updated
    if (-not (Test-Path -LiteralPath $JavaExe)) { throw "missing java: $JavaExe" }
    $paperJar = Join-Path $script:TargetFull "paper.jar"
    if (-not (Test-Path -LiteralPath $paperJar)) { throw "missing paper.jar: $paperJar" }
    $jvmArgs = @(Get-FuguPaperJvmArgs)
    $paperProc = Start-Process -FilePath $JavaExe -ArgumentList ($jvmArgs + @("-jar", ('"' + $paperJar + '"'), "--nogui")) -WorkingDirectory $script:TargetFull -RedirectStandardOutput $paperOut -RedirectStandardError $paperErr -PassThru -WindowStyle Hidden
    Cache-ProcessHandle $paperProc
    Write-Host "ISOLATION paper pid=$($paperProc.Id)"
    $deadline = (Get-Date).AddSeconds(240)
    $ready = $false
    while ((Get-Date) -lt $deadline) {
      try { $paperProc.Refresh() } catch { }
      if ($paperProc.HasExited) { throw "isolation Paper exited code=$(Get-ProcessExitCodeSafe $paperProc 1)" }
      if (Test-Path -LiteralPath $paperOut) {
        $txt = ""
        try {
          $fs = [System.IO.File]::Open($paperOut, "Open", "Read", "ReadWrite")
          try {
            $reader = New-Object System.IO.StreamReader($fs, [System.Text.Encoding]::UTF8, $true, 4096, $true)
            $txt = $reader.ReadToEnd()
          } finally { $fs.Dispose() }
        } catch { }
        if ($txt -match "Done \(") { $ready = $true; break }
      }
      Start-Sleep -Milliseconds 700
    }
    if (-not $ready) { throw "isolation Paper not ready within 240s" }
    $rconReady = $false
    for ($i = 0; $i -lt 30; $i++) {
      try {
        Invoke-B248Rcon $rconPassword $script:LeaseRconPort "list" | Out-Null
        $rconReady = $true
        break
      } catch {
        Start-Sleep -Seconds 1
      }
    }
    if (-not $rconReady) { throw "isolation RCON not ready" }

    $stripSection = { param([string]$s) return (($s -replace "\xA7.", "") -split "`r|`n" | Where-Object { $_.Trim().Length -gt 0 } | Select-Object -First 1) }
    $uuid = $script:IsolationUuid
    $deliveryId = [string]$inject.deliveryId

    $rSet = & $stripSection (Invoke-B248Rcon $rconPassword $script:LeaseRconPort ("gacha pity drop set {0} CHEST 1" -f $uuid))
    $responses.setFrozenGuard = $rSet
    if ($rSet -notmatch "^ERR\b.*LEDGER_FROZEN") { throw "isolation set guard expected ERR LEDGER_FROZEN, got: $rSet" }

    $rGet = & $stripSection (Invoke-B248Rcon $rconPassword $script:LeaseRconPort ("gacha pity drop get {0}" -f $uuid))
    $responses.getAllowed = $rGet
    if ($rGet -notmatch "^OK pity-drop-get ") { throw "isolation get expected ^OK pity-drop-get, got: $rGet" }

    $rReset = & $stripSection (Invoke-B248Rcon $rconPassword $script:LeaseRconPort ("gacha pity drop reset {0} ALL" -f $uuid))
    $responses.resetFrozenGuard = $rReset
    if ($rReset -notmatch "^ERR\b.*LEDGER_FROZEN") { throw "isolation reset guard expected ERR LEDGER_FROZEN, got: $rReset" }

    $rResume = & $stripSection (Invoke-B248Rcon $rconPassword $script:LeaseRconPort ("gacha admin ledger resume-delivery {0} 0 b248-isolation-tail" -f $deliveryId))
    $responses.resumeUnknownRejected = $rResume
    if ($rResume -notmatch "^ERR\b") { throw "isolation resume-delivery expected ^ERR (unknown_qty>0), got: $rResume" }

    $rList = & $stripSection (Invoke-B248Rcon $rconPassword $script:LeaseRconPort ("gacha admin payments list {0}" -f $uuid))
    $responses.paymentsList = $rList
    Write-Host "ISOLATION payments list: $rList"

    try { Invoke-B248Rcon $rconPassword $script:LeaseRconPort "stop" | Out-Null } catch { }
    if ($paperProc) {
      $waitDeadline = (Get-Date).AddSeconds(60)
      while ((Get-Date) -lt $waitDeadline) {
        try { $paperProc.Refresh() } catch { break }
        if ($paperProc.HasExited) { break }
        Start-Sleep -Seconds 1
      }
      try { $paperProc.Refresh() } catch { }
      if ($paperProc -and -not $paperProc.HasExited) {
        $cim = Get-CimInstance Win32_Process -Filter "ProcessId=$($paperProc.Id)" -ErrorAction SilentlyContinue
        $cmd = if ($cim) { [string]$cim.CommandLine } else { "" }
        if (($cmd -match "paper\.jar") -and -not (Test-HasProdCopyMarker $cmd) -and ($cmd -notmatch "26\.2 - ")) {
          Write-Host "ISOLATION force-killing verified paper pid=$($paperProc.Id)"
          Stop-Process -Id $paperProc.Id -Force -ErrorAction SilentlyContinue
          try { $paperProc.WaitForExit(15000) | Out-Null } catch { }
        } else {
          throw "isolation Paper still running and cmdline unverified; refusing to kill"
        }
      }
    }
    $paperProc = $null
  } finally {
    if ($paperProc) {
      try { $paperProc.Refresh() } catch { }
      if (-not $paperProc.HasExited) {
        try {
          Invoke-B248Rcon $rconPassword $script:LeaseRconPort "stop" | Out-Null
          $null = $paperProc.WaitForExit(30000)
        } catch { }
        try { $paperProc.Refresh() } catch { }
        if (-not $paperProc.HasExited) {
          $cim2 = Get-CimInstance Win32_Process -Filter "ProcessId=$($paperProc.Id)" -ErrorAction SilentlyContinue
          $cmd2 = if ($cim2) { [string]$cim2.CommandLine } else { "" }
          if (($cmd2 -match "paper\.jar") -and -not (Test-HasProdCopyMarker $cmd2) -and ($cmd2 -notmatch "26\.2 - ")) {
            Stop-Process -Id $paperProc.Id -Force -ErrorAction SilentlyContinue
          }
        }
      }
    }
    [System.IO.File]::WriteAllBytes($propsPath, $propsOriginal)
    $restoredHash = Get-Sha256File $propsPath
    if ($restoredHash -ne $propsOriginalHash) {
      throw "isolation server.properties restore hash mismatch: $restoredHash != $propsOriginalHash"
    }
  }
  return [ordered]@{
    uuid = $script:IsolationUuid
    bot = $script:IsolationBot
    deliveryId = [string]$inject.deliveryId
    inserted = @($inject.inserted)
    responses = $responses
    serverPropertiesRestored = $true
  }
}

function Get-GitHead {
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try {
    $v = & git -C $Root rev-parse HEAD 2>$null
    if ($LASTEXITCODE -eq 0 -and $v) { return ([string]$v).Trim() }
  } catch { }
  $ErrorActionPreference = $prevEap
  return "unknown"
}

# ---------------- preflight ----------------
if ($Slot -notin @("slot-2", "slot-3")) {
  Write-Host "REFUSAL: Gate 3 fixed slot must be slot-2 or slot-3 (got $Slot)"
  exit 2
}
if ($HeartbeatIntervalSec -lt 10 -or $HeartbeatIntervalSec -gt 240) {
  Write-Host "REFUSAL: HeartbeatIntervalSec must be within 10..240 (got $HeartbeatIntervalSec)"
  exit 2
}
if ($TtlMinutes -lt 10) {
  Write-Host "REFUSAL: TtlMinutes too small (got $TtlMinutes)"
  exit 2
}
foreach ($req in @($CoordScript, $StageScript, $LiveTestScript, $RealClientScript)) {
  if (-not (Test-Path -LiteralPath $req)) {
    Write-Host "REFUSAL: missing required script: $req"
    exit 2
  }
}
$pythonCmd = Get-Command python -ErrorAction SilentlyContinue
if (-not $pythonCmd) {
  Write-Host "REFUSAL: python not found (sqlite helper required)"
  exit 2
}
$slotsRoot = if (-not [string]::IsNullOrWhiteSpace($env:FUGU_VERIFY_SLOTS_ROOT)) { $env:FUGU_VERIFY_SLOTS_ROOT.Trim() } else { Join-Path $env:LOCALAPPDATA "fugu-verify" }
$canonicalTarget = if ($Target) { $Target } else { Join-Path $slotsRoot $Slot }
Assert-NotProduction $canonicalTarget
$script:TargetFull = ConvertTo-FullPathSafe $canonicalTarget

New-Item -ItemType Directory -Force -Path $script:SessionDir | Out-Null
New-Item -ItemType Directory -Force -Path $script:LogDir | Out-Null
New-PythonHelper

$script:CurrentRunRecord = [ordered]@{
  batch = $script:BatchId
  runId = $script:RunId
  mode = "real"
  slot = $Slot
  owner = $Owner
  targetPath = $script:TargetFull
  startedAt = (Get-Date).ToUniversalTime().ToString("o")
  finishedAt = $null
  status = "RUNNING"
  buildBaseCommit = Get-GitHead
  leaseId = $null
  leaseExpiresAt = $null
  runs = @()
  checkpoints = @()
  snapshotManifestHash = $null
  snapshotFileCount = 0
  deployedJarSha256 = @()
  restartCheck = $null
  ledgerExport = $null
  quarantine = $null
  isolation = $null
  freeze = $null
  restore = $null
  errors = @()
}

if ($Mock) {
  $enumCount = 0
  $enumNote = "target-absent"
  if (Test-Path -LiteralPath $script:TargetFull) {
    $enumCount = @(Get-WriteSetFiles $script:TargetFull).Count
    $enumNote = "enumerated"
  }
  $script:CurrentRunRecord.mode = "mock"
  $script:CurrentRunRecord.status = "MOCK_ONLY"
  $script:CurrentRunRecord.finishedAt = (Get-Date).ToUniversalTime().ToString("o")
  $script:CurrentRunRecord.mockNote = "No coord lease acquired, no server started, no files written to slot. writeSetFiles=$enumCount ($enumNote). scripts/python/slot preflight passed."
  if (-not $PSBoundParameters.ContainsKey("ProvenancePath") -or -not $ProvenancePath) {
    $ProvenancePath = Join-Path $env:TEMP "2026-12-13-B-248-verification-provenance.mock.json"
    $script:CurrentRunRecord.mockProvenancePath = $ProvenancePath
  }
  Save-Provenance
  Write-Host "MOCK complete: provenance=$ProvenancePath writeSetFiles=$enumCount (no lease, no server)"
  exit 0
}

Write-Host "B248 VERIFY runId=$script:RunId slot=$Slot target=$script:TargetFull owner=$Owner"

$manifest = $null
try {
  # ---- single outer lease ----
  $acquireArgs = @(
    "acquire",
    "-Owner", $Owner,
    "-Slot", $Slot,
    "-Resources", "verify-server,gui-client",
    "-DurationMinutes", [string]$DurationMinutes,
    "-TtlMinutes", [string]$TtlMinutes,
    "-Purpose", ("b248-verify-session:" + $script:RunId),
    "-OwnerPid", [string]$PID,
    "-Wait", "-Json"
  )
  if ($CoordDir) { $acquireArgs += @("-CoordDir", $CoordDir) }
  $acq = Invoke-CoordJson $acquireArgs
  if ($acq.ExitCode -ne 0 -or $null -eq $acq.Data -or $acq.Data.ok -ne $true) {
    throw "REFUSAL: coord acquire failed (exit=$($acq.ExitCode)): $($acq.Text)"
  }
  $script:LeaseId = [string]$acq.Data.leaseId
  $script:LeaseSlot = [string]$acq.Data.slot
  $script:LeaseTargetPath = [string]$acq.Data.targetPath
  $script:LeaseServerPort = [int]$acq.Data.serverPort
  $script:LeaseRconPort = [int]$acq.Data.rconPort
  if (-not $script:LeaseId) { throw "acquire returned empty leaseId" }
  if ($script:LeaseSlot -ne $Slot) { throw "acquired slot mismatch: requested=$Slot got=$($script:LeaseSlot)" }
  if ((Normalize-PathKey $script:LeaseTargetPath) -ne (Normalize-PathKey $script:TargetFull)) {
    throw "acquired targetPath mismatch: canonical=$script:TargetFull lease=$script:LeaseTargetPath"
  }
  $script:TargetFull = ConvertTo-FullPathSafe $script:LeaseTargetPath
  $script:CurrentRunRecord.leaseId = $script:LeaseId
  $script:CurrentRunRecord.leaseExpiresAt = [string]$acq.Data.expiresAt
  $script:CurrentRunRecord.targetPath = $script:TargetFull
  Write-Host "COORD outer lease acquired leaseId=$script:LeaseId slot=$script:LeaseSlot serverPort=$script:LeaseServerPort rconPort=$script:LeaseRconPort expiresAt=$($acq.Data.expiresAt)"

  $propsPath0 = Join-Path $script:TargetFull "server.properties"
  if (-not (Test-Path -LiteralPath $propsPath0)) { throw "missing server.properties: $propsPath0" }
  $script:LevelName = Read-ServerProp $propsPath0 "level-name" "world"
  if (-not $script:LevelName) { $script:LevelName = "world" }

  Start-Supervisor
  Start-Sleep -Seconds 4
  [void](Assert-LeaseHealthy "post-acquire")
  Save-Provenance

  Assert-ServerStopped "pre-snapshot"
  Invoke-CheckpointAll "pre-snapshot" | Out-Null
  $script:CurrentRunRecord.checkpoints = @($script:Checkpoints)
  Save-Provenance

  $script:FreezePre = @(Get-FreezeSet "pre")
  $manifest = New-Snapshot $script:TargetFull
  $script:CurrentRunRecord.snapshotManifestHash = $script:SnapshotManifestHash
  $script:CurrentRunRecord.snapshotFileCount = $script:SnapshotFileCount
  Save-Provenance

  if (-not $SkipDeploy) {
    Invoke-InnerScript "deploy-stage" $StageScript @("-Target", $script:TargetFull, "-StageNext", "-StageS5", "-StageS6F", "-StageS9", "-StageS10", "-SkipCoord")
    $jars = @()
    foreach ($jarFile in @(Get-ChildItem -LiteralPath (Join-Path $script:TargetFull "plugins") -Filter "*.jar" -File -ErrorAction SilentlyContinue | Select-Object -First 40)) {
      $jars += [ordered]@{ name = $jarFile.Name; sha256 = Get-Sha256File $jarFile.FullName }
    }
    $script:DeployedJars = $jars
    $script:CurrentRunRecord.deployedJarSha256 = @($jars)
    Save-Provenance
  } else {
    Write-Host "DEPLOY skipped (-SkipDeploy)"
  }

  Invoke-InnerScript "b248-run1" $LiveTestScript @("-Scenario", "b248-gacha-ticket-pity", "-Target", $script:TargetFull, "-NoCoord")
  Invoke-InnerScript "b248-run2" $LiveTestScript @("-Scenario", "b248-gacha-ticket-pity", "-Target", $script:TargetFull, "-NoCoord")

  # ---- planned restart sequence (same data generation) ----
  [void](Assert-LeaseHealthy "restart-pre")
  Assert-ServerStopped "restart-pre"
  Invoke-CheckpointAll "restart-pre" | Out-Null
  $dbs = Get-DbPaths $script:TargetFull
  $sentinelSet = Invoke-PyHelper @("counter-set", $dbs.Ledger, $script:IsolationUuid, "CHEST", "3")
  if ($sentinelSet.ok -ne $true) { throw "restart sentinel counter-set failed: $($sentinelSet | ConvertTo-Json -Compress)" }
  $capPre = Capture-Persistence "before-restart"
  Write-Host "RESTART pre: $($capPre | ConvertTo-Json -Compress)"
  Invoke-InnerScript "b248-restart-runB" $LiveTestScript @("-Scenario", "b248-gacha-ticket-pity", "-Target", $script:TargetFull, "-NoCoord")
  [void](Assert-LeaseHealthy "restart-post")
  Assert-ServerStopped "restart-post"
  Invoke-CheckpointAll "restart-post" | Out-Null
  $capPost = Capture-Persistence "after-restart"
  Write-Host "RESTART post: $($capPost | ConvertTo-Json -Compress)"
  $preRows = $capPre.pendingDeliveryRows
  $postRows = $capPost.pendingDeliveryRows
  if ($preRows -is [string]) {
    $preRows = $preRows | ConvertFrom-Json
  } elseif ($null -ne $preRows -and $preRows -isnot [pscustomobject]) {
    $preRows = ($preRows | ConvertTo-Json -Compress -Depth 4 | ConvertFrom-Json)
  }
  if ($postRows -is [string]) {
    $postRows = $postRows | ConvertFrom-Json
  } elseif ($null -ne $postRows -and $postRows -isnot [pscustomobject]) {
    $postRows = ($postRows | ConvertTo-Json -Compress -Depth 4 | ConvertFrom-Json)
  }
  if ($null -eq $preRows) { $preRows = [pscustomobject]@{} }
  if ($null -eq $postRows) { $postRows = [pscustomobject]@{} }
  $postRowMap = @{}
  foreach ($postProp in @($postRows.PSObject.Properties)) {
    $postRowMap[[string]$postProp.Name] = [string]$postProp.Value
  }
  $missingPending = @()
  $changedPending = @()
  foreach ($preProp in @($preRows.PSObject.Properties)) {
    $pendingId = [string]$preProp.Name
    if (-not $postRowMap.ContainsKey($pendingId)) {
      $missingPending += $pendingId
    } elseif ($postRowMap[$pendingId] -ne [string]$preProp.Value) {
      $changedPending += $pendingId
    }
  }
  $pendingPreserved = ($missingPending.Count -eq 0 -and $changedPending.Count -eq 0)
  $script:RestartCheck = [ordered]@{ before = $capPre; after = $capPost; pendingDeliveryPreserved = $pendingPreserved; pendingDeliveryMissing = @($missingPending); pendingDeliveryChanged = @($changedPending) }
  $script:CurrentRunRecord.restartCheck = $script:RestartCheck
  if ([string]$capPre.transitionEpoch -ne [string]$capPost.transitionEpoch) {
    throw "restart transitionEpoch changed: $($capPre.transitionEpoch) -> $($capPost.transitionEpoch)"
  }
  if ($missingPending.Count -gt 0 -or $changedPending.Count -gt 0) {
    throw "restart PENDING_DELIVERY pre-existing rows not preserved: missing=$($missingPending -join ',') changed=$($changedPending -join ',') (before=$($capPre.pendingDelivery) after=$($capPost.pendingDelivery))"
  }
  if ([int]$capPost.pendingDelivery -lt [int]$capPre.pendingDelivery) {
    throw "restart pendingDelivery decreased: $($capPre.pendingDelivery) -> $($capPost.pendingDelivery)"
  }
  if ($capPost.configSchemaVersion -ne 2) {
    throw "restart config-schema-version expected 2 after first start, got: $($capPost.configSchemaVersion)"
  }
  if ([int]$capPost.sentinelChestStreak -ne 3) {
    throw "restart sentinel counter not preserved: $($capPost.sentinelChestStreak) (expected 3)"
  }
  Save-Provenance

  Invoke-InnerScript "b175-run1" $LiveTestScript @("-Scenario", "b175-gacha-reborn-core", "-Target", $script:TargetFull, "-NoCoord")
  Invoke-InnerScript "b175-run2" $LiveTestScript @("-Scenario", "b175-gacha-reborn-core", "-Target", $script:TargetFull, "-NoCoord")

  # Carried to the real-client bot so its 09 S2C dump can stamp the same runId
  # that the ledger export below stamps; correlation then requires an exact match.
  $env:FUGU_B248_RUN_ID = $script:RunId
  Invoke-InnerScript "auction-run1" $RealClientScript @("-Scenario", "auction-gacha-ui", "-Target", $script:TargetFull, "-BotUser", $script:RealBotUser, "-RequireCompanion", "-NoCoord", "-TimeoutSec", "300")
  Invoke-InnerScript "auction-run2" $RealClientScript @("-Scenario", "auction-gacha-ui", "-Target", $script:TargetFull, "-BotUser", $script:RealBotUser, "-RequireCompanion", "-NoCoord", "-TimeoutSec", "300")

  # ---- 09 ledger export ----
  [void](Assert-LeaseHealthy "ledger-export")
  Assert-ServerStopped "ledger-export"
  Invoke-CheckpointAll "ledger-export" | Out-Null
  $botUuidObj = Invoke-PyHelper @("offline-uuid", $script:RealBotUser)
  $botUuid = [string]$botUuidObj.uuid
  $exportRes = Invoke-PyHelper @("export-ledger", $dbs.Ledger, $botUuid, $script:RunId, $LedgerExportPath)
  $ledgerInfo = [ordered]@{
    path = $LedgerExportPath
    sha256 = Get-Sha256File $LedgerExportPath
    playerUuid = $botUuid
    counters = $exportRes.counters
    attempts = $exportRes.attempts
  }
  $evidenceBase = Join-Path $Root "distribution\spikes\evidence\real-client"
  $latestReal = $null
  if (Test-Path -LiteralPath $evidenceBase) {
    $latestReal = Get-ChildItem -LiteralPath $evidenceBase -Directory -Filter "*-auction-gacha-ui" -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  }
  # 09 correlation is a hard gate, not a note: S2C playerUuid/runId and all five
  # route streaks (CHEST/SILK/FISHING/CRAZY_MOB/SLOT) must exist and match the
  # ledger export exactly. Any missing/mismatching item sets TestFailure, which
  # blocks VERIFIED_PENDING_MERGE in finalize even if restore succeeds.
  $correlationErrors = @()
  $correlation = [ordered]@{
    ok = $false
    errors = @()
    ledgerPath = $LedgerExportPath
    ledgerSha256 = $ledgerInfo.sha256
    ledgerPlayerUuid = $botUuid
    ledgerRunId = $script:RunId
    s2cPath = $null
    s2cSha256 = $null
    s2cPlayerUuid = $null
    s2cRunId = $null
    values = [ordered]@{}
  }
  $s2cPath = $null
  if (-not $latestReal) {
    $correlationErrors += "latest real-client evidence dir (*-auction-gacha-ui) not found"
  } else {
    $copyDest = Join-Path $latestReal.FullName "09-gacha-drop-pity-ledger.json"
    Copy-Item -LiteralPath $LedgerExportPath -Destination $copyDest -Force
    $ledgerInfo.evidenceCopy = $copyDest
    $s2cPath = Join-Path $latestReal.FullName "09-gacha-drop-pity-s2c.json"
    $correlation.s2cPath = $s2cPath
    if (-not (Test-Path -LiteralPath $s2cPath)) {
      $correlationErrors += "09-gacha-drop-pity-s2c.json missing in latest real-client evidence dir: $s2cPath"
    }
  }
  $ledgerInfo.s2cPath = $s2cPath
  if (-not $correlationErrors -and $s2cPath -and (Test-Path -LiteralPath $s2cPath)) {
    $ledgerInfo.s2cSha256 = Get-Sha256File $s2cPath
    $correlation.s2cSha256 = $ledgerInfo.s2cSha256
    try {
      $s2cDoc = Get-Content -LiteralPath $s2cPath -Raw -Encoding UTF8 | ConvertFrom-Json
      $ledgerDoc = Get-Content -LiteralPath $LedgerExportPath -Raw -Encoding UTF8 | ConvertFrom-Json
    } catch {
      $correlationErrors += "09 JSON parse failed: $($_.Exception.Message)"
      $s2cDoc = $null
      $ledgerDoc = $null
    }
    if ($null -ne $s2cDoc) {
      $s2cUuid = Get-PropCI $s2cDoc @("playerUuid", "player_uuid", "uuid", "playerId")
      if ($null -eq $s2cUuid) {
        $nestedPlayer = Get-PropCI $s2cDoc @("player", "identity")
        if ($null -ne $nestedPlayer) {
          $s2cUuid = Get-PropCI $nestedPlayer @("playerUuid", "player_uuid", "uuid", "id")
        }
      }
      $s2cRunId = Get-PropCI $s2cDoc @("runId", "run_id")
      if ($null -ne $s2cUuid) { $correlation.s2cPlayerUuid = [string]$s2cUuid }
      if ($null -ne $s2cRunId) { $correlation.s2cRunId = [string]$s2cRunId }
      $ledgerUuid = Get-PropCI $ledgerDoc @("playerUuid", "player_uuid", "uuid")
      $ledgerRunId = Get-PropCI $ledgerDoc @("runId", "run_id")
      if ([string]::IsNullOrWhiteSpace([string]$s2cUuid)) {
        $correlationErrors += "s2c playerUuid missing"
      } elseif ([string]$s2cUuid -ne $botUuid) {
        $correlationErrors += "s2c playerUuid mismatch: s2c=$s2cUuid expected(ledger/bot)=$botUuid"
      }
      if ([string]::IsNullOrWhiteSpace([string]$ledgerUuid) -or [string]$ledgerUuid -ne $botUuid) {
        $correlationErrors += "ledger playerUuid mismatch: ledger=$ledgerUuid expected=$botUuid"
      }
      if ([string]::IsNullOrWhiteSpace([string]$s2cRunId)) {
        $correlationErrors += "s2c runId missing"
      } elseif ([string]$s2cRunId -ne $script:RunId -or [string]$s2cRunId -ne [string]$ledgerRunId) {
        $correlationErrors += "s2c runId mismatch: s2c=$s2cRunId expected=$($script:RunId) ledger=$ledgerRunId"
      }
      $ledgerInfo.s2cUuidMatch = (-not [string]::IsNullOrWhiteSpace([string]$s2cUuid) -and [string]$s2cUuid -eq $botUuid)
      $s2cValues = Get-RouteValuesFromDoc $s2cDoc
      $ledgerValues = Get-RouteValuesFromDoc $ledgerDoc
      foreach ($srcName in @("CHEST", "SILK", "FISHING", "CRAZY_MOB", "SLOT")) {
        $entry = [ordered]@{ s2c = $null; ledger = $null }
        if ($s2cValues.ContainsKey($srcName)) { $entry.s2c = [int]$s2cValues[$srcName] }
        if ($ledgerValues.ContainsKey($srcName)) { $entry.ledger = [int]$ledgerValues[$srcName] }
        $correlation.values[$srcName] = $entry
        if ($null -eq $entry.s2c) {
          $correlationErrors += "s2c route value missing: $srcName"
        } elseif ($null -eq $entry.ledger) {
          $correlationErrors += "ledger route value missing: $srcName"
        } elseif ($entry.s2c -ne $entry.ledger) {
          $correlationErrors += "route value mismatch $srcName`: s2c=$($entry.s2c) ledger=$($entry.ledger)"
        }
      }
    }
  }
  $correlation.ok = ($correlationErrors.Count -eq 0)
  $correlation.errors = @($correlationErrors)
  $ledgerInfo.correlation = $correlation
  if (-not $correlation.ok) {
    $corrMsg = "09 correlation failed: " + ($correlationErrors -join "; ")
    if ($script:TestFailure) {
      $script:TestFailure = $script:TestFailure + "; " + $corrMsg
    } else {
      $script:TestFailure = $corrMsg
    }
    Write-Host "09 CORRELATION FAILED (VERIFIED_PENDING_MERGE blocked): $corrMsg"
  } else {
    Write-Host "09 CORRELATION ok: uuid=$botUuid runId=$script:RunId routes=CHEST/SILK/FISHING/CRAZY_MOB/SLOT exact match"
  }
  $script:LedgerExportRecord = $ledgerInfo
  $script:CurrentRunRecord.ledgerExport = $ledgerInfo
  Save-Provenance

  $script:FreezePostTests = @(Get-FreezeSet "post-tests")

  # ---- anomaly isolation (tail, dedicated UUID only) ----
  try {
    $script:IsolationResult = Invoke-IsolationSequence
    $script:CurrentRunRecord.isolation = $script:IsolationResult
  } catch {
    $script:IsolationResult = [ordered]@{ ok = $false; error = $_.Exception.Message }
    $script:CurrentRunRecord.isolation = $script:IsolationResult
    $isoMsg = "isolation: $($_.Exception.Message)"
    if ($script:TestFailure) {
      $script:TestFailure = $script:TestFailure + "; " + $isoMsg
    } else {
      $script:TestFailure = $isoMsg
    }
    Write-Host "ISOLATION FAILED (continuing to restore): $($_.Exception.Message)"
  }
  Save-Provenance
  try {
    Assert-ServerStopped "post-isolation"
  } catch {
    Write-Host "post-isolation server-stopped check: $($_.Exception.Message)"
  }
  $script:FreezePostIsolation = @(Get-FreezeSet "post-isolation")
} catch {
  $script:FatalError = $_.Exception.Message
  Write-Host "ERROR: $script:FatalError"
  $script:CurrentRunRecord.errors = @(@($script:CurrentRunRecord.errors) + $script:FatalError)
}

# ---------------- restore phase (lease-gated) ----------------
if ($null -ne $manifest) {
  try {
    [void](Assert-LeaseHealthy "before-restore")
    Assert-ServerStopped "before-restore"
    Invoke-CheckpointAll "pre-restore" | Out-Null
    $script:CurrentRunRecord.checkpoints = @($script:Checkpoints)
    $restoreRes = Restore-Snapshot $script:TargetFull $manifest
    $script:RestoreDetail = $restoreRes
    $script:FreezePostRestore = @(Get-FreezeSet "post-restore")
    $preSet = @($script:FreezePre)
    $postSet = @($script:FreezePostRestore)
    $residue = @($postSet | Where-Object { $preSet -notcontains $_ })
    $missingFrozen = @($preSet | Where-Object { $postSet -notcontains $_ })
    $script:RestoreOk = [bool]($restoreRes.ok -and $residue.Count -eq 0 -and $missingFrozen.Count -eq 0)
    $postTestsSet = @($script:FreezePostTests)
    $testDerived = @($postTestsSet | Where-Object { $preSet -notcontains $_ })
    $script:CurrentRunRecord.freeze = [ordered]@{
      pre = $preSet
      postTests = $postTestsSet
      postIsolation = @($script:FreezePostIsolation)
      postRestore = $postSet
      testDerivedBeforeRestore = $testDerived
      residueAfterRestore = $residue
      missingAfterRestore = $missingFrozen
    }
    $script:CurrentRunRecord.restore = $restoreRes
    if (-not $restoreRes.ok) {
      $script:Quarantined = $true
      Write-Host "RESTORE HASH MISMATCH -> QUARANTINED missing=$($restoreRes.missingCount) mismatch=$($restoreRes.mismatchCount) extra=$($restoreRes.extraCount)"
    }
    if ($residue.Count -gt 0 -or $missingFrozen.Count -gt 0) {
      $script:Quarantined = $true
      Write-Host "RESTORE FREEZE MISMATCH -> QUARANTINED residue=$($residue.Count) missing=$($missingFrozen.Count)"
    }
  } catch {
    $script:Quarantined = $true
    $msg = $_.Exception.Message
    Write-Host "RESTORE BLOCKED/FAILED -> QUARANTINED: $msg"
    $script:CurrentRunRecord.errors = @(@($script:CurrentRunRecord.errors) + ("restore: " + $msg))
    $script:CurrentRunRecord.restore = [ordered]@{ ok = $false; error = $msg }
  }
} else {
  if ($script:LeaseId) {
    # Lease held but no snapshot (early failure): slot was not written by us beyond
    # possible deploy; mark quarantine only if deploy may have happened.
    Write-Host "No snapshot taken; restore not attempted."
  }
}

# ---------------- finalize ----------------
if ($script:Quarantined) {
  $script:CurrentRunRecord.status = "QUARANTINED"
  $script:ExitCode = 3
} elseif ($script:FatalError -or $script:TestFailure) {
  $script:CurrentRunRecord.status = if ($script:RestoreOk -or $null -eq $manifest) { "FAILED" } else { "FAILED" }
  if (-not $script:RestoreOk -and $null -ne $manifest) {
    $script:CurrentRunRecord.status = "QUARANTINED"
    $script:ExitCode = 3
  } else {
    $script:ExitCode = 1
  }
} elseif ($null -ne $manifest -and $script:RestoreOk) {
  $script:CurrentRunRecord.status = "VERIFIED_PENDING_MERGE"
  $script:ExitCode = 0
} else {
  $script:CurrentRunRecord.status = "QUARANTINED"
  $script:ExitCode = 3
}
if ($script:TestFailure) {
  $script:CurrentRunRecord.errors = @(@($script:CurrentRunRecord.errors) + $script:TestFailure)
}
if (($script:Quarantined -or $script:CurrentRunRecord.status -eq "QUARANTINED") -and $null -eq $script:QuarantineRecord) {
  $finalReason = "run quarantined"
  if ($script:FatalError) { $finalReason = "fatal: $script:FatalError" }
  elseif ($script:TestFailure) { $finalReason = "test failure: $script:TestFailure" }
  [void](Set-Quarantine $finalReason "finalize")
} elseif ($script:QuarantineRecord) {
  $script:CurrentRunRecord.quarantine = $script:QuarantineRecord
}
$script:CurrentRunRecord.finishedAt = (Get-Date).ToUniversalTime().ToString("o")
$script:CurrentRunRecord.runs = @($script:Runs)
try {
  Save-Provenance
} catch {
  Write-Host "WARN provenance save: $($_.Exception.Message)"
}

Stop-Supervisor
if ($script:CurrentRunRecord.status -eq "QUARANTINED" -or $script:Quarantined) {
  # Quarantined slots are never handed back unconditionally: the coord lease is
  # intentionally NOT released here. The quarantine record (provenance +
  # quarantine.json in the session dir) carries leaseId/slot/target/reason for
  # manual intervention; the heartbeat supervisor is already stopped above.
  Write-Host "QUARANTINED: coord lease NOT released leaseId=$script:LeaseId slot=$script:LeaseSlot record=$script:QuarantinePath manual intervention required"
} elseif ($script:LeaseId -and (Test-Path -LiteralPath $CoordScript)) {
  try {
    $relArgs = @("release", "-LeaseId", $script:LeaseId, "-Json")
    if ($CoordDir) { $relArgs += @("-CoordDir", $CoordDir) }
    $rel = Invoke-CoordJson $relArgs
    if ($rel.ExitCode -eq 0) {
      Write-Host "COORD released leaseId=$script:LeaseId"
    } else {
      Write-Host "WARN coord release exit=$($rel.ExitCode): $($rel.Text)"
      if ($script:ExitCode -eq 0) { $script:ExitCode = 1 }
    }
  } catch {
    Write-Host "WARN coord release: $($_.Exception.Message)"
  }
}

Write-Host "B248 VERIFY EXIT $script:ExitCode status=$($script:CurrentRunRecord.status) runId=$script:RunId provenance=$ProvenancePath"
exit $script:ExitCode
