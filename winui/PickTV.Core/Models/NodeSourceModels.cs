namespace PickTV.Core.Models;

/// <summary>
/// Node 点播源宿主的生命周期状态。
/// </summary>
public enum NodeSourceState
{
    Idle = 0,
    Downloading = 1,
    Verifying = 2,
    Starting = 3,
    Running = 4,
    Failed = 5
}

/// <summary>
/// Node 点播源宿主状态快照（用于配置源页/诊断页展示）。
/// </summary>
public sealed class NodeSourceStatus
{
    public NodeSourceState State { get; init; } = NodeSourceState.Idle;

    /// <summary>当前阶段描述，例如 下载 / 校验 / 启动 / 运行。</summary>
    public string Stage { get; init; } = string.Empty;

    /// <summary>最近一次错误（成功时为空）。</summary>
    public string Error { get; init; } = string.Empty;

    /// <summary>宿主监听的本地端口（未运行为 0）。</summary>
    public int Port { get; init; }

    /// <summary>当前宿主对应的清单地址（未运行为空）。</summary>
    public string Manifest { get; init; } = string.Empty;

    /// <summary>/health 探测是否通过。</summary>
    public bool Healthy { get; init; }

    public bool Running => State == NodeSourceState.Running;

    public override string ToString() =>
        Error.Length > 0
            ? $"{Stage}({State}): {Error}"
            : $"{Stage}({State}) port={Port}";
}
