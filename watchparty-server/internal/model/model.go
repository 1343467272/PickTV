package model

import (
	"encoding/json"
	"time"
)

const (
	ProtocolVersion = 1
	SourceVersion   = 1
	MaxParticipants = 50
	MaxMessages     = 100
	MaxMessageRunes = 500
)

type SourceBundle struct {
	Version       int    `json:"version"`
	VodConfigURL  string `json:"vodConfigUrl,omitempty"`
	LiveConfigURL string `json:"liveConfigUrl,omitempty"`
}

type MediaDescriptor struct {
	SiteKey      string `json:"siteKey"`
	VodID        string `json:"vodId"`
	VodName      string `json:"vodName"`
	VodPic       string `json:"vodPic,omitempty"`
	Flag         string `json:"flag,omitempty"`
	EpisodeName  string `json:"episodeName,omitempty"`
	EpisodeIndex int    `json:"episodeIndex"`
}

type PlaybackState struct {
	Media      MediaDescriptor `json:"media"`
	PositionMs int64           `json:"positionMs"`
	DurationMs int64           `json:"durationMs"`
	Playing    bool            `json:"playing"`
	Idle       bool            `json:"idle,omitempty"`
	Speed      float64         `json:"speed"`
	UpdatedAt  int64           `json:"updatedAt"`
}

func (s PlaybackState) Normalize(now time.Time) PlaybackState {
	if s.PositionMs < 0 {
		s.PositionMs = 0
	}
	if s.DurationMs < 0 {
		s.DurationMs = 0
	}
	if s.Speed < 0.25 || s.Speed > 4 {
		s.Speed = 1
	}
	s.UpdatedAt = now.UnixMilli()
	return s
}

type Room struct {
	Code              string        `json:"code"`
	LiveKitRoom       string        `json:"-"`
	HostID            string        `json:"hostId"`
	ControllerID      string        `json:"controllerId"`
	Sequence          int64         `json:"sequence"`
	MediaEpoch        int64         `json:"mediaEpoch"`
	Playback          PlaybackState `json:"playback"`
	SourceBundle      *SourceBundle `json:"sourceBundle,omitempty"`
	CreatedAt         int64         `json:"createdAt"`
	EmptySince        int64         `json:"-"`
	PlaybackIdleSince int64         `json:"-"`
	ExpiresAt         int64         `json:"expiresAt"`
	Closed            bool          `json:"-"`
}

type Participant struct {
	ID         string `json:"id"`
	RoomCode   string `json:"-"`
	DeviceID   string `json:"-"`
	Nickname   string `json:"nickname"`
	JoinedAt   int64  `json:"joinedAt"`
	LastSeenAt int64  `json:"-"`
	Active     bool   `json:"active"`
	MicBlocked bool   `json:"micBlocked"`
	CanControl bool   `json:"canControl"`
}

type ChatMessage struct {
	ID            string `json:"id"`
	RoomCode      string `json:"-"`
	ParticipantID string `json:"participantId"`
	Nickname      string `json:"nickname"`
	Text          string `json:"text"`
	CreatedAt     int64  `json:"createdAt"`
}

type Envelope struct {
	Version    int             `json:"version"`
	Type       string          `json:"type"`
	RoomID     string          `json:"roomId"`
	MediaEpoch int64           `json:"mediaEpoch"`
	Sequence   int64           `json:"sequence"`
	ServerTime int64           `json:"serverTime"`
	SenderID   string          `json:"senderId,omitempty"`
	Payload    json.RawMessage `json:"payload,omitempty"`
}

func NewEnvelope(kind string, room Room, sender string, payload any, now time.Time) (Envelope, error) {
	raw, err := json.Marshal(payload)
	if err != nil {
		return Envelope{}, err
	}
	return Envelope{
		Version: ProtocolVersion, Type: kind, RoomID: room.Code, MediaEpoch: room.MediaEpoch,
		Sequence: room.Sequence, ServerTime: now.UnixMilli(), SenderID: sender, Payload: raw,
	}, nil
}

type Snapshot struct {
	Room         Room          `json:"room"`
	Participants []Participant `json:"participants"`
	Messages     []ChatMessage `json:"messages"`
}
