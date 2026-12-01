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
	CORSOrigins    string // raw CSV; parsed by httpserver.ParseCORSOrigins
	IdleTTL        time.Duration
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
		IdleTTL:        durationEnv("PARTY_IDLE_TTL", 4*time.Hour),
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
