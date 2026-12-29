using System;
using System.Diagnostics;
using System.IO;
using System.Text;

namespace PickTV.Core.Services;

/// <summary>
/// click → resolved → submitted → firstFrame 的端到端起播打点（对齐安卓 <c>StartupTrace</c>）。
///
/// <para>只记录日志，绝不改变播放行为。一次只跟一条起播：新的 <see cref="Begin"/> 会作废并记录上一条，
/// 每个标记幂等，播放器重建或换画质解析不会重复计时。日志同时写 Debug 输出与
/// <c>%LOCALAPPDATA%\PickTV\startup-trace.log</c>（与 mpv 探测的 startup.log 分开），
/// 便于无调试器时归因“解析慢 / 起播慢 / 解码慢”。</para>
/// </summary>
public sealed class StartupTrace
{
    private const string Tag = "PickTVStartup";
    private const long MaxFileBytes = 512 * 1024;

    private static readonly object FileGate = new();
    private static long _fileBytes;

    private readonly object _gate = new();
    private readonly Action<string>? _sink;
    private int _generation;
    private Session? _current;

    public StartupTrace()
        : this(null)
    {
    }

    /// <summary>测试用：注入日志接收器；为 null 时写 Debug 输出与 startup.log。</summary>
    public StartupTrace(Action<string>? sink) => _sink = sink;

    /// <summary>最近一次完整 / 中止的日志行，供自检断言。</summary>
    public string? LastLog { get; private set; }

    /// <summary>用户点了某一集，开启一次起播计时。</summary>
    public void Begin(string? site, string? flag, string? episode)
    {
        lock (_gate)
        {
            var previous = _current;
            _current = new Session(++_generation, site ?? string.Empty, flag ?? string.Empty, episode ?? string.Empty);
            if (previous != null)
            {
                previous.Supersede();
                if (previous.Logged)
                {
                    LastLog = previous.LogLine;
                    Write(previous.LogLine);
                }
            }
        }
    }

    /// <summary>播放结果已到手；<paramref name="source"/> 为 cache / detail / race / single。</summary>
    public void Resolved(string? source, bool useParse)
    {
        lock (_gate)
        {
            _current?.Resolved(source, useParse);
        }
    }

    /// <summary>媒体已交给播放器（prepare / loadfile 已发出）。</summary>
    public void Submitted()
    {
        lock (_gate)
        {
            _current?.Submitted();
        }
    }

    /// <summary>播放器已加载文件（mpv file-loaded）。</summary>
    public void Ready()
    {
        lock (_gate)
        {
            _current?.Ready();
        }
    }

    /// <summary>首帧已渲染：关闭并记录。</summary>
    public void FirstFrame()
    {
        lock (_gate)
        {
            Finish(session => session.FirstFrame());
        }
    }

    /// <summary>起播失败：关闭并记录。</summary>
    public void Fail(string? reason)
    {
        lock (_gate)
        {
            Finish(session => session.Fail(reason));
        }
    }

    /// <summary>未出首帧就离开播放页：关闭并记录 cancelled。</summary>
    public void Cancel()
    {
        lock (_gate)
        {
            Finish(session => session.Cancel());
        }
    }

    private void Finish(Action<Session> action)
    {
        var session = _current;
        if (session == null)
        {
            return;
        }

        action(session);
        if (session.Logged)
        {
            LastLog = session.LogLine;
            Write(session.LogLine);
            _current = null;
        }
    }

    private void Write(string line)
    {
        if (_sink != null)
        {
            try
            {
                _sink(line);
            }
            catch
            {
                // 接收器失败绝不影响播放。
            }

            return;
        }

        Debug.WriteLine(line, Tag);
        try
        {
            AppendFile(line);
        }
        catch
        {
            // 日志落盘是 best-effort。
        }
    }

    private static void AppendFile(string line)
    {
        Directory.CreateDirectory(AppPaths.LocalRoot);
        var path = AppPaths.StartupTraceLogPath;

        lock (FileGate)
        {
            if (_fileBytes == 0 && File.Exists(path))
            {
                try
                {
                    _fileBytes = new FileInfo(path).Length;
                }
                catch
                {
                    _fileBytes = 0;
                }
            }

            if (_fileBytes > MaxFileBytes)
            {
                File.WriteAllText(path, string.Empty);
                _fileBytes = 0;
            }

            var text = line + Environment.NewLine;
            File.AppendAllText(path, text, Encoding.UTF8);
            _fileBytes += Encoding.UTF8.GetByteCount(text);
        }
    }

    /// <summary>一次起播的可变状态；所有标记幂等。</summary>
    private sealed class Session
    {
        private readonly long _clickedAt;
        private string _source = string.Empty;
        private bool _useParse;
        private long _resolvedAt;
        private long _submittedAt;
        private long _readyAt;
        private long _firstFrameAt;

        public Session(int generation, string site, string flag, string episode)
        {
            Generation = generation;
            Site = site;
            Flag = flag;
            Episode = episode;
            _clickedAt = Environment.TickCount64;
        }

        public int Generation { get; }

        public string Site { get; }

        public string Flag { get; }

        public string Episode { get; }

        public bool Logged { get; private set; }

        public string LogLine { get; private set; } = string.Empty;

        public void Resolved(string? source, bool useParse)
        {
            if (_resolvedAt != 0)
            {
                return;
            }

            _source = source ?? string.Empty;
            _useParse = useParse;
            _resolvedAt = Environment.TickCount64;
        }

        public void Submitted()
        {
            if (Logged || _submittedAt != 0 || _resolvedAt == 0)
            {
                return;
            }

            _submittedAt = Environment.TickCount64;
        }

        public void Ready()
        {
            if (Logged || _readyAt != 0 || _submittedAt == 0)
            {
                return;
            }

            _readyAt = Environment.TickCount64;
        }

        public void FirstFrame()
        {
            if (Logged)
            {
                return;
            }

            _firstFrameAt = Environment.TickCount64;
            Log("ok");
        }

        public void Fail(string? reason)
        {
            if (Logged)
            {
                return;
            }

            Log(string.IsNullOrEmpty(reason) ? "fail" : reason!);
        }

        public void Cancel()
        {
            if (Logged)
            {
                return;
            }

            Log("cancelled");
        }

        public void Supersede()
        {
            if (Logged)
            {
                return;
            }

            Log("superseded");
        }

        private static long Delta(long from, long to) => from == 0 || to == 0 ? -1 : to - from;

        private void Log(string outcome)
        {
            var end = _firstFrameAt != 0 ? _firstFrameAt : Environment.TickCount64;
            LogLine = "startup site=" + Site + " flag=" + Flag + " episode=" + Episode
                + " source=" + (string.IsNullOrEmpty(_source) ? "none" : _source)
                + " parse=" + _useParse
                + " outcome=" + outcome
                + " resolveMs=" + Delta(_clickedAt, _resolvedAt)
                + " submitMs=" + Delta(_resolvedAt, _submittedAt)
                + " readyMs=" + Delta(_clickedAt, _readyAt)
                + " decodeMs=" + Delta(_readyAt, _firstFrameAt)
                + " firstFrameMs=" + Delta(_clickedAt, _firstFrameAt == 0 ? end : _firstFrameAt);
            Logged = true;
        }
    }
}
