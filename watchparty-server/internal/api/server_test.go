package api

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"picktv/watchparty-server/internal/model"
	"picktv/watchparty-server/internal/realtime"
	"picktv/watchparty-server/internal/store"
)

type testApp struct {
	server *Server
	db     *store.Store
	rt     *realtime.Fake
	now    time.Time
}

func newTestApp(t *testing.T) *testApp {
	t.Helper()
	db, err := store.Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = db.Close() })
	cfg := Config{PublicURL: "https://party.example.com", LiveKitURL: "wss://livekit.example.com", LiveKitAPIURL: "http://livekit:7880", LiveKitKey: "key", LiveKitSecret: "secret", CreateKey: "create-secret", SessionSecret: "01234567890123456789012345678901", SessionTTL: time.Hour, EmptyRoomTTL: 10 * time.Minute, PlaybackIdleTTL: 30 * time.Minute, DisconnectTTL: 30 * time.Second}
	a := &testApp{db: db, rt: realtime.NewFake(), now: time.Unix(1_700_000_000, 0)}
	a.server = New(cfg, db, a.rt)
	a.server.now = func() time.Time { return a.now }
	return a
}

func request(t *testing.T, h http.Handler, method, path, token string, body any) (int, map[string]any) {
	t.Helper()
	var raw []byte
	if body != nil {
		raw, _ = json.Marshal(body)
	}
	req := httptest.NewRequest(method, path, bytes.NewReader(raw))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	res := httptest.NewRecorder()
	h.ServeHTTP(res, req)
	var decoded map[string]any
	if res.Body.Len() > 0 {
		_ = json.Unmarshal(res.Body.Bytes(), &decoded)
	}
	return res.Code, decoded
}

func create(t *testing.T, a *testApp) (string, string, string) {
	status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", map[string]any{"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host", "media": map[string]any{"siteKey": "site", "vodId": "vod", "vodName": "Movie", "episodeIndex": 0}})
	if status != 201 {
		t.Fatalf("create status %d: %v", status, out)
	}
	return out["roomCode"].(string), out["participantId"].(string), out["sessionToken"].(string)
}

func join(t *testing.T, a *testApp, code string, index int) (int, map[string]any) {
	return request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/join", "", map[string]any{"nickname": fmt.Sprintf("Guest %d", index), "deviceID": fmt.Sprintf("device-%08d", index)})
}

func createStoredRoom(t *testing.T, a *testApp, code string) {
	t.Helper()
	now := a.now.UnixMilli()
	room := model.Room{Code: code, LiveKitRoom: "wp_code_test", HostID: "p_host", ControllerID: "p_host", Sequence: 1, MediaEpoch: 1,
		Playback:  model.PlaybackState{Media: model.MediaDescriptor{SiteKey: "site", VodID: "vod"}, Speed: 1, UpdatedAt: now},
		CreatedAt: now, ExpiresAt: a.now.Add(10 * time.Minute).UnixMilli()}
	host := model.Participant{ID: "p_host", RoomCode: code, DeviceID: "device-host", Nickname: "Host", JoinedAt: now, LastSeenAt: now, Active: true}
	if err := a.rt.CreateRoom(context.Background(), room.LiveKitRoom, model.MaxParticipants); err != nil {
		t.Fatal(err)
	}
	if err := a.db.CreateRoom(context.Background(), room, host); err != nil {
		t.Fatal(err)
	}
}

func TestRoomCodeAlphabet(t *testing.T) {
	for _, code := range []string{"A10B0C", "ABC234", "ZZZ999"} {
		if !validRoomCode(code) {
			t.Errorf("valid code rejected: %s", code)
		}
	}
	for _, code := range []string{"ABI010", "ABO010", "ABC-10", "ABC10", "ABC1000", "abc010"} {
		if validRoomCode(code) {
			t.Errorf("invalid code accepted: %s", code)
		}
	}
}

