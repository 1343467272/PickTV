using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Text.Json;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

/// <summary>
/// 豆瓣电影信息
/// </summary>
public class DoubanMovie
{
    public string Id { get; set; } = string.Empty;
    public string Title { get; set; } = string.Empty;
    public string OriginalTitle { get; set; } = string.Empty;
    public double Rating { get; set; }
    public string[] Genres { get; set; } = Array.Empty<string>();
    public string[] Directors { get; set; } = Array.Empty<string>();
    public string[] Casts { get; set; } = Array.Empty<string>();
    public string Year { get; set; } = string.Empty;
    public string PosterUrl { get; set; } = string.Empty;
    public string Summary { get; set; } = string.Empty;
}

/// <summary>
/// 豆瓣服务 - 获取热门和高分影片
/// </summary>
public class DoubanService
{
    private readonly HttpClient _httpClient;
    private const string DOUBAN_API_BASE = "https://movie.douban.com/j";

    public DoubanService(HttpClient httpClient)
    {
        _httpClient = httpClient;
        _httpClient.DefaultRequestHeaders.Add("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
    }

    /// <summary>
    /// 获取热门电影
    /// </summary>
    public async Task<List<DoubanMovie>> GetHotMoviesAsync(int count = 20)
    {
        try
        {
            // 使用豆瓣正在热映API
            var url = $"{DOUBAN_API_BASE}/search_subjects?type=movie&tag=热门&page_limit={count}&page_start=0";
            var response = await _httpClient.GetStringAsync(url);
            var json = JsonDocument.Parse(response);

            if (!json.RootElement.TryGetProperty("subjects", out var subjects))
                return new List<DoubanMovie>();

            var movies = new List<DoubanMovie>();
            foreach (var item in subjects.EnumerateArray())
            {
                try
                {
                    var movie = new DoubanMovie
                    {
                        Id = GetJsonString(item, "id"),
                        Title = GetJsonString(item, "title"),
                        Rating = GetJsonDouble(item, "rate"),
                        PosterUrl = GetJsonString(item, "cover"),
                        Year = GetJsonString(item, "year")
                    };

                    movies.Add(movie);
                }
                catch
                {
                    // 忽略单个项目的解析错误
                }
            }

            return movies;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取豆瓣热门电影失败: {ex.Message}");
            return new List<DoubanMovie>();
        }
    }

    /// <summary>
    /// 获取高分电影
    /// </summary>
    public async Task<List<DoubanMovie>> GetTopRatedMoviesAsync(int count = 20)
    {
        try
        {
            // 使用豆瓣高分电影API
            var url = $"{DOUBAN_API_BASE}/search_subjects?type=movie&tag=豆瓣高分&sort=recommend&page_limit={count}&page_start=0";
            var response = await _httpClient.GetStringAsync(url);
            var json = JsonDocument.Parse(response);

            if (!json.RootElement.TryGetProperty("subjects", out var subjects))
                return new List<DoubanMovie>();

            var movies = new List<DoubanMovie>();
            foreach (var item in subjects.EnumerateArray())
            {
                try
                {
                    var movie = new DoubanMovie
                    {
                        Id = GetJsonString(item, "id"),
                        Title = GetJsonString(item, "title"),
                        Rating = GetJsonDouble(item, "rate"),
                        PosterUrl = GetJsonString(item, "cover"),
                        Year = GetJsonString(item, "year")
                    };

                    movies.Add(movie);
                }
                catch
                {
                    // 忽略单个项目的解析错误
                }
            }

            return movies.OrderByDescending(m => m.Rating).ToList();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取豆瓣高分电影失败: {ex.Message}");
            return new List<DoubanMovie>();
        }
    }

    /// <summary>
    /// 获取最近更新（即将上映）
    /// </summary>
    public async Task<List<DoubanMovie>> GetComingSoonMoviesAsync(int count = 20)
    {
        try
        {
            var url = $"{DOUBAN_API_BASE}/search_subjects?type=movie&tag=即将上映&page_limit={count}&page_start=0";
            var response = await _httpClient.GetStringAsync(url);
            var json = JsonDocument.Parse(response);

            if (!json.RootElement.TryGetProperty("subjects", out var subjects))
                return new List<DoubanMovie>();

            var movies = new List<DoubanMovie>();
            foreach (var item in subjects.EnumerateArray())
            {
                try
                {
                    var movie = new DoubanMovie
                    {
                        Id = GetJsonString(item, "id"),
                        Title = GetJsonString(item, "title"),
                        Rating = GetJsonDouble(item, "rate"),
                        PosterUrl = GetJsonString(item, "cover"),
                        Year = GetJsonString(item, "year")
                    };

                    movies.Add(movie);
                }
                catch
                {
                    // 忽略单个项目的解析错误
                }
            }

            return movies;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取豆瓣即将上映电影失败: {ex.Message}");
            return new List<DoubanMovie>();
        }
    }

    /// <summary>
    /// 按类型获取电影
    /// </summary>
    public async Task<List<DoubanMovie>> GetMoviesByGenreAsync(string genre, int count = 20)
    {
        try
        {
            var url = $"{DOUBAN_API_BASE}/search_subjects?type=movie&tag={Uri.EscapeDataString(genre)}&page_limit={count}&page_start=0";
            var response = await _httpClient.GetStringAsync(url);
            var json = JsonDocument.Parse(response);

            if (!json.RootElement.TryGetProperty("subjects", out var subjects))
                return new List<DoubanMovie>();

            var movies = new List<DoubanMovie>();
            foreach (var item in subjects.EnumerateArray())
            {
                try
                {
                    var movie = new DoubanMovie
                    {
                        Id = GetJsonString(item, "id"),
                        Title = GetJsonString(item, "title"),
                        Rating = GetJsonDouble(item, "rate"),
                        PosterUrl = GetJsonString(item, "cover"),
                        Year = GetJsonString(item, "year")
                    };

                    movies.Add(movie);
                }
                catch
                {
                    // 忽略单个项目的解析错误
                }
            }

            return movies;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取豆瓣{genre}电影失败: {ex.Message}");
            return new List<DoubanMovie>();
        }
    }

    /// <summary>
    /// 搜索电影
    /// </summary>
    public async Task<List<DoubanMovie>> SearchMoviesAsync(string keyword, int count = 20)
    {
        try
        {
            var url = $"{DOUBAN_API_BASE}/search_subjects?type=movie&q={Uri.EscapeDataString(keyword)}&page_limit={count}&page_start=0";
            var response = await _httpClient.GetStringAsync(url);
            var json = JsonDocument.Parse(response);

            if (!json.RootElement.TryGetProperty("subjects", out var subjects))
                return new List<DoubanMovie>();

            var movies = new List<DoubanMovie>();
            foreach (var item in subjects.EnumerateArray())
            {
                try
                {
                    var movie = new DoubanMovie
                    {
                        Id = GetJsonString(item, "id"),
                        Title = GetJsonString(item, "title"),
                        Rating = GetJsonDouble(item, "rate"),
                        PosterUrl = GetJsonString(item, "cover"),
                        Year = GetJsonString(item, "year")
                    };

                    movies.Add(movie);
                }
                catch
                {
                    // 忽略单个项目的解析错误
                }
            }

            return movies;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"搜索豆瓣电影失败: {ex.Message}");
            return new List<DoubanMovie>();
        }
    }

    private string GetJsonString(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            return property.ValueKind == JsonValueKind.String ? property.GetString() ?? "" : property.ToString();
        }
        return "";
    }

    private double GetJsonDouble(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            if (property.ValueKind == JsonValueKind.Number)
                return property.GetDouble();
            if (property.ValueKind == JsonValueKind.String && double.TryParse(property.GetString(), out var value))
                return value;
        }
        return 0;
    }
}
