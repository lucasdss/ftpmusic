# Spec: Share track file + Save to Downloads

## Problem

Share today creates a Navidrome guest link (`createShare`) only. Users also need
to attach the audio file (email / WhatsApp) and save a copy into the system
Downloads folder. Offline **Download** (app cache pin) stays separate.

## Contract

1. **Share sheet modes** (same entry surfaces as ADR-0167):
   - **Link** — existing createShare + expiry presets + `ACTION_SEND` text/plain.
   - **Share file** — materialize audio → FileProvider URI → `ACTION_SEND` with
     audio MIME + `EXTRA_STREAM` + read URI grant + `ClipData`.
   - **Save to Downloads** — materialize audio → MediaStore `Downloads` insert
     under `Environment.DIRECTORY_DOWNLOADS` (no folder picker).
2. **Byte source:** prefer full SimpleCache span (`CacheService.getCachedPath`);
   else HTTP GET authenticated stream URL. Validate stream Content-Type via
   `AudioCacheValidation.isAcceptableStreamContentType`. Never attach raw span
   paths; always copy to a named file with correct suffix/MIME.
3. **Filename:** sanitize `"${title} - ${artist}.${suffix}"` (fallback artist /
   suffix from contentType / `mp3`). Strip path separators and control chars.
4. **Permissions:** no `WRITE_EXTERNAL_STORAGE` / `READ_MEDIA_*` /
   `MANAGE_EXTERNAL_STORAGE`. MediaStore Downloads + FileProvider only.
5. **Do not** pin into offline downloads as a side effect of share/save.
6. **In-flight:** single shared mutex with link share; double-tap ignored.
7. **Failures:** toast; no empty chooser. Offline with no local cache → toast
   and stop for file/save when stream fetch is required.
8. **Duplicate Downloads names:** append unique suffix (timestamp) on collision.

## Surfaces

Track ⋮ / long-press sheets (album, artist, mix, playlist) and Now Playing share
icon → `ShareTrackSheet` mode picker → confirm.

## Out of scope

Folder picker / SAF `ACTION_CREATE_DOCUMENT`, playlist/album bulk export, share
management changes, replacing offline Download.

## Edge cases

- Partial cache span → treat as miss; stream full file.
- Non-audio / poison Content-Type or body → toast; no chooser / no MediaStore row.
- Large files → IO dispatcher; sheet shows preparing until complete.
- WhatsApp/Gmail require `ClipData` + `FLAG_GRANT_READ_URI_PERMISSION`.
- Empty title/artist → still export with fallbacks (`track`, `Unknown artist`).
