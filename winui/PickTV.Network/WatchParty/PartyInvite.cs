using System;
using System.Linq;

namespace PickTV.Network.WatchParty;

/// <summary>picktv://party?server=&room= 邀请链接。</summary>
public sealed record PartyInvite(string Server, string RoomCode)
{
    public static PartyInvite? Parse(string? value)
    {
        if (string.IsNullOrWhiteSpace(value) || !Uri.TryCreate(value.Trim(), UriKind.Absolute, out var uri))
        {
            return null;
        }

        if (!string.Equals(uri.Scheme, "picktv", StringComparison.OrdinalIgnoreCase) ||
            !string.Equals(uri.Host, "party", StringComparison.OrdinalIgnoreCase))
        {
            return null;
        }

        var server = ParseQuery(uri.Query, "server").Trim();
        var room = WatchPartyProtocol.NormalizeRoomCode(ParseQuery(uri.Query, "room"));
        if (!IsAllowedServer(server) || !WatchPartyProtocol.IsValidRoomCode(room))
        {
            return null;
        }

        return new PartyInvite(server.TrimEnd('/'), room);
    }

    private static string ParseQuery(string query, string key)
    {
        foreach (var pair in query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var separator = pair.IndexOf('=');
            var name = separator < 0 ? pair : pair[..separator];
            if (!string.Equals(Uri.UnescapeDataString(name), key, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            var value = separator < 0 ? string.Empty : pair[(separator + 1)..];
            return Uri.UnescapeDataString(value.Replace('+', ' '));
        }

        return string.Empty;
    }

    private static bool IsAllowedServer(string value)
    {
        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host))
        {
            return false;
        }

        if (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps)
        {
            return false;
        }

        if (uri.UserInfo.Length > 0 || uri.Fragment.Length > 0)
        {
            return false;
        }

        if (uri.Scheme == Uri.UriSchemeHttps)
        {
            return true;
        }

        var host = uri.Host.ToLowerInvariant();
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
        return a == 10 || a == 127 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
    }
}
