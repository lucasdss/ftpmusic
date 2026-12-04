# Plan: Shared speaker SPA track position

Status: Active  
Date: 2026-12-04  
Spec: [`party-shared-speaker-spa-seek-spec.md`](party-shared-speaker-spa-seek-spec.md)

## Hero

The current track’s playhead on the Now pane. The scrubber replaces the
decorative bar. No new label, button, or mode chip.

## Stack

| Surface | Change |
|---------|--------|
| `ftpmusic-session/web/party/` | Seekable Now bar in Shared Speaker |
| `compose/` party apply | Position-only seeks under 2s reach the player |
| `ftpmusic-session/` Go | No API change. One ACL test that guest `seek` in `host_speaker` is allowed when playback control is on |

Platform skills: **none**. No new Cast, Nav, or Compose UI path. The 2s
deadband stays inside the existing `applyPartyTransport` call.

Interface (implement): **less-is-more**, **frontend-design**, **accessibility-react**.

## Models

No new session fields. Uno-reverse cut the 250ms band and the 4s hold.

```text
commitSeekMs(raw, durationMs, entryAtDrag, entryNow) -> ms | null
isPurePositionSeek(prev, next) -> boolean
  same state, entry, track, and volume; position changed
shouldSeekPlayer(pureSeek, playerMs, sessionMs) -> boolean
  pureSeek: positions differ
  else:     |delta| > 2s
```

## UI

Now pane only, when Shared Speaker, the member can control playback, the node
is online, and duration > 0. Native range, one-second step, 44px target,
`aria-label="Track position"`. React `onInput` previews. The native `change`
event posts one `seek`. Mini player stays the display-only line.

## Tests

- Web: clamp, mid-drag entry change, one `seek` body with `positionMs`.
- Android: pure 1500ms seeks; pause and volume with a 1500ms drift do not.
  `applyPartyTransport(pureSeek = true)` seeks inside the 2s band.

## Out

Waveform, mini scrub, Listen Along seek, new flags, heartbeat changes, new ADR.
