package buildinfo

import "testing"

func TestFormat(t *testing.T) {
	tests := []struct {
		name    string
		stamped string
		rev     string
		dirty   string
		module  string
		want    string
	}{
		{name: "stamp wins", stamped: "1.2.3", rev: "abcdef1234567890", dirty: "true", module: "(devel)", want: "1.2.3"},
		{name: "blank stamp falls through", stamped: "  ", rev: "abcdef1234567890", dirty: "false", module: "(devel)", want: "abcdef123456"},
		{name: "dev uses revision", stamped: "dev", rev: "abcdef1234567890", dirty: "true", module: "v0.0.0", want: "abcdef123456-dirty"},
		{name: "short revision", stamped: "dev", rev: "abc", dirty: "false", module: "", want: "abc"},
		{name: "module version", stamped: "dev", rev: "", dirty: "", module: "v1.4.0", want: "v1.4.0"},
		{name: "devel is not a version", stamped: "", rev: "", dirty: "", module: "(devel)", want: "dev"},
		{name: "empty", stamped: "dev", rev: "  ", dirty: "true", module: "", want: "dev"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := format(tt.stamped, tt.rev, tt.dirty, tt.module); got != tt.want {
				t.Fatalf("format()=%q want %q", got, tt.want)
			}
		})
	}
}

func TestStringUsesStamp(t *testing.T) {
	prev := Version
	Version = "stamp-9"
	t.Cleanup(func() { Version = prev })
	if got := String(); got != "stamp-9" {
		t.Fatalf("String()=%q", got)
	}
}
