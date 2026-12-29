package session

import (
	"os"
	"path/filepath"
	"testing"
)

func TestParseDurationMs(t *testing.T) {
	cases := map[string]int64{
		"2936.467128\n": 2936467, // the drama measured in the field
		"12":            12000,
		"12.5\nnoise":   12500,
		"  48.9  \n":    48900,
		"0":             0,
		"":              0,
		"N/A":           0,
		"not a number":  0,
	}
	for in, want := range cases {
		if got := parseDurationMs(in); got != want {
			t.Errorf("parseDurationMs(%q) = %d, want %d", in, got, want)
		}
	}
}

func TestSiblingToolPrefersTheCopyNextToFFmpeg(t *testing.T) {
	dir := t.TempDir()
	ffmpeg := filepath.Join(dir, "ffmpeg.exe")
	ffprobe := filepath.Join(dir, "ffprobe.exe")
	for _, path := range []string{ffmpeg, ffprobe} {
		if err := os.WriteFile(path, []byte("x"), 0o644); err != nil {
			t.Fatal(err)
		}
	}

	if got := siblingTool(ffmpeg, "ffprobe"); got != ffprobe {
		t.Errorf("siblingTool = %q, want %q", got, ffprobe)
	}
	if got := siblingTool("", "ffprobe"); got != "ffprobe" {
		t.Errorf("siblingTool(no ffmpeg) = %q, want the bare name", got)
	}
}
