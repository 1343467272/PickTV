using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.Network.WatchParty;
using PickTV.Player.Services;

namespace PickTV.Test
{
    /// <summary>
    /// Node 点播源（.js.md5）协议冒烟测试。无需 GUI 即可端到端验证：
    /// 下载清单/脚本 → 启动 CatVod Node 宿主 → /config → /spider/&lt;key&gt;/home。
    /// 用法：dotnet run --project winui/PickTV.Test -- "http://user:pass@host/index.js.md5"
    /// </summary>
    internal static class Program
    {
        private static async Task<int> Main(string[] args)
        {
            var url = args.Length > 0 && !string.IsNullOrWhiteSpace(args[0]) ? args[0] : string.Empty;

            try
            {
                Console.OutputEncoding = System.Text.Encoding.UTF8;
            }
            catch
            {
                // 某些终端不支持切换编码，忽略。
            }

            if (args.Length > 0 && string.Equals(args[0], "--history-test", StringComparison.OrdinalIgnoreCase))
            {
                return await RunHistoryDiagnosticAsync();
            }

            if (args.Length > 0 && string.Equals(args[0], "--play-test", StringComparison.OrdinalIgnoreCase))
            {
                if (args.Length < 3)
                {
                    Console.WriteLine("用法：dotnet run --project winui/PickTV.Test -- --play-test <siteKey> <configUrl> [apiBase]");
                    return 2;
                }
                return await RunPlayDiagnosticAsync(
                    args[1],
                    args.Length > 3 ? args[3] : "http://127.0.0.1:9988",
                    args[2]);
            }

            if (args.Length > 0 && string.Equals(args[0], "--config-center-test", StringComparison.OrdinalIgnoreCase))
            {
                if (args.Length < 2)
                {
                    Console.WriteLine("用法：dotnet run --project winui/PickTV.Test -- --config-center-test <configUrl>");
                    return 2;
                }
                return await RunConfigCenterDiagnosticAsync(args[1]);
            }

            var parserFailures = RunParserSelfCheck();
            if (args.Length > 0 && string.Equals(args[0], "--parser-test", StringComparison.OrdinalIgnoreCase))
            {
                return parserFailures == 0 ? 0 : 1;
            }

            if (args.Length > 0 && string.Equals(args[0], "--subtitle-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunSubtitleSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--preload-cache-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunPreloadCacheSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--startup-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunStartupSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--mpv-lib-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunMpvLibSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--mpv-lua-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunMpvLuaSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--mpv-config-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunMpvConfigScriptsSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--mpv-bundle-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunMpvBundleSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--watchparty-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunWatchPartySelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--media-cache-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunMediaCacheSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--media-network-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunMediaNetworkSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--bilibili-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunBilibiliSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--bilibili-live-test", StringComparison.OrdinalIgnoreCase))
            {
                return await RunBilibiliLiveCheckAsync();
            }

            if (args.Length > 0 && string.Equals(args[0], "--media-proxy-test", StringComparison.OrdinalIgnoreCase))
            {
                return await RunMediaProxySelfCheckAsync();
            }

            if (args.Length > 0 && string.Equals(args[0], "--hls-proxy-test", StringComparison.OrdinalIgnoreCase))
            {
                return await RunHlsProxySelfCheckAsync();
            }

            if (args.Length > 0 && string.Equals(args[0], "--mpv-version-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunMpvVersionSelfCheck();
            }

            if (args.Length > 0 && string.Equals(args[0], "--mpv-version-live-test", StringComparison.OrdinalIgnoreCase))
            {
                return await RunMpvVersionLiveTestAsync();
            }

            if (args.Length > 0 && string.Equals(args[0], "--android-proxy-test", StringComparison.OrdinalIgnoreCase))
            {
                return RunAndroidProxySelfCheck();
            }

            if (string.IsNullOrWhiteSpace(url))
            {
                Console.WriteLine("用法：dotnet run --project winui/PickTV.Test -- <以 .js.md5 结尾的点播源地址>");
                return 2;
            }

            Console.WriteLine("=== PickTV Node 点播源协议冒烟测试 ===");
            Console.WriteLine($"URL: {url}");
            Console.WriteLine();

            var nodeRuntime = new NodeRuntimeService();
            var credentials = new CredentialService();
            var manager = new NodeSourceManager(nodeRuntime, credentials);

            try
            {
                var available = await nodeRuntime.IsNodeAvailableAsync();
                var nodePath = await nodeRuntime.GetNodePathAsync();
                var nodeVersion = available ? await nodeRuntime.GetNodeVersionAsync() : "未找到";

                Console.WriteLine($"[1/4] Node 运行时: {nodeVersion}");
                Console.WriteLine($"      路径: {nodePath}");

                if (!available)
                {
                    Console.WriteLine();
                    Console.WriteLine("✗ 未找到 node.exe。请确认 winui/PickTV.WinUI/Assets/nodejs/node.exe 已随构建复制到输出目录。");
                    return 2;
                }

                Console.WriteLine();
                Console.WriteLine("[2/4] 导入配置源（下载/校验脚本 → 启动宿主 → 读取 /config）...");
                var config = await manager.ImportAsync(url, trusted: true);

                Console.WriteLine($"✓ 站点数: {config.Sites.Count}");
                foreach (var site in config.Sites.Take(5))
                {
                    Console.WriteLine($"    - {site.Key} | {site.Name} | api={site.Api}");
                }

                if (config.Sites.Count == 0)
                {
                    Console.WriteLine("✗ /config 未返回任何站点");
                    return 3;
                }

                var first = config.Sites[0];
                Console.WriteLine();
                Console.WriteLine($"[3/4] 调用首页: {first.Key}");

                var spider = new SpiderService(manager, nodeRuntime);
                var home = await spider.GetHomeContentAsync(first);

                Console.WriteLine($"✓ 分类 {home.Categories.Count} 个，条目 {home.Items.Count} 个");
                foreach (var category in home.Categories.Take(3))
                {
                    Console.WriteLine($"    [分类] {category.Id} | {category.Name}");
                }

                foreach (var item in home.Items.Take(3))
                {
                    Console.WriteLine($"    [条目] {item.Id} | {item.Name} | {item.Remarks}");
                }

                Console.WriteLine();
                Console.WriteLine("[4/4] 停止宿主...");
                await manager.StopAsync();
                Console.WriteLine("✓ 全部通过");
                return 0;
            }
            catch (NodeSourceException ex)
            {
                Console.WriteLine($"✗ [{ex.Stage}] {ex.Message} (HTTP {ex.StatusCode})");
                return 1;
            }
            catch (Exception ex)
            {
                Console.WriteLine($"✗ {ex.GetType().Name}: {ex.Message}");
                Console.WriteLine(ex.StackTrace);
                return 1;
            }
            finally
            {
                try
                {
                    await manager.StopAsync();
                }
                catch
                {
                    // 退出路径不再抛错。
                }
            }
        }

        /// <summary>
        /// 播放解析诊断：走 PickTV.Core 的真实链路（SpiderService.GetPlayUrlAsync），
        /// 确认 CatVod 蜘蛛返回的直链与防盗链 header 都被解析出来（对齐 AinanPlayer）。
        /// 用法：dotnet run --project winui/PickTV.Test -- --play-test <siteKey> <configUrl> [apiBase]
        /// </summary>
        private static async Task<int> RunPlayDiagnosticAsync(string siteKey, string apiBase, string subscriptionUrl)
        {
            Console.WriteLine("=== 播放解析诊断 ===");
            Console.WriteLine($"site={siteKey} apiBase={apiBase}");

            var nodeRuntime = new NodeRuntimeService();
            var credentials = new CredentialService();
            var nodeManager = new NodeSourceManager(nodeRuntime, credentials);
            var catVodHost = new CatVodSpiderHost(nodeRuntime);
            var spider = new SpiderService(nodeManager, nodeRuntime, catVodHost);

            var site = new Site
            {
                Key = "nodejs_" + siteKey,
                Name = siteKey,
                Type = 3,
                Api = "/spider/" + siteKey + "/3",
                ApiBase = apiBase,
            };

            try
            {
                await catVodHost.LoadSubscriptionAsync(subscriptionUrl, force: true);
                var home = await spider.GetHomeContentAsync(site);
                var first = home.Items.FirstOrDefault();
                if (first == null)
                {
                    Console.WriteLine("首页没有条目");
                    return 2;
                }

                var detail = await spider.GetDetailAsync(site, first.Id);
                var flag = (detail.PlayFrom ?? string.Empty).Split("$$$")[0];
                var firstEpisode = (detail.PlayUrl ?? string.Empty).Split("$$$")[0].Split('#')[0];
                var split = firstEpisode.Split('$', 2);
                var episodeUrl = split.Length > 1 ? split[1] : split[0];

                Console.WriteLine($"影片: {detail.Name}");
                Console.WriteLine($"flag: {flag}");
                Console.WriteLine($"剧集地址: {episodeUrl}");

                var play = await spider.GetPlayUrlAsync(site, flag, episodeUrl);
                Console.WriteLine($"解析 Url: {play.Url}");
                Console.WriteLine($"解析 Headers: {(play.Headers == null ? "(null)" : string.Join(", ", play.Headers.Select(kv => kv.Key + "=" + kv.Value)))}");

                var ok = !string.IsNullOrEmpty(play.Url);
                Console.WriteLine(ok ? "✓ 拿到可播放地址" : "✗ 未拿到可播放地址");
                return ok ? 0 : 1;
            }
            catch (Exception ex)
            {
                Console.WriteLine($"✗ {ex.GetType().Name}: {ex.Message}");
                return 1;
            }
            finally
            {
                try { await catVodHost.StopAsync(); } catch { }
                try { await nodeManager.StopAsync(); } catch { }
            }
        }

        /// <summary>
        /// “配置|中心”诊断：验证 CatVod 引擎的 messageToDart(openInternalWebview) 能被宿主取到。
        /// 用法：dotnet run --project winui/PickTV.Test -- --config-center-test <configUrl>
        /// </summary>
        private static async Task<int> RunConfigCenterDiagnosticAsync(string subscriptionUrl)
        {
            Console.WriteLine("=== 配置中心 WebView 回调诊断 ===");
            Console.WriteLine($"subscription={subscriptionUrl}");

            var nodeRuntime = new NodeRuntimeService();
            var credentials = new CredentialService();
            var nodeManager = new NodeSourceManager(nodeRuntime, credentials);
            var catVodHost = new CatVodSpiderHost(nodeRuntime);
            var spider = new SpiderService(nodeManager, nodeRuntime, catVodHost);

            try
            {
                var sites = await catVodHost.LoadSubscriptionAsync(subscriptionUrl, force: false);
                Console.WriteLine($"站点数: {sites.Count}");

                var configSite = sites.FirstOrDefault(s =>
                    string.Equals(s.Key, "nodejs_baseset", StringComparison.OrdinalIgnoreCase)
                    || (s.Key ?? string.Empty).EndsWith("baseset", StringComparison.OrdinalIgnoreCase));
                if (configSite == null)
                {
                    Console.WriteLine("✗ 未找到“配置|中心”站点（nodejs_baseset）");
                    return 2;
                }

                Console.WriteLine($"配置中心站点: {configSite.Key} | {configSite.Name} | apiBase={configSite.ApiBase}");

                var home = await spider.GetHomeContentAsync(configSite);
                Console.WriteLine($"首页条目 {home.Items.Count} 个");
                foreach (var item in home.Items.Take(3))
                {
                    Console.WriteLine($"    [条目] {item.Id} | {item.Name} | {item.Remarks}");
                }

                var target = home.Items.FirstOrDefault(i => string.Equals(i.Id, "config-center", StringComparison.OrdinalIgnoreCase))
                             ?? home.Items.FirstOrDefault();
                if (target == null)
                {
                    Console.WriteLine("✗ 首页没有可打开配置中心的条目");
                    return 3;
                }

                var detail = await spider.GetDetailAsync(configSite, target.Id);
                Console.WriteLine($"详情: {detail.Id} | {detail.Name}");

                var webViewUrl = await spider.TakePendingWebViewUrlAsync();
                Console.WriteLine($"messageToDart WebView URL: {webViewUrl ?? "(null)"}");

                var ok = !string.IsNullOrWhiteSpace(webViewUrl)
                         && webViewUrl.Contains("/website", StringComparison.OrdinalIgnoreCase);
                Console.WriteLine(ok ? "✓ 已取到配置中心网页地址" : "✗ 未取到配置中心网页地址");
                return ok ? 0 : 1;
            }
            catch (Exception ex)
            {
                Console.WriteLine($"✗ {ex.GetType().Name}: {ex.Message}");
                return 1;
            }
            finally
            {
                try { await catVodHost.StopAsync(); } catch { }
                try { await nodeManager.StopAsync(); } catch { }
            }
        }

        /// <summary>
        /// 播放历史写入诊断：确认 SQLite 外键是否把 MediaItemId=0 的历史写入挡掉。
        /// 用法：dotnet run --project winui/PickTV.Test -- --history-test
        /// </summary>
        /// <summary>
        /// 字幕功能自检（无网络、无 GUI）：文件名规则、内嵌轨副字幕选择、zip 安全解压、assrt 响应解析。
        /// 用法：dotnet run --project winui/PickTV.Test -- --subtitle-test
        /// </summary>
        private static int RunPreloadCacheSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== 预加载缓存自检 ===");

            var temp = Path.Combine(Path.GetTempPath(), "picktv-preload-selfcheck-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(temp);
            var file = Path.Combine(temp, "next_episode.json");
            try
            {
                var source = new PlaybackSource
                {
                    Url = "https://cdn.example.com/ep2.m3u8",
                    Headers = new Dictionary<string, string> { ["Referer"] = "https://example.com" },
                    ManifestKind = "HLS",
                    Danmakus = new List<DanmakuSource>
                    {
                        new() { Url = "https://dm.example.com/2.xml", Format = "dandan" }
                    },
                };
                var key = PreloadCache.BuildKey("site1", "line1", "https://example.com/ep2");

                var cache = new PreloadCache(file);
                Check(PreloadCache.BuildKey("a", "b", "c") == "a|b|c", "BuildKey：拼接稳定");
                Check(cache.Count == 0, "初始为空");
                Check(!cache.TryGet("missing", out _), "TryGet：缺失 key 不命中");

                cache.Put(key, source);
                Check(cache.Count == 1, "Put：条目数 +1");
                Check(cache.Contains(key), "Contains：写入后命中");
                Check(cache.TryGet(key, out var got) && got != null, "TryGet：命中");
                Check(got!.Url == source.Url, "TryGet：URL 一致");
                Check(got.Headers.TryGetValue("Referer", out var referer) && referer == "https://example.com", "TryGet：请求头一致");
                Check(got.ManifestKind == "HLS", "TryGet：格式一致");
                Check(got.Danmakus.Count == 1 && got.Danmakus[0].Url == "https://dm.example.com/2.xml", "TryGet：弹幕源一致");
                Check(cache.GetStats().Count == 1 && cache.GetStats().TotalHits == 1, "GetStats：命中计数");

                // 持久化：另一个实例应能从同一文件读到
                var reloaded = new PreloadCache(file);
                Check(reloaded.TryGet(key, out var persisted) && persisted!.Url == source.Url, "持久化：新实例仍能读到");

                // 过期：TTL 为零时随即失效并被移除
                var expiring = new PreloadCache(file);
                expiring.Options.Expire = TimeSpan.Zero;
                Check(!expiring.Contains(key), "过期：Contains 不命中");
                Check(expiring.Count == 0, "过期：条目已被移除");

                // 条数上限：只保留最近使用的
                var limited = new PreloadCache(file);
                limited.Clear();
                limited.Options.MaxEntries = 2;
                var keyA = PreloadCache.BuildKey("s", "l", "a");
                var keyB = PreloadCache.BuildKey("s", "l", "b");
                var keyC = PreloadCache.BuildKey("s", "l", "c");
                limited.Put(keyA, source);
                Thread.Sleep(10);
                limited.Put(keyB, source);
                Thread.Sleep(10);
                limited.Put(keyC, source);
                Check(limited.Count == 2, "上限：最多保留 2 条");
                Check(!limited.Contains(keyA), "上限：最旧条目被淘汰");
                Check(limited.Contains(keyC), "上限：最新条目保留");

                var removed = limited.Clear();
                Check(removed == 2 && limited.Count == 0, "Clear：清空计数");
                Check(!File.Exists(file), "Clear：文件被删除");

                // 损坏文件不应抛异常
                File.WriteAllText(file, "{ not json");
                var corrupt = new PreloadCache(file);
                Check(corrupt.Count == 0, "损坏文件：安全降级为空");
                corrupt.Put(key, source);
                Check(corrupt.Count == 1, "损坏文件：仍可继续写入");
            }
            finally
            {
                try
                {
                    Directory.Delete(temp, recursive: true);
                }
                catch
                {
                    // 清理失败忽略。
                }
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// 从测试输出目录向上定位仓库里的 third_party/libmpv（本地预置的 libmpv）。
        /// </summary>
        private static string? FindRepoLibMpvDir()
        {
            var dir = new DirectoryInfo(AppContext.BaseDirectory);
            while (dir != null)
            {
                var candidate = Path.Combine(dir.FullName, "third_party", "libmpv");
                if (Directory.Exists(candidate))
                {
                    return candidate;
                }

                dir = dir.Parent;
            }

            return null;
        }

        private static void CopyDirectory(string source, string destination)
        {
            Directory.CreateDirectory(destination);
            foreach (var file in Directory.GetFiles(source))
            {
                File.Copy(file, Path.Combine(destination, Path.GetFileName(file)), overwrite: true);
            }

            foreach (var dir in Directory.GetDirectories(source))
            {
                CopyDirectory(dir, Path.Combine(destination, Path.GetFileName(dir)));
            }
        }

        /// <summary>
        /// 用真实 bundle 的 scripts 目录验证 libmpv 能否加载 uosc / uosc_danmaku（弹幕与控制条前提）。
        /// 用法：dotnet run --project winui/PickTV.Test -- --mpv-bundle-test
        /// </summary>
        private static int RunMpvBundleSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition) failures++;
            }

            Console.WriteLine("=== libmpv 加载真实 bundle 脚本自检 ===");

            var libDir = FindRepoLibMpvDir();
            if (libDir != null)
            {
                var pathEnv = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
                Environment.SetEnvironmentVariable("PATH", libDir + Path.PathSeparator + pathEnv);
            }

            var bundle = libDir == null
                ? null
                : Path.GetFullPath(Path.Combine(libDir, "..", "mpv-Yaozhi", "portable_config"));
            var bundleScripts = bundle == null ? null : Path.Combine(bundle, "scripts");
            Check(bundleScripts != null && Directory.Exists(bundleScripts), "找到真实 bundle scripts: " + (bundleScripts ?? "(无)"));

            if (bundleScripts == null || !Directory.Exists(bundleScripts))
            {
                Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
                return failures == 0 ? 0 : 1;
            }

            var temp = Path.Combine(Path.GetTempPath(), "picktv-mpv-bundle-" + Guid.NewGuid().ToString("N"));
            // 复制 bundle 的脚本及其依赖目录（script-modules 等），否则 uosc 的 require 会失败。
            foreach (var dir in new[] { "scripts", "script-modules", "script-assets", "script-opts", "fonts" })
            {
                var source = Path.Combine(bundle!, dir);
                if (Directory.Exists(source))
                {
                    CopyDirectory(source, Path.Combine(temp, dir));
                }
            }

            // 用最小 mpv.conf 避免真实 conf 的 vo=gpu-next 在没有窗口时出问题。
            File.WriteAllText(Path.Combine(temp, "mpv.conf"), "vo=null\nao=null\nidle=yes\n");

            // 弹幕选项探针：以与 uosc_danmaku 相同的 read_options(identifier) 读取合并后的脚本选项，
            // 证明 bundle/script-opts/uosc_danmaku.conf 在 libmpv（config=yes）下真正生效，
            // 而不是回退到模块默认值（auto_load=false → 不自动加载弹幕、也没有弹幕菜单项）。
            var dmProbeLog = Path.Combine(temp, "danmaku-probe.log");
            var dmProbe = Path.Combine(temp, "danmaku-probe.lua");
            File.WriteAllText(
                dmProbe,
                "local o={auto_load=false,autoload_for_url=false,api_server='',fallback_server=''}\n" +
                "require('mp.options').read_options(o,'uosc_danmaku')\n" +
                "local f=io.open([[" + dmProbeLog + "]],'a')\n" +
                "if f then f:write('auto_load='..tostring(o.auto_load)..' url='..tostring(o.autoload_for_url)..' api='..tostring(o.api_server)..' fb='..tostring(o.fallback_server)..'\\n') f:close() end\n",
                new System.Text.UTF8Encoding(false));

            var saved = MpvPaths.BundleConfigDirOverride;
            MpvPaths.BundleConfigDirOverride = temp;
            try
            {
                var logs = new System.Collections.Concurrent.ConcurrentQueue<string>();
                var player = new PickTV.Player.Services.MpvPlayer();
                player.LogMessage += (_, message) => logs.Enqueue(message);
                player.ErrorOccurred += (_, message) => logs.Enqueue("[error] " + message);
                player.SetOptionString("terminal", "no");
                player.Initialize(IntPtr.Zero);
                Thread.Sleep(5000);

                // 运行期探针：读取 uosc_danmaku 实际生效的脚本选项。
                player.Command(new[] { "load-script", dmProbe });
                Thread.Sleep(1500);

                var margins = player.GetPropertyString("user-data/osc/margins");
                // 必须在 Dispose 之前读取：Dispose 后 mpv 句柄已销毁，属性一律为空。
                var fontsProp = player.GetPropertyString("sub-fonts-dir");
                var danmakuProbe = File.Exists(dmProbeLog) ? File.ReadAllText(dmProbeLog).Replace("\n", " | ") : "(无)";
                var scriptErrors = logs.Where(l =>
                    l.Contains("error", StringComparison.OrdinalIgnoreCase)
                    || l.Contains("not found", StringComparison.OrdinalIgnoreCase)
                    || l.Contains("failed", StringComparison.OrdinalIgnoreCase)).ToList();
                // uosc/uosc_danmaku 自身的 Lua 模块（lib/*、modules/*）必须能加载；
                // 空闲态下其它脚本报的 nil path / script-modules 相对路径错误与播放无关，仅打印。
                var uoscModuleErrors = scriptErrors.Where(l =>
                    l.Contains("lib/std", StringComparison.OrdinalIgnoreCase)
                    || l.Contains("lib/", StringComparison.OrdinalIgnoreCase) && l.Contains("not found", StringComparison.OrdinalIgnoreCase)
                    || l.Contains("modules/aes", StringComparison.OrdinalIgnoreCase)
                    || (l.Contains("uosc", StringComparison.OrdinalIgnoreCase) && l.Contains("not found", StringComparison.OrdinalIgnoreCase))).ToList();

                player.Dispose();

                Check(uoscModuleErrors.Count == 0, "uosc / uosc_danmaku 自身模块加载成功（" + uoscModuleErrors.Count + " 条错误）");

                Check(fontsProp.Contains("fonts", StringComparison.OrdinalIgnoreCase),
                    "sub-fonts-dir 指向 bundle/fonts（uosc 图标字体，当前=" + fontsProp + "）");
                Check(danmakuProbe.Contains("auto_load=true", StringComparison.OrdinalIgnoreCase)
                      && danmakuProbe.Contains("url=true", StringComparison.OrdinalIgnoreCase)
                      && danmakuProbe.Contains("https://danmu.cynn.top", StringComparison.OrdinalIgnoreCase),
                    "uosc_danmaku.conf 已生效（自动加载/URL弹幕/api_server；probe=" + danmakuProbe.Trim() + "）");
                Check(true, "空闲态其它脚本提示（仅供参考）: " + scriptErrors.Count + " 条，margins=" + margins);
                foreach (var line in scriptErrors.Take(12)) Console.WriteLine("  [err] " + line);

                var i = 0;
                foreach (var line in logs) { if (i++ < 25) Console.WriteLine("  [mpv] " + line); }
            }
            catch (Exception ex)
            {
                Check(false, "bundle 自检异常: " + ex.Message);
            }
            finally
            {
                MpvPaths.BundleConfigDirOverride = saved;
                try { Directory.Delete(temp, recursive: true); } catch { }
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// libmpv config-dir 脚本自动加载自检（单独一个新进程/首实例，排除多实例干扰）。
        /// 用法：dotnet run --project winui/PickTV.Test -- --mpv-config-test
        /// </summary>
        private static int RunMpvConfigScriptsSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition) failures++;
            }

