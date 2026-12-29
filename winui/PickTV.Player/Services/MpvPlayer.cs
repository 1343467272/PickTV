using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>
/// MPV 播放器原生接口封装 - 增强版支持 mpv-Yaozhi
/// </summary>
public class MpvPlayer : IMpvPlayer
{
    private IntPtr _mpvHandle;
    private bool _disposed;
    private bool _initialized;
    private CancellationTokenSource? _eventLoopCts;
    private Task? _eventLoopTask;
    private volatile bool _awaitingFirstFrame;
    private double _pendingStartSeconds = -1;
    private readonly MpvLaunchOptions? _launchOptions;

    // 事件定义
    public event EventHandler<double>? PositionChanged;
    public event EventHandler<double>? DurationChanged;
    public event EventHandler? EndReached;
    public event EventHandler<string>? ErrorOccurred;
    public event EventHandler? FileLoaded;
    public event EventHandler? FirstFrameRendered;
    public event EventHandler<bool>? PauseChanged;
    public event EventHandler<MpvPropertyChangeEventArgs>? PropertyChanged;
    public event EventHandler<string>? LogMessage;
    public event EventHandler<int>? PlaylistPosChanged;

    public MpvPlayer(MpvLaunchOptions? launchOptions = null)
    {
        // 确保 mpv-2.dll / libmpv-2.dll 能被解析（官方 dev 构建用 libmpv-2.dll 命名）。
        MpvNativeLibrary.EnsureResolver();
        _launchOptions = launchOptions;
        _mpvHandle = MpvCreateContext();
        if (_mpvHandle == IntPtr.Zero)
        {
            throw new Exception("Failed to create MPV context");
        }
    }

    public void Initialize(IntPtr windowHandle)
    {
        if (_initialized)
            return;

        try
        {
            // 关键：先下发与进程模式完全相同的启动参数（config-dir / include / 状态目录 /
            // script-opts / 请求头 / 快速起播缓冲……）。config-dir 指向同一份 mpv-Yaozhi
            // portable_config，libmpv 会自行加载其中的 uosc / uosc_danmaku 等脚本，
            // 因此弹幕加载匹配行为与 mpv.exe 进程模式一致（复刻 yaozhi-mpv）。
            _launchOptions?.ApplyTo(this);

            // libmpv 默认 config=no：即使设了 config-dir，mpv 也不会读取 <config-dir>/mpv.conf、
            // <config-dir>/script-opts/*.conf 和 <config-dir>/scripts/。显式打开 config 后，libmpv
            // 就与 mpv.exe 进程模式（config-dir 由 CLI 触发）完全一致：
            //   - script-opts/uosc.conf（控件布局/图标）与 script-opts/uosc_danmaku.conf
            //     （auto_load=yes、autoload_for_url=yes、api_server/fallback_server…）才会生效，
            //     播放器里才会有弹幕菜单并自动加载弹幕；
            //   - 因此无需再手动 load-config-file / load-script（手动加载会与原生加载重复执行脚本）。
            // 应用自身的 --script-opts（uosc-top_bar 等）由 MpvLaunchOptions 下发，优先级高于 *.conf。
            if (MpvPaths.BundleExists)
            {
                SetOptionString("config-dir", MpvPaths.BundleConfigDir);
            }

            SetOptionString("config", "yes");

            // 进程模式在命令行（MpvLaunchArguments.BuildFixedArguments）下发的固定播放选项，
            // libmpv 必须在 Initialize 之前用同样的方式补上，否则：
            //  - input-cursor=no → mpv 不接管光标，cursor-autohide 失效（鼠标不自动隐藏）、
            //    uosc 靠 mouse-pos 判断鼠标靠近，控件也就一直不出现；
            //  - input-vo-keyboard / idle / keep-open / force-window 与进程模式保持一致。
            SetOptionString("idle", "yes");
            SetOptionString("keep-open", "yes");
            SetOptionString("force-window", "immediate");
            SetOptionString("input-cursor", "yes");
            SetOptionString("input-vo-keyboard", "yes");
            SetOptionString("cursor-autohide", "1500");

            // bundle 的字体目录：进程模式靠 --config-dir 让 ~~/fonts 指向 bundle/fonts；libmpv 下
            // ~~ 会解析到 mpv 默认配置目录（%APPDATA%\mpv），uosc 的图标字体（uosc_icons.otf 等）就找不到，
            // 控件文字/图标会重叠成一团。这里显式指向 bundle/fonts（字体目录是 init-only，必须先设）。
            var fontsDir = Path.Combine(MpvPaths.BundleConfigDir, "fonts");
            if (Directory.Exists(fontsDir))
            {
                SetOptionString("sub-fonts-dir", fontsDir);
                SetOptionString("osd-fonts-dir", fontsDir);
            }

            // 进程内渲染：把宿主窗口句柄交给 mpv（与进程模式 --wid= 等价）。
            if (windowHandle != IntPtr.Zero)
            {
                SetOptionString("wid", windowHandle.ToString());
            }

            // 兜底：bundle 缺失时也不要弹出内置 OSC；有 bundle 时 mpv.conf 已是同值。
            SetOptionString("osc", "no");
            SetOptionString("osd-level", "1");

            // 初始化 MPV
            CheckError(MpvInitialize(_mpvHandle));

            // 请求日志消息
            CheckError(MpvRequestLogMessages(_mpvHandle, "info"));

            // 观察属性变化
            ObserveProperty("time-pos", MpvFormat.Double);
            ObserveProperty("duration", MpvFormat.Double);
            ObserveProperty("pause", MpvFormat.Flag);
            ObserveProperty("eof-reached", MpvFormat.Flag);
            ObserveProperty("playlist-pos", MpvFormat.Int64);
            // 倍速：一起看要识别用户调整倍速并上报（对齐安卓 onPlaybackParametersChanged）。
            ObserveProperty("speed", MpvFormat.Double);
            // 首帧信号：video-format 在首个视频帧解码后由 null 变为具体格式。
            ObserveProperty("video-format", MpvFormat.String);
            // uosc 文本输入状态（宿主窗口据此启用系统 IME）。
            ObserveProperty("input-ime", MpvFormat.Flag);

            _initialized = true;

            // bundle 的 mpv.conf / script-opts/*.conf / scripts 已由 config=yes + config-dir 在
            // mpv_initialize 时原生加载（与进程模式同一份 portable_config），此处不再手动加载。

            // 启动事件循环
            StartEventLoop();
        }
        catch (Exception ex)
        {
            ErrorOccurred?.Invoke(this, $"MPV 初始化失败: {ex.Message}");
            throw;
        }
    }

