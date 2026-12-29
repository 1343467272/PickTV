package session

import (
	"bufio"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"picktv/transcode-server/internal/relay"
)

// Config holds the server-wide limits and tool paths.
type Config struct {
	FFmpeg       string
	FFprobe      string // used to report the source's real length; derived from FFmpeg when empty
	WorkDir      string
	ShaderRoot   string
	VideoArgs    []string // encoder-specific ffmpeg args (codec, preset, rate control)
	PixelFormat  string   // frame format handed to the encoder after libplacebo (default yuv420p)
	MaxSessions  int
	IdleTimeout  time.Duration
	ReadyTimeout time.Duration
	// MemLimitBytes caps how much segment data one session keeps in memory. Transcoded video is held
	// in RAM (never written to disk); past the cap the oldest segments are dropped and the playlist
	// becomes a sliding window. 0 keeps everything.
	MemLimitBytes int64
}

// State is the lifecycle state of one transcode session.
type State string

const (
	StateStarting State = "starting"
	StateReady    State = "ready"
	StateFailed   State = "failed"
	StateStopped  State = "stopped"
)

const logTailLines = 40

// Snapshot is the JSON-visible view of a session.
type Snapshot struct {
	ID         string    `json:"id"`
	Status     State     `json:"status"`
	Profile    Profile   `json:"profile"`
	Segments   int       `json:"segments"`
	DurationMs int64     `json:"durationMs,omitempty"` // real length of the source, 0 while unknown
	Error      string    `json:"error,omitempty"`
	Source     string    `json:"source"`
	CreatedAt  time.Time `json:"createdAt"`
	Log        []string  `json:"log,omitempty"`
}

// Session is one ffmpeg process writing an fMP4/HLS playlist into Dir.
type Session struct {
	ID        string
	Client    string // id of the client that asked for it; "" when the client sent none
	SourceURL string
	// PlayURL is what ffmpeg is pointed at. It normally equals SourceURL; it differs when the source
	// is routed through this machine's loopback relay so that a playlist referring to the phone's own
	// proxy (and to extension-less segments) can be played at all. See internal/relay.
	PlayURL      string
	Headers      string
	Profile      Profile
	StartSeconds float64
	store        *memStore

	plan FilterPlan

	mu           sync.Mutex
	state        State
	errMsg       string
	segments     int
	durationMs   int64
	logs         []string
	createdAt    time.Time
	lastAccess   time.Time
	releaseRelay func()
	cmd          *exec.Cmd
	exitCh       chan error
	done         chan struct{} // closed once ffmpeg has exited and been reaped
}

// headerNames lists the names in an HTTP header block ("Name: value" lines), for logs.
func headerNames(block string) []string {
	var names []string
	for _, line := range strings.Split(block, "\n") {
		name, _, found := strings.Cut(strings.TrimRight(line, "\r"), ":")
		if found && strings.TrimSpace(name) != "" {
			names = append(names, strings.TrimSpace(name))
		}
	}
	return names
}

// playURL is the address ffmpeg opens: the source itself, or this machine's relay onto it.
func (s *Session) playURL() string {
	if s.PlayURL != "" {
		return s.PlayURL
	}
	return s.SourceURL
}

// WaitReady blocks until the session has produced its first segment, has failed, or the timeout
// elapses, and reports the state it saw. The create handler uses it to tell the app about a source
// the transcoder cannot open at all, instead of handing it a playlist that never fills up.
func (s *Session) WaitReady(timeout time.Duration) State {
	deadline := time.Now().Add(timeout)
	for {
		state := s.status()
		if state == StateReady || state == StateFailed || state == StateStopped {
			return state
		}
		if time.Now().After(deadline) {
			return state
		}
		time.Sleep(100 * time.Millisecond)
	}
}

// Playlist is the current index.m3u8, rendered from the segments held in memory.
func (s *Session) Playlist() []byte { return s.store.playlist() }

