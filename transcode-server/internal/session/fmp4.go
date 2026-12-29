package session

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
)

// maxBoxBytes caps a single MP4 box read from the encoder. A fragmented MP4 box is a few megabytes
// at most; the cap only exists so a corrupt size cannot make the host allocate without bound.
const maxBoxBytes = 256 << 20

// fmp4Track is the video track of the stream: fragments are cut on its timeline, so its track id
// and timescale are what turn fragment decode times into segment durations.
type fmp4Track struct {
	id        uint32
	timescale uint32
}

// readFragments splits a fragmented MP4 stream into the init segment and the media segments after it.
//
// The encoder is told to fragment on keyframes, so one moof+mdat pair is exactly one segment, and a
// segment is complete as soon as the next fragment starts. Nothing here touches the disk: the whole
// point of piping the encoder's output is that transcoding never writes to storage.
//
// onInit is called once, before the first segment, with the ftyp+moov header. onSegment is called per
// finished segment with its duration in milliseconds; the last one is reported when the stream ends.
func readFragments(r io.Reader, onInit func([]byte), onSegment func([]byte, int64)) error {
	reader := bufio.NewReaderSize(r, 1<<20)
	var initBuf, segmentBuf bytes.Buffer
	var track fmp4Track
	var pendingDecode uint64
	var havePending, haveInit bool
	var lastDuration int64

	flush := func(decode uint64, haveDecode bool) {
		if segmentBuf.Len() == 0 {
			return
		}
		duration := lastDuration
		if haveDecode && havePending && track.timescale > 0 && decode > pendingDecode {
			duration = int64(float64(decode-pendingDecode) / float64(track.timescale) * 1000.0)
			lastDuration = duration
		}
		onSegment(append([]byte(nil), segmentBuf.Bytes()...), duration)
		segmentBuf.Reset()
	}

	for {
		raw, payload, typ, err := readBox(reader)
		if errors.Is(err, io.EOF) {
			flush(0, false)
			return nil
		}
		if err != nil {
			return err
		}

		if typ == "moof" {
			decode, ok := parseDecodeTime(payload, track.id)
			if haveInit {
				flush(decode, ok)
			}
			segmentBuf.Write(raw)
			pendingDecode, havePending = decode, ok
			continue
		}

		if haveInit {
			segmentBuf.Write(raw)
			continue
		}

		initBuf.Write(raw)
		if typ == "moov" {
			// payload, not initBuf: the track table lives inside moov itself
			track = parseVideoTrack(payload)
			onInit(append([]byte(nil), initBuf.Bytes()...))
			haveInit = true
		}
	}
}

// readBox reads one MP4 box, returning its bytes, its payload and its type.
func readBox(r *bufio.Reader) (raw, payload []byte, typ string, err error) {
	header := make([]byte, 8)
	if _, err = io.ReadFull(r, header); err != nil {
		if errors.Is(err, io.ErrUnexpectedEOF) {
			return nil, nil, "", io.EOF // encoder ended mid-header: treat as end of stream
		}
		return nil, nil, "", err
	}
	size := int64(binary.BigEndian.Uint32(header[:4]))
	typ = string(header[4:8])
	headerLen := int64(8)

	if size == 1 { // 64-bit size follows the header
		large := make([]byte, 8)
		if _, err = io.ReadFull(r, large); err != nil {
			return nil, nil, "", err
		}
		size = int64(binary.BigEndian.Uint64(large))
		header = append(header, large...)
		headerLen = 16
	} else if size == 0 { // box extends to the end of the stream
		rest, readErr := io.ReadAll(io.LimitReader(r, maxBoxBytes))
		if readErr != nil {
			return nil, nil, "", readErr
		}
		raw = append(header, rest...)
		return raw, rest, typ, nil
	}

	if size < headerLen || size > maxBoxBytes {
		return nil, nil, "", fmt.Errorf("implausible %q box size %d", typ, size)
	}
	payload = make([]byte, size-headerLen)
	if _, err = io.ReadFull(r, payload); err != nil {
		return nil, nil, "", err
	}
	raw = append(header, payload...)
	return raw, payload, typ, nil
}

