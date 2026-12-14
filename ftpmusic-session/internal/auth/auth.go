package auth

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/bcrypt"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/model"
	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/proxy"
)

// SubsonicCreds extracted from a request.
type SubsonicCreds struct {
	User     string
	Token    string
	Salt     string
	Password string
	Client   string
	Version  string
}

// CacheEntry caches a successful ND identity check.
type CacheEntry struct {
	Username  string
	ExpiresAt time.Time
}

// Validator validates Subsonic credentials against Navidrome with a short TTL cache.
type Validator struct {
	gw  *proxy.Gateway
	ttl time.Duration
	mu  sync.Mutex
	ok  map[string]CacheEntry
}

// NewValidator creates an auth validator.
func NewValidator(gw *proxy.Gateway, ttl time.Duration) *Validator {
	return &Validator{
		gw:  gw,
		ttl: ttl,
		ok:  make(map[string]CacheEntry),
	}
}

// ExtractSubsonicCreds reads u/t/s/p/c/v from query or form.
func ExtractSubsonicCreds(r *http.Request) SubsonicCreds {
	q := r.URL.Query()
	_ = r.ParseForm()
	get := func(k string) string {
		if v := q.Get(k); v != "" {
			return v
		}
		return r.Form.Get(k)
	}
	return SubsonicCreds{
		User:     get("u"),
		Token:    get("t"),
		Salt:     get("s"),
		Password: get("p"),
		Client:   firstNonEmpty(get("c"), "ftpmusic-session"),
		Version:  firstNonEmpty(get("v"), "1.16.1"),
	}
}

// AuthValues returns URL values suitable for ND proxy calls.
func (c SubsonicCreds) AuthValues() url.Values {
	v := url.Values{}
	v.Set("u", c.User)
	v.Set("c", c.Client)
	v.Set("v", c.Version)
	if c.Token != "" && c.Salt != "" {
		v.Set("t", c.Token)
		v.Set("s", c.Salt)
	} else if c.Password != "" {
		v.Set("p", c.Password)
	}
	return v
}

// ToHostCreds converts to stored host credentials.
func (c SubsonicCreds) ToHostCreds() model.HostCreds {
	return model.HostCreds{
		User:     c.User,
		Token:    c.Token,
		Salt:     c.Salt,
		Password: c.Password,
		Client:   c.Client,
		Version:  c.Version,
	}
}

// HostCredsValues builds auth query values from stored host creds.
func HostCredsValues(c model.HostCreds) url.Values {
	v := url.Values{}
	v.Set("u", c.User)
	v.Set("c", firstNonEmpty(c.Client, "ftpmusic-session"))
	v.Set("v", firstNonEmpty(c.Version, "1.16.1"))
	if c.Token != "" && c.Salt != "" {
		v.Set("t", c.Token)
		v.Set("s", c.Salt)
	} else if c.Password != "" {
		v.Set("p", c.Password)
	}
	return v
}

// Validate checks credentials with ND getUser / ping and caches success.
func (v *Validator) Validate(creds SubsonicCreds) (string, error) {
	if creds.User == "" {
		return "", fmt.Errorf("missing username")
	}
	if creds.Token == "" && creds.Password == "" {
		return "", fmt.Errorf("missing credentials")
	}
	key := cacheKey(creds)
	v.mu.Lock()
	if e, ok := v.ok[key]; ok && time.Now().Before(e.ExpiresAt) {
		v.mu.Unlock()
		return e.Username, nil
	}
	v.mu.Unlock()

	body, status, err := v.gw.DoJSON("getUser", creds.AuthValues(), url.Values{"username": {creds.User}})
	if err != nil {
		return "", err
	}
	if status == 401 || status == 403 {
		return "", fmt.Errorf("unauthorized")
	}
	if !subsonicOK(body) {
		// Fallback: ping with same creds (some ND builds gate getUser).
		body, status, err = v.gw.DoJSON("ping", creds.AuthValues(), nil)
		if err != nil {
			return "", err
		}
		if status >= 400 || !subsonicOK(body) {
			return "", fmt.Errorf("unauthorized")
		}
	}

	v.mu.Lock()
	v.purgeExpiredLocked(time.Now())
	// One live entry per username; drop older hashes for the same user.
	for k, e := range v.ok {
		if e.Username == creds.User {
			delete(v.ok, k)
		}
	}
	const maxAuthCache = 1024
	for len(v.ok) >= maxAuthCache {
		// Evict an arbitrary entry when at capacity after purge.
		for k := range v.ok {
			delete(v.ok, k)
			break
		}
	}
	v.ok[key] = CacheEntry{Username: creds.User, ExpiresAt: time.Now().Add(v.ttl)}
	v.mu.Unlock()
	return creds.User, nil
}

