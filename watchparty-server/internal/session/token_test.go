package session

import (
	"testing"
	"time"
)

func TestRoundTripAndExpiry(t *testing.T) {
	signer := New("01234567890123456789012345678901")
	now := time.Unix(1_700_000_000, 0)
	token, err := signer.Sign(Claims{RoomCode:"ABC234", ParticipantID:"p_1", DeviceID:"device-123", ExpiresAt:now.Add(time.Minute).Unix()})
	if err != nil { t.Fatal(err) }
	claims, err := signer.Verify(token, now)
	if err != nil || claims.ParticipantID != "p_1" { t.Fatalf("verify: %#v %v", claims, err) }
	if _, err = signer.Verify(token, now.Add(2*time.Minute)); err != ErrInvalid { t.Fatalf("expected expiry, got %v", err) }
	if _, err = signer.Verify(token+"x", now); err != ErrInvalid { t.Fatalf("expected tamper rejection, got %v", err) }
}
