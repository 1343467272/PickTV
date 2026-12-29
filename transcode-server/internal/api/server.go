// Package api exposes the transcode service over HTTP.
package api

import (
	"bytes"
	"encoding/json"
	"log"
	"mime"
	"net"
	"net/http"
	"path/filepath"
	"strings"
	"time"

	"picktv/transcode-server/internal/session"
)

// Server wires the session manager to HTTP routes.
type Server struct {
	mgr     *session.Manager
	mux     *http.ServeMux
	encoder string
	probe   map[string]string
	tenBit  bool
	stop    chan struct{}
}

// New builds the HTTP handler. encoder is the encoder chosen at startup and probe its
// per-candidate report, both surfaced so a client can show what the host is using.
func New(mgr *session.Manager, encoder string, probe map[string]string, tenBit bool) *Server {
	s := &Server{mgr: mgr, mux: http.NewServeMux(), encoder: encoder, probe: probe, tenBit: tenBit, stop: make(chan struct{})}
	s.mux.HandleFunc("GET /healthz", s.health)
	s.mux.HandleFunc("GET /v1/encoders", s.encoders)
	s.mux.HandleFunc("POST /v1/sessions", s.create)
	s.mux.HandleFunc("GET /v1/sessions/{id}", s.status)
	s.mux.HandleFunc("DELETE /v1/sessions/{id}", s.remove)
	s.mux.HandleFunc("POST /v1/shutdown", s.shutdown)
	s.mux.HandleFunc("GET /hls/{id}/{file}", s.media)
	return s
}

// Handler returns the root handler.
func (s *Server) Handler() http.Handler { return logRequests(s.mux) }

// logRequests records what clients asked for. Without it a failed create on the phone leaves no
// trace on the host beyond the session that was, or was not, created.
//
// The tray polls /healthz every few seconds and a playing client fetches a segment every second, so
// successful requests of those two kinds stay out of the log; playlist fetches are kept, because
// they are what tells apart "the host transcoded something" from "the client is actually watching
// it". Failures are always recorded.
func logRequests(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		started := time.Now()
		recorder := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
		next.ServeHTTP(recorder, r)

		path := r.URL.Path
		quiet := recorder.status < http.StatusBadRequest &&
			(path == "/healthz" || (strings.HasPrefix(path, "/hls/") && !strings.HasSuffix(path, ".m3u8")))
		if quiet {
			return
		}
		log.Printf("http %s %s -> %d (%s)", r.Method, path, recorder.status, time.Since(started).Round(time.Millisecond))
	})
}

// statusRecorder remembers the status a handler wrote so the request log can report it.
type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(status int) {
	r.status = status
	r.ResponseWriter.WriteHeader(status)
}

// Done is closed when a loopback client asked the service to stop. main uses it to shut down
// cleanly, which matters on Windows where killing the process would leave ffmpeg children behind.
func (s *Server) Done() <-chan struct{} { return s.stop }

type createRequest struct {
	URL          string  `json:"url"`
	Headers      string  `json:"headers,omitempty"`
	Profile      string  `json:"profile,omitempty"`
	StartSeconds float64 `json:"startSeconds,omitempty"`
	// Client is an id the caller keeps across restarts. A new session replaces that client's
	// previous one, which keeps a re-resolving player from stacking up encoders.
	Client string `json:"client,omitempty"`
}

type createResponse struct {
	ID       string          `json:"id"`
	Playlist string          `json:"playlist"`
	Status   session.State   `json:"status"`
	Profile  session.Profile `json:"profile"`
}

func (s *Server) health(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"status":   "ok",
		"sessions": s.mgr.Count(),
		"encoder":  s.encoder,
		"probe":    s.probe,
	})
}

// encoders reports which video encoders the host could actually open. Useful right after a GPU
// driver upgrade: the service picks NVENC automatically when it starts working.
func (s *Server) encoders(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"chosen": s.encoder, "probe": s.probe})
}

// readyProbeTimeout bounds how long a create request waits to hear that the transcode started. Long
// enough for a slow source, short enough that the phone is not left waiting before it plays.
const readyProbeTimeout = 5 * time.Second

