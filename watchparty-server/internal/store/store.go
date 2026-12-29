package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"strings"
	"time"

	_ "modernc.org/sqlite"
	"picktv/watchparty-server/internal/model"
)

var (
	ErrNotFound            = errors.New("not found")
	ErrRoomFull            = errors.New("room full")
	ErrControlRequired     = errors.New("playback control required")
	ErrControllerNotActive = errors.New("controller is not active")
	ErrHostControlRequired = errors.New("host control cannot be revoked")
)

type Store struct{ db *sql.DB }

func Open(path string) (*Store, error) {
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	s := &Store{db: db}
	if err = s.migrate(context.Background()); err != nil {
		db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error { return s.db.Close() }

func (s *Store) migrate(ctx context.Context) error {
	var controllerTableExists int
	if err := s.db.QueryRowContext(ctx, `SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type='table' AND name='playback_controllers')`).Scan(&controllerTableExists); err != nil {
		return err
	}
	_, err := s.db.ExecContext(ctx, `
		PRAGMA journal_mode=WAL;
		PRAGMA foreign_keys=ON;
		CREATE TABLE IF NOT EXISTS rooms (
			code TEXT PRIMARY KEY, livekit_room TEXT NOT NULL UNIQUE, host_id TEXT NOT NULL,
			controller_id TEXT NOT NULL, sequence INTEGER NOT NULL, media_epoch INTEGER NOT NULL,
			playback_json TEXT NOT NULL, source_bundle_json TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL, empty_since INTEGER NOT NULL DEFAULT 0,
			expires_at INTEGER NOT NULL, playback_idle_since INTEGER NOT NULL DEFAULT 0,
			closed INTEGER NOT NULL DEFAULT 0
		);
		CREATE TABLE IF NOT EXISTS participants (
			id TEXT PRIMARY KEY, room_code TEXT NOT NULL REFERENCES rooms(code) ON DELETE CASCADE,
			device_id TEXT NOT NULL, nickname TEXT NOT NULL, joined_at INTEGER NOT NULL,
			last_seen_at INTEGER NOT NULL, active INTEGER NOT NULL, mic_blocked INTEGER NOT NULL DEFAULT 0,
			UNIQUE(room_code, device_id)
		);
		CREATE INDEX IF NOT EXISTS participants_room ON participants(room_code, active, joined_at);
		CREATE TABLE IF NOT EXISTS playback_controllers (
			room_code TEXT NOT NULL REFERENCES rooms(code) ON DELETE CASCADE,
			participant_id TEXT NOT NULL REFERENCES participants(id) ON DELETE CASCADE,
			PRIMARY KEY(room_code, participant_id)
		);
		CREATE INDEX IF NOT EXISTS playback_controllers_room ON playback_controllers(room_code);
		CREATE TABLE IF NOT EXISTS messages (
			id TEXT PRIMARY KEY, room_code TEXT NOT NULL REFERENCES rooms(code) ON DELETE CASCADE,
			participant_id TEXT NOT NULL, nickname TEXT NOT NULL, text TEXT NOT NULL, created_at INTEGER NOT NULL
		);
		CREATE INDEX IF NOT EXISTS messages_room ON messages(room_code, created_at);
	`)
	if err != nil {
		return err
	}
	hasIdleColumn, err := s.hasColumn(ctx, "rooms", "playback_idle_since")
	if err != nil {
		return err
	}
	if !hasIdleColumn {
		if _, err = s.db.ExecContext(ctx, `ALTER TABLE rooms ADD COLUMN playback_idle_since INTEGER NOT NULL DEFAULT 0`); err != nil {
			return err
		}
		if err = s.backfillPlaybackIdle(ctx, time.Now().UnixMilli()); err != nil {
			return err
		}
	}
	hasSourceColumn, err := s.hasColumn(ctx, "rooms", "source_bundle_json")
	if err != nil {
		return err
	}
	if !hasSourceColumn {
		if _, err = s.db.ExecContext(ctx, `ALTER TABLE rooms ADD COLUMN source_bundle_json TEXT NOT NULL DEFAULT ''`); err != nil {
			return err
		}
	}
	if controllerTableExists != 0 {
		return nil
	}
	_, err = s.db.ExecContext(ctx, `INSERT OR IGNORE INTO playback_controllers (room_code, participant_id)
		SELECT r.code, r.controller_id FROM rooms r
		JOIN participants p ON p.room_code=r.code AND p.id=r.controller_id`)
	return err
}

func (s *Store) hasColumn(ctx context.Context, table, column string) (bool, error) {
	rows, err := s.db.QueryContext(ctx, `PRAGMA table_info(`+table+`)`)
	if err != nil {
		return false, err
	}
	defer rows.Close()
	for rows.Next() {
		var cid, notNull, primaryKey int
		var name, columnType string
		var defaultValue any
		if err = rows.Scan(&cid, &name, &columnType, &notNull, &defaultValue, &primaryKey); err != nil {
			return false, err
		}
		if name == column {
			return true, nil
		}
	}
	return false, rows.Err()
}

func (s *Store) backfillPlaybackIdle(ctx context.Context, now int64) error {
	rows, err := s.db.QueryContext(ctx, `SELECT code, playback_json FROM rooms`)
	if err != nil {
		return err
	}
	type update struct {
		code      string
		idleSince int64
	}
	var updates []update
	for rows.Next() {
		var code, playbackJSON string
		if err = rows.Scan(&code, &playbackJSON); err != nil {
			rows.Close()
			return err
		}
		var playback model.PlaybackState
		if err = json.Unmarshal([]byte(playbackJSON), &playback); err != nil {
			rows.Close()
			return err
		}
		idleSince := int64(0)
		if !playback.Playing {
			idleSince = playback.UpdatedAt
			if idleSince <= 0 {
				idleSince = now
			}
		}
		updates = append(updates, update{code, idleSince})
	}
	if err = rows.Close(); err != nil {
		return err
	}
	for _, item := range updates {
		if _, err = s.db.ExecContext(ctx, `UPDATE rooms SET playback_idle_since=? WHERE code=?`, item.idleSince, item.code); err != nil {
			return err
		}
	}
	return nil
}

func marshalPlayback(state model.PlaybackState) (string, error) {
	b, err := json.Marshal(state)
	return string(b), err
}

func marshalSourceBundle(bundle *model.SourceBundle) (string, error) {
	if bundle == nil {
		return "", nil
	}
	b, err := json.Marshal(bundle)
	return string(b), err
}

func scanRoom(scanner interface{ Scan(...any) error }) (model.Room, error) {
	var r model.Room
	var playback, sourceBundle string
	var closed int
	err := scanner.Scan(&r.Code, &r.LiveKitRoom, &r.HostID, &r.ControllerID, &r.Sequence, &r.MediaEpoch,
		&playback, &sourceBundle, &r.CreatedAt, &r.EmptySince, &r.ExpiresAt, &r.PlaybackIdleSince, &closed)
	if errors.Is(err, sql.ErrNoRows) {
		return r, ErrNotFound
	}
	if err != nil {
		return r, err
	}
	r.Closed = closed != 0
	if err = json.Unmarshal([]byte(playback), &r.Playback); err != nil {
		return r, err
	}
	if sourceBundle != "" {
		var bundle model.SourceBundle
		if err = json.Unmarshal([]byte(sourceBundle), &bundle); err != nil {
			return r, err
		}
		r.SourceBundle = &bundle
	}
	return r, nil
}

const roomColumns = `code, livekit_room, host_id, controller_id, sequence, media_epoch, playback_json, source_bundle_json, created_at, empty_since, expires_at, playback_idle_since, closed`

func (s *Store) CreateRoom(ctx context.Context, room model.Room, host model.Participant) error {
	if room.Playback.Playing {
		room.PlaybackIdleSince = 0
	} else if room.PlaybackIdleSince <= 0 {
		room.PlaybackIdleSince = room.Playback.UpdatedAt
		if room.PlaybackIdleSince <= 0 {
			room.PlaybackIdleSince = room.CreatedAt
		}
	}
	playback, err := marshalPlayback(room.Playback)
	if err != nil {
		return err
	}
	sourceBundle, err := marshalSourceBundle(room.SourceBundle)
	if err != nil {
		return err
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	_, err = tx.ExecContext(ctx, `INSERT INTO rooms (`+roomColumns+`) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		room.Code, room.LiveKitRoom, room.HostID, room.ControllerID, room.Sequence, room.MediaEpoch,
		playback, sourceBundle, room.CreatedAt, room.EmptySince, room.ExpiresAt, room.PlaybackIdleSince, boolInt(room.Closed))
	if err != nil {
		return err
	}
	if err = insertParticipant(ctx, tx, host); err != nil {
		return err
	}
	return tx.Commit()
}

func (s *Store) Room(ctx context.Context, code string) (model.Room, error) {
	return scanRoom(s.db.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, code))
}

func (s *Store) ActiveRooms(ctx context.Context) ([]model.Room, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE closed=0`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var result []model.Room
	for rows.Next() {
		r, err := scanRoom(rows)
		if err != nil {
			return nil, err
		}
		result = append(result, r)
	}
	return result, rows.Err()
}

type executor interface {
	ExecContext(context.Context, string, ...any) (sql.Result, error)
}

func insertParticipant(ctx context.Context, exec executor, p model.Participant) error {
	_, err := exec.ExecContext(ctx, `INSERT INTO participants
		(id, room_code, device_id, nickname, joined_at, last_seen_at, active, mic_blocked)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?)`, p.ID, p.RoomCode, p.DeviceID, p.Nickname,
		p.JoinedAt, p.LastSeenAt, boolInt(p.Active), boolInt(p.MicBlocked))
	return err
}

func (s *Store) UpsertParticipant(ctx context.Context, p model.Participant, maxActive int) (model.Participant, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return p, err
	}
	defer tx.Rollback()
	var existing model.Participant
	var active, blocked int
	err = tx.QueryRowContext(ctx, `SELECT id, room_code, device_id, nickname, joined_at, last_seen_at, active, mic_blocked
		FROM participants WHERE room_code=? AND device_id=?`, p.RoomCode, p.DeviceID).Scan(
		&existing.ID, &existing.RoomCode, &existing.DeviceID, &existing.Nickname, &existing.JoinedAt,
		&existing.LastSeenAt, &active, &blocked)
	if err == nil {
		if active == 0 {
			var count int
			if err = tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM participants WHERE room_code=? AND active=1`, p.RoomCode).Scan(&count); err != nil {
				return p, err
			}
			if count >= maxActive {
				return p, ErrRoomFull
			}
		}
		existing.Nickname = p.Nickname
		existing.LastSeenAt = p.LastSeenAt
		existing.Active = true
		existing.MicBlocked = blocked != 0
		_, err = tx.ExecContext(ctx, `UPDATE participants SET nickname=?, last_seen_at=?, active=1 WHERE id=?`, existing.Nickname, existing.LastSeenAt, existing.ID)
		if err != nil {
			return existing, err
		}
		return existing, tx.Commit()
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return p, err
	}
	var count int
	if err = tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM participants WHERE room_code=? AND active=1`, p.RoomCode).Scan(&count); err != nil {
		return p, err
	}
	if count >= maxActive {
		return p, ErrRoomFull
	}
	if err = insertParticipant(ctx, tx, p); err != nil {
		return p, err
	}
	return p, tx.Commit()
}

func (s *Store) Participant(ctx context.Context, roomCode, id string) (model.Participant, error) {
	var p model.Participant
	var active, blocked, canControl int
	err := s.db.QueryRowContext(ctx, `SELECT p.id, p.room_code, p.device_id, p.nickname, p.joined_at, p.last_seen_at,
		p.active, p.mic_blocked, CASE WHEN p.id=r.host_id OR pc.participant_id IS NOT NULL THEN 1 ELSE 0 END
		FROM participants p JOIN rooms r ON r.code=p.room_code
		LEFT JOIN playback_controllers pc ON pc.room_code=p.room_code AND pc.participant_id=p.id
		WHERE p.room_code=? AND p.id=?`, roomCode, id).Scan(
		&p.ID, &p.RoomCode, &p.DeviceID, &p.Nickname, &p.JoinedAt, &p.LastSeenAt, &active, &blocked, &canControl)
	if errors.Is(err, sql.ErrNoRows) {
		return p, ErrNotFound
	}
	p.Active, p.MicBlocked, p.CanControl = active != 0, blocked != 0, canControl != 0
	return p, err
}

func (s *Store) Participants(ctx context.Context, roomCode string, activeOnly bool) ([]model.Participant, error) {
	query := `SELECT p.id, p.room_code, p.device_id, p.nickname, p.joined_at, p.last_seen_at, p.active, p.mic_blocked,
		CASE WHEN p.id=r.host_id OR pc.participant_id IS NOT NULL THEN 1 ELSE 0 END
		FROM participants p JOIN rooms r ON r.code=p.room_code
		LEFT JOIN playback_controllers pc ON pc.room_code=p.room_code AND pc.participant_id=p.id
		WHERE p.room_code=?`
	if activeOnly {
		query += ` AND p.active=1`
	}
	query += ` ORDER BY p.joined_at, p.id`
	rows, err := s.db.QueryContext(ctx, query, roomCode)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make([]model.Participant, 0)
	for rows.Next() {
		var p model.Participant
		var active, blocked, canControl int
		if err = rows.Scan(&p.ID, &p.RoomCode, &p.DeviceID, &p.Nickname, &p.JoinedAt, &p.LastSeenAt, &active, &blocked, &canControl); err != nil {
			return nil, err
		}
		p.Active, p.MicBlocked, p.CanControl = active != 0, blocked != 0, canControl != 0
		result = append(result, p)
	}
	return result, rows.Err()
}

func (s *Store) Heartbeat(ctx context.Context, roomCode, id string, now int64) error {
	res, err := s.db.ExecContext(ctx, `UPDATE participants SET active=1, last_seen_at=? WHERE room_code=? AND id=?`, now, roomCode, id)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	_, err = s.db.ExecContext(ctx, `UPDATE rooms SET empty_since=0, expires_at=? WHERE code=?`, now+int64(10*time.Minute/time.Millisecond), roomCode)
	return err
}

func (s *Store) SetParticipantActive(ctx context.Context, roomCode, id string, active bool, now int64) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `UPDATE participants SET active=?, last_seen_at=? WHERE room_code=? AND id=?`, boolInt(active), now, roomCode, id); err != nil {
		return err
	}
	if !active {
		if _, err = tx.ExecContext(ctx, `DELETE FROM playback_controllers WHERE room_code=? AND participant_id=?`, roomCode, id); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s *Store) MarkStale(ctx context.Context, before int64) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `DELETE FROM playback_controllers WHERE participant_id IN
		(SELECT id FROM participants WHERE active=1 AND last_seen_at<?)`, before); err != nil {
		return err
	}
	if _, err = tx.ExecContext(ctx, `UPDATE participants SET active=0 WHERE active=1 AND last_seen_at<?`, before); err != nil {
		return err
	}
	return tx.Commit()
}

func (s *Store) SetMicBlocked(ctx context.Context, roomCode, id string, blocked bool) error {
	_, err := s.db.ExecContext(ctx, `UPDATE participants SET mic_blocked=? WHERE room_code=? AND id=?`, boolInt(blocked), roomCode, id)
	return err
}

func (s *Store) SetAuthority(ctx context.Context, roomCode, hostID, controllerID string) (model.Room, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.Room{}, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `INSERT OR IGNORE INTO playback_controllers (room_code, participant_id) VALUES (?, ?)`, roomCode, controllerID); err != nil {
		return model.Room{}, err
	}
	if _, err = tx.ExecContext(ctx, `UPDATE rooms SET host_id=?, controller_id=?, sequence=sequence+1 WHERE code=?`, hostID, controllerID, roomCode); err != nil {
		return model.Room{}, err
	}
	room, err := scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, err
	}
	return room, tx.Commit()
}

