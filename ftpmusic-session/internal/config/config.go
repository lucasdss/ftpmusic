package config

import (
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/cloud"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/library"
)

// Config holds runtime settings for the ftpmusic-session gateway.
type Config struct {
	ListenAddr          string
	NDBaseURL           string
	KVPath              string
	StaticDir           string
	LibraryStaticDir    string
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
	JoinRatePerM        int // Join/Resolve attempt budget per key per minute; <=0 disables
	MaxQueue            int // party queue length cap (ApplyQueue add + seed)
	PartySessionLimit   int // live parties per HostUser; <=0 disables
	MusicUploadRoot     string
	UploadMaxBytes      int64
	UploadPipeline      string
	UploadScriptsDir    string
	UploadScriptTimeout time.Duration
	LibraryPairTTL      time.Duration
	LibrarySessionIdle  time.Duration
	LibrarySessionMax   time.Duration
	LibrarySessionLimit int
	CloudTokenKey       []byte
	GoogleDriveClientID string
	GoogleDriveSecret   string
	OneDriveClientID    string
	OneDriveSecret      string
}

// CloudEnabled reports whether cloud ingest can run.
func (c Config) CloudEnabled() bool {
	if strings.TrimSpace(c.MusicUploadRoot) == "" || len(c.CloudTokenKey) != 32 {
		return false
	}
	return (c.GoogleDriveClientID != "" && c.GoogleDriveSecret != "") ||
		(c.OneDriveClientID != "" && c.OneDriveSecret != "")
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
	pairTTL, err := strictDurationEnv("LIBRARY_PAIR_TTL", 3*time.Minute)
	if err != nil {
		return Config{}, err
	}
	sessIdle, err := strictDurationEnv("LIBRARY_SESSION_IDLE", 15*time.Minute)
	if err != nil {
		return Config{}, err
	}
	sessMax, err := strictDurationEnv("LIBRARY_SESSION_MAX", 6*time.Hour)
	if err != nil {
		return Config{}, err
	}
	limit, err := strictPositiveIntEnv("LIBRARY_SESSION_LIMIT", 8)
	if err != nil {
		return Config{}, err
	}
	googleID := strings.TrimSpace(os.Getenv("GOOGLE_DRIVE_CLIENT_ID"))
	googleSecret := strings.TrimSpace(os.Getenv("GOOGLE_DRIVE_CLIENT_SECRET"))
	oneID := strings.TrimSpace(os.Getenv("ONEDRIVE_CLIENT_ID"))
	oneSecret := strings.TrimSpace(os.Getenv("ONEDRIVE_CLIENT_SECRET"))
	if (googleID == "") != (googleSecret == "") {
		return Config{}, fmt.Errorf("GOOGLE_DRIVE_CLIENT_ID and GOOGLE_DRIVE_CLIENT_SECRET must both be set")
	}
	if (oneID == "") != (oneSecret == "") {
		return Config{}, fmt.Errorf("ONEDRIVE_CLIENT_ID and ONEDRIVE_CLIENT_SECRET must both be set")
	}
	var cloudKey []byte
	if googleID != "" || oneID != "" {
		key, err := cloud.ParseKey(os.Getenv("CLOUD_TOKEN_KEY"))
		if err != nil {
			return Config{}, fmt.Errorf("CLOUD_TOKEN_KEY: %w", err)
		}
		cloudKey = key
	}
	return Config{
		ListenAddr:          getenv("LISTEN_ADDR", ":8080"),
		NDBaseURL:           getenv("ND_BASE_URL", "http://127.0.0.1:4533"),
		KVPath:              getenv("KV_PATH", "./data/session.db"),
		StaticDir:           getenv("STATIC_DIR", "./web/party/dist"),
		LibraryStaticDir:    getenv("LIBRARY_STATIC_DIR", "./web/library/dist"),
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
		JoinRatePerM:        intEnv("JOIN_RATE_PER_MIN", 20),
		MaxQueue:            nonNegativeIntEnv("PARTY_MAX_QUEUE", 200),
		PartySessionLimit:   nonNegativeIntEnv("PARTY_SESSION_LIMIT", 8),
		MusicUploadRoot:     strings.TrimSpace(os.Getenv("MUSIC_UPLOAD_ROOT")),
		UploadMaxBytes:      maxBytes,
		UploadPipeline:      pipeline,
		UploadScriptsDir:    scripts,
		UploadScriptTimeout: timeout,
		LibraryPairTTL:      pairTTL,
		LibrarySessionIdle:  sessIdle,
		LibrarySessionMax:   sessMax,
		LibrarySessionLimit: limit,
		CloudTokenKey:       cloudKey,
		GoogleDriveClientID: googleID,
		GoogleDriveSecret:   googleSecret,
		OneDriveClientID:    oneID,
		OneDriveSecret:      oneSecret,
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

func strictPositiveIntEnv(key string, def int) (int, error) {
	v := strings.TrimSpace(os.Getenv(key))
	if v == "" {
		return def, nil
	}
	n, err := strconv.Atoi(v)
	if err != nil || n <= 0 {
		return 0, fmt.Errorf("%s: invalid %q", key, v)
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
