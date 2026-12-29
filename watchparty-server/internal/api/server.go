package api

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"picktv/watchparty-server/internal/model"
	"picktv/watchparty-server/internal/realtime"
	"picktv/watchparty-server/internal/session"
	"picktv/watchparty-server/internal/store"
)

const topic = "picktv.watchparty.v1"
const liveKitTokenTTL = 5 * time.Minute
const roomCodeLength = 6
const roomCodeAlphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789"
const maxSourceURLLength = 4096

var (
	commandTypes = map[string]bool{"PLAY": true, "PAUSE": true, "SEEK": true, "SET_SPEED": true, "LOAD": true, "CHANGE_EPISODE": true}
)

type Server struct {
	cfg       Config
	store     *store.Store
	rt        realtime.Client
	signer    session.Signer
	now       func() time.Time
	mux       *http.ServeMux
	close     chan struct{}
	closeOnce sync.Once
}

func New(cfg Config, db *store.Store, rt realtime.Client) *Server {
	s := &Server{cfg: cfg, store: db, rt: rt, signer: session.New(cfg.SessionSecret), now: time.Now, mux: http.NewServeMux(), close: make(chan struct{})}
	s.routes()
	return s
}

func (s *Server) Handler() http.Handler { return s.security(s.mux) }

func (s *Server) StartCleanup() { go s.cleanupLoop() }
func (s *Server) Close()        { s.closeOnce.Do(func() { close(s.close) }) }

func (s *Server) routes() {
	s.mux.HandleFunc("GET /healthz", s.health)
	s.mux.HandleFunc("GET /v1/time", s.serverTime)
	s.mux.HandleFunc("POST /v1/rooms", s.createRoom)
	s.mux.HandleFunc("POST /v1/rooms/{code}/join", s.joinRoom)
	s.mux.HandleFunc("GET /v1/rooms/{code}", s.withSession(s.snapshot))
	s.mux.HandleFunc("POST /v1/rooms/{code}/refresh", s.withSession(s.refresh))
	s.mux.HandleFunc("POST /v1/rooms/{code}/heartbeat", s.withSession(s.heartbeat))
	s.mux.HandleFunc("POST /v1/rooms/{code}/leave", s.withSession(s.leave))
	s.mux.HandleFunc("DELETE /v1/rooms/{code}", s.withSession(s.closeRoom))
	s.mux.HandleFunc("POST /v1/rooms/{code}/playback", s.withSession(s.playback))
	s.mux.HandleFunc("POST /v1/rooms/{code}/snapshot", s.withSession(s.playbackSnapshot))
	s.mux.HandleFunc("PUT /v1/rooms/{code}/sources", s.withSession(s.sources))
	s.mux.HandleFunc("POST /v1/rooms/{code}/chat", s.withSession(s.chat))
	s.mux.HandleFunc("POST /v1/rooms/{code}/controller", s.withSession(s.controller))
	s.mux.HandleFunc("POST /v1/rooms/{code}/controller/request", s.withSession(s.requestControl))
	s.mux.HandleFunc("PUT /v1/rooms/{code}/controllers/{participantId}", s.withSession(s.playbackControl))
	s.mux.HandleFunc("DELETE /v1/rooms/{code}/controllers/{participantId}", s.withSession(s.playbackControl))
	s.mux.HandleFunc("POST /v1/rooms/{code}/moderation", s.withSession(s.moderation))
}

func (s *Server) security(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		if r.Body != nil {
			r.Body = http.MaxBytesReader(w, r.Body, 64<<10)
		}
		next.ServeHTTP(w, r)
	})
}

type contextKey string

const claimsKey contextKey = "claims"

func (s *Server) withSession(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
		claims, err := s.signer.Verify(token, s.now())
		if err != nil || claims.RoomCode != strings.ToUpper(r.PathValue("code")) {
			writeError(w, http.StatusUnauthorized, "invalid_session", "Session is invalid or expired")
			return
		}
		p, err := s.store.Participant(r.Context(), claims.RoomCode, claims.ParticipantID)
		if err != nil || p.DeviceID != claims.DeviceID || !p.Active {
			writeError(w, http.StatusUnauthorized, "inactive_session", "Participant is no longer active")
			return
		}
		next(w, r.WithContext(context.WithValue(r.Context(), claimsKey, claims)))
	}
}

