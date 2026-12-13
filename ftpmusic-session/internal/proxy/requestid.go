package proxy

import (
	"net/http"
	"strings"
)

// ClientRequestIDHeader is the inbound correlation id set by the Android app.
// It is not an upstream Navidrome credential.
const ClientRequestIDHeader = "X-Request-Id"

// ClientRequestID returns that header when it is a short token. Anything else
// is dropped so a client cannot write arbitrary text into the log.
func ClientRequestID(r *http.Request) string {
	if r == nil {
		return ""
	}
	id := strings.TrimSpace(r.Header.Get(ClientRequestIDHeader))
	if id == "" || len(id) > 64 {
		return ""
	}
	for _, c := range id {
		switch {
		case c >= 'a' && c <= 'z', c >= 'A' && c <= 'Z', c >= '0' && c <= '9', c == '-', c == '_':
		default:
			return ""
		}
	}
	return id
}
