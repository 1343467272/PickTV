using System;
using System.Collections.Generic;

namespace PickTV.Core.Services;

/// <summary>
/// mpv 进程模式的固定启动参数。抽到 Core（不依赖 WinUI）以便 PickTV.Test 直接断言，
/// 防止“输入参数 / --wid”在后续改动中被误删。
/// </summary>
public static class MpvLaunchArguments
{
    public const string InputCursor = "--input-cursor=yes";
    public const string InputVoKeyboard = "--input-vo-keyboard=yes";
    public const string CursorAutohide = "--cursor-autohide=1500";

    public static List<string> BuildFixedArguments(string ipcPipeName, IntPtr windowHandle)
    {
        var arguments = new List<string>
        {
            "--input-ipc-server=" + ipcPipeName,
            "--idle=yes",
            "--force-window=immediate",
            "--keep-open=yes",
        };

        if (windowHandle != IntPtr.Zero)
        {
            arguments.Add("--wid=" + windowHandle);
        }

        // 让嵌入窗口接收鼠标/键盘，uosc 等原生控件才可交互（对齐 AinanPlayer）。
        arguments.Add(InputCursor);
        arguments.Add(InputVoKeyboard);
        arguments.Add(CursorAutohide);
        return arguments;
    }
}
