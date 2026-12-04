# Spec: Shared speaker SPA track position

Status: Active  
Date: 2026-12-04  
Related: ADR-0169, ADR-0174, ADR-0176,
[`party-spa-mobile-nav-fluidity-spec.md`](party-spa-mobile-nav-fluidity-spec.md),
[`party-listen-along-spec.md`](party-listen-along-spec.md)

## Problem

In Shared Speaker (`host_speaker`), people on the party page can play, pause,
skip, and change host volume when playback control is allowed. They cannot
move the playhead. The Now progress bar and the mobile mini-player line are
display-only.

The session already stores a `seek` transport op. Guests may use it when
`guestsCanControlPlayback` is true. Listen-along still rejects every guest
transport write. The host phone applies a party transport position only when
it is more than 2 seconds away from the player, so a short seek updates the
session and then loses to the live playhead. A volume change can carry that
same drifted playhead and must not become a seek.

## Decision

Shared Speaker users who can already control playback can seek from the
**Now** progress control. One existing `seek` op. No new permission. Listen
Along and the mini-player line stay display-only (ADR-0176).

### Who can seek

Seek is on only when all of these hold:

- listening mode is `host_speaker`
- the member is the host, or `guestsCanControlPlayback` is true
- the playback node is online
- the current queue entry has `duration` > 0

Otherwise the Now bar stays the current display-only line. A guest who cannot
control playback does not get a disabled slider that looks interactive. While
a transport write is in flight the range stays mounted and is disabled.

### Commit

- Pointer drag previews locally and sends **one** `seek` on release.
- Keyboard changes on the range send one `seek` per step. The step is one second.
- `positionMs` is an integer clamped to `0 .. durationSec * 1000`.
- The thumb shows that value until the `seek` request settles, then follows
  the store. An entry change before release drops the preview and does not post.
- Play/pause state is unchanged. A seek while paused stays paused.
- Conflicts use the existing transport path: apply the 409 snapshot and toast
  “Updated — try again”.

### Phone

A transport change that keeps the same state, entry, track, and volume, and
moves `positionMs`, is a position seek. The player seeks whenever those
positions differ.

Play, pause, skip, previous, and volume keep today’s **2s** deadband so a
heartbeat that is about a second behind does not rewind the speaker.

Heartbeat projection still does not seek the player. The existing 3s seek
guard still drops a far sample stamped before the seek.

## Edges

| Case | Behavior |
|------|----------|
| No track, or duration 0 | Display-only |
| Listen Along, including the host on the page | Display-only |
| Guest without playback control | Display-only |
| Host offline, or no duration | Display-only |
| Another transport write is in flight | Range stays, disabled |
| Seek past the ends | Clamp |
| Entry changes mid-drag | Cancel the drag; follow the new entry |
| Seek to the player’s current position | No player hitch |
| Volume change carrying a drifted playhead | Not a seek; 2s deadband |
| Stale heartbeat within 3s of a far seek | Session playhead stays on the seek |

## Non-goals

- Listen-along session seek, local-audio scrub, or a new guest permission
- Mini-player scrub, waveform, or tick marks
- Go API or heartbeat-interval changes
- Android Now Playing scrubber changes

## Acceptance

- [x] Shared Speaker Now: a controller can drag or key the playhead; one `seek` posts `positionMs`
- [x] Listen Along, mini player, and guests without playback control stay display-only
- [x] Offline and missing duration stay display-only; a transport write in flight disables the range
- [x] The thumb keeps the dragged value until that `seek` settles, then follows the store
- [x] A pure 1.5s position delta seeks the player; a pause or volume change whose stored position is 1.5s off does not
- [x] Guest `seek` without playback control, and Listen Along guest transport, stay forbidden (existing server tests). A guest with playback control uses the same `seek` op
