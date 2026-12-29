package realtime

import (
	"context"
	"fmt"
	"sync"
	"time"
)

type Broadcast struct {
	Room, Topic string
	Data        []byte
	Reliable    bool
}

type Fake struct {
	mu sync.Mutex
	Rooms map[string]bool
	Broadcasts []Broadcast
	Publish map[string]bool
	Kicked []string
}

func NewFake() *Fake { return &Fake{Rooms: map[string]bool{}, Publish: map[string]bool{}} }

func (f *Fake) CreateRoom(_ context.Context, name string, _ int) error {
	f.mu.Lock(); defer f.mu.Unlock()
	if f.Rooms[name] { return fmt.Errorf("room exists") }
	f.Rooms[name] = true
	return nil
}
func (f *Fake) DeleteRoom(_ context.Context, name string) error { f.mu.Lock(); defer f.mu.Unlock(); delete(f.Rooms, name); return nil }
func (f *Fake) Token(room, identity, _ string, _ bool, _ time.Duration) (string, error) { return "test."+room+"."+identity, nil }
func (f *Fake) Broadcast(_ context.Context, room, topic string, data []byte, reliable bool) error {
	f.mu.Lock(); defer f.mu.Unlock(); f.Broadcasts = append(f.Broadcasts, Broadcast{room, topic, append([]byte(nil), data...), reliable}); return nil
}
func (f *Fake) SetCanPublish(_ context.Context, room, identity string, allowed bool) error { f.mu.Lock(); defer f.mu.Unlock(); f.Publish[room+":"+identity] = allowed; return nil }
func (f *Fake) Kick(_ context.Context, room, identity string) error { f.mu.Lock(); defer f.mu.Unlock(); f.Kicked = append(f.Kicked, room+":"+identity); return nil }