func claims(r *http.Request) session.Claims { return r.Context().Value(claimsKey).(session.Claims) }

func (s *Server) health(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"status": "ok", "version": model.ProtocolVersion})
}
func (s *Server) serverTime(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]int64{"serverTime": s.now().UnixMilli()})
}

type createRequest struct {
	CreateKey    string                `json:"createKey"`
	RoomCode     string                `json:"roomCode,omitempty"`
	Nickname     string                `json:"nickname"`
	DeviceID     string                `json:"deviceID"`
	Media        model.MediaDescriptor `json:"media"`
	Playback     *model.PlaybackState  `json:"playback,omitempty"`
	SourceBundle *model.SourceBundle   `json:"sourceBundle,omitempty"`
}
type joinRequest struct {
	Nickname string `json:"nickname"`
	DeviceID string `json:"deviceID"`
}
type sessionResponse struct {
	RoomCode      string         `json:"roomCode"`
	ParticipantID string         `json:"participantId"`
	SessionToken  string         `json:"sessionToken"`
	LiveKitURL    string         `json:"livekitUrl"`
	LiveKitToken  string         `json:"livekitToken"`
	Snapshot      model.Snapshot `json:"snapshot"`
}

func (s *Server) createRoom(w http.ResponseWriter, r *http.Request) {
	var req createRequest
	if !decode(w, r, &req) {
		return
	}
	providedKey, configuredKey := sha256.Sum256([]byte(req.CreateKey)), sha256.Sum256([]byte(s.cfg.CreateKey))
	if subtle.ConstantTimeCompare(providedKey[:], configuredKey[:]) != 1 {
		writeError(w, http.StatusForbidden, "invalid_create_key", "Create key is invalid")
		return
	}
	if err := validateIdentity(req.Nickname, req.DeviceID); err != nil {
		writeError(w, 400, "invalid_identity", err.Error())
		return
	}
	if req.Media.SiteKey == "" || req.Media.VodID == "" {
		writeError(w, 400, "invalid_media", "siteKey and vodId are required")
		return
	}
	sourceBundle, err := normalizeSourceBundle(req.SourceBundle)
	if err != nil {
		writeError(w, http.StatusBadRequest, "invalid_source_bundle", err.Error())
		return
	}
	customCode := strings.ToUpper(strings.TrimSpace(req.RoomCode))
	if customCode != "" && !validRoomCode(customCode) {
		writeError(w, http.StatusBadRequest, "invalid_room_code", "Room code must contain 6 allowed characters")
		return
	}
	now := s.now()
	attempts := 10
	if customCode != "" {
		attempts = 1
	}
	for attempt := 0; attempt < attempts; attempt++ {
		code := customCode
		if code == "" {
			code = randomCode(roomCodeLength)
		}
		id := "p_" + randomCode(12)
		roomName := "wp_" + strings.ToLower(code) + "_" + strings.ToLower(randomCode(6))
		state := model.PlaybackState{Media: req.Media, Speed: 1}
		if req.Playback != nil {
			state = *req.Playback
			state.Media = req.Media
		}
		state = state.Normalize(now)
		idleSince := int64(0)
		if !state.Playing {
			idleSince = now.UnixMilli()
		}
		room := model.Room{Code: code, LiveKitRoom: roomName, HostID: id, ControllerID: id, Sequence: 1, MediaEpoch: 1, Playback: state, SourceBundle: sourceBundle, CreatedAt: now.UnixMilli(), PlaybackIdleSince: idleSince, ExpiresAt: now.Add(s.cfg.EmptyRoomTTL).UnixMilli()}
		p := model.Participant{ID: id, RoomCode: code, DeviceID: req.DeviceID, Nickname: cleanNickname(req.Nickname), JoinedAt: now.UnixMilli(), LastSeenAt: now.UnixMilli(), Active: true}
		if err := s.rt.CreateRoom(r.Context(), roomName, model.MaxParticipants); err != nil {
			writeError(w, 502, "livekit_error", err.Error())
			return
		}
		if err := s.store.CreateRoom(r.Context(), room, p); err != nil {
			_ = s.rt.DeleteRoom(r.Context(), roomName)
			if store.IsConstraint(err) {
				if customCode != "" {
					writeError(w, http.StatusConflict, "room_code_in_use", "Room code is already in use")
					return
				}
				continue
			}
			writeError(w, 500, "database_error", err.Error())
			return
		}
		response, err := s.buildSession(r.Context(), room, p)
		if err != nil {
			writeError(w, 500, "token_error", err.Error())
			return
		}
		writeJSON(w, http.StatusCreated, response)
		return
	}
	writeError(w, 503, "code_exhausted", "Could not allocate a room code")
}

