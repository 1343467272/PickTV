using System;
using System.Runtime.InteropServices;

namespace PickTV.Core.Services;

/// <summary>
/// 用 Windows Job Object 约束本应用启动的子进程（node 宿主、mpv 等）：
/// 作业句柄在父进程退出（含被强杀、崩溃、任务管理器结束）时自动关闭，
/// 从而连带结束作业内的所有子进程，避免残留 node.exe / mpv.exe。
/// 对应 AinanPlayer/CatPawPlayer 的 ChildProcessTracker。
/// 非 Windows 或创建失败时 TryAssign 返回 false —— 此时仅依赖显式 Stop/Dispose 回收。
/// </summary>
public sealed class ChildProcessTracker : IDisposable
{
    /// <summary>进程内共享的作业（node 宿主与 mpv 都归它管）。</summary>
    public static ChildProcessTracker Shared { get; } = new ChildProcessTracker();

    private const int JobObjectExtendedLimitInformationClass = 9;
    private const uint JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000;
    private const uint PROCESS_TERMINATE = 0x0001;
    private const uint PROCESS_SET_QUOTA = 0x0100;

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateJobObject(IntPtr lpJobAttributes, string? lpName);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetInformationJobObject(IntPtr hJob, int jobObjectInformationClass, IntPtr lpJobObjectInformation, uint cbJobObjectInformationLength);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool AssignProcessToJobObject(IntPtr hJob, IntPtr hProcess);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr OpenProcess(uint dwDesiredAccess, bool bInheritHandle, int dwProcessId);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(IntPtr hObject);

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectBasicLimitInformation
    {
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
    private struct IoCounters
    {
        public ulong ReadOperationCount;
        public ulong WriteOperationCount;
        public ulong OtherOperationCount;
        public ulong ReadTransferCount;
        public ulong WriteTransferCount;
        public ulong OtherTransferCount;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectExtendedLimitInformation
    {
        public JobObjectBasicLimitInformation BasicLimitInformation;
        public IoCounters IoInfo;
        public UIntPtr ProcessMemoryLimit;
        public UIntPtr JobMemoryLimit;
        public UIntPtr PeakProcessMemoryUsed;
        public UIntPtr PeakJobMemoryUsed;
    }

    private readonly object _gate = new();
    private IntPtr _handle;
    private bool _disposed;

    public ChildProcessTracker()
    {
        if (!OperatingSystem.IsWindows())
        {
            return;
        }

        _handle = CreateJobObject(IntPtr.Zero, null);
        if (_handle == IntPtr.Zero)
        {
            return;
        }

        var size = Marshal.SizeOf<JobObjectExtendedLimitInformation>();
        var buffer = Marshal.AllocHGlobal(size);

        try
        {
            var information = new JobObjectExtendedLimitInformation();
            information.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;

            Marshal.StructureToPtr(information, buffer, false);

            if (!SetInformationJobObject(_handle, JobObjectExtendedLimitInformationClass, buffer, (uint)size))
            {
                CloseHandle(_handle);
                _handle = IntPtr.Zero;
            }
        }
        catch
        {
            CloseHandle(_handle);
            _handle = IntPtr.Zero;
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }

    /// <summary>把已启动的进程加入作业；失败不影响功能，只是失去兜底回收。</summary>
    public bool TryAssign(int processId)
    {
        lock (_gate)
        {
            if (_disposed || _handle == IntPtr.Zero)
            {
                return false;
            }

            var processHandle = OpenProcess(PROCESS_SET_QUOTA | PROCESS_TERMINATE, false, processId);
            if (processHandle == IntPtr.Zero)
            {
                return false;
            }

            try
            {
                return AssignProcessToJobObject(_handle, processHandle);
            }
            catch
            {
                return false;
            }
            finally
            {
                CloseHandle(processHandle);
            }
        }
    }

    public void Dispose()
    {
        lock (_gate)
        {
            if (_disposed)
            {
                return;
            }

            _disposed = true;

            if (_handle != IntPtr.Zero)
            {
                // 关闭句柄即触发 KILL_ON_JOB_CLOSE，作业内进程会被结束。
                CloseHandle(_handle);
                _handle = IntPtr.Zero;
            }
        }
    }
}
