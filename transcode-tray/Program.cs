using System.Runtime.InteropServices;

namespace PickTV.TranscodeTray;

internal static class Program
{
    /// <summary>Exit code used by the --status command when the service is not listening.</summary>
    private const int NotRunning = 3;

    [STAThread]
    private static int Main(string[] args)
    {
        string mode = args.Length > 0 ? args[0].TrimStart('-', '/').ToLowerInvariant() : "";
        if (mode is "start" or "stop" or "restart" or "status")
            return RunCommand(mode);

        // One tray per user: a second copy would fight over the same port and log file.
        using Mutex mutex = new(true, @"Local\PickTV.TranscodeTray", out bool first);
        if (!first)
        {
            MessageBox.Show("PickTV 转码托盘已在运行，请查看任务栏通知区域。", "PickTV", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return 1;
        }

        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new TrayApplicationContext(AppSettings.Load().ApplyPathDefaults()));
        return 0;
    }

    /// <summary>
    /// Headless modes, so the service can also be started or stopped from a shortcut, a scheduled
    /// task or a script without touching the notification area.
    /// </summary>
    private static int RunCommand(string mode)
    {
        NativeConsole.AttachToParent();
        AppSettings settings = AppSettings.Load().ApplyPathDefaults();
        using ServerProcess server = new();

        switch (mode)
        {
            case "start":
            {
                ServerHealth health = server.StartAsync(settings).GetAwaiter().GetResult();
                if (!health.Running)
                {
                    Console.Error.WriteLine(health.Error);
                    return 1;
                }
                Console.WriteLine($"running on {settings.ClientAddress()} (encoder={health.Encoder}{External(health)})");
                return 0;
            }
            case "stop":
            {
                string error = server.StopAsync(settings).GetAwaiter().GetResult();
                if (error.Length > 0)
                {
                    Console.Error.WriteLine(error);
                    return 1;
                }
                Console.WriteLine("stopped");
                return 0;
            }
            case "restart":
            {
                server.StopAsync(settings).GetAwaiter().GetResult();
                server.Forget();
                ServerHealth health = server.StartAsync(settings).GetAwaiter().GetResult();
                if (!health.Running)
                {
                    Console.Error.WriteLine(health.Error);
                    return 1;
                }
                Console.WriteLine($"running on {settings.ClientAddress()} (encoder={health.Encoder}{External(health)})");
                return 0;
            }
            default:
            {
                ServerHealth health = server.ProbeAsync(settings).GetAwaiter().GetResult();
                if (!health.Running)
                {
                    Console.WriteLine($"stopped ({settings.ClientAddress()}: {health.Error})");
                    return NotRunning;
                }
                Console.WriteLine($"running on {settings.ClientAddress()} encoder={health.Encoder} sessions={health.Sessions}{External(health)}");
                return 0;
            }
        }
    }

    private static string External(ServerHealth health) => health.Owned ? "" : ", started elsewhere";
}

/// <summary>
/// A GUI-subsystem executable can still write to the console it was launched from: the handle is
/// inherited from the parent shell. Only when there is no usable output handle at all (the tray was
/// started from Explorer) does the headless command need to borrow the parent's console.
/// </summary>
internal static class NativeConsole
{
    private const int AttachParentProcess = -1;
    private const int StdOutputHandle = -11;

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool AttachConsole(int processId);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern nint GetStdHandle(int stdHandle);

    public static void AttachToParent()
    {
        if (HasStandardOutput()) return;
        if (!AttachConsole(AttachParentProcess)) return;

        Console.SetOut(new StreamWriter(Console.OpenStandardOutput()) { AutoFlush = true });
        Console.SetError(new StreamWriter(Console.OpenStandardError()) { AutoFlush = true });
    }

    private static bool HasStandardOutput()
    {
        try
        {
            nint handle = GetStdHandle(StdOutputHandle);
            return handle != nint.Zero && handle != -1;
        }
        catch
        {
            return false;
        }
    }
}
