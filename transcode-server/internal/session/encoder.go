package session

import (
	"fmt"
	"os/exec"
	"strings"
)

// Encoder is a video encoder together with the ffmpeg arguments it needs.
type Encoder struct {
	Name string
	Args []string
}

// CandidateEncoders is the preference order used by detection: GPU first, CPU last.
var CandidateEncoders = []string{"hevc_nvenc", "hevc_qsv", "libx265"}

// DetectEncoders probes every candidate with a tiny test encode and returns the first that
// works plus a per-candidate report (so the caller can explain why a GPU encoder was skipped,
// e.g. "Driver does not support the required nvenc API version").
func DetectEncoders(ffmpegPath string, tenBit bool) (Encoder, map[string]string) {
	report := make(map[string]string, len(CandidateEncoders))
	for _, name := range CandidateEncoders {
		args := DefaultEncoderArgs(name, tenBit)
		cmdArgs := []string{"-hide_banner", "-loglevel", "error", "-y",
			"-f", "lavfi", "-i", "testsrc2=size=320x240:rate=30", "-t", "1"}
		cmdArgs = append(cmdArgs, args...)
		cmdArgs = append(cmdArgs, "-f", "null", "-")
		out, err := exec.Command(ffmpegPath, cmdArgs...).CombinedOutput()
		if err == nil {
			report[name] = "ok"
			return Encoder{Name: name, Args: args}, report
		}
		report[name] = summarize(out, err)
	}
	// Nothing probed cleanly: still hand back libx265 so the caller can fail loudly later.
	args := DefaultEncoderArgs("libx265", tenBit)
	return Encoder{Name: "libx265", Args: args}, report
}

// EncoderArgs renders the encoder-specific ffmpeg arguments.
func EncoderArgs(codec, preset, crf string, tenBit bool) []string {
	args := []string{"-c:v", codec}
	switch {
	case strings.Contains(codec, "nvenc"):
		args = append(args, "-preset", preset, "-tune", "hq", "-rc", "vbr", "-cq", crf,
			"-b:v", "12M", "-maxrate", "20M", "-bufsize", "24M")
	case strings.Contains(codec, "qsv"):
		args = append(args, "-preset", preset, "-global_quality", crf)
	case strings.Contains(codec, "libx265"):
		args = append(args, "-preset", preset, "-crf", crf, "-x265-params", "log-level=error")
	default:
		args = append(args, "-preset", preset, "-crf", crf)
	}
	if tenBit {
		return append(args, "-pix_fmt", "p010le", "-profile:v", "main10", "-tag:v", "hvc1")
	}
	return append(args, "-pix_fmt", "yuv420p", "-profile:v", "main", "-tag:v", "hvc1")
}

// DefaultEncoderArgs picks the preset that suits each encoder family.
func DefaultEncoderArgs(codec string, tenBit bool) []string {
	switch {
	case strings.Contains(codec, "nvenc"):
		return EncoderArgs(codec, "p4", "23", tenBit)
	case strings.Contains(codec, "qsv"):
		return EncoderArgs(codec, "veryfast", "23", tenBit)
	default:
		return EncoderArgs(codec, "ultrafast", "23", tenBit)
	}
}

// summarize turns ffmpeg's output into one short line for the probe report.
func summarize(out []byte, err error) string {
	text := strings.TrimSpace(string(out))
	if text == "" {
		return err.Error()
	}
	lines := strings.Split(text, "\n")
	last := strings.TrimSpace(lines[len(lines)-1])
	for _, line := range lines {
		// Prefer the most explanatory line (driver/API problems land here).
		if strings.Contains(line, "Driver") || strings.Contains(line, "Error") || strings.Contains(line, "error") {
			last = strings.TrimSpace(line)
			break
		}
	}
	if len(last) > 200 {
		last = last[:200]
	}
	return fmt.Sprintf("%v: %s", err, last)
}
