using System.Collections.Generic;

namespace PickTV.Core.Models;

public class VideoQuality
{
    public string Name { get; set; } = string.Empty;
    public string Url { get; set; } = string.Empty;
    public int Resolution { get; set; }
    public string Format { get; set; } = string.Empty;
    public long? Bitrate { get; set; }
    public bool IsDefault { get; set; }
}

public class VideoQualityInfo
{
    public List<VideoQuality> Qualities { get; set; } = new();
    public VideoQuality? SelectedQuality { get; set; }
    public bool SupportsQualitySelection { get; set; }
}
