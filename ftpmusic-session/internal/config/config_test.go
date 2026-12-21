package config

import (
	"testing"
	"time"
)

func TestLoadPartyLimitDefaults(t *testing.T) {
	t.Setenv("PARTY_IDLE_TTL", "")
	t.Setenv("PARTY_MAX_DURATION", "")
	t.Setenv("MAX_GUESTS", "")
	t.Setenv("PARTY_MAX_GUESTS", "")
	t.Setenv("JOIN_RATE_PER_MIN", "")
	t.Setenv("PARTY_MAX_QUEUE", "")
	t.Setenv("PARTY_SESSION_LIMIT", "")

	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.IdleTTL != 30*time.Minute {
		t.Fatalf("idle=%s", cfg.IdleTTL)
	}
	if cfg.MaxDuration != 6*time.Hour {
		t.Fatalf("duration=%s", cfg.MaxDuration)
	}
	if cfg.MaxGuests != 24 || cfg.MaxPartyGuests != 8 {
		t.Fatalf("guests global=%d party=%d", cfg.MaxGuests, cfg.MaxPartyGuests)
	}
	if cfg.JoinRatePerM != 20 || cfg.MaxQueue != 200 || cfg.PartySessionLimit != 8 {
		t.Fatalf("join=%d queue=%d sessions=%d", cfg.JoinRatePerM, cfg.MaxQueue, cfg.PartySessionLimit)
	}
}

func TestLoadPartyLimitsFromEnv(t *testing.T) {
	t.Setenv("PARTY_IDLE_TTL", "45m")
	t.Setenv("PARTY_MAX_DURATION", "2h")
	t.Setenv("MAX_GUESTS", "10")
	t.Setenv("PARTY_MAX_GUESTS", "3")

	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.IdleTTL != 45*time.Minute || cfg.MaxDuration != 2*time.Hour {
		t.Fatalf("idle=%s duration=%s", cfg.IdleTTL, cfg.MaxDuration)
	}
	if cfg.MaxGuests != 10 || cfg.MaxPartyGuests != 3 {
		t.Fatalf("guests global=%d party=%d", cfg.MaxGuests, cfg.MaxPartyGuests)
	}
}

func TestLoadLibraryPairDefaults(t *testing.T) {
	t.Setenv("LIBRARY_PAIR_TTL", "")
	t.Setenv("LIBRARY_SESSION_IDLE", "")
	t.Setenv("LIBRARY_SESSION_MAX", "")
	t.Setenv("LIBRARY_SESSION_LIMIT", "")
	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.LibraryPairTTL != 3*time.Minute || cfg.LibrarySessionIdle != 15*time.Minute || cfg.LibrarySessionMax != 6*time.Hour {
		t.Fatalf("ttl idle max %s %s %s", cfg.LibraryPairTTL, cfg.LibrarySessionIdle, cfg.LibrarySessionMax)
	}
	if cfg.LibrarySessionLimit != 8 {
		t.Fatalf("limit %d", cfg.LibrarySessionLimit)
	}
}

func TestLoadRejectsBadLibraryLimit(t *testing.T) {
	t.Setenv("LIBRARY_SESSION_LIMIT", "0")
	if _, err := Load(); err == nil {
		t.Fatal("expected error")
	}
}

func TestLoadLibraryStaticDirDefault(t *testing.T) {
	t.Setenv("LIBRARY_STATIC_DIR", "")
	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.LibraryStaticDir != "./web/library/dist" {
		t.Fatalf("library static %q", cfg.LibraryStaticDir)
	}
}

func TestLoadLibraryStaticDirFromEnv(t *testing.T) {
	t.Setenv("LIBRARY_STATIC_DIR", "/app/web/library/dist")
	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.LibraryStaticDir != "/app/web/library/dist" {
		t.Fatalf("library static %q", cfg.LibraryStaticDir)
	}
}

func TestLoadUploadDefaults(t *testing.T) {
	t.Setenv("MUSIC_UPLOAD_ROOT", "")
	t.Setenv("UPLOAD_MAX_BYTES", "")
	t.Setenv("UPLOAD_PIPELINE", "")
	t.Setenv("UPLOAD_SCRIPTS_DIR", "")
	t.Setenv("UPLOAD_SCRIPT_TIMEOUT", "")

	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.MusicUploadRoot != "" {
		t.Fatalf("root %q", cfg.MusicUploadRoot)
	}
	if cfg.UploadMaxBytes != 104857600 {
		t.Fatalf("max %d", cfg.UploadMaxBytes)
	}
	if cfg.UploadPipeline != "validate,publish" {
		t.Fatalf("pipeline %q", cfg.UploadPipeline)
	}
	if cfg.UploadScriptTimeout != 2*time.Minute {
		t.Fatalf("timeout %s", cfg.UploadScriptTimeout)
	}
}

