# Now Playing action bar

Date: 2026-12-07

## Goal

Put Like, Dislike, Party, Lyrics, and Download in one row on the transparent wash under the cover. Add to playlist, Share, Sleep, Go to artist, Go to album, and About live in the header overflow. The cover stays the swipe surface. The gradient and the finger-follow pager stay.

## Layout

| Region | Contents |
| --- | --- |
| Header | Minimize, centered Now Playing, prominent Cast, overflow last. |
| Cover scrim | Title, artist, star row. Scrim still ends on `coverScheme.bgMid`. |
| Wash, first row | Like, Dislike, Party, Lyrics, Download. Centered, 48dp, no scroller. |
| Wash, after the row | Seek, transport, cast volume. Unchanged. |
| Queue | Existing peek and opaque sheet. `queueOffset` is not read by the hero. |

`controlsReserve` stays `adp(168)` unless the flush test (art bottom to wash ≤ 8dp) fails.

Like and Dislike are glyph buttons, not reaction circles. Idle white at 0.90, liked `BrandTeal`, disliked `DestructiveRed`. `ReactionIconTokens` stays 40dp for library thumbs. Lyrics is a mic icon, test tag `now_playing_lyrics`. `showLyricsChip` still hides it. `showReactionsAndRating` still hides the pair and the stars together. Download is always shown. Party uses the old header behavior (start, invite, suggestion badge, long-press, starting spinner) and is omitted when party is unavailable.

## Header and overflow

Cast on Now Playing is a 48dp black circle. The app header keeps the compact button. Wi-Fi visibility is unchanged. The overflow is `now_playing_overflow` and is always the last header control.

Menu rows, hidden when they cannot run: Sleep (pref on), Add to playlist (`trackId`), Share (`trackId`), Go to artist (`artistId`), Go to album (`albumId`), About (`ArtistBioUi.shouldShowAbout` on the cached artist). Each row has a leading icon from the existing player set (timer, playlist, share, person, album, info). The icon is decorative. Idle tint is white at 0.85. The sleep icon is `BrandTeal` only while a timer is running. A running timer still shows the tappable countdown strip above the cover and `queue_sheet_sleep`. The menu closes on title or artist change and before lyrics, the queue, share, or About. Those stay one at a time.

About reuses `ArtistAboutSheet`. `PlaybackViewModel` reads `CachedMetadataDao.getArtistById` only. No network biography fetch.

## Download

`PlaybackViewModel` watches `TrackDao.watchTracksByIds` for the current id and publishes `PlaybackState.isCurrentTrackDownloaded` from `TrackEntity.isDownloaded` only. Do not drive the icon from `downloadedTrackIds` or `downloadStatus()`.

| `isDownloaded` | Icon | Tap |
| --- | --- | --- |
| false | Download | `promoteToDownload`, then `enqueue(id, streamUrl, priority = 1)` when promote returns false |
| true | Check | Nothing. Removal stays on Downloads |

No track id: no-op. No hourglass, failed glyph, or byte ring. A second tap while a play-queue prefetch is in flight must still be able to call `enqueue`. Cellular MINIMAL can hold a priority-1 pin until Wi-Fi; the icon stays a download arrow until the pin bit flips. Cast and party do not add a branch. The pin is local.

## Queue

`HorizontalPager.userScrollEnabled` is false while `showQueue` is true, including a peek drag that has already set that flag. Skip still comes only from `settledPage`. `beyondViewportPageCount` stays 1. No resting neighbor peek. No hero scale, translate, or wash fade. No new sheet type.

## Strings

`player_like`, `player_unlike`, `player_dislike`, `player_remove_dislike`, `player_download`, `player_downloaded`, `player_more`, `player_add_to_playlist`, `player_go_to_artist`, `player_go_to_album`, `player_cast_to_device`, `player_cast_disconnect`. Lyrics reuses `player_lyrics`. About reuses `artist_about`. Sleep reuses `player_sleep_timer`.

## Non-goals

Resting art peeks. Moving stars, Save, or Share into the bar. Splitting `showReactionsAndRating`. Haptics on these four buttons. A download progress ring. Unpin from Now Playing. Artwork that shrinks as the queue sheet rises.