func (s *Store) SetController(ctx context.Context, roomCode, controllerID string) (model.Room, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.Room{}, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `INSERT OR IGNORE INTO playback_controllers (room_code, participant_id) VALUES (?, ?)`, roomCode, controllerID); err != nil {
		return model.Room{}, err
	}
	if _, err = tx.ExecContext(ctx, `UPDATE rooms SET controller_id=?, sequence=sequence+1 WHERE code=?`, controllerID, roomCode); err != nil {
		return model.Room{}, err
	}
	room, err := scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, err
	}
	return room, tx.Commit()
}

func (s *Store) SetPlaybackControl(ctx context.Context, roomCode, participantID string, granted bool) (model.Room, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.Room{}, err
	}
	defer tx.Rollback()
	room, err := scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, err
	}
	if !granted && participantID == room.HostID {
		return room, ErrHostControlRequired
	}
	var result sql.Result
	if granted {
		result, err = tx.ExecContext(ctx, `INSERT OR IGNORE INTO playback_controllers (room_code, participant_id) VALUES (?, ?)`, roomCode, participantID)
	} else {
		result, err = tx.ExecContext(ctx, `DELETE FROM playback_controllers WHERE room_code=? AND participant_id=?`, roomCode, participantID)
	}
	if err != nil {
		return room, err
	}
	changed, _ := result.RowsAffected()
	controllerID := room.ControllerID
	if !granted && participantID == controllerID {
		controllerID = room.HostID
	}
	if changed == 0 && controllerID == room.ControllerID {
		return room, tx.Commit()
	}
	if _, err = tx.ExecContext(ctx, `UPDATE rooms SET controller_id=?, sequence=sequence+1 WHERE code=?`, controllerID, roomCode); err != nil {
		return room, err
	}
	room, err = scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, err
	}
	return room, tx.Commit()
}

