package proxy

import (
	"fmt"
	"net/url"
	"strings"
)

// RedactErr drops userinfo and the raw query from every *url.Error in err.
// Subsonic credentials (p, t, s) travel on that query. Wrapped errors are
// rebuilt so Error() no longer contains the query. The transport error still
// unwraps.
func RedactErr(err error) error {
	if err == nil {
		return nil
	}
	if ue, ok := err.(*url.Error); ok {
		return cleanURLErr(ue)
	}
	inner, ok := unwrapOne(err)
	if !ok {
		return err
	}
	redacted := RedactErr(inner)
	if redacted == nil || redacted.Error() == inner.Error() {
		return err
	}
	prefix := strings.TrimSuffix(err.Error(), inner.Error())
	return fmt.Errorf("%s%w", prefix, redacted)
}

func cleanURLErr(ue *url.Error) error {
	cleanedURL := stripQuery(ue.URL)
	cleanedErr := RedactErr(ue.Err)
	if cleanedURL == ue.URL && sameErr(cleanedErr, ue.Err) {
		return ue
	}
	return &url.Error{Op: ue.Op, URL: cleanedURL, Err: cleanedErr}
}

func unwrapOne(err error) (error, bool) {
	type single interface{ Unwrap() error }
	u, ok := err.(single)
	if !ok || u == nil {
		return nil, false
	}
	inner := u.Unwrap()
	if inner == nil {
		return nil, false
	}
	return inner, true
}

func sameErr(a, b error) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return a.Error() == b.Error()
}

func stripQuery(raw string) string {
	u, err := url.Parse(raw)
	if err != nil {
		if i := strings.Index(raw, "?"); i >= 0 {
			return raw[:i]
		}
		return raw
	}
	u.RawQuery = ""
	u.User = nil
	u.Fragment = ""
	return u.String()
}
