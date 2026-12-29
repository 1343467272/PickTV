using PickTV.Network.WatchParty;

namespace PickTV.WinUI.Services;

/// <summary>保存启动时通过 picktv://party 传入的一起看邀请，等待播放页消费。</summary>
public static class WatchPartyActivation
{
    public static PartyInvite? PendingInvite { get; set; }

    /// <summary>从命令行/协议激活参数里提取一起看邀请。</summary>
    public static void Capture(string? argument)
    {
        var invite = PartyInvite.Parse(argument);
        if (invite != null)
        {
            PendingInvite = invite;
        }
    }
}
