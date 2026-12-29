using PickTV.Player.Services;

namespace PickTV.Player.Video;

/// <summary>
/// HDR 和色彩管理器
/// </summary>
public class ColorManager
{
    private readonly IMpvPlayer _player;

    public ColorManager(IMpvPlayer player)
    {
        _player = player;
    }

    public void EnableHDR()
    {
        _player.SetOptionString("target-colorspace-hint", "yes");
        _player.SetOptionString("target-prim", "bt.2020");
        _player.SetOptionString("target-trc", "pq");
        _player.SetOptionString("hdr-compute-peak", "yes");
        _player.SetOptionString("tone-mapping", "bt.2390");
        _player.SetOptionString("tone-mapping-mode", "hybrid");
    }

    public void SetToneMapping(string algorithm)
    {
        _player.SetOptionString("tone-mapping", algorithm);
    }

    public void SetColorSpace(string colorspace)
    {
        _player.SetOptionString("target-prim", colorspace);
    }

    public void SetTransferCharacteristic(string trc)
    {
        _player.SetOptionString("target-trc", trc);
    }

    public void EnableDolbyVision()
    {
        _player.SetOptionString("vf", "add=format=fmt=p010");
    }
}
