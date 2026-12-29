using LibVLCSharp.Shared;
using System;
using System.IO;
using Windows.Storage;

namespace PickTV.Player.Services;

public interface ILibVLCService
{
    LibVLC LibVLC { get; }
    void Initialize();
}

public class LibVLCService : ILibVLCService
{
    private LibVLC? _libVLC;

    public LibVLC LibVLC => _libVLC ?? throw new InvalidOperationException("LibVLC not initialized");

    public void Initialize()
    {
        if (_libVLC != null)
            return;

        LibVLCSharp.Shared.Core.Initialize();

        var options = new[]
        {
            "--no-osd",
            "--no-stats",
            "--avcodec-hw=any",
            "--file-caching=2000",
            "--network-caching=2000"
        };

        _libVLC = new LibVLC(options);
    }
}
