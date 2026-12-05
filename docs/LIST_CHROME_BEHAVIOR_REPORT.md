# LIST_CHROME — Behavior Report (caveman)

**ADR:** 0104 (amended ADR-0116 album `#`, ADR-0189 mixed covers)  
**Defaults:** reactions ON · duration ON · album track numbers ON  
**NP / mini:** thumbs always (ignore prefs)

## Prefs

| Key | Storage | Default | Settings label |
|---|---|---|---|
| `showListReactions` | `list_show_reactions` | true | Like and dislike on track lists |
| `showListDuration` | `list_show_duration` | true | Duration on track lists |
| `showAlbumTrackNumbers` | `list_show_album_track_numbers` | true | Track numbers on albums |
| `showListSequence` | `list_show_sequence` | true | *(unused chrome after ADR-0189; no Appearance toggle)* |
| `autoCenterNowPlaying` | `list_auto_center_now_playing` | true | Scroll lists to now playing (ADR-0126) |

SoT: `SettingsViewModel` → `FtpmusicTheme` → `LocalListChromePrefs`.

## Leading chrome (ADR-0189)

| Surface | Leading |
|---|---|
| Album | Metadata `trackNumber` (or EQ when active) |
| Playlist / Daily Mix / Artist Songs / Favorites / Search | `SongListLeadingCover` (~48dp); EQ when active |
| Downloads | Cover thumb (already) |
| Playlist edit | Checkbox replaces cover |

## SongListRow layout

```
[leading] title (weight) | duration?     ← title line
subtitle?
meta: cache? · like? · dislike?
trailing ⋮ / custom
```

- Reactions OFF → ignore `isLiked`/`onLike` (title space wins).
- Duration OFF → omit duration even if `durationLabel` set.

## Surfaces

| Surface | Reactions wired | Notes |
|---|---|---|
| Album / Artist / Mix | yes (existing) | meta thumbs |
| Home `TrackRow` | yes (VM sets) | row helper ready |
| Search songs | yes | coordinator |
| Playlist detail | yes | coordinator |
| Downloads | yes | coordinator |
| Favorites tracks | trailing thumb | gated by `showListReactions` |
| Add Songs sheet | no | picker |
| Queue sheet | no | not SongListRow |

## Edge

- Process death → SecureStorage restore.
- Optimistic toggle + Room watch merge via `FavoritePendingStore` inside coordinator.
- Reactions OFF on Favorites → trailing action gone; unlike/undislike via NP or re-enable pref.

## Design

- Duration `Muted` / `textLabelM`, centerVertically with title.
- Reaction hits via existing `ReactionGlyphButton` (≥40dp min).
