package cloud

import (
	"context"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strings"
)

// Item is one provider file or folder.
type Item struct {
	ID          string
	Name        string
	Fingerprint string
	Folder      bool
	Skip        bool
	Size        int64
}

// TokenFunc returns a provider access token. force asks for a refresh even
// when the cached access token still looks valid.
type TokenFunc func(ctx context.Context, force bool) (string, error)

// Provider lists and downloads one cloud account. Tests supply a fake.
type Provider interface {
	ListFolders(ctx context.Context, token TokenFunc, parent string) ([]Item, error)
	Folder(ctx context.Context, token TokenFunc, id string) (Item, error)
	WalkFiles(ctx context.Context, token TokenFunc, folderID string, fn func(Item) error) error
	Download(ctx context.Context, token TokenFunc, fileID string) (io.ReadCloser, error)
	Revoke(ctx context.Context, token string) error
}

var (
	errInvalidGrant = errors.New("invalid_grant")
	errUnauthorized = errors.New("unauthorized")
	errRateLimited  = errors.New("rate limited")
	errTransient    = errors.New("provider unavailable")
	errNotFolder    = errors.New("not a folder")
)

func allowedDownloadHost(host string) bool {
	host = strings.ToLower(host)
	if host == "" {
		return false
	}
	suffixes := []string{
		"googleapis.com",
		"google.com",
		"googleusercontent.com",
		"ggpht.com",
		"microsoft.com",
		"microsoftonline.com",
		"sharepoint.com",
		"live.com",
		"1drv.com",
		"onedrive.com",
		"svc.ms",
		"office.com",
	}
	for _, s := range suffixes {
		if host == s || strings.HasSuffix(host, "."+s) {
			return true
		}
	}
	return false
}

func downloadClient(base *http.Client) *http.Client {
	c := http.Client{Timeout: 0}
	if base != nil {
		c.Transport = base.Transport
	}
	c.CheckRedirect = func(req *http.Request, via []*http.Request) error {
		if len(via) >= 5 {
			return errors.New("too many redirects")
		}
		if !allowedDownloadHost(req.URL.Hostname()) {
			return errors.New("download redirect host rejected")
		}
		return nil
	}
	return &c
}

func getJSONWithToken(ctx context.Context, client *http.Client, token TokenFunc, rawURL string, dst any) error {
	access, err := token(ctx, false)
	if err != nil {
		return err
	}
	err = getJSON(ctx, client, rawURL, access, dst)
	if !errors.Is(err, errUnauthorized) {
		return err
	}
	access, err = token(ctx, true)
	if err != nil {
		return err
	}
	return getJSON(ctx, client, rawURL, access, dst)
}

func downloadWithToken(ctx context.Context, client *http.Client, token TokenFunc, rawURL string) (io.ReadCloser, error) {
	body, err := downloadOnce(ctx, client, token, rawURL, false)
	if !errors.Is(err, errUnauthorized) {
		return body, err
	}
	return downloadOnce(ctx, client, token, rawURL, true)
}

func downloadOnce(ctx context.Context, client *http.Client, token TokenFunc, rawURL string, force bool) (io.ReadCloser, error) {
	access, err := token(ctx, force)
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+access)
	res, err := downloadClient(client).Do(req)
	if err != nil {
		return nil, err
	}
	if err := providerStatus(res.StatusCode); err != nil {
		_ = res.Body.Close()
		return nil, err
	}
	return res.Body, nil
}

func getJSON(ctx context.Context, client *http.Client, rawURL, token string, dst any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	res, err := client.Do(req)
	if err != nil {
		return err
	}
	defer func() { _ = res.Body.Close() }()
	if err := providerStatus(res.StatusCode); err != nil {
		return err
	}
	return decodeJSON(res.Body, dst)
}

func providerStatus(code int) error {
	switch {
	case code == http.StatusUnauthorized:
		// An expired access token is not a dead refresh token. Callers
		// refresh once and only then treat a repeated 401 as reconnect.
		return errUnauthorized
	case code == http.StatusForbidden:
		// Drive uses 403 for quota and for a single undownloadable file.
		// That is not an OAuth invalid_grant.
		return errTransient
	case code == http.StatusTooManyRequests:
		return errRateLimited
	case code >= 500:
		return errTransient
	case code >= 400:
		return errNotFolder
	default:
		return nil
	}
}

func fingerprintGoogle(md5, sha256, size, modified string) string {
	if md5 != "" {
		return "md5:" + md5
	}
	if sha256 != "" {
		return "sha256:" + sha256
	}
	return "meta:" + size + ":" + modified
}

func fingerprintOneDrive(sha256, quick, ctag string) string {
	if sha256 != "" {
		return "sha256:" + sha256
	}
	if quick != "" {
		return "xor:" + quick
	}
	return "ctag:" + ctag
}

func queryURL(base string, q url.Values) string {
	if len(q) == 0 {
		return base
	}
	return base + "?" + q.Encode()
}