// InitSegment is the shared ftyp+moov header, nil until the encoder has produced it.
func (s *Session) InitSegment() []byte { return s.store.initSegment() }

// Segment returns one media segment by name.
func (s *Session) Segment(name string) ([]byte, bool) { return s.store.segment(name) }

// StoreBytes is how much segment data this session currently holds in memory.
func (s *Session) StoreBytes() int64 { return s.store.size() }

// Touch records that a client asked for this session's media.
func (s *Session) Touch() {
	s.mu.Lock()
	s.lastAccess = time.Now()
	s.mu.Unlock()
}

// Snapshot returns a copy safe for JSON encoding.
func (s *Session) Snapshot(withLog bool) Snapshot {
	s.mu.Lock()
	defer s.mu.Unlock()
	snap := Snapshot{
		ID:         s.ID,
		Status:     s.state,
		Profile:    s.Profile,
		Segments:   s.segments,
		DurationMs: s.durationMs,
		Error:      s.errMsg,
		Source:     s.SourceURL,
		CreatedAt:  s.createdAt,
	}
	if withLog {
		snap.Log = append([]string(nil), s.logs...)
	}
	return snap
}

func (s *Session) setState(state State, errMsg string) {
	s.mu.Lock()
	s.state = state
	if errMsg != "" {
		s.errMsg = errMsg
	}
	s.mu.Unlock()
}

// setDurationMs records the source's real length once ffprobe has reported it.
func (s *Session) setDurationMs(ms int64) {
	s.mu.Lock()
	s.durationMs = ms
	s.mu.Unlock()
}

func (s *Session) appendLog(line string) {
	s.mu.Lock()
	s.logs = append(s.logs, line)
	if len(s.logs) > logTailLines {
		s.logs = s.logs[len(s.logs)-logTailLines:]
	}
	s.mu.Unlock()
}

func (s *Session) idleFor() time.Duration {
	s.mu.Lock()
	defer s.mu.Unlock()
	return time.Since(s.lastAccess)
}

func (s *Session) status() State {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.state
}

func (s *Session) errorTail() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.logs) == 0 {
		return "ffmpeg exited without output"
	}
	return s.logs[len(s.logs)-1]
}

// Manager owns the session table.
type Manager struct {
	cfg      Config
	mu       sync.Mutex
	sessions map[string]*Session
	closed   bool
}

// NewManager prepares the work directory and starts the idle reaper.
func NewManager(cfg Config) (*Manager, error) {
	if cfg.MaxSessions <= 0 {
		cfg.MaxSessions = 2
	}
	if cfg.IdleTimeout <= 0 {
		cfg.IdleTimeout = 90 * time.Second
	}
	if cfg.ReadyTimeout <= 0 {
		cfg.ReadyTimeout = 25 * time.Second
	}
	if err := os.MkdirAll(cfg.WorkDir, 0o755); err != nil {
		return nil, err
	}
	removeAbandonedSessions(cfg.WorkDir, cfg.IdleTimeout)
	m := &Manager{cfg: cfg, sessions: map[string]*Session{}}
	go m.reap()
	return m, nil
}

// Count reports the number of live sessions.
func (m *Manager) Count() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.sessions)
}

