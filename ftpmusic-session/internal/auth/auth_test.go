package auth

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
)

func TestValidatorCacheCapAndOnePerUser(t *testing.T) {
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"subsonic-response":{"status":"ok"}}`))
	}))
	t.Cleanup(nd.Close)
	gw, err := proxy.New(nd.URL)
	if err != nil {
		t.Fatal(err)
	}
	v := NewValidator(gw, time.Minute)
	for i := 0; i < 5; i++ {
		user := "u" + string(rune('a'+i))
		if _, err := v.Validate(SubsonicCreds{User: user, Password: "p"}); err != nil {
			t.Fatal(err)
		}
	}
	// Same user, new password hash → still one entry for that username.
	if _, err := v.Validate(SubsonicCreds{User: "ua", Password: "p2"}); err != nil {
		t.Fatal(err)
	}
	v.mu.Lock()
	nUA := 0
	for _, e := range v.ok {
		if e.Username == "ua" {
			nUA++
		}
	}
	total := len(v.ok)
	v.mu.Unlock()
	if nUA != 1 {
		t.Fatalf("ua entries=%d", nUA)
	}
	if total > 5 {
		t.Fatalf("cache grew without bound: %d", total)
	}
	_ = http.StatusOK
}

func TestHashAndCheckPIN(t *testing.T) {
	hash, err := HashPIN("1234")
	if err != nil {
		t.Fatal(err)
	}
	if hash == "" {
		t.Fatal("expected hash")
	}
	if !CheckPIN("1234", hash) {
		t.Fatal("pin should match")
	}
	if CheckPIN("9999", hash) {
		t.Fatal("wrong pin should fail")
	}
	empty, err := HashPIN("")
	if err != nil || empty != "" {
		t.Fatalf("empty pin hash=%q err=%v", empty, err)
	}
	if !CheckPIN("", "") {
		t.Fatal("no pin required")
	}
}

func TestNormalizeLibraryPairCode(t *testing.T) {
	if got := NormalizeLibraryPairCode("ab7k-2p9q"); got != "AB7K2P9Q" {
		t.Fatalf("got %s", got)
	}
	if got := NormalizeLibraryPairCode("oiilxxxx"); got != "0111XXXX" {
		t.Fatalf("mapped %s", got)
	}
	code, err := NewLibraryPairCode()
	if err != nil || len(code) != 8 {
		t.Fatalf("code %q %v", code, err)
	}
}

func TestMemberTokenAndHash(t *testing.T) {
	tok, err := NewMemberToken()
	if err != nil || len(tok) < 32 {
		t.Fatalf("token=%q err=%v", tok, err)
	}
	h1 := HashToken(tok)
	h2 := HashToken(tok)
	if h1 != h2 || h1 == tok {
		t.Fatalf("hash unstable or equal to token")
	}
	code, err := NewJoinCode()
	if err != nil || len(code) != 10 {
		t.Fatalf("joinCode=%q err=%v", code, err)
	}
}

func TestConstantTimeEqual(t *testing.T) {
	if !ConstantTimeEqual("abc", "abc") {
		t.Fatal("equal")
	}
	if ConstantTimeEqual("abc", "abd") {
		t.Fatal("not equal")
	}
	if ConstantTimeEqual("abc", "ab") {
		t.Fatal("length mismatch")
	}
}
