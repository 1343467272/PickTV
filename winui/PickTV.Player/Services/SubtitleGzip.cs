using System;
using System.IO;
using System.IO.Compression;

namespace PickTV.Player.Services;

/// <summary>
/// gzip 字幕解包（OpenSubtitles 旧接口的下载内容）。
/// 单独放一个类便于自检直接验证解包结果。
/// </summary>
public static class SubtitleGzip
{
    /// <summary>把 gzip 文件解压到目标路径；失败抛 <see cref="SubtitleSearchException"/>。</summary>
    public static void Unpack(string sourcePath, string targetPath)
    {
        try
        {
            using var input = new GZipStream(File.OpenRead(sourcePath), CompressionMode.Decompress);
            using var output = File.Create(targetPath);
            input.CopyTo(output);
        }
        catch (Exception ex) when (ex is InvalidDataException or IOException or UnauthorizedAccessException)
        {
            throw new SubtitleSearchException("无法解压字幕文件", ex);
        }
    }
}