func (s *Server) joinRoom(w http.ResponseWriter, r *http.Request) {
	code := strings.ToUpper(r.PathValue("code"))
	if !validRoomCode(code) {
		writeError(w, 404, "room_not_found", "Room not found")
		return
	}
	var req joinRequest
	if !decode(w, r, &req) {
		return
	}
	if err := validateIdentity(req.Nickname, req.DeviceID); err != nil {
		writeError(w, 400, "invalid_identity", err.Error())
		return
	}
	room, err := s.store.Room(r.Context(), code)
	if err != nil {
		writeError(w, 404, "room_not_found", "Room not found")
		return
	}
	now := s.now()
	p := model.Participant{ID: "p_" + randomCode(12), RoomCode: code, DeviceID: req.DeviceID, Nickname: cleanNickname(req.Nickname), JoinedAt: now.UnixMilli(), LastSeenAt: now.UnixMilli(), Active: true}
	p, err = s.store.UpsertParticipant(r.Context(), p, model.MaxParticipants)
	if errors.Is(err, store.ErrRoomFull) {
		writeError(w, 409, "room_full", "Room is full")
		return
	}
	if err != nil {
		writeError(w, 500, "database_error", err.Error())
		return
	}
	room, err = s.store.TouchSequence(r.Context(), room.Code)
	if err != nil {
		writeError(w, 500, "database_error", err.Error())
		return
	}
	response, err := s.buildSession(r.Context(), room, p)
	if err != nil {
		writeError(w, 500, "token_error", err.Error())
		return
	}
	s.broadcastRoomEvent(r.Context(), room, "PARTICIPANTS", p.ID, response.Snapshot.Participants)
	writeJSON(w, http.StatusOK, response)
}

func (s *Server) buildSession(ctx context.Context, room model.Room, p model.Participant) (sessionResponse, error) {
	livekitToken, err := s.rt.Token(room.LiveKitRoom, p.ID, p.Nickname, !p.MicBlocked, liveKitTokenTTL)
	if err != nil {
		return sessionResponse{}, err
	}
	sessionToken, err := s.signer.Sign(session.Claims{RoomCode: room.Code, ParticipantID: p.ID, DeviceID: p.DeviceID, ExpiresAt: s.now().Add(s.cfg.SessionTTL).Unix()})
	if err != nil {
		return sessionResponse{}, err
	}
	snapshot, err := s.store.Snapshot(ctx, room.Code)
	return sessionResponse{RoomCode: room.Code, ParticipantID: p.ID, SessionToken: sessionToken, LiveKitURL: s.cfg.LiveKitURL, LiveKitToken: livekitToken, Snapshot: snapshot}, err
}

func (s *Server) snapshot(w http.ResponseWriter, r *http.Request) {
	snap, err := s.store.Snapshot(r.Context(), claims(r).RoomCode)
	if err != nil {
		writeError(w, 404, "room_not_found", "Room not found")
		return
	}
	writeJSON(w, 200, snap)
}

func (s *Server) refresh(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	room, err := s.store.Room(r.Context(), c.RoomCode)
	if err != nil {
		writeError(w, 404, "room_not_found", "Room not found")
		return
	}
	p, _ := s.store.Participant(r.Context(), c.RoomCode, c.ParticipantID)
	response, err := s.buildSession(r.Context(), room, p)
	if err != nil {
		writeError(w, 500, "token_error", err.Error())
		return
	}
	writeJSON(w, 200, response)
}

