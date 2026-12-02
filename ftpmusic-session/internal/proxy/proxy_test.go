package proxy

import (
	"compress/gzip"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestPassThroughPresentsPlainJSONWhenClientAsksGzip(t *testing.T) {
	// Client Accept-Encoding is stripped in Director; Transport may re-add gzip to
	// ND and auto-decompress. Outer GzipJSON then compresses once for the client.
	plain := `{"subsonic-response":{"status":"ok","version":"1.16.1"}}`
	nd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		if strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
			w.Header().Set("Content-Encoding", "gzip")
			zw := gzip.NewWriter(w)
			_, _ = zw.Write([]byte(plain))
			_ = zw.Close()
			return
		}
		_, _ = io.WriteString(w, plain)
	}))
	defer nd.Close()

	gw, err := New(nd.URL)
	if err != nil {
		t.Fatal(err)
	}
	req := httptest.NewRequest(http.MethodGet, "/rest/getAlbumList2.view?f=json", nil)
	req.Header.Set("Accept-Encoding", "gzip")
	rec := httptest.NewRecorder()
	gw.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("status=%d", rec.Code)
	}
	if ce := rec.Header().Get("Content-Encoding"); ce != "" {
		t.Fatalf("proxy must present decompressed JSON to outer GzipJSON, got Content-Encoding=%q", ce)
	}
	if !strings.Contains(rec.Body.String(), `"status":"ok"`) {
		t.Fatalf("body=%s", rec.Body.String())
	}
}