func TestCreateUsesCustomRoomCode(t *testing.T) {
	a := newTestApp(t)
	body := map[string]any{"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host", "roomCode": "a10b0c", "media": map[string]any{"siteKey": "site", "vodId": "vod"}}
	status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", body)
	if status != http.StatusCreated || out["roomCode"] != "A10B0C" {
		t.Fatalf("custom create status %d: %v", status, out)
	}
	room, err := a.db.Room(context.Background(), "A10B0C")
	if err != nil || room.Code != "A10B0C" {
		t.Fatalf("custom room was not persisted: %#v, %v", room, err)
	}
	if status, _ := join(t, a, "a10b0c", 1); status != http.StatusOK {
		t.Fatalf("custom room join status %d", status)
	}

	status, out = request(t, a.server.Handler(), "POST", "/v1/rooms", "", map[string]any{"createKey": "create-secret", "nickname": "Other", "deviceID": "device-other", "roomCode": "A10B0C", "media": map[string]any{"siteKey": "site", "vodId": "vod"}})
	if status != http.StatusConflict || out["error"].(map[string]any)["code"] != "room_code_in_use" {
		t.Fatalf("duplicate custom code status %d: %v", status, out)
	}
	if len(a.rt.Rooms) != 1 {
		t.Fatalf("duplicate custom code left a realtime room: %v", a.rt.Rooms)
	}
}

func TestCreateRoomCodeValidation(t *testing.T) {
	for _, code := range []string{"ABI010", "ABO010", "ABC-10", "ABC10", "ABC1000"} {
		a := newTestApp(t)
		status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", map[string]any{"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host", "roomCode": code, "media": map[string]any{"siteKey": "site", "vodId": "vod"}})
		if status != http.StatusBadRequest || out["error"].(map[string]any)["code"] != "invalid_room_code" {
			t.Errorf("invalid code %q returned %d: %v", code, status, out)
		}
	}

	for _, code := range []string{"", "   "} {
		a := newTestApp(t)
		status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", map[string]any{"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host", "roomCode": code, "media": map[string]any{"siteKey": "site", "vodId": "vod"}})
		if status != http.StatusCreated || !validRoomCode(out["roomCode"].(string)) {
			t.Errorf("empty code should use random code, returned %d: %v", status, out)
		}
	}
}

func TestCreatePersistsSharedSources(t *testing.T) {
	a := newTestApp(t)
	body := map[string]any{
		"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host",
		"media":        map[string]any{"siteKey": "site", "vodId": "vod"},
		"sourceBundle": map[string]any{"version": 1, "vodConfigUrl": "https://source.example/vod.json?token=secret", "liveConfigUrl": "http://192.168.1.8/live.m3u"},
	}
	status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", body)
	if status != http.StatusCreated {
		t.Fatalf("create with sources status %d: %v", status, out)
	}
	room := out["snapshot"].(map[string]any)["room"].(map[string]any)
	bundle := room["sourceBundle"].(map[string]any)
	if bundle["vodConfigUrl"] != "https://source.example/vod.json?token=secret" || bundle["liveConfigUrl"] != "http://192.168.1.8/live.m3u" {
		t.Fatalf("unexpected source bundle: %#v", bundle)
	}
	stored, err := a.db.Room(context.Background(), out["roomCode"].(string))
	if err != nil || stored.SourceBundle == nil || stored.SourceBundle.VodConfigURL != "https://source.example/vod.json?token=secret" {
		t.Fatalf("source bundle was not persisted: %#v, %v", stored.SourceBundle, err)
	}
}

func TestSharedSourceValidation(t *testing.T) {
	invalid := []string{
		"file:///sdcard/config.json",
		"assets://config.json",
		"http://localhost/config.json",
		"http://127.0.0.1/config.json",
		"http://0.0.0.0/config.json",
		"https://user:pass@example.com/config.json",
		"https://example.com/config.json#fragment",
	}
	for _, sourceURL := range invalid {
		a := newTestApp(t)
		body := map[string]any{
			"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host",
			"media":        map[string]any{"siteKey": "site", "vodId": "vod"},
			"sourceBundle": map[string]any{"version": 1, "vodConfigUrl": sourceURL},
		}
		status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", body)
		if status != http.StatusBadRequest || out["error"].(map[string]any)["code"] != "invalid_source_bundle" {
			t.Errorf("invalid source %q returned %d: %v", sourceURL, status, out)
		}
	}
}

