package cloud

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
)

const driveAPI = "https://www.googleapis.com/drive/v3"

type driveProvider struct {
	client    *http.Client
	api       string
	revokeURL string
}

type driveFile struct {
	ID             string `json:"id"`
	Name           string `json:"name"`
	MimeType       string `json:"mimeType"`
	MD5Checksum    string `json:"md5Checksum"`
	SHA256Checksum string `json:"sha256Checksum"`
	Size           string `json:"size"`
	ModifiedTime   string `json:"modifiedTime"`
}

type driveList struct {
	Files         []driveFile `json:"files"`
	NextPageToken string      `json:"nextPageToken"`
}

func (d *driveProvider) ListFolders(ctx context.Context, token TokenFunc, parent string) ([]Item, error) {
	var out []Item
	err := d.each(ctx, token, parent, true, func(f driveFile) error {
		out = append(out, Item{ID: f.ID, Name: f.Name, Folder: true})
		return nil
	})
	return out, err
}

func (d *driveProvider) Folder(ctx context.Context, token TokenFunc, id string) (Item, error) {
	if id == "root" {
		return Item{ID: "root", Name: "My Drive", Folder: true}, nil
	}
	var f driveFile
	u := queryURL(d.api+"/files/"+url.PathEscape(id), url.Values{"fields": {"id,name,mimeType"}})
	if err := d.getJSON(ctx, token, u, &f); err != nil {
		return Item{}, err
	}
	if f.MimeType != "application/vnd.google-apps.folder" {
		return Item{}, errNotFolder
	}
	return Item{ID: f.ID, Name: f.Name, Folder: true}, nil
}

func (d *driveProvider) WalkFiles(ctx context.Context, token TokenFunc, folderID string, fn func(Item) error) error {
	return d.walk(ctx, token, folderID, fn)
}

func (d *driveProvider) walk(ctx context.Context, token TokenFunc, folderID string, fn func(Item) error) error {
	var folders []string
	err := d.each(ctx, token, folderID, false, func(f driveFile) error {
		if f.MimeType == "application/vnd.google-apps.folder" {
			folders = append(folders, f.ID)
			return nil
		}
		item := Item{
			ID:          f.ID,
			Name:        f.Name,
			Fingerprint: fingerprintGoogle(f.MD5Checksum, f.SHA256Checksum, f.Size, f.ModifiedTime),
			Size:        parseSize(f.Size),
		}
		if strings.HasPrefix(f.MimeType, "application/vnd.google-apps.") {
			item.Skip = true
		}
		return fn(item)
	})
	if err != nil {
		return err
	}
	for _, child := range folders {
		if err := d.walk(ctx, token, child, fn); err != nil {
			return err
		}
	}
	return nil
}

func (d *driveProvider) each(ctx context.Context, token TokenFunc, parent string, foldersOnly bool, fn func(driveFile) error) error {
	page := ""
	for {
		q := url.Values{}
		q.Set("q", fmt.Sprintf("'%s' in parents and trashed = false", parent))
		if foldersOnly {
			q.Set("q", fmt.Sprintf("'%s' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false", parent))
		}
		q.Set("fields", "nextPageToken,files(id,name,mimeType,md5Checksum,sha256Checksum,size,modifiedTime)")
		q.Set("pageSize", "100")
		if page != "" {
			q.Set("pageToken", page)
		}
		var list driveList
		if err := d.getJSON(ctx, token, queryURL(d.api+"/files", q), &list); err != nil {
			return err
		}
		for _, f := range list.Files {
			if err := fn(f); err != nil {
				return err
			}
		}
		if list.NextPageToken == "" {
			return nil
		}
		page = list.NextPageToken
	}
}

func (d *driveProvider) Download(ctx context.Context, token TokenFunc, fileID string) (io.ReadCloser, error) {
	u := queryURL(d.api+"/files/"+url.PathEscape(fileID), url.Values{"alt": {"media"}})
	return downloadWithToken(ctx, d.client, token, u)
}

func (d *driveProvider) getJSON(ctx context.Context, token TokenFunc, rawURL string, dst any) error {
	return getJSONWithToken(ctx, d.client, token, rawURL, dst)
}

func (d *driveProvider) Revoke(ctx context.Context, token string) error {
	if token == "" {
		return nil
	}
	form := url.Values{"token": {token}}
	revoke := d.revokeURL
	if revoke == "" {
		revoke = "https://oauth2.googleapis.com/revoke"
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, revoke, strings.NewReader(form.Encode()))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := d.client.Do(req)
	if err != nil {
		return err
	}
	defer func() { _ = res.Body.Close() }()
	_, _ = io.Copy(io.Discard, res.Body)
	return nil
}

func parseSize(s string) int64 {
	n, _ := strconv.ParseInt(s, 10, 64)
	return n
}

func decodeJSON(r io.Reader, dst any) error {
	return json.NewDecoder(r).Decode(dst)
}
