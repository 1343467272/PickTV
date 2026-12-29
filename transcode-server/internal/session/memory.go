package session

import (
	"bytes"
	"fmt"
	"strconv"
	"sync"
)

// memStore holds one session's init segment and media segments in memory.
//
// The segments are what the client streams and they add up to roughly the size of the episode, so
// keeping them in RAM is what lets transcoding write nothing at all to the host's disk. The limit
// stops a very long or very high bitrate episode from growing without bound: past it the oldest
// segments are dropped and the playlist turns into a sliding window. That is safe for playback
// because a seek outside the window asks the host for a new stream at that position.
type memStore struct {
	mu       sync.Mutex
	init     []byte
	segments []memSegment
	bytes    int64
	limit    int64
	nextSeq  int
	firstSeq int
	ended    bool
}

type memSegment struct {
	name       string
	data       []byte
	durationMs int64
}

// newMemStore prepares a store holding at most limitBytes of segment data (0 keeps everything).
func newMemStore(limitBytes int64) *memStore {
	if limitBytes < 0 {
		limitBytes = 0
	}
	return &memStore{limit: limitBytes}
}

// setInit stores the ftyp+moov header that every segment refers to.
func (s *memStore) setInit(data []byte) {
	s.mu.Lock()
	s.init = data
	s.mu.Unlock()
}

// append stores one segment, dropping the oldest while the limit is exceeded.
func (s *memStore) append(data []byte, durationMs int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.segments = append(s.segments, memSegment{
		name:       fmt.Sprintf("seg%05d.m4s", s.nextSeq),
		data:       data,
		durationMs: durationMs,
	})
	s.nextSeq++
	s.bytes += int64(len(data))
	for s.limit > 0 && s.bytes > s.limit && len(s.segments) > 1 {
		s.bytes -= int64(len(s.segments[0].data))
		s.segments = s.segments[1:]
		s.firstSeq++
	}
}

// finish marks the stream complete, which adds ENDLIST to the playlist.
func (s *memStore) finish() {
	s.mu.Lock()
	s.ended = true
	s.mu.Unlock()
}

func (s *memStore) count() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.segments)
}

func (s *memStore) size() int64 {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.bytes
}

func (s *memStore) ready() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.segments) > 0
}

func (s *memStore) initSegment() []byte {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.init
}

// segment returns one media segment by the name the playlist references.
func (s *memStore) segment(name string) ([]byte, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range s.segments {
		if s.segments[i].name == name {
			return s.segments[i].data, true
		}
	}
	return nil, false
}

// playlist renders index.m3u8 for the segments currently held.
func (s *memStore) playlist() []byte {
	s.mu.Lock()
	defer s.mu.Unlock()

	var longest int64
	for _, segment := range s.segments {
		if segment.durationMs > longest {
			longest = segment.durationMs
		}
	}
	target := (longest + 999) / 1000
	if target <= 0 {
		target = 1
	}

	var out bytes.Buffer
	out.WriteString("#EXTM3U\n#EXT-X-VERSION:7\n")
	out.WriteString("#EXT-X-TARGETDURATION:" + strconv.FormatInt(target, 10) + "\n")
	out.WriteString("#EXT-X-MEDIA-SEQUENCE:" + strconv.Itoa(s.firstSeq) + "\n")
	if s.firstSeq == 0 {
		// Everything is still there, so this is the growing EVENT playlist the encoder used to write.
		out.WriteString("#EXT-X-PLAYLIST-TYPE:EVENT\n")
	}
	out.WriteString("#EXT-X-INDEPENDENT-SEGMENTS\n")
	out.WriteString("#EXT-X-MAP:URI=\"init.mp4\"\n")
	for _, segment := range s.segments {
		seconds := float64(segment.durationMs) / 1000.0
		if seconds <= 0 {
			seconds = 1
		}
		out.WriteString("#EXTINF:" + strconv.FormatFloat(seconds, 'f', 6, 64) + ",\n")
		out.WriteString(segment.name + "\n")
	}
	if s.ended {
		out.WriteString("#EXT-X-ENDLIST\n")
	}
	return out.Bytes()
}