// Start launches a transcode session for a client.
//
// A client only ever needs one stream at a time, so a new request from the same client replaces its
// previous session outright. That has to happen here rather than in the client: a phone that is
// killed, that re-resolves the stream a second later, or whose delete request never arrives would
// otherwise leave an encoder running and, once the slots are gone, the next create would be refused
// — which the player shows as a failure and answers by falling back to a direct connection.
//
// When the host is at capacity with sessions of *other* clients it reclaims the least useful one:
// a session whose ffmpeg already failed, or one nobody has fetched a segment from for a long time.
func (m *Manager) Start(client, sourceURL, headers string, profile Profile, startSeconds float64) (*Session, error) {
	if strings.TrimSpace(sourceURL) == "" {
		return nil, errors.New("url is required")
	}
	m.mu.Lock()
	if m.closed {
		m.mu.Unlock()
		return nil, errors.New("server is shutting down")
	}
	replaced := m.takeClientLocked(client)
	var reclaimed *Session
	if len(m.sessions) >= m.cfg.MaxSessions {
		reclaimed = m.reclaimLocked()
		if reclaimed == nil {
			m.mu.Unlock()
			return nil, fmt.Errorf("too many sessions (max %d, all in use)", m.cfg.MaxSessions)
		}
	}
	m.mu.Unlock()

	// Killing waits for ffmpeg to exit, so retired sessions are taken down in the background: the
	// slot is already free and the caller should not wait for an encoder that is on its way out.
	for _, old := range replaced {
		log.Printf("session %s replaced by a new request from the same client", old.ID)
		go m.kill(old)
	}
	if reclaimed != nil {
		log.Printf("reclaimed session %s (state=%s, idle=%s) to make room for a new one",
			reclaimed.ID, reclaimed.status(), reclaimed.idleFor().Round(time.Second))
		go m.kill(reclaimed)
	}

	plan, err := BuildFilter(profile, m.cfg.ShaderRoot, m.cfg.WorkDir)
	if err != nil {
		return nil, err
	}

	id, err := newID()
	if err != nil {
		return nil, err
	}
	now := time.Now()
	s := &Session{
		ID:           id,
		Client:       client,
		SourceURL:    sourceURL,
		Headers:      headers,
		Profile:      profile,
		StartSeconds: startSeconds,
		store:        newMemStore(m.cfg.MemLimitBytes),
		plan:         plan,
		state:        StateStarting,
		createdAt:    now,
		lastAccess:   now,
	}

	// Route the source through the loopback relay when it lives on the phone: a source playlist whose
	// entries name the phone's own 127.0.0.1 is unreachable from here, and ffmpeg also refuses those
	// entries because they carry no file extension. Sources that need neither are left untouched.
	s.PlayURL, s.releaseRelay = relay.Route(sourceURL)
	if s.PlayURL != sourceURL {
		log.Printf("session %s plays %s through the loopback relay", id, sourceURL)
	}

	// The headers are logged by name only, never by value, but their presence is the difference
	// between a source that plays here and one the provider refuses.
	log.Printf("session %s request: client=%q profile=%s start=%.1fs headers=%v", id, client, profile, startSeconds, headerNames(headers))

	cmd := exec.Command(m.cfg.FFmpeg, m.buildArgs(s)...)
	cmd.Dir = m.cfg.WorkDir
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return nil, err
	}
	if err := cmd.Start(); err != nil {
		return nil, fmt.Errorf("start ffmpeg: %w", err)
	}
	// Tie the encoder's life to this process, so it cannot outlive a crash as a stuck orphan.
	attachToJob(cmd)
	s.cmd = cmd
	s.exitCh = make(chan error, 1)
	s.done = make(chan struct{})
	go func() {
		defer close(s.done)
		s.exitCh <- cmd.Wait()
	}()

	go func() {
		scanner := bufio.NewScanner(stderr)
		scanner.Buffer(make([]byte, 0, 64*1024), 1024*1024)
		for scanner.Scan() {
			s.appendLog(scanner.Text())
		}
	}()

	// The encoder writes a fragmented MP4 to its stdout; splitting it here is what keeps the whole
	// session out of the file system. A read error means the stream ended badly, which the exit code
	// reported through exitCh covers.
	go func() {
		err := readFragments(stdout, s.store.setInit, s.store.append)
		if err != nil {
			s.appendLog("reading the encoder output failed: " + err.Error())
		}
		s.store.finish()
	}()

	go m.watch(s)
	// Runs beside the transcode: nothing waits for it, it only fills in the real length for status.
	go m.probeDuration(s)

	m.mu.Lock()
	m.sessions[id] = s
	m.mu.Unlock()
	return s, nil
}

