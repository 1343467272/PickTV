using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace PickTV.Core.Models;

/// <summary>
/// 宽容地把 JSON 字段读成字符串：字符串原样返回；对象/数组/数字/布尔返回其原始 JSON 文本。
/// TVBox/CatVod 的 site.ext 有时是对象（如 {"config":"AppV7Dsx","proxyImg":false}），
/// 强类型 string 会让整个配置反序列化失败；AinanPlayer 用 JObject.ToString() 处理，这里等价实现。
/// </summary>
public sealed class JsonStringOrRawConverter : JsonConverter<string?>
{
    public override string? Read(ref Utf8JsonReader reader, Type typeToConvert, JsonSerializerOptions options)
    {
        switch (reader.TokenType)
        {
            case JsonTokenType.Null:
                return null;
            case JsonTokenType.String:
                return reader.GetString();
            case JsonTokenType.True:
                return "true";
            case JsonTokenType.False:
                return "false";
            case JsonTokenType.Number:
                return reader.TryGetInt64(out var l)
                    ? l.ToString(CultureInfo.InvariantCulture)
                    : reader.GetDouble().ToString(CultureInfo.InvariantCulture);
            default:
                using (var document = JsonDocument.ParseValue(ref reader))
                {
                    return document.RootElement.GetRawText();
                }
        }
    }

    public override void Write(Utf8JsonWriter writer, string? value, JsonSerializerOptions options)
    {
        if (value == null)
        {
            writer.WriteNullValue();
        }
        else
        {
            writer.WriteStringValue(value);
        }
    }
}

/// <summary>
/// 点播配置（VodConfig）
/// </summary>
public class VodConfig
{
    [JsonPropertyName("spider")]
    public string? Spider { get; set; }

    [JsonPropertyName("wallpaper")]
    public string? Wallpaper { get; set; }

    [JsonPropertyName("logo")]
    public string? Logo { get; set; }

    [JsonPropertyName("notice")]
    public string? Notice { get; set; }

    [JsonPropertyName("sites")]
    public List<Site> Sites { get; set; } = new();

    [JsonPropertyName("parses")]
    public List<Parse> Parses { get; set; } = new();

    [JsonPropertyName("lives")]
    public List<LiveConfig> Lives { get; set; } = new();

    [JsonPropertyName("doh")]
    public List<Doh> Doh { get; set; } = new();

    [JsonPropertyName("proxy")]
    public List<Proxy> Proxy { get; set; } = new();

    [JsonPropertyName("rules")]
    public List<Rule> Rules { get; set; } = new();

    [JsonPropertyName("headers")]
    public List<Header> Headers { get; set; } = new();

    [JsonPropertyName("hosts")]
    public List<string> Hosts { get; set; } = new();

    [JsonPropertyName("flags")]
    public List<string> Flags { get; set; } = new();

    [JsonPropertyName("ads")]
    public List<string> Ads { get; set; } = new();

    [JsonPropertyName("danmaku")]
    public string? Danmaku { get; set; }

    /// <summary>assrt.net 字幕搜索 Token（顶层字段，缺省时使用用户在字幕面板填写的 Token）。</summary>
    [JsonPropertyName("assrt")]
    public string? Assrt { get; set; }
}

/// <summary>
/// 站点定义
/// </summary>
public class Site
{
    [JsonPropertyName("key")]
    public string Key { get; set; } = string.Empty;

    /// <summary>
    /// 原始配置里的站点 key（如 "AppV7 | 大师兄"）。WinUI 经蜘蛛宿主归一化后 Key 会变成
    /// "nodejs_xxx"，但安卓端用的仍是原始 key；一起看跨端时以它为准。
    /// </summary>
    [JsonPropertyName("rawKey")]
    public string RawKey { get; set; } = string.Empty;

    [JsonPropertyName("name")]
    public string Name { get; set; } = string.Empty;

    [JsonPropertyName("type")]
    public int Type { get; set; }  // 0=XML, 1=JSON, 3=Spider, 4=JSON+Base64

