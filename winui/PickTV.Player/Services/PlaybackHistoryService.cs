using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.Player.Services;
using System;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

public class PlaybackHistoryService
{
    private readonly IDatabaseService _db;
    private readonly MpvPlayer _player;
    private string? _currentFilePath;
    private DateTime _sessionStart;

    public PlaybackHistoryService(IDatabaseService db, MpvPlayer player)
    {
        _db = db;
        _player = player;

        _player.FileLoaded += OnFileLoaded;
        _player.EndReached += OnEndReached;
    }

    private void OnFileLoaded(object? sender, EventArgs e)
    {
        _sessionStart = DateTime.Now;
    }

    private async void OnEndReached(object? sender, EventArgs e)
    {
        if (_currentFilePath != null)
        {
            await SaveProgressAsync(_currentFilePath, _player.GetDuration());
        }
    }

    public async Task SaveProgressAsync(string filePath, double position)
    {
        _currentFilePath = filePath;
        await Task.CompletedTask;
    }

    public async Task<double> GetSavedPositionAsync(string filePath)
    {
        await Task.CompletedTask;
        return 0;
    }

    public async Task ClearHistoryAsync()
    {
        await Task.CompletedTask;
    }
}