func TestOnlyHostCanUpdateSharedSources(t *testing.T) {
	a := newTestApp(t)
	code, _, hostToken := create(t, a)
	status, joined := join(t, a, code, 1)
	if status != http.StatusOK {
		t.Fatalf("join status %d: %v", status, joined)
	}
	guestToken := joined["sessionToken"].(string)
	body := map[string]any{"sourceBundle": map[string]any{"version": 1, "vodConfigUrl": "https://source.example/new.json"}}
	status, out := request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/sources", guestToken, body)
	if status != http.StatusForbidden || out["error"].(map[string]any)["code"] != "host_required" {
		t.Fatalf("guest source update status %d: %v", status, out)
	}
	status, out = request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/sources", hostToken, body)
	if status != http.StatusOK {
		t.Fatalf("host source update status %d: %v", status, out)
	}
	room := out
	if room["sourceBundle"].(map[string]any)["vodConfigUrl"] != "https://source.example/new.json" {
		t.Fatalf("updated room missing source: %v", out)
	}
	status, out = request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/sources", hostToken, map[string]any{"sourceBundle": nil})
	if status != http.StatusOK {
		t.Fatalf("clear source status %d: %v", status, out)
	}
	if _, present := out["sourceBundle"]; present {
		t.Fatalf("cleared source still present: %v", out)
	}
	if len(a.rt.Broadcasts) < 2 {
		t.Fatalf("source updates were not broadcast: %#v", a.rt.Broadcasts)
	}
}

func TestConcurrentCustomRoomCodeOnlyCreatesOneRoom(t *testing.T) {
	a := newTestApp(t)
	statuses := make(chan int, 2)
	var wait sync.WaitGroup
	for i := 0; i < 2; i++ {
		wait.Add(1)
		go func(index int) {
			defer wait.Done()
			body := map[string]any{"createKey": "create-secret", "nickname": "Host", "deviceID": fmt.Sprintf("device-%08d", index), "roomCode": "A10B0C", "media": map[string]any{"siteKey": "site", "vodId": "vod"}}
			status, _ := request(t, a.server.Handler(), "POST", "/v1/rooms", "", body)
			statuses <- status
		}(i)
	}
	wait.Wait()
	close(statuses)
	created, conflicted := 0, 0
	for status := range statuses {
		if status == http.StatusCreated {
			created++
		} else if status == http.StatusConflict {
			conflicted++
		}
	}
	if created != 1 || conflicted != 1 || len(a.rt.Rooms) != 1 {
		t.Fatalf("unexpected concurrent custom code results: created=%d conflicted=%d rooms=%v", created, conflicted, a.rt.Rooms)
	}
}

func TestJoinAndSnapshotRoomCodeContainingZeroAndOne(t *testing.T) {
	a := newTestApp(t)
	const code = "A10B0C"
	createStoredRoom(t, a, code)
	status, joined := join(t, a, strings.ToLower(code), 1)
	if status != http.StatusOK || joined["roomCode"] != code {
		t.Fatalf("join status %d: %v", status, joined)
	}
	status, snapshot := request(t, a.server.Handler(), "GET", "/v1/rooms/"+strings.ToLower(code), joined["sessionToken"].(string), nil)
	if status != http.StatusOK {
		t.Fatalf("snapshot status %d: %v", status, snapshot)
	}
	room, ok := snapshot["room"].(map[string]any)
	if !ok || room["code"] != code {
		t.Fatalf("unexpected snapshot: %v", snapshot)
	}
}

func TestCreatePreservesInitialPlayback(t *testing.T) {
	a := newTestApp(t)
	status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", map[string]any{"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host", "media": map[string]any{"siteKey": "site", "vodId": "vod", "vodName": "Movie", "episodeIndex": 0}, "playback": map[string]any{"media": map[string]any{"siteKey": "untrusted", "vodId": "other"}, "positionMs": 42000, "durationMs": 90000, "playing": true, "speed": 1.25}})
	if status != 201 {
		t.Fatalf("create status %d: %v", status, out)
	}
	code := out["roomCode"].(string)
	room, err := a.db.Room(context.Background(), code)
	if err != nil {
		t.Fatal(err)
	}
	if room.Playback.PositionMs != 42000 || !room.Playback.Playing || room.Playback.Speed != 1.25 {
		t.Fatalf("initial playback %#v", room.Playback)
	}
	if room.Playback.Media.SiteKey != "site" || room.Playback.Media.VodID != "vod" {
		t.Fatalf("media was not authoritative: %#v", room.Playback.Media)
	}
}