func (s *Server) heartbeat(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	_ = s.store.Heartbeat(r.Context(), c.RoomCode, c.ParticipantID, s.now().UnixMilli())
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) leave(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	now := s.now().UnixMilli()
	_ = s.store.SetParticipantActive(r.Context(), c.RoomCode, c.ParticipantID, false, now)
	room, _ := s.store.Room(r.Context(), c.RoomCode)
	if room.HostID == c.ParticipantID || room.ControllerID == c.ParticipantID {
		s.transferAfterDisconnect(r.Context(), room)
	}
	room, _ = s.store.ReconcileEmpty(r.Context(), c.RoomCode, now, s.cfg.EmptyRoomTTL)
	room, _ = s.store.TouchSequence(r.Context(), c.RoomCode)
	participants, _ := s.store.Participants(r.Context(), c.RoomCode, true)
	s.broadcastRoomEvent(r.Context(), room, "PARTICIPANTS", c.ParticipantID, participants)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) closeRoom(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	room, err := s.store.Room(r.Context(), c.RoomCode)
	if err != nil {
		writeError(w, 404, "room_not_found", "Room not found")
		return
	}
	if room.HostID != c.ParticipantID {
		writeError(w, 403, "host_required", "Only the host can close the room")
		return
	}
	room, _ = s.store.TouchSequence(r.Context(), room.Code)
	s.broadcastRoomEvent(r.Context(), room, "ROOM_CLOSED", c.ParticipantID, map[string]string{"reason": "host_closed"})
	_ = s.rt.DeleteRoom(r.Context(), room.LiveKitRoom)
	_ = s.store.DeleteRoom(r.Context(), room.Code)
	w.WriteHeader(http.StatusNoContent)
}

type playbackRequest struct {
	Type  string              `json:"type"`
	State model.PlaybackState `json:"state"`
}

func (s *Server) playback(w http.ResponseWriter, r *http.Request) { s.handlePlayback(w, r, true) }
func (s *Server) playbackSnapshot(w http.ResponseWriter, r *http.Request) {
	s.handlePlayback(w, r, false)
}

func (s *Server) handlePlayback(w http.ResponseWriter, r *http.Request, reliable bool) {
	c := claims(r)
	var req playbackRequest
	if !decode(w, r, &req) {
		return
	}
	if reliable && !commandTypes[req.Type] {
		writeError(w, 400, "invalid_command", "Unsupported playback command")
		return
	}
	if !reliable {
		req.Type = "SNAPSHOT"
	}
	state := req.State.Normalize(s.now())
	mediaChanged := req.Type == "LOAD" || req.Type == "CHANGE_EPISODE"
	if mediaChanged && (state.Media.SiteKey == "" || state.Media.VodID == "") {
		writeError(w, 400, "invalid_media", "siteKey and vodId are required")
		return
	}
	room, state, err := s.store.ApplyPlayback(r.Context(), c.RoomCode, c.ParticipantID, state, mediaChanged, reliable)
	if errors.Is(err, store.ErrControlRequired) {
		writeError(w, 403, "controller_required", "Playback control permission is required")
		return
	}
	if errors.Is(err, store.ErrControllerNotActive) {
		writeError(w, 403, "controller_not_active", "Only the active controller can publish playback snapshots")
		return
	}
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, 404, "room_not_found", "Room not found")
		return
	}
	if err != nil {
		writeError(w, 500, "database_error", err.Error())
		return
	}
	envelope, _ := model.NewEnvelope(req.Type, room, c.ParticipantID, state, s.now())
	if err = s.publish(r.Context(), room, envelope, reliable); err != nil {
		writeError(w, 502, "broadcast_error", err.Error())
		return
	}
	writeJSON(w, 200, envelope)
}

type sourcesRequest struct {
	SourceBundle *model.SourceBundle `json:"sourceBundle"`
}

