using System;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Network.WatchParty;

public sealed class WatchPartyException : Exception
{
    public WatchPartyException(string code, string message, int? statusCode = null) : base(message)
    {
        Code = code;
        StatusCode = statusCode;
    }

    public string Code { get; }

    public int? StatusCode { get; }
}

/// <summary>watchparty-server REST 客户端（对齐桌面端 desktop/lib/watchparty/api.dart）。</summary>
public sealed class WatchPartyApiClient
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    private readonly HttpClient _http;

    public WatchPartyApiClient(HttpClient? http = null)
    {
        _http = http ?? new HttpClient { Timeout = TimeSpan.FromSeconds(20) };
    }

    public string Server { get; private set; } = string.Empty;

    /// <summary>校验并规范化服务器地址；非法时抛 FormatException。</summary>
    public void SetServer(string value)
    {
        Server = NormalizeServer(value);
    }

    public static string NormalizeServer(string input)
    {
        var value = (input ?? string.Empty).Trim();
        while (value.EndsWith('/'))
        {
            value = value[..^1];
        }

        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host) ||
            (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
        {
            throw new FormatException("服务器地址必须是 HTTP 或 HTTPS 地址");
        }

        if (uri.Scheme == Uri.UriSchemeHttp && !IsPrivateHost(uri.Host))
        {
            throw new FormatException("公网服务器必须使用 HTTPS");
        }

        return value;
    }

    private static bool IsPrivateHost(string host)
    {
        if (host == "localhost" || host == "::1")
        {
            return true;
        }

        var parts = host.Split('.');
        if (parts.Length != 4 || parts.Any(part => !int.TryParse(part, out _)))
        {
            return false;
        }

        var a = int.Parse(parts[0]);
        var b = int.Parse(parts[1]);
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31) || (a == 169 && b == 254);
    }

    public async Task<long> ServerTimeAsync(CancellationToken ct = default)
    {
        var root = await RequestAsync(HttpMethod.Get, "/v1/time", null, null, ct).ConfigureAwait(false);
        return root.TryGetProperty("serverTime", out var value) && value.TryGetInt64(out var time) ? time : 0;
    }

    public async Task<SessionResponse> CreateRoomAsync(
        string nickname, string deviceId, string createKey, MediaDescriptor media, PlaybackState playback,
        string roomCode = "", SourceBundle? sourceBundle = null, CancellationToken ct = default)
    {
        var body = new Dictionary<string, object?>
        {
            ["nickname"] = nickname,
            ["deviceID"] = deviceId,
            ["createKey"] = createKey,
            ["media"] = media,
            ["playback"] = playback,
        };
        if (!string.IsNullOrWhiteSpace(roomCode))
        {
            body["roomCode"] = WatchPartyProtocol.NormalizeRoomCode(roomCode);
        }

        if (sourceBundle is { IsEmpty: false })
        {
            body["sourceBundle"] = sourceBundle;
        }

        var root = await RequestAsync(HttpMethod.Post, "/v1/rooms", body, null, ct).ConfigureAwait(false);
        return SessionResponse.FromJson(root);
    }

    public async Task<SessionResponse> JoinRoomAsync(string roomCode, string nickname, string deviceId, CancellationToken ct = default)
    {
        var code = WatchPartyProtocol.NormalizeRoomCode(roomCode);
        if (!WatchPartyProtocol.IsValidRoomCode(code))
        {
            throw new FormatException("房间码格式不正确");
        }

        var root = await RequestAsync(
            HttpMethod.Post, $"/v1/rooms/{code}/join",
            new Dictionary<string, object?> { ["nickname"] = nickname, ["deviceID"] = deviceId }, null, ct).ConfigureAwait(false);
        return SessionResponse.FromJson(root);
    }

    public async Task<RoomSnapshot> SnapshotAsync(string code, string token, CancellationToken ct = default)
    {
        var root = await RequestAsync(HttpMethod.Get, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}", null, token, ct).ConfigureAwait(false);
        return RoomSnapshot.FromJson(root);
    }

    public async Task<Envelope> PlaybackAsync(string code, string token, string type, PlaybackState state, bool snapshot, CancellationToken ct = default)
    {
        var path = $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/{(snapshot ? "snapshot" : "playback")}";
        var root = await RequestAsync(HttpMethod.Post, path, new Dictionary<string, object?> { ["type"] = type, ["state"] = state }, token, ct).ConfigureAwait(false);
        return Envelope.FromJson(root);
    }

    public async Task<ChatMessage> ChatAsync(string code, string token, string text, CancellationToken ct = default)
    {
        var root = await RequestAsync(
            HttpMethod.Post, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/chat",
            new Dictionary<string, object?> { ["text"] = text }, token, ct).ConfigureAwait(false);
        return ChatMessage.FromJson(root);
    }

    public Task HeartbeatAsync(string code, string token, CancellationToken ct = default) =>
        RequestNoContentAsync(HttpMethod.Post, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/heartbeat", new { }, token, ct);

    public Task LeaveAsync(string code, string token, CancellationToken ct = default) =>
        RequestNoContentAsync(HttpMethod.Post, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/leave", new { }, token, ct);

    public Task GrantControlAsync(string code, string token, string participantId, bool grant, CancellationToken ct = default) =>
        RequestNoContentAsync(
            grant ? HttpMethod.Put : HttpMethod.Delete,
            $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/controllers/{Uri.EscapeDataString(participantId)}",
            grant ? new { } : null, token, ct);

    public Task RequestControlAsync(string code, string token, CancellationToken ct = default) =>
        RequestNoContentAsync(HttpMethod.Post, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/controller/request", new { }, token, ct);

    public Task ActivateControllerAsync(string code, string token, string participantId, CancellationToken ct = default) =>
        RequestNoContentAsync(
            HttpMethod.Post, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/controller",
            new Dictionary<string, object?> { ["participantId"] = participantId }, token, ct);

    public Task ModerateAsync(string code, string token, string action, string? participantId, CancellationToken ct = default) =>
        RequestNoContentAsync(
            HttpMethod.Post, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}/moderation",
            new Dictionary<string, object?> { ["action"] = action, ["participantId"] = participantId }, token, ct);

    public Task CloseRoomAsync(string code, string token, CancellationToken ct = default) =>
        RequestNoContentAsync(HttpMethod.Delete, $"/v1/rooms/{WatchPartyProtocol.NormalizeRoomCode(code)}", null, token, ct);

    private async Task RequestNoContentAsync(HttpMethod method, string path, object? body, string? token, CancellationToken ct)
    {
        await RequestAsync(method, path, body, token, ct).ConfigureAwait(false);
    }

    private async Task<JsonElement> RequestAsync(HttpMethod method, string path, object? body, string? token, CancellationToken ct)
    {
        if (Server.Length == 0)
        {
            throw new WatchPartyException("server_missing", "尚未配置一起看服务器地址");
        }

        using var request = new HttpRequestMessage(method, Server + path);
        if (body != null)
        {
            var json = JsonSerializer.Serialize(body, JsonOptions);
            request.Content = new StringContent(json, Encoding.UTF8, "application/json");
        }

        if (!string.IsNullOrEmpty(token))
        {
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        }

        HttpResponseMessage response;
        try
        {
            response = await _http.SendAsync(request, ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException)
        {
            throw new WatchPartyException("network_error", "连接一起看服务器失败：" + ex.Message);
        }

        using (response)
        {
            var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            JsonElement root = default;
            if (!string.IsNullOrWhiteSpace(text))
            {
                try
                {
                    root = JsonDocument.Parse(text).RootElement.Clone();
                }
                catch (JsonException)
                {
                    // 非 JSON 响应（如反代错误页）走下面的通用错误处理。
                }
            }

            if (!response.IsSuccessStatusCode)
            {
                var (code, message) = ExtractError(root);
                if (string.IsNullOrEmpty(message))
                {
                    message = $"HTTP {(int)response.StatusCode}";
                }

                throw new WatchPartyException(code, message, (int)response.StatusCode);
            }

            return root;
        }
    }

    private static (string Code, string Message) ExtractError(JsonElement root)
    {
        if (root.ValueKind != JsonValueKind.Object)
        {
            return ("http_error", string.Empty);
        }

        var error = root.TryGetProperty("error", out var errorElement) ? errorElement : root;
        var code = JsonRead.String(error, "code");
        var message = JsonRead.String(error, "message");
        return (string.IsNullOrEmpty(code) ? "http_error" : code, message);
    }
}
