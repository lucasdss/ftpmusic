# Plan: Session gateway logs carry the build and the failure

Status: Active
Date: 2026-12-13
Spec: [session-log-version-spec.md](session-log-version-spec.md)

Platform skills: none (Go gateway only). Implementation follows godoctor.
No UI. No new architecture fork.

## Model

One process `*slog.Logger`: JSON to stdout, `With("version", buildinfo.String())`,
installed with `slog.SetDefault` before KV open, proxy, GC, or listen.

`internal/buildinfo`:

- `var Version = "dev"` for `-X`.
- `String()` prefers a non-empty stamp other than `dev`, else vcs revision,
  else module version other than `(devel)`, else `dev`.
- Pure `format(stamped, revision, modified, moduleVersion string) string` so
  tests do not depend on the test binary’s own VCS stamp.

## Code

1. `internal/buildinfo/buildinfo.go` + `buildinfo_test.go`.
2. `cmd/gateway/main.go`: build the logger, `SetDefault`, add `version` via
   `With`. Log `Shutdown` errors. Startup line stays; version comes from the
   logger attribute (no second copy).
3. `internal/proxy/proxy.go`: unexported `stripURL(err error) error` clears
   `RawQuery` and userinfo on `*url.Error` and is applied to every client
   error returned by `DoJSON`, `DoCover`, and `DoStream`. `ErrorHandler` logs
   with `slog.Default()`: method, `URL.Path` only, stripped err. Tests in
   `proxy` package.
4. `internal/httpserver`: one `(*Server).fail(w, r, status, public string, err error)`
   that logs then `http.Error`. Replace `http.Error` in `server.go` and
   `writeStoreErr` (add `r`). Library `writeLibraryErr` logs `status` and the
   code through the same logger (no second line). Skip `fail` when `log` is
   nil so existing tests stay quiet.
   Log fields: `msg=http`, `method`, `pattern` (`r.Pattern`), `status`,
   `session` if present, `err` if present. No query, no join code.
   5xx → Error, else Warn.
5. `internal/party/service.go` `RunGC`: `slog.Error` on list/archive failure
   (`session` id for archive). `slog.Info` when `len(ids) > 0` with `n` and
   the id list already fetched.
6. `deploy/Dockerfile`: `ARG VERSION=dev` and
   `-ldflags "-X github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/buildinfo.Version=${VERSION}"`.
7. `deploy/docker-compose.yml` build `args: VERSION: ${FTPMUSIC_VERSION:-dev}`.
8. Short ADR `docs/adr/0191-session-log-build-version.md`: stamp in the log
   line, failures only, query stripped at the proxy, party API `version`
   unchanged.

`library/pipeline.go` keeps `slog.Warn`. After `SetDefault`, those lines are
JSON and include `version`. No new pipeline API.

## Tests

- `format`: stamp wins; `dev` falls through to 12-char revision; dirty suffix;
  module version; empty → `dev`.
- `stripURL`: `*url.Error` whose URL has `p` and `t` loses the query;
  `errors.Unwrap` still reaches the dial error; non-URL errors unchanged.
- `fail`: httptest, buffer JSON logger. Request
  `POST /rest/ext/party/sessions/{id}/transport?p=secret`. Log contains
  `version` (set on the test logger), pattern, session id, status, err.
  Log does not contain `secret`. Response body is the public string.
- Existing handler tests keep `slog.Default()` or nil-safe `fail`. Prefer
  passing `slog.New(slog.DiscardHandler)` only if a test starts failing on
  stderr noise. Do not assert on happy-path silence beyond the fail test.

Target: ≥80% on `buildinfo`, `stripURL`, and `fail`.

## Verify

From `ftpmusic-session/`:

```bash
gofmt -w on touched files
go test ./internal/buildinfo ./internal/proxy ./internal/httpserver ./internal/party ./cmd/gateway
```

Then godoctor `smart_test` level `basic` on those packages if the CLI is
installed. No selene (logging branches are covered by the tests above;
mutation of the whole module is out of scope).

## Deploy note (not a code path)

Image rebuild must pass the stamp or the line will say `dev`:

```bash
docker build --build-arg VERSION="$(git describe --tags --always --dirty)" \
  -t ftpmusic-session:local -f deploy/Dockerfile .
```

This plan does not deploy.
