// Command transcode-server renders on-demand AI-enhanced video for LAN clients.
//
// The Android app POSTs the play URL it resolved, gets back an fMP4/HLS playlist URL on this
// host, and plays that stream while keeping subtitles and danmaku local.
package main

import (
	"context"
	"flag"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"picktv/transcode-server/internal/api"
	"picktv/transcode-server/internal/session"
)

func main() {
	addr := flag.String("addr", ":8099", "HTTP listen address")
	ffmpegPath := flag.String("ffmpeg", "ffmpeg", "ffmpeg executable")
	work := flag.String("work", "", "work directory (default: <temp>/picktv-transcode)")
	shaders := flag.String("shaders", "", "Anime4K glsl root (…/shaders/Anime4K/glsl); needed by the anime4k profiles")
	maxSessions := flag.Int("max-sessions", 2, "concurrent transcode sessions")
	idleTimeout := flag.Duration("idle-timeout", 90*time.Second, "stop a session after this idle time")
	readyTimeout := flag.Duration("ready-timeout", 25*time.Second, "how long to wait for the first segment")
	vcodec := flag.String("vcodec", "auto", "video encoder: auto probes hevc_nvenc -> hevc_qsv -> libx265")
	vpreset := flag.String("vpreset", "", "encoder preset override (defaults: p4 for nvenc, ultrafast for x265)")
	vcrf := flag.String("vcrf", "23", "encoder quality (CRF/CQ)")
	tenBit := flag.Bool("tenbit", false, "encode HEVC Main10 (10-bit) instead of 8-bit")
	memLimit := flag.Int("mem-limit", 2048, "megabytes of segment data one session may keep in memory (0 = unlimited); transcoding never writes to disk, so this is the whole working set")
	flag.Parse()

	workDir := *work
	if workDir == "" {
		workDir = filepath.Join(os.TempDir(), "picktv-transcode")
	}
	shaderRoot := *shaders
	if shaderRoot == "" {
		shaderRoot = defaultShaderRoot()
	}

	encoder, probe := pickEncoder(*ffmpegPath, *vcodec, *vpreset, *vcrf, *tenBit)
	log.Printf("video encoder: %s (10bit=%v, probe: %v)", encoder.Name, *tenBit, probe)

	mgr, err := session.NewManager(session.Config{
		FFmpeg:        *ffmpegPath,
		WorkDir:       workDir,
		ShaderRoot:    shaderRoot,
		VideoArgs:     encoder.Args,
		PixelFormat:   pixelFormat(*tenBit),
		MaxSessions:   *maxSessions,
		IdleTimeout:   *idleTimeout,
		ReadyTimeout:  *readyTimeout,
		MemLimitBytes: int64(*memLimit) << 20,
	})
	if err != nil {
		log.Fatalf("init: %v", err)
	}

	handler := api.New(mgr, encoder.Name, probe, *tenBit)
	server := &http.Server{
		Addr:              *addr,
		Handler:           handler.Handler(),
		ReadHeaderTimeout: 5 * time.Second,
	}

	go func() {
		log.Printf("transcode server listening on %s (ffmpeg=%s work=%s shaders=%s max=%d)", *addr, *ffmpegPath, workDir, shaderRoot, *maxSessions)
		if err := server.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("listen: %v", err)
		}
	}()

	// Either a console signal or the tray application's POST /v1/shutdown stops the service; both
	// paths run the same cleanup so no ffmpeg child is left behind.
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	select {
	case sig := <-stop:
		log.Printf("signal %s: stopping", sig)
	case <-handler.Done():
		log.Printf("stop requested by a local client: stopping")
	}

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = server.Shutdown(ctx)
	mgr.StopAll()
}

// pickEncoder resolves the -vcodec flag. "auto" probes the host (NVENC first, CPU fallback), so
// the same binary switches to GPU encoding as soon as the NVIDIA driver supports it.
func pickEncoder(ffmpegPath, codec, preset, crf string, tenBit bool) (session.Encoder, map[string]string) {
	if codec == "" || codec == "auto" {
		return session.DetectEncoders(ffmpegPath, tenBit)
	}
	if preset == "" {
		return session.Encoder{Name: codec, Args: session.DefaultEncoderArgs(codec, tenBit)}, map[string]string{codec: "forced"}
	}
	return session.Encoder{Name: codec, Args: session.EncoderArgs(codec, preset, crf, tenBit)}, map[string]string{codec: "forced"}
}

// pixelFormat is the frame format libplacebo hands to the encoder.
func pixelFormat(tenBit bool) string {
	if tenBit {
		return "p010le"
	}
	return "yuv420p"
}

// defaultShaderRoot looks for the Anime4K shaders that ship with the Windows client bundle,
// so the anime4k profiles work without extra flags on a developer machine.
func defaultShaderRoot() string {
	if env := os.Getenv("PICKTV_ANIME4K_SHADERS"); env != "" {
		return env
	}
	exe, err := os.Executable()
	if err != nil {
		return ""
	}
	candidates := []string{
		filepath.Join(filepath.Dir(exe), "shaders", "Anime4K", "glsl"),
	}
	if wd, err := os.Getwd(); err == nil {
		candidates = append(candidates,
			filepath.Join(wd, "..", "winui", "third_party", "mpv-Yaozhi", "portable_config", "shaders", "Anime4K", "glsl"),
			filepath.Join(wd, "winui", "third_party", "mpv-Yaozhi", "portable_config", "shaders", "Anime4K", "glsl"),
		)
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err == nil && st.IsDir() {
			return c
		}
	}
	return ""
}
