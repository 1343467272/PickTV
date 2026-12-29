using Microsoft.Win32;

namespace PickTV.TranscodeTray;

/// <summary>Per-user autostart and the optional inbound firewall rule.</summary>
internal static class ShellIntegration
{
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValue = "PickTV Transcode Tray";

    public static bool IsStartWithWindows()
    {
        try
        {
            using RegistryKey? key = Registry.CurrentUser.OpenSubKey(RunKey, false);
            return key?.GetValue(RunValue) is string value && value.Length > 0;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>Registers or removes the tray in the current user's Run key (no elevation needed).</summary>
    public static bool SetStartWithWindows(bool enabled)
    {
        try
        {
            using RegistryKey key = Registry.CurrentUser.CreateSubKey(RunKey, true);
            if (enabled)
            {
                string? exe = Environment.ProcessPath;
                if (string.IsNullOrEmpty(exe)) return false;
                key.SetValue(RunValue, $"\"{exe}\"");
            }
            else
            {
                key.DeleteValue(RunValue, false);
            }
            return true;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Opens Explorer at path, or at the containing folder when handed a file. Failures are
    /// reported to the caller instead of throwing, because they are only ever cosmetic.
    /// </summary>
    public static bool Reveal(string path)
    {
        try
        {
            if (File.Exists(path))
            {
                System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("explorer.exe", $"/select,\"{path}\"") { UseShellExecute = true });
                return true;
            }
            if (Directory.Exists(path))
            {
                System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(path) { UseShellExecute = true });
                return true;
            }
            return false;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Adds an inbound TCP rule for the service port. Goes through UAC because netsh needs
    /// elevation; without the rule Windows blocks the phone's first connection.
    /// </summary>
    public static bool AddFirewallRule(int port, out string error)
    {
        error = "";
        try
        {
            string rules = $"advfirewall firewall delete rule name=\"PickTV Transcode {port}\" & " +
                           $"advfirewall firewall add rule name=\"PickTV Transcode {port}\" dir=in action=allow protocol=TCP localport={port} profile=private,domain";
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("cmd.exe", $"/c netsh {rules}")
            {
                UseShellExecute = true,
                Verb = "runas",
                WindowStyle = System.Diagnostics.ProcessWindowStyle.Hidden,
            });
            return true;
        }
        catch (Exception ex)
        {
            error = ex.Message;
            return false;
        }
    }
}