// children calls visit for every child box inside a container payload, stopping when visit returns
// false. Malformed sizes stop the walk instead of panicking.
func children(payload []byte, visit func(typ string, body []byte) bool) {
	for offset := 0; offset+8 <= len(payload); {
		size := int(binary.BigEndian.Uint32(payload[offset : offset+4]))
		typ := string(payload[offset+4 : offset+8])
		headerLen := 8
		if size == 1 {
			if offset+16 > len(payload) {
				return
			}
			size = int(binary.BigEndian.Uint64(payload[offset+8 : offset+16]))
			headerLen = 16
		}
		if size < headerLen || offset+size > len(payload) {
			return
		}
		if !visit(typ, payload[offset+headerLen:offset+size]) {
			return
		}
		offset += size
	}
}

// parseVideoTrack finds the video track's id and timescale in a moov box.
func parseVideoTrack(moov []byte) fmp4Track {
	var track fmp4Track
	children(moov, func(typ string, body []byte) bool {
		if typ != "trak" {
			return true
		}
		var candidate fmp4Track
		video := false
		children(body, func(child string, childBody []byte) bool {
			switch child {
			case "tkhd":
				candidate.id = parseTrackID(childBody)
			case "mdia":
				children(childBody, func(leaf string, leafBody []byte) bool {
					switch leaf {
					case "hdlr":
						if len(leafBody) >= 12 && string(leafBody[8:12]) == "vide" {
							video = true
						}
					case "mdhd":
						candidate.timescale = parseTimescale(leafBody)
					}
					return true
				})
			}
			return true
		})
		if video && candidate.timescale > 0 {
			track = candidate
			return false
		}
		return true
	})
	return track
}

// parseTrackID reads track_ID out of a tkhd box.
func parseTrackID(tkhd []byte) uint32 {
	if len(tkhd) < 4 || tkhd[0] != 0 { // version 1 has 64-bit times before the id
		if len(tkhd) >= 24 {
			return binary.BigEndian.Uint32(tkhd[20:24])
		}
		return 0
	}
	if len(tkhd) >= 16 {
		return binary.BigEndian.Uint32(tkhd[12:16])
	}
	return 0
}

// parseTimescale reads the media timescale out of an mdhd box.
func parseTimescale(mdhd []byte) uint32 {
	if len(mdhd) < 4 {
		return 0
	}
	offset := 12
	if mdhd[0] == 1 {
		offset = 20
	}
	if len(mdhd) < offset+4 {
		return 0
	}
	return binary.BigEndian.Uint32(mdhd[offset : offset+4])
}

// parseDecodeTime reads the base media decode time of a track's fragment from a moof box.
func parseDecodeTime(moof []byte, trackID uint32) (uint64, bool) {
	var decode uint64
	found := false
	children(moof, func(typ string, body []byte) bool {
		if typ != "traf" || found {
			return !found
		}
		var id uint32
		var time uint64
		var haveTime bool
		children(body, func(child string, childBody []byte) bool {
			switch child {
			case "tfhd":
				if len(childBody) >= 8 {
					id = binary.BigEndian.Uint32(childBody[4:8])
				}
			case "tfdt":
				if len(childBody) < 8 {
					return true
				}
				if childBody[0] == 1 {
					if len(childBody) >= 12 {
						time = binary.BigEndian.Uint64(childBody[4:12])
						haveTime = true
					}
				} else {
					time = uint64(binary.BigEndian.Uint32(childBody[4:8]))
					haveTime = true
				}
			}
			return true
		})
		if haveTime && (trackID == 0 || id == trackID) {
			decode, found = time, true
		}
		return !found
	})
	return decode, found
}