func TestCreateReturnsEmptyMessageArray(t *testing.T) {
	a := newTestApp(t)
	status, out := request(t, a.server.Handler(), "POST", "/v1/rooms", "", map[string]any{"createKey": "create-secret", "nickname": "Host", "deviceID": "device-host", "media": map[string]any{"siteKey": "site", "vodId": "vod"}})
	if status != 201 {
		t.Fatalf("create status %d: %v", status, out)
	}
	snapshot, ok := out["snapshot"].(map[string]any)
	if !ok {
		t.Fatalf("snapshot missing: %v", out)
	}
	messages, ok := snapshot["messages"].([]any)
	if !ok || len(messages) != 0 {
		t.Fatalf("messages must be an empty array: %#v", snapshot["messages"])
	}
	participants, ok := snapshot["participants"].([]any)
	if !ok || len(participants) != 1 {
		t.Fatalf("participants must contain host: %#v", snapshot["participants"])
	}
}

func TestCreateJoinAuthorityAndPlayback(t *testing.T) {
	a := newTestApp(t)
	code, hostID, hostToken := create(t, a)
	status, guest := join(t, a, code, 1)
	if status != 200 {
		t.Fatalf("join %d %v", status, guest)
	}
	guestID, guestToken := guest["participantId"].(string), guest["sessionToken"].(string)
	state := map[string]any{"positionMs": 1000, "durationMs": 10000, "playing": true, "speed": 1}
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/playback", guestToken, map[string]any{"type": "PLAY", "state": state})
	if status != 403 {
		t.Fatalf("guest playback status %d", status)
	}
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/controller", hostToken, map[string]any{"participantId": guestID})
	if status != 200 {
		t.Fatalf("transfer status %d", status)
	}
	status, out := request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/playback", guestToken, map[string]any{"type": "PLAY", "state": state})
	if status != 200 {
		t.Fatalf("controller playback %d %v", status, out)
	}
	room, err := a.db.Room(context.Background(), code)
	if err != nil {
		t.Fatal(err)
	}
	if room.ControllerID != guestID || room.HostID != hostID || room.Playback.PositionMs != 1000 {
		t.Fatalf("unexpected room %#v", room)
	}
}

func TestMultiplePlaybackControllersAndActiveSnapshots(t *testing.T) {
	a := newTestApp(t)
	code, hostID, hostToken := create(t, a)
	_, first := join(t, a, code, 1)
	_, second := join(t, a, code, 2)
	firstID, firstToken := first["participantId"].(string), first["sessionToken"].(string)
	secondID, secondToken := second["participantId"].(string), second["sessionToken"].(string)

	status, _ := request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/controllers/"+firstID, hostToken, map[string]any{})
	if status != http.StatusNoContent {
		t.Fatalf("grant first status %d", status)
	}
	room, _ := a.db.Room(context.Background(), code)
	sequenceAfterGrant := room.Sequence
	status, _ = request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/controllers/"+firstID, hostToken, map[string]any{})
	room, _ = a.db.Room(context.Background(), code)
	if status != http.StatusNoContent || room.Sequence != sequenceAfterGrant {
		t.Fatalf("idempotent grant status=%d sequence=%d want=%d", status, room.Sequence, sequenceAfterGrant)
	}
	status, _ = request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/controllers/"+secondID, hostToken, map[string]any{})
	if status != http.StatusNoContent {
		t.Fatalf("grant second status %d", status)
	}

	state := func(position int) map[string]any {
		return map[string]any{"positionMs": position, "durationMs": 10000, "playing": true, "speed": 1}
	}
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/playback", firstToken, map[string]any{"type": "PLAY", "state": state(1000)})
	if status != http.StatusOK {
		t.Fatalf("first controller playback status %d", status)
	}
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/playback", secondToken, map[string]any{"type": "SEEK", "state": state(2000)})
	if status != http.StatusOK {
		t.Fatalf("second controller playback status %d", status)
	}
	status, out := request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/snapshot", firstToken, map[string]any{"state": state(9000)})
	if status != http.StatusForbidden || out["error"].(map[string]any)["code"] != "controller_not_active" {
		t.Fatalf("inactive snapshot status %d: %v", status, out)
	}
	room, _ = a.db.Room(context.Background(), code)
	if room.ControllerID != secondID || room.Playback.PositionMs != 2000 {
		t.Fatalf("inactive snapshot changed authority: %#v", room)
	}

	status, _ = request(t, a.server.Handler(), "DELETE", "/v1/rooms/"+code+"/controllers/"+secondID, hostToken, nil)
	if status != http.StatusNoContent {
		t.Fatalf("revoke active controller status %d", status)
	}
	room, _ = a.db.Room(context.Background(), code)
	if room.ControllerID != hostID {
		t.Fatalf("revoke did not return active controller to host: %#v", room)
	}
	status, out = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/playback", secondToken, map[string]any{"type": "PAUSE", "state": state(2500)})
	if status != http.StatusForbidden || out["error"].(map[string]any)["code"] != "controller_required" {
		t.Fatalf("revoked playback status %d: %v", status, out)
	}
	status, out = request(t, a.server.Handler(), "DELETE", "/v1/rooms/"+code+"/controllers/"+hostID, hostToken, nil)
	if status != http.StatusBadRequest || out["error"].(map[string]any)["code"] != "host_control_required" {
		t.Fatalf("host revoke status %d: %v", status, out)
	}
}

