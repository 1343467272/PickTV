namespace PickTV.Player.Services;

public interface IMediaService
{
    event EventHandler<TimeSpan>? PositionChanged;
    event EventHandler<bool>? PlayingChanged;
    event EventHandler? EndReached;

    Task LoadMediaAsync(string url);
    void Play();
    void Pause();
    void Stop();
    void Seek(TimeSpan position);
    TimeSpan GetPosition();
    TimeSpan GetDuration();
    bool IsPlaying { get; }
}

public class MediaService : IMediaService
{
    public event EventHandler<TimeSpan>? PositionChanged;
    public event EventHandler<bool>? PlayingChanged;
    public event EventHandler? EndReached;

    public bool IsPlaying { get; private set; }

    public Task LoadMediaAsync(string url)
    {
        // TODO: 实现LibVLC集成
        return Task.CompletedTask;
    }

    public void Play()
    {
        IsPlaying = true;
        PlayingChanged?.Invoke(this, true);
    }

    public void Pause()
    {
        IsPlaying = false;
        PlayingChanged?.Invoke(this, false);
    }

    public void Stop()
    {
        IsPlaying = false;
        PlayingChanged?.Invoke(this, false);
    }

    public void Seek(TimeSpan position)
    {
        PositionChanged?.Invoke(this, position);
    }

    public TimeSpan GetPosition()
    {
        return TimeSpan.Zero;
    }

    public TimeSpan GetDuration()
    {
        return TimeSpan.Zero;
    }
}