            Console.WriteLine("=== libmpv config-dir 脚本自动加载自检 ===");

            var libDir = FindRepoLibMpvDir();
            if (libDir != null)
            {
                var pathEnv = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
                Environment.SetEnvironmentVariable("PATH", libDir + Path.PathSeparator + pathEnv);
            }

            var temp = Path.Combine(Path.GetTempPath(), "picktv-mpv-cfg-" + Guid.NewGuid().ToString("N"));
            var scriptsDir = Path.Combine(temp, "scripts");
            Directory.CreateDirectory(scriptsDir);
            Directory.CreateDirectory(Path.Combine(scriptsDir, "sub"));
            var log = Path.Combine(temp, "cfg.log");
            var subLog = Path.Combine(temp, "sub.log");

            File.WriteAllText(
                Path.Combine(scriptsDir, "probe.lua"),
                "local f=io.open([[" + log + "]], \"a\")\nif f then f:write(\"CFG_OK\\n\") f:close() end\n",
                new System.Text.UTF8Encoding(false));
            File.WriteAllText(
                Path.Combine(scriptsDir, "sub", "main.lua"),
                "local f=io.open([[" + subLog + "]], \"a\")\nif f then f:write(\"SUB_OK\\n\") f:close() end\n",
                new System.Text.UTF8Encoding(false));
            File.WriteAllText(Path.Combine(temp, "mpv.conf"), "vo=null\nao=null\nidle=yes\n");

            try
            {
                // libmpv 下 --config-dir 是 CLI-only（API 里设了不生效）；验证 scripts 列表选项
                // 是否接受「以逗号分隔的多个脚本文件」（生产环境据此显式加载 bundle 的 uosc 等）。
                var player = new PickTV.Player.Services.MpvPlayer();
                var cfgLogs2 = new System.Collections.Concurrent.ConcurrentQueue<string>();
                player.LogMessage += (_, message) => cfgLogs2.Enqueue(message);
                player.ErrorOccurred += (_, message) => cfgLogs2.Enqueue("[error] " + message);
                player.SetOptionString("terminal", "no");
                player.Initialize(IntPtr.Zero);
                // 生产环境用 load-script 命令逐个加载 bundle 脚本（mpv 的 config-dir 是 CLI-only，
                // 通过 API 设置不会触发脚本/配置加载）。
                player.Command(new[] { "load-script", Path.Combine(scriptsDir, "probe.lua") });
                player.Command(new[] { "load-script", Path.Combine(scriptsDir, "sub", "main.lua") });
                Thread.Sleep(2500);
                player.Dispose();
                var i3 = 0;
                foreach (var line in cfgLogs2) { if (i3++ < 10) Console.WriteLine("  [ls] " + line); }

                Check(File.Exists(log) && File.ReadAllText(log).Contains("CFG_OK"), "load-script 命令加载第一个脚本（顶层 .lua）");
                Check(File.Exists(subLog) && File.ReadAllText(subLog).Contains("SUB_OK"), "load-script 命令加载第二个脚本（子目录 main.lua）");

                // === 追加：确认 libmpv 下 script-opts/*.conf 的读取方式 ===
                // 生产关注点：bundle/script-opts/uosc_danmaku.conf（auto_load=yes、api_server 等）
                // 与 uosc.conf 是否生效。此前 libmpv 只手动 load-config-file(mpv.conf) + load-script，
                // 从不读取 script-opts/*.conf → 弹幕不自动加载、也没有弹幕菜单项。
                var autoTemp = Path.Combine(Path.GetTempPath(), "picktv-mpv-autocfg-" + Guid.NewGuid().ToString("N"));
                Directory.CreateDirectory(Path.Combine(autoTemp, "scripts"));
                Directory.CreateDirectory(Path.Combine(autoTemp, "script-opts"));
                var autoLog = Path.Combine(autoTemp, "autoprobe.log");
                File.WriteAllText(
                    Path.Combine(autoTemp, "scripts", "autoprobe.lua"),
                    "local o={marker='default'}\n" +
                    "require('mp.options').read_options(o,'autoprobe')\n" +
                    "local f=io.open([[" + autoLog + "]], 'a')\n" +
                    "if f then f:write('marker='..tostring(o.marker)..'\\n') f:close() end\n",
                    new System.Text.UTF8Encoding(false));
                File.WriteAllText(Path.Combine(autoTemp, "script-opts", "autoprobe.conf"), "marker=hello\n");
                File.WriteAllText(Path.Combine(autoTemp, "mpv.conf"), "vo=null\nao=null\nidle=yes\n");

                void RunAuto(string label, bool enableConfig, string? apiScriptOpts = null)
                {
                    try { if (File.Exists(autoLog)) File.Delete(autoLog); } catch { }
                    var savedBundle = MpvPaths.BundleConfigDirOverride;
                    MpvPaths.BundleConfigDirOverride = autoTemp;
                    try
                    {
                        var probe = new PickTV.Player.Services.MpvPlayer();
                        probe.SetOptionString("terminal", "no");
                        probe.SetOptionString("config-dir", autoTemp);
                        if (enableConfig) probe.SetOptionString("config", "yes");
                        if (apiScriptOpts != null) probe.SetOptionString("script-opts", apiScriptOpts);
                        probe.Initialize(IntPtr.Zero);
                        Thread.Sleep(2000);
                        probe.Dispose();
                    }
                    finally { MpvPaths.BundleConfigDirOverride = savedBundle; }
                    var txt = File.Exists(autoLog) ? File.ReadAllText(autoLog).Replace("\n", " | ") : "(无)";
                    Console.WriteLine($"  [{label}] autoprobe.log: {txt.Trim()}");
                }

                RunAuto("config-dir only", false);
                RunAuto("config-dir + config=yes", true);
                RunAuto("config-dir + config=yes + api script-opts", true, "autoprobe-marker=api");

                try { Directory.Delete(autoTemp, recursive: true); } catch { }
            }
            catch (Exception ex)
            {
                Check(false, "config-dir 自检异常: " + ex.Message);
            }
            finally
            {
                try { Directory.Delete(temp, recursive: true); } catch { }
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// 一起看（watch party）离线自检：房间码、邀请链接、JSON 往返、播放纠正、服务器地址规范化。
        /// 用法：dotnet run --project winui/PickTV.Test -- --watchparty-test
        /// </summary>
        private static int RunWatchPartySelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition) failures++;
            }

            Console.WriteLine("=== 一起看（watch party）自检 ===");

            Check(WatchPartyProtocol.NormalizeRoomCode(" abcd12 ") == "ABCD12", "房间码：去空格并大写");
            Check(WatchPartyProtocol.IsValidRoomCode("ABCD12"), "房间码：合法");
            Check(!WatchPartyProtocol.IsValidRoomCode("ABCD1O"), "房间码：排除易混字符 O");
            Check(!WatchPartyProtocol.IsValidRoomCode("ABC"), "房间码：长度不足");

            var invite = PartyInvite.Parse("picktv://party?server=https%3A%2F%2Fparty.example.com&room=abcd12");
            Check(invite != null && invite.Server == "https://party.example.com" && invite.RoomCode == "ABCD12", "邀请：解析 https 公网地址");
            Check(PartyInvite.Parse("picktv://party?server=http://party.example.com&room=ABCD12") == null, "邀请：拒绝 http 公网");
            Check(PartyInvite.Parse("picktv://party?server=http://192.168.1.10:8080&room=ABCD12") != null, "邀请：允许 http 局域网");
            Check(PartyInvite.Parse("picktv://play?id=1") == null, "邀请：拒绝非 party 链接");
            Check(PartyInvite.Parse("picktv://party?server=https://a.com&room=BAD") == null, "邀请：拒绝非法房间码");

            Check(WatchPartyApiClient.NormalizeServer("https://party.example.com/") == "https://party.example.com", "服务器：去尾斜杠");
            Check(WatchPartyApiClient.NormalizeServer("http://192.168.0.4:8080") == "http://192.168.0.4:8080", "服务器：允许私有 http");
            var rejected = false;
            try { WatchPartyApiClient.NormalizeServer("http://party.example.com"); } catch (FormatException) { rejected = true; }
            Check(rejected, "服务器：公网 http 被拒绝");

