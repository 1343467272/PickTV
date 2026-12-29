package session

import (
	"bytes"
	"encoding/binary"
	"strings"
	"testing"
)

// box builds one MP4 box: 4-byte size, 4-byte type, payload.
func box(typ string, payload []byte) []byte {
	out := make([]byte, 8, 8+len(payload))
	binary.BigEndian.PutUint32(out[:4], uint32(8+len(payload)))
	copy(out[4:8], typ)
	return append(out, payload...)
}

// fullBox is a box whose payload starts with a version and three flag bytes.
func fullBox(typ string, version byte, payload []byte) []byte {
	return box(typ, append([]byte{version, 0, 0, 0}, payload...))
}

func u32(value uint32) []byte {
	out := make([]byte, 4)
	binary.BigEndian.PutUint32(out, value)
	return out
}

// tkhd as a version-0 box, which puts track_ID 20 bytes from the start of the box.
func tkhd(trackID uint32) []byte {
	return fullBox("tkhd", 0, append(make([]byte, 8), u32(trackID)...))
}

// mdhd as a version-0 box, which puts the timescale 20 bytes from the start of the box.
func mdhd(timescale uint32) []byte {
	return fullBox("mdhd", 0, append(make([]byte, 8), u32(timescale)...))
}

// hdlr carrying the handler type at payload offset 8, as the parser expects.
func hdlr(handler string) []byte {
	return fullBox("hdlr", 0, append(make([]byte, 4), []byte(handler)...))
}

// moovWithVideo builds the smallest moov that still has a video track id and a timescale.
func moovWithVideo(trackID, timescale uint32) []byte {
	mdia := box("mdia", append(hdlr("vide"), mdhd(timescale)...))
	trak := box("trak", append(tkhd(trackID), mdia...))
	return box("moov", trak)
}

// moofWithDecodeTime builds a fragment whose traf carries the given decode time.
func moofWithDecodeTime(trackID uint32, decodeTime uint32) []byte {
	tfhd := fullBox("tfhd", 0, u32(trackID))
	tfdt := fullBox("tfdt", 0, u32(decodeTime))
	return box("moof", box("traf", append(tfhd, tfdt...)))
}

// streamOf builds ftyp+moov followed by one moof+mdat pair per decode time.
func streamOf(decodeTimes []uint32, payloadSize int) []byte {
	var stream bytes.Buffer
	stream.Write(box("ftyp", []byte("isom")))
	stream.Write(moovWithVideo(1, 1000))
	for i, decode := range decodeTimes {
		stream.Write(moofWithDecodeTime(1, decode))
		stream.Write(box("mdat", bytes.Repeat([]byte{byte(i + 1)}, payloadSize)))
	}
	return stream.Bytes()
}

type capturedSegment struct {
	data       []byte
	durationMs int64
}

func readAll(t *testing.T, stream []byte) ([]byte, []capturedSegment) {
	t.Helper()
	var init []byte
	var segments []capturedSegment
	err := readFragments(bytes.NewReader(stream), func(data []byte) {
		init = data
	}, func(data []byte, durationMs int64) {
		segments = append(segments, capturedSegment{data, durationMs})
	})
	if err != nil {
		t.Fatalf("readFragments: %v", err)
	}
	return init, segments
}

func TestReadFragmentsSplitsInitAndSegments(t *testing.T) {
	// decode times in the track's timescale (1000/s), so these fragments are 6s, 1s and 1s long
	init, segments := readAll(t, streamOf([]uint32{2000, 8000, 9000}, 16))

	if !bytes.HasPrefix(init, box("ftyp", []byte("isom"))) {
		t.Error("init segment does not start with ftyp")
	}
	if !bytes.Contains(init, []byte("moov")) {
		t.Error("init segment has no moov")
	}
	if len(segments) != 3 {
		t.Fatalf("segments = %d, want 3", len(segments))
	}
	// Durations come from the decode-time difference to the next fragment; the last one repeats the
	// previous duration, because nothing follows it.
	want := []int64{6000, 1000, 1000}
	for i, segment := range segments {
		if segment.durationMs != want[i] {
			t.Errorf("segment %d duration = %d ms, want %d", i, segment.durationMs, want[i])
		}
	}
	if !bytes.Contains(segments[0].data, bytes.Repeat([]byte{1}, 16)) {
		t.Error("first segment does not pair its moof with its mdat")
	}
	if bytes.Contains(segments[0].data, bytes.Repeat([]byte{2}, 16)) {
		t.Error("the second segment leaked into the first one")
	}
}