func (s *Store) ApplyPlayback(ctx context.Context, roomCode, participantID string, state model.PlaybackState, mediaChanged, reliable bool) (model.Room, model.PlaybackState, error) {
	epochDelta := 0
	if mediaChanged {
		epochDelta = 1
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.Room{}, state, err
	}
	defer tx.Rollback()
	room, err := scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, state, err
	}
	if reliable {
		var allowed int
		err = tx.QueryRowContext(ctx, `SELECT EXISTS(SELECT 1 FROM participants p
			LEFT JOIN playback_controllers pc ON pc.room_code=p.room_code AND pc.participant_id=p.id
			WHERE p.room_code=? AND p.id=? AND p.active=1 AND (p.id=? OR pc.participant_id IS NOT NULL))`,
			roomCode, participantID, room.HostID).Scan(&allowed)
		if err != nil {
			return room, state, err
		}
		if allowed == 0 {
			return room, state, ErrControlRequired
		}
		room.ControllerID = participantID
	} else if room.ControllerID != participantID {
		return room, state, ErrControllerNotActive
	}
	if !mediaChanged {
		state.Media = room.Playback.Media
	}
	idleSince := room.PlaybackIdleSince
	if state.Playing {
		idleSince = 0
	} else if room.Playback.Playing || idleSince <= 0 {
		idleSince = state.UpdatedAt
	}
	playback, err := marshalPlayback(state)
	if err != nil {
		return room, state, err
	}
	if _, err = tx.ExecContext(ctx, `UPDATE rooms SET playback_json=?, playback_idle_since=?, controller_id=?, sequence=sequence+1, media_epoch=media_epoch+? WHERE code=?`, playback, idleSince, room.ControllerID, epochDelta, roomCode); err != nil {
		return model.Room{}, state, err
	}
	room, err = scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, state, err
	}
	return room, state, tx.Commit()
}

