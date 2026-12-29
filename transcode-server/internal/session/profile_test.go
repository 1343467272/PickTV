package session

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// shaderRootWith writes empty stand-ins for the shaders a chain asks for, so the profile table can
// be checked without shipping the 40MB Anime4K bundle inside the test tree.
func shaderRootWith(t *testing.T, rel ...string) string {
	t.Helper()
	root := t.TempDir()
	for _, path := range rel {
		full := filepath.Join(root, filepath.FromSlash(path))
		if err := os.MkdirAll(filepath.Dir(full), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(full, []byte("//!HOOK MAIN\n"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	return root
}

// allChainFiles is every shader any tier may reference.
func allChainFiles() []string {
	seen := map[string]bool{}
	var files []string
	for _, tier := range anime4kTiers {
		for _, file := range tier.chain {
			if !seen[file] {
				seen[file] = true
				files = append(files, file)
			}
		}
	}
	return files
}

func TestEveryAnime4kProfileBuildsItsChain(t *testing.T) {
	root := shaderRootWith(t, allChainFiles()...)
	work := t.TempDir()

	for profile, tier := range anime4kTiers {
		plan, err := BuildFilter(profile, root, work)
		if err != nil {
			t.Fatalf("BuildFilter(%s): %v", profile, err)
		}
		if !plan.NeedsVulkan {
			t.Errorf("%s: NeedsVulkan = false, want true", profile)
		}
		if !strings.Contains(plan.VF, "custom_shader_path=") {
			t.Errorf("%s: VF does not point at a shader chain: %s", profile, plan.VF)
		}
		for _, file := range tier.chain {
			data, err := os.ReadFile(plan.CustomShader)
			if err != nil {
				t.Fatalf("%s: chain file not readable: %v", profile, err)
			}
			if !strings.Contains(string(data), file) {
				t.Errorf("%s: chain misses %s", profile, file)
			}
		}
		// The chain file is named after the profile, so two profiles can never share one cache file.
		if filepath.Base(plan.CustomShader) != string(profile)+".hook" {
			t.Errorf("%s: chain file = %s", profile, plan.CustomShader)
		}
	}
}

func TestOnlyTheUpscaleTierChangesResolution(t *testing.T) {
	root := shaderRootWith(t, allChainFiles()...)
	work := t.TempDir()

	upscale, err := BuildFilter(ProfileAnime4kUpscale, root, work)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(upscale.VF, "w=iw*2:h=ih*2") {
		t.Errorf("upscale VF has no 2x size: %s", upscale.VF)
	}

	for _, profile := range []Profile{ProfileAnime4kLite, ProfileAnime4kRestore, ProfileAnime4kStrong} {
		plan, err := BuildFilter(profile, root, work)
		if err != nil {
			t.Fatal(err)
		}
		if strings.Contains(plan.VF, "w=iw") || strings.Contains(plan.VF, "h=ih") {
			t.Errorf("%s should not rescale: %s", profile, plan.VF)
		}
	}
}

func TestAnime4kProfilesNeedTheShaderRoot(t *testing.T) {
	for profile := range anime4kTiers {
		if _, err := BuildFilter(profile, "", t.TempDir()); err == nil {
			t.Errorf("%s: expected an error without -shaders", profile)
		}
	}
}

func TestOffAndSharpNeedNoShaders(t *testing.T) {
	work := t.TempDir()

	off, err := BuildFilter(ProfileOff, "", work)
	if err != nil || off.VF != "" || off.NeedsVulkan {
		t.Fatalf("off = %+v, %v", off, err)
	}
	sharp, err := BuildFilter(ProfileSharp, "", work)
	if err != nil || !sharp.NeedsVulkan || !strings.Contains(sharp.VF, "deband") {
		t.Fatalf("sharp = %+v, %v", sharp, err)
	}
}

func TestUnknownProfileIsRejected(t *testing.T) {
	if _, err := BuildFilter(Profile("anime4k-turbo"), "", t.TempDir()); err == nil {
		t.Fatal("expected an error for an unknown profile")
	}
}

// TenBitLimit: the API refuses 10-bit together with every GPU shader profile, because hwdownload
// cannot pass a 10-bit frame to the encoder; off is the only profile allowed there.
func TestVulkanProfilesCoverEveryShaderTier(t *testing.T) {
	if ProfileNeedsVulkan(ProfileOff) {
		t.Error("off must stay a plain re-encode")
	}
	for profile := range anime4kTiers {
		if !ProfileNeedsVulkan(profile) {
			t.Errorf("%s must report NeedsVulkan", profile)
		}
	}
	if !ProfileNeedsVulkan(ProfileSharp) {
		t.Error("sharp runs through libplacebo and must report NeedsVulkan")
	}
}
