using System;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>在线字幕请求的公共发送逻辑：统一错误信息提取（HTTP 状态 + 接口 message）。</summary>
internal static class SubtitleHttp
{
    public static async Task<string> SendAsync(
        HttpClient http,
        HttpRequestMessage request,
        string sourceLabel,
        CancellationToken ct)
    {
        try
        {
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseContentRead, ct).ConfigureAwait(false);
            var text = response.Content == null
                ? string.Empty
                : await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);

            if (!response.IsSuccessStatusCode)
            {
                // 429（额度用尽）等错误必须把接口 message 原样展示给用户。
                var message = SubtitleJson.ExtractError(text);
                throw new SubtitleSearchException(string.IsNullOrWhiteSpace(message)
                    ? sourceLabel + " 请求失败（HTTP " + (int)response.StatusCode + "）"
                    : sourceLabel + "：" + message + "（HTTP " + (int)response.StatusCode + "）");
            }

            if (string.IsNullOrWhiteSpace(text))
            {
                throw new SubtitleSearchException("字幕接口返回为空");
            }

            return text;
        }
        catch (SubtitleSearchException)
        {
            throw;
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException)
        {
            throw new SubtitleSearchException("字幕接口网络连接失败", ex);
        }
    }
}
