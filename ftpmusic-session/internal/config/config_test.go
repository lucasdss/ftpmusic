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
