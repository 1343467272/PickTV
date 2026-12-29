package session

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestIsSessionID(t *testing.T) {
	cases := map[string]bool{
		"c18e75bd":            true,
		"00000000":            true,
		"C18E75BD":            true,  // uppercase is accepted, only the shape matters
		"c18e75b":             false, // too short
		"c18e75bdd":           false, // too long
		"libplacebo-cacheabc": false,
		"anime4k-lite.hook":   false,
		"":                    false,
	}
	for name, want := range cases {
		if got := isSessionID(name); got != want {
			t.Errorf("isSessionID(%q) = %v, want %v", name, got, want)
		}
	}
}

func TestRemoveDirDeletesContents(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "c18e75bd")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "index.m3u8"), []byte("#EXTM3U"), 0o644); err != nil {
		t.Fatal(err)
	}

	removeDir(dir)

	if _, err := os.Stat(dir); !os.IsNotExist(err) {
		t.Fatalf("directory still present after removeDir: %v", err)
	}
}

// TestRemoveAbandonedSessionsKeepsFreshWork covers the split that matters at startup: leftovers of a
// dead run go away, everything a running server may still be writing stays.
func TestRemoveAbandonedSessionsKeepsFreshWork(t *testing.T) {
	workDir := t.TempDir()
	old := filepath.Join(workDir, "c18e75bd")   // session of a previous run
	fresh := filepath.Join(workDir, "0a1b2c3d") // session of a server that is still running
	cache := filepath.Join(workDir, "libplacebo-cache0123456789abcdef")
	hook := filepath.Join(workDir, "anime4k-lite.hook")

	for _, dir := range []string{old, fresh} {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "index.m3u8"), []byte("#EXTM3U"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.WriteFile(cache, []byte("cache"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(hook, []byte("// hook"), 0o644); err != nil {
		t.Fatal(err)
	}

	stale := time.Now().Add(-10 * time.Minute)
	for _, path := range []string{old, filepath.Join(old, "index.m3u8"), cache, hook} {
		if err := os.Chtimes(path, stale, stale); err != nil {
			t.Fatal(err)
		}
	}

	removeAbandonedSessions(workDir, 90*time.Second)

	if _, err := os.Stat(old); !os.IsNotExist(err) {
		t.Errorf("abandoned session directory was kept: %v", err)
	}
	for _, path := range []string{fresh, cache, hook} {
		if _, err := os.Stat(path); err != nil {
			t.Errorf("%s should have been kept: %v", filepath.Base(path), err)
		}
	}
}

// runnable stands in for a session that ffmpeg is currently serving.
func runnable(id string, state State, idle time.Duration) *Session {
	return &Session{ID: id, state: state, lastAccess: time.Now().Add(-idle)}
}

func testManager(sessions ...*Session) *Manager {
	table := map[string]*Session{}
	for _, s := range sessions {
		table[s.ID] = s
	}
	return &Manager{cfg: Config{MaxSessions: 2, IdleTimeout: 90 * time.Second}, sessions: table}
}

func TestReclaimPrefersFailedSession(t *testing.T) {
	// The failed session is the newest, but it can never serve anybody again, so it goes first.
	m := testManager(
		runnable("watched", StateReady, time.Second),
		runnable("broken", StateFailed, 2*time.Second),
	)

	victim := m.reclaimLocked()

	if victim == nil || victim.ID != "broken" {
		t.Fatalf("victim = %v, want the failed session", victim)
	}
	if _, ok := m.sessions["broken"]; ok {
		t.Error("reclaimed session still in the table")
	}
	if _, ok := m.sessions["watched"]; !ok {
		t.Error("the watched session was removed")
	}
}

func TestReclaimTakesTheMostIdleSession(t *testing.T) {
	m := testManager(
		runnable("fresh", StateReady, time.Second),
		runnable("stale", StateReady, time.Minute),
	)

	victim := m.reclaimLocked()

	if victim == nil || victim.ID != "stale" {
		t.Fatalf("victim = %v, want the most idle session", victim)
	}
}

func TestReclaimKeepsStreamsThatAreBeingWatched(t *testing.T) {
	// Both sessions were fetched from seconds ago: nothing may be taken away.
	m := testManager(
		runnable("a", StateReady, time.Second),
		runnable("b", StateStarting, 5*time.Second),
	)

	if victim := m.reclaimLocked(); victim != nil {
		t.Fatalf("victim = %v, want none", victim)
	}
	if len(m.sessions) != 2 {
		t.Errorf("sessions = %d, want 2", len(m.sessions))
	}
}

func TestStartRefusesWhenEverySlotIsBusy(t *testing.T) {
	m := testManager(
		runnable("a", StateReady, time.Second),
		runnable("b", StateReady, time.Second),
	)

	_, err := m.Start("", "http://cdn/x.m3u8", "", ProfileOff, 0)

	if err == nil || !strings.Contains(err.Error(), "too many sessions") {
		t.Fatalf("err = %v, want a too-many-sessions error", err)
	}
	if len(m.sessions) != 2 {
		t.Errorf("sessions = %d, want the busy ones kept", len(m.sessions))
	}
}

func TestNewRequestFromTheSameClientReplacesItsOldSession(t *testing.T) {
	// The client re-resolved the stream and asked again: its own session must make way, even though
	// the host is otherwise full of other clients' work.
	old := runnable("old", StateReady, time.Second)
	old.Client = "phone"
	m := testManager(old, runnable("other", StateReady, time.Second))

	replaced := m.takeClientLocked("phone")

	if len(replaced) != 1 || replaced[0].ID != "old" {
		t.Fatalf("replaced = %v, want the client's old session", replaced)
	}
	if _, ok := m.sessions["old"]; ok {
		t.Error("the client's old session is still in the table")
	}
	if _, ok := m.sessions["other"]; !ok {
		t.Error("another client's session was removed")
	}
}

func TestSessionsWithoutAClientAreNeverReplacedTogether(t *testing.T) {
	// Older clients do not send an id; an empty id must not match everybody.
	m := testManager(runnable("a", StateReady, time.Second), runnable("b", StateReady, time.Second))

	if replaced := m.takeClientLocked(""); replaced != nil {
		t.Fatalf("replaced = %v, want none", replaced)
	}
	if len(m.sessions) != 2 {
		t.Errorf("sessions = %d, want 2", len(m.sessions))
	}
}
