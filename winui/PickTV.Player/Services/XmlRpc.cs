using System.Collections.Generic;
using System.Text.RegularExpressions;

namespace PickTV.Player.Services;

/// <summary>
/// 最小 XML-RPC 支持（对标安卓端 XmlRpc）：请求信封构造 + 响应的容错读取。
/// 只解析纯量成员（string/int/i4/double/boolean/dateTime.iso8601）与 struct，
/// 因为 OpenSubtitles 老接口是机器生成的，用到的字段都是扁平的。
/// </summary>
internal static class XmlRpc
{
    private static readonly Regex MemberPattern = new(
        "<member>\\s*<name>([^<]+)</name>\\s*<value>\\s*<(string|int|i4|double|boolean|dateTime\\.iso8601)>([^<]*)</\\2>\\s*</value>\\s*</member>",
        RegexOptions.Singleline | RegexOptions.Compiled);

    private static readonly Regex StructPattern = new("<struct>(.*?)</struct>", RegexOptions.Singleline | RegexOptions.Compiled);

    public static string Body(string method, string parameters) =>
        "<?xml version=\"1.0\"?><methodCall><methodName>" + method + "</methodName><params>" + parameters + "</params></methodCall>";

    public static string StringParam(string? value) =>
        "<param><value><string>" + Escape(value) + "</string></value></param>";

    public static string Escape(string? value) =>
        (value ?? string.Empty).Replace("&", "&amp;").Replace("<", "&lt;").Replace(">", "&gt;");

    /// <summary>片段里所有 struct 的纯量成员；同名后者覆盖前者。</summary>
    public static Dictionary<string, string> Members(string? xml)
    {
        var values = new Dictionary<string, string>();
        if (string.IsNullOrEmpty(xml))
        {
            return values;
        }

        foreach (Match match in MemberPattern.Matches(xml))
        {
            values[match.Groups[1].Value] = Decode(match.Groups[3].Value);
        }

        return values;
    }

    /// <summary>
    /// data 成员携带的 struct（OpenSubtitles 搜索结果）。
    /// 从该成员之后开始匹配，避免把根 struct 本身当记录。
    /// </summary>
    public static List<Dictionary<string, string>> DataStructs(string? xml)
    {
        var records = new List<Dictionary<string, string>>();
        if (string.IsNullOrEmpty(xml))
        {
            return records;
        }

        var index = xml.IndexOf("<name>data</name>", System.StringComparison.Ordinal);
        var scope = index < 0 ? xml : xml[index..];
        foreach (Match match in StructPattern.Matches(scope))
        {
            records.Add(Members(match.Groups[1].Value));
        }

        return records;
    }

    /// <summary>单个纯量成员的值，缺失返回空串。</summary>
    public static string Member(string? xml, string name)
    {
        var values = Members(xml);
        return values.TryGetValue(name, out var value) ? value : string.Empty;
    }

    private static string Decode(string? value) =>
        (value ?? string.Empty)
            .Replace("&lt;", "<")
            .Replace("&gt;", ">")
            .Replace("&quot;", "\"")
            .Replace("&apos;", "'")
            .Replace("&amp;", "&");
}
