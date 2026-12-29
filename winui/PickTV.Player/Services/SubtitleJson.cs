using System.Collections.Generic;
using System.Linq;
using System.Text.Json;

namespace PickTV.Player.Services;

/// <summary>
/// 在线字幕接口共用的 JSON 小工具（无网络依赖，便于自检/单测）。
/// 各来源响应差异较大，这里只提供“安全取值”，不假设固定结构。
/// </summary>
internal static class SubtitleJson
{
    /// <summary>解析 JSON 对象根；格式无效或为空时抛 <see cref="SubtitleSearchException"/>。</summary>
    public static JsonElement ParseObject(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new SubtitleSearchException("字幕接口返回为空");
        }

        try
        {
            using var document = JsonDocument.Parse(json);
            return document.RootElement.Clone();
        }
        catch (JsonException ex)
        {
            throw new SubtitleSearchException("字幕接口返回格式无效", ex);
        }
    }

    public static JsonElement? GetObject(JsonElement element, string property) =>
        element.ValueKind == JsonValueKind.Object && element.TryGetProperty(property, out var value) && value.ValueKind == JsonValueKind.Object
            ? value
            : null;

    public static string GetString(JsonElement element, string property)
    {
        if (element.ValueKind != JsonValueKind.Object || !element.TryGetProperty(property, out var value))
        {
            return string.Empty;
        }

        return value.ValueKind switch
        {
            JsonValueKind.String => value.GetString()?.Trim() ?? string.Empty,
            JsonValueKind.Number => value.ToString(),
            _ => string.Empty
        };
    }

    /// <summary>整数取值；缺失或类型不符返回 -1（用于区分“没有这个字段”和 0）。</summary>
    public static int GetInt(JsonElement element, string property)
    {
        if (element.ValueKind != JsonValueKind.Object || !element.TryGetProperty(property, out var value))
        {
            return -1;
        }

        if (value.ValueKind == JsonValueKind.Number && value.TryGetInt32(out var number))
        {
            return number;
        }

        return value.ValueKind == JsonValueKind.String && int.TryParse(value.GetString(), out var parsed) ? parsed : -1;
    }

    /// <summary>枚举数组元素；缺失或类型不符返回空序列。</summary>
    public static IEnumerable<JsonElement> EnumerateArray(JsonElement element, string property)
    {
        if (element.ValueKind != JsonValueKind.Object ||
            !element.TryGetProperty(property, out var value) ||
            value.ValueKind != JsonValueKind.Array)
        {
            yield break;
        }

        foreach (var item in value.EnumerateArray())
        {
            if (item.ValueKind == JsonValueKind.Object)
            {
                yield return item.Clone();
            }
        }
    }

    /// <summary>
    /// 解析顶层 JSON 数组。空数组返回空序列；对象形式且带 error/message 时抛出该文案；
    /// 其它形状按“没有结果”处理（对齐安卓端：解析失败返回空列表而不是报错）。
    /// </summary>
    public static IReadOnlyList<JsonElement> ParseArrayOrEmpty(string json)
    {
        var results = new List<JsonElement>();
        if (string.IsNullOrWhiteSpace(json))
        {
            return results;
        }

        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            if (root.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in root.EnumerateArray())
                {
                    if (item.ValueKind == JsonValueKind.Object)
                    {
                        results.Add(item.Clone());
                    }
                }

                return results;
            }

            if (root.ValueKind == JsonValueKind.Object)
            {
                var message = FirstNonEmpty(GetString(root, "error"), GetString(root, "message"));
                if (!string.IsNullOrWhiteSpace(message))
                {
                    throw new SubtitleSearchException(message);
                }
            }

            return results;
        }
        catch (JsonException)
        {
            return results;
        }
    }

    /// <summary>接口错误信息：依次尝试 error / message / errmsg，都没有时返回空。</summary>
    public static string ExtractError(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            return string.Empty;
        }

        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            return FirstNonEmpty(GetString(root, "error"), GetString(root, "message"), GetString(root, "errmsg"));
        }
        catch (JsonException)
        {
            return string.Empty;
        }
    }

    public static string FirstNonEmpty(params string[] values)
    {
        foreach (var value in values)
        {
            if (!string.IsNullOrWhiteSpace(value))
            {
                return value.Trim();
            }
        }

        return string.Empty;
    }
}