func (v *Validator) purgeExpiredLocked(now time.Time) {
	for k, e := range v.ok {
		if now.After(e.ExpiresAt) {
			delete(v.ok, k)
		}
	}
}

// Invalidate clears a cached credential entry.
func (v *Validator) Invalidate(creds SubsonicCreds) {
	v.mu.Lock()
	delete(v.ok, cacheKey(creds))
	v.mu.Unlock()
}

func cacheKey(c SubsonicCreds) string {
	h := sha256.Sum256([]byte(c.User + "|" + c.Token + "|" + c.Salt + "|" + c.Password))
	return hex.EncodeToString(h[:])
}

func subsonicOK(body []byte) bool {
	var envelope struct {
		SubsonicResponse struct {
			Status string `json:"status"`
		} `json:"subsonic-response"`
	}
	if err := json.Unmarshal(body, &envelope); err != nil {
		return false
	}
	return strings.EqualFold(envelope.SubsonicResponse.Status, "ok")
}

// HashToken returns a hex sha256 of a member token for storage.
func HashToken(token string) string {
	h := sha256.Sum256([]byte(token))
	return hex.EncodeToString(h[:])
}

// NewMemberToken generates a high-entropy opaque membership token.
func NewMemberToken() (string, error) {
	var b [32]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	return hex.EncodeToString(b[:]), nil
}

const libraryCrockford = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

// NewLibraryPairCode returns 8 Crockford characters (~40 bits).
func NewLibraryPairCode() (string, error) {
	var b [8]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	out := make([]byte, 8)
	for i, v := range b {
		out[i] = libraryCrockford[int(v)&31]
	}
	return string(out), nil
}

// NormalizeLibraryPairCode uppercases, strips hyphens, and maps O→0, I/L→1.
func NormalizeLibraryPairCode(s string) string {
	s = strings.ToUpper(strings.TrimSpace(s))
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		if r == '-' || r == ' ' {
			continue
		}
		switch r {
		case 'O':
			r = '0'
		case 'I', 'L':
			r = '1'
		}
		b.WriteRune(r)
	}
	return b.String()
}

// NewJoinCode generates a short high-entropy join code (10 hex chars).
func NewJoinCode() (string, error) {
	var b [5]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	return hex.EncodeToString(b[:]), nil
}

// HashPIN bcrypt-hashes an optional party PIN.
func HashPIN(pin string) (string, error) {
	if pin == "" {
		return "", nil
	}
	h, err := bcrypt.GenerateFromPassword([]byte(pin), bcrypt.DefaultCost)
	if err != nil {
		return "", err
	}
	return string(h), nil
}

// CheckPIN verifies a PIN against a bcrypt hash. Empty hash means no PIN.
func CheckPIN(pin, hash string) bool {
	if hash == "" {
		return pin == ""
	}
	return bcrypt.CompareHashAndPassword([]byte(hash), []byte(pin)) == nil
}

// ExtractMemberToken reads Bearer token or memberToken query/header.
func ExtractMemberToken(r *http.Request) string {
	if h := r.Header.Get("Authorization"); strings.HasPrefix(strings.ToLower(h), "bearer ") {
		return strings.TrimSpace(h[7:])
	}
	if t := r.Header.Get("X-Member-Token"); t != "" {
		return t
	}
	if t := r.URL.Query().Get("memberToken"); t != "" {
		return t
	}
	if c, err := r.Cookie("memberToken"); err == nil {
		return c.Value
	}
	return ""
}

// ConstantTimeEqual compares two strings in constant time.
func ConstantTimeEqual(a, b string) bool {
	if len(a) != len(b) {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if v != "" {
			return v
		}
	}
	return ""
}
