package config

import (
	"os"
	"strconv"
	"strings"
	"time"
)

// Config holds runtime settings for the ftpmusic-session gateway.
type Config struct {
	ListenAddr     string
	NDBaseURL      string
	KVPath         string
	StaticDir      string
	PublicBaseURL  string
	CORSOrigins    string        // raw CSV; parsed by httpserver.ParseCORSOrigins
	IdleTTL        time.Duration // no qualifying activity for this long ends the party
	MaxDuration    time.Duration // hard stop from creation, even while music is playing
	MaxGuests      int           // guests across all live parties; the host does not count
	MaxPartyGuests int           // guests in one party; the host does not count
	AuthCacheTTL   time.Duration
	SSEHeartbeat   time.Duration
	NodeLeaseTTL   time.Duration
	SearchRatePerM int
}

// Load reads configuration from environment variables with sensible defaults.
func Load() Config {
	return Config{
		ListenAddr:     getenv("LISTEN_ADDR", ":8080"),
		NDBaseURL:      getenv("ND_BASE_URL", "http://127.0.0.1:4533"),
		KVPath:         getenv("KV_PATH", "./data/session.db"),
		StaticDir:      getenv("STATIC_DIR", "./web/party/dist"),
		PublicBaseURL:  getenv("PUBLIC_BASE_URL", "http://127.0.0.1:8080"),
		CORSOrigins:    strings.TrimSpace(os.Getenv("CORS_ORIGINS")),
		IdleTTL:        positiveDurationEnv("PARTY_IDLE_TTL", 30*time.Minute),
		MaxDuration:    positiveDurationEnv("PARTY_MAX_DURATION", 6*time.Hour),
		MaxGuests:      nonNegativeIntEnv("MAX_GUESTS", 24),
		MaxPartyGuests: nonNegativeIntEnv("PARTY_MAX_GUESTS", 8),
		AuthCacheTTL:   durationEnv("AUTH_CACHE_TTL", 60*time.Second),
		SSEHeartbeat:   durationEnv("SSE_HEARTBEAT", 15*time.Second),
		NodeLeaseTTL:   durationEnv("NODE_LEASE_TTL", 45*time.Second),
		SearchRatePerM: intEnv("SEARCH_RATE_PER_MIN", 30),
	}
}

func getenv(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}

func durationEnv(key string, def time.Duration) time.Duration {
	v := os.Getenv(key)
	if v == "" {
		return def
	}
	d, err := time.ParseDuration(v)
	if err != nil {
		return def
	}
	return d
}

func positiveDurationEnv(key string, def time.Duration) time.Duration {
	d := durationEnv(key, def)
	if d <= 0 {
		return def
	}
	return d
}

func nonNegativeIntEnv(key string, def int) int {
	v := os.Getenv(key)
	if v == "" {
		return def
	}
	n, err := strconv.Atoi(v)
	if err != nil || n < 0 {
		return def
	}
	return n
}

func intEnv(key string, def int) int {
	v := os.Getenv(key)
	if v == "" {
		return def
	}
	n, err := strconv.Atoi(v)
	if err != nil {
		return def
	}
	return n
}