    [JsonPropertyName("api")]
    public string Api { get; set; } = string.Empty;

    [JsonPropertyName("ext")]
    [JsonConverter(typeof(JsonStringOrRawConverter))]
    public string? Ext { get; set; }

    [JsonPropertyName("jar")]
    public string? Jar { get; set; }

    [JsonPropertyName("click")]
    public string? Click { get; set; }

    [JsonPropertyName("playUrl")]
    public string? PlayUrl { get; set; }

    [JsonPropertyName("hide")]
    public int Hide { get; set; }

    [JsonPropertyName("timeout")]
    public int? Timeout { get; set; }

    [JsonPropertyName("searchable")]
    public int Searchable { get; set; } = 1;

    [JsonPropertyName("changeable")]
    public int Changeable { get; set; } = 1;

    [JsonPropertyName("quickSearch")]
    public int QuickSearch { get; set; }

    [JsonPropertyName("indexs")]
    public int Indexs { get; set; }

    [JsonPropertyName("categories")]
    public List<string>? Categories { get; set; }

    [JsonPropertyName("header")]
    public Dictionary<string, string>? Header { get; set; }

    [JsonPropertyName("style")]
    public Style? Style { get; set; }

    [JsonPropertyName("enable")]
    public bool Enable { get; set; } = true;

    [JsonPropertyName("filterable")]
    public int Filterable { get; set; }

    /// <summary>
    /// Node 点播源清单地址（.js.md5，已移除凭据）。Type 3 且 Api 以 node://local 开头时，
    /// 用它定位并拉起对应的 Node 宿主进程。
    /// </summary>
    [JsonPropertyName("nodeManifest")]
    public string? NodeManifest { get; set; }

    /// <summary>
    /// CatVod/蜘蛛站点的本地引擎地址（如 http://127.0.0.1:9988）。
    /// TVBox 订阅里的 apiBase；有值时 Type 3 站点通过该地址的 /spider/... 调用。
    /// </summary>
    [JsonPropertyName("apiBase")]
    public string? ApiBase { get; set; }
}

/// <summary>
/// 解析规则
/// </summary>
public class Parse
{
    [JsonPropertyName("name")]
    public string Name { get; set; } = string.Empty;

    [JsonPropertyName("type")]
    public int Type { get; set; }  // 0=嗅探, 1=JSON, 2=JSON扩展, 3=JSON聚合, 4=超级解析

    [JsonPropertyName("url")]
    public string? Url { get; set; }

    [JsonPropertyName("ext")]
    public ParseExt? Ext { get; set; }
}

public class ParseExt
{
    [JsonPropertyName("flag")]
    public List<string>? Flag { get; set; }

    [JsonPropertyName("header")]
    public Dictionary<string, string>? Header { get; set; }
}

/// <summary>
/// 直播配置
/// </summary>
public class LiveConfig
{
    [JsonPropertyName("name")]
    public string Name { get; set; } = string.Empty;

    [JsonPropertyName("url")]
    public string? Url { get; set; }

    [JsonPropertyName("api")]
    public string? Api { get; set; }

    [JsonPropertyName("ext")]
    public string? Ext { get; set; }

    [JsonPropertyName("jar")]
    public string? Jar { get; set; }

    [JsonPropertyName("click")]
    public string? Click { get; set; }

    [JsonPropertyName("logo")]
    public string? Logo { get; set; }

    [JsonPropertyName("epg")]
    public string? Epg { get; set; }

    [JsonPropertyName("ua")]
    public string? Ua { get; set; }

    [JsonPropertyName("origin")]
    public string? Origin { get; set; }

    [JsonPropertyName("referer")]
    public string? Referer { get; set; }

    [JsonPropertyName("timeZone")]
    public string? TimeZone { get; set; }

    [JsonPropertyName("timeout")]
    public int? Timeout { get; set; }

    [JsonPropertyName("header")]
    public Dictionary<string, string>? Header { get; set; }

    [JsonPropertyName("catchup")]
    public Catchup? Catchup { get; set; }

