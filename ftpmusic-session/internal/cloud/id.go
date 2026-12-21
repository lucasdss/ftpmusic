package cloud

import (
	"regexp"
	"strings"
)

var opaqueID = regexp.MustCompile(`^[A-Za-z0-9._!=-]{1,512}$`)

// ValidID reports whether id is an opaque provider id. URLs and paths fail.
func ValidID(id string) bool {
	if id == "" || strings.Contains(id, "..") {
		return false
	}
	return opaqueID.MatchString(id)
}

func parentID(raw string) (string, bool) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "root", true
	}
	if !ValidID(raw) {
		return "", false
	}
	return raw, true
}
