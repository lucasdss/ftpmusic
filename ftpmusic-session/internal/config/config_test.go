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

	cfg := Load()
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

	cfg := Load()
	if cfg.IdleTTL != 45*time.Minute || cfg.MaxDuration != 2*time.Hour {
		t.Fatalf("idle=%s duration=%s", cfg.IdleTTL, cfg.MaxDuration)
	}
	if cfg.MaxGuests != 10 || cfg.MaxPartyGuests != 3 {
		t.Fatalf("guests global=%d party=%d", cfg.MaxGuests, cfg.MaxPartyGuests)
	}
}