func (s *Server) sources(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	room, err := s.store.Room(r.Context(), c.RoomCode)
	if err != nil {
		writeError(w, http.StatusNotFound, "room_not_found", "Room not found")
		return
	}
	if room.HostID != c.ParticipantID {
		writeError(w, http.StatusForbidden, "host_required", "Only the host can update shared sources")
		return
	}
	var req sourcesRequest
	if !decode(w, r, &req) {
		return
	}
	bundle, err := normalizeSourceBundle(req.SourceBundle)
	if err != nil {
		writeError(w, http.StatusBadRequest, "invalid_source_bundle", err.Error())
		return
	}
	room, err = s.store.SetSourceBundle(r.Context(), room.Code, bundle)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "database_error", err.Error())
		return
	}
	s.broadcastRoomEvent(r.Context(), room, "SOURCE_BUNDLE", c.ParticipantID, bundle)
	writeJSON(w, http.StatusOK, room)
}

type chatRequest struct {
	Text string `json:"text"`
}

func (s *Server) chat(w http.ResponseWriter, r *http.Request) {
	var req chatRequest
	if !decode(w, r, &req) {
		return
	}
	req.Text = strings.TrimSpace(req.Text)
	if req.Text == "" || utf8.RuneCountInString(req.Text) > model.MaxMessageRunes {
		writeError(w, 400, "invalid_message", "Message must contain 1 to 500 characters")
		return
	}
	c := claims(r)
	p, _ := s.store.Participant(r.Context(), c.RoomCode, c.ParticipantID)
	room, _ := s.store.TouchSequence(r.Context(), c.RoomCode)
	m := model.ChatMessage{ID: "m_" + randomCode(16), RoomCode: c.RoomCode, ParticipantID: p.ID, Nickname: p.Nickname, Text: req.Text, CreatedAt: s.now().UnixMilli()}
	if err := s.store.AddMessage(r.Context(), m); err != nil {
		writeError(w, 500, "database_error", err.Error())
		return
	}
	envelope, _ := model.NewEnvelope("CHAT", room, p.ID, m, s.now())
	if err := s.publish(r.Context(), room, envelope, true); err != nil {
		writeError(w, 502, "broadcast_error", err.Error())
		return
	}
	writeJSON(w, 201, m)
}

type targetRequest struct {
	ParticipantID string `json:"participantId"`
	Action        string `json:"action,omitempty"`
}

func (s *Server) controller(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	room, err := s.store.Room(r.Context(), c.RoomCode)
	if err != nil {
		return
	}
	if room.HostID != c.ParticipantID {
		writeError(w, 403, "host_required", "Only the host can transfer control")
		return
	}
	var req targetRequest
	if !decode(w, r, &req) {
		return
	}
	target, err := s.store.Participant(r.Context(), c.RoomCode, req.ParticipantID)
	if err != nil || !target.Active {
		writeError(w, 404, "participant_not_found", "Participant not found")
		return
	}
	room, err = s.store.SetController(r.Context(), room.Code, target.ID)
	if err != nil {
		writeError(w, 500, "database_error", err.Error())
		return
	}
	s.broadcastRoomEvent(r.Context(), room, "AUTHORITY", c.ParticipantID, map[string]string{"hostId": room.HostID, "controllerId": room.ControllerID})
	writeJSON(w, 200, room)
}

