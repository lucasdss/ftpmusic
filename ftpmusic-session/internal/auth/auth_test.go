package auth

import (
	"testing"
)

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
