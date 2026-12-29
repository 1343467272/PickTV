namespace PickTV.Core.Models;

public class DanmakuEntry
{
    public string Content { get; set; } = string.Empty;
    public double Time { get; set; } // 时间（秒）
    public DanmakuType Type { get; set; }
    public uint Color { get; set; }
    public int FontSize { get; set; }
    public string? SenderId { get; set; }

    // Migration compatibility properties - settable
    public long Timestamp { get; set; }
    public int Pool { get; set; }
    public string? UserId
    {
        get => SenderId;
        set => SenderId = value;
    }
    public long RowId { get; set; }
}

public enum DanmakuType
{
    Scroll = 1,     // 滚动弹幕
    Top = 5,        // 顶部弹幕
    Bottom = 4      // 底部弹幕
}

public class DanmakuPreferences
{
    public bool Enabled { get; set; } = true;
    public float Opacity { get; set; } = 1.0f;
    public float FontScale { get; set; } = 1.0f;
    public float Speed { get; set; } = 1.0f;
    public float Area { get; set; } = 1.0f; // 弹幕显示区域 (0.0-1.0, 屏幕高度百分比)
    public int MaxOnScreen { get; set; } = 100;
    public bool ShowScrolling { get; set; } = true;
    public bool ShowTop { get; set; } = true;
    public bool ShowBottom { get; set; } = true;
}
