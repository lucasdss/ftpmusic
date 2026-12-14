# First-login sync UX (Home-first)

## Contract

After a successful Connect (probe + durable credential write), the app navigates to **Home immediately**. Catalog sync runs in the background. The user is never held on a blocking SyncingScreen for first login.

| Step | Behavior |
|------|----------|
| Connect success | Persist creds; navigate `"home"` (not `syncing*`) |
| Splash / cold start with creds | `SplashRouter` → `"home"` even when `albumCount == 0` |
| Home empty catalog | `LibraryViewModel` cellular-gates then `syncNowAsync(FULL)` |
| Progress | `FirstSyncBanner` on Home + optional low-importance notification |
| Error | Banner Retry; credentials remain |
| Settings “Resync library” | Still uses blocking `SyncingScreen` (explicit watch path) |

## Banner states

| State | Copy / actions |
|-------|----------------|
| Running | “Fetching your library…” + **phase-aware** subtitle/bar (below) |
| Done | “Library ready — {N} albums…” then auto-dismiss ~3s |
| Error | “Sync failed — tap Retry” |
| PausedCellular | Start / Settings (or Wi‑Fi required when hard-local) |

### Running progress (ambient single line)

| Phase | Subtitle | Determinate bar |
|-------|----------|-----------------|
| `albums` | “N albums so far” while total unknown; “Albums N of M” only when a **real** total is known | Only when real total |
| `tracks` | Album-track drain “N of M albums” (fallback corpus track count) | Drain fraction |
| other (`artists`, `genres`, `playlists`, …) | Short phase label | None (spinner only) |

**Placeholder total:** job start may set `albumsTotal = 1` for SyncingScreen rows. Banner/FGS must treat `albumsTotal <= 1 && albums == 0` as unknown (working copy), not “0 of 1”.

**Album list walk:** `syncAlbums` emits per-page `albums` with `albumsTotal = 0` so Home shows “N albums so far” during paging.

Empty + Running: skeleton rows + “Your library is on its way…”. Surprise Me and real rows appear as Room emits mid-sync.

**Empty server catalog:** successful `phase=complete` with zero albums/tracks is **Done** (not Error). Retry loops only on `error`/`failed` or a non-complete terminal with `runId > 0`.

**Stale SyncStatus:** Home banner observer arms only after seeing `isRunning` for the current session, so a prior Idle/Error/Done emission cannot flip the banner before the new FULL job starts (`syncNowAsync` sets status inside its coroutine).

**Cancel mid-phase:** `isRunning=false` with a leftover phase (e.g. `albums`) maps to **Error** (Retry), never a stuck spinner.

**SyncHealthGuard:** does not fire DELTA when no sync has ever succeeded (`lastSuccess <= 0`) so it cannot steal first-login FULL from Home.

**Splash:** routes only on credentials; no album/drain IO on the splash path.

## Notification (first-login only)

Ongoing progress uses the existing library-sync FGS (`LibrarySyncService`, id 7102) with first-login titles — no second ongoing notification. Body and determinate progress use the **same phase-aware rules** as the Home banner (`tracks` before blanket `albumsTotal > 0`). On complete/error, a one-shot auto-cancel notice posts on the same channel (id 7103). Later delta syncs keep the generic FGS copy only.

## SecureStorage (P0)

- Delete encrypted prefs **only** on confirmed corruption / permanently invalidated keys (`isLikelyCorruption`).
- Transient Keystore failures: retry without delete; leave the file intact.
- `put` / `putAll` return `Boolean`; Connect must not navigate if persist failed.

## Non-goals

Multi-server, SSL trust dialog, legacy auth, MetadataSyncWorker phase algorithm changes, collapsing the six-row Settings SyncingScreen.
