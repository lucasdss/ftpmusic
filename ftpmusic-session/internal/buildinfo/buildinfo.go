// Package buildinfo is the gateway binary's version string.
package buildinfo

import (
	"runtime/debug"
	"strings"
)

// Version is the link-time stamp. Images set it with:
//
//	-X github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/buildinfo.Version=<git describe>
//
// An empty value or "dev" falls through to the VCS revision baked into a
// local build, then to "dev". Docker builds exclude .git, so an image that
// omits the flag logs dev on purpose.
var Version = "dev"

// String is the version attached to every process log line.
func String() string {
	var revision, modified, moduleVersion string
	if info, ok := debug.ReadBuildInfo(); ok {
		moduleVersion = info.Main.Version
		for _, setting := range info.Settings {
			switch setting.Key {
			case "vcs.revision":
				revision = setting.Value
			case "vcs.modified":
				modified = setting.Value
			}
		}
	}
	return format(Version, revision, modified, moduleVersion)
}

func format(stamped, revision, modified, moduleVersion string) string {
	stamped = strings.TrimSpace(stamped)
	if stamped != "" && stamped != "dev" {
		return stamped
	}
	revision = strings.TrimSpace(revision)
	if revision != "" {
		if len(revision) > 12 {
			revision = revision[:12]
		}
		if modified == "true" {
			revision += "-dirty"
		}
		return revision
	}
	moduleVersion = strings.TrimSpace(moduleVersion)
	if moduleVersion != "" && moduleVersion != "(devel)" {
		return moduleVersion
	}
	return "dev"
}