    [JsonPropertyName("groups")]
    public List<Group>? Groups { get; set; }

    [JsonPropertyName("boot")]
    public bool Boot { get; set; }

    [JsonPropertyName("pass")]
    public bool Pass { get; set; }
}

/// <summary>
/// 频道分组
/// </summary>
public class Group
{
    [JsonPropertyName("name")]
    public string Name { get; set; } = string.Empty;

    [JsonPropertyName("pass")]
    public string? Pass { get; set; }

    [JsonPropertyName("channel")]
    public List<Channel> Channel { get; set; } = new();
}

/// <summary>
/// 频道
/// </summary>
public class Channel
{
    [JsonPropertyName("name")]
    public string Name { get; set; } = string.Empty;

    [JsonPropertyName("urls")]
    public List<string> Urls { get; set; } = new();

    [JsonPropertyName("number")]
    public string? Number { get; set; }

    [JsonPropertyName("logo")]
    public string? Logo { get; set; }

    [JsonPropertyName("epg")]
    public string? Epg { get; set; }

    [JsonPropertyName("ua")]
    public string? Ua { get; set; }

    [JsonPropertyName("click")]
    public string? Click { get; set; }

    [JsonPropertyName("format")]
    public string? Format { get; set; }

    [JsonPropertyName("origin")]
    public string? Origin { get; set; }

    [JsonPropertyName("referer")]
    public string? Referer { get; set; }

    [JsonPropertyName("tvgId")]
    public string? TvgId { get; set; }

    [JsonPropertyName("tvgName")]
    public string? TvgName { get; set; }

    [JsonPropertyName("header")]
    public Dictionary<string, string>? Header { get; set; }

    [JsonPropertyName("parse")]
    public int Parse { get; set; }

    [JsonPropertyName("catchup")]
    public Catchup? Catchup { get; set; }
}

/// <summary>
/// DNS over HTTPS
/// </summary>
public class Doh
{
    [JsonPropertyName("name")]
    public string Name { get; set; } = string.Empty;

    [JsonPropertyName("url")]
    public string Url { get; set; } = string.Empty;

    [JsonPropertyName("ips")]
    public List<string>? Ips { get; set; }
}

/// <summary>
/// 代理配置
/// </summary>
public class Proxy
{
    [JsonPropertyName("name")]
    public string Name { get; set; } = string.Empty;

    [JsonPropertyName("hosts")]
    public List<string> Hosts { get; set; } = new();

    [JsonPropertyName("urls")]
    public List<string> Urls { get; set; } = new();
}

/// <summary>
/// 网络拦截规则
/// </summary>
public class Rule
{
    [JsonPropertyName("name")]
    public string? Name { get; set; }

    [JsonPropertyName("hosts")]
    public List<string> Hosts { get; set; } = new();

    [JsonPropertyName("regex")]
    public List<string>? Regex { get; set; }

    [JsonPropertyName("script")]
    public List<string>? Script { get; set; }

    [JsonPropertyName("exclude")]
    public List<string>? Exclude { get; set; }
}

/// <summary>
/// 注入回应标头
/// </summary>
public class Header
{
    [JsonPropertyName("host")]
    public string Host { get; set; } = string.Empty;

    [JsonPropertyName("header")]
    public Dictionary<string, string> HeaderDict { get; set; } = new();
}

/// <summary>
/// 追看/时移配置
/// </summary>
public class Catchup
{
    [JsonPropertyName("type")]
    public string? Type { get; set; }  // "append" 或 "default"

    [JsonPropertyName("regex")]
    public string? Regex { get; set; }

    [JsonPropertyName("source")]
    public string? Source { get; set; }

    [JsonPropertyName("replace")]
    public string? Replace { get; set; }
}

/// <summary>
/// 卡片样式
/// </summary>
public class Style
{
    [JsonPropertyName("type")]
    public string? Type { get; set; }  // "rect", "oval", "list"

    [JsonPropertyName("ratio")]
    public double? Ratio { get; set; }
}
