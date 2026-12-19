#Requires -Version 5.1
# B-243a Gate 2B/3 isolated sandbox verification harness.
# Pure 7-bit ASCII for Windows PowerShell 5.1 compatibility.
# Modes:
#   default            : Run full Step 4-1..4-4 isolated verification (unprivileged parent).
#   -IsolationHelper   : Single UAC-elevated helper managing non-dynamic WFP + ActiveStore FW.
#   -IsolationCleanup  : Idempotent recovery of fixed-GUID WFP objects and ActiveStore FW rules.

param(
  [string]$PaperSeedDir = "",
  [string]$SandboxRoot = "",
  [string]$EvidenceDir = "",
  [switch]$IsolationHelper,
  [switch]$IsolationCleanup,
  [string]$RunId = "",
  [int]$ParentPid = 0,
  [string]$IsolatedJavaExe = "",
  [string]$IsolatedNodeExe = "",
  [string]$HelperReadyFile = "",
  [string]$HelperProofFile = "",
  [string]$HelperStatusFile = "",
  [int]$ProbeAllowPort = 0,
  [string]$ProbeAllowDropEvent = "",
  [string]$ProbeAllowDroppedFile = "",
  [string]$ExpectedRunMjsSha256 = "ade59bf9981ebdfd7a81d9fed302d42a4dbf935860fc1fda308a9b3aa88b6def"
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

# ---------------------------------------------------------------------------
# Fixed Constants (B-243a section 5.2 / 5.3 normative contract)
# ---------------------------------------------------------------------------
$script:SERVER_PORT = 1127
$script:RCON_PORT = 25579
$script:WFP_PROVIDER_GUID = "B243A001-7F41-4E2A-9B01-000000000001"
$script:WFP_SUBLAYER_GUID = "B243A001-7F41-4E2A-9B01-000000000002"
$script:FW_RULE_PREFIX = "FuguB243aSandbox-"
$script:HUMAN_OP_NAMES = @("kanntakun05", "poterian0818", "kantatest", "sato", "ttmhs417")
$script:ALLOWED_BOT_NAMES = @("fugubot1", "fugubot2", "fugubot3")
$script:VIA_PINS = @(
  @{ Name = "ViaVersion-5.12.1.jar"; Sha = "b8033807e7182c35003a45962352dd642c1e91880ca281da3a43cb6f481a95a2" },
  @{ Name = "ViaBackwards-5.12.1.jar"; Sha = "29d94d3a26c85c8a327574b2322db4078992ae457f0173325431a12aac384911" }
)
$script:SEED_REQUIRED_PREFIXES = @{
  "paper-26.2-87.jar"          = "3ab75366"
  "sqlite-jdbc-3.49.1.0.jar"   = "5c8609d2"
  "VaultUnlocked-2.20.2.jar"   = "bd9e7a31"
}
$script:CLEAN_NODE_ENV_WHITELIST = @(
  "FUGU_RCON_HOST", "FUGU_RCON_PORT", "FUGU_RCON_PASSWORD",
  "FUGU_MC_HOST", "FUGU_MC_PORT", "FUGU_PROFILES",
  "FUGU_LOG", "FUGU_LOG_OFFSET", "FUGU_EVIDENCE",
  "FUGU_KEEP_SERVER", "FUGU_NO_SHOTS", "FUGU_SERVER",
  "SystemRoot", "TEMP", "TMP"
)
$script:DIAG_IDENTITY_COMMON_KEYS = @(
  "boot_id", "boot_gen", "pid", "process_start_ms",
  "server_dir_hash", "sqlite_code_source", "spi_matrix", "current_tick"
)
$script:BUDGET_TOTAL_SEC = 8100
$script:BUDGET_BOOT_SEC = 180
$script:BUDGET_STOP_SEC = 45
$script:BUDGET_RCON_SINGLE_SEC = 8
$script:BUDGET_RCON_BUNDLE_SEC = 30
$script:BUDGET_FUNC_PARENT_SEC = 300
$script:BUDGET_SHORT_PARENT_SEC = 105
$script:BUDGET_LOAD_PARENT_SEC = 210
$script:BUDGET_CHILD_KILL_SEC = 15

$EnvScript = Join-Path $PSScriptRoot "fugu-env.ps1"
if (Test-Path -LiteralPath $EnvScript) {
  . $EnvScript
  $script:RepoRoot = Get-FuguRepoRoot $PSScriptRoot
  $script:JavaHome = Get-FuguJavaHome $script:RepoRoot
  $script:BuildRoot = Get-FuguBuildRoot $script:RepoRoot
} else {
  $script:RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
  $script:JavaHome = "C:\fugu-work\tools\jdk-25"
  $script:BuildRoot = Join-Path $env:LOCALAPPDATA "Temp\fugu-build"
}
$script:LiveTestRoot = Join-Path $script:RepoRoot "distribution\live-test"
if ([string]::IsNullOrWhiteSpace($SandboxRoot)) {
  $SandboxRoot = Join-Path $env:LOCALAPPDATA "fugu-verify\b243a-sandbox"
}
if ([string]::IsNullOrWhiteSpace($EvidenceDir)) {
  $EvidenceDir = Join-Path $script:RepoRoot "docs\audits\evidence\B-243a"
}
if ([string]::IsNullOrWhiteSpace($RunId)) {
  $RunId = (Get-Date -Format "yyyyMMdd-HHmmss") + "-p" + $PID
}
if ($RunId -notmatch "^[A-Za-z0-9_-]+$") {
  throw "REFUSAL: -RunId must match ^[A-Za-z0-9_-]+$ : $RunId"
}

# ---------------------------------------------------------------------------
# Inline C#/.NET Native Helpers (Job Object, Non-Dynamic WFP, 1ms Log Watcher)
# ---------------------------------------------------------------------------
function Initialize-B243aNativeTypes {
  if (-not ("Fugu.B243a.JobLauncher" -as [type])) {
    Add-Type -Language CSharp -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;

namespace Fugu.B243a {
  public sealed class LaunchedProcessInfo {
    public int ProcessId { get; set; }
    public long StartTimeUtcMs { get; set; }
    public IntPtr ProcessHandle { get; set; }
    public IntPtr JobHandle { get; set; }
    public uint ActiveProcessLimitReadback { get; set; }
    public uint LimitFlagsReadback { get; set; }
  }

  public static class JobLauncher {
    private const uint CREATE_SUSPENDED = 0x00000004;
    private const uint CREATE_UNICODE_ENVIRONMENT = 0x00000400;
    private const uint DETACHED_PROCESS = 0x00000008;
    private const uint STARTF_USESTDHANDLES = 0x00000100;
    private const uint JOB_OBJECT_LIMIT_ACTIVE_PROCESS = 0x00000008;
    private const uint JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000;
    private const int JobObjectExtendedLimitInformation = 9;
    private const uint GENERIC_WRITE = 0x40000000;
    private const uint GENERIC_READ = 0x80000000;
    private const uint FILE_SHARE_READ = 0x00000001;
    private const uint FILE_SHARE_WRITE = 0x00000002;
    private const uint FILE_SHARE_DELETE = 0x00000004;
    private const uint CREATE_ALWAYS = 2;
    private const uint OPEN_EXISTING = 3;
    private const uint FILE_ATTRIBUTE_NORMAL = 0x80;
    private static readonly IntPtr INVALID_HANDLE_VALUE = new IntPtr(-1);

    [StructLayout(LayoutKind.Sequential)]
    private struct SECURITY_ATTRIBUTES {
      public int nLength;
      public IntPtr lpSecurityDescriptor;
      [MarshalAs(UnmanagedType.Bool)] public bool bInheritHandle;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct STARTUPINFOW {
      public int cb;
      public string lpReserved;
      public string lpDesktop;
      public string lpTitle;
      public uint dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
      public ushort wShowWindow, cbReserved2;
      public IntPtr lpReserved2, hStdInput, hStdOutput, hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROCESS_INFORMATION {
      public IntPtr hProcess;
      public IntPtr hThread;
      public uint dwProcessId;
      public uint dwThreadId;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JOBOBJECT_BASIC_LIMIT_INFORMATION {
      public long PerProcessUserTimeLimit;
      public long PerJobUserTimeLimit;
      public uint LimitFlags;
      public UIntPtr MinimumWorkingSetSize;
      public UIntPtr MaximumWorkingSetSize;
      public uint ActiveProcessLimit;
      public UIntPtr Affinity;
      public uint PriorityClass;
      public uint SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct IO_COUNTERS {
      public ulong ReadOperationCount, WriteOperationCount, OtherOperationCount;
      public ulong ReadTransferCount, WriteTransferCount, OtherTransferCount;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JOBOBJECT_EXTENDED_LIMIT_INFORMATION {
      public JOBOBJECT_BASIC_LIMIT_INFORMATION BasicLimitInformation;
      public IO_COUNTERS IoInfo;
      public UIntPtr ProcessMemoryLimit;
      public UIntPtr JobMemoryLimit;
      public UIntPtr PeakProcessMemoryUsed;
      public UIntPtr PeakJobMemoryUsed;
    }

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateFileW(string name, uint access, uint share, ref SECURITY_ATTRIBUTES sa, uint disp, uint flags, IntPtr tmpl);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateJobObjectW(IntPtr sa, string name);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetInformationJobObject(IntPtr hJob, int infoClass, ref JOBOBJECT_EXTENDED_LIMIT_INFORMATION info, uint len);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool QueryInformationJobObject(IntPtr hJob, int infoClass, out JOBOBJECT_EXTENDED_LIMIT_INFORMATION info, uint len, out uint retLen);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool AssignProcessToJobObject(IntPtr hJob, IntPtr hProcess);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateProcessW(string app, StringBuilder cmd, IntPtr psa, IntPtr tsa, [MarshalAs(UnmanagedType.Bool)] bool inherit, uint flags, IntPtr env, string cwd, ref STARTUPINFOW si, out PROCESS_INFORMATION pi);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint ResumeThread(IntPtr hThread);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool TerminateProcess(IntPtr hProcess, uint exitCode);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr h);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetProcessTimes(IntPtr hProcess, out long c, out long e, out long k, out long u);

    public static LaunchedProcessInfo StartInLockedJob(string exePath, string args, string workingDir, IDictionary<string, string> envMap, string stdoutPath, string stderrPath) {
      SECURITY_ATTRIBUTES sa = new SECURITY_ATTRIBUTES { nLength = Marshal.SizeOf(typeof(SECURITY_ATTRIBUTES)), bInheritHandle = true };
      IntPtr hOut = INVALID_HANDLE_VALUE;
      IntPtr hErr = INVALID_HANDLE_VALUE;
      IntPtr hIn = INVALID_HANDLE_VALUE;
      IntPtr hJob = IntPtr.Zero;
      IntPtr envPtr = IntPtr.Zero;
      PROCESS_INFORMATION pi = new PROCESS_INFORMATION();
      bool started = false;
      try {
        hIn = CreateFileW("NUL", GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, ref sa, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, IntPtr.Zero);
        hOut = CreateFileW(stdoutPath, GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, ref sa, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, IntPtr.Zero);
        hErr = CreateFileW(stderrPath, GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, ref sa, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, IntPtr.Zero);
        if (hIn == INVALID_HANDLE_VALUE || hOut == INVALID_HANDLE_VALUE || hErr == INVALID_HANDLE_VALUE) {
          throw new Win32Exception(Marshal.GetLastWin32Error(), "Failed to open stdio handles");
        }
        hJob = CreateJobObjectW(IntPtr.Zero, null);
        if (hJob == IntPtr.Zero) throw new Win32Exception(Marshal.GetLastWin32Error(), "CreateJobObjectW failed");
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION lim = new JOBOBJECT_EXTENDED_LIMIT_INFORMATION();
        lim.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS;
        lim.BasicLimitInformation.ActiveProcessLimit = 1;
        uint sz = (uint)Marshal.SizeOf(typeof(JOBOBJECT_EXTENDED_LIMIT_INFORMATION));
        if (!SetInformationJobObject(hJob, JobObjectExtendedLimitInformation, ref lim, sz)) {
          throw new Win32Exception(Marshal.GetLastWin32Error(), "SetInformationJobObject failed");
        }
        if (envMap != null) {
          StringBuilder eb = new StringBuilder();
          List<string> envKeys = new List<string>(envMap.Keys);
          envKeys.Sort(StringComparer.OrdinalIgnoreCase);
          foreach (string envKey in envKeys) {
            eb.Append(envKey).Append('=').Append(envMap[envKey] ?? "").Append('\0');
          }
          eb.Append('\0');
          byte[] bytes = Encoding.Unicode.GetBytes(eb.ToString());
          envPtr = Marshal.AllocHGlobal(bytes.Length);
          Marshal.Copy(bytes, 0, envPtr, bytes.Length);
        }
        STARTUPINFOW si = new STARTUPINFOW();
        si.cb = Marshal.SizeOf(typeof(STARTUPINFOW));
        si.dwFlags = STARTF_USESTDHANDLES;
        si.hStdInput = hIn;
        si.hStdOutput = hOut;
        si.hStdError = hErr;
        StringBuilder cmd = new StringBuilder("\"" + exePath + "\" " + (args ?? ""));
        uint flags = CREATE_SUSPENDED | DETACHED_PROCESS | (envPtr != IntPtr.Zero ? CREATE_UNICODE_ENVIRONMENT : 0);
        if (!CreateProcessW(exePath, cmd, IntPtr.Zero, IntPtr.Zero, true, flags, envPtr, workingDir, ref si, out pi)) {
          throw new Win32Exception(Marshal.GetLastWin32Error(), "CreateProcessW(CREATE_SUSPENDED) failed");
        }
        started = true;
        if (!AssignProcessToJobObject(hJob, pi.hProcess)) {
          throw new Win32Exception(Marshal.GetLastWin32Error(), "AssignProcessToJobObject failed");
        }
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION rb;
        uint retLen;
        if (!QueryInformationJobObject(hJob, JobObjectExtendedLimitInformation, out rb, sz, out retLen)) {
          throw new Win32Exception(Marshal.GetLastWin32Error(), "QueryInformationJobObject failed");
        }
        uint reqFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS;
        if (rb.BasicLimitInformation.ActiveProcessLimit != 1 || (rb.BasicLimitInformation.LimitFlags & reqFlags) != reqFlags) {
          throw new InvalidOperationException("Job Object readback mismatch: ActiveProcessLimit=" + rb.BasicLimitInformation.ActiveProcessLimit + " LimitFlags=" + rb.BasicLimitInformation.LimitFlags);
        }
        long c, e, k, u;
        long startMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        if (GetProcessTimes(pi.hProcess, out c, out e, out k, out u)) {
          startMs = DateTimeOffset.FromFileTime(c).ToUnixTimeMilliseconds();
        }
        if (ResumeThread(pi.hThread) == 0xFFFFFFFFu) {
          throw new Win32Exception(Marshal.GetLastWin32Error(), "ResumeThread failed");
        }
        CloseHandle(pi.hThread);
        pi.hThread = IntPtr.Zero;
        var res = new LaunchedProcessInfo {
          ProcessId = (int)pi.dwProcessId,
          StartTimeUtcMs = startMs,
          ProcessHandle = pi.hProcess,
          JobHandle = hJob,
          ActiveProcessLimitReadback = rb.BasicLimitInformation.ActiveProcessLimit,
          LimitFlagsReadback = rb.BasicLimitInformation.LimitFlags
        };
        hJob = IntPtr.Zero;
        pi.hProcess = IntPtr.Zero;
        return res;
      } catch {
        if (started && pi.hProcess != IntPtr.Zero) {
          try { TerminateProcess(pi.hProcess, 1); } catch { }
        }
        if (pi.hThread != IntPtr.Zero) CloseHandle(pi.hThread);
        if (pi.hProcess != IntPtr.Zero) CloseHandle(pi.hProcess);
        if (hJob != IntPtr.Zero) CloseHandle(hJob);
        throw;
      } finally {
        if (envPtr != IntPtr.Zero) Marshal.FreeHGlobal(envPtr);
        if (hIn != INVALID_HANDLE_VALUE) CloseHandle(hIn);
        if (hOut != INVALID_HANDLE_VALUE) CloseHandle(hOut);
        if (hErr != INVALID_HANDLE_VALUE) CloseHandle(hErr);
      }
    }

    public static void CloseLaunchedHandles(LaunchedProcessInfo info) {
      if (info == null) return;
      if (info.ProcessHandle != IntPtr.Zero) { CloseHandle(info.ProcessHandle); info.ProcessHandle = IntPtr.Zero; }
      if (info.JobHandle != IntPtr.Zero) { CloseHandle(info.JobHandle); info.JobHandle = IntPtr.Zero; }
    }
  }
}
'@
  }

  if (-not ("Fugu.B243a.WfpBoundary" -as [type])) {
    Add-Type -Language CSharp -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

namespace Fugu.B243a {
  public sealed class WfpFilterRecord {
    public ulong FilterId { get; set; }
    public string FilterKey { get; set; }
    public string Name { get; set; }
    public string LayerKey { get; set; }
    public string SubLayerKey { get; set; }
    public string ProviderKey { get; set; }
    public uint Flags { get; set; }
    public uint ActionType { get; set; }
    public uint WeightType { get; set; }
    public byte WeightUint8 { get; set; }
    public bool HasClearActionRight { get; set; }
    public bool HasPersistentFlag { get; set; }
    public string AppId { get; set; }
    public uint AppIdValueType { get; set; }
    public uint RemoteAddress { get; set; }
    public bool HasRemoteAddress { get; set; }
    public uint RemoteAddressValueType { get; set; }
    public ushort RemotePort { get; set; }
    public bool HasRemotePort { get; set; }
    public uint RemotePortValueType { get; set; }
    public byte RemoteProtocol { get; set; }
    public bool HasRemoteProtocol { get; set; }
    public uint RemoteProtocolValueType { get; set; }
    public string ConditionSummary { get; set; }
  }

  public static class WfpBoundary {
    private const uint RPC_C_AUTHN_WINNT = 10;
    private const uint FWP_E_ALREADY_EXISTS = 0x80320009;
    private const uint FWP_E_IN_USE = 0x8032000A;
    // SDK 10.0.26100 winerror.h: distinct not-found codes per object kind.
    private const uint FWP_E_FILTER_NOT_FOUND = 0x80320003;
    private const uint FWP_E_PROVIDER_NOT_FOUND = 0x80320005;
    private const uint FWP_E_SUBLAYER_NOT_FOUND = 0x80320007;
    private const uint FWP_E_NOT_FOUND = 0x80320008;
    private const uint FWP_DATA_UINT8 = 1;
    private const uint FWP_DATA_UINT16 = 2;
    private const uint FWP_DATA_UINT32 = 3;
    // SDK 10.0.26100 fwptypes.h FWP_DATA_TYPE enum: FWP_BYTE_BLOB_TYPE = 12.
    private const uint FWP_DATA_BYTE_BLOB = 12;
    private const uint FWP_BYTE_BLOB_TYPE = 12;
    private const uint FWP_MATCH_EQUAL = 0;
    private const uint FWP_ACTION_BLOCK = 0x00001001;
    private const uint FWP_ACTION_PERMIT = 0x00001002;
    // SDK 10.0.26100 fwpmtypes.h: FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT = 0x00000008.
    private const uint FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT = 0x00000008;
    private const uint FWPM_FILTER_FLAG_PERSISTENT = 0x00000001;

    public static readonly Guid ProviderGuid = new Guid("B243A001-7F41-4E2A-9B01-000000000001");
    public static readonly Guid SubLayerGuid = new Guid("B243A001-7F41-4E2A-9B01-000000000002");
    public static readonly Guid LayerConnectV4 = new Guid("C38D57D1-05A7-4C33-904F-7FBCEEE60E82");
    public static readonly Guid LayerConnectV6 = new Guid("4A72393B-319F-44BC-84C3-BA54DCB3B6B4");
    public static readonly Guid CondAppId = new Guid("D78E1E87-8644-4EA5-9437-D809ECEFC971");
    // SDK 10.0.26100 fwpmu.h: FWPM_CONDITION_IP_REMOTE_ADDRESS / _IP_REMOTE_PORT.
    public static readonly Guid CondIpRemoteAddr = new Guid("B235AE9A-1D64-49B8-A44C-5FF3D9095045");
    public static readonly Guid CondIpRemotePort = new Guid("C35A604D-D22B-4E1A-91B4-68F674EE674B");
    public static readonly Guid CondIpProtocol = new Guid("3971EF2B-623E-4F9A-8CB1-6E79B806B9A7");

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct FWPM_DISPLAY_DATA0 {
      public string name;
      public string description;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FWP_BYTE_BLOB {
      public uint size;
      public IntPtr data;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FWPM_SESSION0 {
      public Guid sessionKey;
      public FWPM_DISPLAY_DATA0 displayData;
      public uint flags; // 0 = non-dynamic (survives parent/helper crash, cleared on reboot)
      public uint txnWaitTimeoutInMSec;
      public uint processId;
      public IntPtr sid;
      [MarshalAs(UnmanagedType.LPWStr)] public string username;
      [MarshalAs(UnmanagedType.Bool)] public bool kernelMode;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FWPM_PROVIDER0 {
      public Guid providerKey;
      public FWPM_DISPLAY_DATA0 displayData;
      public uint flags;
      public FWP_BYTE_BLOB providerData;
      [MarshalAs(UnmanagedType.LPWStr)] public string serviceName;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FWPM_SUBLAYER0 {
      public Guid subLayerKey;
      public FWPM_DISPLAY_DATA0 displayData;
      public uint flags;
      public IntPtr providerKey;
      public FWP_BYTE_BLOB providerData;
      public ushort weight;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct FWP_VALUE0 {
      [FieldOffset(0)] public uint type;
      [FieldOffset(8)] public byte uint8;
      [FieldOffset(8)] public ushort uint16;
      [FieldOffset(8)] public uint uint32;
      [FieldOffset(8)] public IntPtr ptr;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FWPM_FILTER_CONDITION0 {
      public Guid fieldKey;
      public uint matchType;
      public FWP_VALUE0 conditionValue;
    }

    // SDK fwpmtypes.h FWPM_ACTION0: type at 0, union (filterType/calloutKey GUID) at 4, size 20 on x64.
    [StructLayout(LayoutKind.Explicit, Size = 20)]
    private struct FWPM_ACTION0 {
      [FieldOffset(0)] public uint type;
      [FieldOffset(4)] public Guid filterType;
      [FieldOffset(4)] public Guid calloutKey;
    }

    // SDK fwpmtypes.h FWPM_FILTER0 anonymous union: UINT64 rawContext / GUID providerContextKey.
    // Union size is max(8, 16) = 16 bytes on x64; an 8-byte field shifts filterId by 8.
    [StructLayout(LayoutKind.Explicit, Size = 16)]
    private struct FWPM_FILTER_CONTEXT_UNION {
      [FieldOffset(0)] public ulong rawContext;
      [FieldOffset(0)] public Guid providerContextKey;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FWPM_FILTER0 {
      public Guid filterKey;
      public FWPM_DISPLAY_DATA0 displayData;
      public uint flags;
      public IntPtr providerKey;
      public FWP_BYTE_BLOB providerData;
      public Guid layerKey;
      public Guid subLayerKey;
      public FWP_VALUE0 weight;
      public uint numFilterConditions;
      public IntPtr filterCondition;
      public FWPM_ACTION0 action;
      public FWPM_FILTER_CONTEXT_UNION context;
      public IntPtr reserved;
      public ulong filterId;
      public FWP_VALUE0 effectiveWeight;
    }

    [DllImport("fwpuclnt.dll", CharSet = CharSet.Unicode)]
    private static extern uint FwpmEngineOpen0(string serverName, uint authnService, IntPtr authIdentity, ref FWPM_SESSION0 session, out IntPtr engineHandle);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmEngineClose0(IntPtr engineHandle);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmTransactionBegin0(IntPtr engineHandle, uint flags);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmTransactionCommit0(IntPtr engineHandle);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmTransactionAbort0(IntPtr engineHandle);

    [DllImport("fwpuclnt.dll", CharSet = CharSet.Unicode)]
    private static extern uint FwpmGetAppIdFromFileName0(string fileName, out IntPtr appId);

    [DllImport("fwpuclnt.dll")]
    private static extern void FwpmFreeMemory0(ref IntPtr p);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmProviderAdd0(IntPtr engineHandle, ref FWPM_PROVIDER0 provider, IntPtr sd);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmProviderDeleteByKey0(IntPtr engineHandle, ref Guid key);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmSubLayerAdd0(IntPtr engineHandle, ref FWPM_SUBLAYER0 subLayer, IntPtr sd);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmSubLayerDeleteByKey0(IntPtr engineHandle, ref Guid key);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmSubLayerGetByKey0(IntPtr engineHandle, ref Guid key, out IntPtr subLayer);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmFilterAdd0(IntPtr engineHandle, ref FWPM_FILTER0 filter, IntPtr sd, out ulong id);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmFilterDeleteById0(IntPtr engineHandle, ulong id);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmFilterCreateEnumHandle0(IntPtr engineHandle, IntPtr enumTemplate, out IntPtr enumHandle);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmFilterEnum0(IntPtr engineHandle, IntPtr enumHandle, uint numRequested, out IntPtr entries, out uint numReturned);

    [DllImport("fwpuclnt.dll")]
    private static extern uint FwpmFilterDestroyEnumHandle0(IntPtr engineHandle, IntPtr enumHandle);

    private static IntPtr OpenEngine() {
      FWPM_SESSION0 sess = new FWPM_SESSION0();
      sess.flags = 0; // non-dynamic
      sess.displayData = new FWPM_DISPLAY_DATA0 { name = "FuguB243aSandboxSession", description = "Non-dynamic non-persistent B-243a sandbox WFP session" };
      IntPtr h;
      uint rc = FwpmEngineOpen0(null, RPC_C_AUTHN_WINNT, IntPtr.Zero, ref sess, out h);
      if (rc != 0) throw new InvalidOperationException("FwpmEngineOpen0 failed: 0x" + rc.ToString("X8"));
      return h;
    }

    public static List<WfpFilterRecord> EnumerateOurFilters() {
      IntPtr h = OpenEngine();
      try {
        return EnumerateOurFiltersInternal(h);
      } finally {
        FwpmEngineClose0(h);
      }
    }

    private static string DecodeBlobText(IntPtr data, uint size) {
      if (data == IntPtr.Zero || size == 0 || size > 65536) return "";
      byte[] bytes = new byte[(int)size];
      Marshal.Copy(data, bytes, 0, (int)size);
      string text;
      if (size >= 2 && bytes[1] == 0) {
        text = System.Text.Encoding.Unicode.GetString(bytes);
      } else {
        text = System.Text.Encoding.UTF8.GetString(bytes);
      }
      return text.Trim('\0');
    }

    private static WfpFilterRecord ToRecord(FWPM_FILTER0 f, Guid pk) {
      var rec = new WfpFilterRecord {
        FilterId = f.filterId,
        FilterKey = f.filterKey.ToString("D"),
        Name = f.displayData.name ?? "",
        LayerKey = f.layerKey.ToString("D"),
        SubLayerKey = f.subLayerKey.ToString("D"),
        ProviderKey = pk.ToString("D"),
        Flags = f.flags,
        ActionType = f.action.type,
        WeightType = f.weight.type,
        WeightUint8 = f.weight.uint8,
        HasClearActionRight = (f.flags & 0x00000008) != 0,
        HasPersistentFlag = (f.flags & 0x00000001) != 0,
        AppId = "",
        AppIdValueType = 0,
        RemoteAddress = 0,
        HasRemoteAddress = false,
        RemoteAddressValueType = 0,
        RemotePort = 0,
        HasRemotePort = false,
        RemotePortValueType = 0,
        RemoteProtocol = 0,
        HasRemoteProtocol = false,
        RemoteProtocolValueType = 0,
        ConditionSummary = ""
      };
      var parts = new List<string>();
      if (f.filterCondition != IntPtr.Zero && f.numFilterConditions > 0 && f.numFilterConditions <= 64) {
        int condSize = Marshal.SizeOf(typeof(FWPM_FILTER_CONDITION0));
        for (int i = 0; i < (int)f.numFilterConditions; i++) {
          IntPtr cp = IntPtr.Add(f.filterCondition, i * condSize);
          FWPM_FILTER_CONDITION0 c = (FWPM_FILTER_CONDITION0)Marshal.PtrToStructure(cp, typeof(FWPM_FILTER_CONDITION0));
          string part = c.fieldKey.ToString("D") + ":type=" + c.conditionValue.type + ":match=" + c.matchType;
          if (c.fieldKey == CondAppId) {
            rec.AppIdValueType = c.conditionValue.type;
            if (c.conditionValue.type == FWP_DATA_BYTE_BLOB && c.conditionValue.ptr != IntPtr.Zero) {
              FWP_BYTE_BLOB blob = (FWP_BYTE_BLOB)Marshal.PtrToStructure(c.conditionValue.ptr, typeof(FWP_BYTE_BLOB));
              rec.AppId = DecodeBlobText(blob.data, blob.size);
            }
            part += ":appId=" + rec.AppId;
          } else if (c.fieldKey == CondIpRemoteAddr) {
            rec.RemoteAddressValueType = c.conditionValue.type;
            rec.RemoteAddress = c.conditionValue.uint32;
            rec.HasRemoteAddress = true;
            part += ":remoteAddr=0x" + c.conditionValue.uint32.ToString("X8");
          } else if (c.fieldKey == CondIpRemotePort) {
            rec.RemotePortValueType = c.conditionValue.type;
            rec.RemotePort = c.conditionValue.uint16;
            rec.HasRemotePort = true;
            part += ":remotePort=" + c.conditionValue.uint16;
          } else if (c.fieldKey == CondIpProtocol) {
            rec.RemoteProtocolValueType = c.conditionValue.type;
            rec.RemoteProtocol = c.conditionValue.uint8;
            rec.HasRemoteProtocol = true;
            part += ":protocol=" + c.conditionValue.uint8;
          } else {
            part += ":uint32=0x" + c.conditionValue.uint32.ToString("X8");
          }
          parts.Add(part);
        }
      }
      rec.ConditionSummary = string.Join(";", parts.ToArray());
      return rec;
    }

    private static List<WfpFilterRecord> EnumerateOurFiltersInternal(IntPtr h) {
      var list = new List<WfpFilterRecord>();
      IntPtr eh;
      uint rc = FwpmFilterCreateEnumHandle0(h, IntPtr.Zero, out eh);
      if (rc != 0) throw new InvalidOperationException("FwpmFilterCreateEnumHandle0 failed: 0x" + rc.ToString("X8"));
      try {
        while (true) {
          IntPtr entries;
          uint count;
          rc = FwpmFilterEnum0(h, eh, 128, out entries, out count);
          if (rc != 0) throw new InvalidOperationException("FwpmFilterEnum0 failed: 0x" + rc.ToString("X8"));
          if (count == 0) {
            if (entries != IntPtr.Zero) FwpmFreeMemory0(ref entries);
            break;
          }
          try {
            for (int i = 0; i < (int)count; i++) {
              IntPtr fp = Marshal.ReadIntPtr(entries, i * IntPtr.Size);
              FWPM_FILTER0 f = (FWPM_FILTER0)Marshal.PtrToStructure(fp, typeof(FWPM_FILTER0));
              Guid pk = f.providerKey != IntPtr.Zero ? (Guid)Marshal.PtrToStructure(f.providerKey, typeof(Guid)) : Guid.Empty;
              if (f.subLayerKey == SubLayerGuid || pk == ProviderGuid) {
                list.Add(ToRecord(f, pk));
              }
            }
          } finally {
            FwpmFreeMemory0(ref entries);
          }
        }
      } finally {
        FwpmFilterDestroyEnumHandle0(h, eh);
      }
      return list;
    }

    public static ushort GetOurSubLayerWeight() {
      IntPtr h = OpenEngine();
      try {
        Guid key = SubLayerGuid;
        IntPtr ptr;
        uint rc = FwpmSubLayerGetByKey0(h, ref key, out ptr);
        if (rc != 0) throw new InvalidOperationException("FwpmSubLayerGetByKey0 failed: 0x" + rc.ToString("X8"));
        try {
          FWPM_SUBLAYER0 sl = (FWPM_SUBLAYER0)Marshal.PtrToStructure(ptr, typeof(FWPM_SUBLAYER0));
          return sl.weight;
        } finally {
          FwpmFreeMemory0(ref ptr);
        }
      } finally {
        FwpmEngineClose0(h);
      }
    }

    public static int CleanupAll() {
      IntPtr h = OpenEngine();
      int removed = 0;
      try {
        uint rc = FwpmTransactionBegin0(h, 0);
        if (rc != 0) throw new InvalidOperationException("FwpmTransactionBegin0 failed: 0x" + rc.ToString("X8"));
        try {
          var ours = EnumerateOurFiltersInternal(h);
          foreach (var f in ours) {
            uint drc = FwpmFilterDeleteById0(h, f.FilterId);
            if (drc == 0) {
              removed++;
            } else if (drc == FWP_E_FILTER_NOT_FOUND) {
              // Already gone (0x80320003); tolerated per-object-kind.
            } else {
              throw new InvalidOperationException("FwpmFilterDeleteById0(" + f.FilterId + ") failed: 0x" + drc.ToString("X8"));
            }
          }
          Guid sl = SubLayerGuid;
          uint slRc = FwpmSubLayerDeleteByKey0(h, ref sl);
          if (slRc != 0 && slRc != FWP_E_SUBLAYER_NOT_FOUND && slRc != FWP_E_NOT_FOUND) {
            throw new InvalidOperationException("FwpmSubLayerDeleteByKey0 failed: 0x" + slRc.ToString("X8"));
          }
          Guid pv = ProviderGuid;
          uint pvRc = FwpmProviderDeleteByKey0(h, ref pv);
          if (pvRc != 0 && pvRc != FWP_E_PROVIDER_NOT_FOUND && pvRc != FWP_E_NOT_FOUND) {
            throw new InvalidOperationException("FwpmProviderDeleteByKey0 failed: 0x" + pvRc.ToString("X8"));
          }
          rc = FwpmTransactionCommit0(h);
          if (rc != 0) throw new InvalidOperationException("FwpmTransactionCommit0 failed: 0x" + rc.ToString("X8"));
        } catch {
          FwpmTransactionAbort0(h);
          throw;
        }
        var remaining = EnumerateOurFiltersInternal(h);
        if (remaining.Count != 0) {
          throw new InvalidOperationException("WFP cleanup incomplete: " + remaining.Count + " filter(s) remain after commit");
        }
      } finally {
        FwpmEngineClose0(h);
      }
      return removed;
    }

    public static ulong[] InstallBoundary(string javaExePath, string nodeExePath, int serverPort, int rconPort, int probeAllowPort) {
      CleanupAll();
      IntPtr h = OpenEngine();
      IntPtr javaAppId = IntPtr.Zero;
      IntPtr nodeAppId = IntPtr.Zero;
      IntPtr provKeyPtr = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(Guid)));
      var probeFilterIds = new List<ulong>();
      try {
        Marshal.StructureToPtr(ProviderGuid, provKeyPtr, false);
        uint rc = FwpmGetAppIdFromFileName0(javaExePath, out javaAppId);
        if (rc != 0) throw new InvalidOperationException("FwpmGetAppIdFromFileName0(java) failed: 0x" + rc.ToString("X8"));
        rc = FwpmGetAppIdFromFileName0(nodeExePath, out nodeAppId);
        if (rc != 0) throw new InvalidOperationException("FwpmGetAppIdFromFileName0(node) failed: 0x" + rc.ToString("X8"));

        rc = FwpmTransactionBegin0(h, 0);
        if (rc != 0) throw new InvalidOperationException("FwpmTransactionBegin0 failed: 0x" + rc.ToString("X8"));
        try {
          FWPM_PROVIDER0 prov = new FWPM_PROVIDER0();
          prov.providerKey = ProviderGuid;
          prov.displayData = new FWPM_DISPLAY_DATA0 { name = "FuguB243aSandboxProvider", description = "B-243a non-persistent WFP provider" };
          prov.flags = 0; // NOT persistent
          rc = FwpmProviderAdd0(h, ref prov, IntPtr.Zero);
          if (rc != 0 && rc != FWP_E_ALREADY_EXISTS) throw new InvalidOperationException("FwpmProviderAdd0 failed: 0x" + rc.ToString("X8"));

          FWPM_SUBLAYER0 sl = new FWPM_SUBLAYER0();
          sl.subLayerKey = SubLayerGuid;
          sl.displayData = new FWPM_DISPLAY_DATA0 { name = "FuguB243aSandboxSubLayer", description = "B-243a non-persistent WFP sublayer" };
          sl.flags = 0; // NOT persistent
          sl.providerKey = provKeyPtr;
          sl.weight = 0xFFFF;
          rc = FwpmSubLayerAdd0(h, ref sl, IntPtr.Zero);
          if (rc != 0 && rc != FWP_E_ALREADY_EXISTS) throw new InvalidOperationException("FwpmSubLayerAdd0 failed: 0x" + rc.ToString("X8"));

          // Default-deny HARD BLOCK (weight FWP_UINT8 = 1, CLEAR_ACTION_RIGHT) on V4 & V6 for both binaries
          AddAppBlockFilter(h, provKeyPtr, LayerConnectV4, javaAppId, "FuguB243a-Block-Java-V4");
          AddAppBlockFilter(h, provKeyPtr, LayerConnectV6, javaAppId, "FuguB243a-Block-Java-V6");
          AddAppBlockFilter(h, provKeyPtr, LayerConnectV4, nodeAppId, "FuguB243a-Block-Node-V4");
          AddAppBlockFilter(h, provKeyPtr, LayerConnectV6, nodeAppId, "FuguB243a-Block-Node-V6");

          // Explicit minimal allowlist (weight FWP_UINT8 = 10, soft PERMIT): node -> 127.0.0.1:{1127,25579}/TCP ONLY
          // isolated-java.exe has ZERO outbound permits during normal operation.
          AddLoopbackTcpPermit(h, provKeyPtr, nodeAppId, (ushort)serverPort, "FuguB243a-Permit-Node-MC");
          AddLoopbackTcpPermit(h, provKeyPtr, nodeAppId, (ushort)rconPort, "FuguB243a-Permit-Node-RCON");

          if (probeAllowPort > 0) {
            probeFilterIds.Add(AddLoopbackTcpPermit(h, provKeyPtr, javaAppId, (ushort)probeAllowPort, "FuguB243a-TempPermit-Java-Probe"));
            probeFilterIds.Add(AddLoopbackTcpPermit(h, provKeyPtr, nodeAppId, (ushort)probeAllowPort, "FuguB243a-TempPermit-Node-Probe"));
          }

          rc = FwpmTransactionCommit0(h);
          if (rc != 0) throw new InvalidOperationException("FwpmTransactionCommit0 failed: 0x" + rc.ToString("X8"));
        } catch {
          FwpmTransactionAbort0(h);
          throw;
        }
      } finally {
        if (provKeyPtr != IntPtr.Zero) Marshal.FreeHGlobal(provKeyPtr);
        if (javaAppId != IntPtr.Zero) FwpmFreeMemory0(ref javaAppId);
        if (nodeAppId != IntPtr.Zero) FwpmFreeMemory0(ref nodeAppId);
        FwpmEngineClose0(h);
      }
      return probeFilterIds.ToArray();
    }

    public static void DeleteFilterIds(ulong[] ids) {
      if (ids == null || ids.Length == 0) return;
      IntPtr h = OpenEngine();
      try {
        uint rc = FwpmTransactionBegin0(h, 0);
        if (rc != 0) throw new InvalidOperationException("FwpmTransactionBegin0 failed: 0x" + rc.ToString("X8"));
        try {
          foreach (ulong id in ids) {
            uint drc = FwpmFilterDeleteById0(h, id);
            if (drc != 0 && drc != FWP_E_FILTER_NOT_FOUND) {
              throw new InvalidOperationException("FwpmFilterDeleteById0(" + id + ") failed: 0x" + drc.ToString("X8"));
            }
          }
          rc = FwpmTransactionCommit0(h);
          if (rc != 0) throw new InvalidOperationException("FwpmTransactionCommit0 failed: 0x" + rc.ToString("X8"));
        } catch {
          FwpmTransactionAbort0(h);
          throw;
        }
      } finally {
        FwpmEngineClose0(h);
      }
    }

    private static ulong AddAppBlockFilter(IntPtr h, IntPtr provKeyPtr, Guid layer, IntPtr appIdBlob, string name) {
      FWPM_FILTER_CONDITION0 cond = new FWPM_FILTER_CONDITION0 {
        fieldKey = CondAppId,
        matchType = FWP_MATCH_EQUAL,
        conditionValue = new FWP_VALUE0 { type = FWP_DATA_BYTE_BLOB, ptr = appIdBlob }
      };
      int condSize = Marshal.SizeOf(typeof(FWPM_FILTER_CONDITION0));
      IntPtr condPtr = Marshal.AllocHGlobal(condSize);
      try {
        Marshal.StructureToPtr(cond, condPtr, false);
        FWPM_FILTER0 f = new FWPM_FILTER0();
        f.filterKey = Guid.NewGuid();
        f.displayData = new FWPM_DISPLAY_DATA0 { name = name, description = "B-243a default-deny hard block" };
        f.flags = FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT; // hard block, non-persistent
        f.providerKey = provKeyPtr;
        f.layerKey = layer;
        f.subLayerKey = SubLayerGuid;
        f.weight = new FWP_VALUE0 { type = FWP_DATA_UINT8, uint8 = 1 };
        f.numFilterConditions = 1;
        f.filterCondition = condPtr;
        f.action = new FWPM_ACTION0 { type = FWP_ACTION_BLOCK };
        ulong id;
        uint rc = FwpmFilterAdd0(h, ref f, IntPtr.Zero, out id);
        if (rc != 0) throw new InvalidOperationException("FwpmFilterAdd0(" + name + ") failed: 0x" + rc.ToString("X8"));
        return id;
      } finally {
        Marshal.FreeHGlobal(condPtr);
      }
    }

    private static ulong AddLoopbackTcpPermit(IntPtr h, IntPtr provKeyPtr, IntPtr appIdBlob, ushort port, string name) {
      var conds = new FWPM_FILTER_CONDITION0[4];
      conds[0] = new FWPM_FILTER_CONDITION0 { fieldKey = CondAppId, matchType = FWP_MATCH_EQUAL, conditionValue = new FWP_VALUE0 { type = FWP_DATA_BYTE_BLOB, ptr = appIdBlob } };
      // SDK 10.0.26100 fwpmu.h FWPM_CONDITION_IP_REMOTE_ADDRESS (B235AE9A-...) takes
      // FWP_UINT32 (fwptypes.h = 3) for the IPv4 address in host byte order:
      // 127.0.0.1 = 0x7F000001. Kept as the literal uint32 condition value.
      conds[1] = new FWPM_FILTER_CONDITION0 { fieldKey = CondIpRemoteAddr, matchType = FWP_MATCH_EQUAL, conditionValue = new FWP_VALUE0 { type = FWP_DATA_UINT32, uint32 = 0x7F000001u } };
      conds[2] = new FWPM_FILTER_CONDITION0 { fieldKey = CondIpRemotePort, matchType = FWP_MATCH_EQUAL, conditionValue = new FWP_VALUE0 { type = FWP_DATA_UINT16, uint16 = port } };
      conds[3] = new FWPM_FILTER_CONDITION0 { fieldKey = CondIpProtocol, matchType = FWP_MATCH_EQUAL, conditionValue = new FWP_VALUE0 { type = FWP_DATA_UINT8, uint8 = 6 } }; // TCP
      int sz = Marshal.SizeOf(typeof(FWPM_FILTER_CONDITION0));
      IntPtr ptr = Marshal.AllocHGlobal(sz * conds.Length);
      try {
        for (int i = 0; i < conds.Length; i++) {
          Marshal.StructureToPtr(conds[i], IntPtr.Add(ptr, i * sz), false);
        }
        FWPM_FILTER0 f = new FWPM_FILTER0();
        f.filterKey = Guid.NewGuid();
        f.displayData = new FWPM_DISPLAY_DATA0 { name = name, description = "B-243a explicit loopback TCP permit" };
        f.flags = 0; // soft permit, non-persistent
        f.providerKey = provKeyPtr;
        f.layerKey = LayerConnectV4;
        f.subLayerKey = SubLayerGuid;
        f.weight = new FWP_VALUE0 { type = FWP_DATA_UINT8, uint8 = 10 };
        f.numFilterConditions = (uint)conds.Length;
        f.filterCondition = ptr;
        f.action = new FWPM_ACTION0 { type = FWP_ACTION_PERMIT };
        ulong id;
        uint rc = FwpmFilterAdd0(h, ref f, IntPtr.Zero, out id);
        if (rc != 0) throw new InvalidOperationException("FwpmFilterAdd0(" + name + ") failed: 0x" + rc.ToString("X8"));
        return id;
      } finally {
        Marshal.FreeHGlobal(ptr);
      }
    }
  }
}
'@
  }

  if (-not ("Fugu.B243a.LogKillWatcher" -as [type])) {
    Add-Type -Language CSharp -TypeDefinition @'
using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

namespace Fugu.B243a {
  public sealed class LogKillResult {
    public bool Matched { get; set; }
    public string MatchedLine { get; set; }
    public double DetectToKillMs { get; set; }
    public bool KilledTarget { get; set; }
    public string Reason { get; set; }
  }

  public static class LogKillWatcher {
    [DllImport("winmm.dll")]
    private static extern uint timeBeginPeriod(uint uMilliseconds);

    [DllImport("winmm.dll")]
    private static extern uint timeEndPeriod(uint uMilliseconds);

    public static LogKillResult WatchAndKillOnMatch(string logPath, long startOffset, string[] needles, int targetPid, long expectedStartTimeUtcMs, int timeoutMs) {
      var res = new LogKillResult { Matched = false, MatchedLine = "", DetectToKillMs = -1.0, KilledTarget = false, Reason = "timeout" };
      bool timerBoosted = false;
      FileSystemWatcher fsw = null;
      AutoResetEvent wake = new AutoResetEvent(false);
      ThreadPriority prevPriority = Thread.CurrentThread.Priority;
      try {
        try { Thread.CurrentThread.Priority = ThreadPriority.Highest; } catch { }
        if (timeBeginPeriod(1) == 0) timerBoosted = true;
        string dir = Path.GetDirectoryName(logPath);
        string file = Path.GetFileName(logPath);
        if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir)) {
          fsw = new FileSystemWatcher(dir, file);
          fsw.NotifyFilter = NotifyFilters.LastWrite | NotifyFilters.Size | NotifyFilters.FileName;
          fsw.Changed += (s, e) => { try { wake.Set(); } catch { } };
          fsw.Created += (s, e) => { try { wake.Set(); } catch { } };
          fsw.EnableRaisingEvents = true;
        }
        long offset = startOffset;
        string carry = "";
        Stopwatch totalSw = Stopwatch.StartNew();
        while (totalSw.ElapsedMilliseconds < timeoutMs) {
          if (File.Exists(logPath)) {
            try {
              using (var fs = new FileStream(logPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete)) {
                if (fs.Length < offset) { offset = 0; carry = ""; }
                if (fs.Length > offset) {
                  fs.Seek(offset, SeekOrigin.Begin);
                  byte[] buf = new byte[(int)Math.Min(65536L, fs.Length - offset)];
                  int n = fs.Read(buf, 0, buf.Length);
                  if (n > 0) {
                    offset += n;
                    string chunk = carry + Encoding.UTF8.GetString(buf, 0, n);
                    string[] lines = chunk.Split('\n');
                    carry = lines[lines.Length - 1];
                    for (int i = 0; i < lines.Length - 1; i++) {
                      string line = lines[i].TrimEnd('\r');
                      foreach (string needle in needles) {
                        if (!string.IsNullOrEmpty(needle) && line.IndexOf(needle, StringComparison.Ordinal) >= 0) {
                          long detectStamp = Stopwatch.GetTimestamp();
                          res.Matched = true;
                          res.MatchedLine = line;
                          try {
                            using (Process p = Process.GetProcessById(targetPid)) {
                              long actualStart = new DateTimeOffset(p.StartTime.ToUniversalTime()).ToUnixTimeMilliseconds();
                              if (Math.Abs(actualStart - expectedStartTimeUtcMs) <= 2000 && !p.HasExited) {
                                p.Kill();
                                res.KilledTarget = true;
                                res.Reason = "killed_on_match";
                              } else {
                                res.Reason = "pid_identity_mismatch_or_exited";
                              }
                            }
                          } catch (Exception ex) {
                            res.Reason = "kill_exception:" + ex.Message;
                          }
                          res.DetectToKillMs = (Stopwatch.GetTimestamp() - detectStamp) * 1000.0 / Stopwatch.Frequency;
                          return res;
                        }
                      }
                    }
                  }
                }
              }
            } catch (IOException) {
              // Transient share/rotation; retry on next wake tick.
            }
          }
          // Consume any FSW signal without blocking, then spin-wait ~0.5ms before
          // re-reading the tail. This avoids sleep/wake scheduler latency so a
          // sub-10ms crash window is caught as soon as the line reaches the file.
          wake.WaitOne(0);
          long spinUntil = Stopwatch.GetTimestamp() + Math.Max(1L, Stopwatch.Frequency / 2000L);
          while (Stopwatch.GetTimestamp() < spinUntil) {
            if (wake.WaitOne(0)) break;
            Thread.SpinWait(100);
          }
        }
        return res;
      } finally {
        try { Thread.CurrentThread.Priority = prevPriority; } catch { }
        if (fsw != null) { try { fsw.EnableRaisingEvents = false; fsw.Dispose(); } catch { } }
        wake.Dispose();
        if (timerBoosted) { try { timeEndPeriod(1); } catch { } }
      }
    }
  }
}
'@
  }
}

# ---------------------------------------------------------------------------
# Utility & Safety Guard Functions
# ---------------------------------------------------------------------------
function Get-Sha256Hex([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Get-Utf8Sha256Hex([string]$Text) {
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
    $hash = $sha.ComputeHash($bytes)
    return ([System.BitConverter]::ToString($hash).Replace("-", "").ToLowerInvariant())
  } finally {
    $sha.Dispose()
  }
}

function Write-Utf8NoBom([string]$Path, [string]$Text) {
  $parent = Split-Path -Parent $Path
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  $enc = New-Object System.Text.UTF8Encoding $false
  [System.IO.File]::WriteAllText($Path, $Text, $enc)
}

function Write-JsonFile([string]$Path, $Object, [int]$Depth = 10) {
  $json = (ConvertTo-Json -InputObject $Object -Depth $Depth) + "`n"
  Write-Utf8NoBom $Path $json
}

function Get-OfflinePlayerUuid([string]$Name) {
  $md5 = [System.Security.Cryptography.MD5]::Create()
  try {
    $hash = $md5.ComputeHash([System.Text.Encoding]::UTF8.GetBytes("OfflinePlayer:" + $Name))
  } finally {
    $md5.Dispose()
  }
  $hash[6] = [byte](($hash[6] -band 0x0f) -bor 0x30)
  $hash[8] = [byte](($hash[8] -band 0x3f) -bor 0x80)
  $hex = ([System.BitConverter]::ToString($hash).Replace("-", "").ToLowerInvariant())
  return ("{0}-{1}-{2}-{3}-{4}" -f $hex.Substring(0, 8), $hex.Substring(8, 4), $hex.Substring(12, 4), $hex.Substring(16, 4), $hex.Substring(20, 12))
}

function Assert-RunMjsSha256Pin([string]$RunMjsPath, [string]$ExpectedSha256) {
  if ([string]::IsNullOrWhiteSpace($ExpectedSha256)) {
    throw "REFUSAL: run.mjs SHA-256 pin must not be empty (ExpectedRunMjsSha256 is mandatory)"
  }
  if (-not (Test-Path -LiteralPath $RunMjsPath -PathType Leaf)) { throw "Missing run.mjs: $RunMjsPath" }
  $actualSha = Get-Sha256Hex $RunMjsPath
  if ($actualSha -ne $ExpectedSha256.Trim().ToLowerInvariant()) {
    throw "REFUSAL: run.mjs SHA-256 modified! expected=$ExpectedSha256 actual=$actualSha"
  }
  return $actualSha
}

function Assert-CleanNodeEnvKeySet($EnvDict) {
  $actualKeys = @($EnvDict.Keys | Sort-Object)
  $expectedKeys = @($script:CLEAN_NODE_ENV_WHITELIST | Sort-Object)
  if ($actualKeys.Count -ne $expectedKeys.Count -or (($actualKeys -join ",") -cne ($expectedKeys -join ","))) {
    throw "REFUSAL: clean Node env key set mismatch actual=[$($actualKeys -join ',')] expected=[$($expectedKeys -join ',')]"
  }
}

function Get-JsonObjectText([string]$Raw) {
  if ([string]::IsNullOrWhiteSpace($Raw)) { throw "Empty command output (no JSON object)" }
  $start = $Raw.IndexOf("{")
  $end = $Raw.LastIndexOf("}")
  if ($start -lt 0 -or $end -le $start) { throw "No JSON object in command output: $($Raw.Substring(0, [Math]::Min(300, $Raw.Length)))" }
  return $Raw.Substring($start, $end - $start + 1)
}

function ConvertTo-JsonObject([string]$Raw) {
  return (Get-JsonObjectText $Raw) | ConvertFrom-Json
}

function Get-PropValue($Obj, [string]$Name) {
  if ($null -eq $Obj) { return $null }
  $prop = $Obj.PSObject.Properties[$Name]
  if ($null -eq $prop) { return $null }
  return $prop.Value
}

function Get-PropDouble($Obj, [string]$Name) {
  $v = Get-PropValue $Obj $Name
  if ($null -eq $v) { return $null }
  if ($v -is [string]) {
    return [double]::Parse(([string]$v).Trim(), [System.Globalization.CultureInfo]::InvariantCulture)
  }
  return [System.Convert]::ToDouble($v, [System.Globalization.CultureInfo]::InvariantCulture)
}

function Get-PropLong($Obj, [string]$Name) {
  $v = Get-PropValue $Obj $Name
  if ($null -eq $v) { return $null }
  return [long]::Parse([string]$v, [System.Globalization.CultureInfo]::InvariantCulture)
}

function ConvertTo-UriEscapedPosixPath([string]$PathText) {
  if ($null -eq $PathText) { return "" }
  $posix = $PathText.Replace('\', '/')
  $segments = @()
  foreach ($segment in ($posix -split '/')) {
    if ($segment -match '^[A-Za-z]:$') {
      $segments += $segment
    } elseif ($segment -eq '') {
      $segments += ''
    } else {
      $segments += [System.Uri]::EscapeDataString($segment)
    }
  }
  return ($segments -join '/')
}

function Parse-SparkTps1mValue([string]$Raw) {
  if ([string]::IsNullOrWhiteSpace($Raw)) { return $null }
  $clean = [regex]::Replace($Raw, "[\u00a7][0-9A-FK-ORa-fk-or]", "")
  foreach ($line in ($clean -split "`r`n|`n|`r")) {
    $lm = [regex]::Match($line, "TPS\s+from\s+last\s+([^:]+):\s*(.+)$", [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
    if (-not $lm.Success) { continue }
    $labels = @($lm.Groups[1].Value -split "," | ForEach-Object { $_.Trim().ToLowerInvariant() })
    $vals = @($lm.Groups[2].Value -split "," | ForEach-Object { $_.Trim() })
    $idx = -1
    for ($i = 0; $i -lt $labels.Count; $i++) {
      if ($labels[$i] -eq "1m" -or $labels[$i] -eq "1min" -or $labels[$i] -eq "1minute") { $idx = $i; break }
    }
    if ($idx -ge 0 -and $idx -lt $vals.Count) {
      $vm = [regex]::Match($vals[$idx], "([0-9]+(?:\.[0-9]+)?)")
      if ($vm.Success) { return [double]::Parse($vm.Groups[1].Value, [System.Globalization.CultureInfo]::InvariantCulture) }
    }
  }
  $m = [regex]::Match($clean, "TPS from last 1m[^:\r\n]*:\s*([0-9]+(?:\.[0-9]+)?)", [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
  if ($m.Success) {
    return [double]::Parse($m.Groups[1].Value, [System.Globalization.CultureInfo]::InvariantCulture)
  }
  $colon = $clean.IndexOf(":")
  $tail = if ($colon -ge 0) { $clean.Substring($colon + 1) } else { $clean }
  foreach ($mm in [regex]::Matches($tail, "[0-9]+(?:\.[0-9]+)?")) {
    $v = [double]::Parse($mm.Value, [System.Globalization.CultureInfo]::InvariantCulture)
    if ($v -ge 0.0 -and $v -le 25.0) { return $v }
  }
  return $null
}

function Parse-JcmdHeapUsedBytes([string]$Raw) {
  if ([string]::IsNullOrWhiteSpace($Raw)) { return $null }
  foreach ($line in ($Raw -split "`r`n|`n|`r")) {
    if ($line -notmatch "(?i)garbage-first\s+heap") { continue }
    if ($line -match "(?i)metaspace|class\s+space") { continue }
    $m = [regex]::Match($line, "used\s*:?\s*=?\s*([0-9][0-9,]*)\s*(KB|MB|GB|K|M|G|bytes|B)?\b", [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
    if (-not $m.Success) { continue }
    $value = [long]::Parse($m.Groups[1].Value.Replace(",", ""), [System.Globalization.CultureInfo]::InvariantCulture)
    $suffix = ""
    if ($m.Groups[2].Success) { $suffix = $m.Groups[2].Value.ToUpperInvariant() }
    if ($suffix -eq "K" -or $suffix -eq "KB") { return $value * 1024L }
    if ($suffix -eq "M" -or $suffix -eq "MB") { return $value * 1048576L }
    if ($suffix -eq "G" -or $suffix -eq "GB") { return $value * 1073741824L }
    return $value
  }
  return $null
}

function Get-QolDiagMetricsGate($MetricsObj, [string]$Label) {
  $failures = @()
  $checks = [ordered]@{}
  $queueDepth = Get-PropLong $MetricsObj "queue_depth"
  $txCount = Get-PropLong $MetricsObj "tx_count"
  $txP95 = Get-PropDouble $MetricsObj "tx_p95_ms"
  $txMax = Get-PropDouble $MetricsObj "tx_max_ms"
  $mendingTxCount = Get-PropLong $MetricsObj "mending_tx_count"
  $mendingQueueDepth = Get-PropLong $MetricsObj "mending_queue_depth"
  $mendingTxP95 = Get-PropDouble $MetricsObj "mending_tx_p95_ms"
  $mendingTxMax = Get-PropDouble $MetricsObj "mending_tx_max_ms"
  $peakActive = Get-PropLong $MetricsObj "peak_active_loader_tickets"
  $peakActual = Get-PropLong $MetricsObj "peak_actual_plugin_tickets"
  $actualTickets = Get-PropLong $MetricsObj "actual_plugin_tickets"
  $dbHealthRaw = Get-PropValue $MetricsObj "db_health"
  $dbHealth = if ($null -eq $dbHealthRaw) { "" } else { [string]$dbHealthRaw }
  $checks["queue_depth"] = $queueDepth
  $checks["tx_count"] = $txCount
  $checks["tx_p95_ms"] = $txP95
  $checks["tx_max_ms"] = $txMax
  $checks["mending_tx_count"] = $mendingTxCount
  $checks["mending_queue_depth"] = $mendingQueueDepth
  $checks["mending_tx_p95_ms"] = $mendingTxP95
  $checks["mending_tx_max_ms"] = $mendingTxMax
  $checks["peak_active_loader_tickets"] = $peakActive
  $checks["peak_actual_plugin_tickets"] = $peakActual
  $checks["actual_plugin_tickets"] = $actualTickets
  $checks["db_health"] = $dbHealth
  if ($null -eq $queueDepth) { $failures += "queue_depth missing" } elseif ($queueDepth -gt 64) { $failures += "queue_depth=$queueDepth > 64" }
  if ($null -eq $txCount) { $failures += "tx_count missing" } elseif ($txCount -le 0) { $failures += "tx_count=$txCount <= 0" }
  if ($null -eq $txP95) { $failures += "tx_p95_ms missing" } elseif ($txP95 -gt 25.0) { $failures += "tx_p95_ms=$txP95 > 25" }
  if ($null -eq $txMax) { $failures += "tx_max_ms missing" } elseif ($txMax -gt 100.0) { $failures += "tx_max_ms=$txMax > 100" }
  if ($null -eq $mendingTxCount) { $failures += "mending_tx_count missing" } elseif ($mendingTxCount -le 0) { $failures += "mending_tx_count=$mendingTxCount <= 0" }
  if ($null -eq $mendingQueueDepth) { $failures += "mending_queue_depth missing" } elseif ($mendingQueueDepth -gt 64) { $failures += "mending_queue_depth=$mendingQueueDepth > 64" }
  if ($null -eq $mendingTxP95) { $failures += "mending_tx_p95_ms missing" } elseif ($mendingTxP95 -gt 25.0) { $failures += "mending_tx_p95_ms=$mendingTxP95 > 25" }
  if ($null -eq $mendingTxMax) { $failures += "mending_tx_max_ms missing" } elseif ($mendingTxMax -gt 100.0) { $failures += "mending_tx_max_ms=$mendingTxMax > 100" }
  if ($null -eq $peakActive) { $failures += "peak_active_loader_tickets missing" } elseif ($peakActive -le 0) { $failures += "peak_active_loader_tickets=$peakActive <= 0" }
  if ($null -eq $peakActual) { $failures += "peak_actual_plugin_tickets missing" } elseif ($peakActual -gt 24) { $failures += "peak_actual_plugin_tickets=$peakActual > 24" }
  if ($null -ne $actualTickets -and $actualTickets -gt 24) { $failures += "actual_plugin_tickets=$actualTickets > 24" }
  if ([string]::IsNullOrWhiteSpace($dbHealth) -or $dbHealth.Trim().ToUpperInvariant() -ne "HEALTHY") { $failures += "db_health=$dbHealth != HEALTHY" }
  $mendingHealthy = Get-PropValue $MetricsObj "mending_db_healthy"
  if ($null -ne $mendingHealthy -and -not [bool]$mendingHealthy) { $failures += "mending_db_healthy=$mendingHealthy != true" }
  return [ordered]@{ label = $Label; pass = ($failures.Count -eq 0); failures = @($failures); checks = $checks }
}

function Save-QolDiagMetricsEvidence([string]$RconPassword, [string]$Label, [string]$SavePath) {
  $raw = Invoke-SandboxRcon $RconPassword "qol diag metrics" $script:BUDGET_RCON_SINGLE_SEC
  $metricsObj = ConvertTo-JsonObject $raw
  $gate = Get-QolDiagMetricsGate $metricsObj $Label
  Write-JsonFile $SavePath ([ordered]@{
    utc = [DateTime]::UtcNow.ToString("o")
    stage = $Label
    metrics = $metricsObj
    gate = $gate
  })
  if (-not $gate.pass) {
    throw "[$Label] /qol diag metrics gate failed: $($gate.failures -join '; ') (saved: $SavePath)"
  }
  return [ordered]@{ metrics = $metricsObj; gate = $gate; raw = $raw }
}

function Measure-HeapProbe([int]$PaperPid, [string]$JcmdExe) {
  $heapOut = ""
  if (Test-Path -LiteralPath $JcmdExe -PathType Leaf) {
    & $JcmdExe $PaperPid GC.run 2>&1 | Out-Null
    & $JcmdExe $PaperPid GC.run 2>&1 | Out-Null
    $heapOut = (@(& $JcmdExe $PaperPid GC.heap_info 2>&1) -join "`n")
  }
  $heapUsed = $null
  try { $heapUsed = Parse-JcmdHeapUsedBytes $heapOut } catch { $heapUsed = $null }
  return [ordered]@{ utc = [DateTime]::UtcNow.ToString("o"); heapInfoRaw = $heapOut; heapUsedBytes = $heapUsed }
}

function Assert-PerfPairGate($Comparison, $OnBundle, $OffBundle, [string]$Label, $SoakEndBundle = $null, $SoakBaselineHeapBytes = $null) {
  $failures = @()
  $checks = [ordered]@{ label = $Label }
  $tpsOn = $OnBundle["sparkTps1m"]
  $tpsOff = $OffBundle["sparkTps1m"]
  $checks["sparkTps1m_On"] = $tpsOn
  $checks["sparkTps1m_Off"] = $tpsOff
  if ($null -eq $tpsOn) { $failures += "spark TPS (On) unparsable" } elseif ([double]$tpsOn -lt 19.5) { $failures += "spark TPS (On)=$tpsOn < 19.5" }
  if ($null -eq $tpsOff) { $failures += "spark TPS (Off) unparsable" } elseif ([double]$tpsOff -lt 19.5) { $failures += "spark TPS (Off)=$tpsOff < 19.5" }
  $perfOn = $OnBundle["diagPerfAfter"]
  $perfOff = $OffBundle["diagPerfAfter"]
  $avgOn = Get-PropDouble $perfOn "avg_mspt"
  $avgOff = Get-PropDouble $perfOff "avg_mspt"
  $p95On = Get-PropDouble $perfOn "p95_mspt"
  $p95Off = Get-PropDouble $perfOff "p95_mspt"
  $avgDelta = if ($null -ne $avgOn -and $null -ne $avgOff) { [double]$avgOn - [double]$avgOff } else { $null }
  $p95Delta = if ($null -ne $p95On -and $null -ne $p95Off) { [double]$p95On - [double]$p95Off } else { $null }
  $checks["avg_mspt_On"] = $avgOn
  $checks["avg_mspt_Off"] = $avgOff
  $checks["avg_mspt_delta"] = $avgDelta
  $checks["p95_mspt_On"] = $p95On
  $checks["p95_mspt_Off"] = $p95Off
  $checks["p95_mspt_delta"] = $p95Delta
  if ($null -eq $avgDelta) { $failures += "avg_mspt missing on On or Off diag perf" } elseif ($avgDelta -gt 1.5) { $failures += "avg tick delta=$avgDelta ms > 1.5" }
  if ($null -eq $p95Delta) { $failures += "p95_mspt missing on On or Off diag perf" } elseif ($p95Delta -gt 4.0) { $failures += "p95 tick delta=$p95Delta ms > 4.0" }
  $heapOn = $OnBundle["heapUsedBytes"]
  $heapOff = $OffBundle["heapUsedBytes"]
  $heapDelta = if ($null -ne $heapOn -and $null -ne $heapOff) { [long]$heapOn - [long]$heapOff } else { $null }
  $checks["heapUsedBytes_On"] = $heapOn
  $checks["heapUsedBytes_Off"] = $heapOff
  $checks["heapDeltaBytes_OnMinusOff"] = $heapDelta
  if ($null -eq $heapDelta) { $failures += "heap used bytes unparsable on On or Off bundle" } elseif ([Math]::Abs($heapDelta) -gt 64L * 1024L * 1024L) { $failures += "heap delta=$heapDelta bytes > 64MiB" }
  if ($null -ne $SoakEndBundle) {
    $heapSoak = $SoakEndBundle["heapUsedBytes"]
    $soakBaseline = if ($null -ne $SoakBaselineHeapBytes) { [long]$SoakBaselineHeapBytes } else { $heapOn }
    $soakDelta = if ($null -ne $heapSoak -and $null -ne $soakBaseline) { [long]$heapSoak - [long]$soakBaseline } else { $null }
    $checks["heapUsedBytes_SoakStart"] = $soakBaseline
    $checks["heapUsedBytes_SoakEnd"] = $heapSoak
    $checks["soakLeakBytes_10m"] = $soakDelta
    # Threshold updated 2026-12-19 with explicit user approval: 1MiB -> 4MiB/10m.
    # Reason: Paper 26.2's built-in 15m tick history windows (TickTime) and bundled spark
    # rolling-average windows fill during the first 15 minutes (measured +2.43MiB baseline
    # growth; all Fugu plugin class growth <1KiB).
    if ($null -eq $soakDelta) { $failures += "soak heap used bytes unparsable" } elseif ($soakDelta -gt 4L * 1024L * 1024L) { $failures += "soak leak=$soakDelta bytes > 4MiB/10m" }
  }
  $gate = [ordered]@{ label = $Label; pass = ($failures.Count -eq 0); failures = @($failures); checks = $checks }
  try {
    $Comparison["gate_$Label"] = $gate
  } catch { }
  if ($failures.Count -gt 0) {
    try { Write-JsonFile (Join-Path $EvidenceDir "perf-baseline-comparison.json") $Comparison } catch { }
    throw "PERF GATE HOLD ($Label): $($failures -join '; ')"
  }
  return $gate
}

function Invoke-SqliteReadOnlyTableDump([string]$DbPath, [string]$ServerDir, [string]$RunDir, [string]$Tag, [string]$TableSpecs, [string]$IsoJavaExe) {
  if (-not (Test-Path -LiteralPath $DbPath -PathType Leaf)) { throw "SQLite DB missing for read-only probe: $DbPath" }
  $jarCandidates = @(Get-ChildItem -LiteralPath $ServerDir -Recurse -File -Filter "sqlite-jdbc*.jar" -ErrorAction SilentlyContinue | Sort-Object FullName)
  if ($jarCandidates.Count -eq 0) {
    $jarCandidates = @(Get-ChildItem -LiteralPath (Join-Path $script:RepoRoot "distribution\artifacts") -File -Filter "sqlite-jdbc*.jar" -ErrorAction SilentlyContinue | Sort-Object FullName)
  }
  if ($jarCandidates.Count -eq 0) {
    $coreJar = Join-Path $ServerDir "plugins\FuguCore.jar"
    if (Test-Path -LiteralPath $coreJar -PathType Leaf) { $jarCandidates = @([pscustomobject]@{ FullName = $coreJar }) }
  }
  if ($jarCandidates.Count -eq 0) { throw "HOLD: sqlite-jdbc jar not found under server dir (read-only probe unavailable)" }
  $sqliteJar = [string]$jarCandidates[0].FullName
  $probeDir = Join-Path $RunDir ("sqlite-probe-" + $Tag)
  New-Item -ItemType Directory -Force -Path $probeDir | Out-Null
  New-Item -ItemType Directory -Force -Path (Join-Path $RunDir "tmp") | Out-Null
  $javaPath = Join-Path $probeDir "SqliteRoDump.java"
  $javaSource = @'
import java.sql.*;
import java.util.regex.*;
public class SqliteRoDump {
  private static String clean(String s) {
    if (s == null) return "";
    return s.replace("|", "/").replace("\r", " ").replace("\n", " ");
  }
  private static boolean validIdent(String s) {
    return Pattern.matches("[A-Za-z_][A-Za-z0-9_]*", s);
  }
  public static void main(String[] args) throws Exception {
    if (args.length < 2) throw new IllegalArgumentException("usage: SqliteRoDump <dbPath> <tableSpecs>");
    Class.forName("org.sqlite.JDBC");
    // args[0] is a segment-escaped POSIX URI path supplied by PowerShell (space-safe).
    String url = "jdbc:sqlite:file:" + args[0] + "?mode=ro";
    try (Connection c = DriverManager.getConnection(url)) {
      c.setAutoCommit(true);
      try (Statement st = c.createStatement()) {
        st.execute("PRAGMA busy_timeout=5000");
        st.execute("PRAGMA query_only=ON");
        st.execute("BEGIN DEFERRED");
        try {
          String[] specs = args[1].split(";");
          for (String spec : specs) {
            if (spec.trim().isEmpty()) continue;
            String[] parts = spec.split("\\|", -1);
            String table = parts[0].trim();
            if (!validIdent(table)) {
              System.out.println("TABLE_ERROR " + table + " invalid identifier");
              continue;
            }
            boolean filtered = parts.length >= 3;
            String sql;
            if (filtered) {
              String col = parts[1].trim();
              if (!validIdent(col)) {
                System.out.println("TABLE_ERROR " + table + " invalid filter column");
                continue;
              }
              sql = "SELECT * FROM \"" + table + "\" WHERE \"" + col + "\" = ?";
            } else {
              sql = "SELECT * FROM \"" + table + "\"";
            }
            System.out.println("TABLE " + table);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
              if (filtered) ps.setString(1, parts[2]);
              try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                int n = md.getColumnCount();
                StringBuilder cols = new StringBuilder("COLUMNS ");
                for (int i = 1; i <= n; i++) {
                  if (i > 1) cols.append(",");
                  cols.append(md.getColumnLabel(i));
                }
                System.out.println(cols.toString());
                while (rs.next()) {
                  StringBuilder row = new StringBuilder("ROW");
                  for (int i = 1; i <= n; i++) {
                    Object v = rs.getObject(i);
                    row.append(" | ").append(md.getColumnLabel(i)).append("=")
                        .append(clean(v == null ? "<NULL>" : String.valueOf(v)));
                  }
                  System.out.println(row.toString());
                }
              }
            } catch (SQLException ex) {
              System.out.println("TABLE_ERROR " + table + " " + clean(ex.getMessage()));
            }
          }
        } finally {
          try { st.execute("ROLLBACK"); } catch (SQLException ignored) { }
        }
      }
    }
  }
}
'@
  Write-Utf8NoBom $javaPath $javaSource
  $outFile = Join-Path $probeDir "out.txt"
  $errFile = Join-Path $probeDir "err.txt"
  $envDict = New-Object "System.Collections.Generic.Dictionary[string,string]"
  $envDict["SystemRoot"] = $env:SystemRoot
  $envDict["TEMP"] = (Join-Path $RunDir "tmp")
  $envDict["TMP"] = (Join-Path $RunDir "tmp")
  $dbPosix = ConvertTo-UriEscapedPosixPath ([System.IO.Path]::GetFullPath($DbPath))
  $javaArgs = "--class-path `"$sqliteJar`" `"$javaPath`" `"$dbPosix`" `"$TableSpecs`""
  $launched = [Fugu.B243a.JobLauncher]::StartInLockedJob($IsoJavaExe, $javaArgs, $probeDir, $envDict, $outFile, $errFile)
  $exitCode = -1
  $probeProc = $null
  try {
    $probeProc = [System.Diagnostics.Process]::GetProcessById($launched.ProcessId)
    $deadline = (Get-Date).AddSeconds(60)
    while (-not $probeProc.WaitForExit(250)) {
      if ((Get-Date) -gt $deadline) {
        try { Stop-Process -Id $launched.ProcessId -Force -ErrorAction SilentlyContinue } catch { }
        throw "SQLite read-only probe timed out (tag=$Tag)"
      }
    }
    $exitCode = [int]$probeProc.ExitCode
  } finally {
    if ($null -ne $probeProc) { try { $probeProc.Dispose() } catch { } }
    [Fugu.B243a.JobLauncher]::CloseLaunchedHandles($launched)
  }
  $stdout = if (Test-Path -LiteralPath $outFile) { [System.IO.File]::ReadAllText($outFile, [System.Text.Encoding]::UTF8) } else { "" }
  $stderr = if (Test-Path -LiteralPath $errFile) { [System.IO.File]::ReadAllText($errFile, [System.Text.Encoding]::UTF8) } else { "" }
  if ($exitCode -ne 0) {
    throw "SQLite read-only probe failed tag=$Tag exit=$exitCode err=$($stderr.Substring(0, [Math]::Min(500, $stderr.Length)))"
  }
  $tables = [ordered]@{}
  $currentTable = $null
  foreach ($line in ($stdout -split "`r`n|`n")) {
    if ($line.StartsWith("TABLE_ERROR ")) {
      throw "SQLite read-only probe table error tag=$Tag : $line"
    } elseif ($line.StartsWith("TABLE ")) {
      $currentTable = $line.Substring(6).Trim()
      $tables[$currentTable] = @()
    } elseif ($line.StartsWith("ROW ") -and -not [string]::IsNullOrEmpty($currentTable)) {
      $row = [ordered]@{}
      $rowBody = $line.Substring(4).Trim()
      if ($rowBody.StartsWith("|")) { $rowBody = $rowBody.Substring(1).Trim() }
      foreach ($token in ($rowBody -split ' \| ')) {
        $eq = $token.IndexOf("=")
        if ($eq -gt 0) { $row[$token.Substring(0, $eq).Trim()] = $token.Substring($eq + 1) }
      }
      $tables[$currentTable] += $row
    }
  }
  return [ordered]@{ tables = $tables; raw = $stdout; exitCode = $exitCode; sqliteJar = $sqliteJar }
}

function New-RandomHex256 {
  $bytes = New-Object byte[] 32
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
  return ([System.BitConverter]::ToString($bytes).Replace("-", "").ToLowerInvariant())
}

function Test-IsProductionOrForbiddenPath([string]$PathText) {
  if ([string]::IsNullOrWhiteSpace($PathText)) { return $true }
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) {
    if (Test-FuguIsProductionPath $PathText) { return $true }
  }
  $full = [System.IO.Path]::GetFullPath($PathText)
  $resolvedFull = $full
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $resolvedFull = Resolve-FuguRealPath $full } catch { $resolvedFull = $full }
  }
  $forbiddenExact = @(
    "c:\users\12100f\desktop\26.2",
    (Join-Path $env:LOCALAPPDATA "fugu-verify\slot-2").ToLowerInvariant(),
    (Join-Path $env:LOCALAPPDATA "fugu-verify\slot-3").ToLowerInvariant()
  )
  foreach ($candidate in @($full, $resolvedFull)) {
    # Check UTF-8 bytes of Japanese "copy" marker without embedding non-ASCII literals
    $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($candidate)
    if ($bytes.Length -ge $needle.Length) {
      for ($i = 0; $i -le ($bytes.Length - $needle.Length); $i++) {
        $m = $true
        for ($j = 0; $j -lt $needle.Length; $j++) {
          if ($bytes[$i + $j] -ne $needle[$j]) { $m = $false; break }
        }
        if ($m) { return $true }
      }
    }
    $norm = $candidate.TrimEnd('\', '/').ToLowerInvariant()
    foreach ($f in $forbiddenExact) {
      if ($norm -eq $f -or $norm.StartsWith($f + "\")) { return $true }
    }
    foreach ($seg in ($candidate -split "[\\/]")) {
      if ($seg.StartsWith("26.2 - ")) { return $true }
      if ($seg -imatch "^slot-[1-3]$") { return $true }
    }
  }
  return $false
}

function Read-TextFileShared([string]$Path) {
  $share = [System.IO.FileShare]([System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete)
  $fs = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, $share)
  try {
    $sr = New-Object System.IO.StreamReader($fs, [System.Text.Encoding]::UTF8, $true, 4096, $true)
    try { return $sr.ReadToEnd() } finally { $sr.Dispose() }
  } finally {
    $fs.Dispose()
  }
}

function ConvertTo-FileUrl([string]$PathText) {
  $full = [System.IO.Path]::GetFullPath($PathText)
  return ([System.Uri]$full).AbsoluteUri
}

function Assert-NoReparsePointOnPath([string]$PathText) {
  $full = [System.IO.Path]::GetFullPath($PathText)
  $cur = $full
  while (-not [string]::IsNullOrEmpty($cur)) {
    if (Test-Path -LiteralPath $cur) {
      $item = Get-Item -LiteralPath $cur -Force
      if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw "REFUSAL: reparse point detected on path: $cur"
      }
    }
    $parent = Split-Path -Parent $cur
    if ([string]::IsNullOrEmpty($parent) -or $parent -eq $cur) { break }
    $cur = $parent
  }
}

function Assert-ValidImmutableSeedDir([string]$SeedDir, [string]$SandboxRootPath) {
  if ([string]::IsNullOrWhiteSpace($SeedDir)) {
    throw "REFUSAL: -PaperSeedDir is mandatory (no default value allowed)."
  }
  if (-not (Test-Path -LiteralPath $SeedDir -PathType Container)) {
    throw "REFUSAL: -PaperSeedDir does not exist: $SeedDir"
  }
  Assert-NoReparsePointOnPath $SeedDir
  if (Test-IsProductionOrForbiddenPath $SeedDir) {
    throw "REFUSAL: -PaperSeedDir points to a forbidden production/slot path: $SeedDir"
  }
  $seedNorm = [System.IO.Path]::GetFullPath($SeedDir).TrimEnd('\', '/').ToLowerInvariant()
  $sbNorm = [System.IO.Path]::GetFullPath($SandboxRootPath).TrimEnd('\', '/').ToLowerInvariant()
  if ($seedNorm -eq $sbNorm -or $seedNorm.StartsWith($sbNorm + "\") -or $sbNorm.StartsWith($seedNorm + "\")) {
    throw "REFUSAL: -PaperSeedDir overlaps mutable sandbox root: $SeedDir"
  }
  # Reject live/mutable server directories (held session.lock)
  foreach ($lockFile in @(Get-ChildItem -LiteralPath $SeedDir -Filter "session.lock" -Recurse -File -ErrorAction SilentlyContinue)) {
    $s = $null
    try {
      $s = [System.IO.File]::Open($lockFile.FullName, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
    } catch {
      throw "REFUSAL: -PaperSeedDir has active session.lock (mutable running server): $($lockFile.FullName)"
    } finally {
      if ($null -ne $s) { $s.Dispose() }
    }
  }
  # Reject reparse points anywhere inside the seed tree (all recursive levels)
  foreach ($entry in @(Get-ChildItem -LiteralPath $SeedDir -Force -Recurse -ErrorAction SilentlyContinue)) {
    if (($entry.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
      throw "REFUSAL: reparse point inside seed dir: $($entry.FullName)"
    }
  }
  $manifestPath = Join-Path $SeedDir "seed-manifest.json"
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "REFUSAL: immutable seed missing seed-manifest.json: $manifestPath"
  }
  return $manifestPath
}

function Test-SeedManifestIntegrity([string]$SeedDir, [string]$ManifestPath) {
  $manifest = (Get-Content -LiteralPath $ManifestPath -Raw -Encoding UTF8) | ConvertFrom-Json
  if ($null -eq $manifest -or $null -eq $manifest.files) {
    throw "REFUSAL: seed-manifest.json missing files array"
  }
  $seedFull = [System.IO.Path]::GetFullPath($SeedDir).TrimEnd('\', '/')
  $verified = @()
  $seenPrefixes = @{}
  $manifestPaths = @{}
  foreach ($entry in @($manifest.files)) {
    $rawRel = [string]$entry.path
    if ([string]::IsNullOrWhiteSpace($rawRel)) {
      throw "REFUSAL: empty path in seed-manifest.json"
    }
    if ([System.IO.Path]::IsPathRooted($rawRel) -or $rawRel -match "^[A-Za-z]:" -or $rawRel.StartsWith("\\") -or $rawRel.StartsWith("\") -or $rawRel.StartsWith("/")) {
      throw "REFUSAL: absolute path in seed-manifest.json: $rawRel"
    }
    $segments = @()
    foreach ($seg in ($rawRel.Replace('/', '\') -split '\\')) {
      if ($seg -eq "..") {
        throw "REFUSAL: parent traversal in seed-manifest.json path: $rawRel"
      }
      if ($seg -eq "." -or [string]::IsNullOrWhiteSpace($seg)) { continue }
      if ($seg.Contains(":") -or $seg.Contains("*") -or $seg.Contains("?")) {
        throw "REFUSAL: invalid path segment in seed-manifest.json path: $rawRel"
      }
      $segments += $seg
    }
    if ($segments.Count -eq 0) {
      throw "REFUSAL: empty normalized path in seed-manifest.json: $rawRel"
    }
    $rel = ($segments -join '/')
    $relKey = $rel.ToLowerInvariant()
    if ($manifestPaths.ContainsKey($relKey)) {
      throw "REFUSAL: duplicate path in seed-manifest.json: $rel"
    }
    $manifestPaths[$relKey] = $rel
    $expectedSha = ([string]$entry.sha256).ToLowerInvariant()
    if ($expectedSha -notmatch "^[0-9a-f]{64}$") {
      throw "REFUSAL: invalid sha256 in seed-manifest.json for $rel"
    }
    $full = [System.IO.Path]::GetFullPath((Join-Path $seedFull $rel))
    if (-not $full.StartsWith($seedFull + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
      throw "REFUSAL: seed-manifest.json path escapes seed dir: $rawRel"
    }
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) {
      throw "REFUSAL: seed file missing: $full"
    }
    $actualSha = Get-Sha256Hex $full
    if ($actualSha -ne $expectedSha) {
      throw "REFUSAL: seed SHA-256 mismatch for $rel expected=$expectedSha actual=$actualSha"
    }
    $leaf = Split-Path -Leaf $full
    if ($script:SEED_REQUIRED_PREFIXES.ContainsKey($leaf)) {
      $reqPrefix = $script:SEED_REQUIRED_PREFIXES[$leaf]
      if (-not $actualSha.StartsWith($reqPrefix)) {
        throw "REFUSAL: pinned seed artifact $leaf sha prefix mismatch: $actualSha"
      }
      $seenPrefixes[$leaf] = $actualSha
    }
    $verified += [ordered]@{ path = $rel; sha256 = $actualSha; size = (Get-Item -LiteralPath $full).Length }
  }
  foreach ($reqName in $script:SEED_REQUIRED_PREFIXES.Keys) {
    if (-not $seenPrefixes.ContainsKey($reqName)) {
      throw "REFUSAL: seed-manifest.json missing pinned artifact: $reqName"
    }
  }
  # Exact set equality: actual seed files (normalized relative paths) vs manifest set.
  $actualPaths = @{}
  foreach ($actualFile in @(Get-ChildItem -LiteralPath $seedFull -Recurse -File -Force -ErrorAction SilentlyContinue)) {
    $actualRel = $actualFile.FullName.Substring($seedFull.Length + 1).Replace('\', '/')
    if ($actualRel -ieq "seed-manifest.json") { continue }
    $actualKey = $actualRel.ToLowerInvariant()
    if ($actualPaths.ContainsKey($actualKey)) {
      throw "REFUSAL: duplicate actual seed file (case-insensitive): $actualRel"
    }
    $actualPaths[$actualKey] = $actualRel
  }
  $missingFromSeed = @($manifestPaths.Keys | Where-Object { -not $actualPaths.ContainsKey($_) })
  $extraInSeed = @($actualPaths.Keys | Where-Object { -not $manifestPaths.ContainsKey($_) })
  if ($missingFromSeed.Count -ne 0 -or $extraInSeed.Count -ne 0) {
    throw "REFUSAL: seed file set mismatch missingInSeed=[$($missingFromSeed -join ',')] extraInSeed=[$($extraInSeed -join ',')]"
  }
  return [ordered]@{
    manifestPath = $ManifestPath
    verifiedCount = $verified.Count
    pinnedArtifacts = $seenPrefixes
  }
}

function Acquire-ExclusiveFileLock([string]$LockPath) {
  $parent = Split-Path -Parent $LockPath
  if ($parent -and -not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
  }
  try {
    $fs = [System.IO.File]::Open($LockPath, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    $meta = [System.Text.Encoding]::UTF8.GetBytes("pid=$PID runId=$RunId utc=$([DateTime]::UtcNow.ToString('o'))`n")
    $fs.SetLength(0)
    $fs.Write($meta, 0, $meta.Length)
    $fs.Flush()
    return $fs
  } catch {
    throw "REFUSAL: immediate fail-fast (0s) OS exclusive lock busy: $LockPath ($($_.Exception.Message))"
  }
}

function Get-ListeningConnectionsForPorts([int[]]$Ports) {
  $result = @()
  foreach ($p in $Ports) {
    $conns = @(Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue)
    foreach ($c in $conns) {
      $result += [ordered]@{
        localAddress = [string]$c.LocalAddress
        localPort    = [int]$c.LocalPort
        owningPid    = [int]$c.OwningProcess
      }
    }
  }
  return $result
}

function Get-SandboxExecutableProcesses([string]$JavaExePath, [string]$NodeExePath) {
  $targets = @()
  if (-not [string]::IsNullOrWhiteSpace($JavaExePath)) { $targets += [System.IO.Path]::GetFullPath($JavaExePath).ToLowerInvariant() }
  if (-not [string]::IsNullOrWhiteSpace($NodeExePath)) { $targets += [System.IO.Path]::GetFullPath($NodeExePath).ToLowerInvariant() }
  $found = @()
  foreach ($proc in @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue)) {
    if ([string]::IsNullOrWhiteSpace($proc.ExecutablePath)) { continue }
    $exe = [System.IO.Path]::GetFullPath([string]$proc.ExecutablePath).ToLowerInvariant()
    if ($targets -contains $exe) {
      $found += $proc
    }
  }
  return $found
}

# ---------------------------------------------------------------------------
# server_dir_hash (exact match with EnchantDiagCommand / FuguQolPlugin)
# ---------------------------------------------------------------------------
function Compute-FuguServerDirHash([string]$ServerDir) {
  $realDir = if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    Resolve-FuguRealPath $ServerDir
  } else {
    [System.IO.Path]::GetFullPath($ServerDir)
  }
  $realDir = $realDir.TrimEnd('\', '/')
  $sb = New-Object System.Text.StringBuilder
  [void]$sb.Append($realDir.ToLowerInvariant().Replace('\', '/'))
  [void]$sb.Append("`n")
  $pluginsDir = Join-Path $realDir "plugins"
  if (Test-Path -LiteralPath $pluginsDir -PathType Container) {
    $jars = @(Get-ChildItem -LiteralPath $pluginsDir -File -Force | Where-Object { $_.Name.ToLowerInvariant().EndsWith(".jar") } |
      Sort-Object @{ Expression = { $_.Name.ToLowerInvariant() } }, @{ Expression = { $_.Name } })
    foreach ($jar in $jars) {
      [void]$sb.Append($jar.Name)
      [void]$sb.Append(':')
      [void]$sb.Append([string]$jar.Length)
      [void]$sb.Append(':')
      [void]$sb.Append((Get-Sha256Hex $jar.FullName))
      [void]$sb.Append("`n")
    }
  }
  return (Get-Utf8Sha256Hex $sb.ToString())
}

# ---------------------------------------------------------------------------
# Isolation Cleanup & Isolation Helper Modes (UAC-elevated)
# ---------------------------------------------------------------------------
function Remove-ActiveStoreFwRules {
  $existing = @(Get-NetFirewallRule -PolicyStore ActiveStore -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like ($script:FW_RULE_PREFIX + "*") })
  foreach ($r in $existing) {
    Remove-NetFirewallRule -PolicyStore ActiveStore -Name $r.Name -ErrorAction SilentlyContinue
  }
  return $existing.Count
}

function Invoke-IsolationCleanupMode {
  Initialize-B243aNativeTypes
  $wfpRemoved = [Fugu.B243a.WfpBoundary]::CleanupAll()
  $fwRemoved = Remove-ActiveStoreFwRules
  $remainingWfp = @([Fugu.B243a.WfpBoundary]::EnumerateOurFilters()).Count
  $remainingFw = @(Get-NetFirewallRule -PolicyStore ActiveStore -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like ($script:FW_RULE_PREFIX + "*") }).Count
  $report = [ordered]@{
    mode = "IsolationCleanup"
    utc = [DateTime]::UtcNow.ToString("o")
    wfpFiltersRemoved = $wfpRemoved
    activeStoreFwRemoved = $fwRemoved
    remainingWfpFilters = $remainingWfp
    remainingActiveStoreFw = $remainingFw
  }
  Write-Host ($report | ConvertTo-Json -Compress)
  if ($remainingWfp -ne 0 -or $remainingFw -ne 0) {
    throw "IsolationCleanup incomplete: remainingWfp=$remainingWfp remainingFw=$remainingFw"
  }
}

function Invoke-IsolationHelperMode {
  if ([string]::IsNullOrWhiteSpace($IsolatedJavaExe) -or [string]::IsNullOrWhiteSpace($IsolatedNodeExe)) {
    throw "REFUSAL: -IsolationHelper requires -IsolatedJavaExe and -IsolatedNodeExe"
  }
  Initialize-B243aNativeTypes
  $stopEventName = "Local\FuguB243aIsoStop-$RunId"
  $createdNew = $false
  $stopEvent = New-Object System.Threading.EventWaitHandle($false, [System.Threading.EventResetMode]::ManualReset, $stopEventName, [ref]$createdNew)
  $probeDropEvent = $null
  if (-not [string]::IsNullOrWhiteSpace($ProbeAllowDropEvent)) {
    $dummyNew = $false
    $probeDropEvent = New-Object System.Threading.EventWaitHandle($false, [System.Threading.EventResetMode]::ManualReset, $ProbeAllowDropEvent, [ref]$dummyNew)
  }

  $probeFilterIds = @()
  try {
    Remove-ActiveStoreFwRules | Out-Null
    $probeFilterIds = @([Fugu.B243a.WfpBoundary]::InstallBoundary($IsolatedJavaExe, $IsolatedNodeExe, $script:SERVER_PORT, $script:RCON_PORT, $ProbeAllowPort))

    New-NetFirewallRule -PolicyStore ActiveStore -DisplayName ($script:FW_RULE_PREFIX + "Java") -Direction Outbound -Action Block -Program $IsolatedJavaExe -Profile Any | Out-Null
    New-NetFirewallRule -PolicyStore ActiveStore -DisplayName ($script:FW_RULE_PREFIX + "Node") -Direction Outbound -Action Block -Program $IsolatedNodeExe -Profile Any | Out-Null

    # Direct readback verification (strict per-filter condition/detail asserts)
    $wfpReadback = @([Fugu.B243a.WfpBoundary]::EnumerateOurFilters())
    $layerV4 = "C38D57D1-05A7-4C33-904F-7FBCEEE60E82"
    $layerV6 = "4A72393B-319F-44BC-84C3-BA54DCB3B6B4"
    $blockFilters = @($wfpReadback | Where-Object { $_.ActionType -eq 0x00001001 })
    $permitFilters = @($wfpReadback | Where-Object { $_.ActionType -eq 0x00001002 })
    if ($blockFilters.Count -ne 4) { throw "WFP readback failed: expected exactly 4 BLOCK filters, got $($blockFilters.Count)" }
    foreach ($anyFilter in $wfpReadback) {
      if (($anyFilter.Flags -band 0x1) -ne 0 -or $anyFilter.HasPersistentFlag) {
        throw "WFP readback failed: PERSISTENT flag set on filter $($anyFilter.Name) flags=$($anyFilter.Flags)"
      }
      if ($anyFilter.SubLayerKey -ine $script:WFP_SUBLAYER_GUID) { throw "WFP readback failed: filter $($anyFilter.Name) sublayer mismatch $($anyFilter.SubLayerKey)" }
      if ($anyFilter.ProviderKey -ine $script:WFP_PROVIDER_GUID) { throw "WFP readback failed: filter $($anyFilter.Name) provider mismatch $($anyFilter.ProviderKey)" }
    }
    foreach ($bf in $blockFilters) {
      if (($bf.Flags -band 0x00000008) -eq 0) { throw "WFP readback failed: BLOCK filter $($bf.Name) missing CLEAR_ACTION_RIGHT (independent literal 0x8, flags=$($bf.Flags))" }
      if (-not $bf.HasClearActionRight) { throw "WFP readback failed: BLOCK filter $($bf.Name) HasClearActionRight false" }
      if ($bf.WeightType -ne 1 -or $bf.WeightUint8 -ne 1) { throw "WFP readback failed: BLOCK filter $($bf.Name) weight mismatch" }
      if ($bf.AppIdValueType -ne 12) { throw "WFP readback failed: BLOCK filter $($bf.Name) AppId value type=$($bf.AppIdValueType) expected FWP_BYTE_BLOB=12" }
      if ([string]::IsNullOrWhiteSpace($bf.AppId)) { throw "WFP readback failed: BLOCK filter $($bf.Name) AppId condition empty" }
      if ($bf.LayerKey -ine $layerV4 -and $bf.LayerKey -ine $layerV6) { throw "WFP readback failed: BLOCK filter $($bf.Name) layer mismatch $($bf.LayerKey)" }
    }
    foreach ($appPattern in @("*\java.exe", "*\node.exe")) {
      foreach ($layerKey in @($layerV4, $layerV6)) {
        $combo = @($blockFilters | Where-Object { $_.AppId -like $appPattern -and $_.LayerKey -ieq $layerKey })
        if ($combo.Count -ne 1) { throw "WFP readback failed: BLOCK app=$appPattern layer=$layerKey count=$($combo.Count) expected 1" }
      }
    }
    $normalPermits = @($permitFilters | Where-Object { $_.Name -notlike "*TempPermit*" })
    $tempPermits = @($permitFilters | Where-Object { $_.Name -like "*TempPermit*" })
    if ($normalPermits.Count -ne 2) { throw "WFP readback failed: expected exactly 2 normal PERMIT filters, got $($normalPermits.Count)" }
    $normalPermitPorts = @()
    foreach ($pf in $normalPermits) {
      if ($pf.WeightType -ne 1 -or $pf.WeightUint8 -ne 10) { throw "WFP readback failed: PERMIT filter $($pf.Name) weight mismatch" }
      if ($pf.AppId -notlike "*\node.exe") { throw "WFP readback failed: normal PERMIT filter $($pf.Name) is not Node-only (AppId=$($pf.AppId))" }
      if (-not $pf.HasRemoteAddress -or [uint32]$pf.RemoteAddress -ne [uint32]0x7F000001) { throw "WFP readback failed: PERMIT filter $($pf.Name) remote addr mismatch $($pf.RemoteAddress)" }
      if ($pf.RemoteAddressValueType -ne 3) { throw "WFP readback failed: PERMIT filter $($pf.Name) remote addr value type=$($pf.RemoteAddressValueType) expected FWP_UINT32=3" }
      if (-not $pf.HasRemotePort -or $pf.RemotePortValueType -ne 2) { throw "WFP readback failed: PERMIT filter $($pf.Name) remote port condition missing/type=$($pf.RemotePortValueType)" }
      if (-not $pf.HasRemoteProtocol -or $pf.RemoteProtocol -ne 6) { throw "WFP readback failed: PERMIT filter $($pf.Name) protocol != TCP(6)" }
      $normalPermitPorts += [int]$pf.RemotePort
    }
    if ((@($normalPermitPorts | Sort-Object) -join ",") -ne "1127,25579") { throw "WFP readback failed: normal PERMIT ports=[$($normalPermitPorts -join ',')] expected [1127,25579]" }
    if ($ProbeAllowPort -gt 0) {
      if ($tempPermits.Count -ne 2) { throw "WFP readback failed: expected 2 temp probe PERMIT filters, got $($tempPermits.Count)" }
      foreach ($tf in $tempPermits) {
        if ([int]$tf.RemotePort -ne $ProbeAllowPort) { throw "WFP readback failed: temp PERMIT $($tf.Name) port=$($tf.RemotePort) expected $ProbeAllowPort" }
      }
    } elseif ($tempPermits.Count -ne 0) {
      throw "WFP readback failed: temp PERMIT filters present without probe port"
    }
    $subLayerWeight = [Fugu.B243a.WfpBoundary]::GetOurSubLayerWeight()
    # Request 0xFFFF (highest priority). BFE assigns the closest available weight
    # when another live sublayer already occupies 0xFFFF, yielding 0xFFFE.
    if ([int]$subLayerWeight -ne 0xFFFF -and [int]$subLayerWeight -ne 0xFFFE) {
      throw "WFP readback failed: sublayer weight=$subLayerWeight expected 0xFFFF or BFE-assigned 0xFFFE"
    }
    $fwRules = @(Get-NetFirewallRule -PolicyStore ActiveStore -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like ($script:FW_RULE_PREFIX + "*") })
    if ($fwRules.Count -ne 2) { throw "ActiveStore FW readback failed: expected exactly 2 rules, got $($fwRules.Count)" }
    $fwDetails = @()
    foreach ($fwExpect in @(
      [ordered]@{ suffix = "Java"; program = $IsolatedJavaExe },
      [ordered]@{ suffix = "Node"; program = $IsolatedNodeExe }
    )) {
      $expectedDisplay = $script:FW_RULE_PREFIX + $fwExpect.suffix
      $matchedRules = @($fwRules | Where-Object { $_.DisplayName -eq $expectedDisplay })
      if ($matchedRules.Count -ne 1) { throw "ActiveStore FW readback failed: displayName=$expectedDisplay count=$($matchedRules.Count)" }
      $rule = $matchedRules[0]
      $appFilter = Get-NetFirewallApplicationFilter -AssociatedNetFirewallRule $rule -ErrorAction SilentlyContinue | Select-Object -First 1
      $programText = if ($null -ne $appFilter) { [string]$appFilter.Program } else { "" }
      if ([string]$rule.Direction -ine "Outbound") { throw "ActiveStore FW readback failed: $expectedDisplay direction=$($rule.Direction)" }
      if ([string]$rule.Action -ine "Block") { throw "ActiveStore FW readback failed: $expectedDisplay action=$($rule.Action)" }
      if ([string]$rule.Enabled -ine "True") { throw "ActiveStore FW readback failed: $expectedDisplay enabled=$($rule.Enabled)" }
      if ([System.IO.Path]::GetFullPath($programText) -ine [System.IO.Path]::GetFullPath($fwExpect.program)) {
        throw "ActiveStore FW readback failed: $expectedDisplay program=$programText expected=$($fwExpect.program)"
      }
      $fwDetails += [ordered]@{
        displayName = [string]$rule.DisplayName; name = [string]$rule.Name
        direction = [string]$rule.Direction; action = [string]$rule.Action
        enabled = [string]$rule.Enabled; profile = [string]$rule.Profile; program = $programText
      }
    }
    $fwProfiles = @(Get-NetFirewallProfile | ForEach-Object { [ordered]@{ name = [string]$_.Name; enabled = [bool]$_.Enabled; defaultOutbound = [string]$_.DefaultOutboundAction } })

    $proof = [ordered]@{
      utc = [DateTime]::UtcNow.ToString("o")
      runId = $RunId
      providerGuid = $script:WFP_PROVIDER_GUID
      subLayerGuid = $script:WFP_SUBLAYER_GUID
      subLayerWeightRequested = 0xFFFF
      subLayerWeight = [int]$subLayerWeight
      subLayerWeightAdjustedByBfe = ([int]$subLayerWeight -ne 0xFFFF)
      nonDynamicSession = $true
      nonPersistentObjects = $true
      wfpFilters = @($wfpReadback | ForEach-Object {
        [ordered]@{
          filterId = $_.FilterId; name = $_.Name; layerKey = $_.LayerKey;
          subLayerKey = $_.SubLayerKey; providerKey = $_.ProviderKey;
          flags = $_.Flags; actionType = $_.ActionType;
          weightType = $_.WeightType; weightUint8 = $_.WeightUint8;
          hasClearActionRight = $_.HasClearActionRight; hasPersistentFlag = $_.HasPersistentFlag;
          appId = $_.AppId; appIdValueType = $_.AppIdValueType;
          remoteAddress = $_.RemoteAddress; hasRemoteAddress = $_.HasRemoteAddress; remoteAddressValueType = $_.RemoteAddressValueType;
          remotePort = $_.RemotePort; hasRemotePort = $_.HasRemotePort; remotePortValueType = $_.RemotePortValueType;
          remoteProtocol = $_.RemoteProtocol; hasRemoteProtocol = $_.HasRemoteProtocol; remoteProtocolValueType = $_.RemoteProtocolValueType;
          conditionSummary = $_.ConditionSummary
        }
      })
      activeStoreFwRules = $fwDetails
      firewallProfiles = $fwProfiles
    }
    if ($HelperProofFile) { Write-JsonFile $HelperProofFile $proof }

    # Elevated helper continuously re-enumerates the WFP boundary and publishes a
    # fresh heartbeat file. The non-elevated parent cannot enumerate WFP (ACCESS_DENIED)
    # and validates this heartbeat during every 250ms audit tick to detect BFE restart.
    $helperHeartbeatFile = ""
    if (-not [string]::IsNullOrWhiteSpace($HelperStatusFile)) {
      $helperHeartbeatFile = Join-Path (Split-Path -Parent $HelperStatusFile) "helper-heartbeat.json"
    }
    $writeHelperHeartbeat = {
      if ([string]::IsNullOrWhiteSpace($helperHeartbeatFile)) { return }
      $hb = [ordered]@{
        utc = [DateTime]::UtcNow.ToString("o")
        runId = $RunId
        helperPid = $PID
        filterCount = -1
        hardBlockCount = -1
        permitCount = -1
        probeTempPermitsPresent = $false
        ok = $false
        error = ""
      }
      try {
        $fNow = @([Fugu.B243a.WfpBoundary]::EnumerateOurFilters())
        $hb.filterCount = $fNow.Count
        $hb.hardBlockCount = @($fNow | Where-Object { $_.ActionType -eq 0x00001001 -and $_.HasClearActionRight }).Count
        $hb.permitCount = @($fNow | Where-Object { $_.ActionType -eq 0x00001002 }).Count
        $hb.probeTempPermitsPresent = (@($fNow | Where-Object { $_.Name -like "*TempPermit*" }).Count -gt 0)
        $hb.ok = ($hb.hardBlockCount -ge 4 -and $hb.filterCount -ge 6)
        if (-not $hb.ok) { $hb.error = "WFP boundary filters missing or not hard-block (possible BFE restart)" }
      } catch {
        $hb.error = $_.Exception.Message
      }
      try {
        $hbTmp = $helperHeartbeatFile + ".tmp"
        Write-JsonFile $hbTmp $hb
        Move-Item -LiteralPath $hbTmp -Destination $helperHeartbeatFile -Force -ErrorAction Stop
      } catch { }
    }
    & $writeHelperHeartbeat
    if ($HelperReadyFile) { Write-Utf8NoBom $HelperReadyFile "READY`n" }

    # Wait loop: watch stop event, probe-allow-drop event, parent PID liveness, and heartbeat refresh
    $probeDropped = ($probeFilterIds.Count -eq 0)
    $parentCrashed = $false
    $lastHeartbeatWriteUtc = [DateTime]::UtcNow
    while ($true) {
      if ($stopEvent.WaitOne(200)) { break }
      if ((([DateTime]::UtcNow - $lastHeartbeatWriteUtc).TotalMilliseconds -ge 400)) {
        & $writeHelperHeartbeat
        $lastHeartbeatWriteUtc = [DateTime]::UtcNow
      }
      if (-not $probeDropped -and $null -ne $probeDropEvent -and $probeDropEvent.WaitOne(0)) {
        [Fugu.B243a.WfpBoundary]::DeleteFilterIds([uint64[]]$probeFilterIds)
        $probeDropped = $true
        if ($ProbeAllowDroppedFile) { Write-Utf8NoBom $ProbeAllowDroppedFile "DROPPED`n" }
        & $writeHelperHeartbeat
        $lastHeartbeatWriteUtc = [DateTime]::UtcNow
      }
      if ($ParentPid -gt 0) {
        $p = Get-Process -Id $ParentPid -ErrorAction SilentlyContinue
        if ($null -eq $p) {
          $parentCrashed = $true
          break
        }
      }
    }

    # Strict reverse-order teardown verification
    if ($parentCrashed) {
      foreach ($orphan in @(Get-SandboxExecutableProcesses $IsolatedJavaExe $IsolatedNodeExe)) {
        try { Stop-Process -Id ([int]$orphan.ProcessId) -Force -ErrorAction SilentlyContinue } catch { }
      }
      Start-Sleep -Milliseconds 1000
    }
    $aliveAfter = @(Get-SandboxExecutableProcesses $IsolatedJavaExe $IsolatedNodeExe)
    $portsAfter = @(Get-ListeningConnectionsForPorts @($script:SERVER_PORT, $script:RCON_PORT))
    if ($aliveAfter.Count -eq 0 -and $portsAfter.Count -eq 0) {
      $wfpRemoved = [Fugu.B243a.WfpBoundary]::CleanupAll()
      $fwRemoved = Remove-ActiveStoreFwRules
      $remainingWfpAfter = @([Fugu.B243a.WfpBoundary]::EnumerateOurFilters()).Count
      $remainingFwAfter = @(Get-NetFirewallRule -PolicyStore ActiveStore -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like ($script:FW_RULE_PREFIX + "*") }).Count
      $boundaryRemovedNow = ($remainingWfpAfter -eq 0 -and $remainingFwAfter -eq 0)
      if ($HelperStatusFile) {
        $statusObj = [ordered]@{
          utc = [DateTime]::UtcNow.ToString("o")
          parentCrashed = $parentCrashed
          boundaryRemoved = $boundaryRemovedNow
          wfpRemoved = $wfpRemoved
          fwRemoved = $fwRemoved
          remainingWfpFilters = $remainingWfpAfter
          remainingActiveStoreFw = $remainingFwAfter
        }
        if (-not $boundaryRemovedNow) { $statusObj["warning"] = "BOUNDARY_REMOVAL_INCOMPLETE" }
        Write-JsonFile $HelperStatusFile $statusObj
      }
      if (-not $boundaryRemovedNow) {
        throw "IsolationHelper boundary removal incomplete: remainingWfp=$remainingWfpAfter remainingFw=$remainingFwAfter"
      }
    } else {
      # Safety invariant: keep non-dynamic WFP + ActiveStore FW CLOSED if any target process or port remains!
      if ($HelperStatusFile) {
        Write-JsonFile $HelperStatusFile ([ordered]@{
          utc = [DateTime]::UtcNow.ToString("o")
          parentCrashed = $parentCrashed
          boundaryRemoved = $false
          remainingWfpFilters = @([Fugu.B243a.WfpBoundary]::EnumerateOurFilters()).Count
          remainingActiveStoreFw = @(Get-NetFirewallRule -PolicyStore ActiveStore -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like ($script:FW_RULE_PREFIX + "*") }).Count
          warning = "KEPT_BOUNDARY_CLOSED_TARGETS_STILL_ACTIVE"
          alivePids = @($aliveAfter | ForEach-Object { [int]$_.ProcessId })
          listeningPorts = $portsAfter
        })
      }
    }
  } finally {
    if ($null -ne $probeDropEvent) { $probeDropEvent.Dispose() }
    if ($null -ne $stopEvent) { $stopEvent.Dispose() }
  }
}

# Dispatch helper / cleanup modes immediately
if ($IsolationCleanup) {
  Invoke-IsolationCleanupMode
  exit 0
}
if ($IsolationHelper) {
  try {
    Invoke-IsolationHelperMode
    exit 0
  } catch {
    $helperErrMsg = $_.Exception.Message
    $helperErrStack = $_.ScriptStackTrace
    $readyExists = (-not [string]::IsNullOrWhiteSpace($HelperReadyFile)) -and (Test-Path -LiteralPath $HelperReadyFile -PathType Leaf)
    $cleanupRemainingWfp = -1
    $cleanupRemainingFw = -1
    if (-not $readyExists) {
      try { [void][Fugu.B243a.WfpBoundary]::CleanupAll() } catch { }
      try { Remove-ActiveStoreFwRules | Out-Null } catch { }
      try { $cleanupRemainingWfp = @([Fugu.B243a.WfpBoundary]::EnumerateOurFilters()).Count } catch { }
      try { $cleanupRemainingFw = @(Get-NetFirewallRule -PolicyStore ActiveStore -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like ($script:FW_RULE_PREFIX + "*") }).Count } catch { }
    }
    if ($HelperStatusFile) {
      try {
        Write-JsonFile $HelperStatusFile ([ordered]@{
          utc = [DateTime]::UtcNow.ToString("o")
          helperCrashed = $true
          boundaryRemoved = ($readyExists -eq $false -and $cleanupRemainingWfp -eq 0 -and $cleanupRemainingFw -eq 0)
          remainingWfpFilters = $cleanupRemainingWfp
          remainingActiveStoreFw = $cleanupRemainingFw
          helperError = $helperErrMsg
          helperErrorStack = $helperErrStack
        })
      } catch { }
    }
    try { [Console]::Error.WriteLine("IsolationHelper ERROR: " + $helperErrMsg) } catch { }
    exit 1
  }
}

# ---------------------------------------------------------------------------
# RCON Client (127.0.0.1:25579, 8s single-call timeout)
# ---------------------------------------------------------------------------
function Invoke-SandboxRcon([string]$Password, [string]$Command, [int]$TimeoutSec = 8) {
  $client = New-Object System.Net.Sockets.TcpClient
  try {
    $ar = $client.BeginConnect("127.0.0.1", $script:RCON_PORT, $null, $null)
    if (-not $ar.AsyncWaitHandle.WaitOne($TimeoutSec * 1000, $false)) {
      throw "RCON connect timeout (${TimeoutSec}s)"
    }
    $client.EndConnect($ar)
    $client.ReceiveTimeout = $TimeoutSec * 1000
    $client.SendTimeout = $TimeoutSec * 1000
    $stream = $client.GetStream()
    $writePkt = {
      param([int]$id, [int]$type, [string]$body)
      $payload = [System.Text.Encoding]::UTF8.GetBytes($body)
      $size = 4 + 4 + $payload.Length + 2
      $ms = New-Object System.IO.MemoryStream
      $bw = New-Object System.IO.BinaryWriter($ms)
      try {
        $bw.Write([int]$size); $bw.Write([int]$id); $bw.Write([int]$type)
        $bw.Write($payload); $bw.Write([byte]0); $bw.Write([byte]0)
        $bw.Flush(); $buf = $ms.ToArray()
      } finally { $bw.Dispose(); $ms.Dispose() }
      $stream.Write($buf, 0, $buf.Length)
    }
    $readExact = {
      param([int]$count)
      $buf = New-Object byte[] $count; $got = 0
      while ($got -lt $count) {
        $n = $stream.Read($buf, $got, $count - $got)
        if ($n -le 0) { throw "RCON stream closed" }
        $got += $n
      }
      return $buf
    }
    $readPkt = {
      $hdr = & $readExact 4
      $sz = [System.BitConverter]::ToInt32($hdr, 0)
      if ($sz -lt 10 -or $sz -gt 1048576) { throw "RCON invalid packet size $sz" }
      $raw = & $readExact $sz
      $id = [System.BitConverter]::ToInt32($raw, 0)
      $type = [System.BitConverter]::ToInt32($raw, 4)
      $plen = [Math]::Max(0, $sz - 10)
      $txt = [System.Text.Encoding]::UTF8.GetString($raw, 8, $plen)
      return [pscustomobject]@{ Id = $id; Type = $type; Body = $txt }
    }
    & $writePkt 1 3 $Password
    $authResp = & $readPkt
    if ($authResp.Id -eq -1) { throw "RCON authentication failed" }
    & $writePkt 2 2 $Command
    $cmdResp = & $readPkt
    return $cmdResp.Body
  } finally {
    try { $client.Close() } catch { }
  }
}

# ---------------------------------------------------------------------------
# 6 Delivery + AI + External Tool Stop YAML Patcher (section 5.2 (3))
# ---------------------------------------------------------------------------
function Set-YamlNestedKey([string]$FilePath, [string[]]$SectionPath, [string]$Key, [string]$RawValue) {
  if (-not (Test-Path -LiteralPath $FilePath -PathType Leaf)) {
    $parent = Split-Path -Parent $FilePath
    if (-not (Test-Path -LiteralPath $parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
    Write-Utf8NoBom $FilePath ""
  }
  $text = [System.IO.File]::ReadAllText($FilePath, [System.Text.Encoding]::UTF8)
  $nl = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
  $lines = New-Object System.Collections.ArrayList
  if ($text.Length -gt 0) {
    foreach ($l in ($text -split "`r`n|`n|`r", -1)) { [void]$lines.Add($l) }
  }
  # Locate or create section hierarchy (supports depth 0, 1, 2)
  $startIdx = 0
  $endIdx = $lines.Count
  $indent = ""
  for ($depth = 0; $depth -lt $SectionPath.Count; $depth++) {
    $secName = $SectionPath[$depth]
    $expectedIndent = "  " * $depth
    $foundIdx = -1
    for ($i = $startIdx; $i -lt $endIdx; $i++) {
      $line = [string]$lines[$i]
      if ($line -match ("^" + [regex]::Escape($expectedIndent) + [regex]::Escape($secName) + ":\s*(#.*)?$")) {
        $foundIdx = $i
        break
      }
    }
    if ($foundIdx -lt 0) {
      $lines.Insert($endIdx, ($expectedIndent + $secName + ":"))
      $foundIdx = $endIdx
      $endIdx = $foundIdx + 1
    }
    $secEnd = $lines.Count
    for ($j = $foundIdx + 1; $j -lt $lines.Count; $j++) {
      $l2 = [string]$lines[$j]
      if ([string]::IsNullOrWhiteSpace($l2) -or $l2.TrimStart().StartsWith("#")) { continue }
      $leadSpaces = $l2.Length - $l2.TrimStart(' ').Length
      if ($leadSpaces -le $expectedIndent.Length) { $secEnd = $j; break }
    }
    $startIdx = $foundIdx + 1
    $endIdx = $secEnd
    $indent = "  " * ($depth + 1)
  }
  $keyReplaced = $false
  for ($k = $startIdx; $k -lt $endIdx; $k++) {
    $line = [string]$lines[$k]
    if ($line -match ("^" + [regex]::Escape($indent) + [regex]::Escape($Key) + ":")) {
      $lines[$k] = $indent + $Key + ": " + $RawValue
      $keyReplaced = $true
      break
    }
  }
  if (-not $keyReplaced) {
    $lines.Insert($endIdx, ($indent + $Key + ": " + $RawValue))
  }
  $out = ([string]::Join($nl, @($lines.ToArray()))).TrimEnd("`r", "`n") + $nl
  Write-Utf8NoBom $FilePath $out
}

function Apply-DeliveryAndExternalStopConfigs([string]$ServerDir) {
  $plugins = Join-Path $ServerDir "plugins"
  # Assert FuguMediaBridge absent
  if ((Test-Path -LiteralPath (Join-Path $plugins "FuguMediaBridge")) -or (Get-ChildItem -LiteralPath $plugins -Filter "FuguMediaBridge*.jar" -ErrorAction SilentlyContinue)) {
    throw "REFUSAL: FuguMediaBridge must be absent in B-243a sandbox"
  }
  # 1. FuguCore
  $coreCfg = Join-Path $plugins "FuguCore\config.yml"
  Set-YamlNestedKey $coreCfg @("unified-resource-pack") "enabled" "false"
  Set-YamlNestedKey $coreCfg @("unified-resource-pack") "send-on-enable" "false"
  # 2. FuguGacha
  $gachaCfg = Join-Path $plugins "FuguGacha\config.yml"
  Set-YamlNestedKey $gachaCfg @("ticket-resource-pack") "enabled" "false"
  Set-YamlNestedKey $gachaCfg @("ticket-resource-pack") "send-on-enable" "false"
  # 3. FuguPotions & FuguLounge
  foreach ($pName in @("FuguPotions", "FuguLounge")) {
    $cfg = Join-Path $plugins "$pName\config.yml"
    Set-YamlNestedKey $cfg @("resource-pack") "enabled" "false"
    Set-YamlNestedKey $cfg @("resource-pack") "send-on-enable" "false"
  }
  # 4. FuguCooking
  $cookCfg = Join-Path $plugins "FuguCooking\config.yml"
  Set-YamlNestedKey $cookCfg @("resource-pack") "enabled" "false"
  Set-YamlNestedKey $cookCfg @("resource-pack") "send-on-enable" "false"
  Set-YamlNestedKey $cookCfg @("ai") "enabled" "false"
  Set-YamlNestedKey $cookCfg @("ai", "visual") "enabled" "false"
  # 5. FuguRpg
  $rpgCfg = Join-Path $plugins "FuguRpg\config.yml"
  Set-YamlNestedKey $rpgCfg @("hunt") "model-pack-enabled" "false"
  # 6. FuguJukebox (exact JukeboxConfig.java:229-317 keys)
  $jbCfg = Join-Path $plugins "FuguJukebox\config.yml"
  Set-YamlNestedKey $jbCfg @("media") "mode" '"gateway"'
  Set-YamlNestedKey $jbCfg @("media") "gateway-base-url" '"http://sandbox.invalid:1"'
  Set-YamlNestedKey $jbCfg @("media") "gateway-shared-secret" '"b243a-sandbox-disabled"'
  Set-YamlNestedKey $jbCfg @("media") "gateway-local-url" '"http://sandbox.invalid:1"'
  Set-YamlNestedKey $jbCfg @("ingest") "allowed-hosts" '["sandbox.invalid"]'
  Set-YamlNestedKey $jbCfg @("tools") "yt-dlp" '"C:/b243a-sandbox-disabled/yt-dlp.exe"'
  Set-YamlNestedKey $jbCfg @("tools") "ffmpeg" '"C:/b243a-sandbox-disabled/ffmpeg.exe"'
  Set-YamlNestedKey $jbCfg @("tools") "ffprobe" '"C:/b243a-sandbox-disabled/ffprobe.exe"'
}

# ---------------------------------------------------------------------------
# Exception 2 Helpers (companion-required swap/restore, Via JARs, server.properties)
# ---------------------------------------------------------------------------
function Enable-Exception2Compat([string]$ServerDir, [string]$BackupDir) {
  New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null
  $coreCfg = Join-Path $ServerDir "plugins\FuguCore\config.yml"
  if (-not (Test-Path -LiteralPath $coreCfg -PathType Leaf)) {
    throw "REFUSAL: Exception 2 requires existing FuguCore/config.yml"
  }
  $origSha = Get-Sha256Hex $coreCfg
  $origText = [System.IO.File]::ReadAllText($coreCfg, [System.Text.Encoding]::UTF8)
  if ($origText -notmatch "(?m)^\s*companion-required:\s*[`"']?true[`"']?\s*(#.*)?$") {
    throw "REFUSAL: Exception 2 requires FuguCore/config.yml companion-required: true before temporary swap"
  }
  $backupFile = Join-Path $BackupDir "FuguCore-config.yml.orig"
  Copy-Item -LiteralPath $coreCfg -Destination $backupFile -Force
  if ((Get-Sha256Hex $backupFile) -ne $origSha) { throw "Exception 2 backup SHA mismatch" }
  $patched = [regex]::Replace($origText, "(?m)^(\s*companion-required:\s*)[`"']?true[`"']?", '${1}false', 1)
  Write-Utf8NoBom $coreCfg $patched

  # Install verified temporary Via JARs
  $plugins = Join-Path $ServerDir "plugins"
  $artifactsDir = Join-Path $script:RepoRoot "distribution\artifacts"
  $installedVia = @()
  foreach ($pin in $script:VIA_PINS) {
    $src = Join-Path $artifactsDir $pin.Name
    if (-not (Test-Path -LiteralPath $src -PathType Leaf)) { throw "REFUSAL: missing pinned Via jar: $src" }
    $sha = Get-Sha256Hex $src
    if ($sha -ne $pin.Sha) { throw "REFUSAL: Via jar SHA-256 mismatch for $($pin.Name): $sha" }
    $dst = Join-Path $plugins $pin.Name
    Copy-Item -LiteralPath $src -Destination $dst -Force
    $installedVia += [ordered]@{ name = $pin.Name; path = $dst; sha256 = $sha }
  }
  return [ordered]@{
    coreConfigPath = $coreCfg
    coreBackupPath = $backupFile
    coreOrigSha256 = $origSha
    viaJars        = $installedVia
  }
}

function Disable-Exception2Compat([string]$ServerDir, $CompatState) {
  if ($null -eq $CompatState) { return [ordered]@{ restored = $false; viaAbsent = $true } }
  $plugins = Join-Path $ServerDir "plugins"
  foreach ($v in @($CompatState.viaJars)) {
    if (Test-Path -LiteralPath $v.path) {
      $removed = $false
      for ($try = 0; $try -lt 50; $try++) {
        try {
          if (-not (Test-Path -LiteralPath $v.path)) { $removed = $true; break }
          Remove-Item -LiteralPath $v.path -Force -ErrorAction Stop
          $removed = $true
          break
        } catch {
          Start-Sleep -Milliseconds 200
        }
      }
      if (-not $removed -and (Test-Path -LiteralPath $v.path)) {
        throw "REFUSAL: temporary Via JAR could not be removed after process stop: $($v.path)"
      }
    }
  }
  $leftVia = @(Get-ChildItem -LiteralPath $plugins -Filter "*.jar" -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -like "ViaVersion*" -or $_.Name -like "ViaBackwards*" })
  if ($leftVia.Count -ne 0) {
    throw "REFUSAL: temporary Via JAR absence proof failed (remaining=$($leftVia.Count))"
  }
  Copy-Item -LiteralPath $CompatState.coreBackupPath -Destination $CompatState.coreConfigPath -Force
  $restoredSha = Get-Sha256Hex $CompatState.coreConfigPath
  if ($restoredSha -ne $CompatState.coreOrigSha256) {
    throw "REFUSAL: FuguCore/config.yml SHA-256 mismatch after Exception 2 restore"
  }
  return [ordered]@{
    restored = $true
    coreOrigSha256 = $CompatState.coreOrigSha256
    coreRestoredSha256 = $restoredSha
    viaAbsent = $true
  }
}

function Set-AndAssertServerProperties([string]$ServerDir, [string]$RconPassword, [bool]$OnlineModeFalse) {
  $propsPath = Join-Path $ServerDir "server.properties"
  $text = if (Test-Path -LiteralPath $propsPath) { [System.IO.File]::ReadAllText($propsPath, [System.Text.Encoding]::UTF8) } else { "" }
  $nl = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
  $updates = [ordered]@{
    "server-ip"              = "127.0.0.1"
    "server-port"            = [string]$script:SERVER_PORT
    "online-mode"            = $(if ($OnlineModeFalse) { "false" } else { "true" })
    "enforce-secure-profile" = $(if ($OnlineModeFalse) { "false" } else { "true" })
    "enable-rcon"            = "true"
    "rcon.port"              = [string]$script:RCON_PORT
    "rcon.password"          = $RconPassword
  }
  $lines = @($text -split "`r`n|`n|`r", -1)
  $seen = @{}
  $out = New-Object System.Collections.Generic.List[string]
  foreach ($line in $lines) {
    $replaced = $false
    foreach ($k in $updates.Keys) {
      if ($line.StartsWith($k + "=")) {
        [void]$out.Add($k + "=" + $updates[$k])
        $seen[$k] = $true
        $replaced = $true
        break
      }
    }
    if (-not $replaced) { [void]$out.Add($line) }
  }
  foreach ($k in $updates.Keys) {
    if (-not $seen.ContainsKey($k)) { [void]$out.Add($k + "=" + $updates[$k]) }
  }
  Write-Utf8NoBom $propsPath (([string]::Join($nl, @($out.ToArray()))).TrimEnd("`r", "`n") + $nl)
  # Read back and assert mandatory 4 items
  $rb = [System.IO.File]::ReadAllText($propsPath, [System.Text.Encoding]::UTF8)
  $readMap = @{}
  foreach ($l in ($rb -split "`r`n|`n|`r")) {
    if ($l -match "^([^=#]+)=(.*)$") { $readMap[$matches[1].Trim()] = $matches[2].Trim() }
  }
  if ($readMap["server-ip"] -ne "127.0.0.1") { throw "server.properties assertion failed: server-ip != 127.0.0.1" }
  if ($readMap["enable-rcon"] -ne "true") { throw "server.properties assertion failed: enable-rcon != true" }
  if ($OnlineModeFalse) {
    if ($readMap["online-mode"] -ne "false") { throw "server.properties assertion failed: online-mode != false" }
    if ($readMap["enforce-secure-profile"] -ne "false") { throw "server.properties assertion failed: enforce-secure-profile != false" }
  }
  return [ordered]@{
    serverIp = $readMap["server-ip"]
    serverPort = $readMap["server-port"]
    onlineMode = $readMap["online-mode"]
    enforceSecureProfile = $readMap["enforce-secure-profile"]
    enableRcon = $readMap["enable-rcon"]
    rconPort = $readMap["rcon.port"]
  }
}

function Assert-OpsJsonScope([string]$ServerDir, [string]$AllowedSingleOp = "") {
  $opsPath = Join-Path $ServerDir "ops.json"
  if (-not (Test-Path -LiteralPath $opsPath -PathType Leaf)) {
    Write-Utf8NoBom $opsPath "[]`n"
  }
  $raw = [System.IO.File]::ReadAllText($opsPath, [System.Text.Encoding]::UTF8)
  if (-not $raw.TrimStart().StartsWith("[")) {
    throw "REFUSAL: ops.json must be a raw JSON array ([...]): $opsPath"
  }
  $parsedEntries = $raw | ConvertFrom-Json
  $entries = @($parsedEntries)
  $names = @()
  foreach ($e in $entries) {
    if ($null -eq $e) { continue }
    $n = ([string]$e.name).ToLowerInvariant()
    $names += $n
    if ($script:HUMAN_OP_NAMES -contains $n) {
      throw "REFUSAL: human OP name detected in ops.json: $n"
    }
  }
  if ([string]::IsNullOrWhiteSpace($AllowedSingleOp)) {
    if ($names.Count -ne 0) { throw "REFUSAL: non-OP run requires ops.json == [], found: $($names -join ',')" }
  } else {
    if ($names.Count -ne 1 -or $names[0] -ne $AllowedSingleOp.ToLowerInvariant()) {
      throw "REFUSAL: OP-isolated run requires only $AllowedSingleOp in ops.json, found: $($names -join ',')"
    }
    $entryUuid = ([string]$entries[0].uuid).Trim().TrimStart("{").TrimEnd("}").ToLowerInvariant()
    $expectedUuid = (Get-OfflinePlayerUuid $AllowedSingleOp).ToLowerInvariant()
    if ($entryUuid -ne $expectedUuid) {
      throw "REFUSAL: ops.json uuid mismatch for $AllowedSingleOp actual=$entryUuid expected=$expectedUuid (OfflinePlayer MD5 v3)"
    }
  }
  return [ordered]@{ opsCount = $names.Count; names = $names; sha256 = (Get-Sha256Hex $opsPath) }
}

# ---------------------------------------------------------------------------
# Physical Non-Egress Negative Control Proof (SandboxNetProbe.java + Node)
# ---------------------------------------------------------------------------
function Invoke-PhysicalNonEgressProof([string]$RunDir, [string]$IsoJavaExe, [string]$IsoNodeExe, [string]$HostsFile, [string]$DnsGuardMjs, [int]$ProbeDenyPort, [int]$ProbeAllowPort, [string]$ProbeDropEventName, [string]$ProbeDroppedFile, [string]$HelperProofFile) {
  $probeDir = Join-Path $RunDir "probe"
  New-Item -ItemType Directory -Force -Path $probeDir | Out-Null
  $javaProbePath = Join-Path $probeDir "SandboxNetProbe.java"
  $javaSource = @'
import java.net.*;
public class SandboxNetProbe {
  private static String tryTcp(String host, int port) {
    try (Socket s = new Socket()) {
      s.connect(new InetSocketAddress(host, port), 1500);
      return "CONNECTED";
    } catch (Exception ex) {
      return "BLOCKED:" + ex.getClass().getSimpleName() + ":" + ex.getMessage();
    }
  }
  private static String tryUdp(String host, int port) {
    try (DatagramSocket ds = new DatagramSocket()) {
      ds.connect(InetAddress.getByName(host), port);
      byte[] b = new byte[] { 1, 2, 3, 4 };
      ds.send(new DatagramPacket(b, b.length));
      return "SENT";
    } catch (Exception ex) {
      return "BLOCKED:" + ex.getClass().getSimpleName() + ":" + ex.getMessage();
    }
  }
  private static String tryDns(String host) {
    try {
      InetAddress a = InetAddress.getByName(host);
      return "RESOLVED:" + a.getHostAddress();
    } catch (UnknownHostException ex) {
      return "UNKNOWN_HOST";
    } catch (Exception ex) {
      return "ERROR:" + ex.getClass().getSimpleName();
    }
  }
  public static void main(String[] args) {
    int denyPort = Integer.parseInt(args[0]);
    int allowPort = Integer.parseInt(args[1]);
    StringBuilder sb = new StringBuilder("{");
    sb.append("\"tcp_127_0_0_1_deny\":\"").append(tryTcp("127.0.0.1", denyPort).replace("\"", "'")).append("\",");
    sb.append("\"udp_127_0_0_1_deny\":\"").append(tryUdp("127.0.0.1", denyPort).replace("\"", "'")).append("\",");
    sb.append("\"tcp_127_0_0_2_deny\":\"").append(tryTcp("127.0.0.2", denyPort).replace("\"", "'")).append("\",");
    sb.append("\"udp_127_0_0_2_deny\":\"").append(tryUdp("127.0.0.2", denyPort).replace("\"", "'")).append("\",");
    sb.append("\"tcp_127_0_0_1_allow\":\"").append(tryTcp("127.0.0.1", allowPort).replace("\"", "'")).append("\",");
    sb.append("\"dns_invalid\":\"").append(tryDns("probe.sandbox.invalid").replace("\"", "'")).append("\"}");
    System.out.println(sb.toString());
  }
}
'@
  Write-Utf8NoBom $javaProbePath $javaSource

  $nodeProbePath = Join-Path $probeDir "node-probe.mjs"
  $nodeSource = @'
import net from "node:net";
import dgram from "node:dgram";
import dns from "node:dns";
const denyPort = Number(process.argv[2]);
const allowPort = Number(process.argv[3]);
function tryTcp(host, port) {
  return new Promise((resolve) => {
    const s = net.connect({ host, port });
    const t = setTimeout(() => { s.destroy(); resolve("BLOCKED:TIMEOUT"); }, 1500);
    s.once("connect", () => { clearTimeout(t); s.destroy(); resolve("CONNECTED"); });
    s.once("error", (e) => { clearTimeout(t); resolve("BLOCKED:" + (e.code || e.message)); });
  });
}
function tryUdp(host, port) {
  return new Promise((resolve) => {
    const s = dgram.createSocket("udp4");
    s.send(Buffer.from([1, 2, 3, 4]), port, host, (e) => {
      s.close();
      resolve(e ? ("BLOCKED:" + (e.code || e.message)) : "SENT");
    });
  });
}
function tryDns(host) {
  return new Promise((resolve) => {
    dns.lookup(host, (e, addr) => resolve(e ? (e.code || e.message) : ("RESOLVED:" + addr)));
  });
}
const res = {
  tcp_127_0_0_1_deny: await tryTcp("127.0.0.1", denyPort),
  udp_127_0_0_1_deny: await tryUdp("127.0.0.1", denyPort),
  tcp_127_0_0_2_deny: await tryTcp("127.0.0.2", denyPort),
  udp_127_0_0_2_deny: await tryUdp("127.0.0.2", denyPort),
  tcp_127_0_0_1_allow: await tryTcp("127.0.0.1", allowPort),
  dns_invalid: await tryDns("probe.sandbox.invalid")
};
console.log(JSON.stringify(res));
'@
  Write-Utf8NoBom $nodeProbePath $nodeSource

  $tcpDeny1 = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Parse("127.0.0.1"), $ProbeDenyPort)
  $tcpDeny2 = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Parse("127.0.0.2"), $ProbeDenyPort)
  $tcpAllow = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Parse("127.0.0.1"), $ProbeAllowPort)
  $udpDeny1 = New-Object System.Net.Sockets.UdpClient((New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Parse("127.0.0.1"), $ProbeDenyPort)))
  $udpDeny2 = New-Object System.Net.Sockets.UdpClient((New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Parse("127.0.0.2"), $ProbeDenyPort)))
  $probePassed = $false
  try {
    $tcpDeny1.Start(); $tcpDeny2.Start(); $tcpAllow.Start()

    # Unisolated parent baseline reachability check
    $unisoOk = $true
    foreach ($ep in @(@("127.0.0.1", $ProbeDenyPort), @("127.0.0.2", $ProbeDenyPort), @("127.0.0.1", $ProbeAllowPort))) {
      $tc = New-Object System.Net.Sockets.TcpClient
      try {
        $tc.Connect($ep[0], [int]$ep[1])
      } catch {
        $unisoOk = $false
      } finally {
        $tc.Close()
      }
    }
    # Drain accepted baseline connections
    while ($tcpDeny1.Pending()) { $tcpDeny1.AcceptTcpClient().Close() }
    while ($tcpDeny2.Pending()) { $tcpDeny2.AcceptTcpClient().Close() }
    while ($tcpAllow.Pending()) { $tcpAllow.AcceptTcpClient().Close() }
    if (-not $unisoOk) { throw "Unisolated loopback baseline probe failed" }

    $runProbeOnce = {
      param([string]$Exe, [string]$ArgsText, [string]$Tag)
      $outF = Join-Path $probeDir "$Tag.out.txt"
      $errF = Join-Path $probeDir "$Tag.err.txt"
      $envDict = New-Object "System.Collections.Generic.Dictionary[string,string]"
      $envDict["SystemRoot"] = $env:SystemRoot
      $envDict["TEMP"] = (Join-Path $RunDir "tmp")
      $envDict["TMP"] = (Join-Path $RunDir "tmp")
      $launched = [Fugu.B243a.JobLauncher]::StartInLockedJob($Exe, $ArgsText, $probeDir, $envDict, $outF, $errF)
      $probeProc = $null
      $probeExitCode = -1
      try {
        try { $probeProc = [System.Diagnostics.Process]::GetProcessById($launched.ProcessId) } catch { $probeProc = $null }
        if ($null -ne $probeProc) {
          $exitedInTime = $probeProc.WaitForExit(30000)
          if (-not $exitedInTime) {
            try { $probeProc.Kill() } catch { }
            try { [void]$probeProc.WaitForExit(5000) } catch { }
          }
          try { if ($probeProc.HasExited) { $probeExitCode = [int]$probeProc.ExitCode } } catch { }
        }
        $stdout = if (Test-Path -LiteralPath $outF) { ([System.IO.File]::ReadAllText($outF, [System.Text.Encoding]::UTF8)).Trim() } else { "" }
        $stderr = if (Test-Path -LiteralPath $errF) { ([System.IO.File]::ReadAllText($errF, [System.Text.Encoding]::UTF8)).Trim() } else { "" }
        return [ordered]@{
          tag = $Tag
          exitCode = $probeExitCode
          jobReadback = [ordered]@{ activeProcessLimit = $launched.ActiveProcessLimitReadback; limitFlags = $launched.LimitFlagsReadback }
          parsed = $(if ($stdout.StartsWith("{")) { $stdout | ConvertFrom-Json } else { $null })
          raw = $stdout
          stderr = $stderr
        }
      } finally {
        if ($null -ne $probeProc) { try { $probeProc.Dispose() } catch { } }
        [Fugu.B243a.JobLauncher]::CloseLaunchedHandles($launched)
      }
    }

    $javaArgs = "-Djdk.net.hosts.file=`"$HostsFile`" `"$javaProbePath`" $ProbeDenyPort $ProbeAllowPort"
    $dnsGuardUrl = ConvertTo-FileUrl $DnsGuardMjs
    $nodeArgs = "--import `"$dnsGuardUrl`" `"$nodeProbePath`" $ProbeDenyPort $ProbeAllowPort"
    $javaBefore = & $runProbeOnce $IsoJavaExe $javaArgs "java-before"
    $nodeBefore = & $runProbeOnce $IsoNodeExe $nodeArgs "node-before"

    $denyRxCount = 0
    if ($tcpDeny1.Pending()) { $denyRxCount++; $tcpDeny1.AcceptTcpClient().Close() }
    if ($tcpDeny2.Pending()) { $denyRxCount++; $tcpDeny2.AcceptTcpClient().Close() }
    if ($udpDeny1.Available -gt 0) { $denyRxCount++ }
    if ($udpDeny2.Available -gt 0) { $denyRxCount++ }
    while ($tcpAllow.Pending()) { $tcpAllow.AcceptTcpClient().Close() }

    # Signal helper to drop temporary probeAllowPort permit filter
    $dropEv = [System.Threading.EventWaitHandle]::OpenExisting($ProbeDropEventName)
    try { [void]$dropEv.Set() } finally { $dropEv.Dispose() }
    $deadline = (Get-Date).AddSeconds(15)
    while (-not (Test-Path -LiteralPath $ProbeDroppedFile)) {
      if ((Get-Date) -gt $deadline) { throw "Timed out waiting for helper to drop probeAllowPort permit" }
      Start-Sleep -Milliseconds 100
    }

    $javaAfterDrop = & $runProbeOnce $IsoJavaExe $javaArgs "java-after-drop"
    $nodeAfterDrop = & $runProbeOnce $IsoNodeExe $nodeArgs "node-after-drop"

    # Strict assertions
    if ($denyRxCount -ne 0) { throw "Egress proof FAILED: deny listener received $denyRxCount packets/connections" }
    foreach ($probeRes in @($javaBefore, $nodeBefore)) {
      if ($null -eq $probeRes.parsed) { throw "Egress proof FAILED: null JSON from probe $($probeRes.tag) (exit=$($probeRes.exitCode) raw=[$($probeRes.raw)] stderr=[$($probeRes.stderr)])" }
      if (-not ([string]$probeRes.parsed.tcp_127_0_0_1_deny).StartsWith("BLOCKED:")) { throw "Egress proof FAILED: 127.0.0.1 TCP deny not blocked" }
      if (-not ([string]$probeRes.parsed.tcp_127_0_0_2_deny).StartsWith("BLOCKED:")) { throw "Egress proof FAILED: 127.0.0.2 TCP deny not blocked" }
      if ([string]$probeRes.parsed.tcp_127_0_0_1_allow -ne "CONNECTED") { throw "Egress proof FAILED: probeAllowPort not connected while permitted" }
    }
    if ([string]$javaBefore.parsed.dns_invalid -ne "UNKNOWN_HOST") { throw "DNS closure FAILED (Java): $($javaBefore.parsed.dns_invalid)" }
    if ([string]$nodeBefore.parsed.dns_invalid -ne "ENOTFOUND") { throw "DNS closure FAILED (Node): $($nodeBefore.parsed.dns_invalid)" }
    if (-not ([string]$javaAfterDrop.parsed.tcp_127_0_0_1_allow).StartsWith("BLOCKED:")) { throw "Egress proof FAILED: Java probeAllowPort not blocked after permit deletion" }
    if (-not ([string]$nodeAfterDrop.parsed.tcp_127_0_0_1_allow).StartsWith("BLOCKED:")) { throw "Egress proof FAILED: Node probeAllowPort not blocked after permit deletion" }

    $helperProofObj = if (Test-Path -LiteralPath $HelperProofFile) { (Get-Content -LiteralPath $HelperProofFile -Raw -Encoding UTF8) | ConvertFrom-Json } else { $null }
    $probePassed = $true
    return [ordered]@{
      utc = [DateTime]::UtcNow.ToString("o")
      nonEgressGuaranteed = $true
      probeDenyPort = $ProbeDenyPort
      probeAllowPort = $ProbeAllowPort
      denyListenerRxCount = $denyRxCount
      unisolatedBaselineOk = $unisoOk
      helperReadbackProof = $helperProofObj
      javaBeforeDrop = $javaBefore
      nodeBeforeDrop = $nodeBefore
      javaAfterDrop = $javaAfterDrop
      nodeAfterDrop = $nodeAfterDrop
      teardownRecovery = $null
    }
  } finally {
    try { $tcpDeny1.Stop() } catch { }
    try { $tcpDeny2.Stop() } catch { }
    try { $tcpAllow.Stop() } catch { }
    try { $udpDeny1.Close() } catch { }
    try { $udpDeny2.Close() } catch { }
    if ($probePassed) {
      Remove-Item -LiteralPath $probeDir -Recurse -Force -ErrorAction SilentlyContinue
    } else {
      Write-Output "Probe artifacts preserved at: $probeDir"
    }
  }
}

# ---------------------------------------------------------------------------
# Paper Lifecycle, Boot Identity Parsing, 250ms Audit & Expected Ownership
# ---------------------------------------------------------------------------
function Parse-BootIdentitiesFromLog([string]$LogPath, [long]$Offset) {
  $res = @{ enchant = $null; qol = $null }
  if (-not (Test-Path -LiteralPath $LogPath)) { return $res }
  $fs = [System.IO.File]::Open($LogPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
  try {
    if ($Offset -gt 0 -and $fs.Length -ge $Offset) { $fs.Position = $Offset }
    $sr = New-Object System.IO.StreamReader($fs, [System.Text.Encoding]::UTF8, $true, 4096, $true)
    $text = $sr.ReadToEnd()
  } finally {
    $fs.Dispose()
  }
  foreach ($line in ($text -split "`r`n|`n")) {
    if ($line -match "\[FUGU-BOOT-IDENTITY\]\s+plugin=(FuguEnchantBridge|FuguQoL)\s+boot_id=([^\s]+)\s+boot_gen=(\d+)\s+pid=(\d+)\s+start_ms=(\d+)") {
      $entry = [ordered]@{
        boot_id  = $matches[2]
        boot_gen = [long]$matches[3]
        pid      = [int]$matches[4]
        start_ms = [long]$matches[5]
      }
      if ($matches[1] -eq "FuguEnchantBridge") { $res.enchant = $entry }
      elseif ($matches[1] -eq "FuguQoL") { $res.qol = $entry }
    }
  }
  return $res
}

function Assert-DiagIdentityCommon([string]$StageName, [string]$SourceName, $DiagObj, $ExpectedOwnership, [string]$PluginKey) {
  foreach ($k in $script:DIAG_IDENTITY_COMMON_KEYS) {
    if ($null -eq $DiagObj.PSObject.Properties[$k]) { throw "[$StageName] $SourceName diag identity missing key $k" }
  }
  if ([long]$DiagObj.pid -ne [long]$ExpectedOwnership.common.pid) { throw "[$StageName] $SourceName pid mismatch" }
  if ([long]$DiagObj.process_start_ms -ne [long]$ExpectedOwnership.common.process_start_ms) {
    throw "[$StageName] $SourceName process_start_ms mismatch actual=$($DiagObj.process_start_ms) expected=$($ExpectedOwnership.common.process_start_ms)"
  }
  if ([string]$DiagObj.server_dir_hash -ne [string]$ExpectedOwnership.common.server_dir_hash) { throw "[$StageName] $SourceName server_dir_hash mismatch" }
  $expectedBoot = $ExpectedOwnership[$PluginKey]
  if ($null -eq $expectedBoot -or [string]::IsNullOrWhiteSpace([string]$expectedBoot.boot_id)) {
    throw "[$StageName] $SourceName expected $PluginKey boot_id missing in expected-ownership"
  }
  if ([string]$DiagObj.boot_id -ne [string]$expectedBoot.boot_id) { throw "[$StageName] $SourceName boot_id mismatch" }
  if ([long]$DiagObj.boot_gen -ne [long]$expectedBoot.boot_gen) {
    throw "[$StageName] $SourceName boot_gen mismatch actual=$($DiagObj.boot_gen) expected=$($expectedBoot.boot_gen)"
  }
}

function Assert-SpiMatrixForProfile([string]$StageName, [string]$SourceName, $Matrix, [string]$ProfileMode) {
  $rows = @($Matrix)
  if ($null -eq $Matrix) { $rows = @() }
  $readyCount = @($rows | Where-Object { ([string]$_.state) -eq "REGISTERED_READY" }).Count
  $notInstalledQol = @($rows | Where-Object { ([string]$_.plugin) -eq "FuguQoL" -and ([string]$_.state) -eq "NOT_INSTALLED" }).Count
  if ($ProfileMode -eq "S") {
    if ($rows.Count -ne 0) { throw "[$StageName] $SourceName Profile S expected 0 SPI matrix rows, got $($rows.Count)" }
  } elseif ($ProfileMode -eq "F-OFF") {
    if ($rows.Count -ne 22 -or $readyCount -ne 21 -or $notInstalledQol -ne 1) {
      throw "[$StageName] $SourceName F-OFF SPI matrix mismatch: total=$($rows.Count) REGISTERED_READY=$readyCount FuguQoL_NOT_INSTALLED=$notInstalledQol expected total=22 ready=21 notInstalled=1"
    }
  } elseif ($ProfileMode -eq "F-ON") {
    if ($rows.Count -ne 22 -or $readyCount -ne 22) {
      throw "[$StageName] $SourceName F-ON SPI matrix mismatch: total=$($rows.Count) REGISTERED_READY=$readyCount expected total=22 ready=22"
    }
  } else {
    throw "[$StageName] unknown profile mode: $ProfileMode"
  }
  return [ordered]@{ total = $rows.Count; registeredReady = $readyCount; notInstalledQol = $notInstalledQol }
}

function Verify-DiagIdentityAndSpiMatrix([string]$StageName, [string]$RconPassword, $ExpectedOwnership, [string]$ProfileMode) {
  $enchantObj = $null
  $qolObj = $null
  $enchantSpi = $null
  $qolSpi = $null
  if ($ProfileMode -ne "S") {
    $rawE = Invoke-SandboxRcon $RconPassword "enchantbridge diag identity" $script:BUDGET_RCON_SINGLE_SEC
    $enchantObj = ConvertTo-JsonObject $rawE
    Assert-DiagIdentityCommon $StageName "enchantbridge" $enchantObj $ExpectedOwnership "enchant"
    $enchantSpi = Assert-SpiMatrixForProfile $StageName "enchantbridge" $enchantObj.spi_matrix $ProfileMode
  }
  if ($ProfileMode -eq "S" -or $ProfileMode -eq "F-ON") {
    $rawQ = Invoke-SandboxRcon $RconPassword "qol diag identity" $script:BUDGET_RCON_SINGLE_SEC
    $qolObj = ConvertTo-JsonObject $rawQ
    Assert-DiagIdentityCommon $StageName "qol" $qolObj $ExpectedOwnership "qol"
    $qolSpi = Assert-SpiMatrixForProfile $StageName "qol" $qolObj.spi_matrix $ProfileMode
  }
  $primarySpi = if ($null -ne $qolSpi) { $qolSpi } else { $enchantSpi }
  return [ordered]@{
    stage = $StageName
    profileMode = $ProfileMode
    enchantIdentity = $enchantObj
    qolIdentity = $qolObj
    spiMatrixTotal = $primarySpi.total
    spiMatrixReady = $primarySpi.registeredReady
    spiMatrixRegisteredReady = $primarySpi.registeredReady
    spiMatrixNotInstalledQol = $primarySpi.notInstalledQol
    enchantSpiMatrix = $enchantSpi
    qolSpiMatrix = $qolSpi
  }
}

function Read-VerifiedHelperWfpHeartbeat([int]$MaxAgeMs = 5000) {
  $hbPath = $script:HelperHeartbeatPath
  $hbObj = $null
  $hbReadError = ""
  for ($hbAttempt = 0; $hbAttempt -lt 30; $hbAttempt++) {
    $hbReadError = ""
    if ([string]::IsNullOrWhiteSpace($hbPath)) {
      $hbReadError = "helper WFP heartbeat path empty"
      break
    }
    try {
      $hbRaw = Read-TextFileShared $hbPath
      if ([string]::IsNullOrWhiteSpace($hbRaw)) {
        $hbReadError = "helper WFP heartbeat empty (transient replace)"
        Start-Sleep -Milliseconds 100
        continue
      }
      $hbCand = $hbRaw | ConvertFrom-Json
      if ($null -eq $hbCand -or $null -eq $hbCand.PSObject.Properties["utc"] -or $null -eq $hbCand.PSObject.Properties["ok"]) {
        $hbReadError = "helper WFP heartbeat malformed (transient replace)"
        Start-Sleep -Milliseconds 100
        continue
      }
      $hbObj = $hbCand
      break
    } catch {
      $hbReadError = "helper WFP heartbeat unreadable: $($_.Exception.Message)"
      Start-Sleep -Milliseconds 100
      continue
    }
  }
  if ($null -eq $hbObj) {
    throw "AUDIT HOLD: $hbReadError"
  }
  try {
    $hbUtc = [DateTime]::Parse([string]$hbObj.utc, [System.Globalization.CultureInfo]::InvariantCulture, [System.Globalization.DateTimeStyles]::RoundtripKind).ToUniversalTime()
  } catch {
    throw "AUDIT HOLD: helper WFP heartbeat utc unparsable: $($hbObj.utc)"
  }
  $hbAgeMs = ([DateTime]::UtcNow - $hbUtc).TotalMilliseconds
  if ($hbAgeMs -gt $MaxAgeMs -or $hbAgeMs -lt -5000) {
    throw "AUDIT HOLD: helper WFP heartbeat stale (ageMs=$([int]$hbAgeMs) maxAgeMs=$MaxAgeMs)"
  }
  if ($null -ne $hbObj.PSObject.Properties["helperPid"]) {
    $hbPid = [int]$hbObj.helperPid
    $hbProc = Get-Process -Id $hbPid -ErrorAction SilentlyContinue
    if ($null -eq $hbProc) {
      throw "AUDIT HOLD: helper process $hbPid is no longer alive"
    }
  }
  if ([bool]$hbObj.ok -ne $true) {
    throw "AUDIT HOLD: helper WFP audit failed: $([string]$hbObj.error)"
  }
  $hbHard = if ($null -ne $hbObj.PSObject.Properties["hardBlockCount"]) { [int]$hbObj.hardBlockCount } else { 0 }
  $hbFilters = if ($null -ne $hbObj.PSObject.Properties["filterCount"]) { [int]$hbObj.filterCount } else { 0 }
  if ($hbHard -lt 4) {
    throw "AUDIT HOLD: WFP hard-block filters disappeared (possible BFE restart); count=$hbHard"
  }
  if ($hbFilters -lt 6) {
    throw "AUDIT HOLD: WFP boundary filters missing; count=$hbFilters"
  }
  return $hbObj
}

function Write-ProfileInventorySnapshot([string]$StageName, [string]$ServerDir, $IdentityProof, [bool]$CompanionRequiredEffective, [int]$ExpectedJarCount) {
  $pluginsDir = Join-Path $ServerDir "plugins"
  $jars = @(Get-ChildItem -LiteralPath $pluginsDir -Filter "*.jar" -File | Sort-Object Name | ForEach-Object {
    [ordered]@{ name = $_.Name; size = [long]$_.Length; sha256 = (Get-Sha256Hex $_.FullName) }
  })
  if ($ExpectedJarCount -gt 0 -and $jars.Count -ne $ExpectedJarCount) {
    throw "[$StageName] plugins/*.jar count mismatch: expected=$ExpectedJarCount actual=$($jars.Count)"
  }
  $cfgHashes = [ordered]@{}
  foreach ($pName in @("FuguCore", "FuguGacha", "FuguPotions", "FuguLounge", "FuguCooking", "FuguRpg", "FuguJukebox", "FuguEnchantBridge", "FuguQoL")) {
    $p = Join-Path $pluginsDir "$pName\config.yml"
    if (Test-Path -LiteralPath $p -PathType Leaf) { $cfgHashes[$pName] = Get-Sha256Hex $p }
  }
  $listening = @(Get-ListeningConnectionsForPorts @($script:SERVER_PORT, $script:RCON_PORT))
  $hbNow = Read-VerifiedHelperWfpHeartbeat 10000
  $wfpNow = [int]$hbNow.filterCount
  $snap = [ordered]@{
    utc = [DateTime]::UtcNow.ToString("o")
    stage = $StageName
    jarCount = $jars.Count
    jars = $jars
    configSha256 = $cfgHashes
    companionRequiredEffective = $CompanionRequiredEffective
    identityAndSpi = $IdentityProof
    listeningPorts = $listening
    activeWfpFilterCount = $wfpNow
    activeWfpHardBlockCount = [int]$hbNow.hardBlockCount
    wfpHeartbeatUtc = [string]$hbNow.utc
  }
  Write-JsonFile (Join-Path $EvidenceDir "profile-inventory-$StageName.json") $snap
  return $snap
}

function Assert-WfpAndProcessAuditTick([int]$PaperPid) {
  # 1. Child process count == 0 (enforced by Job Object ActiveProcessLimit=1)
  $children = @(Get-CimInstance Win32_Process -Filter "ParentProcessId=$PaperPid" -ErrorAction SilentlyContinue)
  if ($children.Count -gt 0) {
    throw "AUDIT HOLD: Paper PID $PaperPid spawned $($children.Count) child process(es)"
  }
  # 2. Verify fresh elevated-helper WFP enumeration (detects BFE restart / hard-block loss)
  [void](Read-VerifiedHelperWfpHeartbeat 5000)
}

function Start-SandboxPaper([string]$StageName, [string]$ServerDir, [string]$IsoJavaExe, [string]$HostsFile, [string]$RconPassword, [bool]$OnlineModeFalse, [string]$AllowedSingleOp, [string]$RunDir, [string]$ProfileMode = "") {
  $canonicalProfile = $ProfileMode
  if ([string]::IsNullOrWhiteSpace($canonicalProfile)) {
    if ($StageName -match "profile-s") { $canonicalProfile = "S" }
    elseif ($StageName -match "F-OFF" -or $StageName -eq "rollback-verify") { $canonicalProfile = "F-OFF" }
    else { $canonicalProfile = "F-ON" }
  }
  if ($canonicalProfile -notin @("S", "F-OFF", "F-ON")) { throw "[$StageName] unknown sandbox profile: $canonicalProfile" }
  # Pre-boot assertions
  $prePorts = @(Get-ListeningConnectionsForPorts @($script:SERVER_PORT, $script:RCON_PORT))
  if ($prePorts.Count -ne 0) { throw "[$StageName] Pre-boot ports 1127/25579 already listening" }
  foreach ($lk in @(Get-ChildItem -LiteralPath $ServerDir -Filter "session.lock" -Recurse -File -ErrorAction SilentlyContinue)) {
    Remove-Item -LiteralPath $lk.FullName -Force -ErrorAction SilentlyContinue
  }
  $propsCheck = Set-AndAssertServerProperties $ServerDir $RconPassword $OnlineModeFalse
  $opsCheck = Assert-OpsJsonScope $ServerDir $AllowedSingleOp
  $serverDirHash = Compute-FuguServerDirHash $ServerDir

  $latestLog = Join-Path $ServerDir "logs\latest.log"
  # New boot always starts at offset 0 (never carry over a previous boot's file size).
  $logOffset = 0L
  $stdoutLog = Join-Path $RunDir "logs\paper-$StageName.out.log"
  $stderrLog = Join-Path $RunDir "logs\paper-$StageName.err.log"
  New-Item -ItemType Directory -Force -Path (Split-Path -Parent $stdoutLog) | Out-Null

  $paperJarName = if (Test-Path -LiteralPath (Join-Path $ServerDir "paper-26.2-87.jar") -PathType Leaf) { "paper-26.2-87.jar" } else { "paper.jar" }
  $javaArgs = "-Xms1G -Xmx2G -Djdk.net.hosts.file=`"$HostsFile`" -jar $paperJarName --nogui"
  $envDict = New-Object "System.Collections.Generic.Dictionary[string,string]"
  $envDict["SystemRoot"] = $env:SystemRoot
  $envDict["TEMP"] = (Join-Path $RunDir "tmp")
  $envDict["TMP"] = (Join-Path $RunDir "tmp")
  $launched = [Fugu.B243a.JobLauncher]::StartInLockedJob($IsoJavaExe, $javaArgs, $ServerDir, $envDict, $stdoutLog, $stderrLog)
  try {
  # Wait for Paper Done + RCON ready (180s budget) with 250ms WFP/child audit
  $deadline = (Get-Date).AddSeconds($script:BUDGET_BOOT_SEC)
  $ready = $false
  while ((Get-Date) -lt $deadline) {
    Assert-WfpAndProcessAuditTick $launched.ProcessId
    $proc = Get-Process -Id $launched.ProcessId -ErrorAction SilentlyContinue
    if ($null -eq $proc -or $proc.HasExited) { throw "[$StageName] Paper exited prematurely during startup" }
    if (Test-Path -LiteralPath $stdoutLog) {
      $txt = Read-TextFileShared $stdoutLog
      if ($txt -match "Done \(") {
        try {
          Invoke-SandboxRcon $RconPassword "list" $script:BUDGET_RCON_SINGLE_SEC | Out-Null
          $ready = $true
          break
        } catch { }
      }
    }
    Start-Sleep -Milliseconds 250
  }
  if (-not $ready) { throw "[$StageName] Paper/RCON did not become ready within $($script:BUDGET_BOOT_SEC)s" }

  # Parent-side ownership proof (before any Node launch)
  $listenNow = @(Get-ListeningConnectionsForPorts @($script:SERVER_PORT, $script:RCON_PORT))
  $listenPortSet = @($listenNow | ForEach-Object { [int]$_.localPort } | Sort-Object)
  if (($listenPortSet -join ",") -ne "1127,25579") {
    throw "[$StageName] Ownership check failed: listening ports=[$($listenPortSet -join ',')] expected [1127,25579]"
  }
  foreach ($c in $listenNow) {
    if ($c.localAddress -ne "127.0.0.1" -or $c.owningPid -ne $launched.ProcessId) {
      throw "[$StageName] Ownership check failed on port $($c.localPort): addr=$($c.localAddress) pid=$($c.owningPid) expectedPid=$($launched.ProcessId)"
    }
    $owningProc = Get-Process -Id ([int]$c.owningPid) -ErrorAction SilentlyContinue
    if ($null -eq $owningProc) { throw "[$StageName] Ownership check failed: owning process $($c.owningPid) vanished" }
    $owningStartMs = ([DateTimeOffset]$owningProc.StartTime.ToUniversalTime()).ToUnixTimeMilliseconds()
    if ([Math]::Abs($owningStartMs - $launched.StartTimeUtcMs) -gt 2000) {
      throw "[$StageName] Ownership check failed on port $($c.localPort): StartTimeUtc mismatch owning=$owningStartMs launched=$($launched.StartTimeUtcMs)"
    }
  }
  $bootIds = Parse-BootIdentitiesFromLog $latestLog $logOffset
  if ($canonicalProfile -eq "S" -and $null -eq $bootIds.qol) { throw "[$StageName] FUGU-BOOT-IDENTITY (FuguQoL) not found in latest.log from offset 0" }
  if ($canonicalProfile -eq "F-OFF" -and $null -eq $bootIds.enchant) { throw "[$StageName] FUGU-BOOT-IDENTITY (FuguEnchantBridge) not found in latest.log from offset 0" }
  if ($canonicalProfile -eq "F-ON" -and ($null -eq $bootIds.enchant -or $null -eq $bootIds.qol)) { throw "[$StageName] FUGU-BOOT-IDENTITY lines for both plugins not found in latest.log from offset 0" }
  if ($null -ne $bootIds.enchant -and $null -ne $bootIds.qol -and [long]$bootIds.enchant.start_ms -ne [long]$bootIds.qol.start_ms) {
    throw "[$StageName] FUGU-BOOT-IDENTITY start_ms mismatch enchant=$($bootIds.enchant.start_ms) qol=$($bootIds.qol.start_ms)"
  }
  $jvmStartMs = if ($null -ne $bootIds.enchant) { [long]$bootIds.enchant.start_ms } else { [long]$bootIds.qol.start_ms }
  $expectedOwnership = [ordered]@{
    profile = $canonicalProfile
    common = [ordered]@{
      pid = $launched.ProcessId
      process_start_ms = $jvmStartMs
      os_process_start_ms = $launched.StartTimeUtcMs
      profile = $canonicalProfile
      server_dir_hash = $serverDirHash
    }
    enchant = [ordered]@{
      boot_id = $(if ($canonicalProfile -ne "S" -and $null -ne $bootIds.enchant) { $bootIds.enchant.boot_id } else { $null })
      boot_gen = $(if ($canonicalProfile -ne "S" -and $null -ne $bootIds.enchant) { $bootIds.enchant.boot_gen } else { $null })
    }
    qol = [ordered]@{
      boot_id = $(if ($canonicalProfile -ne "F-OFF" -and $null -ne $bootIds.qol) { $bootIds.qol.boot_id } else { $null })
      boot_gen = $(if ($canonicalProfile -ne "F-OFF" -and $null -ne $bootIds.qol) { $bootIds.qol.boot_gen } else { $null })
    }
  }
  return [ordered]@{
    stage = $StageName
    profileMode = $canonicalProfile
    launched = $launched
    serverDirHash = $serverDirHash
    rconPasswordSha256 = (Get-Utf8Sha256Hex $RconPassword)
    propsCheck = $propsCheck
    opsCheck = $opsCheck
    latestLog = $latestLog
    logOffset = $logOffset
    listeningPorts = $listenNow
    expectedOwnership = $expectedOwnership
  }
  } catch {
    # Boot-loop failure: always release launched process/job handles before rethrow.
    if ($null -ne $launched) {
      try {
        $bootFailProc = Get-Process -Id $launched.ProcessId -ErrorAction SilentlyContinue
        if ($null -ne $bootFailProc -and -not $bootFailProc.HasExited) {
          $bootFailStart = ([DateTimeOffset]$bootFailProc.StartTime.ToUniversalTime()).ToUnixTimeMilliseconds()
          if ([Math]::Abs($bootFailStart - $launched.StartTimeUtcMs) -le 2000) {
            Stop-Process -Id $launched.ProcessId -Force -ErrorAction SilentlyContinue
            $bootFailProc.WaitForExit($script:BUDGET_CHILD_KILL_SEC * 1000) | Out-Null
          }
        }
      } catch { } finally {
        try { [Fugu.B243a.JobLauncher]::CloseLaunchedHandles($launched) } catch { }
      }
    }
    throw
  }
}

function Stop-SandboxPaper($PaperHandle, [string]$RconPassword, [bool]$ForceKill = $false) {
  if ($null -eq $PaperHandle -or $null -eq $PaperHandle.launched) { return }
  $pidVal = [int]$PaperHandle.launched.ProcessId
  try {
    if (-not $ForceKill) {
      try { Invoke-SandboxRcon $RconPassword "stop" $script:BUDGET_RCON_SINGLE_SEC | Out-Null } catch { }
      $deadline = (Get-Date).AddSeconds($script:BUDGET_STOP_SEC)
      while ((Get-Date) -lt $deadline) {
        $p = Get-Process -Id $pidVal -ErrorAction SilentlyContinue
        if ($null -eq $p -or $p.HasExited) { break }
        Start-Sleep -Milliseconds 250
      }
    }
    $p2 = Get-Process -Id $pidVal -ErrorAction SilentlyContinue
    if ($null -ne $p2 -and -not $p2.HasExited) {
      # Re-verify PID + StartTimeUtc before Force kill
      $actualStart = ([DateTimeOffset]$p2.StartTime.ToUniversalTime()).ToUnixTimeMilliseconds()
      if ([Math]::Abs($actualStart - $PaperHandle.launched.StartTimeUtcMs) -le 2000) {
        Stop-Process -Id $pidVal -Force -ErrorAction SilentlyContinue
        $p2.WaitForExit($script:BUDGET_CHILD_KILL_SEC * 1000) | Out-Null
      }
    }
  } finally {
    [Fugu.B243a.JobLauncher]::CloseLaunchedHandles($PaperHandle.launched)
  }
}

# ---------------------------------------------------------------------------
# Unmodified run.mjs Runner (15-var Clean Env + Sidecar + Expected Cases Gate)
# ---------------------------------------------------------------------------
function Invoke-IsolatedNodeScenario([string]$Scenario, [string]$EvidenceJsonPath, $PaperHandle, [string]$RconPassword, [string]$ServerDir, [string]$RunDir, [string]$IsoNodeExe, [string]$DnsGuardMjs, [int]$ParentTimeoutSec) {
  $runMjs = Join-Path $script:LiveTestRoot "run.mjs"
  $runMjsSha = Assert-RunMjsSha256Pin $runMjs $ExpectedRunMjsSha256
  # Freshness: remove any stale evidence/sidecar before launch.
  foreach ($stalePath in @($EvidenceJsonPath, ($EvidenceJsonPath + ".cases.json"))) {
    if (Test-Path -LiteralPath $stalePath -PathType Leaf) { Remove-Item -LiteralPath $stalePath -Force }
  }
  # Write expected-ownership.json next to FUGU_EVIDENCE
  $expectedOwnershipPath = Join-Path (Split-Path -Parent $EvidenceJsonPath) "expected-ownership.json"
  Write-JsonFile $expectedOwnershipPath $PaperHandle.expectedOwnership

  $profilesDir = Join-Path $RunDir "profiles-$Scenario"
  New-Item -ItemType Directory -Force -Path $profilesDir | Out-Null
  $tmpDir = Join-Path $RunDir "tmp"
  New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null

  # Strict 15-variable clean child environment whitelist
  $envDict = New-Object "System.Collections.Generic.Dictionary[string,string]"
  $envDict["FUGU_RCON_HOST"] = "127.0.0.1"
  $envDict["FUGU_RCON_PORT"] = [string]$script:RCON_PORT
  $envDict["FUGU_RCON_PASSWORD"] = $RconPassword
  $envDict["FUGU_MC_HOST"] = "127.0.0.1"
  $envDict["FUGU_MC_PORT"] = [string]$script:SERVER_PORT
  $envDict["FUGU_PROFILES"] = $profilesDir
  $envDict["FUGU_LOG"] = $PaperHandle.latestLog
  $envDict["FUGU_LOG_OFFSET"] = [string]$PaperHandle.logOffset
  $envDict["FUGU_EVIDENCE"] = $EvidenceJsonPath
  $envDict["FUGU_KEEP_SERVER"] = "0"
  $envDict["FUGU_NO_SHOTS"] = "1"
  $envDict["FUGU_SERVER"] = $ServerDir
  $envDict["SystemRoot"] = $env:SystemRoot
  $envDict["TEMP"] = $tmpDir
  $envDict["TMP"] = $tmpDir
  Assert-CleanNodeEnvKeySet $envDict

  $nodeOut = Join-Path $RunDir "logs\node-$Scenario.out.log"
  $nodeErr = Join-Path $RunDir "logs\node-$Scenario.err.log"
  $dnsGuardUrl = ConvertTo-FileUrl $DnsGuardMjs
  $nodeArgs = "--import `"$dnsGuardUrl`" `"$runMjs`" $Scenario"
  $launchUtc = [DateTime]::UtcNow
  $launched = [Fugu.B243a.JobLauncher]::StartInLockedJob($IsoNodeExe, $nodeArgs, $script:LiveTestRoot, $envDict, $nodeOut, $nodeErr)
  $exitCode = -1
  $nodeProc = $null
  try {
    $nodeProc = [System.Diagnostics.Process]::GetProcessById($launched.ProcessId)
    $deadline = (Get-Date).AddSeconds($ParentTimeoutSec)
    while (-not $nodeProc.WaitForExit(250)) {
      Assert-WfpAndProcessAuditTick $PaperHandle.launched.ProcessId
      if ((Get-Date) -gt $deadline) {
        Stop-Process -Id $launched.ProcessId -Force -ErrorAction SilentlyContinue
        $nodeProc.WaitForExit(15000) | Out-Null
        throw "Node scenario $Scenario exceeded parent timeout ${ParentTimeoutSec}s"
      }
    }
    $exitCode = [int]$nodeProc.ExitCode
  } finally {
    if ($null -ne $nodeProc) { try { $nodeProc.Dispose() } catch { } }
    [Fugu.B243a.JobLauncher]::CloseLaunchedHandles($launched)
  }

  if ($exitCode -ne 0) { throw "Node scenario $Scenario failed with ExitCode=$exitCode" }
  foreach ($freshPath in @($EvidenceJsonPath, ($EvidenceJsonPath + ".cases.json"))) {
    if (-not (Test-Path -LiteralPath $freshPath -PathType Leaf)) { throw "Node scenario $Scenario evidence missing after exit: $freshPath" }
    if ((Get-Item -LiteralPath $freshPath).LastWriteTimeUtc -lt $launchUtc) {
      throw "Node scenario $Scenario stale evidence (mtime < launch time): $freshPath"
    }
  }
  Verify-ScenarioEvidenceAgainstLedger $Scenario $EvidenceJsonPath
  return [ordered]@{
    scenario = $Scenario
    runMjsSha256 = $runMjsSha
    evidencePath = $EvidenceJsonPath
    sidecarPath = ($EvidenceJsonPath + ".cases.json")
    exitCode = $exitCode
  }
}

function Verify-ScenarioEvidenceAgainstLedger([string]$Scenario, [string]$EvidenceJsonPath) {
  if (-not (Test-Path -LiteralPath $EvidenceJsonPath -PathType Leaf)) {
    throw "Evidence JSON missing: $EvidenceJsonPath"
  }
  $ev = (Get-Content -LiteralPath $EvidenceJsonPath -Raw -Encoding UTF8) | ConvertFrom-Json
  # run.mjs parity: pass already requires fuguOrViaErrorCount == 0. newErrorCount is the raw total and includes the known tolerated FuguProposalBridge development-secret ERROR, so it must not gate here.
  if (-not $ev.pass -or [int]$ev.fuguOrViaErrorCount -ne 0) {
    throw "Scenario $Scenario gate failed: pass=$($ev.pass) fuguOrVia=$($ev.fuguOrViaErrorCount) newErrors=$($ev.newErrorCount)"
  }
  $sidecarPath = $EvidenceJsonPath + ".cases.json"
  if (-not (Test-Path -LiteralPath $sidecarPath -PathType Leaf)) {
    throw "Sidecar evidence missing: $sidecarPath"
  }
  $sidecar = (Get-Content -LiteralPath $sidecarPath -Raw -Encoding UTF8) | ConvertFrom-Json
  $ledgerPath = Join-Path $script:LiveTestRoot "scenarios\b243a-expected-cases.json"
  if (-not (Test-Path -LiteralPath $ledgerPath -PathType Leaf)) {
    $ledgerPath = Join-Path $script:LiveTestRoot "b243a-expected-cases.json"
  }
  if (-not (Test-Path -LiteralPath $ledgerPath -PathType Leaf)) {
    throw "Expected cases ledger missing: b243a-expected-cases.json"
  }
  $ledger = (Get-Content -LiteralPath $ledgerPath -Raw -Encoding UTF8) | ConvertFrom-Json
  $scenarioProp = $ledger.scenarios.PSObject.Properties[$Scenario]
  if ($null -eq $scenarioProp) { throw "Ledger missing scenario entry: $Scenario" }
  $requiredCases = @($scenarioProp.Value.requiredCases)
  if ($requiredCases.Count -eq 0) { throw "Ledger has no requiredCases for scenario: $Scenario" }
  if ($null -eq $sidecar.PSObject.Properties["cases"] -or $null -eq $sidecar.cases) {
    throw "Sidecar missing cases object: $sidecarPath"
  }
  $stepsByName = @{}
  foreach ($st in @($ev.steps)) {
    $nm = [string]$st.name
    if ($stepsByName.ContainsKey($nm)) { throw "Duplicate step ID detected in ${Scenario}: $nm" }
    $stepsByName[$nm] = $st
    if (-not $st.pass) { throw "Step failed in ${Scenario}: $nm" }
  }
  foreach ($req in $requiredCases) {
    $caseId = [string]$req.id
    $expectedPass = [bool]$req.expectedPass
    if ([string]::IsNullOrWhiteSpace($caseId)) { throw "Ledger requiredCase with empty id in scenario: $Scenario" }
    if (-not $stepsByName.ContainsKey($caseId)) {
      throw "Missing required case ID in ${Scenario}: $caseId"
    }
    $stepObj = $stepsByName[$caseId]
    if ([bool]$stepObj.pass -ne $expectedPass) {
      throw "Step pass mismatch in ${Scenario}: $caseId pass=$($stepObj.pass) expectedPass=$expectedPass"
    }
    if ([string]::IsNullOrWhiteSpace([string]$stepObj.detail)) {
      throw "Step detail empty in ${Scenario}: $caseId"
    }
    $caseProp = $sidecar.cases.PSObject.Properties[$caseId]
    if ($null -eq $caseProp) {
      throw "Missing sidecar structured record in ${Scenario}: $caseId"
    }
    $caseObj = $caseProp.Value
    if ([bool]$caseObj.pass -ne $expectedPass) {
      throw "Sidecar pass mismatch in ${Scenario}: $caseId pass=$($caseObj.pass) expectedPass=$expectedPass"
    }
    $detailText = ""
    $detailProp = $caseObj.PSObject.Properties["detail"]
    if ($null -ne $detailProp -and -not [string]::IsNullOrWhiteSpace([string]$detailProp.Value)) {
      $detailText = [string]$detailProp.Value
    } else {
      $payloadParts = @()
      foreach ($prop in @($caseObj.PSObject.Properties)) {
        if ($prop.Name -notin @("id", "pass", "recordedAt")) {
          $payloadParts += ($prop.Name + "=" + (ConvertTo-Json -InputObject $prop.Value -Compress -Depth 6))
        }
      }
      $detailText = ($payloadParts -join ";")
    }
    if ([string]::IsNullOrWhiteSpace($detailText) -or $detailText.Trim() -eq "{}" -or $detailText.Trim() -eq "[]") {
      throw "Sidecar detail empty in ${Scenario}: $caseId"
    }
  }
}

function Measure-PerfWindowBundle([string]$StageName, [string]$RconPassword, [int]$PaperPid, [string]$JcmdExe, [int]$RealTimeSec = 60) {
  Start-Sleep -Seconds $RealTimeSec
  $sparkTps = Invoke-SandboxRcon $RconPassword "spark tps" $script:BUDGET_RCON_SINGLE_SEC
  # Paper 26.2 bundled spark 1.10.152 emits no RCON response body for "spark tps"
  # (observed empty raw body); Paper's native /tps returns the same 1m/5m/15m TPS
  # values in a parseable line. Prefer spark when non-empty, otherwise use /tps 1m.
  $tpsCmdOut = Invoke-SandboxRcon $RconPassword "tps" $script:BUDGET_RCON_SINGLE_SEC
  $msptOut = Invoke-SandboxRcon $RconPassword "mspt" $script:BUDGET_RCON_SINGLE_SEC
  # Independent 1,200-tick window via /enchantbridge diag perf
  $perfBefore = ConvertTo-JsonObject (Invoke-SandboxRcon $RconPassword "enchantbridge diag perf" $script:BUDGET_RCON_SINGLE_SEC)
  $targetTick = [long]$perfBefore.current_tick + 1200
  $waitDeadline = (Get-Date).AddSeconds(90)
  $perfAfter = $perfBefore
  while ([long]$perfAfter.current_tick -lt $targetTick) {
    if ((Get-Date) -gt $waitDeadline) { throw "[$StageName] Timed out waiting for 1,200 tick window" }
    Start-Sleep -Milliseconds 500
    $perfAfter = ConvertTo-JsonObject (Invoke-SandboxRcon $RconPassword "enchantbridge diag perf" $script:BUDGET_RCON_SINGLE_SEC)
  }
  $heapOut = ""
  if (Test-Path -LiteralPath $JcmdExe -PathType Leaf) {
    & $JcmdExe $PaperPid GC.run 2>&1 | Out-Null
    & $JcmdExe $PaperPid GC.run 2>&1 | Out-Null
    $heapOut = (@(& $JcmdExe $PaperPid GC.heap_info 2>&1) -join "`n")
  }
  $sparkTps1m = $null
  $sparkTpsSource = ""
  try {
    $parsedSpark = Parse-SparkTps1mValue $sparkTps
    if ($null -ne $parsedSpark) { $sparkTps1m = $parsedSpark; $sparkTpsSource = "spark tps" }
  } catch { }
  if ($null -eq $sparkTps1m) {
    try {
      $parsedTps = Parse-SparkTps1mValue $tpsCmdOut
      if ($null -ne $parsedTps) { $sparkTps1m = $parsedTps; $sparkTpsSource = "paper tps" }
    } catch { }
  }
  $heapUsedBytes = $null
  try { $heapUsedBytes = Parse-JcmdHeapUsedBytes $heapOut } catch { $heapUsedBytes = $null }
  return [ordered]@{
    stage = $StageName
    realTimeWindowSec = $RealTimeSec
    sparkTpsRaw = $sparkTps
    tpsCommandRaw = $tpsCmdOut
    sparkTps1m = $sparkTps1m
    sparkTpsSource = $sparkTpsSource
    msptRaw = $msptOut
    diagPerfBefore = $perfBefore
    diagPerfAfter = $perfAfter
    deltaTicks = ([long]$perfAfter.current_tick - [long]$perfBefore.current_tick)
    heapInfoRaw = $heapOut
    heapUsedBytes = $heapUsedBytes
  }
}

# ---------------------------------------------------------------------------
# Seed Copy & Checkpoint Restore Helpers (FuguMap explicitly excluded)
# ---------------------------------------------------------------------------
function Initialize-ServerDirFromSeed([string]$SeedDir, [string]$DestDir, [string]$ProfileMode) {
  # FuguMediaBridge absence is asserted on the seed BEFORE any copy/deletion.
  $seedPluginsDir = Join-Path $SeedDir "plugins"
  if (Test-Path -LiteralPath $seedPluginsDir -PathType Container) {
    $seedMediaBridge = @(Get-ChildItem -LiteralPath $seedPluginsDir -Force -ErrorAction SilentlyContinue | Where-Object { $_.Name -like "FuguMediaBridge*" })
    if ($seedMediaBridge.Count -ne 0) {
      throw "REFUSAL: FuguMediaBridge present in immutable seed (asserted before copy/deletion): $($seedMediaBridge[0].FullName)"
    }
  }
  if (Test-Path -LiteralPath $DestDir) { Remove-Item -LiteralPath $DestDir -Recurse -Force }
  New-Item -ItemType Directory -Force -Path $DestDir | Out-Null
  # Copy seed excluding FuguMap* to enforce 15 (F-ON) / 14 (F-OFF) JAR invariant
  foreach ($item in @(Get-ChildItem -LiteralPath $SeedDir -Force)) {
    if ($item.Name -eq "seed-manifest.json") { continue }
    Copy-Item -LiteralPath $item.FullName -Destination (Join-Path $DestDir $item.Name) -Recurse -Force
  }
  $pluginsDir = Join-Path $DestDir "plugins"
  New-Item -ItemType Directory -Force -Path $pluginsDir | Out-Null
  foreach ($mapItem in @(Get-ChildItem -LiteralPath $pluginsDir -Filter "FuguMap*" -ErrorAction SilentlyContinue)) {
    Remove-Item -LiteralPath $mapItem.FullName -Recurse -Force
  }
  foreach ($mbItem in @(Get-ChildItem -LiteralPath $pluginsDir -Filter "FuguMediaBridge*" -ErrorAction SilentlyContinue)) {
    Remove-Item -LiteralPath $mbItem.FullName -Recurse -Force
  }
  $qolJarSrc = Get-ChildItem (Join-Path $script:BuildRoot "fugu-qol\libs\FuguQoL*.jar") -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($ProfileMode -eq "S") {
    # Profile S: ONLY FuguQoL.jar (1 JAR, 0 SPI)
    foreach ($j in @(Get-ChildItem -LiteralPath $pluginsDir -Filter "*.jar" -File)) {
      Remove-Item -LiteralPath $j.FullName -Force
    }
    if ($null -eq $qolJarSrc) { throw "Missing built FuguQoL*.jar in $script:BuildRoot\fugu-qol\libs" }
    Copy-Item -LiteralPath $qolJarSrc.FullName -Destination (Join-Path $pluginsDir "FuguQoL.jar") -Force
  } elseif ($ProfileMode -eq "F-ON") {
    if ($null -eq $qolJarSrc) { throw "Missing built FuguQoL*.jar in $script:BuildRoot\fugu-qol\libs" }
    Copy-Item -LiteralPath $qolJarSrc.FullName -Destination (Join-Path $pluginsDir "FuguQoL.jar") -Force
    Apply-DeliveryAndExternalStopConfigs $DestDir
  } elseif ($ProfileMode -eq "F-OFF") {
    foreach ($qj in @(Get-ChildItem -LiteralPath $pluginsDir -Filter "FuguQoL*.jar" -File -ErrorAction SilentlyContinue)) {
      Remove-Item -LiteralPath $qj.FullName -Force
    }
    Apply-DeliveryAndExternalStopConfigs $DestDir
  }
}

function Capture-DirectoryManifest([string]$RootDir) {
  $map = [ordered]@{}
  $baseLen = ([System.IO.Path]::GetFullPath($RootDir).TrimEnd('\', '/')).Length + 1
  foreach ($f in @(Get-ChildItem -LiteralPath $RootDir -Recurse -File | Sort-Object FullName)) {
    $rel = $f.FullName.Substring($baseLen).Replace('\', '/')
    $map[$rel] = [ordered]@{ size = [long]$f.Length; sha256 = (Get-Sha256Hex $f.FullName) }
  }
  return $map
}

# ---------------------------------------------------------------------------
# Main Orchestration (Normal Mode: Step 4-1 .. Step 4-4)
# ---------------------------------------------------------------------------
Initialize-B243aNativeTypes
if (Test-IsProductionOrForbiddenPath $SandboxRoot) { throw "REFUSAL: forbidden SandboxRoot: $SandboxRoot" }
if (Test-IsProductionOrForbiddenPath $EvidenceDir) { throw "REFUSAL: forbidden EvidenceDir: $EvidenceDir" }
Assert-NoReparsePointOnPath $SandboxRoot
Assert-NoReparsePointOnPath $EvidenceDir
$manifestPath = Assert-ValidImmutableSeedDir $PaperSeedDir $SandboxRoot
$seedProof = Test-SeedManifestIntegrity $PaperSeedDir $manifestPath

New-Item -ItemType Directory -Force -Path $SandboxRoot | Out-Null
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
Assert-NoReparsePointOnPath $SandboxRoot
Assert-NoReparsePointOnPath $EvidenceDir
if (Test-IsProductionOrForbiddenPath $SandboxRoot) { throw "REFUSAL: forbidden SandboxRoot after create: $SandboxRoot" }
if (Test-IsProductionOrForbiddenPath $EvidenceDir) { throw "REFUSAL: forbidden EvidenceDir after create: $EvidenceDir" }

# 2-stage OS exclusive locks (0s fail-fast)
$portsLockPath = Join-Path $env:LOCALAPPDATA "fugu-verify\locks\ports-1127-25579.lock"
$runLockPath = Join-Path $SandboxRoot ".b243a-run.lock"
$portsLock = $null
$runLock = $null
$helperProc = $null
$stopEventName = "Local\FuguB243aIsoStop-$RunId"
$probeDropEventName = "Local\FuguB243aProbeDrop-$RunId"
$egressProof = $null
$probeDenyPort = 49127
$probeAllowPort = 49128
$runDir = Join-Path $SandboxRoot "runs\$RunId"
$script:HelperHeartbeatPath = Join-Path $runDir "helper-heartbeat.json"

try {
  $portsLock = Acquire-ExclusiveFileLock $portsLockPath
  $runLock = Acquire-ExclusiveFileLock $runLockPath
  New-Item -ItemType Directory -Force -Path (Join-Path $runDir "tmp") | Out-Null
  New-Item -ItemType Directory -Force -Path (Join-Path $runDir "logs") | Out-Null

  # Copy isolated JDK and Node binaries into sandbox
  $isoJdkDir = Join-Path $SandboxRoot "runtime-jdk"
  $isoNodeDir = Join-Path $SandboxRoot "runtime-node"
  $isoJavaExe = Join-Path $isoJdkDir "bin\java.exe"
  $isoJcmdExe = Join-Path $isoJdkDir "bin\jcmd.exe"
  $isoNodeExe = Join-Path $isoNodeDir "node.exe"
  if (-not (Test-Path -LiteralPath $isoJavaExe)) {
    Copy-Item -LiteralPath $script:JavaHome -Destination $isoJdkDir -Recurse -Force
  }
  if (-not (Test-Path -LiteralPath $isoNodeExe)) {
    $srcNode = (Get-Command node.exe -ErrorAction Stop).Source
    New-Item -ItemType Directory -Force -Path $isoNodeDir | Out-Null
    Copy-Item -LiteralPath $srcNode -Destination $isoNodeExe -Force
  }

  # Prepare hosts.sandbox and sandbox-dns-guard.mjs
  $hostsFile = Join-Path $runDir "hosts.sandbox"
  Write-Utf8NoBom $hostsFile "127.0.0.1 localhost`n::1 localhost`n"
  $dnsGuardSrc = Join-Path $script:LiveTestRoot "sandbox-dns-guard.mjs"
  if (-not (Test-Path -LiteralPath $dnsGuardSrc -PathType Leaf)) { throw "Missing $dnsGuardSrc" }
  $dnsGuardDst = Join-Path $runDir "sandbox-dns-guard.mjs"
  Copy-Item -LiteralPath $dnsGuardSrc -Destination $dnsGuardDst -Force

  # Launch single UAC-elevated -IsolationHelper
  $helperReadyFile = Join-Path $runDir "helper-ready.txt"
  $helperProofFile = Join-Path $runDir "helper-proof.json"
  $helperStatusFile = Join-Path $runDir "helper-status.json"
  $probeDroppedFile = Join-Path $runDir "probe-dropped.txt"
  $helperArgs = @(
    "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", ('"' + $PSCommandPath + '"'),
    "-IsolationHelper", "-RunId", $RunId, "-ParentPid", [string]$PID,
    "-IsolatedJavaExe", ('"' + $isoJavaExe + '"'), "-IsolatedNodeExe", ('"' + $isoNodeExe + '"'),
    "-HelperReadyFile", ('"' + $helperReadyFile + '"'), "-HelperProofFile", ('"' + $helperProofFile + '"'),
    "-HelperStatusFile", ('"' + $helperStatusFile + '"'),
    "-ProbeAllowPort", [string]$probeAllowPort,
    "-ProbeAllowDropEvent", $probeDropEventName,
    "-ProbeAllowDroppedFile", ('"' + $probeDroppedFile + '"')
  )
  $helperProc = Start-Process -FilePath "powershell.exe" -ArgumentList $helperArgs -Verb RunAs -PassThru
  $hDeadline = (Get-Date).AddSeconds(45)
  while (-not (Test-Path -LiteralPath $helperReadyFile)) {
    if ($helperProc.HasExited) {
      $earlyDetail = ""
      if (Test-Path -LiteralPath $helperStatusFile -PathType Leaf) {
        try {
          $earlyStatus = (Get-Content -LiteralPath $helperStatusFile -Raw -Encoding UTF8) | ConvertFrom-Json
          if ($null -ne $earlyStatus.PSObject.Properties["helperError"]) { $earlyDetail = " error=" + [string]$earlyStatus.helperError }
        } catch { }
      }
      throw "IsolationHelper exited early with code=$($helperProc.ExitCode)$earlyDetail"
    }
    if ((Get-Date) -gt $hDeadline) { throw "Timed out waiting for IsolationHelper ready" }
    Start-Sleep -Milliseconds 200
  }

  # Physical non-egress negative control proof BEFORE booting Paper or Node
  $egressProof = Invoke-PhysicalNonEgressProof $runDir $isoJavaExe $isoNodeExe $hostsFile $dnsGuardDst $probeDenyPort $probeAllowPort $probeDropEventName $probeDroppedFile $helperProofFile
  Write-JsonFile (Join-Path $EvidenceDir "egress-block-proof.json") $egressProof

  $attestationLog = New-Object System.Collections.Generic.List[object]
  $perfComparison = [ordered]@{ utc = [DateTime]::UtcNow.ToString("o"); idle = [ordered]@{}; loaded = [ordered]@{}; qolInternalMetrics = $null }

  # =========================================================================
  # Step 4-1: Profile S (FuguQoL.jar ONLY, Via=0, 0 bots, SPI=0)
  # =========================================================================
  $srvS = Join-Path $runDir "server-profile-s"
  Initialize-ServerDirFromSeed $PaperSeedDir $srvS "S"
  $rconPwS = New-RandomHex256
  $paperS = Start-SandboxPaper "profile-s" $srvS $isoJavaExe $hostsFile $rconPwS $false "" $runDir "S"
  try {
    $idS = Verify-DiagIdentityAndSpiMatrix "profile-s" $rconPwS $paperS.expectedOwnership "S"
    $inspectOut = Invoke-SandboxRcon $rconPwS "qol inspectstick" $script:BUDGET_RCON_SINGLE_SEC
    $dragonOut = Invoke-SandboxRcon $rconPwS "qol dragon status" $script:BUDGET_RCON_SINGLE_SEC
    [void](Write-ProfileInventorySnapshot "S" $srvS $idS $true 1)
    [void]$attestationLog.Add([ordered]@{ stage = "S"; ownership = $paperS.expectedOwnership; rconSha256 = $paperS.rconPasswordSha256; inspectStick = $inspectOut; dragonStatus = $dragonOut })
  } finally {
    Stop-SandboxPaper $paperS $rconPwS $false
  }

  # =========================================================================
  # Step 4-2 & 4-2b: Profile F pure deploy ON1 -> OFF -> ON2 (Via=0, companion-required=true)
  # =========================================================================
  $srvF = Join-Path $runDir "server-profile-f"
  Initialize-ServerDirFromSeed $PaperSeedDir $srvF "F-ON"
  # F-ON1 + 60s + 1,200t + 10m soak
  $rconPwOn1 = New-RandomHex256
  $paperOn1 = Start-SandboxPaper "F-ON1" $srvF $isoJavaExe $hostsFile $rconPwOn1 $false "" $runDir "F-ON"
  try {
    $idOn1 = Verify-DiagIdentityAndSpiMatrix "F-ON1" $rconPwOn1 $paperOn1.expectedOwnership "F-ON"
    [void](Write-ProfileInventorySnapshot "F-ON1" $srvF $idOn1 $true 15)
    $perfOn1 = Measure-PerfWindowBundle "F-ON1-idle" $rconPwOn1 $paperOn1.launched.ProcessId $isoJcmdExe 60
    $soakStartHeap = Measure-HeapProbe $paperOn1.launched.ProcessId $isoJcmdExe
    # 10-minute soak (600s) with 250ms WFP/child audit
    $soakEnd = (Get-Date).AddSeconds(600)
    while ((Get-Date) -lt $soakEnd) {
      Assert-WfpAndProcessAuditTick $paperOn1.launched.ProcessId
      Start-Sleep -Milliseconds 250
    }
    $soakEndHeap = Measure-HeapProbe $paperOn1.launched.ProcessId $isoJcmdExe
    $soakAfter = Measure-PerfWindowBundle "F-ON1-soak-end" $rconPwOn1 $paperOn1.launched.ProcessId $isoJcmdExe 5
    $perfComparison.idle["F-ON1"] = [ordered]@{ baseline = $perfOn1; soakStartHeap = $soakStartHeap; soakEndHeap = $soakEndHeap; soakEnd = $soakAfter }
    [void]$attestationLog.Add([ordered]@{ stage = "F-ON1"; ownership = $paperOn1.expectedOwnership; rconSha256 = $paperOn1.rconPasswordSha256 })
  } finally {
    Stop-SandboxPaper $paperOn1 $rconPwOn1 $false
  }

  # F-OFF (remove FuguQoL.jar only -> 14 JARs, SPI 21 ready + 1 NOT_INSTALLED)
  Remove-Item -LiteralPath (Join-Path $srvF "plugins\FuguQoL.jar") -Force
  $rconPwOff = New-RandomHex256
  $paperOff = Start-SandboxPaper "F-OFF" $srvF $isoJavaExe $hostsFile $rconPwOff $false "" $runDir "F-OFF"
  try {
    $idOff = Verify-DiagIdentityAndSpiMatrix "F-OFF" $rconPwOff $paperOff.expectedOwnership "F-OFF"
    [void](Write-ProfileInventorySnapshot "F-OFF" $srvF $idOff $true 14)
    $perfComparison.idle["F-OFF"] = Measure-PerfWindowBundle "F-OFF-idle" $rconPwOff $paperOff.launched.ProcessId $isoJcmdExe 60
    [void](Assert-PerfPairGate $perfComparison $perfOn1 $perfComparison.idle["F-OFF"] "idle" $soakEndHeap $soakStartHeap.heapUsedBytes)
    [void]$attestationLog.Add([ordered]@{ stage = "F-OFF"; ownership = $paperOff.expectedOwnership; rconSha256 = $paperOff.rconPasswordSha256 })
  } finally {
    Stop-SandboxPaper $paperOff $rconPwOff $false
  }

  # F-ON2 (restore FuguQoL.jar -> verify boot_gen progression)
  $qolJarBuilt = Get-ChildItem (Join-Path $script:BuildRoot "fugu-qol\libs\FuguQoL*.jar") | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  Copy-Item -LiteralPath $qolJarBuilt.FullName -Destination (Join-Path $srvF "plugins\FuguQoL.jar") -Force
  $rconPwOn2 = New-RandomHex256
  $paperOn2 = Start-SandboxPaper "F-ON2" $srvF $isoJavaExe $hostsFile $rconPwOn2 $false "" $runDir "F-ON"
  try {
    $idOn2 = Verify-DiagIdentityAndSpiMatrix "F-ON2" $rconPwOn2 $paperOn2.expectedOwnership "F-ON"
    [void](Write-ProfileInventorySnapshot "F-ON2" $srvF $idOn2 $true 15)
    if ([long]$paperOn2.expectedOwnership.qol.boot_gen -ne 2) { throw "F-ON2 expected qol boot_gen=2, got $($paperOn2.expectedOwnership.qol.boot_gen)" }
    if ([long]$paperOn2.expectedOwnership.enchant.boot_gen -ne 3) { throw "F-ON2 expected enchant boot_gen=3, got $($paperOn2.expectedOwnership.enchant.boot_gen)" }
    # Incremental check relative to F-ON1: QoL boots only in F-ON phases (+1), EnchantBridge boots in every phase (+2).
    if ([long]$paperOn2.expectedOwnership.qol.boot_gen -ne [long]$idOn1.qolIdentity.boot_gen + 1) { throw "F-ON2 qol boot_gen increment vs F-ON1 mismatch" }
    if ([long]$paperOn2.expectedOwnership.enchant.boot_gen -ne [long]$idOn1.enchantIdentity.boot_gen + 2) { throw "F-ON2 enchant boot_gen increment vs F-ON1 mismatch" }
    [void]$attestationLog.Add([ordered]@{ stage = "F-ON2"; ownership = $paperOn2.expectedOwnership; rconSha256 = $paperOn2.rconPasswordSha256 })
  } finally {
    Stop-SandboxPaper $paperOn2 $rconPwOn2 $false
  }

  # =========================================================================
  # Step 4-3: Comparison B + 2x b243a-qol + Q-22 restart claim + OP isolated
  # =========================================================================
  # Comparison B: b243a-load-baseline on F-ON (17 JARs) and F-OFF (16 JARs)
  foreach ($mode in @("F-ON", "F-OFF")) {
    $srvLoad = Join-Path $runDir "server-load-$mode"
    Initialize-ServerDirFromSeed $PaperSeedDir $srvLoad $mode
    $compat = Enable-Exception2Compat $srvLoad (Join-Path $runDir "bak-load-$mode")
    $rconPw = New-RandomHex256
    $paper = Start-SandboxPaper "load-$mode" $srvLoad $isoJavaExe $hostsFile $rconPw $true "" $runDir $mode
    try {
      $idL = Verify-DiagIdentityAndSpiMatrix "load-$mode" $rconPw $paper.expectedOwnership $mode
      $expJars = if ($mode -eq "F-ON") { 17 } else { 16 }
      [void](Write-ProfileInventorySnapshot "step4-3-load-$mode" $srvLoad $idL $false $expJars)
      $evPath = Join-Path $EvidenceDir "load-baseline-$mode.json"
      $nodeRes = Invoke-IsolatedNodeScenario "b243a-load-baseline" $evPath $paper $rconPw $srvLoad $runDir $isoNodeExe $dnsGuardDst $script:BUDGET_LOAD_PARENT_SEC
      $perfComparison.loaded[$mode] = [ordered]@{ node = $nodeRes; perf = (Measure-PerfWindowBundle "load-$mode-after" $rconPw $paper.launched.ProcessId $isoJcmdExe 5) }
    } finally {
      Stop-SandboxPaper $paper $rconPw $false
      [void](Disable-Exception2Compat $srvLoad $compat)
    }
  }

  [void](Assert-PerfPairGate $perfComparison $perfComparison.loaded["F-ON"].perf $perfComparison.loaded["F-OFF"].perf "loaded" $null)
  # Functional 2-Bot consecutive PASS (run1 & run2) + Q-22 restart claim
  $srvRun2 = ""
  foreach ($runIdx in @(1, 2)) {
    $srvFunc = Join-Path $runDir "server-qol-run$runIdx"
    Initialize-ServerDirFromSeed $PaperSeedDir $srvFunc "F-ON"
    $compat = Enable-Exception2Compat $srvFunc (Join-Path $runDir "bak-qol-run$runIdx")
    $rconPw = New-RandomHex256
    $paper = Start-SandboxPaper "qol-run$runIdx" $srvFunc $isoJavaExe $hostsFile $rconPw $true "" $runDir "F-ON"
    try {
      $idR = Verify-DiagIdentityAndSpiMatrix "qol-run$runIdx" $rconPw $paper.expectedOwnership "F-ON"
      [void](Write-ProfileInventorySnapshot "step4-3-run$runIdx" $srvFunc $idR $false 17)
      $evPath = Join-Path $EvidenceDir "03-live-2bot-run$runIdx.json"
      [void](Invoke-IsolatedNodeScenario "b243a-qol" $evPath $paper $rconPw $srvFunc $runDir $isoNodeExe $dnsGuardDst $script:BUDGET_FUNC_PARENT_SEC)
      $metricsSaved = Save-QolDiagMetricsEvidence $rconPw "qol-run$runIdx" (Join-Path $EvidenceDir "qol-diag-metrics-run$runIdx.json")
      $perfComparison["qolInternalMetricsRun$runIdx"] = $metricsSaved.metrics
      $perfComparison.qolInternalMetrics = $metricsSaved.metrics
    } finally {
      Stop-SandboxPaper $paper $rconPw $false
      [void](Disable-Exception2Compat $srvFunc $compat)
    }
    if ($runIdx -eq 2) { $srvRun2 = $srvFunc }
  }
  Write-JsonFile (Join-Path $EvidenceDir "perf-baseline-comparison.json") $perfComparison

  # Q-22 normal restart Stage A unlock + b243a-q22-claim
  $compatClaim = Enable-Exception2Compat $srvRun2 (Join-Path $runDir "bak-q22-claim")
  $rconPwClaim = New-RandomHex256
  $paperClaim = Start-SandboxPaper "q22-claim" $srvRun2 $isoJavaExe $hostsFile $rconPwClaim $true "" $runDir "F-ON"
  try {
    $idC = Verify-DiagIdentityAndSpiMatrix "q22-claim" $rconPwClaim $paperClaim.expectedOwnership "F-ON"
    [void](Write-ProfileInventorySnapshot "step4-3-q22-claim" $srvRun2 $idC $false 17)
    $evClaim = Join-Path $EvidenceDir "03-live-q22-restart-claim.json"
    [void](Invoke-IsolatedNodeScenario "b243a-q22-claim" $evClaim $paperClaim $rconPwClaim $srvRun2 $runDir $isoNodeExe $dnsGuardDst $script:BUDGET_SHORT_PARENT_SEC)
  } finally {
    Stop-SandboxPaper $paperClaim $rconPwClaim $false
    [void](Disable-Exception2Compat $srvRun2 $compatClaim)
  }

  # OP-isolated run (fugubot3 ONLY in ops.json, restored byte-for-byte on exit)
  $srvOp = Join-Path $runDir "server-qol-op"
  Initialize-ServerDirFromSeed $PaperSeedDir $srvOp "F-ON"
  $opsPathOp = Join-Path $srvOp "ops.json"
  if (-not (Test-Path -LiteralPath $opsPathOp)) { Write-Utf8NoBom $opsPathOp "[]`n" }
  $opsOrigSha = Get-Sha256Hex $opsPathOp
  $opsBackup = Join-Path $runDir "ops-op-orig.json"
  Copy-Item -LiteralPath $opsPathOp -Destination $opsBackup -Force
  $fugubot3Uuid = Get-OfflinePlayerUuid "fugubot3"
  $opsJsonText = ConvertTo-Json -InputObject @([ordered]@{ uuid = $fugubot3Uuid; name = "fugubot3"; level = 4; bypassesPlayerLimit = $false }) -Depth 10
  Write-Utf8NoBom $opsPathOp ($opsJsonText + "`n")
  $compatOp = Enable-Exception2Compat $srvOp (Join-Path $runDir "bak-qol-op")
  $rconPwOp = New-RandomHex256
  $paperOp = Start-SandboxPaper "qol-op" $srvOp $isoJavaExe $hostsFile $rconPwOp $true "fugubot3" $runDir "F-ON"
  try {
    $idOp = Verify-DiagIdentityAndSpiMatrix "qol-op" $rconPwOp $paperOp.expectedOwnership "F-ON"
    [void](Write-ProfileInventorySnapshot "step4-3-op-isolated" $srvOp $idOp $false 17)
    $evOp = Join-Path $EvidenceDir "03-live-op-isolated.json"
    [void](Invoke-IsolatedNodeScenario "b243a-qol-op" $evOp $paperOp $rconPwOp $srvOp $runDir $isoNodeExe $dnsGuardDst $script:BUDGET_FUNC_PARENT_SEC)
  } finally {
    Stop-SandboxPaper $paperOp $rconPwOp $false
    [void](Disable-Exception2Compat $srvOp $compatOp)
    Copy-Item -LiteralPath $opsBackup -Destination $opsPathOp -Force
    if ((Get-Sha256Hex $opsPathOp) -ne $opsOrigSha) { throw "REFUSAL: ops.json restore SHA-256 mismatch after OP-isolated run" }
    Write-JsonFile (Join-Path $EvidenceDir "op-audit.json") ([ordered]@{
      utc = [DateTime]::UtcNow.ToString("o")
      isolatedOpBot = "fugubot3"
      isolatedOpUuid = $fugubot3Uuid
      humanOpsPresent = 0
      opsOrigSha256 = $opsOrigSha
      opsRestoredSha256 = (Get-Sha256Hex $opsPathOp)
      restoredByteMatch = $true
    })
  }

  # =========================================================================
  # Step 4-4: Evidence 1-A + Evidence 1-B + Evidence 2
  # Evidence 2 checkpoint is taken from the real post-1A/1B server dir below
  # (fully stopped, occupancy confirmed), not from the seed.
  # =========================================================================
  $startNodeDriverAsync = {
    param([string]$ScenName, [string]$EvPath, $PaperH, [string]$RconPw, [string]$SrvDir)
    $rm = Join-Path $script:LiveTestRoot "run.mjs"
    $null = Assert-RunMjsSha256Pin $rm $ExpectedRunMjsSha256
    Write-JsonFile (Join-Path (Split-Path -Parent $EvPath) "expected-ownership.json") $PaperH.expectedOwnership
    $pDir = Join-Path $runDir "profiles-$ScenName"
    New-Item -ItemType Directory -Force -Path $pDir | Out-Null
    $tDir = Join-Path $runDir "tmp"
    $ed = New-Object "System.Collections.Generic.Dictionary[string,string]"
    $ed["FUGU_RCON_HOST"] = "127.0.0.1"
    $ed["FUGU_RCON_PORT"] = [string]$script:RCON_PORT
    $ed["FUGU_RCON_PASSWORD"] = $RconPw
    $ed["FUGU_MC_HOST"] = "127.0.0.1"
    $ed["FUGU_MC_PORT"] = [string]$script:SERVER_PORT
    $ed["FUGU_PROFILES"] = $pDir
    $ed["FUGU_LOG"] = $PaperH.latestLog
    $ed["FUGU_LOG_OFFSET"] = [string]$PaperH.logOffset
    $ed["FUGU_EVIDENCE"] = $EvPath
    $ed["FUGU_KEEP_SERVER"] = "0"
    $ed["FUGU_NO_SHOTS"] = "1"
    $ed["FUGU_SERVER"] = $SrvDir
    $ed["SystemRoot"] = $env:SystemRoot
    $ed["TEMP"] = $tDir
    $ed["TMP"] = $tDir
    Assert-CleanNodeEnvKeySet $ed
    $nOut = Join-Path $runDir "logs\node-driver-$ScenName.out.log"
    $nErr = Join-Path $runDir "logs\node-driver-$ScenName.err.log"
    $dnsGuardUrl = ConvertTo-FileUrl $dnsGuardDst
    return [Fugu.B243a.JobLauncher]::StartInLockedJob($isoNodeExe, "--import `"$dnsGuardUrl`" `"$rm`" $ScenName", $script:LiveTestRoot, $ed, $nOut, $nErr)
  }
  $stopNodeDriver = {
    param($LaunchedNode)
    if ($null -eq $LaunchedNode) { return }
    try {
      $np = Get-Process -Id $LaunchedNode.ProcessId -ErrorAction SilentlyContinue
      if ($null -ne $np -and -not $np.HasExited) { Stop-Process -Id $LaunchedNode.ProcessId -Force -ErrorAction SilentlyContinue }
    } finally {
      [Fugu.B243a.JobLauncher]::CloseLaunchedHandles($LaunchedNode)
    }
  }

  # --- Evidence 1-A: Asset Operation Crash Isolation (max 2 attempts, HOLD on miss) ---
  $srv1a = Join-Path $runDir "server-crash-1a"
  $crash1aDone = $false
  $crash1aRecord = $null
  $crash1aAttempts = @()
  $evidence1aPath = Join-Path $EvidenceDir "01a-crash-asset-isolation.json"
  for ($attempt = 1; $attempt -le 2; $attempt++) {
    Initialize-ServerDirFromSeed $PaperSeedDir $srv1a "F-ON"
    $compat1a = Enable-Exception2Compat $srv1a (Join-Path $runDir "bak-1a-$attempt")
    $rcon1a = New-RandomHex256
    $paper1a = Start-SandboxPaper "crash-1a-$attempt" $srv1a $isoJavaExe $hostsFile $rcon1a $true "" $runDir "F-ON"
    $watchRes = $null
    $nodeDrv1a = $null
    try {
      $needles1a = @("[QOL-LIFECYCLE] op=LOADER_BREAK", "[QOL-LIFECYCLE] op=CONCRETE_MIX")
      $ev1aTmp = Join-Path $runDir "crash-1a-node-$attempt.json"
      $nodeDrv1a = & $startNodeDriverAsync "b243a-qol" $ev1aTmp $paper1a $rcon1a $srv1a
      $watchRes = [Fugu.B243a.LogKillWatcher]::WatchAndKillOnMatch($paper1a.latestLog, $paper1a.logOffset, $needles1a, $paper1a.launched.ProcessId, $paper1a.launched.StartTimeUtcMs, 90000)
    } finally {
      & $stopNodeDriver $nodeDrv1a
      Stop-SandboxPaper $paper1a $rcon1a $true
      [void](Disable-Exception2Compat $srv1a $compat1a)
    }
    $attemptRecord1a = [ordered]@{
      utc = [DateTime]::UtcNow.ToString("o")
      attempt = $attempt
      matched = ($null -ne $watchRes -and $watchRes.Matched)
      killedTarget = ($null -ne $watchRes -and $watchRes.KilledTarget)
      triggerLine = $(if ($null -ne $watchRes) { $watchRes.MatchedLine } else { "" })
      detectToKillMs = $(if ($null -ne $watchRes) { $watchRes.DetectToKillMs } else { -1.0 })
      confirmed = $false
      reason = "trigger not matched/killed"
    }
    if ($attemptRecord1a.matched -and $attemptRecord1a.killedTarget) {
      $rcon1aPost = New-RandomHex256
      $paper1aPost = Start-SandboxPaper "crash-1a-post-$attempt" $srv1a $isoJavaExe $hostsFile $rcon1aPost $false "" $runDir "F-ON"
      $metricsRaw1a = ""
      try {
        $id1aPost = Verify-DiagIdentityAndSpiMatrix "crash-1a-post" $rcon1aPost $paper1aPost.expectedOwnership "F-ON"
        $attemptRecord1a["postRestartIdentity"] = $id1aPost
        $metricsRaw1a = Invoke-SandboxRcon $rcon1aPost "qol diag metrics" $script:BUDGET_RCON_SINGLE_SEC
        $attemptRecord1a["postRestartMetricsRaw"] = $metricsRaw1a
        try {
          $attemptRecord1a["postRestartMetrics"] = ConvertTo-JsonObject $metricsRaw1a
        } catch {
          $attemptRecord1a["postRestartMetricsParseError"] = $_.Exception.Message
        }
      } finally {
        Stop-SandboxPaper $paper1aPost $rcon1aPost $false
      }
      # Primary-fact check after the post-restart server is fully stopped:
      # previous_clean_shutdown==0 (metrics if present, else QoL runtime_meta
      # previous boot row) plus an isolation state in QoL DB.
      $prevCleanDetected = $false
      $prevCleanSource = ""
      $metricsPrevClean = $null
      if ($attemptRecord1a.Contains("postRestartMetrics") -and $null -ne $attemptRecord1a["postRestartMetrics"]) {
        $metricsPrevClean = Get-PropValue $attemptRecord1a["postRestartMetrics"] "previous_clean_shutdown"
      }
      $qolDb1a = Join-Path $srv1a "plugins\FuguQoL\qol.db"
      $probe1a = Invoke-SqliteReadOnlyTableDump $qolDb1a $srv1a $runDir "1a-$attempt" "runtime_meta;qol_ops;pending_loader_returns;chunk_loaders" $isoJavaExe
      $attemptRecord1a["qolDbProbeTables"] = @($probe1a.tables.Keys)
      $attemptRecord1a["qolDbProbeSqliteJar"] = $probe1a.sqliteJar
      if ($null -ne $metricsPrevClean) {
        $prevCleanSource = "qol diag metrics.previous_clean_shutdown"
        if ([long]$metricsPrevClean -eq 0) { $prevCleanDetected = $true }
      } else {
        $prevCleanSource = "qol.db runtime_meta previous boot row clean_shutdown"
        $postBootGen1a = [long]$paper1aPost.expectedOwnership.qol.boot_gen
        $attemptRecord1a["previousBootGen"] = $postBootGen1a - 1
        $prevRows1a = @($probe1a.tables["runtime_meta"] | Where-Object { [long]$_["boot_gen"] -eq ($postBootGen1a - 1) -and [long]$_["clean_shutdown"] -eq 0 })
        if ($prevRows1a.Count -ge 1) { $prevCleanDetected = $true }
      }
      $isolationHits = @()
      foreach ($opRow1a in @($probe1a.tables["qol_ops"])) {
        if ($opRow1a["status"] -eq "REVIEW_REQUIRED") { $isolationHits += "qol_ops:REVIEW_REQUIRED" }
      }
      foreach ($retRow1a in @($probe1a.tables["pending_loader_returns"])) {
        if ($retRow1a["status"] -in @("LOCKED_PENDING_WORLD_SAVE", "REVIEW_REQUIRED")) { $isolationHits += ("pending_loader_returns:" + $retRow1a["status"]) }
      }
      foreach ($loaderRow1a in @($probe1a.tables["chunk_loaders"])) {
        if ($loaderRow1a["status"] -eq "REVIEW_REQUIRED") { $isolationHits += "chunk_loaders:REVIEW_REQUIRED" }
      }
      if ($metricsRaw1a -match "REVIEW_REQUIRED|LOCKED_PENDING_WORLD_SAVE") { $isolationHits += "diag_metrics_token" }
      $isolationConfirmed = ($isolationHits.Count -gt 0)
      $attemptRecord1a["previousCleanShutdownZeroDetected"] = $prevCleanDetected
      $attemptRecord1a["previousCleanShutdownSource"] = $prevCleanSource
      $attemptRecord1a["isolationConfirmed"] = $isolationConfirmed
      $attemptRecord1a["isolationHits"] = @($isolationHits)
      if ($prevCleanDetected -and $isolationConfirmed) {
        $attemptRecord1a["confirmed"] = $true
        $attemptRecord1a["reason"] = "previous_clean_shutdown==0 and isolation state confirmed"
      } else {
        $attemptRecord1a["reason"] = "previous_clean_shutdown==0 and/or isolation state (REVIEW_REQUIRED/LOCKED_PENDING_WORLD_SAVE) not confirmed"
      }
    }
    $crash1aAttempts += $attemptRecord1a
    $crash1aRecord = $attemptRecord1a
    try {
      Write-JsonFile $evidence1aPath ([ordered]@{
        utc = [DateTime]::UtcNow.ToString("o")
        confirmed = [bool]$attemptRecord1a["confirmed"]
        attempts = @($crash1aAttempts)
        latest = $attemptRecord1a
      })
    } catch { }
    if ([bool]$attemptRecord1a["confirmed"]) {
      $crash1aDone = $true
      break
    }
  }
  if (-not $crash1aDone) { throw "HOLD: Step 4-4 Evidence 1-A not confirmed within 2 attempts (partial evidence saved: $evidence1aPath; substitution forbidden)" }
  Write-JsonFile $evidence1aPath $crash1aRecord

  # --- Evidence 1-B: Q-16 DRAGON_PAYOUT DISPATCHING Crash Isolation (max 3 attempts, 1ms watcher, HOLD on miss) ---
  $srv1b = Join-Path $runDir "server-crash-1b"
  $crash1bDone = $false
  $crash1bRecord = $null
  $crash1bAttempts = @()
  $evidence1bPath = Join-Path $EvidenceDir "01b-crash-dragon-payout-isolation.json"
  for ($attempt = 1; $attempt -le 3; $attempt++) {
    Initialize-ServerDirFromSeed $PaperSeedDir $srv1b "F-ON"
    $compat1b = Enable-Exception2Compat $srv1b (Join-Path $runDir "bak-1b-$attempt")
    $rcon1b = New-RandomHex256
    $paper1b = Start-SandboxPaper "crash-1b-$attempt" $srv1b $isoJavaExe $hostsFile $rcon1b $true "" $runDir "F-ON"
    $watchRes = $null
    $nodeDrv1b = $null
    try {
      $needles1b = @("[QOL-LIFECYCLE] op=DRAGON_PAYOUT state=DISPATCHING")
      $ev1bTmp = Join-Path $runDir "crash-1b-node-$attempt.json"
      $nodeDrv1b = & $startNodeDriverAsync "b243a-dragon-kill" $ev1bTmp $paper1b $rcon1b $srv1b
      $watchRes = [Fugu.B243a.LogKillWatcher]::WatchAndKillOnMatch($paper1b.latestLog, $paper1b.logOffset, $needles1b, $paper1b.launched.ProcessId, $paper1b.launched.StartTimeUtcMs, 180000)
    } finally {
      & $stopNodeDriver $nodeDrv1b
      Stop-SandboxPaper $paper1b $rcon1b $true
      [void](Disable-Exception2Compat $srv1b $compat1b)
    }
    $attemptRecord1b = [ordered]@{
      utc = [DateTime]::UtcNow.ToString("o")
      attempt = $attempt
      matched = ($null -ne $watchRes -and $watchRes.Matched)
      killedTarget = ($null -ne $watchRes -and $watchRes.KilledTarget)
      triggerLine = $(if ($null -ne $watchRes) { $watchRes.MatchedLine } else { "" })
      detectToKillMs = $(if ($null -ne $watchRes) { $watchRes.DetectToKillMs } else { -1.0 })
      within50msTarget = ($null -ne $watchRes -and $watchRes.DetectToKillMs -le 50.0)
      confirmed = $false
      reason = "trigger not matched/killed"
    }
    if ($attemptRecord1b.matched -and $attemptRecord1b.killedTarget) {
      $opIdTrigger = ""
      if ($watchRes.MatchedLine -match "op_id=([^\s]+)") { $opIdTrigger = $matches[1] }
      $attemptRecord1b["opIdTriggerLine"] = $opIdTrigger
      $resolveConfirmed1b = $false
      $rcon1bPost = New-RandomHex256
      $paper1bPost = Start-SandboxPaper "crash-1b-post-$attempt" $srv1b $isoJavaExe $hostsFile $rcon1bPost $false "" $runDir "F-ON"
      try {
        $id1bPost = Verify-DiagIdentityAndSpiMatrix "crash-1b-post" $rcon1bPost $paper1bPost.expectedOwnership "F-ON"
        $attemptRecord1b["postRestartIdentity"] = $id1bPost
        $dragonRaw1b = Invoke-SandboxRcon $rcon1bPost "qol dragon status" $script:BUDGET_RCON_SINGLE_SEC
        $attemptRecord1b["dragonStatusRaw"] = $dragonRaw1b
        $dragonObj1b = $null
        try { $dragonObj1b = ConvertTo-JsonObject $dragonRaw1b } catch { $attemptRecord1b["dragonStatusParseError"] = $_.Exception.Message }
        $opId1b = ""
        $opStatus1b = ""
        if ($null -ne $dragonObj1b) {
          $attemptRecord1b["dragonStatus"] = $dragonObj1b
          $pendingVal1b = Get-PropValue $dragonObj1b "pending_ops"
          $pending1b = @()
          if ($null -ne $pendingVal1b) { $pending1b = @($pendingVal1b) }
          foreach ($pendingEntry1b in $pending1b) {
            $entryOp1b = [string](Get-PropValue $pendingEntry1b "op_id")
            if (-not [string]::IsNullOrWhiteSpace($opIdTrigger) -and $entryOp1b -eq $opIdTrigger) {
              $opId1b = $entryOp1b
              $opStatus1b = [string](Get-PropValue $pendingEntry1b "status")
            }
          }
          if ([string]::IsNullOrWhiteSpace($opId1b) -and $pending1b.Count -eq 1) {
            $opId1b = [string](Get-PropValue $pending1b[0] "op_id")
            $opStatus1b = [string](Get-PropValue $pending1b[0] "status")
          }
          if ([string]::IsNullOrWhiteSpace($opId1b)) {
            $latestOp1b = [string](Get-PropValue $dragonObj1b "latest_op_id")
            $latestStatus1b = [string](Get-PropValue $dragonObj1b "status")
            if (-not [string]::IsNullOrWhiteSpace($latestOp1b) -and $latestStatus1b -eq "UNKNOWN_NEEDS_REVIEW") {
              $opId1b = $latestOp1b
              $opStatus1b = $latestStatus1b
            }
          }
        }
        $attemptRecord1b["opId"] = $opId1b
        $attemptRecord1b["opStatus"] = $opStatus1b
        if ([string]::IsNullOrWhiteSpace($opId1b)) {
          $attemptRecord1b["reason"] = "op_id not found in /qol dragon status JSON (HOLD)"
        } elseif ($opStatus1b -ne "UNKNOWN_NEEDS_REVIEW") {
          $attemptRecord1b["reason"] = "dragon op status=$opStatus1b is not UNKNOWN_NEEDS_REVIEW (HOLD)"
        } else {
          $qolDb1b = Join-Path $srv1b "plugins\FuguQoL\qol.db"
          $qolProbe1b = Invoke-SqliteReadOnlyTableDump $qolDb1b $srv1b $runDir "1bqol-$attempt" ("dragon_payouts|qol_op_id|" + $opId1b) $isoJavaExe
          $payoutRows1b = @($qolProbe1b.tables["dragon_payouts"])
          $attemptRecord1b["qolDbPath"] = $qolDb1b.Replace('\', '/')
          $attemptRecord1b["qolDbReadOnlyUri"] = "jdbc:sqlite:file:" + (ConvertTo-UriEscapedPosixPath $qolDb1b) + "?mode=ro"
          if ($payoutRows1b.Count -ne 1) {
            $attemptRecord1b["reason"] = "QoL dragon_payouts row count=$($payoutRows1b.Count) for op_id=$opId1b (HOLD)"
          } else {
            $basis1b = $payoutRows1b[0]
            $attemptRecord1b["dragonPayoutRow"] = $basis1b
            $amountMinor1b = $null; try { $amountMinor1b = [long]$basis1b["amount_minor"] } catch { }
            $basisEpoch1b = $null; try { $basisEpoch1b = [long]$basis1b["core_control_epoch"] } catch { }
            $dispatchPid1b = $null; try { $dispatchPid1b = [long]$basis1b["dispatch_jvm_pid"] } catch { }
            $dispatchStart1b = $null; try { $dispatchStart1b = [long]$basis1b["dispatch_jvm_start_ms"] } catch { }
            $coreDb1b = Join-Path $srv1b "plugins\FuguCore\fugu-core.db"
            $attemptRecord1b["coreDbPath"] = $coreDb1b.Replace('\', '/')
            $attemptRecord1b["coreSqliteReadOnlyUri"] = "jdbc:sqlite:file:" + (ConvertTo-UriEscapedPosixPath $coreDb1b) + "?mode=ro"
            $coreProbe1b = Invoke-SqliteReadOnlyTableDump $coreDb1b $srv1b $runDir "1bcore-$attempt" ("control_contract;operations|idempotency_key|" + [string]$basis1b["idempotency_key"]) $isoJavaExe
            $contractRows1b = @($coreProbe1b.tables["control_contract"] | Where-Object { [string]$_["id"] -eq "1" })
            $opsRows1b = @($coreProbe1b.tables["operations"])
            $postingsRows1b = @()
            if ($opsRows1b.Count -eq 1) {
              $coreOpId1b = [string]$opsRows1b[0]["operation_id"]
              if (-not [string]::IsNullOrWhiteSpace($coreOpId1b) -and $coreOpId1b -ne "<NULL>") {
                $postProbe1b = Invoke-SqliteReadOnlyTableDump $coreDb1b $srv1b $runDir "1bpost-$attempt" ("postings|operation_id|" + $coreOpId1b) $isoJavaExe
                $postingsRows1b = @($postProbe1b.tables["postings"])
              }
            }
            $attemptRecord1b["coreControlContract"] = @($contractRows1b)
            $attemptRecord1b["coreOperations"] = @($opsRows1b)
            $attemptRecord1b["corePostings"] = @($postingsRows1b)
            $attemptRecord1b["coreOperationsCount"] = $opsRows1b.Count
            $decision1b = ""
            $evidenceHash1b = ""
            $proofKind1b = ""
            $expectedPostings1b = @()
            $actualPostings1b = @()
            if ($null -ne $amountMinor1b) {
              $expectedPostings1b = @(
                "system:source|fugu_coin|$(-$amountMinor1b)|SOURCE",
                ("player:{0}:fugu_coin|fugu_coin|{1}|SINK" -f [string]$basis1b["player_uuid"], $amountMinor1b)
              )
            }
            foreach ($postingRow1b in $postingsRows1b) {
              $actualPostings1b += ("{0}|{1}|{2}|{3}" -f $postingRow1b["account_id"], $postingRow1b["currency_id"], $postingRow1b["amount_minor"], $postingRow1b["leg_kind"])
            }
            $attemptRecord1b["expectedPostings"] = @($expectedPostings1b)
            $attemptRecord1b["actualPostings"] = @($actualPostings1b)
            $basisCoreOp1b = [string]$basis1b["core_operation_id"]
            if ($basisCoreOp1b -eq "<NULL>") { $basisCoreOp1b = "" }
            $isPaid1b = $false
            if ($opsRows1b.Count -eq 1 -and $contractRows1b.Count -eq 1 -and $null -ne $amountMinor1b -and $null -ne $basisEpoch1b) {
              $opsRow1b = $opsRows1b[0]
              $opsEpoch1b = $null; try { $opsEpoch1b = [long]$opsRow1b["control_epoch"] } catch { }
              $postingsMatch1b = ($actualPostings1b.Count -eq 2 -and ((@($actualPostings1b | Sort-Object)) -join "`n") -eq ((@($expectedPostings1b | Sort-Object)) -join "`n"))
              $isPaid1b = ([string]$opsRow1b["status"] -eq "COMMITTED" -and
                [string]$opsRow1b["payload_hash"] -eq [string]$basis1b["payload_hash"] -and
                [string]$opsRow1b["deployment_id"] -eq [string]$basis1b["core_deployment_id"] -and
                $null -ne $opsEpoch1b -and $opsEpoch1b -eq $basisEpoch1b -and
                [string]$opsRow1b["player_id"] -eq [string]$basis1b["player_uuid"] -and
                ([string]::IsNullOrWhiteSpace($basisCoreOp1b) -or $basisCoreOp1b -eq [string]$opsRow1b["operation_id"]) -and
                $postingsMatch1b)
            }
            $isVoid1b = $false
            $jvmChanged1b = $false
            $epochAdvanced1b = $false
            $contractEpoch1b = $null
            if ($contractRows1b.Count -eq 1) {
              try { $contractEpoch1b = [long]$contractRows1b[0]["control_epoch"] } catch { }
              if ($null -ne $dispatchPid1b -and $null -ne $dispatchStart1b) {
                $jvmChanged1b = ([long]$paper1bPost.launched.ProcessId -ne $dispatchPid1b -or [long]$paper1bPost.expectedOwnership.common.process_start_ms -ne $dispatchStart1b)
              }
              if ($null -ne $contractEpoch1b -and $null -ne $basisEpoch1b) { $epochAdvanced1b = ($contractEpoch1b -gt $basisEpoch1b) }
              $isVoid1b = ($opsRows1b.Count -eq 0 -and
                [string]$contractRows1b[0]["deployment_id"] -eq [string]$basis1b["core_deployment_id"] -and
                ($jvmChanged1b -or $epochAdvanced1b))
            }
            $attemptRecord1b["jvmInstanceChanged"] = $jvmChanged1b
            $attemptRecord1b["coreEpochAdvanced"] = $epochAdvanced1b
            if ($isPaid1b) {
              $decision1b = "CONFIRMED_PAID"
              $proofKind1b = "operations+postings COMMITTED proof"
              $evidenceJoin1b = (@([string]$basis1b["idempotency_key"], [string]$opsRows1b[0]["operation_id"], [string]$basis1b["core_deployment_id"], [string]$basisEpoch1b, [string]$basis1b["player_uuid"], [string]$amountMinor1b, [string]$basis1b["payload_hash"]) -join "|")
              $evidenceHash1b = Get-Utf8Sha256Hex $evidenceJoin1b
            } elseif ($isVoid1b) {
              $decision1b = "CONFIRMED_UNPAID_VOID"
              $proofKind1b = "zero operations rows with JVM-change/epoch-advance proof"
              $evidenceJoin1b = (@($opId1b, [string]$basis1b["idempotency_key"], [string]$basis1b["core_deployment_id"], [string]$contractEpoch1b, [string]$basisEpoch1b, [string]$paper1bPost.launched.ProcessId, [string]$dispatchPid1b, [string]$paper1bPost.expectedOwnership.common.process_start_ms, [string]$dispatchStart1b, "opsCount=0") -join "|")
              $evidenceHash1b = Get-Utf8Sha256Hex $evidenceJoin1b
            }
            $attemptRecord1b["coreProofKind"] = $proofKind1b
            if ([string]::IsNullOrWhiteSpace($decision1b)) {
              $attemptRecord1b["reason"] = "Core SQLite proof is neither CONFIRMED_PAID nor CONFIRMED_UNPAID_VOID (HOLD, no resolve issued)"
            } else {
              $resolveCmd1b = "qol ops resolve $opId1b $decision1b $evidenceHash1b b243a-gate3"
              $attemptRecord1b["resolveDecision"] = $decision1b
              $attemptRecord1b["coreEvidenceHash"] = $evidenceHash1b
              $attemptRecord1b["rconResolveCommand"] = $resolveCmd1b
              $attemptRecord1b["rconResolveOutput"] = Invoke-SandboxRcon $rcon1bPost $resolveCmd1b $script:BUDGET_RCON_SINGLE_SEC
              $pollDeadline1b = (Get-Date).AddSeconds(20)
              $lastDragonRaw1b = ""
              while ((Get-Date) -lt $pollDeadline1b) {
                Start-Sleep -Milliseconds 500
                $lastDragonRaw1b = Invoke-SandboxRcon $rcon1bPost "qol dragon status" $script:BUDGET_RCON_SINGLE_SEC
                try {
                  $dragonObjAfter1b = ConvertTo-JsonObject $lastDragonRaw1b
                  $pendingAfterVal1b = Get-PropValue $dragonObjAfter1b "pending_ops"
                  $pendingAfter1b = @()
                  if ($null -ne $pendingAfterVal1b) { $pendingAfter1b = @($pendingAfterVal1b) }
                  $entryAfter1b = @($pendingAfter1b | Where-Object { [string](Get-PropValue $_ "op_id") -eq $opId1b })
                  if ($entryAfter1b.Count -eq 0) { $resolveConfirmed1b = $true; break }
                  if ([string](Get-PropValue $entryAfter1b[0] "status") -ne "UNKNOWN_NEEDS_REVIEW") { $resolveConfirmed1b = $true; break }
                } catch {
                  $attemptRecord1b["dragonStatusPollError"] = $_.Exception.Message
                }
              }
              $attemptRecord1b["dragonStatusAfterResolveRaw"] = $lastDragonRaw1b
              $attemptRecord1b["resolvedConfirmed"] = $resolveConfirmed1b
              if ($resolveConfirmed1b) {
                $attemptRecord1b["reason"] = "Core SQLite proof + /qol ops resolve CAS confirmed by dragon status poll"
              } else {
                $attemptRecord1b["reason"] = "/qol ops resolve not confirmed by dragon status poll within 20s (HOLD)"
              }
            }
          }
        }
        $attemptRecord1b["confirmed"] = $resolveConfirmed1b
      } finally {
        Stop-SandboxPaper $paper1bPost $rcon1bPost $false
      }
    }
    $crash1bAttempts += $attemptRecord1b
    $crash1bRecord = $attemptRecord1b
    try {
      Write-JsonFile $evidence1bPath ([ordered]@{
        utc = [DateTime]::UtcNow.ToString("o")
        confirmed = [bool]$attemptRecord1b["confirmed"]
        attempts = @($crash1bAttempts)
        latest = $attemptRecord1b
      })
    } catch { }
    if ([bool]$attemptRecord1b["confirmed"]) {
      $crash1bDone = $true
      break
    }
  }
  if (-not $crash1bDone) { throw "HOLD: Step 4-4 Evidence 1-B not confirmed within 3 attempts (partial evidence saved: $evidence1bPath; substitution forbidden)" }
  Write-JsonFile $evidence1bPath $crash1bRecord

  # --- Evidence 2: Static checkpoint from the real post-1B server dir ---
  $checkpointDir = Join-Path $runDir "checkpoint-quiescent"
  $srvRollback = Join-Path $runDir "server-rollback"
  $evidence2Path = Join-Path $EvidenceDir "02-rollback-sha256.json"
  $checkpointAlive = @(Get-SandboxExecutableProcesses $isoJavaExe $isoNodeExe)
  if ($checkpointAlive.Count -ne 0) { throw "HOLD: checkpoint occupancy check failed (sandbox processes still alive for $srv1b)" }
  $checkpointPorts = @(Get-ListeningConnectionsForPorts @($script:SERVER_PORT, $script:RCON_PORT))
  if ($checkpointPorts.Count -ne 0) { throw "HOLD: checkpoint occupancy check failed (ports 1127/25579 still listening)" }
  foreach ($cpLock in @(Get-ChildItem -LiteralPath $srv1b -Filter "session.lock" -Recurse -File -ErrorAction SilentlyContinue)) {
    $cpLockStream = $null
    try {
      $cpLockStream = [System.IO.File]::Open($cpLock.FullName, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
    } catch {
      throw "HOLD: checkpoint occupancy check failed (session.lock held: $($cpLock.FullName))"
    } finally {
      if ($null -ne $cpLockStream) { $cpLockStream.Dispose() }
    }
  }
  Start-Sleep -Milliseconds 1000
  $sourceManifest = Capture-DirectoryManifest $srv1b
  if (Test-Path -LiteralPath $checkpointDir) { Remove-Item -LiteralPath $checkpointDir -Recurse -Force }
  Copy-Item -LiteralPath $srv1b -Destination $checkpointDir -Recurse -Force
  $checkpointManifest = Capture-DirectoryManifest $checkpointDir
  if (Test-Path -LiteralPath $srvRollback) { Remove-Item -LiteralPath $srvRollback -Recurse -Force }
  Copy-Item -LiteralPath $checkpointDir -Destination $srvRollback -Recurse -Force
  $restoredManifest = Capture-DirectoryManifest $srvRollback
  $compareManifests = {
    param($Left, $Right)
    $missing = @($Left.Keys | Where-Object { -not $Right.Contains($_) })
    $extra = @($Right.Keys | Where-Object { -not $Left.Contains($_) })
    $shaBad = @()
    foreach ($manifestKey in $Left.Keys) {
      if ($Right.Contains($manifestKey) -and $Left[$manifestKey].sha256 -ne $Right[$manifestKey].sha256) { $shaBad += $manifestKey }
      if ($Right.Contains($manifestKey) -and $Left[$manifestKey].size -ne $Right[$manifestKey].size) { $shaBad += $manifestKey }
    }
    return [ordered]@{ missing = @($missing); extra = @($extra); shaMismatch = @($shaBad) }
  }
  $snapshotCmp = & $compareManifests $sourceManifest $checkpointManifest
  $restoreCmp = & $compareManifests $checkpointManifest $restoredManifest
  $rollbackExact = ($snapshotCmp.missing.Count -eq 0 -and $snapshotCmp.extra.Count -eq 0 -and $snapshotCmp.shaMismatch.Count -eq 0 -and $restoreCmp.missing.Count -eq 0 -and $restoreCmp.extra.Count -eq 0 -and $restoreCmp.shaMismatch.Count -eq 0)
  $rollbackRecord = [ordered]@{
    utc = [DateTime]::UtcNow.ToString("o")
    sourceServerDir = $srv1b
    checkpointDir = $checkpointDir
    restoredServerDir = $srvRollback
    sourceFileCount = $sourceManifest.Count
    checkpointFileCount = $checkpointManifest.Count
    restoredFileCount = $restoredManifest.Count
    fileCount = $restoredManifest.Count
    snapshotMissing = @($snapshotCmp.missing)
    snapshotExtra = @($snapshotCmp.extra)
    snapshotShaMismatch = @($snapshotCmp.shaMismatch)
    missingCount = $restoreCmp.missing.Count
    extraCount = $restoreCmp.extra.Count
    shaMismatchCount = $restoreCmp.shaMismatch.Count
    restoreShaMismatch = @($restoreCmp.shaMismatch)
    corruptionCount = ($snapshotCmp.missing.Count + $snapshotCmp.extra.Count + $snapshotCmp.shaMismatch.Count + $restoreCmp.missing.Count + $restoreCmp.extra.Count + $restoreCmp.shaMismatch.Count)
    pathSetExactMatch = $rollbackExact
    spiMatrixVerified = $false
  }
  if (-not $rollbackExact) {
    Write-JsonFile $evidence2Path $rollbackRecord
    throw "HOLD: Rollback integrity mismatch (partial evidence saved: $evidence2Path) snapshotMissing=$($snapshotCmp.missing.Count) snapshotExtra=$($snapshotCmp.extra.Count) snapshotSha=$($snapshotCmp.shaMismatch.Count) restoreMissing=$($restoreCmp.missing.Count) restoreExtra=$($restoreCmp.extra.Count) restoreSha=$($restoreCmp.shaMismatch.Count)"
  }
  # Legacy boot verification on the restored copy: after manifest verification,
  # remove only FuguQoL.jar (legacy rollback step) and boot as F-OFF.
  $restoredQolJar = Join-Path $srvRollback "plugins\FuguQoL.jar"
  if (Test-Path -LiteralPath $restoredQolJar -PathType Leaf) { Remove-Item -LiteralPath $restoredQolJar -Force }
  $rconRb = New-RandomHex256
  $paperRb = Start-SandboxPaper "rollback-verify" $srvRollback $isoJavaExe $hostsFile $rconRb $false "" $runDir "F-OFF"
  try {
    $idRb = Verify-DiagIdentityAndSpiMatrix "rollback-verify" $rconRb $paperRb.expectedOwnership "F-OFF"
    [void](Write-ProfileInventorySnapshot "step4-4-rollback" $srvRollback $idRb $true 14)
    $rollbackRecord["spiMatrixVerified"] = $true
    $rollbackRecord["legacyBootProfile"] = "F-OFF"
  } finally {
    Stop-SandboxPaper $paperRb $rconRb $false
  }
  Write-JsonFile $evidence2Path $rollbackRecord

  Write-JsonFile (Join-Path $EvidenceDir "session-ownership-attestation.json") ([ordered]@{
    utc = [DateTime]::UtcNow.ToString("o")
    runId = $RunId
    seedProof = $seedProof
    stages = @($attestationLog.ToArray())
  })
} finally {
  # Strict reverse-order teardown: ensure all isolated children stopped and ports 1127/25579 free BEFORE signaling helper
  $teardownJavaExe = Join-Path $SandboxRoot "runtime-jdk\bin\java.exe"
  $teardownNodeExe = Join-Path $SandboxRoot "runtime-node\node.exe"
  foreach ($p in @(Get-SandboxExecutableProcesses $teardownJavaExe $teardownNodeExe)) {
    try { Stop-Process -Id ([int]$p.ProcessId) -Force -ErrorAction SilentlyContinue } catch { }
  }
  # Stop-Process is asynchronous: poll until every isolated process has exited
  # and ports 1127/25579 are released BEFORE signaling the helper, so the
  # helper cannot race a still-exiting child and keep the boundary closed.
  $teardownDeadline = (Get-Date).AddSeconds(30)
  while ((Get-Date) -lt $teardownDeadline) {
    $teardownAlive = @(Get-SandboxExecutableProcesses $teardownJavaExe $teardownNodeExe)
    $teardownPorts = @(Get-ListeningConnectionsForPorts @($script:SERVER_PORT, $script:RCON_PORT))
    if ($teardownAlive.Count -eq 0 -and $teardownPorts.Count -eq 0) { break }
    foreach ($stillAlive in $teardownAlive) {
      try { Stop-Process -Id ([int]$stillAlive.ProcessId) -Force -ErrorAction SilentlyContinue } catch { }
    }
    Start-Sleep -Milliseconds 250
  }
  try {
    $stopEv = [System.Threading.EventWaitHandle]::OpenExisting($stopEventName)
    try { [void]$stopEv.Set() } finally { $stopEv.Dispose() }
  } catch { }
  if ($null -ne $helperProc -and -not $helperProc.HasExited) {
    $helperProc.WaitForExit(30000) | Out-Null
  }
  # Verify helper-status.json (WFP=0/FW=0) + ports 1127/25579 free + probe recovery.
  # Any miss here throws: a run must never exit normally with the boundary unverified.
  $helperStatusObj = $null
  $helperStatusError = ""
  if ($null -ne $helperProc) {
    if (Test-Path -LiteralPath $helperStatusFile -PathType Leaf) {
      try { $helperStatusObj = (Get-Content -LiteralPath $helperStatusFile -Raw -Encoding UTF8) | ConvertFrom-Json } catch { $helperStatusError = $_.Exception.Message }
    } else {
      $helperStatusError = "helper-status.json missing: $helperStatusFile"
    }
  }
  $portsAfterTeardown = @(Get-ListeningConnectionsForPorts @($script:SERVER_PORT, $script:RCON_PORT))
  if ($null -ne $egressProof) {
    $recListener = $null
    $recOk = $false
    try {
      $recListener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $probeDenyPort)
      $recListener.Start()
      $tc = New-Object System.Net.Sockets.TcpClient
      try { $tc.Connect("127.0.0.1", $probeDenyPort); $recOk = $true } finally { $tc.Close() }
    } catch { $recOk = $false } finally {
      if ($null -ne $recListener) { try { $recListener.Stop() } catch { } }
    }
    $parentEnumRemaining = $null
    $parentEnumError = "NON_ELEVATED_PARENT_CANNOT_ENUMERATE_WFP: authoritative residual check uses elevated helper-status.json"
    if ($null -ne $helperStatusObj -and $null -ne $helperStatusObj.PSObject.Properties["remainingWfpFilters"]) {
      $parentEnumRemaining = [int]$helperStatusObj.remainingWfpFilters
    }
    $egressProof.teardownRecovery = [ordered]@{
      utc = [DateTime]::UtcNow.ToString("o")
      probeDenyPortReachableAgain = $recOk
      helperStatus = $helperStatusObj
      helperStatusError = $helperStatusError
      ports1127And25579Free = ($portsAfterTeardown.Count -eq 0)
      listeningAfterTeardown = $portsAfterTeardown
      parentEnumeratedRemainingWfpFilters = $parentEnumRemaining
      parentEnumerateError = $parentEnumError
      remainingWfpFilters = $(if ($null -ne $helperStatusObj -and $null -ne $helperStatusObj.PSObject.Properties["remainingWfpFilters"]) { $helperStatusObj.remainingWfpFilters } else { $parentEnumRemaining })
    }
    Write-JsonFile (Join-Path $EvidenceDir "egress-block-proof.json") $egressProof
    if (-not $recOk) {
      throw "HOLD: probeDenyPort=$probeDenyPort reachability recovery failed after teardown (egress proof saved)"
    }
  }
  if ($null -ne $helperProc) {
    if ($null -eq $helperStatusObj) {
      throw "REFUSAL: isolation boundary teardown unverified (helper-status unreadable: $helperStatusError)"
    }
    if ([bool](Get-PropValue $helperStatusObj "boundaryRemoved") -ne $true) {
      throw "REFUSAL: isolation boundary not removed (helper-status boundaryRemoved != true)"
    }
    $statusRemainingWfp = Get-PropLong $helperStatusObj "remainingWfpFilters"
    $statusRemainingFw = Get-PropLong $helperStatusObj "remainingActiveStoreFw"
    if ($null -eq $statusRemainingWfp -or $null -eq $statusRemainingFw) {
      throw "REFUSAL: helper-status missing remaining WFP/FW counts"
    }
    if ($statusRemainingWfp -ne 0 -or $statusRemainingFw -ne 0) {
      throw "REFUSAL: isolation boundary residual remains WFP=$statusRemainingWfp FW=$statusRemainingFw"
    }
    if ($portsAfterTeardown.Count -ne 0) {
      throw "REFUSAL: ports 1127/25579 still listening after teardown: $($portsAfterTeardown | ConvertTo-Json -Compress)"
    }
  }
  if ($null -ne $runLock) { try { $runLock.Dispose() } catch { } }
  if ($null -ne $portsLock) { try { $portsLock.Dispose() } catch { } }
}