func TestOnlyHostCanGrantPlaybackControlAndLeaveClearsGrant(t *testing.T) {
	a := newTestApp(t)
	code, _, hostToken := create(t, a)
	_, first := join(t, a, code, 1)
	_, second := join(t, a, code, 2)
	firstID, firstToken := first["participantId"].(string), first["sessionToken"].(string)
	secondID := second["participantId"].(string)

	status, _ := request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/controllers/"+secondID, firstToken, map[string]any{})
	if status != http.StatusForbidden {
		t.Fatalf("non-host grant status %d", status)
	}
	status, _ = request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/controllers/"+firstID, hostToken, map[string]any{})
	if status != http.StatusNoContent {
		t.Fatalf("host grant status %d", status)
	}
	p, _ := a.db.Participant(context.Background(), code, firstID)
	if !p.CanControl {
		t.Fatal("granted participant is not marked as controller")
	}
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/leave", firstToken, nil)
	if status != http.StatusNoContent {
		t.Fatalf("leave status %d", status)
	}
	status, rejoined := join(t, a, code, 1)
	if status != http.StatusOK || rejoined["participantId"] != firstID {
		t.Fatalf("rejoin status %d: %v", status, rejoined)
	}
	snapshot := rejoined["snapshot"].(map[string]any)
	participants := snapshot["participants"].([]any)
	for _, item := range participants {
		participant := item.(map[string]any)
		if participant["id"] == firstID && participant["canControl"] == true {
			t.Fatal("playback control survived an explicit leave")
		}
	}
}

func TestCapacityAndChatRetention(t *testing.T) {
	a := newTestApp(t)
	code, _, hostToken := create(t, a)
	for i := 1; i < model.MaxParticipants; i++ {
		status, out := join(t, a, code, i)
		if status != 200 {
			t.Fatalf("join %d: %d %v", i, status, out)
		}
	}
	status, _ := join(t, a, code, model.MaxParticipants)
	if status != 409 {
		t.Fatalf("51st status %d", status)
	}
	for i := 0; i < model.MaxMessages+3; i++ {
		status, out := request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/chat", hostToken, map[string]any{"text": fmt.Sprintf("message %d", i)})
		if status != 201 {
			t.Fatalf("chat %d: %d %v", i, status, out)
		}
	}
	messages, err := a.db.Messages(context.Background(), code)
	if err != nil {
		t.Fatal(err)
	}
	if len(messages) != model.MaxMessages {
		t.Fatalf("messages %d", len(messages))
	}
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/chat", hostToken, map[string]any{"text": string(bytes.Repeat([]byte("a"), 501))})
	if status != 400 {
		t.Fatalf("long chat status %d", status)
	}
}