func (s *Store) TouchSequence(ctx context.Context, roomCode string) (model.Room, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.Room{}, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `UPDATE rooms SET sequence=sequence+1 WHERE code=?`, roomCode); err != nil {
		return model.Room{}, err
	}
	room, err := scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, err
	}
	return room, tx.Commit()
}

func (s *Store) SetSourceBundle(ctx context.Context, roomCode string, bundle *model.SourceBundle) (model.Room, error) {
	encoded, err := marshalSourceBundle(bundle)
	if err != nil {
		return model.Room{}, err
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.Room{}, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `UPDATE rooms SET source_bundle_json=?, sequence=sequence+1 WHERE code=? AND closed=0`, encoded, roomCode); err != nil {
		return model.Room{}, err
	}
	room, err := scanRoom(tx.QueryRowContext(ctx, `SELECT `+roomColumns+` FROM rooms WHERE code=? AND closed=0`, roomCode))
	if err != nil {
		return room, err
	}
	return room, tx.Commit()
}

func (s *Store) Snapshot(ctx context.Context, code string) (model.Snapshot, error) {
	r, err := s.Room(ctx, code)
	if err != nil {
		return model.Snapshot{}, err
	}
	participants, err := s.Participants(ctx, code, true)
	if err != nil {
		return model.Snapshot{}, err
	}
	messages, err := s.Messages(ctx, code)
	return model.Snapshot{Room: r, Participants: participants, Messages: messages}, err
}

