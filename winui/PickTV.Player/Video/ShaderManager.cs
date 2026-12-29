using PickTV.Player.Services;
using System.Collections.Generic;
using System.IO;

namespace PickTV.Player.Video;

/// <summary>
/// GLSL 着色器管理器
/// </summary>
public class ShaderManager
{
    private readonly IMpvPlayer _player;
    private readonly string _shadersDir;
    private readonly List<string> _activeShaders = new();

    public ShaderManager(IMpvPlayer player, string configDir)
    {
        _player = player;
        _shadersDir = Path.Combine(configDir, "shaders");
        Directory.CreateDirectory(_shadersDir);
    }

    public void LoadShader(string shaderPath)
    {
        if (!File.Exists(shaderPath)) return;

        _player.Command(new[] { "change-list", "glsl-shaders", "append", shaderPath });
        _activeShaders.Add(shaderPath);
    }

    public void RemoveShader(string shaderPath)
    {
        _player.Command(new[] { "change-list", "glsl-shaders", "remove", shaderPath });
        _activeShaders.Remove(shaderPath);
    }

    public void ClearShaders()
    {
        _player.Command(new[] { "change-list", "glsl-shaders", "clr", "" });
        _activeShaders.Clear();
    }

    public void ApplyAnime4K(string preset = "A")
    {
        var shaderFiles = new[]
        {
            $"Anime4K_Clamp_Highlights.glsl",
            $"Anime4K_Restore_CNN_VL.glsl",
            $"Anime4K_Upscale_CNN_x2_VL.glsl",
            $"Anime4K_AutoDownscalePre_x2.glsl",
            $"Anime4K_AutoDownscalePre_x4.glsl",
            $"Anime4K_Upscale_CNN_x2_M.glsl"
        };

        foreach (var shader in shaderFiles)
        {
            var path = Path.Combine(_shadersDir, shader);
            if (File.Exists(path))
            {
                LoadShader(path);
            }
        }
    }

    public IReadOnlyList<string> GetActiveShaders() => _activeShaders.AsReadOnly();
}
