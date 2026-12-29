using System;
using System.IO;
using System.Diagnostics;

class DiagnosticTool
{
    static void Main()
    {
        Console.WriteLine("=== PickTV Node.js Diagnostic Tool ===\n");

        // 模拟 AppContext.BaseDirectory
        var baseDir = AppContext.BaseDirectory;
        Console.WriteLine($"AppContext.BaseDirectory: {baseDir}");
        Console.WriteLine();

        // 检查 Assets 目录
        var assetsDir = Path.Combine(baseDir, "Assets");
        Console.WriteLine($"Assets directory: {assetsDir}");
        Console.WriteLine($"Exists: {Directory.Exists(assetsDir)}");

        if (Directory.Exists(assetsDir))
        {
            Console.WriteLine("Contents:");
            foreach (var item in Directory.GetFileSystemEntries(assetsDir))
            {
                Console.WriteLine($"  - {Path.GetFileName(item)}");
            }
        }
        Console.WriteLine();

        // 检查 nodejs 目录
        var nodejsDir = Path.Combine(assetsDir, "nodejs");
        Console.WriteLine($"nodejs directory: {nodejsDir}");
        Console.WriteLine($"Exists: {Directory.Exists(nodejsDir)}");

        if (Directory.Exists(nodejsDir))
        {
            Console.WriteLine("Contents:");
            foreach (var item in Directory.GetFileSystemEntries(nodejsDir))
            {
                var fileInfo = new FileInfo(item);
                Console.WriteLine($"  - {Path.GetFileName(item)} ({fileInfo.Length / 1024 / 1024} MB)");
            }
        }
        Console.WriteLine();

        // 检查 node.exe
        var nodeExe = Path.Combine(nodejsDir, "node.exe");
        Console.WriteLine($"node.exe: {nodeExe}");
        Console.WriteLine($"Exists: {File.Exists(nodeExe)}");
        Console.WriteLine();

        // 检查 Node 点播源缓存目录（脚本缓存不再随安装目录打包）
        var nodeSourceDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "PickTV",
            "node-source");
        Console.WriteLine($"node-source 目录: {nodeSourceDir}");
        Console.WriteLine($"Exists: {Directory.Exists(nodeSourceDir)}");
        Console.WriteLine();

        // 尝试运行 node.exe
        if (File.Exists(nodeExe))
        {
            Console.WriteLine("Testing node.exe --version:");
            try
            {
                var process = new Process
                {
                    StartInfo = new ProcessStartInfo
                    {
                        FileName = nodeExe,
                        Arguments = "--version",
                        RedirectStandardOutput = true,
                        RedirectStandardError = true,
                        UseShellExecute = false,
                        CreateNoWindow = true
                    }
                };
                process.Start();
                var output = process.StandardOutput.ReadToEnd();
                var error = process.StandardError.ReadToEnd();
                process.WaitForExit();

                Console.WriteLine($"Exit code: {process.ExitCode}");
                Console.WriteLine($"Output: {output}");
                if (!string.IsNullOrEmpty(error))
                    Console.WriteLine($"Error: {error}");
            }
            catch (Exception ex)
            {
                Console.WriteLine($"Exception: {ex.Message}");
            }
        }

        Console.WriteLine("\nPress any key to exit...");
        Console.ReadKey();
    }
}