func (s *Server) playbackControl(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	room, err := s.store.Room(r.Context(), c.RoomCode)
	if err != nil {
		writeError(w, 404, "room_not_found", "Room not found")
		return
	}
	if room.HostID != c.ParticipantID {
		writeError(w, 403, "host_required", "Only the host can manage playback control")
		return
	}
	targetID := r.PathValue("participantId")
	target, err := s.store.Participant(r.Context(), room.Code, targetID)
	if err != nil || !target.Active {
		writeError(w, 404, "participant_not_found", "Participant not found")
		return
	}
	granted := r.Method == http.MethodPut
	room, err = s.store.SetPlaybackControl(r.Context(), room.Code, target.ID, granted)
	if errors.Is(err, store.ErrHostControlRequired) {
		writeError(w, 400, "host_control_required", "The host always has playback control")
		return
	}
	if err != nil {
		writeError(w, 500, "database_error", err.Error())
		return
	}
	s.broadcastRoomEvent(r.Context(), room, "AUTHORITY", c.ParticipantID, map[string]string{"hostId": room.HostID, "controllerId": room.ControllerID})
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) requestControl(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	p, _ := s.store.Participant(r.Context(), c.RoomCode, c.ParticipantID)
	room, _ := s.store.TouchSequence(r.Context(), c.RoomCode)
	s.broadcastRoomEvent(r.Context(), room, "CONTROL_REQUEST", p.ID, p)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) moderation(w http.ResponseWriter, r *http.Request) {
	c := claims(r)
	room, err := s.store.Room(r.Context(), c.RoomCode)
	if err != nil {
		return
	}
	if room.HostID != c.ParticipantID {
		writeError(w, 403, "host_required", "Only the host can moderate")
		return
	}
	var req targetRequest
	if !decode(w, r, &req) {
		return
	}
	if req.Action == "mute_all" {
		participants, listErr := s.store.Participants(r.Context(), room.Code, true)
		if listErr != nil {
			writeError(w, 500, "database_error", listErr.Error())
			return
		}
		for _, participant := range participants {
			if participant.ID == room.HostID {
				continue
			}
			if setErr := s.store.SetMicBlocked(r.Context(), room.Code, participant.ID, true); setErr != nil {
				writeError(w, 500, "database_error", setErr.Error())
				return
			}
			if setErr := s.rt.SetCanPublish(r.Context(), room.LiveKitRoom, participant.ID, false); setErr != nil {
				writeError(w, 502, "livekit_error", setErr.Error())
				return
			}
		}
		room, _ = s.store.TouchSequence(r.Context(), room.Code)
		participants, _ = s.store.Participants(r.Context(), room.Code, true)
		s.broadcastRoomEvent(r.Context(), room, "PARTICIPANTS", c.ParticipantID, participants)
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if req.ParticipantID == room.HostID {
		writeError(w, 400, "invalid_target", "The host cannot moderate itself")
		return
	}
	p, err := s.store.Participant(r.Context(), room.Code, req.ParticipantID)
	if err != nil || !p.Active {
		writeError(w, 404, "participant_not_found", "Participant not found")
		return
	}
	switch req.Action {
	case "block_mic":
		if err = s.store.SetMicBlocked(r.Context(), room.Code, p.ID, true); err != nil {
			writeError(w, 500, "database_error", err.Error())
			return
		}
		err = s.rt.SetCanPublish(r.Context(), room.LiveKitRoom, p.ID, false)
	case "allow_mic":
		err = s.rt.SetCanPublish(r.Context(), room.LiveKitRoom, p.ID, true)
		if err == nil {
			if dbErr := s.store.SetMicBlocked(r.Context(), room.Code, p.ID, false); dbErr != nil {
				writeError(w, 500, "database_error", dbErr.Error())
				return
			}
		}
	case "kick":
		if err = s.rt.SetCanPublish(r.Context(), room.LiveKitRoom, p.ID, false); err != nil {
			writeError(w, 502, "livekit_error", err.Error())
			return
		}
		wasController := room.ControllerID == p.ID
		if err = s.store.SetParticipantActive(r.Context(), room.Code, p.ID, false, s.now().UnixMilli()); err != nil {
			writeError(w, 500, "database_error", err.Error())
			return
		}
		err = s.rt.Kick(r.Context(), room.LiveKitRoom, p.ID)
		if err == nil && wasController {
			room, _ = s.store.SetController(r.Context(), room.Code, room.HostID)
			s.broadcastRoomEvent(r.Context(), room, "AUTHORITY", c.ParticipantID, map[string]string{"hostId": room.HostID, "controllerId": room.ControllerID})
		}
	default:
		writeError(w, 400, "invalid_action", "Unsupported moderation action")
		return
	}
	if err != nil {
		writeError(w, 502, "livekit_error", err.Error())
		return
	}
	room, _ = s.store.TouchSequence(r.Context(), room.Code)
	participants, _ := s.store.Participants(r.Context(), room.Code, true)
	s.broadcastRoomEvent(r.Context(), room, "PARTICIPANTS", c.ParticipantID, participants)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) publish(ctx context.Context, room model.Room, envelope model.Envelope, reliable bool) error {
	data, err := json.Marshal(envelope)
	if err != nil {
		return err
	}
	return s.rt.Broadcast(ctx, room.LiveKitRoom, topic, data, reliable)
}
func (s *Server) broadcastRoomEvent(ctx context.Context, room model.Room, kind, sender string, payload any) {
	envelope, err := model.NewEnvelope(kind, room, sender, payload, s.now())
	if err == nil {
		_ = s.publish(ctx, room, envelope, true)
	}
}

func (s *Server) cleanupLoop() {
	ticker := time.NewTicker(5 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ticker.C:
			s.cleanup(context.Background())
		case <-s.close:
			return
		}
	}
}
func (s *Server) cleanup(ctx context.Context) {
	now := s.now()
	if err := s.store.MarkStale(ctx, now.Add(-s.cfg.DisconnectTTL).UnixMilli()); err != nil {
		slog.Error("mark stale", "error", err)
		return
	}
	rooms, err := s.store.ActiveRooms(ctx)
	if err != nil {
		return
	}
	for _, room := range rooms {
		s.reconcileAuthority(ctx, room)
		room, _ = s.store.Room(ctx, room.Code)
		room, _ = s.store.ReconcileEmpty(ctx, room.Code, now.UnixMilli(), s.cfg.EmptyRoomTTL)
		if room.EmptySince > 0 && now.UnixMilli() >= room.ExpiresAt {
			_ = s.rt.DeleteRoom(ctx, room.LiveKitRoom)
			_ = s.store.DeleteRoom(ctx, room.Code)
			continue
		}
		idleTTL := s.cfg.PlaybackIdleTTL
		if idleTTL <= 0 {
			idleTTL = 30 * time.Minute
		}
		if room.PlaybackIdleSince > 0 && now.UnixMilli()-room.PlaybackIdleSince >= idleTTL.Milliseconds() {
			s.closePlaybackIdleRoom(ctx, room)
		}
	}
}

