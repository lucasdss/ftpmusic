package proxy

import (
	"net/http"
	"strings"
	"testing"
)

func TestClientRequestID(t *testing.T) {
	ok := httptestRequest()
	ok.Header.Set(ClientRequestIDHeader, "abcdef0123456789")
	if got := ClientRequestID(ok); got != "abcdef0123456789" {
		t.Fatalf("got %q", got)
	}

	bad := httptestRequest()
	bad.Header.Set(ClientRequestIDHeader, "p=s3cret tok")
	if got := ClientRequestID(bad); got != "" {
		t.Fatalf("unsafe id kept: %q", got)
	}
	if ClientRequestID(nil) != "" {
		t.Fatal("nil request")
	}

	long := httptestRequest()
	long.Header.Set(ClientRequestIDHeader, strings.Repeat("a", 64))
	if got := ClientRequestID(long); got != strings.Repeat("a", 64) {
		t.Fatalf("64-char id rejected: %q", got)
	}
	tooLong := httptestRequest()
	tooLong.Header.Set(ClientRequestIDHeader, strings.Repeat("a", 65))
	if ClientRequestID(tooLong) != "" {
		t.Fatal("65-char id kept")
	}
	hyphen := httptestRequest()
	hyphen.Header.Set(ClientRequestIDHeader, "ab_cd-12")
	if ClientRequestID(hyphen) != "ab_cd-12" {
		t.Fatal("token punctuation rejected")
	}
	empty := httptestRequest()
	empty.Header.Set(ClientRequestIDHeader, "   ")
	if ClientRequestID(empty) != "" {
		t.Fatal("blank id kept")
	}
}

func httptestRequest() *http.Request {
	r, err := http.NewRequest(http.MethodPost, "http://example/rest/ext/party/sessions/s/transport", nil)
	if err != nil {
		panic(err)
	}
	return r
}
