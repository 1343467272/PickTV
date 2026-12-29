package session

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// probeDurationMs is how long the source really is, asked of ffprobe.
//
// The client needs it to show a correct total length: the playlist the host is writing is an EVENT
// playlist that only contains what has been transcoded so far, so the player's own duration is the
// length of that head until the whole source has been produced.
func (m *Manager) probeDuration(s *Session) {
	probe := m.cfg.FFprobe
	if probe == "" {
		probe = siblingTool(m.cfg.FFmpeg, "ffprobe")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()

	args := []string{"-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1"}
	if s.Headers != "" {
		args = append(args, "-headers", s.Headers)
	}
	// The relay URL, not the source: a source whose playlist names the phone's own proxy cannot be
	// probed directly, and the relay serves the same stream with the playlist ffprobe can follow.
	args = append(args, s.playURL())

	out, err := exec.CommandContext(ctx, probe, args...).Output()
	if err != nil {
		s.appendLog("duration probe failed: " + err.Error())
		return
	}
	if ms := parseDurationMs(string(out)); ms > 0 {
		s.setDurationMs(ms)
	}
}

// parseDurationMs turns ffprobe's "seconds" line into milliseconds; anything unreadable is 0, which
// the client reads as "length unknown" and falls back to the growing duration.
func parseDurationMs(out string) int64 {
	text := strings.TrimSpace(out)
	if i := strings.IndexByte(text, '\n'); i >= 0 {
		text = strings.TrimSpace(text[:i])
	}
	seconds, err := strconv.ParseFloat(text, 64)
	if err != nil || seconds <= 0 {
		return 0
	}
	return int64(seconds*1000 + 0.5)
}

// siblingTool looks for ffprobe next to ffmpeg (…/ffmpeg.exe -> …/ffprobe.exe) and falls back to the
// bare name so a PATH lookup can still find it.
func siblingTool(ffmpeg, name string) string {
	if ffmpeg == "" {
		return name
	}
	ext := filepath.Ext(ffmpeg)
	sibling := filepath.Join(filepath.Dir(ffmpeg), name+ext)
	if _, err := os.Stat(sibling); err == nil {
		return sibling
	}
	if _, err := exec.LookPath(name); err == nil {
		return name
	}
	return sibling
}
