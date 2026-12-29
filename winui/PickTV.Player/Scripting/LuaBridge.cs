using System;
using System.Collections.Generic;
using System.Text.Json;
using PickTV.Player.Services;

namespace PickTV.Player.Scripting;

/// <summary>
/// WinUI 与 MPV Lua 脚本之间的通信桥接
/// </summary>
public class LuaBridge
{
    private readonly IMpvPlayer _player;
    private readonly MpvScriptManager _scriptManager;
    private readonly Dictionary<string, Action<string[]>> _messageHandlers = new();

    public event EventHandler<LuaMessageEventArgs>? MessageReceived;

    public LuaBridge(IMpvPlayer player, MpvScriptManager scriptManager)
    {
        _player = player;
        _scriptManager = scriptManager;

        // 监听 MPV 属性变化来接收脚本消息
        _player.PropertyChanged += OnPropertyChanged;
    }

    /// <summary>
    /// 注册消息处理器
    /// </summary>
    public void RegisterMessageHandler(string messageType, Action<string[]> handler)
    {
        _messageHandlers[messageType] = handler;
    }

    /// <summary>
    /// 处理属性变化（接收 Lua 消息）
    /// </summary>
    private void OnPropertyChanged(object? sender, MpvPropertyChangeEventArgs e)
    {
        // Lua 脚本可以通过设置特定属性来发送消息
        if (e.PropertyName.StartsWith("user-data/"))
        {
            var messageType = e.PropertyName.Substring("user-data/".Length);
            HandleLuaMessage(messageType);
        }
    }

