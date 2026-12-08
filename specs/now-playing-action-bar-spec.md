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

Like, Dislike, Party, Lyrics, and Download each show a one-line name under a 20dp icon, with the same vertical padding. Idle white at 0.90, liked `BrandTeal`, disliked `DestructiveRed`. A pinned download keeps the download arrow and turns it `BrandTeal`. Party keeps the mode icon and accent while live. The word under it stays Party. The suggestion count sits on that icon and does not drop the icon or the word. `ReactionIconTokens` stays 40dp for library thumbs. Lyrics is a mic icon, test tag `now_playing_lyrics`. The Up Next peek is not composed while the lyrics overlay is open or dismissing. `showLyricsChip` still hides it. `showReactionsAndRating` still hides the pair and the stars together. Download is always shown. Party uses the old header behavior (start, invite, suggestion badge, long-press, starting spinner) and is omitted when party is unavailable.

## Header and overflow

Cast on Now Playing is a 48dp black circle. The app header keeps the compact button. Wi-Fi visibility is unchanged. The overflow is `now_playing_overflow` and is always the last header control.

Menu rows, hidden when they cannot run: Sleep (pref on), Add to playlist (`trackId`), Share (`trackId`), Go to artist (`artistId`), Go to album (`albumId`), About (`ArtistBioUi.shouldShowAbout` on the cached artist). Each row has a leading icon from the existing player set (timer, playlist, share, person, album, info). The icon is decorative. Idle tint is white at 0.85. The sleep icon is `BrandTeal` only while a timer is running. A running timer still shows the tappable countdown strip above the cover and the queue bar's Sleep timer. The menu closes on title or artist change and before lyrics, the queue, share, or About. Those stay one at a time.

About reuses `ArtistAboutSheet`. `PlaybackViewModel` reads `CachedMetadataDao.getArtistById` only. No network biography fetch.

## Download

`PlaybackViewModel` watches `TrackDao.watchTracksByIds` for the current id and publishes `PlaybackState.isCurrentTrackDownloaded` from `TrackEntity.isDownloaded` only. Do not drive the icon from `downloadedTrackIds` or `downloadStatus()`.

| `isDownloaded` | Icon | Tap |
| --- | --- | --- |
| false | Download arrow | `promoteToDownload`, then `enqueue(id, streamUrl, priority = 1)` when promote returns false. Toast "Downloaded" when promote saves a cached file, "Download queued" when enqueue runs. |
| true | Teal download arrow | Nothing. Removal stays on Downloads. |

No track id: no-op. No hourglass, failed glyph, or byte ring. A second tap while a play-queue prefetch is in flight must still be able to call `enqueue`. Cellular MINIMAL can hold a priority-1 pin until Wi-Fi. The arrow stays idle until the pin bit flips, and the enqueue toast still says "Download queued". The queue menu uses this same function. Cast and party do not add a branch. The pin is local.

## Queue

`HorizontalPager.userScrollEnabled` is false while `showQueue` is true, including a peek drag that has already set that flag. Skip still comes only from `settledPage`. `beyondViewportPageCount` stays 1. No resting neighbor peek. While the finger is down, the sheet fraction is written directly and read in layout and draw, so the sheet edge, a cover scale toward 0.72, and the wash fade stay on the finger. Release uses `queueSheetSettle`: a fling wins, otherwise 0.35 opens. Pulling down while `queue_scroll` is at the top closes the sheet, and only after the gesture is mostly vertical. A sideways drag does not move the sheet. A downward drag while the list is scrolled only scrolls the list. No new sheet type.

The open list scrolls. Shuffle, Sleep timer, and Save as playlist stay in `queue_actions_bar` under the list, inside the sheet's existing navigation-bar padding. Labels are `player_shuffle`, `player_sleep_timer`, and `player_save_queue` ("Save as playlist"). Sleep is omitted when `showSleepTimer` is off. The bar is omitted in selection mode. Save opens the existing name dialog and is disabled when the queue has no track id. The Up Next header does not repeat Shuffle. The strip under the handle is gone. Now Playing still has transport shuffle, overflow sleep, and the countdown strip. Repeat, share-queue, and start-party stay off the sheet. Live party actions stay in the header.

Reorder starts only after a long press on the full 48dp `queue_drag_handle`. A scroll that begins on the handle does not move the row. History rows stay fixed. A long press on the art or the title opens `queue_track_menu_play` and the other track actions. It does not enter selection. Select in the header still does. A tap on the art, the title, or the handle does not play. There is no per-row Play button and no per-row X. Swipe the body left to remove and right to play. Both commit only after 60% of the body width, and a flick does not commit. At rest the row covers the reveal color and the trash icon. The color and icon appear only while the finger is moving the row. Play snaps the row back. Recently Played plays next only from `queue_history_play_next`. The peek drag restarts when the song changes, because `dragQueueFraction` is keyed on the sheet position it writes.

Swipe remove stays end-to-start. It commits only after the row travels 60% of its width. A flick cannot commit it. The row X and Select → Remove stay immediate. There is no undo. While the sheet fraction is below 1, row dismiss is off.

## Strings

`player_like`, `player_unlike`, `player_dislike`, `player_remove_dislike`, `player_download`, `player_downloaded`, `player_more`, `player_add_to_playlist`, `player_go_to_artist`, `player_go_to_album`, `player_cast_to_device`, `player_cast_disconnect`. Lyrics reuses `player_lyrics`. About reuses `artist_about`. Sleep reuses `player_sleep_timer`.

## Non-goals

Resting art peeks. Moving stars, Save, or Share into the bar. Splitting `showReactionsAndRating`. Haptics on these four buttons. A download progress ring. Unpin from Now Playing. Artwork that shrinks as the queue sheet rises.