func TestLoadRejectsBadUploadTimeout(t *testing.T) {
	t.Setenv("UPLOAD_SCRIPT_TIMEOUT", "nope")
	if _, err := Load(); err == nil {
		t.Fatal("expected error")
	}
}

func TestLoadCloudRequiresUploadRoot(t *testing.T) {
	t.Setenv("MUSIC_UPLOAD_ROOT", "")
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "gid")
	t.Setenv("GOOGLE_DRIVE_CLIENT_SECRET", "gsecret")
	t.Setenv("ONEDRIVE_CLIENT_ID", "")
	t.Setenv("ONEDRIVE_CLIENT_SECRET", "")
	t.Setenv("CLOUD_TOKEN_KEY", stringsRepeatHex())
	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.CloudEnabled() {
		t.Fatal("cloud enabled without music root")
	}
}

func TestLoadCloudOffByDefault(t *testing.T) {
	t.Setenv("MUSIC_UPLOAD_ROOT", "")
	t.Setenv("CLOUD_TOKEN_KEY", "")
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "")
	t.Setenv("GOOGLE_DRIVE_CLIENT_SECRET", "")
	t.Setenv("ONEDRIVE_CLIENT_ID", "")
	t.Setenv("ONEDRIVE_CLIENT_SECRET", "")
	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if cfg.CloudEnabled() {
		t.Fatal("cloud enabled by default")
	}
}

func TestLoadCloudPartialClientFails(t *testing.T) {
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "gid")
	t.Setenv("GOOGLE_DRIVE_CLIENT_SECRET", "")
	t.Setenv("CLOUD_TOKEN_KEY", stringsRepeatHex())
	if _, err := Load(); err == nil {
		t.Fatal("partial google client accepted")
	}
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "")
	t.Setenv("ONEDRIVE_CLIENT_ID", "oid")
	t.Setenv("ONEDRIVE_CLIENT_SECRET", "")
	if _, err := Load(); err == nil {
		t.Fatal("partial onedrive client accepted")
	}
}

func TestLoadCloudMissingKeyFails(t *testing.T) {
	t.Setenv("MUSIC_UPLOAD_ROOT", "/music")
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "gid")
	t.Setenv("GOOGLE_DRIVE_CLIENT_SECRET", "gsecret")
	t.Setenv("ONEDRIVE_CLIENT_ID", "")
	t.Setenv("ONEDRIVE_CLIENT_SECRET", "")
	t.Setenv("CLOUD_TOKEN_KEY", "")
	if _, err := Load(); err == nil {
		t.Fatal("missing cloud key accepted")
	}
}

func TestLoadCloudRejectsShortKey(t *testing.T) {
	t.Setenv("MUSIC_UPLOAD_ROOT", "/music")
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "gid")
	t.Setenv("GOOGLE_DRIVE_CLIENT_SECRET", "gsecret")
	t.Setenv("CLOUD_TOKEN_KEY", "abcd")
	if _, err := Load(); err == nil {
		t.Fatal("short cloud key accepted")
	}
}

func TestLoadCloudEnabled(t *testing.T) {
	t.Setenv("MUSIC_UPLOAD_ROOT", "/music")
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "gid")
	t.Setenv("GOOGLE_DRIVE_CLIENT_SECRET", "gsecret")
	t.Setenv("ONEDRIVE_CLIENT_ID", "")
	t.Setenv("ONEDRIVE_CLIENT_SECRET", "")
	t.Setenv("CLOUD_TOKEN_KEY", stringsRepeatHex())
	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if !cfg.CloudEnabled() || len(cfg.CloudTokenKey) != 32 {
		t.Fatalf("cloud %+v", cfg.CloudEnabled())
	}
}

func TestLoadCloudOneDriveOnly(t *testing.T) {
	t.Setenv("MUSIC_UPLOAD_ROOT", "/music")
	t.Setenv("GOOGLE_DRIVE_CLIENT_ID", "")
	t.Setenv("GOOGLE_DRIVE_CLIENT_SECRET", "")
	t.Setenv("ONEDRIVE_CLIENT_ID", "oid")
	t.Setenv("ONEDRIVE_CLIENT_SECRET", "osecret")
	t.Setenv("CLOUD_TOKEN_KEY", stringsRepeatHex())
	cfg, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	if !cfg.CloudEnabled() || cfg.OneDriveClientID != "oid" || cfg.GoogleDriveClientID != "" {
		t.Fatalf("onedrive only %+v", cfg.CloudEnabled())
	}
}

func stringsRepeatHex() string {
	return "abababababababababababababababababababababababababababababababab"
}

func TestLoadRejectsBadPipeline(t *testing.T) {
	t.Setenv("UPLOAD_SCRIPT_TIMEOUT", "")
	t.Setenv("UPLOAD_SCRIPTS_DIR", "")
	for _, spec := range []string{"publish,validate", "validate,nope,publish"} {
		t.Setenv("UPLOAD_PIPELINE", spec)
		if _, err := Load(); err == nil {
			t.Fatalf("accepted %s", spec)
		}
	}
}
