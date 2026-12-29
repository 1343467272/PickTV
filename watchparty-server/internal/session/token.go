package session

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"strings"
	"time"
)

var ErrInvalid = errors.New("invalid or expired session")

type Claims struct {
	RoomCode     string `json:"room"`
	ParticipantID string `json:"participant"`
	DeviceID     string `json:"device"`
	ExpiresAt    int64  `json:"exp"`
}

type Signer struct{ secret []byte }

func New(secret string) Signer { return Signer{secret: []byte(secret)} }

func (s Signer) Sign(claims Claims) (string, error) {
	header, _ := json.Marshal(map[string]string{"alg": "HS256", "typ": "JWT"})
	payload, err := json.Marshal(claims)
	if err != nil {
		return "", err
	}
	unsigned := encode(header) + "." + encode(payload)
	return unsigned + "." + encode(s.mac(unsigned)), nil
}

func (s Signer) Verify(token string, now time.Time) (Claims, error) {
	var claims Claims
	parts := strings.Split(token, ".")
	if len(parts) != 3 || !hmac.Equal([]byte(parts[2]), []byte(encode(s.mac(parts[0]+"."+parts[1])))) {
		return claims, ErrInvalid
	}
	payload, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil || json.Unmarshal(payload, &claims) != nil || claims.ExpiresAt <= now.Unix() || claims.RoomCode == "" || claims.ParticipantID == "" {
		return Claims{}, ErrInvalid
	}
	return claims, nil
}

func (s Signer) mac(text string) []byte {
	h := hmac.New(sha256.New, s.secret)
	_, _ = h.Write([]byte(text))
	return h.Sum(nil)
}

func encode(data []byte) string { return base64.RawURLEncoding.EncodeToString(data) }