// Get returns a session by id.
func (m *Manager) Get(id string) (*Session, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	s, ok := m.sessions[id]
	return s, ok
}

// Stop kills a session and removes its files.
func (m *Manager) Stop(id string) bool {
	m.mu.Lock()
	s, ok := m.sessions[id]
	if ok {
		delete(m.sessions, id)
	}
	m.mu.Unlock()
	if !ok {
		return false
	}
	m.kill(s)
	return true
}

// StopAll kills every session (used on shutdown).
func (m *Manager) StopAll() {
	m.mu.Lock()
	m.closed = true
	all := make([]*Session, 0, len(m.sessions))
	for _, s := range m.sessions {
		all = append(all, s)
	}
	m.sessions = map[string]*Session{}
	m.mu.Unlock()
	for _, s := range all {
		m.kill(s)
	}
}

// takeClientLocked removes the sessions a client left behind, so its new request can take their
// place. Callers hold m.mu and must kill the returned sessions themselves, outside the lock.
func (m *Manager) takeClientLocked(client string) []*Session {
	if client == "" {
		return nil
	}
	var taken []*Session
	for id, s := range m.sessions {
		if s.Client != client {
			continue
		}
		delete(m.sessions, id)
		taken = append(taken, s)
	}
	return taken
}

// reclaimLocked takes the session that is least likely to still be wanted out of the table.
//
// A failed or stopped session is always taken first, because it can never serve anybody again.
// After that only a session nobody has fetched media from for half the idle timeout is considered
// abandoned; a stream that is still being watched is left alone and the caller has to refuse.
//
// Callers hold m.mu and must kill the returned session themselves, outside the lock.
func (m *Manager) reclaimLocked() *Session {
	var failed, abandoned *Session
	threshold := m.cfg.IdleTimeout / 2
	for _, s := range m.sessions {
		switch s.status() {
		case StateFailed, StateStopped:
			if failed == nil || s.idleFor() > failed.idleFor() {
				failed = s
			}
			continue
		}
		if s.idleFor() >= threshold && (abandoned == nil || s.idleFor() > abandoned.idleFor()) {
			abandoned = s
		}
	}
	victim := failed
	if victim == nil {
		victim = abandoned
	}
	if victim != nil {
		delete(m.sessions, victim.ID)
	}
	return victim
}

// kill stops a session's ffmpeg process and removes its directory.
//
// The directory can only be removed once ffmpeg has really exited: on Windows a process that is
// still shutting down keeps its files, and often the directory itself, open, so removing right
// after Kill used to leave an empty <id> directory behind for every stopped session.
func (m *Manager) kill(s *Session) {
	s.setState(StateStopped, "")
	if s.cmd != nil && s.cmd.Process != nil {
		_ = s.cmd.Process.Kill()
	}
	s.waitExit(5 * time.Second)
	if s.releaseRelay != nil {
		s.releaseRelay()
		s.releaseRelay = nil
	}
}

// waitExit waits until the session's ffmpeg process has exited, or until the timeout elapses.
func (s *Session) waitExit(timeout time.Duration) {
	if s.done == nil {
		return
	}
	select {
	case <-s.done:
	case <-time.After(timeout):
	}
}

// removeDir deletes dir, retrying briefly: even after the process is gone, Windows may keep the
// directory locked for a moment while the killed process's handles are torn down.
func removeDir(dir string) {
	for attempt := 0; attempt < 10; attempt++ {
		_ = os.RemoveAll(dir)
		if _, err := os.Stat(dir); os.IsNotExist(err) {
			return
		}
		time.Sleep(200 * time.Millisecond)
	}
}