func (s *Server) create(w http.ResponseWriter, r *http.Request) {
	var req createRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid json: "+err.Error())
		return
	}
	profile := session.Profile(strings.TrimSpace(req.Profile))
	if profile == "" {
		profile = session.ProfileOff
	}
	if s.tenBit && session.ProfileNeedsVulkan(profile) {
		writeError(w, http.StatusBadRequest, "10-bit output is only available without a GPU shader profile: hwdownload cannot pass a 10-bit Vulkan frame to NVENC. Use profile=off for 10-bit, or restart the server without -tenbit.")
		return
	}
	sess, err := s.mgr.Start(strings.TrimSpace(req.Client), req.URL, req.Headers, profile, req.StartSeconds)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	// Wait a moment for the encoder to prove it can read the source. Sources ffmpeg refuses (an
	// unreachable segment host, a container it cannot parse) would otherwise reach the phone as a
	// playlist that never gains a segment, which the player shows as a black screen with a container
	// error instead of falling back to the direct connection.
	if state := sess.WaitReady(readyProbeTimeout); state == session.StateFailed {
		reason := sess.Snapshot(true).Error
		s.mgr.Stop(sess.ID)
		log.Printf("session %s failed before the first segment: %s", sess.ID, reason)
		writeError(w, http.StatusBadGateway, "the transcoder cannot play this source: "+reason)
		return
	}
	// Build the playlist URL from the caller's Host so the phone gets a reachable address.
	scheme := "http"
	if r.TLS != nil {
		scheme = "https"
	}
	playlist := scheme + "://" + r.Host + "/hls/" + sess.ID + "/index.m3u8"
	log.Printf("session %s started: profile=%s start=%.1fs source=%s", sess.ID, profile, req.StartSeconds, req.URL)
	writeJSON(w, http.StatusCreated, createResponse{ID: sess.ID, Playlist: playlist, Status: session.StateStarting, Profile: profile})
}

func (s *Server) status(w http.ResponseWriter, r *http.Request) {
	sess, ok := s.mgr.Get(r.PathValue("id"))
	if !ok {
		writeError(w, http.StatusNotFound, "unknown session")
		return
	}
	writeJSON(w, http.StatusOK, sess.Snapshot(true))
}

func (s *Server) remove(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !s.mgr.Stop(id) {
		writeError(w, http.StatusNotFound, "unknown session")
		return
	}
	log.Printf("session %s stopped by client", id)
	writeJSON(w, http.StatusOK, map[string]string{"status": "stopped"})
}

// shutdown stops the service. Only a loopback caller may use it: the phone on the LAN must not be
// able to kill the host's encoder, so a remote request is refused.
func (s *Server) shutdown(w http.ResponseWriter, r *http.Request) {
	if !isLoopback(r.RemoteAddr) {
		writeError(w, http.StatusForbidden, "shutdown is only allowed from this machine")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "shutting down"})
	select {
	case <-s.stop:
	default:
		close(s.stop)
	}
}

// isLoopback reports whether addr (host:port) belongs to the local machine.
func isLoopback(addr string) bool {
	host, _, err := net.SplitHostPort(addr)
	if err != nil {
		host = addr
	}
	if zone := strings.LastIndex(host, "%"); zone >= 0 {
		host = host[:zone]
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

// media serves the playlist and the segments out of the session's memory.
//
// ServeContent is used rather than ServeFile because the segments never reach the file system: it
// brings Range support, which a client uses to fetch a segment in pieces.
func (s *Server) media(w http.ResponseWriter, r *http.Request) {
	sess, ok := s.mgr.Get(r.PathValue("id"))
	if !ok {
		writeError(w, http.StatusNotFound, "unknown session")
		return
	}
	name := r.PathValue("file")
	if name == "" || strings.ContainsAny(name, `/\`) || strings.Contains(name, "..") {
		writeError(w, http.StatusBadRequest, "invalid file")
		return
	}
	sess.Touch()

	if strings.HasSuffix(name, ".m3u8") {
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		w.Header().Set("Cache-Control", "no-store")
		http.ServeContent(w, r, name, time.Time{}, bytes.NewReader(sess.Playlist()))
		return
	}

	body := sess.InitSegment()
	if name != "init.mp4" {
		var found bool
		if body, found = sess.Segment(name); !found {
			writeError(w, http.StatusNotFound, "unknown segment")
			return
		}
	}
	if body == nil {
		writeError(w, http.StatusNotFound, "not produced yet")
		return
	}
	ctype := mime.TypeByExtension(filepath.Ext(name))
	if ctype == "" {
		ctype = "video/mp4"
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Cache-Control", "public, max-age=60")
	http.ServeContent(w, r, name, time.Time{}, bytes.NewReader(body))
}

func writeJSON(w http.ResponseWriter, status int, body any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(body)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}