func (s *Server) closePlaybackIdleRoom(ctx context.Context, room model.Room) {
	closedRoom, err := s.store.TouchSequence(ctx, room.Code)
	if err != nil {
		slog.Error("increment playback idle close sequence", "room", room.Code, "error", err)
		return
	}
	envelope, err := model.NewEnvelope("ROOM_CLOSED", closedRoom, "", map[string]string{"reason": "playback_idle"}, s.now())
	if err != nil {
		slog.Error("create playback idle close event", "room", room.Code, "error", err)
	} else if err = s.publish(ctx, closedRoom, envelope, true); err != nil {
		slog.Error("broadcast playback idle close", "room", room.Code, "error", err)
	}
	if err = s.rt.DeleteRoom(ctx, closedRoom.LiveKitRoom); err != nil {
		slog.Error("delete idle LiveKit room", "room", room.Code, "error", err)
	}
	if err = s.store.DeleteRoom(ctx, room.Code); err != nil {
		slog.Error("delete playback idle room", "room", room.Code, "error", err)
	}
}

func (s *Server) transferAfterDisconnect(ctx context.Context, room model.Room) {
	s.reconcileAuthority(ctx, room)
}

func (s *Server) reconcileAuthority(ctx context.Context, room model.Room) {
	active, err := s.store.Participants(ctx, room.Code, true)
	if err != nil || len(active) == 0 {
		return
	}
	hostActive, controllerActive := false, false
	for _, p := range active {
		hostActive = hostActive || p.ID == room.HostID
		controllerActive = controllerActive || p.ID == room.ControllerID
	}
	if hostActive && controllerActive {
		return
	}
	hostID, controllerID := room.HostID, room.ControllerID
	if hostActive {
		controllerID = hostID
	} else {
		next := active[0]
		if controllerActive {
			for _, p := range active {
				if p.ID == room.ControllerID {
					next = p
					break
				}
			}
		} else {
			for _, p := range active {
				if p.CanControl {
					next = p
					break
				}
			}
		}
		hostID, controllerID = next.ID, next.ID
	}
	updated, err := s.store.SetAuthority(ctx, room.Code, hostID, controllerID)
	if err == nil {
		s.broadcastRoomEvent(ctx, updated, "AUTHORITY", "", map[string]string{"hostId": hostID, "controllerId": controllerID})
	}
}