func TestReadFragmentsKeepsTrailingBoxesWithTheLastSegment(t *testing.T) {
	stream := append(streamOf([]uint32{0, 1000}, 8), box("mfra", []byte{1, 2, 3, 4})...)

	_, segments := readAll(t, stream)

	if len(segments) != 2 {
		t.Fatalf("segments = %d, want 2", len(segments))
	}
	if !bytes.Contains(segments[1].data, []byte("mfra")) {
		t.Error("the trailing mfra box was dropped")
	}
}

func TestReadFragmentsToleratesATruncatedTail(t *testing.T) {
	stream := append(streamOf([]uint32{0, 1000}, 8), 0, 0, 0, 0) // a box header cut short

	_, segments := readAll(t, stream)

	if len(segments) != 2 {
		t.Fatalf("segments = %d, want the two complete ones", len(segments))
	}
}

func TestMemStoreServesPlaylistAndSegments(t *testing.T) {
	store := newMemStore(0)
	store.setInit([]byte("#init"))
	store.append([]byte("first"), 6000)
	store.append([]byte("second"), 4000)

	playlist := string(store.playlist())
	for _, want := range []string{
		"#EXTM3U",
		"#EXT-X-TARGETDURATION:6",
		"#EXT-X-MEDIA-SEQUENCE:0",
		"#EXT-X-PLAYLIST-TYPE:EVENT",
		"#EXT-X-MAP:URI=\"init.mp4\"",
		"#EXTINF:6.000000,\nseg00000.m4s",
		"#EXTINF:4.000000,\nseg00001.m4s",
	} {
		if !strings.Contains(playlist, want) {
			t.Errorf("playlist misses %q:\n%s", want, playlist)
		}
	}
	if strings.Contains(playlist, "ENDLIST") {
		t.Error("a running stream must not be marked as ended")
	}
	if body, ok := store.segment("seg00001.m4s"); !ok || string(body) != "second" {
		t.Errorf("segment lookup = %q, %v", body, ok)
	}
	if _, ok := store.segment("seg00002.m4s"); ok {
		t.Error("a segment that was never produced was served")
	}
	store.finish()
	if !strings.Contains(string(store.playlist()), "#EXT-X-ENDLIST") {
		t.Error("a finished stream must end with ENDLIST")
	}
}

func TestMemStoreEvictsOldestBeyondTheLimit(t *testing.T) {
	store := newMemStore(100)
	store.setInit([]byte("#init"))
	payload := bytes.Repeat([]byte{7}, 60)
	for i := 0; i < 3; i++ {
		store.append(payload, 1000)
	}

	if got := store.count(); got != 1 {
		t.Errorf("segments = %d, want only the newest inside the limit", got)
	}
	if store.size() > 100 {
		t.Errorf("held %d bytes, over the limit", store.size())
	}
	if _, ok := store.segment("seg00000.m4s"); ok {
		t.Error("an evicted segment is still served")
	}
	if _, ok := store.segment("seg00002.m4s"); !ok {
		t.Error("the newest segment is missing")
	}
	playlist := string(store.playlist())
	if !strings.Contains(playlist, "#EXT-X-MEDIA-SEQUENCE:2") {
		t.Errorf("playlist does not advance the media sequence:\n%s", playlist)
	}
	if strings.Contains(playlist, "#EXT-X-PLAYLIST-TYPE:EVENT") {
		t.Error("a sliding window must not claim to be an EVENT playlist")
	}
}