            var options = new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.CamelCase };
            var playback = new PlaybackState
            {
                Media = new MediaDescriptor { SiteKey = "s1", VodId = "v1", VodName = "剧名", Flag = "线路1", EpisodeName = "第1集", EpisodeIndex = 2 },
                PositionMs = 12345,
                DurationMs = 60000,
                Playing = true,
                Speed = 1.5,
                UpdatedAt = 999,
            };
            var json = JsonSerializer.Serialize(playback, options);
            var parsed = PlaybackState.FromJson(JsonDocument.Parse(json).RootElement);
            Check(parsed.Media.SiteKey == "s1" && parsed.Media.VodName == "剧名" && parsed.Media.EpisodeIndex == 2, "JSON：MediaDescriptor 往返");
            Check(parsed.PositionMs == 12345 && parsed.DurationMs == 60000 && parsed.Playing && Math.Abs(parsed.Speed - 1.5) < 0.001, "JSON：PlaybackState 往返");

            // 回归：updatedAt 是 Unix 毫秒（~1.7e12），必须按 64 位解析；用 int 会溢出 →
            // elapsed 变成天文数字 → 纠偏 seek 到片尾 → 播放列表自动跳集（一直切集）。
            var bigState = PlaybackState.FromJson(JsonDocument.Parse(
                """{"media":{},"positionMs":153709,"durationMs":1440000,"playing":true,"speed":1,"updatedAt":1717546647160}""").RootElement);
            Check(bigState.PositionMs == 153709 && bigState.DurationMs == 1440000, "JSON：大数 positionMs/durationMs 不溢出");
            Check(bigState.UpdatedAt == 1717546647160L, "JSON：大数 updatedAt 不溢出（跨端切集根因）");

            const string snapshotJson = """{"room":{"code":"ABCD12","hostId":"p1","controllerId":"p1","sequence":3,"mediaEpoch":1,"playback":{"positionMs":1000,"durationMs":2000,"playing":false,"speed":1,"updatedAt":0,"media":{}},"createdAt":1,"expiresAt":2},"participants":[{"id":"p1","nickname":"我","joinedAt":1,"active":true,"micBlocked":false,"canControl":true}],"messages":[{"id":"m1","participantId":"p2","nickname":"他","text":"hi","createdAt":1}]}""";
            var snapshot = RoomSnapshot.FromJson(JsonDocument.Parse(snapshotJson).RootElement);
            Check(snapshot.Room.Code == "ABCD12" && snapshot.Room.Sequence == 3, "JSON：RoomState 解析");
            Check(snapshot.Participants.Count == 1 && snapshot.Participants[0].Nickname == "我" && snapshot.Participants[0].CanControl, "JSON：Participant 解析");
            Check(snapshot.Messages.Count == 1 && snapshot.Messages[0].Text == "hi", "JSON：ChatMessage 解析");

            var coordinator = new PlaybackCoordinator();
            var paused = new PlaybackState { PositionMs = 10000, DurationMs = 60000, Playing = false, Speed = 1, UpdatedAt = 0 };
            Check(coordinator.Correction(paused, 10050, 1000).Kind == CorrectionKind.None, "纠正：误差 <300ms 不动作");
            Check(coordinator.Correction(paused, 11500, 1000).Kind == CorrectionKind.Seek, "纠正：暂停时漂移直接 seek");
            var playing = new PlaybackState { PositionMs = 10000, DurationMs = 60000, Playing = true, Speed = 1, UpdatedAt = 1000 };
            var rate = coordinator.Correction(playing, 9200, 1000);
            Check(rate.Kind == CorrectionKind.Rate && rate.Rate > 1, "纠正：播放中中等漂移走倍速微调");
            Check(coordinator.Correction(playing, 9900, 1000).Kind == CorrectionKind.None, "纠正：未纠正时 100ms 漂移不动作（进入阈值 200ms）");
            Check(coordinator.Correction(playing, 9900, 1000, correcting: true).Kind == CorrectionKind.Rate, "纠正：已纠正时 100ms 漂移继续收敛（退出阈值 80ms 滞回）");

            // 订阅源共享规则（对齐桌面端 _shareableConfigUrl / Android WatchPartySourceUrls）
            Check(WatchPartySourceSharing.Normalize("https://a.example.com/config.json") == "https://a.example.com/config.json", "共享源：https 保留");
            Check(WatchPartySourceSharing.Normalize("http://192.168.1.10:8080/a.json").Length > 0, "共享源：私有 http 保留");
            Check(WatchPartySourceSharing.Normalize("https://user:pass@a.com/x.json").Length == 0, "共享源：拒绝含凭据");
            Check(WatchPartySourceSharing.Normalize("https://a.com/x.json#frag").Length == 0, "共享源：拒绝 fragment");
            Check(WatchPartySourceSharing.Normalize("http://127.0.0.1/x.json").Length == 0, "共享源：拒绝回环");
            Check(WatchPartySourceSharing.Normalize("ftp://a.com/x.json").Length == 0, "共享源：拒绝非 http(s)");

            // 房间 MediaDescriptor → 本地线路/剧集匹配
            var lines = new List<PlayLine>
            {
                new() { Name = "线路1", Episodes = new List<Episode> { new() { Name = "第1集", Index = 0 }, new() { Name = "第2集", Index = 1 } } },
                new() { Name = "线路2", Episodes = new List<Episode> { new() { Name = "第1集", Index = 0 } } },
            };
            var byName = WatchPartyMediaMatcher.Match(new MediaDescriptor { Flag = "线路2", EpisodeName = "第1集", EpisodeIndex = 9 }, lines);
            Check(byName.Status == WatchPartyMatchStatus.Matched && byName.LineIndex == 1 && byName.EpisodeIndex == 0, "匹配：按线路名 + 集名");
            var byIndex = WatchPartyMediaMatcher.Match(new MediaDescriptor { Flag = "线路1", EpisodeName = "不存在的集", EpisodeIndex = 5 }, lines);
            Check(byIndex.Status == WatchPartyMatchStatus.Matched && byIndex.LineIndex == 0 && byIndex.EpisodeIndex == 1, "匹配：集名不符时回退集号并夹取");
            Check(WatchPartyMediaMatcher.Match(new MediaDescriptor { Flag = "线路9", EpisodeIndex = 0 }, lines).Status == WatchPartyMatchStatus.LineMissing, "匹配：线路缺失");
            Check(WatchPartyMediaMatcher.Match(new MediaDescriptor { Flag = "线路1", EpisodeIndex = 0 }, new List<PlayLine> { new() { Name = "线路1", Episodes = new List<Episode>() } }).Status == WatchPartyMatchStatus.EpisodeMissing, "匹配：剧集缺失");

            // 跨端集名常只差格式（安卓 "第5集" / WinUI "第05集"），应按数字匹配而非退回集号。
            var paddedLines = new List<PlayLine>
            {
                new() { Name = "独家8", Episodes = new List<Episode> { new() { Name = "第01集", Index = 0 }, new() { Name = "第05集", Index = 1 }, new() { Name = "第10集", Index = 2 } } },
            };
            var numberMatch = WatchPartyMediaMatcher.Match(new MediaDescriptor { Flag = "独家8", EpisodeName = "第5集", EpisodeIndex = 0 }, paddedLines);
            Check(numberMatch.Status == WatchPartyMatchStatus.Matched && numberMatch.EpisodeIndex == 1, "匹配：第5集 → 第05集（按集号数字匹配）");
            var numberMatch10 = WatchPartyMediaMatcher.Match(new MediaDescriptor { Flag = "独家8", EpisodeName = "EP10", EpisodeIndex = 0 }, paddedLines);
            Check(numberMatch10.Status == WatchPartyMatchStatus.Matched && numberMatch10.EpisodeIndex == 2, "匹配：EP10 → 第10集（英文前缀也按数字匹配）");

            // 房间所在集权威判定（忽略格式差异，但本机真的跳到别的集时要能识别出来）
            var roomEpisode = new MediaDescriptor { VodId = "923949", EpisodeName = "第01集", EpisodeIndex = 0 };
            var sameFormat = new MediaDescriptor { VodId = "923949", EpisodeName = "第1集", EpisodeIndex = 0 };
            var drifted = new MediaDescriptor { VodId = "923949", EpisodeName = "第02集", EpisodeIndex = 1 };
            Check(sameFormat.SameEpisodeContent(roomEpisode), "同集判定：第1集 与 第01集 视为同一集（忽略格式）");
            Check(!drifted.SameEpisodeContent(roomEpisode), "同集判定：本机跳到第02集 判定为不同集（应收敛回房主集）");

            // 同内容判定：不同订阅源但片名/集名一致时不应强行切源
            var hostMedia = new MediaDescriptor { SiteKey = "hostsite", VodName = "来自深渊 [253.4M]来自深渊01.mp4", EpisodeName = "[来自深渊]" };
            var localMedia = new MediaDescriptor { SiteKey = "localsite", VodName = "来自深渊 [253.4M]来自深渊01.mp4", EpisodeName = "[来自深渊]" };
            Check(!localMedia.SameEpisode(hostMedia) && localMedia.SameContent(hostMedia), "同内容：不同源但片名集名一致");
            Check(!localMedia.SameContent(new MediaDescriptor { VodName = "别的剧", EpisodeName = "[来自深渊]" }), "同内容：片名不同不算");

            // 一起看：本机用户操作识别（对齐安卓 PlaybackActivity 的播放回调）
            var detector = new WatchPartyLocalActionDetector();
            Check(detector.OnPosition(10_000, true, 1, 1_000) == WatchPartyLocalAction.None, "用户操作：首个位置采样不算拖动");
            Check(detector.OnPosition(11_000, true, 1, 2_000) == WatchPartyLocalAction.None, "用户操作：自然推进不算拖动");
            Check(detector.OnPosition(71_000, true, 1, 2_200) == WatchPartyLocalAction.Seek, "用户操作：位置跳变识别为拖动进度");
            Check(detector.OnPauseChanged(true, 3_000) == WatchPartyLocalAction.Pause, "用户操作：暂停");
            Check(detector.OnPosition(71_000, false, 1, 4_000) == WatchPartyLocalAction.None, "用户操作：暂停时首个位置采样建立基线");
            Check(detector.OnPosition(91_000, false, 1, 4_500) == WatchPartyLocalAction.Seek, "用户操作：暂停中拖动进度也识别");
            Check(detector.OnPauseChanged(false, 4_000) == WatchPartyLocalAction.Play, "用户操作：播放");
            Check(detector.OnPauseChanged(false, 4_500) == WatchPartyLocalAction.None, "用户操作：播放状态未变不重复上报");
            Check(detector.OnSpeedChanged(1.5, 5_000) == WatchPartyLocalAction.Speed, "用户操作：倍速");
            Check(detector.OnSpeedChanged(1.5, 5_100) == WatchPartyLocalAction.None, "用户操作：倍速未变不重复上报");

            // 一起看：应用远端状态的抑制窗口（回响过滤）
            var suppressed = new WatchPartyLocalActionDetector();
            suppressed.OnPosition(10_000, true, 1, 1_000);
            suppressed.Suppress(1_100, 800);
            Check(suppressed.OnPosition(50_000, true, 1, 1_200) == WatchPartyLocalAction.None, "抑制窗口：应用远端后的位置跳变不当作拖动");
            Check(suppressed.OnPauseChanged(true, 1_300) == WatchPartyLocalAction.None, "抑制窗口：应用远端后的暂停不当作本机操作");
            Check(suppressed.OnPauseChanged(false, 2_000) == WatchPartyLocalAction.Play, "抑制窗口：过期后的本机操作正常上报");

            // uosc_danmaku 手动选择锁补丁（自愈 + 幂等；不依赖具体 mpv 版本）
            var patchRoot = Path.Combine(Path.GetTempPath(), "picktv-danmaku-patch-" + Guid.NewGuid().ToString("N"));
            var ddanPath = Path.Combine(patchRoot, "scripts", "uosc_danmaku", "apis", "dandanplay.lua");
            var menuPath = Path.Combine(patchRoot, "scripts", "uosc_danmaku", "modules", "menu.lua");
            Directory.CreateDirectory(Path.GetDirectoryName(ddanPath)!);
            Directory.CreateDirectory(Path.GetDirectoryName(menuPath)!);
            File.WriteAllText(ddanPath,
                "function set_episode_id(input, from_menu, api_server, episode_number, request_options)\n" +
                "    from_menu = from_menu or false\n" +
                "    request_options = request_options or {}\n" +
                "    local selected_server = api_server\nend\n");
            File.WriteAllText(menuPath,
                "mp.register_script_message(\"load-danmaku\", function(animeTitle, episodeTitle, episodeId, api_server, episodeNumber)\n" +
                "    ENABLED = true\n    DANMAKU.anime = animeTitle\n    DANMAKU.episode = episodeTitle\n" +
                "    set_episode_id(episodeId, true, api_server, episodeNumber)\nend)\n");

            var previousOverride = PickTV.Player.Services.MpvPaths.BundleConfigDirOverride;
            PickTV.Player.Services.MpvPaths.BundleConfigDirOverride = patchRoot;
            try
            {
                PickTV.Player.Services.MpvPaths.EnsureDanmakuManualLockPatch();
                var ddanPatched = File.ReadAllText(ddanPath);
                var menuPatched = File.ReadAllText(menuPath);
                Check(ddanPatched.Contains("DANMAKU.manual_lock_path") && ddanPatched.Contains("request_options.from_history"),
                    "弹幕补丁：dandanplay.lua 插入手动优先保护");
                Check(menuPatched.Contains("DANMAKU.manual_lock_path = mp.get_property"),
                    "弹幕补丁：menu.lua 在手动加载时上锁");

                var ddanAfterSecond = File.ReadAllText(ddanPath);
                PickTV.Player.Services.MpvPaths.EnsureDanmakuManualLockPatch();
                Check(File.ReadAllText(ddanPath) == ddanAfterSecond, "弹幕补丁：重复调用幂等（不重复插入）");
            }
            finally
            {
                PickTV.Player.Services.MpvPaths.BundleConfigDirOverride = previousOverride;
                try { Directory.Delete(patchRoot, true); } catch { }
            }

            // 换源：线路/剧集对齐
            var switchLines = new List<PlayLine>
            {
                new PlayLine { Name = "线路1" }, // 无剧集，应被跳过
                new PlayLine { Name = "线路2" },
                new PlayLine { Name = "高清" },
            };
            switchLines[1].Episodes.Add(new Episode { Name = "第1集", Index = 0 });
            switchLines[1].Episodes.Add(new Episode { Name = "第2集", Index = 1 });
            switchLines[2].Episodes.Add(new Episode { Name = "EP01", Index = 0 });
            switchLines[2].Episodes.Add(new Episode { Name = "EP02", Index = 1 });

            Check(SourceSwitchMatcher.PickLine(switchLines, "高清")?.Name == "高清", "换源：优先同名且有剧集的线路");
            Check(SourceSwitchMatcher.PickLine(switchLines, "线路1")?.Name == "线路2", "换源：跳过没有剧集的线路");
            Check(SourceSwitchMatcher.PickLine(new List<PlayLine> { new PlayLine { Name = "空" } }, "空") == null, "换源：全都没有剧集返回 null");

            var currentEp = new Episode { Name = "第2集", Index = 1 };
            Check(SourceSwitchMatcher.FindEpisode(switchLines[2], currentEp)?.Name == "EP02", "换源：按集号把「第2集」对齐到「EP02」");
            Check(SourceSwitchMatcher.FindEpisode(switchLines[1], currentEp)?.Name == "第2集", "换源：集号相同按集名匹配");
            var noNumberLine = new PlayLine { Name = "x" };
            noNumberLine.Episodes.Add(new Episode { Name = "A", Index = 0 });
            noNumberLine.Episodes.Add(new Episode { Name = "B", Index = 1 });
            noNumberLine.Episodes.Add(new Episode { Name = "C", Index = 2 });
            Check(SourceSwitchMatcher.FindEpisode(noNumberLine, new Episode { Name = "特别篇", Index = 2 })?.Name == "C", "换源：无法解析集号时按索引兜底");
            Check(SourceSwitchMatcher.FindEpisode(switchLines[1], null)?.Name == "第1集", "换源：没有当前集时回到第一集");

            Console.WriteLine();
            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// libmpv Lua 自检（无网络、无 GUI）：验证该 libmpv 构建能执行 Lua 脚本。
        /// uosc / uosc_danmaku 弹幕脚本依赖 Lua，缺 Lua 的构建无法复刻 yaozhi 弹幕匹配。
        /// 用法：dotnet run --project winui/PickTV.Test -- --mpv-lua-test
        /// </summary>
        private static int RunMpvLuaSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition) failures++;
            }

            Console.WriteLine("=== libmpv Lua 脚本自检 ===");

            var libDir = FindRepoLibMpvDir();
            if (libDir != null)
            {
                // 让 MpvNativeLibrary 的候选目录（含 PATH）能看到本地预置的 libmpv。
                var path = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
                Environment.SetEnvironmentVariable("PATH", libDir + Path.PathSeparator + path);
            }

            var temp = Path.Combine(Path.GetTempPath(), "picktv-mpv-lua-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(temp);
            var logPath = Path.Combine(temp, "probe.log");
            var luaPath = Path.Combine(temp, "probe.lua");
            File.WriteAllText(
                luaPath,
                "local f=io.open([[" + logPath + "]], \"a\")\nif f then f:write(\"LUA_OK\\n\") f:close() end\n",
                new System.Text.UTF8Encoding(false));

            try
            {
                var player = new PickTV.Player.Services.MpvPlayer();
                var logs = new System.Collections.Concurrent.ConcurrentQueue<string>();
                player.LogMessage += (_, message) => logs.Enqueue(message);
                var lastError = string.Empty;
                player.ErrorOccurred += (_, message) => { lastError = message; logs.Enqueue("[error] " + message); };

                void TryOption(string key, string value)
                {
                    lastError = string.Empty;
                    player.SetOptionString(key, value);
                    Console.WriteLine($"  option {key} = {(string.IsNullOrEmpty(lastError) ? "ok" : lastError)}");
                }

                TryOption("vo", "null");
                TryOption("ao", "null");
                TryOption("idle", "yes");
                TryOption("terminal", "no");
                TryOption("load-scripts", "yes");
                // 注意：--script 只是 CLI 别名，mpv_set_option_string 必须用规范名 scripts。
                TryOption("scripts", luaPath);
                // UTF-8 选项值（中文标题）也要能正确编组。
                TryOption("force-media-title", "中文标题测试");

                player.Initialize(IntPtr.Zero);

                // 光标/输入选项：libmpv 模式下 uosc 控件显示与鼠标自动隐藏依赖这些（进程模式由命令行下发）。
                try
                {
                    var cursor = player.GetPropertyString("input-cursor");
                    var autohide = player.GetPropertyString("cursor-autohide");
                    Check(cursor == "yes", "libmpv input-cursor=yes（当前=" + cursor + "）");
                    Check(!string.IsNullOrEmpty(autohide) && autohide != "no", "libmpv cursor-autohide=" + autohide);
                }
                catch (Exception optEx)
                {
                    Check(false, "读取光标选项失败: " + optEx.Message);
                }

                // 回归：mpv_command 必须以 NULL 结尾的 UTF-8 指针数组调用，否则 AccessViolation 闪退。
                try
                {
                    player.Command(new[] { "show-text", "probe 中文" });
                    player.SetProperty("pause", true);
                    player.SetProperty("pause", false);
                    Check(true, "mpv_command / SetProperty 不崩溃（NULL 结尾 + UTF-8）");
                }
                catch (Exception cmdEx)
                {
                    Check(false, "mpv_command 调用失败: " + cmdEx.Message);
                }

                Thread.Sleep(2500);
                player.Dispose();

                var ok = File.Exists(logPath) && File.ReadAllText(logPath).Contains("LUA_OK");
                Check(ok, "libmpv 执行 Lua 脚本（uosc/uosc_danmaku 弹幕脚本依赖）");

                // bundle 配置/脚本的加载机制由 --mpv-config-test 单独验证（load-script 命令）。
                var index = 0;
                foreach (var line in logs)
                {
                    if (index++ < 40) Console.WriteLine("  [mpv] " + line);
                }
            }
            catch (Exception ex)
            {
                Check(false, "Lua 自检异常: " + ex.Message);
            }
            finally
            {
                try { Directory.Delete(temp, recursive: true); } catch { }
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// libmpv 自检（无网络、无 GUI）：定位并加载 libmpv-2.dll / mpv-2.dll，读取 client API 版本。
        /// 用法：dotnet run --project winui/PickTV.Test -- --mpv-lib-test
        /// </summary>
        [System.Runtime.InteropServices.UnmanagedFunctionPointer(System.Runtime.InteropServices.CallingConvention.Cdecl)]
        private delegate IntPtr MpvApiVersionDelegate();

        private static int RunMpvLibSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition) failures++;
            }

            Console.WriteLine("=== libmpv 自检 ===");

            // 先找测试输出目录，再从仓库往上找 third_party/libmpv（本地预置）。
            var path = MpvNativeLibrary.ResolvePath();
            if (path == null)
            {
                var dir = new DirectoryInfo(AppContext.BaseDirectory);
                while (dir != null && !Directory.Exists(Path.Combine(dir.FullName, "third_party", "libmpv")))
                {
                    dir = dir.Parent;
                }

                if (dir != null)
                {
                    path = MpvNativeLibrary.FindInDirectory(Path.Combine(dir.FullName, "third_party", "libmpv"));
                }
            }

            Check(path != null, "定位 libmpv: " + (path ?? "(未找到 libmpv-2.dll / mpv-2.dll)"));
            if (path != null)
            {
                var loaded = System.Runtime.InteropServices.NativeLibrary.TryLoad(path, out var handle);
                Check(loaded && handle != IntPtr.Zero, "加载 libmpv");

                if (loaded && handle != IntPtr.Zero)
                {
                    try
                    {
                        var export = System.Runtime.InteropServices.NativeLibrary.GetExport(handle, "mpv_client_api_version");
                        var fn = System.Runtime.InteropServices.Marshal.GetDelegateForFunctionPointer<MpvApiVersionDelegate>(export);
                        var raw = fn().ToInt64();
                        var version = $"{((raw >> 16) & 0xFFFF)}.{raw & 0xFFFF}";
                        Check(raw > 0, "mpv_client_api_version = " + version);
                    }
                    catch (Exception ex)
                    {
                        Check(false, "读取 API 版本失败: " + ex.Message);
                    }
                    finally
                    {
                        System.Runtime.InteropServices.NativeLibrary.Free(handle);
                    }
                }
            }

            // DllImport 解析器使用的候选命名/目录逻辑。
            Check(MpvNativeLibrary.FileNames.Contains("libmpv-2.dll"), "解析器支持 libmpv-2.dll 命名");
            Check(MpvNativeLibrary.FileNames.Contains("mpv-2.dll"), "解析器支持 mpv-2.dll 命名");

            // 回归：设置里配置了 Player.MpvPath（mpv.exe）时，选择 libmpv 仍应走 libmpv，
            // 不能被「显式 mpv.exe 最优先」的分支抢占（用户实测踩过）。
            var libDir = FindRepoLibMpvDir();
            if (libDir != null)
            {
                var pathEnv = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
                Environment.SetEnvironmentVariable("PATH", libDir + Path.PathSeparator + pathEnv);
            }

            if (libDir != null)
            {
                var bundleExe = Path.GetFullPath(Path.Combine(libDir, "..", "mpv-Yaozhi", "mpv.exe"));
                Check(File.Exists(bundleExe), "找到用于回归的 mpv.exe: " + bundleExe);
                if (File.Exists(bundleExe))
                {
                    var savedPath = MpvPlayerFactory.ConfiguredPath;
                    var savedPrefer = MpvPlayerFactory.PreferProcessMode;
                    try
                    {
                        MpvPlayerFactory.ConfiguredPath = bundleExe;
                        MpvPlayerFactory.PreferProcessMode = false;
                        var availability = MpvPlayerFactory.Detect();
                        Check(availability.Mode == MpvPlayerMode.LibMpv,
                            "配置 mpv.exe + 选择 libmpv → Detect=LibMpv（不被 mpv.exe 抢占）");
                    }
                    finally
                    {
                        MpvPlayerFactory.ConfiguredPath = savedPath;
                        MpvPlayerFactory.PreferProcessMode = savedPrefer;
                    }
                }
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// 安卓蜘蛛代理路由自检（无网络、无 GUI）：地址规整、dex 站点判定、端点 key 与转义。
        /// 用法：dotnet run --project winui/PickTV.Test -- --android-proxy-test
        /// </summary>
        private static int RunAndroidProxySelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== 安卓蜘蛛代理路由自检 ===");

            // 地址规整
            Check(AndroidSpiderProxySettings.NormalizeBaseUrl(null) == "", "地址：空值");
            Check(AndroidSpiderProxySettings.NormalizeBaseUrl("  ") == "", "地址：空白");
            Check(AndroidSpiderProxySettings.NormalizeBaseUrl("192.168.0.5:9978") == "http://192.168.0.5:9978", "地址：补 http");
            Check(AndroidSpiderProxySettings.NormalizeBaseUrl("http://192.168.0.5:9978/") == "http://192.168.0.5:9978", "地址：去尾斜杠");
            Check(AndroidSpiderProxySettings.NormalizeBaseUrl("https://a/b/") == "https://a/b", "地址：保留 https 与路径");

            // 只有 dex 类站点走安卓代理
            var csp = new Site { Key = "nodejs_demo", RawKey = "Demo", Api = "csp_DemoAmns" };
            var slash = new Site { Key = "x", Api = "/spider/x" };
            var node = new Site { Key = "nodejs_y", Api = "node://local/spider/y/3" };
            Check(AndroidSpiderProxyRouting.ShouldRoute(csp, true), "路由：csp_ 站点命中");
            Check(AndroidSpiderProxyRouting.ShouldRoute(slash, true), "路由：/spider/ 站点命中");
            Check(!AndroidSpiderProxyRouting.ShouldRoute(csp, false), "路由：总开关关闭时不走");
            Check(!AndroidSpiderProxyRouting.ShouldRoute(node, true), "路由：Node 站点不命中");
            Check(!AndroidSpiderProxyRouting.ShouldRoute(null, true), "路由：空站点不命中");

            // 端点 key：原始 key > 去 nodejs_ 前缀 > csp_ 后类名
            Check(AndroidSpiderProxyRouting.ResolveSiteKey(csp) == "Demo", "key：优先 RawKey");
            Check(AndroidSpiderProxyRouting.ResolveSiteKey(new Site { Key = "nodejs_demo", Api = "csp_DemoAmns" }) == "demo", "key：去 nodejs_ 前缀");
            Check(AndroidSpiderProxyRouting.ResolveSiteKey(new Site { Api = "csp_DemoAmns" }) == "DemoAmns", "key：退回类名");

            // 端点拼装
            Check(AndroidSpiderProxyRouting.BuildEndpoint("http://192.168.0.5:9978/", csp, "home")
                == "http://192.168.0.5:9978/spider/Demo/3/home", "端点：home");
            Check(AndroidSpiderProxyRouting.BuildEndpoint("http://192.168.0.5:9978", csp, "player")
                == "http://192.168.0.5:9978/spider/Demo/3/play", "端点：player→play");
            Check(AndroidSpiderProxyRouting.BuildEndpoint("http://192.168.0.5:9978", new Site { RawKey = "我 的" }, "search")
                == "http://192.168.0.5:9978/spider/%E6%88%91%20%E7%9A%84/3/search", "端点：key 转义");

            Console.WriteLine();
            Console.WriteLine(failures == 0 ? "全部通过" : $"失败 {failures} 项");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// 起播加速自检（无网络、无 GUI）：参数夹取、候选线路匹配、端到端打点、详情缓存、默认 UA。
        /// 用法：dotnet run --project winui/PickTV.Test -- --startup-test
        /// </summary>
        private static int RunStartupSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== 起播加速自检 ===");

            // 参数夹取
            var options = new StartupOptions();
            options.ApplyMaxLines(99);
            Check(options.MaxLines == StartupOptions.MaxMaxLines, "Options：MaxLines 上限夹取");
            options.ApplyMaxLines(0);
            Check(options.MaxLines == StartupOptions.MinMaxLines, "Options：MaxLines 下限夹取");
            options.ApplyProbeTimeoutMs(1);
            Check(options.ProbeTimeoutMs == StartupOptions.MinProbeTimeoutMs, "Options：ProbeTimeout 下限夹取");
            options.ApplySwitchAfterMs(99999);
            Check(options.SwitchAfterMs == StartupOptions.MaxSwitchAfterMs, "Options：SwitchAfter 上限夹取");
            options.ApplyStartBufferMs(99999);
            Check(options.StartBufferMs == StartupOptions.MaxStartBufferMs, "Options：StartBuffer 上限夹取");

            // 默认 UA
            var withUa = HttpHeaderDefaults.WithDefaultUserAgent(new Dictionary<string, string> { ["Referer"] = "x" });
            Check(withUa.TryGetValue("User-Agent", out var addedUa) && addedUa == HttpHeaderDefaults.BrowserUserAgent, "UA：缺失时补默认");
            var keptUa = HttpHeaderDefaults.WithDefaultUserAgent(new Dictionary<string, string> { ["user-agent"] = "custom" });
            Check(HttpHeaderDefaults.Has(keptUa, "User-Agent") && keptUa["user-agent"] == "custom", "UA：已有则保留");

            // HLS 判定
            Check(StartupProbe.IsHls("https://x/a.m3u8", null), "IsHls：扩展名");
            Check(StartupProbe.IsHls("https://x/play?type=1.m3u8&t=2", null), "IsHls：query 里的扩展名");
            Check(StartupProbe.IsHls("https://x/a", "application/vnd.apple.mpegurl"), "IsHls：format");
            Check(!StartupProbe.IsHls("https://x/a.mp4", null), "IsHls：mp4 不算");
            Check(Preconnect.IsLoopback("127.0.0.1") && Preconnect.IsLoopback("localhost"), "Preconnect：loopback 识别");

            // 并线候选：选中优先 + 名称/集号匹配 + 上限
            var line1 = new PlayLine { Name = "线路1" };
            line1.Episodes.Add(new Episode { Name = "第1集", Url = "https://a/1", Index = 0 });
            line1.Episodes.Add(new Episode { Name = "第2集", Url = "https://a/2", Index = 1 });
            var line2 = new PlayLine { Name = "线路2" };
            line2.Episodes.Add(new Episode { Name = "第1集", Url = "https://b/1", Index = 0 });
            line2.Episodes.Add(new Episode { Name = "第2集", Url = "https://b/2", Index = 1 });
            var line3 = new PlayLine { Name = "线路3" };
            line3.Episodes.Add(new Episode { Name = "EP2", Url = "https://c/2", Index = 0 });
            var line4 = new PlayLine { Name = "线路4" };
            line4.Episodes.Add(new Episode { Name = "无关", Url = "https://d/x", Index = 0 });
            var lines = new List<PlayLine> { line1, line2, line3, line4 };
            var selected = line1.Episodes[1];

            var candidates = StartupRace.BuildCandidates(line1, selected, lines, 3);
            Check(candidates.Count == 3, "BuildCandidates：按 maxLines 截断");
            Check(ReferenceEquals(candidates[0].Line, line1) && ReferenceEquals(candidates[0].Episode, selected), "BuildCandidates：选中线路优先");
            Check(candidates.Any(c => ReferenceEquals(c.Line, line2)), "BuildCandidates：按集名匹配线路2");
            Check(candidates.Any(c => ReferenceEquals(c.Line, line3)), "BuildCandidates：按集号匹配线路3");
            Check(!candidates.Any(c => ReferenceEquals(c.Line, line4)), "BuildCandidates：无同集线路排除");

            var site = new Site { Key = "site", Name = "站" };
            Check(StartupRace.CanRace(new StartupOptions(), site, selected), "CanRace：http 剧集可竞速");
            Check(!StartupRace.CanRace(new StartupOptions { RaceEnabled = false }, site, selected), "CanRace：关闭时不可");
            Check(!StartupRace.CanRace(new StartupOptions(), site, new Episode { Name = "x", Url = "magnet:?xt=1" }), "CanRace：非 http 不可");

            // 端到端打点
            var trace = new StartupTrace(_ => { });
            trace.Begin("site", "线路1", "第2集");
            trace.Resolved("race", false);
            trace.Submitted();
            trace.Ready();
            trace.FirstFrame();
            Check(trace.LastLog != null && trace.LastLog.Contains("source=race") && trace.LastLog.Contains("outcome=ok"), "StartupTrace：source/outcome");
            Check(trace.LastLog != null && trace.LastLog.Contains("firstFrameMs="), "StartupTrace：包含 firstFrameMs");

            // 详情缓存：取出即消费 + 条数封顶
            var detailCache = new DetailCache();
            detailCache.Put("s", "1", new VodItem { Id = "1", Name = "剧" });
            Check(detailCache.Contains("s", "1"), "DetailCache：写入命中");
            var taken = detailCache.Take("s", "1");
            Check(taken != null && taken.Id == "1", "DetailCache：取出内容");
            Check(!detailCache.Contains("s", "1"), "DetailCache：取出即消费");

            for (var i = 0; i < 41; i++)
            {
                detailCache.Put("s", i.ToString(), new VodItem { Id = i.ToString() });
            }
            Check(detailCache.Count == 40, "DetailCache：条数封顶 40");
            Check(!detailCache.Contains("s", "0"), "DetailCache：最旧被淘汰");
            Check(detailCache.Contains("s", "40"), "DetailCache：最新保留");
            Check(detailCache.TryGet("s", "40") != null && detailCache.Contains("s", "40"), "DetailCache：TryGet 非消费");

            // 历史预加载选项
            var historyOptions = new StartupOptions();
            historyOptions.ApplyHistoryPreloadCount(99);
            Check(historyOptions.HistoryPreloadCount == StartupOptions.MaxHistoryPreloadCount, "Options：HistoryPreloadCount 上限夹取");
            historyOptions.ApplyHistoryPreloadCount(0);
            Check(historyOptions.HistoryPreloadCount == StartupOptions.MinHistoryPreloadCount, "Options：HistoryPreloadCount 下限夹取");
            Check(historyOptions.HistoryPreloadEnabled, "Options：HistoryPreload 默认开启");

            // 历史 → 线路/剧集匹配
            var histDetail = new VodItem { Id = "d1", Name = "剧" };
            var histLine1 = new PlayLine { Name = "线路1" };
            histLine1.Episodes.Add(new Episode { Name = "第1集", Url = "https://a/1", Index = 0 });
            histLine1.Episodes.Add(new Episode { Name = "第2集", Url = "https://a/2", Index = 1 });
            var histLine2 = new PlayLine { Name = "高清" };
            histLine2.Episodes.Add(new Episode { Name = "21", Url = "https://b/21", Index = 0 });
            histDetail.PlayLines.Add(histLine1);
            histDetail.PlayLines.Add(histLine2);
            Check(ReferenceEquals(HistoryEpisodeMatcher.PickLine(histDetail, "高清"), histLine2), "HistoryMatcher：按线名选线");
            Check(ReferenceEquals(HistoryEpisodeMatcher.PickLine(histDetail, "不存在"), histLine1), "HistoryMatcher：线名缺失回退首条");
            Check(ReferenceEquals(HistoryEpisodeMatcher.FindEpisode(histLine1, "第2集", 1), histLine1.Episodes[1]), "HistoryMatcher：按集名找集");
            Check(ReferenceEquals(HistoryEpisodeMatcher.FindEpisode(histLine2, "第21集", -1), histLine2.Episodes[0]), "HistoryMatcher：按集号跨格式找集");

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        private static int RunMediaCacheSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== 媒体缓存/HLS 重写自检 ===");

            static string Map(string url, bool isPlaylist) => "proxy:" + isPlaylist + ":" + url;

            // master 播放列表：变体行必须标记为 playlist，且相对路径要按 base 解析
            const string master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nhigh/index.m3u8\n";
            var masterOut = MediaCacheServer.RewritePlaylist(master, "https://cdn.example.com/hls/master.m3u8", Map);
            Check(masterOut.Contains("proxy:True:https://cdn.example.com/hls/low/index.m3u8"), "master：低码率变体按 playlist 重写");
            Check(masterOut.Contains("proxy:True:https://cdn.example.com/hls/high/index.m3u8"), "master：高码率变体按 playlist 重写");

            // media 播放列表：分片 / KEY / MAP 都走 raw，且相对路径解析正确
            const string media = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=AES-128,URI=\"keys/k1.bin\"\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4.0,\nseg1.ts\n#EXTINF:4.0,\nseg2.ts\n";
            var mediaOut = MediaCacheServer.RewritePlaylist(media, "https://cdn.example.com/hls/high/index.m3u8", Map);
            Check(mediaOut.Contains("proxy:False:https://cdn.example.com/hls/high/seg1.ts"), "media：分片 1 按 raw 重写");
            Check(mediaOut.Contains("proxy:False:https://cdn.example.com/hls/high/seg2.ts"), "media：分片 2 按 raw 重写");
            Check(mediaOut.Contains("proxy:False:https://cdn.example.com/hls/high/keys/k1.bin"), "media：KEY URI 按 raw 重写");
            Check(mediaOut.Contains("proxy:False:https://cdn.example.com/hls/high/init.mp4"), "media：MAP URI 按 raw 重写");
            Check(mediaOut.Contains("#EXT-X-KEY:METHOD=AES-128,URI=\"proxy:False:https://cdn.example.com/hls/high/keys/k1.bin\""), "media：KEY 其它属性保留");
            Check(!mediaOut.Contains("proxy:True:"), "media：普通分片不会被当成变体");

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// 回归自检：媒体缓存代理回源必须遵守「设置 → 网络」的代理开关。
        /// 根因背景——.NET HttpClient 默认会使用 Windows 系统代理（常为 Clash），
        /// 对部分 CDN 返回 404，导致本机代理回 502、视频黑屏（如 非人哉 lzm3u8）。
        /// </summary>
        private static int RunMediaNetworkSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== 媒体缓存代理网络设置自检 ===");

            using (var direct = MediaCacheServer.CreateHandler(useProxy: false, address: null))
            {
                Check(!direct.UseProxy && direct.Proxy == null, "UseProxy=false：显式直连，不使用系统代理");
            }

            using (var configured = MediaCacheServer.CreateHandler(useProxy: true, address: "127.0.0.1:7890"))
            {
                Check(configured.UseProxy && configured.Proxy != null, "UseProxy=true：使用配置的代理地址");
            }

            using (var noAddress = MediaCacheServer.CreateHandler(useProxy: true, address: "  "))
            {
                Check(!noAddress.UseProxy, "UseProxy=true 但地址为空：回退直连而非系统代理");
            }

            using (var scheme = MediaCacheServer.CreateHandler(useProxy: true, address: "http://127.0.0.1:7890"))
            {
                Check(scheme.UseProxy && scheme.Proxy != null, "代理地址带 scheme：正确解析");
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// B 站番剧取流离线自检：验证从蜘蛛 /proxy/mpd 地址解析 bvid/aid/cid/media。
        /// 用法：PickTV.Test --bilibili-test
        /// </summary>
        private static int RunBilibiliSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== B 站番剧取流解析自检 ===");

            static string SpiderUrl(string json) =>
                "http://127.0.0.1:58243/spider/biliys/3/proxy/mpd/0?id=" + Uri.EscapeDataString(json);

            var bangumi = SpiderUrl("{\"bvid\":\"BV1yS4y1d76W\",\"aid\":\"721622034\",\"cid\":\"438178140\",\"media\":true,\"qn\":\"32\"}");
            Check(BilibiliBangumiResolver.TryParseSpiderUrl(bangumi, out var parsed), "识别 /proxy/mpd 番剧地址");
            Check(parsed.Media && parsed.Aid == "721622034" && parsed.Cid == "438178140" && parsed.Bvid == "BV1yS4y1d76W", "番剧字段解析正确");

            var ugc = SpiderUrl("{\"bvid\":\"BV1xx\",\"aid\":1,\"cid\":2,\"media\":false}");
            Check(BilibiliBangumiResolver.TryParseSpiderUrl(ugc, out var ugcParsed) && !ugcParsed.Media, "UGC 地址解析且 media=false（数字类型也兼容）");

            Check(!BilibiliBangumiResolver.TryParseSpiderUrl("https://cdn.example.com/index.m3u8", out _), "普通地址不误判");
            Check(!BilibiliBangumiResolver.TryParseSpiderUrl("http://127.0.0.1/x/proxy/mpd/0?id=not-json", out _), "非法 JSON 不误判");
            Check(!BilibiliBangumiResolver.TryParseSpiderUrl(null, out _), "null 不误判");

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>
        /// B 站番剧取流在线自检：用真实 aid/cid 走 view → ep_id → pgc fnval=1 → durl。
        /// 用法：PickTV.Test --bilibili-live-test
        /// </summary>
        private static async Task<int> RunBilibiliLiveCheckAsync()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== B 站番剧取流在线自检 ===");

            try
            {
                using var httpClient = new System.Net.Http.HttpClient();
                var http = new PickTV.Network.Services.HttpService(httpClient);
                var resolver = new BilibiliBangumiResolver(http);

                var json = "{\"bvid\":\"BV1yS4y1d76W\",\"aid\":\"721622034\",\"cid\":\"438178140\",\"media\":true,\"qn\":\"32\"}";
                var spiderUrl = "http://127.0.0.1:58243/spider/biliys/3/proxy/mpd/0?id=" + Uri.EscapeDataString(json);

                var source = await resolver.TryResolveAsync(spiderUrl, null);
                Check(source != null && !string.IsNullOrEmpty(source!.Url), "拿到 B 站番剧直链");
                if (source != null && !string.IsNullOrEmpty(source.Url))
                {
                    Console.WriteLine("  直链: " + source.Url.Substring(0, Math.Min(120, source.Url.Length)));
                    Check(source.Url.Contains("upgcxcode") || source.Url.Contains(".mp4") || source.Url.Contains(".m4s") || source.Url.Contains(".flv"), "直链形态像视频");
                    Check(source.Headers.ContainsKey("Referer") && source.Headers.ContainsKey("User-Agent"), "带上 Referer/UA");
                }

                var notBilibili = await resolver.TryResolveAsync("https://cdn.example.com/index.m3u8", null);
                Check(notBilibili == null, "非 B 站地址返回 null（不误拦截）");
            }
            catch (Exception ex)
            {
                Console.WriteLine("✗ " + ex.GetType().Name + ": " + ex.Message);
                failures++;
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        private static async Task<int> RunMediaProxySelfCheckAsync()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== 媒体缓存代理端到端自检 ===");
            var crlf = Environment.NewLine;
            var payload = new byte[100_000];
            for (var i = 0; i < payload.Length; i++) payload[i] = (byte)(i % 251);

            var upstream = new TcpListener(IPAddress.Loopback, 0);
            upstream.Start();
            var upstreamPort = ((IPEndPoint)upstream.LocalEndpoint).Port;
            var upstreamCts = new CancellationTokenSource();
            _ = Task.Run(async () =>
            {
                while (!upstreamCts.IsCancellationRequested)
                {
                    try
                    {
                        var client = await upstream.AcceptTcpClientAsync(upstreamCts.Token);
                        _ = Task.Run(() => ServeUpstreamAsync(client, payload, crlf));
                    }
                    catch
                    {
                        break;
                    }
                }
            });

            var tempDir = Path.Combine(Path.GetTempPath(), "picktv-media-proxy-" + Guid.NewGuid().ToString("N"));
            using var server = new MediaCacheServer(tempDir);
            try
            {
                var url = "http://127.0.0.1:" + upstreamPort + "/video.mp4";
                var proxyUrl = server.BuildPlaybackUrl(url, null);
                Check(proxyUrl.Contains("/play?u="), "BuildPlaybackUrl：返回本地代理地址");

                using var http = new HttpClient();
                var direct = await http.GetByteArrayAsync(proxyUrl);
                Check(direct.Length == payload.Length && direct.AsSpan(0, 64).SequenceEqual(payload.AsSpan(0, 64)), "未预取：纯代理转发完整内容");

                await server.PrefetchAsync(url, null, 0.10, CancellationToken.None);
                Check(server.HasPrefetch(url), "PrefetchAsync：标记已预取");

                using var req1 = new HttpRequestMessage(HttpMethod.Get, proxyUrl);
                req1.Headers.Range = new System.Net.Http.Headers.RangeHeaderValue(0, 999);
                using var resp1 = await http.SendAsync(req1);
                var body1 = await resp1.Content.ReadAsByteArrayAsync();
                Check(resp1.StatusCode == System.Net.HttpStatusCode.PartialContent, "命中缓存前缀：返回 206");
                Check(body1.Length == 1000 && body1.AsSpan().SequenceEqual(payload.AsSpan(0, 1000)), "命中缓存前缀：字节正确");

                using var req2 = new HttpRequestMessage(HttpMethod.Get, proxyUrl);
                req2.Headers.Range = new System.Net.Http.Headers.RangeHeaderValue(50_000, 50_999);
                using var resp2 = await http.SendAsync(req2);
                var body2 = await resp2.Content.ReadAsByteArrayAsync();
                Check(resp2.StatusCode == System.Net.HttpStatusCode.PartialContent, "超出前缀：回源返回 206");
                Check(body2.Length == 1000 && body2.AsSpan().SequenceEqual(payload.AsSpan(50_000, 1000)), "超出前缀：字节正确");

                Check(Directory.Exists(tempDir) && Directory.GetFiles(tempDir, "*.bin").Length >= 1, "缓存：预取文件已落盘");

                // 惰性剧集解析（播放器内播放列表用）：注册时不解析，首次请求才解析，且只解析一次。
                var resolveCount = new int[1];
                var lazyUpstream = "http://127.0.0.1:" + upstreamPort + "/lazy.mp4";
                var episodeUrl = server.RegisterEpisode(_ =>
                {
                    resolveCount[0]++;
                    return Task.FromResult<PlaybackSource?>(new PlaybackSource { Url = lazyUpstream });
                });
                Check(episodeUrl.Contains("/play?u="), "RegisterEpisode：返回本地代理地址");
                Check(resolveCount[0] == 0, "RegisterEpisode：注册时不解析");

                var lazyBody = await http.GetByteArrayAsync(episodeUrl);
                Check(resolveCount[0] == 1, "RegisterEpisode：首次请求触发解析");
                Check(lazyBody.Length == payload.Length && lazyBody.AsSpan(0, 64).SequenceEqual(payload.AsSpan(0, 64)), "RegisterEpisode：解析后代理完整内容");

                _ = await http.GetByteArrayAsync(episodeUrl);
                Check(resolveCount[0] == 1, "RegisterEpisode：同一 token 只解析一次");
            }
            finally
            {
                upstreamCts.Cancel();
                upstream.Stop();
                try
                {
                    Directory.Delete(tempDir, recursive: true);
                }
                catch
                {
                    // 清理失败忽略。
                }
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        private static async Task ServeUpstreamAsync(TcpClient client, byte[] payload, string crlf)
        {
            try
            {
                using (client)
                await using (var stream = client.GetStream())
                {
                    var buffer = new byte[8192];
                    var total = 0;
                    string text;
                    while (true)
                    {
                        var read = await stream.ReadAsync(buffer.AsMemory(total));
                        if (read <= 0) return;
                        total += read;
                        text = Encoding.ASCII.GetString(buffer, 0, total);
                        if (text.Contains(crlf + crlf, StringComparison.Ordinal)) break;
                        if (total >= buffer.Length) return;
                    }
                    var isHead = text.StartsWith("HEAD", StringComparison.OrdinalIgnoreCase);
                    var rangeLine = text.Split(crlf).FirstOrDefault(l => l.StartsWith("Range:", StringComparison.OrdinalIgnoreCase));
                    long start = 0;
                    long end = payload.Length - 1;
                    if (rangeLine != null)
                    {
                        var spec = rangeLine["Range:".Length..].Trim();
                        if (spec.StartsWith("bytes=", StringComparison.OrdinalIgnoreCase))
                        {
                            var part = spec["bytes=".Length..].Split(',')[0];
                            var dash = part.IndexOf('-');
                            if (dash > 0) long.TryParse(part[..dash], out start);
                            var endText = part[(dash + 1)..];
                            if (endText.Length > 0 && long.TryParse(endText, out var parsedEnd)) end = parsedEnd;
                        }
                    }
                    start = Math.Clamp(start, 0, payload.Length - 1);
                    end = Math.Clamp(end, start, payload.Length - 1);
                    var length = end - start + 1;
                    var partial = rangeLine != null;
                    var header = "HTTP/1.1 " + (partial ? "206 Partial Content" : "200 OK") + crlf
                        + "Content-Type: video/mp4" + crlf
                        + "Accept-Ranges: bytes" + crlf
                        + "Content-Length: " + length + crlf;
                    if (partial) header += "Content-Range: bytes " + start + "-" + end + "/" + payload.Length + crlf;
                    header += "Connection: close" + crlf + crlf;
                    await stream.WriteAsync(Encoding.ASCII.GetBytes(header));
                    if (!isHead) await stream.WriteAsync(payload.AsMemory((int)start, (int)length));
                }
            }
            catch
            {
                // 测试辅助，忽略。
            }
        }

        private static async Task<int> RunHlsProxySelfCheckAsync()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== HLS 通过本地代理预取自检 ===");
            var crlf = Environment.NewLine;
            var segBytes = new byte[4096];
            for (var i = 0; i < segBytes.Length; i++) segBytes[i] = (byte)(i % 97);
            const int segCount = 10;

            var resources = new Dictionary<string, byte[]>();
            resources["/master.m3u8"] = Encoding.UTF8.GetBytes(
                "#EXTM3U" + crlf
                + "#EXT-X-STREAM-INF:BANDWIDTH=800000" + crlf + "low/index.m3u8" + crlf
                + "#EXT-X-STREAM-INF:BANDWIDTH=2000000" + crlf + "high/index.m3u8" + crlf);
            var media = new StringBuilder();
            media.Append("#EXTM3U").Append(crlf).Append("#EXT-X-TARGETDURATION:4").Append(crlf);
            for (var i = 0; i < segCount; i++)
            {
                media.Append("#EXTINF:4.0,").Append(crlf).Append("seg").Append(i).Append(".ts").Append(crlf);
            }
            resources["/high/index.m3u8"] = Encoding.UTF8.GetBytes(media.ToString());
            resources["/low/index.m3u8"] = resources["/high/index.m3u8"];
            for (var i = 0; i < segCount; i++)
            {
                resources["/high/seg" + i + ".ts"] = segBytes;
                resources["/low/seg" + i + ".ts"] = segBytes;
            }

            var upstream = new TcpListener(IPAddress.Loopback, 0);
            upstream.Start();
            var upstreamPort = ((IPEndPoint)upstream.LocalEndpoint).Port;
            var cts = new CancellationTokenSource();
            _ = Task.Run(async () =>
            {
                while (!cts.IsCancellationRequested)
                {
                    try
                    {
                        var client = await upstream.AcceptTcpClientAsync(cts.Token);
                        _ = Task.Run(() => ServeResourcesAsync(client, resources, crlf));
                    }
                    catch
                    {
                        break;
                    }
                }
            });

            var tempDir = Path.Combine(Path.GetTempPath(), "picktv-hls-proxy-" + Guid.NewGuid().ToString("N"));
            using var server = new MediaCacheServer(tempDir);
            try
            {
                var master = "http://127.0.0.1:" + upstreamPort + "/master.m3u8";
                await server.PrefetchAsync(master, null, 0.5, CancellationToken.None);
                Check(server.HasPrefetch(master), "PrefetchAsync：HLS 标记已预取");

                var proxy = server.BuildPlaybackUrl(master, null);
                var baseUri = new Uri(proxy);
                using var http = new HttpClient();
                var masterPlaylist = await http.GetStringAsync(proxy);
                Check(masterPlaylist.Contains("/play?u="), "代理 master：变体已改写为本地代理地址");
                Check(!masterPlaylist.Contains("index.m3u8"), "代理 master：不再直接引用上游变体");

                var variantPath = FirstProxyPath(masterPlaylist, "/play?u=");
                Check(variantPath != null, "代理 master：能定位到变体代理地址");
                if (variantPath != null)
                {
                    var mediaPlaylist = await http.GetStringAsync(baseUri.Scheme + "://" + baseUri.Authority + variantPath);
                    Check(mediaPlaylist.Contains("/raw?u="), "代理 media：分片已改写为本地代理地址");
                    Check(!mediaPlaylist.Contains("/high/seg") && !mediaPlaylist.Contains("/low/seg"), "代理 media：不再直接引用上游分片");

                    var rawPath = FirstProxyPath(mediaPlaylist, "/raw?u=");
                    Check(rawPath != null, "代理 media：能定位到分片代理地址");
                    if (rawPath != null)
                    {
                        var seg = await http.GetByteArrayAsync(baseUri.Scheme + "://" + baseUri.Authority + rawPath);
                        Check(seg.Length == segBytes.Length && seg.AsSpan().SequenceEqual(segBytes), "代理分片：命中本地缓存且字节正确");
                    }
                }

                Check(Directory.GetFiles(tempDir, "*.bin").Length >= 6, "HLS：预取了一半分片（10 段取 5 段 + 播放列表）");
            }
            finally
            {
                cts.Cancel();
                upstream.Stop();
                try
                {
                    Directory.Delete(tempDir, recursive: true);
                }
                catch
                {
                    // 清理失败忽略。
                }
            }

            Console.WriteLine(failures == 0 ? "全部通过" : $"{failures} 项失败");
            return failures == 0 ? 0 : 1;
        }

        private static string? FirstProxyPath(string text, string prefix)
        {
            var index = text.IndexOf(prefix, StringComparison.Ordinal);
            if (index < 0) return null;
            var end = index;
            while (end < text.Length && text[end] != (char)10 && text[end] != (char)13) end++;
            return text[index..end];
        }

        private static async Task ServeResourcesAsync(TcpClient client, Dictionary<string, byte[]> resources, string crlf)
        {
            try
            {
                using (client)
                await using (var stream = client.GetStream())
                {
                    var buffer = new byte[8192];
                    var total = 0;
                    string text;
                    while (true)
                    {
                        var read = await stream.ReadAsync(buffer.AsMemory(total));
                        if (read <= 0) return;
                        total += read;
                        text = Encoding.ASCII.GetString(buffer, 0, total);
                        if (text.Contains(crlf + crlf, StringComparison.Ordinal)) break;
                        if (total >= buffer.Length) return;
                    }
                    var target = text.Split(crlf)[0].Split(' ')[1];
                    var query = target.IndexOf('?');
                    var path = query < 0 ? target : target[..query];
                    if (!resources.TryGetValue(path, out var body))
                    {
                        var notFound = "HTTP/1.1 404 Not Found" + crlf + "Content-Length: 0" + crlf + "Connection: close" + crlf + crlf;
                        await stream.WriteAsync(Encoding.ASCII.GetBytes(notFound));
                        return;
                    }
                    var contentType = path.EndsWith(".m3u8", StringComparison.OrdinalIgnoreCase) ? "application/vnd.apple.mpegurl" : "video/mp2t";
                    var header = "HTTP/1.1 200 OK" + crlf
                        + "Content-Type: " + contentType + crlf
                        + "Content-Length: " + body.Length + crlf
                        + "Connection: close" + crlf + crlf;
                    await stream.WriteAsync(Encoding.ASCII.GetBytes(header));
                    await stream.WriteAsync(body);
                }
            }
            catch
            {
                // 测试辅助，忽略。
            }
        }

        private static int RunSubtitleSelfCheck()
        {
            var failures = 0;
            void Check(bool condition, string name)
            {
                Console.WriteLine((condition ? "✓ " : "✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Console.WriteLine("=== 字幕功能自检 ===");

            // 1) 文件名 / URL 规则
            Check(SubtitleArchiveRules.IsZip("bundle.zip", ""), "zip：按文件名识别");
            Check(SubtitleArchiveRules.IsZip("", "https://example.com/a.ZIP?x=1"), "zip：按 URL 识别（忽略 query）");
            Check(!SubtitleArchiveRules.IsZip("movie.srt", "https://example.com/download?f=a.zip"), "zip：query 里的 .zip 不算");
            Check(SubtitleArchiveRules.IsSupported("movie.srt", ""), "支持 srt");
            Check(SubtitleArchiveRules.IsSupported("", "https://example.com/a.ass?token=1"), "支持 ass（带 query）");
            Check(SubtitleArchiveRules.IsSupported("movie.ttml", ""), "支持 ttml");
            Check(!SubtitleArchiveRules.IsSupported("movie.mp4", "https://example.com/a.mkv"), "拒绝视频文件");
            Check(SubtitleArchiveRules.IsRemote("https://example.com/a.srt"), "远端 URL 识别");
            Check(!SubtitleArchiveRules.IsRemote("/tmp/a.srt"), "本地路径不算远端");

            // 2) 内嵌轨副字幕选择
            var tracks = new List<EmbeddedSubtitleTrack>
            {
                new(1, "chs", "chi", Forced: false, Default: true, Selected: true),
                new(2, "jpn", "jpn"),
                new(3, "forced-jpn", "jpn", Forced: true),
            };
            Check(EmbeddedSubtitleSelector.SelectSecondary(tracks, 1) == 2, "自动副字幕：优先语言不同且非 forced");
            Check(EmbeddedSubtitleSelector.SelectSecondary(tracks, 2) == 1, "自动副字幕：主=日文时选中文");
            Check(EmbeddedSubtitleSelector.SelectSecondary(new List<EmbeddedSubtitleTrack> { tracks[0] }, 1) == null, "只有一条轨时没有候选");
            var forcedOnly = new List<EmbeddedSubtitleTrack>
            {
                new(1, "chs", "chi"),
                new(2, "forced", "jpn", Forced: true),
            };
            Check(EmbeddedSubtitleSelector.SelectSecondary(forcedOnly, 1) == 2, "自动副字幕：仅 forced 时兜底其它轨");

            // 3) zip 安全解压（字幕过滤 + zip-slip）
            var temp = Path.Combine(Path.GetTempPath(), "picktv-subtitle-selfcheck-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(temp);
            try
            {
                var goodZip = Path.Combine(temp, "good.zip");
                using (var fs = File.Create(goodZip))
                using (var zip = new ZipArchive(fs, ZipArchiveMode.Create))
                {
                    using (var writer = new StreamWriter(zip.CreateEntry("subs/movie.srt").Open()))
                    {
                        writer.Write("1\n00:00:01,000 --> 00:00:02,000\nhi\n");
                    }

                    using (var writer = new StreamWriter(zip.CreateEntry("subs/bad.exe").Open()))
                    {
                        writer.Write("MZ");
                    }
                }

                var extracted = SubtitleSearchService.ExtractSubtitleArchive(goodZip, Path.Combine(temp, "out1"));
                Check(extracted.Count == 1 && extracted[0].EndsWith("movie.srt", StringComparison.OrdinalIgnoreCase), "解压：只保留字幕扩展名");
                Check(!File.Exists(Path.Combine(temp, "out1", "subs", "bad.exe")), "解压：非字幕文件未落盘");

                var evilZip = Path.Combine(temp, "evil.zip");
                using (var fs = File.Create(evilZip))
                using (var zip = new ZipArchive(fs, ZipArchiveMode.Create))
                {
                    using (var writer = new StreamWriter(zip.CreateEntry("../evil.srt").Open()))
                    {
                        writer.Write("1\n");
                    }
                }

                var evilExtracted = SubtitleSearchService.ExtractSubtitleArchive(evilZip, Path.Combine(temp, "out2"));
                Check(evilExtracted.Count == 0, "解压：拒绝 zip-slip（../）条目");
                Check(!File.Exists(Path.Combine(temp, "evil.srt")), "解压：越界文件未写入上级目录");
            }
            finally
            {
                try
                {
                    Directory.Delete(temp, recursive: true);
                }
                catch
                {
                    // 清理失败忽略。
                }
            }

            // 4) assrt 响应解析
            const string searchJson = "{\"status\":0,\"sub\":{\"subs\":[{\"id\":11,\"native_name\":\"Show S01E01\",\"lang\":{\"desc\":\"chi\"},\"filelist\":[{\"f\":\"show.srt\"}]},{\"id\":12,\"title\":\"Other\",\"lang\":\"jpn\",\"filelist\":{\"f\":\"a.ass\"}}]}}";
            var page = SubtitleSearchService.ParseSearchResponse(searchJson);
            Check(page.ResultCount == 2 && page.Items.Count == 2, "搜索解析：subs 数组 → 2 条");
            Check(page.Items[0].Id == 11 && page.Items[0].Lang == "chi", "搜索解析：lang 对象取 desc");
            Check(page.Items[1].Lang == "jpn", "搜索解析：lang 字符串");

            const string detailJson = "{\"status\":0,\"sub\":{\"subs\":[{\"id\":11,\"filename\":\"show.srt\",\"lang\":\"chi\",\"filelist\":[{\"f\":\"show.chs.srt\",\"url\":\"https://example.com/show.chs.srt\"},{\"filename\":\"show.ass\",\"url\":\"https://example.com/show.ass\"},{\"f\":\"readme.txt\",\"url\":\"https://example.com/readme.txt\"}]}]}}";
            var details = SubtitleSearchService.ParseDetailResponse(detailJson);
            Check(details.Count == 2, "详情解析：过滤非字幕文件");
            Check(details.Any(d => d.Name == "show.chs.srt" && d.IsRemote), "详情解析：f + url");
            Check(details.Any(d => d.Name == "show.ass"), "详情解析：filename 别名");

            var errorMessage = string.Empty;
            try
            {
                SubtitleSearchService.ParseSearchResponse("{\"status\":11000,\"errmsg\":\"invalid token\"}");
            }
            catch (SubtitleSearchException ex)
            {
                errorMessage = ex.Message;
            }

            Check(errorMessage.Contains("invalid token", StringComparison.Ordinal), "解析：status!=0 抛出接口错误信息");

            var emptyThrown = false;
            try
            {
                SubtitleSearchService.ParseDetailResponse("{\"status\":0,\"sub\":{\"subs\":[]}}");
            }
            catch (SubtitleSearchException)
            {
                emptyThrown = true;
            }

            Check(emptyThrown, "详情解析：空结果报错");

            // 5) OpenSubtitles REST v1：URL / 请求头 / 搜索映射 / 下载链接与额度
            var osUrl = OpenSubtitlesProvider.BuildSearchUrl("Show S01E02", 2);
            var osFirstPageUrl = OpenSubtitlesProvider.BuildSearchUrl("Show S01E02", 1);
            Check(osUrl.StartsWith(OpenSubtitlesProvider.Endpoint + "/subtitles?order_by=download_count", StringComparison.Ordinal), "OS：搜索地址前缀 + 字母序参数（避免网关 301）");
            Check(osUrl.Contains("query=Show%20S01E02", StringComparison.Ordinal), "OS：query 参数转义");
            Check(osUrl.Contains("order_by=download_count", StringComparison.Ordinal), "OS：按下载量排序");
            Check(osUrl.Contains("page=2", StringComparison.Ordinal) && osUrl.Contains("per_page=20", StringComparison.Ordinal), "OS：分页参数");
            Check(!osFirstPageUrl.Contains("&page=", StringComparison.Ordinal), "OS：第 1 页不带 page（网关会 301 丢弃它）");
            Check(OpenSubtitlesProvider.BuildUserAgent().StartsWith("PickTV v", StringComparison.Ordinal), "OS：User-Agent 形如 PickTV v版本");

            using (var osRequest = new System.Net.Http.HttpRequestMessage(System.Net.Http.HttpMethod.Get, osUrl))
            {
                OpenSubtitlesProvider.ApplyHeaders(osRequest, "KEY123");
                Check(osRequest.Headers.TryGetValues("Api-Key", out var apiKeys) && apiKeys.First() == "KEY123", "OS：Api-Key 请求头");
                Check(osRequest.Headers.TryGetValues("Accept", out var accepts) && accepts.First() == "application/json", "OS：Accept 请求头");
                Check(osRequest.Headers.UserAgent.ToString().StartsWith("PickTV v", StringComparison.Ordinal), "OS：User-Agent 请求头");
            }

            const string osSearchJson =
                """
                {"total_pages":3,"page":1,"data":[
                  {"attributes":{"language":"zh-cn","release":"WEB","feature_details":{"title":"Show","season_number":1,"episode_number":2},"files":[{"file_id":456,"file_name":"show.s01e02.srt"}]}},
                  {"attributes":{"language":"en","release":"WEB","feature_details":{"title":"NoFile"},"files":[]}}
                ]}
                """;
            var osPage = OpenSubtitlesProvider.ParseSearchResponse(osSearchJson, 1);
            Check(osPage.Items.Count == 1, "OS：跳过没有 file_id 的条目");
            Check(osPage.Items[0].Id == 456 && osPage.Items[0].Lang == "zh-cn", "OS：file_id + language");
            Check(osPage.Items[0].Name == "Show S01E02 · WEB", "OS：标题 = 剧集 + 发布名（Show S01E02 · WEB）");
            Check(!osPage.Items[0].HasUrl, "OS：搜索项不带下载地址（需换取链接）");
            Check(osPage.HasMore && osPage.NextPos == 1, "OS：total_pages=3 → 还有下一页");
            Check(!OpenSubtitlesProvider.ParseSearchResponse(osSearchJson, 3).HasMore, "OS：最后一页没有下一页");

            const string osDownloadJson =
                """
                {"link":"https://dl.opensubtitles.com/download/abc","file_name":"show.s01e02.zh-cn.srt","remaining":1,"requests":5,"message":"ok"}
                """;
            var osOpen = OpenSubtitlesProvider.ParseDownloadResponse(osDownloadJson, osPage.Items[0]);
            Check(osOpen.Item.Url == "https://dl.opensubtitles.com/download/abc", "OS：下载地址取 link");
            Check(osOpen.Item.Name == "show.s01e02.zh-cn.srt", "OS：文件名取 file_name");
            Check(osOpen.Notice != null && osOpen.Notice.Contains("剩余下载额度 1", StringComparison.Ordinal), "OS：remaining<=1 提示额度");
            Check(OpenSubtitlesProvider.ParseDownloadResponse(
                """
                {"link":"https://dl.opensubtitles.com/download/abc","file_name":"a.srt","remaining":40}
                """, osPage.Items[0]).Notice == null, "OS：额度充足不提示");

            var osQuotaMessage = string.Empty;
            try
            {
                OpenSubtitlesProvider.ParseDownloadResponse(
                    """
                    {"message":"You have downloaded your allowed 5 subtitles today"}
                    """, osPage.Items[0]);
            }
            catch (SubtitleSearchException ex)
            {
                osQuotaMessage = ex.Message;
            }

            Check(osQuotaMessage.Contains("allowed 5 subtitles", StringComparison.Ordinal), "OS：额度错误展示接口 message");
            Check(OpenSubtitlesProvider.Source.KeyGuide.Contains(OpenSubtitlesProvider.Source.SignUpUrl, StringComparison.Ordinal), "OS：未配置 Key 的引导含申请地址");

            // 6) SubDL：URL 参数 / 下载地址拼接 / 映射 / 错误信息
            var subdlUrl = SubdlProvider.BuildSearchUrl("KEY123", "Show S01E02", 2);
            Check(subdlUrl.StartsWith(SubdlProvider.Endpoint + "?api_key=KEY123", StringComparison.Ordinal), "SubDL：api_key 参数");
            Check(subdlUrl.Contains("film_name=Show%20S01E02", StringComparison.Ordinal), "SubDL：film_name 转义");
            Check(subdlUrl.Contains("subs_per_page=30", StringComparison.Ordinal) && subdlUrl.Contains("page=2", StringComparison.Ordinal), "SubDL：分页参数");
            Check(SubdlProvider.ResolveDownloadUrl("/subtitle/a.zip") == "https://dl.subdl.com/subtitle/a.zip", "SubDL：相对地址拼下载域名");
            Check(SubdlProvider.ResolveDownloadUrl("subtitle/a.zip") == "https://dl.subdl.com/subtitle/a.zip", "SubDL：缺少前导斜杠也能拼接");
            Check(SubdlProvider.ResolveDownloadUrl("https://example.com/a.zip") == "https://example.com/a.zip", "SubDL：绝对地址原样返回");
            Check(SubdlProvider.ResolveDownloadUrl("") == string.Empty, "SubDL：空地址返回空");

            const string subdlJson =
                """
                {"status":true,"subtitles":[
                  {"name":"Show.S01E02.WEB","language":"ZH","url":"/subtitle/a.zip","downloads":10},
                  {"name":"Show.S01E02.RAR","language":"ZH","url":"/subtitle/b.rar","downloads":2},
                  {"name":"Show.S01E02.SRT","language":"EN","url":"https://cdn.example.com/c.srt"}
                ]}
                """;
            var subdlPage = SubdlProvider.ParseSearchResponse(subdlJson, 1);
            var subdlFirst = subdlPage.Items.FirstOrDefault();
            var subdlSecond = subdlPage.Items.ElementAtOrDefault(1);
            Check(subdlPage.Items.Count == 2, "SubDL：跳过 .rar 条目");
            Check(subdlFirst != null && subdlFirst.Url == "https://dl.subdl.com/subtitle/a.zip" && subdlFirst.Lang == "ZH", "SubDL：映射 url + language");
            Check(subdlFirst != null && subdlFirst.Name == "Show.S01E02.WEB" && subdlFirst.IsZip, "SubDL：映射 name/发布名且识别 zip");
            Check(subdlSecond != null && subdlSecond.Url == "https://cdn.example.com/c.srt", "SubDL：绝对地址映射");
            Check(!subdlPage.HasMore, "SubDL：本页不足 30 条 → 没有下一页");

            var subdlError = string.Empty;
            try
            {
                SubdlProvider.ParseSearchResponse(
                    """
                    {"status":false,"error":"invalid api key"}
                    """);
            }
            catch (SubtitleSearchException ex)
            {
                subdlError = ex.Message;
            }

            Check(subdlError == "invalid api key", "SubDL：status=false 展示 error 文案");
            Check(SubdlProvider.Source.KeyGuide.Contains(SubdlProvider.Source.SignUpUrl, StringComparison.Ordinal), "SubDL：未配置 Key 的引导含申请地址");

            // 7) Jimaku：URL / 鉴权请求头 / 数组解析 / 空数组 / 无分页 / 下载需鉴权
            Check(JimakuProvider.BuildSearchUrl("葬送的芙莉莲") == "https://jimaku.cc/api/entries/search?query=%E8%91%AC%E9%80%81%E7%9A%84%E8%8A%99%E8%8E%89%E8%8E%B2", "Jimaku：搜索地址与 query 转义");
            Check(JimakuProvider.BuildFilesUrl(123) == "https://jimaku.cc/api/entries/123/files", "Jimaku：文件列表地址");
            Check(JimakuProvider.PageSize == 100 && JimakuProvider.Source.Id == "jimaku" && JimakuProvider.Source.RequiresKey, "Jimaku：id/需要 Key/无分页页大小 100");
            Check(JimakuProvider.Source.SignUpUrl == "https://jimaku.cc" && JimakuProvider.Source.KeyGuide.Contains("https://jimaku.cc", StringComparison.Ordinal), "Jimaku：申请地址与引导");

            using (var jimakuRequest = new System.Net.Http.HttpRequestMessage(System.Net.Http.HttpMethod.Get, JimakuProvider.BuildSearchUrl("frieren")))
            {
                JimakuProvider.ApplyHeaders(jimakuRequest, "JK");
                Check(jimakuRequest.Headers.TryGetValues("Authorization", out var authHeader) && authHeader.First() == "JK", "Jimaku：Authorization 请求头 = Key");
                Check(jimakuRequest.Headers.TryGetValues("Accept", out var acceptHeader) && acceptHeader.First() == "application/json", "Jimaku：Accept 请求头");
            }

            var jimakuDownloadHeaders = new JimakuProvider(new System.Net.Http.HttpClient()).BuildDownloadHeaders("JK");
            Check(jimakuDownloadHeaders.TryGetValue("Authorization", out var jimakuAuth) && jimakuAuth == "JK", "Jimaku：下载请求头必须带 Authorization（实现确认）");
            Check(JimakuProvider.Source.Id == "jimaku" && new JimakuProvider(new System.Net.Http.HttpClient()).BuildDownloadHeaders(null).ContainsKey("Authorization") == false, "Jimaku：无 Key 时不注入空 Authorization");

            const string jimakuEntriesJson =
                """
                [
                  {"id":11,"name":"Frieren","english_name":"Frieren: Beyond Journeys End","japanese_name":"葬送のフリーレン"},
                  {"id":12,"name":"Sousou no Frieren"},
                  {"id":13,"japanese_name":"日本語のみ"},
                  {"id":0,"name":"无效 id"},
                  {"id":14,"name":"   "}
                ]
                """;
            var jimakuPage = JimakuProvider.ParseEntries(jimakuEntriesJson);
            Check(jimakuPage.Items.Count == 3, "Jimaku：跳过 id<=0 与空标题");
            Check(jimakuPage.Items[0].Id == 11 && jimakuPage.Items[0].Name == "Frieren: Beyond Journeys End", "Jimaku：标题优先 english_name");
            Check(jimakuPage.Items[1].Name == "Sousou no Frieren", "Jimaku：english_name 缺失回退 name");
            Check(jimakuPage.Items[2].Name == "日本語のみ", "Jimaku：再回退 japanese_name");
            Check(jimakuPage.Items.All(item => item.Lang == "ja" && !item.HasUrl), "Jimaku：语言 ja 且下载地址留空");
            Check(!jimakuPage.HasMore, "Jimaku：无分页（HasMore 恒为 false）");
            Check(JimakuProvider.ParseEntries("[]").Items.Count == 0, "Jimaku：空数组 → 0 条不抛异常");

            const string jimakuFilesJson =
                """
                [
                  {"url":"https://jimaku.cc/files/abc/01.ass","name":"01.ass"},
                  {"url":"https://jimaku.cc/files/abc/02.srt"},
                  {"url":"","name":"empty.ass"}
                ]
                """;
            var jimakuFiles = JimakuProvider.ParseFiles(jimakuFilesJson);
            Check(jimakuFiles.Count == 2, "Jimaku：跳过空 url");
            Check(jimakuFiles[0].Name == "01.ass" && jimakuFiles[0].Url == "https://jimaku.cc/files/abc/01.ass", "Jimaku：文件 name + url");
            Check(jimakuFiles[1].Name == "02.srt", "Jimaku：name 为空时取 url 末段");
            Check(jimakuFiles.All(file => file.Lang == "ja"), "Jimaku：文件条目语言 ja");
            Check(JimakuProvider.ParseFiles("[]").Count == 0, "Jimaku：空文件列表 → 0 条不抛异常（UI 显示没有找到字幕）");

            var jimakuError = string.Empty;
            try
            {
                JimakuProvider.ParseEntries(
                    """
                    {"error":"unauthorized"}
                    """);
            }
            catch (SubtitleSearchException ex)
            {
                jimakuError = ex.Message;
            }

            Check(jimakuError == "unauthorized", "Jimaku：对象形式错误体展示 error 文案");

            // 8) OpenSubtitles XML-RPC（无 Key）：body 构造 / token / 记录映射 / http→https / status 错误 / gzip 魔数 / 单页
            var xmlRpc = new OpenSubtitlesXmlRpcProvider(new System.Net.Http.HttpClient());
            Check(xmlRpc.Info.Id == "opensubtitles-xmlrpc" && OpenSubtitlesXmlRpcProvider.Source.Label == "OpenSubtitles (XML-RPC)", "XMLRPC：id/label");
            Check(!OpenSubtitlesXmlRpcProvider.Source.RequiresKey && OpenSubtitlesXmlRpcProvider.Source.SignUpUrl.Length == 0, "XMLRPC：无需 Key 且无申请地址");
            Check(OpenSubtitlesXmlRpcProvider.PageSize == 30, "XMLRPC：PageSize=30（单页）");
            Check(OpenSubtitlesXmlRpcProvider.Endpoint == "https://api.opensubtitles.org/xml-rpc", "XMLRPC：端点地址");

            var loginBody = OpenSubtitlesXmlRpcProvider.BuildLogInBody();
            Check(loginBody.Contains("<methodName>LogIn</methodName>", StringComparison.Ordinal), "XMLRPC：登录 body 方法名");
            Check(loginBody.Contains("<param><value><string></string></value></param>", StringComparison.Ordinal), "XMLRPC：登录 body 空凭据");
            Check(loginBody.Contains("<string>en</string>", StringComparison.Ordinal), "XMLRPC：登录 body 语言 en");
            Check(loginBody.Contains(OpenSubtitlesXmlRpcProvider.BuildUserAgent(), StringComparison.Ordinal), "XMLRPC：登录 body 使用 PickTV User-Agent");
            Check(OpenSubtitlesXmlRpcProvider.BuildUserAgent().StartsWith("PickTV v", StringComparison.Ordinal), "XMLRPC：User-Agent 形如 PickTV v版本");

            var xmlSearchBody = OpenSubtitlesXmlRpcProvider.BuildSearchBody("TOKEN", "A&B<C");
            Check(xmlSearchBody.Contains("<methodName>SearchSubtitles</methodName>", StringComparison.Ordinal), "XMLRPC：搜索 body 方法名");
            Check(xmlSearchBody.Contains("<string>TOKEN</string>", StringComparison.Ordinal), "XMLRPC：搜索 body token");
            Check(xmlSearchBody.Contains("<name>query</name><value><string>A&amp;B&lt;C</string></value>", StringComparison.Ordinal), "XMLRPC：搜索 body query 转义");
            Check(xmlSearchBody.Contains("<name>limit</name><value><int>30</int></value>", StringComparison.Ordinal), "XMLRPC：搜索 body limit=30");

            using (var xmlRequest = new System.Net.Http.HttpRequestMessage(System.Net.Http.HttpMethod.Post, OpenSubtitlesXmlRpcProvider.Endpoint))
            {
                xmlRequest.Content = new System.Net.Http.StringContent("<x/>", System.Text.Encoding.UTF8, "text/xml");
                OpenSubtitlesXmlRpcProvider.ApplyHeaders(xmlRequest);
                Check(xmlRequest.Headers.UserAgent.ToString().StartsWith("PickTV v", StringComparison.Ordinal), "XMLRPC：User-Agent 请求头");
                Check(xmlRequest.Content.Headers.TryGetValues("Content-Type", out var xmlContentType) && xmlContentType.First().StartsWith("text/xml", StringComparison.Ordinal), "XMLRPC：Content-Type 请求头");
            }

            const string xmlLoginJson =
                """
                <?xml version="1.0"?><methodResponse><params><param><value><struct>
                <member><name>status</name><value><string>200 OK</string></value></member>
                <member><name>token</name><value><string>abc123token</string></value></member>
                </struct></value></param></params></methodResponse>
                """;
            Check(OpenSubtitlesXmlRpcProvider.ParseToken(xmlLoginJson) == "abc123token", "XMLRPC：登录 token 提取");

            // 真实抓包结构（2025-09 实测 https://api.opensubtitles.org/xml-rpc）：token 在 status 之前。
            const string xmlLiveLogin =
                """
                <?xml version="1.0" encoding="utf-8"?><methodResponse><params><param><value><struct><member><name>token</name><value><string>REDACTED_TOKEN_VALUE_1234</string></value></member><member><name>status</name><value><string>200 OK</string></value></member><member><name>seconds</name><value><double>0.003000</double></value></member></struct></value></param></params></methodResponse>
                """;
            Check(OpenSubtitlesXmlRpcProvider.ParseToken(xmlLiveLogin) == "REDACTED_TOKEN_VALUE_1234", "XMLRPC：真实响应里 token 在 status 之前也能提取");
            Check(XmlRpcMemberForTest(xmlLiveLogin, "status") == "200 OK", "XMLRPC：真实响应 status 可解析");

            var xmlTokenError = string.Empty;
            try
            {
                OpenSubtitlesXmlRpcProvider.ParseToken(
                    """
                    <?xml version="1.0"?><methodResponse><params><param><value><struct>
                    <member><name>status</name><value><string>506 Server under maintenance</string></value></member>
                    </struct></value></param></params></methodResponse>
                    """);
            }
            catch (SubtitleSearchException ex)
            {
                xmlTokenError = ex.Message;
            }

            Check(xmlTokenError.Contains("506 Server under maintenance", StringComparison.Ordinal), "XMLRPC：登录失败展示 status 文案");

            const string xmlSearchXml =
                """
                <?xml version="1.0"?><methodResponse><params><param><value><struct>
                <member><name>status</name><value><string>200 OK</string></value></member>
                <member><name>data</name><value><array><data>
                <value><struct>
                  <member><name>IDSubtitle</name><value><string>111</string></value></member>
                  <member><name>SubFileName</name><value><string>Show.S01E02.chs.srt</string></value></member>
                  <member><name>SubLanguageID</name><value><string>chi</string></value></member>
                  <member><name>SubDownloadLink</name><value><string>http://dl.opensubtitles.org/download/1</string></value></member>
                </struct></value>
                <value><struct>
                  <member><name>MovieReleaseName</name><value><string>Show.S01E03.WEB-DL</string></value></member>
                  <member><name>SubLanguageID</name><value><string>eng</string></value></member>
                  <member><name>SubDownloadLink</name><value><string>https://dl.opensubtitles.org/download/2</string></value></member>
                </struct></value>
                <value><struct>
                  <member><name>MovieName</name><value><string>Show S01E04</string></value></member>
                  <member><name>SubDownloadLink</name><value><string>http://dl.opensubtitles.org/download/3</string></value></member>
                </struct></value>
                <value><struct>
                  <member><name>IDSubtitle</name><value><string>444</string></value></member>
                  <member><name>SubDownloadLink</name><value><string>http://dl.opensubtitles.org/download/4</string></value></member>
                </struct></value>
                <value><struct>
                  <member><name>SubFileName</name><value><string>no-link.srt</string></value></member>
                </struct></value>
                </data></array></value></member>
                </struct></value></param></params></methodResponse>
                """;
            var xmlPage = OpenSubtitlesXmlRpcProvider.ParseSearch(xmlSearchXml);
            var xmlFirst = xmlPage.Items.ElementAtOrDefault(0);
            Check(xmlPage.Items.Count == 4, "XMLRPC：跳过缺少 SubDownloadLink 的记录");
            Check(xmlFirst != null && xmlFirst.Name == "Show.S01E02.chs.srt" && xmlFirst.Lang == "chi", "XMLRPC：记录映射 SubFileName + SubLanguageID");
            Check(xmlFirst != null && xmlFirst.Url == "https://dl.opensubtitles.org/download/1", "XMLRPC：http 链接归一化为 https");
            Check(xmlPage.Items.ElementAtOrDefault(1)!.Name == "Show.S01E03.WEB-DL", "XMLRPC：缺 SubFileName 回退 MovieReleaseName");
            Check(xmlPage.Items.ElementAtOrDefault(2)!.Name == "Show S01E04", "XMLRPC：再回退 MovieName");
            Check(xmlPage.Items.ElementAtOrDefault(3)!.Name == "444", "XMLRPC：最后回退 IDSubtitle");
            Check(xmlPage.Items.ElementAtOrDefault(3)!.Url == "https://dl.opensubtitles.org/download/4", "XMLRPC：其余 http 链接同样归一化");
            Check(!xmlPage.HasMore, "XMLRPC：单页返回（HasMore 恒为 false）");
            Check(OpenSubtitlesXmlRpcProvider.Normalize(null) == string.Empty && OpenSubtitlesXmlRpcProvider.Normalize("https://a/b") == "https://a/b", "XMLRPC：空链接与 https 链接保持原样");

            var xmlStatusError = string.Empty;
            try
            {
                OpenSubtitlesXmlRpcProvider.ParseSearch(
                    """
                    <?xml version="1.0"?><methodResponse><params><param><value><struct>
                    <member><name>status</name><value><string>506 Server under maintenance</string></value></member>
                    </struct></value></param></params></methodResponse>
                    """);
            }
            catch (SubtitleSearchException ex)
            {
                xmlStatusError = ex.Message;
            }

            Check(xmlStatusError.Contains("506 Server under maintenance", StringComparison.Ordinal), "XMLRPC：搜索 status 错误作为可见文案");
            Check(OpenSubtitlesXmlRpcProvider.ParseSearch("<?xml version=\"1.0\"?><methodResponse><params><param><value><struct><member><name>status</name><value><string>200 OK</string></value></member></struct></value></param></params></methodResponse>").Items.Count == 0, "XMLRPC：无记录时返回空列表");

            // gzip：魔数判定 + 真实解包（下载内容常是 gzip 且 URL 不带 .gz）
            Check(SubtitleArchiveRules.IsGzipHeader(new byte[] { 0x1f, 0x8b, 0x08 }), "gzip：魔数 1f 8b 判定");
            Check(!SubtitleArchiveRules.IsGzipHeader(new byte[] { 0x1f, 0x00 }), "gzip：非 gzip 魔数不算");
            Check(!SubtitleArchiveRules.IsGzipHeader(new byte[] { 0x1f }), "gzip：不足 2 字节不算");
            Check(SubtitleArchiveRules.IsZipHeader(new byte[] { 0x50, 0x4b, 0x03, 0x04 }), "zip：魔数 PK 判定");
            Check(!SubtitleArchiveRules.IsZipHeader(System.Text.Encoding.ASCII.GetBytes("SRT")), "zip：非 zip 内容不算");

            var gzipTemp = Path.Combine(Path.GetTempPath(), "picktv-gzip-selfcheck-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(gzipTemp);
            try
            {
                var gzipPath = Path.Combine(gzipTemp, "movie.srt");
                using (var gzipStream = new GZipStream(File.Create(gzipPath), CompressionMode.Compress))
                using (var gzipWriter = new StreamWriter(gzipStream))
                {
                    gzipWriter.Write("1\n00:00:01,000 --> 00:00:02,000\nhi\n");
                }

                var gzipHead = new byte[2];
                using (var input = File.OpenRead(gzipPath))
                {
                    input.Read(gzipHead, 0, gzipHead.Length);
                }

                Check(SubtitleArchiveRules.IsGzipHeader(gzipHead), "gzip：文件名不带 .gz 也能按魔数识别");
                var gzipOut = Path.Combine(gzipTemp, "out.srt");
                SubtitleGzip.Unpack(gzipPath, gzipOut);
                Check(File.ReadAllText(gzipOut).Contains("00:00:01,000", StringComparison.Ordinal), "gzip：解包后内容正确");
            }
            finally
            {
                try
                {
                    Directory.Delete(gzipTemp, recursive: true);
                }
                catch
                {
                    // 清理失败忽略。
                }
            }

            // 9) 来源注册表：顺序与 id 查找（安卓端语义：assrt 默认）
            {
                var registry = new SubtitleProviderRegistry(new ISubtitleProvider[] { new AssrtProvider(new SubtitleSearchService()) });
                Check(registry.Default.Info.Id == "assrt", "注册表：默认来源 assrt");
                Check(registry.Get("subdl").Info.Id == "assrt", "注册表：未知 id 回退默认来源");
                var defaults = SubtitleProviderRegistry.CreateDefault(new System.Net.Http.HttpClient());
                Check(defaults.Providers.Select(provider => provider.Info.Id).SequenceEqual(new[] { "assrt", "opensubtitles", "subdl", "jimaku", "opensubtitles-xmlrpc" }), "注册表：内置来源顺序 assrt/opensubtitles/subdl/jimaku/opensubtitles-xmlrpc");
            }

            Console.WriteLine();
            Console.WriteLine(failures == 0 ? "全部通过 ✓" : "失败 " + failures + " 项 ✗");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>自检用：读取 XML-RPC 响应的某个纯量成员（XmlRpc 是 internal）。</summary>
        private static string XmlRpcMemberForTest(string xml, string name)
        {
            // 类型标签用通用匹配（而不是反向引用），避免分组编号写错。
            var pattern = "<member>\\s*<name>" + name + "</name>\\s*<value>\\s*<[^>]+>([^<]*)</[^>]+>\\s*</value>\\s*</member>";
            var match = System.Text.RegularExpressions.Regex.Match(xml, pattern, System.Text.RegularExpressions.RegexOptions.Singleline);
            return match.Success ? match.Groups[1].Value : string.Empty;
        }

        private static async Task<int> RunHistoryDiagnosticAsync()
        {
            Console.WriteLine("=== 播放历史写入诊断 ===");

            var dbPath = System.IO.Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "PickTV", "app.db");
            Console.WriteLine($"DB: {dbPath}");

            // 复现应用启动顺序：先 InitializeDatabaseAsync（内部会跑 EnsureSchemaAsync 的表修复）。
            var svc = new DatabaseService();
            await svc.InitializeDatabaseAsync();
            Console.WriteLine("InitializeDatabaseAsync: 完成");

            using (var conn = new Microsoft.Data.Sqlite.SqliteConnection($"Data Source={dbPath}"))
            {
                await conn.OpenAsync();

                using var pragma = conn.CreateCommand();
                pragma.CommandText = "PRAGMA foreign_keys";
                Console.WriteLine($"PRAGMA foreign_keys = {await pragma.ExecuteScalarAsync()}");

                using var count = conn.CreateCommand();
                count.CommandText = "select count(*) from PlaybackHistory";
                Console.WriteLine($"PlaybackHistory count = {await count.ExecuteScalarAsync()}");

                try
                {
                    using var ins = conn.CreateCommand();
                    ins.CommandText = @"INSERT INTO PlaybackHistory
(Id,MediaId,Title,Poster,SourceId,SourceName,MediaType,Position,Duration,LastPlayedAt,LineName,EpisodeName,EpisodeIndex,Speed,MediaItemId,PositionMs,DurationMs,PlayCount,Progress)
VALUES('diag-test','vod-1','诊断剧','','site1','诊断站','vod',1,2,'2026-01-01 00:00:00','线路1','第1集',0,1.0,0,1000,2000,1,1)";
                    await ins.ExecuteNonQueryAsync();
                    Console.WriteLine("直接 INSERT (MediaItemId=0): 成功");
                    using var del = conn.CreateCommand();
                    del.CommandText = "DELETE FROM PlaybackHistory WHERE Id='diag-test'";
                    await del.ExecuteNonQueryAsync();
                }
                catch (Exception ex)
                {
                    Console.WriteLine($"直接 INSERT (MediaItemId=0): 失败 -> {ex.GetType().Name}: {ex.Message}");
                }
            }

            try
            {
                await svc.SavePlaybackHistoryAsync(new PlaybackHistory
                {
                    Id = "diag-svc",
                    MediaId = "vod-2",
                    Title = "诊断剧2",
                    SourceId = "site1",
                    SourceName = "诊断站",
                    MediaType = "vod",
                    LineName = "线路1",
                    EpisodeName = "第1集",
                    EpisodeIndex = 0,
                    Position = 12,
                    Duration = 34,
                    LastPlayedAt = DateTime.Now
                });
                Console.WriteLine("DatabaseService.SavePlaybackHistoryAsync: 成功");
                var all = await svc.GetPlaybackHistoriesAsync();
                Console.WriteLine($"读回 {all.Count} 条; diag-svc 存在={all.Any(h => h.Id == "diag-svc")}");
                await svc.DeletePlaybackHistoryAsync("diag-svc");
            }
            catch (Exception ex)
            {
                Console.WriteLine($"DatabaseService.SavePlaybackHistoryAsync: 失败 -> {ex.GetType().Name}: {ex.Message}");
                Console.WriteLine("Inner: " + ex.InnerException?.Message);
                Console.WriteLine(ex.StackTrace);
            }

            return 0;
        }

        /// <summary>
        /// 真实网络自检：获取 GitHub 在线版本，验证「系统代理被限流时自动改走直连」。
        /// 用法：dotnet run --project winui/PickTV.Test -- --mpv-version-live-test
        /// </summary>
        private static async Task<int> RunMpvVersionLiveTestAsync()
        {
            Console.WriteLine("=== mpv-Yaozhi 在线版本获取（真实网络）===");
            var manager = new MpvVersionManager();
            try
            {
                var list = await manager.GetRemoteVersionsAsync(forceRefresh: true);
                Console.WriteLine($"✓ 使用通道: {manager.LastRouteDescription}");
                Console.WriteLine($"✓ 在线版本数: {list.Count}");
                foreach (var version in list)
                {
                    Console.WriteLine($"  - {version.Version,-8} {version.AssetName} ({version.SizeBytes / 1048576.0:F1} MB)");
                }

                Console.WriteLine();
                Console.WriteLine("全部通过");
                return 0;
            }
            catch (Exception ex)
            {
                Console.WriteLine($"✗ 获取失败: {ex.Message}");
                return 1;
            }
        }

        /// <summary>mpv-Yaozhi 版本管理解析自检（不依赖网络 / GUI）。</summary>
        private static int RunMpvVersionSelfCheck()
        {
            Console.WriteLine("=== mpv-Yaozhi 版本管理自检 ===");
            var failures = 0;

            void Check(string name, bool condition)
            {
                Console.WriteLine((condition ? "  ✓ " : "  ✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Check("发行包名 mpv-Yaozhi-1.0.2.7z → 1.0.2",
                MpvVersionManager.ParseVersionFromAssetName("mpv-Yaozhi-1.0.2.7z") == "1.0.2");
            Check("发行包名 Yaozhi-mpv-9.2.7z → 9.2",
                MpvVersionManager.ParseVersionFromAssetName("Yaozhi-mpv-9.2.7z") == "9.2");
            Check("更新日志首行 → 1.0.1",
                MpvVersionManager.ParseVersionFromText("mpv-Yaozhi V1.0.1 （9.10）更新：") == "1.0.1");
            Check("无法解析时返回 null",
                MpvVersionManager.ParseVersionFromAssetName("mpv-Yaozhi.7z") == null);

            const string json = """
            [
              {"tag_name":"mpv-Yaozhi（1.0.2）","name":"mpv-Yaozhi 1.0.2","prerelease":false,"published_at":"2026-09-11T19:05:45Z","body":"notes",
               "assets":[{"name":"mpv-Yaozhi-1.0.2.7z","size":351000000,"browser_download_url":"https://example.com/1.0.2.7z"}]},
              {"tag_name":"v1.0.6-internal","name":"mpv-Yaozhi 1.0.6 · 内测更新","prerelease":true,"published_at":"2026-09-21T03:52:10Z","assets":[]},
              {"tag_name":"mpv-Yaozhi-超分补帧完整依赖包","name":"依赖包","prerelease":false,"published_at":"2026-08-24T04:37:31Z",
               "assets":[{"name":"mpv-Yaozhi-VisionPack-1.0.1.7z","size":779000000,"browser_download_url":"https://example.com/vp.7z"}]}
            ]
            """;

            var releases = MpvVersionManager.ParseReleases(json);
            Check("只保留带主发行包的 Release", releases.Count == 1);
            Check("解析版本号与下载地址",
                releases.Count == 1 && releases[0].Version == "1.0.2" &&
                releases[0].DownloadUrl == "https://example.com/1.0.2.7z");
            Check("排除 VisionPack 依赖包", releases.All(v => v.AssetName?.Contains("VisionPack") != true));

            Console.WriteLine();
            Console.WriteLine(failures == 0 ? "全部通过" : $"失败 {failures} 项");
            return failures == 0 ? 0 : 1;
        }

        /// <summary>mpv JSON IPC 解析自检（不依赖 GUI / node）。</summary>
        private static int RunParserSelfCheck()
        {
            Console.WriteLine("=== MpvEventParser 自检 ===");
            var failures = 0;

            void Check(string name, bool condition)
            {
                Console.WriteLine((condition ? "  ✓ " : "  ✗ ") + name);
                if (!condition)
                {
                    failures++;
                }
            }

            Check("time-pos", MpvEventParser.TryParse(
                "{\"event\":\"property-change\",\"name\":\"time-pos\",\"data\":123.45}",
                out var pos) && pos.Name == "time-pos" && pos.Number.HasValue && Math.Abs(pos.Number.Value - 123.45) < 0.001);

            Check("duration", MpvEventParser.TryParse(
                "{\"event\":\"property-change\",\"name\":\"duration\",\"data\":60}",
                out var dur) && dur.Number.HasValue && Math.Abs(dur.Number.Value - 60) < 0.001);

            Check("pause=true", MpvEventParser.TryParse(
                "{\"event\":\"property-change\",\"name\":\"pause\",\"data\":true}",
                out var paused) && paused.Flag == true);

            Check("pause=false", MpvEventParser.TryParse(
                "{\"event\":\"property-change\",\"name\":\"pause\",\"data\":false}",
                out var resumed) && resumed.Flag == false);

            Check("eof-reached", MpvEventParser.TryParse(
                "{\"event\":\"property-change\",\"name\":\"eof-reached\",\"data\":true}",
                out var eof) && eof.Flag == true);

            Check("file-loaded", MpvEventParser.TryParse(
                "{\"event\":\"file-loaded\"}",
                out var loaded) && loaded.Event == "file-loaded" && !loaded.HasData);

            Check("danmaku-count", MpvEventParser.TryParse(
                "{\"event\":\"property-change\",\"name\":\"user-data/uosc_danmaku/danmaku-count\",\"data\":439}",
                out var danmaku) && danmaku.Number.HasValue && Math.Abs(danmaku.Number.Value - 439) < 0.001);

            Check("data:null", MpvEventParser.TryParse(
                "{\"event\":\"property-change\",\"name\":\"duration\",\"data\":null}",
                out var nullData) && nullData.IsNullData && !nullData.Number.HasValue);

            Check("malformed", !MpvEventParser.TryParse("{not json", out _));

            Check("error reply", MpvEventParser.TryParse(
                "{\"error\":\"invalid parameter\"}",
                out var error) && error.HasError);

            Check("success reply is not error", MpvEventParser.TryParse(
                "{\"error\":\"success\"}",
                out var success) && !success.HasError);

            // 固定启动参数：--wid 与输入相关参数必须存在（uosc 可交互的前提）。
            var fixedArgs = MpvLaunchArguments.BuildFixedArguments("picktv-test-pipe", new IntPtr(1234));
            Check("ipc-server", fixedArgs.Contains("--input-ipc-server=picktv-test-pipe"));
            Check("idle", fixedArgs.Contains("--idle=yes"));
            Check("keep-open", fixedArgs.Contains("--keep-open=yes"));
            Check("wid", fixedArgs.Contains("--wid=1234"));
            Check("input-cursor", fixedArgs.Contains(MpvLaunchArguments.InputCursor));
            Check("input-vo-keyboard", fixedArgs.Contains(MpvLaunchArguments.InputVoKeyboard));
            Check("cursor-autohide", fixedArgs.Contains(MpvLaunchArguments.CursorAutohide));

            Console.WriteLine();
            Console.WriteLine(failures == 0 ? "✓ MpvEventParser 全部通过" : $"✗ MpvEventParser 失败 {failures} 项");
            return failures;
        }
    }
}
