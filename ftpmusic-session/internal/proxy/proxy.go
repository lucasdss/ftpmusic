package proxy

import (
	"context"
	"io"
	"log/slog"
	"net/http"
	"net/http/httputil"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/metrics"
)

// Gateway is a streaming-safe reverse proxy to Navidrome for non-party routes.
type Gateway struct {
	target *url.URL
	proxy  *httputil.ReverseProxy
	client *http.Client
}

// New creates a Subsonic pass-through gateway pointed at ndBaseURL.
func New(ndBaseURL string) (*Gateway, error) {
	u, err := url.Parse(ndBaseURL)
	if err != nil {
		return nil, err
	}
	g := &Gateway{
		target: u,
		client: &http.Client{
			Timeout: 0, // streaming; per-request timeouts via context
			Transport: &http.Transport{
				ResponseHeaderTimeout: 30 * time.Second,
				IdleConnTimeout:       90 * time.Second,
			},
		},
	}
	g.proxy = &httputil.ReverseProxy{
		Director: func(req *http.Request) {
			req.URL.Scheme = u.Scheme
			req.URL.Host = u.Host
			req.Host = u.Host
			// Preserve path/query as-is (already /rest/...).
			// Drop client Accept-Encoding so Transport may fetch+decompress ND.
			// Outer GzipJSON then compresses once for the client (avoids double-gzip).
			req.Header.Del("Accept-Encoding")
		},
		Transport:     g.client.Transport,
		FlushInterval: -1, // flush immediately for streams
		ModifyResponse: func(resp *http.Response) error {
			metrics.IncProxyStatus(resp.StatusCode)
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			reason := "upstream"
			if err != nil {
				reason = "transport"
			}
			metrics.IncProxyError(reason)
			method, path := "", ""
			if r != nil {
				method = r.Method
				if r.URL != nil {
					path = r.URL.Path
				}
			}
			args := []any{"method", method, "path", path, "err", RedactErr(err)}
			if id := ClientRequestID(r); id != "" {
				args = append(args, "req", id)
			}
			slog.Warn("upstream", args...)
			http.Error(w, "upstream unavailable", http.StatusBadGateway)
		},
	}
	return g, nil
}

// ServeHTTP proxies the request to Navidrome.
func (g *Gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	g.proxy.ServeHTTP(w, r)
}

// Target returns the configured Navidrome base URL.
func (g *Gateway) Target() *url.URL {
	return g.target
}

// Ping checks ND reachability via /rest/ping.view with minimal params.
func (g *Gateway) Ping(client, version string) bool {
	u := *g.target
	u.Path = strings.TrimRight(u.Path, "/") + "/rest/ping.view"
	q := u.Query()
	q.Set("c", client)
	q.Set("v", version)
	q.Set("f", "json")
	u.RawQuery = q.Encode()

	ctxClient := &http.Client{Timeout: 3 * time.Second}
	resp, err := ctxClient.Get(u.String())
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, resp.Body)
	return resp.StatusCode < 500
}

// DoJSON performs an authenticated Subsonic JSON call against ND and returns the body.
func (g *Gateway) DoJSON(method string, auth url.Values, extra url.Values) ([]byte, int, error) {
	u := *g.target
	path := strings.TrimRight(u.Path, "/") + "/rest/" + method
	if !strings.HasSuffix(path, ".view") && !strings.Contains(method, ".") {
		path += ".view"
	}
	u.Path = path
	q := u.Query()
	for k, vs := range auth {
		for _, v := range vs {
			q.Set(k, v)
		}
	}
	for k, vs := range extra {
		for _, v := range vs {
			q.Set(k, v)
		}
	}
	q.Set("f", "json")
	u.RawQuery = q.Encode()

	client := &http.Client{Timeout: 15 * time.Second}
	resp, err := client.Get(u.String())
	if err != nil {
		return nil, 0, RedactErr(err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return nil, resp.StatusCode, RedactErr(err)
	}
	return body, resp.StatusCode, nil
}

// CoverResult is a proxied getCoverArt response.
type CoverResult struct {
	Body        []byte
	ContentType string
	Status      int
}

// DoCover fetches cover art bytes from Navidrome (size-capped at 2 MiB).
func (g *Gateway) DoCover(auth url.Values, coverID string, size int) (CoverResult, error) {
	u := *g.target
	u.Path = strings.TrimRight(u.Path, "/") + "/rest/getCoverArt.view"
	q := u.Query()
	for k, vs := range auth {
		for _, v := range vs {
			q.Set(k, v)
		}
	}
	q.Set("id", coverID)
	if size > 0 {
		q.Set("size", strconv.Itoa(size))
	}
	u.RawQuery = q.Encode()

	client := &http.Client{Timeout: 15 * time.Second}
	resp, err := client.Get(u.String())
	if err != nil {
		return CoverResult{}, RedactErr(err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
	if err != nil {
		return CoverResult{Status: resp.StatusCode}, RedactErr(err)
	}
	ct := resp.Header.Get("Content-Type")
	if ct == "" {
		ct = "image/jpeg"
	}
	return CoverResult{Body: body, ContentType: ct, Status: resp.StatusCode}, nil
}

// StreamResult is an open ND /rest/stream response (caller must Close Body).
type StreamResult struct {
	Body          io.ReadCloser
	Status        int
	ContentType   string
	ContentLength string
	AcceptRanges  string
	ContentRange  string
}

// Close closes the upstream body when present.
func (r *StreamResult) Close() error {
	if r == nil || r.Body == nil {
		return nil
	}
	return r.Body.Close()
}

// DoStream opens a streaming Subsonic stream.view call (Range-aware, no full buffer).
func (g *Gateway) DoStream(ctx context.Context, auth url.Values, trackID string, rangeHeader string) (*StreamResult, error) {
	u := *g.target
	u.Path = strings.TrimRight(u.Path, "/") + "/rest/stream.view"
	q := u.Query()
	for k, vs := range auth {
		for _, v := range vs {
			q.Set(k, v)
		}
	}
	q.Set("id", trackID)
	u.RawQuery = q.Encode()

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return nil, RedactErr(err)
	}
	if rangeHeader != "" {
		req.Header.Set("Range", rangeHeader)
	}
	resp, err := g.client.Do(req)
	if err != nil {
		return nil, RedactErr(err)
	}
	ct := resp.Header.Get("Content-Type")
	if ct == "" {
		ct = "application/octet-stream"
	}
	return &StreamResult{
		Body:          resp.Body,
		Status:        resp.StatusCode,
		ContentType:   ct,
		ContentLength: resp.Header.Get("Content-Length"),
		AcceptRanges:  resp.Header.Get("Accept-Ranges"),
		ContentRange:  resp.Header.Get("Content-Range"),
	}, nil
}