// removeAbandonedSessions deletes session directories left behind by a previous run (a crash or a
// hard kill leaves files nothing will ever read again).
//
// Only directories untouched for longer than the idle timeout are removed, so a second instance
// pointed at the same work directory keeps serving its live sessions: a running session writes a
// segment every second and therefore always looks fresh.
func removeAbandonedSessions(workDir string, idle time.Duration) {
	entries, err := os.ReadDir(workDir)
	if err != nil {
		return
	}
	for _, entry := range entries {
		if !entry.IsDir() || !isSessionID(entry.Name()) {
			continue
		}
		info, err := entry.Info()
		if err != nil || time.Since(info.ModTime()) < idle {
			continue
		}
		removeDir(filepath.Join(workDir, entry.Name()))
	}
}

// isSessionID reports whether name looks like a generated session id (eight hex characters).
func isSessionID(name string) bool {
	if len(name) != 8 {
		return false
	}
	_, err := hex.DecodeString(name)
	return err == nil
}

// watch waits until the playlist has at least one segment (ready) or ffmpeg exits (failed).
func (m *Manager) watch(s *Session) {
	deadline := time.Now().Add(m.cfg.ReadyTimeout)
	for {
		if s.status() == StateStopped {
			return
		}
		if segs := s.store.count(); segs > 0 {
			s.mu.Lock()
			s.segments = segs
			s.state = StateReady
			s.mu.Unlock()
			break
		}
		select {
		case err := <-s.exitCh:
			msg := s.errorTail()
			if err != nil {
				msg = err.Error() + " | " + msg
			}
			s.setState(StateFailed, msg)
			return
		default:
		}
		if time.Now().After(deadline) {
			s.setState(StateFailed, "timed out waiting for the first segment | "+s.errorTail())
			return
		}
		time.Sleep(250 * time.Millisecond)
	}
	// Keep the segment count fresh for status queries.
	for s.status() == StateReady {
		s.mu.Lock()
		s.segments = s.store.count()
		s.mu.Unlock()
		time.Sleep(1 * time.Second)
	}
}

func (m *Manager) reap() {
	ticker := time.NewTicker(15 * time.Second)
	defer ticker.Stop()
	for range ticker.C {
		m.mu.Lock()
		if m.closed {
			m.mu.Unlock()
			return
		}
		var stale []string
		for id, s := range m.sessions {
			if s.idleFor() > m.cfg.IdleTimeout {
				stale = append(stale, id)
			}
		}
		m.mu.Unlock()
		for _, id := range stale {
			m.Stop(id)
		}
	}
}

// buildArgs renders the ffmpeg command line for a session.
func (m *Manager) buildArgs(s *Session) []string {
	args := []string{
		"-hide_banner", "-nostdin", "-loglevel", "warning", "-y",
	}
	if s.Headers != "" {
		args = append(args, "-headers", s.Headers)
	}
	if s.StartSeconds > 0 {
		args = append(args, "-ss", strconv.FormatFloat(s.StartSeconds, 'f', 3, 64))
	}
	args = append(args, "-i", s.playURL(), "-map", "0:v:0", "-map", "0:a:0?")

	if s.plan.NeedsVulkan {
		args = append(args, "-init_hw_device", "vulkan=vk", "-filter_hw_device", "vk")
	}
	if s.plan.VF != "" {
		vf := s.plan.VF
		if s.plan.NeedsVulkan {
			// libplacebo emits Vulkan frames; the encoder consumes system memory here.
			pix := m.cfg.PixelFormat
			if pix == "" {
				pix = "yuv420p"
			}
			vf += ",hwdownload,format=" + pix
		}
		args = append(args, "-vf", vf)
	}

	args = append(args, m.cfg.VideoArgs...)
	args = append(args,
		"-force_key_frames", "expr:gte(t,n_forced*1)",
		"-c:a", "aac", "-b:a", "192k", "-ac", "2",
		// Fragmented MP4 on stdout: one fragment per keyframe, so the server can cut it into HLS
		// segments in memory. empty_moov is what makes the muxer willing to write to a pipe.
		"-f", "mp4",
		"-movflags", "+frag_keyframe+empty_moov+default_base_moof",
		"-",
	)
	return args
}

func newID() (string, error) {
	buf := make([]byte, 4)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return hex.EncodeToString(buf), nil
}
