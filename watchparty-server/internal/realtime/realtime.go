package realtime

import (
	"context"
	"time"

	"github.com/livekit/protocol/auth"
	"github.com/livekit/protocol/livekit"
	lksdk "github.com/livekit/server-sdk-go/v2"
)

type Client interface {
	CreateRoom(context.Context, string, int) error
	DeleteRoom(context.Context, string) error
	Token(string, string, string, bool, time.Duration) (string, error)
	Broadcast(context.Context, string, string, []byte, bool) error
	SetCanPublish(context.Context, string, string, bool) error
	Kick(context.Context, string, string) error
}

type LiveKit struct {
	url, key, secret string
	rooms            *lksdk.RoomServiceClient
}

func New(url, key, secret string) *LiveKit {
	return &LiveKit{url: url, key: key, secret: secret, rooms: lksdk.NewRoomServiceClient(url, key, secret)}
}

func (l *LiveKit) CreateRoom(ctx context.Context, name string, max int) error {
	_, err := l.rooms.CreateRoom(ctx, &livekit.CreateRoomRequest{Name: name, MaxParticipants: uint32(max), EmptyTimeout: 600})
	return err
}

func (l *LiveKit) DeleteRoom(ctx context.Context, name string) error {
	_, err := l.rooms.DeleteRoom(ctx, &livekit.DeleteRoomRequest{Room: name})
	return err
}

func (l *LiveKit) Token(room, identity, name string, canPublish bool, validFor time.Duration) (string, error) {
	canPublishData := false
	canSubscribe := true
	grant := &auth.VideoGrant{RoomJoin: true, Room: room, CanPublish: &canPublish, CanSubscribe: &canSubscribe, CanPublishData: &canPublishData}
	grant.SetCanPublishSources([]livekit.TrackSource{livekit.TrackSource_MICROPHONE})
	return auth.NewAccessToken(l.key, l.secret).SetIdentity(identity).SetName(name).SetValidFor(validFor).AddGrant(grant).ToJWT()
}

func (l *LiveKit) Broadcast(ctx context.Context, room, topic string, data []byte, reliable bool) error {
	kind := livekit.DataPacket_LOSSY
	if reliable {
		kind = livekit.DataPacket_RELIABLE
	}
	_, err := l.rooms.SendData(ctx, &livekit.SendDataRequest{Room: room, Data: data, Kind: kind, Topic: &topic})
	return err
}

func (l *LiveKit) SetCanPublish(ctx context.Context, room, identity string, allowed bool) error {
	_, err := l.rooms.UpdateParticipant(ctx, &livekit.UpdateParticipantRequest{
		Room: room, Identity: identity,
		Permission: &livekit.ParticipantPermission{CanSubscribe: true, CanPublish: allowed, CanPublishData: false, CanPublishSources: []livekit.TrackSource{livekit.TrackSource_MICROPHONE}},
	})
	return err
}

func (l *LiveKit) Kick(ctx context.Context, room, identity string) error {
	_, err := l.rooms.RemoveParticipant(ctx, &livekit.RoomParticipantIdentity{Room: room, Identity: identity})
	return err
}
