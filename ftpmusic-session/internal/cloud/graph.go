package cloud

import (
	"context"
	"io"
	"net/http"
	"net/url"
	"strings"
)

const graphAPI = "https://graph.microsoft.com/v1.0"

type graphProvider struct {
	client *http.Client
	api    string
}

type graphItem struct {
	ID     string `json:"id"`
	Name   string `json:"name"`
	Size   int64  `json:"size"`
	CTag   string `json:"cTag"`
	Folder *struct {
		ChildCount int `json:"childCount"`
	} `json:"folder"`
	File *struct {
		Hashes struct {
			SHA256   string `json:"sha256Hash"`
			QuickXor string `json:"quickXorHash"`
		} `json:"hashes"`
	} `json:"file"`
	Package *struct{} `json:"package"`
}

type graphList struct {
	Value    []graphItem `json:"value"`
	NextLink string      `json:"@odata.nextLink"`
}

func (g *graphProvider) ListFolders(ctx context.Context, token TokenFunc, parent string) ([]Item, error) {
	var out []Item
	err := g.each(ctx, token, parent, func(it graphItem) error {
		if it.Folder != nil {
			out = append(out, Item{ID: it.ID, Name: it.Name, Folder: true})
		}
		return nil
	})
	return out, err
}

func (g *graphProvider) Folder(ctx context.Context, token TokenFunc, id string) (Item, error) {
	var it graphItem
	path := "/me/drive/root"
	if id != "root" {
		path = "/me/drive/items/" + url.PathEscape(id)
	}
	u := g.api + path + "?$select=id,name,folder"
	if err := getJSONWithToken(ctx, g.client, token, u, &it); err != nil {
		return Item{}, err
	}
	if it.Folder == nil && id != "root" {
		return Item{}, errNotFolder
	}
	name := it.Name
	if name == "" {
		name = "OneDrive"
	}
	return Item{ID: it.ID, Name: name, Folder: true}, nil
}

func (g *graphProvider) WalkFiles(ctx context.Context, token TokenFunc, folderID string, fn func(Item) error) error {
	return g.walk(ctx, token, folderID, fn)
}

func (g *graphProvider) walk(ctx context.Context, token TokenFunc, folderID string, fn func(Item) error) error {
	var folders []string
	err := g.each(ctx, token, folderID, func(it graphItem) error {
		if it.Folder != nil {
			folders = append(folders, it.ID)
			return nil
		}
		item := Item{ID: it.ID, Name: it.Name, Size: it.Size}
		if it.File == nil || it.Package != nil {
			item.Skip = true
			return fn(item)
		}
		item.Fingerprint = fingerprintOneDrive(it.File.Hashes.SHA256, it.File.Hashes.QuickXor, it.CTag)
		return fn(item)
	})
	if err != nil {
		return err
	}
	for _, child := range folders {
		if err := g.walk(ctx, token, child, fn); err != nil {
			return err
		}
	}
	return nil
}

func (g *graphProvider) each(ctx context.Context, token TokenFunc, parent string, fn func(graphItem) error) error {
	next := g.childrenURL(parent)
	for next != "" {
		var list graphList
		if err := getJSONWithToken(ctx, g.client, token, next, &list); err != nil {
			return err
		}
		for _, it := range list.Value {
			if err := fn(it); err != nil {
				return err
			}
		}
		next = list.NextLink
		if next != "" && !strings.HasPrefix(next, g.api) && !strings.HasPrefix(next, "https://graph.microsoft.com/") {
			return errTransient
		}
	}
	return nil
}

func (g *graphProvider) childrenURL(parent string) string {
	q := "?$select=id,name,size,cTag,folder,file,package&$top=100"
	if parent == "root" {
		return g.api + "/me/drive/root/children" + q
	}
	return g.api + "/me/drive/items/" + url.PathEscape(parent) + "/children" + q
}

func (g *graphProvider) Download(ctx context.Context, token TokenFunc, fileID string) (io.ReadCloser, error) {
	u := g.api + "/me/drive/items/" + url.PathEscape(fileID) + "/content"
	return downloadWithToken(ctx, g.client, token, u)
}

func (g *graphProvider) Revoke(context.Context, string) error {
	return nil
}
