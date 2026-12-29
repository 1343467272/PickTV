using PickTV.Player.Services;

namespace PickTV.Player.Audio;

/// <summary>
/// 音频处理管理器
/// </summary>
public class AudioManager
{
    private readonly IMpvPlayer _player;

    public AudioManager(IMpvPlayer player)
    {
        _player = player;
    }

    public void EnablePassthrough()
    {
        _player.SetOptionString("audio-spdif", "ac3,eac3,dts,dts-hd,truehd");
        _player.SetOptionString("audio-channels", "auto-safe");
    }

    public void SetAudioDevice(string device)
    {
        _player.SetOptionString("audio-device", device);
    }

    public void SetVolume(int volume)
    {
        _player.SetOptionString("volume", volume.ToString());
    }

    public void SetAudioDelay(double delay)
    {
        _player.SetOptionString("audio-delay", delay.ToString());
    }

    public void EnableNormalization()
    {
        _player.SetOptionString("audio-normalize-downmix", "yes");
    }

    public void CycleAudioTrack()
    {
        _player.Command(new[] { "cycle", "audio" });
    }
}