    /// <summary>
    /// 启动事件循环
    /// </summary>
    private void StartEventLoop()
    {
        _eventLoopCts = new CancellationTokenSource();
        _eventLoopTask = Task.Run(() => EventLoop(_eventLoopCts.Token));
    }

    /// <summary>
    /// 事件循环 - 处理 MPV 事件
    /// </summary>
    private void EventLoop(CancellationToken cancellationToken)
    {
        while (!cancellationToken.IsCancellationRequested && !_disposed)
        {
            try
            {
                var eventPtr = MpvWaitEvent(_mpvHandle, 0.1);
                if (eventPtr == IntPtr.Zero)
                    continue;

                var mpvEvent = Marshal.PtrToStructure<MpvEvent>(eventPtr);

                switch (mpvEvent.EventId)
                {
                    case MpvEventId.PropertyChange:
                        HandlePropertyChange(mpvEvent.Data);
                        break;
                    case MpvEventId.FileLoaded:
                        ApplyPendingStart();
                        FileLoaded?.Invoke(this, EventArgs.Empty);
                        break;
                    case MpvEventId.EndFile:
                        EndReached?.Invoke(this, EventArgs.Empty);
                        break;
                    case MpvEventId.LogMessage:
                        HandleLogMessage(mpvEvent.Data);
                        break;
                }
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"事件循环错误: {ex.Message}");
            }
        }
    }

    /// <summary>
    /// 处理属性变化事件
    /// </summary>
    private void HandlePropertyChange(IntPtr dataPtr)
    {
        if (dataPtr == IntPtr.Zero)
            return;

        var propertyEvent = Marshal.PtrToStructure<MpvEventProperty>(dataPtr);
        var propertyName = Marshal.PtrToStringAnsi(propertyEvent.Name) ?? "";

        switch (propertyName)
        {
            case "time-pos":
                if (propertyEvent.Format == MpvFormat.Double && propertyEvent.Data != IntPtr.Zero)
                {
                    var position = Marshal.PtrToStructure<double>(propertyEvent.Data);
                    PositionChanged?.Invoke(this, position);
                }
                break;
            case "duration":
                if (propertyEvent.Format == MpvFormat.Double && propertyEvent.Data != IntPtr.Zero)
                {
                    var duration = Marshal.PtrToStructure<double>(propertyEvent.Data);
                    DurationChanged?.Invoke(this, duration);
                }
                break;
            case "pause":
                if (propertyEvent.Format == MpvFormat.Flag && propertyEvent.Data != IntPtr.Zero)
                {
                    var isPaused = Marshal.ReadInt32(propertyEvent.Data) != 0;
                    PauseChanged?.Invoke(this, isPaused);
                }
                break;
            case "playlist-pos":
                if (propertyEvent.Format == MpvFormat.Int64 && propertyEvent.Data != IntPtr.Zero)
                {
                    var playlistPosition = Marshal.ReadInt64(propertyEvent.Data);
                    PlaylistPosChanged?.Invoke(this, (int)playlistPosition);
                }
                break;
            case "video-format":
                if (_awaitingFirstFrame && propertyEvent.Format == MpvFormat.String && propertyEvent.Data != IntPtr.Zero)
                {
                    var format = Marshal.PtrToStringUTF8(propertyEvent.Data);
                    if (!string.IsNullOrEmpty(format))
                    {
                        _awaitingFirstFrame = false;
                        FirstFrameRendered?.Invoke(this, EventArgs.Empty);
                    }
                }
                break;
        }

        PropertyChanged?.Invoke(this, new MpvPropertyChangeEventArgs(propertyName, propertyEvent.Format));
    }

    /// <summary>
    /// 处理日志消息
    /// </summary>
    private void HandleLogMessage(IntPtr dataPtr)
    {
        if (dataPtr == IntPtr.Zero)
            return;

        var logEvent = Marshal.PtrToStructure<MpvEventLogMessage>(dataPtr);
        var message = Marshal.PtrToStringAnsi(logEvent.Text) ?? "";
        LogMessage?.Invoke(this, message);
    }

    /// <summary>
    /// 观察属性变化
    /// </summary>
    private void ObserveProperty(string name, MpvFormat format)
    {
        var replyUserdata = (ulong)name.GetHashCode();
        CheckError(MpvObserveProperty(_mpvHandle, replyUserdata, name, (int)format));
    }

    public void LoadMedia(string url)
    {
        if (_mpvHandle == IntPtr.Zero || !_initialized)
            throw new InvalidOperationException("MPV not initialized");

        _awaitingFirstFrame = true;
        var command = new[] { "loadfile", url, "replace" };
        CheckError(MpvCommand(_mpvHandle, command));
    }

    public bool IsUoscMenuOpen
    {
        get
        {
            var value = GetPropertyString("user-data/uosc/menu/type");
            return !string.IsNullOrEmpty(value)
                && !string.Equals(value, "undefined", StringComparison.OrdinalIgnoreCase)
                && !string.Equals(value, "none", StringComparison.OrdinalIgnoreCase);
        }
    }

    public bool IsImeActive => GetPropertyBool("input-ime");

    public void LoadMedia(string url, double startSeconds)
    {
        // 进程模式在 file-loaded 后才 seek，避免文件尚未加载时 seek 丢失；libmpv 同样处理。
        _pendingStartSeconds = startSeconds;
        LoadMedia(url);
    }

    public void LoadPlaylist(string playlistPath, int startIndex, double startSeconds)
    {
        _awaitingFirstFrame = true;
        _pendingStartSeconds = startSeconds;
        // 每条 #EXTINF 自带标题，清掉全局 force-media-title，避免所有集显示同一标题。
        // 注意：mpv 的 C API 里没有 set_property 命令，必须用 mpv_set_property_string。
        SetProperty("force-media-title", string.Empty);
        Command(new[] { "loadlist", playlistPath, "replace" });
        SetProperty("playlist-pos", startIndex);
    }

    /// <summary>把 LoadMedia/LoadPlaylist 的续播点在 file-loaded 后一次性生效。</summary>
    private void ApplyPendingStart()
    {
        var start = _pendingStartSeconds;
        _pendingStartSeconds = -1;
        if (start > 1.0)
        {
            Seek(start);
        }
    }

    public void SetPlaylistPosition(int index) => SetProperty("playlist-pos", index);

    /// <summary>
    /// 执行 MPV 命令（通用方法）
    /// </summary>
    public void Command(string[] args)
    {
        if (_mpvHandle == IntPtr.Zero || !_initialized)
            throw new InvalidOperationException("MPV not initialized");

        CheckError(MpvCommand(_mpvHandle, args));
    }

    /// <summary>
    /// 异步执行命令
    /// </summary>
    public void CommandAsync(string[] args, ulong replyUserdata = 0)
    {
        if (_mpvHandle == IntPtr.Zero || !_initialized)
            throw new InvalidOperationException("MPV not initialized");

        CheckError(MpvCommandAsync(_mpvHandle, replyUserdata, args));
    }

    /// <summary>
    /// 加载配置文件
    /// </summary>
    public void LoadConfigFile(string filePath)
    {
        if (!File.Exists(filePath))
            throw new FileNotFoundException($"配置文件不存在: {filePath}");

        Command(new[] { "load-config-file", filePath });
    }

    public void Play()
    {
        SetProperty("pause", false);
    }

    public void Pause()
    {
        SetProperty("pause", true);
    }

    public void Stop()
    {
        var command = new[] { "stop" };
        MpvCommand(_mpvHandle, command);
    }

    public void Seek(double position)
    {
        // 固定 InvariantCulture：小数点必须是 '.'，否则某些区域设置下 mpv 会解析失败。
        var command = new[]
        {
            "seek",
            position.ToString(System.Globalization.CultureInfo.InvariantCulture),
            "absolute",
        };
        MpvCommand(_mpvHandle, command);
    }

    public double GetPosition()
    {
        return GetPropertyDouble("time-pos");
    }

    public double GetDuration()
    {
        return GetPropertyDouble("duration");
    }

    public void SetVolume(int volume)
    {
        SetProperty("volume", volume);
    }

    public void SetPlaybackRate(double rate)
    {
        SetProperty("speed", rate);
    }

    /// <summary>
    /// 设置选项（初始化前）
    /// </summary>
    public void SetOptionString(string name, string value)
    {
        if (_mpvHandle == IntPtr.Zero)
            return;

        CheckError(MpvSetOptionString(_mpvHandle, name, value));
    }

    /// <summary>
    /// 设置属性（运行时）
    /// </summary>
    public void SetProperty(string name, object value)
    {
        if (_mpvHandle == IntPtr.Zero || !_initialized) return;

        if (value is bool boolValue)
        {
            CheckError(MpvSetPropertyString(_mpvHandle, name, boolValue ? "yes" : "no"));
        }
        else if (value is int intValue)
        {
            CheckError(MpvSetPropertyString(_mpvHandle, name, intValue.ToString()));
        }
        else if (value is double doubleValue)
        {
            CheckError(MpvSetPropertyString(_mpvHandle, name, doubleValue.ToString()));
        }
        else
        {
            CheckError(MpvSetPropertyString(_mpvHandle, name, value?.ToString() ?? ""));
        }
    }

    private double GetPropertyDouble(string name)
    {
        if (_mpvHandle == IntPtr.Zero || !_initialized) return 0;

        double result = 0;
        MpvGetPropertyDouble(_mpvHandle, name, ref result);
        return result;
    }

    /// <summary>
    /// 获取字符串属性
    /// </summary>
    public string GetPropertyString(string name)
    {
        if (_mpvHandle == IntPtr.Zero || !_initialized) return string.Empty;

        var resultPtr = MpvGetPropertyString(_mpvHandle, name);
        if (resultPtr == IntPtr.Zero)
            return string.Empty;

        var result = Marshal.PtrToStringUTF8(resultPtr) ?? string.Empty;
        MpvFree(resultPtr);
        return result;
    }

    /// <summary>
    /// 获取布尔属性
    /// </summary>
    public bool GetPropertyBool(string name)
    {
        if (_mpvHandle == IntPtr.Zero || !_initialized) return false;

        int result = 0;
        MpvGetPropertyFlag(_mpvHandle, name, ref result);
        return result != 0;
    }

    private void CheckError(int error)
    {
        if (error < 0)
        {
            var errorStr = Marshal.PtrToStringUTF8(MpvErrorString(error));
            ErrorOccurred?.Invoke(this, errorStr ?? "Unknown error");
        }
    }

    public void Dispose()
    {
        if (_disposed) return;

        // 停止事件循环
        _eventLoopCts?.Cancel();
        _eventLoopTask?.Wait(TimeSpan.FromSeconds(2));

        if (_mpvHandle != IntPtr.Zero)
        {
            MpvTerminateDestroy(_mpvHandle);
            _mpvHandle = IntPtr.Zero;
        }

        _eventLoopCts?.Dispose();
        _disposed = true;
        GC.SuppressFinalize(this);
    }

    #region P/Invoke 声明

    // 基础函数
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr mpv_create();

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_initialize(IntPtr ctx);

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void mpv_terminate_destroy(IntPtr ctx);

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr mpv_error_string(int error);

    // 命令函数：mpv 要求参数为 **NULL 结尾的 UTF-8 指针数组**。旧实现直接传 string[]，
    // 既没有补 NULL 结尾、又是 ANSI 编码，libmpv 模式下调用 mpv_command 必然越界崩溃
    // （实测 AccessViolationException）。这里改为 IntPtr[] 并在 InvokeCommand 里编组。
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_command(IntPtr ctx, IntPtr[] args);

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_command_async(IntPtr ctx, ulong reply_userdata, IntPtr[] args);

    // 选项设置（初始化前）：name/value 均为 UTF-8，用 IntPtr 显式编组以正确处理中文。
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_set_option_string(IntPtr ctx, IntPtr name, IntPtr value);

    // 属性操作（运行时）
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_set_property_string(IntPtr ctx, IntPtr name, IntPtr value);

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr mpv_get_property_string(IntPtr ctx, IntPtr name);

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_get_property(IntPtr ctx, [MarshalAs(UnmanagedType.LPStr)] string name, int format, ref double data);

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_get_property(IntPtr ctx, [MarshalAs(UnmanagedType.LPStr)] string name, int format, ref int data);

    // 属性观察
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_observe_property(IntPtr ctx, ulong reply_userdata, IntPtr name, int format);

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int mpv_unobserve_property(IntPtr ctx, ulong registered_reply_userdata);

    // 事件处理
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr mpv_wait_event(IntPtr ctx, double timeout);

    // 日志
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl, CharSet = CharSet.Ansi)]
    private static extern int mpv_request_log_messages(IntPtr ctx, string min_level);

    // 内存管理
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void mpv_free(IntPtr data);

    // 便捷方法别名
    private static IntPtr MpvCreateContext() => mpv_create();
    private static int MpvInitialize(IntPtr ctx) => mpv_initialize(ctx);
    private static int MpvCommand(IntPtr ctx, string[] args) => InvokeCommand(ctx, args, async: false, 0);
    private static int MpvCommandAsync(IntPtr ctx, ulong userdata, string[] args) => InvokeCommand(ctx, args, async: true, userdata);
    private static int MpvSetOptionString(IntPtr ctx, string name, string value)
        => WithUtf8Pair(ctx, name, value, static (c, n, v) => mpv_set_option_string(c, n, v));
    private static int MpvSetPropertyString(IntPtr ctx, string name, string value)
        => WithUtf8Pair(ctx, name, value, static (c, n, v) => mpv_set_property_string(c, n, v));
    private static IntPtr MpvGetPropertyString(IntPtr ctx, string name)
    {
        var namePtr = Marshal.StringToCoTaskMemUTF8(name);
        try
        {
            return mpv_get_property_string(ctx, namePtr);
        }
        finally
        {
            Marshal.FreeCoTaskMem(namePtr);
        }
    }

    private static int MpvGetPropertyDouble(IntPtr ctx, string name, ref double data) => mpv_get_property(ctx, name, (int)MpvFormat.Double, ref data);
    private static int MpvGetPropertyFlag(IntPtr ctx, string name, ref int data) => mpv_get_property(ctx, name, (int)MpvFormat.Flag, ref data);
    private static int MpvObserveProperty(IntPtr ctx, ulong userdata, string name, int format)
    {
        var namePtr = Marshal.StringToCoTaskMemUTF8(name);
        try
        {
            return mpv_observe_property(ctx, userdata, namePtr, format);
        }
        finally
        {
            Marshal.FreeCoTaskMem(namePtr);
        }
    }

    /// <summary>把托管字符串数组编组为 NULL 结尾的 UTF-8 指针数组调用 mpv（mpv_command 的硬性要求）。</summary>
    private static int InvokeCommand(IntPtr ctx, string[] args, bool async, ulong replyUserdata)
    {
        var pointers = new IntPtr[args.Length + 1];
        try
        {
            for (var i = 0; i < args.Length; i++)
            {
                pointers[i] = Marshal.StringToCoTaskMemUTF8(args[i] ?? string.Empty);
            }

            pointers[args.Length] = IntPtr.Zero;
            return async ? mpv_command_async(ctx, replyUserdata, pointers) : mpv_command(ctx, pointers);
        }
        finally
        {
            for (var i = 0; i < args.Length; i++)
            {
                if (pointers[i] != IntPtr.Zero)
                {
                    Marshal.FreeCoTaskMem(pointers[i]);
                }
            }
        }
    }

    private static int WithUtf8Pair(IntPtr ctx, string name, string value, Func<IntPtr, IntPtr, IntPtr, int> call)
    {
        var namePtr = Marshal.StringToCoTaskMemUTF8(name);
        var valuePtr = Marshal.StringToCoTaskMemUTF8(value ?? string.Empty);
        try
        {
            return call(ctx, namePtr, valuePtr);
        }
        finally
        {
            Marshal.FreeCoTaskMem(namePtr);
            Marshal.FreeCoTaskMem(valuePtr);
        }
    }
    private static IntPtr MpvWaitEvent(IntPtr ctx, double timeout) => mpv_wait_event(ctx, timeout);
    private static int MpvRequestLogMessages(IntPtr ctx, string level) => mpv_request_log_messages(ctx, level);
    private static IntPtr MpvErrorString(int error) => mpv_error_string(error);
    private static void MpvTerminateDestroy(IntPtr ctx) => mpv_terminate_destroy(ctx);
    private static void MpvFree(IntPtr data) => mpv_free(data);

    #endregion

    #region 数据结构

    /// <summary>
    /// MPV 事件 ID
    /// </summary>
    private enum MpvEventId
    {
        None = 0,
        Shutdown = 1,
        LogMessage = 2,
        GetPropertyReply = 3,
        SetPropertyReply = 4,
        CommandReply = 5,
        StartFile = 6,
        EndFile = 7,
        FileLoaded = 8,
        Idle = 11,
        ClientMessage = 16,
        VideoReconfig = 17,
        AudioReconfig = 18,
        Seek = 20,
        PlaybackRestart = 21,
        PropertyChange = 22,
        QueueOverflow = 24
    }

    /// <summary>
    /// MPV 数据格式
    /// </summary>
    private enum MpvFormat
    {
        None = 0,
        String = 1,
        OsdString = 2,
        Flag = 3,
        Int64 = 4,
        Double = 5,
        Node = 6,
        NodeArray = 7,
        NodeMap = 8,
        ByteArray = 9
    }

    /// <summary>
    /// MPV 事件结构
    /// </summary>
    [StructLayout(LayoutKind.Sequential)]
    private struct MpvEvent
    {
        public MpvEventId EventId;
        public int Error;
        public ulong ReplyUserdata;
        public IntPtr Data;
    }

    /// <summary>
    /// MPV 属性事件结构
    /// </summary>
    [StructLayout(LayoutKind.Sequential)]
    private struct MpvEventProperty
    {
        public IntPtr Name;
        public MpvFormat Format;
        public IntPtr Data;
    }

    /// <summary>
    /// MPV 日志消息结构
    /// </summary>
    [StructLayout(LayoutKind.Sequential)]
    private struct MpvEventLogMessage
    {
        public IntPtr Prefix;
        public IntPtr Level;
        public IntPtr Text;
    }

    #endregion

    ~MpvPlayer()
    {
        Dispose();
    }
}

/// <summary>
/// 属性变化事件参数
/// </summary>
public class MpvPropertyChangeEventArgs : EventArgs
{
    public string PropertyName { get; }
    public object Format { get; }

    public MpvPropertyChangeEventArgs(string propertyName, object format)
    {
        PropertyName = propertyName;
        Format = format;
    }
}