func TestHostDisconnectTransferAndExpiry(t *testing.T) {
	a := newTestApp(t)
	ctx := context.Background()
	code, _, hostToken := create(t, a)
	status, guest := join(t, a, code, 1)
	if status != 200 {
		t.Fatal(status)
	}
	guestID := guest["participantId"].(string)
	a.now = a.now.Add(31 * time.Second)
	_ = a.db.Heartbeat(ctx, code, guestID, a.now.UnixMilli())
	a.server.cleanup(ctx)
	room, err := a.db.Room(ctx, code)
	if err != nil {
		t.Fatal(err)
	}
	if room.HostID != guestID || room.ControllerID != guestID {
		t.Fatalf("not transferred %#v", room)
	}
	_, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/leave", guest["sessionToken"].(string), nil)
	a.now = a.now.Add(10*time.Minute + time.Second)
	a.server.cleanup(ctx)
	if _, err = a.db.Room(ctx, code); err != store.ErrNotFound {
		t.Fatalf("room remains: %v", err)
	}
	_ = hostToken
}

func TestPlaybackIdleRoomClosesAtThirtyMinutes(t *testing.T) {
	a := newTestApp(t)
	ctx := context.Background()
	code, hostID, _ := create(t, a)
	room, err := a.db.Room(ctx, code)
	if err != nil || room.PlaybackIdleSince != a.now.UnixMilli() {
		t.Fatalf("initial idle timer %#v, %v", room, err)
	}
	a.now = a.now.Add(29*time.Minute + 59*time.Second)
	if err = a.db.Heartbeat(ctx, code, hostID, a.now.UnixMilli()); err != nil {
		t.Fatal(err)
	}
	a.server.cleanup(ctx)
	if _, err = a.db.Room(ctx, code); err != nil {
		t.Fatalf("room closed before deadline: %v", err)
	}
	a.now = a.now.Add(time.Second)
	if err = a.db.Heartbeat(ctx, code, hostID, a.now.UnixMilli()); err != nil {
		t.Fatal(err)
	}
	a.server.cleanup(ctx)
	if _, err = a.db.Room(ctx, code); err != store.ErrNotFound {
		t.Fatalf("idle room remains: %v", err)
	}
	if len(a.rt.Broadcasts) == 0 {
		t.Fatal("ROOM_CLOSED was not broadcast")
	}
	var envelope model.Envelope
	if err = json.Unmarshal(a.rt.Broadcasts[len(a.rt.Broadcasts)-1].Data, &envelope); err != nil {
		t.Fatal(err)
	}
	var payload map[string]string
	if err = json.Unmarshal(envelope.Payload, &payload); err != nil {
		t.Fatal(err)
	}
	if envelope.Type != "ROOM_CLOSED" || payload["reason"] != "playback_idle" {
		t.Fatalf("unexpected close event %#v, %#v", envelope, payload)
	}
	participants, messages, err := a.db.DebugCounts(ctx, code)
	if err != nil || participants != 0 || messages != 0 {
		t.Fatalf("associated data remains: participants=%d messages=%d err=%v", participants, messages, err)
	}
}

func TestCreateKeyAndModeration(t *testing.T) {
	a := newTestApp(t)
	status, _ := request(t, a.server.Handler(), "POST", "/v1/rooms", "", map[string]any{"createKey": "bad", "nickname": "Host", "deviceID": "device-host", "media": map[string]any{"siteKey": "s", "vodId": "v"}})
	if status != 403 {
		t.Fatalf("bad key status %d", status)
	}
	code, _, hostToken := create(t, a)
	_, guest := join(t, a, code, 1)
	guestID := guest["participantId"].(string)
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/moderation", hostToken, map[string]any{"participantId": guestID, "action": "block_mic"})
	if status != 204 {
		t.Fatalf("moderation status %d", status)
	}
	p, _ := a.db.Participant(context.Background(), code, guestID)
	if !p.MicBlocked {
		t.Fatal("mic not blocked")
	}
	_, guest2 := join(t, a, code, 2)
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/moderation", hostToken, map[string]any{"action": "mute_all"})
	if status != 204 {
		t.Fatalf("mute all status %d", status)
	}
	p, _ = a.db.Participant(context.Background(), code, guest2["participantId"].(string))
	if !p.MicBlocked {
		t.Fatal("second guest mic not blocked")
	}
}