    /// <summary>
    /// 处理 Lua 消息
    /// </summary>
    private void HandleLuaMessage(string messageType)
    {
        try
        {
            var value = _player.GetPropertyString($"user-data/{messageType}");
            var args = value.Split('|');

            if (_messageHandlers.TryGetValue(messageType, out var handler))
            {
                handler(args);
            }

            MessageReceived?.Invoke(this, new LuaMessageEventArgs(messageType, args));
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"处理 Lua 消息失败: {ex.Message}");
        }
    }

    #region 弹幕相关命令

    /// <summary>
    /// 加载弹幕文件
    /// </summary>
    public void LoadDanmaku(string filePath)
    {
        _scriptManager.SendScriptMessage("uosc_danmaku", "load-danmaku", filePath);
    }

    /// <summary>
    /// 切换弹幕显示
    /// </summary>
    public void ToggleDanmaku()
    {
        _scriptManager.SendScriptMessage("uosc_danmaku", "toggle-danmaku");
    }

    /// <summary>
    /// 设置弹幕不透明度
    /// </summary>
    public void SetDanmakuOpacity(float opacity)
    {
        _scriptManager.SendScriptMessage("uosc_danmaku", "set-opacity", opacity.ToString("F2"));
    }

    /// <summary>
    /// 设置弹幕速度
    /// </summary>
    public void SetDanmakuSpeed(float speed)
    {
        _scriptManager.SendScriptMessage("uosc_danmaku", "set-speed", speed.ToString("F2"));
    }

    /// <summary>
    /// 设置弹幕字体大小
    /// </summary>
    public void SetDanmakuFontSize(int size)
    {
        _scriptManager.SendScriptMessage("uosc_danmaku", "set-font-size", size.ToString());
    }

    /// <summary>
    /// 设置弹幕显示区域（0.0-1.0）
    /// </summary>
    public void SetDanmakuArea(float area)
    {
        _scriptManager.SendScriptMessage("uosc_danmaku", "set-area", area.ToString("F2"));
    }

    /// <summary>
    /// 清空当前弹幕
    /// </summary>
    public void ClearDanmaku()
    {
        _scriptManager.SendScriptMessage("uosc_danmaku", "clear");
    }

    /// <summary>
    /// 发送弹幕（实时）
    /// </summary>
    public void SendDanmaku(string content, string color = "ffffff", int type = 1)
    {
        var json = JsonSerializer.Serialize(new
        {
            content,
            color,
            type,
            time = _player.GetPosition()
        });

        _scriptManager.SendScriptMessage("uosc_danmaku", "send-danmaku", json);
    }

    #endregion

    #region uosc 菜单命令

    /// <summary>
    /// 显示 uosc 菜单
    /// </summary>
    public void ShowMenu()
    {
        _player.Command(new[] { "script-binding", "uosc/menu" });
    }

    /// <summary>
    /// 显示播放列表
    /// </summary>
    public void ShowPlaylist()
    {
        _player.Command(new[] { "script-binding", "uosc/playlist" });
    }

    /// <summary>
    /// 显示章节列表
    /// </summary>
    public void ShowChapters()
    {
        _player.Command(new[] { "script-binding", "uosc/chapters" });
    }

    /// <summary>
    /// 显示音轨选择
    /// </summary>
    public void ShowAudioTracks()
    {
        _player.Command(new[] { "script-binding", "uosc/audio" });
    }

    /// <summary>
    /// 显示字幕选择
    /// </summary>
    public void ShowSubtitles()
    {
        _player.Command(new[] { "script-binding", "uosc/subtitles" });
    }

    #endregion

    #region 媒体信息查询

    /// <summary>
    /// 获取媒体信息（通过 stats.lua）
    /// </summary>
    public void RequestMediaInfo()
    {
        _player.Command(new[] { "script-binding", "stats/display-stats" });
    }

    /// <summary>
    /// 切换统计信息显示
    /// </summary>
    public void ToggleStats()
    {
        _player.Command(new[] { "script-binding", "stats/display-stats-toggle" });
    }

    #endregion

    #region 播放列表管理

    /// <summary>
    /// 添加文件到播放列表
    /// </summary>
    public void PlaylistAdd(string filePath, bool append = true)
    {
        var mode = append ? "append" : "replace";
        _player.Command(new[] { "loadfile", filePath, mode });
    }

    /// <summary>
    /// 播放列表下一个
    /// </summary>
    public void PlaylistNext()
    {
        _player.Command(new[] { "playlist-next" });
    }

    /// <summary>
    /// 播放列表上一个
    /// </summary>
    public void PlaylistPrevious()
    {
        _player.Command(new[] { "playlist-prev" });
    }

    /// <summary>
    /// 清空播放列表
    /// </summary>
    public void PlaylistClear()
    {
        _player.Command(new[] { "playlist-clear" });
    }

    /// <summary>
    /// 移除播放列表项
    /// </summary>
    public void PlaylistRemove(int index)
    {
        _player.Command(new[] { "playlist-remove", index.ToString() });
    }

    /// <summary>
    /// 跳转到播放列表项
    /// </summary>
    public void PlaylistPlayIndex(int index)
    {
        _player.Command(new[] { "playlist-play-index", index.ToString() });
    }

    #endregion

    #region 音轨和字幕控制

    /// <summary>
    /// 切换音轨
    /// </summary>
    public void CycleAudioTrack()
    {
        _player.Command(new[] { "cycle", "audio" });
    }

    /// <summary>
    /// 选择音轨
    /// </summary>
    public void SelectAudioTrack(int trackId)
    {
        _player.SetProperty("aid", trackId);
    }

    /// <summary>
    /// 切换字幕
    /// </summary>
    public void CycleSubtitle()
    {
        _player.Command(new[] { "cycle", "sub" });
    }

    /// <summary>
    /// 选择字幕
    /// </summary>
    public void SelectSubtitle(int trackId)
    {
        _player.SetProperty("sid", trackId);
    }

    /// <summary>
    /// 切换字幕可见性
    /// </summary>
    public void ToggleSubtitleVisibility()
    {
        _player.Command(new[] { "cycle", "sub-visibility" });
    }

    /// <summary>
    /// 添加外部字幕
    /// </summary>
    public void AddSubtitle(string filePath)
    {
        _player.Command(new[] { "sub-add", filePath });
    }

    #endregion

    #region 截图功能

    /// <summary>
    /// 截图（包含字幕）
    /// </summary>
    public void Screenshot()
    {
        _player.Command(new[] { "screenshot" });
    }

    /// <summary>
    /// 截图（仅视频）
    /// </summary>
    public void ScreenshotVideo()
    {
        _player.Command(new[] { "screenshot", "video" });
    }

    /// <summary>
    /// 截图（窗口）
    /// </summary>
    public void ScreenshotWindow()
    {
        _player.Command(new[] { "screenshot", "window" });
    }

    #endregion

    #region 滤镜和着色器

    /// <summary>
    /// 添加视频滤镜
    /// </summary>
    public void AddVideoFilter(string filter)
    {
        _player.Command(new[] { "vf", "add", filter });
    }

    /// <summary>
    /// 移除视频滤镜
    /// </summary>
    public void RemoveVideoFilter(string filter)
    {
        _player.Command(new[] { "vf", "remove", filter });
    }

    /// <summary>
    /// 加载 GLSL 着色器
    /// </summary>
    public void LoadShader(string shaderPath)
    {
        _player.Command(new[] { "change-list", "glsl-shaders", "append", shaderPath });
    }

    /// <summary>
    /// 移除着色器
    /// </summary>
    public void RemoveShader(string shaderPath)
    {
        _player.Command(new[] { "change-list", "glsl-shaders", "remove", shaderPath });
    }

    /// <summary>
    /// 清空所有着色器
    /// </summary>
    public void ClearShaders()
    {
        _player.Command(new[] { "change-list", "glsl-shaders", "clr", "" });
    }

    #endregion

    #region 通用命令

    /// <summary>
    /// 执行自定义脚本命令
    /// </summary>
    public void ExecuteScriptCommand(string scriptName, params string[] args)
    {
        _scriptManager.SendScriptMessage(scriptName, args);
    }

    /// <summary>
    /// 广播消息到所有脚本
    /// </summary>
    public void BroadcastMessage(params string[] args)
    {
        _scriptManager.BroadcastScriptMessage(args);
    }

    #endregion
}

/// <summary>
/// Lua 消息事件参数
/// </summary>
public class LuaMessageEventArgs : EventArgs
{
    public string MessageType { get; }
    public string[] Arguments { get; }

    public LuaMessageEventArgs(string messageType, string[] arguments)
    {
        MessageType = messageType;
        Arguments = arguments;
    }
}
