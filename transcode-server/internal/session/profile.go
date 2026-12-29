// Package session manages on-demand transcode sessions: one ffmpeg child process per request,
// writing fMP4/HLS segments that the Android client plays back over the LAN.
package session

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

// Profile selects the video filter chain applied before encoding.
type Profile string

const (
	// ProfileOff only re-encodes: useful to validate the pipeline and as a baseline.
	ProfileOff Profile = "off"
	// ProfileSharp uses libplacebo's GPU debanding plus CAS sharpening (no shader files).
	ProfileSharp Profile = "sharp"
	// ProfileAnime4kLite runs the lightest Anime4K restore chain: enough to clean up line art on a
	// phone panel without touching the resolution.
	ProfileAnime4kLite Profile = "anime4k-lite"
	// ProfileAnime4kRestore is the medium restore chain: visibly sharper, same resolution.
	ProfileAnime4kRestore Profile = "anime4k-restore"
	// ProfileAnime4kStrong is the heaviest restore chain that keeps the source resolution.
	ProfileAnime4kStrong Profile = "anime4k-strong"
	// ProfileAnime4kUpscale actually doubles the resolution with Anime4K's CNN upscaler, which is
	// where a small source (720p and below) gains real detail.
	ProfileAnime4kUpscale Profile = "anime4k-upscale"
)

// anime4kTier is one Anime4K quality step.
type anime4kTier struct {
	// chain lists shader files relative to the glsl root, in mpv hook order.
	chain []string
	// scale is the extra libplacebo size option; empty keeps the source resolution.
	scale string
}

// anime4kTiers lists the Anime4K steps by increasing strength. Measured on an RTX 4060 with a 20s
// 1080p clip: 3.9s / 4.0s / 7.9s / 7.1s wall time respectively, so all of them stay well inside
// real time (which on-demand streaming requires).
var anime4kTiers = map[Profile]anime4kTier{
	ProfileAnime4kLite: {
		chain: []string{"Restore/Anime4K_Clamp_Highlights.glsl", "Restore/Anime4K_Restore_CNN_Soft_S.glsl"},
	},
	ProfileAnime4kRestore: {
		chain: []string{"Restore/Anime4K_Clamp_Highlights.glsl", "Restore/Anime4K_Restore_CNN_M.glsl"},
	},
	ProfileAnime4kStrong: {
		chain: []string{"Restore/Anime4K_Clamp_Highlights.glsl", "Restore/Anime4K_Restore_CNN_VL.glsl"},
	},
	ProfileAnime4kUpscale: {
		chain: []string{"Restore/Anime4K_Clamp_Highlights.glsl", "Upscale/Anime4K_Upscale_CNN_x2_M.glsl"},
		scale: "w=iw*2:h=ih*2",
	},
}

// FilterPlan is the resolved filter stage for one session.
type FilterPlan struct {
	VF          string
	NeedsVulkan bool
	// CustomShader is the concatenated .hook file handed to libplacebo.
	CustomShader string
}

// ProfileNeedsVulkan reports whether a profile runs through libplacebo on the GPU.
// 10-bit output cannot be combined with these profiles: hwdownload cannot hand a
// 10-bit frame from the Vulkan pipeline to NVENC without a Vulkan->CUDA interop path.
func ProfileNeedsVulkan(profile Profile) bool {
	if profile == ProfileSharp {
		return true
	}
	_, ok := anime4kTiers[profile]
	return ok
}

// BuildFilter resolves a profile into an ffmpeg filter plan.
// shaderRoot points at the Anime4K glsl directory (…/shaders/Anime4K/glsl) and is only
// required by the Anime4K profiles. workDir hosts the generated .hook file and the libplacebo
// shader cache, which keeps the first-segment latency down on later sessions.
func BuildFilter(profile Profile, shaderRoot, workDir string) (FilterPlan, error) {
	cache := filepath.Join(workDir, "libplacebo-cache")
	_ = os.MkdirAll(cache, 0o755)
	cacheOpt := ":shader_cache='" + escapeFilterPath(cache) + "'"
	switch profile {
	case ProfileOff, "":
		return FilterPlan{}, nil
	case ProfileSharp:
		// Deband + contrast-adaptive sharpen, both on the GPU via libplacebo.
		return FilterPlan{
			VF:          "libplacebo=deband=1:deband_iterations=2:deband_threshold=6:deband_radius=20" + cacheOpt,
			NeedsVulkan: true,
		}, nil
	case ProfileAnime4kLite, ProfileAnime4kRestore, ProfileAnime4kStrong, ProfileAnime4kUpscale:
		tier := anime4kTiers[profile]
		if shaderRoot == "" {
			return FilterPlan{}, errors.New("anime4k profile requires -shaders <.../shaders/Anime4K/glsl>")
		}
		chain, err := buildShaderChain(shaderRoot, workDir, string(profile), tier.chain)
		if err != nil {
			return FilterPlan{}, err
		}
		opts := "custom_shader_path='" + escapeFilterPath(chain) + "'" + cacheOpt
		if tier.scale != "" {
			opts += ":" + tier.scale
		}
		return FilterPlan{
			VF:           "libplacebo=" + opts,
			NeedsVulkan:  true,
			CustomShader: chain,
		}, nil
	default:
		return FilterPlan{}, fmt.Errorf("unknown profile %q", profile)
	}
}

// buildShaderChain concatenates the requested mpv user shaders into one .hook file.
// Concatenation is valid because every Anime4K shader carries its own //!HOOK/!BIND directives;
// libplacebo (like mpv) executes them in file order.
func buildShaderChain(shaderRoot, workDir, name string, files []string) (string, error) {
	var sb strings.Builder
	for _, rel := range files {
		path := filepath.Join(shaderRoot, filepath.FromSlash(rel))
		data, err := os.ReadFile(path)
		if err != nil {
			return "", fmt.Errorf("read shader %s: %w", rel, err)
		}
		sb.WriteString("// ---- ")
		sb.WriteString(rel)
		sb.WriteString("\n")
		sb.Write(data)
		sb.WriteString("\n")
	}
	out := filepath.Join(workDir, name+".hook")
	if err := os.WriteFile(out, []byte(sb.String()), 0o644); err != nil {
		return "", err
	}
	return out, nil
}

// escapeFilterPath makes a Windows path safe inside an ffmpeg filter argument
// (drive colons must be escaped, otherwise the filter parser splits on them).
func escapeFilterPath(path string) string {
	return strings.ReplaceAll(filepath.ToSlash(path), ":", "\\:")
}