func TestControllerDisconnectReturnsControlToActiveHost(t *testing.T) {
	a := newTestApp(t)
	code, hostID, hostToken := create(t, a)
	_, guest := join(t, a, code, 1)
	guestID := guest["participantId"].(string)
	status, _ := request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/controller", hostToken, map[string]any{"participantId": guestID})
	if status != 200 {
		t.Fatal(status)
	}
	_, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/leave", guest["sessionToken"].(string), nil)
	room, err := a.db.Room(context.Background(), code)
	if err != nil {
		t.Fatal(err)
	}
	if room.HostID != hostID || room.ControllerID != hostID {
		t.Fatalf("authority not returned to host: %#v", room)
	}
}

func TestRefreshAndKick(t *testing.T) {
	a := newTestApp(t)
	code, _, hostToken := create(t, a)
	_, guest := join(t, a, code, 1)
	guestID := guest["participantId"].(string)
	status, refreshed := request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/refresh", guest["sessionToken"].(string), map[string]any{})
	if status != 200 || refreshed["sessionToken"] == nil || refreshed["livekitToken"] == nil {
		t.Fatalf("refresh %d %v", status, refreshed)
	}
	room, err := a.db.Room(context.Background(), code)
	if err != nil {
		t.Fatal(err)
	}
	status, _ = request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/moderation", hostToken, map[string]any{"participantId": guestID, "action": "kick"})
	if status != 204 {
		t.Fatalf("kick %d", status)
	}
	allowed, updated := a.rt.Publish[room.LiveKitRoom+":"+guestID]
	if !updated || allowed {
		t.Fatal("kicked participant publish permission was not revoked")
	}
	status, _ = request(t, a.server.Handler(), "GET", "/v1/rooms/"+code, guest["sessionToken"].(string), nil)
	if status != 401 {
		t.Fatalf("kicked session status %d", status)
	}
}

func TestConcurrentPlaybackSequencesAreUnique(t *testing.T) {
	a := newTestApp(t)
	code, _, hostToken := create(t, a)
	_, guest := join(t, a, code, 1)
	guestID, guestToken := guest["participantId"].(string), guest["sessionToken"].(string)
	status, _ := request(t, a.server.Handler(), "PUT", "/v1/rooms/"+code+"/controllers/"+guestID, hostToken, map[string]any{})
	if status != http.StatusNoContent {
		t.Fatalf("grant guest status %d", status)
	}
	tokens := []string{hostToken, guestToken}
	const count = 12
	var wait sync.WaitGroup
	wait.Add(count)
	for i := 0; i < count; i++ {
		go func(position int) {
			defer wait.Done()
			status, _ := request(t, a.server.Handler(), "POST", "/v1/rooms/"+code+"/playback", tokens[position%len(tokens)], map[string]any{"type": "SEEK", "state": map[string]any{"positionMs": position, "speed": 1}})
			if status != 200 {
				t.Errorf("playback status %d", status)
			}
		}(i)
	}
	wait.Wait()
	seen := map[int64]bool{}
	for _, broadcast := range a.rt.Broadcasts {
		var envelope model.Envelope
		if json.Unmarshal(broadcast.Data, &envelope) == nil && envelope.Type == "SEEK" {
			if seen[envelope.Sequence] {
				t.Fatalf("duplicate sequence %d", envelope.Sequence)
			}
			seen[envelope.Sequence] = true
		}
	}
	if len(seen) != count {
		t.Fatalf("got %d playback broadcasts", len(seen))
	}
}

func TestConcurrentJoinNeverExceedsCapacity(t *testing.T) {
	a := newTestApp(t)
	code, _, _ := create(t, a)
	const attempts = 60
	var accepted atomic.Int32
	var wait sync.WaitGroup
	wait.Add(attempts)
	for i := 0; i < attempts; i++ {
		go func(index int) {
			defer wait.Done()
			status, _ := join(t, a, code, index+1)
			if status == 200 {
				accepted.Add(1)
			} else if status != 409 {
				t.Errorf("join status %d", status)
			}
		}(i)
	}
	wait.Wait()
	if accepted.Load() != model.MaxParticipants-1 {
		t.Fatalf("accepted %d guests", accepted.Load())
	}
	participants, err := a.db.Participants(context.Background(), code, true)
	if err != nil {
		t.Fatal(err)
	}
	if len(participants) != model.MaxParticipants {
		t.Fatalf("active participants %d", len(participants))
	}
}