func validateIdentity(nickname, deviceID string) error {
	nickname = strings.TrimSpace(nickname)
	if utf8.RuneCountInString(nickname) < 1 || utf8.RuneCountInString(nickname) > 24 {
		return errors.New("nickname must contain 1 to 24 characters")
	}
	if len(deviceID) < 8 || len(deviceID) > 128 {
		return errors.New("deviceId must contain 8 to 128 characters")
	}
	return nil
}
func cleanNickname(value string) string { return strings.TrimSpace(value) }

func normalizeSourceBundle(bundle *model.SourceBundle) (*model.SourceBundle, error) {
	if bundle == nil {
		return nil, nil
	}
	if bundle.Version != model.SourceVersion {
		return nil, errors.New("source bundle version is unsupported")
	}
	normalized := &model.SourceBundle{Version: model.SourceVersion, VodConfigURL: strings.TrimSpace(bundle.VodConfigURL), LiveConfigURL: strings.TrimSpace(bundle.LiveConfigURL)}
	if normalized.VodConfigURL == "" && normalized.LiveConfigURL == "" {
		return nil, nil
	}
	for _, raw := range []string{normalized.VodConfigURL, normalized.LiveConfigURL} {
		if raw == "" {
			continue
		}
		if err := validateSourceURL(raw); err != nil {
			return nil, err
		}
	}
	return normalized, nil
}

func validateSourceURL(raw string) error {
	if len(raw) > maxSourceURLLength {
		return errors.New("source URL is too long")
	}
	parsed, err := url.Parse(raw)
	if err != nil || parsed.Host == "" || parsed.Hostname() == "" {
		return errors.New("source URL must be an absolute HTTP or HTTPS URL")
	}
	if parsed.Scheme != "http" && parsed.Scheme != "https" {
		return errors.New("source URL must use HTTP or HTTPS")
	}
	if parsed.User != nil || parsed.Fragment != "" {
		return errors.New("source URL cannot contain user information or a fragment")
	}
	hostname := strings.ToLower(parsed.Hostname())
	if hostname == "localhost" {
		return errors.New("source URL cannot use localhost or a loopback address")
	}
	if ip := net.ParseIP(hostname); ip != nil && (ip.IsLoopback() || ip.IsUnspecified()) {
		return errors.New("source URL cannot use localhost or a loopback address")
	}
	return nil
}
func validRoomCode(code string) bool {
	if len(code) != roomCodeLength {
		return false
	}
	for _, char := range code {
		if !strings.ContainsRune(roomCodeAlphabet, char) {
			return false
		}
	}
	return true
}

func randomCode(length int) string {
	b := make([]byte, length)
	raw := make([]byte, length)
	if _, err := rand.Read(raw); err != nil {
		panic(err)
	}
	for i := range b {
		b[i] = roomCodeAlphabet[int(raw[i])%len(roomCodeAlphabet)]
	}
	return string(b)
}
func decode(w http.ResponseWriter, r *http.Request, target any) bool {
	dec := json.NewDecoder(r.Body)
	dec.DisallowUnknownFields()
	if err := dec.Decode(target); err != nil {
		writeError(w, 400, "invalid_json", err.Error())
		return false
	}
	var extra any
	if err := dec.Decode(&extra); !errors.Is(err, io.EOF) {
		writeError(w, 400, "invalid_json", "Request body must contain one JSON value")
		return false
	}
	return true
}
func writeJSON(w http.ResponseWriter, status int, value any) {
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
func writeError(w http.ResponseWriter, status int, code, message string) {
	writeJSON(w, status, map[string]any{"error": map[string]string{"code": code, "message": message}})
}

func (s *Server) URLForRoom(code string) string {
	return fmt.Sprintf("picktv://party?server=%s&room=%s", s.cfg.PublicURL, code)
}
