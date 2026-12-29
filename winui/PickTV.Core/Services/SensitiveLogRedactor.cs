using System.Text.RegularExpressions;

namespace PickTV.Core.Services;

/// <summary>
/// 日志脱敏：网盘代理 URL（夸克等）会把 Cookie/请求头打包进 <c>pst</c> 之类的查询参数，
/// 而 mpv 的 simplehistory 与 node 的访问日志都会把完整 URL 打进 player.log / node.log。
/// 这些凭据不能落盘到日志文件里。
/// </summary>
public static class SensitiveLogRedactor
{
    public const string Placeholder = "<redacted>";

    private static readonly Regex[] Patterns =
    {
        // 网盘代理：?pst=<base64(内含 Cookie / headers)>
        new(@"(?<p>[?&]pst=)[^&\s""']+", RegexOptions.IgnoreCase | RegexOptions.Compiled),

        // 常见令牌类查询参数
        new(@"(?<p>[?&](?:token|access_token|refresh_token|auth_key|authkey|access_key|sign|signature|api_key|apikey)=)[^&\s""']+",
            RegexOptions.IgnoreCase | RegexOptions.Compiled),

        // 明文或 JSON 里的 Cookie / Authorization 头
        new(@"(?<p>""?(?:cookie|set-cookie|authorization|x-signature)""?\s*:\s*""?)[^\r\n""']+",
            RegexOptions.IgnoreCase | RegexOptions.Compiled),

        // 夸克登录态 cookie 名（即便脱离 URL 单独出现也脱敏）
        new(@"(?<p>__pus=|__puus=|__uid=)[^;&\s""']+",
            RegexOptions.IgnoreCase | RegexOptions.Compiled),
    };

    /// <summary>把一行日志里的敏感值替换成 &lt;redacted&gt;。</summary>
    public static string Redact(string? line)
    {
        if (string.IsNullOrEmpty(line))
        {
            return line ?? string.Empty;
        }

        var text = line;
        foreach (var pattern in Patterns)
        {
            text = pattern.Replace(text, "${p}" + Placeholder);
        }

        return text;
    }
}
