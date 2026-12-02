package httpserver

import (
	"compress/gzip"
	"net/http"
	"strings"

	"github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/metrics"
)

// GzipJSON wraps a handler so application/json responses are gzip-compressed when
// the client sends Accept-Encoding: gzip. SSE and other content types pass through.
func GzipJSON(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
			metrics.IncGzip("skipped_no_accept")
			next.ServeHTTP(w, r)
			return
		}
		gw := &gzipResponseWriter{ResponseWriter: w}
		defer gw.Close()
		next.ServeHTTP(gw, r)
	})
}

type gzipResponseWriter struct {
	http.ResponseWriter
	gz          *gzip.Writer
	wroteHeader bool
	useGzip     bool
}

func (w *gzipResponseWriter) WriteHeader(status int) {
	if w.wroteHeader {
		return
	}
	w.wroteHeader = true
	ct := w.Header().Get("Content-Type")
	// Already-encoded upstream (e.g. ND pass-through that kept Content-Encoding)
	// must not be wrapped again — OkHttp gunzips once and Gson would see binary.
	alreadyEncoded := w.Header().Get("Content-Encoding") != ""
	switch {
	case alreadyEncoded:
		metrics.IncGzip("skipped_already_encoded")
	case strings.HasPrefix(ct, "application/json"):
		w.Header().Set("Content-Encoding", "gzip")
		w.Header().Del("Content-Length")
		w.Header().Add("Vary", "Accept-Encoding")
		w.gz = gzip.NewWriter(w.ResponseWriter)
		w.useGzip = true
		metrics.IncGzip("applied")
	default:
		metrics.IncGzip("skipped_non_json")
	}
	w.ResponseWriter.WriteHeader(status)
}

func (w *gzipResponseWriter) Write(b []byte) (int, error) {
	if !w.wroteHeader {
		w.WriteHeader(http.StatusOK)
	}
	if w.useGzip && w.gz != nil {
		return w.gz.Write(b)
	}
	return w.ResponseWriter.Write(b)
}

func (w *gzipResponseWriter) Flush() {
	if w.gz != nil {
		_ = w.gz.Flush()
	}
	if f, ok := w.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

func (w *gzipResponseWriter) Close() {
	if w.gz != nil {
		_ = w.gz.Close()
		w.gz = nil
	}
}
