package config

import (
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/library"
)

// Config holds runtime settings for the ftpmusic-session gateway.
type Config struct {
	ListenAddr          string
	NDBaseURL           string
	KVPath              string
	StaticDir           string
	PublicBaseURL       string
	CORSOrigins         string        // raw CSV; parsed by httpserver.ParseCORSOrigins
	IdleTTL             time.Duration // no qualifying activity for this long ends the party
	MaxDuration         time.Duration // hard stop from creation, even while music is playing
	MaxGuests           int           // guests across all live parties; the host does not count
	MaxPartyGuests      int           // guests in one party; the host does not count
	AuthCacheTTL        time.Duration
	SSEHeartbeat        time.Duration
	NodeLeaseTTL        time.Duration
	SearchRatePerM      int
	MusicUploadRoot     string
	UploadMaxBytes      int64
	UploadPipeline      string
	UploadScriptsDir    string
	UploadScriptTimeout time.Duration
}

// Load reads configuration from environment variables with sensible defaults.
// An invalid upload pipeline or script timeout fails startup.
func Load() (Config, error) {
	timeout, err := strictDurationEnv("UPLOAD_SCRIPT_TIMEOUT", 2*time.Minute)
	if err != nil {
		return Config{}, err
	}
	maxBytes, err := uploadMaxBytesEnv()
	if err != nil {
		return Config{}, err
	}
	pipeline := getenv("UPLOAD_PIPELINE", "validate,publish")
	scripts := strings.TrimSpace(os.Getenv("UPLOAD_SCRIPTS_DIR"))
	if _, err := library.ParsePipeline(pipeline, scripts); err != nil {
		return Config{}, err
	}
	return Config{
		ListenAddr:          getenv("LISTEN_ADDR", ":8080"),
		NDBaseURL:           getenv("ND_BASE_URL", "http://127.0.0.1:4533"),
		KVPath:              getenv("KV_PATH", "./data/session.db"),
		StaticDir:           getenv("STATIC_DIR", "./web/party/dist"),
		PublicBaseURL:       getenv("PUBLIC_BASE_URL", "http://127.0.0.1:8080"),
		CORSOrigins:         strings.TrimSpace(os.Getenv("CORS_ORIGINS")),
		IdleTTL:             positiveDurationEnv("PARTY_IDLE_TTL", 30*time.Minute),
		MaxDuration:         positiveDurationEnv("PARTY_MAX_DURATION", 6*time.Hour),
		MaxGuests:           nonNegativeIntEnv("MAX_GUESTS", 24),
		MaxPartyGuests:      nonNegativeIntEnv("PARTY_MAX_GUESTS", 8),
		AuthCacheTTL:        durationEnv("AUTH_CACHE_TTL", 60*time.Second),
		SSEHeartbeat:        durationEnv("SSE_HEARTBEAT", 15*time.Second),
		NodeLeaseTTL:        durationEnv("NODE_LEASE_TTL", 45*time.Second),
		SearchRatePerM:      intEnv("SEARCH_RATE_PER_MIN", 30),
		MusicUploadRoot:     strings.TrimSpace(os.Getenv("MUSIC_UPLOAD_ROOT")),
		UploadMaxBytes:      maxBytes,
		UploadPipeline:      pipeline,
		UploadScriptsDir:    scripts,
		UploadScriptTimeout: timeout,
	}, nil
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

func strictDurationEnv(key string, def time.Duration) (time.Duration, error) {
	v := strings.TrimSpace(os.Getenv(key))
	if v == "" {
		return def, nil
	}
	d, err := time.ParseDuration(v)
	if err != nil || d <= 0 {
		return 0, fmt.Errorf("%s: invalid duration %q", key, v)
	}
	return d, nil
}

func uploadMaxBytesEnv() (int64, error) {
	v := strings.TrimSpace(os.Getenv("UPLOAD_MAX_BYTES"))
	if v == "" {
		return 104857600, nil
	}
	n, err := strconv.ParseInt(v, 10, 64)
	if err != nil || n <= 0 {
		return 0, fmt.Errorf("UPLOAD_MAX_BYTES: invalid %q", v)
	}
	return n, nil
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
