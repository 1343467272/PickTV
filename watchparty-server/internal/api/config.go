package api

import (
	"errors"
	"os"
	"strconv"
	"strings"
	"time"
)

type Config struct {
	ListenAddr      string
	PublicURL       string
	LiveKitURL      string
	LiveKitAPIURL   string
	LiveKitKey      string
	LiveKitSecret   string
	CreateKey       string
	SessionSecret   string
	DatabasePath    string
	SessionTTL      time.Duration
	EmptyRoomTTL    time.Duration
	PlaybackIdleTTL time.Duration
	DisconnectTTL   time.Duration
	TrustProxy      bool
}

func ConfigFromEnv() (Config, error) {
	c := Config{
		ListenAddr: env("LISTEN_ADDR", ":8080"), PublicURL: strings.TrimRight(os.Getenv("PUBLIC_URL"), "/"),
		LiveKitURL: os.Getenv("LIVEKIT_URL"), LiveKitAPIURL: os.Getenv("LIVEKIT_API_URL"),
		LiveKitKey: os.Getenv("LIVEKIT_API_KEY"), LiveKitSecret: os.Getenv("LIVEKIT_API_SECRET"),
		CreateKey: os.Getenv("CREATE_KEY"), SessionSecret: os.Getenv("SESSION_SECRET"),
		DatabasePath: env("DATABASE_PATH", "/data/watchparty.db"), SessionTTL: 2 * time.Hour,
		EmptyRoomTTL: 10 * time.Minute, PlaybackIdleTTL: 30 * time.Minute, DisconnectTTL: 30 * time.Second,
	}
	c.TrustProxy, _ = strconv.ParseBool(env("TRUST_PROXY", "false"))
	if c.LiveKitAPIURL == "" {
		c.LiveKitAPIURL = c.LiveKitURL
	}
	if c.PublicURL == "" || c.LiveKitURL == "" || c.LiveKitKey == "" || c.LiveKitSecret == "" || c.CreateKey == "" || len(c.SessionSecret) < 32 {
		return c, errors.New("PUBLIC_URL, LIVEKIT_URL, LIVEKIT_API_KEY, LIVEKIT_API_SECRET, CREATE_KEY and a 32+ character SESSION_SECRET are required")
	}
	return c, nil
}

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}
