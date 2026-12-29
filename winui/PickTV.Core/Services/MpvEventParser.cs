using System;
using System.Text.Json;

namespace PickTV.Core.Services;

/// <summary>
/// 从 mpv JSON IPC 读取的一行消息（事件或命令回包）。
/// </summary>
public sealed class MpvIpcMessage
{
    public string? Event { get; init; }
    public string? Name { get; init; }
    public string? Reason { get; init; }
    public string? Error { get; init; }
    public bool HasData { get; init; }
    public bool IsNullData { get; init; }
    public double? Number { get; init; }
    public bool? Flag { get; init; }
    public string? StringValue { get; init; }

    /// <summary>mpv 命令回包里的错误（"success" 不算错误）。</summary>
    public bool HasError =>
        !string.IsNullOrEmpty(Error) &&
        !string.Equals(Error, "success", StringComparison.OrdinalIgnoreCase);
}

/// <summary>
/// mpv JSON IPC 轻量解析器。替代原先基于 string.Contains + 正则的脆弱解析，并便于单元自检。
/// 放在 PickTV.Core（不依赖 WinUI）以便 PickTV.Test 直接验证。
/// </summary>
public static class MpvEventParser
{
    public static bool TryParse(string line, out MpvIpcMessage message)
    {
        message = null!;
        if (string.IsNullOrWhiteSpace(line))
        {
            return false;
        }

        try
        {
            using var document = JsonDocument.Parse(line);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                return false;
            }

            root.TryGetProperty("data", out var dataElement);
            var hasData = dataElement.ValueKind != JsonValueKind.Undefined;
            var isNullData = hasData && dataElement.ValueKind == JsonValueKind.Null;

            double? number = null;
            bool? flag = null;
            string? text = null;

            if (hasData && !isNullData)
            {
                switch (dataElement.ValueKind)
                {
                    case JsonValueKind.Number:
                        if (dataElement.TryGetDouble(out var parsed))
                        {
                            number = parsed;
                        }
                        break;
                    case JsonValueKind.True:
                        flag = true;
                        break;
                    case JsonValueKind.False:
                        flag = false;
                        break;
                    case JsonValueKind.String:
                        text = dataElement.GetString();
                        break;
                }
            }

            message = new MpvIpcMessage
            {
                Event = GetString(root, "event"),
                Name = GetString(root, "name"),
                Reason = GetString(root, "reason"),
                Error = GetString(root, "error"),
                HasData = hasData,
                IsNullData = isNullData,
                Number = number,
                Flag = flag,
                StringValue = text,
            };
            return true;
        }
        catch (JsonException)
        {
            return false;
        }
        catch (ArgumentException)
        {
            return false;
        }
    }

    private static string? GetString(JsonElement element, string propertyName)
    {
        if (!element.TryGetProperty(propertyName, out var value) || value.ValueKind != JsonValueKind.String)
        {
            return null;
        }

        return value.GetString();
    }
}