func (s *Store) AddMessage(ctx context.Context, m model.ChatMessage) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `INSERT INTO messages (id, room_code, participant_id, nickname, text, created_at) VALUES (?, ?, ?, ?, ?, ?)`,
		m.ID, m.RoomCode, m.ParticipantID, m.Nickname, m.Text, m.CreatedAt); err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `DELETE FROM messages WHERE room_code=? AND id NOT IN
		(SELECT id FROM messages WHERE room_code=? ORDER BY created_at DESC, id DESC LIMIT ?)`, m.RoomCode, m.RoomCode, model.MaxMessages)
	if err != nil {
		return err
	}
	return tx.Commit()
}

func (s *Store) Messages(ctx context.Context, roomCode string) ([]model.ChatMessage, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT id, room_code, participant_id, nickname, text, created_at FROM messages WHERE room_code=? ORDER BY created_at, id`, roomCode)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make([]model.ChatMessage, 0)
	for rows.Next() {
		var m model.ChatMessage
		if err = rows.Scan(&m.ID, &m.RoomCode, &m.ParticipantID, &m.Nickname, &m.Text, &m.CreatedAt); err != nil {
			return nil, err
		}
		result = append(result, m)
	}
	return result, rows.Err()
}

func (s *Store) DeleteRoom(ctx context.Context, code string) error {
	res, err := s.db.ExecContext(ctx, `DELETE FROM rooms WHERE code=?`, code)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

func (s *Store) ReconcileEmpty(ctx context.Context, roomCode string, now int64, ttl time.Duration) (model.Room, error) {
	var count int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM participants WHERE room_code=? AND active=1`, roomCode).Scan(&count); err != nil {
		return model.Room{}, err
	}
	if count > 0 {
		_, _ = s.db.ExecContext(ctx, `UPDATE rooms SET empty_since=0, expires_at=? WHERE code=?`, now+ttl.Milliseconds(), roomCode)
	} else {
		_, _ = s.db.ExecContext(ctx, `UPDATE rooms SET empty_since=CASE WHEN empty_since=0 THEN ? ELSE empty_since END,
			expires_at=CASE WHEN empty_since=0 THEN ? ELSE expires_at END WHERE code=?`, now, now+ttl.Milliseconds(), roomCode)
	}
	return s.Room(ctx, roomCode)
}

func (s *Store) DebugCounts(ctx context.Context, code string) (int, int, error) {
	var participants, messages int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM participants WHERE room_code=?`, code).Scan(&participants); err != nil {
		return 0, 0, err
	}
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM messages WHERE room_code=?`, code).Scan(&messages); err != nil {
		return 0, 0, err
	}
	return participants, messages, nil
}

func boolInt(v bool) int {
	if v {
		return 1
	}
	return 0
}

func IsConstraint(err error) bool {
	return err != nil && strings.Contains(strings.ToLower(err.Error()), "constraint")
}
