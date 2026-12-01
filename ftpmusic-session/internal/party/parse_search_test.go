package party

import (
	"testing"
)

func TestParseSearch3MapsArtistCoverArt(t *testing.T) {
	body := []byte(`{
		"subsonic-response": {
			"searchResult3": {
				"artist": [{"id":"ar-1","name":"Ada","coverArt":"ar-1"}],
				"album": [{"id":"al-1","name":"Debut","artist":"Ada","coverArt":"al-1"}],
				"song": [{"id":"sg-1","title":"Hello","artist":"Ada","album":"Debut","coverArt":"al-1","duration":120}]
			}
		}
	}`)
	out := parseSearch3(body)
	if len(out.Artists) != 1 || out.Artists[0].CoverID != "ar-1" {
		t.Fatalf("artist coverId: %+v", out.Artists)
	}
	if len(out.Albums) != 1 || out.Albums[0].CoverID != "al-1" {
		t.Fatalf("album coverId: %+v", out.Albums)
	}
	if len(out.Songs) != 1 || out.Songs[0].CoverID != "al-1" {
		t.Fatalf("song coverId: %+v", out.Songs)
	}
}

func TestParseSearch3MissingArtistCover(t *testing.T) {
	body := []byte(`{
		"subsonic-response": {
			"searchResult3": {
				"artist": [{"id":"ar-2","name":"NoCover"}]
			}
		}
	}`)
	out := parseSearch3(body)
	if len(out.Artists) != 1 || out.Artists[0].CoverID != "" {
		t.Fatalf("expected empty coverId, got %+v", out.Artists)
	}
}

func TestParseArtistMapsAlbums(t *testing.T) {
	body := []byte(`{
		"subsonic-response": {
			"status": "ok",
			"artist": {
				"id": "ar-1",
				"name": "Ada",
				"coverArt": "ar-1",
				"album": [
					{"id":"al-1","name":"Debut","artist":"Ada","coverArt":"al-1"},
					{"id":"al-2","name":"Encore","coverArt":"al-2"}
				]
			}
		}
	}`)
	detail, ok := parseArtist(body)
	if !ok {
		t.Fatal("parseArtist failed")
	}
	if detail.Artist.ID != "ar-1" || detail.Artist.CoverID != "ar-1" {
		t.Fatalf("artist: %+v", detail.Artist)
	}
	if len(detail.Albums) != 2 {
		t.Fatalf("albums: %+v", detail.Albums)
	}
	if detail.Albums[1].Artist != "Ada" {
		t.Fatalf("fallback artist name: %+v", detail.Albums[1])
	}
}
